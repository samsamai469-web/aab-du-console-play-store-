package com.example.util

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import com.example.BuildConfig
import com.example.data.local.AuthSessionManager
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.security.MessageDigest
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
     * Lit les vraies empreintes SHA-1 et SHA-256 du certificat qui signe l'APK
     * actuellement installé sur le téléphone (pour diagnostic dans le journal technique).
     */
    @Suppress("DEPRECATION")
    fun getInstalledAppSigningInfo(context: Context): String {
        return try {
            val pm = context.packageManager
            val pkg = context.packageName
            val installer = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    pm.getInstallSourceInfo(pkg).installingPackageName ?: "unknown"
                } else {
                    pm.getInstallerPackageName(pkg) ?: "unknown"
                }
            } catch (_: Throwable) {
                "error"
            }

            fun digestHex(bytes: ByteArray, algorithm: String): String {
                val md = MessageDigest.getInstance(algorithm)
                return md.digest(bytes).joinToString(":") { "%02X".format(it) }
            }

            val seen = LinkedHashSet<String>()
            val details = mutableListOf<String>()
            details.add("pkg=$pkg")
            details.add("installer=$installer")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val pkgInfo = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
                val signingInfo = pkgInfo.signingInfo
                if (signingInfo != null) {
                    details.add("multiSigners=${signingInfo.hasMultipleSigners()}")
                    val activeCerts = signingInfo.apkContentsSigners.orEmpty()
                    val historyCerts = signingInfo.signingCertificateHistory.orEmpty()
                    details.add("activeCount=${activeCerts.size}")
                    details.add("historyCount=${historyCerts.size}")
                    activeCerts.forEachIndexed { idx, sig ->
                        val raw = sig.toByteArray()
                        val sha1 = digestHex(raw, "SHA-1")
                        val sha256 = digestHex(raw, "SHA-256")
                        if (seen.add("$sha1|$sha256")) {
                            details.add("active[$idx].SHA1=$sha1")
                            details.add("active[$idx].SHA256=$sha256")
                        }
                    }
                    historyCerts.forEachIndexed { idx, sig ->
                        val raw = sig.toByteArray()
                        val sha1 = digestHex(raw, "SHA-1")
                        val sha256 = digestHex(raw, "SHA-256")
                        if (seen.add("$sha1|$sha256")) {
                            details.add("history[$idx].SHA1=$sha1")
                            details.add("history[$idx].SHA256=$sha256")
                        }
                    }
                } else {
                    details.add("signingInfo=null")
                }
            } else {
                val pkgInfo = pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
                val sigs = pkgInfo.signatures.orEmpty()
                details.add("legacySigCount=${sigs.size}")
                sigs.forEachIndexed { idx, sig ->
                    val raw = sig.toByteArray()
                    val sha1 = digestHex(raw, "SHA-1")
                    val sha256 = digestHex(raw, "SHA-256")
                    if (seen.add("$sha1|$sha256")) {
                        details.add("sig[$idx].SHA1=$sha1")
                        details.add("sig[$idx].SHA256=$sha256")
                    }
                }
            }

            details.joinToString(" | ")
        } catch (t: Throwable) {
            "signingReadError=${t.javaClass.simpleName}: ${t.message}"
        }
    }

    /**
     * Récupère le Client ID Google configuré :
     * 1. Client ID personnalisé enregistré par l'utilisateur (s'il correspond au projet Firebase)
     * 2. default_web_client_id généré par google-services.json (source officielle prioritaire)
     * 3. BuildConfig.GOOGLE_CLIENT_ID (.env / GitHub Actions) vérifié contre gcm_defaultSenderId
     */
    fun getGoogleClientId(
        sessionManager: AuthSessionManager? = null,
        context: Context? = null
    ): String {
        val expectedSenderId = context?.let { getProjectSenderIdFromResources(it) }.orEmpty()
        val fromRes = context?.let { getDefaultWebClientIdFromResources(it) }.orEmpty()

        val customClientId = sessionManager?.getCustomGoogleClientId()?.trim().orEmpty()
        if (isValidWebClientId(customClientId, expectedSenderId)) {
            return customClientId
        }
        if (fromRes.isNotBlank()) {
            return fromRes
        }
        val fromBuildConfig = try {
            val field = BuildConfig::class.java.getField("GOOGLE_CLIENT_ID")
            (field.get(null) as? String)?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
        if (fromBuildConfig.isNotBlank() && isValidWebClientId(fromBuildConfig, expectedSenderId)) {
            return fromBuildConfig
        } else if (fromBuildConfig.isNotBlank() && expectedSenderId.isNotBlank()) {
            Log.w(TAG, "BuildConfig.GOOGLE_CLIENT_ID ignoré (projet différent de $expectedSenderId)")
            TechnicalErrorTracker.record(
                source = "Configuration Google",
                technicalDetail = "GOOGLE_CLIENT_ID ($fromBuildConfig) ne correspond pas au projet Firebase ($expectedSenderId)",
                category = "Connexion"
            )
        }
        return ""
    }

    private fun isValidWebClientId(clientId: String, expectedSenderId: String): Boolean {
        if (clientId.isBlank() ||
            clientId.contains("placeholder", ignoreCase = true) ||
            !clientId.endsWith(".apps.googleusercontent.com")
        ) {
            return false
        }
        if (expectedSenderId.isNotBlank() && !clientId.startsWith("$expectedSenderId-")) {
            return false
        }
        return true
    }

    private fun getProjectSenderIdFromResources(context: Context): String {
        return try {
            val resId = context.resources.getIdentifier("gcm_defaultSenderId", "string", context.packageName)
            if (resId != 0) context.getString(resId).trim() else ""
        } catch (_: Exception) {
            ""
        }
    }

    private fun getDefaultWebClientIdFromResources(context: Context): String {
        return try {
            val resId = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
            val fromRes = if (resId != 0) context.getString(resId).trim() else ""
            if (fromRes.isNotBlank() && fromRes.endsWith(".apps.googleusercontent.com")) fromRes else ""
        } catch (_: Exception) {
            ""
        }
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
        useCodeFlow: Boolean = false,
        context: Context? = null
    ): String {
        val clientId = getGoogleClientId(sessionManager, context)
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
            getGoogleOAuthUrl(sessionManager = sessionManager, context = context)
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
     * Recherche récursive et sûre de l'Activity depuis un Context Android
     */
    tailrec fun Context?.findActivity(): Activity? = when (this) {
        is Activity -> this
        is android.content.ContextWrapper -> baseContext.findActivity()
        else -> null
    }

    private fun resolveWebClientId(context: Context, sessionManager: AuthSessionManager? = null): String {
        val fromRes = getDefaultWebClientIdFromResources(context)
        if (fromRes.isNotBlank()) return fromRes
        return getGoogleClientId(sessionManager, context)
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
     * Tente une reconnexion Google silencieuse (sans popup) pour resynchroniser un profil
     * avec Firebase Auth lorsque l'utilisateur a déjà autorisé un compte sur cet appareil.
     */
    suspend fun trySilentGoogleSignIn(
        context: Context,
        serverClientId: String = ""
    ): GoogleAuthResult = withContext(Dispatchers.Main) {
        val effectiveClientId = serverClientId.trim()
            .takeIf { it.endsWith(".apps.googleusercontent.com") }
            ?: resolveWebClientId(context)
        if (effectiveClientId.isBlank()) {
            return@withContext GoogleAuthResult.Error("Configuration Google manquante (default_web_client_id).")
        }
        val act = context.findActivity()
            ?: return@withContext GoogleAuthResult.Error("Activité indisponible pour la synchronisation silencieuse.")

        try {
            val credentialManager = CredentialManager.create(act)
            val googleIdOption = GetGoogleIdOption.Builder()
                .setFilterByAuthorizedAccounts(true)
                .setAutoSelectEnabled(true)
                .setServerClientId(effectiveClientId)
                .build()
            val request = GetCredentialRequest.Builder()
                .addCredentialOption(googleIdOption)
                .build()
            val response = credentialManager.getCredential(
                context = act,
                request = request
            )
            parseGoogleIdCredential(response.credential)
        } catch (e: GetCredentialCancellationException) {
            Log.w(TAG, "Reconnexion Google silencieuse annulée: ${e.message}")
            TechnicalErrorTracker.record(
                source = "Connexion Google (Silencieux)",
                throwable = e,
                technicalDetail = "type=${e.type} | msg=${e.message} | ${getInstalledAppSigningInfo(act)}",
                category = "Connexion"
            )
            GoogleAuthResult.Cancelled
        } catch (e: CancellationException) {
            throw e
        } catch (e: GetCredentialException) {
            Log.d(TAG, "Reconnexion Google silencieuse non disponible: ${e.type}")
            GoogleAuthResult.Error(e.message ?: e.type)
        } catch (t: Throwable) {
            Log.d(TAG, "Reconnexion Google silencieuse ignorée: ${t.message}")
            GoogleAuthResult.Error(t.message ?: "Silent sign-in unavailable")
        }
    }

    private suspend fun tryBrowserOAuthFallback(
        activity: Activity,
        primaryError: Throwable? = null,
        technicalContext: String = ""
    ): GoogleAuthResult {
        Log.i(TAG, "Tentative de repli automatique via Firebase OAuthProvider dans le navigateur...")
        val browserResult = try {
            com.example.data.remote.FirebaseAuthService.signInWithGoogleOAuthProvider(activity)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Result.failure(t)
        }

        if (browserResult.isSuccess) {
            val fbProfile = browserResult.getOrNull()
            val activeFbUser = com.example.data.remote.FirebaseAuthService.currentFirebaseUser
            if (fbProfile != null && activeFbUser != null) {
                return GoogleAuthResult.Success(
                    GoogleAccountInfo(
                        email = activeFbUser.email?.trim()?.lowercase().orEmpty().ifBlank { fbProfile.email },
                        displayName = activeFbUser.displayName?.takeIf { it.isNotBlank() } ?: fbProfile.name,
                        photoUrl = activeFbUser.photoUrl?.toString() ?: fbProfile.photoUrl,
                        idToken = "firebase_oauth_synced",
                        googleId = activeFbUser.uid
                    )
                )
            }
        }

        val browserErr = browserResult.exceptionOrNull()?.message.orEmpty()
        val sigInfo = getInstalledAppSigningInfo(activity)
        if (browserErr.contains("annul", ignoreCase = true) || browserErr.contains("cancel", ignoreCase = true)) {
            TechnicalErrorTracker.record(
                source = "Connexion Google (Navigateur)",
                throwable = browserResult.exceptionOrNull(),
                technicalDetail = "Annulé/fermé | primary=$technicalContext | browserErr=$browserErr | $sigInfo",
                category = "Connexion"
            )
            return GoogleAuthResult.Cancelled
        }
        val userMsg = UserErrorSanitizer.sanitizeAndRecord(
            source = "Connexion Google",
            throwable = primaryError,
            rawMessage = "$technicalContext | browserErr=$browserErr | $sigInfo",
            fallback = "Connexion Google impossible pour le moment. Vérifiez votre connexion Internet puis réessayez."
        )
        return GoogleAuthResult.Error(userMsg)
    }

    /**
     * Lance le flux d'authentification Google officiel avec CredentialManager (une seule option par requête).
     * En cas d'échec du fournisseur natif (appareil, Play Services, empreinte ou token),
     * bascule automatiquement sur le flux officiel Firebase OAuthProvider dans le navigateur.
     */
    suspend fun launchCredentialManagerSignIn(
        context: Context,
        serverClientId: String = "",
        sessionManager: AuthSessionManager? = null
    ): GoogleAuthResult = withContext(Dispatchers.Main) {
        val effectiveClientId = serverClientId.trim()
            .takeIf { it.endsWith(".apps.googleusercontent.com") }
            ?: resolveWebClientId(context, sessionManager)

        val act = context.findActivity()
        if (act == null) {
            Log.w(TAG, "Contexte Activity introuvable pour CredentialManager")
            TechnicalErrorTracker.record("Connexion Google", technicalDetail = "Contexte Activity introuvable pour CredentialManager", category = "Connexion")
            return@withContext GoogleAuthResult.Error("Impossible d'ouvrir la fenêtre de connexion Google pour le moment.")
        }

        if (effectiveClientId.isBlank()) {
            Log.w(TAG, "default_web_client_id manquant, repli direct vers OAuthProvider navigateur.")
            return@withContext tryBrowserOAuthFallback(
                activity = act,
                technicalContext = "default_web_client_id manquant"
            )
        }

        try {
            val credentialManager = CredentialManager.create(act)
            val signInWithGoogleOption = GetSignInWithGoogleOption.Builder(serverClientId = effectiveClientId).build()
            val primaryRequest = GetCredentialRequest.Builder()
                .addCredentialOption(signInWithGoogleOption)
                .build()

            val startMs = android.os.SystemClock.elapsedRealtime()
            return@withContext try {
                val response = credentialManager.getCredential(
                    context = act,
                    request = primaryRequest
                )
                val parsed = parseGoogleIdCredential(response.credential)
                if (parsed is GoogleAuthResult.Error) {
                    Log.w(TAG, "Parsing CredentialManager échoué (${parsed.message}), repli OAuthProvider...")
                    tryBrowserOAuthFallback(
                        activity = act,
                        technicalContext = "parse_error=${parsed.message}"
                    )
                } else {
                    parsed
                }
            } catch (e: GetCredentialCancellationException) {
                val elapsedMs = android.os.SystemClock.elapsedRealtime() - startMs
                Log.w(TAG, "Google Sign-In flow cancelled or dismissed: ${e.message}", e)
                TechnicalErrorTracker.record(
                    source = "Connexion Google (CredentialManager)",
                    throwable = e,
                    technicalDetail = "elapsedMs=$elapsedMs | type=${e.type} | clientId=$effectiveClientId | msg=${e.message} | ${getInstalledAppSigningInfo(act)}",
                    category = "Connexion"
                )
                GoogleAuthResult.Cancelled
            } catch (e: CancellationException) {
                throw e
            } catch (primaryEx: GetCredentialException) {
                Log.w(TAG, "CredentialManager primaire (${primaryEx.type}), tentative via GetGoogleIdOption: ${primaryEx.message}")
                val fallbackStartMs = android.os.SystemClock.elapsedRealtime()
                try {
                    val googleIdOption = GetGoogleIdOption.Builder()
                        .setFilterByAuthorizedAccounts(false)
                        .setAutoSelectEnabled(false)
                        .setServerClientId(effectiveClientId)
                        .build()
                    val fallbackRequest = GetCredentialRequest.Builder()
                        .addCredentialOption(googleIdOption)
                        .build()
                    val fallbackResponse = credentialManager.getCredential(
                        context = act,
                        request = fallbackRequest
                    )
                    val parsedFallback = parseGoogleIdCredential(fallbackResponse.credential)
                    if (parsedFallback is GoogleAuthResult.Error) {
                        tryBrowserOAuthFallback(
                            activity = act,
                            primaryError = primaryEx,
                            technicalContext = "fallback_parse_error=${parsedFallback.message}"
                        )
                    } else {
                        parsedFallback
                    }
                } catch (cancelEx: GetCredentialCancellationException) {
                    val elapsedMs = android.os.SystemClock.elapsedRealtime() - fallbackStartMs
                    Log.w(TAG, "Google Sign-In fallback cancelled or dismissed: ${cancelEx.message}", cancelEx)
                    TechnicalErrorTracker.record(
                        source = "Connexion Google (Fallback CredentialManager)",
                        throwable = cancelEx,
                        technicalDetail = "elapsedMs=$elapsedMs | primary=${primaryEx.type}: ${primaryEx.message} | fallbackType=${cancelEx.type} | clientId=$effectiveClientId | msg=${cancelEx.message} | ${getInstalledAppSigningInfo(act)}",
                        category = "Connexion"
                    )
                    GoogleAuthResult.Cancelled
                } catch (e: CancellationException) {
                    throw e
                } catch (fallbackEx: GetCredentialException) {
                    Log.w(TAG, "Exception CredentialManager (fallback): ${fallbackEx.type} - ${fallbackEx.message}")
                    tryBrowserOAuthFallback(
                        activity = act,
                        primaryError = fallbackEx,
                        technicalContext = "${primaryEx.type}: ${primaryEx.message} | ${fallbackEx.type}: ${fallbackEx.message}"
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "Exception rattrapée lors de launchCredentialManagerSignIn", t)
            return@withContext tryBrowserOAuthFallback(
                activity = act,
                primaryError = t,
                technicalContext = "unexpected=${t.message}"
            )
        }
    }
}

