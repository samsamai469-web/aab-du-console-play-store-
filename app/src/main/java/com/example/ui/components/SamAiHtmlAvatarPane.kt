package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag

private fun escapeJsStringLiteral(value: String): String = buildString(value.length + 4) {
    append('"')
    for (ch in value) {
        when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            '\b' -> append("\\b")
            '\u000C' -> append("\\f")
            '<' -> append("\\u003C")
            '>' -> append("\\u003E")
            '\u2028' -> append("\\u2028")
            '\u2029' -> append("\\u2029")
            else -> if (ch.code < 0x20) {
                append("\\u")
                append(ch.code.toString(16).padStart(4, '0'))
            } else {
                append(ch)
            }
        }
    }
    append('"')
}

/**
 * Formate de façon sûre un appel de synchronisation texte/amplitude.
 */
internal fun buildAvatarSyncJsCall(
    isSpeaking: Boolean,
    soundLevel: Float,
    transcript: String,
    gestureName: String,
    playbackProgress: Float = -1f
): String {
    val safeLevel = soundLevel.coerceIn(0f, 1f)
    val safeProgress = if (isSpeaking && playbackProgress in 0f..1f) playbackProgress else -1f
    val quotedTranscript = escapeJsStringLiteral(transcript)
    val quotedGesture = escapeJsStringLiteral(gestureName)
    return "window.avatarSyncLive&&window.avatarSyncLive($isSpeaking,$safeLevel,$quotedTranscript,$quotedGesture,$safeProgress);"
}

/**
 * Affiche le personnage de secours 100 % en Canvas natif Jetpack Compose (zéro WebView,
 * zéro artefact de tuilage GPU sous émulateur, zéro latence d'initialisation, zéro bouton),
 * piloté à 60 fps par le flux audio réel PCM et les phonèmes français de Sam AI.
 */
@Composable
fun SamAiHtmlAvatarPane(
    gesture: AvatarGesture,
    callState: VoiceCallState,
    activeSoundLevelProvider: () -> Float,
    aiTranscript: String,
    isInteractive: Boolean,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
    isDormant: Boolean = false,
    playbackProgressProvider: () -> Float = { -1f }
) {
    // Conserve la phrase active tant que l'audio Gemini continue d'être lu après turnComplete.
    var latchedTranscript by remember { mutableStateOf("") }
    val isSpeaking = callState == VoiceCallState.SAM_SPEAKING
    LaunchedEffect(isSpeaking, aiTranscript) {
        val clean = aiTranscript.trim()
        if (isSpeaking) {
            if (clean.isNotEmpty()) {
                latchedTranscript = clean
            }
        } else {
            latchedTranscript = ""
        }
    }

    val currentSpeaking by rememberUpdatedState(isSpeaking)
    val currentTranscript by rememberUpdatedState(
        if (isSpeaking) (aiTranscript.trim().ifEmpty { latchedTranscript }) else ""
    )
    val currentGesture by rememberUpdatedState(gesture)
    val currentSoundProvider by rememberUpdatedState(activeSoundLevelProvider)
    val currentProgressProvider by rememberUpdatedState(playbackProgressProvider)

    val controller = remember { SamAvatarAnimationController() }
    val canvasResources = remember { SamAvatarCanvasResources() }
    var pose by remember { mutableStateOf(AvatarArticulationPose()) }

    LaunchedEffect(isSpeaking, currentTranscript) {
        controller.updateTranscript(isSpeaking = isSpeaking, transcript = currentTranscript)
    }

    LaunchedEffect(controller, isDormant) {
        if (isDormant) {
            controller.resetTiming()
            return@LaunchedEffect
        }
        controller.resetTiming()
        while (true) {
            withFrameNanos { frameNanos ->
                val speakingNow = currentSpeaking
                val level = if (speakingNow) currentSoundProvider().coerceIn(0f, 1f) else 0f
                val rawProgress = if (speakingNow) currentProgressProvider() else -1f
                val progress = if (speakingNow && rawProgress in 0f..1f) rawProgress else -1f
                controller.updateTranscript(isSpeaking = speakingNow, transcript = currentTranscript)
                pose = controller.step(
                    nowMs = frameNanos / 1_000_000.0,
                    isSpeaking = speakingNow,
                    rawSoundLevel = level,
                    audioProgress = progress,
                    gesture = currentGesture
                )
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("pane_sam_ai_html_fallback_avatar")
    ) {
        if (!isDormant) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawSamAvatarFrame(res = canvasResources, pose = pose)
            }
        }
        if (isInteractive) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        enabled = true,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onTap
                    )
            )
        }
    }
}
