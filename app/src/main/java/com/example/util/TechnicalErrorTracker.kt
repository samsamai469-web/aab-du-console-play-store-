package com.example.util

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeoutException

data class TechnicalErrorRecord(
    val id: String = UUID.randomUUID().toString(),
    val timestamp: Long = System.currentTimeMillis(),
    val source: String,
    val category: String,
    val errorType: String,
    val httpCode: Int? = null,
    val technicalMessage: String,
    val stackSummary: String = ""
)

/**
 * Enregistre en interne toutes les erreurs techniques de l'application (pour l'espace développeur/admin)
 * tout en garantissant que l'utilisateur final ne voie jamais de message technique ni de mention
 * d'administrateur.
 */
object TechnicalErrorTracker {

    private const val TAG = "TechnicalErrorTracker"
    private const val PREFS_NAME = "sam_technical_errors_store"
    private const val KEY_ERRORS_JSON = "technical_errors_v1"
    private const val MAX_RECORDS = 120
    private const val DEDUPE_WINDOW_MS = 3_000L

    @Volatile
    private var prefs: SharedPreferences? = null

    private val lock = Any()
    private val _errors = MutableStateFlow<List<TechnicalErrorRecord>>(emptyList())
    val errors: StateFlow<List<TechnicalErrorRecord>> = _errors.asStateFlow()

    @Volatile
    private var uncaughtInstalled = false

    fun init(context: Context) {
        val appContext = context.applicationContext
        synchronized(lock) {
            if (prefs == null) {
                prefs = try {
                    appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                } catch (_: Throwable) {
                    null
                }
                loadFromPrefsLocked()
            }
        }
        installUncaughtCrashRecorder()
    }

    private fun installUncaughtCrashRecorder() {
        if (uncaughtInstalled) return
        uncaughtInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                record(
                    source = "Crash Application (${thread.name})",
                    throwable = throwable,
                    technicalDetail = "Exception fatale non interceptée",
                    category = "Système"
                )
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun record(
        source: String,
        throwable: Throwable? = null,
        technicalDetail: String? = null,
        httpCode: Int? = null,
        category: String? = null
    ) {
        val cleanSource = source.trim().ifBlank { "Application" }
        val resolvedCategory = category?.trim()?.takeIf { it.isNotBlank() }
            ?: inferCategory(cleanSource, throwable)

        val causeChain = if (throwable != null) {
            generateSequence(throwable) { it.cause }.take(8).toList()
        } else {
            emptyList()
        }

        val errorType = throwable?.let { it::class.java.simpleName.ifBlank { "Throwable" } }
            ?: if (httpCode != null) "HTTP_$httpCode" else "TechnicalNotice"

        val chainDetails = causeChain.mapNotNull { t ->
            val msg = t.message?.replace(Regex("\\s+"), " ")?.trim()
            if (msg.isNullOrBlank()) t::class.java.simpleName else "${t::class.java.simpleName}: $msg"
        }.distinct().joinToString(" -> ")

        val rawMessage = buildString {
            if (!technicalDetail.isNullOrBlank()) {
                append(technicalDetail.replace(Regex("\\s+"), " ").trim())
            }
            if (chainDetails.isNotBlank()) {
                if (isNotEmpty()) append(" | ")
                append(chainDetails)
            }
        }.ifBlank { "Erreur technique sans détail ($errorType)" }.take(1000)

        val stackSummary = throwable?.let { t ->
            t.stackTrace
                .filter { frame ->
                    frame.className.startsWith("com.example") || frame.lineNumber > 0
                }
                .take(6)
                .joinToString("\n") { frame ->
                    "at ${frame.className}.${frame.methodName}(${frame.fileName ?: "?"}:${frame.lineNumber})"
                }
        }.orEmpty()

        val now = System.currentTimeMillis()
        val entry = TechnicalErrorRecord(
            id = "${now}_${UUID.randomUUID().toString().take(8)}",
            timestamp = now,
            source = cleanSource,
            category = resolvedCategory,
            errorType = errorType,
            httpCode = httpCode,
            technicalMessage = rawMessage,
            stackSummary = stackSummary
        )

        synchronized(lock) {
            val current = _errors.value
            val duplicateRecent = current.firstOrNull()?.let { latest ->
                latest.source == entry.source &&
                    latest.errorType == entry.errorType &&
                    latest.technicalMessage == entry.technicalMessage &&
                    (now - latest.timestamp) <= DEDUPE_WINDOW_MS
            } ?: false
            if (duplicateRecent) return

            val updated = (listOf(entry) + current).take(MAX_RECORDS)
            _errors.value = updated
            saveToPrefsLocked(updated)
        }
    }

    fun clearAll() {
        synchronized(lock) {
            _errors.value = emptyList()
            try {
                prefs?.edit()?.remove(KEY_ERRORS_JSON)?.apply()
            } catch (_: Throwable) {}
        }
    }

    fun exportFormattedReport(): String {
        val list = _errors.value
        if (list.isEmpty()) return "Aucune erreur technique enregistrée."
        val sdf = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.FRENCH)
        return list.joinToString("\n\n----------------------------------------\n\n") { item ->
            buildString {
                append("[${sdf.format(Date(item.timestamp))}] ${item.category} • ${item.source}\n")
                append("Type : ${item.errorType}")
                if (item.httpCode != null) append(" (HTTP ${item.httpCode})")
                append("\nDétail : ${item.technicalMessage}")
                if (item.stackSummary.isNotBlank()) {
                    append("\nTrace :\n${item.stackSummary}")
                }
            }
        }
    }

