package com.example.data.remote

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.example.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

data class RemoteAnnouncement(
    val actif: Boolean = false,
    val id: Int = 0,
    val titre: String = "Information Sam AI",
    val message: String = "",
    val texteBouton: String = "Compris",
    val lien: String = ""
)

/**
 * Gère les annonces globales à distance via un serveur HTTPS gratuit (ex. Cloudflare Workers)
 * ou repli sur GitHub Pages, sans passer par Firebase.
 * Lit le JSON au démarrage avec anti-cache (?t=timestamp), vérifie les conditions
 * localement via SharedPreferences, et absorbe toute erreur silencieusement.
 */
object RemoteAnnouncementManager {

    private const val TAG = "RemoteAnnouncement"

    const val DEFAULT_FALLBACK_URL =
        "https://sam-annonce.samsamai469.workers.dev"

    const val GITHUB_OWNER = "samsamai469-web"
    const val GITHUB_REPO = "oumoulkoulsoumsawadogo67-collab"
    const val GITHUB_FILE_PATH = "annonce.json"
    const val GITHUB_API_CONTENTS_URL =
        "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/contents/$GITHUB_FILE_PATH"

    private const val PREFS_NAME = "sam_remote_announcement_prefs"
    private const val KEY_LAST_SEEN_ID = "last_seen_announcement_id"
    private const val KEY_LAST_NOTIFIED_ID = "last_notified_announcement_id"

