package com.example.ui.components

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.opengl.EGL14
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.TextureView
import android.view.ViewGroup
import android.view.WindowManager
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.TorchState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.NightsStay
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.SentimentVerySatisfied
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.filled.WavingHand
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.util.FrenchSpeechAndSubtitleHelper
import com.example.util.SimliAvatarState
import com.example.util.UserErrorSanitizer
import kotlinx.coroutines.delay
import org.webrtc.EglBase
import org.webrtc.EglRenderer
import org.webrtc.GlRectDrawer
import org.webrtc.RendererCommon
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.sin

private const val VIDEO_CALL_TAG = "SamAiVideoCall"
private const val INACTIVITY_REST_TIMEOUT_MS = 18_000L

/**
 * Attitudes humaines naturelles synchronisées avec la parole et le contexte de l'appel vidéo.
 * Le visage réel de Sam AI reste 100 % intact : aucune surcouche artificielle ni déformation.
 */
enum class AvatarGesture(val badgeLabel: String) {
    ATTENTIVE_LISTENING("À l'écoute"),
    SPEAKING_CONVERSATIONAL("Parle avec vous"),
    DEMONSTRATING("Explique le geste"),
    GREETING_WAVE("Vous salue"),
    LAUGHING_WARM("Rit avec vous"),
    AGREEING_NOD("Approuve"),
    THINKING_REFLECTIVE("Réfléchit..."),
    RESTING_NAP("Petite sieste • Touchez pour réveiller")
}

internal fun hasNonBlackSampledPixels(argbPixels: IntArray): Boolean {
    if (argbPixels.isEmpty()) return false
    var nonBlackCount = 0
    var maxLuma = 0
    for (px in argbPixels) {
        val alpha = (px ushr 24) and 0xFF
        if (alpha < 16) continue
        val r = (px ushr 16) and 0xFF
        val g = (px ushr 8) and 0xFF
        val b = px and 0xFF
        val luma = (299 * r + 587 * g + 114 * b) / 1000
        if (luma > maxLuma) maxLuma = luma
        if (maxOf(r, g, b) > 18 || luma > 14) {
            nonBlackCount++
        }
    }
    val minRequiredPixels = maxOf(1, minOf(4, argbPixels.size / 12))
    return nonBlackCount >= minRequiredPixels && maxLuma >= 24
}

internal fun shouldAttachSimliVideoTrack(
    simliState: SimliAvatarState,
    hasTrack: Boolean,
    hasEglContext: Boolean
): Boolean {
    if (!hasTrack || !hasEglContext) return false
    return simliState == SimliAvatarState.LIVE ||
        simliState == SimliAvatarState.CONNECTING ||
        simliState == SimliAvatarState.ERROR
}

internal fun shouldKeepVideoVisualDuringTransition(
    simliState: SimliAvatarState,
    hasLiveVideo: Boolean,
    hasValidSnapshot: Boolean,
    forceFallbackAvatar: Boolean = false
): Boolean {
    if (forceFallbackAvatar) return false
    if (simliState == SimliAvatarState.KEY_MISSING || simliState == SimliAvatarState.IDLE) {
        return false
    }
    return hasLiveVideo || hasValidSnapshot
}

internal fun shouldUseFallbackHtmlAvatar(
    simliState: SimliAvatarState,
    hasLiveVideo: Boolean,
    forceFallbackAvatar: Boolean = false
): Boolean {
    if (forceFallbackAvatar) return true
    if (hasLiveVideo) return false
    return simliState == SimliAvatarState.KEY_MISSING || simliState == SimliAvatarState.ERROR
}

enum class VideoCallLayoutMode {
    AVATAR_MAIN,
    USER_MAIN
}

internal fun swapVideoCallLayoutMode(current: VideoCallLayoutMode): VideoCallLayoutMode =
    if (current == VideoCallLayoutMode.AVATAR_MAIN) {
        VideoCallLayoutMode.USER_MAIN
    } else {
        VideoCallLayoutMode.AVATAR_MAIN
    }

internal fun computeWhatsAppPipSizeDp(maxWidthDp: Float, maxHeightDp: Float): Pair<Float, Float> {
    val pipW = minOf(104f, (maxWidthDp * 0.28f).coerceAtLeast(72f))
    val pipH = minOf(176f, (maxHeightDp * 0.34f).coerceAtLeast(120f))
    return pipW to pipH
}

internal fun selectPreferredVideoFpsRange(availableRanges: List<Pair<Int, Int>>): Pair<Int, Int>? {
    if (availableRanges.isEmpty()) return null
    val valid = availableRanges.filter { (low, high) -> low > 0 && high >= low }
    if (valid.isEmpty()) return null
    return valid
        .filter { (low, high) -> high in 28..35 && low in 15..24 }
        .maxWithOrNull(compareBy<Pair<Int, Int>> { it.first }.thenBy { it.second })
        ?: valid.firstOrNull { (low, high) -> high in 28..35 && low == high }
        ?: valid.filter { (_, high) -> high in 28..35 }
            .maxWithOrNull(compareBy<Pair<Int, Int>> { it.first }.thenBy { it.second })
        ?: valid.maxWithOrNull(compareBy<Pair<Int, Int>> { it.second }.thenBy { it.first })
}

internal fun inferAvatarGesture(
    callState: VoiceCallState,
    aiTranscript: String,
    userTranscript: String,
    isResting: Boolean
): AvatarGesture {
    if (isResting && callState == VoiceCallState.USER_SPEAKING && aiTranscript.isBlank() && userTranscript.isBlank()) {
        return AvatarGesture.RESTING_NAP
    }
    if (callState == VoiceCallState.THINKING) {
        return AvatarGesture.THINKING_REFLECTIVE
    }

    val combinedLower = "${userTranscript.lowercase(Locale.ROOT)} ${aiTranscript.lowercase(Locale.ROOT)}".trim()
    val aiLower = aiTranscript.lowercase(Locale.ROOT)
    val userLower = userTranscript.lowercase(Locale.ROOT)

    val isLaughing = combinedLower.contains("haha") ||
        combinedLower.contains("hehe") ||
        combinedLower.contains("héhé") ||
        combinedLower.contains("hihi") ||
        combinedLower.contains("mdr") ||
        combinedLower.contains("lol") ||
        combinedLower.contains("drôle") ||
        combinedLower.contains("rigol") ||
        combinedLower.contains("souri")

    val isGreeting = userLower.contains("salut") ||
        userLower.contains("bonjour") ||
        userLower.contains("coucou") ||
        userLower.contains("main") ||
        aiLower.startsWith("salut") ||
        aiLower.startsWith("bonjour") ||
        aiLower.contains("enchanté") ||
        aiLower.contains("content de te voir")

    val isDemonstrating = aiLower.contains("comme ça") ||
        aiLower.contains("regarde") ||
        aiLower.contains("fais comme") ||
        aiLower.contains("tiens comme") ||
        aiLower.contains("à gauche") ||
        aiLower.contains("à droite") ||
        aiLower.contains("étape") ||
        aiLower.contains("montre")

    val isAgreeing = aiLower.startsWith("oui") ||
        aiLower.startsWith("exact") ||
        aiLower.startsWith("d'accord") ||
        aiLower.startsWith("tout à fait") ||
        aiLower.startsWith("parfait") ||
        aiLower.startsWith("bravo")

    return when {
        isLaughing && (callState == VoiceCallState.SAM_SPEAKING || userLower.isNotBlank()) -> AvatarGesture.LAUGHING_WARM
        isGreeting && (callState == VoiceCallState.SAM_SPEAKING || userLower.isNotBlank()) -> AvatarGesture.GREETING_WAVE
        callState == VoiceCallState.SAM_SPEAKING && isDemonstrating -> AvatarGesture.DEMONSTRATING
        callState == VoiceCallState.SAM_SPEAKING && isAgreeing -> AvatarGesture.AGREEING_NOD
        callState == VoiceCallState.SAM_SPEAKING -> AvatarGesture.SPEAKING_CONVERSATIONAL
        else -> AvatarGesture.ATTENTIVE_LISTENING
    }
}

/**
 * Écran d'appel vidéo plein écran à emplacement égal (50 % / 50 %) :
 * - Moitié 1 : Sam AI (photo exacte et décor d'origine préservés à 100 %) avec gestes synchronisés et sieste naturelle.
 * - Moitié 2 : Caméra en direct fluide via CameraX (caméra arrière par défaut, bascule avant/arrière, lampe torche).
 */
