package com.example.data.local

import android.content.Context
import android.content.SharedPreferences
import com.example.BuildConfig
import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class ApiKeySource {
    SYSTEM_ENV,
    USER_CUSTOM,
    NONE
}

class ApiKeyManager(context: Context) {
    private val appContext: Context = context.applicationContext
    private val prefs: SharedPreferences = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _geminiKeyFlow = MutableStateFlow(getActiveGeminiApiKey())
    val geminiKeyFlow: StateFlow<String> = _geminiKeyFlow.asStateFlow()

    private val _geminiLiveKeyFlow = MutableStateFlow(getActiveGeminiLiveApiKey())
    val geminiLiveKeyFlow: StateFlow<String> = _geminiLiveKeyFlow.asStateFlow()

    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    init {
        preloadServerConfig(appContext)
    }

    fun getActiveGeminiApiKey(): String {
        val candidates = getOrderedGeminiCandidateKeys(context = appContext)
        return candidates.firstOrNull().orEmpty()
    }

    fun getGeminiApiKeyPool(): List<String> {
        return resolveGeminiApiKeyPool(appContext)
    }

    fun getGeminiKeyPoolCount(): Int {
        return resolveGeminiApiKeyPool(appContext).size
    }

    fun isGeminiConfigured(): Boolean {
        return getActiveGeminiApiKey().isNotBlank()
    }

    fun getGeminiKeySource(): ApiKeySource {
        val customKey = prefs.getString(KEY_CUSTOM_GEMINI_API_KEY, null)?.trim()
        val hasCustomBackup = getSavedCustomGeminiBackupKeys().isNotEmpty()
        return when {
            (!customKey.isNullOrBlank() && customKey != "MY_GEMINI_API_KEY") || hasCustomBackup -> ApiKeySource.USER_CUSTOM
            readBuildConfigGeminiKey().isNotBlank() || readBuildConfigBackupGeminiKeys().isNotEmpty() -> ApiKeySource.SYSTEM_ENV
            else -> ApiKeySource.NONE
        }
    }

    fun saveGeminiApiKey(key: String) {
        val clean = key.trim().removeSurrounding("\"").removeSurrounding("'").trim()
        if (clean.isBlank() || clean == "MY_GEMINI_API_KEY") {
            clearGeminiApiKey()
        } else {
            prefs.edit().putString(KEY_CUSTOM_GEMINI_API_KEY, clean).apply()
            keyCooldowns.remove(clean)
            _geminiKeyFlow.value = getActiveGeminiApiKey()
        }
    }

    fun clearGeminiApiKey() {
        prefs.edit().remove(KEY_CUSTOM_GEMINI_API_KEY).apply()
        _geminiKeyFlow.value = getActiveGeminiApiKey()
    }

    fun saveGeminiBackupApiKeys(keys: List<String>) {
        val cleaned = keys
            .flatMap { parseKeyList(it) }
            .distinct()
            .take(MAX_GEMINI_KEY_POOL_SIZE)
        if (cleaned.isEmpty()) {
            clearGeminiBackupApiKeys()
        } else {
            prefs.edit().putString(KEY_CUSTOM_GEMINI_BACKUP_KEYS, cleaned.joinToString(",")).apply()
            cleaned.forEach { keyCooldowns.remove(it) }
            _geminiKeyFlow.value = getActiveGeminiApiKey()
            _geminiLiveKeyFlow.value = getActiveGeminiLiveApiKey()
        }
    }

    fun saveGeminiBackupApiKeysRaw(rawKeys: String) {
        saveGeminiBackupApiKeys(parseKeyList(rawKeys))
    }

    fun getSavedCustomGeminiBackupKeys(): List<String> {
        val raw = prefs.getString(KEY_CUSTOM_GEMINI_BACKUP_KEYS, null)
        return parseKeyList(raw)
    }

    fun clearGeminiBackupApiKeys() {
        prefs.edit().remove(KEY_CUSTOM_GEMINI_BACKUP_KEYS).apply()
        _geminiKeyFlow.value = getActiveGeminiApiKey()
        _geminiLiveKeyFlow.value = getActiveGeminiLiveApiKey()
    }

