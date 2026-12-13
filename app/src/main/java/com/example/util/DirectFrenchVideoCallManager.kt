package com.example.util

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.data.local.ApiKeyManager
import com.example.data.remote.DirectContentInput
import com.example.data.remote.DirectPartInput
import com.example.data.remote.GeminiApiHttpException
import com.example.data.remote.GoogleGeminiDirectClient
import com.example.data.remote.LiveNewsFeedService
import com.example.data.remote.MissingGeminiApiKeyException
import com.example.data.repository.AiRepository
import com.example.ui.components.VoiceCallState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.sqrt

/**
 * Gestionnaire direct et silencieux pour l'appel vidéo avec Sara :
 * - Capture continue via AudioRecord PCM 16 kHz mono avec AEC + NoiseSuppressor (zéro bip SpeechRecognizer).
 * - Verrouillage strict du micro pendant la réflexion et la parole de Sara (zéro écho / retour de voix).
 * - Compréhension multimodale directe en 1 seul appel streaming (audio WAV + image caméra -> Gemini -> TTS Aoede fr-FR -> Simli).
 */
class DirectFrenchVideoCallManager(
    private val context: Context,
    private val ttsManager: TtsManager,
    private val simliManager: SimliVideoAvatarManager,
    private val onTurnCompleted: (userText: String, aiText: String) -> Unit = { _, _ -> },
    private val onErrorNotice: (String) -> Unit = {},
    private val onControlSignalDetected: (userText: String, aiRawText: String) -> Unit = { _, _ -> }
) {
    companion object {
        private const val TAG = "DirectFrenchVideoCall"
        private const val SAMPLE_RATE = 16000
        private const val FRAME_BYTES = 640 // 20 ms à 16 kHz mono 16-bit
        private const val PRE_ROLL_FRAMES = 12 // 240 ms avant la détection pour capter le tout début des mots
        private const val END_HOLD_FRAMES = 22 // ~440 ms de silence sans couper les pauses naturelles
        private const val MIN_VOICED_FRAMES = 5 // ~100 ms minimum pour les mots courts ("Oui", "Non", "Dis")
        private const val MIN_TURN_PCM_BYTES = 4_000 // 125 ms
        private const val MAX_TURN_PCM_BYTES = 320_000 // 10 s max
        private const val CAMERA_FRAME_FRESH_MS = 4_500L
        private const val FIRST_TOKEN_TIMEOUT_MS = 5_000L
        private const val POST_SPEECH_ECHO_GUARD_MS = 260L

        @Volatile
        private var preferredWorkingModel: String? = null
        private val unavailableModels = ConcurrentHashMap.newKeySet<String>()
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager by lazy {
        appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var recordingJob: Job? = null
    private var activeTurnJob: Job? = null
    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null

    private val isActiveCall = AtomicBoolean(false)
    private val isVideoMode = AtomicBoolean(true)
    private val useMaleFallbackAvatar = AtomicBoolean(false)
    private val isMuted = AtomicBoolean(false)
    private val forceCommitTurn = AtomicBoolean(false)
    private val turnGeneration = AtomicLong(0L)
    private val latestCameraFrame = AtomicReference<Pair<Long, ByteArray>?>(null)

    @Volatile
    private var playbackEndGuardUntilMs: Long = 0L

    private val _callState = MutableStateFlow(VoiceCallState.USER_SPEAKING)
    val callState: StateFlow<VoiceCallState> = _callState.asStateFlow()

    private val _soundLevel = MutableStateFlow(0f)
    val soundLevel: StateFlow<Float> = _soundLevel.asStateFlow()

    private val _userTranscript = MutableStateFlow("")
    val userTranscript: StateFlow<String> = _userTranscript.asStateFlow()

    private val _aiTranscript = MutableStateFlow("")
    val aiTranscript: StateFlow<String> = _aiTranscript.asStateFlow()

    fun startCall(videoMode: Boolean = true) {
        if (isActiveCall.getAndSet(true)) return
        isVideoMode.set(videoMode)
        if (!videoMode) {
            latestCameraFrame.set(null)
        }
        TtsManager.stopAllActiveTts()
        SpeechRecognitionManager.pauseAllActiveRecognizersForTts()
        isMuted.set(false)
        forceCommitTurn.set(false)
        playbackEndGuardUntilMs = 0L
        _userTranscript.value = ""
        _aiTranscript.value = ""
        _soundLevel.value = 0f
        _callState.value = VoiceCallState.USER_SPEAKING
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        try {
            audioManager?.let { am ->
                if (am.mode == AudioManager.MODE_IN_COMMUNICATION) {
                    am.mode = AudioManager.MODE_NORMAL
                }
                ensureSpeakerphoneIfNoHeadset(am)
            }
        } catch (_: Throwable) {}

        startSilentAudioLoop()
    }

    fun stopCall() {
        if (!isActiveCall.getAndSet(false) && recordingJob == null && activeTurnJob == null) return
        turnGeneration.incrementAndGet()
        forceCommitTurn.set(false)
        activeTurnJob?.cancel()
        activeTurnJob = null
        recordingJob?.cancel()
        recordingJob = null
        releaseAudioRecorder()
        ttsManager.stop()
        if (isVideoMode.get()) {
            simliManager.skipPendingAudio()
        }
        _soundLevel.value = 0f
        _userTranscript.value = ""
        _aiTranscript.value = ""
        _callState.value = VoiceCallState.USER_SPEAKING
        try {
            scope.cancel()
        } catch (_: Throwable) {}
    }

    fun setMaleFallbackAvatar(enabled: Boolean) {
        useMaleFallbackAvatar.set(enabled)
    }

    fun setMuted(muted: Boolean) {
        isMuted.set(muted)
        if (muted) {
            _soundLevel.value = 0f
        }
    }

    fun updateCameraFrame(jpegBytes: ByteArray) {
        if (isVideoMode.get() && jpegBytes.isNotEmpty()) {
            latestCameraFrame.set(System.currentTimeMillis() to jpegBytes)
        }
    }

    fun commitUserSpeechNow() {
        if (isActiveCall.get() && _callState.value == VoiceCallState.USER_SPEAKING) {
            forceCommitTurn.set(true)
        }
    }

    fun interruptAiSpeech() {
        if (!isActiveCall.get()) return
        turnGeneration.incrementAndGet()
        activeTurnJob?.cancel()
        activeTurnJob = null
        ttsManager.stop()
        if (isVideoMode.get()) {
            simliManager.skipPendingAudio()
        }
        playbackEndGuardUntilMs = System.currentTimeMillis() + 220L
        _aiTranscript.value = ""
        _userTranscript.value = ""
        _soundLevel.value = 0f
        _callState.value = VoiceCallState.USER_SPEAKING
    }

    fun sendTypedPromptDuringCall(questionText: String) {
        val clean = questionText.trim()
        if (clean.isBlank() || !isActiveCall.get()) return
        interruptAiSpeech()
        val gen = turnGeneration.incrementAndGet()
        _userTranscript.value = clean
        _aiTranscript.value = ""
        _callState.value = VoiceCallState.THINKING
        val frame = getFreshCameraFrame()
        activeTurnJob = scope.launch {
            processUserTurn(
                gen = gen,
                wavBytes = null,
                typedQuestion = clean,
                cameraJpeg = frame
            )
        }
    }

    private fun getFreshCameraFrame(): ByteArray? {
        if (!isVideoMode.get()) return null
        val entry = latestCameraFrame.get() ?: return null
        val ageMs = System.currentTimeMillis() - entry.first
        return if (ageMs <= CAMERA_FRAME_FRESH_MS) entry.second else null
    }

    private fun isMicLockedForOutput(now: Long): Boolean {
        if (isMuted.get()) return true
        val state = _callState.value
        if (state == VoiceCallState.THINKING || state == VoiceCallState.SAM_SPEAKING) return true
        if (ttsManager.isSpeaking()) return true
        if (TtsManager.isAnyTtsSpeakingOrCoolingDown(POST_SPEECH_ECHO_GUARD_MS)) return true
        if (isVideoMode.get() && simliManager.isAvatarSpeaking.value) return true
        return playbackEndGuardUntilMs > 0L && now < playbackEndGuardUntilMs
    }

    @SuppressLint("MissingPermission")
    private fun startSilentAudioLoop() {
        recordingJob?.cancel()
        recordingJob = scope.launch(Dispatchers.IO) {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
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
                        SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        minBuf * 2
                    )
                    if (rec.state == AudioRecord.STATE_INITIALIZED) rec else {
                        rec.release()
                        null
                    }
                } catch (_: Throwable) {
                    null
                }
            }

            if (recorder == null) {
                Log.e(TAG, "AudioRecord 16 kHz indisponible")
                mainHandler.post {
                    onErrorNotice("Microphone indisponible pour l'appel vidéo.")
                }
                return@launch
            }

            audioRecord = recorder
            try {
                if (AcousticEchoCanceler.isAvailable()) {
                    echoCanceler = AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true }
                }
            } catch (_: Throwable) {}
            try {
                if (NoiseSuppressor.isAvailable()) {
                    noiseSuppressor = NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
                }
            } catch (_: Throwable) {}

            try {
                recorder.startRecording()
            } catch (t: Throwable) {
                Log.e(TAG, "Erreur startRecording: ${t.message}")
                mainHandler.post {
                    onErrorNotice("Impossible de démarrer le microphone.")
                }
                releaseAudioRecorder()
                return@launch
            }

            val frameBuf = ByteArray(FRAME_BYTES)
            val preRoll = ArrayDeque<ByteArray>(PRE_ROLL_FRAMES + 2)
            val turnBuffer = ByteArrayOutputStream(64_000)
            var ambientFloor = 18.0
            var initialSkip = 0
            var wasLocked = false
            var postLockFlush = 0
            var voiceHoldFrames = 0
            var speechFramesInTurn = 0
            var capturingTurn = false
            var zeroErrFrames = 0

            try {
                while (isActive && isActiveCall.get()) {
                    val readBytes = recorder.read(frameBuf, 0, frameBuf.size)
                    if (readBytes <= 0) {
                        zeroErrFrames++
                        if (zeroErrFrames > 60) {
                            mainHandler.post { onErrorNotice("Flux microphone interrompu.") }
                            break
                        }
                        delay(10L)
                        continue
                    }
                    zeroErrFrames = 0

                    if (initialSkip < 3) {
                        initialSkip++
                        continue
                    }

                    val now = System.currentTimeMillis()
                    if (isMicLockedForOutput(now)) {
                        if (_callState.value == VoiceCallState.SAM_SPEAKING) {
                            _soundLevel.value = ttsManager.ttsSoundLevel.value
                        } else {
                            _soundLevel.value = 0f
                        }
                        preRoll.clear()
                        turnBuffer.reset()
                        voiceHoldFrames = 0
                        speechFramesInTurn = 0
                        capturingTurn = false
                        forceCommitTurn.set(false)
                        wasLocked = true
                        continue
                    } else if (wasLocked) {
                        wasLocked = false
                        postLockFlush = 3
                        preRoll.clear()
                        turnBuffer.reset()
                        voiceHoldFrames = 0
                        speechFramesInTurn = 0
                        capturingTurn = false
                        _soundLevel.value = 0f
                        continue
                    }

                    if (postLockFlush > 0) {
                        postLockFlush--
                        _soundLevel.value = 0f
                        continue
                    }

                    var sumSq = 0.0
                    val samples = readBytes / 2
                    var i = 0
                    while (i + 1 < readBytes) {
                        val low = frameBuf[i].toInt() and 0xFF
                        val high = frameBuf[i + 1].toInt()
                        val s = (high shl 8) or low
                        sumSq += (s * s).toDouble()
                        i += 2
                    }
                    val rms = if (samples > 0) sqrt(sumSq / samples) else 0.0
                    if (!capturingTurn && rms in 1.0..60.0) {
                        ambientFloor = (ambientFloor * 0.90 + rms * 0.10).coerceIn(12.0, 56.0)
                    }

                    val vocalGate = maxOf(20.0, ambientFloor * 1.18).coerceAtMost(72.0)
                    val isVoice = rms >= vocalGate

                    if (isVoice) {
                        voiceHoldFrames = END_HOLD_FRAMES
                        speechFramesInTurn++
                        if (!capturingTurn) {
                            capturingTurn = true
                            turnBuffer.reset()
                            while (preRoll.isNotEmpty()) {
                                val pre = preRoll.removeFirst()
                                turnBuffer.write(pre)
                            }
                        }
                    } else if (voiceHoldFrames > 0) {
                        voiceHoldFrames--
                    }

                    val visualGate = maxOf(14.0, ambientFloor * 1.05)
                    _soundLevel.value = if (rms >= visualGate || isVoice || voiceHoldFrames > 0) {
                        val linear = ((rms - ambientFloor * 0.70).coerceAtLeast(0.0) / 1000.0).coerceIn(0.0, 1.0)
                        sqrt(linear).toFloat().coerceIn(0f, 1f)
                    } else {
                        0f
                    }

                    val frameCopy = frameBuf.copyOfRange(0, readBytes)
                    if (capturingTurn) {
                        if (turnBuffer.size() < MAX_TURN_PCM_BYTES) {
                            turnBuffer.write(frameCopy)
                        }

                        val reachedEnd = (!isVoice && voiceHoldFrames == 0) ||
                            turnBuffer.size() >= MAX_TURN_PCM_BYTES ||
                            forceCommitTurn.getAndSet(false)

                        if (reachedEnd) {
                            val pcmBytes = turnBuffer.toByteArray()
                            val validSpeech = speechFramesInTurn >= MIN_VOICED_FRAMES && pcmBytes.size >= MIN_TURN_PCM_BYTES
                            turnBuffer.reset()
                            preRoll.clear()
                            capturingTurn = false
                            voiceHoldFrames = 0
                            speechFramesInTurn = 0
                            _soundLevel.value = 0f

                            if (validSpeech && isActiveCall.get()) {
                                val gen = turnGeneration.incrementAndGet()
                                val wav = wrapPcm16MonoAsWav(pcmBytes, SAMPLE_RATE)
                                val camFrame = getFreshCameraFrame()
                                _userTranscript.value = ""
                                _aiTranscript.value = ""
                                _callState.value = VoiceCallState.THINKING
                                activeTurnJob?.cancel()
                                activeTurnJob = scope.launch {
                                    processUserTurn(
                                        gen = gen,
                                        wavBytes = wav,
                                        typedQuestion = null,
                                        cameraJpeg = camFrame
                                    )
                                }
                            }
                        }
                    } else {
                        if (preRoll.size >= PRE_ROLL_FRAMES) {
                            preRoll.removeFirst()
                        }
                        preRoll.addLast(frameCopy)
                    }
                }
            } finally {
                if (audioRecord === recorder) {
                    releaseAudioRecorder()
                }
            }
        }
    }

    private suspend fun processUserTurn(
        gen: Long,
        wavBytes: ByteArray?,
        typedQuestion: String?,
        cameraJpeg: ByteArray?
    ) {
        fun isStillValid(): Boolean = isActiveCall.get() && gen == turnGeneration.get()

        try {
            val apiKey = ApiKeyManager.resolveGeminiApiKey(appContext)
            if (apiKey.isBlank()) {
                mainHandler.post { onErrorNotice("Clé Gemini manquante.") }
                if (isStillValid()) _callState.value = VoiceCallState.USER_SPEAKING
                return
            }

            val videoModeActive = isVideoMode.get()
            val isSaraPersona = videoModeActive && !useMaleFallbackAvatar.get()
            val effectiveFrame = if (videoModeActive) cameraJpeg else null
            val dateStr = SimpleDateFormat("EEEE d MMMM yyyy", Locale.FRENCH).format(Date())
            val systemPrompt = buildString {
                if (isSaraPersona) {
                    append("Tu es Sara, une jeune femme chaleureuse, vive et naturelle de Sam AI (créé par Abdoul Mohamine Sawadogo, un jeune Burkinabè). Utilise toujours les accords féminins. Nous sommes le $dateStr (décembre 2026).\n")
                } else {
                    append("Tu es Sam AI, un jeune homme chaleureux, vif et naturel (créé par Abdoul Mohamine Sawadogo, un jeune Burkinabè). Utilise toujours les accords masculins. Nous sommes le $dateStr (décembre 2026).\n")
                }
                append("LANGUE OBLIGATOIRE ET EXCLUSIVE : FRANÇAIS UNIQUEMENT (fr-FR).\n")
                append("- INTERDICTION ABSOLUE de détecter, transcrire ou écrire dans une autre langue (aucun anglais, arabe, espagnol, chinois ou autre).\n")
                append("- Comprends parfaitement l'audio en français (y compris accents africains et burkinabè). Si l'audio n'est pas en français intelligible (bruit ou langue étrangère), réponds exactement : [SILENCE]\n")
                if (effectiveFrame != null) {
                    append("- Une image de la caméra en direct est jointe : observe-la attentivement. Lis le texte montré exclusivement en français avec tous les accents (é, è, ê, à, ç, ô, î, œ) sans confondre les mots français avec l'anglais. Si l'utilisateur salue ou montre quelque chose, réagis naturellement.\n")
                }
                append("- Si l'utilisateur dit 'Dis ...', 'Répète ...' ou 'Prononce ...', écris uniquement et mot pour mot ce qui est demandé.\n")
                append("- Réponds en 1 à 3 phrases courtes, naturelles, prêtes à être dites à voix haute (sans markdown, sans astérisques, sans puces).\n")
                append(VoiceCallControlAndModeration.LIVE_CONTROL_AND_MODERATION_INSTRUCTIONS.trim())
                append("\n")
                if (wavBytes != null) {
                    append("- FORMAT STRICT OBLIGATOIRE :\n")
                    append("  1) Si l'audio ne contient aucune parole française intelligible (bruit, souffle, toux, écho), réponds exactement : [SILENCE]\n")
                    append("  2) Sinon réponds exactement sur 2 lignes :\n")
                    append("     [Q] <transcription exacte en français uniquement de ce que l'utilisateur a dit>\n")
                    append("     [R] <ta réponse vocale directe en français uniquement>\n")
                    append("  3) Si la question exige une info d'actualité en direct (météo, sport, politique, événements récents), écris :\n")
                    append("     [Q] <transcription exacte en français uniquement>\n")
                    append("     [R] [RECHERCHE_WEB] <requête courte en français>\n")
                }
            }

            val parts = mutableListOf<DirectPartInput>()
            if (effectiveFrame != null && effectiveFrame.isNotEmpty()) {
                parts.add(DirectPartInput(inlineDataBytes = effectiveFrame, inlineMimeType = "image/jpeg"))
            }
            if (wavBytes != null && wavBytes.isNotEmpty()) {
                parts.add(DirectPartInput(inlineDataBytes = wavBytes, inlineMimeType = "audio/wav"))
                parts.add(DirectPartInput(text = "Écoute la voix française dans l'audio (et regarde l'image si utile) et réponds selon le format demandé."))
            } else if (!typedQuestion.isNullOrBlank()) {
                parts.add(DirectPartInput(text = typedQuestion))
            } else {
                if (isStillValid()) _callState.value = VoiceCallState.USER_SPEAKING
                return
            }

            val contents = listOf(DirectContentInput(role = "user", parts = parts))
            val isMultimodalAudio = wavBytes != null
            val rawResponse = streamBestModelResponse(
                apiKey = apiKey,
                contents = contents,
                systemPrompt = systemPrompt,
                enableGoogleSearch = false,
                maxOutputTokens = 190,
                isStillValid = ::isStillValid
            ) { streamed ->
                if (!isStillValid()) return@streamBestModelResponse
                if (isMultimodalAudio) {
                    val (qDraft, rDraft) = parseStructuredTurn(streamed)
                    val qFrench = FrenchSpeechAndSubtitleHelper.sanitizeFrenchOnlyTranscript(qDraft)
                    if (qFrench.isNotBlank()) _userTranscript.value = qFrench
                    if (rDraft.isNotBlank() && !rDraft.startsWith("[RECHERCHE_WEB]", ignoreCase = true) && !rDraft.contains("[SILENCE]", ignoreCase = true)) {
                        _aiTranscript.value = cleanSpokenReply(rDraft)
                    }
                } else {
                    _aiTranscript.value = cleanSpokenReply(streamed)
                }
            }

            if (!isStillValid()) return
            if (rawResponse.isBlank() || rawResponse.trim().startsWith("[SILENCE]", ignoreCase = true)) {
                _userTranscript.value = ""
                _aiTranscript.value = ""
                _callState.value = VoiceCallState.USER_SPEAKING
                return
            }

            var finalQuestion: String
            var finalReply: String
            if (isMultimodalAudio) {
                val (parsedQ, parsedR) = parseStructuredTurn(rawResponse)
                finalQuestion = FrenchSpeechAndSubtitleHelper.sanitizeFrenchOnlyTranscript(parsedQ)
                finalReply = parsedR.trim()
                if (parsedQ.isNotBlank() && finalQuestion.isBlank() && finalReply.isBlank()) {
                    _userTranscript.value = ""
                    _aiTranscript.value = ""
                    _callState.value = VoiceCallState.USER_SPEAKING
                    return
                }
            } else {
                finalQuestion = typedQuestion.orEmpty().trim()
                finalReply = rawResponse.trim()
            }

            if (finalReply.startsWith("[RECHERCHE_WEB]", ignoreCase = true)) {
                val query = finalReply.removePrefix("[RECHERCHE_WEB]").trim().ifBlank { finalQuestion }
                val cachedContext = LiveNewsFeedService.getInstantCachedSummary(query)
                val searchParts = mutableListOf<DirectPartInput>()
                if (effectiveFrame != null && effectiveFrame.isNotEmpty()) {
                    searchParts.add(DirectPartInput(inlineDataBytes = effectiveFrame, inlineMimeType = "image/jpeg"))
                }
                searchParts.add(
                    DirectPartInput(
                        text = buildString {
                            if (cachedContext.isNotBlank()) {
                                append("Contexte actualités récentes :\n$cachedContext\n\n")
                            }
                            append(finalQuestion.ifBlank { query })
                        }
                    )
                )
                val speakerPersona = if (videoModeActive && !useMaleFallbackAvatar.get()) "Sara de Sam AI" else "Sam AI"
                val searchReply = streamBestModelResponse(
                    apiKey = apiKey,
                    contents = listOf(DirectContentInput(role = "user", parts = searchParts)),
                    systemPrompt = "Tu es $speakerPersona (décembre 2026). Réponds uniquement en français parlé, en 1 à 3 phrases claires et directes sans markdown.",
                    enableGoogleSearch = true,
                    maxOutputTokens = 190,
                    isStillValid = ::isStillValid
                ) { streamed ->
                    if (isStillValid()) {
                        _aiTranscript.value = cleanSpokenReply(streamed)
                    }
                }
                if (!isStillValid()) return
                finalReply = searchReply.ifBlank { "Je n'ai pas pu vérifier cette information pour le moment." }
            }

            val rawReplyForControl = finalReply
            val cleanReply = cleanSpokenReply(finalReply)
            if (cleanReply.isBlank()) {
                if (finalQuestion.isNotBlank() || rawReplyForControl.isNotBlank()) {
                    mainHandler.post { onControlSignalDetected(finalQuestion, rawReplyForControl) }
                }
                _userTranscript.value = ""
                _aiTranscript.value = ""
                _callState.value = VoiceCallState.USER_SPEAKING
                return
            }

            _userTranscript.value = finalQuestion
            _aiTranscript.value = cleanReply
            mainHandler.post { onControlSignalDetected(finalQuestion, rawReplyForControl) }
            speakReply(gen, finalQuestion, cleanReply, videoModeActive, ::isStillValid)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "Erreur tour appel : ${t.message}", t)
            if (isStillValid()) {
                val friendly = UserErrorSanitizer.sanitizeAndRecord(
                    source = if (isVideoMode.get()) "Appel vidéo Sara" else "Appel vocal Saturne",
                    throwable = t,
                    fallback = "Réponse momentanément indisponible."
                )
                mainHandler.post { onErrorNotice(friendly) }
                _userTranscript.value = ""
                _aiTranscript.value = ""
                _callState.value = VoiceCallState.USER_SPEAKING
            }
        }
    }

    private suspend fun streamBestModelResponse(
        apiKey: String,
        contents: List<DirectContentInput>,
        systemPrompt: String,
        enableGoogleSearch: Boolean,
        maxOutputTokens: Int,
        isStillValid: () -> Boolean,
        onPartial: (String) -> Unit
    ): String {
        val candidates = listOfNotNull(
            preferredWorkingModel,
            AiRepository.LITE_GEMINI_MODEL,
            AiRepository.DEFAULT_GEMINI_MODEL,
            "gemini-2.5-flash-lite",
            "gemini-2.5-flash",
            AiRepository.PREVIEW_FLASH_FALLBACK_MODEL
        ).distinct().filter { it !in unavailableModels }
            .ifEmpty { listOf("gemini-2.5-flash-lite", "gemini-2.5-flash") }

        var lastError: Throwable? = null
        for (model in candidates) {
            val thinkingOptions = if (GoogleGeminiDirectClient.buildThinkingConfigForModel(model, true) != null) {
                listOf(true, false)
            } else {
                listOf(false)
            }
            for (useMinimalThinking in thinkingOptions) {
                if (!isStillValid()) return ""
                val acc = StringBuilder()
                val firstTokenSignal = CompletableDeferred<Boolean>()
                val timedOut = AtomicBoolean(false)
                val errRef = AtomicReference<Throwable?>(null)

                val job = scope.launch {
                    try {
                        GoogleGeminiDirectClient.streamGenerateContent(
                            apiKey = apiKey,
                            model = model,
                            contents = contents,
                            systemInstruction = systemPrompt,
                            enableGoogleSearch = enableGoogleSearch,
                            temperature = if (enableGoogleSearch) 0.35f else 0.25f,
                            maxOutputTokens = maxOutputTokens,
                            minimizeThinking = useMinimalThinking
                        ) { chunk ->
                            if (timedOut.get() || !isStillValid()) {
                                throw CancellationException("TURN_CANCELLED")
                            }
                            if (chunk.text.isNotEmpty()) {
                                firstTokenSignal.complete(true)
                                acc.append(chunk.text)
                                onPartial(acc.toString())
                            }
                        }
                        firstTokenSignal.complete(acc.isNotEmpty())
                    } catch (ce: CancellationException) {
                        firstTokenSignal.complete(false)
                    } catch (t: Throwable) {
                        errRef.compareAndSet(null, t)
                        firstTokenSignal.complete(false)
                    }
                }

                val gotFirst = withTimeoutOrNull(FIRST_TOKEN_TIMEOUT_MS) { firstTokenSignal.await() }
                if (gotFirst == true) {
                    withTimeoutOrNull(10_000L) { job.join() }
                    val text = acc.toString().trim()
                    if (text.isNotBlank()) {
                        preferredWorkingModel = model
                        return text
                    }
                } else {
                    timedOut.set(true)
                    errRef.compareAndSet(
                        null,
                        java.net.SocketTimeoutException("Délai réseau dépassé sur $model (${FIRST_TOKEN_TIMEOUT_MS}ms)")
                    )
                    job.cancel()
                }

                val err = errRef.get()
                if (err != null) {
                    lastError = err
                    if (err is MissingGeminiApiKeyException ||
                        (err is GeminiApiHttpException && (err.httpCode == 401 || err.httpCode == 403))
                    ) {
                        throw err
                    }
                    if (err is GeminiApiHttpException && err.httpCode == 400 && useMinimalThinking) {
                        continue // Retenter le même modèle sans thinkingConfig avant de passer au suivant
                    }
                    if (err is GeminiApiHttpException && (err.httpCode == 404 || err.httpCode == 400)) {
                        unavailableModels.add(model)
                    }
                }
                break
            }
        }
        if (lastError != null) throw lastError
        return ""
    }

    private fun speakReply(
        gen: Long,
        question: String,
        reply: String,
        videoModeActive: Boolean,
        isStillValid: () -> Boolean
    ) {
        if (!isStillValid()) return
        val routeToSimli = videoModeActive && simliManager.isStreamingAudioReady()
        val voiceName = if (videoModeActive && !useMaleFallbackAvatar.get()) "Aoede" else "Puck"
        _callState.value = VoiceCallState.SAM_SPEAKING

        ttsManager.speakWithCallback(
            text = reply,
            language = "Français",
            voiceNameOverride = voiceName,
            onExternalPcm24kChunk = if (routeToSimli) {
                { pcm24k -> simliManager.sendGeminiPcm24k(pcm24k) }
            } else {
                null
            },
            isExternalAvatarSpeaking = if (routeToSimli) {
                { simliManager.isAvatarSpeaking.value }
            } else {
                null
            },
            onStart = {
                if (isStillValid()) {
                    _callState.value = VoiceCallState.SAM_SPEAKING
                }
            },
            onDone = {
                finishSpeakTurn(gen, question, reply)
            },
            onError = {
                finishSpeakTurn(gen, question, reply)
            }
        )
    }

    private fun finishSpeakTurn(gen: Long, question: String, reply: String) {
        playbackEndGuardUntilMs = System.currentTimeMillis() + POST_SPEECH_ECHO_GUARD_MS
        if (!isActiveCall.get() || gen != turnGeneration.get()) return
        _userTranscript.value = ""
        _aiTranscript.value = ""
        _soundLevel.value = 0f
        _callState.value = VoiceCallState.USER_SPEAKING
        mainHandler.post {
            onTurnCompleted(question, reply)
        }
    }

    private fun parseStructuredTurn(raw: String): Pair<String, String> {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return "" to ""
        val qIdx = trimmed.indexOf("[Q]", ignoreCase = true)
        val rIdx = trimmed.indexOf("[R]", ignoreCase = true)
        return when {
            qIdx >= 0 && rIdx > qIdx -> {
                val q = trimmed.substring(qIdx + 3, rIdx).trim()
                val r = trimmed.substring(rIdx + 3).trim()
                q to r
            }
            rIdx >= 0 -> "" to trimmed.substring(rIdx + 3).trim()
            qIdx >= 0 -> trimmed.substring(qIdx + 3).trim() to ""
            else -> "" to trimmed
        }
    }

    private fun cleanSpokenReply(raw: String): String {
        val strippedTags = VoiceCallControlAndModeration.parseAiControlTags(raw).cleanSpokenText
        return FrenchSpeechAndSubtitleHelper.cleanSubtitleText(
            TtsManager.cleanSpeechText(
                strippedTags.replace(Regex("(?i)\\[(Q|R|SILENCE|RECHERCHE_WEB)\\]"), " ")
                    .replace(Regex("(?i)\\b(Gemini|Google AI|OpenAI|ChatGPT)\\b"), "Sam AI")
            )
        )
    }

    private fun wrapPcm16MonoAsWav(pcmBytes: ByteArray, sampleRate: Int): ByteArray {
        val byteRate = sampleRate * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(pcmBytes.size + 36)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1.toShort())
            putShort(1.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(2.toShort())
            putShort(16.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcmBytes.size)
        }.array()
        return ByteArray(44 + pcmBytes.size).also { out ->
            System.arraycopy(header, 0, out, 0, 44)
            System.arraycopy(pcmBytes, 0, out, 44, pcmBytes.size)
        }
    }

    private fun ensureSpeakerphoneIfNoHeadset(am: AudioManager) {
        val hasExternal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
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
        if (!hasExternal) {
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = true
        }
    }

    private fun releaseAudioRecorder() {
        try { echoCanceler?.release() } catch (_: Throwable) {}
        echoCanceler = null
        try { noiseSuppressor?.release() } catch (_: Throwable) {}
        noiseSuppressor = null
        try { audioRecord?.stop() } catch (_: Throwable) {}
        try { audioRecord?.release() } catch (_: Throwable) {}
        audioRecord = null
    }
}
