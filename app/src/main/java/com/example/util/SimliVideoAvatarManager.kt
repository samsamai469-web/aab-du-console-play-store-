package com.example.util

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.util.Log
import com.example.data.local.ApiKeyManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SoftwareVideoDecoderFactory
import org.webrtc.SoftwareVideoEncoderFactory
import org.webrtc.VideoCodecInfo
import org.webrtc.VideoDecoder
import org.webrtc.VideoDecoderFactory
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

enum class SimliAvatarState {
    IDLE,
    CONNECTING,
    LIVE,
    KEY_MISSING,
    ERROR
}

internal class SimliApiHttpException(
    val httpCode: Int,
    val rawBody: String,
    message: String
) : IllegalStateException(message)

internal data class SimliTokenAcquisition(
    val apiKey: String,
    val sessionToken: String
)

internal fun isSimliQuotaOrAuthError(httpCode: Int?, messageOrBody: String?): Boolean {
    if (httpCode != null && httpCode in setOf(401, 402, 403, 429)) {
        return true
    }
    val text = messageOrBody.orEmpty().lowercase()
    if (text.isBlank()) return false
    val indicators = listOf(
        "quota",
        "credit",
        "credits",
        "balance",
        "insufficient",
        "payment",
        "billing",
        "limit",
        "exceeded",
        "rate limit",
        "too many",
        "unauthorized",
        "forbidden",
        "invalid api",
        "invalid key",
        "api key",
        "expired",
        "exhausted",
        "free tier",
        "max concurrent",
        "session limit"
    )
    return indicators.any { text.contains(it) }
}

internal fun isSimliKeyFailoverEligible(error: Throwable): Boolean {
    var current: Throwable? = error
    while (current != null) {
        if (current is SimliApiHttpException) {
            if (isSimliQuotaOrAuthError(current.httpCode, "${current.message} ${current.rawBody}")) {
                return true
            }
        } else if (isSimliQuotaOrAuthError(null, current.message)) {
            return true
        }
        current = current.cause
    }
    return false
}

internal fun resample24kTo16kPcm(pcm24k: ByteArray): ByteArray {
    val inSamples = pcm24k.size / 2
    if (inSamples <= 1) return ByteArray(0)
    val outSamples = ((inSamples * 2L) / 3L).toInt().coerceAtLeast(1)
    val out = ByteArray(outSamples * 2)
    val ratio = 1.5f // 24000 / 16000

    for (i in 0 until outSamples) {
        val srcPos = i * ratio
        val idx0 = srcPos.toInt().coerceIn(0, inSamples - 1)
        val idx1 = (idx0 + 1).coerceIn(0, inSamples - 1)
        val frac = srcPos - idx0

        val b0Low = pcm24k[idx0 * 2].toInt() and 0xFF
        val b0High = pcm24k[idx0 * 2 + 1].toInt()
        val s0 = (b0High shl 8) or b0Low

        val b1Low = pcm24k[idx1 * 2].toInt() and 0xFF
        val b1High = pcm24k[idx1 * 2 + 1].toInt()
        val s1 = (b1High shl 8) or b1Low

        val interpolated = (s0 + (s1 - s0) * frac)
            .roundToInt()
            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())

        out[i * 2] = (interpolated and 0xFF).toByte()
        out[i * 2 + 1] = ((interpolated shr 8) and 0xFF).toByte()
    }
    return out
}

internal fun selectPreferredVideoCodecNames(
    codecNames: List<String>,
    softwareOnly: Boolean
): List<String> {
    val swCodecs = setOf("VP8", "VP9", "AV1")
    val hwVideoCodecs = setOf("H264", "H265", "HEVC")
    val hasSw = codecNames.any { it.uppercase() in swCodecs }
    val filtered = if (softwareOnly && hasSw) {
        codecNames.filter { it.uppercase() !in hwVideoCodecs }
    } else {
        codecNames
    }
    return filtered.sortedBy { name ->
        when (name.uppercase()) {
            "VP8" -> 0
            "VP9" -> 1
            "AV1" -> 2
            "H264" -> 3
            "RTX", "RED", "ULPFEC" -> 4
            else -> 5
        }
    }
}

internal fun <T> selectPreferredVideoCodecs(
    allCodecs: List<T>,
    softwareOnly: Boolean,
    nameSelector: (T) -> String
): List<T> {
    val swCodecs = setOf("VP8", "VP9", "AV1")
    val hwVideoCodecs = setOf("H264", "H265", "HEVC")
    val hasSw = allCodecs.any { nameSelector(it).uppercase() in swCodecs }
    val filtered = if (softwareOnly && hasSw) {
        allCodecs.filter { nameSelector(it).uppercase() !in hwVideoCodecs }
    } else {
        allCodecs
    }
    return filtered.sortedBy { codec ->
        when (nameSelector(codec).uppercase()) {
            "VP8" -> 0
            "VP9" -> 1
            "AV1" -> 2
            "H264" -> 3
            "RTX", "RED", "ULPFEC" -> 4
            else -> 5
        }
    }
}

/**
 * Fabrique de décodeurs vidéo donnant priorité au décodage logiciel I420 (VP8/VP9/AV1)
 * pour éviter les artefacts couleur (pixels verts/roses/chrominance décalée) fréquents sur
 * les décodeurs matériels MediaCodec (Kirin/MediaTek/Mali), tout en conservant le repli matériel
 * uniquement si Simli rejette une négociation purement logicielle.
 */
private class SoftwareFirstVideoDecoderFactory(
    eglContext: EglBase.Context?
) : VideoDecoderFactory {
    private val softwareFactory = SoftwareVideoDecoderFactory()
    private val hardwareFallbackFactory = DefaultVideoDecoderFactory(eglContext)

    override fun createDecoder(videoCodecInfo: VideoCodecInfo): VideoDecoder? {
        return softwareFactory.createDecoder(videoCodecInfo)
            ?: hardwareFallbackFactory.createDecoder(videoCodecInfo)
    }

    override fun getSupportedCodecs(): Array<VideoCodecInfo> {
        val merged = LinkedHashMap<String, VideoCodecInfo>()
        for (codec in softwareFactory.supportedCodecs) {
            merged["${codec.name}:${codec.params}"] = codec
        }
        for (codec in hardwareFallbackFactory.supportedCodecs) {
            merged.putIfAbsent("${codec.name}:${codec.params}", codec)
        }
        return merged.values.toTypedArray()
    }
}

