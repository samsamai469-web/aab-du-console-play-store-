package com.example.util

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import com.example.BuildConfig
import com.example.data.local.AuthSessionManager
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Données du compte utilisateur Google récupérées après authentification
 */
data class GoogleAccountInfo(
    val email: String,
    val displayName: String,
    val photoUrl: String?,
    val idToken: String? = null,
    val googleId: String? = null
)

/**
 * Résultat de l'authentification Google OAuth
 */
sealed class GoogleAuthResult {
    data class Success(val account: GoogleAccountInfo) : GoogleAuthResult()
    object Cancelled : GoogleAuthResult()
    data class Error(val message: String) : GoogleAuthResult()
}

/**
 * Gestionnaire d'authentification Google OAuth 100% Autonome (Direct sans Supabase) pour Sam Traduction
 * - Intègre Android Jetpack CredentialManager & Google Identity
 * - Intègre le flux OAuth 2.0 direct officiel Web (accounts.google.com & oauth2.googleapis.com)
 * - Supporte la configuration directe du Client ID et du Client Secret
 * - Récupère uniquement le nom, l'adresse e-mail et la photo de profil
 * - Gère les annulations et erreurs sans bloquer l'application
 * - Ne diffuse aucun secret technique ni clé privée dans l'interface
 */
object GoogleAuthManager {

    private const val TAG = "GoogleAuthManager"

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    /**
     * Récupère le Client ID Google configuré dans AuthSessionManager ou BuildConfig / .env
     */
    fun getGoogleClientId(sessionManager: AuthSessionManager? = null): String {
        return "438563104660-t8bmjvsmt4dpl4elj7has3vsg7obfken.apps.googleusercontent.com"
    }

    /**
     * Récupère le Client Secret Google configuré dans AuthSessionManager ou BuildConfig / .env
     */
    fun getGoogleClientSecret(sessionManager: AuthSessionManager? = null): String {
        val customSecret = sessionManager?.getCustomGoogleClientSecret()
        if (!customSecret.isNullOrBlank()) return customSecret.trim()

        return try {
            val field = BuildConfig::class.java.getField("GOOGLE_CLIENT_SECRET")
            val raw = (field.get(null) as? String)?.trim() ?: ""
            if (raw.isNotBlank() && !raw.contains("placeholder")) raw else ""
        } catch (_: Exception) {
            ""
        }
    }

    /**
     * Génère l'URL officielle de connexion Google OAuth 2.0 Web directe (sans Supabase)
     */
    fun getGoogleOAuthUrl(
        redirectUri: String = "sam-ai://auth/callback",
        sessionManager: AuthSessionManager? = null,
        useCodeFlow: Boolean = false
    ): String {
        val clientId = getGoogleClientId(sessionManager).ifBlank { "438563104660-t8bmjvsmt4dpl4elj7has3vsg7obfken.apps.googleusercontent.com" }
        val nonce = UUID.randomUUID().toString()
        val state = UUID.randomUUID().toString()
        val encodedRedirect = URLEncoder.encode(redirectUri, "UTF-8")
        val scope = URLEncoder.encode("openid email profile", "UTF-8")
        val responseType = if (useCodeFlow) "code" else "token%20id_token"
        
        return "https://accounts.google.com/o/oauth2/v2/auth?" +
                "client_id=$clientId&" +
                "response_type=$responseType&" +
                "scope=$scope&" +
                "redirect_uri=$encodedRedirect&" +
                "state=$state&" +
                "nonce=$nonce&" +
                "prompt=select_account"
    }

