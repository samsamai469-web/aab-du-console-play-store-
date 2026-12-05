package com.example.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.util.UserErrorSanitizer
import kotlinx.coroutines.delay
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.cos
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
    activeSoundLevel: Float,
    hasCameraPermission: Boolean,
    userTranscript: String = "",
    aiTranscript: String = "",
    statusNotice: String? = null,
    isNoticeError: Boolean = true,
    onVideoFrameCaptured: (ByteArray) -> Unit,
    onAvatarTap: () -> Unit,
    onToggleMute: () -> Unit,
    onInterruptOrSpeak: () -> Unit,
    onSwitchToVoiceSaturn: () -> Unit,
    onRequestCameraPermission: () -> Unit,
    onHangUp: () -> Unit
) {
    var lensFacing by remember { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
    var isTorchEnabled by remember { mutableStateOf(false) }
    var hasFlashUnit by remember { mutableStateOf(true) }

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

    LaunchedEffect(callState, activeSoundLevel, userTranscript, aiTranscript) {
        val isActiveInteraction = callState == VoiceCallState.SAM_SPEAKING ||
            callState == VoiceCallState.THINKING ||
            callState == VoiceCallState.CONNECTING ||
            activeSoundLevel > 0.045f ||
            userTranscript.isNotBlank() ||
            aiTranscript.isNotBlank()
        if (isActiveInteraction) {
            lastActivityMs = System.currentTimeMillis()
            if (isRestingNap) {
                isRestingNap = false
            }
        }
    }

    LaunchedEffect(lastActivityMs, callState) {
        while (true) {
            delay(1_000L)
            val elapsed = System.currentTimeMillis() - lastActivityMs
            val canRest = callState == VoiceCallState.USER_SPEAKING &&
                activeSoundLevel <= 0.04f &&
                userTranscript.isBlank() &&
                aiTranscript.isBlank()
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
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .testTag("overlay_sam_ai_video_call"),
            color = Color(0xFF0B0D12)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .systemBarsPadding()
                    .navigationBarsPadding()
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

                // Notification d'état éventuelle (nettoyée pour l'utilisateur)
                AnimatedVisibility(
                    visible = !statusNotice.isNullOrBlank(),
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (isNoticeError) Color(0xFFD32F2F).copy(alpha = 0.24f) else Color.White.copy(alpha = 0.10f),
                        border = BorderStroke(
                            1.dp,
                            if (isNoticeError) Color(0xFFEF5350).copy(alpha = 0.45f) else Color.White.copy(alpha = 0.16f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = statusNotice.orEmpty(),
                            color = if (isNoticeError) Color(0xFFFFCDD2) else Color.White.copy(alpha = 0.90f),
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }

                // =============================================================
                // EMPLACEMENT ÉGAL 50 % / 50 % (PORTRAIT OU PAYSAGE)
                // =============================================================
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    val isLandscapeWide = maxWidth >= 600.dp && maxWidth > maxHeight
                    if (isLandscapeWide) {
                        Row(
                            modifier = Modifier.fillMaxSize(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            SamAiVideoAvatarPane(
                                gesture = currentGesture,
                                callState = callState,
                                activeSoundLevel = activeSoundLevel,
                                aiTranscript = aiTranscript,
                                onTap = {
                                    lastActivityMs = System.currentTimeMillis()
                                    if (isRestingNap) {
                                        isRestingNap = false
                                    } else {
                                        onAvatarTap()
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                            )

                            CameraXLivePreviewPane(
                                hasCameraPermission = hasCameraPermission,
                                lensFacing = lensFacing,
                                isTorchEnabled = isTorchEnabled,
                                onFlashAvailabilityChanged = { hasFlashUnit = it },
                                onFrameCaptured = onVideoFrameCaptured,
                                onRequestCameraPermission = onRequestCameraPermission,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                            )
                        }
                    } else {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            SamAiVideoAvatarPane(
                                gesture = currentGesture,
                                callState = callState,
                                activeSoundLevel = activeSoundLevel,
                                aiTranscript = aiTranscript,
                                onTap = {
                                    lastActivityMs = System.currentTimeMillis()
                                    if (isRestingNap) {
                                        isRestingNap = false
                                    } else {
                                        onAvatarTap()
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                            )

                            CameraXLivePreviewPane(
                                hasCameraPermission = hasCameraPermission,
                                lensFacing = lensFacing,
                                isTorchEnabled = isTorchEnabled,
                                onFlashAvailabilityChanged = { hasFlashUnit = it },
                                onFrameCaptured = onVideoFrameCaptured,
                                onRequestCameraPermission = onRequestCameraPermission,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                            )
                        }
                    }
                }

                // =============================================================
                // SOUS-TITRES EN DIRECT (COMPACT)
                // =============================================================
                val activeCaption = when {
                    aiTranscript.isNotBlank() -> aiTranscript
                    userTranscript.isNotBlank() -> "« $userTranscript »"
                    else -> ""
                }
                if (activeCaption.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Color(0xFF171B24).copy(alpha = 0.92f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = activeCaption,
                            color = Color.White.copy(alpha = 0.94f),
                            style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }

                // =============================================================
                // COMMANDES D'APPEL VIDÉO EN BAS (CIBLES >= 48dp)
                // =============================================================
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // 1. Couper / Activer le micro
                    Surface(
                        onClick = {
                            lastActivityMs = System.currentTimeMillis()
                            onToggleMute()
                        },
                        shape = CircleShape,
                        color = if (isMicMuted) Color(0xFFD32F2F) else Color(0xFF232936),
                        modifier = Modifier
                            .size(52.dp)
                            .testTag("btn_video_call_mute")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isMicMuted) Icons.Default.MicOff else Icons.Default.Mic,
                                contentDescription = stringResource(R.string.video_call_toggle_mic),
                                tint = Color.White,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }

                    // 2. Changer caméra Arrière <-> Avant
                    Surface(
                        onClick = {
                            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                                CameraSelector.LENS_FACING_FRONT
                            } else {
                                CameraSelector.LENS_FACING_BACK
                            }
                        },
                        shape = CircleShape,
                        color = Color(0xFF232936),
                        modifier = Modifier
                            .size(52.dp)
                            .testTag("btn_video_switch_camera")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Cameraswitch,
                                contentDescription = stringResource(R.string.video_call_switch_camera),
                                tint = Color.White,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }

                    // 3. Raccrocher l'appel (rouge)
                    Surface(
                        onClick = {
                            isTorchEnabled = false
                            onHangUp()
                        },
                        shape = CircleShape,
                        color = Color(0xFFE53935),
                        shadowElevation = 8.dp,
                        modifier = Modifier
                            .size(64.dp)
                            .testTag("btn_video_hang_up_call")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.video_call_hang_up),
                                tint = Color.White,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                    }

                    // 4. Allumer / Éteindre la lampe torche (caméra arrière)
                    val canUseTorch = lensFacing == CameraSelector.LENS_FACING_BACK && hasFlashUnit && hasCameraPermission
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
                            canUseTorch -> Color(0xFF232936)
                            else -> Color(0xFF171B24)
                        },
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
                                    else -> Color.White.copy(alpha = 0.32f)
                                },
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }

                    // 5. Interrompre Sam AI ou envoyer la parole immédiatement
                    Surface(
                        onClick = {
                            lastActivityMs = System.currentTimeMillis()
                            isRestingNap = false
                            onInterruptOrSpeak()
                        },
                        shape = CircleShape,
                        color = Color(0xFF232936),
                        modifier = Modifier
                            .size(52.dp)
                            .testTag("btn_video_call_interrupt")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.RecordVoiceOver,
                                contentDescription = stringResource(R.string.video_call_interrupt_or_speak),
                                tint = Color(0xFF00C853),
                                modifier = Modifier.size(24.dp)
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
    activeSoundLevel: Float,
    aiTranscript: String,
    onTap: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val isSpeaking = callState == VoiceCallState.SAM_SPEAKING
    val targetLevel = if (isSpeaking || callState == VoiceCallState.USER_SPEAKING) {
        activeSoundLevel.coerceIn(0f, 1f)
    } else {
        0f
    }

    val smoothedLevel by animateFloatAsState(
        targetValue = targetLevel,
        animationSpec = if (targetLevel > 0.02f) {
            spring(dampingRatio = 0.68f, stiffness = 560f)
        } else {
            spring(dampingRatio = 0.90f, stiffness = 120f)
        },
        label = "videoAvatarSoundLevel"
    )

    // Respiration continue naturelle (ou respiration lente et posée pendant la sieste)
    val infiniteTransition = rememberInfiniteTransition(label = "samAvatarBreath")
    val breathPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 6.283185f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (gesture == AvatarGesture.RESTING_NAP) 5400 else 3600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "breathPhase"
    )

    // Phase syllabique pilotée par le vrai flux audio pendant que Sam AI parle
    var speechPhase by remember { mutableFloatStateOf(0f) }
    var gestureEnergy by remember { mutableFloatStateOf(0f) }
    val currentSmoothed by rememberUpdatedState(smoothedLevel)
    val currentSpeaking by rememberUpdatedState(isSpeaking)

    LaunchedEffect(isSpeaking, gesture) {
        var lastFrameNanos = 0L
        while (currentSpeaking || gestureEnergy > 0.005f || currentSmoothed > 0.01f) {
            withFrameNanos { frameNanos ->
                val dt = if (lastFrameNanos == 0L) 0.016f else ((frameNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastFrameNanos = frameNanos
                val targetEnergy = if (currentSpeaking) {
                    maxOf(currentSmoothed, 0.18f)
                } else if (gesture == AvatarGesture.GREETING_WAVE || gesture == AvatarGesture.LAUGHING_WARM) {
                    0.35f
                } else {
                    0f
                }
                gestureEnergy += (targetEnergy - gestureEnergy) * (dt * 6.5f).coerceIn(0.04f, 0.35f)
                val speed = when (gesture) {
                    AvatarGesture.LAUGHING_WARM -> 10.5f
                    AvatarGesture.DEMONSTRATING -> 6.8f
                    AvatarGesture.GREETING_WAVE -> 5.5f
                    else -> 4.6f
                }
                speechPhase = (speechPhase + dt * (speed + currentSmoothed * 6.5f)) % 6283.185f
            }
        }
    }

    val restDimTarget = if (gesture == AvatarGesture.RESTING_NAP) 0.72f else 1f
    val brightnessGain by animateFloatAsState(
        targetValue = restDimTarget + (if (isSpeaking) smoothedLevel * 0.08f else 0f),
        animationSpec = tween(durationMillis = 700),
        label = "avatarBrightness"
    )
    val restLeanTarget = if (gesture == AvatarGesture.RESTING_NAP) 2.2f else 0f
    val restLeanDeg by animateFloatAsState(
        targetValue = restLeanTarget,
        animationSpec = tween(durationMillis = 900, easing = FastOutSlowInEasing),
        label = "avatarRestLean"
    )

    // Calcul des micro-mouvements naturels correspondant au geste et à la parole
    val breathScale = 1.0f + sin(breathPhase) * 0.005f
    val breathShiftY = sin(breathPhase) * 1.4f
    val gestureShiftX: Float
    val gestureShiftY: Float
    val gestureTiltZ: Float
    val gestureTiltY: Float
    val gestureScaleBoost: Float

    when (gesture) {
        AvatarGesture.LAUGHING_WARM -> {
            gestureShiftX = sin(speechPhase * 0.8f) * 2.5f * (0.4f + gestureEnergy)
            gestureShiftY = abs(sin(speechPhase * 1.8f)) * -4.2f * (0.4f + gestureEnergy)
            gestureTiltZ = sin(speechPhase * 0.9f) * 1.6f * (0.4f + gestureEnergy)
            gestureTiltY = cos(speechPhase * 0.7f) * 2.4f
            gestureScaleBoost = 0.018f + smoothedLevel * 0.02f
        }
        AvatarGesture.GREETING_WAVE -> {
            gestureShiftX = sin(speechPhase * 1.1f) * 4.0f
            gestureShiftY = -2.2f + sin(speechPhase * 1.6f) * 1.8f
            gestureTiltZ = sin(speechPhase * 1.2f) * 2.2f
            gestureTiltY = cos(speechPhase * 0.9f) * 3.0f
            gestureScaleBoost = 0.020f
        }
        AvatarGesture.DEMONSTRATING -> {
            gestureShiftX = sin(speechPhase * 0.75f) * 5.0f * (0.35f + gestureEnergy)
            gestureShiftY = sin(speechPhase * 1.35f) * 2.8f * (0.35f + gestureEnergy)
            gestureTiltZ = sin(speechPhase * 0.7f) * 1.9f * (0.35f + gestureEnergy)
            gestureTiltY = cos(speechPhase * 0.8f) * 3.8f * (0.35f + gestureEnergy)
            gestureScaleBoost = 0.016f + smoothedLevel * 0.022f
        }
        AvatarGesture.AGREEING_NOD -> {
            gestureShiftX = 0f
            gestureShiftY = abs(sin(speechPhase * 1.5f)) * 4.5f * (0.35f + gestureEnergy)
            gestureTiltZ = sin(speechPhase * 0.6f) * 0.8f
            gestureTiltY = 0f
            gestureScaleBoost = 0.014f + smoothedLevel * 0.015f
        }
        AvatarGesture.SPEAKING_CONVERSATIONAL -> {
            gestureShiftX = cos(speechPhase * 0.65f) * 2.4f * gestureEnergy
            gestureShiftY = sin(speechPhase * 1.4f) * 2.2f * gestureEnergy
            gestureTiltZ = sin(speechPhase * 0.55f) * 1.2f * gestureEnergy
            gestureTiltY = cos(speechPhase * 0.5f) * 2.2f * gestureEnergy
            gestureScaleBoost = smoothedLevel * 0.022f
        }
        AvatarGesture.THINKING_REFLECTIVE -> {
            gestureShiftX = 2.0f
            gestureShiftY = -1.2f
            gestureTiltZ = -1.4f
            gestureTiltY = 2.6f
            gestureScaleBoost = 0.008f
        }
        AvatarGesture.RESTING_NAP -> {
            gestureShiftX = 0f
            gestureShiftY = sin(breathPhase) * 2.2f + 4.0f
            gestureTiltZ = restLeanDeg
            gestureTiltY = 0f
            gestureScaleBoost = -0.008f
        }
        AvatarGesture.ATTENTIVE_LISTENING -> {
            gestureShiftX = 0f
            gestureShiftY = sin(breathPhase) * 1.1f
            gestureTiltZ = 0f
            gestureTiltY = 0f
            gestureScaleBoost = smoothedLevel * 0.010f
        }
    }

    val colorMatrix = remember(brightnessGain, gesture) {
        val sat = if (gesture == AvatarGesture.RESTING_NAP) 0.88f else 1.0f
        ColorMatrix().apply {
            setToSaturation(sat)
            timesAssign(
                ColorMatrix(
                    floatArrayOf(
                        brightnessGain, 0f, 0f, 0f, 0f,
                        0f, brightnessGain, 0f, 0f, 0f,
                        0f, 0f, brightnessGain, 0f, 0f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
    }

    val borderColor by animateColorAsState(
        targetValue = when {
            gesture == AvatarGesture.RESTING_NAP -> Color(0xFF7986CB).copy(alpha = 0.55f)
            isSpeaking -> Color(0xFFFFCA28).copy(alpha = 0.85f)
            callState == VoiceCallState.THINKING -> Color(0xFF42A5F5).copy(alpha = 0.75f)
            else -> Color.White.copy(alpha = 0.16f)
        },
        label = "avatarCardBorder"
    )

    // Alternance fluide des gestes de mains réels pendant que Sam AI parle ou salue
    var gestureBeatTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(isSpeaking, gesture) {
        if (isSpeaking || gesture == AvatarGesture.GREETING_WAVE || gesture == AvatarGesture.DEMONSTRATING) {
            while (true) {
                delay(if (gesture == AvatarGesture.LAUGHING_WARM) 1_100L else 1_250L)
                gestureBeatTick = (gestureBeatTick + 1) % 4
            }
        } else {
            gestureBeatTick = 0
        }
    }

    val activeAvatarDrawableRes = when (gesture) {
        AvatarGesture.RESTING_NAP -> R.drawable.img_sam_pose_nap
        AvatarGesture.GREETING_WAVE -> if (gestureBeatTick % 2 == 0) R.drawable.img_sam_pose_wave else R.drawable.img_sam_pose_explain
        AvatarGesture.LAUGHING_WARM -> if (gestureBeatTick % 3 == 2) R.drawable.img_sam_pose_explain else R.drawable.img_sam_pose_laugh
        AvatarGesture.DEMONSTRATING, AvatarGesture.AGREEING_NOD -> {
            if (gestureBeatTick % 3 == 2 && !isSpeaking) R.drawable.img_sam_pose_neutral else R.drawable.img_sam_pose_explain
        }
        AvatarGesture.SPEAKING_CONVERSATIONAL -> when {
            smoothedLevel > 0.62f && gestureBeatTick % 3 == 1 -> R.drawable.img_sam_pose_laugh
            gestureBeatTick % 2 == 0 -> R.drawable.img_sam_pose_explain
            else -> R.drawable.img_sam_pose_neutral
        }
        AvatarGesture.THINKING_REFLECTIVE -> R.drawable.img_sam_pose_neutral
        AvatarGesture.ATTENTIVE_LISTENING -> R.drawable.img_sam_pose_neutral
    }

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = Color(0xFF28282E),
        border = BorderStroke(1.5.dp, borderColor),
        shadowElevation = 6.dp,
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onTap
            )
            .testTag("pane_sam_ai_video_avatar")
    ) {
        BoxWithConstraints(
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
            val containerAspect = if (maxHeight > 0.dp) maxWidth / maxHeight else 1f
            val useFullHeightFraming = containerAspect > 0.80f
            val poseAlignment = if (useFullHeightFraming) Alignment.Center else BiasAlignment(0f, -0.35f)
            val poseScale = if (useFullHeightFraming) ContentScale.FillHeight else ContentScale.Crop

            // Transitions fluides entre les postures humaines (mains libres hors des poches)
            Crossfade(
                targetState = activeAvatarDrawableRes,
                animationSpec = tween(durationMillis = 260),
                label = "samAvatarPoseCrossfade",
                modifier = Modifier.fillMaxSize()
            ) { drawableRes ->
                Image(
                    painter = painterResource(id = drawableRes),
                    contentDescription = stringResource(R.string.video_call_avatar_description),
                    contentScale = poseScale,
                    alignment = poseAlignment,
                    colorFilter = ColorFilter.colorMatrix(colorMatrix),
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            cameraDistance = 22f * density.density
                            transformOrigin = TransformOrigin(0.5f, 0.35f)
                            val totalScale = (breathScale + gestureScaleBoost).coerceIn(0.98f, 1.07f)
                            scaleX = totalScale
                            scaleY = totalScale
                            translationX = gestureShiftX
                            translationY = breathShiftY + gestureShiftY
                            rotationZ = gestureTiltZ
                            rotationY = gestureTiltY
                        }
                )
            }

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

            // Badge discret "SAM AI" en haut à gauche
            Surface(
                shape = RoundedCornerShape(50),
                color = Color.Black.copy(alpha = 0.52f),
                border = BorderStroke(0.8.dp, Color.White.copy(alpha = 0.18f)),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp)
            ) {
                Text(
                    text = "SAM AI",
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }

            // Badge d'attitude humaine / gestuelle en bas à gauche + barres d'onde vocale si SAM parle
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
            }
        }
    }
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
    onFlashAvailabilityChanged: (Boolean) -> Unit,
    onFrameCaptured: (ByteArray) -> Unit,
    onRequestCameraPermission: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnFrameCaptured by rememberUpdatedState(onFrameCaptured)
    val currentOnFlashChanged by rememberUpdatedState(onFlashAvailabilityChanged)

    var cameraErrorText by remember { mutableStateOf<String?>(null) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }

    val previewView = remember(context) {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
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

    // Active ou coupe la lampe torche sur la caméra liée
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

    // Liaison CameraX quand la permission est accordée ou que lensFacing change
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
            {
                try {
                    val cameraProvider = providerFuture.get()
                    val preview = Preview.Builder()
                        .build()
                        .also { it.surfaceProvider = previewView.surfaceProvider }

                    val imageAnalysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()

                    var lastProcessedMs = 0L
                    imageAnalysis.setAnalyzer(analysisExecutor) { imageProxy ->
                        val now = System.currentTimeMillis()
                        if (now - lastProcessedMs >= 850L) {
                            lastProcessedMs = now
                            try {
                                val jpegBytes = imageProxyToCompressedJpeg(imageProxy)
                                if (jpegBytes != null && jpegBytes.isNotEmpty()) {
                                    currentOnFrameCaptured(jpegBytes)
                                }
                            } catch (t: Throwable) {
                                Log.w(VIDEO_CALL_TAG, "Conversion image caméra : ${t.message}")
                            }
                        }
                        imageProxy.close()
                    }

                    val requestedSelector = CameraSelector.Builder()
                        .requireLensFacing(lensFacing)
                        .build()
                    val finalSelector = when {
                        cameraProvider.hasCamera(requestedSelector) -> requestedSelector
                        cameraProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
                        else -> CameraSelector.DEFAULT_FRONT_CAMERA
                    }

                    cameraProvider.unbindAll()
                    val camera = cameraProvider.bindToLifecycle(
                        lifecycleOwner,
                        finalSelector,
                        preview,
                        imageAnalysis
                    )
                    boundCamera = camera
                    currentOnFlashChanged(camera.cameraInfo.hasFlashUnit())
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

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = Color(0xFF10131A),
        border = BorderStroke(
            1.5.dp,
            if (isTorchEnabled && lensFacing == CameraSelector.LENS_FACING_BACK) {
                Color(0xFFFFCA28).copy(alpha = 0.78f)
            } else {
                Color.White.copy(alpha = 0.16f)
            }
        ),
        shadowElevation = 6.dp,
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .testTag("pane_video_camera_preview")
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (!hasCameraPermission) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Default.VideocamOff,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.7f),
                        modifier = Modifier.size(40.dp)
                    )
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
            } else if (!cameraErrorText.isNullOrBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Default.VideocamOff,
                        contentDescription = null,
                        tint = Color(0xFFEF5350),
                        modifier = Modifier.size(36.dp)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = cameraErrorText.orEmpty(),
                        color = Color.White.copy(alpha = 0.88f),
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                AndroidView(
                    factory = { previewView },
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Badge caméra en haut à gauche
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

            // Indicateur lampe torche active en haut à droite
            if (isTorchEnabled && lensFacing == CameraSelector.LENS_FACING_BACK) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = Color(0xFFFFB300).copy(alpha = 0.92f),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.FlashlightOn,
                            contentDescription = null,
                            tint = Color(0xFF101216),
                            modifier = Modifier.size(13.dp)
                        )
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
            scaledBitmap.compress(Bitmap.CompressFormat.JPEG, 70, out)
            out.toByteArray()
        }
    } finally {
        scaledBitmap.recycle()
    }
}