internal fun shouldTriggerStreamStallReconnect(
    isActive: Boolean,
    state: SimliAvatarState,
    isAiSpeaking: Boolean,
    lastFrameAtMs: Long,
    readySinceMs: Long,
    nowMs: Long,
    stallTimeoutMs: Long = 15_000L
): Boolean {
    if (!isActive || state != SimliAvatarState.LIVE || !isAiSpeaking) return false
    if (lastFrameAtMs > 0L) {
        return (nowMs - lastFrameAtMs) >= stallTimeoutMs
    }
    return readySinceMs > 0L && (nowMs - readySinceMs) >= stallTimeoutMs
}

internal fun computeSimliReconnectDelayMs(attempt: Int): Long = when {
    attempt <= 1 -> 450L
    attempt == 2 -> 900L
    attempt == 3 -> 1_800L
    else -> 3_000L
}

internal fun shouldSendSimliSkip(
    isActive: Boolean,
    isAvatarSpeaking: Boolean,
    expectedPlaybackEndAtMs: Long,
    lastSkipSentAtMs: Long,
    nowMs: Long
): Boolean {
    if (!isActive) return false
    if (lastSkipSentAtMs > 0L && (nowMs - lastSkipSentAtMs) < 450L) return false
    return isAvatarSpeaking || (expectedPlaybackEndAtMs > 0L && nowMs < expectedPlaybackEndAtMs + 800L)
}

internal fun enhanceOfferSdpForVideoSharpness(sdp: String): String {
    if (sdp.isBlank()) return sdp
    val lineEnding = if (sdp.contains("\r\n")) "\r\n" else "\n"
    val lines = sdp.split("\r\n", "\n")
    val out = ArrayList<String>(lines.size + 6)
    val bitrateParams = "x-google-min-bitrate=1000;x-google-start-bitrate=1800;x-google-max-bitrate=3500"
    val videoCodecNames = setOf("VP8", "VP9", "AV1", "H264")

    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        if (!line.startsWith("m=video ")) {
            out.add(line)
            i++
            continue
        }

        // Collect the entire m=video section up to the next m= section
        val section = mutableListOf<String>()
        while (i < lines.size && (section.isEmpty() || !lines[i].startsWith("m="))) {
            section.add(lines[i])
            i++
        }

        val hasBandwidthLine = section.any { it.startsWith("b=AS:") || it.startsWith("b=TIAS:") }
        val targetPayloads = linkedSetOf<String>()
        val existingFmtpPayloads = hashSetOf<String>()

        for (sLine in section) {
            if (sLine.startsWith("a=rtpmap:")) {
                val rest = sLine.removePrefix("a=rtpmap:")
                val spaceIdx = rest.indexOf(' ')
                if (spaceIdx > 0) {
                    val pt = rest.substring(0, spaceIdx)
                    val codecName = rest.substring(spaceIdx + 1).substringBefore('/').uppercase()
                    if (codecName in videoCodecNames) {
                        targetPayloads.add(pt)
                    }
                }
            } else if (sLine.startsWith("a=fmtp:")) {
                val rest = sLine.removePrefix("a=fmtp:")
                val pt = rest.substringBefore(' ')
                if (pt.isNotBlank()) {
                    existingFmtpPayloads.add(pt)
                }
            }
        }

        var insertedBandwidth = hasBandwidthLine
        for (sLine in section) {
            if (sLine.startsWith("a=fmtp:")) {
                val rest = sLine.removePrefix("a=fmtp:")
                val pt = rest.substringBefore(' ')
                if (pt in targetPayloads && !sLine.contains("x-google-start-bitrate")) {
                    val sep = if (sLine.trimEnd().endsWith(";")) "" else ";"
                    out.add("$sLine$sep$bitrateParams")
                } else {
                    out.add(sLine)
                }
            } else {
                out.add(sLine)
            }

            if (!insertedBandwidth && sLine.startsWith("c=")) {
                out.add("b=AS:2500")
                insertedBandwidth = true
            } else if (sLine.startsWith("a=rtpmap:")) {
                val pt = sLine.removePrefix("a=rtpmap:").substringBefore(' ')
                if (pt in targetPayloads && pt !in existingFmtpPayloads) {
                    out.add("a=fmtp:$pt $bitrateParams")
                    existingFmtpPayloads.add(pt)
                }
            }
        }
        if (!insertedBandwidth) {
            val mIdx = out.lastIndexOf(section.first())
            if (mIdx >= 0) {
                out.add(mIdx + 1, "b=AS:2500")
            }
        }
    }
    return out.joinToString(lineEnding)
}

/**
 * Client WebRTC + WebSocket temps réel pour Simli (/compose/token + /compose/ice + /compose/webrtc/p2p).
 * Reçoit les chunks PCM 24 kHz de Gemini Live, les convertit en PCM 16 kHz mono et diffuse
 * la vidéo + l'audio synchronisés de Sara directement via WebRTC sur Android.
 */
class SimliVideoAvatarManager(context: Context) {

    companion object {
        private const val TAG = "SimliVideoAvatar"
        private const val SIMLI_REST_BASE = "https://api.simli.ai"
        private const val SIMLI_WS_BASE = "wss://api.simli.ai"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val jsonParser = Json { ignoreUnknownKeys = true; isLenient = true }

        @Volatile
        private var peerFactoryInitialized = false
    }