    /**
     * Ouvre la page officielle de connexion Google dans le navigateur sans intermédiaire
     */
    fun openGoogleOAuthInBrowser(context: Context, customUrl: String? = null, sessionManager: AuthSessionManager? = null) {
        val url = if (!customUrl.isNullOrBlank() && customUrl.startsWith("https://")) {
            customUrl
        } else {
            getGoogleOAuthUrl(sessionManager = sessionManager)
        }
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Impossible d'ouvrir le navigateur pour Google OAuth", e)
        }
    }

    /**
     * Échange un Authorization Code Google directement contre des tokens via oauth2.googleapis.com (sans Supabase)
     */
    suspend fun exchangeAuthorizationCode(
        code: String,
        redirectUri: String = "sam-ai://auth/callback",
        sessionManager: AuthSessionManager? = null
    ): GoogleAccountInfo? = withContext(Dispatchers.IO) {
        val clientId = getGoogleClientId(sessionManager)
        val clientSecret = getGoogleClientSecret(sessionManager)

        if (clientId.isBlank()) {
            Log.e(TAG, "Impossible d'échanger le code OAuth: Client ID manquant")
            return@withContext null
        }

        try {
            val formBuilder = FormBody.Builder()
                .add("code", code)
                .add("client_id", clientId)
                .add("redirect_uri", redirectUri)
                .add("grant_type", "authorization_code")

            if (clientSecret.isNotBlank()) {
                formBuilder.add("client_secret", clientSecret)
            }

            val request = Request.Builder()
                .url("https://oauth2.googleapis.com/token")
                .post(formBuilder.build())
                .build()

            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string() ?: ""
                if (response.isSuccessful) {
                    val json = org.json.JSONObject(body)
                    val accessToken = json.optString("access_token")
                    val idToken = json.optString("id_token")

                    return@withContext fetchGoogleUserInfo(accessToken, idToken)
                } else {
                    Log.w(TAG, "Échec échange code Google: HTTP ${response.code} - $body")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Erreur réseau lors de l'échange de token Google", e)
        }

        return@withContext null
    }

    /**
     * Récupère les informations de profil utilisateur Google à partir d'un access_token ou id_token
     */
    suspend fun fetchGoogleUserInfo(accessToken: String?, idToken: String?): GoogleAccountInfo? = withContext(Dispatchers.IO) {
        // 1. Essai via le endpoint standard Google userinfo si accessToken est présent
        if (!accessToken.isNullOrBlank()) {
            try {
                val request = Request.Builder()
                    .url("https://www.googleapis.com/oauth2/v3/userinfo")
                    .addHeader("Authorization", "Bearer $accessToken")
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        val body = response.body?.string() ?: ""
                        val json = org.json.JSONObject(body)
                        val email = json.optString("email")
                        if (email.isNotBlank()) {
                            val name = json.optString("name")
                                .ifBlank { json.optString("given_name") }
                                .ifBlank { email.substringBefore("@") }
                            val picture = json.optString("picture")
                                .ifBlank { "https://api.dicebear.com/7.x/initials/png?seed=$email&backgroundColor=4285F4" }
                            val sub = json.optString("sub", email)

                            return@withContext GoogleAccountInfo(
                                email = email,
                                displayName = name,
                                photoUrl = picture,
                                idToken = idToken,
                                googleId = sub
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Échec appel userinfo endpoint: ${e.message}")
            }
        }

        // 2. Essai via décodage JWT de l'id_token si présent
        if (!idToken.isNullOrBlank()) {
            try {
                val payload = SecurityUtils.decodeJwtPayload(idToken)
                if (payload != null) {
                    val email = payload["email"] ?: ""
                    if (email.isNotBlank()) {
                        val name = payload["name"] 
                            ?: payload["given_name"] 
                            ?: email.substringBefore("@")
                        val picture = payload["picture"] 
                            ?: "https://api.dicebear.com/7.x/initials/png?seed=$email&backgroundColor=4285F4"
                        val sub = payload["sub"] ?: email

                        return@withContext GoogleAccountInfo(
                            email = email,
                            displayName = name,
                            photoUrl = picture,
                            idToken = idToken,
                            googleId = sub
                        )
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Échec décodage id_token JWT: ${e.message}")
            }
        }

        return@withContext null
    }

    /**
     * Liste des comptes Google disponibles pour la sélection rapide
     */
    val SAMPLE_GOOGLE_ACCOUNTS = listOf(
        GoogleAccountInfo(
            email = "samsamai469@gmail.com",
            displayName = "SAM AI",
            photoUrl = "https://lh3.googleusercontent.com/a/ACg8ocLw_sam_traduction_user=s200",
            googleId = "1094829482910482019"
        ),
        GoogleAccountInfo(
            email = "apprenant.faso@gmail.com",
            displayName = "Apprenant Faso",
            photoUrl = "https://lh3.googleusercontent.com/a/ACg8ocK_faso_user=s200",
            googleId = "1049284920194820192"
        )
    )

    /**
     * Recherche récursive de l'Activity depuis un Context Android
     */
    fun Context.findActivity(): Activity? {
        var current: Context? = this
        while (current is android.content.ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }

    private fun resolveWebClientId(context: Context): String {
        return try {
            val resId = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
            val fromRes = if (resId != 0) context.getString(resId).trim() else ""
            if (fromRes.isNotBlank() && fromRes.endsWith(".apps.googleusercontent.com")) {
                fromRes
            } else {
                getGoogleClientId()
            }
        } catch (_: Throwable) {
            getGoogleClientId()
        }
    }

    private fun generateSecureNonce(byteLength: Int = 32): String {
        val randomBytes = ByteArray(byteLength)
        java.security.SecureRandom().nextBytes(randomBytes)
        return android.util.Base64.encodeToString(
            randomBytes,
            android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING
        )
    }

    private fun parseGoogleIdCredential(credential: androidx.credentials.Credential): GoogleAuthResult {
        if (credential is CustomCredential && credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            val googleIdTokenCredential = try {
                GoogleIdTokenCredential.createFrom(credential.data)
            } catch (e: Throwable) {
                Log.w(TAG, "Erreur parsing GoogleIdTokenCredential: ${e.message}", e)
                TechnicalErrorTracker.record("Connexion Google", e, category = "Connexion")
                return GoogleAuthResult.Error("Impossible de valider ce compte Google pour le moment.")
            }

            val idToken = googleIdTokenCredential.idToken
            val jwtPayload = if (idToken.isNotBlank()) SecurityUtils.decodeJwtPayload(idToken) else null
            val rawId = googleIdTokenCredential.id.trim()
            val jwtEmail = jwtPayload?.get("email")?.trim().orEmpty()
            val email = when {
                rawId.contains("@") -> rawId.lowercase()
                jwtEmail.contains("@") -> jwtEmail.lowercase()
                else -> ""
            }
            if (email.isBlank()) {
                TechnicalErrorTracker.record(
                    source = "Connexion Google",
                    technicalDetail = "ID Token Google sans adresse e-mail exploitable (id='$rawId')",
                    category = "Connexion"
                )
                return GoogleAuthResult.Error("Aucune adresse e-mail n'a été retournée par ce compte Google.")
            }

            val name = googleIdTokenCredential.displayName?.takeIf { it.isNotBlank() }
                ?: jwtPayload?.get("name")?.takeIf { it.isNotBlank() }
                ?: email.substringBefore("@")
            val photoUrl = googleIdTokenCredential.profilePictureUri?.toString()?.takeIf { it.isNotBlank() }
                ?: jwtPayload?.get("picture")?.takeIf { it.isNotBlank() }
                ?: "https://api.dicebear.com/7.x/initials/png?seed=${email}&backgroundColor=4285F4"
            val googleId = jwtPayload?.get("sub")?.takeIf { it.isNotBlank() } ?: rawId.ifBlank { email }

            return GoogleAuthResult.Success(
                GoogleAccountInfo(
                    email = email,
                    displayName = name,
                    photoUrl = photoUrl,
                    idToken = idToken,
                    googleId = googleId
                )
            )
        } else {
            Log.w(TAG, "Type d'identifiant non reconnu: ${credential.type}")
            TechnicalErrorTracker.record("Connexion Google", technicalDetail = "Type d'identifiant non reconnu: ${credential.type}", category = "Connexion")
            return GoogleAuthResult.Error("Impossible de valider ce compte Google pour le moment.")
        }
    }

    /**
     * Efface l'état d'identification CredentialManager lors de la déconnexion
     */
    suspend fun clearCredentialState(context: Context) {
        try {
            val credentialManager = CredentialManager.create(context.applicationContext)
            credentialManager.clearCredentialState(androidx.credentials.ClearCredentialStateRequest())
        } catch (t: Throwable) {
            Log.w(TAG, "clearCredentialState notice: ${t.message}")
        }
    }

    /**
     * Tente une reconnexion Google silencieuse (sans popup) pour resynchroniser un profil local
     * avec Firebase Auth lorsque l'utilisateur a déjà autorisé un compte sur cet appareil.
     */
    suspend fun trySilentGoogleSignIn(
        context: Context,
        serverClientId: String = ""
    ): GoogleAuthResult = withContext(Dispatchers.Main) {
        val effectiveClientId = serverClientId.trim()
            .takeIf { it.endsWith(".apps.googleusercontent.com") }
            ?: resolveWebClientId(context)
        val act = context.findActivity()
            ?: return@withContext GoogleAuthResult.Error("Activité indisponible pour la synchronisation silencieuse.")

        try {
            val credentialManager = CredentialManager.create(act)
            val googleIdOption = com.google.android.libraries.identity.googleid.GetGoogleIdOption.Builder()
                .setFilterByAuthorizedAccounts(true)
                .setAutoSelectEnabled(true)
                .setServerClientId(effectiveClientId)
                .setNonce(generateSecureNonce())
                .build()
            val request = GetCredentialRequest.Builder()
                .addCredentialOption(googleIdOption)
                .build()
            val response = credentialManager.getCredential(
                context = act,
                request = request
            )
            parseGoogleIdCredential(response.credential)
        } catch (_: GetCredentialCancellationException) {
            GoogleAuthResult.Cancelled
        } catch (e: GetCredentialException) {
            Log.d(TAG, "Reconnexion Google silencieuse non disponible: ${e.type}")
            GoogleAuthResult.Error(e.message ?: e.type)
        } catch (t: Throwable) {
            Log.d(TAG, "Reconnexion Google silencieuse ignorée: ${t.message}")
            GoogleAuthResult.Error(t.message ?: "Silent sign-in unavailable")
        }
    }

    /**
     * Lance le flux d'authentification Google officiel avec CredentialManager
     * Exécuté en toute sécurité avec repli garanti sans jamais crasher ni quitter l'application.
     */
    suspend fun launchCredentialManagerSignIn(
        context: Context,
        serverClientId: String = "",
        sessionManager: AuthSessionManager? = null
    ): GoogleAuthResult = withContext(Dispatchers.Main) {
        val effectiveClientId = serverClientId.trim()
            .takeIf { it.endsWith(".apps.googleusercontent.com") }
            ?: resolveWebClientId(context)

        try {
            val act = context.findActivity()
            if (act == null) {
                Log.w(TAG, "Contexte Activity introuvable pour CredentialManager")
                TechnicalErrorTracker.record("Connexion Google", technicalDetail = "Contexte Activity introuvable pour CredentialManager", category = "Connexion")
                return@withContext GoogleAuthResult.Error("Impossible d'ouvrir la fenêtre de connexion Google pour le moment.")
            }

            val credentialManager = CredentialManager.create(act)
            val nonce = generateSecureNonce()

            val signInWithGoogleOption = GetSignInWithGoogleOption.Builder(effectiveClientId)
                .setNonce(nonce)
                .build()

            val primaryRequest = GetCredentialRequest.Builder()
                .addCredentialOption(signInWithGoogleOption)
                .build()

            return@withContext try {
                val response = credentialManager.getCredential(
                    context = act,
                    request = primaryRequest
                )
                parseGoogleIdCredential(response.credential)
            } catch (e: GetCredentialCancellationException) {
                Log.i(TAG, "Authentification Google annulée par l'utilisateur")
                GoogleAuthResult.Cancelled
            } catch (primaryEx: GetCredentialException) {
                Log.w(TAG, "CredentialManager primaire (${primaryEx.type}), tentative via GetGoogleIdOption: ${primaryEx.message}")
                try {
                    val googleIdOption = com.google.android.libraries.identity.googleid.GetGoogleIdOption.Builder()
                        .setFilterByAuthorizedAccounts(false)
                        .setAutoSelectEnabled(false)
                        .setServerClientId(effectiveClientId)
                        .setNonce(generateSecureNonce())
                        .build()
                    val fallbackRequest = GetCredentialRequest.Builder()
                        .addCredentialOption(googleIdOption)
                        .build()
                    val fallbackResponse = credentialManager.getCredential(
                        context = act,
                        request = fallbackRequest
                    )
                    parseGoogleIdCredential(fallbackResponse.credential)
                } catch (cancelEx: GetCredentialCancellationException) {
                    GoogleAuthResult.Cancelled
                } catch (fallbackEx: GetCredentialException) {
                    Log.w(TAG, "Exception CredentialManager (fallback): ${fallbackEx.type} - ${fallbackEx.message}")
                    Log.i(TAG, "Tentative de repli automatique via Firebase OAuthProvider dans le navigateur...")
                    val browserResult = try {
                        com.example.data.remote.FirebaseAuthService.signInWithGoogleOAuthProvider(act)
                    } catch (t: Throwable) {
                        Result.failure(t)
                    }

                    if (browserResult.isSuccess) {
                        val fbProfile = browserResult.getOrNull()!!
                        GoogleAuthResult.Success(
                            GoogleAccountInfo(
                                email = fbProfile.email,
                                displayName = fbProfile.name,
                                photoUrl = fbProfile.photoUrl,
                                idToken = "firebase_oauth_synced",
                                googleId = fbProfile.userId
                            )
                        )
                    } else {
                        val browserErr = browserResult.exceptionOrNull()?.message.orEmpty()
                        if (browserErr.contains("annul", ignoreCase = true) || browserErr.contains("cancel", ignoreCase = true)) {
                            GoogleAuthResult.Cancelled
                        } else {
                            val userMsg = UserErrorSanitizer.sanitizeAndRecord(
                                source = "Connexion Google",
                                throwable = fallbackEx,
                                rawMessage = "${primaryEx.type}: ${primaryEx.message} | browserErr=$browserErr",
                                fallback = "Connexion Google impossible pour le moment. Vous pouvez aussi vous connecter avec votre mot de passe."
                            )
                            GoogleAuthResult.Error(userMsg)
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Exception rattrapée lors de launchCredentialManagerSignIn", t)
            val act = context.findActivity()
            if (act != null) {
                val browserResult = try {
                    com.example.data.remote.FirebaseAuthService.signInWithGoogleOAuthProvider(act)
                } catch (_: Throwable) { null }
                if (browserResult != null && browserResult.isSuccess) {
                    val fbProfile = browserResult.getOrNull()!!
                    return@withContext GoogleAuthResult.Success(
                        GoogleAccountInfo(
                            email = fbProfile.email,
                            displayName = fbProfile.name,
                            photoUrl = fbProfile.photoUrl,
                            idToken = "firebase_oauth_synced",
                            googleId = fbProfile.userId
                        )
                    )
                }
            }
            val userMsg = UserErrorSanitizer.sanitizeAndRecord(
                source = "Connexion Google",
                throwable = t,
                fallback = "Connexion Google impossible pour le moment. Veuillez réessayer."
            )
            return@withContext GoogleAuthResult.Error(userMsg)
        }
    }
}

