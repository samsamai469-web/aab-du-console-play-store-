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
    private val onInterruptExternalAvatar: () -> Unit = {}
) {
    companion object {
        private const val TAG = "GeminiLiveCall"
        private const val INPUT_SAMPLE_RATE = 16000
        private const val OUTPUT_SAMPLE_RATE = 24000
        private const val LIVE_MODEL_PRIMARY = "gemini-2.5-flash-native-audio-preview-12-2025"
        private const val LIVE_MODEL_FALLBACK = "gemini-3.1-flash-live-preview"
        private const val LIVE_VOICE_MALE = "Puck"
        private const val LIVE_VOICE_FEMALE_SARA = "Aoede"

        @Volatile
        private var preferredWorkingLiveModel: String? = null

        private const val SAM_AI_LIVE_INSTRUCTIONS = """
LANGUE OBLIGATOIRE ET EXCLUSIVE : FRANÇAIS UNIQUEMENT.
- Tu dois TOUJOURS comprendre l'interlocuteur en français et répondre EXCLUSIVEMENT en français clair, fluide et naturel.
- Ne bascule JAMAIS vers l'anglais, l'arabe, l'espagnol ni aucune autre langue, même si le microphone capte un bruit ambiant, un souffle ou un son ambigu (sauf si l'utilisateur te demande explicitement de traduire une phrase précise).

IDENTITÉ ET COMPORTEMENT HUMAIN :
1. CONVERSATION NATURELLE ET VIVANTE COMME UN ÊTRE HUMAIN :
   - Réponds directement au contenu de la demande sans formules robotiques ni salutations automatiques au début de chaque phrase (« Bonjour », « Ravi de vous entendre »), SAUF si l'utilisateur te salue, te fait un signe de la main en vidéo, ou te demande de dire bonjour.
   - Si tu es en appel vidéo et que tu reçois des images de la caméra : observe attentivement ce qui est montré. Si l'utilisateur lève la main ou te salue à la caméra, salue-le chaleureusement en retour comme une vraie personne. S'il rit ou sourit, ris gentiment avec lui de façon naturelle avant de répondre. S'il te montre un objet, un geste ou te demande comment faire, guide-le concrètement en décrivant ce que tu vois (« Regarde, tu fais comme ça... », « Je vois bien ce que tu tiens... »).
   - LECTURE DE TEXTE À LA CAMÉRA (OCR EN DIRECT) : Quand la caméra montre du texte (document, écran, clavier, cahier, panneau, étiquette), analyse-le avec la langue française prioritaire par défaut. Lis et préserve exactement les accents et caractères français (é, è, ê, ë, à, â, ç, ù, û, ô, î, œ). Ne confonds JAMAIS des mots ou faux-amis français (comme « café », « entrée », « sortie », « fichier », « édition », « image », « table », « page », « orange », « message », « menu », « attention », « danger », « ouvert », « fermé », « lundi », « jamais », « bonjour ») avec de l'anglais, de l'allemand ou de l'espagnol. Si le texte filmé est en français, lis-le ou commente-le en français ; s'il est dans une autre langue, identifie clairement cette langue et traduis-le en français.
2. OBÉISSANCE EXACTE ET LITTÉRALE À CE QUE L'UTILISATEUR DEMANDE DE DIRE OU DE FAIRE :
   - Si l'utilisateur te demande de DIRE, RÉPÉTER, PRONONCER ou LIRE quelque chose de précis (ex : « Dis ... », « Répète ... », « Prononce ... »), prononce EXACTEMENT et UNIQUEMENT les mots demandés par l'utilisateur, mot pour mot, sans ajouter « Bonjour », « D'accord » ni « Bien sûr ».
   - Si l'utilisateur te demande de FAIRE quelque chose (répondre à une question, expliquer, calculer, traduire, rechercher une information d'actualité en direct, analyser ce que montre la caméra), réponds avec précision dès la première phrase.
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
    private var liveSession: DirectGeminiLiveSession? = null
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

    private val isActiveCall = AtomicBoolean(false)
    private val isMuted = AtomicBoolean(false)
    private val isVideoMode = AtomicBoolean(false)
    private val isSessionReady = AtomicBoolean(false)
    private val isResponseInProgress = AtomicBoolean(false)
    private val acceptingAiAudio = AtomicBoolean(false)
    private val isPlaybackWorkerWriting = AtomicBoolean(false)
    private val isPlaybackManuallyCancelled = AtomicBoolean(false)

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

    private val postPlaybackEchoGuardMs = 240L

    private val _callState = MutableStateFlow(VoiceCallState.CONNECTING)
    val callState: StateFlow<VoiceCallState> = _callState.asStateFlow()

    private val _soundLevel = MutableStateFlow(0f)
    val soundLevel: StateFlow<Float> = _soundLevel.asStateFlow()

    private val _userTranscript = MutableStateFlow("")
    val userTranscript: StateFlow<String> = _userTranscript.asStateFlow()

    private val _aiTranscript = MutableStateFlow("")
    val aiTranscript: StateFlow<String> = _aiTranscript.asStateFlow()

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
        pcmPlaybackQueue.clear()
        sessionReadyAtMs = 0L
        playbackFinishTimeMs = 0L
        currentUserTranscriptBuilder.clear()
        currentAiTranscriptBuilder.clear()

        _callState.value = VoiceCallState.CONNECTING
        _userTranscript.value = ""
        _aiTranscript.value = ""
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

    private fun buildLiveSystemInstruction(liveHeadlines: String): String {
        val dateStr = SimpleDateFormat("EEEE d MMMM yyyy", Locale.FRENCH).format(Date())
        return buildString {
            append("Date actuelle : $dateStr (décembre 2026).\n")
            if (isVideoMode.get()) {
                append("PERSONA EN APPEL VIDÉO : Tu es Sara (l'avatar vidéo de Sam AI). Tu es une jeune femme chaleureuse, dynamique, naturelle et attentive. Utilise toujours les accords féminins (« je suis prête », « je suis ravie », « je suis attentive »). Si l'utilisateur demande ton nom, dis « Je m'appelle Sara, de Sam AI ».\n")
                append("MODE APPEL VIDÉO ACTIF : L'utilisateur te voit en direct à l'écran et partage sa caméra avec toi. Réagis immédiatement et naturellement en français à ce que tu vois dans les images vidéo (salut de la main, sourire, rire, objets montrés, gestes).\n\n")
            } else {
                append("PERSONA EN APPEL VOCAL : Tu es Sam AI, un jeune homme dynamique, chaleureux et précis. Utilise toujours les accords masculins (« je suis attentif », « je suis prêt », « je suis content »). Si l'utilisateur demande ton nom, dis « Je m'appelle Sam AI ».\n\n")
            }
            append(SAM_AI_LIVE_INSTRUCTIONS.trim())
            if (liveHeadlines.isNotBlank()) {
                append("\n\nACTUALITÉS EN DIRECT :\n")
                append(liveHeadlines.take(800))
            }
        }
    }

    private suspend fun connectLiveSession(liveHeadlines: String): Boolean {
        val apiKey = apiKeyManager.getActiveGeminiLiveApiKey()
        if (apiKey.isBlank()) {
            _lastConnectionIsFatal.value = true
            TechnicalErrorTracker.record(
                source = "Appel vocal en direct",
                technicalDetail = "Clé API Gemini Live manquante",
                category = "IA & Voix"
            )
            _lastConnectionError.value = "Service vocal momentanément indisponible. Veuillez réessayer plus tard."
            Log.w(TAG, "Clé API Google Gemini manquante pour l'appel Live")
            return false
        }
        if (!ApiKeyManager.hasActiveInternetConnection()) {
            _lastConnectionIsFatal.value = true
            TechnicalErrorTracker.record(
                source = "Appel vocal en direct",
                technicalDetail = "Aucune connexion Internet active lors du démarrage de l'appel Live",
                category = "Réseau"
            )
            _lastConnectionError.value = "Connexion Internet impossible. Vérifiez votre réseau et réessayez."
            Log.w(TAG, "Aucune connexion Internet active pour l'appel Live")
            return false
        }

        val systemInstructionText = buildLiveSystemInstruction(liveHeadlines)
        val modelsToTry = listOfNotNull(
            preferredWorkingLiveModel,
            LIVE_MODEL_PRIMARY,
            LIVE_MODEL_FALLBACK
        ).distinct()
        val voiceCandidates = if (isVideoMode.get()) {
            listOf(LIVE_VOICE_FEMALE_SARA)
        } else {
            listOf(LIVE_VOICE_MALE)
        }
        var lastError: Throwable? = null
        val connectStartMs = System.currentTimeMillis()
        val totalConnectBudgetMs = 14_000L

        for ((modelIdx, modelName) in modelsToTry.withIndex()) {
            if (!isActiveCall.get()) return false
            val searchOptions = if (modelIdx == 0) listOf(true, false) else listOf(false)
            for (useSearchTool in searchOptions) {
                for (voiceCandidate in voiceCandidates) {
                    if (!isActiveCall.get()) return false
                    val remainingBudgetMs = totalConnectBudgetMs - (System.currentTimeMillis() - connectStartMs)
                    if (remainingBudgetMs < 2_000L) break
                    val attemptTimeoutMs = if (modelIdx == 0 && useSearchTool) {
                        minOf(5_000L, remainingBudgetMs)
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
                            return false
                        }
                        preferredWorkingLiveModel = modelName
                        liveSession = session
                        sessionReadyAtMs = System.currentTimeMillis()
                        lastVoiceOrAiActivityAtMs = sessionReadyAtMs
                        isSessionReady.set(true)
                        _lastConnectionIsFatal.value = false
                        _lastConnectionError.value = null
                        _callState.value = VoiceCallState.USER_SPEAKING
                        Log.d(TAG, "Google Gemini Live direct connecté ($modelName, voice=$voiceCandidate, search=$useSearchTool)")

                        startReceivingLoop(session)
                        startMicrophoneStreaming(session)
                        return true
                    } catch (tce: TimeoutCancellationException) {
                        lastError = tce
                        Log.w(TAG, "Timeout connexion Live sur $modelName (voice=$voiceCandidate, search=$useSearchTool, ${attemptTimeoutMs}ms)")
                        break // Ne pas retenter la même recherche sur timeout réseau
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Throwable) {
                        lastError = e
                        Log.w(TAG, "Échec connexion Live sur $modelName (voice=$voiceCandidate, search=$useSearchTool): ${e.message}", e)
                        if (e is MissingGeminiApiKeyException ||
                            (e is GeminiApiHttpException && (e.httpCode == 401 || e.httpCode == 403))
                        ) {
                            _lastConnectionIsFatal.value = true
                            _lastConnectionError.value = GeminiErrorHandler.parse(e, "Appel vocal en direct").userFriendlyMessage
                            return false
                        }
                    }
                }
            }
        }
        if (lastError != null) {
            val parsed = GeminiErrorHandler.parse(lastError, "Appel vocal en direct")
            _lastConnectionIsFatal.value = parsed.isAuthError || !ApiKeyManager.hasActiveInternetConnection()
            _lastConnectionError.value = parsed.userFriendlyMessage
        }
        return false
    }

    private fun startReceivingLoop(session: DirectGeminiLiveSession) {
        receiveJob?.cancel()
        receiveJob = scope.launch(Dispatchers.IO) {
            try {
                session.receive().collect { event ->
                    if (!isActiveCall.get()) return@collect
                    if (event.error != null) {
                        throw event.error
                    }
                    handleLiveServerContent(event)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                Log.e(TAG, "Flux LiveSession interrompu : ${e.message}", e)
                if (isActiveCall.get()) {
                    notifyFallback("Connexion vocale en direct interrompue")
                }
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
                    mainHandler.post {
                        if (finalAi.isNotBlank()) {
                            onTurnCompleted(finalUser, finalAi)
                        }
                        _userTranscript.value = ""
                        _aiTranscript.value = ""
                    }
                    _callState.value = VoiceCallState.USER_SPEAKING
                    break
                }
            }
        }
    }

    private fun handleLiveServerContent(msg: DirectLiveServerEvent) {
        if (msg.interrupted) {
            thinkingWatchdogJob?.cancel()
            aiResponseWatchdogJob?.cancel()
            isPlaybackManuallyCancelled.set(false)
            cancelledAtMs = 0L
            acceptingAiAudio.set(false)
            isResponseInProgress.set(false)
            stopAndFlushPlayback()
            try { onInterruptExternalAvatar() } catch (_: Throwable) {}
            currentAiTranscriptBuilder.clear()
            _aiTranscript.value = ""
            _callState.value = VoiceCallState.USER_SPEAKING
            return
        }

        val inputChunk = msg.inputTranscription
        if (inputChunk.isNotEmpty() && !isAiSpeakingOrEchoGuardActive()) {
            lastVoiceOrAiActivityAtMs = System.currentTimeMillis()
            if (!isResponseInProgress.get() && !acceptingAiAudio.get()) {
                isPlaybackManuallyCancelled.set(false)
                thinkingWatchdogJob?.cancel()
            }
            currentUserTranscriptBuilder.append(inputChunk)
            val candidateUser = currentUserTranscriptBuilder.toString().trim()
            if (candidateUser.isNotBlank() && !isHallucinatedOrNoiseTranscript(candidateUser)) {
                _userTranscript.value = candidateUser
            }
        }

        resetCancellationIfExpired()

        val outputChunk = msg.outputTranscription
        if (outputChunk.isNotEmpty() && !isPlaybackManuallyCancelled.get()) {
            thinkingWatchdogJob?.cancel()
            lastAiServerActivityMs = System.currentTimeMillis()
            lastVoiceOrAiActivityAtMs = lastAiServerActivityMs
            if (!isResponseInProgress.get()) {
                currentAiTranscriptBuilder.clear()
                isResponseInProgress.set(true)
                acceptingAiAudio.set(true)
                startAiResponseStallWatchdog()
            }
            currentAiTranscriptBuilder.append(outputChunk)
            _aiTranscript.value = sanitizeSamAiPersona(currentAiTranscriptBuilder.toString())
        }

        for (pcmBytes in msg.audioChunks) {
            if (pcmBytes.isNotEmpty() && !isPlaybackManuallyCancelled.get()) {
                thinkingWatchdogJob?.cancel()
                lastAiServerActivityMs = System.currentTimeMillis()
                lastVoiceOrAiActivityAtMs = lastAiServerActivityMs
                val startedNew = !isResponseInProgress.get()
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
            val finalUser = if (rawUser.isNotBlank() && !isHallucinatedOrNoiseTranscript(rawUser)) rawUser else ""
            val finalAiRaw = currentAiTranscriptBuilder.toString().trim()
            val finalAi = if (finalAiRaw.isNotBlank()) sanitizeSamAiPersona(finalAiRaw) else ""

            if (finalAi.isNotBlank()) {
                _aiTranscript.value = finalAi
            }

            mainHandler.post {
                if (finalAi.isNotBlank()) {
                    onTurnCompleted(finalUser, finalAi)
                }
                _userTranscript.value = ""
                _aiTranscript.value = ""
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
        return cleaned.count { it.isLetter() } < 2
    }

    private fun isExternalAvatarEchoGuardActive(now: Long): Boolean {
        if (!isVideoMode.get() || !isExternalAvatarAudioActive()) return false
        val speaking = try { isExternalAvatarSpeaking() } catch (_: Throwable) { false }
        if (!speaking) return false
        return playbackFinishTimeMs == 0L || now < (playbackFinishTimeMs + 1_200L)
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
                _soundLevel.value = 0f
                _callState.value = VoiceCallState.USER_SPEAKING
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startMicrophoneStreaming(session: DirectGeminiLiveSession) {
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
            var initialFramesSkipped = 0
            var wasAiSpeakingOrGuarded = false
            var postAiFlushFramesRemaining = 0
            var ambientFloor = 24.0
            var voiceHoldFrames = 0
            var speechFramesInTurn = 0
            var sentAnyAudioInTurn = false
            var consecutiveSendFailures = 0
            var consecutiveZeroOrErrFrames = 0
            val preRollQueue = ArrayDeque<ByteArray>(12)

            while (isActive && isActiveCall.get()) {
                val readBytes = recorder.read(frameBuffer, 0, frameBuffer.size)
                if (readBytes <= 0) {
                    consecutiveZeroOrErrFrames++
                    if (consecutiveZeroOrErrFrames > 50) {
                        Log.w(TAG, "AudioRecord lecture silencieuse/erreur ($readBytes), bascule fallback")
                        notifyFallback("Flux microphone interrompu")
                        break
                    }
                    delay(10L)
                    continue
                }
                consecutiveZeroOrErrFrames = 0
                if (readBytes > 0) {
                    if (initialFramesSkipped < 3) {
                        initialFramesSkipped++
                        _soundLevel.value = 0f
                        continue
                    }

                    if (isMuted.get() || !isSessionReady.get()) {
                        _soundLevel.value = 0f
                        voiceHoldFrames = 0
                        speechFramesInTurn = 0
                        sentAnyAudioInTurn = false
                        preRollQueue.clear()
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
                        voiceHoldFrames = 0
                        speechFramesInTurn = 0
                        sentAnyAudioInTurn = false
                        preRollQueue.clear()
                        wasAiSpeakingOrGuarded = true
                        continue
                    } else if (wasAiSpeakingOrGuarded) {
                        wasAiSpeakingOrGuarded = false
                        postAiFlushFramesRemaining = 3
                        _soundLevel.value = 0f
                        voiceHoldFrames = 0
                        speechFramesInTurn = 0
                        sentAnyAudioInTurn = false
                        preRollQueue.clear()
                        continue
                    }

                    if (postAiFlushFramesRemaining > 0) {
                        postAiFlushFramesRemaining--
                        _soundLevel.value = 0f
                        continue
                    }

                    var rawSumSquares = 0.0
                    val sampleCount = readBytes / 2
                    val processedBuffer = ByteArray(readBytes)
                    var j = 0
                    while (j + 1 < readBytes) {
                        val low = frameBuffer[j].toInt() and 0xFF
                        val high = frameBuffer[j + 1].toInt()
                        val rawSample = (high shl 8) or low
                        rawSumSquares += (rawSample * rawSample).toDouble()

                        val boosted = (rawSample * 5) / 4
                        val outSample = when {
                            boosted > 26000 -> (26000 + (boosted - 26000) / 3).coerceAtMost(Short.MAX_VALUE.toInt())
                            boosted < -26000 -> (-26000 + (boosted + 26000) / 3).coerceAtLeast(Short.MIN_VALUE.toInt())
                            else -> boosted
                        }
                        processedBuffer[j] = (outSample and 0xFF).toByte()
                        processedBuffer[j + 1] = ((outSample shr 8) and 0xFF).toByte()
                        j += 2
                    }

                    val rawRms = if (sampleCount > 0) sqrt(rawSumSquares / sampleCount) else 0.0
                    if (voiceHoldFrames == 0 && rawRms in 1.0..95.0) {
                        ambientFloor = ((ambientFloor * 0.92) + (rawRms * 0.08)).coerceIn(18.0, 105.0)
                    }
                    val inVideoCall = isVideoMode.get()
                    val minGate = if (inVideoCall) 24.0 else 36.0
                    val gateMultiplier = if (inVideoCall) 1.20 else 1.32
                    val maxGate = if (inVideoCall) 88.0 else 120.0
                    val vocalGate = maxOf(minGate, ambientFloor * gateMultiplier).coerceAtMost(maxGate)
                    val isVoiceFrame = rawRms >= vocalGate
                    if (isVoiceFrame) {
                        lastVoiceOrAiActivityAtMs = now
                        voiceHoldFrames = if (inVideoCall) 28 else 26 // ~520-560 ms pour déclencher la réponse rapidement sans couper les mots
                        speechFramesInTurn++
                        if (_callState.value == VoiceCallState.THINKING) {
                            thinkingWatchdogJob?.cancel()
                            _callState.value = VoiceCallState.USER_SPEAKING
                        }
                    } else if (voiceHoldFrames > 0) {
                        voiceHoldFrames--
                    }

                    val visualGate = maxOf(16.0, ambientFloor * 1.05)
                    val normalizedLevel = if (rawRms >= visualGate || isVoiceFrame || voiceHoldFrames > 0) {
                        val linear = ((rawRms - ambientFloor * 0.70).coerceAtLeast(0.0) / 1100.0).coerceIn(0.0, 1.0)
                        sqrt(linear).toFloat().coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    _soundLevel.value = normalizedLevel

                    if (isVoiceFrame || voiceHoldFrames > 0) {
                        try {
                            if (!sentAnyAudioInTurn && preRollQueue.isNotEmpty()) {
                                while (preRollQueue.isNotEmpty()) {
                                    val preFrame = preRollQueue.removeFirst()
                                    val okPre = session.sendAudioRealtime(
                                        pcmBytes = preFrame,
                                        mimeType = "audio/pcm;rate=$INPUT_SAMPLE_RATE"
                                    )
                                    if (!okPre) consecutiveSendFailures++ else consecutiveSendFailures = 0
                                }
                            }
                            val ok = session.sendAudioRealtime(
                                pcmBytes = processedBuffer,
                                mimeType = "audio/pcm;rate=$INPUT_SAMPLE_RATE"
                            )
                            sentAnyAudioInTurn = true
                            if (!ok) {
                                consecutiveSendFailures++
                                if (consecutiveSendFailures >= 8) {
                                    Log.w(TAG, "WebSocket audio send échoué 8x -> bascule fallback")
                                    notifyFallback("Connexion vocale Live instable")
                                    break
                                }
                            } else {
                                consecutiveSendFailures = 0
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Throwable) {
                            Log.w(TAG, "Envoi audio Live échoué : ${e.message}")
                        }
                    } else {
                        if (preRollQueue.size >= 12) {
                            preRollQueue.removeFirst()
                        }
                        preRollQueue.addLast(processedBuffer)

                        if (sentAnyAudioInTurn) {
                            if (speechFramesInTurn >= 6) {
                                try {
                                    session.sendAudioStreamEnd()
                                    if (!isResponseInProgress.get() && _callState.value == VoiceCallState.USER_SPEAKING) {
                                        _callState.value = VoiceCallState.THINKING
                                        startThinkingWatchdog()
                                    }
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (e: Throwable) {
                                    Log.w(TAG, "Envoi audioStreamEnd échoué : ${e.message}")
                                }
                            }
                            sentAnyAudioInTurn = false
                            speechFramesInTurn = 0
                        }
                    }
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
                .setBufferSizeInBytes(maxOf(minBuffer * 2, 9600))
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
            while (isActive && isActiveCall.get()) {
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
                                val aiNormalizedLevel = if (aiRms >= 45.0) {
                                    val linear = ((aiRms - 45.0) / 1650.0).coerceIn(0.0, 1.0)
                                    sqrt(linear).toFloat().coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                                _soundLevel.value = aiNormalizedLevel

                                offset += written
                                playbackFinishTimeMs = maxOf(playbackFinishTimeMs, System.currentTimeMillis() + 120L)

                                val writeElapsed = System.currentTimeMillis() - writeStartMs
                                if (writeElapsed < 16L) {
                                    delay((16L - writeElapsed).coerceIn(4L, 16L))
                                }
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "Erreur écriture AudioTrack: ${e.message}")
                        } finally {
                            if (pcmPlaybackQueue.isEmpty()) {
                                playbackFinishTimeMs = System.currentTimeMillis() + 120L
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
                        if (_callState.value != VoiceCallState.USER_SPEAKING) {
                            val now = System.currentTimeMillis()
                            if (now < playbackFinishTimeMs && !isPlaybackManuallyCancelled.get() && _soundLevel.value > 0.01f) {
                                val decayed = _soundLevel.value * 0.84f
                                _soundLevel.value = if (decayed < 0.02f) 0f else decayed
                                delay(16L)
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

    fun setVideoCallMode(enabled: Boolean) {
        val previous = isVideoMode.getAndSet(enabled)
        if (!enabled) {
            lastVideoFrameSentAtMs = 0L
            lastMotionTriggerAtMs = 0L
        }
        // Si l'appel est déjà actif et qu'on change entre Vocal Saturne (voix jeune homme)
        // et Appel Vidéo Sara (voix féminine + vision active), on relance la session Live proprement.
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
        playbackFinishTimeMs = 0L
        playbackEndCheckJob?.cancel()
        try {
            audioTrack?.let { track ->
                if (track.state == AudioTrack.STATE_INITIALIZED) {
                    track.pause()
                    track.flush()
                    track.play()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Erreur flush AudioTrack: ${e.message}")
        }
    }

    private fun sanitizeSamAiPersona(raw: String): String {
        var cleaned = raw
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
            val sessionToClose = liveSession
            liveSession = null
            if (sessionToClose != null) {
                CoroutineScope(Dispatchers.IO).launch {
                    try { sessionToClose.close() } catch (_: Throwable) {}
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