@Composable
fun SamAiVideoCallFullScreenOverlay(
    callState: VoiceCallState,
    isMicMuted: Boolean,
    activeSoundLevelProvider: () -> Float,
    hasCameraPermission: Boolean,
    userTranscript: String = "",
    aiTranscript: String = "",
    statusNotice: String? = null,
    isNoticeError: Boolean = true,
    simliState: SimliAvatarState = SimliAvatarState.IDLE,
    simliVideoTrack: VideoTrack? = null,
    simliEglContext: EglBase.Context? = null,
    simliErrorNotice: String? = null,
    forceFallbackAvatar: Boolean = false,
    prewarmFallbackAvatar: Boolean = false,
    onVideoFrameCaptured: (ByteArray, Float) -> Unit,
    onAvatarTap: () -> Unit,
    onToggleMute: () -> Unit,
    onInterruptOrSpeak: () -> Unit,
    onSwitchToVoiceSaturn: () -> Unit,
    onRequestCameraPermission: () -> Unit,
    onHangUp: () -> Unit,
    playbackProgressProvider: () -> Float = { -1f }
) {
    var lensFacing by rememberSaveable { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
    var isTorchEnabled by rememberSaveable { mutableStateOf(false) }
    var hasFlashUnit by remember { mutableStateOf(true) }
    var layoutMode by rememberSaveable { mutableStateOf(VideoCallLayoutMode.AVATAR_MAIN) }

    // Coupe automatiquement la torche si on passe en caméra frontale
    LaunchedEffect(lensFacing) {
        if (lensFacing == CameraSelector.LENS_FACING_FRONT && isTorchEnabled) {
            isTorchEnabled = false
        }
    }

    // Séquence d'accueil humaine au démarrage : salut naturel de la main puis gestes d'accueil, mains hors des poches
    var startupStep by remember { mutableIntStateOf(1) }
    LaunchedEffect(Unit) {
        startupStep = 1
        delay(1_750L)
        startupStep = 2
        delay(1_050L)
        startupStep = 0
    }

    // Détection d'inactivité pour que Sam AI fasse une sieste naturelle après un silence prolongé
    var lastActivityMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var isRestingNap by remember { mutableStateOf(false) }
    val currentSoundLevelProvider by rememberUpdatedState(activeSoundLevelProvider)
    val currentCallState by rememberUpdatedState(callState)
    val currentUserTranscript by rememberUpdatedState(userTranscript)
    val currentAiTranscript by rememberUpdatedState(aiTranscript)

    LaunchedEffect(callState, userTranscript, aiTranscript) {
        val isActiveInteraction = callState == VoiceCallState.SAM_SPEAKING ||
            callState == VoiceCallState.THINKING ||
            callState == VoiceCallState.CONNECTING ||
            userTranscript.isNotBlank() ||
            aiTranscript.isNotBlank()
        if (isActiveInteraction) {
            lastActivityMs = System.currentTimeMillis()
            if (isRestingNap) {
                isRestingNap = false
            }
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(500L)
            val soundLevel = currentSoundLevelProvider()
            if (soundLevel > 0.045f) {
                lastActivityMs = System.currentTimeMillis()
                if (isRestingNap) {
                    isRestingNap = false
                }
            }
            val elapsed = System.currentTimeMillis() - lastActivityMs
            val canRest = currentCallState == VoiceCallState.USER_SPEAKING &&
                soundLevel <= 0.04f &&
                currentUserTranscript.isBlank() &&
                currentAiTranscript.isBlank()
            isRestingNap = canRest && elapsed >= INACTIVITY_REST_TIMEOUT_MS
        }
    }

    val inferredGesture = remember(callState, aiTranscript, userTranscript, isRestingNap) {
        inferAvatarGesture(
            callState = callState,
            aiTranscript = aiTranscript,
            userTranscript = userTranscript,
            isResting = isRestingNap
        )
    }

    val currentGesture = when {
        callState == VoiceCallState.SAM_SPEAKING ||
            aiTranscript.isNotBlank() ||
            userTranscript.isNotBlank() -> inferredGesture
        startupStep == 1 -> AvatarGesture.GREETING_WAVE
        startupStep == 2 -> AvatarGesture.DEMONSTRATING
        else -> inferredGesture
    }

    val statusLabel = when {
        isMicMuted -> stringResource(R.string.video_call_mic_muted)
        currentGesture == AvatarGesture.RESTING_NAP -> stringResource(R.string.video_call_sam_resting)
        startupStep > 0 && callState != VoiceCallState.SAM_SPEAKING -> stringResource(R.string.video_call_startup_greeting)
        callState == VoiceCallState.CONNECTING -> stringResource(R.string.video_call_connecting)
        callState == VoiceCallState.SAM_SPEAKING -> stringResource(R.string.video_call_sam_speaking)
        callState == VoiceCallState.THINKING -> stringResource(R.string.video_call_sam_thinking)
        else -> stringResource(R.string.video_call_listening)
    }

    val statusPillColor by animateColorAsState(
        targetValue = when {
            isMicMuted -> Color(0xFFD32F2F).copy(alpha = 0.28f)
            currentGesture == AvatarGesture.RESTING_NAP -> Color(0xFF5C6BC0).copy(alpha = 0.28f)
            callState == VoiceCallState.SAM_SPEAKING -> Color(0xFFFFB300).copy(alpha = 0.26f)
            callState == VoiceCallState.THINKING -> Color(0xFF1E88E5).copy(alpha = 0.28f)
            callState == VoiceCallState.USER_SPEAKING -> Color(0xFF009639).copy(alpha = 0.28f)
            else -> Color.White.copy(alpha = 0.14f)
        },
        label = "videoStatusPillColor"
    )

    Dialog(
        onDismissRequest = onSwitchToVoiceSaturn,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        KeepScreenOnEffect(disableDim = true)
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .testTag("overlay_sam_ai_video_call"),
            color = Color(0xFF0B0D12)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // =============================================================
                // BARRE SUPÉRIEURE : STATUT + BASCULE VOCAL SATURNE
                // =============================================================
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = statusPillColor,
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            isMicMuted -> Color(0xFFEF5350)
                                            currentGesture == AvatarGesture.RESTING_NAP -> Color(0xFF9FA8DA)
                                            callState == VoiceCallState.SAM_SPEAKING -> Color(0xFFFFCA28)
                                            else -> Color(0xFF4CAF50)
                                        }
                                    )
                            )
                            Text(
                                text = statusLabel,
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    // Bouton pour repasser à tout moment en Appel Vocal Saturne sans raccrocher
                    Surface(
                        onClick = onSwitchToVoiceSaturn,
                        shape = RoundedCornerShape(50),
                        color = Color(0xFF1C222D),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("btn_switch_video_to_saturn")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.GraphicEq,
                                contentDescription = stringResource(R.string.video_call_switch_to_saturn),
                                tint = Color(0xFFFFCA28),
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = stringResource(R.string.video_call_saturn_label),
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                            )
                        }
                    }
                }

                // =============================================================
                // EMPLACEMENT ÉGAL 50 % / 50 % + NOTICES & SOUS-TITRES FLOTTANTS
                // (SANS JAMAIS REDIMENSIONNER L'AVATAR OU LA CAMÉRA)
                // =============================================================
                val effectiveNotice = when {
                    !statusNotice.isNullOrBlank() -> statusNotice
                    !simliErrorNotice.isNullOrBlank() -> simliErrorNotice
                    else -> null
                }
                val effectiveNoticeIsError = if (!statusNotice.isNullOrBlank()) isNoticeError else true

                var latchedAiSubtitle by remember { mutableStateOf("") }
                val isSamSpeaking = callState == VoiceCallState.SAM_SPEAKING
                LaunchedEffect(isSamSpeaking, aiTranscript) {
                    val cleaned = FrenchSpeechAndSubtitleHelper.cleanSubtitleText(aiTranscript)
                    if (isSamSpeaking) {
                        if (cleaned.isNotBlank()) {
                            latchedAiSubtitle = cleaned
                        }
                    } else {
                        latchedAiSubtitle = ""
                    }
                }
                val effectiveAiSubtitle = if (isSamSpeaking) {
                    FrenchSpeechAndSubtitleHelper.cleanSubtitleText(aiTranscript).ifBlank { latchedAiSubtitle }
                } else {
                    FrenchSpeechAndSubtitleHelper.cleanSubtitleText(aiTranscript)
                }

                var subtitleElapsedMs by remember { mutableLongStateOf(0L) }
                var sampledPlaybackProgress by remember { mutableFloatStateOf(-1f) }
                val currentProgressReader by rememberUpdatedState(playbackProgressProvider)
                LaunchedEffect(isSamSpeaking) {
                    if (!isSamSpeaking) {
                        subtitleElapsedMs = 0L
                        sampledPlaybackProgress = -1f
                        return@LaunchedEffect
                    }
                    val startedAt = System.currentTimeMillis()
                    while (true) {
                        subtitleElapsedMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
                        sampledPlaybackProgress = currentProgressReader()
                        delay(160L)
                    }
                }

                val activeCaption = when {
                    effectiveAiSubtitle.isNotBlank() ->
                        FrenchSpeechAndSubtitleHelper.formatLiveSubtitleWindow(
                            fullText = effectiveAiSubtitle,
                            playbackProgress = sampledPlaybackProgress,
                            elapsedSpeakingMs = subtitleElapsedMs,
                            isSpeaking = isSamSpeaking,
                            maxChars = 112
                        )
                    else -> {
                        val cleanUser = FrenchSpeechAndSubtitleHelper.sanitizeFrenchOnlyTranscript(userTranscript)
                        if (cleanUser.isNotBlank()) "« $cleanUser »" else ""
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                        val totalW = maxWidth.coerceAtLeast(120.dp)
                        val totalH = maxHeight.coerceAtLeast(180.dp)
                        val pipMargin = 16.dp
                        val (pipWRaw, pipHRaw) = computeWhatsAppPipSizeDp(totalW.value, totalH.value)
                        val pipW = pipWRaw.dp
                        val pipH = pipHRaw.dp
                        val pipX = (totalW - pipW - pipMargin).coerceAtLeast(0.dp)
                        val pipY = pipMargin

                        val isAvatarMain = layoutMode == VideoCallLayoutMode.AVATAR_MAIN
                        val animSpec = tween<androidx.compose.ui.unit.Dp>(
                            durationMillis = 240,
                            easing = FastOutSlowInEasing
                        )

                        val avatarX by animateDpAsState(targetValue = if (isAvatarMain) 0.dp else pipX, animationSpec = animSpec, label = "avatarX")
                        val avatarY by animateDpAsState(targetValue = if (isAvatarMain) 0.dp else pipY, animationSpec = animSpec, label = "avatarY")
                        val avatarW by animateDpAsState(targetValue = if (isAvatarMain) totalW else pipW, animationSpec = animSpec, label = "avatarW")
                        val avatarH by animateDpAsState(targetValue = if (isAvatarMain) totalH else pipH, animationSpec = animSpec, label = "avatarH")

                        val userX by animateDpAsState(targetValue = if (isAvatarMain) pipX else 0.dp, animationSpec = animSpec, label = "userX")
                        val userY by animateDpAsState(targetValue = if (isAvatarMain) pipY else 0.dp, animationSpec = animSpec, label = "userY")
                        val userW by animateDpAsState(targetValue = if (isAvatarMain) pipW else totalW, animationSpec = animSpec, label = "userW")
                        val userH by animateDpAsState(targetValue = if (isAvatarMain) pipH else totalH, animationSpec = animSpec, label = "userH")

                        SamAiVideoAvatarPane(
                            gesture = currentGesture,
                            callState = callState,
                            activeSoundLevelProvider = activeSoundLevelProvider,
                            aiTranscript = aiTranscript,
                            playbackProgressProvider = playbackProgressProvider,
                            simliState = simliState,
                            simliVideoTrack = simliVideoTrack,
                            simliEglContext = simliEglContext,
                            forceFallbackAvatar = forceFallbackAvatar,
                            prewarmFallbackAvatar = prewarmFallbackAvatar,
                            isFloatingPip = !isAvatarMain,
                            isInteractive = true,
                            onTap = {
                                lastActivityMs = System.currentTimeMillis()
                                isRestingNap = false
                                if (!isAvatarMain) {
                                    layoutMode = swapVideoCallLayoutMode(layoutMode)
                                }
                            },
                            modifier = Modifier
                                .offset { IntOffset(avatarX.roundToPx(), avatarY.roundToPx()) }
                                .size(width = avatarW, height = avatarH)
                                .zIndex(if (isAvatarMain) 1f else 2f)
                        )

                        CameraXLivePreviewPane(
                            hasCameraPermission = hasCameraPermission,
                            lensFacing = lensFacing,
                            isTorchEnabled = isTorchEnabled,
                            isFloatingPip = isAvatarMain,
                            isInteractive = true,
                            onFlashAvailabilityChanged = { hasFlashUnit = it },
                            onFrameCaptured = onVideoFrameCaptured,
                            onRequestCameraPermission = onRequestCameraPermission,
                            onTap = {
                                lastActivityMs = System.currentTimeMillis()
                                if (isAvatarMain) {
                                    layoutMode = swapVideoCallLayoutMode(layoutMode)
                                }
                            },
                            modifier = Modifier
                                .offset { IntOffset(userX.roundToPx(), userY.roundToPx()) }
                                .size(width = userW, height = userH)
                                .zIndex(if (isAvatarMain) 2f else 1f)
                        )
                    }

                    androidx.compose.animation.AnimatedVisibility(
                        visible = !effectiveNotice.isNullOrBlank(),
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(horizontal = 10.dp, vertical = 10.dp)
                            .fillMaxWidth()
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (effectiveNoticeIsError) Color(0xFFB71C1C).copy(alpha = 0.92f) else Color(0xFF171B24).copy(alpha = 0.90f),
                            border = BorderStroke(
                                1.dp,
                                if (effectiveNoticeIsError) Color(0xFFEF5350).copy(alpha = 0.65f) else Color.White.copy(alpha = 0.18f)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = effectiveNotice.orEmpty(),
                                color = if (effectiveNoticeIsError) Color(0xFFFFEBEE) else Color.White.copy(alpha = 0.94f),
                                style = MaterialTheme.typography.bodySmall,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                            )
                        }
                    }

                    if (activeCaption.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = Color(0xFF0E131C).copy(alpha = 0.88f),
                            border = BorderStroke(
                                1.dp,
                                if (effectiveAiSubtitle.isNotBlank()) {
                                    Color(0xFFFFCA28).copy(alpha = 0.28f)
                                } else {
                                    Color.White.copy(alpha = 0.16f)
                                }
                            ),
                            shadowElevation = 6.dp,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(horizontal = 12.dp, vertical = 12.dp)
                                .fillMaxWidth()
                                .animateContentSize()
                                .testTag("video_call_subtitle_card")
                        ) {
                            Text(
                                text = activeCaption,
                                color = Color.White.copy(alpha = 0.97f),
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = 14.sp,
                                    lineHeight = 20.sp,
                                    fontWeight = FontWeight.Medium
                                ),
                                textAlign = TextAlign.Center,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)
                            )
                        }
                    }
                }

                // =============================================================
                // COMMANDES D'APPEL VIDÉO EN BAS (HAUT CONTRASTE + LIBELLÉS)
                // =============================================================
                Surface(
                    shape = RoundedCornerShape(30.dp),
                    color = Color(0xFF1A212E),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.24f)),
                    shadowElevation = 10.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp, bottom = 22.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // 1. Couper / Activer le micro
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Surface(
                                onClick = {
                                    lastActivityMs = System.currentTimeMillis()
                                    onToggleMute()
                                },
                                shape = CircleShape,
                                color = if (isMicMuted) Color(0xFFD32F2F) else Color(0xFF2D3748),
                                border = BorderStroke(
                                    1.2.dp,
                                    if (isMicMuted) Color(0xFFFF8A80) else Color.White.copy(alpha = 0.28f)
                                ),
                                shadowElevation = 4.dp,
                                modifier = Modifier
                                    .size(52.dp)
                                    .testTag("btn_video_call_mute")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = if (isMicMuted) Icons.Default.MicOff else Icons.Default.Mic,
                                        contentDescription = stringResource(R.string.video_call_toggle_mic),
                                        tint = Color.White,
                                        modifier = Modifier.size(25.dp)
                                    )
                                }
                            }
                            Text(
                                text = stringResource(R.string.video_call_btn_mic),
                                color = if (isMicMuted) Color(0xFFFF8A80) else Color.White.copy(alpha = 0.92f),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                maxLines = 1
                            )
                        }

                        // 2. Changer caméra Arrière <-> Avant
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Surface(
                                onClick = {
                                    lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                                        CameraSelector.LENS_FACING_FRONT
                                    } else {
                                        CameraSelector.LENS_FACING_BACK
                                    }
                                },
                                shape = CircleShape,
                                color = Color(0xFF2D3748),
                                border = BorderStroke(1.2.dp, Color.White.copy(alpha = 0.28f)),
                                shadowElevation = 4.dp,
                                modifier = Modifier
                                    .size(52.dp)
                                    .testTag("btn_video_switch_camera")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Cameraswitch,
                                        contentDescription = stringResource(R.string.video_call_switch_camera),
                                        tint = Color.White,
                                        modifier = Modifier.size(25.dp)
                                    )
                                }
                            }
                            Text(
                                text = stringResource(R.string.video_call_btn_camera),
                                color = Color.White.copy(alpha = 0.92f),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                maxLines = 1
                            )
                        }

                        // 3. Raccrocher l'appel (rouge vif)
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Surface(
                                onClick = {
                                    isTorchEnabled = false
                                    onHangUp()
                                },
                                shape = CircleShape,
                                color = Color(0xFFE53935),
                                border = BorderStroke(1.5.dp, Color(0xFFFFCDD2).copy(alpha = 0.72f)),
                                shadowElevation = 10.dp,
                                modifier = Modifier
                                    .size(58.dp)
                                    .testTag("btn_video_hang_up_call")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.CallEnd,
                                        contentDescription = stringResource(R.string.video_call_hang_up),
                                        tint = Color.White,
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                            }
                            Text(
                                text = stringResource(R.string.video_call_btn_end),
                                color = Color(0xFFFFCDD2),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                ),
                                maxLines = 1
                            )
                        }

                        // 4. Allumer / Éteindre la lampe torche (caméra arrière)
                        val canUseTorch = lensFacing == CameraSelector.LENS_FACING_BACK && hasFlashUnit && hasCameraPermission
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Surface(
                                onClick = {
                                    if (canUseTorch) {
                                        isTorchEnabled = !isTorchEnabled
                                    }
                                },
                                enabled = canUseTorch,
                                shape = CircleShape,
                                color = when {
                                    isTorchEnabled && canUseTorch -> Color(0xFFFFB300)
                                    canUseTorch -> Color(0xFF2D3748)
                                    else -> Color(0xFF222834)
                                },
                                border = BorderStroke(
                                    1.2.dp,
                                    when {
                                        isTorchEnabled && canUseTorch -> Color(0xFFFFF8E1)
                                        canUseTorch -> Color.White.copy(alpha = 0.28f)
                                        else -> Color.White.copy(alpha = 0.14f)
                                    }
                                ),
                                shadowElevation = if (canUseTorch) 4.dp else 0.dp,
                                modifier = Modifier
                                    .size(52.dp)
                                    .testTag("btn_video_toggle_torch")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = if (isTorchEnabled && canUseTorch) Icons.Default.FlashlightOn else Icons.Default.FlashlightOff,
                                        contentDescription = stringResource(R.string.video_call_toggle_torch),
                                        tint = when {
                                            isTorchEnabled && canUseTorch -> Color(0xFF101216)
                                            canUseTorch -> Color.White
                                            else -> Color.White.copy(alpha = 0.48f)
                                        },
                                        modifier = Modifier.size(25.dp)
                                    )
                                }
                            }
                            Text(
                                text = stringResource(R.string.video_call_btn_torch),
                                color = when {
                                    isTorchEnabled && canUseTorch -> Color(0xFFFFCA28)
                                    canUseTorch -> Color.White.copy(alpha = 0.92f)
                                    else -> Color.White.copy(alpha = 0.48f)
                                },
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                maxLines = 1
                            )
                        }

                        // 5. Interrompre Sam AI ou envoyer la parole immédiatement
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Surface(
                                onClick = {
                                    lastActivityMs = System.currentTimeMillis()
                                    isRestingNap = false
                                    onInterruptOrSpeak()
                                },
                                shape = CircleShape,
                                color = Color(0xFF1B3A2B),
                                border = BorderStroke(1.2.dp, Color(0xFF4CAF50).copy(alpha = 0.72f)),
                                shadowElevation = 4.dp,
                                modifier = Modifier
                                    .size(52.dp)
                                    .testTag("btn_video_call_interrupt")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.RecordVoiceOver,
                                        contentDescription = stringResource(R.string.video_call_interrupt_or_speak),
                                        tint = Color(0xFF69F0AE),
                                        modifier = Modifier.size(25.dp)
                                    )
                                }
                            }
                            Text(
                                text = stringResource(R.string.video_call_btn_speak),
                                color = Color(0xFFA5D6A7),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Volet Sam AI affichant la photo exacte de la personne et son décor d'origine,
 * avec animation corporelle et gestuelle naturelle synchronisée sur sa parole,
 * ses réactions humaines (salut, rire, explication, approbation) et sa petite sieste au repos.
 */
@Composable
fun SamAiVideoAvatarPane(
    gesture: AvatarGesture,
    callState: VoiceCallState,
    activeSoundLevelProvider: () -> Float,
    aiTranscript: String,
    simliState: SimliAvatarState = SimliAvatarState.IDLE,
    simliVideoTrack: VideoTrack? = null,
    simliEglContext: EglBase.Context? = null,
    forceFallbackAvatar: Boolean = false,
    prewarmFallbackAvatar: Boolean = false,
    isFloatingPip: Boolean = false,
    isInteractive: Boolean = true,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
    playbackProgressProvider: () -> Float = { -1f }
) {
    val context = LocalContext.current
    val isSpeaking = callState == VoiceCallState.SAM_SPEAKING
    val canAttachSimliTrack = !forceFallbackAvatar && shouldAttachSimliVideoTrack(
        simliState = simliState,
        hasTrack = simliVideoTrack != null,
        hasEglContext = simliEglContext != null
    )

    var hasRenderedTrackFrame by remember(simliEglContext, simliVideoTrack) { mutableStateOf(false) }
    var lastGoodAvatarBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var activeRendererView by remember { mutableStateOf<SimliTextureVideoView?>(null) }
    val currentForceFallbackAvatar by rememberUpdatedState(forceFallbackAvatar)

    LaunchedEffect(simliState, forceFallbackAvatar) {
        if (forceFallbackAvatar || simliState == SimliAvatarState.KEY_MISSING || simliState == SimliAvatarState.IDLE) {
            lastGoodAvatarBitmap = null
        }
    }

    val hasValidSnapshot = !forceFallbackAvatar && lastGoodAvatarBitmap != null && !lastGoodAvatarBitmap!!.isRecycled
    val hasLiveSimliVideo = !forceFallbackAvatar &&
        simliState == SimliAvatarState.LIVE &&
        simliVideoTrack != null &&
        simliEglContext != null &&
        (hasRenderedTrackFrame || !hasValidSnapshot)
    val hasContinuousVisual = shouldKeepVideoVisualDuringTransition(
        simliState = simliState,
        hasLiveVideo = hasLiveSimliVideo,
        hasValidSnapshot = hasValidSnapshot,
        forceFallbackAvatar = forceFallbackAvatar
    )
    val showFallbackHtmlAvatar = shouldUseFallbackHtmlAvatar(
        simliState = simliState,
        hasLiveVideo = hasLiveSimliVideo,
        forceFallbackAvatar = forceFallbackAvatar
    )

    // Capture unique d'amorçage (sans boucle périodique) pour éviter tout blocage GPU/CPU sur le thread UI
    LaunchedEffect(hasLiveSimliVideo, activeRendererView, forceFallbackAvatar) {
        if (!hasLiveSimliVideo || lastGoodAvatarBitmap != null || forceFallbackAvatar) return@LaunchedEffect
        val view = activeRendererView ?: return@LaunchedEffect
        delay(600L)
        if (!currentForceFallbackAvatar && lastGoodAvatarBitmap == null) {
            view.captureSnapshotSafe()?.let { snap ->
                lastGoodAvatarBitmap = snap
            }
        }
    }

    val borderColor by animateColorAsState(
        targetValue = when {
            gesture == AvatarGesture.RESTING_NAP -> Color(0xFF7986CB).copy(alpha = 0.55f)
            isSpeaking -> Color(0xFFFFCA28).copy(alpha = 0.85f)
            callState == VoiceCallState.THINKING -> Color(0xFF42A5F5).copy(alpha = 0.75f)
            hasContinuousVisual || showFallbackHtmlAvatar -> Color(0xFF4CAF50).copy(alpha = 0.60f)
            else -> Color.White.copy(alpha = 0.22f)
        },
        label = "avatarCardBorder"
    )
    val cornerRadius = if (isFloatingPip) 14.dp else 22.dp

    Surface(
        shape = RoundedCornerShape(cornerRadius),
        color = if (hasContinuousVisual || showFallbackHtmlAvatar) Color(0xFF0B0D12) else Color(0xFF28282E),
        border = BorderStroke(if (isFloatingPip) 1.5.dp else 1.2.dp, borderColor),
        shadowElevation = if (isFloatingPip) 10.dp else 0.dp,
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .clickable(
                enabled = isInteractive,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onTap
            )
            .testTag("pane_sam_ai_video_avatar")
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // 0. Avatar de secours en Canvas natif Jetpack Compose (zéro WebView, zéro latence d'amorçage)
            if (showFallbackHtmlAvatar) {
                SamAiHtmlAvatarPane(
                    gesture = gesture,
                    callState = callState,
                    activeSoundLevelProvider = activeSoundLevelProvider,
                    aiTranscript = aiTranscript,
                    isInteractive = isInteractive,
                    onTap = onTap,
                    modifier = Modifier.fillMaxSize(),
                    isDormant = false,
                    playbackProgressProvider = playbackProgressProvider
                )
            }

            // 1. Conteneur vidéo Simli isolé pour préserver le SurfaceTexture des recompositions des badges/ondes
            if (canAttachSimliTrack) {
                key(simliEglContext, simliVideoTrack) {
                    val rendererView = remember(context) {
                        SimliTextureVideoView(context) {
                            hasRenderedTrackFrame = true
                        }
                    }

                    AndroidView(
                        factory = { rendererView },
                        modifier = Modifier.fillMaxSize()
                    )

                    DisposableEffect(rendererView, simliEglContext, simliVideoTrack) {
                        val track = simliVideoTrack!!
                        val egl = simliEglContext!!
                        activeRendererView = rendererView
                        rendererView.ensureInitialized(egl)
                        try {
                            track.addSink(rendererView)
                        } catch (t: Throwable) {
                            Log.w(VIDEO_CALL_TAG, "addSink Simli : ${t.message}")
                        }
                        onDispose {
                            if (activeRendererView === rendererView) {
                                activeRendererView = null
                            }
                            if (!currentForceFallbackAvatar) {
                                rendererView.captureSnapshotSafe()?.let { snap ->
                                    lastGoodAvatarBitmap = snap
                                }
                            }
                            try {
                                track.removeSink(rendererView)
                            } catch (_: Throwable) {}
                            rendererView.releaseRenderer()
                        }
                    }
                }
            }

            // 2. Continuité visuelle pendant connexion/reconnexion Simli
            val snapshotBitmap = lastGoodAvatarBitmap
            if (!hasLiveSimliVideo && !showFallbackHtmlAvatar) {
                if (snapshotBitmap != null &&
                    !snapshotBitmap.isRecycled &&
                    simliState != SimliAvatarState.KEY_MISSING &&
                    simliState != SimliAvatarState.IDLE
                ) {
                    Image(
                        bitmap = snapshotBitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.video_call_simli_live),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.horizontalGradient(
                                    colors = listOf(
                                        Color(0xFF272D25),
                                        Color(0xFF333238),
                                        Color(0xFF383021)
                                    )
                                )
                            )
                    ) {
                        SaraWaitingAvatarPlaceholder(
                            simliState = simliState,
                            isSpeaking = isSpeaking
                        )
                    }
                }
            }

            if (!isFloatingPip) {
                // Dégradé subtil en bas pour lisibilité des badges sans altérer le sujet
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(72.dp)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.68f))
                            )
                        )
                )

                // Badge discret "Sara" en haut à gauche
                Surface(
                    shape = RoundedCornerShape(50),
                    color = Color.Black.copy(alpha = 0.56f),
                    border = BorderStroke(0.8.dp, Color.White.copy(alpha = 0.18f)),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        if (hasLiveSimliVideo || showFallbackHtmlAvatar) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF4CAF50))
                            )
                        } else if (simliState == SimliAvatarState.CONNECTING && hasContinuousVisual) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFFFFCA28))
                            )
                        }
                        Text(
                            text = when {
                                hasLiveSimliVideo -> stringResource(R.string.video_call_simli_live)
                                showFallbackHtmlAvatar -> stringResource(R.string.video_call_fallback_avatar_live)
                                simliState == SimliAvatarState.CONNECTING && hasContinuousVisual -> "Sara • Reconnexion..."
                                simliState == SimliAvatarState.CONNECTING -> stringResource(R.string.video_call_simli_connecting)
                                else -> "Sara • Simli"
                            },
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                }

                // Badge d'attitude humaine en bas à gauche + barres d'onde vocale si SAM parle
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = Color.Black.copy(alpha = 0.62f),
                        border = BorderStroke(0.8.dp, Color.White.copy(alpha = 0.18f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val gestureIcon = when (gesture) {
                                AvatarGesture.GREETING_WAVE -> Icons.Default.WavingHand
                                AvatarGesture.LAUGHING_WARM -> Icons.Default.SentimentVerySatisfied
                                AvatarGesture.DEMONSTRATING -> Icons.Default.PanTool
                                AvatarGesture.AGREEING_NOD -> Icons.Default.ThumbUp
                                AvatarGesture.RESTING_NAP -> Icons.Default.NightsStay
                                else -> Icons.Default.RecordVoiceOver
                            }
                            Icon(
                                imageVector = gestureIcon,
                                contentDescription = null,
                                tint = when (gesture) {
                                    AvatarGesture.RESTING_NAP -> Color(0xFF9FA8DA)
                                    AvatarGesture.LAUGHING_WARM, AvatarGesture.GREETING_WAVE -> Color(0xFFFFCA28)
                                    else -> Color(0xFF81C784)
                                },
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = gesture.badgeLabel,
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (isSpeaking) {
                        SaraSpeakingWaveBars(activeSoundLevelProvider = activeSoundLevelProvider)
                    }
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = Color.Black.copy(alpha = 0.56f),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        hasLiveSimliVideo || showFallbackHtmlAvatar -> Color(0xFF4CAF50)
                                        simliState == SimliAvatarState.CONNECTING -> Color(0xFFFFCA28)
                                        else -> Color.White.copy(alpha = 0.6f)
                                    }
                                )
                        )
                        Text(
                            text = if (showFallbackHtmlAvatar) {
                                stringResource(R.string.video_call_fallback_avatar_pip)
                            } else {
                                "Sara"
                            },
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SaraWaitingAvatarPlaceholder(
    simliState: SimliAvatarState,
    isSpeaking: Boolean
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isCompact = maxHeight < 170.dp
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = if (isCompact) 8.dp else 20.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(if (isCompact) 44.dp else 92.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                if (isSpeaking) Color(0xFFFFCA28).copy(alpha = 0.42f) else Color(0xFF4CAF50).copy(alpha = 0.34f),
                                Color(0xFF1B232E)
                            )
                        )
                    )
            ) {
                Text(
                    text = "S",
                    color = Color.White,
                    style = (if (isCompact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineLarge)
                        .copy(fontWeight = FontWeight.Bold)
                )
            }

            if (!isCompact) {
                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = when (simliState) {
                        SimliAvatarState.CONNECTING -> stringResource(R.string.video_call_simli_connecting)
                        SimliAvatarState.KEY_MISSING -> "Sara • Avatar vidéo Simli"
                        else -> "Sara • Mode vocal actif"
                    },
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    textAlign = TextAlign.Center
                )

                if (simliState == SimliAvatarState.KEY_MISSING) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.video_call_simli_key_needed),
                        color = Color(0xFFFFF8E1).copy(alpha = 0.88f),
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                } else if (simliState == SimliAvatarState.CONNECTING) {
                    Spacer(modifier = Modifier.height(10.dp))
                    androidx.compose.material3.CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.2.dp,
                        color = Color(0xFF81C784)
                    )
                }
            }
        }
    }
}

