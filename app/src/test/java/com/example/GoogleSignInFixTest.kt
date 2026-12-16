package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.ApiKeyManager
import com.example.data.local.AppDatabase
import com.example.data.local.AuthProvider
import com.example.data.local.AuthSessionManager
import com.example.data.remote.FirebaseAuthService
import com.example.data.repository.AiRepository
import com.example.data.repository.LinguisticRepository
import com.example.data.repository.ProgressRepository
import com.example.data.repository.TranslationRepository
import com.example.ui.SamAiViewModel
import com.example.util.AnonymousAudienceManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GoogleSignInFixTest {

    @Test
    fun `validateGoogleAccountEmail accepts valid short and special Google emails`() {
        assertNull(FirebaseAuthService.validateGoogleAccountEmail("sam@gmail.com"))
        assertNull(FirebaseAuthService.validateGoogleAccountEmail("ali.b@gmail.com"))
        assertNull(FirebaseAuthService.validateGoogleAccountEmail("jean_marc@gmail.com"))
        assertNull(FirebaseAuthService.validateGoogleAccountEmail("sam+faso@gmail.com"))
        assertNull(FirebaseAuthService.validateGoogleAccountEmail("admin@entreprise.bf"))
        assertNull(FirebaseAuthService.validateGoogleAccountEmail("user@burkina.org"))
        assertNull(FirebaseAuthService.validateGoogleAccountEmail("samsamai469@gmail.com"))
    }

    @Test
    fun `validateGoogleAccountEmail rejects blank malformed and dummy placeholders`() {
        assertNotNull(FirebaseAuthService.validateGoogleAccountEmail(""))
        assertNotNull(FirebaseAuthService.validateGoogleAccountEmail("not-an-email"))
        assertNotNull(FirebaseAuthService.validateGoogleAccountEmail("moussa@exemple.com"))
        assertNotNull(FirebaseAuthService.validateGoogleAccountEmail("test@gmail.com"))
    }

    @Test
    fun `loginWithGoogle connects short and creator Google emails cleanly`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val apiKeyManager = ApiKeyManager(context)
        val sessionManager = AuthSessionManager(context)
        sessionManager.clearSession()
        val audienceManager = AnonymousAudienceManager(context, db.analyticsDao())

        val vm = SamAiViewModel(
            aiRepository = AiRepository(db.chatDao(), db.linguisticDao(), apiKeyManager, db.auditDao()),
            linguisticRepository = LinguisticRepository(db.linguisticDao(), db.auditDao()),
            progressRepository = ProgressRepository(db.progressDao()),
            translationRepository = TranslationRepository(db.translationDao(), db.linguisticDao(), db.auditDao()),
            auditDao = db.auditDao(),
            authSessionManager = sessionManager,
            audienceManager = audienceManager
        )

        val (shortOk, _) = vm.loginWithGoogle(
            email = "sam@gmail.com",
            name = "Sam"
        )
        assertTrue("Short Gmail Google sign-in should succeed", shortOk)
        assertTrue(vm.isLoggedIn.value)
        assertEquals("sam@gmail.com", vm.userProfile.value.email)
        assertEquals(AuthProvider.GOOGLE, vm.userProfile.value.provider)

        // Creator fallback when Firebase ID token validation fails offline/unconfigured
        val (creatorOk, _) = vm.loginWithGoogle(
            email = "samsamai469@gmail.com",
            name = "SAM AI",
            idToken = "fake-token-for-fallback-test"
        )
        assertTrue("Creator Google sign-in should not hard-block on Firebase fallback", creatorOk)
        assertTrue(vm.isLoggedIn.value)
        assertEquals("samsamai469@gmail.com", vm.userProfile.value.email)
        assertEquals("admin", vm.userProfile.value.role)

        sessionManager.clearSession()
        db.close()
    }

    @Test
    fun `authSessionManager recovers profile and admin token from encrypted fallback store`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sessionManager = AuthSessionManager(context)
        sessionManager.clearSession()

        val profile = com.example.data.local.UserProfile(
            isLoggedIn = true,
            userId = "google_12345",
            googleSubjectId = "12345",
            name = "SAM AI",
            email = "samsamai469@gmail.com",
            role = "admin",
            provider = AuthProvider.GOOGLE,
            isCloudSynced = false
        )
        sessionManager.saveUserProfile(profile)
        val token = com.example.util.SecurityUtils.generateAdminToken("samsamai469@gmail.com")
        sessionManager.saveAdminToken(token)

        // Simuler une perte/corruption du stockage principal (Keystore ou repli primaire)
        context.getSharedPreferences("sam_ai_secure_auth_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        context.getSharedPreferences("sam_ai_auth_prefs_fb", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        val recoveredProfile = sessionManager.getSavedUserProfile()
        assertNotNull("Profile should be recovered from encrypted fallback", recoveredProfile)
        assertEquals("samsamai469@gmail.com", recoveredProfile?.email)
        assertTrue(recoveredProfile?.isLoggedIn == true)

        val recoveredToken = sessionManager.getSavedAdminToken()
        assertNotNull("Admin token should be recovered from encrypted fallback", recoveredToken)
        assertTrue(com.example.util.SecurityUtils.verifyAdminToken(recoveredToken))

        sessionManager.clearSession()
    }

    @Test
    fun `refreshSessionOnResume renews expired 24h admin token for active creator session`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val apiKeyManager = ApiKeyManager(context)
        val sessionManager = AuthSessionManager(context)
        sessionManager.clearSession()
        val audienceManager = AnonymousAudienceManager(context, db.analyticsDao())

        val vm = SamAiViewModel(
            aiRepository = AiRepository(db.chatDao(), db.linguisticDao(), apiKeyManager, db.auditDao()),
            linguisticRepository = LinguisticRepository(db.linguisticDao(), db.auditDao()),
            progressRepository = ProgressRepository(db.progressDao()),
            translationRepository = TranslationRepository(db.translationDao(), db.linguisticDao(), db.auditDao()),
            auditDao = db.auditDao(),
            authSessionManager = sessionManager,
            audienceManager = audienceManager
        )

        val (ok, _) = vm.loginWithGoogle(
            email = "samsamai469@gmail.com",
            name = "SAM AI"
        )
        assertTrue(ok)

        // Simuler expiration du jeton après 24h (token effacé/expiré)
        vm.logoutAdmin()
        assertTrue("Admin token should be locked before renewal", !vm.isAdminAuthenticated.value)

        // Au retour sur l'application (onResume), le jeton est renouvelé pour le créateur connecté
        vm.refreshSessionOnResume(null)
        assertTrue(
            "Admin token should auto-renew on resume for logged-in creator",
            com.example.util.SecurityUtils.verifyAdminToken(vm.adminAuthToken.value)
        )

        sessionManager.clearSession()
        db.close()
    }

    @Test
    fun `unlockAdminAsCreator succeeds for logged in creator profile without FirebaseAuth`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val apiKeyManager = ApiKeyManager(context)
        val sessionManager = AuthSessionManager(context)
        sessionManager.clearSession()
        val audienceManager = AnonymousAudienceManager(context, db.analyticsDao())

        val vm = SamAiViewModel(
            aiRepository = AiRepository(db.chatDao(), db.linguisticDao(), apiKeyManager, db.auditDao()),
            linguisticRepository = LinguisticRepository(db.linguisticDao(), db.auditDao()),
            progressRepository = ProgressRepository(db.progressDao()),
            translationRepository = TranslationRepository(db.translationDao(), db.linguisticDao(), db.auditDao()),
            auditDao = db.auditDao(),
            authSessionManager = sessionManager,
            audienceManager = audienceManager
        )

        val (loginOk, _) = vm.loginWithGoogle(
            email = "samsamai469@gmail.com",
            name = "SAM AI"
        )
        assertTrue("Creator login should succeed", loginOk)

        // Lock admin console manually, then unlock directly via creator profile
        vm.logoutAdmin()
        assertTrue(!vm.isAdminAuthenticated.value)

        val (unlockOk, _) = vm.unlockAdminAsCreator()
        assertTrue("unlockAdminAsCreator should succeed without FirebaseAuth", unlockOk)
        assertTrue("Admin should be authenticated after unlock", vm.isAdminAuthenticated.value)

        sessionManager.clearSession()
        db.close()
    }
}
