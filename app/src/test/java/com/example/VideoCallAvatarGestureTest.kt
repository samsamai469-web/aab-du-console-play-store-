package com.example

import com.example.ui.components.AvatarGesture
import com.example.ui.components.VideoCallLayoutMode
import com.example.ui.components.VoiceCallState
import com.example.ui.components.computeWhatsAppPipSizeDp
import com.example.ui.components.inferAvatarGesture
import com.example.ui.components.selectPreferredVideoFpsRange
import com.example.ui.components.swapVideoCallLayoutMode
import com.example.util.resample24kTo16kPcm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoCallAvatarGestureTest {

    @Test
    fun inferAvatarGesture_matchesHumanConversationStates() {
        assertEquals(
            AvatarGesture.RESTING_NAP,
            inferAvatarGesture(
                callState = VoiceCallState.USER_SPEAKING,
                aiTranscript = "",
                userTranscript = "",
                isResting = true
            )
        )

        assertEquals(
            AvatarGesture.THINKING_REFLECTIVE,
            inferAvatarGesture(
                callState = VoiceCallState.THINKING,
                aiTranscript = "",
                userTranscript = "Comment faire ça ?",
                isResting = false
            )
        )

        assertEquals(
            AvatarGesture.GREETING_WAVE,
            inferAvatarGesture(
                callState = VoiceCallState.SAM_SPEAKING,
                aiTranscript = "Salut ! Content de te voir.",
                userTranscript = "Salut Sam",
                isResting = false
            )
        )

        assertEquals(
            AvatarGesture.LAUGHING_WARM,
            inferAvatarGesture(
                callState = VoiceCallState.SAM_SPEAKING,
                aiTranscript = "Haha oui c'est très drôle !",
                userTranscript = "",
                isResting = false
            )
        )

        assertEquals(
            AvatarGesture.DEMONSTRATING,
            inferAvatarGesture(
                callState = VoiceCallState.SAM_SPEAKING,
                aiTranscript = "Regarde, tu fais comme ça étape par étape.",
                userTranscript = "",
                isResting = false
            )
        )

        assertEquals(
            AvatarGesture.AGREEING_NOD,
            inferAvatarGesture(
                callState = VoiceCallState.SAM_SPEAKING,
                aiTranscript = "Oui, tout à fait !",
                userTranscript = "",
                isResting = false
            )
        )

        assertEquals(
            AvatarGesture.SPEAKING_CONVERSATIONAL,
            inferAvatarGesture(
                callState = VoiceCallState.SAM_SPEAKING,
                aiTranscript = "Voici la réponse à ta question.",
                userTranscript = "",
                isResting = false
            )
        )

        assertEquals(
            AvatarGesture.ATTENTIVE_LISTENING,
            inferAvatarGesture(
                callState = VoiceCallState.USER_SPEAKING,
                aiTranscript = "",
                userTranscript = "",
                isResting = false
            )
        )
    }

    @Test
    fun resample24kTo16kPcm_producesExpectedSampleRatio() {
        val sampleCount24k = 480 // 20 ms @ 24 kHz
        val pcm24k = ByteArray(sampleCount24k * 2)
        for (i in 0 until sampleCount24k) {
            val v = ((i * 50) % 10000).toShort()
            pcm24k[i * 2] = (v.toInt() and 0xFF).toByte()
            pcm24k[i * 2 + 1] = ((v.toInt() shr 8) and 0xFF).toByte()
        }

        val pcm16k = resample24kTo16kPcm(pcm24k)
        assertEquals(320 * 2, pcm16k.size) // 20 ms @ 16 kHz = 320 samples = 640 bytes
        assertTrue(resample24kTo16kPcm(ByteArray(0)).isEmpty())
    }

    @Test
    fun whatsAppVideoCallLayout_uses104x176PipAndSwapsOnTap() {
        val (pipW, pipH) = computeWhatsAppPipSizeDp(390f, 650f)
        assertEquals(104f, pipW, 0.001f)
        assertEquals(176f, pipH, 0.001f)

        val (compactW, compactH) = computeWhatsAppPipSizeDp(280f, 400f)
        assertEquals(78.4f, compactW, 0.1f)
        assertEquals(136f, compactH, 0.1f)

        var mode = VideoCallLayoutMode.AVATAR_MAIN
        mode = swapVideoCallLayoutMode(mode)
        assertEquals(VideoCallLayoutMode.USER_MAIN, mode)

        mode = swapVideoCallLayoutMode(mode)
        assertEquals(VideoCallLayoutMode.AVATAR_MAIN, mode)
    }

    @Test
    fun selectPreferredVideoFpsRange_prefersSmooth30FpsWithoutStarvingLowLight() {
        val ranges = listOf(
            7 to 30,
            15 to 15,
            15 to 30,
            24 to 30,
            30 to 30
        )
        assertEquals(24 to 30, selectPreferredVideoFpsRange(ranges))

        val fixedOnly = listOf(15 to 15, 30 to 30)
        assertEquals(30 to 30, selectPreferredVideoFpsRange(fixedOnly))
    }
}
