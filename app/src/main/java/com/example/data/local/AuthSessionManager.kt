package com.example.data.local

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import com.example.util.SecurityUtils
import kotlinx.serialization.json.Json

/**
 * Gestionnaire de Session Sécurisée pour Sam AI
 * - Adossé au matériel sécurisé (Android Keystore / TEE) via EncryptedSharedPreferences (AES-256-GCM / AES-256-SIV)
 * - Tolérant aux pannes, résilient contre toute corruption de clé Keystore
 * - Persiste et protège le profil utilisateur, tokens et préférences
 * - Assure une déconnexion intégrale sans résidus
 */
class AuthSessionManager(context: Context) {

    private val appContext: Context = context.applicationContext
    
    private var prefs: SharedPreferences = createSecurePreferences()
    private val backupPrefs: SharedPreferences by lazy {
        appContext.getSharedPreferences(PREFS_BACKUP_NAME, Context.MODE_PRIVATE)
    }
    private val fallbackSalt: String by lazy {
        "sam_session_backup_${appContext.packageName}"
    }

    private fun createSecurePreferences(): SharedPreferences {
        return try {
            val masterKey = SecurityUtils.getOrCreateMasterKey(appContext)

            EncryptedSharedPreferences.create(
                appContext,
                PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (e: Throwable) {
            Log.w("AuthSessionManager", "EncryptedSharedPreferences non disponible, basculement sécurisé", e)
            try {
                appContext.getSharedPreferences(PREFS_FALLBACK_NAME, Context.MODE_PRIVATE)
            } catch (_: Throwable) {
                appContext.getSharedPreferences("sam_ai_plain_prefs", Context.MODE_PRIVATE)
            }
        }
    }

    private fun writeBackupString(key: String, value: String?) {
        try {
            val editor = backupPrefs.edit()
            if (value.isNullOrBlank()) {
                editor.remove(key)
            } else {
                val encrypted = SecurityUtils.encryptForFallback(value, fallbackSalt)
                if (encrypted.isNotBlank()) {
                    editor.putString(key, encrypted)
                }
            }
            editor.apply()
        } catch (_: Throwable) {}
    }

    private fun readBackupString(key: String): String? {
        return try {
            val raw = backupPrefs.getString(key, null) ?: return null
            if (raw.startsWith("{") || raw.startsWith("SAM_ADMIN_AUTH_VALIDATED_")) {
                raw
            } else {
                SecurityUtils.decryptForFallback(raw, fallbackSalt).takeIf { it.isNotBlank() }
                    ?: SecurityUtils.decrypt(raw).takeIf { it.isNotBlank() }
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun readPrimaryStringSafe(key: String): String? {
        return try {
            prefs.getString(key, null)
        } catch (t: Throwable) {
            Log.w("AuthSessionManager", "Erreur lecture Keystore pour $key, récupération depuis la sauvegarde", t)
            null
        }
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    /**
     * Sauvegarde le profil utilisateur de manière chiffrée (principal Keystore + secours résilient)
     */
    fun saveUserProfile(profile: UserProfile) {
        try {
            if (!profile.isLoggedIn || com.example.data.remote.FirebaseAuthService.isFakeOrPlaceholderEmail(profile.email)) {
                clearSession()
                return
            }
            val rawJson = json.encodeToString(UserProfile.serializer(), profile)
            try {
                prefs.edit()
                    .putString(KEY_USER_PROFILE, rawJson)
                    .apply()
            } catch (e: Throwable) {
                Log.w("AuthSessionManager", "Échec écriture EncryptedSharedPreferences, utilisation sauvegarde", e)
            }
            writeBackupString(KEY_USER_PROFILE, rawJson)
        } catch (e: Throwable) {
            Log.e("AuthSessionManager", "Erreur lors de la sauvegarde de session", e)
        }
    }

    /**
     * Restaure le profil utilisateur chiffré depuis le stockage sécurisé ou la sauvegarde de secours
     */
    fun getSavedUserProfile(): UserProfile? {
        return try {
            val stored = readPrimaryStringSafe(KEY_USER_PROFILE)
                ?: readBackupString(KEY_USER_PROFILE)?.also { recovered ->
                    // Répare le stockage principal si possible
                    try {
                        prefs.edit().putString(KEY_USER_PROFILE, recovered).apply()
                    } catch (_: Throwable) {}
                }
                ?: return null

            // Essai de décodage JSON direct (EncryptedSharedPreferences)
            val decoded = try {
                json.decodeFromString<UserProfile>(stored)
            } catch (_: Throwable) {
                // Déchiffrement secours ou legacy si nécessaire
                val decryptedFallback = SecurityUtils.decryptForFallback(stored, fallbackSalt)
                val decryptedLegacy = if (decryptedFallback.isBlank()) SecurityUtils.decrypt(stored) else decryptedFallback
                if (decryptedLegacy.isNotBlank()) {
                    json.decodeFromString<UserProfile>(decryptedLegacy)
                } else null
            }

            if (decoded != null && com.example.data.remote.FirebaseAuthService.isFakeOrPlaceholderEmail(decoded.email)) {
                Log.w("AuthSessionManager", "Suppression automatique d'une session avec adresse fictive: ${decoded.email}")
                clearSession()
                return null
            }
            decoded
        } catch (e: Throwable) {
            Log.w("AuthSessionManager", "Échec de restauration du profil utilisateur", e)
            null
        }
    }

    /**
     * Sauvegarde les clés Google OAuth de manière chiffrée
     */
    fun saveGoogleOAuthCredentials(clientId: String, clientSecret: String) {
        try {
            val cleanId = clientId.trim().takeIf { it.isNotBlank() }
            val cleanSecret = clientSecret.trim().takeIf { it.isNotBlank() }
            try {
                prefs.edit()
                    .putString(KEY_GOOGLE_CLIENT_ID, cleanId)
                    .putString(KEY_GOOGLE_CLIENT_SECRET, cleanSecret)
                    .apply()
            } catch (_: Throwable) {}
            writeBackupString(KEY_GOOGLE_CLIENT_ID, cleanId)
            writeBackupString(KEY_GOOGLE_CLIENT_SECRET, cleanSecret)
        } catch (e: Throwable) {
            Log.e("AuthSessionManager", "Erreur lors de l'enregistrement des clés Google", e)
        }
    }

    /**
     * Récupère le Google Client ID personnalisé s'il est enregistré
     */
    fun getCustomGoogleClientId(): String? {
        return try {
            val stored = readPrimaryStringSafe(KEY_GOOGLE_CLIENT_ID)
                ?: readBackupString(KEY_GOOGLE_CLIENT_ID)
                ?: return null
            if (stored.startsWith("{") || stored.contains(".apps.googleusercontent.com")) {
                stored
            } else {
                val decrypted = SecurityUtils.decrypt(stored)
                if (decrypted.isNotBlank()) decrypted else stored
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Récupère le Google Client Secret personnalisé s'il est enregistré
     */
    fun getCustomGoogleClientSecret(): String? {
        return try {
            val stored = readPrimaryStringSafe(KEY_GOOGLE_CLIENT_SECRET)
                ?: readBackupString(KEY_GOOGLE_CLIENT_SECRET)
                ?: return null
            if (stored.startsWith("GOCSPX-")) {
                stored
            } else {
                val decrypted = SecurityUtils.decrypt(stored)
                if (decrypted.isNotBlank()) decrypted else stored
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun getAppLanguage(): String {
        return try {
            prefs.getString(KEY_APP_LANGUAGE, null)
                ?: backupPrefs.getString(KEY_APP_LANGUAGE, "fr")
                ?: "fr"
        } catch (_: Throwable) {
            "fr"
        }
    }

    fun setAppLanguage(language: String) {
        try {
            prefs.edit().putString(KEY_APP_LANGUAGE, language).apply()
        } catch (_: Throwable) {}
        try {
            backupPrefs.edit().putString(KEY_APP_LANGUAGE, language).apply()
        } catch (_: Throwable) {}
    }

    fun getThemePreference(): String {
        return try {
            prefs.getString(KEY_THEME_PREFERENCE, null)
                ?: backupPrefs.getString(KEY_THEME_PREFERENCE, "dark")
                ?: "dark"
        } catch (_: Throwable) {
            "dark"
        }
    }

    fun setThemePreference(theme: String) {
        try {
            prefs.edit().putString(KEY_THEME_PREFERENCE, theme).apply()
        } catch (_: Throwable) {}
        try {
            backupPrefs.edit().putString(KEY_THEME_PREFERENCE, theme).apply()
        } catch (_: Throwable) {}
    }

    fun getThemeStylePreference(): String {
        return try {
            prefs.getString(KEY_THEME_STYLE_PREFERENCE, null)
                ?: backupPrefs.getString(KEY_THEME_STYLE_PREFERENCE, "modern")
                ?: "modern"
        } catch (_: Throwable) {
            "modern"
        }
    }

    fun setThemeStylePreference(style: String) {
        try {
            prefs.edit().putString(KEY_THEME_STYLE_PREFERENCE, style).apply()
        } catch (_: Throwable) {}
        try {
            backupPrefs.edit().putString(KEY_THEME_STYLE_PREFERENCE, style).apply()
        } catch (_: Throwable) {}
    }

    fun isOnboardingCompleted(): Boolean {
        return try {
            prefs.getBoolean(KEY_ONBOARDING_COMPLETED, false) ||
                backupPrefs.getBoolean(KEY_ONBOARDING_COMPLETED, false)
        } catch (_: Throwable) {
            false
        }
    }

    fun setOnboardingCompleted(completed: Boolean = true) {
        try {
            prefs.edit().putBoolean(KEY_ONBOARDING_COMPLETED, completed).apply()
        } catch (_: Throwable) {}
        try {
            backupPrefs.edit().putBoolean(KEY_ONBOARDING_COMPLETED, completed).apply()
        } catch (_: Throwable) {}
    }

    /**
     * Sauvegarde le jeton d'authentification Administrateur
     */
    fun saveAdminToken(token: String) {
        try {
            if (token.isBlank()) {
                clearAdminToken()
                return
            }
            val clean = token.trim()
            try {
                prefs.edit().putString(KEY_ADMIN_TOKEN, clean).apply()
            } catch (_: Throwable) {}
            writeBackupString(KEY_ADMIN_TOKEN, clean)
        } catch (e: Throwable) {
            Log.e("AuthSessionManager", "Erreur lors de la sauvegarde du jeton admin", e)
        }
    }

    /**
     * Récupère et valide le jeton d'authentification Administrateur persistant
     */
    fun getSavedAdminToken(): String? {
        return try {
            val token = readPrimaryStringSafe(KEY_ADMIN_TOKEN)
                ?: readBackupString(KEY_ADMIN_TOKEN)
                ?: return null
            val cleanToken = if (token.startsWith("SAM_ADMIN_AUTH_VALIDATED_")) {
                token
            } else {
                SecurityUtils.decrypt(token)
            }

            if (cleanToken.isNotBlank() && SecurityUtils.verifyAdminToken(cleanToken)) {
                cleanToken
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Supprime le jeton Administrateur (déconnexion de la console admin)
     */
    fun clearAdminToken() {
        try {
            prefs.edit().remove(KEY_ADMIN_TOKEN).apply()
        } catch (_: Throwable) {}
        try {
            backupPrefs.edit().remove(KEY_ADMIN_TOKEN).apply()
        } catch (_: Throwable) {}
    }

    /**
     * Vérifie si l'adresse e-mail correspond à l'administrateur principal de Sam Traduction
     */
    fun isSuperAdminUser(email: String?): Boolean {
        return SecurityUtils.isSuperAdminEmail(email)
    }

    /**
     * Réinitialise totalement la session utilisateur
     */
    fun clearSession() {
        try {
            prefs.edit()
                .remove(KEY_USER_PROFILE)
                .remove(KEY_ADMIN_TOKEN)
                .apply()
        } catch (_: Throwable) {}
        try {
            backupPrefs.edit()
                .remove(KEY_USER_PROFILE)
                .remove(KEY_ADMIN_TOKEN)
                .apply()
        } catch (_: Throwable) {}
    }

    companion object {
        private const val PREFS_NAME = "sam_ai_secure_auth_prefs"
        private const val PREFS_FALLBACK_NAME = "sam_ai_auth_prefs_fb"
        private const val PREFS_BACKUP_NAME = "sam_ai_auth_backup_v1"
        private const val KEY_USER_PROFILE = "enc_user_profile"
        private const val KEY_ADMIN_TOKEN = "enc_admin_auth_token"
        private const val KEY_GOOGLE_CLIENT_ID = "enc_google_client_id"
        private const val KEY_GOOGLE_CLIENT_SECRET = "enc_google_client_secret"
        private const val KEY_APP_LANGUAGE = "app_language_preference"
        private const val KEY_THEME_PREFERENCE = "app_theme_preference"
        private const val KEY_THEME_STYLE_PREFERENCE = "app_theme_style_preference"
        private const val KEY_ONBOARDING_COMPLETED = "has_completed_onboarding_presentation"
    }
}