    fun getActiveGeminiLiveApiKey(): String {
        val customLiveKey = cleanValidGeminiKey(prefs.getString(KEY_CUSTOM_GEMINI_LIVE_API_KEY, null))
        if (customLiveKey.isNotBlank() && !isKeyInCooldown(customLiveKey)) {
            return customLiveKey
        }
        val activePoolKey = getActiveGeminiApiKey()
        if (activePoolKey.isNotBlank()) return activePoolKey
        return customLiveKey
    }

    fun getSavedCustomGeminiLiveKey(): String? {
        val key = prefs.getString(KEY_CUSTOM_GEMINI_LIVE_API_KEY, null)?.trim()?.takeIf { it.isNotBlank() }
        return if (key == "MY_GEMINI_API_KEY") null else key
    }

    fun isGeminiLiveDedicatedKeyConfigured(): Boolean {
        return !getSavedCustomGeminiLiveKey().isNullOrBlank()
    }

    fun saveGeminiLiveApiKey(key: String) {
        val clean = key.trim().removeSurrounding("\"").removeSurrounding("'").trim()
        if (clean.isBlank() || clean == "MY_GEMINI_API_KEY") {
            clearGeminiLiveApiKey()
        } else {
            prefs.edit().putString(KEY_CUSTOM_GEMINI_LIVE_API_KEY, clean).apply()
            keyCooldowns.remove(clean)
            _geminiLiveKeyFlow.value = clean
        }
    }

    fun clearGeminiLiveApiKey() {
        prefs.edit().remove(KEY_CUSTOM_GEMINI_LIVE_API_KEY).apply()
        _geminiLiveKeyFlow.value = getActiveGeminiLiveApiKey()
    }

    suspend fun testApiKey(key: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val cleanKey = key.trim().removeSurrounding("\"").removeSurrounding("'").trim()
        if (cleanKey.isBlank() || cleanKey == "MY_GEMINI_API_KEY") {
            return@withContext Pair(false, "Veuillez saisir une information valide.")
        }
        try {
            val url = "https://generativelanguage.googleapis.com/v1beta/models?key=$cleanKey"
            val request = Request.Builder().url(url).get().build()
            val response = httpClient.newCall(request).execute()
            if (response.isSuccessful) {
                Pair(true, "Configuration valide et fonctionnelle")
            } else {
                com.example.util.TechnicalErrorTracker.record(
                    source = "Test configuration",
                    httpCode = response.code,
                    technicalDetail = "Validation échouée: HTTP ${response.code} ${response.message}",
                    category = "Système"
                )
                Pair(false, "Validation impossible pour le moment.")
            }
        } catch (e: Throwable) {
            com.example.util.TechnicalErrorTracker.record("Test configuration", e)
            Pair(false, "Connexion impossible. Vérifiez votre réseau et réessayez.")
        }
    }

    fun getActiveOpenAiApiKey(): String = ""

    fun isOpenAiConfigured(): Boolean = false

    fun saveOpenAiApiKey(key: String) {
        val clean = key.trim().removeSurrounding("\"").removeSurrounding("'").trim()
        if (clean.isBlank() || clean == "MY_OPENAI_API_KEY") {
            clearOpenAiApiKey()
        } else {
            prefs.edit().putString(KEY_CUSTOM_OPENAI_API_KEY, clean).apply()
        }
    }

    fun clearOpenAiApiKey() {
        prefs.edit().remove(KEY_CUSTOM_OPENAI_API_KEY).apply()
    }

    fun getActiveHuggingFaceApiKey(): String {
        val customKey = prefs.getString(KEY_CUSTOM_HUGGINGFACE_API_KEY, null)?.trim()
        if (!customKey.isNullOrBlank() && customKey != "MY_HUGGINGFACE_API_KEY") {
            return customKey
        }
        val buildConfigKey = try {
            BuildConfig.HUGGINGFACE_API_KEY
        } catch (_: Throwable) {
            ""
        }
        val clean = buildConfigKey.trim().removeSurrounding("\"").removeSurrounding("'").trim()
        return if (clean.isNotBlank() && clean != "MY_HUGGINGFACE_API_KEY") clean else ""
    }

