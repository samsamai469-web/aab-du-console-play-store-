package com.example

import com.example.ui.components.AvatarGesture
import com.example.ui.components.VoiceCallState
import com.example.ui.components.inferAvatarGesture
import org.junit.Assert.assertEquals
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
}
