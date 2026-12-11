package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.util.VideoCallQuotaManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VideoCallQuotaManagerTest {

    private lateinit var context: Context
    private val utc: TimeZone = TimeZone.getTimeZone("UTC")

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        VideoCallQuotaManager.clearForTests(context)
    }

    private fun utcMillis(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int): Long {
        val cal = Calendar.getInstance(utc)
        cal.set(year, month - 1, day, hour, minute, second)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    @Test
    fun quotaLimit_blocksAtTenMinutesAndAllowsBelow() {
        val now = utcMillis(2026, 12, 11, 14, 0, 0)

        val initial = VideoCallQuotaManager.getStatus(context, "guest", nowMs = now, timeZone = utc)
        assertEquals(0L, initial.usedSecondsToday)
        assertFalse(initial.isExhausted)

        val almost = VideoCallQuotaManager.consumeVideoCallSeconds(
            context = context,
            accountKey = "guest",
            secondsToAdd = 599L,
            nowMs = now,
            timeZone = utc
        )
        assertEquals(599L, almost.usedSecondsToday)
        assertFalse(almost.isExhausted)

        val reached = VideoCallQuotaManager.consumeVideoCallSeconds(
            context = context,
            accountKey = "guest",
            secondsToAdd = 1L,
            nowMs = now,
            timeZone = utc
        )
        assertEquals(600L, reached.usedSecondsToday)
        assertTrue(reached.isExhausted)
        assertTrue(VideoCallQuotaManager.isVideoQuotaExhausted(context, "guest", nowMs = now, timeZone = utc))
    }

    @Test
    fun guestAndAccountMerge_preventsBypassWhenCreatingAccountOrSigningOut() {
        val now = utcMillis(2026, 12, 11, 15, 0, 0)

        // L'utilisateur consomme les 10 minutes en mode invité
        VideoCallQuotaManager.consumeVideoCallSeconds(
            context = context,
            accountKey = "guest",
            secondsToAdd = 600L,
            nowMs = now,
            timeZone = utc
        )
        assertTrue(VideoCallQuotaManager.isVideoQuotaExhausted(context, "guest", nowMs = now, timeZone = utc))

        // Il crée ensuite un tout nouveau compte sur le même appareil : le quota reste bloqué
        val newAccountStatus = VideoCallQuotaManager.getStatus(
            context = context,
            accountKey = "google_new_account_001",
            nowMs = now,
            timeZone = utc
        )
        assertEquals(600L, newAccountStatus.usedSecondsToday)
        assertTrue(newAccountStatus.isExhausted)

        // Et un compte qui consomme 600s puis repasse en invité reste bloqué aussi
        VideoCallQuotaManager.clearForTests(context)
        VideoCallQuotaManager.consumeVideoCallSeconds(
            context = context,
            accountKey = "user_primary_999",
            secondsToAdd = 600L,
            nowMs = now,
            timeZone = utc
        )
        assertTrue(VideoCallQuotaManager.isVideoQuotaExhausted(context, "guest", nowMs = now, timeZone = utc))
    }

    @Test
    fun midnightReset_resetsQuotaAt0000NextCalendarDay() {
        val beforeMidnight = utcMillis(2026, 12, 11, 23, 59, 50)
        val afterMidnight = utcMillis(2026, 12, 12, 0, 0, 5)

        VideoCallQuotaManager.consumeVideoCallSeconds(
            context = context,
            accountKey = "guest",
            secondsToAdd = 600L,
            nowMs = beforeMidnight,
            timeZone = utc
        )
        assertTrue(VideoCallQuotaManager.isVideoQuotaExhausted(context, "guest", nowMs = beforeMidnight, timeZone = utc))

        // Dès 00h00 le lendemain, les crédits sont réinitialisés
        val nextDayStatus = VideoCallQuotaManager.getStatus(
            context = context,
            accountKey = "guest",
            nowMs = afterMidnight,
            timeZone = utc
        )
        assertEquals(0L, nextDayStatus.usedSecondsToday)
        assertFalse(nextDayStatus.isExhausted)
    }

    @Test
    fun clockRollback_doesNotResetExhaustedQuota() {
        val today = utcMillis(2026, 12, 11, 18, 0, 0)
        val rolledBackYesterday = utcMillis(2026, 12, 10, 18, 0, 0)
        val nextRealDay = utcMillis(2026, 12, 12, 0, 1, 0)

        VideoCallQuotaManager.consumeVideoCallSeconds(
            context = context,
            accountKey = "guest",
            secondsToAdd = 600L,
            nowMs = today,
            timeZone = utc
        )

        // Reculer l'horloge du téléphone à la veille ne réinitialise pas le plafond
        val rolledBackStatus = VideoCallQuotaManager.getStatus(
            context = context,
            accountKey = "guest",
            nowMs = rolledBackYesterday,
            timeZone = utc
        )
        assertEquals(600L, rolledBackStatus.usedSecondsToday)
        assertTrue(rolledBackStatus.isExhausted)

        // Mais le vrai lendemain après 00h00 réinitialise normalement
        val realTomorrowStatus = VideoCallQuotaManager.getStatus(
            context = context,
            accountKey = "guest",
            nowMs = nextRealDay,
            timeZone = utc
        )
        assertEquals(0L, realTomorrowStatus.usedSecondsToday)
        assertFalse(realTomorrowStatus.isExhausted)
    }
}