    fun isHuggingFaceConfigured(): Boolean = getActiveHuggingFaceApiKey().isNotBlank()

    fun saveHuggingFaceApiKey(key: String) {
        val clean = key.trim().removeSurrounding("\"").removeSurrounding("'").trim()
        if (clean.isBlank() || clean == "MY_HUGGINGFACE_API_KEY") {
            clearHuggingFaceApiKey()
        } else {
            prefs.edit().putString(KEY_CUSTOM_HUGGINGFACE_API_KEY, clean).apply()
        }
    }

    fun clearHuggingFaceApiKey() {
        prefs.edit().remove(KEY_CUSTOM_HUGGINGFACE_API_KEY).apply()
    }

    fun getHuggingFaceMooreWhisperModel(): String {
        val customModel = prefs.getString(KEY_CUSTOM_HF_MOORE_MODEL, null)?.trim()
        return if (!customModel.isNullOrBlank()) customModel else DEFAULT_HUGGINGFACE_MOORE_MODEL
    }

    fun getActiveSimliApiKey(): String = resolveSimliApiKey(appContext)

    fun getSimliApiKeyPool(): List<String> = resolveSimliApiKeyPool(appContext)

    fun getSimliKeyPoolCount(): Int = resolveSimliApiKeyPool(appContext).size

    fun isSimliConfigured(): Boolean = getActiveSimliApiKey().isNotBlank()

    fun saveSimliApiKey(key: String) {
        val cleaned = parseSimliKeyList(key).take(MAX_SIMLI_KEY_POOL_SIZE)
        if (cleaned.isEmpty()) {
            clearSimliApiKey()
        } else {
            prefs.edit().putString(KEY_CUSTOM_SIMLI_API_KEY, cleaned.joinToString(",")).apply()
            cleaned.forEach { simliKeyCooldowns.remove(it) }
        }
    }

    fun clearSimliApiKey() {
        prefs.edit().remove(KEY_CUSTOM_SIMLI_API_KEY).apply()
    }

    fun saveSimliBackupApiKeys(keys: List<String>) {
        val cleaned = keys
            .flatMap { parseSimliKeyList(it) }
            .distinct()
            .take(MAX_SIMLI_KEY_POOL_SIZE)
        if (cleaned.isEmpty()) {
            clearSimliBackupApiKeys()
        } else {
            prefs.edit().putString(KEY_CUSTOM_SIMLI_BACKUP_KEYS, cleaned.joinToString(",")).apply()
            cleaned.forEach { simliKeyCooldowns.remove(it) }
        }
    }

    fun saveSimliBackupApiKeysRaw(rawKeys: String) {
        saveSimliBackupApiKeys(parseSimliKeyList(rawKeys))
    }

    fun getSavedCustomSimliBackupKeys(): List<String> {
        val raw = prefs.getString(KEY_CUSTOM_SIMLI_BACKUP_KEYS, null)
        return parseSimliKeyList(raw)
    }

    fun clearSimliBackupApiKeys() {
        prefs.edit().remove(KEY_CUSTOM_SIMLI_BACKUP_KEYS).apply()
    }

