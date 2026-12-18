package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.remote.RemoteAnnouncement
import com.example.data.remote.RemoteAnnouncementManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteAnnouncementManagerTest {

    @Test
    fun `parseAnnouncementJson parses valid JSON and ignores invalid JSON silently`() {
        val validJson = """
            {
              "actif": true,
              "id": 5,
              "titre": "Information Sam AI",
              "message": "Nouvelle mise à jour disponible",
              "texte_bouton": "Compris",
              "lien": "https://example.com"
            }
        """.trimIndent()

        val parsed = RemoteAnnouncementManager.parseAnnouncementJson(validJson)
        assertNotNull(parsed)
        assertEquals(true, parsed?.actif)
        assertEquals(5, parsed?.id)
        assertEquals("Information Sam AI", parsed?.titre)
        assertEquals("Nouvelle mise à jour disponible", parsed?.message)
        assertEquals("Compris", parsed?.texteBouton)
        assertEquals("https://example.com", parsed?.lien)

        assertNull(RemoteAnnouncementManager.parseAnnouncementJson(""))
        assertNull(RemoteAnnouncementManager.parseAnnouncementJson("{not valid json"))
    }

    @Test
    fun `shouldShowAnnouncement enforces actif, strict higher id, and non-blank message`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("sam_remote_announcement_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        val valid = RemoteAnnouncement(
            actif = true,
            id = 1,
            titre = "Information Sam AI",
            message = "Bienvenue sur Sam AI",
            texteBouton = "Compris",
            lien = ""
        )
        assertTrue(RemoteAnnouncementManager.shouldShowAnnouncement(context, valid))

        // Inactive -> false
        assertFalse(RemoteAnnouncementManager.shouldShowAnnouncement(context, valid.copy(actif = false)))

        // Empty message -> false
        assertFalse(RemoteAnnouncementManager.shouldShowAnnouncement(context, valid.copy(message = "   ")))

        // Save id = 1 locally -> same id or lower must not show
        RemoteAnnouncementManager.saveLastSeenId(context, 1)
        assertFalse(RemoteAnnouncementManager.shouldShowAnnouncement(context, valid))
        assertFalse(RemoteAnnouncementManager.shouldShowAnnouncement(context, valid.copy(id = 0)))

        // Strictly higher id -> must show
        assertTrue(RemoteAnnouncementManager.shouldShowAnnouncement(context, valid.copy(id = 2)))
    }

    @Test
    fun `server config storage and read url fallback behave cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        RemoteAnnouncementManager.clearServerConfig(context)

        val defaultUrl = RemoteAnnouncementManager.getAnnouncementReadUrl(context)
        assertTrue(defaultUrl.startsWith("https://"))

        RemoteAnnouncementManager.saveServerConfig(
            context = context,
            serverUrl = "https://sam-annonce.example.workers.dev",
            adminSecret = "secret123"
        )
        assertEquals(
            "https://sam-annonce.example.workers.dev",
            RemoteAnnouncementManager.getSavedServerUrl(context)
        )
        assertEquals("secret123", RemoteAnnouncementManager.getSavedServerSecret(context))
        assertEquals(
            "https://sam-annonce.example.workers.dev",
            RemoteAnnouncementManager.getAnnouncementReadUrl(context)
        )

        RemoteAnnouncementManager.clearServerConfig(context)
        assertEquals("", RemoteAnnouncementManager.getSavedServerUrl(context))
    }

    @Test
    fun `shouldNotifyInBackground respects lastNotifiedId and lastSeenId without blocking popup`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("sam_remote_announcement_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        val announcement = RemoteAnnouncement(
            actif = true,
            id = 10,
            titre = "Info Sam AI",
            message = "Nouveau message important",
            texteBouton = "Compris",
            lien = ""
        )

        assertTrue(RemoteAnnouncementManager.shouldNotifyInBackground(context, announcement))
        assertTrue(RemoteAnnouncementManager.shouldShowAnnouncement(context, announcement))

        // Once notified in background, no duplicate notification, but startup popup still shows until confirmed
        RemoteAnnouncementManager.saveLastNotifiedId(context, 10)
        assertFalse(RemoteAnnouncementManager.shouldNotifyInBackground(context, announcement))
        assertTrue(RemoteAnnouncementManager.shouldShowAnnouncement(context, announcement))

        // Higher ID triggers both again
        val newer = announcement.copy(id = 11)
        assertTrue(RemoteAnnouncementManager.shouldNotifyInBackground(context, newer))

        // Once seen in popup, background notification won't fire for that ID
        RemoteAnnouncementManager.saveLastSeenId(context, 11)
        assertFalse(RemoteAnnouncementManager.shouldNotifyInBackground(context, newer))
    }

    @Test
    fun `daily chat starter prompt rotates every 24 hours`() {
        val day0 = com.example.ui.components.SamAiDailyStarterPrompts.getPromptForTimestamp(0L)
        val day1 = com.example.ui.components.SamAiDailyStarterPrompts.getPromptForTimestamp(
            com.example.ui.components.SamAiDailyStarterPrompts.DAY_MILLIS
        )
        assertTrue(day0.promptText.isNotBlank())
        assertTrue(day1.promptText.isNotBlank())
        assertTrue(day0.promptText != day1.promptText)
    }

    @Test
    fun `time based greeting matches device clock hours`() {
        assertEquals("Bonjour !", com.example.ui.components.SamAiDailyStarterPrompts.getTimeBasedGreeting(8))
        assertEquals("Bon après-midi !", com.example.ui.components.SamAiDailyStarterPrompts.getTimeBasedGreeting(14))
        assertEquals("Bonsoir !", com.example.ui.components.SamAiDailyStarterPrompts.getTimeBasedGreeting(21))
        assertEquals("Bonsoir !", com.example.ui.components.SamAiDailyStarterPrompts.getTimeBasedGreeting(2))
    }
}
