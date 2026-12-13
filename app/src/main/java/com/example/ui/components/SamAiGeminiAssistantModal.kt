package com.example.ui.components

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.example.R
import com.example.data.model.SamAiChatMessage
import com.example.ui.SamAiViewModel
import com.example.util.SpeechRecognitionManager
import com.example.util.TtsManager
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Modal interactif haute fidélité pour discuter directement avec SAM AI via l'API Google Gemini.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SamAiGeminiAssistantModal(
    viewModel: SamAiViewModel,
    ttsManager: TtsManager,
    isOverlayVisible: Boolean = true,
    onDismiss: () -> Unit,
    initialQuestion: String? = null
) {
    val context = LocalContext.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    val chatMessages by viewModel.samAiChatMessages.collectAsState()
    val isThinking by viewModel.isSamAiGeminiThinking.collectAsState()
    val isHistoryLoading by viewModel.isSamAiHistoryLoading.collectAsState()
    val savedHistory by viewModel.samAiSavedWeeklyHistory.collectAsState()

    var inputText by remember { mutableStateOf(initialQuestion ?: "") }
    var isListeningVoice by remember { mutableStateOf(false) }
    var showMooreVoiceDialog by remember { mutableStateOf(false) }
    var isVoiceCallActive by remember { mutableStateOf(false) }
    var isVoiceCallMinimized by remember { mutableStateOf(false) }
    var isVideoCallMode by remember { mutableStateOf(false) }
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val latestVideoFrameRef = remember { java.util.concurrent.atomic.AtomicReference<ByteArray?>(null) }
    var liveCallState by remember { mutableStateOf(VoiceCallState.CONNECTING) }
    var isLiveMicMuted by remember { mutableStateOf(false) }
    var isUsingFallbackRest by remember { mutableStateOf(false) }
    var liveUserDraft by remember { mutableStateOf("") }
    var liveAiDraft by remember { mutableStateOf("") }
    var liveCallStatusNotice by remember { mutableStateOf<String?>(null) }
    var isCallNoticeError by remember { mutableStateOf(false) }
    var showHistoryDialog by remember { mutableStateOf(false) }
    var completedCallTurnCount by remember { mutableIntStateOf(0) }
    var marriageProposalCount by remember { mutableIntStateOf(0) }
    var lastCapturedUserTurnDraft by remember { mutableStateOf("") }
    var isSafetyHangupTriggered by remember { mutableStateOf(false) }
    var pendingAutoHangupJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var pendingNavigationJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var showVideoQuotaExhaustedDialog by remember { mutableStateOf(false) }
    var isSimliQuotaExhausted by remember { mutableStateOf(false) }
    var shouldPrewarmFallbackAvatar by remember { mutableStateOf(false) }
    val currentUserId by viewModel.currentUserId.collectAsState()
    val controlSignalHandlerRef = remember {
        java.util.concurrent.atomic.AtomicReference<(String, String) -> Unit>({ _, _ -> })
    }

    var dialogRootView by remember { mutableStateOf<android.view.View?>(null) }

    val hideKeyboard = {
        keyboardController?.hide()
        focusManager.clearFocus(force = true)
        try {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
            dialogRootView?.let { v ->
                imm?.hideSoftInputFromWindow(v.windowToken, 0)
                imm?.hideSoftInputFromWindow(v.applicationWindowToken, 0)
            }
            val activity = context as? android.app.Activity
            activity?.window?.decorView?.let { v ->
                imm?.hideSoftInputFromWindow(v.windowToken, 0)
            }
        } catch (_: Exception) {}
    }

    // Speech recognizer uniquement pour la dictée vocale du champ texte et le mode Mooré (jamais pendant un appel vocal/vidéo)
    val speechManager = remember { SpeechRecognitionManager(context) }
    val partialTranscript by speechManager.partialText.collectAsState()

    val simliManager = remember { com.example.util.SimliVideoAvatarManager(context) }
    val simliState by simliManager.state.collectAsState()
    val simliVideoTrack by simliManager.remoteVideoTrack.collectAsState()
    val simliErrorNotice by simliManager.errorNotice.collectAsState()

    val directVideoCallManager = remember {
        com.example.util.DirectFrenchVideoCallManager(
            context = context,
            ttsManager = ttsManager,
            simliManager = simliManager,
            onTurnCompleted = { userText, aiText ->
                liveUserDraft = ""
                liveAiDraft = ""
                liveCallStatusNotice = null
                isCallNoticeError = false
                viewModel.recordRealtimeCallTurn(userText, aiText)
            },
            onErrorNotice = { errMsg ->
                if (isVoiceCallActive) {
                    isCallNoticeError = true
                    liveCallStatusNotice = errMsg
                }
            },
            onControlSignalDetected = { userText, aiRawText ->
                controlSignalHandlerRef.get().invoke(userText, aiRawText)
            }
        )
    }
    val directVideoCallState by directVideoCallManager.callState.collectAsState()
    val directVideoUserTranscript by directVideoCallManager.userTranscript.collectAsState()
    val directVideoAiTranscript by directVideoCallManager.aiTranscript.collectAsState()

    val realtimeManager = remember {
        lateinit var manager: com.example.util.GoogleGeminiLiveCallManager
        manager = com.example.util.GoogleGeminiLiveCallManager(
            context = context,
            onTurnCompleted = { userText, aiText ->
                liveUserDraft = ""
                liveAiDraft = ""
                liveCallStatusNotice = null
                isCallNoticeError = false
                viewModel.recordRealtimeCallTurn(userText, aiText)
            },
            onFallbackRequired = { reason ->
                if (isVoiceCallActive && !isUsingFallbackRest) {
                    isUsingFallbackRest = true
                    liveCallState = VoiceCallState.USER_SPEAKING
                    val cleanReason = com.example.util.UserErrorSanitizer.sanitizeAndRecord(
                        source = "Appel vocal en direct",
                        rawMessage = reason,
                        fallback = "Connexion vocale momentanément indisponible."
                    )
                    val isFatalReason = !com.example.data.local.ApiKeyManager.hasActiveInternetConnection() ||
                        manager.lastConnectionIsFatal.value ||
                        cleanReason.contains("indisponible", ignoreCase = true) ||
                        cleanReason.contains("microphone", ignoreCase = true)
                    if (isFatalReason) {
                        isCallNoticeError = true
                        liveCallStatusNotice = cleanReason
                    } else {
                        isCallNoticeError = false
                        liveCallStatusNotice = null
                    }
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        if (isVoiceCallActive && isUsingFallbackRest) {
                            directVideoCallManager.startCall(videoMode = isVideoCallMode)
                            directVideoCallManager.setMuted(isLiveMicMuted)
                        }
                    }, 160L)
                }
            },
            onAiAudioPcm24k = { pcm24k ->
                if (isVideoCallMode && !isSimliQuotaExhausted) {
                    simliManager.sendGeminiPcm24k(pcm24k)
                }
            },
            isExternalAvatarAudioActive = {
                isVideoCallMode && !isSimliQuotaExhausted && simliManager.isStreamingAudioReady()
            },
            isExternalAvatarSpeaking = {
                isVideoCallMode && !isSimliQuotaExhausted && simliManager.isAvatarSpeaking.value
            },
            onInterruptExternalAvatar = {
                simliManager.skipPendingAudio()
            },
            onControlSignalDetected = { userText, aiRawText ->
                controlSignalHandlerRef.get().invoke(userText, aiRawText)
            }
        )
        manager
    }

    LaunchedEffect(Unit) {
        simliManager.prefetch()
    }

    LaunchedEffect(isOverlayVisible, currentUserId) {
        val synced = com.example.util.VideoCallQuotaManager.syncAndMergeWithCloud(
            context = context,
            accountKey = currentUserId,
            firebaseUid = com.example.data.remote.FirebaseAuthService.currentFirebaseUser?.uid
        )
        isSimliQuotaExhausted = synced.isSimliExhausted
        shouldPrewarmFallbackAvatar = isVideoCallMode
    }

    val isHtmlFallbackAvatarActive = isVideoCallMode &&
        (isSimliQuotaExhausted ||
            simliState == com.example.util.SimliAvatarState.KEY_MISSING ||
            simliState == com.example.util.SimliAvatarState.ERROR)

    LaunchedEffect(isVoiceCallActive, isVideoCallMode, isHtmlFallbackAvatarActive) {
        if (isVoiceCallActive && isVideoCallMode) {
            realtimeManager.setMaleFallbackAvatar(isHtmlFallbackAvatarActive)
            directVideoCallManager.setMaleFallbackAvatar(isHtmlFallbackAvatarActive)
        } else {
            directVideoCallManager.setMaleFallbackAvatar(false)
        }
    }

    LaunchedEffect(isVoiceCallActive, isVideoCallMode, isVoiceCallMinimized, isOverlayVisible, isSimliQuotaExhausted) {
        if (isVoiceCallActive && isVideoCallMode && !isVoiceCallMinimized && isOverlayVisible && !isSimliQuotaExhausted) {
            simliManager.start()
        } else {
            simliManager.stop()
        }
    }

    val realtimeCallState by realtimeManager.callState.collectAsState()
    val realtimeUserTranscript by realtimeManager.userTranscript.collectAsState()
    val realtimeAiTranscript by realtimeManager.aiTranscript.collectAsState()

    val readLiveSoundLevel = remember(ttsManager, directVideoCallManager, realtimeManager) {
        {
            if (isUsingFallbackRest) {
                when (liveCallState) {
                    VoiceCallState.SAM_SPEAKING -> ttsManager.ttsSoundLevel.value.coerceAtLeast(directVideoCallManager.soundLevel.value)
                    VoiceCallState.USER_SPEAKING -> directVideoCallManager.soundLevel.value
                    else -> 0f
                }
            } else {
                when (liveCallState) {
                    VoiceCallState.SAM_SPEAKING -> realtimeManager.soundLevel.value.coerceAtLeast(ttsManager.ttsSoundLevel.value)
                    VoiceCallState.USER_SPEAKING -> realtimeManager.soundLevel.value
                    else -> 0f
                }
            }
        }
    }

    val readLivePlaybackProgress = remember(ttsManager, realtimeManager) {
        {
            if (liveCallState != VoiceCallState.SAM_SPEAKING) {
                -1f
            } else {
                val ttsProg = ttsManager.ttsPlaybackProgress.value
                if (ttsProg in 0f..1f) ttsProg else realtimeManager.aiPlaybackProgress.value
            }
        }
    }

    LaunchedEffect(directVideoCallState, isUsingFallbackRest, isVoiceCallActive) {
        if (isVoiceCallActive && isUsingFallbackRest) {
            liveCallState = directVideoCallState
        }
    }

    LaunchedEffect(directVideoUserTranscript, isUsingFallbackRest, isVoiceCallActive) {
        if (isVoiceCallActive && isUsingFallbackRest) {
            val clean = com.example.util.FrenchSpeechAndSubtitleHelper.sanitizeFrenchOnlyTranscript(directVideoUserTranscript)
            liveUserDraft = clean
            if (clean.isNotBlank()) {
                lastCapturedUserTurnDraft = clean
            }
        }
    }

    LaunchedEffect(directVideoAiTranscript, isUsingFallbackRest, isVoiceCallActive) {
        if (isVoiceCallActive && isUsingFallbackRest) {
            liveAiDraft = com.example.util.FrenchSpeechAndSubtitleHelper.cleanSubtitleText(directVideoAiTranscript)
        }
    }

    LaunchedEffect(realtimeCallState, isUsingFallbackRest, isVoiceCallActive) {
        if (isVoiceCallActive && !isUsingFallbackRest) {
            liveCallState = realtimeCallState
        }
    }

    LaunchedEffect(realtimeUserTranscript, isUsingFallbackRest, isVoiceCallActive) {
        if (isVoiceCallActive && !isUsingFallbackRest) {
            val cleanTranscript = com.example.util.FrenchSpeechAndSubtitleHelper.sanitizeFrenchOnlyTranscript(realtimeUserTranscript)
            val lower = cleanTranscript.lowercase(Locale.ROOT)
            if (cleanTranscript.isBlank() ||
                lower.contains("burkina faso, ouagadougou, bobo-dioulasso") ||
                lower.contains("bobo-dioulasso, abdoul mohamine")
            ) {
                liveUserDraft = ""
            } else {
                liveUserDraft = cleanTranscript
                lastCapturedUserTurnDraft = cleanTranscript
            }
        }
    }

    LaunchedEffect(realtimeAiTranscript, isUsingFallbackRest, isVoiceCallActive) {
        if (isVoiceCallActive && !isUsingFallbackRest) {
            liveAiDraft = com.example.util.FrenchSpeechAndSubtitleHelper.cleanSubtitleText(realtimeAiTranscript)
        }
    }

    val beginLiveVoiceCall = {
        directVideoCallManager.stopCall()
        realtimeManager.stopCall()
        isListeningVoice = false
        speechManager.reset()
        ttsManager.stop()
        hideKeyboard()
        isUsingFallbackRest = false
        isLiveMicMuted = false
        liveUserDraft = ""
        liveAiDraft = ""
        liveCallStatusNotice = null
        isCallNoticeError = false
        liveCallState = VoiceCallState.CONNECTING
        isVideoCallMode = false
        latestVideoFrameRef.set(null)
        completedCallTurnCount = 0
        marriageProposalCount = 0
        isSafetyHangupTriggered = false
        pendingAutoHangupJob?.cancel()
        pendingNavigationJob?.cancel()
        isVoiceCallMinimized = false
        isVoiceCallActive = true
        viewModel.updateBackgroundVoiceCallMuted(false)
        realtimeManager.setMaleFallbackAvatar(false)
        directVideoCallManager.setMaleFallbackAvatar(false)
        realtimeManager.setMuted(false)
        realtimeManager.startCall(videoMode = false)
    }

    val beginLiveVideoCall = {
        val accountKey = viewModel.currentUserId.value
        val initialQuota = com.example.util.VideoCallQuotaManager.getStatus(context, accountKey)
        if (initialQuota.isExhausted) {
            showVideoQuotaExhaustedDialog = true
        } else {
            hasCameraPermission = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
            // L'appel vidéo Sara utilise exactement la même technologie temps réel que Vocal Saturne
            // (GoogleGeminiLiveCallManager en mode vidéo + voix Aoede + images caméra en direct vers Simli)
            // avec bascule automatique ultra-rapide vers l'avatar de secours après 5 min (30 min au total/jour).
            directVideoCallManager.stopCall()
            realtimeManager.stopCall()
            isListeningVoice = false
            speechManager.reset()
            ttsManager.stop()
            hideKeyboard()
            isUsingFallbackRest = false
            isLiveMicMuted = false
            liveUserDraft = ""
            liveAiDraft = ""
            liveCallStatusNotice = null
            isCallNoticeError = false
            liveCallState = VoiceCallState.CONNECTING
            isVideoCallMode = true
            isSimliQuotaExhausted = initialQuota.isSimliExhausted
            shouldPrewarmFallbackAvatar = true
            completedCallTurnCount = 0
            marriageProposalCount = 0
            isSafetyHangupTriggered = false
            pendingAutoHangupJob?.cancel()
            pendingNavigationJob?.cancel()
            isVoiceCallMinimized = false
            isVoiceCallActive = true
            viewModel.updateBackgroundVoiceCallMuted(false)
            val willStartInHtmlFallback = initialQuota.isSimliExhausted ||
                com.example.data.local.ApiKeyManager.getOrderedSimliCandidateKeys(context = context).isEmpty()
            realtimeManager.setMaleFallbackAvatar(willStartInHtmlFallback)
            directVideoCallManager.setMaleFallbackAvatar(willStartInHtmlFallback)
            realtimeManager.setMuted(false)
            realtimeManager.startCall(videoMode = true)
        }
    }

    val hangUpLiveCall = {
        val wasVideoMode = isVideoCallMode
        pendingAutoHangupJob?.cancel()
        pendingAutoHangupJob = null
        pendingNavigationJob?.cancel()
        pendingNavigationJob = null
        isVoiceCallActive = false
        isVoiceCallMinimized = false
        isVideoCallMode = false
        shouldPrewarmFallbackAvatar = false
        latestVideoFrameRef.set(null)
        isUsingFallbackRest = false
        isLiveMicMuted = false
        completedCallTurnCount = 0
        marriageProposalCount = 0
        lastCapturedUserTurnDraft = ""
        isSafetyHangupTriggered = false
        liveUserDraft = ""
        liveAiDraft = ""
        liveCallStatusNotice = null
        isCallNoticeError = false
        viewModel.clearBackgroundCallOnly()
        directVideoCallManager.stopCall()
        realtimeManager.stopCall()
        simliManager.stop()
        speechManager.reset()
        ttsManager.stop()
        if (wasVideoMode) {
            com.example.util.VideoCallQuotaManager.pushToCloudAsync(
                context = context,
                accountKey = viewModel.currentUserId.value,
                firebaseUid = com.example.data.remote.FirebaseAuthService.currentFirebaseUser?.uid
            )
        }
    }

    val scheduleCallHangup: (
        reason: com.example.util.CallEndReason,
        delayMs: Long,
        noticeText: String?,
        toastText: String?
    ) -> Unit = { reason, delayMs, noticeText, toastText ->
        if (!isSafetyHangupTriggered && isVoiceCallActive) {
            isSafetyHangupTriggered = true
            val isErrorReason = reason == com.example.util.CallEndReason.SEXUAL_CONTENT ||
                reason == com.example.util.CallEndReason.INDECENT_CAMERA ||
                reason == com.example.util.CallEndReason.MARRIAGE_PERSISTENCE
            if (!noticeText.isNullOrBlank()) {
                liveCallStatusNotice = noticeText
                isCallNoticeError = isErrorReason
            }
            if (!toastText.isNullOrBlank()) {
                Toast.makeText(context, toastText, Toast.LENGTH_SHORT).show()
            }
            pendingAutoHangupJob?.cancel()
            pendingAutoHangupJob = scope.launch {
                kotlinx.coroutines.delay(delayMs)
                hangUpLiveCall()
                if (!isOverlayVisible) {
                    viewModel.closeSamAiModal(clearChat = true)
                }
            }
        }
    }

    controlSignalHandlerRef.set { userText, aiRawText ->
        if (!isVoiceCallActive) return@set
        val effectiveUserText = userText.ifBlank { lastCapturedUserTurnDraft }
        lastCapturedUserTurnDraft = ""

        val parsedAi = com.example.util.VoiceCallControlAndModeration.parseAiControlTags(aiRawText)
        val moderation = com.example.util.VoiceCallControlAndModeration.evaluateUserTurnModeration(
            userText = effectiveUserText,
            marriageProposalCount = marriageProposalCount,
            completedTurnCount = completedCallTurnCount
        )

        when {
            parsedAi.endCallReason == com.example.util.CallEndReason.INDECENT_CAMERA -> {
                scheduleCallHangup(
                    com.example.util.CallEndReason.INDECENT_CAMERA,
                    1_200L,
                    "Appel vidéo interrompu : contenu inapproprié détecté à la caméra.",
                    "Appel vidéo coupé par sécurité."
                )
                return@set
            }
            moderation is com.example.util.CallModerationDecision.HangUpNow -> {
                val toastMsg = when (moderation.reason) {
                    com.example.util.CallEndReason.SEXUAL_CONTENT -> "Appel interrompu (propos sexuels non autorisés)."
                    com.example.util.CallEndReason.MARRIAGE_PERSISTENCE -> "Appel terminé (demande répétée)."
                    com.example.util.CallEndReason.USER_GOODBYE -> "Appel terminé. À bientôt !"
                    else -> null
                }
                scheduleCallHangup(
                    moderation.reason,
                    moderation.delayBeforeCloseMs,
                    toastMsg,
                    if (!isOverlayVisible) toastMsg else null
                )
                return@set
            }
            parsedAi.endCallReason != null -> {
                val reason = parsedAi.endCallReason
                val toastMsg = when (reason) {
                    com.example.util.CallEndReason.SEXUAL_CONTENT -> "Appel interrompu (propos sexuels non autorisés)."
                    com.example.util.CallEndReason.MARRIAGE_PERSISTENCE -> "Appel terminé."
                    com.example.util.CallEndReason.USER_GOODBYE -> "Appel terminé. À bientôt !"
                    else -> null
                }
                scheduleCallHangup(
                    reason,
                    1_900L,
                    toastMsg,
                    if (!isOverlayVisible) toastMsg else null
                )
                return@set
            }
            moderation is com.example.util.CallModerationDecision.WarnMarriageFirstTime || parsedAi.marriageSignalDetected -> {
                marriageProposalCount++
            }
        }

        val navCommand = parsedAi.navigationCommand
            ?: com.example.util.VoiceCallControlAndModeration.detectDirectVoiceAppCommand(effectiveUserText)
        if (navCommand != null) {
            pendingNavigationJob?.cancel()
            pendingNavigationJob = scope.launch {
                kotlinx.coroutines.delay(350L)
                if (!isVoiceCallActive || isSafetyHangupTriggered) return@launch
                if (navCommand.closeCallAfter) {
                    viewModel.dispatchVoiceAppCommand(navCommand)
                    kotlinx.coroutines.delay(1_100L)
                    hangUpLiveCall()
                    viewModel.closeSamAiModal(clearChat = true)
                } else {
                    if (isVideoCallMode) {
                        isVideoCallMode = false
                        latestVideoFrameRef.set(null)
                        simliManager.stop()
                        if (isUsingFallbackRest) {
                            directVideoCallManager.stopCall()
                            directVideoCallManager.startCall(videoMode = false)
                            directVideoCallManager.setMuted(isLiveMicMuted)
                        } else {
                            realtimeManager.setVideoCallMode(false)
                        }
                    }
                    viewModel.hideSamAiOverlayKeepBackgroundCall(navCommand.labelFr)
                    viewModel.dispatchVoiceAppCommand(navCommand)
                }
            }
        }

        if (effectiveUserText.isNotBlank() || parsedAi.cleanSpokenText.isNotBlank()) {
            completedCallTurnCount++
        }
    }

    LaunchedEffect(liveCallStatusNotice, isCallNoticeError, isVoiceCallActive) {
        if (isVoiceCallActive && !isCallNoticeError && !liveCallStatusNotice.isNullOrBlank()) {
            kotlinx.coroutines.delay(4_000L)
            if (!isCallNoticeError) {
                liveCallStatusNotice = null
            }
        }
    }

    val toggleLiveMicMute = {
        isLiveMicMuted = !isLiveMicMuted
        viewModel.updateBackgroundVoiceCallMuted(isLiveMicMuted)
        if (isUsingFallbackRest) {
            directVideoCallManager.setMuted(isLiveMicMuted)
        } else {
            realtimeManager.setMuted(isLiveMicMuted)
        }
    }

    val backgroundCallActionSignal by viewModel.backgroundCallActionSignal.collectAsState()
    LaunchedEffect(backgroundCallActionSignal) {
        val signal = backgroundCallActionSignal ?: return@LaunchedEffect
        when (signal.second) {
            "REOPEN_FULLSCREEN" -> {
                isVoiceCallMinimized = false
                viewModel.openSamAiModal(null)
            }
            "TOGGLE_MUTE" -> {
                toggleLiveMicMute()
            }
            "HANGUP" -> {
                hangUpLiveCall()
                viewModel.closeSamAiModal(clearChat = true)
            }
        }
        viewModel.consumeBackgroundCallAction()
    }

    LaunchedEffect(isVoiceCallActive, isVideoCallMode, isVoiceCallMinimized, isOverlayVisible) {
        if (isVoiceCallActive && isVideoCallMode && !isVoiceCallMinimized && isOverlayVisible) {
            var lastCheckedHash = 0
            while (isVoiceCallActive && isVideoCallMode && !isVoiceCallMinimized && isOverlayVisible && !isSafetyHangupTriggered) {
                kotlinx.coroutines.delay(2_600L)
                val frame = latestVideoFrameRef.get() ?: continue
                val frameHash = frame.contentHashCode()
                if (frameHash == lastCheckedHash) continue
                lastCheckedHash = frameHash
                val apiKey = com.example.util.VoiceCallControlAndModeration.resolveEffectiveApiKey(context)
                if (apiKey.isBlank()) continue
                val unsafe = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    com.example.util.VoiceCallControlAndModeration.inspectVideoFrameForIndecentContent(apiKey, frame)
                }
                if (unsafe && isVoiceCallActive && isVideoCallMode) {
                    if (isUsingFallbackRest) {
                        directVideoCallManager.interruptAiSpeech()
                    } else {
                        realtimeManager.interruptAiSpeech()
                    }
                    scheduleCallHangup(
                        com.example.util.CallEndReason.INDECENT_CAMERA,
                        250L,
                        "Appel vidéo interrompu : contenu inapproprié détecté à la caméra.",
                        "Appel vidéo coupé par sécurité."
                    )
                    break
                }
            }
        }
    }

    // Décompte quotidien d'appel vidéo : 30 min au total / jour (5 min Simli Sara + 25 min avatar de secours Sam AI)
    LaunchedEffect(isVoiceCallActive, isVideoCallMode, isVoiceCallMinimized, isOverlayVisible) {
        if (isVoiceCallActive && isVideoCallMode && !isVoiceCallMinimized && isOverlayVisible) {
            val accountKey = viewModel.currentUserId.value
            val firebaseUid = com.example.data.remote.FirebaseAuthService.currentFirebaseUser?.uid
            val cloudMerged = com.example.util.VideoCallQuotaManager.syncAndMergeWithCloud(
                context = context,
                accountKey = accountKey,
                firebaseUid = firebaseUid
            )
            isSimliQuotaExhausted = cloudMerged.isSimliExhausted
            shouldPrewarmFallbackAvatar = true
            if (cloudMerged.isExhausted) {
                com.example.util.VideoCallQuotaManager.playShortAlarm()
                hangUpLiveCall()
                showVideoQuotaExhaustedDialog = true
                return@LaunchedEffect
            }
            if (!cloudMerged.isSimliExhausted && cloudMerged.remainingSimliSeconds <= 20L && !isUsingFallbackRest) {
                realtimeManager.prewarmMaleFallbackSession()
            }

            var secondsSinceSync = 0
            while (isVoiceCallActive && isVideoCallMode && !isVoiceCallMinimized && isOverlayVisible && !isSafetyHangupTriggered) {
                kotlinx.coroutines.delay(1_000L)
                if (!isVoiceCallActive || !isVideoCallMode || isVoiceCallMinimized || !isOverlayVisible || isSafetyHangupTriggered) {
                    break
                }
                val isSessionConnected = liveCallState != VoiceCallState.CONNECTING ||
                    simliState == com.example.util.SimliAvatarState.LIVE
                if (!isSessionConnected) continue

                val wasSimliExhausted = isSimliQuotaExhausted
                val isSimliActiveThisSecond = !wasSimliExhausted &&
                    simliState == com.example.util.SimliAvatarState.LIVE
                val status = com.example.util.VideoCallQuotaManager.consumeVideoCallSeconds(
                    context = context,
                    accountKey = viewModel.currentUserId.value,
                    secondsToAdd = 1L,
                    consumeSimli = isSimliActiveThisSecond
                )
                secondsSinceSync++

                if (!status.isSimliExhausted) {
                    shouldPrewarmFallbackAvatar = true
                    if (status.remainingSimliSeconds <= 20L && !isUsingFallbackRest) {
                        realtimeManager.prewarmMaleFallbackSession()
                    }
                } else if (!wasSimliExhausted && !status.isExhausted) {
                    // 5 min Simli écoulées : alarme exacte de 0,10 s et bascule immédiate (< 1 ms) sans attendre de recomposition
                    isSimliQuotaExhausted = true
                    shouldPrewarmFallbackAvatar = true
                    realtimeManager.setMaleFallbackAvatar(true)
                    directVideoCallManager.setMaleFallbackAvatar(true)
                    simliManager.stop()
                    com.example.util.VideoCallQuotaManager.playShortAlarm()
                    val remainingMinutes = ((status.remainingTotalSeconds + 59L) / 60L).coerceAtLeast(1L).toInt()
                    liveCallStatusNotice = context.getString(R.string.video_call_simli_switched_notice, remainingMinutes)
                    isCallNoticeError = false
                    com.example.util.VideoCallQuotaManager.pushToCloudAsync(
                        context = context,
                        accountKey = viewModel.currentUserId.value,
                        firebaseUid = com.example.data.remote.FirebaseAuthService.currentFirebaseUser?.uid
                    )
                    secondsSinceSync = 0
                }

                if (status.isExhausted) {
                    com.example.util.VideoCallQuotaManager.playShortAlarm()
                    com.example.util.VideoCallQuotaManager.pushToCloudAsync(
                        context = context,
                        accountKey = viewModel.currentUserId.value,
                        firebaseUid = com.example.data.remote.FirebaseAuthService.currentFirebaseUser?.uid
                    )
                    hangUpLiveCall()
                    showVideoQuotaExhaustedDialog = true
                    break
                }
                if (secondsSinceSync >= 15) {
                    secondsSinceSync = 0
                    com.example.util.VideoCallQuotaManager.pushToCloudAsync(
                        context = context,
                        accountKey = viewModel.currentUserId.value,
                        firebaseUid = com.example.data.remote.FirebaseAuthService.currentFirebaseUser?.uid
                    )
                }
            }
        }
    }

    val handleSaturnOrbTap = {
        if (isUsingFallbackRest) {
            when (liveCallState) {
                VoiceCallState.USER_SPEAKING -> directVideoCallManager.commitUserSpeechNow()
                VoiceCallState.SAM_SPEAKING, VoiceCallState.THINKING -> directVideoCallManager.interruptAiSpeech()
                else -> {}
            }
        } else {
            when (liveCallState) {
                VoiceCallState.USER_SPEAKING -> realtimeManager.commitUserSpeechNow()
                VoiceCallState.SAM_SPEAKING, VoiceCallState.THINKING -> realtimeManager.interruptAiSpeech()
                else -> {}
            }
        }
    }

    val liveCallPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            beginLiveVoiceCall()
        } else {
            Toast.makeText(context, "Permission micro requise pour l'appel", Toast.LENGTH_SHORT).show()
        }
    }

    val liveVideoCallPermissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val micGranted = permissions[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        hasCameraPermission = permissions[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (micGranted) {
            beginLiveVideoCall()
        } else {
            Toast.makeText(context, "Permission micro requise pour l'appel vidéo", Toast.LENGTH_SHORT).show()
        }
    }

    val cameraOnlyPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        hasCameraPermission = isGranted || ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasCameraPermission) {
            Toast.makeText(context, "Autorisez la caméra pour la vision en direct", Toast.LENGTH_SHORT).show()
        }
    }

    val openOrSwitchToVideoCall = {
        if (com.example.util.VideoCallQuotaManager.isVideoQuotaExhausted(context, viewModel.currentUserId.value)) {
            showVideoQuotaExhaustedDialog = true
        } else {
            val micOk = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val camOk = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            hasCameraPermission = camOk
            if (micOk && camOk) {
                beginLiveVideoCall()
            } else {
                val needed = mutableListOf<String>()
                if (!micOk) needed.add(Manifest.permission.RECORD_AUDIO)
                if (!camOk) needed.add(Manifest.permission.CAMERA)
                liveVideoCallPermissionsLauncher.launch(needed.toTypedArray())
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            ttsManager.stop()
            isListeningVoice = true
            speechManager.startListening(
                language = "Français",
                onResult = { transcript ->
                    isListeningVoice = false
                    speechManager.reset()
                    if (transcript.isNotBlank()) {
                        inputText = transcript
                        hideKeyboard()
                        viewModel.askSamAiGemini(userQuestion = transcript)
                        inputText = ""
                    }
                },
                onError = { err ->
                    isListeningVoice = false
                    val safeMsg = com.example.util.UserErrorSanitizer.sanitizeAndRecord(
                        source = "Dictée vocale Assistant",
                        rawMessage = err,
                        fallback = "Dictée vocale momentanément indisponible."
                    )
                    Toast.makeText(context, safeMsg, Toast.LENGTH_SHORT).show()
                }
            )
        } else {
            Toast.makeText(context, "Permission micro requise pour la dictée vocale", Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(partialTranscript, isListeningVoice) {
        if (isListeningVoice && partialTranscript.isNotBlank()) {
            inputText = partialTranscript
        }
    }

    // Défilement fluide et naturel vers le nouveau message ou transcription vocale en direct
    LaunchedEffect(chatMessages.size, liveUserDraft, liveAiDraft, isVoiceCallMinimized) {
        val totalItems = chatMessages.size +
            (if (liveUserDraft.isNotBlank()) 1 else 0) +
            (if (liveAiDraft.isNotBlank()) 1 else 0)
        if (totalItems > 0) {
            val targetIndex = (totalItems - 1).coerceAtLeast(0)
            listState.animateScrollToItem(targetIndex)
        }
    }

    // Réinitialisation de la session de chat (message de bienvenue seul)
    // Mode éphémère : dès l'ouverture, tout historique antérieur est nettoyé
    LaunchedEffect(Unit) {
        viewModel.clearSamAiChat(deleteFromFirebase = true)
    }

    // Dès que l'utilisateur quitte l'écran de Sam AI (fermeture, retour, bascule),
    // l'appel est coupé et toutes les discussions sont automatiquement supprimées sans rien enregistrer
    DisposableEffect(Unit) {
        onDispose {
            hangUpLiveCall()
            simliManager.release()
            viewModel.clearSamAiChat(deleteFromFirebase = true)
        }
    }

    // Si une question initiale a été passée, on la pose immédiatement
    LaunchedEffect(initialQuestion) {
        if (!initialQuestion.isNullOrBlank()) {
            viewModel.askSamAiGemini(initialQuestion)
            inputText = ""
        }
    }

    androidx.activity.compose.BackHandler(enabled = isOverlayVisible, onBack = {
        if (isVoiceCallActive && !isVoiceCallMinimized) {
            isVoiceCallMinimized = true
        } else {
            hangUpLiveCall()
            viewModel.clearSamAiChat(deleteFromFirebase = true)
            onDismiss()
        }
    })

    if (isOverlayVisible) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.55f))
                .clickable(
                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                    indication = null
                ) {
                    hangUpLiveCall()
                    viewModel.clearSamAiChat(deleteFromFirebase = true)
                    onDismiss()
                }
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .consumeWindowInsets(WindowInsets.safeDrawing)
                .padding(horizontal = 8.dp, vertical = 8.dp)
                .testTag("sam_ai_modal_backdrop"),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                        indication = null
                    ) {
                        // Empêcher la fermeture si on clique à l'intérieur
                    }
                    .testTag("modal_sam_ai_gemini"),
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp,
                shadowElevation = 10.dp
            ) {
                Column(
                    modifier = Modifier.fillMaxSize()
                ) {
                    // =========================================================================
                    // EN-TÊTE SUPÉRIEUR : IDENTITÉ SAM AI & GEMINI
                    // =========================================================================
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(
                                        Brush.linearGradient(
                                            listOf(Color(0xFF1E88E5), Color(0xFF00897B), Color(0xFFFFB300))
                                        )
                                    )
                                    .padding(2.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.surface),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Default.AutoAwesome,
                                        contentDescription = "SAM AI",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(12.dp))

                            Text(
                                text = "SAM AI",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            // Bouton réinitialiser / effacer la conversation immédiatement
                            IconButton(
                                onClick = {
                                    viewModel.clearSamAiChat(deleteFromFirebase = true)
                                    Toast.makeText(context, "Discussion effacée", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("btn_sam_ai_refresh_chat")
                            ) {
                                Icon(
                                    Icons.Default.Refresh,
                                    contentDescription = "Nouvelle discussion",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                            // Bouton fermer (coupe l'appel si actif et efface tout en quittant)
                            IconButton(
                                onClick = {
                                    hangUpLiveCall()
                                    viewModel.clearSamAiChat(deleteFromFirebase = true)
                                    onDismiss()
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("btn_sam_ai_close_modal")
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "Fermer",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                // =========================================================================
                // PLANÈTE SATURNE MINIMISÉE DANS LE CHAT (APPEL VOCAL ACTIF EN DIRECT)
                // =========================================================================
                AnimatedVisibility(
                    visible = isVoiceCallActive && isVoiceCallMinimized,
                    enter = expandVertically(spring(dampingRatio = 0.78f, stiffness = 420f)) + fadeIn(),
                    exit = shrinkVertically(spring(dampingRatio = 0.85f, stiffness = 420f)) + fadeOut()
                ) {
                    val ttsSoundLevel by ttsManager.ttsSoundLevel.collectAsState()
                    val directVideoSoundLevel by directVideoCallManager.soundLevel.collectAsState()
                    val realtimeSoundLevel by realtimeManager.soundLevel.collectAsState()
                    val minimizedSoundLevel = if (isUsingFallbackRest) {
                        when (liveCallState) {
                            VoiceCallState.SAM_SPEAKING -> ttsSoundLevel.coerceAtLeast(directVideoSoundLevel)
                            VoiceCallState.USER_SPEAKING -> directVideoSoundLevel
                            else -> 0f
                        }
                    } else {
                        when (liveCallState) {
                            VoiceCallState.SAM_SPEAKING, VoiceCallState.USER_SPEAKING -> realtimeSoundLevel
                            else -> 0f
                        }
                    }
                    SamAiMinimizedSaturnBar(
                        soundLevel = minimizedSoundLevel,
                        callState = liveCallState,
                        isMicMuted = isLiveMicMuted,
                        onExpandToFullScreen = {
                            if (isVideoCallMode) {
                                directVideoCallManager.stopCall()
                                realtimeManager.stopCall()
                                isVideoCallMode = false
                                isUsingFallbackRest = false
                                latestVideoFrameRef.set(null)
                                simliManager.stop()
                                liveCallState = VoiceCallState.CONNECTING
                                realtimeManager.setMuted(isLiveMicMuted)
                                realtimeManager.startCall(videoMode = false)
                            } else {
                                realtimeManager.setVideoCallMode(false)
                            }
                            isVoiceCallMinimized = false
                        },
                        onSwitchToVideo = openOrSwitchToVideoCall,
                        onToggleMute = toggleLiveMicMute,
                        onHangUp = hangUpLiveCall
                    )
                }

                val hasUserAskedQuestion = remember(chatMessages) {
                    chatMessages.any { it.sender == "user" }
                }
                val showConversationList = hasUserAskedQuestion ||
                    isVoiceCallActive ||
                    liveUserDraft.isNotBlank() ||
                    liveAiDraft.isNotBlank()

                // =========================================================================
                // ZONE CENTRALE (VIDE / ACCUEIL OU CONVERSATION ACTIVE) - STYLE CHATGPT
                // =========================================================================
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.background)
                        .clickable(
                            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                            indication = null
                        ) {
                            hideKeyboard()
                        }
                ) {
                    if (!showConversationList) {
                        // Espace épuré et propre en attente de la première question
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            // Vide et propre : aucune écriture superflue au centre
                        }
                    } else {
                        // Liste de discussion active (incluant la parole et les réponses vocales en direct)
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 12.dp),
                            contentPadding = PaddingValues(top = 10.dp, bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(chatMessages, key = { it.id }) { msg ->
                                val isLatestResponse = !isThinking && msg.sender == "sam_ai" && msg.id == chatMessages.lastOrNull { it.sender == "sam_ai" }?.id
                                ChatBubbleItem(
                                    message = msg,
                                    isLatestResponse = isLatestResponse,
                                    ttsManager = ttsManager,
                                    onCopy = {
                                        val clip = ClipData.newPlainText("SAM AI", msg.text)
                                        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
                                        Toast.makeText(context, "Texte copié !", Toast.LENGTH_SHORT).show()
                                    },
                                    onDetailRequest = {
                                        if (!isThinking) {
                                            viewModel.askSamAiGemini("Peux-tu détailler et approfondir ta réponse précédente ?")
                                        }
                                    }
                                )
                            }

                            // Parole de l'utilisateur en direct dans le chat pendant l'appel vocal
                            if (liveUserDraft.isNotBlank()) {
                                item(key = "live_user_transcript_bubble") {
                                    LiveVoiceTranscriptBubble(
                                        text = liveUserDraft,
                                        isUser = true
                                    )
                                }
                            }

                            // Réponse de SAM AI en direct dans le chat pendant l'appel vocal
                            if (liveAiDraft.isNotBlank()) {
                                item(key = "live_ai_transcript_bubble") {
                                    LiveVoiceTranscriptBubble(
                                        text = liveAiDraft,
                                        isUser = false
                                    )
                                }
                            }

                            // Indicateur de chargement / réflexion IA
                            if (isThinking || (isVoiceCallActive && liveCallState == VoiceCallState.THINKING && liveAiDraft.isBlank())) {
                                item(key = "thinking_gemini_indicator") {
                                    ThinkingGeminiIndicator()
                                }
                            }
                        }
                    }
                }

                // =========================================================================
                // BARRE DE SAISIE MODERNE STYLE CHATGPT ANCRÉE EN BAS
                // =========================================================================
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    tonalElevation = 4.dp,
                    shape = RoundedCornerShape(28.dp),
                    border = androidx.compose.foundation.BorderStroke(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    ) {
                        // Statut vocal actif
                        if (isListeningVoice) {
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = if (partialTranscript.isNotBlank()) partialTranscript else "Parlez, SAM AI écoute...",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            isListeningVoice = false
                                            speechManager.stopListening { transcript ->
                                                speechManager.reset()
                                                if (transcript.isNotBlank()) {
                                                    inputText = transcript
                                                    hideKeyboard()
                                                    viewModel.askSamAiGemini(transcript)
                                                    inputText = ""
                                                }
                                            }
                                        },
                                        modifier = Modifier.size(24.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Stop,
                                            contentDescription = "Arrêter",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            // Bouton Dictée vocale (ou Mute/Unmute direct si un appel vocal Saturne est en cours)
                            IconButton(
                                onClick = {
                                    if (isVoiceCallActive) {
                                        toggleLiveMicMute()
                                    } else if (isListeningVoice) {
                                        isListeningVoice = false
                                        speechManager.stopListening { transcript ->
                                            speechManager.reset()
                                            if (transcript.isNotBlank()) {
                                                inputText = transcript
                                                hideKeyboard()
                                                viewModel.askSamAiGemini(userQuestion = transcript)
                                                inputText = ""
                                            }
                                        }
                                    } else {
                                        val hasPermission = ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.RECORD_AUDIO
                                        ) == PackageManager.PERMISSION_GRANTED

                                        if (hasPermission) {
                                            ttsManager.stop()
                                            isListeningVoice = true
                                            speechManager.startListening(
                                                language = "Français",
                                                onResult = { transcript ->
                                                    isListeningVoice = false
                                                    speechManager.reset()
                                                    if (transcript.isNotBlank()) {
                                                        inputText = transcript
                                                        hideKeyboard()
                                                        viewModel.askSamAiGemini(userQuestion = transcript)
                                                        inputText = ""
                                                    }
                                                },
                                                onError = { err ->
                                                    isListeningVoice = false
                                                    val safeMsg = com.example.util.UserErrorSanitizer.sanitizeAndRecord(
                                                        source = "Dictée vocale Assistant",
                                                        rawMessage = err,
                                                        fallback = "Microphone momentanément indisponible."
                                                    )
                                                    Toast.makeText(context, safeMsg, Toast.LENGTH_SHORT).show()
                                                }
                                            )
                                        } else {
                                            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                    }
                                },
                                modifier = Modifier.size(40.dp)
                            ) {
                                val showMicMuted = if (isVoiceCallActive) isLiveMicMuted else isListeningVoice
                                Icon(
                                    if (showMicMuted) Icons.Default.MicOff else Icons.Default.Mic,
                                    contentDescription = if (isVoiceCallActive) "Couper ou activer le micro" else "Dictée vocale",
                                    tint = if (showMicMuted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(22.dp)
                                )
                            }

                            // Action d'envoi unifiée
                            val handleSendMessage: () -> Unit = {
                                if (inputText.isNotBlank() && !isThinking) {
                                    val query = inputText.trim()
                                    inputText = ""
                                    hideKeyboard()
                                    if (isVoiceCallActive && isUsingFallbackRest) {
                                        directVideoCallManager.sendTypedPromptDuringCall(query)
                                    } else if (isVoiceCallActive && !isUsingFallbackRest && realtimeManager.sendTypedPrompt(query)) {
                                        // Envoyé directement dans la session temps réel Saturne / Sara
                                    } else if (isVoiceCallActive) {
                                        liveCallState = VoiceCallState.THINKING
                                        viewModel.askSamAiGemini(
                                            userQuestion = query,
                                            isVoiceCall = true,
                                            isSaraVideoPersona = isVideoCallMode && !isHtmlFallbackAvatarActive,
                                            videoFrameJpeg = if (isVideoCallMode) latestVideoFrameRef.get() else null,
                                            onReply = { botReply ->
                                                if (isVoiceCallActive) {
                                                    liveAiDraft = botReply
                                                    liveCallState = VoiceCallState.SAM_SPEAKING
                                                    ttsManager.speakWithCallback(
                                                        text = botReply,
                                                        language = "Français",
                                                        voiceNameOverride = if (isVideoCallMode && !isHtmlFallbackAvatarActive) "Aoede" else "Puck",
                                                        onStart = {
                                                            liveAiDraft = botReply
                                                            liveCallState = VoiceCallState.SAM_SPEAKING
                                                        },
                                                        onDone = {
                                                            if (isVoiceCallActive) {
                                                                liveAiDraft = ""
                                                                liveCallState = VoiceCallState.USER_SPEAKING
                                                            }
                                                        },
                                                        onError = {
                                                            if (isVoiceCallActive) {
                                                                liveAiDraft = ""
                                                                liveCallState = VoiceCallState.USER_SPEAKING
                                                            }
                                                        }
                                                    )
                                                }
                                            },
                                            onError = { errMsg ->
                                                val safeMsg = com.example.util.UserErrorSanitizer.sanitizeAndRecord(
                                                    source = "Assistant vocal en direct",
                                                    rawMessage = errMsg,
                                                    fallback = "Impossible de répondre pour le moment."
                                                )
                                                Toast.makeText(context, safeMsg, Toast.LENGTH_SHORT).show()
                                                liveCallState = VoiceCallState.USER_SPEAKING
                                            }
                                        )
                                    } else {
                                        viewModel.askSamAiGemini(query)
                                    }
                                }
                            }

                            // Champ de texte fluide sans bordure encombrante style ChatGPT
                            OutlinedTextField(
                                value = inputText,
                                onValueChange = { inputText = it },
                                placeholder = {
                                    Text(
                                        text = if (isVoiceCallActive) "Parlez ou écrivez à SAM AI..." else "Message SAM AI...",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("input_sam_ai_question"),
                                maxLines = 4,
                                textStyle = MaterialTheme.typography.bodyLarge.copy(
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 15.sp
                                ),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(
                                    onSend = { handleSendMessage() }
                                ),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedContainerColor = Color.Transparent,
                                    unfocusedContainerColor = Color.Transparent,
                                    focusedBorderColor = Color.Transparent,
                                    unfocusedBorderColor = Color.Transparent,
                                    focusedTextColor = MaterialTheme.colorScheme.onSurface,
                                    unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                                    cursorColor = MaterialTheme.colorScheme.primary
                                )
                            )

                            // Bouton Envoyer circulaire moderne style ChatGPT
                            val canSend = inputText.isNotBlank() && !isThinking
                            Surface(
                                onClick = { handleSendMessage() },
                                enabled = canSend,
                                shape = CircleShape,
                                color = if (canSend) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                                modifier = Modifier
                                    .size(38.dp)
                                    .testTag("button_send_sam_ai")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.Send,
                                        contentDescription = "Envoyer",
                                        tint = if (canSend) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }

                            // Bouton Appel Vocal Saturne (cercle noir avec 5 barres d'ondes vocales ||I||)
                            Surface(
                                onClick = {
                                    if (isVoiceCallActive) {
                                        if (isVideoCallMode) {
                                            directVideoCallManager.stopCall()
                                            realtimeManager.stopCall()
                                            isVideoCallMode = false
                                            isUsingFallbackRest = false
                                            latestVideoFrameRef.set(null)
                                            simliManager.stop()
                                            liveCallState = VoiceCallState.CONNECTING
                                            realtimeManager.setMuted(isLiveMicMuted)
                                            realtimeManager.startCall(videoMode = false)
                                        } else {
                                            realtimeManager.setVideoCallMode(false)
                                        }
                                        isVoiceCallMinimized = false
                                    } else {
                                        val hasPermission = ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.RECORD_AUDIO
                                        ) == PackageManager.PERMISSION_GRANTED
                                        if (hasPermission) {
                                            beginLiveVoiceCall()
                                        } else {
                                            liveCallPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                    }
                                },
                                shape = CircleShape,
                                color = Color(0xFF0F1115),
                                modifier = Modifier
                                    .size(40.dp)
                                    .testTag("btn_start_voice_call_pill")
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.fillMaxSize()
                                ) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(2.6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        val barHeights = listOf(7.dp, 13.dp, 19.dp, 13.dp, 7.dp)
                                        barHeights.forEach { barHeight ->
                                            Box(
                                                modifier = Modifier
                                                    .width(2.5.dp)
                                                    .height(barHeight)
                                                    .clip(RoundedCornerShape(50))
                                                    .background(Color.White)
                                            )
                                        }
                                    }
                                }
                            }

                            // Bouton Appel Vidéo en direct (Sam AI + Caméra temps réel)
                            Surface(
                                onClick = openOrSwitchToVideoCall,
                                shape = CircleShape,
                                color = Color(0xFF1565C0),
                                modifier = Modifier
                                    .size(40.dp)
                                    .testTag("btn_start_video_call_pill")
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.fillMaxSize()
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Videocam,
                                        contentDescription = androidx.compose.ui.res.stringResource(R.string.video_call_start),
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Dialogue vocal immersif en langue Mooré
        if (showMooreVoiceDialog) {
            MooreVoiceDialog(
                onDismiss = {
                    speechManager.reset()
                    showMooreVoiceDialog = false
                },
                speechManager = speechManager,
                ttsManager = ttsManager,
                onSendQuery = { queryText ->
                    showMooreVoiceDialog = false
                    viewModel.askSamAiGemini(
                        userQuestion = queryText,
                        isMooreVoice = true,
                        onReply = { botReply ->
                            ttsManager.speak(botReply, "mooré")
                        }
                    )
                }
            )
        }

        // Mode Appel Vocal Saturne OU Appel Vidéo Split-Screen en direct
        if (isVoiceCallActive && !isVoiceCallMinimized) {
            val overlayAiTranscript = if (isUsingFallbackRest) {
                liveAiDraft
            } else {
                com.example.util.FrenchSpeechAndSubtitleHelper.cleanSubtitleText(realtimeAiTranscript)
                    .ifBlank { liveAiDraft }
            }
            if (isVideoCallMode) {
                SamAiVideoCallFullScreenOverlay(
                    callState = liveCallState,
                    isMicMuted = isLiveMicMuted,
                    activeSoundLevelProvider = readLiveSoundLevel,
                    playbackProgressProvider = readLivePlaybackProgress,
                    hasCameraPermission = hasCameraPermission,
                    userTranscript = liveUserDraft,
                    aiTranscript = overlayAiTranscript,
                    statusNotice = liveCallStatusNotice,
                    isNoticeError = isCallNoticeError,
                    simliState = simliState,
                    simliVideoTrack = simliVideoTrack,
                    simliEglContext = simliManager.getEglContext(),
                    simliErrorNotice = simliErrorNotice,
                    forceFallbackAvatar = isSimliQuotaExhausted,
                    prewarmFallbackAvatar = shouldPrewarmFallbackAvatar,
                    onVideoFrameCaptured = { jpegBytes, motionScore ->
                        latestVideoFrameRef.set(jpegBytes)
                        if (isUsingFallbackRest) {
                            directVideoCallManager.updateCameraFrame(jpegBytes)
                        } else {
                            realtimeManager.sendVideoFrame(jpegBytes, motionScore)
                        }
                    },
                    onAvatarTap = handleSaturnOrbTap,
                    onToggleMute = toggleLiveMicMute,
                    onInterruptOrSpeak = handleSaturnOrbTap,
                    onSwitchToVoiceSaturn = {
                        directVideoCallManager.stopCall()
                        realtimeManager.stopCall()
                        isVideoCallMode = false
                        latestVideoFrameRef.set(null)
                        simliManager.stop()
                        speechManager.reset()
                        ttsManager.stop()
                        isUsingFallbackRest = false
                        liveUserDraft = ""
                        liveAiDraft = ""
                        liveCallState = VoiceCallState.CONNECTING
                        realtimeManager.setMaleFallbackAvatar(false)
                        directVideoCallManager.setMaleFallbackAvatar(false)
                        realtimeManager.setMuted(isLiveMicMuted)
                        realtimeManager.startCall(videoMode = false)
                    },
                    onRequestCameraPermission = {
                        cameraOnlyPermissionLauncher.launch(Manifest.permission.CAMERA)
                    },
                    onHangUp = hangUpLiveCall
                )
            } else {
                val ttsSoundLevel by ttsManager.ttsSoundLevel.collectAsState()
                val directVideoSoundLevel by directVideoCallManager.soundLevel.collectAsState()
                val realtimeSoundLevel by realtimeManager.soundLevel.collectAsState()
                val voiceOrbSoundLevel = if (isUsingFallbackRest) {
                    when (liveCallState) {
                        VoiceCallState.SAM_SPEAKING -> ttsSoundLevel.coerceAtLeast(directVideoSoundLevel)
                        VoiceCallState.USER_SPEAKING -> directVideoSoundLevel
                        else -> 0f
                    }
                } else {
                    when (liveCallState) {
                        VoiceCallState.SAM_SPEAKING, VoiceCallState.USER_SPEAKING -> realtimeSoundLevel
                        else -> 0f
                    }
                }
                SamAiVoiceCallFullScreenOverlay(
                    callState = liveCallState,
                    isMicMuted = isLiveMicMuted,
                    activeSoundLevel = voiceOrbSoundLevel,
                    playbackProgressProvider = readLivePlaybackProgress,
                    userTranscript = liveUserDraft,
                    aiTranscript = overlayAiTranscript,
                    statusNotice = liveCallStatusNotice,
                    isNoticeError = isCallNoticeError,
                    onOrbTap = handleSaturnOrbTap,
                    onToggleMute = toggleLiveMicMute,
                    onInterruptOrSpeak = handleSaturnOrbTap,
                    onSwitchToVideoCall = openOrSwitchToVideoCall,
                    onMinimizeToChat = {
                        isVoiceCallMinimized = true
                    },
                    onHangUp = hangUpLiveCall
                )
            }
        }
        }
    }

    if (showVideoQuotaExhaustedDialog) {
        AlertDialog(
            onDismissRequest = { showVideoQuotaExhaustedDialog = false },
            modifier = Modifier.testTag("dialog_video_quota_reached"),
            icon = {
                Icon(
                    imageVector = Icons.Default.VideocamOff,
                    contentDescription = androidx.compose.ui.res.stringResource(R.string.video_call_quota_reached_title),
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = {
                Text(
                    text = androidx.compose.ui.res.stringResource(R.string.video_call_quota_reached_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            text = {
                Text(
                    text = androidx.compose.ui.res.stringResource(R.string.video_call_quota_reached_message),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                Button(
                    onClick = { showVideoQuotaExhaustedDialog = false },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("btn_video_quota_reached_ok")
                ) {
                    Text(text = androidx.compose.ui.res.stringResource(R.string.video_call_quota_reached_ok))
                }
            }
        )
    }
}

/**
 * Bulle de message (Utilisateur ou SAM AI)
 */
@Composable
fun ChatBubbleItem(
    message: SamAiChatMessage,
    isLatestResponse: Boolean = false,
    ttsManager: TtsManager,
    onCopy: () -> Unit,
    onDetailRequest: (() -> Unit)? = null
) {
    val isUser = message.sender == "user"
    val timeStr = remember(message.timestamp) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.timestamp))
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Top
    ) {
        if (!isUser) {
            // Avatar SAM AI
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF1E88E5))
                    .padding(2.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
        }

        Column(
            modifier = Modifier.widthIn(max = 310.dp),
            horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
        ) {
            Surface(
                shape = RoundedCornerShape(
                    topStart = 18.dp,
                    topEnd = 18.dp,
                    bottomStart = if (isUser) 18.dp else 4.dp,
                    bottomEnd = if (isUser) 4.dp else 18.dp
                ),
                color = if (isUser) {
                    MaterialTheme.colorScheme.primary
                } else if (message.isError) {
                    MaterialTheme.colorScheme.errorContainer
                } else if (isLatestResponse && message.id != "welcome_msg") {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                },
                border = if (isLatestResponse && message.id != "welcome_msg") {
                    androidx.compose.foundation.BorderStroke(1.5.dp, Color(0xFF1E88E5).copy(alpha = 0.5f))
                } else null,
                shadowElevation = if (isLatestResponse && message.id != "welcome_msg") 3.dp else 1.dp
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {

                    if (message.language == "mooré") {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = if (isUser) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.2f) else Color(0xFF009639).copy(alpha = 0.15f),
                            modifier = Modifier.padding(bottom = 6.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("🇧🇫", fontSize = 10.sp)
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = if (isUser) "Question en Mooré" else "Réponse en Mooré (Gom-biiga)",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                    fontWeight = FontWeight.Bold,
                                    color = if (isUser) MaterialTheme.colorScheme.onPrimary else Color(0xFF009639)
                                )
                            }
                        }
                    }

                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            lineHeight = 20.sp,
                            fontSize = 14.sp
                        ),
                        color = if (isUser) {
                            MaterialTheme.colorScheme.onPrimary
                        } else if (message.isError) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    // Sources en temps réel (Google Search)
                    if (!isUser && message.sources.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(bottom = 4.dp)
                        ) {
                            Icon(
                                Icons.Default.TravelExplore,
                                contentDescription = null,
                                tint = Color(0xFF0D47A1),
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Sources Web en temps réel :",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
                        LazyRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(message.sources) { source ->
                                Surface(
                                    onClick = {
                                        try {
                                            uriHandler.openUri(source.url)
                                        } catch (_: Exception) {}
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            Icons.Default.Language,
                                            contentDescription = null,
                                            modifier = Modifier.size(12.dp),
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        val displayLabel = if (source.title.isNotBlank()) {
                                            source.title.take(30)
                                        } else {
                                            source.domain.ifBlank { "Lien web" }
                                        }
                                        Text(
                                            text = displayLabel,
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                    }

                    Text(
                        text = timeStr,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = if (isUser) {
                            MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.7f)
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                        },
                        textAlign = if (isUser) TextAlign.End else TextAlign.Start,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // Boutons d'action sous les réponses de SAM AI (Audio & Copie)
            if (!isUser && !message.isError) {
                Row(
                    modifier = Modifier.padding(top = 4.dp, start = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val isMooreMsg = message.language == "mooré" || message.text.contains("mooré", ignoreCase = true)
                    Surface(
                        onClick = {
                            val targetLang = if (isMooreMsg) "mooré" else "Français"
                            ttsManager.speak(message.text, targetLang)
                        },
                        shape = RoundedCornerShape(8.dp),
                        color = if (isMooreMsg) Color(0xFF009639).copy(alpha = 0.15f) else MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.height(28.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = "Écouter",
                                tint = if (isMooreMsg) Color(0xFF009639) else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (isMooreMsg) "Écouter en Mooré 🇧🇫" else "Écouter",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                color = if (isMooreMsg) Color(0xFF009639) else MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    // Bouton Détailler (affiché sous les réponses SAM AI pour approfondir si souhaité)
                    if (onDetailRequest != null && message.id != "welcome_msg") {
                        Surface(
                            onClick = onDetailRequest,
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.height(28.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.ReadMore,
                                    contentDescription = "Détailler",
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "Détailler",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    Surface(
                        onClick = onCopy,
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.height(28.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.ContentCopy,
                                contentDescription = "Copier",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Copier",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Boîte de dialogue et explorateur de l'historique des discussions de SAM AI.
 * - Stocké dans Firebase Firestore par utilisateur
 * - Purge et réinitialisation automatique chaque semaine (7 jours)
 */
@Composable
fun SamAiWeeklyHistoryDialog(
    viewModel: SamAiViewModel,
    chatMessages: List<SamAiChatMessage>,
    isLoading: Boolean,
    onDismiss: () -> Unit,
    onSelectQuestion: (String) -> Unit
) {
    val context = LocalContext.current
    var searchQuery by remember { mutableStateOf("") }
    var showClearConfirmation by remember { mutableStateOf(false) }

    // On extrait les paires (Question Utilisateur -> Réponse SAM AI)
    val userQuestions = remember(chatMessages) {
        val pairs = mutableListOf<Pair<SamAiChatMessage, SamAiChatMessage?>>()
        for (i in chatMessages.indices) {
            val msg = chatMessages[i]
            if (msg.sender == "user") {
                val nextMsg = chatMessages.getOrNull(i + 1)
                val reply = if (nextMsg?.sender == "sam_ai") nextMsg else null
                pairs.add(Pair(msg, reply))
            }
        }
        pairs.reversed() // Les plus récentes en premier
    }

    val filteredQuestions = remember(userQuestions, searchQuery) {
        if (searchQuery.isBlank()) {
            userQuestions
        } else {
            val q = searchQuery.trim().lowercase()
            userQuestions.filter { (question, answer) ->
                question.text.lowercase().contains(q) || (answer?.text?.lowercase()?.contains(q) == true)
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(16.dp),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 8.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(20.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF1E88E5).copy(alpha = 0.15f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.History,
                                contentDescription = null,
                                tint = Color(0xFF1E88E5),
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "Historique SAM AI",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Discussions des 7 derniers jours",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Fermer")
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Bannière explicative persistance & réinitialisation hebdomadaire
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFF1565C0).copy(alpha = 0.10f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF1E88E5).copy(alpha = 0.3f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.CloudDone,
                            contentDescription = null,
                            tint = Color(0xFF1E88E5),
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "Sauvegardé dans votre espace sécurisé. Vos discussions sont conservées pendant 1 semaine et se réinitialisent automatiquement chaque semaine.",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Champ de recherche
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Rechercher dans vos questions...", fontSize = 13.sp) },
                    leadingIcon = {
                        Icon(
                            Icons.Default.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    trailingIcon = {
                        if (searchQuery.isNotBlank()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Default.Clear, contentDescription = "Effacer", modifier = Modifier.size(16.dp))
                            }
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
                    )
                )

                Spacer(modifier = Modifier.height(12.dp))

                // Contenu de l'historique
                if (isLoading) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(modifier = Modifier.size(32.dp))
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Chargement de l'historique...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else if (filteredQuestions.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(24.dp)
                        ) {
                            Icon(
                                Icons.Default.QuestionAnswer,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                modifier = Modifier.size(48.dp)
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = if (searchQuery.isNotBlank()) "Aucun résultat trouvé pour « $searchQuery »" else "Aucune discussion enregistrée cette semaine",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = if (searchQuery.isNotBlank()) "Essayez un autre mot-clé." else "Posez vos questions à SAM AI. Vos discussions seront automatiquement sauvegardées ici pendant 7 jours !",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(filteredQuestions, key = { it.first.id }) { (question, answer) ->
                            val dateStr = remember(question.timestamp) {
                                val cal = Calendar.getInstance().apply { timeInMillis = question.timestamp }
                                val now = Calendar.getInstance()
                                val isToday = cal.get(Calendar.YEAR) == now.get(Calendar.YEAR) &&
                                        cal.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR)
                                val isYesterday = cal.get(Calendar.YEAR) == now.get(Calendar.YEAR) &&
                                        cal.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR) - 1

                                val timeFormatter = SimpleDateFormat("HH:mm", Locale.getDefault())
                                when {
                                    isToday -> "Aujourd'hui à ${timeFormatter.format(Date(question.timestamp))}"
                                    isYesterday -> "Hier à ${timeFormatter.format(Date(question.timestamp))}"
                                    else -> SimpleDateFormat("dd/MM/yyyy 'à' HH:mm", Locale.FRENCH).format(Date(question.timestamp))
                                }
                            }

                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                                ),
                                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp)
                                ) {
                                    // Question Header & Date
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Surface(
                                                shape = CircleShape,
                                                color = Color(0xFF1E88E5).copy(alpha = 0.15f),
                                                modifier = Modifier.size(24.dp)
                                            ) {
                                                Box(contentAlignment = Alignment.Center) {
                                                    Text(
                                                        text = "Q",
                                                        fontWeight = FontWeight.Bold,
                                                        color = Color(0xFF1E88E5),
                                                        fontSize = 12.sp
                                                    )
                                                }
                                            }
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = dateStr,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(6.dp))

                                    // Question Text
                                    Text(
                                        text = question.text,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )

                                    if (answer != null) {
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.6f)
                                        ) {
                                            Text(
                                                text = answer.text.take(200) + if (answer.text.length > 200) "..." else "",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(10.dp)
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(10.dp))

                                    // Action Buttons
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        // Bouton Copier
                                        IconButton(
                                            onClick = {
                                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                val textToCopy = "Question: ${question.text}\n\nRéponse SAM AI: ${answer?.text ?: ""}"
                                                clipboard.setPrimaryClip(ClipData.newPlainText("Discussion SAM AI", textToCopy))
                                                Toast.makeText(context, "Discussion copiée !", Toast.LENGTH_SHORT).show()
                                            },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.ContentCopy,
                                                contentDescription = "Copier",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }

                                        Spacer(modifier = Modifier.width(6.dp))

                                        // Bouton Reprendre / Poser à nouveau
                                        FilledTonalButton(
                                            onClick = {
                                                onSelectQuestion(question.text)
                                            },
                                            shape = RoundedCornerShape(8.dp),
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                            modifier = Modifier.height(32.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.AutoAwesome,
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Reposer", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Actions inférieures : Effacer tout & Fermer
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = { showClearConfirmation = true },
                        enabled = userQuestions.isNotEmpty()
                    ) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = null,
                            tint = if (userQuestions.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Effacer l'historique",
                            color = if (userQuestions.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f),
                            fontSize = 13.sp
                        )
                    }

                    Button(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Fermer")
                    }
                }
            }
        }
    }

    if (showClearConfirmation) {
        AlertDialog(
            onDismissRequest = { showClearConfirmation = false },
            icon = {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(32.dp)
                )
            },
            title = {
                Text(
                    text = "Effacer tout l'historique ?",
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleMedium
                )
            },
            text = {
                Text(
                    text = "Toutes les discussions et questions enregistrées pour cette semaine seront définitivement supprimées.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.clearSamAiChat(deleteFromFirebase = true)
                        showClearConfirmation = false
                        Toast.makeText(context, "Historique supprimé", Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Supprimer", color = MaterialTheme.colorScheme.onError)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirmation = false }) {
                    Text("Annuler")
                }
            }
        )
    }
}

/**
 * Indicateur visuel pendant que Gemini génère la réponse
 */
@Composable
fun ThinkingGeminiIndicator() {
    val infiniteTransition = rememberInfiniteTransition(label = "thinking_anim")
    val alphaAnim by infiniteTransition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(700, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "alpha"
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(Color(0xFF1E88E5).copy(alpha = alphaAnim)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Default.AutoAwesome,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(18.dp)
            )
        }

        Spacer(modifier = Modifier.width(8.dp))

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            tonalElevation = 2.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "SAM AI réfléchit à votre question...",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

/**
 * Dialogue interactif dédié pour parler vocalement en Mooré avec SAM AI
 * et écouter la réponse audio immédiate de l'IA en Mooré authentique.
 */
@Composable
fun MooreVoiceDialog(
    onDismiss: () -> Unit,
    speechManager: SpeechRecognitionManager,
    ttsManager: TtsManager,
    onSendQuery: (String) -> Unit
) {
    val context = LocalContext.current
    val speechState by speechManager.state.collectAsState()
    val partialTranscript by speechManager.partialText.collectAsState()
    val soundLevel by speechManager.soundLevel.collectAsState()

    var isRecording by remember { mutableStateOf(false) }
    var spokenText by remember { mutableStateOf("") }

    val startRecording = {
        spokenText = ""
        isRecording = true
        speechManager.startListening(
            language = "Mooré",
            onResult = { result ->
                val clean = result.trim()
                isRecording = false
                if (clean.isNotBlank()) {
                    spokenText = clean
                    onSendQuery(clean)
                }
            },
            onError = { err ->
                isRecording = false
                val safeMsg = com.example.util.UserErrorSanitizer.sanitizeAndRecord(
                    source = "Dictée Mooré Assistant",
                    rawMessage = err,
                    fallback = "Microphone momentanément indisponible."
                )
                Toast.makeText(context, safeMsg, Toast.LENGTH_SHORT).show()
            }
        )
    }

    val stopRecording = {
        isRecording = false
        speechManager.stopListening { finalResult ->
            val clean = finalResult.trim()
            if (clean.isNotBlank()) {
                spokenText = clean
                onSendQuery(clean)
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            startRecording()
        } else {
            Toast.makeText(context, "Permission micro requise pour parler en Mooré", Toast.LENGTH_SHORT).show()
        }
    }

    // Démarrage automatique de l'écoute à l'ouverture du dialogue
    LaunchedEffect(Unit) {
        val hasPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (hasPermission) {
            startRecording()
        } else {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    // Mise à jour continue du texte détecté en temps réel
    LaunchedEffect(partialTranscript) {
        if (partialTranscript.isNotBlank() && isRecording) {
            spokenText = partialTranscript
        }
    }

    // Animation du halo sonore
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "scale"
    )

    Dialog(
        onDismissRequest = {
            speechManager.reset()
            onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .wrapContentHeight()
                .padding(vertical = 24.dp),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            border = BorderStroke(1.5.dp, Color(0xFF009639).copy(alpha = 0.5f))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Barre de titre
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("🇧🇫", fontSize = 22.sp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                text = "SAM AI en Mooré",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Gom-biiga la leokre ne SAM AI",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF009639)
                            )
                        }
                    }
                    IconButton(
                        onClick = {
                            speechManager.reset()
                            onDismiss()
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Fermer",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                // Zone centrale : Halo & Visualiseur sonore du micro
                Box(
                    modifier = Modifier
                        .size(130.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (isRecording) {
                        val dynamicHalo = (1f + (soundLevel * 0.8f)).coerceAtLeast(pulseScale)
                        Box(
                            modifier = Modifier
                                .size((96 * dynamicHalo).dp)
                                .clip(CircleShape)
                                .background(Color(0xFF009639).copy(alpha = 0.2f))
                        )
                        Box(
                            modifier = Modifier
                                .size((80 * dynamicHalo * 0.9f).dp)
                                .clip(CircleShape)
                                .background(Color(0xFF009639).copy(alpha = 0.35f))
                        )
                    }

                    Surface(
                        onClick = {
                            if (isRecording) {
                                stopRecording()
                            } else {
                                val hasPermission = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.RECORD_AUDIO
                                ) == PackageManager.PERMISSION_GRANTED
                                if (hasPermission) {
                                    startRecording()
                                } else {
                                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            }
                        },
                        shape = CircleShape,
                        color = if (isRecording) Color(0xFFD32F2F) else Color(0xFF009639),
                        modifier = Modifier
                            .size(72.dp)
                            .testTag("btn_moore_mic_toggle"),
                        shadowElevation = 4.dp
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                if (isRecording) Icons.Default.Stop else Icons.Default.Mic,
                                contentDescription = if (isRecording) "Arrêter" else "Parler",
                                tint = Color.White,
                                modifier = Modifier.size(36.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Statut de l'écoute
                Text(
                    text = when {
                        isRecording -> "Écoute active... Gom-y, SAM AI wumdame !"
                        speechState is SpeechRecognitionManager.State.Processing -> "Transcription de votre voix..."
                        spokenText.isNotBlank() -> "Parole capturée ! Prêt à envoyer."
                        else -> "Appuyez sur le micro pour parler en Mooré"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isRecording) Color(0xFF009639) else MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(14.dp))

                // Zone de transcription affichant ce que l'utilisateur a dit
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 72.dp, max = 130.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(12.dp)
                            .verticalScroll(rememberScrollState()),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Text(
                            text = if (spokenText.isNotBlank()) spokenText else "« Dites par exemple : Nii yi beogo (Bonjour) → Réponse : Yibeo kibare »",
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                            color = if (spokenText.isNotBlank()) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Suggestions rapides de questions en Mooré
                Text(
                    text = "Phrases usuelles en Mooré :",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(6.dp))

                val suggestions = listOf(
                    "Nii yi beogo" to "Bonjour (Salutation)",
                    "Yibeo kibare" to "Bonjour, quelles nouvelles ?",
                    "Bôe la SAM AI tõe n maane ?" to "Que peux-tu faire ?",
                    "Kibare bôe n be rũndã ?" to "Quelles sont les nouvelles ?",
                    "Yel-mam kibare ne Burkina Faso" to "Parle-moi du Burkina Faso"
                )

                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(suggestions) { (moorePhrase, frenchLabel) ->
                        Surface(
                            onClick = {
                                spokenText = moorePhrase
                                speechManager.reset()
                                isRecording = false
                                onSendQuery(moorePhrase)
                            },
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                                Text(
                                    text = moorePhrase,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF009639)
                                )
                                Text(
                                    text = frenchLabel,
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                // Boutons d'action
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            speechManager.reset()
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("Annuler")
                    }

                    Button(
                        onClick = {
                            if (isRecording) {
                                stopRecording()
                            } else {
                                val textToSend = spokenText.trim()
                                if (textToSend.isNotBlank()) {
                                    onSendQuery(textToSend)
                                } else {
                                    Toast.makeText(context, "Veuillez parler ou choisir une phrase", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        modifier = Modifier
                            .weight(1.5f)
                            .testTag("btn_moore_send_audio"),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF009639)),
                        enabled = spokenText.isNotBlank() || isRecording
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = Color.White
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Envoyer & Écouter 🔊",
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * État de l'appel vocal direct en temps réel
 */
enum class VoiceCallState {
    CONNECTING,
    SAM_SPEAKING,
    USER_SPEAKING,
    THINKING
}

/**
 * Écran d'appel vocal plein écran avec la planète Saturne parfaitement centrée au milieu.
 * L'utilisateur peut toucher la planète et la faire glisser vers le bas pour l'intégrer dans le chat
 * tout en gardant l'appel vocal actif en direct.
 */
@Composable
fun SamAiVoiceCallFullScreenOverlay(
    callState: VoiceCallState,
    isMicMuted: Boolean,
    activeSoundLevel: Float,
    userTranscript: String = "",
    aiTranscript: String = "",
    statusNotice: String? = null,
    isNoticeError: Boolean = true,
    onOrbTap: () -> Unit,
    onToggleMute: () -> Unit,
    onInterruptOrSpeak: () -> Unit,
    onSwitchToVideoCall: () -> Unit = {},
    onMinimizeToChat: () -> Unit,
    onHangUp: () -> Unit,
    playbackProgressProvider: () -> Float = { -1f }
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val dragOffsetY = remember { Animatable(0f) }
    val dragThresholdPx = remember(density) { with(density) { 88.dp.toPx() } }
    val maxVisualDragPx = remember(density) { with(density) { 260.dp.toPx() } }

    val dragProgress = (dragOffsetY.value / dragThresholdPx).coerceIn(0f, 1.5f)
    val backdropAlpha = (1f - (dragProgress * 0.28f)).coerceIn(0.60f, 1f)
    val orbDragScale = (1f - (dragProgress * 0.18f)).coerceIn(0.72f, 1f)

    val statusLabel = when {
        isMicMuted -> "Micro coupé"
        callState == VoiceCallState.CONNECTING -> "Connexion vocale en direct..."
        callState == VoiceCallState.SAM_SPEAKING -> "Sam AI vous répond..."
        callState == VoiceCallState.THINKING -> "Sam AI réfléchit..."
        else -> "À l'écoute • Parlez maintenant"
    }
    val statusPillColor = when {
        isMicMuted -> Color(0xFFD32F2F).copy(alpha = 0.25f)
        callState == VoiceCallState.SAM_SPEAKING -> Color(0xFFFFB300).copy(alpha = 0.22f)
        callState == VoiceCallState.THINKING -> Color(0xFF1E88E5).copy(alpha = 0.25f)
        callState == VoiceCallState.USER_SPEAKING -> Color(0xFF009639).copy(alpha = 0.24f)
        else -> Color.White.copy(alpha = 0.12f)
    }

    Dialog(
        onDismissRequest = { onMinimizeToChat() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        KeepScreenOnEffect(disableDim = false)
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color(0xFF101216).copy(alpha = backdropAlpha)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = statusPillColor,
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        Text(
                            text = statusLabel,
                            color = Color.White,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Surface(
                        onClick = onSwitchToVideoCall,
                        shape = RoundedCornerShape(50),
                        color = Color(0xFF1565C0),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.20f)),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("btn_switch_to_video_call")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Videocam,
                                contentDescription = androidx.compose.ui.res.stringResource(R.string.video_call_switch_to_video),
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = androidx.compose.ui.res.stringResource(R.string.video_call_video_label),
                                color = Color.White,
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                            )
                        }
                    }
                }

                if (!statusNotice.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (isNoticeError) Color(0xFFD32F2F).copy(alpha = 0.22f) else Color.White.copy(alpha = 0.10f),
                        border = BorderStroke(
                            1.dp,
                            if (isNoticeError) Color(0xFFEF5350).copy(alpha = 0.45f) else Color.White.copy(alpha = 0.16f)
                        )
                    ) {
                        Text(
                            text = statusNotice,
                            color = if (isNoticeError) Color(0xFFFFCDD2) else Color.White.copy(alpha = 0.88f),
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                        )
                    }
                }

                // ==========================================
                // ZONE CENTRALE : PLANÈTE SATURNE AU MILIEU DE L'ÉCRAN
                // (glissement vers le bas pour descendre dans le chat)
                // ==========================================
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .graphicsLayer {
                                translationY = dragOffsetY.value
                                scaleX = orbDragScale
                                scaleY = orbDragScale
                            }
                            .pointerInput(dragThresholdPx) {
                                detectVerticalDragGestures(
                                    onDragEnd = {
                                        scope.launch {
                                            if (dragOffsetY.value >= dragThresholdPx) {
                                                dragOffsetY.snapTo(0f)
                                                onMinimizeToChat()
                                            } else {
                                                dragOffsetY.animateTo(
                                                    targetValue = 0f,
                                                    animationSpec = spring(
                                                        dampingRatio = 0.72f,
                                                        stiffness = 460f
                                                    )
                                                )
                                            }
                                        }
                                    },
                                    onDragCancel = {
                                        scope.launch {
                                            dragOffsetY.animateTo(
                                                targetValue = 0f,
                                                animationSpec = spring(
                                                    dampingRatio = 0.72f,
                                                    stiffness = 460f
                                                )
                                            )
                                        }
                                    },
                                    onVerticalDrag = { _, dragAmount ->
                                        scope.launch {
                                            val next = (dragOffsetY.value + dragAmount).coerceIn(0f, maxVisualDragPx)
                                            dragOffsetY.snapTo(next)
                                        }
                                    }
                                )
                            }
                            .testTag("saturn_draggable_container"),
                        contentAlignment = Alignment.Center
                    ) {
                        AudioReactiveSaturnOrb(
                            rawSoundLevel = activeSoundLevel,
                            callState = callState,
                            orbSize = 186.dp,
                            imageSize = 156.dp,
                            onClick = onOrbTap
                        )
                    }
                }

                var latchedAiSubtitle by remember { mutableStateOf("") }
                val isSamSpeaking = callState == VoiceCallState.SAM_SPEAKING
                LaunchedEffect(isSamSpeaking, aiTranscript) {
                    val cleaned = com.example.util.FrenchSpeechAndSubtitleHelper.cleanSubtitleText(aiTranscript)
                    if (isSamSpeaking) {
                        if (cleaned.isNotBlank()) {
                            latchedAiSubtitle = cleaned
                        }
                    } else {
                        latchedAiSubtitle = ""
                    }
                }
                val effectiveAiSubtitle = if (isSamSpeaking) {
                    com.example.util.FrenchSpeechAndSubtitleHelper.cleanSubtitleText(aiTranscript)
                        .ifBlank { latchedAiSubtitle }
                } else {
                    com.example.util.FrenchSpeechAndSubtitleHelper.cleanSubtitleText(aiTranscript)
                }

                var subtitleElapsedMs by remember { mutableStateOf(0L) }
                var sampledPlaybackProgress by remember { mutableStateOf(-1f) }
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
                        kotlinx.coroutines.delay(160L)
                    }
                }

                val activeCaption = when {
                    effectiveAiSubtitle.isNotBlank() ->
                        com.example.util.FrenchSpeechAndSubtitleHelper.formatLiveSubtitleWindow(
                            fullText = effectiveAiSubtitle,
                            playbackProgress = sampledPlaybackProgress,
                            elapsedSpeakingMs = subtitleElapsedMs,
                            isSpeaking = isSamSpeaking,
                            maxChars = 112
                        )
                    else -> {
                        val cleanUser = com.example.util.FrenchSpeechAndSubtitleHelper.sanitizeFrenchOnlyTranscript(userTranscript)
                        if (cleanUser.isNotBlank()) "« $cleanUser »" else ""
                    }
                }
                if (activeCaption.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = Color(0xFF171C27).copy(alpha = 0.88f),
                        border = BorderStroke(
                            1.dp,
                            if (effectiveAiSubtitle.isNotBlank()) {
                                Color(0xFFFFCA28).copy(alpha = 0.28f)
                            } else {
                                Color.White.copy(alpha = 0.14f)
                            }
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 10.dp)
                            .testTag("voice_call_subtitle_card")
                    ) {
                        Text(
                            text = activeCaption,
                            color = Color.White.copy(alpha = 0.96f),
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontSize = 14.sp,
                                lineHeight = 20.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            textAlign = TextAlign.Center,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        )
                    }
                }

                // ==========================================
                // COMMANDES DE L'APPEL (En bas)
                // ==========================================
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 24.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Bouton Couper/Activer le micro (Mute)
                    Surface(
                        onClick = onToggleMute,
                        shape = CircleShape,
                        color = if (isMicMuted) Color(0xFFD32F2F) else Color(0xFF262C38),
                        modifier = Modifier
                            .size(56.dp)
                            .testTag("btn_call_mute")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                if (isMicMuted) Icons.Default.MicOff else Icons.Default.Mic,
                                contentDescription = "Micro",
                                tint = Color.White,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }

                    // Grand Bouton Rouge de Fin d'appel avec une Croix (X)
                    Surface(
                        onClick = onHangUp,
                        shape = CircleShape,
                        color = Color(0xFFE53935),
                        modifier = Modifier
                            .size(72.dp)
                            .testTag("btn_hang_up_call"),
                        shadowElevation = 8.dp
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Fermer l'appel",
                                tint = Color.White,
                                modifier = Modifier.size(36.dp)
                            )
                        }
                    }

                    // Bouton Interrompre / Reprendre la parole
                    Surface(
                        onClick = onInterruptOrSpeak,
                        shape = CircleShape,
                        color = Color(0xFF262C38),
                        modifier = Modifier
                            .size(56.dp)
                            .testTag("btn_call_interrupt")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.RecordVoiceOver,
                                contentDescription = "Parler",
                                tint = Color(0xFF009639),
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Barre compacte intégrant la planète Saturne audio-réactive directement dans le chat
 * lorsque l'utilisateur fait descendre la planète. L'appel reste actif en direct.
 */
@Composable
fun SamAiMinimizedSaturnBar(
    soundLevel: Float,
    callState: VoiceCallState,
    isMicMuted: Boolean,
    onExpandToFullScreen: () -> Unit,
    onSwitchToVideo: () -> Unit = {},
    onToggleMute: () -> Unit,
    onHangUp: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val expandSwipeThresholdPx = remember(density) { with(density) { 42.dp.toPx() } }
    var cumulativeUpDrag by remember { mutableFloatStateOf(0f) }

    val statusText = when {
        isMicMuted -> "Micro coupé • Touchez Saturne pour agrandir"
        callState == VoiceCallState.SAM_SPEAKING -> "SAM AI vous répond en direct..."
        callState == VoiceCallState.THINKING -> "SAM AI réfléchit..."
        callState == VoiceCallState.CONNECTING -> "Connexion vocale..."
        else -> "Parlez librement • SAM AI vous écoute"
    }

    val borderColor = when {
        isMicMuted -> Color(0xFFD32F2F).copy(alpha = 0.55f)
        callState == VoiceCallState.SAM_SPEAKING -> Color(0xFFFFB300).copy(alpha = 0.65f)
        callState == VoiceCallState.USER_SPEAKING -> Color(0xFF009639).copy(alpha = 0.65f)
        else -> Color.White.copy(alpha = 0.16f)
    }

    Surface(
        onClick = onExpandToFullScreen,
        shape = RoundedCornerShape(24.dp),
        color = Color(0xFF101216),
        border = BorderStroke(1.dp, borderColor),
        shadowElevation = 4.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .pointerInput(expandSwipeThresholdPx) {
                detectVerticalDragGestures(
                    onDragStart = { cumulativeUpDrag = 0f },
                    onDragEnd = {
                        if (cumulativeUpDrag <= -expandSwipeThresholdPx) {
                            scope.launch { onExpandToFullScreen() }
                        }
                        cumulativeUpDrag = 0f
                    },
                    onDragCancel = { cumulativeUpDrag = 0f },
                    onVerticalDrag = { _, dragAmount ->
                        cumulativeUpDrag += dragAmount
                    }
                )
            }
            .testTag("saturn_minimized_in_chat_bar")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Planète Saturne compacte et audio-réactive dans le chat
            AudioReactiveSaturnOrb(
                rawSoundLevel = soundLevel,
                callState = callState,
                orbSize = 48.dp,
                imageSize = 42.dp,
                onClick = onExpandToFullScreen
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                Text(
                    text = "SAM AI • En direct",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = Color.White.copy(alpha = 0.74f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Bouton Appel Vidéo rapide (cible tactile >= 48dp)
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clickable(onClick = onSwitchToVideo)
                    .testTag("btn_mini_toggle_video"),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xFF1565C0),
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Default.Videocam,
                            contentDescription = androidx.compose.ui.res.stringResource(R.string.video_call_switch_to_video),
                            tint = Color.White,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }

            // Bouton Micro Mute/Unmute (cible tactile >= 48dp)
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clickable(onClick = onToggleMute)
                    .testTag("btn_mini_call_mute"),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = CircleShape,
                    color = if (isMicMuted) Color(0xFFD32F2F) else Color(0xFF262C38),
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            if (isMicMuted) Icons.Default.MicOff else Icons.Default.Mic,
                            contentDescription = "Micro",
                            tint = Color.White,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }

            // Bouton Rouge X pour raccrocher l'appel depuis le chat (cible tactile >= 48dp)
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clickable(onClick = onHangUp)
                    .testTag("btn_mini_call_hang_up"),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xFFE53935),
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Raccrocher l'appel",
                            tint = Color.White,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Bulle de transcription vocale en temps réel dans le chat (utilisateur ou réponse SAM AI en direct)
 */
@Composable
fun LiveVoiceTranscriptBubble(
    text: String,
    isUser: Boolean
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Top
    ) {
        if (!isUser) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF1E88E5))
                    .padding(2.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
        }

        Column(
            modifier = Modifier.widthIn(max = 310.dp),
            horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
        ) {
            Surface(
                shape = RoundedCornerShape(
                    topStart = 18.dp,
                    topEnd = 18.dp,
                    bottomStart = if (isUser) 18.dp else 4.dp,
                    bottomEnd = if (isUser) 4.dp else 18.dp
                ),
                color = if (isUser) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.90f)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                border = BorderStroke(
                    1.dp,
                    if (isUser) MaterialTheme.colorScheme.primary else Color(0xFF1E88E5).copy(alpha = 0.45f)
                ),
                shadowElevation = 2.dp
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (isUser) Color(0xFFA5D6A7) else Color(0xFF4CAF50))
                        )
                        Text(
                            text = if (isUser) "Vous parlez en direct..." else "SAM AI répond en direct...",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            fontWeight = FontWeight.Bold,
                            color = if (isUser) {
                                MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.88f)
                            } else {
                                Color(0xFF1E88E5)
                            }
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            lineHeight = 20.sp,
                            fontSize = 14.sp
                        ),
                        color = if (isUser) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                    )
                }
            }
        }
    }
}

/**
 * Planète Saturne 100 % audio-réactive connectée au véritable flux audio (voix utilisateur & voix SAM AI).
 * - Aucune animation aléatoire : la rotation rythmique, les mouvements fluides, la vibration des anneaux
 *   et la luminosité dépendent exclusivement de l'analyse RMS du volume audio réel (`rawSoundLevel`).
 * - Retour progressif et fluide au repos complet lorsqu'il n'y a aucun son.
 */
@Composable
fun AudioReactiveSaturnOrb(
    rawSoundLevel: Float,
    callState: VoiceCallState,
    orbSize: Dp = 186.dp,
    imageSize: Dp = 156.dp,
    onClick: () -> Unit
) {
    val sizeRatio = (orbSize / 186.dp).coerceIn(0.2f, 1.5f)
    val isVoiceActiveState = callState == VoiceCallState.USER_SPEAKING || callState == VoiceCallState.SAM_SPEAKING
    val targetAudioLevel = if (isVoiceActiveState) rawSoundLevel.coerceIn(0f, 1f) else 0f

    // Attaque réactive douce dès que la voix retentit, et retour progressif au repos dans le silence
    val smoothedVolume by animateFloatAsState(
        targetValue = targetAudioLevel,
        animationSpec = if (targetAudioLevel > 0.015f) {
            spring(
                dampingRatio = 0.72f,
                stiffness = 620f
            )
        } else {
            spring(
                dampingRatio = 0.90f,
                stiffness = 110f
            )
        },
        label = "saturnSmoothedAudioVolume"
    )

    // États dynamiques pilotés uniquement par l'énergie vocale réelle et le rythme des syllabes
    var audioDrivenPhase by remember { mutableFloatStateOf(0f) }
    var axialRockDeg by remember { mutableFloatStateOf(0f) }
    var syllableEnvelope by remember { mutableFloatStateOf(0f) }
    val currentSmoothedVolume by rememberUpdatedState(smoothedVolume)
    val currentRawLevel by rememberUpdatedState(targetAudioLevel)

    val isAnimatingOrReturningToRest = smoothedVolume > 0.002f ||
        syllableEnvelope > 0.002f ||
        abs(axialRockDeg) > 0.08f

    LaunchedEffect(isAnimatingOrReturningToRest) {
        if (isAnimatingOrReturningToRest) {
            var lastFrameNanos = 0L
            var previousRawLevel = currentRawLevel
            while (
                currentSmoothedVolume > 0.002f ||
                syllableEnvelope > 0.002f ||
                abs(axialRockDeg) > 0.08f
            ) {
                withFrameNanos { frameNanos ->
                    val dtSec = if (lastFrameNanos == 0L) {
                        0.016f
                    } else {
                        ((frameNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                    }
                    lastFrameNanos = frameNanos

                    val vol = currentSmoothedVolume
                    val raw = currentRawLevel

                    // Détection fluide des attaques syllabiques sans saccades
                    val syllableRise = (raw - previousRawLevel).coerceAtLeast(0f)
                    previousRawLevel = raw
                    syllableEnvelope = (syllableEnvelope * (1f - (dtSec * 8.0f).coerceIn(0f, 0.42f)) + syllableRise * 1.15f)
                        .coerceIn(0f, 1f)

                    if (vol > 0.006f) {
                        // La phase harmonique avance selon l'intensité vocale
                        audioDrivenPhase += dtSec * (2.6f + vol * 9.5f + syllableEnvelope * 5.0f)
                        if (audioDrivenPhase > 6283.185f) {
                            audioDrivenPhase -= 6283.185f
                        }

                        // Légère inclinaison naturelle de l'axe (jamais de rotation à 360° irréaliste)
                        val targetRock = sin(audioDrivenPhase * 0.85f) * (vol * 2.8f + syllableEnvelope * 1.4f)
                        axialRockDeg += (targetRock - axialRockDeg) * (dtSec * 7.5f).coerceIn(0.05f, 0.35f)
                    } else {
                        // Retour progressif et naturel à l'équilibre dans le silence
                        syllableEnvelope *= (1f - (dtSec * 9f).coerceIn(0f, 0.45f))
                        if (syllableEnvelope < 0.002f) syllableEnvelope = 0f

                        val returnStep = (dtSec * 4.0f).coerceIn(0.02f, 0.22f)
                        axialRockDeg *= (1f - returnStep)
                        if (abs(axialRockDeg) <= 0.08f) {
                            axialRockDeg = 0f
                        }
                    }
                }
            }
        }
    }

    // Mouvement planétaire 3D réaliste et mesuré (respiration douce, flottement en apesanteur, inclinaison 3D)
    val planetScale = 1f + (smoothedVolume * 0.085f) + (syllableEnvelope * 0.030f)
    val fluidOffsetX = cos(audioDrivenPhase * 0.65f) * smoothedVolume * 3.2f * sizeRatio
    val fluidOffsetY = sin(audioDrivenPhase * 0.82f) * smoothedVolume * 4.5f * sizeRatio
    val gyroTiltX = sin(audioDrivenPhase * 0.95f) * (smoothedVolume * 6.0f + syllableEnvelope * 2.2f)
    val gyroTiltY = cos(audioDrivenPhase * 0.80f) * (smoothedVolume * 8.0f + syllableEnvelope * 3.0f)
    val totalPlanetRotationZ = axialRockDeg

    // Éclairage solaire subtil sur les bandes nuageuses et les anneaux selon l'intensité vocale
    val effectiveLuminosity = (smoothedVolume * 0.75f + syllableEnvelope * 0.25f).coerceIn(0f, 1f)
    val colorMatrix = remember(effectiveLuminosity) {
        val gain = 1f + (effectiveLuminosity * 0.20f)
        val rBoost = effectiveLuminosity * 14f
        val gBoost = effectiveLuminosity * 10f
        val bBoost = effectiveLuminosity * 4f
        ColorMatrix(
            floatArrayOf(
                gain, 0f, 0f, 0f, rBoost,
                0f, gain, 0f, 0f, gBoost,
                0f, 0f, gain, 0f, bBoost,
                0f, 0f, 0f, 1f, 0f
            )
        )
    }

    Box(
        modifier = Modifier
            .size(orbSize)
            .clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .testTag("saturn_voice_call_orb"),
        contentAlignment = Alignment.Center
    ) {
        // Image de Saturne animée par le GPU sans rognage des anneaux ni déformation artificielle
        Image(
            painter = painterResource(id = R.drawable.saturn_voice_planet),
            contentDescription = "Planète Saturne Audio-Réactive",
            contentScale = ContentScale.Fit,
            colorFilter = ColorFilter.colorMatrix(colorMatrix),
            modifier = Modifier
                .size(imageSize)
                .graphicsLayer {
                    cameraDistance = 24f * density
                    scaleX = planetScale
                    scaleY = planetScale
                    rotationZ = totalPlanetRotationZ
                    rotationX = gyroTiltX
                    rotationY = gyroTiltY
                    translationX = fluidOffsetX
                    translationY = fluidOffsetY
                }
        )
    }
}