    companion object {
        private const val PREFS_NAME = "sam_ai_api_keys"
        private const val KEY_CUSTOM_GEMINI_API_KEY = "custom_gemini_api_key"
        private const val KEY_CUSTOM_GEMINI_BACKUP_KEYS = "custom_gemini_backup_keys"
        private const val KEY_CUSTOM_GEMINI_LIVE_API_KEY = "custom_gemini_live_api_key"
        private const val KEY_CUSTOM_SIMLI_API_KEY = "custom_simli_api_key"
        private const val KEY_CUSTOM_SIMLI_BACKUP_KEYS = "custom_simli_backup_keys"
        private const val KEY_CUSTOM_OPENAI_API_KEY = "custom_openai_api_key"
        private const val KEY_SERVER_OPENAI_API_KEY = "server_openai_api_key"
        private const val KEY_SERVER_GEMINI_API_KEY = "server_gemini_api_key"
        private const val KEY_CUSTOM_HUGGINGFACE_API_KEY = "custom_huggingface_api_key"
        private const val KEY_CUSTOM_HF_MOORE_MODEL = "custom_hf_moore_model"

        const val MAX_GEMINI_KEY_POOL_SIZE = 10
        const val MAX_SIMLI_KEY_POOL_SIZE = 10
        private const val QUOTA_COOLDOWN_MS = 90_000L
        private const val AUTH_ERROR_COOLDOWN_MS = 900_000L
        private const val SIMLI_QUOTA_COOLDOWN_MS = 1_800_000L
        private const val SIMLI_AUTH_ERROR_COOLDOWN_MS = 900_000L
        private val keyCooldowns = java.util.concurrent.ConcurrentHashMap<String, Long>()
        private val simliKeyCooldowns = java.util.concurrent.ConcurrentHashMap<String, Long>()

        private const val SERVER_CONFIG_URL =
            "https://firestore.googleapis.com/v1/projects/sam-traduction/databases/(default)/documents/app_config/server_ai_config"

        const val DEFAULT_HUGGINGFACE_MOORE_MODEL = "samaisam/sam-ai-moore-whisper"
        const val SIMLI_SARA_FACE_ID = "f735e62c-dce7-4c0b-8e85-1c7e21774c45"

        private fun cleanValidSimliKey(raw: String?): String {
            val cleaned = raw.orEmpty()
                .trim()
                .removeSurrounding("\"")
                .removeSurrounding("'")
                .trim()
            if (cleaned.isBlank() ||
                cleaned == "MY_SIMLI_API_KEY" ||
                cleaned == "MY_SIMLI_BACKUP_API_KEYS" ||
                cleaned.equals("null", ignoreCase = true) ||
                cleaned.equals("undefined", ignoreCase = true)
            ) {
                return ""
            }
            return cleaned
        }

        internal fun parseSimliKeyList(raw: String?): List<String> {
            if (raw.isNullOrBlank()) return emptyList()
            return raw.split(',', ';', '\n', '\r', ' ')
                .map { cleanValidSimliKey(it) }
                .filter { it.isNotBlank() }
                .distinct()
        }

        fun readBuildConfigSimliKeys(): List<String> {
            val collected = LinkedHashSet<String>()
            collected.addAll(parseSimliKeyList(readBuildConfigFieldSafe("SIMLI_API_KEY")))
            collected.addAll(parseSimliKeyList(readBuildConfigFieldSafe("ENV_SIMLI_API_KEY")))
            return collected.toList()
        }

        fun readBuildConfigBackupSimliKeys(): List<String> {
            val collected = LinkedHashSet<String>()
            for (idx in 2..MAX_SIMLI_KEY_POOL_SIZE) {
                collected.addAll(parseSimliKeyList(readBuildConfigFieldSafe("SIMLI_API_KEY_$idx")))
            }
            collected.addAll(parseSimliKeyList(readBuildConfigFieldSafe("SIMLI_BACKUP_API_KEYS")))
            collected.addAll(parseSimliKeyList(readBuildConfigFieldSafe("ENV_SIMLI_BACKUP_API_KEYS")))
            return collected.toList()
        }

        fun resolveSimliApiKeyPool(context: Context? = sharedAppContext): List<String> {
            val ctx = context ?: sharedAppContext
            val pool = LinkedHashSet<String>()

            if (ctx != null) {
                try {
                    val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    pool.addAll(parseSimliKeyList(prefs.getString(KEY_CUSTOM_SIMLI_API_KEY, null)))
                    pool.addAll(parseSimliKeyList(prefs.getString(KEY_CUSTOM_SIMLI_BACKUP_KEYS, null)))
                } catch (_: Throwable) {}
            }

            pool.addAll(readBuildConfigSimliKeys())
            pool.addAll(readBuildConfigBackupSimliKeys())

            return pool.take(MAX_SIMLI_KEY_POOL_SIZE)
        }

        fun isSimliKeyInCooldown(apiKey: String, nowMs: Long = System.currentTimeMillis()): Boolean {
            val until = simliKeyCooldowns[apiKey] ?: return false
            if (until <= nowMs) {
                simliKeyCooldowns.remove(apiKey)
                return false
            }
            return true
        }

        fun markSimliKeyFailure(apiKey: String, httpCode: Int? = null, errorDetail: String? = null) {
            val clean = cleanValidSimliKey(apiKey)
            if (clean.isBlank()) return
            val detailLower = errorDetail.orEmpty().lowercase()
            val isAuth = httpCode == 401 || httpCode == 403 ||
                detailLower.contains("unauthorized") ||
                detailLower.contains("forbidden") ||
                detailLower.contains("invalid api") ||
                detailLower.contains("invalid key")
            val durationMs = if (isAuth) SIMLI_AUTH_ERROR_COOLDOWN_MS else SIMLI_QUOTA_COOLDOWN_MS
            simliKeyCooldowns[clean] = System.currentTimeMillis() + durationMs
        }

        fun markSimliKeySuccess(apiKey: String) {
            val clean = cleanValidSimliKey(apiKey)
            if (clean.isNotBlank()) {
                simliKeyCooldowns.remove(clean)
            }
        }

        fun clearSimliKeyCooldowns() {
            simliKeyCooldowns.clear()
        }

        fun getOrderedSimliCandidateKeys(
            preferredKey: String? = null,
            context: Context? = sharedAppContext
        ): List<String> {
            val nowMs = System.currentTimeMillis()
            val combined = LinkedHashSet<String>()
            val cleanPreferred = cleanValidSimliKey(preferredKey)
            if (cleanPreferred.isNotBlank()) {
                combined.add(cleanPreferred)
            }
            combined.addAll(resolveSimliApiKeyPool(context))
            val allKeys = combined.take(MAX_SIMLI_KEY_POOL_SIZE)
            if (allKeys.isEmpty()) return emptyList()

            val healthy = allKeys.filter { !isSimliKeyInCooldown(it, nowMs) }
            if (healthy.isNotEmpty()) return healthy

            // Si toutes les clés Simli ont épuisé leur quota ou sont en pause, garder la plus proche de récupérer en dernier recours
            val earliestRecovery = allKeys.minByOrNull { simliKeyCooldowns[it] ?: 0L }
            return listOfNotNull(earliestRecovery)
        }

        fun resolveSimliApiKey(context: Context? = sharedAppContext): String {
            return getOrderedSimliCandidateKeys(context = context).firstOrNull().orEmpty()
        }

        private val jsonParser = Json { ignoreUnknownKeys = true; isLenient = true }
        private val serverHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build()
        }

