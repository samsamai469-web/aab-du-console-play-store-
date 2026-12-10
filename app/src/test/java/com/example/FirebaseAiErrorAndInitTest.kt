package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.ApiKeyManager
import com.example.data.local.AppDatabase
import com.example.data.remote.FirebaseAuthService
import com.example.data.remote.GeminiApiHttpException
import com.example.data.remote.MissingGeminiApiKeyException
import com.example.data.repository.AiRepository
import com.example.data.repository.ChatMessage
import com.example.util.GeminiErrorHandler
import com.example.util.SearchNeedLevel
import com.example.util.WebSearchClassifier
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.SocketTimeoutException
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FirebaseAiErrorAndInitTest {

    @Test
    fun explicitFirebaseOptions_matchComAnvilSamaiAppId() {
        val options = FirebaseAuthService.getExplicitFirebaseOptions()
        assertEquals("sam-traduction", options.projectId)
        assertEquals("1:438563104660:android:ef789e28e3246141a45181", options.applicationId)
    }

    @Test
    fun apiKeyManager_savesAndResolvesCustomGeminiApiKey() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = ApiKeyManager(context)
        manager.clearGeminiApiKey()

        manager.saveGeminiApiKey("AIzaTestKey1234567890")
        assertEquals("AIzaTestKey1234567890", manager.getActiveGeminiApiKey())
        assertTrue(manager.isGeminiConfigured())
        assertEquals("AIzaTestKey1234567890", ApiKeyManager.resolveGeminiApiKey(context))

        manager.clearGeminiApiKey()
    }

    @Test
    fun geminiErrorHandler_surfacesDirectGoogleApiErrorsClearly() {
        com.example.util.TechnicalErrorTracker.clearAll()

        val missingKeyErr = GeminiErrorHandler.parse(MissingGeminiApiKeyException())
        assertTrue(missingKeyErr.isAuthError)
        assertFalse(missingKeyErr.userFriendlyMessage.contains("GEMINI_API_KEY", ignoreCase = true))
        assertFalse(missingKeyErr.userFriendlyMessage.contains("administrateur", ignoreCase = true))

        val invalidKeyErr = GeminiErrorHandler.parse(
            GeminiApiHttpException(
                httpCode = 403,
                apiStatus = "PERMISSION_DENIED",
                serverMessage = "API key not valid. Please pass a valid API key.",
                rawBody = null
            )
        )
        assertTrue(invalidKeyErr.isAuthError)
        assertEquals(403, invalidKeyErr.httpCode)
        assertFalse(invalidKeyErr.userFriendlyMessage.contains("Clé API", ignoreCase = true))
        assertFalse(invalidKeyErr.userFriendlyMessage.contains("403"))
        assertFalse(invalidKeyErr.userFriendlyMessage.contains("Gemini", ignoreCase = true))

        val quotaErr = GeminiErrorHandler.parse(
            GeminiApiHttpException(
                httpCode = 429,
                apiStatus = "RESOURCE_EXHAUSTED",
                serverMessage = "Quota exceeded for quota metric",
                rawBody = null
            )
        )
        assertTrue(quotaErr.isRateLimited)
        assertEquals(429, quotaErr.httpCode)
        assertFalse(quotaErr.userFriendlyMessage.contains("429"))
        assertTrue(quotaErr.userFriendlyMessage.contains("patientez", ignoreCase = true) || quotaErr.userFriendlyMessage.contains("sollicité", ignoreCase = true))

        val notFoundErr = GeminiErrorHandler.parse(
            GeminiApiHttpException(
                httpCode = 404,
                apiStatus = "NOT_FOUND",
                serverMessage = "models/gemini-test is not found for API version v1beta",
                rawBody = null
            )
        )
        assertEquals(404, notFoundErr.httpCode)
        assertFalse(notFoundErr.userFriendlyMessage.contains("404"))
        assertTrue(notFoundErr.userFriendlyMessage.contains("indisponible", ignoreCase = true))

        val overloadErr = GeminiErrorHandler.parse(
            GeminiApiHttpException(
                httpCode = 503,
                apiStatus = "UNAVAILABLE",
                serverMessage = "The model is overloaded. Please try again later.",
                rawBody = null
            )
        )
        assertTrue(overloadErr.isTemporaryOverload)
        assertEquals(503, overloadErr.httpCode)
        assertFalse(overloadErr.userFriendlyMessage.contains("503"))

        val timeoutErr = GeminiErrorHandler.parse(SocketTimeoutException("Read timed out"))
        assertTrue(timeoutErr.userFriendlyMessage.contains("temps"))

        val hostErr = GeminiErrorHandler.parse(UnknownHostException("generativelanguage.googleapis.com"))
        assertTrue(
            hostErr.userFriendlyMessage.contains("Connexion", ignoreCase = true) ||
                hostErr.userFriendlyMessage.contains("réseau", ignoreCase = true)
        )

        val recorded = com.example.util.TechnicalErrorTracker.errors.value
        assertTrue(recorded.any { it.httpCode == 403 && it.technicalMessage.contains("API key not valid") })
        assertTrue(recorded.any { it.httpCode == 429 && it.technicalMessage.contains("Quota exceeded") })
        assertTrue(recorded.any { it.errorType == "MissingGeminiApiKeyException" })
    }

    @Test
    fun aiRepository_rejectsEmptyMessagesAndUsesLatestModels() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = androidx.room.Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repo = AiRepository(
            chatDao = db.chatDao(),
            linguisticDao = db.linguisticDao(),
            apiKeyManager = ApiKeyManager(context),
            auditDao = db.auditDao()
        )

        assertEquals("gemini-3.8-flash", AiRepository.DEFAULT_GEMINI_MODEL)
        assertEquals("gemini-4-argon", AiRepository.REASONING_GEMINI_MODEL)
        assertEquals("gemini-3.5-flash-lite", AiRepository.LITE_GEMINI_MODEL)

        val result = repo.executeGeminiRequest(
            messages = listOf(ChatMessage(role = "user", content = "   ")),
            systemInstruction = "Test",
            enableSearch = false,
            temperature = 0.2,
            maxOutputTokens = 100
        )
        assertFalse(result.success)
        assertTrue(result.errorMessage?.contains("vide") == true)

        db.close()
    }

    @Test
    fun webSearchClassifier_treatsBonjourAsGreetingWithoutWebSearch() {
        val decision = WebSearchClassifier.classify("Bonjour")
        assertEquals(SearchNeedLevel.NONE, decision.level)
        assertFalse(decision.isSearchNeeded)
    }

    @Test
    fun apiKeyManager_supportsPoolOfTenKeysAndFailoverCooldownRotation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = ApiKeyManager(context)
        manager.clearGeminiApiKey()
        manager.clearGeminiBackupApiKeys()
        ApiKeyManager.clearGeminiKeyCooldowns()

        val primary = "AIzaPrimaryKey01"
        val backupKeys = (2..12).map { idx -> "AIzaBackupKey${idx.toString().padStart(2, '0')}" }
        // Inclut aussi des doublons et placeholders à ignorer
        val rawPoolWithPlaceholders = listOf("MY_GEMINI_API_KEY", primary) + backupKeys

        manager.saveGeminiApiKey(primary)
        manager.saveGeminiBackupApiKeys(rawPoolWithPlaceholders)

        val pool = manager.getGeminiApiKeyPool()
        assertEquals(10, pool.size)
        assertEquals(10, manager.getGeminiKeyPoolCount())
        assertEquals(primary, pool.first())
        assertEquals("AIzaBackupKey10", pool.last())
        assertFalse(pool.contains("MY_GEMINI_API_KEY"))

        // Par défaut, la clé active est la première clé saine
        assertEquals(primary, manager.getActiveGeminiApiKey())

        // Si la clé #1 atteint un quota 429, on bascule sur la clé #2
        ApiKeyManager.markGeminiKeyFailure(primary, httpCode = 429, apiStatus = "RESOURCE_EXHAUSTED")
        assertEquals("AIzaBackupKey02", manager.getActiveGeminiApiKey())

        // Si la clé #2 échoue aussi (403), on bascule sur la clé #3
        ApiKeyManager.markGeminiKeyFailure("AIzaBackupKey02", httpCode = 403, apiStatus = "PERMISSION_DENIED")
        val candidates = ApiKeyManager.getOrderedGeminiCandidateKeys(preferredKey = primary, context = context)
        assertEquals("AIzaBackupKey03", candidates.first())
        assertFalse(candidates.contains(primary))
        assertFalse(candidates.contains("AIzaBackupKey02"))
        assertEquals(8, candidates.size)

        // Réinitialisation d'une clé après succès ou nettoyage
        ApiKeyManager.markGeminiKeySuccess(primary)
        assertEquals(primary, manager.getActiveGeminiApiKey())

        ApiKeyManager.clearGeminiKeyCooldowns()
        manager.clearGeminiApiKey()
        manager.clearGeminiBackupApiKeys()
    }

    @Test
    fun directClient_identifiesKeyFailoverEligibleErrorsAccurately() {
        val quotaError = GeminiApiHttpException(429, "RESOURCE_EXHAUSTED", "Quota exceeded", null)
        val authError = GeminiApiHttpException(403, "PERMISSION_DENIED", "API key not valid", null)
        val badKey400 = GeminiApiHttpException(400, "INVALID_ARGUMENT", "API key expired. Please renew the API key.", null)
        val nonKey400 = GeminiApiHttpException(400, "INVALID_ARGUMENT", "Malformed content payload", null)
        val overload503 = GeminiApiHttpException(503, "UNAVAILABLE", "Model overloaded", null)

        assertTrue(com.example.data.remote.GoogleGeminiDirectClient.isKeyFailoverEligible(quotaError))
        assertTrue(com.example.data.remote.GoogleGeminiDirectClient.isKeyFailoverEligible(authError))
        assertTrue(com.example.data.remote.GoogleGeminiDirectClient.isKeyFailoverEligible(badKey400))
        assertFalse(com.example.data.remote.GoogleGeminiDirectClient.isKeyFailoverEligible(nonKey400))
        assertFalse(com.example.data.remote.GoogleGeminiDirectClient.isKeyFailoverEligible(overload503))
    }
}
