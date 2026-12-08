package com.example

import com.example.data.remote.DirectContentInput
import com.example.data.remote.DirectPartInput
import com.example.data.remote.GoogleGeminiDirectClient
import com.example.util.GoogleGeminiLiveCallManager
import com.example.util.SimliAvatarState
import com.example.util.computeSimliReconnectDelayMs
import com.example.util.selectPreferredVideoCodecNames
import com.example.util.selectPreferredVideoCodecs
import com.example.util.shouldSendSimliSkip
import com.example.util.shouldTriggerStreamStallReconnect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveAndSimliCallFixTest {

    @Test
    fun shouldGuardExternalAvatarEcho_preventsInfiniteDeadlockWhenPlaybackFinishIsZero() {
        val lastActivity = 10_000L

        assertTrue(
            GoogleGeminiLiveCallManager.shouldGuardExternalAvatarEcho(
                isVideoMode = true,
                isExternalAvatarActive = true,
                isExternalAvatarSpeaking = true,
                nowMs = 11_000L,
                playbackFinishTimeMs = 0L,
                lastAiServerActivityMs = lastActivity
            )
        )

        assertFalse(
            GoogleGeminiLiveCallManager.shouldGuardExternalAvatarEcho(
                isVideoMode = true,
                isExternalAvatarActive = true,
                isExternalAvatarSpeaking = true,
                nowMs = 12_500L,
                playbackFinishTimeMs = 0L,
                lastAiServerActivityMs = lastActivity
            )
        )

        assertFalse(
            GoogleGeminiLiveCallManager.shouldGuardExternalAvatarEcho(
                isVideoMode = true,
                isExternalAvatarActive = true,
                isExternalAvatarSpeaking = true,
                nowMs = 20_000L,
                playbackFinishTimeMs = 0L,
                lastAiServerActivityMs = 0L
            )
        )
    }

    @Test
    fun shouldGuardExternalAvatarEcho_respectsPlaybackFinishWindowAndVoiceMode() {
        assertTrue(
            GoogleGeminiLiveCallManager.shouldGuardExternalAvatarEcho(
                isVideoMode = true,
                isExternalAvatarActive = true,
                isExternalAvatarSpeaking = true,
                nowMs = 5_800L,
                playbackFinishTimeMs = 5_000L,
                lastAiServerActivityMs = 4_500L
            )
        )

        assertFalse(
            GoogleGeminiLiveCallManager.shouldGuardExternalAvatarEcho(
                isVideoMode = true,
                isExternalAvatarActive = true,
                isExternalAvatarSpeaking = true,
                nowMs = 5_900L,
                playbackFinishTimeMs = 5_000L,
                lastAiServerActivityMs = 4_500L
            )
        )

        assertFalse(
            GoogleGeminiLiveCallManager.shouldGuardExternalAvatarEcho(
                isVideoMode = false,
                isExternalAvatarActive = true,
                isExternalAvatarSpeaking = true,
                nowMs = 5_100L,
                playbackFinishTimeMs = 5_000L,
                lastAiServerActivityMs = 4_500L
            )
        )
    }

    @Test
    fun selectPreferredVideoCodecNames_forcesSoftwareCodecsFirstWhenRequested() {
        val rawCodecs = listOf("H264", "VP9", "HEVC", "VP8", "RTX", "AV1")

        val softwareOnly = selectPreferredVideoCodecNames(rawCodecs, softwareOnly = true)
        assertEquals(listOf("VP8", "VP9", "AV1", "RTX"), softwareOnly)

        val withFallback = selectPreferredVideoCodecNames(rawCodecs, softwareOnly = false)
        assertEquals(listOf("VP8", "VP9", "AV1", "H264", "RTX", "HEVC"), withFallback)

        val onlyHardware = listOf("H264", "HEVC")
        assertEquals(
            listOf("H264", "HEVC"),
            selectPreferredVideoCodecNames(onlyHardware, softwareOnly = true)
        )
    }

    @Test
    fun selectPreferredVideoCodecs_filtersAndOrdersCodecObjects() {
        data class CodecStub(val name: String)
        val codecs = listOf(
            CodecStub("H264"),
            CodecStub("VP9"),
            CodecStub("VP8"),
            CodecStub("AV1")
        )

        val swNames = selectPreferredVideoCodecs(codecs, softwareOnly = true) { it.name }.map { it.name }
        assertEquals(listOf("VP8", "VP9", "AV1"), swNames)

        val allNames = selectPreferredVideoCodecs(codecs, softwareOnly = false) { it.name }.map { it.name }
        assertEquals(listOf("VP8", "VP9", "AV1", "H264"), allNames)
    }

    @Test
    fun buildThinkingConfigForModel_usesCorrectPerModelPayloadAndSkipsAudioModels() {
        val gemini25Config = GoogleGeminiDirectClient.buildThinkingConfigForModel("gemini-2.5-flash", minimizeThinking = true)
        assertEquals("{\"thinkingBudget\":0}", gemini25Config?.toString())

        val gemini3Config = GoogleGeminiDirectClient.buildThinkingConfigForModel("gemini-3.5-flash-lite", minimizeThinking = true)
        assertEquals("{\"thinkingLevel\":\"MINIMAL\"}", gemini3Config?.toString())

        assertNull(GoogleGeminiDirectClient.buildThinkingConfigForModel("gemini-2.5-flash-preview-tts", minimizeThinking = true))
        assertNull(GoogleGeminiDirectClient.buildThinkingConfigForModel("gemini-3.1-flash-live-preview", minimizeThinking = true))
        assertNull(GoogleGeminiDirectClient.buildThinkingConfigForModel("gemini-2.5-flash", minimizeThinking = false))

        val req25 = GoogleGeminiDirectClient.buildRequestJson(
            contents = listOf(DirectContentInput(role = "user", parts = listOf(DirectPartInput(text = "Bonjour")))),
            model = "gemini-2.5-flash",
            minimizeThinking = true
        )
        assertTrue(req25.contains("\"thinkingConfig\":{\"thinkingBudget\":0}"))

        val req3 = GoogleGeminiDirectClient.buildRequestJson(
            contents = listOf(DirectContentInput(role = "user", parts = listOf(DirectPartInput(text = "Bonjour")))),
            model = "gemini-3-flash-preview",
            minimizeThinking = true
        )
        assertTrue(req3.contains("\"thinkingConfig\":{\"thinkingLevel\":\"MINIMAL\"}"))
    }

    @Test
    fun simliStreamStallWatchdog_detectsFrozenStreamWithoutFalsePositives() {
        assertFalse(
            shouldTriggerStreamStallReconnect(
                isActive = true,
                state = SimliAvatarState.LIVE,
                lastFrameAtMs = 10_000L,
                readySinceMs = 8_000L,
                nowMs = 13_000L
            )
        )
        assertTrue(
            shouldTriggerStreamStallReconnect(
                isActive = true,
                state = SimliAvatarState.LIVE,
                lastFrameAtMs = 10_000L,
                readySinceMs = 8_000L,
                nowMs = 15_600L
            )
        )
        assertFalse(
            shouldTriggerStreamStallReconnect(
                isActive = true,
                state = SimliAvatarState.CONNECTING,
                lastFrameAtMs = 10_000L,
                readySinceMs = 8_000L,
                nowMs = 20_000L
            )
        )
        assertFalse(
            shouldTriggerStreamStallReconnect(
                isActive = false,
                state = SimliAvatarState.LIVE,
                lastFrameAtMs = 10_000L,
                readySinceMs = 8_000L,
                nowMs = 20_000L
            )
        )
        assertEquals(450L, computeSimliReconnectDelayMs(1))
        assertEquals(900L, computeSimliReconnectDelayMs(2))
        assertEquals(1_800L, computeSimliReconnectDelayMs(3))
        assertEquals(3_000L, computeSimliReconnectDelayMs(5))
    }

    @Test
    fun simliSkipAndLiveInterrupt_onlyInterruptWhenAvatarActuallySpeaking() {
        assertFalse(
            shouldSendSimliSkip(
                isActive = true,
                isAvatarSpeaking = false,
                expectedPlaybackEndAtMs = 0L,
                lastSkipSentAtMs = 0L,
                nowMs = 10_000L
            )
        )
        assertTrue(
            shouldSendSimliSkip(
                isActive = true,
                isAvatarSpeaking = true,
                expectedPlaybackEndAtMs = 0L,
                lastSkipSentAtMs = 0L,
                nowMs = 10_000L
            )
        )
        assertFalse(
            shouldSendSimliSkip(
                isActive = true,
                isAvatarSpeaking = true,
                expectedPlaybackEndAtMs = 0L,
                lastSkipSentAtMs = 9_800L,
                nowMs = 10_000L
            )
        )

        assertFalse(
            GoogleGeminiLiveCallManager.shouldInterruptExternalAvatarOnServerInterrupt(
                isVideoMode = true,
                isResponseInProgress = false,
                acceptingAiAudio = false,
                isPlaybackWorkerWriting = false,
                hasQueuedPlayback = false,
                isSamSpeakingState = false,
                isExternalAvatarSpeaking = false
            )
        )
        assertTrue(
            GoogleGeminiLiveCallManager.shouldInterruptExternalAvatarOnServerInterrupt(
                isVideoMode = true,
                isResponseInProgress = false,
                acceptingAiAudio = false,
                isPlaybackWorkerWriting = false,
                hasQueuedPlayback = false,
                isSamSpeakingState = false,
                isExternalAvatarSpeaking = true
            )
        )
        assertFalse(
            GoogleGeminiLiveCallManager.shouldInterruptExternalAvatarOnServerInterrupt(
                isVideoMode = false,
                isResponseInProgress = true,
                acceptingAiAudio = true,
                isPlaybackWorkerWriting = true,
                hasQueuedPlayback = true,
                isSamSpeakingState = true,
                isExternalAvatarSpeaking = true
            )
        )
    }
}