        @Volatile
        private var cachedServerOpenAiKey: String = ""

        @Volatile
        private var cachedServerGeminiKey: String = ""

        @Volatile
        private var sharedAppContext: Context? = null

        private val firestoreListenerStarted = AtomicBoolean(false)

        fun hasActiveInternetConnection(): Boolean {
            val ctx = sharedAppContext ?: return true
            return try {
                val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                    ?: return true
                val activeNetwork = cm.activeNetwork ?: return false
                val caps = cm.getNetworkCapabilities(activeNetwork) ?: return false
                caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            } catch (_: Throwable) {
                true
            }
        }

        private fun updateCachedServerKey(rawKey: String) {
            val clean = rawKey.trim().removeSurrounding("\"").removeSurrounding("'").trim()
            if (clean.isBlank() || clean == "MY_OPENAI_API_KEY") return
            cachedServerOpenAiKey = clean
            try {
                sharedAppContext
                    ?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    ?.edit()
                    ?.putString(KEY_SERVER_OPENAI_API_KEY, clean)
                    ?.apply()
            } catch (_: Throwable) {}
        }

        private fun updateCachedServerGeminiKey(rawKey: String) {
            val clean = rawKey.trim().removeSurrounding("\"").removeSurrounding("'").trim()
            if (clean.isBlank() || clean == "MY_GEMINI_API_KEY") return
            cachedServerGeminiKey = clean
            try {
                sharedAppContext
                    ?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    ?.edit()
                    ?.putString(KEY_SERVER_GEMINI_API_KEY, clean)
                    ?.apply()
            } catch (_: Throwable) {}
        }