@Composable
private fun SaraSpeakingWaveBars(activeSoundLevelProvider: () -> Float) {
    var smoothedLevel by remember { mutableFloatStateOf(0f) }
    var speechPhase by remember { mutableFloatStateOf(0f) }
    val currentProvider by rememberUpdatedState(activeSoundLevelProvider)
    LaunchedEffect(Unit) {
        var lastFrameNanos = 0L
        while (true) {
            withFrameNanos { frameNanos ->
                val dt = if (lastFrameNanos == 0L) 0.016f else ((frameNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastFrameNanos = frameNanos
                val target = currentProvider().coerceIn(0f, 1f)
                smoothedLevel += (target - smoothedLevel) * (dt * 14f).coerceIn(0f, 1f)
                speechPhase = (speechPhase + dt * (4.8f + smoothedLevel * 6.0f)) % 6283.185f
            }
        }
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(end = 4.dp)
    ) {
        val levelBoost = (0.35f + smoothedLevel * 0.65f).coerceIn(0.35f, 1f)
        val barHeights = listOf(8.dp, 14.dp, 19.dp, 12.dp)
        barHeights.forEachIndexed { idx, baseHeight ->
            val pulse = 0.65f + 0.35f * abs(sin(speechPhase + idx * 0.9f))
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(baseHeight * levelBoost * pulse)
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xFFFFCA28))
            )
        }
    }
}

