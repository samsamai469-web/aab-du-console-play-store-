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
    fun quotaLimit_switchesFromSimliAtFiveMinAndBlocksTotalAtThirtyMin() {
        val now = utcMillis(2026, 12, 11, 14, 0, 0)

        val initial = VideoCallQuotaManager.getStatus(context, "guest", nowMs = now, timeZone = utc)
        assertEquals(0L, initial.usedSecondsToday)
        assertEquals(0L, initial.simliUsedSecondsToday)
        assertEquals(300L, initial.remainingSimliSeconds)
        assertEquals(1800L, initial.remainingTotalSeconds)
        assertFalse(initial.isSimliExhausted)
        assertFalse(initial.isExhausted)

        // 4m59s sur Simli : encore actif
        val almostSimli = VideoCallQuotaManager.consumeVideoCallSeconds(
            context = context,
            accountKey = "guest",
            secondsToAdd = 299L,
            consumeSimli = true,
            nowMs = now,
            timeZone = utc
        )
        assertEquals(299L, almostSimli.usedSecondsToday)
        assertEquals(299L, almostSimli.simliUsedSecondsToday)
        assertFalse(almostSimli.isSimliExhausted)
        assertFalse(almostSimli.isExhausted)

        // 5m00s : Simli bascule sur l'avatar de secours, mais il reste 25 min sans couper l'appel
        val simliReached = VideoCallQuotaManager.consumeVideoCallSeconds(
            context = context,
            accountKey = "guest",
            secondsToAdd = 1L,
            consumeSimli = true,
            nowMs = now,
            timeZone = utc
        )
        assertEquals(300L, simliReached.usedSecondsToday)
        assertEquals(300L, simliReached.simliUsedSecondsToday)
        assertTrue(simliReached.isSimliExhausted)
        assertFalse(simliReached.isExhausted)
        assertEquals(1500L, simliReached.remainingTotalSeconds)
        assertTrue(VideoCallQuotaManager.isSimliQuotaExhausted(context, "guest", nowMs = now, timeZone = utc))
        assertFalse(VideoCallQuotaManager.isVideoQuotaExhausted(context, "guest", nowMs = now, timeZone = utc))

        // 24m59s supplémentaires sur l'avatar de secours (total = 29m59s)
        val almostTotal = VideoCallQuotaManager.consumeVideoCallSeconds(
            context = context,
            accountKey = "guest",
            secondsToAdd = 1499L,
            consumeSimli = false,
            nowMs = now,
            timeZone = utc
        )
        assertEquals(1799L, almostTotal.usedSecondsToday)
        assertEquals(300L, almostTotal.simliUsedSecondsToday)
        assertFalse(almostTotal.isExhausted)

        // 30m00s : plafond quotidien total atteint
        val totalReached = VideoCallQuotaManager.consumeVideoCallSeconds(
            context = context,
            accountKey = "guest",
            secondsToAdd = 1L,
            consumeSimli = false,
            nowMs = now,
            timeZone = utc
        )
        assertEquals(1800L, totalReached.usedSecondsToday)
        assertEquals(300L, totalReached.simliUsedSecondsToday)
        assertTrue(totalReached.isSimliExhausted)
        assertTrue(totalReached.isExhausted)
        assertTrue(VideoCallQuotaManager.isVideoQuotaExhausted(context, "guest", nowMs = now, timeZone = utc))
    }

    @Test
    fun shortAlarmPcm_hasExact100MsDurationAndNonSilentWaveform() {
        val pcm = VideoCallQuotaManager.buildShortAlarmPcm24k(VideoCallQuotaManager.TRANSITION_ALARM_DURATION_MS)
        // 0,10 s à 24 000 Hz mono 16-bit = 2400 échantillons = 4800 octets
        assertEquals(4800, pcm.size)
        assertTrue(pcm.any { it.toInt() != 0 })
    }

    @Test
    fun guestAndAccountMerge_preventsBypassWhenCreatingAccountOrSigningOut() {
        val now = utcMillis(2026, 12, 11, 15, 0, 0)

        // L'utilisateur consomme les 5 min Simli + 25 min secours = 30 min en mode invité
        VideoCallQuotaManager.consumeVideoCallSeconds(
            context = context,
            accountKey = "guest",
            secondsToAdd = 300L,
            consumeSimli = true,
            nowMs = now,
            timeZone = utc
        )
        VideoCallQuotaManager.consumeVideoCallSeconds(
            context = context,
            accountKey = "guest",
            secondsToAdd = 1500L,
            consumeSimli = false,
            nowMs = now,
            timeZone = utc
        )
        assertTrue(VideoCallQuotaManager.isVideoQuotaExhausted(context, "guest", nowMs = now, timeZone = utc))

        // Il crée ensuite un tout nouveau compte sur le même appareil : les deux quotas restent appliqués
        val newAccountStatus = VideoCallQuotaManager.getStatus(
            context = context,
            accountKey = "google_new_account_001",
            nowMs = now,
            timeZone = utc
        )
        assertEquals(1800L, newAccountStatus.usedSecondsToday)
        assertEquals(300L, newAccountStatus.simliUsedSecondsToday)
        assertTrue(newAccountStatus.isSimliExhausted)
        assertTrue(newAccountStatus.isExhausted)

        // Et un compte qui consomme 1800s puis repasse en invité reste bloqué aussi
        VideoCallQuotaManager.clearForTests(context)
        VideoCallQuotaManager.consumeVideoCallSeconds(
            context = context,
            accountKey = "user_primary_999",
            secondsToAdd = 300L,
            consumeSimli = true,
            nowMs = now,
            timeZone = utc
        )
        VideoCallQuotaManager.consumeVideoCallSeconds(
            context = context,
            accountKey = "user_primary_999",
            secondsToAdd = 1500L,
            consumeSimli = false,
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
            secondsToAdd = 300L,
            consumeSimli = true,
            nowMs = beforeMidnight,
            timeZone = utc
        )
        VideoCallQuotaManager.consumeVideoCallSeconds(
            context = context,
            accountKey = "guest",
            secondsToAdd = 1500L,
            consumeSimli = false,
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
        assertEquals(0L, nextDayStatus.simliUsedSecondsToday)
        assertFalse(nextDayStatus.isSimliExhausted)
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
            secondsToAdd = 300L,
            consumeSimli = true,
            nowMs = today,
            timeZone = utc
        )
        VideoCallQuotaManager.consumeVideoCallSeconds(
            context = context,
            accountKey = "guest",
            secondsToAdd = 1500L,
            consumeSimli = false,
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
        assertEquals(1800L, rolledBackStatus.usedSecondsToday)
        assertEquals(300L, rolledBackStatus.simliUsedSecondsToday)
        assertTrue(rolledBackStatus.isExhausted)

        // Mais le vrai lendemain après 00h00 réinitialise normalement
        val realTomorrowStatus = VideoCallQuotaManager.getStatus(
            context = context,
            accountKey = "guest",
            nowMs = nextRealDay,
            timeZone = utc
        )
        assertEquals(0L, realTomorrowStatus.usedSecondsToday)
        assertEquals(0L, realTomorrowStatus.simliUsedSecondsToday)
        assertFalse(realTomorrowStatus.isExhausted)
    }
}