        fun preloadServerConfig(context: Context) {
            sharedAppContext = context.applicationContext
        }

        private fun parseFirestoreOpenAiKey(body: String): String {
            if (body.isBlank()) return ""
            try {
                val root = jsonParser.parseToJsonElement(body).jsonObject
                val fields = root["fields"]?.jsonObject
                val keyField = fields?.get("openai_api_key")?.jsonObject
                val strVal = keyField?.get("stringValue")?.jsonPrimitive?.content?.trim().orEmpty()
                if (strVal.isNotBlank() && strVal != "MY_OPENAI_API_KEY") {
                    return strVal
                }
            } catch (_: Throwable) {}

            return try {
                val marker = "\"stringValue\""
                val idx = body.indexOf(marker)
                if (idx >= 0) {
                    val afterColon = body.indexOf(':', idx + marker.length)
                    val firstQuote = if (afterColon >= 0) body.indexOf('"', afterColon + 1) else -1
                    val secondQuote = if (firstQuote >= 0) body.indexOf('"', firstQuote + 1) else -1
                    if (firstQuote >= 0 && secondQuote > firstQuote) {
                        body.substring(firstQuote + 1, secondQuote).trim()
                    } else ""
                } else ""
            } catch (_: Throwable) {
                ""
            }
        }