@Composable
internal fun KeepScreenOnEffect(disableDim: Boolean = false) {
    val view = LocalView.current
    val context = LocalContext.current
    DisposableEffect(view, context, disableDim) {
        val prevKeepScreenOn = view.keepScreenOn
        view.keepScreenOn = true
        val dialogWindow = (view.parent as? DialogWindowProvider)?.window
        val activityWindow = context.findActivity()?.window
        if (disableDim) {
            try {
                dialogWindow?.setDimAmount(0f)
            } catch (_: Throwable) {}
        }
        try {
            dialogWindow?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } catch (_: Throwable) {}
        try {
            activityWindow?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } catch (_: Throwable) {}
        onDispose {
            view.keepScreenOn = prevKeepScreenOn
            try {
                dialogWindow?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } catch (_: Throwable) {}
            try {
                activityWindow?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } catch (_: Throwable) {}
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Volet caméra en direct fluide basé sur CameraX :
 * - Caméra arrière très visible par défaut (`LENS_FACING_BACK`)
 * - Bascule fluide arrière / avant
 * - Lampe torche activable en caméra arrière
 * - Flux `ImageAnalysis` optimisé (~1 image/s envoyée vers Gemini Live)
 */
@Composable
fun CameraXLivePreviewPane(
    hasCameraPermission: Boolean,
    lensFacing: Int,
    isTorchEnabled: Boolean,
    isFloatingPip: Boolean = false,
    isInteractive: Boolean = true,
    onFlashAvailabilityChanged: (Boolean) -> Unit,
    onFrameCaptured: (ByteArray, Float) -> Unit,
    onRequestCameraPermission: () -> Unit,
    onTap: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnFrameCaptured by rememberUpdatedState(onFrameCaptured)
    val currentOnFlashChanged by rememberUpdatedState(onFlashAvailabilityChanged)
    val currentOnTap by rememberUpdatedState(onTap)

    var cameraErrorText by remember { mutableStateOf<String?>(null) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }

    val currentTorchEnabled by rememberUpdatedState(isTorchEnabled)
    val currentLensFacing by rememberUpdatedState(lensFacing)

    val previewView = remember(context) {
        PreviewView(context).apply {
            // COMPATIBLE (TextureView) évite tout conflit de transparence/SurfaceView avec SurfaceViewRenderer Simli
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            try {
                boundCamera?.cameraControl?.enableTorch(false)
            } catch (_: Throwable) {}
            try {
                val providerFuture = ProcessCameraProvider.getInstance(context)
                if (providerFuture.isDone) {
                    providerFuture.get().unbindAll()
                }
            } catch (_: Throwable) {}
            try {
                analysisExecutor.shutdown()
            } catch (_: Throwable) {}
        }
    }

    // Active / coupe la torche ET observe l'état matériel pour réactiver si Camera2 HAL la coupe
    LaunchedEffect(boundCamera, isTorchEnabled, lensFacing) {
        val cam = boundCamera ?: return@LaunchedEffect
        try {
            val shouldEnable = isTorchEnabled &&
                lensFacing == CameraSelector.LENS_FACING_BACK &&
                cam.cameraInfo.hasFlashUnit()
            cam.cameraControl.enableTorch(shouldEnable)
        } catch (t: Throwable) {
            Log.w(VIDEO_CALL_TAG, "Impossible de contrôler la lampe torche : ${t.message}")
        }
    }

    DisposableEffect(boundCamera, lifecycleOwner, isTorchEnabled, lensFacing) {
        val cam = boundCamera
        if (cam == null || !isTorchEnabled || lensFacing != CameraSelector.LENS_FACING_BACK) {
            return@DisposableEffect onDispose {}
        }
        var lastReassertAtMs = 0L
        var reassertCount = 0
        val observer = androidx.lifecycle.Observer<Int> { torchState ->
            if (torchState == TorchState.OFF &&
                currentTorchEnabled &&
                currentLensFacing == CameraSelector.LENS_FACING_BACK &&
                cam.cameraInfo.hasFlashUnit()
            ) {
                val now = System.currentTimeMillis()
                if (reassertCount < 4 && (now - lastReassertAtMs) >= 1_200L) {
                    lastReassertAtMs = now
                    reassertCount++
                    try {
                        cam.cameraControl.enableTorch(true)
                    } catch (_: Throwable) {}
                }
            } else if (torchState == TorchState.ON) {
                reassertCount = 0
            }
        }
        cam.cameraInfo.torchState.observe(lifecycleOwner, observer)
        onDispose {
            cam.cameraInfo.torchState.removeObserver(observer)
        }
    }

    // Liaison CameraX nette (1080p 16:9 aligné, autofocus continu vidéo, 30 fps)
    LaunchedEffect(hasCameraPermission, lensFacing, lifecycleOwner) {
        if (!hasCameraPermission) {
            boundCamera = null
            currentOnFlashChanged(false)
            return@LaunchedEffect
        }
        cameraErrorText = null
        val providerFuture = ProcessCameraProvider.getInstance(context)
        val mainExecutor = ContextCompat.getMainExecutor(context)
        providerFuture.addListener(
            @OptIn(ExperimentalCamera2Interop::class) {
                try {
                    val cameraProvider = providerFuture.get()
                    val requestedSelector = CameraSelector.Builder()
                        .requireLensFacing(lensFacing)
                        .build()
                    val finalSelector = when {
                        cameraProvider.hasCamera(requestedSelector) -> requestedSelector
                        cameraProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
                        else -> CameraSelector.DEFAULT_FRONT_CAMERA
                    }

                    val preferredFpsRange = try {
                        val targetCameraInfo = finalSelector.filter(cameraProvider.availableCameraInfos).firstOrNull()
                        val rawRanges = targetCameraInfo?.let {
                            Camera2CameraInfo.from(it)
                                .getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                        }
                        val bestPair = selectPreferredVideoFpsRange(
                            rawRanges?.map { it.lower to it.upper }.orEmpty()
                        )
                        bestPair?.let { Range(it.first, it.second) }
                    } catch (_: Throwable) {
                        null
                    }

                    val previewResolutionSelector = ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                Size(1080, 1920),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                            )
                        )
                        .build()

                    val analysisResolutionSelector = ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                Size(540, 960),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                            )
                        )
                        .build()

                    val previewBuilder = Preview.Builder()
                        .setResolutionSelector(previewResolutionSelector)
                    try {
                        val extender = Camera2Interop.Extender(previewBuilder)
                        extender.setCaptureRequestOption(
                            CaptureRequest.CONTROL_AF_MODE,
                            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                        )
                        preferredFpsRange?.let { fpsRange ->
                            extender.setCaptureRequestOption(
                                CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                                fpsRange
                            )
                        }
                    } catch (_: Throwable) {}

                    val preview = previewBuilder
                        .build()
                        .also { it.surfaceProvider = previewView.surfaceProvider }

                    val imageAnalysis = ImageAnalysis.Builder()
                        .setResolutionSelector(analysisResolutionSelector)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()

                    var lastProcessedMs = 0L
                    var previousLumaSample: IntArray? = null
                    imageAnalysis.setAnalyzer(analysisExecutor) { imageProxy ->
                        try {
                            val now = System.currentTimeMillis()
                            if (now - lastProcessedMs >= 1_200L) {
                                lastProcessedMs = now
                                val currentSample = sampleLumaGrid(imageProxy)
                                val motionScore = computeMotionDelta(previousLumaSample, currentSample)
                                previousLumaSample = currentSample
                                val jpegBytes = imageProxyToCompressedJpeg(imageProxy)
                                if (jpegBytes != null && jpegBytes.isNotEmpty()) {
                                    currentOnFrameCaptured(jpegBytes, motionScore)
                                }
                            }
                        } catch (t: Throwable) {
                            Log.w(VIDEO_CALL_TAG, "Analyse image caméra : ${t.message}")
                        } finally {
                            imageProxy.close()
                        }
                    }

                    cameraProvider.unbindAll()
                    val camera = cameraProvider.bindToLifecycle(
                        lifecycleOwner,
                        finalSelector,
                        preview,
                        imageAnalysis
                    )
                    boundCamera = camera
                    val flashAvailable = camera.cameraInfo.hasFlashUnit()
                    currentOnFlashChanged(flashAvailable)
                    if (currentTorchEnabled && currentLensFacing == CameraSelector.LENS_FACING_BACK && flashAvailable) {
                        camera.cameraControl.enableTorch(true)
                    }
                } catch (t: Throwable) {
                    cameraErrorText = UserErrorSanitizer.sanitizeAndRecord(
                        source = "Caméra appel vidéo",
                        throwable = t,
                        rawMessage = t.message,
                        fallback = "Caméra momentanément indisponible sur cet appareil."
                    )
                    currentOnFlashChanged(false)
                }
            },
            mainExecutor
        )
    }

    val camCornerRadius = if (isFloatingPip) 14.dp else 22.dp
    Surface(
        shape = RoundedCornerShape(camCornerRadius),
        color = Color(0xFF10131A),
        border = BorderStroke(
            if (isFloatingPip) 1.5.dp else 1.2.dp,
            if (isTorchEnabled && lensFacing == CameraSelector.LENS_FACING_BACK) {
                Color(0xFFFFCA28).copy(alpha = 0.78f)
            } else {
                Color.White.copy(alpha = if (isFloatingPip) 0.28f else 0.16f)
            }
        ),
        shadowElevation = if (isFloatingPip) 10.dp else 6.dp,
        modifier = modifier
            .clip(RoundedCornerShape(camCornerRadius))
            .testTag("pane_video_camera_preview")
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (!hasCameraPermission) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            enabled = isInteractive,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { currentOnTap() }
                        )
                        .padding(if (isFloatingPip) 10.dp else 20.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Default.VideocamOff,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.75f),
                        modifier = Modifier.size(if (isFloatingPip) 26.dp else 40.dp)
                    )
                    if (!isFloatingPip) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = stringResource(R.string.video_call_camera_permission_needed),
                            color = Color.White.copy(alpha = 0.88f),
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = onRequestCameraPermission,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("btn_grant_camera_in_video")
                        ) {
                            Text(text = stringResource(R.string.video_call_enable_camera))
                        }
                    }
                }
            } else if (!cameraErrorText.isNullOrBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            enabled = isInteractive,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { currentOnTap() }
                        )
                        .padding(if (isFloatingPip) 10.dp else 20.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Default.VideocamOff,
                        contentDescription = null,
                        tint = Color(0xFFEF5350),
                        modifier = Modifier.size(if (isFloatingPip) 24.dp else 36.dp)
                    )
                    if (!isFloatingPip) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = cameraErrorText.orEmpty(),
                            color = Color.White.copy(alpha = 0.88f),
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                AndroidView(
                    factory = { previewView },
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(boundCamera, previewView, isInteractive) {
                            if (!isInteractive) return@pointerInput
                            detectTapGestures { offset ->
                                currentOnTap()
                                val cam = boundCamera ?: return@detectTapGestures
                                try {
                                    val point = previewView.meteringPointFactory.createPoint(offset.x, offset.y)
                                    val action = FocusMeteringAction.Builder(
                                        point,
                                        FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
                                    )
                                        .setAutoCancelDuration(4, TimeUnit.SECONDS)
                                        .build()
                                    cam.cameraControl.startFocusAndMetering(action)
                                } catch (_: Throwable) {}
                            }
                        }
                )
            }

            // Badge caméra en haut à gauche (masqué en petite vignette pour garder le flux net)
            if (!isFloatingPip) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = Color.Black.copy(alpha = 0.56f),
                    border = BorderStroke(0.8.dp, Color.White.copy(alpha = 0.18f)),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                ) {
                    Text(
                        text = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                            stringResource(R.string.video_call_camera_back)
                        } else {
                            stringResource(R.string.video_call_camera_front)
                        },
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            // Indicateur lampe torche active en haut à droite
            if (isTorchEnabled && lensFacing == CameraSelector.LENS_FACING_BACK) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = Color(0xFFFFB300).copy(alpha = 0.92f),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(if (isFloatingPip) 6.dp else 10.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(
                            horizontal = if (isFloatingPip) 6.dp else 10.dp,
                            vertical = if (isFloatingPip) 3.dp else 4.dp
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.FlashlightOn,
                            contentDescription = null,
                            tint = Color(0xFF101216),
                            modifier = Modifier.size(13.dp)
                        )
                        if (!isFloatingPip) {
                            Text(
                                text = stringResource(R.string.video_call_torch_on),
                                color = Color(0xFF101216),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun sampleLumaGrid(imageProxy: ImageProxy): IntArray? {
    val plane = imageProxy.planes.firstOrNull() ?: return null
    val width = imageProxy.width
    val height = imageProxy.height
    if (width <= 0 || height <= 0) return null

    val buffer = plane.buffer.duplicate().apply { rewind() }
    val rowStride = plane.rowStride
    val pixelStride = plane.pixelStride
    val gridSize = 12
    val sample = IntArray(gridSize * gridSize)
    var idx = 0

    for (gy in 0 until gridSize) {
        val y = ((gy + 0.5f) * height / gridSize).toInt().coerceIn(0, height - 1)
        val rowOffset = y * rowStride
        for (gx in 0 until gridSize) {
            val x = ((gx + 0.5f) * width / gridSize).toInt().coerceIn(0, width - 1)
            val pos = rowOffset + x * pixelStride
            sample[idx++] = if (pos in 0 until buffer.limit()) {
                buffer.get(pos).toInt() and 0xFF
            } else {
                0
            }
        }
    }
    return sample
}

private fun computeMotionDelta(prev: IntArray?, curr: IntArray?): Float {
    if (prev == null || curr == null || prev.size != curr.size || prev.isEmpty()) return 0f
    var sumAbsDiff = 0L
    for (i in prev.indices) {
        sumAbsDiff += abs(prev[i] - curr[i])
    }
    val meanDiff = sumAbsDiff.toFloat() / prev.size.toFloat()
    return (meanDiff / 80f).coerceIn(0f, 1f)
}

private fun imageProxyToCompressedJpeg(imageProxy: ImageProxy): ByteArray? {
    val rawBitmap = imageProxy.toBitmap()
    val rotation = imageProxy.imageInfo.rotationDegrees
    val uprightBitmap = if (rotation != 0) {
        val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
        Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true).also {
            if (it != rawBitmap) rawBitmap.recycle()
        }
    } else {
        rawBitmap
    }

    val maxDim = 512
    val scaledBitmap = if (uprightBitmap.width > maxDim || uprightBitmap.height > maxDim) {
        val ratio = minOf(maxDim.toFloat() / uprightBitmap.width, maxDim.toFloat() / uprightBitmap.height)
        Bitmap.createScaledBitmap(
            uprightBitmap,
            (uprightBitmap.width * ratio).toInt().coerceAtLeast(1),
            (uprightBitmap.height * ratio).toInt().coerceAtLeast(1),
            true
        ).also {
            if (it != uprightBitmap) uprightBitmap.recycle()
        }
    } else {
        uprightBitmap
    }

    return try {
        ByteArrayOutputStream().use { out ->
            scaledBitmap.compress(Bitmap.CompressFormat.JPEG, 72, out)
            out.toByteArray()
        }
    } finally {
        scaledBitmap.recycle()
    }
}

/**
 * Wrapper GlRectDrawer protégeant tout appel OpenGL ES lorsqu'aucun contexte EGL n'est courant
 * (évite les erreurs `E/libEGL: call to OpenGL ES API with no current context` au démontage WebRTC).
 */
private class SafeGlRectDrawer : RendererCommon.GlDrawer {
    private val delegate = GlRectDrawer()

    private fun hasCurrentContext(): Boolean =
        EGL14.eglGetCurrentContext() != EGL14.EGL_NO_CONTEXT

    override fun drawOes(
        oesTextureId: Int,
        texMatrix: FloatArray,
        frameWidth: Int,
        frameHeight: Int,
        viewportX: Int,
        viewportY: Int,
        viewportWidth: Int,
        viewportHeight: Int
    ) {
        if (!hasCurrentContext()) return
        delegate.drawOes(oesTextureId, texMatrix, frameWidth, frameHeight, viewportX, viewportY, viewportWidth, viewportHeight)
    }

    override fun drawRgb(
        textureId: Int,
        texMatrix: FloatArray,
        frameWidth: Int,
        frameHeight: Int,
        viewportX: Int,
        viewportY: Int,
        viewportWidth: Int,
        viewportHeight: Int
    ) {
        if (!hasCurrentContext()) return
        delegate.drawRgb(textureId, texMatrix, frameWidth, frameHeight, viewportX, viewportY, viewportWidth, viewportHeight)
    }

    override fun drawYuv(
        yuvTextures: IntArray,
        texMatrix: FloatArray,
        frameWidth: Int,
        frameHeight: Int,
        viewportX: Int,
        viewportY: Int,
        viewportWidth: Int,
        viewportHeight: Int
    ) {
        if (!hasCurrentContext()) return
        delegate.drawYuv(yuvTextures, texMatrix, frameWidth, frameHeight, viewportX, viewportY, viewportWidth, viewportHeight)
    }

    override fun release() {
        if (!hasCurrentContext()) return
        delegate.release()
    }
}

/**
 * Vue TextureView + EglRenderer dédiée à l'avatar vidéo Simli.
 * Utilise CONFIG_RGBA aligné sur SurfaceTexture (RGBA_8888) et coordonne proprement
 * la libération du contexte EGL et de la SurfaceTexture pour éviter tout appel OpenGL sans contexte.
 */
private class SimliTextureVideoView(
    context: Context,
    private val onFirstFrameDrawn: (() -> Unit)? = null
) : TextureView(context),
    VideoSink,
    TextureView.SurfaceTextureListener {

    companion object {
        private val releaseExecutor = Executors.newSingleThreadExecutor()
    }

    @Volatile
    private var eglRenderer: EglRenderer? = null

    @Volatile
    private var isEglInitialized = false

    @Volatile
    private var hasEglSurface = false
    private var initializedContext: EglBase.Context? = null
    private val hasDrawnFirstFrame = AtomicBoolean(false)
    private val incomingFrameCount = AtomicLong(0L)
    private val framesSinceSurfaceUpdate = AtomicLong(0L)
    private val pendingReleaseCount = AtomicInteger(0)

    @Volatile
    private var lastSurfaceUpdatedAtMs = 0L

    @Volatile
    private var surfaceAttachedAtMs = 0L

    @Volatile
    private var lastRebindAttemptAtMs = 0L

    @Volatile
    private var lastLayoutAspectRatio = 0f

    init {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        surfaceTextureListener = this
        isOpaque = true
    }

    private fun updateLayoutAspectRatioIfChanged(w: Int, h: Int) {
        val renderer = eglRenderer ?: return
        if (!isEglInitialized || w <= 0 || h <= 0) return
        val ratio = w.toFloat() / h.toFloat()
        if (abs(ratio - lastLayoutAspectRatio) > 0.005f) {
            lastLayoutAspectRatio = ratio
            renderer.setLayoutAspectRatio(ratio)
        }
    }

    fun ensureInitialized(eglContext: EglBase.Context) {
        if (isEglInitialized && initializedContext === eglContext) {
            val currentSurface = surfaceTexture
            if (isAvailable && currentSurface != null && !hasEglSurface) {
                createSurfaceSafely(currentSurface, width, height)
            }
            return
        }
        if (isEglInitialized) {
            releaseRenderer()
        }
        try {
            lastLayoutAspectRatio = 0f
            val renderer = EglRenderer("SimliAvatar")
            eglRenderer = renderer
            renderer.init(eglContext, EglBase.CONFIG_RGBA, SafeGlRectDrawer())
            renderer.setMirror(false)
            renderer.disableFpsReduction()
            renderer.setErrorCallback {
                Log.w(VIDEO_CALL_TAG, "Erreur OpenGL SimliTextureVideoView -> réinitialisation surface")
                post {
                    if (isEglInitialized) {
                        rebindEglSurface()
                    }
                }
            }
            isEglInitialized = true
            initializedContext = eglContext
            updateLayoutAspectRatioIfChanged(width, height)
            val currentSurface = surfaceTexture
            if (isAvailable && currentSurface != null && !hasEglSurface) {
                createSurfaceSafely(currentSurface, width, height)
            }
        } catch (t: Throwable) {
            Log.w(VIDEO_CALL_TAG, "Init SimliTextureVideoView : ${t.message}")
            isEglInitialized = false
            hasEglSurface = false
            initializedContext = null
            eglRenderer = null
        }
    }

    private fun createSurfaceSafely(surface: SurfaceTexture, w: Int, h: Int) {
        val renderer = eglRenderer ?: return
        if (!isEglInitialized || hasEglSurface) return
        try {
            renderer.createEglSurface(surface)
            hasEglSurface = true
            surfaceAttachedAtMs = System.currentTimeMillis()
            framesSinceSurfaceUpdate.set(0L)
            updateLayoutAspectRatioIfChanged(w, h)
        } catch (t: Throwable) {
            Log.w(VIDEO_CALL_TAG, "createEglSurface Simli : ${t.message}")
            hasEglSurface = false
        }
    }

    private fun rebindEglSurface() {
        val renderer = eglRenderer ?: return
        val currentSurface = surfaceTexture
        if (!isEglInitialized || !isAvailable || !isAttachedToWindow || currentSurface == null) return
        val now = System.currentTimeMillis()
        if ((now - lastRebindAttemptAtMs) < 3_500L) return
        lastRebindAttemptAtMs = now
        hasEglSurface = false
        try {
            renderer.releaseEglSurface {
                post {
                    val latestSurface = surfaceTexture
                    if (isEglInitialized && isAvailable && isAttachedToWindow && latestSurface != null) {
                        createSurfaceSafely(latestSurface, width, height)
                        invalidate()
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(VIDEO_CALL_TAG, "rebindEglSurface Simli : ${t.message}")
        }
    }

    fun captureSnapshotSafe(): Bitmap? {
        if (!isAvailable || !hasDrawnFirstFrame.get() || width <= 16 || height <= 16) return null
        return try {
            val targetW: Int
            val targetH: Int
            if (width >= height) {
                targetW = width.coerceAtMost(540)
                targetH = ((height.toFloat() / width.toFloat()) * targetW).toInt().coerceAtLeast(16)
            } else {
                targetH = height.coerceAtMost(720)
                targetW = ((width.toFloat() / height.toFloat()) * targetH).toInt().coerceAtLeast(16)
            }
            val bmp = getBitmap(targetW, targetH) ?: return null
            if (!isBitmapVisuallyNonBlack(bmp)) {
                bmp.recycle()
                return null
            }
            bmp
        } catch (_: Throwable) {
            null
        }
    }

    private fun isBitmapVisuallyNonBlack(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return false
        val grid = 8
        val sampled = IntArray(grid * grid)
        var idx = 0
        for (gy in 0 until grid) {
            val y = ((gy + 0.5f) * h / grid).toInt().coerceIn(0, h - 1)
            for (gx in 0 until grid) {
                val x = ((gx + 0.5f) * w / grid).toInt().coerceIn(0, w - 1)
                sampled[idx++] = bmp.getPixel(x, y)
            }
        }
        return hasNonBlackSampledPixels(sampled)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val currentSurface = surfaceTexture
        if (isEglInitialized && isAvailable && currentSurface != null && !hasEglSurface) {
            createSurfaceSafely(currentSurface, width, height)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateLayoutAspectRatioIfChanged(w, h)
    }

    override fun onFrame(frame: VideoFrame) {
        if (!isEglInitialized) return
        val renderer = eglRenderer ?: return
        if (!hasEglSurface && isAvailable) {
            surfaceTexture?.let { surface ->
                post { createSurfaceSafely(surface, width, height) }
            }
        }
        if (hasEglSurface) {
            incomingFrameCount.incrementAndGet()
            val missedUpdates = framesSinceSurfaceUpdate.incrementAndGet()
            renderer.onFrame(frame)
            val referenceMs = if (lastSurfaceUpdatedAtMs > 0L) lastSurfaceUpdatedAtMs else surfaceAttachedAtMs
            val now = System.currentTimeMillis()
            if (missedUpdates >= 15L &&
                isAttachedToWindow &&
                isShown &&
                referenceMs > 0L &&
                (now - referenceMs) > 3_500L &&
                (now - lastRebindAttemptAtMs) > 3_500L
            ) {
                post {
                    if (isEglInitialized && isAvailable && isAttachedToWindow && isShown) {
                        rebindEglSurface()
                    }
                }
            }
        }
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        if (isEglInitialized) {
            createSurfaceSafely(surface, width, height)
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        updateLayoutAspectRatioIfChanged(width, height)
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        hasEglSurface = false
        val rendererToRelease = eglRenderer
        if (isEglInitialized && rendererToRelease != null) {
            isEglInitialized = false
            initializedContext = null
            eglRenderer = null
            pendingReleaseCount.incrementAndGet()
            releaseExecutor.execute {
                try {
                    rendererToRelease.release()
                } catch (_: Throwable) {
                } finally {
                    try {
                        surface.release()
                    } catch (_: Throwable) {}
                    pendingReleaseCount.decrementAndGet()
                }
            }
            return false
        }
        if (pendingReleaseCount.get() > 0) {
            releaseExecutor.execute {
                try {
                    surface.release()
                } catch (_: Throwable) {}
            }
            return false
        }
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
        lastSurfaceUpdatedAtMs = System.currentTimeMillis()
        framesSinceSurfaceUpdate.set(0L)
        if (hasDrawnFirstFrame.compareAndSet(false, true)) {
            onFirstFrameDrawn?.invoke()
        }
    }

    fun releaseRenderer() {
        val rendererToRelease = eglRenderer
        if (!isEglInitialized || rendererToRelease == null) return
        isEglInitialized = false
        hasEglSurface = false
        initializedContext = null
        eglRenderer = null
        pendingReleaseCount.incrementAndGet()
        releaseExecutor.execute {
            try {
                // Appeler release() directement sans clearImage()/releaseEglSurface() préalable
                // préserve le contexte EGL courant pendant le nettoyage des shaders/textures WebRTC.
                rendererToRelease.release()
            } catch (_: Throwable) {
            } finally {
                pendingReleaseCount.decrementAndGet()
            }
        }
    }
}
