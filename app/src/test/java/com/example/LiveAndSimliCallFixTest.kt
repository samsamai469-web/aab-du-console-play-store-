package com.example

import com.example.data.remote.DirectContentInput
import com.example.data.remote.DirectPartInput
import com.example.data.remote.GoogleGeminiDirectClient
import com.example.ui.components.AvatarGesture
import com.example.ui.components.SamAvatarAnimationController
import com.example.ui.components.buildAvatarSyncJsCall
import com.example.ui.components.compileFrenchLipSyncSequence
import com.example.ui.components.expandFrenchForLipSync
import com.example.ui.components.hasNonBlackSampledPixels
import com.example.ui.components.shouldAttachSimliVideoTrack
import com.example.ui.components.shouldKeepVideoVisualDuringTransition
import com.example.ui.components.shouldUseFallbackHtmlAvatar
import com.example.util.GoogleGeminiLiveCallManager
import com.example.util.SimliAvatarState
import com.example.util.computeSimliReconnectDelayMs
import com.example.util.enhanceOfferSdpForVideoSharpness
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
                nowMs = 6_200L,
                playbackFinishTimeMs = 5_000L,
                lastAiServerActivityMs = 4_500L
            )
        )

        assertFalse(
            GoogleGeminiLiveCallManager.shouldGuardExternalAvatarEcho(
                isVideoMode = true,
                isExternalAvatarActive = true,
                isExternalAvatarSpeaking = true,
                nowMs = 6_350L,
                playbackFinishTimeMs = 5_000L,
                lastAiServerActivityMs = 4_500L
            )
        )

        assertFalse(
            GoogleGeminiLiveCallManager.shouldGuardExternalAvatarEcho(
                isVideoMode = true,
                isExternalAvatarActive = true,
                isExternalAvatarSpeaking = false,
                nowMs = 5_200L,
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
        // Ne se déclenche jamais pendant le silence ou quand l'utilisateur parle (> 25s)
        assertFalse(
            shouldTriggerStreamStallReconnect(
                isActive = true,
                state = SimliAvatarState.LIVE,
                isAiSpeaking = false,
                lastFrameAtMs = 10_000L,
                readySinceMs = 8_000L,
                nowMs = 35_000L
            )
        )
        // Ne se déclenche pas à 5.6s ni à 14.999s même pendant la parole IA
        assertFalse(
            shouldTriggerStreamStallReconnect(
                isActive = true,
                state = SimliAvatarState.LIVE,
                isAiSpeaking = true,
                lastFrameAtMs = 10_000L,
                readySinceMs = 8_000L,
                nowMs = 15_600L
            )
        )
        assertFalse(
            shouldTriggerStreamStallReconnect(
                isActive = true,
                state = SimliAvatarState.LIVE,
                isAiSpeaking = true,
                lastFrameAtMs = 10_000L,
                readySinceMs = 8_000L,
                nowMs = 24_999L
            )
        )
        // Se déclenche uniquement à >= 15s sans image pendant la parole active de l'IA
        assertTrue(
            shouldTriggerStreamStallReconnect(
                isActive = true,
                state = SimliAvatarState.LIVE,
                isAiSpeaking = true,
                lastFrameAtMs = 10_000L,
                readySinceMs = 8_000L,
                nowMs = 25_000L
            )
        )
        assertFalse(
            shouldTriggerStreamStallReconnect(
                isActive = true,
                state = SimliAvatarState.CONNECTING,
                isAiSpeaking = true,
                lastFrameAtMs = 10_000L,
                readySinceMs = 8_000L,
                nowMs = 40_000L
            )
        )
        assertFalse(
            shouldTriggerStreamStallReconnect(
                isActive = false,
                state = SimliAvatarState.LIVE,
                isAiSpeaking = true,
                lastFrameAtMs = 10_000L,
                readySinceMs = 8_000L,
                nowMs = 40_000L
            )
        )
        assertEquals(450L, computeSimliReconnectDelayMs(1))
        assertEquals(900L, computeSimliReconnectDelayMs(2))
        assertEquals(1_800L, computeSimliReconnectDelayMs(3))
        assertEquals(3_000L, computeSimliReconnectDelayMs(5))
    }

    @Test
    fun simliAvatarContinuity_keepsTrackAttachedDuringReconnectAndRejectsBlackSnapshots() {
        assertTrue(shouldAttachSimliVideoTrack(SimliAvatarState.LIVE, hasTrack = true, hasEglContext = true))
        assertTrue(shouldAttachSimliVideoTrack(SimliAvatarState.CONNECTING, hasTrack = true, hasEglContext = true))
        assertTrue(shouldAttachSimliVideoTrack(SimliAvatarState.ERROR, hasTrack = true, hasEglContext = true))
        assertFalse(shouldAttachSimliVideoTrack(SimliAvatarState.KEY_MISSING, hasTrack = true, hasEglContext = true))
        assertFalse(shouldAttachSimliVideoTrack(SimliAvatarState.IDLE, hasTrack = true, hasEglContext = true))
        assertFalse(shouldAttachSimliVideoTrack(SimliAvatarState.CONNECTING, hasTrack = false, hasEglContext = true))

        // Aucun retour au logo S pendant CONNECTING ou ERROR tant qu'un snapshot valide existe
        assertTrue(shouldKeepVideoVisualDuringTransition(SimliAvatarState.LIVE, hasLiveVideo = true, hasValidSnapshot = false))
        assertTrue(shouldKeepVideoVisualDuringTransition(SimliAvatarState.CONNECTING, hasLiveVideo = false, hasValidSnapshot = true))
        assertTrue(shouldKeepVideoVisualDuringTransition(SimliAvatarState.ERROR, hasLiveVideo = false, hasValidSnapshot = true))
        assertFalse(shouldKeepVideoVisualDuringTransition(SimliAvatarState.CONNECTING, hasLiveVideo = false, hasValidSnapshot = false))
        assertFalse(shouldKeepVideoVisualDuringTransition(SimliAvatarState.KEY_MISSING, hasLiveVideo = false, hasValidSnapshot = true))
        assertFalse(shouldKeepVideoVisualDuringTransition(SimliAvatarState.IDLE, hasLiveVideo = false, hasValidSnapshot = true))

        // Rejet des captures noires / transparentes / bruit sombre
        val allBlack = IntArray(64) { 0xFF000000.toInt() }
        val allTransparent = IntArray(64) { 0x00000000 }
        val darkNoise = IntArray(64) { 0xFF0A0A0A.toInt() }
        val realFrame = IntArray(64) { idx -> if (idx % 2 == 0) 0xFF2B2F36.toInt() else 0xFFD9B496.toInt() }
        assertFalse(hasNonBlackSampledPixels(IntArray(0)))
        assertFalse(hasNonBlackSampledPixels(allBlack))
        assertFalse(hasNonBlackSampledPixels(allTransparent))
        assertFalse(hasNonBlackSampledPixels(darkNoise))
        assertTrue(hasNonBlackSampledPixels(realFrame))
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

    @Test
    fun enhanceOfferSdpForVideoSharpness_addsBitrateAndBandwidthToVideoSectionOnly() {
        val rawSdp = listOf(
            "v=0",
            "o=- 123 2 IN IP4 127.0.0.1",
            "s=-",
            "m=audio 9 UDP/TLS/RTP/SAVPF 111",
            "c=IN IP4 0.0.0.0",
            "a=rtpmap:111 opus/48000/2",
            "m=video 9 UDP/TLS/RTP/SAVPF 96 98",
            "c=IN IP4 0.0.0.0",
            "a=rtpmap:96 VP8/90000",
            "a=rtpmap:98 VP9/90000",
            "a=fmtp:98 profile-id=0"
        ).joinToString("\r\n")

        val enhanced = enhanceOfferSdpForVideoSharpness(rawSdp)
        assertTrue(enhanced.contains("b=AS:2500\r\n"))
        assertTrue(enhanced.contains("a=fmtp:96 x-google-min-bitrate=1000;x-google-start-bitrate=1800;x-google-max-bitrate=3500"))
        assertTrue(enhanced.contains("a=fmtp:98 profile-id=0;x-google-min-bitrate=1000;x-google-start-bitrate=1800;x-google-max-bitrate=3500"))
        // La section audio ne doit pas être modifiée
        val audioSection = enhanced.substringBefore("m=video ")
        assertFalse(audioSection.contains("b=AS:2500"))
        assertFalse(audioSection.contains("x-google-start-bitrate"))
    }

    @Test
    fun shouldUseFallbackHtmlAvatar_activatesOnlyWhenSimliUnavailableWithoutLiveVideo() {
        assertTrue(shouldUseFallbackHtmlAvatar(SimliAvatarState.KEY_MISSING, hasLiveVideo = false))
        assertTrue(shouldUseFallbackHtmlAvatar(SimliAvatarState.ERROR, hasLiveVideo = false))
        assertTrue(shouldUseFallbackHtmlAvatar(SimliAvatarState.LIVE, hasLiveVideo = true, forceFallbackAvatar = true))
        assertFalse(
            shouldKeepVideoVisualDuringTransition(
                SimliAvatarState.LIVE,
                hasLiveVideo = true,
                hasValidSnapshot = true,
                forceFallbackAvatar = true
            )
        )

        assertFalse(shouldUseFallbackHtmlAvatar(SimliAvatarState.LIVE, hasLiveVideo = false))
        assertFalse(shouldUseFallbackHtmlAvatar(SimliAvatarState.CONNECTING, hasLiveVideo = false))
        assertFalse(shouldUseFallbackHtmlAvatar(SimliAvatarState.IDLE, hasLiveVideo = false))
        assertFalse(shouldUseFallbackHtmlAvatar(SimliAvatarState.ERROR, hasLiveVideo = true))
        assertFalse(shouldUseFallbackHtmlAvatar(SimliAvatarState.KEY_MISSING, hasLiveVideo = true))
    }

    @Test
    fun resolveVideoCallVoiceName_usesMaleVoiceForFallbackAvatarAndFemaleSaraForSimli() {
        assertEquals(
            "Aoede",
            GoogleGeminiLiveCallManager.resolveVideoCallVoiceName(
                isVideoMode = true,
                useMaleFallbackAvatar = false
            )
        )
        assertEquals(
            "Puck",
            GoogleGeminiLiveCallManager.resolveVideoCallVoiceName(
                isVideoMode = true,
                useMaleFallbackAvatar = true
            )
        )
        assertEquals(
            "Puck",
            GoogleGeminiLiveCallManager.resolveVideoCallVoiceName(
                isVideoMode = false,
                useMaleFallbackAvatar = false
            )
        )
        assertEquals(
            "Puck",
            GoogleGeminiLiveCallManager.resolveVideoCallVoiceName(
                isVideoMode = false,
                useMaleFallbackAvatar = true
            )
        )
    }

    @Test
    fun buildAvatarSyncJsCall_clampsLevelAndSafelyEscapesFrenchTranscript() {
        val js = buildAvatarSyncJsCall(
            isSpeaking = true,
            soundLevel = 1.45f,
            transcript = "Bonjour \"Sam\" ! C'est l'heure\ndu direct.",
            gestureName = "GREETING_WAVE",
            playbackProgress = 0.625f
        )
        assertTrue(js.startsWith("window.avatarSyncLive&&window.avatarSyncLive(true,1.0,"))
        assertTrue(js.contains("\\\"Sam\\\""))
        assertTrue(js.contains("\\n"))
        assertTrue(js.endsWith(",\"GREETING_WAVE\",0.625);"))

        val silentJs = buildAvatarSyncJsCall(
            isSpeaking = false,
            soundLevel = -0.3f,
            transcript = "",
            gestureName = "ATTENTIVE_LISTENING",
            playbackProgress = 0.9f
        )
        assertEquals(
            "window.avatarSyncLive&&window.avatarSyncLive(false,0.0,\"\",\"ATTENTIVE_LISTENING\",-1.0);",
            silentJs
        )
    }

    @Test
    fun resolveAcousticSampleFrame_compensatesBufferLagAndHandlesZeroOrOverflowHead() {
        // Cas normal : 4800 frames écrites, tête AudioTrack à 3200 -> 1600 frames en tampon -> retourne 3200
        assertEquals(
            3_200L,
            GoogleGeminiLiveCallManager.resolveAcousticSampleFrame(
                totalFramesWritten = 4_800L,
                playbackHeadFrames = 3_200L,
                maxBufferFrames = 4_800L
            )
        )
        // Si tête AudioTrack vaut 0 (ex: émulateur/repli), retourne totalFramesWritten
        assertEquals(
            4_800L,
            GoogleGeminiLiveCallManager.resolveAcousticSampleFrame(
                totalFramesWritten = 4_800L,
                playbackHeadFrames = 0L,
                maxBufferFrames = 4_800L
            )
        )
        // Plafonne le décalage maximal au taille tampon AudioTrack
        assertEquals(
            5_200L,
            GoogleGeminiLiveCallManager.resolveAcousticSampleFrame(
                totalFramesWritten = 10_000L,
                playbackHeadFrames = 1_000L,
                maxBufferFrames = 4_800L
            )
        )
    }

    @Test
    fun nativeLipSyncEngine_expandsFrenchNumbersAndDrivesArticulationCleanly() {
        val expanded = expandFrenchForLipSync("Rdv à 14h30 avec 25 % de remise.")
        assertTrue(expanded.contains("quatorze heures trente"))
        assertTrue(expanded.contains("vingt cinq pour cent"))

        val compiled = compileFrenchLipSyncSequence("Bonjour papa")
        assertTrue(compiled.segments.isNotEmpty())
        assertTrue(compiled.totalUnits > 5f)
        // Le 'b' initial de Bonjour doit déclencher une fermeture bilabiale (lipPress)
        assertTrue(compiled.segments.any { it.lipPress > 0.8f })
        // Le 'ou' / 'o' doit déclencher un arrondissement des lèvres (pucker)
        assertTrue(compiled.segments.any { it.pucker > 0.7f })

        val controller = SamAvatarAnimationController()
        controller.updateTranscript(isSpeaking = true, transcript = "Bonjour Sam, 25 minutes")
        var maxOpen = 0f
        for (stepIdx in 0..20) {
            val pose = controller.step(
                nowMs = 1_000.0 + stepIdx * 16.0,
                isSpeaking = true,
                rawSoundLevel = 0.75f,
                audioProgress = stepIdx / 20f,
                gesture = AvatarGesture.GREETING_WAVE
            )
            assertFalse(pose.open.isNaN())
            assertFalse(pose.width.isNaN())
            assertTrue(pose.eyeLidOpen in 0.01f..1.01f)
            if (pose.open > maxOpen) maxOpen = pose.open
        }
        assertTrue(maxOpen > 0.1f)
    }
}