        private fun fetchOpenAiKeyFromRemoteFirestore(): String {
            for (attempt in 1..2) {
                try {
                    val req = Request.Builder().url(SERVER_CONFIG_URL).get().build()
                    serverHttpClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val body = resp.body?.string().orEmpty()
                            val value = parseFirestoreOpenAiKey(body)
                            if (value.isNotBlank() && value != "MY_OPENAI_API_KEY") {
                                updateCachedServerKey(value)
                                return value
                            }
                        }
                    }
                } catch (_: Throwable) {
                    if (attempt == 1) {
                        try { Thread.sleep(250L) } catch (_: Throwable) {}
                    }
                }
            }
            return ""
        }

        private fun cleanValidGeminiKey(raw: String?): String {
            val cleaned = raw.orEmpty()
                .trim()
                .removeSurrounding("\"")
                .removeSurrounding("'")
                .trim()
            if (cleaned.isBlank() ||
                cleaned == "MY_GEMINI_API_KEY" ||
                cleaned == "MY_GEMINI_BACKUP_API_KEYS" ||
                cleaned.equals("null", ignoreCase = true) ||
                cleaned.equals("undefined", ignoreCase = true)
            ) {
                return ""
            }
            return cleaned
        }

        internal fun parseKeyList(raw: String?): List<String> {
            if (raw.isNullOrBlank()) return emptyList()
            return raw.split(',', ';', '\n', '\r', ' ')
                .map { cleanValidGeminiKey(it) }
                .filter { it.isNotBlank() }
                .distinct()
        }

        private fun readBuildConfigFieldSafe(fieldName: String): String {
            return try {
                val field = BuildConfig::class.java.getField(fieldName)
                (field.get(null) as? String).orEmpty()
            } catch (_: Throwable) {
                ""
            }
        }

        fun readBuildConfigGeminiKey(): String {
            val fromSecretsPlugin = try {
                cleanValidGeminiKey(BuildConfig.GEMINI_API_KEY)
            } catch (_: Throwable) {
                ""
            }
            if (fromSecretsPlugin.isNotBlank()) return fromSecretsPlugin

            return try {
                cleanValidGeminiKey(BuildConfig.ENV_GEMINI_API_KEY)
            } catch (_: Throwable) {
                ""
            }
        }

        fun readBuildConfigBackupGeminiKeys(): List<String> {
            val collected = mutableListOf<String>()
            for (idx in 2..MAX_GEMINI_KEY_POOL_SIZE) {
                val key = cleanValidGeminiKey(readBuildConfigFieldSafe("GEMINI_API_KEY_$idx"))
                if (key.isNotBlank()) collected.add(key)
            }
            collected.addAll(parseKeyList(readBuildConfigFieldSafe("GEMINI_BACKUP_API_KEYS")))
            collected.addAll(parseKeyList(readBuildConfigFieldSafe("ENV_GEMINI_BACKUP_API_KEYS")))
            return collected.distinct()
        }

        fun resolveGeminiApiKeyPool(context: Context? = sharedAppContext): List<String> {
            val ctx = context ?: sharedAppContext
            val pool = LinkedHashSet<String>()

            if (ctx != null) {
                try {
                    val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    val customKey = cleanValidGeminiKey(prefs.getString(KEY_CUSTOM_GEMINI_API_KEY, null))
                    if (customKey.isNotBlank()) {
                        pool.add(customKey)
                    }
                    pool.addAll(parseKeyList(prefs.getString(KEY_CUSTOM_GEMINI_BACKUP_KEYS, null)))
                } catch (_: Throwable) {}
            }

            val buildKey = readBuildConfigGeminiKey()
            if (buildKey.isNotBlank()) pool.add(buildKey)
            pool.addAll(readBuildConfigBackupGeminiKeys())

            val cachedKey = cleanValidGeminiKey(cachedServerGeminiKey)
            if (cachedKey.isNotBlank()) pool.add(cachedKey)

            if (ctx != null) {
                try {
                    val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    val savedServer = cleanValidGeminiKey(prefs.getString(KEY_SERVER_GEMINI_API_KEY, null))
                    if (savedServer.isNotBlank()) {
                        cachedServerGeminiKey = savedServer
                        pool.add(savedServer)
                    }
                } catch (_: Throwable) {}
            }

            return pool.take(MAX_GEMINI_KEY_POOL_SIZE)
        }

        fun isKeyInCooldown(apiKey: String, nowMs: Long = System.currentTimeMillis()): Boolean {
            val until = keyCooldowns[apiKey] ?: return false
            if (until <= nowMs) {
                keyCooldowns.remove(apiKey)
                return false
            }
            return true
        }

        fun markGeminiKeyFailure(apiKey: String, httpCode: Int? = null, apiStatus: String? = null) {
            val clean = cleanValidGeminiKey(apiKey)
            if (clean.isBlank()) return
            val isQuota = httpCode == 429 || apiStatus.equals("RESOURCE_EXHAUSTED", ignoreCase = true)
            val durationMs = if (isQuota) QUOTA_COOLDOWN_MS else AUTH_ERROR_COOLDOWN_MS
            keyCooldowns[clean] = System.currentTimeMillis() + durationMs
        }

        fun markGeminiKeySuccess(apiKey: String) {
            val clean = cleanValidGeminiKey(apiKey)
            if (clean.isNotBlank()) {
                keyCooldowns.remove(clean)
            }
        }

        fun clearGeminiKeyCooldowns() {
            keyCooldowns.clear()
        }

        fun getOrderedGeminiCandidateKeys(
            preferredKey: String? = null,
            context: Context? = sharedAppContext
        ): List<String> {
            val nowMs = System.currentTimeMillis()
            val combined = LinkedHashSet<String>()
            val cleanPreferred = cleanValidGeminiKey(preferredKey)
            if (cleanPreferred.isNotBlank()) {
                combined.add(cleanPreferred)
            }
            combined.addAll(resolveGeminiApiKeyPool(context))
            val allKeys = combined.take(MAX_GEMINI_KEY_POOL_SIZE)
            if (allKeys.isEmpty()) return emptyList()

            val healthy = allKeys.filter { !isKeyInCooldown(it, nowMs) }
            if (healthy.isNotEmpty()) return healthy

            // Si toutes les clés sont en pause temporaire, réessayer celle dont la pause expire le plus tôt
            val earliestRecovery = allKeys.minByOrNull { keyCooldowns[it] ?: 0L }
            return listOfNotNull(earliestRecovery)
        }

        fun resolveGeminiApiKey(context: Context? = sharedAppContext): String {
            return getOrderedGeminiCandidateKeys(context = context).firstOrNull().orEmpty()
        }

        fun forceRefreshOpenAiKeyFromServer(): String = ""

        fun resolveOpenAiApiKeyBlocking(): String = ""

        val DEFAULT_OPENAI_API_KEY: String = ""

        val DEFAULT_GEMINI_API_KEY: String = ""
    }
}