    private val webrtcInitLock = Any()
    private val appContext = context.applicationContext
    private val apiKeyManager by lazy { ApiKeyManager(appContext) }

    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    private val wsClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }

    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var connectJob: Job? = null
    private var reconnectJob: Job? = null

    private val webrtcTeardownExecutor = Executors.newSingleThreadExecutor()

    private var eglBase: EglBase? = null
    private var audioDeviceModule: JavaAudioDeviceModule? = null
    private var peerConnectionFactory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var webSocket: WebSocket? = null

    private val isActive = AtomicBoolean(false)
    private val isReadyForAudio = AtomicBoolean(false)
    private val isIceConnected = AtomicBoolean(false)
    private val hasFirstVideoFrame = AtomicBoolean(false)
    private val isReconnecting = AtomicBoolean(false)
    private var mediaWatchdogJob: Job? = null
    private var streamHealthWatchdogJob: Job? = null
    private var iceDisconnectGraceJob: Job? = null
    private var speakStateWatchdogJob: Job? = null
    private var probedVideoTrack: VideoTrack? = null

    @Volatile
    private var activeFaceId: String = ApiKeyManager.SIMLI_SARA_FACE_ID

    @Volatile
    private var currentSessionApiKey: String = ""

    @Volatile
    private var reconnectAttempts: Int = 0

    @Volatile
    private var liveSinceAtMs: Long = 0L

    @Volatile
    private var lastVideoFrameAtMs: Long = 0L

    @Volatile
    private var lastAudioSentToSimliAtMs: Long = 0L

    @Volatile
    private var lastSkipSentAtMs: Long = 0L

    @Volatile
    private var avatarSpeakStartedAtMs: Long = 0L

    @Volatile
    private var expectedSimliPlaybackEndAtMs: Long = 0L

    private val frameProbeSink = VideoSink { _: VideoFrame? ->
        lastVideoFrameAtMs = System.currentTimeMillis()
        if (hasFirstVideoFrame.compareAndSet(false, true)) {
            Log.d(TAG, "Première image vidéo Simli reçue !")
            updateLiveReadiness()
        }
    }

    private val _state = MutableStateFlow(SimliAvatarState.IDLE)
    val state: StateFlow<SimliAvatarState> = _state.asStateFlow()

    private val _remoteVideoTrack = MutableStateFlow<VideoTrack?>(null)
    val remoteVideoTrack: StateFlow<VideoTrack?> = _remoteVideoTrack.asStateFlow()

    private val _isAvatarSpeaking = MutableStateFlow(false)
    val isAvatarSpeaking: StateFlow<Boolean> = _isAvatarSpeaking.asStateFlow()

    private val _errorNotice = MutableStateFlow<String?>(null)
    val errorNotice: StateFlow<String?> = _errorNotice.asStateFlow()

    fun getEglContext(): EglBase.Context? = eglBase?.eglBaseContext

    fun isStreamingAudioReady(): Boolean =
        isActive.get() &&
            isReadyForAudio.get() &&
            isIceConnected.get() &&
            hasFirstVideoFrame.get() &&
            webSocket != null

    private fun updateLiveReadiness() {
        if (isActive.get() &&
            isReadyForAudio.get() &&
            isIceConnected.get() &&
            hasFirstVideoFrame.get() &&
            webSocket != null
        ) {
            mediaWatchdogJob?.cancel()
            iceDisconnectGraceJob?.cancel()
            if (liveSinceAtMs == 0L) {
                liveSinceAtMs = System.currentTimeMillis()
            }
            ensureSpeakerphoneIfNoHeadset()
            _errorNotice.value = null
            _state.value = SimliAvatarState.LIVE
            startStreamHealthWatchdog()
        }
    }

    private fun attachFrameProbe(track: VideoTrack) {
        track.setEnabled(true)
        if (probedVideoTrack !== track) {
            try { probedVideoTrack?.removeSink(frameProbeSink) } catch (_: Throwable) {}
            probedVideoTrack = track
            try { track.addSink(frameProbeSink) } catch (_: Throwable) {}
        }
        _remoteVideoTrack.value = track
    }

    private fun ensureSpeakerphoneIfNoHeadset() {
        try {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (am.mode == AudioManager.MODE_IN_COMMUNICATION) {
                am.mode = AudioManager.MODE_NORMAL
            }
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
        } catch (_: Throwable) {}
    }

    @Volatile
    private var prefetchedIceServers: List<PeerConnection.IceServer>? = null

    @Volatile
    private var prefetchedIceAtMs: Long = 0L

    private val isPrefetching = AtomicBoolean(false)

    fun prefetch(faceId: String = ApiKeyManager.SIMLI_SARA_FACE_ID) {
        val now = System.currentTimeMillis()
        val hasFreshIce = prefetchedIceServers != null && (now - prefetchedIceAtMs) < 240_000L
        if ((peerConnectionFactory != null && hasFreshIce) || !isPrefetching.compareAndSet(false, true)) return
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                ensureWebRtcInitialized()
                val candidateKeys = ApiKeyManager.getOrderedSimliCandidateKeys(context = appContext)
                if (candidateKeys.isNotEmpty() && !hasFreshIce) {
                    prefetchedIceServers = requestIceServersWithFailover(candidateKeys)
                    prefetchedIceAtMs = System.currentTimeMillis()
                    Log.d(TAG, "WebRTC et serveurs ICE Simli préchauffés en arrière-plan")
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Préchargement Simli ignoré : ${t.message}")
            } finally {
                isPrefetching.set(false)
            }
        }
    }

    fun start(faceId: String = ApiKeyManager.SIMLI_SARA_FACE_ID) {
        if (isActive.getAndSet(true)) return
        activeFaceId = faceId

        val candidateKeys = ApiKeyManager.getOrderedSimliCandidateKeys(context = appContext)
        if (candidateKeys.isEmpty()) {
            isActive.set(false)
            isReadyForAudio.set(false)
            _state.value = SimliAvatarState.KEY_MISSING
            _errorNotice.value = null
            return
        }

        _state.value = SimliAvatarState.CONNECTING
        _errorNotice.value = null
        _isAvatarSpeaking.value = false
        _remoteVideoTrack.value = null
        isReadyForAudio.set(false)
        isIceConnected.set(false)
        hasFirstVideoFrame.set(false)
        isReconnecting.set(false)
        reconnectAttempts = 0
        liveSinceAtMs = 0L
        lastVideoFrameAtMs = 0L
        lastAudioSentToSimliAtMs = 0L
        lastSkipSentAtMs = 0L
        currentSessionApiKey = ""
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        connectJob = scope.launch {
            try {
                connectInternal(faceId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Connexion Simli échouée : ${t.message}", t)
                if (isActive.get()) {
                    val quotaFailure = isSimliKeyFailoverEligible(t)
                    if (quotaFailure) {
                        _errorNotice.value = null
                        _state.value = SimliAvatarState.ERROR
                    }
                    scheduleAutoReconnect("Connexion initiale Simli échouée : ${t.message}", preferErrorUi = quotaFailure)
                }
            }
        }
    }

    private fun startStreamHealthWatchdog() {
        streamHealthWatchdogJob?.cancel()
        streamHealthWatchdogJob = scope.launch {
            while (isActive.get() && _state.value == SimliAvatarState.LIVE) {
                delay(750L)
                if (!isActive.get()) break
                val now = System.currentTimeMillis()
                if (liveSinceAtMs > 0L && (now - liveSinceAtMs) >= 15_000L) {
                    reconnectAttempts = 0
                }
                val isSpeakingNow = _isAvatarSpeaking.value ||
                    (expectedSimliPlaybackEndAtMs > 0L && now <= expectedSimliPlaybackEndAtMs + 1_200L)
                if (isStreamingAudioReady() &&
                    !isSpeakingNow &&
                    lastAudioSentToSimliAtMs > 0L &&
                    (now - lastAudioSentToSimliAtMs) >= 25_000L
                ) {
                    try {
                        webSocket?.send(ByteString.of(*ByteArray(3200)))
                        lastAudioSentToSimliAtMs = now
                    } catch (_: Throwable) {}
                }
                val speakingReferenceAtMs = maxOf(lastVideoFrameAtMs, avatarSpeakStartedAtMs)
                if (shouldTriggerStreamStallReconnect(
                        isActive = isActive.get(),
                        state = _state.value,
                        isAiSpeaking = isSpeakingNow,
                        lastFrameAtMs = speakingReferenceAtMs,
                        readySinceMs = liveSinceAtMs,
                        nowMs = now
                    )
                ) {
                    Log.w(TAG, "Flux vidéo Simli figé (>15s pendant parole IA) -> reconnexion automatique")
                    scheduleAutoReconnect("Flux vidéo figé pendant parole")
                    break
                }
            }
        }
    }

    private fun scheduleAutoReconnect(reason: String, preferErrorUi: Boolean = false) {
        if (!isActive.get()) return
        if (!isReconnecting.compareAndSet(false, true)) return

        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            var retryNeeded = false
            var retryDelayOverrideMs = 0L
            try {
                if (!isActive.get()) return@launch
                if (!ApiKeyManager.hasActiveInternetConnection()) {
                    _errorNotice.value = "Connexion Internet instable • Voix active"
                    _state.value = SimliAvatarState.ERROR
                    cleanupConnectionOnly()
                    retryNeeded = isActive.get()
                    retryDelayOverrideMs = 4_000L
                    return@launch
                }

                reconnectAttempts++
                if (preferErrorUi || reconnectAttempts > 2 && !hasFirstVideoFrame.get()) {
                    _errorNotice.value = null
                    _state.value = SimliAvatarState.ERROR
                    cleanupConnectionOnly()
                    if (preferErrorUi) {
                        delay(15_000L)
                    } else {
                        delay(computeSimliReconnectDelayMs(reconnectAttempts))
                    }
                    if (!isActive.get()) return@launch
                    val candidateKeys = ApiKeyManager.getOrderedSimliCandidateKeys(context = appContext)
                    if (candidateKeys.isEmpty()) {
                        _state.value = SimliAvatarState.KEY_MISSING
                        return@launch
                    }
                    connectInternal(activeFaceId)
                    return@launch
                }
                if (reconnectAttempts > 6) {
                    Log.w(TAG, "Tentatives rapides Simli épuisées ($reason) -> bascule avatar de secours")
                    _errorNotice.value = null
                    _state.value = SimliAvatarState.ERROR
                    cleanupConnectionOnly()
                    reconnectAttempts = 3
                    retryNeeded = isActive.get()
                    retryDelayOverrideMs = 7_500L
                    return@launch
                }

                Log.w(TAG, "Reconnexion transparente Simli ($reconnectAttempts/6) : $reason")
                _errorNotice.value = null
                _state.value = SimliAvatarState.CONNECTING
                cleanupConnectionOnly()

                delay(computeSimliReconnectDelayMs(reconnectAttempts))
                if (!isActive.get()) return@launch

                val candidateKeys = ApiKeyManager.getOrderedSimliCandidateKeys(context = appContext)
                if (candidateKeys.isEmpty()) {
                    _state.value = SimliAvatarState.KEY_MISSING
                    return@launch
                }

                connectInternal(activeFaceId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Tentative reconnexion Simli échouée : ${t.message}")
                if (isSimliKeyFailoverEligible(t)) {
                    _errorNotice.value = null
                    _state.value = SimliAvatarState.ERROR
                    retryDelayOverrideMs = 15_000L
                }
                retryNeeded = isActive.get()
            } finally {
                isReconnecting.set(false)
            }
            if (retryNeeded && isActive.get()) {
                if (retryDelayOverrideMs > 0L) {
                    delay(retryDelayOverrideMs)
                }
                if (isActive.get()) {
                    scheduleAutoReconnect("Nouvelle tentative après échec réseau")
                }
            }
        }
    }

    private fun acquireSessionTokenWithFailover(
        candidateKeys: List<String>,
        faceId: String
    ): SimliTokenAcquisition {
        if (candidateKeys.isEmpty()) {
            throw IllegalStateException("Aucune clé Simli configurée")
        }
        var lastError: Throwable? = null
        candidateKeys.forEachIndexed { index, candidateKey ->
            try {
                val token = requestSessionToken(candidateKey, faceId)
                currentSessionApiKey = candidateKey
                if (index > 0) {
                    Log.i(TAG, "Bascule Simli réussie vers la clé #${index + 1}")
                }
                return SimliTokenAcquisition(apiKey = candidateKey, sessionToken = token)
            } catch (t: Throwable) {
                lastError = t
                val httpCode = (t as? SimliApiHttpException)?.httpCode
                if (isSimliKeyFailoverEligible(t)) {
                    ApiKeyManager.markSimliKeyFailure(candidateKey, httpCode, t.message)
                    Log.w(
                        TAG,
                        "Clé Simli #${index + 1} indisponible (HTTP ${httpCode ?: "?"}) -> bascule automatique vers la clé suivante"
                    )
                } else {
                    throw t
                }
            }
        }
        throw lastError ?: IllegalStateException("Toutes les clés Simli ont atteint leur quota")
    }

    private suspend fun connectInternal(faceId: String) = withContext(Dispatchers.IO) {
        ensureWebRtcInitialized()
        if (!isActive.get()) return@withContext

        val candidateKeys = ApiKeyManager.getOrderedSimliCandidateKeys(context = appContext)
        if (candidateKeys.isEmpty()) {
            throw IllegalStateException("Aucune clé Simli configurée")
        }

        val now = System.currentTimeMillis()
        val cachedIce = prefetchedIceServers?.takeIf { (now - prefetchedIceAtMs) < 240_000L }

        var lastError: Throwable? = null
        // 1er essai : exclure H.264/HEVC de l'offre SDP pour forcer VP8/VP9 logiciel I420 (aucun artefact couleur vert/rose)
        // Repli uniquement si le serveur rejette explicitement l'offre VP8-only.
        for (softwareCodecsOnly in listOf(true, false)) {
            if (!isActive.get()) return@withContext
            val latestCandidates = ApiKeyManager.getOrderedSimliCandidateKeys(context = appContext)
                .ifEmpty { candidateKeys }
            val tokenDeferred = async { acquireSessionTokenWithFailover(latestCandidates, faceId) }
            try {
                val iceServersDeferred = if (cachedIce != null && softwareCodecsOnly) {
                    CompletableDeferred(cachedIce)
                } else {
                    async {
                        requestIceServersWithFailover(latestCandidates).also {
                            prefetchedIceServers = it
                            prefetchedIceAtMs = System.currentTimeMillis()
                        }
                    }
                }
                val iceServers = iceServersDeferred.await()
                if (!isActive.get()) {
                    tokenDeferred.cancel()
                    return@withContext
                }
                connectWithPeerOffer(
                    tokenDeferred = tokenDeferred,
                    iceServers = iceServers,
                    softwareCodecsOnly = softwareCodecsOnly
                )
                return@withContext
            } catch (ce: CancellationException) {
                tokenDeferred.cancel()
                throw ce
            } catch (t: Throwable) {
                tokenDeferred.cancel()
                lastError = t
                Log.w(TAG, "Tentative Simli (softwareOnly=$softwareCodecsOnly) échouée : ${t.message}")
                prefetchedIceServers = null
                prefetchedIceAtMs = 0L
                cleanupConnectionOnly()
                if (isSimliKeyFailoverEligible(t) || !softwareCodecsOnly || !isActive.get()) break
            }
        }
        if (lastError != null) throw lastError
    }

    private suspend fun connectWithPeerOffer(
        tokenDeferred: kotlinx.coroutines.Deferred<SimliTokenAcquisition>,
        iceServers: List<PeerConnection.IceServer>,
        softwareCodecsOnly: Boolean
    ) = withContext(Dispatchers.IO) {

        val factory = peerConnectionFactory ?: throw IllegalStateException("PeerConnectionFactory non initialisé")
        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
        }

        val hasTurnServer = iceServers.any { server ->
            server.urls.any { url ->
                url.startsWith("turn:", ignoreCase = true) ||
                    url.startsWith("turns:", ignoreCase = true)
            }
        }
        val iceCompleteDeferred = CompletableDeferred<Boolean>()
        val answerDeferred = CompletableDeferred<SessionDescription>()
        val wsOpenDeferred = CompletableDeferred<Boolean>()

        val wsListener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!wsOpenDeferred.isCompleted) {
                    wsOpenDeferred.complete(true)
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val trimmed = text.trim()
                when {
                    trimmed == "START" -> {
                        ApiKeyManager.markSimliKeySuccess(currentSessionApiKey)
                        isReadyForAudio.set(true)
                        // 160ms de silence initial (16kHz * 2 octets * 0.16s) pour amorcer le flux vidéo WebRTC
                        try {
                            webSocket.send(ByteString.of(*ByteArray(5120)))
                            lastAudioSentToSimliAtMs = System.currentTimeMillis()
                        } catch (_: Throwable) {}
                        updateLiveReadiness()
                        mediaWatchdogJob?.cancel()
                        mediaWatchdogJob = scope.launch {
                            delay(10_000L)
                            if (isActive.get() && !hasFirstVideoFrame.get()) {
                                Log.w(TAG, "Aucune image vidéo WebRTC Simli reçue après 10s -> reconnexion automatique")
                                scheduleAutoReconnect("Aucune image après 10s")
                            }
                        }
                    }
                    trimmed == "SPEAK" -> {
                        avatarSpeakStartedAtMs = System.currentTimeMillis()
                        _isAvatarSpeaking.value = true
                        startSpeakStateWatchdog()
                    }
                    trimmed == "SILENT" -> {
                        speakStateWatchdogJob?.cancel()
                        expectedSimliPlaybackEndAtMs = 0L
                        _isAvatarSpeaking.value = false
                    }
                    trimmed == "ACK" -> {}
                    trimmed.startsWith("ENDFRAME") -> {
                        speakStateWatchdogJob?.cancel()
                        expectedSimliPlaybackEndAtMs = 0L
                        _isAvatarSpeaking.value = false
                    }
                    trimmed == "STOP" || trimmed == "CLOSING" -> {
                        speakStateWatchdogJob?.cancel()
                        expectedSimliPlaybackEndAtMs = 0L
                        _isAvatarSpeaking.value = false
                        isReadyForAudio.set(false)
                        if (isActive.get()) {
                            scheduleAutoReconnect("Message serveur Simli : $trimmed")
                        }
                    }
                    trimmed.startsWith("{") -> {
                        try {
                            val obj = jsonParser.parseToJsonElement(trimmed).jsonObject
                            val msgType = obj["type"]?.jsonPrimitive?.contentOrNull
                            val sdpStr = obj["sdp"]?.jsonPrimitive?.contentOrNull
                            if (msgType.equals("answer", ignoreCase = true) && !sdpStr.isNullOrBlank()) {
                                if (!answerDeferred.isCompleted) {
                                    answerDeferred.complete(
                                        SessionDescription(SessionDescription.Type.ANSWER, sdpStr)
                                    )
                                }
                            }
                            val errDetail = obj["error"]?.jsonPrimitive?.contentOrNull
                                ?: obj["detail"]?.jsonPrimitive?.contentOrNull
                            if (!errDetail.isNullOrBlank()) {
                                Log.w(TAG, "Simli WS error: $errDetail")
                                if (isSimliQuotaOrAuthError(null, errDetail)) {
                                    ApiKeyManager.markSimliKeyFailure(currentSessionApiKey, null, errDetail)
                                }
                                if (!answerDeferred.isCompleted) {
                                    answerDeferred.completeExceptionally(IllegalStateException(errDetail))
                                } else if (isActive.get() && isSimliQuotaOrAuthError(null, errDetail)) {
                                    scheduleAutoReconnect("Quota/erreur Simli WS : $errDetail")
                                }
                            }
                        } catch (t: Throwable) {
                            Log.w(TAG, "Parsing Simli JSON: ${t.message}")
                        }
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w(TAG, "Simli WebSocket failure: ${t.message}")
                val code = response?.code
                if (isSimliQuotaOrAuthError(code, t.message)) {
                    ApiKeyManager.markSimliKeyFailure(currentSessionApiKey, code, t.message)
                }
                val duringSetup = !answerDeferred.isCompleted
                if (!wsOpenDeferred.isCompleted) wsOpenDeferred.completeExceptionally(t)
                if (!answerDeferred.isCompleted) answerDeferred.completeExceptionally(t)
                isReadyForAudio.set(false)
                if (!duringSetup && isActive.get() && _state.value != SimliAvatarState.KEY_MISSING) {
                    scheduleAutoReconnect("WebSocket Simli coupé : ${t.message}")
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                isReadyForAudio.set(false)
                if (isSimliQuotaOrAuthError(code, reason)) {
                    ApiKeyManager.markSimliKeyFailure(currentSessionApiKey, code, reason)
                }
                if (isActive.get() && answerDeferred.isCompleted) {
                    scheduleAutoReconnect("WebSocket Simli fermé ($code)")
                }
            }
        }

        // Ouvre le WebSocket dès que le token arrive, en parallèle de createOffer + collecte ICE
        val wsDeferred = async {
            val acquisition = tokenDeferred.await()
            currentSessionApiKey = acquisition.apiKey
            val sessionToken = acquisition.sessionToken
            if (!isActive.get()) throw CancellationException("Simli arrêté")
            val encodedToken = URLEncoder.encode(sessionToken, "UTF-8")
            val wsUrl = "$SIMLI_WS_BASE/compose/webrtc/p2p?session_token=$encodedToken"
            val wsReq = Request.Builder().url(wsUrl).build()
            val ws = wsClient.newWebSocket(wsReq, wsListener)
            webSocket = ws
            withTimeoutOrNull(10_000L) {
                wsOpenDeferred.await()
            } ?: throw IllegalStateException("Délai d'ouverture WebSocket Simli dépassé")
            ws
        }

        val pcObserver = object : PeerConnection.Observer {
            override fun onSignalingChange(newState: PeerConnection.SignalingState?) {}

            override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) {
                Log.d(TAG, "Simli ICE state: $newState")
                when (newState) {
                    PeerConnection.IceConnectionState.CONNECTED,
                    PeerConnection.IceConnectionState.COMPLETED -> {
                        iceDisconnectGraceJob?.cancel()
                        isIceConnected.set(true)
                        ensureSpeakerphoneIfNoHeadset()
                        updateLiveReadiness()
                    }
                    PeerConnection.IceConnectionState.DISCONNECTED -> {
                        isIceConnected.set(false)
                        if (isActive.get()) {
                            iceDisconnectGraceJob?.cancel()
                            iceDisconnectGraceJob = scope.launch {
                                delay(3_200L)
                                if (isActive.get() && !isIceConnected.get()) {
                                    scheduleAutoReconnect("ICE DISCONNECTED persistant")
                                }
                            }
                        }
                    }
                    PeerConnection.IceConnectionState.FAILED,
                    PeerConnection.IceConnectionState.CLOSED -> {
                        iceDisconnectGraceJob?.cancel()
                        isIceConnected.set(false)
                        if (isActive.get()) {
                            scheduleAutoReconnect("ICE $newState")
                        }
                    }
                    else -> {}
                }
            }

            override fun onIceConnectionReceivingChange(receiving: Boolean) {}

            override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) {
                if (newState == PeerConnection.IceGatheringState.COMPLETE && !iceCompleteDeferred.isCompleted) {
                    iceCompleteDeferred.complete(true)
                }
            }

            override fun onIceCandidate(candidate: IceCandidate?) {
                val sdp = candidate?.sdp ?: return
                if (iceCompleteDeferred.isCompleted) return
                when {
                    sdp.contains("typ relay", ignoreCase = true) -> {
                        scope.launch {
                            delay(120L)
                            if (!iceCompleteDeferred.isCompleted) {
                                iceCompleteDeferred.complete(true)
                            }
                        }
                    }
                    sdp.contains("typ srflx", ignoreCase = true) -> {
                        val srflxGraceMs = if (hasTurnServer) 550L else 180L
                        scope.launch {
                            delay(srflxGraceMs)
                            if (!iceCompleteDeferred.isCompleted) {
                                iceCompleteDeferred.complete(true)
                            }
                        }
                    }
                }
            }

            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}

            override fun onAddStream(stream: MediaStream?) {
                stream?.videoTracks?.firstOrNull()?.let { track ->
                    attachFrameProbe(track)
                }
                stream?.audioTracks?.firstOrNull()?.let { audio ->
                    audio.setEnabled(true)
                    audio.setVolume(1.0)
                    ensureSpeakerphoneIfNoHeadset()
                }
            }

            override fun onRemoveStream(stream: MediaStream?) {}

            override fun onDataChannel(dc: DataChannel?) {}

            override fun onRenegotiationNeeded() {}

            override fun onAddTrack(receiver: RtpReceiver?, mediaStreams: Array<out MediaStream>?) {
                val track = receiver?.track()
                if (track is VideoTrack) {
                    attachFrameProbe(track)
                } else if (track is AudioTrack) {
                    track.setEnabled(true)
                    track.setVolume(1.0)
                    ensureSpeakerphoneIfNoHeadset()
                }
            }

            override fun onTrack(transceiver: RtpTransceiver?) {
                val track = transceiver?.receiver?.track()
                if (track is VideoTrack) {
                    attachFrameProbe(track)
                } else if (track is AudioTrack) {
                    track.setEnabled(true)
                    track.setVolume(1.0)
                    ensureSpeakerphoneIfNoHeadset()
                }
            }
        }

        val pc = factory.createPeerConnection(rtcConfig, pcObserver)
            ?: throw IllegalStateException("Impossible de créer PeerConnection WebRTC")
        peerConnection = pc

        val recvOnlyInit = RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY)
        pc.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO, recvOnlyInit)
        val videoTransceiver = pc.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO, recvOnlyInit)
        try {
            val videoCaps = factory.getRtpReceiverCapabilities(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO)
            val allCodecs = videoCaps?.codecs.orEmpty()
            if (allCodecs.isNotEmpty()) {
                val prioritized = selectPreferredVideoCodecs(
                    allCodecs = allCodecs,
                    softwareOnly = softwareCodecsOnly,
                    nameSelector = { it.name }
                )
                if (prioritized.isNotEmpty()) {
                    videoTransceiver.setCodecPreferences(prioritized)
                    Log.d(
                        TAG,
                        "Codecs vidéo Simli négociés (softwareOnly=$softwareCodecsOnly): ${prioritized.joinToString { it.name }}"
                    )
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Préférence codec VP8 ignorée : ${t.message}")
        }

        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
        }

        val offerDeferred = CompletableDeferred<SessionDescription>()
        pc.createOffer(
            object : SdpObserver {
                override fun onCreateSuccess(sdp: SessionDescription?) {
                    if (sdp != null) offerDeferred.complete(sdp)
                    else offerDeferred.completeExceptionally(IllegalStateException("SDP Offer vide"))
                }
                override fun onSetSuccess() {}
                override fun onCreateFailure(error: String?) {
                    offerDeferred.completeExceptionally(IllegalStateException(error ?: "Erreur createOffer"))
                }
                override fun onSetFailure(error: String?) {}
            },
            constraints
        )
        val rawOffer = offerDeferred.await()
        val tunedOffer = SessionDescription(
            rawOffer.type,
            enhanceOfferSdpForVideoSharpness(rawOffer.description)
        )

        val setLocalDeferred = CompletableDeferred<Boolean>()
        pc.setLocalDescription(
            object : SdpObserver {
                override fun onCreateSuccess(p0: SessionDescription?) {}
                override fun onSetSuccess() { setLocalDeferred.complete(true) }
                override fun onCreateFailure(p0: String?) {}
                override fun onSetFailure(error: String?) {
                    setLocalDeferred.completeExceptionally(IllegalStateException(error ?: "Erreur setLocalDescription"))
                }
            },
            tunedOffer
        )
        setLocalDeferred.await()

        // Attendre la collecte ICE (STUN/TURN) en parallèle de l'ouverture WebSocket
        withTimeoutOrNull(2_800L) {
            iceCompleteDeferred.await()
        }
        val finalOffer = pc.localDescription ?: tunedOffer

        val ws = wsDeferred.await()
        val offerPayload = buildJsonObject {
            put("sdp", finalOffer.description)
            put("type", "offer")
        }.toString()
        if (!ws.send(offerPayload)) {
            throw IllegalStateException("Échec envoi offre WebRTC Simli")
        }

        val remoteAnswer = withTimeoutOrNull(10_000L) {
            answerDeferred.await()
        } ?: throw IllegalStateException("Réponse WebRTC Simli non reçue")

        val setRemoteDeferred = CompletableDeferred<Boolean>()
        pc.setRemoteDescription(
            object : SdpObserver {
                override fun onCreateSuccess(p0: SessionDescription?) {}
                override fun onSetSuccess() { setRemoteDeferred.complete(true) }
                override fun onCreateFailure(p0: String?) {}
                override fun onSetFailure(error: String?) {
                    setRemoteDeferred.completeExceptionally(IllegalStateException(error ?: "Erreur setRemoteDescription"))
                }
            },
            remoteAnswer
        )
        setRemoteDeferred.await()
    }

    private fun ensureWebRtcInitialized() {
        synchronized(webrtcInitLock) {
            if (!peerFactoryInitialized) {
                synchronized(SimliVideoAvatarManager::class.java) {
                    if (!peerFactoryInitialized) {
                        val options = PeerConnectionFactory.InitializationOptions.builder(appContext)
                            .setEnableInternalTracer(false)
                            .createInitializationOptions()
                        PeerConnectionFactory.initialize(options)
                        peerFactoryInitialized = true
                    }
                }
            }
            if (eglBase == null) {
                eglBase = EglBase.create(null, EglBase.CONFIG_RGBA)
            }
            val eglCtx = eglBase!!.eglBaseContext
            if (audioDeviceModule == null) {
                val builder = JavaAudioDeviceModule.builder(appContext)
                    .setUseHardwareAcousticEchoCanceler(false)
                    .setUseHardwareNoiseSuppressor(false)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    builder.setAudioAttributes(
                        android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                }
                audioDeviceModule = builder.createAudioDeviceModule()
            }
            if (peerConnectionFactory == null) {
                peerConnectionFactory = PeerConnectionFactory.builder()
                    .setAudioDeviceModule(audioDeviceModule)
                    .setVideoDecoderFactory(SoftwareFirstVideoDecoderFactory(eglCtx))
                    .setVideoEncoderFactory(SoftwareVideoEncoderFactory())
                    .createPeerConnectionFactory()
            }
        }
    }

    private fun requestSessionToken(apiKey: String, faceId: String): String {
        val bodyJson = buildJsonObject {
            put("faceId", faceId)
            put("handleSilence", true)
            put("maxSessionLength", 600)
            put("maxIdleTime", 180)
        }.toString()

        val req = Request.Builder()
            .url("$SIMLI_REST_BASE/compose/token")
            .header("x-simli-api-key", apiKey)
            .post(bodyJson.toRequestBody(JSON_MEDIA))
            .build()

        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw SimliApiHttpException(
                    httpCode = resp.code,
                    rawBody = raw,
                    message = "Simli token HTTP ${resp.code}: ${raw.take(180)}"
                )
            }
            val root = jsonParser.parseToJsonElement(raw).jsonObject
            val token = root["session_token"]?.jsonPrimitive?.contentOrNull
                ?: root["sessionToken"]?.jsonPrimitive?.contentOrNull
            if (token.isNullOrBlank()) {
                throw IllegalStateException("session_token Simli absent")
            }
            return token
        }
    }

    private fun requestIceServersWithFailover(candidateKeys: List<String>): List<PeerConnection.IceServer> {
        for (key in candidateKeys) {
            val servers = requestIceServers(key, failSilentlyOnAuth = false)
            if (servers != null) {
                return servers
            }
        }
        return listOf(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer())
    }

    private fun requestIceServers(
        apiKey: String,
        failSilentlyOnAuth: Boolean = true
    ): List<PeerConnection.IceServer>? {
        val result = mutableListOf<PeerConnection.IceServer>()
        try {
            val req = Request.Builder()
                .url("$SIMLI_REST_BASE/compose/ice")
                .header("x-simli-api-key", apiKey)
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val raw = resp.body?.string().orEmpty()
                    val parsed = jsonParser.parseToJsonElement(raw)
                    val array: JsonArray? = when (parsed) {
                        is JsonArray -> parsed
                        is JsonObject -> parsed["iceServers"] as? JsonArray
                        else -> null
                    }
                    array?.forEach { el ->
                        val obj = el as? JsonObject ?: return@forEach
                        val urlsList = when (val u = obj["urls"]) {
                            is JsonPrimitive -> listOfNotNull(u.contentOrNull)
                            is JsonArray -> u.mapNotNull { it.jsonPrimitive.contentOrNull }
                            else -> emptyList()
                        }
                        if (urlsList.isNotEmpty()) {
                            val builder = PeerConnection.IceServer.builder(urlsList)
                            obj["username"]?.jsonPrimitive?.contentOrNull?.let { builder.setUsername(it) }
                            obj["credential"]?.jsonPrimitive?.contentOrNull?.let { builder.setPassword(it) }
                            result.add(builder.createIceServer())
                        }
                    }
                } else if (!failSilentlyOnAuth && isSimliQuotaOrAuthError(resp.code, null)) {
                    ApiKeyManager.markSimliKeyFailure(apiKey, resp.code, "ICE HTTP ${resp.code}")
                    return null
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Récupération ICE Simli en repli STUN : ${t.message}")
        }
        if (result.isEmpty()) {
            result.add(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer())
        }
        return result
    }

    private fun startSpeakStateWatchdog() {
        speakStateWatchdogJob?.cancel()
        speakStateWatchdogJob = scope.launch {
            while (isActive.get() && _isAvatarSpeaking.value) {
                delay(300L)
                val now = System.currentTimeMillis()
                val silentSinceExpectedEnd = expectedSimliPlaybackEndAtMs in 1L..now &&
                    (now - expectedSimliPlaybackEndAtMs) > 1_800L
                val silentSinceSpeakStart = expectedSimliPlaybackEndAtMs == 0L &&
                    avatarSpeakStartedAtMs > 0L &&
                    (now - avatarSpeakStartedAtMs) > 2_500L
                if (silentSinceExpectedEnd || silentSinceSpeakStart) {
                    Log.w(TAG, "Watchdog parole Simli expiré -> déblocage état speaking")
                    _isAvatarSpeaking.value = false
                    expectedSimliPlaybackEndAtMs = 0L
                    break
                }
            }
        }
    }

    fun sendGeminiPcm24k(pcm24kBytes: ByteArray) {
        if (!isStreamingAudioReady() || pcm24kBytes.isEmpty()) return
        val ws = webSocket ?: return
        if (ws.queueSize() > 512_000L) return
        val pcm16k = resample24kTo16kPcm(pcm24kBytes)
        if (pcm16k.isEmpty()) return
        val now = System.currentTimeMillis()
        if (avatarSpeakStartedAtMs == 0L) {
            avatarSpeakStartedAtMs = now
        }
        val chunkDurationMs = (pcm16k.size * 1000L) / (16_000L * 2L)
        expectedSimliPlaybackEndAtMs = maxOf(now, expectedSimliPlaybackEndAtMs) + chunkDurationMs
        try {
            val maxFrameBytes = 4_800 // ~150 ms à 16 kHz mono 16-bit
            if (pcm16k.size <= maxFrameBytes) {
                ws.send(ByteString.of(*pcm16k))
            } else {
                var offset = 0
                while (offset < pcm16k.size && isStreamingAudioReady()) {
                    val len = minOf(maxFrameBytes, pcm16k.size - offset) and 0x7FFFFFFE
                    if (len <= 0) break
                    ws.send(pcm16k.toByteString(offset, len))
                    offset += len
                }
            }
            lastAudioSentToSimliAtMs = now
        } catch (t: Throwable) {
            Log.w(TAG, "Envoi PCM vers Simli échoué : ${t.message}")
        }
    }

    fun skipPendingAudio() {
        val now = System.currentTimeMillis()
        val shouldSkip = shouldSendSimliSkip(
            isActive = isActive.get(),
            isAvatarSpeaking = _isAvatarSpeaking.value,
            expectedPlaybackEndAtMs = expectedSimliPlaybackEndAtMs,
            lastSkipSentAtMs = lastSkipSentAtMs,
            nowMs = now
        )
        speakStateWatchdogJob?.cancel()
        expectedSimliPlaybackEndAtMs = 0L
        avatarSpeakStartedAtMs = 0L
        _isAvatarSpeaking.value = false
        if (!shouldSkip) return
        lastSkipSentAtMs = now
        try {
            webSocket?.send("SKIP")
            lastAudioSentToSimliAtMs = now
        } catch (_: Throwable) {}
    }

    private fun cleanupConnectionOnly(asyncDispose: Boolean = false) {
        mediaWatchdogJob?.cancel()
        mediaWatchdogJob = null
        streamHealthWatchdogJob?.cancel()
        streamHealthWatchdogJob = null
        iceDisconnectGraceJob?.cancel()
        iceDisconnectGraceJob = null
        speakStateWatchdogJob?.cancel()
        speakStateWatchdogJob = null
        expectedSimliPlaybackEndAtMs = 0L
        avatarSpeakStartedAtMs = 0L
        liveSinceAtMs = 0L
        lastVideoFrameAtMs = 0L
        lastAudioSentToSimliAtMs = 0L
        isReadyForAudio.set(false)
        isIceConnected.set(false)
        hasFirstVideoFrame.set(false)
        _isAvatarSpeaking.value = false
        try { probedVideoTrack?.removeSink(frameProbeSink) } catch (_: Throwable) {}
        probedVideoTrack = null
        _remoteVideoTrack.value = null
        val wsToClose = webSocket
        webSocket = null
        val pcToClose = peerConnection
        peerConnection = null
        if (wsToClose != null || pcToClose != null) {
            if (asyncDispose) {
                webrtcTeardownExecutor.execute {
                    try { wsToClose?.close(1000, "Closed") } catch (_: Throwable) {}
                    try { pcToClose?.close() } catch (_: Throwable) {}
                    try { pcToClose?.dispose() } catch (_: Throwable) {}
                }
            } else {
                try { wsToClose?.close(1000, "Closed") } catch (_: Throwable) {}
                try { pcToClose?.close() } catch (_: Throwable) {}
                try { pcToClose?.dispose() } catch (_: Throwable) {}
            }
        }
    }

    fun stop() {
        isActive.set(false)
        isReconnecting.set(false)
        reconnectJob?.cancel()
        reconnectJob = null
        connectJob?.cancel()
        connectJob = null
        cleanupConnectionOnly(asyncDispose = true)
        _state.value = SimliAvatarState.IDLE
        try { scope.cancel() } catch (_: Throwable) {}
    }

    fun release() {
        isActive.set(false)
        isReconnecting.set(false)
        reconnectJob?.cancel()
        reconnectJob = null
        connectJob?.cancel()
        connectJob = null
        cleanupConnectionOnly(asyncDispose = true)
        _state.value = SimliAvatarState.IDLE
        try { scope.cancel() } catch (_: Throwable) {}
        val factoryToDispose: PeerConnectionFactory?
        val admToRelease: JavaAudioDeviceModule?
        val eglToRelease: EglBase?
        synchronized(webrtcInitLock) {
            factoryToDispose = peerConnectionFactory
            peerConnectionFactory = null
            admToRelease = audioDeviceModule
            audioDeviceModule = null
            eglToRelease = eglBase
            eglBase = null
        }
        webrtcTeardownExecutor.execute {
            try { factoryToDispose?.dispose() } catch (_: Throwable) {}
            try { admToRelease?.release() } catch (_: Throwable) {}
            try { eglToRelease?.release() } catch (_: Throwable) {}
        }
    }
}
