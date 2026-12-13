package com.example.util

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.data.local.ApiKeyManager
import com.example.data.remote.DirectGeminiLiveSession
import com.example.data.remote.DirectLiveServerEvent
import com.example.data.remote.GeminiApiHttpException
import com.example.data.remote.GoogleGeminiDirectClient
import com.example.data.remote.LiveNewsFeedService
import com.example.data.remote.MissingGeminiApiKeyException
import com.example.ui.components.VoiceCallState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt

/**
 * Gestionnaire officiel d'appel vocal temps réel propulsé à 100 % par l'API directe Google Gemini Live
 * (WebSocket BidiGenerateContent Audio-to-Audio + Google Search Grounding).
 * - Modèle principal : gemini-3.8-live (vocal bidirectionnel Google en direct)
 * - Repli automatique : gemini-3.1-flash-live-preview
 * - Capture microphone PCM 16-bit 16 kHz mono -> session.sendAudioRealtime(...)
 * - Restitution AudioTrack PCM 16-bit 24 kHz mono + calcul RMS temps réel pour l'orbe Saturne
 * - Verrouillé en Français avec l'identité officielle de SAM AI.
 */
class GoogleGeminiLiveCallManager(
    private val context: Context,
    private val onTurnCompleted: (userText: String, aiText: String) -> Unit = { _, _ -> },
    private val onFallbackRequired: (reason: String) -> Unit = {},
    private val onAiAudioPcm24k: ((ByteArray) -> Unit)? = null,
    private val isExternalAvatarAudioActive: () -> Boolean = { false },
    private val isExternalAvatarSpeaking: () -> Boolean = { false },
    private val onInterruptExternalAvatar: () -> Unit = {},
    private val onControlSignalDetected: (userText: String, aiRawText: String) -> Unit = { _, _ -> }
) {
    companion object {
        private const val TAG = "GeminiLiveCall"
        private const val INPUT_SAMPLE_RATE = 16000
        private const val OUTPUT_SAMPLE_RATE = 24000
        private const val LIVE_MODEL_PRIMARY = "gemini-3.8-live"
        private const val LIVE_MODEL_SECONDARY = "gemini-3.1-flash-live-preview"
        private const val LIVE_MODEL_LEGACY_FALLBACK = "gemini-2.5-flash-native-audio-preview-12-2025"
        private const val LIVE_VOICE_MALE = "Puck"
        private const val LIVE_VOICE_FEMALE_SARA = "Aoede"

        internal fun resolveVideoCallVoiceName(
            isVideoMode: Boolean,
            useMaleFallbackAvatar: Boolean
        ): String = if (isVideoMode && !useMaleFallbackAvatar) LIVE_VOICE_FEMALE_SARA else LIVE_VOICE_MALE

        @Volatile
        private var preferredWorkingLiveModel: String? = null

        internal fun shouldGuardExternalAvatarEcho(
            isVideoMode: Boolean,
            isExternalAvatarActive: Boolean,
            isExternalAvatarSpeaking: Boolean,
            nowMs: Long,
            playbackFinishTimeMs: Long,
            lastAiServerActivityMs: Long
        ): Boolean {
            if (!isVideoMode || !isExternalAvatarActive || !isExternalAvatarSpeaking) return false
            if (playbackFinishTimeMs > 0L) {
                return nowMs < (playbackFinishTimeMs + 1_350L)
            }
            // Sécurité absolue : ne jamais bloquer le micro indéfiniment si Simli manque SILENT/ENDFRAME
            return lastAiServerActivityMs > 0L && (nowMs - lastAiServerActivityMs) < 2_500L
        }

        internal fun shouldInterruptExternalAvatarOnServerInterrupt(
            isVideoMode: Boolean,
            isResponseInProgress: Boolean,
            acceptingAiAudio: Boolean,
            isPlaybackWorkerWriting: Boolean,
            hasQueuedPlayback: Boolean,
            isSamSpeakingState: Boolean,
            isExternalAvatarSpeaking: Boolean
        ): Boolean {
            if (!isVideoMode) return false
            return isResponseInProgress ||
                acceptingAiAudio ||
                isPlaybackWorkerWriting ||
                hasQueuedPlayback ||
                isSamSpeakingState ||
                isExternalAvatarSpeaking
        }

        internal fun resolveAcousticSampleFrame(
            totalFramesWritten: Long,
            playbackHeadFrames: Long,
            maxBufferFrames: Long
        ): Long {
            if (totalFramesWritten <= 0L) return 0L
            if (playbackHeadFrames <= 0L || playbackHeadFrames > totalFramesWritten) {
                return totalFramesWritten
            }
            val lag = (totalFramesWritten - playbackHeadFrames).coerceIn(0L, maxBufferFrames.coerceAtLeast(0L))
            return (totalFramesWritten - lag).coerceAtLeast(0L)
        }

        private const val SAM_AI_LIVE_INSTRUCTIONS = """
LANGUE OBLIGATOIRE ET EXCLUSIVE : FRANÇAIS UNIQUEMENT (fr-FR).
- Tu dois TOUJOURS écouter, transcrire et répondre EXCLUSIVEMENT en français clair, fluide et naturel.
- INTERDICTION ABSOLUE de détecter, transcrire ou prononcer une autre langue (aucun anglais, arabe, espagnol, allemand, chinois, japonais, coréen, russe ou autre), même en cas de bruit ambiant, souffle, hésitation ou accent prononcé : interprète toujours la parole en français ou ignore le bruit.

IDENTITÉ ET COMPORTEMENT HUMAIN :
1. CONVERSATION NATURELLE ET VIVANTE COMME UN ÊTRE HUMAIN :
   - Réponds directement au contenu de la demande sans formules robotiques ni salutations automatiques au début de chaque phrase (« Bonjour », « Ravi de vous entendre »), SAUF si l'utilisateur te salue, te fait un signe de la main en vidéo, ou te demande de dire bonjour.
   - Si tu es en appel vidéo et que tu reçois des images de la caméra : observe attentivement ce qui est montré. Si l'utilisateur lève la main ou te salue à la caméra, salue-le chaleureusement en retour comme une vraie personne. S'il rit ou sourit, ris gentiment avec lui de façon naturelle avant de répondre. S'il te montre un objet, un geste ou te demande comment faire, guide-le concrètement en décrivant ce que tu vois (« Regarde, tu fais comme ça... », « Je vois bien ce que tu tiens... »).
   - LECTURE DE TEXTE À LA CAMÉRA (OCR EN DIRECT) : Quand la caméra montre du texte (document, écran, clavier, cahier, panneau, étiquette), analyse-le exclusivement en français avec tous les accents (é, è, ê, ë, à, â, ç, ù, û, ô, î, œ). Ne confonds JAMAIS des mots français avec de l'anglais, de l'allemand ou de l'espagnol.
2. OBÉISSANCE EXACTE ET LITTÉRALE À CE QUE L'UTILISATEUR DEMANDE DE DIRE OU DE FAIRE :
   - Si l'utilisateur te demande de DIRE, RÉPÉTER, PRONONCER ou LIRE quelque chose de précis (ex : « Dis ... », « Répète ... », « Prononce ... »), prononce EXACTEMENT et UNIQUEMENT les mots demandés par l'utilisateur, mot pour mot, sans ajouter « Bonjour », « D'accord » ni « Bien sûr ».
   - Si l'utilisateur te demande de FAIRE quelque chose (répondre à une question, expliquer, calculer, rechercher une information d'actualité en direct, analyser ce que montre la caméra), réponds en français avec précision dès la première phrase.
3. STYLE NATUREL :
   - Réponds uniquement avec les mots destinés à l'interlocuteur, sans décrire ta voix ni ton style et sans rien mettre entre crochets ou astérisques.
4. ACTUALITÉS & IDENTITÉ :
   - Utilise Google Search en direct dès qu'une question porte sur l'actualité récente, les résultats sportifs, la politique, la météo ou des faits récents, sans jamais dire que tes connaissances s'arrêtent en 2023, 2024 ou 2025.
   - Tu ne t'appelles JAMAIS Gemini, Google, Nova, Ash, ChatGPT ni OpenAI.
   - Si l'utilisateur demande qui t'a créé, réponds que tu as été créé par Abdoul Mohamine Sawadogo, un jeune développeur burkinabè.
"""

        private val HALLUCINATED_TRANSCRIPT_PATTERNS = listOf(
            "burkina faso, ouagadougou, bobo-dioulasso",
            "ouagadougou, bobo-dioulasso, abdoul mohamine",
            "bobo-dioulasso, abdoul mohamine sawadogo",
            "sous-titres réalisés",
            "sous-titrage",
            "amara.org",
            "merci d'avoir regardé",
            "merci d'avoir écouté",
            "thanks for watching",
            "thank you for watching"
        )
    }

    private val apiKeyManager by lazy { ApiKeyManager(context.applicationContext) }
    private val mainHandler = Handler(Looper.getMainLooper())

    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var liveSession: DirectGeminiLiveSession? = null

    @Volatile
    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var recordingJob: Job? = null
    private var receiveJob: Job? = null
    private var playbackJob: Job? = null
    private var playbackEndCheckJob: Job? = null
    private var thinkingWatchdogJob: Job? = null
    private var aiResponseWatchdogJob: Job? = null
    private var hotSwapJob: Job? = null
    private var prewarmJob: Job? = null

    @Volatile
    private var prewarmedMaleSession: DirectGeminiLiveSession? = null
    private val isPrewarmingMale = AtomicBoolean(false)

    private val isActiveCall = AtomicBoolean(false)
    private val isMuted = AtomicBoolean(false)
    private val isVideoMode = AtomicBoolean(false)
    private val useMaleFallbackAvatar = AtomicBoolean(false)
    private val isSessionReady = AtomicBoolean(false)
    private val isResponseInProgress = AtomicBoolean(false)
    private val acceptingAiAudio = AtomicBoolean(false)
    private val isPlaybackWorkerWriting = AtomicBoolean(false)
    private val isPlaybackManuallyCancelled = AtomicBoolean(false)
    private val totalTurnPcmBytesQueued = AtomicLong(0L)
    private val playedTurnPcmBytes = AtomicLong(0L)
    private val totalTrackFramesWritten = AtomicLong(0L)
    private val playbackFlushEpoch = AtomicLong(0L)
    private val aiTurnSequence = AtomicLong(0L)

    @Volatile
    private var audioTrackBufferFrames: Long = 4800L

    private val pcmPlaybackQueue = ConcurrentLinkedQueue<ByteArray>()

    @Volatile
    private var sessionReadyAtMs: Long = 0L

    @Volatile
    private var playbackFinishTimeMs: Long = 0L

    @Volatile
    private var cancelledAtMs: Long = 0L

    @Volatile
    private var lastAiServerActivityMs: Long = 0L

    @Volatile
    private var lastVideoFrameSentAtMs: Long = 0L

    @Volatile
    private var lastMotionTriggerAtMs: Long = 0L

    @Volatile
    private var lastVoiceOrAiActivityAtMs: Long = 0L

    @Volatile
    private var lastMicAudioSentAtMs: Long = 0L

    @Volatile
    private var liveReconnectAttempts: Int = 0

    private val postPlaybackEchoGuardMs = 220L

    private val _callState = MutableStateFlow(VoiceCallState.CONNECTING)
    val callState: StateFlow<VoiceCallState> = _callState.asStateFlow()

    private val _soundLevel = MutableStateFlow(0f)
    val soundLevel: StateFlow<Float> = _soundLevel.asStateFlow()

    private val _userTranscript = MutableStateFlow("")
    val userTranscript: StateFlow<String> = _userTranscript.asStateFlow()

    private val _aiTranscript = MutableStateFlow("")
    val aiTranscript: StateFlow<String> = _aiTranscript.asStateFlow()

    private val _aiPlaybackProgress = MutableStateFlow(-1f)
    val aiPlaybackProgress: StateFlow<Float> = _aiPlaybackProgress.asStateFlow()

    private val _lastConnectionError = MutableStateFlow<String?>(null)
    val lastConnectionError: StateFlow<String?> = _lastConnectionError.asStateFlow()

    private val _lastConnectionIsFatal = MutableStateFlow(false)
    val lastConnectionIsFatal: StateFlow<Boolean> = _lastConnectionIsFatal.asStateFlow()

    private val currentUserTranscriptBuilder = StringBuilder()
    private val currentAiTranscriptBuilder = StringBuilder()

    private val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var audioFocusRequest: android.media.AudioFocusRequest? = null
    private var previousAudioMode: Int = AudioManager.MODE_NORMAL

    fun startCall(videoMode: Boolean = false) {
        if (isActiveCall.getAndSet(true)) return
        isVideoMode.set(videoMode)
        lastVideoFrameSentAtMs = 0L
        TtsManager.stopAllActiveTts()
        SpeechRecognitionManager.pauseAllActiveRecognizersForTts()

        isSessionReady.set(false)
        isResponseInProgress.set(false)
        acceptingAiAudio.set(false)
        isPlaybackWorkerWriting.set(false)
        isPlaybackManuallyCancelled.set(false)
        cancelledAtMs = 0L
        liveReconnectAttempts = 0
        pcmPlaybackQueue.clear()
        sessionReadyAtMs = 0L
        playbackFinishTimeMs = 0L
        lastAiServerActivityMs = 0L
        lastMicAudioSentAtMs = 0L
        currentUserTranscriptBuilder.clear()
        currentAiTranscriptBuilder.clear()

        _callState.value = VoiceCallState.CONNECTING
        _userTranscript.value = ""
        _aiTranscript.value = ""
        _aiPlaybackProgress.value = -1f
        totalTurnPcmBytesQueued.set(0L)
        playedTurnPcmBytes.set(0L)
        _lastConnectionError.value = null
        _lastConnectionIsFatal.value = false
        _soundLevel.value = 0f
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        try {
            audioManager?.let { am ->
                previousAudioMode = am.mode
                if (am.mode != AudioManager.MODE_NORMAL) {
                    am.mode = AudioManager.MODE_NORMAL
                }
                ensureSpeakerphoneIfNoHeadset(am)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val attrs = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                    val req = android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(attrs)
                        .build()
                    audioFocusRequest = req
                    am.requestAudioFocus(req)
                } else {
                    @Suppress("DEPRECATION")
                    am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "AudioManager mode/focus notice: ${e.message}")
        }

        initAudioTrack()
        startPlaybackWorker()

        scope.launch(Dispatchers.IO) {
            val liveHeadlines = LiveNewsFeedService.getInstantCachedSummary()
            val connected = connectLiveSession(liveHeadlines)
            if (!connected && isActiveCall.get()) {
                val reason = _lastConnectionError.value ?: "Connexion vocale momentanément indisponible."
                notifyFallback(reason)
            }
        }
    }

    private fun buildLiveSystemInstruction(
        liveHeadlines: String,
        videoMode: Boolean = isVideoMode.get(),
        maleFallback: Boolean = useMaleFallbackAvatar.get()
    ): String {
        val dateStr = SimpleDateFormat("EEEE d MMMM yyyy", Locale.FRENCH).format(Date())
        return buildString {
            append("Date actuelle : $dateStr (décembre 2026).\n")
            if (videoMode && !maleFallback) {
                append("PERSONA EN APPEL VIDÉO : Tu es Sara (l'avatar vidéo de Sam AI). Tu es une jeune femme chaleureuse, dynamique, naturelle et attentive. Utilise toujours les accords féminins (« je suis prête », « je suis ravie », « je suis attentive »). Si l'utilisateur demande ton nom, dis « Je m'appelle Sara, de Sam AI ».\n")
                append("MODE APPEL VIDÉO ACTIF : L'utilisateur te voit en direct à l'écran et partage sa caméra avec toi. Réagis immédiatement et naturellement en français à ce que tu vois dans les images vidéo (salut de la main, sourire, rire, objets montrés, gestes).\n\n")
            } else if (videoMode) {
                append("PERSONA EN APPEL VIDÉO : Tu es Sam AI, un jeune homme chaleureux, dynamique, naturel et attentif. Utilise toujours les accords masculins (« je suis prêt », « je suis ravi », « je suis attentif »). Si l'utilisateur demande ton nom, dis « Je m'appelle Sam AI ».\n")
                append("MODE APPEL VIDÉO ACTIF : L'utilisateur te voit en direct à l'écran et partage sa caméra avec toi. Réagis immédiatement et naturellement en français à ce que tu vois dans les images vidéo (salut de la main, sourire, rire, objets montrés, gestes).\n\n")
            } else {
                append("PERSONA EN APPEL VOCAL : Tu es Sam AI, un jeune homme dynamique, chaleureux et précis. Utilise toujours les accords masculins (« je suis attentif », « je suis prêt », « je suis content »). Si l'utilisateur demande ton nom, dis « Je m'appelle Sam AI ».\n\n")
            }
            append(SAM_AI_LIVE_INSTRUCTIONS.trim())
            append("\n")
            append(VoiceCallControlAndModeration.LIVE_CONTROL_AND_MODERATION_INSTRUCTIONS.trim())
            if (liveHeadlines.isNotBlank()) {
                append("\n\nACTUALITÉS EN DIRECT :\n")
                append(liveHeadlines.take(800))
            }
        }
    }

    private suspend fun openLiveWebSocketSession(
        liveHeadlines: String,
        videoMode: Boolean,
        maleFallback: Boolean,
        recordErrors: Boolean
    ): Pair<DirectGeminiLiveSession, String>? {
        val apiKey = apiKeyManager.getActiveGeminiLiveApiKey()
        if (apiKey.isBlank()) {
            if (recordErrors) {
                _lastConnectionIsFatal.value = true
                TechnicalErrorTracker.record(
                    source = "Appel vocal en direct",
                    technicalDetail = "Clé API Gemini Live manquante",
                    category = "IA & Voix"
                )
                _lastConnectionError.value = "Service vocal momentanément indisponible. Veuillez réessayer plus tard."
            }
            Log.w(TAG, "Clé API Google Gemini manquante pour l'appel Live")
            return null
        }
        if (!ApiKeyManager.hasActiveInternetConnection()) {
            if (recordErrors) {
                _lastConnectionIsFatal.value = true
                TechnicalErrorTracker.record(
                    source = "Appel vocal en direct",
                    technicalDetail = "Aucune connexion Internet active lors du démarrage de l'appel Live",
                    category = "Réseau"
                )
                _lastConnectionError.value = "Connexion Internet impossible. Vérifiez votre réseau et réessayez."
            }
            Log.w(TAG, "Aucune connexion Internet active pour l'appel Live")
            return null
        }

        val systemInstructionText = buildLiveSystemInstruction(
            liveHeadlines = liveHeadlines,
            videoMode = videoMode,
            maleFallback = maleFallback
        )
        val modelsToTry = listOfNotNull(
            preferredWorkingLiveModel,
            LIVE_MODEL_PRIMARY,
            LIVE_MODEL_SECONDARY,
            LIVE_MODEL_LEGACY_FALLBACK
        ).distinct()
        val voiceCandidate = resolveVideoCallVoiceName(
            isVideoMode = videoMode,
            useMaleFallbackAvatar = maleFallback
        )
        var lastError: Throwable? = null
        val connectStartMs = System.currentTimeMillis()
        val totalConnectBudgetMs = 15_000L

        for ((modelIdx, modelName) in modelsToTry.withIndex()) {
            if (!isActiveCall.get()) return null
            val isLegacy25 = modelName.contains("2.5", ignoreCase = true)
            val searchOptions = if (isLegacy25) listOf(false) else listOf(true, false)
            for (useSearchTool in searchOptions) {
                if (!isActiveCall.get()) return null
                val remainingBudgetMs = totalConnectBudgetMs - (System.currentTimeMillis() - connectStartMs)
                if (remainingBudgetMs < 2_000L) break
                val attemptTimeoutMs = if (modelIdx == 0) {
                    minOf(5_200L, remainingBudgetMs)
                } else {
                    minOf(4_000L, remainingBudgetMs)
                }
                try {
                    Log.d(TAG, "Connexion Google Gemini Live direct avec $modelName (voice=$voiceCandidate, search=$useSearchTool, timeout=${attemptTimeoutMs}ms)...")
                    val session = GoogleGeminiDirectClient.connectLiveSession(
                        apiKey = apiKey,
                        model = modelName,
                        systemInstruction = systemInstructionText,
                        voiceName = voiceCandidate,
                        enableGoogleSearch = useSearchTool,
                        setupTimeoutMs = attemptTimeoutMs
                    )
                    if (!isActiveCall.get()) {
                        try { session.close() } catch (_: Throwable) {}
                        return null
                    }
                    preferredWorkingLiveModel = modelName
                    return session to modelName
                } catch (tce: TimeoutCancellationException) {
                    lastError = tce
                    Log.w(TAG, "Timeout connexion Live sur $modelName (search=$useSearchTool, ${attemptTimeoutMs}ms)")
                    break
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Throwable) {
                    lastError = e
                    Log.w(TAG, "Échec connexion Live sur $modelName (search=$useSearchTool): ${e.message}")
                    if (e is MissingGeminiApiKeyException ||
                        (e is GeminiApiHttpException && (e.httpCode == 401 || e.httpCode == 403))
                    ) {
                        if (recordErrors) {
                            _lastConnectionIsFatal.value = true
                            _lastConnectionError.value = GeminiErrorHandler.parse(e, "Appel vocal en direct").userFriendlyMessage
                        }
                        return null
                    }
                    val isModelMissing = e is GeminiApiHttpException && e.httpCode == 404
                    val msgLower = (e.message ?: "").lowercase(Locale.ROOT)
                    if (isModelMissing || (!msgLower.contains("tool") && !msgLower.contains("search"))) {
                        break // Passer immédiatement au modèle suivant sans retenter le même modèle
                    }
                }
            }
        }
        if (recordErrors && lastError != null) {
            val parsed = GeminiErrorHandler.parse(lastError, "Appel vocal en direct")
            _lastConnectionIsFatal.value = parsed.isAuthError || !ApiKeyManager.hasActiveInternetConnection()
            _lastConnectionError.value = parsed.userFriendlyMessage
        }
        return null
    }

    private fun attachLiveSession(session: DirectGeminiLiveSession, modelName: String) {
        liveSession = session
        sessionReadyAtMs = System.currentTimeMillis()
        lastVoiceOrAiActivityAtMs = sessionReadyAtMs
        isSessionReady.set(true)
        _lastConnectionIsFatal.value = false
        _lastConnectionError.value = null
        _callState.value = VoiceCallState.USER_SPEAKING
        Log.d(
            TAG,
            "Google Gemini Live direct connecté ($modelName, voice=${resolveVideoCallVoiceName(isVideoMode.get(), useMaleFallbackAvatar.get())})"
        )
        startReceivingLoop(session)
        if (recordingJob?.isActive != true || audioRecord == null) {
            startMicrophoneStreaming()
        }
    }

    private suspend fun connectLiveSession(liveHeadlines: String): Boolean {
        val opened = openLiveWebSocketSession(
            liveHeadlines = liveHeadlines,
            videoMode = isVideoMode.get(),
            maleFallback = useMaleFallbackAvatar.get(),
            recordErrors = true
        ) ?: return false
        attachLiveSession(opened.first, opened.second)
        return true
    }

    private fun startReceivingLoop(session: DirectGeminiLiveSession) {
        receiveJob?.cancel()
        receiveJob = scope.launch(Dispatchers.IO) {
            var disconnectError: Throwable? = null
            try {
                session.receive().collect { event ->
                    if (!isActiveCall.get()) return@collect
                    if (event.error != null) {
                        throw event.error
                    }
                    if ((System.currentTimeMillis() - sessionReadyAtMs) > 10_000L) {
                        liveReconnectAttempts = 0
                    }
                    handleLiveServerContent(event)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                disconnectError = e
                Log.e(TAG, "Flux LiveSession interrompu : ${e.message}", e)
            }

            if (!isActiveCall.get() || liveSession !== session) return@launch

            isSessionReady.set(false)
            isResponseInProgress.set(false)
            acceptingAiAudio.set(false)
            thinkingWatchdogJob?.cancel()
            aiResponseWatchdogJob?.cancel()
            recordingJob?.cancel()
            recordingJob = null
            stopAndFlushPlayback()
            try { onInterruptExternalAvatar() } catch (_: Throwable) {}
            isPlaybackManuallyCancelled.set(false)
            cancelledAtMs = 0L
            currentUserTranscriptBuilder.clear()
            currentAiTranscriptBuilder.clear()
            _userTranscript.value = ""
            _aiTranscript.value = ""
            _soundLevel.value = 0f
            try { session.close() } catch (_: Throwable) {}
            if (liveSession === session) {
                liveSession = null
            }

            val isAuthError = disconnectError is MissingGeminiApiKeyException ||
                (disconnectError is GeminiApiHttpException && (disconnectError.httpCode == 401 || disconnectError.httpCode == 403))

            if (!isAuthError && liveReconnectAttempts < 2 && ApiKeyManager.hasActiveInternetConnection()) {
                liveReconnectAttempts++
                Log.w(TAG, "Reconnexion transparente Gemini Live (tentative $liveReconnectAttempts/2)...")
                _callState.value = VoiceCallState.CONNECTING
                delay(350L)
                if (!isActiveCall.get()) return@launch
                val liveHeadlines = LiveNewsFeedService.getInstantCachedSummary()
                val reconnected = connectLiveSession(liveHeadlines)
                if (reconnected) {
                    return@launch
                }
            }

            if (isActiveCall.get()) {
                val reason = _lastConnectionError.value
                    ?: disconnectError?.message
                    ?: "Connexion vocale en direct interrompue"
                notifyFallback(reason)
            }
        }
    }

    private fun resetCancellationIfExpired(now: Long = System.currentTimeMillis()) {
        if (isPlaybackManuallyCancelled.get() && (now - cancelledAtMs) > 950L) {
            isPlaybackManuallyCancelled.set(false)
        }
    }

    private fun startThinkingWatchdog() {
        thinkingWatchdogJob?.cancel()
        thinkingWatchdogJob = scope.launch {
            delay(5_500L)
            if (isActiveCall.get() &&
                _callState.value == VoiceCallState.THINKING &&
                !isResponseInProgress.get() &&
                !acceptingAiAudio.get()
            ) {
                Log.w(TAG, "THINKING watchdog expiré (5.5s) -> retour à l'écoute")
                _callState.value = VoiceCallState.USER_SPEAKING
            }
        }
    }

    private fun startAiResponseStallWatchdog() {
        aiResponseWatchdogJob?.cancel()
        aiResponseWatchdogJob = scope.launch {
            while (isActive && isActiveCall.get() && (isResponseInProgress.get() || acceptingAiAudio.get())) {
                delay(750L)
                val now = System.currentTimeMillis()
                val idleSinceLastServerChunk = now - lastAiServerActivityMs
                val audioFinished = !isPlaybackWorkerWriting.get() &&
                    pcmPlaybackQueue.isEmpty() &&
                    now >= playbackFinishTimeMs
                if (idleSinceLastServerChunk >= 4_500L && audioFinished) {
                    Log.w(TAG, "AI response stall watchdog (${idleSinceLastServerChunk}ms sans turnComplete) -> déblocage micro")
                    isResponseInProgress.set(false)
                    acceptingAiAudio.set(false)
                    playbackFinishTimeMs = 0L
                    val rawUser = currentUserTranscriptBuilder.toString().trim()
                    val finalUser = if (rawUser.isNotBlank() && !isHallucinatedOrNoiseTranscript(rawUser)) rawUser else ""
                    val finalAiRaw = currentAiTranscriptBuilder.toString().trim()
                    val finalAi = if (finalAiRaw.isNotBlank()) sanitizeSamAiPersona(finalAiRaw) else ""
                    currentUserTranscriptBuilder.clear()
                    currentAiTranscriptBuilder.clear()
                    val stalledTurnSeq = aiTurnSequence.get()
                    mainHandler.post {
                        if (finalUser.isNotBlank() || finalAiRaw.isNotBlank()) {
                            onControlSignalDetected(finalUser, finalAiRaw)
                        }
                        if (finalAi.isNotBlank()) {
                            onTurnCompleted(finalUser, finalAi)
                        }
                        if (aiTurnSequence.get() == stalledTurnSeq) {
                            _userTranscript.value = ""
                            _aiTranscript.value = ""
                        }
                    }
                    _callState.value = VoiceCallState.USER_SPEAKING
                    break
                }
            }
        }
    }

    private fun handleLiveServerContent(msg: DirectLiveServerEvent) {
        if (msg.interrupted) {
            val externalSpeaking = try { isExternalAvatarSpeaking() } catch (_: Throwable) { false }
            val shouldInterruptAvatar = shouldInterruptExternalAvatarOnServerInterrupt(
                isVideoMode = isVideoMode.get(),
                isResponseInProgress = isResponseInProgress.get(),
                acceptingAiAudio = acceptingAiAudio.get(),
                isPlaybackWorkerWriting = isPlaybackWorkerWriting.get(),
                hasQueuedPlayback = pcmPlaybackQueue.isNotEmpty(),
                isSamSpeakingState = _callState.value == VoiceCallState.SAM_SPEAKING,
                isExternalAvatarSpeaking = externalSpeaking
            )
            thinkingWatchdogJob?.cancel()
            aiResponseWatchdogJob?.cancel()
            isPlaybackManuallyCancelled.set(false)
            cancelledAtMs = 0L
            acceptingAiAudio.set(false)
            isResponseInProgress.set(false)
            stopAndFlushPlayback()
            if (shouldInterruptAvatar) {
                try { onInterruptExternalAvatar() } catch (_: Throwable) {}
            }
            currentAiTranscriptBuilder.clear()
            _aiTranscript.value = ""
            _callState.value = VoiceCallState.USER_SPEAKING
            return
        }

        val inputChunk = msg.inputTranscription
        val nowMs = System.currentTimeMillis()
        val awaitingRecentMicTranscription = lastMicAudioSentAtMs > 0L && (nowMs - lastMicAudioSentAtMs) <= 3_500L
        if (inputChunk.isNotEmpty() &&
            !FrenchSpeechAndSubtitleHelper.containsNonFrenchScript(inputChunk) &&
            (!isAiSpeakingOrEchoGuardActive(nowMs) || awaitingRecentMicTranscription)
        ) {
            lastVoiceOrAiActivityAtMs = nowMs
            if (!isResponseInProgress.get() && !acceptingAiAudio.get()) {
                isPlaybackManuallyCancelled.set(false)
                thinkingWatchdogJob?.cancel()
            }
            currentUserTranscriptBuilder.append(inputChunk)
            val candidateUser = currentUserTranscriptBuilder.toString().trim()
            val sanitizedFrench = FrenchSpeechAndSubtitleHelper.sanitizeFrenchOnlyTranscript(candidateUser)
            if (sanitizedFrench.isNotBlank() && !isHallucinatedOrNoiseTranscript(sanitizedFrench)) {
                _userTranscript.value = sanitizedFrench
            } else if (FrenchSpeechAndSubtitleHelper.containsNonFrenchScript(candidateUser)) {
                currentUserTranscriptBuilder.clear()
                _userTranscript.value = ""
            }
        }

        resetCancellationIfExpired()

        val outputChunk = msg.outputTranscription
        if (outputChunk.isNotEmpty() && !isPlaybackManuallyCancelled.get()) {
            thinkingWatchdogJob?.cancel()
            lastAiServerActivityMs = System.currentTimeMillis()
            lastVoiceOrAiActivityAtMs = lastAiServerActivityMs
            if (!isResponseInProgress.get()) {
                aiTurnSequence.incrementAndGet()
                currentAiTranscriptBuilder.clear()
                if (pcmPlaybackQueue.isEmpty() && !isPlaybackWorkerWriting.get()) {
                    totalTurnPcmBytesQueued.set(0L)
                    playedTurnPcmBytes.set(0L)
                    _aiPlaybackProgress.value = -1f
                }
                isResponseInProgress.set(true)
                acceptingAiAudio.set(true)
                startAiResponseStallWatchdog()
            }
            currentAiTranscriptBuilder.append(outputChunk)
            _aiTranscript.value = FrenchSpeechAndSubtitleHelper.cleanSubtitleText(
                sanitizeSamAiPersona(
                    raw = currentAiTranscriptBuilder.toString(),
                    preserveSpokenGreeting = true
                )
            )
        }

        for (pcmBytes in msg.audioChunks) {
            if (pcmBytes.isNotEmpty() && !isPlaybackManuallyCancelled.get()) {
                thinkingWatchdogJob?.cancel()
                lastAiServerActivityMs = System.currentTimeMillis()
                lastVoiceOrAiActivityAtMs = lastAiServerActivityMs
                val startedNew = !isResponseInProgress.get()
                if (startedNew) {
                    aiTurnSequence.incrementAndGet()
                    if (pcmPlaybackQueue.isEmpty() && !isPlaybackWorkerWriting.get()) {
                        totalTurnPcmBytesQueued.set(0L)
                        playedTurnPcmBytes.set(0L)
                        _aiPlaybackProgress.value = -1f
                    }
                }
                isResponseInProgress.set(true)
                acceptingAiAudio.set(true)
                if (startedNew) {
                    startAiResponseStallWatchdog()
                }
                _callState.value = VoiceCallState.SAM_SPEAKING
                enqueuePcmForPlayback(pcmBytes)
            }
        }

        if (msg.turnComplete) {
            thinkingWatchdogJob?.cancel()
            aiResponseWatchdogJob?.cancel()
            isResponseInProgress.set(false)
            val rawUser = currentUserTranscriptBuilder.toString().trim()
            val sanitizedUser = FrenchSpeechAndSubtitleHelper.sanitizeFrenchOnlyTranscript(rawUser)
            val finalUser = if (sanitizedUser.isNotBlank() && !isHallucinatedOrNoiseTranscript(sanitizedUser)) sanitizedUser else ""
            val finalAiRaw = currentAiTranscriptBuilder.toString().trim()
            val finalAiLive = if (finalAiRaw.isNotBlank()) {
                FrenchSpeechAndSubtitleHelper.cleanSubtitleText(
                    sanitizeSamAiPersona(finalAiRaw, preserveSpokenGreeting = true)
                )
            } else {
                ""
            }
            val finalAi = if (finalAiRaw.isNotBlank()) {
                FrenchSpeechAndSubtitleHelper.cleanSubtitleText(sanitizeSamAiPersona(finalAiRaw))
            } else {
                ""
            }

            if (finalAiLive.isNotBlank()) {
                _aiTranscript.value = finalAiLive
            }

            val completedTurnSeq = aiTurnSequence.get()
            mainHandler.post {
                if (finalUser.isNotBlank() || finalAiRaw.isNotBlank()) {
                    onControlSignalDetected(finalUser, finalAiRaw)
                }
                if (finalAi.isNotBlank()) {
                    onTurnCompleted(finalUser, finalAi)
                }
                if (aiTurnSequence.get() == completedTurnSeq) {
                    _userTranscript.value = ""
                    // Garde _aiTranscript actif jusqu'à la fin réelle de l'audio dans scheduleReturnToListeningState()
                    if (!isPlaybackWorkerWriting.get() && pcmPlaybackQueue.isEmpty() && !acceptingAiAudio.get()) {
                        _aiTranscript.value = ""
                    }
                }
            }

            currentUserTranscriptBuilder.clear()
            currentAiTranscriptBuilder.clear()
            isPlaybackManuallyCancelled.set(false)
            cancelledAtMs = 0L
            scheduleReturnToListeningState()
        }
    }

    private fun isHallucinatedOrNoiseTranscript(raw: String): Boolean {
        val cleaned = raw.trim()
        if (cleaned.length < 2) return true
        val lower = cleaned.lowercase(Locale.ROOT)
        if (HALLUCINATED_TRANSCRIPT_PATTERNS.any { lower.contains(it) }) return true
        return FrenchSpeechAndSubtitleHelper.isNonFrenchLanguageOrNoise(cleaned)
    }

    private fun isExternalAvatarEchoGuardActive(now: Long): Boolean {
        val speaking = try { isExternalAvatarSpeaking() } catch (_: Throwable) { false }
        val active = try { isExternalAvatarAudioActive() } catch (_: Throwable) { false }
        return shouldGuardExternalAvatarEcho(
            isVideoMode = isVideoMode.get(),
            isExternalAvatarActive = active,
            isExternalAvatarSpeaking = speaking,
            nowMs = now,
            playbackFinishTimeMs = playbackFinishTimeMs,
            lastAiServerActivityMs = lastAiServerActivityMs
        )
    }

    private fun isAiSpeakingOrEchoGuardActive(now: Long = System.currentTimeMillis()): Boolean {
        val activePlaybackEnd = if (isVideoMode.get() && isExternalAvatarAudioActive()) {
            playbackFinishTimeMs + postPlaybackEchoGuardMs + 180L
        } else {
            playbackFinishTimeMs + postPlaybackEchoGuardMs
        }
        return isResponseInProgress.get() ||
            acceptingAiAudio.get() ||
            isPlaybackWorkerWriting.get() ||
            pcmPlaybackQueue.isNotEmpty() ||
            _callState.value == VoiceCallState.SAM_SPEAKING ||
            isExternalAvatarEchoGuardActive(now) ||
            (playbackFinishTimeMs > 0L && now < activePlaybackEnd)
    }

    private fun scheduleReturnToListeningState() {
        playbackEndCheckJob?.cancel()
        playbackEndCheckJob = scope.launch {
            while (
                isActiveCall.get() &&
                (
                    isResponseInProgress.get() ||
                        isPlaybackWorkerWriting.get() ||
                        pcmPlaybackQueue.isNotEmpty() ||
                        isExternalAvatarEchoGuardActive(System.currentTimeMillis()) ||
                        (
                            playbackFinishTimeMs > 0L &&
                                System.currentTimeMillis() < (
                                    playbackFinishTimeMs + postPlaybackEchoGuardMs +
                                        if (isVideoMode.get() && isExternalAvatarAudioActive()) 180L else 0L
                                    )
                            )
                    )
            ) {
                delay(25L)
            }
            if (isActiveCall.get() && !isResponseInProgress.get() && !isPlaybackWorkerWriting.get() && pcmPlaybackQueue.isEmpty()) {
                acceptingAiAudio.set(false)
                playbackFinishTimeMs = 0L
                totalTurnPcmBytesQueued.set(0L)
                playedTurnPcmBytes.set(0L)
                _aiPlaybackProgress.value = -1f
                _soundLevel.value = 0f
                _aiTranscript.value = ""
                _callState.value = VoiceCallState.USER_SPEAKING
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startMicrophoneStreaming() {
        recordingJob?.cancel()
        recordingJob = scope.launch(Dispatchers.IO) {
            val minBuffer = AudioRecord.getMinBufferSize(
                INPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(2560)

            val recorder = listOf(
                MediaRecorder.AudioSource.MIC,
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.VOICE_RECOGNITION
            ).firstNotNullOfOrNull { src ->
                try {
                    val rec = AudioRecord(
                        src,
                        INPUT_SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        minBuffer * 2
                    )
                    if (rec.state == AudioRecord.STATE_INITIALIZED) rec else {
                        rec.release()
                        null
                    }
                } catch (_: Exception) {
                    null
                }
            }

            if (recorder == null) {
                Log.e(TAG, "Impossible d'initialiser AudioRecord 16kHz")
                notifyFallback("Microphone indisponible en mode PCM")
                return@launch
            }

            audioRecord = recorder
            try {
                if (AcousticEchoCanceler.isAvailable()) {
                    echoCanceler = AcousticEchoCanceler.create(recorder.audioSessionId)?.apply {
                        enabled = true
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "AEC matériel non disponible: ${e.message}")
            }
            try {
                if (NoiseSuppressor.isAvailable()) {
                    noiseSuppressor = NoiseSuppressor.create(recorder.audioSessionId)?.apply {
                        enabled = true
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "NoiseSuppressor non disponible: ${e.message}")
            }

            try {
                recorder.startRecording()
            } catch (e: Exception) {
                Log.e(TAG, "Erreur startRecording: ${e.message}")
                notifyFallback("Erreur démarrage microphone")
                return@launch
            }

            val frameBuffer = ByteArray(640)
            val batchBuffer = ByteArray(1280) // Paquets de 40 ms (25 msg/s) pour une capture continue fluide sans congestion WebSocket
            var batchOffset = 0
            var initialFramesSkipped = 0
            var wasAiSpeakingOrGuarded = false
            var wasMutedState = isMuted.get()
            var postAiFlushFramesRemaining = 0
            var ambientFloor = 18.0
            var voiceHoldFrames = 0
            var consecutiveZeroOrErrFrames = 0

            try {
                while (isActive && isActiveCall.get()) {
                    val readBytes = recorder.read(frameBuffer, 0, frameBuffer.size)
                    if (readBytes <= 0) {
                        consecutiveZeroOrErrFrames++
                        if (consecutiveZeroOrErrFrames > 55) {
                            Log.w(TAG, "AudioRecord lecture silencieuse/erreur ($readBytes), bascule fallback")
                            notifyFallback("Flux microphone interrompu")
                            break
                        }
                        delay(10L)
                        continue
                    }
                    consecutiveZeroOrErrFrames = 0

                    if (initialFramesSkipped < 3) {
                        initialFramesSkipped++
                        _soundLevel.value = 0f
                        continue
                    }

                    val activeSession = liveSession
                    val mutedNow = isMuted.get()
                    if (mutedNow) {
                        if (!wasMutedState && batchOffset > 0 && isSessionReady.get() && activeSession != null && activeSession.isOpen()) {
                            try {
                                activeSession.sendAudioRealtime(batchBuffer.copyOfRange(0, batchOffset), "audio/pcm;rate=$INPUT_SAMPLE_RATE")
                                activeSession.sendAudioStreamEnd()
                            } catch (_: Throwable) {}
                        }
                        wasMutedState = true
                        batchOffset = 0
                        voiceHoldFrames = 0
                        _soundLevel.value = 0f
                        continue
                    }
                    wasMutedState = false

                    if (!isSessionReady.get() || activeSession == null || !activeSession.isOpen()) {
                        batchOffset = 0
                        _soundLevel.value = 0f
                        continue
                    }

                    val now = System.currentTimeMillis()
                    if (sessionReadyAtMs > 0L && now - sessionReadyAtMs < 60L) {
                        _soundLevel.value = 0f
                        continue
                    }

                    val isAiBusyOrSpeaking = isAiSpeakingOrEchoGuardActive(now)
                    if (isAiBusyOrSpeaking) {
                        if (!isPlaybackWorkerWriting.get() && pcmPlaybackQueue.isEmpty() && _callState.value != VoiceCallState.SAM_SPEAKING) {
                            _soundLevel.value = 0f
                        }
                        batchOffset = 0
                        voiceHoldFrames = 0
                        wasAiSpeakingOrGuarded = true
                        continue
                    } else if (wasAiSpeakingOrGuarded) {
                        wasAiSpeakingOrGuarded = false
                        postAiFlushFramesRemaining = 3
                        batchOffset = 0
                        voiceHoldFrames = 0
                        _soundLevel.value = 0f
                        continue
                    }

                    if (postAiFlushFramesRemaining > 0) {
                        postAiFlushFramesRemaining--
                        _soundLevel.value = 0f
                        continue
                    }

                    var rawSumSquares = 0.0
                    val sampleCount = readBytes / 2
                    var j = 0
                    var sendFailedOnActive = false
                    var sessionSwappedMidBatch = false
                    while (j + 1 < readBytes) {
                        val low = frameBuffer[j].toInt() and 0xFF
                        val high = frameBuffer[j + 1].toInt()
                        val rawSample = (high shl 8) or low
                        rawSumSquares += (rawSample * rawSample).toDouble()

                        // Légère amplification linéaire sans saturation pour capter les voix douces et toutes les consonnes
                        val boosted = (rawSample * 5) / 4
                        val outSample = when {
                            boosted > 28000 -> (28000 + (boosted - 28000) / 3).coerceAtMost(Short.MAX_VALUE.toInt())
                            boosted < -28000 -> (-28000 + (boosted + 28000) / 3).coerceAtLeast(Short.MIN_VALUE.toInt())
                            else -> boosted
                        }
                        batchBuffer[batchOffset] = (outSample and 0xFF).toByte()
                        batchBuffer[batchOffset + 1] = ((outSample shr 8) and 0xFF).toByte()
                        batchOffset += 2
                        j += 2

                        if (batchOffset >= batchBuffer.size) {
                            val packet = batchBuffer.copyOfRange(0, batchOffset)
                            batchOffset = 0
                            val targetSession = liveSession
                            if (targetSession == null || targetSession !== activeSession) {
                                sessionSwappedMidBatch = true
                                break
                            }
                            try {
                                lastMicAudioSentAtMs = System.currentTimeMillis()
                                val ok = targetSession.sendAudioRealtime(
                                    pcmBytes = packet,
                                    mimeType = "audio/pcm;rate=$INPUT_SAMPLE_RATE"
                                )
                                if (!ok) {
                                    if (liveSession === targetSession) {
                                        Log.w(TAG, "WebSocket audio send échoué -> fermeture session pour reconnexion")
                                        sendFailedOnActive = true
                                    } else {
                                        sessionSwappedMidBatch = true
                                    }
                                    break
                                }
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (e: Throwable) {
                                Log.w(TAG, "Envoi audio Live échoué : ${e.message}")
                            }
                        }
                    }
                    if (sessionSwappedMidBatch) {
                        batchOffset = 0
                        continue
                    }
                    if (sendFailedOnActive) {
                        if (isActiveCall.get() && liveSession === activeSession) {
                            try { activeSession.close() } catch (_: Throwable) {}
                        }
                        break
                    }

                    val rawRms = if (sampleCount > 0) sqrt(rawSumSquares / sampleCount) else 0.0
                    if (voiceHoldFrames == 0 && rawRms in 1.0..55.0) {
                        ambientFloor = ((ambientFloor * 0.92) + (rawRms * 0.08)).coerceIn(12.0, 52.0)
                    }
                    val vocalGate = maxOf(18.0, ambientFloor * 1.15).coerceAtMost(62.0)
                    val isVoiceFrame = rawRms >= vocalGate
                    if (isVoiceFrame) {
                        lastVoiceOrAiActivityAtMs = now
                        voiceHoldFrames = 22
                        if (_callState.value == VoiceCallState.THINKING) {
                            thinkingWatchdogJob?.cancel()
                            _callState.value = VoiceCallState.USER_SPEAKING
                        }
                    } else if (voiceHoldFrames > 0) {
                        voiceHoldFrames--
                    }

                    val visualGate = maxOf(14.0, ambientFloor * 1.05)
                    _soundLevel.value = if (rawRms >= visualGate || isVoiceFrame || voiceHoldFrames > 0) {
                        val linear = ((rawRms - ambientFloor * 0.70).coerceAtLeast(0.0) / 1000.0).coerceIn(0.0, 1.0)
                        sqrt(linear).toFloat().coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                }
            } finally {
                if (audioRecord === recorder) {
                    try { echoCanceler?.release() } catch (_: Throwable) {}
                    echoCanceler = null
                    try { noiseSuppressor?.release() } catch (_: Throwable) {}
                    noiseSuppressor = null
                    try {
                        if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                            recorder.stop()
                        }
                    } catch (_: Throwable) {}
                    try { recorder.release() } catch (_: Throwable) {}
                    audioRecord = null
                }
            }
        }
    }

    private fun initAudioTrack() {
        try {
            val minBuffer = AudioTrack.getMinBufferSize(
                OUTPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4800)

            val bufferBytes = maxOf(minBuffer * 2, 9600)
            audioTrackBufferFrames = (bufferBytes / 2L).coerceAtLeast(2400L)
            totalTrackFramesWritten.set(0L)

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(OUTPUT_SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            track.play()
            audioTrack = track
        } catch (e: Exception) {
            Log.e(TAG, "Erreur initialisation AudioTrack 24kHz: ${e.message}")
        }
    }

    private fun enqueuePcmForPlayback(pcmBytes: ByteArray) {
        if (isPlaybackManuallyCancelled.get() || !acceptingAiAudio.get()) return
        val now = System.currentTimeMillis()
        val chunkDurationMs = (pcmBytes.size * 1000L) / (OUTPUT_SAMPLE_RATE * 2)
        playbackFinishTimeMs = maxOf(now, playbackFinishTimeMs) + chunkDurationMs

        if (isVideoMode.get() && isExternalAvatarAudioActive()) {
            // Quand l'avatar vidéo Simli WebRTC est connecté, on lui transmet l'audio 24kHz
            // pour que sa bouche et le flux audio WebRTC soient parfaitement synchronisés sans double son.
            val aiRms = computePcm16Rms(pcmBytes)
            val aiLevel = if (aiRms >= 45.0) {
                val linear = ((aiRms - 45.0) / 1650.0).coerceIn(0.0, 1.0)
                sqrt(linear).toFloat().coerceIn(0f, 1f)
            } else {
                0f
            }
            _soundLevel.value = aiLevel
            try {
                onAiAudioPcm24k?.invoke(pcmBytes)
            } catch (t: Throwable) {
                Log.w(TAG, "Transmission audio vers avatar Simli échouée : ${t.message}")
            }
        } else {
            totalTurnPcmBytesQueued.addAndGet(pcmBytes.size.toLong())
            pcmPlaybackQueue.offer(pcmBytes)
        }
    }

    private fun computePcm16Rms(pcmBytes: ByteArray): Double {
        var sumSquares = 0.0
        val samples = pcmBytes.size / 2
        var i = 0
        while (i + 1 < pcmBytes.size) {
            val low = pcmBytes[i].toInt() and 0xFF
            val high = pcmBytes[i + 1].toInt()
            val sample = (high shl 8) or low
            sumSquares += (sample * sample).toDouble()
            i += 2
        }
        return if (samples > 0) sqrt(sumSquares / samples) else 0.0
    }

    private fun startPlaybackWorker() {
        playbackJob?.cancel()
        playbackJob = scope.launch(Dispatchers.IO) {
            val sliceSize = 960
            val ringCap = 64
            val ringEndFrames = LongArray(ringCap)
            val ringRmsLevels = FloatArray(ringCap)
            var ringWritePos = 0
            var ringCount = 0
            var seenFlushEpoch = playbackFlushEpoch.get()

            fun clearRmsRing() {
                ringWritePos = 0
                ringCount = 0
            }

            fun pushRmsSlice(endFrame: Long, level: Float) {
                ringEndFrames[ringWritePos] = endFrame
                ringRmsLevels[ringWritePos] = level
                ringWritePos = (ringWritePos + 1) % ringCap
                if (ringCount < ringCap) ringCount++
            }

            fun resolveRmsForAcousticFrame(acousticFrame: Long, fallback: Float): Float {
                if (ringCount <= 0) return fallback
                var bestIdx = -1
                var bestEndFrame = Long.MAX_VALUE
                val oldestStart = (ringWritePos - ringCount + ringCap) % ringCap
                for (n in 0 until ringCount) {
                    val idx = (oldestStart + n) % ringCap
                    val f = ringEndFrames[idx]
                    if (f >= acousticFrame && f < bestEndFrame) {
                        bestEndFrame = f
                        bestIdx = idx
                    }
                }
                return if (bestIdx >= 0) ringRmsLevels[bestIdx] else fallback
            }

            fun readAcousticFrameSafe(track: AudioTrack?, endFrame: Long): Long {
                val head = if (track != null && track.state == AudioTrack.STATE_INITIALIZED) {
                    try {
                        track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                    } catch (_: Throwable) {
                        0L
                    }
                } else {
                    0L
                }
                return resolveAcousticSampleFrame(
                    totalFramesWritten = endFrame,
                    playbackHeadFrames = head,
                    maxBufferFrames = audioTrackBufferFrames
                )
            }

            while (isActive && isActiveCall.get()) {
                val currentFlushEpoch = playbackFlushEpoch.get()
                if (currentFlushEpoch != seenFlushEpoch) {
                    seenFlushEpoch = currentFlushEpoch
                    clearRmsRing()
                }
                val pcmBytes = pcmPlaybackQueue.poll()
                if (pcmBytes != null && !isPlaybackManuallyCancelled.get()) {
                    isPlaybackWorkerWriting.set(true)
                    val track = audioTrack
                    if (track != null && track.state == AudioTrack.STATE_INITIALIZED) {
                        try {
                            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                                track.play()
                            }
                            var offset = 0
                            while (offset < pcmBytes.size && !isPlaybackManuallyCancelled.get() && isActiveCall.get()) {
                                val bytesToWrite = minOf(sliceSize, pcmBytes.size - offset)
                                val writeStartMs = System.currentTimeMillis()
                                val written = track.write(pcmBytes, offset, bytesToWrite)
                                if (written <= 0) break

                                var aiSumSquares = 0.0
                                val aiSamples = written / 2
                                var k = offset
                                val endIdx = offset + written
                                while (k + 1 < endIdx) {
                                    val low = pcmBytes[k].toInt() and 0xFF
                                    val high = pcmBytes[k + 1].toInt()
                                    val sample = (high shl 8) or low
                                    aiSumSquares += (sample * sample).toDouble()
                                    k += 2
                                }
                                val aiRms = if (aiSamples > 0) sqrt(aiSumSquares / aiSamples) else 0.0
                                val aiNormalizedLevel = if (aiRms >= 42.0) {
                                    val linear = ((aiRms - 42.0) / 1600.0).coerceIn(0.0, 1.0)
                                    sqrt(linear).toFloat().coerceIn(0f, 1f)
                                } else {
                                    0f
                                }

                                val endFrame = totalTrackFramesWritten.addAndGet(aiSamples.toLong())
                                pushRmsSlice(endFrame, aiNormalizedLevel)
                                val acousticFrame = readAcousticFrameSafe(track, endFrame)
                                _soundLevel.value = resolveRmsForAcousticFrame(acousticFrame, aiNormalizedLevel)

                                val playedNow = playedTurnPcmBytes.addAndGet(written.toLong())
                                val bufferedBytes = ((endFrame - acousticFrame).coerceAtLeast(0L) * 2L)
                                val acousticPlayedBytes = (playedNow - bufferedBytes).coerceIn(0L, playedNow)
                                val totalTurnBytes = totalTurnPcmBytesQueued.get()
                                _aiPlaybackProgress.value = if (!isResponseInProgress.get() && totalTurnBytes > 0L) {
                                    (acousticPlayedBytes.toFloat() / totalTurnBytes.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    -1f
                                }

                                offset += written
                                val bufferedDurationMs = (bufferedBytes * 1000L) / (OUTPUT_SAMPLE_RATE * 2L)
                                playbackFinishTimeMs = maxOf(
                                    playbackFinishTimeMs,
                                    System.currentTimeMillis() + bufferedDurationMs + 95L
                                )

                                val writeElapsed = System.currentTimeMillis() - writeStartMs
                                if (writeElapsed < 16L) {
                                    delay((16L - writeElapsed).coerceIn(4L, 16L))
                                }
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "Erreur écriture AudioTrack: ${e.message}")
                        } finally {
                            if (pcmPlaybackQueue.isEmpty()) {
                                val trackLagMs = (
                                    (totalTrackFramesWritten.get() - readAcousticFrameSafe(track, totalTrackFramesWritten.get()))
                                        .coerceAtLeast(0L) * 1000L
                                    ) / OUTPUT_SAMPLE_RATE
                                playbackFinishTimeMs = maxOf(playbackFinishTimeMs, System.currentTimeMillis() + trackLagMs + 95L)
                                isPlaybackWorkerWriting.set(false)
                            }
                        }
                    } else {
                        isPlaybackWorkerWriting.set(false)
                        _soundLevel.value = 0f
                    }
                } else {
                    if (pcmPlaybackQueue.isEmpty()) {
                        isPlaybackWorkerWriting.set(false)
                        val track = audioTrack
                        val endFrame = totalTrackFramesWritten.get()
                        val acousticFrame = readAcousticFrameSafe(track, endFrame)
                        if (endFrame > 0L && acousticFrame < endFrame && !isPlaybackManuallyCancelled.get() && _callState.value == VoiceCallState.SAM_SPEAKING) {
                            _soundLevel.value = resolveRmsForAcousticFrame(acousticFrame, _soundLevel.value * 0.85f)
                            val playedNow = playedTurnPcmBytes.get()
                            val bufferedBytes = ((endFrame - acousticFrame).coerceAtLeast(0L) * 2L)
                            val acousticPlayedBytes = (playedNow - bufferedBytes).coerceIn(0L, playedNow)
                            val totalTurnBytes = totalTurnPcmBytesQueued.get()
                            if (!isResponseInProgress.get() && totalTurnBytes > 0L) {
                                _aiPlaybackProgress.value = (acousticPlayedBytes.toFloat() / totalTurnBytes.toFloat()).coerceIn(0f, 1f)
                            }
                            delay(14L)
                            continue
                        }
                        if (_callState.value != VoiceCallState.USER_SPEAKING) {
                            val now = System.currentTimeMillis()
                            if (now < playbackFinishTimeMs && !isPlaybackManuallyCancelled.get() && _soundLevel.value > 0.01f) {
                                val decayed = _soundLevel.value * 0.82f
                                _soundLevel.value = if (decayed < 0.02f) 0f else decayed
                                delay(14L)
                                continue
                            } else {
                                _soundLevel.value = 0f
                            }
                        }
                    }
                    delay(5L)
                }
            }
        }
    }

    fun interruptAiSpeech() {
        val wasAiActuallySpeaking = isResponseInProgress.get() ||
            acceptingAiAudio.get() ||
            isPlaybackWorkerWriting.get() ||
            pcmPlaybackQueue.isNotEmpty() ||
            _callState.value == VoiceCallState.SAM_SPEAKING

        thinkingWatchdogJob?.cancel()
        if (wasAiActuallySpeaking) {
            isPlaybackManuallyCancelled.set(true)
            cancelledAtMs = System.currentTimeMillis()
        } else {
            isPlaybackManuallyCancelled.set(false)
            cancelledAtMs = 0L
        }
        acceptingAiAudio.set(false)
        isResponseInProgress.set(false)
        isPlaybackWorkerWriting.set(false)
        stopAndFlushPlayback()
        try { onInterruptExternalAvatar() } catch (_: Throwable) {}
        currentAiTranscriptBuilder.clear()
        _aiTranscript.value = ""
        _callState.value = VoiceCallState.USER_SPEAKING
    }

    fun commitUserSpeechNow() {
        if (!isResponseInProgress.get() && isActiveCall.get()) {
            _callState.value = VoiceCallState.THINKING
            startThinkingWatchdog()
            scope.launch(Dispatchers.IO) {
                try {
                    liveSession?.sendAudioStreamEnd()
                } catch (_: Throwable) {}
            }
        }
    }

    fun sendTypedPrompt(text: String): Boolean {
        val clean = text.trim()
        if (clean.isBlank() || !isActiveCall.get() || !isSessionReady.get()) return false
        val session = liveSession ?: return false
        interruptAiSpeech()
        _userTranscript.value = clean
        _callState.value = VoiceCallState.THINKING
        startThinkingWatchdog()
        scope.launch(Dispatchers.IO) {
            try {
                session.sendTextTurn(clean)
            } catch (e: Throwable) {
                Log.w(TAG, "Envoi message texte Live échoué : ${e.message}")
            }
        }
        return true
    }

    fun setMuted(muted: Boolean) {
        isMuted.set(muted)
        if (muted) {
            _soundLevel.value = 0f
        }
    }

    /**
     * Préchauffe la session WebSocket de l'avatar masculin (« Puck ») quelques secondes
     * avant la bascule de 5 min afin que le changement soit quasi instantané sans couper l'appel.
     */
    fun prewarmMaleFallbackSession() {
        if (!isActiveCall.get() || !isVideoMode.get() || useMaleFallbackAvatar.get()) return
        val existing = prewarmedMaleSession
        if (existing != null && existing.isOpen()) return
        if (!isPrewarmingMale.compareAndSet(false, true)) return

        prewarmJob?.cancel()
        prewarmJob = scope.launch(Dispatchers.IO) {
            try {
                val liveHeadlines = LiveNewsFeedService.getInstantCachedSummary()
                val opened = openLiveWebSocketSession(
                    liveHeadlines = liveHeadlines,
                    videoMode = true,
                    maleFallback = true,
                    recordErrors = false
                )
                if (opened != null) {
                    val (session, _) = opened
                    if (isActiveCall.get() && isVideoMode.get() && !useMaleFallbackAvatar.get() && session.isOpen()) {
                        val old = prewarmedMaleSession
                        prewarmedMaleSession = session
                        if (old != null && old !== session) {
                            try { old.close() } catch (_: Throwable) {}
                        }
                    } else {
                        try { session.close() } catch (_: Throwable) {}
                    }
                }
            } catch (_: CancellationException) {
            } catch (t: Throwable) {
                Log.w(TAG, "Préchauffage session masculine ignoré : ${t.message}")
            } finally {
                isPrewarmingMale.set(false)
            }
        }
    }

    fun setMaleFallbackAvatar(enabled: Boolean) {
        val previous = useMaleFallbackAvatar.getAndSet(enabled)
        if (previous != enabled && isActiveCall.get() && isVideoMode.get()) {
            hotSwapVideoVoicePersona(useMaleFallback = enabled)
        }
    }

    private fun hotSwapVideoVoicePersona(useMaleFallback: Boolean) {
        hotSwapJob?.cancel()
        hotSwapJob = scope.launch(Dispatchers.IO) {
            if (!isActiveCall.get() || !isVideoMode.get()) return@launch
            prewarmJob?.cancel()
            prewarmJob = null
            isPrewarmingMale.set(false)

            thinkingWatchdogJob?.cancel()
            aiResponseWatchdogJob?.cancel()
            playbackEndCheckJob?.cancel()
            isSessionReady.set(false)
            isResponseInProgress.set(false)
            acceptingAiAudio.set(false)
            isPlaybackManuallyCancelled.set(false)
            cancelledAtMs = 0L
            liveReconnectAttempts = 0
            stopAndFlushPlayback()
            try { onInterruptExternalAvatar() } catch (_: Throwable) {}
            currentUserTranscriptBuilder.clear()
            currentAiTranscriptBuilder.clear()
            _userTranscript.value = ""
            _aiTranscript.value = ""
            _soundLevel.value = 0f

            val prewarmed = if (useMaleFallback) {
                prewarmedMaleSession.also { prewarmedMaleSession = null }
            } else {
                prewarmedMaleSession?.let {
                    prewarmedMaleSession = null
                    try { it.close() } catch (_: Throwable) {}
                }
                null
            }

            val oldSession = liveSession
            val oldReceive = receiveJob
            receiveJob = null

            if (prewarmed != null && prewarmed.isOpen()) {
                // Bascule atomique ultra-rapide (< 1 ms) : AudioRecord reste ouvert en continu
                attachLiveSession(
                    session = prewarmed,
                    modelName = preferredWorkingLiveModel ?: LIVE_MODEL_PRIMARY
                )
                oldReceive?.cancel()
                if (oldSession != null && oldSession !== prewarmed) {
                    launch {
                        try { oldSession.close() } catch (_: Throwable) {}
                    }
                }
                return@launch
            } else {
                try { prewarmed?.close() } catch (_: Throwable) {}
            }

            liveSession = null
            oldReceive?.cancel()
            if (oldSession != null) {
                launch {
                    try { oldSession.close() } catch (_: Throwable) {}
                }
            }
            if (!isActiveCall.get() || !isVideoMode.get()) {
                return@launch
            }

            _callState.value = VoiceCallState.CONNECTING
            val liveHeadlines = LiveNewsFeedService.getInstantCachedSummary()
            val connected = connectLiveSession(liveHeadlines)
            if (!connected && isActiveCall.get()) {
                val reason = _lastConnectionError.value ?: "Connexion vocale momentanément indisponible."
                notifyFallback(reason)
            }
        }
    }

    fun setVideoCallMode(enabled: Boolean) {
        val previous = isVideoMode.getAndSet(enabled)
        if (!enabled) {
            lastVideoFrameSentAtMs = 0L
            lastMotionTriggerAtMs = 0L
        }
        // Si l'appel est déjà actif et qu'on change entre Vocal Saturne (voix jeune homme)
        // et Appel Vidéo (Sara ou avatar masculin de secours + vision active), on relance la session Live proprement.
        if (previous != enabled && isActiveCall.get()) {
            stopCall()
            startCall(videoMode = enabled)
        }
    }

    fun sendVideoFrame(jpegBytes: ByteArray, motionScore: Float = 0f) {
        if (!isActiveCall.get() || !isSessionReady.get() || !isVideoMode.get() || jpegBytes.isEmpty()) return
        val session = liveSession ?: return
        val now = System.currentTimeMillis()
        if ((now - lastVideoFrameSentAtMs) < 1_000L) return
        lastVideoFrameSentAtMs = now

        val shouldTriggerSilentGesture = !isMuted.get() &&
            !isResponseInProgress.get() &&
            !acceptingAiAudio.get() &&
            _callState.value == VoiceCallState.USER_SPEAKING &&
            motionScore >= 0.36f &&
            (now - lastVoiceOrAiActivityAtMs) >= 5_000L &&
            (now - lastMotionTriggerAtMs) >= 14_000L

        if (shouldTriggerSilentGesture) {
            lastMotionTriggerAtMs = now
            lastVoiceOrAiActivityAtMs = now
        }

        scope.launch(Dispatchers.IO) {
            try {
                if (isActiveCall.get() && isSessionReady.get() && isVideoMode.get()) {
                    session.sendVideoFrameRealtime(jpegBytes, "image/jpeg")
                    if (shouldTriggerSilentGesture) {
                        session.sendTextTurn(
                            "[Geste important détecté devant la caméra. Si l'utilisateur te fait clairement signe ou te montre quelque chose, réagis brièvement en français ; sinon reste silencieuse.]"
                        )
                    }
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Envoi image vidéo Live échoué : ${e.message}")
            }
        }
    }

    private fun stopAndFlushPlayback() {
        isPlaybackWorkerWriting.set(false)
        pcmPlaybackQueue.clear()
        totalTurnPcmBytesQueued.set(0L)
        playedTurnPcmBytes.set(0L)
        playbackFlushEpoch.incrementAndGet()
        _aiPlaybackProgress.value = -1f
        playbackFinishTimeMs = 0L
        playbackEndCheckJob?.cancel()
        try {
            audioTrack?.let { track ->
                if (track.state == AudioTrack.STATE_INITIALIZED) {
                    track.pause()
                    track.flush()
                    track.play()
                    val headAfterFlush = try {
                        track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                    } catch (_: Throwable) {
                        0L
                    }
                    totalTrackFramesWritten.set(headAfterFlush)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Erreur flush AudioTrack: ${e.message}")
        }
    }

    private fun sanitizeSamAiPersona(
        raw: String,
        preserveSpokenGreeting: Boolean = false
    ): String {
        val withoutControlTags = VoiceCallControlAndModeration.parseAiControlTags(raw).cleanSpokenText
        var cleaned = withoutControlTags
            .replace(Regex("(?i)\\[[^\\]]{1,60}\\]"), " ")
            .replace(Regex("(?i)\\bvoix\\s+masculine(\\s+claire)?(\\s+et\\s+phon[ée]tiques?)?\\s*[:\\-,]?\\s*"), "")
            .replace(Regex("(?i)^\\s*(phon[ée]tiques?|didascalie)\\s*[:\\-,]?\\s*"), "")
            .replace(Regex("(?i)\\bChatGPT\\b"), "Sam AI")
            .replace(Regex("(?i)\\bGemini\\b"), "Sam AI")
            .replace(Regex("(?i)\\bGoogle AI\\b"), "Sam AI")
            .replace(Regex("(?i)\\bOpenAI\\b"), "Sam AI")
            .replace(Regex("(?i)\\bNova\\b"), "Sam AI")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (!preserveSpokenGreeting) {
            val userSpoken = _userTranscript.value
            val allowBonjour = Regex(
                "\\b(dis|dites|r[ée]p[èe]te|r[ée]p[ée]tez|prononce|prononcez)\\b[^.?!]*\\b(bonjour|salut|bonsoir)\\b",
                RegexOption.IGNORE_CASE
            ).containsMatchIn(userSpoken)

            if (!allowBonjour) {
                cleaned = cleaned.replace(
                    Regex("^(?i)(bonjour|salut|bonsoir)\\s*[!,.?:;\\-]*\\s*"),
                    ""
                ).replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.FRENCH) else it.toString() }
            }
        }
        return cleaned.trim()
    }

    private fun notifyFallback(reason: String) {
        if (!isActiveCall.getAndSet(false)) return
        cleanupResources()
        mainHandler.post {
            onFallbackRequired(reason)
        }
    }

    fun stopCall() {
        isActiveCall.set(false)
        isSessionReady.set(false)
        cleanupResources()
    }

    private fun cleanupResources() {
        try {
            acceptingAiAudio.set(false)
            pcmPlaybackQueue.clear()
            receiveJob?.cancel()
            recordingJob?.cancel()
            playbackJob?.cancel()
            playbackEndCheckJob?.cancel()
            thinkingWatchdogJob?.cancel()
            aiResponseWatchdogJob?.cancel()
            hotSwapJob?.cancel()
            prewarmJob?.cancel()
            isPrewarmingMale.set(false)
            val standbyToClose = prewarmedMaleSession
            prewarmedMaleSession = null
            val sessionToClose = liveSession
            liveSession = null
            if (sessionToClose != null || standbyToClose != null) {
                CoroutineScope(Dispatchers.IO).launch {
                    try { sessionToClose?.close() } catch (_: Throwable) {}
                    try { standbyToClose?.close() } catch (_: Throwable) {}
                }
            }
            scope.cancel()
        } catch (_: Exception) {}

        try {
            echoCanceler?.release()
            echoCanceler = null
        } catch (_: Exception) {}
        try {
            noiseSuppressor?.release()
            noiseSuppressor = null
        } catch (_: Exception) {}

        try {
            audioRecord?.let { rec ->
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop()
                }
                rec.release()
            }
            audioRecord = null
        } catch (_: Exception) {}

        try {
            audioTrack?.let { track ->
                if (track.state == AudioTrack.STATE_INITIALIZED) {
                    track.pause()
                    track.flush()
                    track.stop()
                }
                track.release()
            }
            audioTrack = null
        } catch (_: Exception) {}

        try {
            audioManager?.let { am ->
                am.mode = previousAudioMode
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
                    audioFocusRequest = null
                } else {
                    @Suppress("DEPRECATION")
                    am.abandonAudioFocus(null)
                }
            }
        } catch (_: Exception) {}
    }

    private fun ensureSpeakerphoneIfNoHeadset(am: AudioManager) {
        try {
            val hasExternalOutput = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { dev ->
                    dev.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                        dev.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                        dev.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                        dev.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        dev.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET ||
                        dev.type == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET
                }
            } else {
                @Suppress("DEPRECATION")
                am.isWiredHeadsetOn || am.isBluetoothA2dpOn
            }
            if (!hasExternalOutput) {
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = true
            }
        } catch (_: Throwable) {}
    }
}