    private const val ADMIN_SERVER_PREFS = "sam_admin_server_prefs"
    private const val ADMIN_SERVER_FALLBACK_PREFS = "sam_admin_server_fb"
    private const val KEY_SERVER_URL = "free_server_url"
    private const val KEY_SERVER_SECRET = "free_server_admin_secret"
    private const val KEY_GITHUB_PAT = "github_pat_token"

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .cache(null)
            .build()
    }

    private fun isUsableHttpsUrl(url: String?): Boolean {
        val clean = url?.trim().orEmpty()
        return clean.startsWith("https://", ignoreCase = true) &&
            !clean.contains("MY_ANNOUNCEMENT_SERVER_URL", ignoreCase = true)
    }

    fun getConfiguredBuildUrl(): String {
        return try {
            BuildConfig.ENV_ANNOUNCEMENT_URL.trim().takeIf { isUsableHttpsUrl(it) }.orEmpty()
        } catch (_: Throwable) {
            ""
        }
    }

    fun getAnnouncementReadUrl(context: Context? = null): String {
        val buildUrl = getConfiguredBuildUrl()
        if (buildUrl.isNotBlank()) return buildUrl
        if (context != null) {
            val localUrl = getSavedServerUrl(context)
            if (isUsableHttpsUrl(localUrl)) return localUrl
        }
        return DEFAULT_FALLBACK_URL
    }

    fun getLastSeenId(context: Context): Int {
        return try {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_LAST_SEEN_ID, 0)
        } catch (_: Throwable) {
            0
        }
    }

    fun saveLastSeenId(context: Context, id: Int) {
        try {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_LAST_SEEN_ID, id)
                .apply()
        } catch (_: Throwable) {
        }
    }

    fun getLastNotifiedId(context: Context): Int {
        return try {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_LAST_NOTIFIED_ID, 0)
        } catch (_: Throwable) {
            0
        }
    }

    fun saveLastNotifiedId(context: Context, id: Int) {
        try {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_LAST_NOTIFIED_ID, id)
                .apply()
        } catch (_: Throwable) {
        }
    }

    fun parseAnnouncementJson(rawJson: String): RemoteAnnouncement? {
        return try {
            val trimmed = rawJson.trim()
            if (trimmed.isEmpty()) return null
            val json = JSONObject(trimmed)
            val actif = json.optBoolean("actif", false)
            val id = json.optInt("id", 0)
            val titre = json.optString("titre", "").trim().ifBlank { "Information Sam AI" }
            val message = json.optString("message", "").trim()
            val texteBouton = json.optString("texte_bouton", "").trim().ifBlank { "Compris" }
            val lien = json.optString("lien", "").trim()

            RemoteAnnouncement(
                actif = actif,
                id = id,
                titre = titre,
                message = message,
                texteBouton = texteBouton,
                lien = lien
            )
        } catch (t: Throwable) {
            Log.d(TAG, "JSON annonce invalide ignoré silencieusement: ${t.message}")
            null
        }
    }

    fun shouldShowAnnouncement(context: Context, announcement: RemoteAnnouncement): Boolean {
        val lastSeenId = getLastSeenId(context)
        return announcement.actif &&
            announcement.id > lastSeenId &&
            announcement.message.isNotBlank()
    }

    fun shouldNotifyInBackground(context: Context, announcement: RemoteAnnouncement): Boolean {
        val lastSeenId = getLastSeenId(context)
        val lastNotifiedId = getLastNotifiedId(context)
        return announcement.actif &&
            announcement.id > lastSeenId &&
            announcement.id > lastNotifiedId &&
            announcement.message.isNotBlank()
    }

    /**
     * Télécharge l'annonce depuis le serveur avec anti-cache (?t=timestamp).
     * Retourne l'annonce uniquement si les 3 conditions sont remplies :
     * 1. actif == true
     * 2. id > dernier id enregistré localement
     * 3. message non vide
     * Toutes les erreurs réseau/parsing sont absorbées silencieusement.
     */
    suspend fun fetchAnnouncementForDisplay(context: Context): RemoteAnnouncement? {
        return try {
            val url = getAnnouncementReadUrl(context)
            val announcement = fetchLatestAnnouncement(url) ?: return null
            if (shouldShowAnnouncement(context, announcement)) {
                announcement
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun fetchAnnouncementForNotification(context: Context): RemoteAnnouncement? {
        return try {
            val url = getAnnouncementReadUrl(context)
            val announcement = fetchLatestAnnouncement(url) ?: return null
            if (shouldNotifyInBackground(context, announcement)) {
                announcement
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun fetchLatestAnnouncement(
        customUrl: String = getAnnouncementReadUrl(null)
    ): RemoteAnnouncement? = withContext(Dispatchers.IO) {
        try {
            val baseUrl = customUrl.trim().ifBlank { DEFAULT_FALLBACK_URL }
            val separator = if (baseUrl.contains("?")) "&" else "?"
            val urlWithNoCache = "${baseUrl}${separator}t=${System.currentTimeMillis()}"
            val request = Request.Builder()
                .url(urlWithNoCache)
                .get()
                .cacheControl(CacheControl.FORCE_NETWORK)
                .header("Cache-Control", "no-cache, no-store, must-revalidate")
                .header("Pragma", "no-cache")
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext null
                }
                val body = response.body?.string() ?: return@withContext null
                parseAnnouncementJson(body)
            }
        } catch (t: Throwable) {
            Log.d(TAG, "Récupération annonce ignorée silencieusement: ${t.message}")
            null
        }
    }

    fun openExternalLinkSafely(context: Context, rawUrl: String) {
        try {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) return
            val normalizedUrl = if (
                trimmed.startsWith("https://", ignoreCase = true) ||
                trimmed.startsWith("http://", ignoreCase = true)
            ) {
                trimmed
            } else {
                "https://$trimmed"
            }
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(normalizedUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Throwable) {
        }
    }

    fun buildFormattedJson(announcement: RemoteAnnouncement): String {
        val json = JSONObject().apply {
            put("actif", announcement.actif)
            put("id", announcement.id)
            put("titre", announcement.titre.trim())
            put("message", announcement.message.trim())
            put("texte_bouton", announcement.texteBouton.trim().ifBlank { "Compris" })
            put("lien", announcement.lien.trim())
        }
        return json.toString(2)
    }

    private fun getAdminPrefs(context: Context) = try {
        val appCtx = context.applicationContext
        val masterKey = MasterKey.Builder(appCtx)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appCtx,
            ADMIN_SERVER_PREFS,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    } catch (_: Throwable) {
        context.applicationContext.getSharedPreferences(ADMIN_SERVER_FALLBACK_PREFS, Context.MODE_PRIVATE)
    }

    fun saveServerConfig(context: Context, serverUrl: String, adminSecret: String) {
        try {
            getAdminPrefs(context)
                .edit()
                .putString(KEY_SERVER_URL, serverUrl.trim())
                .putString(KEY_SERVER_SECRET, adminSecret.trim())
                .apply()
        } catch (_: Throwable) {
        }
    }

    fun getSavedServerUrl(context: Context): String {
        return try {
            getAdminPrefs(context).getString(KEY_SERVER_URL, "")?.trim().orEmpty()
        } catch (_: Throwable) {
            ""
        }
    }

    fun getSavedServerSecret(context: Context): String {
        return try {
            getAdminPrefs(context).getString(KEY_SERVER_SECRET, "")?.trim().orEmpty()
        } catch (_: Throwable) {
            ""
        }
    }

    fun clearServerConfig(context: Context) {
        try {
            getAdminPrefs(context)
                .edit()
                .remove(KEY_SERVER_URL)
                .remove(KEY_SERVER_SECRET)
                .apply()
        } catch (_: Throwable) {
        }
    }

    fun saveGitHubToken(context: Context, token: String) {
        try {
            getAdminPrefs(context)
                .edit()
                .putString(KEY_GITHUB_PAT, token.trim())
                .apply()
        } catch (_: Throwable) {
        }
    }

    fun getGitHubToken(context: Context): String {
        return try {
            getAdminPrefs(context).getString(KEY_GITHUB_PAT, "")?.trim().orEmpty()
        } catch (_: Throwable) {
            ""
        }
    }

    /**
     * Publie directement l'annonce sur votre serveur gratuit (Cloudflare Worker / API HTTPS)
     * depuis la page Admin uniquement (sans passer par GitHub ni Firebase).
     */
    suspend fun publishAnnouncementToFreeServer(
        serverUrl: String,
        adminSecret: String,
        announcement: RemoteAnnouncement
    ): Result<RemoteAnnouncement> = withContext(Dispatchers.IO) {
        val cleanUrl = serverUrl.trim().trimEnd('/')
        val cleanSecret = adminSecret.trim()
        if (!cleanUrl.startsWith("https://", ignoreCase = true)) {
            return@withContext Result.failure(
                IllegalArgumentException("Veuillez entrer l'adresse HTTPS de votre serveur gratuit (ex : https://sam-annonce.xxx.workers.dev).")
            )
        }
        if (cleanSecret.isBlank()) {
            return@withContext Result.failure(
                IllegalArgumentException("Veuillez entrer le mot de passe serveur (ADMIN_SECRET).")
            )
        }
        if (announcement.id <= 0) {
            return@withContext Result.failure(
                IllegalArgumentException("L'identifiant (id) doit être supérieur à 0.")
            )
        }
        if (announcement.titre.isBlank()) {
            return@withContext Result.failure(
                IllegalArgumentException("Veuillez saisir un titre.")
            )
        }
        if (announcement.message.isBlank()) {
            return@withContext Result.failure(
                IllegalArgumentException("Veuillez saisir un message.")
            )
        }

        try {
            val payload = buildFormattedJson(announcement)
            val request = Request.Builder()
                .url(cleanUrl)
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("Authorization", "Bearer $cleanSecret")
                .header("Content-Type", "application/json")
                .build()

            httpClient.newCall(request).execute().use { response ->
                when {
                    response.isSuccessful -> Result.success(announcement)
                    response.code == 401 || response.code == 403 -> Result.failure(
                        IllegalStateException("Mot de passe serveur refusé (ADMIN_SECRET incorrect).")
                    )
                    response.code == 404 -> Result.failure(
                        IllegalStateException("Adresse du serveur introuvable (404). Vérifiez l'URL du Worker.")
                    )
                    else -> Result.failure(
                        IllegalStateException("Le serveur a refusé l'envoi (code ${response.code}).")
                    )
                }
            }
        } catch (t: Throwable) {
            Result.failure(
                IllegalStateException("Connexion au serveur impossible. Vérifiez votre connexion Internet et l'URL.", t)
            )
        }
    }

    /**
     * Option de secours GitHub si l'administrateur souhaite aussi publier sur GitHub.
     */
    suspend fun publishAnnouncementToGitHub(
        token: String,
        announcement: RemoteAnnouncement
    ): Result<RemoteAnnouncement> = withContext(Dispatchers.IO) {
        val cleanToken = token.trim()
        if (cleanToken.isBlank()) {
            return@withContext Result.failure(
                IllegalArgumentException("Jeton GitHub requis pour cette option.")
            )
        }
        try {
            var currentSha: String? = null
            val getReq = Request.Builder()
                .url("$GITHUB_API_CONTENTS_URL?t=${System.currentTimeMillis()}")
                .get()
                .header("Authorization", "Bearer $cleanToken")
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .build()
            httpClient.newCall(getReq).execute().use { resp ->
                if (resp.code == 200) {
                    val obj = JSONObject(resp.body?.string().orEmpty())
                    currentSha = obj.optString("sha", "").takeIf { it.isNotBlank() }
                } else if (resp.code == 401 || resp.code == 403) {
                    return@withContext Result.failure(IllegalStateException("Jeton GitHub refusé."))
                }
            }
            val formattedJson = buildFormattedJson(announcement) + "\n"
            val encodedContent = Base64.encodeToString(formattedJson.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
            val putPayload = JSONObject().apply {
                put("message", "Mise à jour annonce #${announcement.id} depuis Sam AI Admin")
                put("content", encodedContent)
                if (!currentSha.isNullOrBlank()) put("sha", currentSha)
            }
            val putReq = Request.Builder()
                .url(GITHUB_API_CONTENTS_URL)
                .put(putPayload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("Authorization", "Bearer $cleanToken")
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .build()
            httpClient.newCall(putReq).execute().use { putResp ->
                if (putResp.isSuccessful) Result.success(announcement)
                else Result.failure(IllegalStateException("Échec publication GitHub (code ${putResp.code})."))
            }
        } catch (t: Throwable) {
            Result.failure(IllegalStateException("Connexion impossible.", t))
        }
    }
}