    private fun inferCategory(source: String, throwable: Throwable?): String {
        val s = source.lowercase(Locale.ROOT)
        return when {
            s.contains("vocal") || s.contains("voix") || s.contains("micro") || s.contains("dictée") || s.contains("tts") -> "IA & Voix"
            s.contains("traduction") || s.contains("image") || s.contains("ocr") || s.contains("conversation") -> "Traduction"
            s.contains("connexion") || s.contains("auth") || s.contains("google") || s.contains("compte") || s.contains("otp") || s.contains("profil") -> "Connexion"
            throwable is UnknownHostException || throwable is ConnectException || throwable is NoRouteToHostException || throwable is SocketTimeoutException || throwable is IOException || s.contains("actualit") || s.contains("réseau") -> "Réseau"
            else -> "Système"
        }
    }

    private fun loadFromPrefsLocked() {
        val raw = try {
            prefs?.getString(KEY_ERRORS_JSON, null)
        } catch (_: Throwable) {
            null
        } ?: return
        try {
            val arr = JSONArray(raw)
            val loaded = ArrayList<TechnicalErrorRecord>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                loaded.add(
                    TechnicalErrorRecord(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        timestamp = obj.optLong("timestamp", System.currentTimeMillis()),
                        source = obj.optString("source", "Application"),
                        category = obj.optString("category", "Système"),
                        errorType = obj.optString("errorType", "Error"),
                        httpCode = if (obj.has("httpCode") && !obj.isNull("httpCode")) obj.optInt("httpCode") else null,
                        technicalMessage = obj.optString("technicalMessage", ""),
                        stackSummary = obj.optString("stackSummary", "")
                    )
                )
            }
            _errors.value = loaded.take(MAX_RECORDS)
        } catch (e: Throwable) {
            Log.w(TAG, "Reset unreadable technical error log: ${e.message}")
        }
    }

    private fun saveToPrefsLocked(list: List<TechnicalErrorRecord>) {
        val sp = prefs ?: return
        try {
            val arr = JSONArray()
            for (item in list) {
                val obj = JSONObject().apply {
                    put("id", item.id)
                    put("timestamp", item.timestamp)
                    put("source", item.source)
                    put("category", item.category)
                    put("errorType", item.errorType)
                    if (item.httpCode != null) put("httpCode", item.httpCode)
                    put("technicalMessage", item.technicalMessage)
                    put("stackSummary", item.stackSummary)
                }
                arr.put(obj)
            }
            sp.edit().putString(KEY_ERRORS_JSON, arr.toString()).commit()
        } catch (_: Throwable) {
        }
    }
}

/**
 * Filtre strict garantissant qu'aucun détail technique, code serveur ou mention d'administrateur
 * n'apparaisse jamais sur l'interface utilisateur.
 */
object UserErrorSanitizer {

    private val TECHNICAL_OR_ADMIN_SUBSTRINGS = listOf(
        "clé api",
        "api_key",
        "api key",
        "google cloud",
        "ai studio",
        "google-services",
        "client_type",
        "code 40",
        "code 50",
        "unable to resolve",
        "failed to connect",
        "network is unreachable",
        "permission_denied",
        "resource_exhausted",
        "servicedisabled",
        "operation_not_allowed",
        "app-not-authorized",
        "invalid_login_credentials",
        "activity introuvable",
        "sign-in method"
    )

