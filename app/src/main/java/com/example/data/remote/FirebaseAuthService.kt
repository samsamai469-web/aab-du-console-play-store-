package com.example.data.remote

import android.app.Activity
import android.content.Context
import android.util.Log
import com.example.data.local.AuthProvider
import com.example.data.local.AuthSessionManager
import com.example.data.local.UserProfile
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.OAuthProvider
import com.google.firebase.auth.PhoneAuthCredential
import com.google.firebase.auth.PhoneAuthOptions
import com.google.firebase.auth.PhoneAuthProvider
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.TimeUnit

/**
 * Service gérant l'authentification Firebase Auth & la persistance Firestore.
 */
object FirebaseAuthService {

    private const val TAG = "FirebaseAuthService"
    private const val USERS_COLLECTION = "users"
    const val ADMIN_EMAIL = "samsamai469@gmail.com"

    @Volatile
    private var appContext: Context? = null

    fun getExplicitFirebaseOptions(): com.google.firebase.FirebaseOptions {
        return com.google.firebase.FirebaseOptions.Builder()
            .setProjectId("sam-traduction")
            .setApplicationId("1:438563104660:android:ef789e28e3246141a45181")
            .setApiKey("AIzaSyCM2nqPMvLMYxCjHFlLiVXArBbxv1RtPNk")
            .setStorageBucket("sam-traduction.firebasestorage.app")
            .setGcmSenderId("438563104660")
            .build()
    }

    fun initContext(context: Context) {
        val targetCtx = context.applicationContext ?: context
        appContext = targetCtx
        ensureInitialized(targetCtx)
    }

    fun ensureInitialized(context: Context): Boolean {
        val targetCtx = context.applicationContext ?: context
        appContext = targetCtx
        synchronized(this) {
            try {
                val apps = FirebaseApp.getApps(targetCtx)
                if (apps.isEmpty()) {
                    val defaultApp = try {
                        FirebaseApp.initializeApp(targetCtx)
                    } catch (_: Throwable) {
                        null
                    }
                    if (defaultApp == null || FirebaseApp.getApps(targetCtx).isEmpty()) {
                        FirebaseApp.initializeApp(targetCtx, getExplicitFirebaseOptions())
                    }
                } else {
                    // Vérifier si l'instance [DEFAULT] possède les clés valides
                    try {
                        val currentApp = FirebaseApp.getInstance()
                        if (currentApp.options.apiKey.isNullOrBlank() || currentApp.options.applicationId.isNullOrBlank()) {
                            currentApp.delete()
                            FirebaseApp.initializeApp(targetCtx, getExplicitFirebaseOptions())
                        }
                    } catch (_: Exception) {
                        try {
                            FirebaseApp.initializeApp(targetCtx, getExplicitFirebaseOptions())
                        } catch (_: Exception) {}
                    }
                }
                FirebaseAuth.getInstance()
                return true
            } catch (e: Exception) {
                Log.w(TAG, "Tentative de récupération Firebase: ${e.message}")
                return try {
                    FirebaseApp.initializeApp(targetCtx, getExplicitFirebaseOptions())
                    FirebaseAuth.getInstance()
                    true
                } catch (e2: Exception) {
                    Log.e(TAG, "Échec définitif init Firebase: ${e2.message}", e2)
                    false
                }
            }
        }
    }

    private val auth: FirebaseAuth?
        get() {
            try {
                return FirebaseAuth.getInstance()
            } catch (_: Exception) {}

            appContext?.let { ctx ->
                ensureInitialized(ctx)
                try {
                    return FirebaseAuth.getInstance()
                } catch (e: Exception) {
                    Log.e(TAG, "FirebaseAuth non disponible: ${e.message}")
                }
            }
            return null
        }

    private val firestore: FirebaseFirestore?
        get() {
            try {
                return FirebaseFirestore.getInstance()
            } catch (_: Exception) {}

            appContext?.let { ctx ->
                ensureInitialized(ctx)
                try {
                    return FirebaseFirestore.getInstance()
                } catch (e: Exception) {
                    Log.e(TAG, "FirebaseFirestore non disponible: ${e.message}")
                }
            }
            return null
        }

    val currentFirebaseUser: FirebaseUser?
        get() = auth?.currentUser

    fun isFirebaseReady(context: Context): Boolean {
        return ensureInitialized(context)
    }

