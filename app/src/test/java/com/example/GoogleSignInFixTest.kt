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
}