    private val TECHNICAL_OR_ADMIN_WORD_REGEX = Regex(
        "\\b(api|gemini|firebase|firestore|secrets|sha-1|sha1|websocket|http|401|403|404|429|500|503|28433|exception|throwable|ioexception|socket|unknownhost|credential|console|stack|json|administrateur|administrateurs|admin|créateur)\\b",
        RegexOption.IGNORE_CASE
    )

    fun sanitizeUserMessage(
        rawMessage: String?,
        fallback: String = "Une erreur temporaire est survenue. Veuillez réessayer.",
        throwable: Throwable? = null
    ): String {
        val clean = rawMessage?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        val combined = buildString {
            append(clean.lowercase(Locale.ROOT))
            if (throwable != null) {
                append(" ")
                append(throwable::class.java.simpleName.lowercase(Locale.ROOT))
                append(" ")
                append(throwable.message.orEmpty().lowercase(Locale.ROOT))
            }
        }

        if (clean.isBlank()) {
            return mapThrowableFallback(throwable, fallback)
        }

        val containsTechnicalOrAdmin = TECHNICAL_OR_ADMIN_SUBSTRINGS.any { marker ->
            combined.contains(marker)
        } || TECHNICAL_OR_ADMIN_WORD_REGEX.containsMatchIn(combined) || looksLikeEnglishTechnicalError(clean)

        if (!containsTechnicalOrAdmin) {
            return clean
        }

        return when {
            combined.contains("aucune parole") -> "Aucune parole détectée. Parlez puis réessayez."
            combined.contains("haut-parleur actif") -> "Haut-parleur actif"
            combined.contains("micro") || combined.contains("audio") ->
                "Impossible d'accéder au microphone pour le moment."
            combined.contains("network") ||
                combined.contains("réseau") ||
                combined.contains("connexion") ||
                combined.contains("internet") ||
                combined.contains("unknownhost") ||
                combined.contains("resolve host") ||
                combined.contains("failed to connect") ||
                throwable is UnknownHostException ||
                throwable is ConnectException ||
                throwable is NoRouteToHostException ->
                "Connexion Internet instable ou indisponible. Vérifiez votre réseau et réessayez."
            combined.contains("timeout") ||
                combined.contains("timed out") ||
                combined.contains("délai") ||
                throwable is SocketTimeoutException ||
                throwable is TimeoutException ->
                "L'opération prend plus de temps que prévu. Veuillez réessayer dans un instant."
            combined.contains("429") ||
                combined.contains("503") ||
                combined.contains("500") ||
                combined.contains("quota") ||
                combined.contains("resource_exhausted") ||
                combined.contains("overloaded") ||
                combined.contains("high demand") ->
                "Service momentanément très sollicité. Veuillez patienter quelques instants puis réessayer."
            combined.contains("safety") ||
                combined.contains("blocked") ||
                combined.contains("prohibited") ->
                "Ce message n'a pas pu être traité. Essayez de le reformuler."
            else -> mapThrowableFallback(throwable, fallback)
        }
    }

    fun sanitizeAndRecord(
        source: String,
        throwable: Throwable? = null,
        rawMessage: String? = null,
        fallback: String = "Une erreur temporaire est survenue. Veuillez réessayer.",
        httpCode: Int? = null
    ): String {
        TechnicalErrorTracker.record(
            source = source,
            throwable = throwable,
            technicalDetail = rawMessage ?: throwable?.message,
            httpCode = httpCode
        )
        return sanitizeUserMessage(rawMessage = rawMessage, fallback = fallback, throwable = throwable)
    }

    private fun mapThrowableFallback(throwable: Throwable?, fallback: String): String {
        if (throwable == null) return fallback
        return when (throwable) {
            is UnknownHostException,
            is ConnectException,
            is NoRouteToHostException ->
                "Connexion Internet instable ou indisponible. Vérifiez votre réseau et réessayez."
            is SocketTimeoutException,
            is TimeoutException,
            is kotlinx.coroutines.TimeoutCancellationException ->
                "L'opération prend plus de temps que prévu. Veuillez réessayer dans un instant."
            else -> fallback
        }
    }

    private fun looksLikeEnglishTechnicalError(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        val englishSignals = listOf(
            "failed to",
            "unable to",
            "invalid ",
            "permission denied",
            "not found",
            "unauthorized",
            "forbidden",
            "bad request",
            "internal error",
            "service unavailable",
            "null pointer",
            "illegal state",
            "illegal argument",
            "timed out",
            "cannot ",
            "error:"
        )
        return englishSignals.any { lower.contains(it) }
    }
}