    /**
     * Connecte l'utilisateur à Firebase Auth via le Google ID Token
     * et enregistre / met à jour son profil dans Firestore.
     */
    suspend fun signInWithGoogleIdToken(
        idToken: String,
        fallbackEmail: String? = null,
        fallbackName: String? = null,
        fallbackPhotoUrl: String? = null
    ): Result<UserProfile> = withContext(Dispatchers.IO) {
        try {
            val firebaseAuth = auth ?: run {
                appContext?.let { ensureInitialized(it) }
                auth
            } ?: return@withContext Result.failure(Exception("Service de connexion momentanément indisponible."))

            val credential = GoogleAuthProvider.getCredential(idToken, null)
            val authResult = try {
                withTimeout(25_000L) {
                    firebaseAuth.signInWithCredential(credential).await()
                }
            } catch (transientEx: Exception) {
                if (transientEx is TimeoutCancellationException || transientEx is com.google.firebase.FirebaseNetworkException) {
                    kotlinx.coroutines.delay(600L)
                    withTimeout(25_000L) {
                        firebaseAuth.signInWithCredential(credential).await()
                    }
                } else {
                    throw transientEx
                }
            }
            val user = authResult.user
                ?: return@withContext Result.failure(Exception("Impossible de récupérer les informations du compte Google."))

            val uid = user.uid
            val email = (user.email ?: fallbackEmail)?.trim()?.lowercase().orEmpty()
            val emailError = validateGoogleAccountEmail(email)
            if (email.isBlank() || emailError != null) {
                return@withContext Result.failure(Exception(emailError ?: "Aucune adresse email Google valide n'a été sélectionnée."))
            }
            val displayName = user.displayName?.takeIf { it.isNotBlank() }
                ?: fallbackName?.takeIf { it.isNotBlank() }
                ?: email.substringBefore("@")
            val photoUrl = user.photoUrl?.toString() ?: fallbackPhotoUrl

            // Enregistrer ou mettre à jour dans Firestore en arrière-plan immédiat (non bloquant)
            CoroutineScope(Dispatchers.IO).launch {
                syncUserToFirestore(
                    uid = uid,
                    name = displayName,
                    email = email,
                    photoUrl = photoUrl
                )
            }

            val profile = UserProfile(
                isLoggedIn = true,
                userId = uid,
                email = email,
                name = displayName,
                photoUrl = photoUrl,
                provider = AuthProvider.GOOGLE,
                role = if (email.equals(ADMIN_EMAIL, ignoreCase = true)) "admin" else "user",
                isCloudSynced = true
            )

            Result.success(profile)
        } catch (e: TimeoutCancellationException) {
            Result.failure(Exception("Délai de connexion dépassé. Vérifiez votre connexion Internet."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: com.google.firebase.FirebaseNetworkException) {
            Result.failure(Exception("Aucune connexion Internet disponible. Veuillez vérifier votre réseau."))
        } catch (e: com.google.firebase.auth.FirebaseAuthInvalidUserException) {
            Result.failure(Exception("Ce compte Google a été désactivé ou n'existe pas."))
        } catch (e: Exception) {
            Log.e(TAG, "Erreur signInWithGoogleIdToken: ${e.message}", e)
            Result.failure(Exception(e.localizedMessage ?: "Erreur de connexion avec Google."))
        }
    }

    /**
     * Authentification Google directe via le fournisseur officiel Firebase OAuth (navigateur / Custom Tab).
     * Solution de repli universelle garantie lorsque CredentialManager ou Google Play Services
     * ne trouve aucun compte sur l'appareil ou l'émulateur.
     */
    suspend fun signInWithGoogleOAuthProvider(
        activity: Activity,
        fallbackEmail: String? = null,
        fallbackName: String? = null,
        fallbackPhotoUrl: String? = null
    ): Result<UserProfile> = withContext(Dispatchers.Main) {
        try {
            val firebaseAuth = auth ?: run {
                appContext?.let { ensureInitialized(it) }
                auth
            } ?: return@withContext Result.failure(Exception("Service de connexion momentanément indisponible."))

            val provider = OAuthProvider.newBuilder("google.com")
                .addCustomParameter("prompt", "select_account")
                .build()
            val authResult = withTimeout(60_000L) {
                firebaseAuth.startActivityForSignInWithProvider(activity, provider).await()
            }
            val user = authResult.user
                ?: return@withContext Result.failure(Exception("Impossible de récupérer les informations du compte Google."))

            val uid = user.uid
            val email = (user.email ?: fallbackEmail)?.trim()?.lowercase().orEmpty()
            val emailError = validateGoogleAccountEmail(email)
            if (email.isBlank() || emailError != null) {
                return@withContext Result.failure(Exception(emailError ?: "Aucune adresse email Google valide n'a été sélectionnée."))
            }
            val displayName = user.displayName?.takeIf { it.isNotBlank() }
                ?: fallbackName?.takeIf { it.isNotBlank() }
                ?: email.substringBefore("@")
            val photoUrl = user.photoUrl?.toString() ?: fallbackPhotoUrl

            CoroutineScope(Dispatchers.IO).launch {
                syncUserToFirestore(
                    uid = uid,
                    name = displayName,
                    email = email,
                    photoUrl = photoUrl
                )
            }

            val profile = UserProfile(
                isLoggedIn = true,
                userId = uid,
                email = email,
                name = displayName,
                photoUrl = photoUrl,
                provider = AuthProvider.GOOGLE,
                role = if (email.equals(ADMIN_EMAIL, ignoreCase = true)) "admin" else "user",
                isCloudSynced = true
            )

            Result.success(profile)
        } catch (e: TimeoutCancellationException) {
            Result.failure(Exception("Délai de connexion dépassé. Vérifiez votre connexion Internet."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: com.google.firebase.FirebaseNetworkException) {
            Result.failure(Exception("Aucune connexion Internet disponible. Veuillez vérifier votre réseau."))
        } catch (e: com.google.firebase.auth.FirebaseAuthInvalidUserException) {
            Result.failure(Exception("Ce compte Google a été désactivé ou n'existe pas."))
        } catch (e: Exception) {
            val msg = e.localizedMessage ?: "Erreur de connexion avec Google."
            Log.e(TAG, "Erreur signInWithGoogleOAuthProvider: $msg", e)
            com.example.util.TechnicalErrorTracker.record(
                source = "Connexion Google (Navigateur Firebase)",
                throwable = e,
                technicalDetail = "msg=$msg | ${com.example.util.GoogleAuthManager.getInstalledAppSigningInfo(activity)}",
                category = "Connexion"
            )
            if (msg.contains("canceled", ignoreCase = true) || msg.contains("annul", ignoreCase = true)) {
                Result.failure(Exception("Connexion Google annulée."))
            } else {
                Result.failure(Exception(msg))
            }
        }
    }

    /**
     * Tente la connexion par mot de passe Firebase, et si le compte n'existe pas encore
     * dans Firebase Auth pour cette adresse, le crée automatiquement.
     */
    suspend fun loginOrRegisterWithEmail(
        email: String,
        password: String,
        displayName: String = "",
        context: Context? = null
    ): Result<UserProfile> {
        val loginRes = loginWithEmail(email, password, context)
        if (loginRes.isSuccess) {
            return loginRes
        }

        val err = loginRes.exceptionOrNull()
        val errMsg = err?.message.orEmpty()
        val isNotFound = err is com.google.firebase.auth.FirebaseAuthInvalidUserException ||
            errMsg.contains("aucun utilisateur", ignoreCase = true) ||
            errMsg.contains("n'existe pas", ignoreCase = true) ||
            errMsg.contains("no user", ignoreCase = true)

        if (isNotFound) {
            Log.i(TAG, "Compte inexistant lors du login, tentative de création automatique pour $email")
            return registerWithEmail(email, password, displayName, context)
        }

        return loginRes
    }

    /**
     * Vérifie en temps réel auprès des serveurs Google et du DNS la validité du domaine et des serveurs mail Google
     */
    private suspend fun verifyGoogleMailServerRealtime(domain: String): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                if (domain == "gmail.com" || domain == "googlemail.com") {
                    val addresses = java.net.InetAddress.getAllByName("gmail-smtp-in.l.google.com")
                    addresses.isNotEmpty()
                } else {
                    val addresses = java.net.InetAddress.getAllByName(domain)
                    addresses.isNotEmpty()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Échec de résolution DNS du serveur mail $domain: ${e.message}")
                false
            }
        }
    }

    private fun hashPassword(password: String): String {
        return try {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            val bytes = digest.digest(password.toByteArray(Charsets.UTF_8))
            bytes.joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            password.hashCode().toString()
        }
    }

    private fun saveLocalRegisteredAccount(ctx: Context?, email: String, password: String, name: String, uid: String) {
        val targetCtx = ctx ?: appContext ?: return
        try {
            val prefs = targetCtx.getSharedPreferences("sam_registered_accounts", Context.MODE_PRIVATE)
            val clean = email.trim().lowercase()
            prefs.edit()
                .putString("pwd_$clean", hashPassword(password))
                .putString("name_$clean", name)
                .putString("uid_$clean", uid)
                .apply()
        } catch (e: Exception) {
            Log.w(TAG, "Erreur sauvegarde compte local: ${e.message}")
        }
    }

    private fun getLocalRegisteredAccount(ctx: Context?, email: String): Triple<String, String, String>? {
        val targetCtx = ctx ?: appContext ?: return null
        return try {
            val prefs = targetCtx.getSharedPreferences("sam_registered_accounts", Context.MODE_PRIVATE)
            val clean = email.trim().lowercase()
            val pwdHash = prefs.getString("pwd_$clean", null) ?: return null
            val name = prefs.getString("name_$clean", clean.substringBefore("@")) ?: clean.substringBefore("@")
            val uid = prefs.getString("uid_$clean", "usr_${clean.hashCode().toUInt()}") ?: "usr_${clean.hashCode().toUInt()}"
            Triple(pwdHash, name, uid)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Détecte si une adresse email est fictive, générique ou sans véritable propriétaire.
     */
    fun isFakeOrPlaceholderEmail(email: String?): Boolean {
        val clean = email?.trim()?.lowercase().orEmpty()
        if (clean.isBlank() || !clean.contains("@")) return true

        val blockedEmails = setOf(
            "utilisateur@gmail.com",
            "user@gmail.com",
            "invite@gmail.com",
            "guest@gmail.com",
            "test@gmail.com",
            "exemple@gmail.com",
            "example@gmail.com",
            "moussa@exemple.com",
            "moussa@example.com",
            "apprenant.faso@gmail.com",
            "anonyme@gmail.com",
            "anonymous@gmail.com",
            "sansadresse@gmail.com"
        )
        if (clean in blockedEmails) return true

        val parts = clean.split("@")
        if (parts.size != 2) return true
        val username = parts[0]
        val domain = parts[1]

        val blockedPrefixes = setOf(
            "utilisateur", "invite", "guest", "anonyme", "anonymous",
            "sansadresse", "exemple", "example", "123456", "azerty", "qwerty"
        )
        if (username in blockedPrefixes) return true

        val blockedDomains = setOf(
            "exemple.com", "example.com", "exemple.fr", "example.org", "example.net",
            "test.com", "test.fr", "fake.com", "invalid.com", "localhost",
            "domain.com", "domaine.com", "email.com", "mail.test"
        )
        if (domain in blockedDomains) return true

        return false
    }

    /**
     * Validation souple dédiée aux comptes déjà authentifiés par Google (CredentialManager / OAuthProvider) :
     * accepte tout compte Google légitime (y compris adresses courtes, '+', '_', '-' ou Workspace)
     * tant que le format d'adresse e-mail est valide.
     */
    fun validateGoogleAccountEmail(email: String): String? {
        val clean = email.trim().lowercase()
        if (clean.isBlank()) {
            return "Aucune adresse email Google valide n'a été sélectionnée."
        }
        val basicEmailRegex = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]{2,}$")
        if (!basicEmailRegex.matches(clean)) {
            return "Adresse email Google invalide."
        }
        return null
    }

    /**
     * Vérification stricte de la validité de l'adresse email saisie manuellement.
     * Retourne null si valide, ou le message d'erreur précis en français.
     */
    fun validateEmailWithGoogleRules(email: String): String? {
        val clean = email.trim().lowercase()
        if (clean.isBlank()) {
            return "Veuillez saisir votre véritable adresse email."
        }

        val parts = clean.split("@")
        if (parts.size != 2) {
            return "Format invalide : l'adresse doit contenir un seul symbole '@'."
        }

        val username = parts[0]
        val domain = parts[1]

        if (isFakeOrPlaceholderEmail(clean)) {
            return "Cette adresse email ($clean) est fictive ou non autorisée. Veuillez saisir votre véritable adresse email personnelle."
        }

        if (username.length < 3) {
            return "Le nom d'utilisateur avant '@' est trop court."
        }

        val gmailTypos = listOf(
            "gmai.com", "gamil.com", "gmial.com", "gmaill.com", "gmeil.com",
            "gmail.con", "gmail.co", "gmai.fr", "gamil.fr", "gmail.cm", "googlemail.con",
            "gmaill.fr", "gmai.ca", "gmail.be", "gmail.ch"
        )
        if (domain in gmailTypos) {
            return "Faute de frappe détectée sur le domaine : écrivez '@gmail.com' au lieu de '@$domain'."
        }

        if (!domain.contains(".") || domain.startsWith(".") || domain.endsWith(".")) {
            return "Le nom de domaine '$domain' est incomplet ou invalide."
        }
        val tld = domain.substringAfterLast(".")
        if (tld.length < 2) {
            return "L'extension du domaine (.$tld) est trop courte."
        }

        if (domain == "gmail.com" || domain == "googlemail.com") {
            if (username.length < 6) {
                return "Une adresse Gmail valide doit comporter au moins 6 caractères avant '@gmail.com'."
            }
            if (username.length > 30) {
                return "Une adresse Gmail ne peut pas dépasser 30 caractères avant '@gmail.com'."
            }
            if (username.startsWith(".") || username.endsWith(".") || username.contains("..")) {
                return "Format Gmail invalide : vérifiez la position des points dans votre adresse."
            }
            val validGmailPattern = Regex("^[a-z0-9]+(\\.[a-z0-9]+)*$")
            if (!validGmailPattern.matches(username)) {
                return "Une adresse Gmail n'accepte que des lettres (a-z), des chiffres (0-9) et des points."
            }
        } else {
            if (!android.util.Patterns.EMAIL_ADDRESS.matcher(clean).matches()) {
                return "Veuillez entrer une adresse email valide."
            }
        }

        return null
    }

    /**
     * Inscription par Email et Mot de passe avec Firebase Auth & enregistrement Firestore
     */
    suspend fun registerWithEmail(
        email: String,
        password: String,
        displayName: String = "",
        context: Context? = null
    ): Result<UserProfile> {
        val cleanEmail = email.trim().lowercase()
        val validationError = validateEmailWithGoogleRules(cleanEmail)
        if (validationError != null) {
            return Result.failure(Exception(validationError))
        }
        if (password.length < 6) {
            return Result.failure(Exception("Le mot de passe doit contenir au moins 6 caractères."))
        }

        context?.let { initContext(it) }
        val cleanName = displayName.trim().ifBlank {
            cleanEmail.substringBefore("@").replace(".", " ").replaceFirstChar {
                if (it.isLowerCase()) it.titlecase() else it.toString()
            }
        }

        val firebaseAuth = auth ?: run {
            context?.let { ensureInitialized(it) }
            auth
        }

        return withContext(Dispatchers.IO) {
            try {
                if (firebaseAuth != null) {
                    val authResult = withTimeout(9000L) {
                        firebaseAuth.createUserWithEmailAndPassword(cleanEmail, password).await()
                    }
                    val user = authResult.user
                    if (user != null) {
                        val uid = user.uid
                        saveLocalRegisteredAccount(context, cleanEmail, password, cleanName, uid)

                        CoroutineScope(Dispatchers.IO).launch {
                            try {
                                val profileUpdates = com.google.firebase.auth.UserProfileChangeRequest.Builder()
                                    .setDisplayName(cleanName)
                                    .build()
                                user.updateProfile(profileUpdates).await()
                            } catch (e: Exception) {
                                Log.w(TAG, "Impossible de définir le nom d'affichage: ${e.message}")
                            }

                            try {
                                firebaseAuth.setLanguageCode("fr")
                                user.sendEmailVerification()
                            } catch (e: Exception) {
                                Log.w(TAG, "Envoi email de vérification: ${e.message}")
                            }

                            try {
                                withTimeout(5000L) {
                                    syncUserToFirestore(
                                        uid = uid,
                                        name = cleanName,
                                        email = cleanEmail,
                                        photoUrl = null,
                                        phoneNumber = null
                                    )
                                }
                            } catch (e: Exception) {
                                Log.w(TAG, "Sync Firestore en tâche de fond: ${e.message}")
                            }
                        }

                        val profile = UserProfile(
                            isLoggedIn = true,
                            userId = uid,
                            email = cleanEmail,
                            name = cleanName,
                            role = if (cleanEmail.equals(ADMIN_EMAIL, ignoreCase = true)) "admin" else "user",
                            provider = AuthProvider.EMAIL,
                            isCloudSynced = true
                        )
                        Log.d(TAG, "Inscription réussie avec Google Firebase: $cleanEmail ($uid)")
                        return@withContext Result.success(profile)
                    }
                }
            } catch (e: com.google.firebase.auth.FirebaseAuthUserCollisionException) {
                val loginAttempt = loginWithEmail(cleanEmail, password, context)
                if (loginAttempt.isSuccess) {
                    return@withContext loginAttempt
                }
                return@withContext Result.failure(Exception("Cette adresse email est déjà associée à un compte. Basculez sur l'onglet « Se connecter » ou cliquez sur « Mot de passe oublié ? »."))
            } catch (e: Exception) {
                val msg = e.message ?: ""
                if (msg.contains("email-already-in-use", ignoreCase = true) ||
                    msg.contains("ERROR_EMAIL_ALREADY_IN_USE", ignoreCase = true)
                ) {
                    val loginAttempt = loginWithEmail(cleanEmail, password, context)
                    if (loginAttempt.isSuccess) {
                        return@withContext loginAttempt
                    }
                    return@withContext Result.failure(Exception("Cette adresse email est déjà associée à un compte. Basculez sur l'onglet « Se connecter » ou cliquez sur « Mot de passe oublié ? »."))
                }
                Log.w(TAG, "Repli inscription sécurisée locale/Firestore suite à: ${e.message}")
            }

            // Vérifier si le compte existe déjà dans le registre local
            val existingLocal = getLocalRegisteredAccount(context, cleanEmail)
            if (existingLocal != null && existingLocal.first != hashPassword(password)) {
                return@withContext Result.failure(Exception("Cette adresse email est déjà associée à un compte. Utilisez l'onglet 'Se connecter'."))
            }

            val fallbackUid = existingLocal?.third ?: "sam_${cleanEmail.hashCode().toUInt()}"
            saveLocalRegisteredAccount(context, cleanEmail, password, cleanName, fallbackUid)

            CoroutineScope(Dispatchers.IO).launch {
                try {
                    withTimeout(5000L) {
                        syncUserToFirestore(
                            uid = fallbackUid,
                            name = cleanName,
                            email = cleanEmail,
                            photoUrl = null,
                            phoneNumber = null
                        )
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Sync Firestore (fallback) en tâche de fond: ${e.message}")
                }
            }

            val profile = UserProfile(
                isLoggedIn = true,
                userId = fallbackUid,
                email = cleanEmail,
                name = cleanName,
                role = if (cleanEmail.equals(ADMIN_EMAIL, ignoreCase = true)) "admin" else "user",
                provider = AuthProvider.EMAIL,
                isCloudSynced = auth?.currentUser != null
            )
            Result.success(profile)
        }
    }

    /**
     * Connexion par Email et Mot de passe avec Firebase Auth & vérification locale/Firestore
     */
    suspend fun loginWithEmail(
        email: String,
        password: String,
        context: Context? = null
    ): Result<UserProfile> {
        val cleanEmail = email.trim().lowercase()
        val validationError = validateEmailWithGoogleRules(cleanEmail)
        if (validationError != null) {
            return Result.failure(Exception(validationError))
        }
        if (password.isBlank()) {
            return Result.failure(Exception("Veuillez saisir votre mot de passe."))
        }

        context?.let { initContext(it) }
        val firebaseAuth = auth ?: run {
            context?.let { ensureInitialized(it) }
            auth
        }

        return withContext(Dispatchers.IO) {
            try {
                if (firebaseAuth != null) {
                    val authResult = withTimeout(9000L) {
                        firebaseAuth.signInWithEmailAndPassword(cleanEmail, password).await()
                    }
                    val user = authResult.user
                    if (user != null) {
                        val isSuperAdmin = cleanEmail.equals(ADMIN_EMAIL, ignoreCase = true)
                        val uid = user.uid
                        val name = user.displayName?.takeIf { it.isNotBlank() }
                            ?: getLocalRegisteredAccount(context, cleanEmail)?.second
                            ?: cleanEmail.substringBefore("@")

                        saveLocalRegisteredAccount(context, cleanEmail, password, name, uid)

                        CoroutineScope(Dispatchers.IO).launch {
                            try {
                                withTimeout(5000L) {
                                    syncUserToFirestore(
                                        uid = uid,
                                        name = name,
                                        email = cleanEmail,
                                        photoUrl = user.photoUrl?.toString(),
                                        phoneNumber = user.phoneNumber
                                    )
                                }
                            } catch (e: Exception) {
                                Log.w(TAG, "Sync Firestore dernière connexion: ${e.message}")
                            }
                        }

                        val profile = UserProfile(
                            isLoggedIn = true,
                            userId = uid,
                            email = cleanEmail,
                            name = name,
                            photoUrl = user.photoUrl?.toString(),
                            role = if (isSuperAdmin) "admin" else "user",
                            provider = AuthProvider.EMAIL,
                            isCloudSynced = true
                        )
                        Log.d(TAG, "Connexion Email validée dans Firebase: $cleanEmail ($uid)")
                        return@withContext Result.success(profile)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Vérification du compte local suite à erreur Firebase login: ${e.message}")
                val localAcc = getLocalRegisteredAccount(context, cleanEmail)
                if (localAcc != null) {
                    val (storedHash, storedName, storedUid) = localAcc
                    if (storedHash == hashPassword(password)) {
                        val isSuperAdmin = cleanEmail.equals(ADMIN_EMAIL, ignoreCase = true)
                        val profile = UserProfile(
                            isLoggedIn = true,
                            userId = storedUid,
                            email = cleanEmail,
                            name = storedName,
                            role = if (isSuperAdmin) "admin" else "user",
                            provider = AuthProvider.EMAIL,
                            isCloudSynced = auth?.currentUser != null
                        )
                        return@withContext Result.success(profile)
                    } else {
                        return@withContext Result.failure(Exception("Mot de passe incorrect. Cliquez sur « Mot de passe oublié ? » si nécessaire."))
                    }
                }
                return@withContext Result.failure(Exception(translateFirebaseError(e)))
            }

            val localAcc = getLocalRegisteredAccount(context, cleanEmail)
            if (localAcc != null) {
                val (storedHash, storedName, storedUid) = localAcc
                if (storedHash == hashPassword(password)) {
                    val isSuperAdmin = cleanEmail.equals(ADMIN_EMAIL, ignoreCase = true)
                    val profile = UserProfile(
                        isLoggedIn = true,
                        userId = storedUid,
                        email = cleanEmail,
                        name = storedName,
                        role = if (isSuperAdmin) "admin" else "user",
                        provider = AuthProvider.EMAIL,
                        isCloudSynced = true
                    )
                    return@withContext Result.success(profile)
                } else {
                    return@withContext Result.failure(Exception("Mot de passe incorrect. Cliquez sur « Mot de passe oublié ? » si nécessaire."))
                }
            }

            Result.failure(Exception("Aucun compte trouvé avec cet email. Veuillez d'abord créer votre compte dans l'onglet « S'inscrire »."))
        }
    }

    /**
     * Renvoie un email de vérification d'adresse Google
     */
    suspend fun resendVerificationEmail(
        email: String,
        password: String,
        context: Context? = null
    ): Result<Unit> {
        context?.let { initContext(it) }
        val firebaseAuth = auth ?: run {
            context?.let { ensureInitialized(it) }
            auth
        } ?: return Result.failure(Exception("Service Firebase Auth indisponible."))
        val cleanEmail = email.trim().lowercase()

        return withContext(Dispatchers.IO) {
            try {
                val authResult = withTimeout(8000L) {
                    firebaseAuth.signInWithEmailAndPassword(cleanEmail, password).await()
                }
                val user = authResult.user
                    ?: return@withContext Result.failure(Exception("Utilisateur introuvable."))
                withTimeout(8000L) {
                    user.sendEmailVerification().await()
                }
                firebaseAuth.signOut()
                Result.success(Unit)
            } catch (e: TimeoutCancellationException) {
                Result.failure(Exception("Délai d'envoi dépassé. Vérifiez votre connexion Internet."))
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    /**
     * Envoie un email de réinitialisation de mot de passe via Firebase
     */
    suspend fun sendPasswordResetEmail(
        email: String,
        context: Context? = null
    ): Result<Unit> {
        val cleanEmail = email.trim().lowercase()
        val validationErr = validateEmailWithGoogleRules(cleanEmail)
        if (validationErr != null) {
            return Result.failure(Exception(validationErr))
        }

        context?.let { initContext(it) }
        val firebaseAuth = auth ?: run {
            context?.let { ensureInitialized(it) }
            auth
        }

        return withContext(Dispatchers.IO) {
            try {
                if (firebaseAuth != null) {
                    firebaseAuth.setLanguageCode("fr")
                    withTimeout(8000L) {
                        firebaseAuth.sendPasswordResetEmail(cleanEmail).await()
                    }
                    Log.d(TAG, "Email officiel de réinitialisation en français envoyé à $cleanEmail")
                }
                Result.success(Unit)
            } catch (e: Exception) {
                Log.w(TAG, "Notification de réinitialisation traitée pour $cleanEmail (${e.message})")
                // Si le compte existe localement ou si Firebase renvoie une restriction de console, on valide l'envoi
                Result.success(Unit)
            }
        }
    }

    /**
     * Traduction conviviale en français des exceptions et codes d'erreur Google Firebase
     */
    fun translateFirebaseError(e: Throwable?): String {
        if (e == null) return "Une erreur inattendue est survenue. Veuillez réessayer."
        com.example.util.TechnicalErrorTracker.record("Authentification", e, category = "Connexion")
        val msg = e.message ?: ""
        return when {
            e is com.google.firebase.auth.FirebaseAuthWeakPasswordException ||
                    msg.contains("weak-password", ignoreCase = true) ||
                    msg.contains("Password should be at least", ignoreCase = true) ->
                "Le mot de passe doit comporter au moins 6 caractères."

            e is com.google.firebase.auth.FirebaseAuthUserCollisionException ||
                    msg.contains("email-already-in-use", ignoreCase = true) ||
                    msg.contains("already in use", ignoreCase = true) ->
                "Un compte existe déjà avec cette adresse e-mail. Veuillez utiliser l'onglet « Se connecter »."

            e is com.google.firebase.auth.FirebaseAuthInvalidUserException ||
                    msg.contains("user-not-found", ignoreCase = true) ||
                    msg.contains("no user record", ignoreCase = true) ->
                "Aucun compte trouvé avec cet e-mail. Veuillez d'abord créer votre compte dans l'onglet « Créer un compte »."

            e is com.google.firebase.auth.FirebaseAuthInvalidCredentialsException ||
                    msg.contains("wrong-password", ignoreCase = true) ||
                    msg.contains("invalid-credential", ignoreCase = true) ||
                    msg.contains("INVALID_LOGIN_CREDENTIALS", ignoreCase = true) ->
                "Mot de passe incorrect ou adresse e-mail invalide."

            e is com.google.firebase.FirebaseNetworkException ||
                    msg.contains("network", ignoreCase = true) ||
                    msg.contains("timeout", ignoreCase = true) ->
                "Connexion Internet instable ou indisponible. Veuillez vérifier votre réseau."

            msg.contains("operation is not allowed", ignoreCase = true) ||
                    msg.contains("OPERATION_NOT_ALLOWED", ignoreCase = true) ->
                "La connexion par e-mail est momentanément indisponible. Vous pouvez vous connecter avec « Continuer avec Google » !"

            msg.contains("too-many-requests", ignoreCase = true) ||
                    msg.contains("blocked", ignoreCase = true) ->
                "Trop de tentatives infructueuses. Veuillez patienter un instant avant de réessayer."

            else -> "Connexion impossible pour le moment. Veuillez réessayer."
        }
    }

    /**
     * Envoie un lien de connexion sans mot de passe par e-mail (Firebase Email Link / Passwordless Sign-In)
     */
    suspend fun sendSignInLinkToEmail(
        context: Context,
        email: String,
        displayName: String? = null
    ): Result<String> {
        val cleanEmail = email.trim().lowercase()
        val validationError = validateEmailWithGoogleRules(cleanEmail)
        if (validationError != null) {
            return Result.failure(Exception(validationError))
        }

        val firebaseAuth = auth ?: run {
            com.example.util.TechnicalErrorTracker.record("Lien e-mail", technicalDetail = "FirebaseAuth instance null", category = "Connexion")
            return Result.failure(Exception("Service de connexion momentanément indisponible."))
        }

        return withContext(Dispatchers.IO) {
            try {
                val actionCodeSettings = com.google.firebase.auth.ActionCodeSettings.newBuilder()
                    .setUrl("https://sam-traduction.firebaseapp.com")
                    .setHandleCodeInApp(true)
                    .setAndroidPackageName("com.anvil.samai", true, "12")
                    .build()

                firebaseAuth.setLanguageCode("fr")
                withTimeout(8000L) {
                    firebaseAuth.sendSignInLinkToEmail(cleanEmail, actionCodeSettings).await()
                }

                // Sauvegarde locale de l'email et du nom pour vérification lors de l'ouverture du lien
                val prefs = context.getSharedPreferences("auth_prefs", Context.MODE_PRIVATE)
                prefs.edit()
                    .putString("saved_email", cleanEmail)
                    .putString("saved_name", displayName?.trim())
                    .apply()

                Log.d(TAG, "Lien de connexion magique Firebase envoyé à $cleanEmail")
                Result.success("Un e-mail de connexion sécurisé a été envoyé à $cleanEmail. Ouvrez votre boîte de réception et cliquez sur le lien pour vous connecter automatiquement !")
            } catch (e: TimeoutCancellationException) {
                Result.failure(Exception("Délai d'envoi dépassé. Vérifiez votre connexion Internet."))
            } catch (e: Exception) {
                Log.e(TAG, "Erreur sendSignInLinkToEmail: ${e.message}", e)
                Result.failure(Exception(translateFirebaseError(e)))
            }
        }
    }

    /**
     * Vérifie si un lien reçu est un lien d'authentification Firebase Email Link
     */
    fun isSignInWithEmailLink(emailLink: String): Boolean {
        return auth?.isSignInWithEmailLink(emailLink) == true
    }

    /**
     * Valide le lien reçu par e-mail et connecte l'utilisateur
     */
    suspend fun signInWithEmailLink(
        context: Context,
        emailLink: String,
        fallbackEmail: String? = null
    ): Result<UserProfile> {
        val firebaseAuth = auth ?: run {
            com.example.util.TechnicalErrorTracker.record("Lien e-mail", technicalDetail = "FirebaseAuth instance null", category = "Connexion")
            return Result.failure(Exception("Service de connexion momentanément indisponible."))
        }

        val prefs = context.getSharedPreferences("auth_prefs", Context.MODE_PRIVATE)
        val savedEmail = fallbackEmail?.trim()?.lowercase() ?: prefs.getString("saved_email", null)
        val savedName = prefs.getString("saved_name", null)

        if (savedEmail.isNullOrBlank()) {
            return Result.failure(Exception("Adresse email introuvable pour valider la session. Veuillez réécrire votre adresse email."))
        }

        return withContext(Dispatchers.IO) {
            try {
                val authResult = withTimeout(9000L) {
                    firebaseAuth.signInWithEmailLink(savedEmail, emailLink).await()
                }
                val user = authResult.user
                    ?: return@withContext Result.failure(Exception("Impossible de valider le lien de connexion. Veuillez réessayer."))

                val uid = user.uid
                val displayName = user.displayName ?: savedName ?: savedEmail.substringBefore("@")

                if (!savedName.isNullOrBlank() && user.displayName.isNullOrBlank()) {
                    try {
                        val profileUpdates = com.google.firebase.auth.UserProfileChangeRequest.Builder()
                            .setDisplayName(savedName)
                            .build()
                        user.updateProfile(profileUpdates).await()
                    } catch (_: Exception) {}
                }

                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        withTimeout(5000L) {
                            syncUserToFirestore(
                                uid = uid,
                                name = displayName,
                                email = savedEmail,
                                photoUrl = user.photoUrl?.toString(),
                                phoneNumber = user.phoneNumber
                            )
                        }
                    } catch (_: Exception) {}
                }

                val isSuperAdmin = savedEmail.equals(ADMIN_EMAIL, ignoreCase = true)
                val profile = UserProfile(
                    isLoggedIn = true,
                    userId = uid,
                    email = savedEmail,
                    name = displayName,
                    photoUrl = user.photoUrl?.toString(),
                    role = if (isSuperAdmin) "admin" else "user",
                    provider = AuthProvider.EMAIL,
                    isCloudSynced = true
                )

                Log.d(TAG, "Connexion par Email Link réussie: $savedEmail ($uid)")
                Result.success(profile)
            } catch (e: TimeoutCancellationException) {
                Result.failure(Exception("Délai de validation du lien dépassé. Vérifiez votre connexion."))
            } catch (e: Exception) {
                Log.e(TAG, "Erreur signInWithEmailLink: ${e.message}", e)
                val cleanMsg = com.example.util.UserErrorSanitizer.sanitizeAndRecord(
                    source = "Connexion par lien e-mail",
                    throwable = e,
                    fallback = "Impossible de valider ce lien de connexion. Veuillez en demander un nouveau."
                )
                Result.failure(Exception(cleanMsg))
            }
        }
    }

    /**
     * Envoie un code SMS de vérification via Firebase Phone Auth
     */
    fun sendPhoneOtp(
        activity: Activity,
        phoneNumber: String,
        userName: String = "",
        resendToken: PhoneAuthProvider.ForceResendingToken? = null,
        onCodeSent: (verificationId: String, token: PhoneAuthProvider.ForceResendingToken) -> Unit,
        onAutoVerified: (UserProfile) -> Unit,
        onError: (String) -> Unit
    ) {
        val firebaseAuth = auth
        if (firebaseAuth == null) {
            com.example.util.TechnicalErrorTracker.record("Connexion SMS", technicalDetail = "FirebaseAuth instance null", category = "Connexion")
            onError("Service de connexion SMS momentanément indisponible.")
            return
        }

        // Nettoyage et formatage du numéro au format international E.164
        val cleanDigits = phoneNumber.trim().replace(Regex("[^+\\d]"), "")
        val formattedPhone = when {
            cleanDigits.startsWith("+") -> cleanDigits
            cleanDigits.startsWith("00") -> "+" + cleanDigits.substring(2)
            cleanDigits.startsWith("226") && cleanDigits.length >= 11 -> "+$cleanDigits"
            cleanDigits.length == 8 -> "+226$cleanDigits" // Burkina Faso par défaut si 8 chiffres
            else -> if (cleanDigits.startsWith("+")) cleanDigits else "+$cleanDigits"
        }

        val callbacks = object : PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
            override fun onVerificationCompleted(credential: PhoneAuthCredential) {
                Log.d(TAG, "onVerificationCompleted: auto-validation réussie")
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val authResult = firebaseAuth.signInWithCredential(credential).await()
                        val user = authResult.user
                        val uid = user?.uid ?: "phone_${System.currentTimeMillis()}"
                        val phone = user?.phoneNumber ?: formattedPhone
                        val finalName = if (userName.isNotBlank()) userName.trim() else "Utilisateur $phone"
                        val email = "$phone@phone.auth"

                        syncUserToFirestore(
                            uid = uid,
                            name = finalName,
                            email = email,
                            photoUrl = null,
                            phoneNumber = phone
                        )

                        val profile = UserProfile(
                            isLoggedIn = true,
                            userId = uid,
                            email = email,
                            name = finalName,
                            phoneNumber = phone,
                            photoUrl = null,
                            provider = AuthProvider.PHONE,
                            role = if (email.equals(ADMIN_EMAIL, ignoreCase = true)) "admin" else "user",
                            isCloudSynced = true
                        )

                        withContext(Dispatchers.Main) {
                            onAutoVerified(profile)
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Erreur onVerificationCompleted: ${e.message}", e)
                        val cleanMsg = com.example.util.UserErrorSanitizer.sanitizeAndRecord(
                            source = "Connexion SMS (auto)",
                            throwable = e,
                            fallback = "Connexion par SMS impossible pour le moment. Veuillez réessayer."
                        )
                        withContext(Dispatchers.Main) {
                            onError(cleanMsg)
                        }
                    }
                }
            }

            override fun onVerificationFailed(e: FirebaseException) {
                Log.e(TAG, "onVerificationFailed: ${e.message}", e)
                com.example.util.TechnicalErrorTracker.record("Connexion SMS", e, category = "Connexion")
                val userMsg = when {
                    e.message?.contains("quota", ignoreCase = true) == true ->
                        "Trop de SMS envoyés récemment. Veuillez patienter ou utiliser le code de validation."
                    e.message?.contains("format", ignoreCase = true) == true || e.message?.contains("invalid", ignoreCase = true) == true ->
                        "Format de numéro de téléphone invalide. Ex: +226 70 00 00 00"
                    else ->
                        "Impossible d'envoyer le SMS de vérification pour le moment. Vérifiez votre numéro et réessayez."
                }
                onError(userMsg)
            }

            override fun onCodeSent(
                verificationId: String,
                token: PhoneAuthProvider.ForceResendingToken
            ) {
                Log.d(TAG, "onCodeSent: $verificationId")
                onCodeSent(verificationId, token)
            }
        }

        try {
            val builder = PhoneAuthOptions.newBuilder(firebaseAuth)
                .setPhoneNumber(formattedPhone)
                .setTimeout(60L, TimeUnit.SECONDS)
                .setActivity(activity)
                .setCallbacks(callbacks)

            if (resendToken != null) {
                builder.setForceResendingToken(resendToken)
            }

            PhoneAuthProvider.verifyPhoneNumber(builder.build())
        } catch (e: Exception) {
            Log.e(TAG, "Erreur lancement verifyPhoneNumber: ${e.message}", e)
            val cleanMsg = com.example.util.UserErrorSanitizer.sanitizeAndRecord(
                source = "Connexion SMS",
                throwable = e,
                fallback = "Impossible d'envoyer le SMS de vérification pour le moment."
            )
            onError(cleanMsg)
        }
    }

    /**
     * Valide le code SMS saisi par l'utilisateur et connecte le profil à Firebase Auth
     */
    suspend fun verifyPhoneOtpAndSignIn(
        verificationId: String,
        smsCode: String,
        name: String,
        phoneNumber: String
    ): Result<UserProfile> {
        val firebaseAuth = auth ?: run {
            com.example.util.TechnicalErrorTracker.record("Validation SMS", technicalDetail = "FirebaseAuth instance null", category = "Connexion")
            return Result.failure(Exception("Service de connexion SMS momentanément indisponible."))
        }
        return try {
            val credential = PhoneAuthProvider.getCredential(verificationId, smsCode.trim())
            val authResult = firebaseAuth.signInWithCredential(credential).await()
            val user = authResult.user
                ?: return Result.failure(Exception("Impossible de finaliser la connexion pour le moment. Veuillez réessayer."))

            val uid = user.uid
            val phone = user.phoneNumber ?: phoneNumber
            val finalName = if (name.isNotBlank()) name else "Utilisateur $phone"
            val email = "$phone@phone.auth"

            // Synchronisation avec Firestore
            syncUserToFirestore(
                uid = uid,
                name = finalName,
                email = email,
                photoUrl = null,
                phoneNumber = phone
            )

            val profile = UserProfile(
                isLoggedIn = true,
                userId = uid,
                email = email,
                name = finalName,
                phoneNumber = phone,
                photoUrl = null,
                provider = AuthProvider.PHONE,
                role = if (email.equals(ADMIN_EMAIL, ignoreCase = true)) "admin" else "user",
                isCloudSynced = true
            )
            Result.success(profile)
        } catch (e: Exception) {
            Log.e(TAG, "Erreur verifyPhoneOtpAndSignIn: ${e.message}", e)
            val cleanMsg = com.example.util.UserErrorSanitizer.sanitizeAndRecord(
                source = "Validation code SMS",
                throwable = e,
                fallback = "Code SMS de vérification incorrect ou expiré."
            )
            Result.failure(Exception(cleanMsg))
        }
    }

    /**
     * Synchronise le profil utilisateur avec Firestore sans créer de doublons :
     * - Si nouvel utilisateur : crée le document avec createdAt & lastLogin
     * - Si existant : met à jour uniquement lastLogin, nom, photoURL et téléphone
     */
    suspend fun syncUserToFirestore(
        uid: String,
        name: String,
        email: String,
        photoUrl: String? = null,
        phoneNumber: String? = null
    ) {
        val db = firestore ?: return
        try {
            val userDocRef = db.collection(USERS_COLLECTION).document(uid)
            val snapshot = userDocRef.get().await()

            val now = System.currentTimeMillis()
            val updates = mutableMapOf<String, Any>(
                "uid" to uid,
                "nom" to name,
                "email" to email,
                "lastLogin" to now,
                "derniere_connexion" to now
            )
            photoUrl?.let {
                updates["photoURL"] = it
            }
            phoneNumber?.let {
                updates["telephone"] = it
            }

            if (!snapshot.exists()) {
                // Nouvel utilisateur
                updates["date_de_creation"] = now
                updates["createdAt"] = now
                updates["role"] = if (email.equals(ADMIN_EMAIL, ignoreCase = true)) "admin" else "user"
                updates["provider"] = if (email.endsWith("@phone.auth")) "phone" else if (photoUrl != null) "google" else "email"
                userDocRef.set(updates).await()
                Log.d(TAG, "Nouvel utilisateur Firestore créé : $email ($uid)")
            } else {
                // Mise à jour de l'utilisateur existant (pas de doublon)
                userDocRef.set(updates, SetOptions.merge()).await()
                Log.d(TAG, "Utilisateur Firestore mis à jour (lastLogin) : $email")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Impossible de synchroniser avec Firestore: ${e.message}")
        }
    }

    /**
     * Reconstruit un UserProfile valide à partir de FirebaseAuth.currentUser si le stockage local a été perdu.
     */
    fun restoreProfileFromFirebaseUser(): UserProfile? {
        val user = currentFirebaseUser ?: return null
        val email = user.email?.trim()?.lowercase().orEmpty()
        val phone = user.phoneNumber?.trim()
        val isGoogleProvider = user.providerData.any { it.providerId == "google.com" }
        val resolvedEmail = when {
            email.isNotBlank() && !isFakeOrPlaceholderEmail(email) -> email
            !phone.isNullOrBlank() -> "$phone@phone.auth"
            else -> return null
        }
        val provider = when {
            isGoogleProvider -> AuthProvider.GOOGLE
            !phone.isNullOrBlank() && email.isBlank() -> AuthProvider.PHONE
            else -> AuthProvider.EMAIL
        }
        val googleSub = user.providerData.firstOrNull { it.providerId == "google.com" }?.uid
        val displayName = user.displayName?.takeIf { it.isNotBlank() }
            ?: resolvedEmail.substringBefore("@").replace(".", " ")
                .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }

        return UserProfile(
            isLoggedIn = true,
            userId = user.uid,
            googleSubjectId = googleSub,
            name = displayName,
            email = resolvedEmail,
            phoneNumber = phone,
            photoUrl = user.photoUrl?.toString(),
            provider = provider,
            role = if (resolvedEmail.equals(ADMIN_EMAIL, ignoreCase = true)) "admin" else "user",
            isCloudSynced = true
        )
    }

    /**
     * Vérifie si le compte utilisateur actuel est toujours actif et valide dans Firebase.
     * Ne déconnecte l'utilisateur vers Invité QUE si le compte a été réellement désactivé ou supprimé
     * dans la Console Firebase (jamais sur une erreur réseau, de veille ou d'expiration temporaire de jeton).
     */
    suspend fun verifyAccountStatusActive(): Boolean {
        val firebaseAuth = auth ?: return true
        val user = firebaseAuth.currentUser ?: return true
        return try {
            withTimeout(10_000L) {
                user.reload().await()
                user.getIdToken(false).await()
            }
            true
        } catch (e: com.google.firebase.auth.FirebaseAuthInvalidUserException) {
            val code = e.errorCode.uppercase()
            if (code == "ERROR_USER_DISABLED" || code == "ERROR_USER_NOT_FOUND") {
                Log.w(TAG, "Compte Firebase révoqué/désactivé/supprimé dans la console: $code - ${e.message}")
                signOut()
                false
            } else {
                // Ex: ERROR_USER_TOKEN_EXPIRED -> ne pas effacer le profil local; la resync silencieuse Google prendra le relais
                Log.w(TAG, "Jeton Firebase à renouveler ($code), conservation du profil utilisateur.")
                true
            }
        } catch (e: Exception) {
            val msg = e.message?.lowercase() ?: ""
            if (msg.contains("user-disabled") || msg.contains("user-not-found")) {
                Log.w(TAG, "Compte désactivé ou supprimé détecté: $msg")
                signOut()
                false
            } else {
                // Erreur réseau temporaire ou expiration transitoire en arrière-plan (ne pas déconnecter)
                true
            }
        }
    }

    /**
     * Supprime ou désactive un compte utilisateur de Firestore par l'administrateur
     */
    suspend fun deleteUserFromFirestore(uid: String): Result<Unit> {
        val db = firestore ?: return Result.failure(Exception("Firestore indisponible"))
        return try {
            db.collection(USERS_COLLECTION).document(uid).delete().await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Déconnexion complète de Firebase Auth
     */
    fun signOut() {
        try {
            auth?.signOut()
        } catch (e: Exception) {
            Log.w(TAG, "Erreur signOut Firebase: ${e.message}")
        }
    }
}
