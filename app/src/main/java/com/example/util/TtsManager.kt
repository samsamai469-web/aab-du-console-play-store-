package com.example.util

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.audiofx.Visualizer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.example.data.local.ApiKeyManager
import com.example.data.remote.DirectContentInput
import com.example.data.remote.DirectPartInput
import com.example.data.remote.DirectSpeechConfig
import com.example.data.remote.GeminiApiHttpException
import com.example.data.remote.GoogleGeminiDirectClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt

class TtsManager(context: Context) : TextToSpeech.OnInitListener {
    private val appContext: Context = context.applicationContext
    private var tts: TextToSpeech? = null
    private var mediaPlayer: MediaPlayer? = null
    @Volatile
    private var activeAudioTrack: AudioTrack? = null
    private var audioVisualizer: Visualizer? = null
    private val audioManager by lazy {
        appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    private var audioFocusRequest: AudioFocusRequest? = null
    private var isReady = false
    @Volatile
    private var isNeuralPlaying = false
    private var currentSpeechRate: Float = 1.0f

    private val _ttsSoundLevel = MutableStateFlow(0f)
    val ttsSoundLevel: StateFlow<Float> = _ttsSoundLevel.asStateFlow()

    private val _ttsPlaybackProgress = MutableStateFlow(-1f)
    val ttsPlaybackProgress: StateFlow<Float> = _ttsPlaybackProgress.asStateFlow()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var speechJob: Job? = null
    private val activeSpeechGeneration = AtomicLong(0L)

    companion object {
        // Modèles Google Gemini TTS officiels via API directe Google (voix masculine jeune et naturelle "Puck")
        private const val PRIMARY_TTS_MODEL = "gemini-3.8-flash-tts"
        private const val SECONDARY_TTS_MODEL = "gemini-3.8-flash-lite-tts"
        private const val TERTIARY_TTS_MODEL = "gemini-3.1-flash-tts-preview"
        private const val FALLBACK_TTS_MODEL = "gemini-2.5-flash-preview-tts"
        private const val UNIFIED_GOOGLE_MALE_VOICE = "Puck"
        private const val CACHE_PREFIX = "sam_tts_google_v11_"
        private const val FIRST_CHUNK_TIMEOUT_MS = 12_000L
        private const val PER_MODEL_FIRST_CHUNK_TIMEOUT_MS = 3_200L
        private const val INTER_CHUNK_STALL_TIMEOUT_MS = 4_500L
        private const val NEURAL_COOLDOWN_MS = 30_000L
        private const val MAX_CONSECUTIVE_NEURAL_FAILURES = 2

        @Volatile
        private var preferredWorkingTtsModel: String? = null
        private val unavailableTtsModels = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

        @Volatile
        private var consecutiveNeuralFailures: Int = 0

        @Volatile
        private var lastNeuralFailureTimeMs: Long = 0L

        private val activeInstances = java.util.Collections.synchronizedSet(
            java.util.Collections.newSetFromMap(java.util.WeakHashMap<TtsManager, Boolean>())
        )

        @Volatile
        var isGlobalTtsSpeaking: Boolean = false
            private set

        @Volatile
        var lastGlobalTtsEndTimeMs: Long = 0L
            private set

        fun isAnyTtsSpeakingOrCoolingDown(guardMs: Long = 480L): Boolean {
            if (isGlobalTtsSpeaking) return true
            val anyInstanceSpeaking = synchronized(activeInstances) {
                activeInstances.any { it.isSpeaking() }
            }
            if (anyInstanceSpeaking) return true
            val elapsed = System.currentTimeMillis() - lastGlobalTtsEndTimeMs
            return lastGlobalTtsEndTimeMs > 0L && elapsed in 0..guardMs
        }

        fun stopAllActiveTts() {
            isGlobalTtsSpeaking = false
            val snapshot = synchronized(activeInstances) { activeInstances.toList() }
            snapshot.forEach { instance ->
                try {
                    instance.stop()
                } catch (_: Exception) {}
            }
        }

        internal fun cleanSpeechText(rawText: String): String {
            val step1 = rawText
                .replace(Regex("(?i)\\[[^\\]]{1,80}\\]"), " ")
                .replace(Regex("(?i)\\([^)]*(voix|phon[ée]tique|prononciation|masculin|didascalie|ton\\s+chaleureux)[^)]*\\)"), " ")
                .replace(Regex("(?i)\\bChatGPT\\b"), "Sam AI")
                .replace(Regex("(?i)\\bOpenAI\\b"), "Sam AI")
                .replace(Regex("(?i)\\b(je\\s+m'appelle|je\\s+suis|mon\\s+nom\\s+est|il\\s+s'appelle)\\s+Nova\\b"), "$1 Sam AI")
                .replace(Regex("(?i)\\bvoix\\s+(masculine|d'homme)(\\s+claire)?(\\s+et\\s+phon[ée]tiques?)?(\\s*,\\s*(naturelle|pos[ée]e|chaleureuse|en\\s+fran[çc]ais[^:\\n]*))?\\s*[:\\-,]?\\s*"), "")
                .replace(Regex("(?i)\\blis\\s+cette\\s+phon[ée]tique[^:\\n]*[:\\-,]?\\s*"), "")
                .replace(Regex("(?i)(?:^|\\n)\\s*(phon[ée]tiques?|prononciation|didascalie)\\s*[:\\-,]?\\s*"), " ")

            val filtered = buildString(step1.length) {
                for (ch in step1) {
                    when {
                        Character.isSurrogate(ch) -> append(' ')
                        ch in '\u2600'..'\u27BF' -> append(' ')
                        ch in "*#_~`^[]{}<>|\\«»\"“”•" -> append(' ')
                        else -> append(ch)
                    }
                }
            }

            return filtered
                .replace(Regex("([^.!?…,;:])\\s*\\n+\\s*"), "$1, ")
                .replace(Regex("\\s*/\\s*"), ", ")
                .replace("...", ", ")
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        fun formatPhoneticGuide(rawText: String, language: String = "Mooré"): String {
            val trimmed = rawText.trim()
            if (trimmed.isBlank()) return ""
            val l = language.lowercase(Locale.ROOT)
            val converter: (String) -> String = when {
                l.contains("dioula") || l.contains("jula") || l == "dyu" -> ::toDioulaSpokenPhonetics
                l.contains("haoussa") || l.contains("hausa") || l == "ha" -> ::toHausaSpokenPhonetics
                else -> ::toMooreSpokenPhonetics
            }
            val parts = trimmed.split(Regex("\\s*/\\s*"))
                .map { part ->
                    val cleaned = part.replace(Regex("[*#_~`^\\[\\]{}<>|\\\\«»\"“”•]"), " ")
                        .replace(Regex("\\s+"), " ")
                        .trim()
                    if (cleaned.isBlank()) "" else converter(cleaned)
                }
                .filter { it.isNotBlank() }
                .distinct()
            return parts.joinToString(" / ")
        }

        fun toMooreSpokenPhonetics(rawText: String): String {
            var text = java.text.Normalizer.normalize(rawText, java.text.Normalizer.Form.NFC)
                .replace('’', '\'')
                .replace('‘', '\'')

            text = text.replace(Regex("\\([^)]*\\)"), " ")
            text = text
                .replace(Regex("[*#_~`^\\[\\]{}<>|\\\\«»\"“”•–—]"), " ")
                .replace(Regex("[:;]"), ", ")

            val frenchAndEnglishLeaks = listOf(
                Regex("(?i)\\bcomment\\s+ça\\s+va\\b") to "lafi bala",
                Regex("(?i)\\bça\\s+va\\s+bien\\b") to "lafi bala",
                Regex("(?i)\\bmerci\\s+beaucoup\\b") to "barka wousgô",
                Regex("(?i)\\b(bonjour|salut|hello|hi)\\b") to "né i béogô",
                Regex("(?i)\\bbonsoir\\b") to "né i zabré",
                Regex("(?i)\\b(merci|thanks|thank\\s+you)\\b") to "barka",
                Regex("(?i)\\b(d'accord|bien\\s+sûr|oui|yes|okay|ok)\\b") to "nyé",
                Regex("(?i)\\b(non|no)\\b") to "ayô",
                Regex("(?i)\\b(parce\\s+que|car|because)\\b") to "bala",
                Regex("(?i)\\b(mais|but)\\b") to "la",
                Regex("(?i)\\b(donc|alors)\\b") to "bî",
                Regex("(?i)\\b(aujourd'hui|today)\\b") to "rounda",
                Regex("(?i)\\b(demain|tomorrow)\\b") to "béogô",
                Regex("(?i)\\b(hier|yesterday)\\b") to "zamè",
                Regex("(?i)\\b(maintenant|now)\\b") to "marsa"
            )
            for ((pattern, replacement) in frenchAndEnglishLeaks) {
                text = text.replace(pattern, replacement)
            }

            text = text
                .replace(Regex("(?i)\\bmp\\b"), "mame pa")
                .replace(Regex("(?i)\\bmb\\b"), "mame ba")
                .replace(Regex("(?i)\\bnd\\b"), "na dô")
                .replace(Regex("(?i)\\bnk\\b"), "na kô")
                .replace(Regex("(?i)\\bnt\\b"), "na tô")
                .replace(Regex("(?i)\\bng\\b"), "na gô")
                .replace(Regex("(?i)\\bm['’]?(?!ma\\b|ba+ba\\b|na\\b|data\\b|d[eé]bda\\b)([pbftkszdgvyrl])([aàâeéèêiîoôuùûʋɩɛãẽĩõũū])"), "mame $1$2")
                .replace(Regex("(?i)\\bn['’]?(?!ye\\b)([pbftkszdgvyrl])([aàâeéèêiîoôuùûʋɩɛãẽĩõũū])"), "na $1$2")

            val exactReplacements = listOf(
                Regex("(?i)\\by[ĩi]?beo+g?o?\\s+kibar[eé]\\b") to "yibéo kibaré",
                Regex("(?i)\\byi\\s+beo+g?o?\\s+kibar[eé]\\b") to "yibéo kibaré",
                Regex("(?i)\\by[ĩi]?beo+g?\\b") to "yibéo",
                Regex("(?i)\\bnii?\\s+y?i?\\s*beo+go\\b") to "ni yibéogô",
                Regex("(?i)\\bne\\s+y?i?\\s*beo+go\\b") to "ni yibéogô",
                Regex("(?i)\\bza+br[eé]?\\s+kibar[eé]\\b") to "zaabré kibaré",
                Regex("(?i)\\bnii?\\s+za+br[eé]?\\b") to "ni zaabré",
                Regex("(?i)\\bne\\s+y?\\s*za+br[eé]?\\b") to "ni zaabré",
                Regex("(?i)\\bw[ĩi]nd?ga\\s+kibar[eé]\\b") to "winn-dga kibaré",
                Regex("(?i)\\bnii?\\s+w[ĩi]nd?ga\\b") to "ni winn-dga",
                Regex("(?i)\\bne\\s+y?\\s*w[ĩi]nd?ga\\b") to "ni winn-dga",
                Regex("(?i)\\bw[ĩi]ndg\\b") to "winn-dg",
                Regex("(?i)\\by[ʋu]ngo\\s+kibar[eé]\\b") to "youngô kibaré",
                Regex("(?i)\\bnii?\\s*y[ʋu]ngo\\b") to "ni youngô",
                Regex("(?i)\\bne\\s+y?\\s*y[ʋu]+ngo\\b") to "ni youngô",
                Regex("(?i)\\bne\\s+y\\s+k[ʋu]+ngo\\b") to "né i koungô",
                Regex("(?i)\\bne\\s+y\\s+t[ʋu]+ma\\b") to "né i touma",
                Regex("(?i)\\bwind\\s+da\\s+ganeg\\s+laafi\\b") to "ouènda ganèg lafi",
                Regex("(?i)\\bw[ẽe]nd\\s+na\\s+g[ãa]neg\\s+laafi\\b") to "ouènda ganèg lafi",
                Regex("(?i)\\bneew[ôo]g[ôo]\\b") to "né ouôgô",
                Regex("(?i)\\bne\\s+y?\\s*wao+ngo\\b") to "né ouaongô",
                Regex("(?i)\\bya+\\s+so+n?ma\\b") to "ya sôma",
                Regex("(?i)\\bya+\\s+s[õo]ama\\b") to "ya sôma",
                Regex("(?i)\\blaafi\\s+bala\\b") to "lafi bala",
                Regex("(?i)\\blaafi\\s+be+me\\b") to "lafi bémé",
                Regex("(?i)\\blaafi\\b") to "lafi",
                Regex("(?i)\\bkibar[eé]\\b") to "kibaré",
                Regex("(?i)\\bw[ëẽe]nd[-\\s]*na\\s+k[ôõo][-\\s]*d\\s+ninda+r[eé]\\b") to "ouènda kôd nindaaré",
                Regex("(?i)\\bninda+r[eé]\\b") to "nindaaré",
                Regex("(?i)\\bzom[-\\s]*ko+m\\b") to "zôm kôm",
                Regex("(?i)\\bs[êẽe]n\\s+na\\s+be\\b") to "sèn na bé",
                Regex("(?i)\\br[ũu]nd[ãa]\\s+kiba+ya\\b") to "rounda kibaya",
                Regex("(?i)\\bm\\s+nan\\s+gounsam\\b") to "m'na goussôm",
                Regex("(?i)\\bm\\s+na\\s+n\\s+g[ʋu]same\\b") to "m'na goussôm",
                Regex("(?i)\\bm\\s+data\\s+ligdi\\b") to "m'data ligdi",
                Regex("(?i)\\bm\\s+debda\\s+zakin\\s+wan\\b") to "m'débda zakouan",
                Regex("(?i)\\bm\\s+debda\\s+zak[ẽe]\\s+w[ãa]\\b") to "m'débda zakouan",
                Regex("(?i)\\bm\\s+debda\\s+zakin\\b") to "m'débda zakouan",
                Regex("(?i)\\bm['’\\s]*ba+ba\\b") to "m'baaba",
                Regex("(?i)\\bm['’\\s]*ma\\b") to "m'ma",
                Regex("(?i)\\bnin[-\\s]*k[ẽêe]+ma\\b") to "ninkéma",
                Regex("(?i)\\bnikieman\\b") to "ninkéma",
                Regex("(?i)\\bpoug\\s+y[ãa]+nga\\b") to "poug yanga",
                Regex("(?i)\\bp[ʋu]g[-\\s]*y[ãa]+nga\\b") to "poug yanga",
                Regex("(?i)\\bpoug\\s+sada\\b") to "pouksada",
                Regex("(?i)\\bp[ʋu]g[-\\s]*sadga\\b") to "pouksada",
                Regex("(?i)\\bp[ùʋu]g[-\\s]*roags[áa]\\b") to "pougroaksa",
                Regex("(?i)\\bkakouada\\b") to "kakouada",
                Regex("(?i)\\bka[-\\s]*koaadga\\b") to "kakouada",
                Regex("(?i)\\btandaogo\\b") to "tandaogô",
                Regex("(?i)\\brawa\\b") to "raoua",
                Regex("(?i)\\braoa\\b") to "raoua",
                Regex("(?i)\\bpaga\\b") to "paga",
                Regex("(?i)\\bbi+ga\\b") to "biga",
                Regex("(?i)\\bmaa+m\\b") to "maam",
                Regex("(?i)\\bf[õoô]+\\b") to "fô",
                Regex("(?i)\\btond\\b") to "tôndô",
                Regex("(?i)\\bt[õo]ndo?\\b") to "tôndô",
                Regex("(?i)\\bra+ga\\b") to "raga",
                Regex("(?i)\\bmonteur\\b") to "montèèr",
                Regex("(?i)\\bm[õo]nte+re\\b") to "montèèr",
                Regex("(?i)\\bmonbile\\b") to "môbil",
                Regex("(?i)\\bm[õo]billi\\b") to "môbil",
                Regex("(?i)\\bpnous\\b") to "pinou",
                Regex("(?i)\\bp[ĩi]nu\\b") to "pinou",
                Regex("(?i)\\bnanwoudre\\b") to "nanwoudré",
                Regex("(?i)\\bnaoodre\\b") to "naoudré",
                Regex("(?i)\\bneoodre\\b") to "néodré",
                Regex("(?i)\\bwe+fo\\b") to "ouéfô",
                Regex("(?i)\\bmoncoroni\\b") to "monkôrôni",
                Regex("(?i)\\bfo[ūu]gou\\b") to "fougou",
                Regex("(?i)\\bfu+gu\\b") to "fougou",
                Regex("(?i)\\bson\\s+ka+m\\b") to "sonkaam",
                Regex("(?i)\\bbidou\\b") to "bidou",
                Regex("(?i)\\bb[ĩi]du\\b") to "bidou",
                Regex("(?i)\\bmougne\\b") to "mouyi",
                Regex("(?i)\\bmui\\b") to "mouyi",
                Regex("(?i)\\bbeinga\\b") to "bènga",
                Regex("(?i)\\bb[ẽe]nga\\b") to "bènga",
                Regex("(?i)\\btouayga\\b") to "touayga",
                Regex("(?i)\\bb[ãa]?nga\\b") to "banga",
                Regex("(?i)\\bya+gre\\b") to "yagré",
                Regex("(?i)\\bsa+me\\b") to "samé",
                Regex("(?i)\\bs[êẽe]n\\s+ka\\s+be\\b") to "sèn ka bé",
                Regex("(?i)\\bs[ĩi]+fu\\b") to "sifou",
                Regex("(?i)\\bwesbo\\b") to "ouésbô",
                Regex("(?i)\\bwese\\b") to "ouéssé",
                Regex("(?i)\\by[ôõo]sgre\\b") to "yôsgré",
                Regex("(?i)\\by[âãa]gme\\b") to "yagmé",
                Regex("(?i)\\bsake\\b") to "saké",
                Regex("(?i)\\bdoge\\b") to "rôgué",
                Regex("(?i)\\broge\\b") to "rôgué",
                Regex("(?i)\\bmaa?ne\\b") to "mané",
                Regex("(?i)\\blagme\\b") to "lagmé",
                Regex("(?i)\\by[âãa]+ge\\b") to "yagué",
                Regex("(?i)\\br[ôõo]dbo\\b") to "rôdbô",
                Regex("(?i)\\br[àa]+da\\b") to "rada",
                Regex("(?i)\\bra+bo\\b") to "rabô",
                Regex("(?i)\\byagle\\b") to "yaglé",
                Regex("(?i)\\bsoge\\b") to "sôgué",
                Regex("(?i)\\bba+s[èe]\\b") to "bassé",
                Regex("(?i)\\bpao+ngo\\b") to "paongô",
                Regex("(?i)\\bmanesem\\b") to "mansèm",
                Regex("(?i)\\bpa+sga\\b") to "pasga",
                Regex("(?i)\\bpa+se\\b") to "passé",
                Regex("(?i)\\bk[êẽ]\\b") to "kin",
                Regex("(?i)\\bw[ũuʋ]mdame\\b") to "woumdamé",
                Regex("(?i)\\bwoumdam[eé]\\b") to "woumdamé",
                Regex("(?i)\\bw[ũuʋ]m\\b") to "woum",
                Regex("(?i)\\byeelame\\b") to "yélamé",
                Regex("(?i)\\bwaame\\b") to "ouamé",
                Regex("(?i)\\bk[ẽe]ngame\\b") to "kèngamé",
                Regex("(?i)\\bmaaname\\b") to "manamé",
                Regex("(?i)\\bnongame\\b") to "nongamé",
                Regex("(?i)\\bs[õo]ngdame\\b") to "songdamé",
                Regex("(?i)\\bt[ʋu]mdame\\b") to "toumdamé",
                Regex("(?i)\\bmiime\\b") to "mimé",
                Regex("(?i)\\bbeeme\\b") to "bémé",
                Regex("(?i)\\bgom-biiga\\b") to "gom biga",
                Regex("(?i)\\bgom-y\\b") to "gomé",
                Regex("(?i)\\bgomyi\\b") to "gomé",
                Regex("(?i)\\bkelg-y\\b") to "kèlgui",
                Regex("(?i)\\bges-y\\b") to "guèssé",
                Regex("(?i)\\bz[ĩi]nd-y\\b") to "zindî",
                Regex("(?i)\\bk[ẽe]-y\\b") to "kèy",
                Regex("(?i)\\bwa-y\\b") to "ouaï",
                Regex("(?i)\\bn['’-]?y[eéẽ]\\b") to "nyé",
                Regex("(?i)\\bk[ôo]+m\\b") to "kôm",
                Regex("(?i)\\bb[ôõ]e\\b") to "boé",
                Regex("(?i)\\bt[ôõ]e\\b") to "toé",
                Regex("(?i)\\bs[ôõ]e\\b") to "soé",
                Regex("(?i)\\bw[ôõ]e\\b") to "ouoé",
                Regex("(?i)\\bw[ãa]n-w[ãa]n\\b") to "ouan ouan",
                Regex("(?i)\\bwan\\s+wan\\b") to "ouan ouan",
                Regex("(?i)\\bw[ãa]na\\b") to "ouana",
                Regex("(?i)\\bwoto\\b") to "ouotô",
                Regex("(?i)\\bmas-mas[ãa]\\b") to "mass massa",
                Regex("(?i)\\bmars[ãa]\\b") to "marsa",
                Regex("(?i)\\by[ĩi]nga\\b") to "yinga",
                Regex("(?i)\\bs[õo]ng-f\\b") to "songô fô",
                Regex("(?i)\\bs[õo]ng-m\\b") to "songô ma",
                Regex("(?i)\\bs[õo]ng-d\\b") to "songô dô",
                Regex("(?i)\\bs[õo]ng\\s+fo\\b") to "songô fô",
                Regex("(?i)\\bs[õo]ngo\\b") to "songô",
                Regex("(?i)\\bs[õo]ng\\b") to "songô",
                Regex("(?i)\\bnong-f\\b") to "nongô fô",
                Regex("(?i)\\bnong-m\\b") to "nongô ma",
                Regex("(?i)\\bnong\\b") to "nongô",
                Regex("(?i)\\bk[ôõ]-f\\b") to "kô fô",
                Regex("(?i)\\bk[ôõ]-m\\b") to "kô ma",
                Regex("(?i)\\bk[ôõ]-d\\b") to "kô dô",
                Regex("(?i)\\br[ũu]nd[ãa]\\b") to "rounda",
                Regex("(?i)\\broundan?\\b") to "rounda",
                Regex("(?i)\\by[ãa]mba\\b") to "yamba",
                Regex("(?i)\\by[ãa]mb\\b") to "yamb",
                Regex("(?i)\\bb[ãa]mba?\\b") to "bamba",
                Regex("(?i)\\bw[ẽe]n+aa?m\\b") to "@#WNN3@#",
                Regex("(?i)\\bw[ẽe]nde\\b") to "ouèndé",
                Regex("(?i)\\bw[ẽe]nd\\b") to "ouènd",
                Regex("(?i)\\bnaa+ba\\b") to "naba",
                Regex("(?i)\\bp[ʋu]+sda\\b") to "pousda",
                Regex("(?i)\\bw[ʋu]sgo\\b") to "wousgô",
                Regex("(?i)\\bwousgo\\b") to "wousgô",
                Regex("(?i)\\bousgo\\b") to "wousgô",
                Regex("(?i)\\bs[ʋu]ka\\b") to "souka",
                Regex("(?i)\\bs[õo]ama\\b") to "sôma",
                Regex("(?i)\\bs[ɩi]da\\b") to "sida",
                Regex("(?i)\\bt[ʋu]+ma\\b") to "touma",
                Regex("(?i)\\by[ʋu]+re\\b") to "youré",
                Regex("(?i)\\by[ʋu]+r\\b") to "youré",
                Regex("(?i)\\bf[ʋu]+go\\b") to "fougô",
                Regex("(?i)\\bk[ʋu]+ngo\\b") to "koungô",
                Regex("(?i)\\bb[ʋu]+du\\b") to "boudou",
                Regex("(?i)\\bd[ʋu]+niya\\b") to "douniya",
                Regex("(?i)\\bd[ûũu]nd[âãa]\\b") to "dounda",
                Regex("(?i)\\bb[ɩi]\\b") to "bî",
                Regex("(?i)\\bn[ɩi]+bo\\b") to "nibô",
                Regex("(?i)\\bn[ɩi]n-buiidu\\b") to "nin bouïdou",
                Regex("(?i)\\bk[ẽe]ng\\b") to "kèngué",
                Regex("(?i)\\bb[ãa]ngre\\b") to "bangré",
                Regex("(?i)\\bb[ãa]ng\\b") to "bangué",
                Regex("(?i)\\bbeoog[ẽe]\\b") to "béoguin",
                Regex("(?i)\\bbeo+go\\b") to "béogô",
                Regex("(?i)\\bzaam[ẽe]\\b") to "zamin",
                Regex("(?i)\\btaoo+re\\b") to "taoré",
                Regex("(?i)\\bpore\\b") to "poré",
                Regex("(?i)\\byelle\\b") to "yèllé",
                Regex("(?i)\\byel-b[ʋu]n\\b") to "yèl boune",
                Regex("(?i)\\bmoaaga\\b") to "moaga",
                Regex("(?i)\\bmooose\\b") to "mossé",
                Regex("(?i)\\basoe\\b") to "assoé",
                Regex("(?i)\\bkaseto\\b") to "kassétô",
                Regex("(?i)\\bnasaara\\b") to "nassara",
                Regex("(?i)\\bleokre\\b") to "léokré",
                Regex("(?i)\\bgomde\\b") to "gomdé",
                Regex("(?i)\\bmam\\b") to "mame",
                Regex("(?i)\\bburkina\\s+faso\\b") to "Burkina Faso",
                Regex("(?i)\\bsam\\s+ai\\b") to "Sam",
                Regex("(?i)\\bsam\\s+a\\s+i\\b") to "Sam",
                Regex("(?i)\\bsam\\b") to "Sam"
            )

            for ((pattern, replacement) in exactReplacements) {
                text = text.replace(pattern, replacement)
            }

            text = text
                .replace(Regex("(?i)([a-zɩʋɛãẽĩõũūéèêôâû])-y\\b"), "$1y")
                .replace(Regex("(?i)([a-zɩʋɛãẽĩõũūéèêôâû])-f\\b"), "$1 fô")
                .replace(Regex("(?i)([a-zɩʋɛãẽĩõũūéèêôâû])-d\\b"), "$1 dô")
                .replace(Regex("(?i)([a-zɩʋɛãẽĩõũūéèêôâû])-m\\b"), "$1 ma")
                .replace(Regex("(?i)([a-zɩʋɛãẽĩõũūéèêôâû])-a\\b"), "$1 a")
                .replace(Regex("(?i)([a-zɩʋɛãẽĩõũūéèêôâû])-b\\b"), "$1 ba")
                .replace("winn-dga", "@#WNN1@#")
                .replace("winn-dg", "@#WNN2@#")
                .replace("-", " ")

            text = text
                .replace(Regex("(?i)(?<![\\p{L}'])y(?![\\p{L}'])"), "i")
                .replace(Regex("(?i)(?<![\\p{L}'])m(?![\\p{L}'])"), "mame")
                .replace(Regex("(?i)(?<![\\p{L}'])n(?![\\p{L}'])"), "na")
                .replace(Regex("(?i)\\bf\\b"), "fô")
                .replace(Regex("(?i)\\bd\\b"), "dô")
                .replace(Regex("(?i)\\bb\\b"), "ba")
                .replace(Regex("(?i)\\bfo\\b"), "fô")
                .replace(Regex("(?i)\\bdo\\b"), "dô")
                .replace(Regex("(?i)\\bto\\b"), "tô")
                .replace(Regex("(?i)\\bko\\b"), "kô")
                .replace(Regex("(?i)\\bso\\b"), "sô")
                .replace(Regex("(?i)\\bno\\b"), "nô")
                .replace(Regex("(?i)\\bgo\\b"), "gô")
                .replace(Regex("(?i)\\bbo\\b"), "bô")

            // Diphtongues et lettres spéciales avant la conversion syllabique
            text = text
                .replace(Regex("(?i)[ʋu]ɩ+"), "ouï")
                .replace(Regex("(?i)ɩi+|(?i)iɩ+"), "i")
                .replace("ū", "ou").replace("Ū", "Ou")
                .replace("ñ", "gn").replace("Ñ", "Gn")
                .replace("ɲ", "gn").replace("Ɲ", "Gn")
                .replace("ŋ", "ng").replace("Ŋ", "Ng")
                .replace("ɔɔ", "o").replace("ƆƆ", "O")
                .replace("ɔ", "o").replace("Ɔ", "O")
                .replace("ɓ", "b").replace("Ɓ", "B")
                .replace("ɗ", "d").replace("Ɗ", "D")
                .replace("ƙ", "k").replace("Ƙ", "K")
                .replace("ƴ", "y").replace("Ƴ", "Y")
                .replace("ë", "é").replace("Ë", "É")
                .replace("ò", "o").replace("Ò", "O")
                .replace("ù", "ou").replace("Ù", "Ou")
                .replace("ú", "ou").replace("Ú", "Ou")
                .replace("û", "ou").replace("Û", "Ou")
                .replace("á", "a").replace("Á", "A")
                .replace("í", "i").replace("Í", "I")
                .replace("îi", "î").replace("ÎI", "Î")
                .replace("êe", "è").replace("ÊE", "È")
                .replace("ên", "èn").replace("Ên", "Èn")
                .replace("êm", "èm").replace("Êm", "Èm")
                .replace("õe", "oé").replace("ÕE", "Oé")
                .replace("ôe", "oé").replace("ÔE", "Oé")
                .replace("ãe", "aé").replace("ÃE", "Aé")
                .replace("aoo", "ao").replace("AOO", "Ao")
                .replace("ʋʋ", "ou").replace("ƲƲ", "Ou")
                .replace("ʋ", "ou").replace("Ʋ", "Ou")
                .replace("ɩɩ", "i").replace("ƖƖ", "I")
                .replace("ɩ", "i").replace("Ɩ", "I")
                .replace("ɛɛ", "è").replace("ƐƐ", "È")
                .replace("ɛ", "è").replace("Ɛ", "È")
                .replace("âa", "a").replace("ÂA", "A")

            // Voyelles nasales contextuelles (évite les doublons "nn"/"nm" et préserve la nasalité avant voyelle)
            text = text
                .replace(Regex("ãa?(?=[mn][aàâeéèêiîoôuùûyɩʋɛ])"), "an-")
                .replace(Regex("ÃA?(?=[mn][aàâeéèêiîoôuùûyɩʋɛ])"), "An-")
                .replace(Regex("ãa?(?=[mn])"), "a")
                .replace(Regex("ÃA?(?=[mn])"), "A")
                .replace(Regex("ãa?(?=[eéèêiîoôuùûy])"), "an-")
                .replace(Regex("ÃA?(?=[eéèêiîoôuùûy])"), "An-")
                .replace("ãa", "an").replace("ÃA", "An")
                .replace("ã", "an").replace("Ã", "An")

                .replace(Regex("õo?(?=[mn][aàâeéèêiîoôuùûyɩʋɛ])"), "on-")
                .replace(Regex("ÕO?(?=[mn][aàâeéèêiîoôuùûyɩʋɛ])"), "On-")
                .replace(Regex("õo?(?=[mn])"), "o")
                .replace(Regex("ÕO?(?=[mn])"), "O")
                .replace(Regex("õo?(?=[aàâeéèêiîuùûy])"), "on-")
                .replace(Regex("ÕO?(?=[aàâeéèêiîuùûy])"), "On-")
                .replace("õo", "on").replace("ÕO", "On")
                .replace("õ", "on").replace("Õ", "On")

                .replace(Regex("ũu?(?=[mn][aàâeéèêiîoôuùûyɩʋɛ])"), "oun-")
                .replace(Regex("ŨU?(?=[mn][aàâeéèêiîoôuùûyɩʋɛ])"), "Oun-")
                .replace(Regex("ũu?(?=[mn])"), "ou")
                .replace(Regex("ŨU?(?=[mn])"), "Ou")
                .replace(Regex("ũu?(?=[aàâeéèêiîoôy])"), "oun-")
                .replace(Regex("ŨU?(?=[aàâeéèêiîoôy])"), "Oun-")
                .replace("ũu", "oun").replace("ŨU", "Oun")
                .replace("ũ", "oun").replace("Ũ", "Oun")

                .replace(Regex("ĩi?(?=[mn][aàâeéèêiîoôuùûyɩʋɛ])"), "in-")
                .replace(Regex("ĨI?(?=[mn][aàâeéèêiîoôuùûyɩʋɛ])"), "In-")
                .replace(Regex("ĩi?(?=[mn])"), "i")
                .replace(Regex("ĨI?(?=[mn])"), "I")
                .replace(Regex("ĩi?(?=[aàâeéèêoôuùûy])"), "in-")
                .replace(Regex("ĨI?(?=[aàâeéèêoôuùûy])"), "In-")
                .replace("ĩi", "in").replace("ĨI", "In")
                .replace("ĩ", "in").replace("Ĩ", "In")

                .replace(Regex("ẽe?(?=[mn][aàâeéèêiîoôuùûyɩʋɛ])"), "in-")
                .replace(Regex("ẼE?(?=[mn][aàâeéèêiîoôuùûyɩʋɛ])"), "In-")
                .replace(Regex("ẽe?(?=[mn])"), "è")
                .replace(Regex("ẼE?(?=[mn])"), "È")
                .replace(Regex("ẽe?(?=[aàâiîoôuùûy])"), "in-")
                .replace(Regex("ẼE?(?=[aàâiîoôuùûy])"), "In-")
                .replace("ẽe", "in").replace("ẼE", "In")
                .replace("ẽ", "in").replace("Ẽ", "In")

            text = text
                .replace(Regex("(?i)eoo+"), "éo")
                .replace(Regex("(?i)eo"), "éo")
                .replace(Regex("(?i)ee+"), "é")
                .replace(Regex("(?i)aa+"), "a")
                .replace(Regex("(?i)oo+"), "o")
                .replace(Regex("(?i)ii+"), "i")
                .replace(Regex("(?i)uu+"), "u")
                .replace(Regex("(?i)([aeo])y(?![aàâeéèêiîoôuùûyï])"), "$1ï")
                .replace(Regex("(?<![oOéÉgGqQ])u|(?<=[gGqQ])u(?![eéèêiîy])"), "ou")
                .replace(Regex("(?<![oOéÉgGqQ])U|(?<=[gGqQ])U(?![eéèêiîy])"), "Ou")
                .replace(Regex("(?<![oO])w([aàâeéèêiîoôò])"), "ou$1")
                .replace(Regex("(?<![oO])W([aàâeéèêiîoôò])"), "Ou$1")
                .replace(Regex("(?i)([bcdfghjklmnpqrstvwxz])en\\b"), "$1èn")
                .replace(Regex("(?i)em\\b"), "ème")
                .replace(Regex("(?i)em(?=[bcdfghjklpqrstvwxz])"), "èm")
                .replace(Regex("(?i)e([bcdfghjklmnpqrstvwxz]{2})"), "è$1")
                .replace(Regex("e(?=[bcdfghjklmnpqrstvwxz][aàâeéèêiîoôuùûy])"), "é")
                .replace(Regex("E(?=[bcdfghjklmnpqrstvwxz][aàâeéèêiîoôuùûy])"), "É")
                .replace(Regex("(?i)g([eéèi])"), "gu$1")
                .replace(Regex("(?i)([aàâeéèêiîoôuùûyï])s([aàâeéèêiîoôuùûyï])"), "$1ss$2")
                .replace(Regex("(?i)\\b(n|b|t|d|k|l|r|s|z|p|y)e\\b"), "$1é")
                .replace(Regex("(?i)([bcdfghjklnpqrstvwxz])e\\b"), "$1é")
                .replace(Regex("(?i)(?<!\\bma)([aàâeéèêiîoôuùûy])me\\b"), "$1mé")
                .replace(Regex("(?i)o\\b"), "ô")
                .replace(Regex("(?i)\\bbourkina\\s+fass?[oô]\\b"), "Burkina Faso")
                .replace(Regex("(?i)\\bburkina\\s+fass?[oô]\\b"), "Burkina Faso")
                .replace("@#WNN1@#", "ouinn-dga")
                .replace("@#WNN2@#", "ouinn-dg")
                .replace("@#WNN3@#", "ouèn-name")

            return text.replace(Regex("\\s+"), " ").trim()
        }

        fun toDioulaSpokenPhonetics(rawText: String): String {
            var text = java.text.Normalizer.normalize(rawText, java.text.Normalizer.Form.NFC)
                .replace('’', '\'')
                .replace('‘', '\'')
                .replace(Regex("\\([^)]*\\)"), " ")
                .replace(Regex("[*#_~`^\\[\\]{}<>|\\\\«»\"“”•–—]"), " ")
                .replace(Regex("[:;]"), ", ")

            val exactDioula = listOf(
                Regex("(?i)\\bi\\s+ni\\s+s[oɔ]g[oɔ]ma\\b") to "i ni sogoma",
                Regex("(?i)\\bi\\s+ni\\s+tilen\\b") to "i ni tilén",
                Regex("(?i)\\bi\\s+ni\\s+wula\\b") to "i ni oula",
                Regex("(?i)\\bi\\s+ni\\s+su\\b") to "i ni sou",
                Regex("(?i)\\bi\\s+ni\\s+ce\\b") to "i ni tché",
                Regex("(?i)\\ba\\s+ni\\s+ce\\b") to "a ni tché",
                Regex("(?i)\\baw\\s+ni\\s+ce\\b") to "aô ni tché",
                Regex("(?i)\\banitie\\b") to "a ni tché",
                Regex("(?i)\\bkossobe\\b") to "kossèbè",
                Regex("(?i)\\bkakene\\b") to "ka kènè",
                Regex("(?i)\\bthie\\b") to "tchè",
                Regex("(?i)\\bseguena\\b") to "séguéna",
                Regex("(?i)\\bkos[ɛe]b[ɛe]\\b") to "kossèbè",
                Regex("(?i)\\bk[ɛe]n[ɛe]\\b") to "kènè",
                Regex("(?i)\\bt[ɔo]{2,}r[ɔo]\\b") to "toro",
                Regex("(?i)\\bw[ɔo]{2,}r[ɔo]\\b") to "ouoro",
                Regex("(?i)\\bs[ɔo]{2,}ni\\b") to "soni",
                Regex("(?i)\\bs[ɔo]nna\\b") to "sonna",
                Regex("(?i)\\bk[ɔo]n[ɔo]nt[ɔo]n\\b") to "kononton",
                Regex("(?i)\\bwolonwula\\b") to "ouolon-ououla",
                Regex("(?i)\\bseegin\\b") to "séguin",
                Regex("(?i)\\bduuru\\b") to "dourou",
                Regex("(?i)\\bkelen\\b") to "kélèn",
                Regex("(?i)\\bk[ɛe]m[ɛe]\\b") to "kèmè",
                Regex("(?i)\\bhak[ɛe]to\\b") to "hakètô",
                Regex("(?i)\\bi\\s+dans[ɛe]\\b") to "i dansè",
                Regex("(?i)\\baw\\s+dans[ɛe]\\b") to "aô dansè",
                Regex("(?i)\\baw\\b") to "aô",
                Regex("(?i)\\bwa\\b") to "oua"
            )
            for ((pattern, replacement) in exactDioula) {
                text = text.replace(pattern, replacement)
            }

            text = text
                .replace(Regex("(?i)(?<![a-zɛɔɲŋ'])n\\s+(?=[bpmf])"), "oum ")
                .replace(Regex("(?i)(?<![a-zɛɔɲŋ'])n(?![a-zɛɔɲŋ'])"), "oun")

            text = text
                .replace(Regex("(?i)o\\b"), "ô")
                .replace("ɔɔ", "o").replace("ƆƆ", "O")
                .replace("ɔ", "o").replace("Ɔ", "O")
                .replace("ɛɛ", "è").replace("ƐƐ", "È")
                .replace("ɛ", "è").replace("Ɛ", "È")
                .replace("ɲ", "gn").replace("Ɲ", "Gn")
                .replace("ŋ", "ng").replace("Ŋ", "Ng")
                .replace("ñ", "gn").replace("Ñ", "Gn")
                .replace(Regex("(?i)c([eéèiaou])"), "tch$1")
                .replace(Regex("(?i)j([eéèiaou])"), "dj$1")
                .replace(Regex("(?i)aa+"), "a")
                .replace(Regex("(?i)ee+"), "é")
                .replace(Regex("(?i)([aeo])y(?![aàâeéèêiîoôuùûyï])"), "$1ï")
                .replace(Regex("(?<![oOgGqQ])u|(?<=[gGqQ])u(?![eéèêiîy])"), "ou")
                .replace(Regex("(?<![oOgGqQ])U|(?<=[gGqQ])U(?![eéèêiîy])"), "Ou")
                .replace(Regex("(?<![oO])w([aàâeéèêiîoôò])"), "ou$1")
                .replace(Regex("(?<![oO])W([aàâeéèêiîoôò])"), "Ou$1")
                .replace(Regex("(?i)([bcdfghjklmnpqrstvwxz])en\\b"), "$1èn")
                .replace(Regex("(?i)em\\b"), "ème")
                .replace(Regex("e(?=[bcdfghjklmnpqrstvwxz][aàâeéèêiîoôuùûy])"), "é")
                .replace(Regex("E(?=[bcdfghjklmnpqrstvwxz][aàâeéèêiîoôuùûy])"), "É")
                .replace(Regex("(?i)g([eéèi])"), "gu$1")
                .replace(Regex("(?i)([aàâeéèêiîoôuùûyï])s([aàâeéèêiîoôuùûyï])"), "$1ss$2")
                .replace(Regex("(?i)([ei])w\\b"), "$1ou")
                .replace(Regex("(?i)([bcdfghjklmnpqrstvwxz])e\\b"), "$1é")

            return text.replace(Regex("\\s+"), " ").trim()
        }

        fun toHausaSpokenPhonetics(rawText: String): String {
            var text = java.text.Normalizer.normalize(rawText, java.text.Normalizer.Form.NFC)
                .replace('’', '\'')
                .replace('‘', '\'')
                .replace(Regex("\\([^)]*\\)"), " ")
                .replace(Regex("[*#_~`^\\[\\]{}<>|\\\\«»\"“”•–—]"), " ")
                .replace(Regex("[:;]"), ", ")

            val exactHausa = listOf(
                Regex("(?i)\\bina\\s+kwana\\b") to "ina kouana",
                Regex("(?i)\\bina\\s+wuni\\b") to "ina wouni",
                Regex("(?i)\\byaya\\s+dai\\b") to "yaya daï",
                Regex("(?i)\\blafiya\\s+lau\\b") to "lafiya laou",
                Regex("(?i)\\bnagode\\s+sosai\\b") to "nagodé sossaï",
                Regex("(?i)\\bnagode\\b") to "nagodé",
                Regex("(?i)\\bsai\\s+an\\s+jima\\b") to "saï an djima",
                Regex("(?i)\\bsai\\s+gobe\\b") to "saï gobé",
                Regex("(?i)\\bsauka\\s+lafiya\\b") to "saouka lafiya",
                Regex("(?i)\\bgafara\\s+dai\\b") to "gafara daï",
                Regex("(?i)\\bdon\\s+allah\\b") to "donne allah",
                Regex("(?i)\\bjin\\b") to "djine",
                Regex("(?i)\\bbabu\\s+matsala\\b") to "babou matssala",
                Regex("(?i)\\bnawa\\s+ne\\b") to "nawa né"
            )
            for ((pattern, replacement) in exactHausa) {
                text = text.replace(pattern, replacement)
            }

            text = text
                .replace("ɓ", "b").replace("Ɓ", "B")
                .replace("ɗ", "d").replace("Ɗ", "D")
                .replace("ƙ", "k").replace("Ƙ", "K")
                .replace("ƴ", "y").replace("Ƴ", "Y")
                .replace(Regex("(?i)sh"), "ch")
                .replace(Regex("(?i)c(?=[eéèiaou])"), "tch")
                .replace(Regex("(?i)j(?=[eéèiaou])"), "dj")
                .replace(Regex("(?i)kw([aeio])"), "kou$1")
                .replace(Regex("(?i)gw([aeio])"), "gou$1")
                .replace(Regex("(?i)ai"), "aï")
                .replace(Regex("(?i)au"), "aou")
                .replace(Regex("(?<![oOaAgGqQ])u|(?<=[gGqQ])u(?![eéèêiîy])"), "ou")
                .replace(Regex("(?<![oOaAgGqQ])U|(?<=[gGqQ])U(?![eéèêiîy])"), "Ou")
                .replace(Regex("(?<![oO])w([aàâeéèêiîoôò])"), "ou$1")
                .replace(Regex("(?<![oO])W([aàâeéèêiîoôò])"), "Ou$1")
                .replace(Regex("(?i)([bcdfghjklmnpqrstvwxz])en\\b"), "$1èn")
                .replace(Regex("(?i)em\\b"), "ème")
                .replace(Regex("e(?=[bcdfghjklmnpqrstvwxz][aàâeéèêiîoôuùûy])"), "é")
                .replace(Regex("E(?=[bcdfghjklmnpqrstvwxz][aàâeéèêiîoôuùûy])"), "É")
                .replace(Regex("(?i)g([eéèi])"), "gu$1")
                .replace(Regex("(?i)([aàâeéèêiîoôuùûyï])s([aàâeéèêiîoôuùûyï])"), "$1ss$2")
                .replace(Regex("(?i)([bcdfghjklmnpqrstvwxz])e\\b"), "$1é")
                .replace(Regex("(?i)o\\b"), "ô")

            return text.replace(Regex("\\s+"), " ").trim()
        }
    }

    private var activeOnDoneCallback: (() -> Unit)? = null
    private var activeOnErrorCallback: (() -> Unit)? = null
    private var activeOnStartCallback: (() -> Unit)? = null
    private var pendingSpeech: (() -> Unit)? = null
    private var pendingInitWatchdog: Runnable? = null
    private var localTtsWatchdog: Runnable? = null
    @Volatile
    private var activeUtteranceId: String? = null
    @Volatile
    private var localTtsSawAudioAvailable: Boolean = false
    private var localTtsProgressJob: Job? = null
    private val cachedVoicesByLang = java.util.concurrent.ConcurrentHashMap<String, android.speech.tts.Voice>()
    private val cachedAudioFileNames = java.util.Collections.synchronizedSet(HashSet<String>())
    @Volatile
    private var lastAppliedLangKey: String? = null

    init {
        activeInstances.add(this)
        try {
            tts = TextToSpeech(appContext, this)
        } catch (_: Exception) {
            isReady = false
        }
        // Purge les anciens fichiers audio et indexe les caches existants en mémoire
        scope.launch {
            try {
                val dir = File(appContext.cacheDir, "tts_voice_cache")
                if (dir.exists()) {
                    dir.listFiles()?.forEach { file ->
                        if (file.isFile) {
                            if (!file.name.startsWith(CACHE_PREFIX)) {
                                file.delete()
                            } else if (file.length() >= 200L) {
                                cachedAudioFileNames.add(file.name)
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
        }
    }

    fun warmUp() {
        // Déclenche l'initialisation précoce de TextToSpeech dès le lancement de l'app
    }

    private fun normalizeLanguageCode(language: String?): String {
        val l = language?.lowercase(Locale.ROOT)?.trim().orEmpty()
        return when {
            l.isBlank() || l.contains("franç") || l.contains("franc") || l == "fr" -> "fr"
            l.contains("moor") || l.contains("mòor") || l == "mos" -> "mos"
            l.contains("dioula") || l.contains("jula") || l == "dyu" -> "dyu"
            l.contains("haoussa") || l.contains("hausa") || l == "ha" -> "ha"
            l.contains("angl") || l.contains("engl") || l == "en" -> "en"
            l.contains("allem") || l.contains("germ") || l.contains("deutsch") || l == "de" -> "de"
            l.contains("espagn") || l.contains("span") || l == "es" -> "es"
            l.contains("arab") || l == "ar" -> "ar"
            l.contains("ital") || l == "it" -> "it"
            l.contains("port") || l == "pt" -> "pt"
            l.contains("russ") || l == "ru" -> "ru"
            l.contains("chin") || l == "zh" -> "zh"
            else -> "fr"
        }
    }

    private fun toBcp47LanguageCode(langCode: String): String {
        return when (langCode) {
            "en" -> "en-US"
            "de" -> "de-DE"
            "es" -> "es-ES"
            "ar" -> "ar-XA"
            "it" -> "it-IT"
            "pt" -> "pt-BR"
            "ru" -> "ru-RU"
            "zh" -> "cmn-CN"
            // Le Mooré, Dioula et Haoussa passent par la transcription phonétique française
            "mos", "dyu", "ha", "fr" -> "fr-FR"
            else -> "fr-FR"
        }
    }

    private fun getCachedVoiceFile(
        spokenText: String,
        langCode: String,
        speed: Float,
        voiceName: String = UNIFIED_GOOGLE_MALE_VOICE
    ): File {
        val dir = File(appContext.cacheDir, "tts_voice_cache").apply { if (!exists()) mkdirs() }
        val speedTag = "%.2f".format(Locale.US, speed)
        val safeVoice = voiceName.trim().ifBlank { UNIFIED_GOOGLE_MALE_VOICE }
        val normalized = "${langCode}_${safeVoice}_${speedTag}_${spokenText.lowercase(Locale.ROOT).trim()}"
        val h1 = normalized.hashCode().toUInt().toString(16)
        val h2 = normalized.reversed().hashCode().toUInt().toString(16)
        return File(dir, "${CACHE_PREFIX}${langCode}_${safeVoice}_${h1}_$h2.wav")
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            try {
                tts?.language = Locale.FRENCH
                tts?.setPitch(1.02f)
                tts?.setSpeechRate(1.0f)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        if (utteranceId != null && activeUtteranceId != null && utteranceId != activeUtteranceId) return
                        localTtsSawAudioAvailable = false
                        isGlobalTtsSpeaking = true
                        SpeechRecognitionManager.pauseAllActiveRecognizersForTts()
                        mainHandler.post {
                            if (utteranceId == null || activeUtteranceId == null || utteranceId == activeUtteranceId) {
                                activeOnStartCallback?.invoke()
                            }
                        }
                    }

                    override fun onAudioAvailable(utteranceId: String?, audio: ByteArray?) {
                        if (utteranceId != null && activeUtteranceId != null && utteranceId != activeUtteranceId) return
                        if (audio != null && audio.size >= 4) {
                            localTtsSawAudioAvailable = true
                            var sumSq = 0.0
                            val samples = audio.size / 2
                            var idx = 0
                            while (idx + 1 < audio.size) {
                                val low = audio[idx].toInt() and 0xFF
                                val high = audio[idx + 1].toInt()
                                val sample = (high shl 8) or low
                                sumSq += (sample * sample).toDouble()
                                idx += 2
                            }
                            val rms = if (samples > 0) sqrt(sumSq / samples) else 0.0
                            val linear = ((rms - 45.0).coerceAtLeast(0.0) / 1650.0).coerceIn(0.0, 1.0)
                            _ttsSoundLevel.value = sqrt(linear).toFloat().coerceIn(0f, 1f)
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        if (utteranceId != null && activeUtteranceId != null && utteranceId != activeUtteranceId) return
                        clearLocalTtsWatchdog()
                        localTtsProgressJob?.cancel()
                        localTtsProgressJob = null
                        activeUtteranceId = null
                        isGlobalTtsSpeaking = false
                        _ttsSoundLevel.value = 0f
                        _ttsPlaybackProgress.value = -1f
                        lastGlobalTtsEndTimeMs = System.currentTimeMillis()
                        abandonPlaybackAudioFocus()
                        val callback = activeOnDoneCallback
                        activeOnDoneCallback = null
                        activeOnErrorCallback = null
                        activeOnStartCallback = null
                        mainHandler.post {
                            callback?.invoke()
                        }
                    }

                    override fun onError(utteranceId: String?) {
                        if (utteranceId != null && activeUtteranceId != null && utteranceId != activeUtteranceId) return
                        clearLocalTtsWatchdog()
                        localTtsProgressJob?.cancel()
                        localTtsProgressJob = null
                        activeUtteranceId = null
                        isGlobalTtsSpeaking = false
                        _ttsSoundLevel.value = 0f
                        _ttsPlaybackProgress.value = -1f
                        lastGlobalTtsEndTimeMs = System.currentTimeMillis()
                        abandonPlaybackAudioFocus()
                        val callback = activeOnErrorCallback
                        activeOnErrorCallback = null
                        activeOnDoneCallback = null
                        activeOnStartCallback = null
                        mainHandler.post {
                            callback?.invoke()
                        }
                    }
                })
                isReady = true
                pendingInitWatchdog?.let { mainHandler.removeCallbacks(it) }
                pendingInitWatchdog = null
                scope.launch(Dispatchers.IO) {
                    warmUpVoiceCache()
                }
                val pending = pendingSpeech
                pendingSpeech = null
                pending?.invoke()
            } catch (_: Exception) {
                isReady = false
                isGlobalTtsSpeaking = false
                pendingSpeech = null
                pendingInitWatchdog?.let { mainHandler.removeCallbacks(it) }
                pendingInitWatchdog = null
            }
        } else {
            isReady = false
            isGlobalTtsSpeaking = false
            pendingSpeech = null
            val callback = activeOnErrorCallback
            activeOnErrorCallback = null
            mainHandler.post { callback?.invoke() }
        }
    }

    fun setSpeechRate(rate: Float) {
        currentSpeechRate = rate.coerceIn(0.5f, 2.0f)
        try {
            tts?.setSpeechRate(computeNaturalSpeed(currentSpeechRate))
        } catch (_: Exception) {}
    }

    fun isSpeaking(): Boolean {
        return try {
            isNeuralPlaying || (tts?.isSpeaking ?: false)
        } catch (_: Exception) {
            false
        }
    }

    fun speak(text: String, language: String? = null) {
        speakWithCallback(
            text = text,
            language = language,
            rate = currentSpeechRate,
            onStart = null,
            onDone = null,
            onError = null
        )
    }

    fun speakWithCallback(
        text: String,
        language: String? = null,
        rate: Float = currentSpeechRate,
        voiceNameOverride: String? = null,
        onExternalPcm24kChunk: ((ByteArray) -> Unit)? = null,
        isExternalAvatarSpeaking: (() -> Boolean)? = null,
        onStart: (() -> Unit)? = null,
        onDone: (() -> Unit)? = null,
        onError: (() -> Unit)? = null
    ) {
        if (text.isBlank()) {
            onError?.invoke()
            return
        }

        stop()

        val langCode = normalizeLanguageCode(language)
        val spokenText = prepareSpokenText(text, langCode)

        if (spokenText.isBlank()) {
            onError?.invoke()
            return
        }

        val effectiveVoiceName = voiceNameOverride?.takeIf { it.isNotBlank() } ?: UNIFIED_GOOGLE_MALE_VOICE

        activeOnStartCallback = onStart
        activeOnDoneCallback = onDone
        activeOnErrorCallback = onError

        // Verrouille immédiatement l'état global TTS et coupe tout microphone de reconnaissance actif
        // pour que SAM AI ne ré-entende jamais sa propre voix en haut-parleur
        val requestGeneration = activeSpeechGeneration.incrementAndGet()
        isGlobalTtsSpeaking = true
        SpeechRecognitionManager.pauseAllActiveRecognizersForTts()

        // Mooré, Dioula et Haoussa passent directement par la synthèse syllabique déterministe (fr-FR)
        // afin d'éviter toute lecture aléatoire par un modèle TTS génératif sur des mots hors-dictionnaire.
        if (langCode in setOf("mos", "dyu", "ha")) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                speakWithLocalAndroidTts(spokenText, langCode, rate)
            } else {
                mainHandler.post {
                    if (requestGeneration == activeSpeechGeneration.get() && isGlobalTtsSpeaking) {
                        speakWithLocalAndroidTts(spokenText, langCode, rate)
                    }
                }
            }
            return
        }

        speechJob = scope.launch {
            val ok = trySpeakWithNeuralVoice(
                spokenText = spokenText,
                langCode = langCode,
                rate = rate,
                requestGeneration = requestGeneration,
                voiceName = effectiveVoiceName,
                onExternalPcm24kChunk = onExternalPcm24kChunk,
                isExternalAvatarSpeaking = isExternalAvatarSpeaking
            )
            if (!ok && isActive && requestGeneration == activeSpeechGeneration.get() && isGlobalTtsSpeaking) {
                withContext(Dispatchers.Main) {
                    if (requestGeneration == activeSpeechGeneration.get() && isGlobalTtsSpeaking) {
                        speakWithLocalAndroidTts(spokenText, langCode, rate)
                    }
                }
            }
        }
    }

    private fun computeNaturalSpeed(userRate: Float): Float {
        return if (kotlin.math.abs(userRate - 1.0f) < 0.02f) {
            1.05f
        } else {
            userRate.coerceIn(0.65f, 1.6f)
        }
    }

    private fun ensureNaturalSentenceEnding(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ""
        val last = trimmed.last()
        return if (last == '.' || last == '!' || last == '?' || last == '…' || last == '؟') {
            trimmed
        } else {
            "$trimmed."
        }
    }

    private fun hasRiffWavHeader(bytes: ByteArray): Boolean {
        return bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'A'.code.toByte() &&
            bytes[10] == 'V'.code.toByte() &&
            bytes[11] == 'E'.code.toByte()
    }

    private fun wrapPcm24kMono16BitAsWav(pcmBytes: ByteArray, sampleRate: Int = 24000): ByteArray {
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = channels * (bitsPerSample / 8)
        val totalDataLen = pcmBytes.size
        val totalAudioLen = totalDataLen + 36

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalAudioLen)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM subchunk size
            putShort(1.toShort()) // AudioFormat = 1 (PCM)
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(totalDataLen)
        }.array()

        val out = ByteArray(header.size + pcmBytes.size)
        System.arraycopy(header, 0, out, 0, header.size)
        System.arraycopy(pcmBytes, 0, out, header.size, pcmBytes.size)
        return out
    }

    private fun parseSampleRateFromMimeType(mimeType: String): Int {
        val match = Regex("rate=(\\d+)").find(mimeType)
        return match?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceIn(8000, 48000) ?: 24000
    }

    private fun isStreamablePcmOrWavMimeType(mimeType: String): Boolean {
        val lower = mimeType.lowercase(Locale.ROOT)
        return lower.isBlank() ||
            lower.contains("pcm") ||
            lower.contains("l16") ||
            lower.contains("wav")
    }

    private fun createStreamingAudioTrack(sampleRate: Int, speed: Float): AudioTrack? {
        return try {
            val minBuffer = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)
            val bufferSize = (minBuffer * 2).coerceAtLeast(8192)
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            val track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            if (track.state != AudioTrack.STATE_INITIALIZED) {
                try { track.release() } catch (_: Exception) {}
                return null
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && kotlin.math.abs(speed - 1.0f) > 0.03f) {
                try {
                    track.playbackParams = track.playbackParams.setSpeed(speed)
                } catch (_: Exception) {}
            }
            track
        } catch (e: Exception) {
            Log.w("TtsManager", "Impossible de créer AudioTrack streaming: ${e.message}")
            null
        }
    }

    private fun updatePcmSoundLevel(pcmBytes: ByteArray, offset: Int, length: Int) {
        if (length < 2) return
        var sumSq = 0.0
        val samples = length / 2
        var i = offset
        val limit = offset + length
        while (i + 1 < limit) {
            val low = pcmBytes[i].toInt() and 0xFF
            val high = pcmBytes[i + 1].toInt()
            val sample = (high shl 8) or low
            sumSq += (sample * sample).toDouble()
            i += 2
        }
        val rms = if (samples > 0) sqrt(sumSq / samples) else 0.0
        val level = if (rms >= 45.0) {
            val linear = ((rms - 45.0) / 1650.0).coerceIn(0.0, 1.0)
            sqrt(linear).toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }
        _ttsSoundLevel.value = level
    }

    private fun releaseStreamAudioTrack(track: AudioTrack?) {
        if (track == null) return
        if (activeAudioTrack === track) {
            activeAudioTrack = null
        }
        try {
            if (track.state == AudioTrack.STATE_INITIALIZED) {
                track.pause()
                track.flush()
                track.stop()
            }
        } catch (_: Exception) {}
        try {
            track.release()
        } catch (_: Exception) {}
    }

    private fun resamplePcm16MonoTo24k(pcmBytes: ByteArray, srcSampleRate: Int): ByteArray {
        if (srcSampleRate == 24000 || pcmBytes.size < 4) return pcmBytes
        val inSamples = pcmBytes.size / 2
        val outSamples = ((inSamples.toLong() * 24000L) / srcSampleRate.coerceAtLeast(8000)).toInt().coerceAtLeast(1)
        val out = ByteArray(outSamples * 2)
        val ratio = srcSampleRate.toDouble() / 24000.0
        for (i in 0 until outSamples) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, inSamples - 1)
            val idx1 = (idx0 + 1).coerceIn(0, inSamples - 1)
            val frac = srcPos - idx0
            val s0 = ((pcmBytes[idx0 * 2 + 1].toInt() shl 8) or (pcmBytes[idx0 * 2].toInt() and 0xFF))
            val s1 = ((pcmBytes[idx1 * 2 + 1].toInt() shl 8) or (pcmBytes[idx1 * 2].toInt() and 0xFF))
            val interp = (s0 + (s1 - s0) * frac).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i * 2] = (interp and 0xFF).toByte()
            out[i * 2 + 1] = ((interp shr 8) and 0xFF).toByte()
        }
        return out
    }

    private suspend fun streamCachedWavToExternalSink(
        cachedFile: File,
        requestGeneration: Long,
        onExternalPcm24kChunk: (ByteArray) -> Unit,
        isExternalAvatarSpeaking: (() -> Boolean)?
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val raw = cachedFile.readBytes()
            val hasHeader = hasRiffWavHeader(raw) && raw.size >= 44
            val sampleRate = if (hasHeader) {
                ByteBuffer.wrap(raw, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int.coerceIn(8000, 48000)
            } else {
                24000
            }
            val startIdx = if (hasHeader) 44 else 0
            val pcmLen = ((raw.size - startIdx) and 0x7FFFFFFE)
            if (pcmLen < 200) return@withContext false

            val canStart = withContext(Dispatchers.Main) {
                if (requestGeneration != activeSpeechGeneration.get() || !isGlobalTtsSpeaking) {
                    false
                } else {
                    releaseMediaPlayer()
                    isNeuralPlaying = true
                    SpeechRecognitionManager.pauseAllActiveRecognizersForTts()
                    true
                }
            }
            if (!canStart) return@withContext false

            mainHandler.post {
                if (requestGeneration == activeSpeechGeneration.get() && isGlobalTtsSpeaking) {
                    activeOnStartCallback?.invoke()
                }
            }

            val pcmPayload = raw.copyOfRange(startIdx, startIdx + pcmLen)
            val pcm24k = resamplePcm16MonoTo24k(pcmPayload, sampleRate)
            val chunkSize = 4800 // ~100ms à 24kHz mono 16-bit
            val startAtMs = System.currentTimeMillis()
            var offset = 0
            while (offset < pcm24k.size && isActive && isNeuralPlaying && requestGeneration == activeSpeechGeneration.get() && isGlobalTtsSpeaking) {
                val len = minOf(chunkSize, pcm24k.size - offset) and 0x7FFFFFFE
                if (len > 0) {
                    val slice = pcm24k.copyOfRange(offset, offset + len)
                    updatePcmSoundLevel(slice, 0, slice.size)
                    onExternalPcm24kChunk(slice)
                    offset += len
                }
                delay(65L)
            }

            val expectedDurationMs = (pcm24k.size * 1000L) / 48000L
            var sawAvatarSpeak = false
            val maxWaitMs = expectedDurationMs + 1_600L
            while (isActive && isNeuralPlaying && requestGeneration == activeSpeechGeneration.get() && isGlobalTtsSpeaking) {
                val elapsed = System.currentTimeMillis() - startAtMs
                val avatarSpeaking = try { isExternalAvatarSpeaking?.invoke() == true } catch (_: Throwable) { false }
                if (avatarSpeaking) sawAvatarSpeak = true
                if ((sawAvatarSpeak && !avatarSpeaking && elapsed >= (expectedDurationMs * 0.80).toLong()) ||
                    (elapsed >= expectedDurationMs + 420L && !avatarSpeaking) ||
                    elapsed >= maxWaitMs
                ) {
                    break
                }
                delay(40L)
            }

            if (isNeuralPlaying && requestGeneration == activeSpeechGeneration.get() && isGlobalTtsSpeaking) {
                isNeuralPlaying = false
                isGlobalTtsSpeaking = false
                _ttsSoundLevel.value = 0f
                lastGlobalTtsEndTimeMs = System.currentTimeMillis()
                val cb = activeOnDoneCallback
                activeOnDoneCallback = null
                mainHandler.post { cb?.invoke() }
            }
            true
        } catch (t: Throwable) {
            Log.w("TtsManager", "Lecture cache vers avatar externe impossible : ${t.message}")
            isNeuralPlaying = false
            _ttsSoundLevel.value = 0f
            false
        }
    }

    private suspend fun streamAndPlayNeuralVoice(
        spokenText: String,
        langCode: String,
        naturalSpeed: Float,
        cachedFile: File,
        requestGeneration: Long,
        abortedByTimeout: AtomicBoolean,
        firstAudioSignal: CompletableDeferred<Boolean>,
        voiceName: String = UNIFIED_GOOGLE_MALE_VOICE,
        onExternalPcm24kChunk: ((ByteArray) -> Unit)? = null,
        isExternalAvatarSpeaking: (() -> Boolean)? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val apiKey = ApiKeyManager.resolveGeminiApiKey(appContext)
        if (apiKey.isBlank()) {
            firstAudioSignal.complete(false)
            return@withContext false
        }

        val ttsInput = ensureNaturalSentenceEnding(spokenText).take(2200)
        val bcp47 = toBcp47LanguageCode(langCode)
        // Envoyer UNIQUEMENT le texte exact à prononcer : Gemini TTS lit littéralement tout texte présent dans parts[].text
        val requestContents = listOf(
            DirectContentInput(
                role = "user",
                parts = listOf(DirectPartInput(text = ttsInput))
            )
        )

        val candidateModels = listOfNotNull(
            preferredWorkingTtsModel,
            PRIMARY_TTS_MODEL,
            SECONDARY_TTS_MODEL,
            TERTIARY_TTS_MODEL,
            FALLBACK_TTS_MODEL
        ).distinct().filter { it !in unavailableTtsModels }
            .ifEmpty { listOf(FALLBACK_TTS_MODEL) }

        fun isRequestStillValid(): Boolean {
            return !abortedByTimeout.get() &&
                requestGeneration == activeSpeechGeneration.get() &&
                isGlobalTtsSpeaking
        }

        for (modelName in candidateModels) {
            if (!isActive || !isRequestStillValid()) {
                firstAudioSignal.complete(false)
                return@withContext false
            }
            var localTrack: AudioTrack? = null
            var receivedFirstAudio = false
            var startedStreamingTrack = false
            var startedExternalStream = false
            var firstExternalChunkSentAtMs = 0L
            var compressedFallbackStream: ByteArrayOutputStream? = null
            val fullCacheStream = ByteArrayOutputStream()
            var detectedMimeType = "audio/pcm;rate=24000"
            var detectedSampleRate = 24000
            var totalPcmBytesWritten = 0L
            var pendingOddByte: Byte? = null
            var lastChunkReceivedMs = System.currentTimeMillis()
            val modelAttemptStartMs = lastChunkReceivedMs
            var streamTimedOutOrStalled = false
            val modelSpeechConfig = DirectSpeechConfig(
                voiceName = voiceName,
                languageCode = bcp47
            )

            try {
                coroutineScope {
                    val streamJob = launch {
                        GoogleGeminiDirectClient.streamGenerateContent(
                            apiKey = apiKey,
                            model = modelName,
                            contents = requestContents,
                            responseModalities = listOf("AUDIO"),
                            speechConfig = modelSpeechConfig
                        ) { chunk ->
                            if (!isActive || !isRequestStillValid()) {
                                throw CancellationException("TTS stopped or timed out")
                            }
                            for ((partMime, rawBytes) in chunk.audioChunks) {
                                if (rawBytes.isNotEmpty()) {
                                    lastChunkReceivedMs = System.currentTimeMillis()
                                    if (!receivedFirstAudio) {
                                        receivedFirstAudio = true
                                        if (partMime.isNotBlank()) {
                                            detectedMimeType = partMime
                                        }
                                        detectedSampleRate = parseSampleRateFromMimeType(detectedMimeType)
                                    }

                                    fullCacheStream.write(rawBytes)

                                    if (!startedStreamingTrack && !startedExternalStream && compressedFallbackStream == null) {
                                        val hasWavHeader = hasRiffWavHeader(rawBytes) && rawBytes.size >= 44
                                        if (hasWavHeader) {
                                            val wavSampleRate = ByteBuffer.wrap(rawBytes, 24, 4)
                                                .order(ByteOrder.LITTLE_ENDIAN).int
                                            if (wavSampleRate in 8000..48000) {
                                                detectedSampleRate = wavSampleRate
                                            }
                                        }
                                        if (isStreamablePcmOrWavMimeType(detectedMimeType)) {
                                            val canPlay = withContext(Dispatchers.Main) {
                                                if (!isRequestStillValid()) {
                                                    false
                                                } else {
                                                    releaseMediaPlayer()
                                                    if (onExternalPcm24kChunk == null) {
                                                        requestPlaybackAudioFocus()
                                                    }
                                                    isNeuralPlaying = true
                                                    SpeechRecognitionManager.pauseAllActiveRecognizersForTts()
                                                    true
                                                }
                                            }
                                            if (!canPlay) {
                                                throw CancellationException("TTS stopped before playback start")
                                            }
                                            if (onExternalPcm24kChunk != null) {
                                                startedExternalStream = true
                                                firstExternalChunkSentAtMs = System.currentTimeMillis()
                                                firstAudioSignal.complete(true)
                                                mainHandler.post {
                                                    if (isRequestStillValid()) {
                                                        activeOnStartCallback?.invoke()
                                                    }
                                                }
                                            } else {
                                                val track = createStreamingAudioTrack(detectedSampleRate, naturalSpeed)
                                                if (track != null) {
                                                    if (!isRequestStillValid()) {
                                                        releaseStreamAudioTrack(track)
                                                        throw CancellationException("TTS superseded before track play")
                                                    }
                                                    localTrack = track
                                                    activeAudioTrack = track
                                                    track.play()
                                                    startedStreamingTrack = true
                                                    firstAudioSignal.complete(true)
                                                    mainHandler.post {
                                                        if (isRequestStillValid()) {
                                                            activeOnStartCallback?.invoke()
                                                        }
                                                    }
                                                } else {
                                                    compressedFallbackStream = ByteArrayOutputStream()
                                                }
                                            }
                                        } else {
                                            compressedFallbackStream = ByteArrayOutputStream()
                                        }
                                    }

                                    if ((startedExternalStream || (startedStreamingTrack && localTrack != null))) {
                                        val startOffset = if (totalPcmBytesWritten == 0L && hasRiffWavHeader(rawBytes) && rawBytes.size >= 44) 44 else 0
                                        val payloadLen = rawBytes.size - startOffset
                                        if (payloadLen > 0) {
                                            val alignedBytes: ByteArray
                                            val prevOdd = pendingOddByte
                                            if (prevOdd != null) {
                                                val combined = ByteArray(1 + payloadLen)
                                                combined[0] = prevOdd
                                                System.arraycopy(rawBytes, startOffset, combined, 1, payloadLen)
                                                pendingOddByte = null
                                                alignedBytes = combined
                                            } else {
                                                alignedBytes = if (startOffset == 0) rawBytes else rawBytes.copyOfRange(startOffset, rawBytes.size)
                                            }

                                            val evenLen = alignedBytes.size and 0x7FFFFFFE
                                            if (alignedBytes.size % 2 != 0) {
                                                pendingOddByte = alignedBytes[alignedBytes.size - 1]
                                            }

                                            if (evenLen > 0) {
                                                if (startedExternalStream && onExternalPcm24kChunk != null) {
                                                    val rawSlice = if (evenLen == alignedBytes.size) {
                                                        alignedBytes
                                                    } else {
                                                        alignedBytes.copyOfRange(0, evenLen)
                                                    }
                                                    updatePcmSoundLevel(rawSlice, 0, rawSlice.size)
                                                    val pcm24k = resamplePcm16MonoTo24k(rawSlice, detectedSampleRate)
                                                    onExternalPcm24kChunk(pcm24k)
                                                    totalPcmBytesWritten += evenLen
                                                } else if (startedStreamingTrack && localTrack != null) {
                                                    val track = localTrack!!
                                                    var writtenOffset = 0
                                                    while (writtenOffset < evenLen && isActive && isNeuralPlaying && isRequestStillValid()) {
                                                        val slice = minOf(2048, evenLen - writtenOffset)
                                                        val written = track.write(alignedBytes, writtenOffset, slice)
                                                        if (written <= 0) break
                                                        updatePcmSoundLevel(alignedBytes, writtenOffset, written)
                                                        totalPcmBytesWritten += written
                                                        writtenOffset += written
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        compressedFallbackStream?.write(rawBytes)
                                    }
                                }
                            }
                        }
                    }

                    val stallWatchdogJob = launch {
                        while (isActive) {
                            delay(150L)
                            if (!isRequestStillValid()) {
                                streamJob.cancel(CancellationException("TTS_ABORTED"))
                                break
                            }
                            val nowMs = System.currentTimeMillis()
                            if (!receivedFirstAudio && (nowMs - modelAttemptStartMs) > PER_MODEL_FIRST_CHUNK_TIMEOUT_MS) {
                                Log.w("TtsManager", "Timeout premier chunk sur $modelName (${nowMs - modelAttemptStartMs}ms)")
                                streamTimedOutOrStalled = true
                                streamJob.cancel(CancellationException("MODEL_FIRST_CHUNK_TIMEOUT"))
                                break
                            }
                            if (receivedFirstAudio && (nowMs - lastChunkReceivedMs) > INTER_CHUNK_STALL_TIMEOUT_MS) {
                                Log.w("TtsManager", "Stall inter-chunk sur $modelName")
                                streamTimedOutOrStalled = true
                                streamJob.cancel(CancellationException("INTER_CHUNK_STALL"))
                                break
                            }
                        }
                    }

                    streamJob.join()
                    stallWatchdogJob.cancel()
                }

                if ((startedExternalStream || (startedStreamingTrack && localTrack != null)) && totalPcmBytesWritten > 0L && isRequestStillValid()) {
                    preferredWorkingTtsModel = modelName
                    val allBytes = fullCacheStream.toByteArray()
                    val wavBytes = if (hasRiffWavHeader(allBytes)) {
                        allBytes
                    } else {
                        wrapPcm24kMono16BitAsWav(allBytes, detectedSampleRate)
                    }
                    // Sauvegarde en cache en arrière-plan pour lecture instantanée future
                    scope.launch(Dispatchers.IO) {
                        try {
                            FileOutputStream(cachedFile).use { it.write(wavBytes) }
                            cachedAudioFileNames.add(cachedFile.name)
                        } catch (_: Exception) {}
                    }

                    if (startedExternalStream) {
                        // Attente synchronisée sur la parole réelle de l'avatar Simli WebRTC (sans ouvrir le micro trop tôt)
                        val expectedDurationMs = (totalPcmBytesWritten * 1000L) / (detectedSampleRate * 2L)
                        var sawAvatarSpeak = false
                        val maxWaitMs = expectedDurationMs + 1_600L
                        while (isActive && isNeuralPlaying && isRequestStillValid()) {
                            val elapsed = System.currentTimeMillis() - firstExternalChunkSentAtMs
                            val avatarSpeaking = try { isExternalAvatarSpeaking?.invoke() == true } catch (_: Throwable) { false }
                            if (avatarSpeaking) sawAvatarSpeak = true
                            if ((sawAvatarSpeak && !avatarSpeaking && elapsed >= (expectedDurationMs * 0.80).toLong()) ||
                                (elapsed >= expectedDurationMs + 420L && !avatarSpeaking) ||
                                elapsed >= maxWaitMs
                            ) {
                                break
                            }
                            delay(40L)
                        }
                    } else {
                        // Attente précise de la fin de lecture dans le buffer matériel AudioTrack
                        val track = localTrack!!
                        val totalFrames = (totalPcmBytesWritten / 2L).coerceAtLeast(1L)
                        val maxWaitMs = ((totalFrames * 1000L) / (detectedSampleRate * naturalSpeed)).toLong() + 1200L
                        val waitStart = System.currentTimeMillis()
                        while (isActive && isNeuralPlaying && isRequestStillValid()) {
                            val playedFrames = try { track.playbackHeadPosition.toLong() } catch (_: Exception) { totalFrames }
                            _ttsPlaybackProgress.value = (playedFrames.toFloat() / totalFrames.toFloat()).coerceIn(0f, 1f)
                            if (playedFrames >= totalFrames || (System.currentTimeMillis() - waitStart) > maxWaitMs) {
                                break
                            }
                            delay(24L)
                        }
                    }

                    if (isNeuralPlaying && isRequestStillValid()) {
                        isNeuralPlaying = false
                        isGlobalTtsSpeaking = false
                        _ttsSoundLevel.value = 0f
                        _ttsPlaybackProgress.value = -1f
                        lastGlobalTtsEndTimeMs = System.currentTimeMillis()
                        val cb = activeOnDoneCallback
                        activeOnDoneCallback = null
                        mainHandler.post { cb?.invoke() }
                    }
                    firstAudioSignal.complete(true)
                    return@withContext true
                }

                // Cas rare où l'audio reçu était compressé (non-PCM)
                val compressedBytes = compressedFallbackStream?.toByteArray()
                if (compressedBytes != null && compressedBytes.size >= 200 && isRequestStillValid()) {
                    preferredWorkingTtsModel = modelName
                    val playableBytes = if (hasRiffWavHeader(compressedBytes)) {
                        compressedBytes
                    } else {
                        wrapPcm24kMono16BitAsWav(compressedBytes, detectedSampleRate)
                    }
                    FileOutputStream(cachedFile).use { it.write(playableBytes) }
                    firstAudioSignal.complete(true)
                    return@withContext playAudioFileWithMediaPlayer(cachedFile, cachedFile, naturalSpeed, spokenText, langCode, naturalSpeed)
                }

                // Repli unary rapide uniquement si le flux a répondu sans audio (sans timeout/stall)
                if (!startedStreamingTrack && !startedExternalStream && !streamTimedOutOrStalled && isRequestStillValid()) {
                    val unaryRes = withTimeoutOrNull(1_800L) {
                        GoogleGeminiDirectClient.generateContent(
                            apiKey = apiKey,
                            model = modelName,
                            contents = requestContents,
                            responseModalities = listOf("AUDIO"),
                            speechConfig = modelSpeechConfig
                        )
                    }
                    val firstUnary = unaryRes?.audioChunks?.firstOrNull { it.second.size >= 200 }
                    if (firstUnary != null && isRequestStillValid()) {
                        preferredWorkingTtsModel = modelName
                        val (unaryMime, unaryBytes) = firstUnary
                        val unaryRate = parseSampleRateFromMimeType(unaryMime)
                        val playableBytes = if (hasRiffWavHeader(unaryBytes)) {
                            unaryBytes
                        } else {
                            wrapPcm24kMono16BitAsWav(unaryBytes, unaryRate)
                        }
                        FileOutputStream(cachedFile).use { it.write(playableBytes) }
                        cachedAudioFileNames.add(cachedFile.name)
                        firstAudioSignal.complete(true)
                        return@withContext if (onExternalPcm24kChunk != null) {
                            streamCachedWavToExternalSink(
                                cachedFile = cachedFile,
                                requestGeneration = requestGeneration,
                                onExternalPcm24kChunk = onExternalPcm24kChunk,
                                isExternalAvatarSpeaking = isExternalAvatarSpeaking
                            )
                        } else {
                            playAudioFileWithMediaPlayer(cachedFile, cachedFile, naturalSpeed, spokenText, langCode, naturalSpeed)
                        }
                    }
                }
            } catch (ce: CancellationException) {
                if (!isRequestStillValid()) {
                    firstAudioSignal.complete(false)
                    throw ce
                }
                Log.w("TtsManager", "Flux Google Gemini TTS $modelName annulé (${ce.message}), essai modèle suivant")
            } catch (e: Throwable) {
                Log.w("TtsManager", "Google Gemini TTS $modelName indisponible: ${e.message}")
                if (e is GeminiApiHttpException) {
                    if (e.httpCode == 404 || e.httpCode == 400) {
                        unavailableTtsModels.add(modelName)
                    } else if (e.httpCode == 401 || e.httpCode == 403) {
                        break
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    releaseStreamAudioTrack(localTrack)
                    if (!abortedByTimeout.get() && requestGeneration == activeSpeechGeneration.get()) {
                        if (startedStreamingTrack || startedExternalStream) {
                            abandonPlaybackAudioFocus()
                            if (isNeuralPlaying || isGlobalTtsSpeaking) {
                                isNeuralPlaying = false
                                isGlobalTtsSpeaking = false
                                _ttsSoundLevel.value = 0f
                                _ttsPlaybackProgress.value = -1f
                                lastGlobalTtsEndTimeMs = System.currentTimeMillis()
                            }
                        } else {
                            isNeuralPlaying = false
                            _ttsSoundLevel.value = 0f
                            _ttsPlaybackProgress.value = -1f
                        }
                    }
                }
            }

            if (startedStreamingTrack || startedExternalStream) {
                firstAudioSignal.complete(true)
                return@withContext true
            }
        }
        firstAudioSignal.complete(false)
        false
    }

    private suspend fun playCachedWavViaAudioTrack(
        cachedFile: File,
        naturalSpeed: Float,
        requestGeneration: Long
    ): Boolean = withContext(Dispatchers.IO) {
        var track: AudioTrack? = null
        try {
            val raw = cachedFile.readBytes()
            if (!hasRiffWavHeader(raw) || raw.size < 48) return@withContext false
            val sampleRate = ByteBuffer.wrap(raw, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int.coerceIn(8000, 48000)
            val pcmLen = (raw.size - 44) and 0x7FFFFFFE
            if (pcmLen < 200) return@withContext false

            val created = createStreamingAudioTrack(sampleRate, naturalSpeed) ?: return@withContext false
            val canStart = withContext(Dispatchers.Main) {
                if (requestGeneration != activeSpeechGeneration.get() || !isGlobalTtsSpeaking) {
                    false
                } else {
                    releaseMediaPlayer()
                    requestPlaybackAudioFocus()
                    isNeuralPlaying = true
                    SpeechRecognitionManager.pauseAllActiveRecognizersForTts()
                    true
                }
            }
            if (!canStart) {
                releaseStreamAudioTrack(created)
                return@withContext false
            }

            track = created
            activeAudioTrack = created
            created.play()
            mainHandler.post {
                if (requestGeneration == activeSpeechGeneration.get() && isGlobalTtsSpeaking) {
                    activeOnStartCallback?.invoke()
                }
            }

            val totalFrames = (pcmLen / 2L).coerceAtLeast(1L)
            var offset = 44
            val endLimit = 44 + pcmLen
            while (offset < endLimit && isActive && isNeuralPlaying && requestGeneration == activeSpeechGeneration.get() && isGlobalTtsSpeaking) {
                val slice = minOf(1920, endLimit - offset) and 0x7FFFFFFE
                if (slice <= 0) break
                val written = created.write(raw, offset, slice)
                if (written <= 0) break
                updatePcmSoundLevel(raw, offset, written)
                val playedNow = try { created.playbackHeadPosition.toLong() } catch (_: Exception) { ((offset - 44 + written) / 2L) }
                _ttsPlaybackProgress.value = (playedNow.toFloat() / totalFrames.toFloat()).coerceIn(0f, 1f)
                offset += written
            }

            val maxWaitMs = ((totalFrames * 1000L) / (sampleRate * naturalSpeed)).toLong() + 1200L
            val waitStart = System.currentTimeMillis()
            while (isActive && isNeuralPlaying && requestGeneration == activeSpeechGeneration.get() && isGlobalTtsSpeaking) {
                val playedFrames = try { created.playbackHeadPosition.toLong() } catch (_: Exception) { totalFrames }
                _ttsPlaybackProgress.value = (playedFrames.toFloat() / totalFrames.toFloat()).coerceIn(0f, 1f)
                if (playedFrames >= totalFrames || (System.currentTimeMillis() - waitStart) > maxWaitMs) {
                    break
                }
                delay(24L)
            }

            if (isNeuralPlaying && requestGeneration == activeSpeechGeneration.get() && isGlobalTtsSpeaking) {
                isNeuralPlaying = false
                isGlobalTtsSpeaking = false
                _ttsSoundLevel.value = 0f
                _ttsPlaybackProgress.value = -1f
                lastGlobalTtsEndTimeMs = System.currentTimeMillis()
                val cb = activeOnDoneCallback
                activeOnDoneCallback = null
                mainHandler.post { cb?.invoke() }
            }
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w("TtsManager", "Lecture cache AudioTrack échouée (${t.message}), repli MediaPlayer")
            false
        } finally {
            withContext(NonCancellable) {
                releaseStreamAudioTrack(track)
                if (requestGeneration == activeSpeechGeneration.get() && isNeuralPlaying) {
                    isNeuralPlaying = false
                    isGlobalTtsSpeaking = false
                    _ttsSoundLevel.value = 0f
                    _ttsPlaybackProgress.value = -1f
                    abandonPlaybackAudioFocus()
                }
            }
        }
    }

    private suspend fun playAudioFileWithMediaPlayer(
        audioFileToPlay: File,
        cachedFile: File,
        naturalSpeed: Float,
        spokenText: String,
        langCode: String,
        rawRate: Float
    ): Boolean = withContext(Dispatchers.Main) {
        try {
            releaseMediaPlayer()
            requestPlaybackAudioFocus()
            isNeuralPlaying = true
            mediaPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(audioFileToPlay.absolutePath)
                setVolume(1.0f, 1.0f)
                setOnPreparedListener { mp ->
                    isGlobalTtsSpeaking = true
                    SpeechRecognitionManager.pauseAllActiveRecognizersForTts()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && kotlin.math.abs(naturalSpeed - 1.0f) > 0.03f) {
                        try {
                            mp.playbackParams = mp.playbackParams.setSpeed(naturalSpeed)
                        } catch (_: Exception) {}
                    }
                    try {
                        audioVisualizer = Visualizer(mp.audioSessionId).apply {
                            captureSize = Visualizer.getCaptureSizeRange()[0]
                            setDataCaptureListener(
                                object : Visualizer.OnDataCaptureListener {
                                    override fun onWaveFormDataCapture(
                                        visualizer: Visualizer?,
                                        waveform: ByteArray?,
                                        samplingRate: Int
                                    ) {
                                        if (waveform != null && waveform.isNotEmpty() && isNeuralPlaying) {
                                            var sumSq = 0.0
                                            for (b in waveform) {
                                                val centered = (b.toInt() and 0xFF) - 128
                                                sumSq += (centered * centered).toDouble()
                                            }
                                            val rms = sqrt(sumSq / waveform.size)
                                            val level = if (rms >= 2.8) {
                                                val linear = ((rms - 2.8) / 28.0).coerceIn(0.0, 1.0)
                                                sqrt(linear).toFloat().coerceIn(0f, 1f)
                                            } else {
                                                0f
                                            }
                                            _ttsSoundLevel.value = level
                                        }
                                    }

                                    override fun onFftDataCapture(
                                        visualizer: Visualizer?,
                                        fft: ByteArray?,
                                        samplingRate: Int
                                    ) {}
                                },
                                Visualizer.getMaxCaptureRate(),
                                true,
                                false
                            )
                            enabled = true
                        }
                    } catch (_: Exception) {}
                    activeOnStartCallback?.invoke()
                    mp.start()
                }
                setOnCompletionListener {
                    isNeuralPlaying = false
                    isGlobalTtsSpeaking = false
                    _ttsSoundLevel.value = 0f
                    lastGlobalTtsEndTimeMs = System.currentTimeMillis()
                    releaseMediaPlayer()
                    val cb = activeOnDoneCallback
                    activeOnDoneCallback = null
                    cb?.invoke()
                }
                setOnErrorListener { _, what, extra ->
                    Log.w("TtsManager", "MediaPlayer error ($what/$extra), bascule TTS local")
                    isNeuralPlaying = false
                    releaseMediaPlayer()
                    if (audioFileToPlay == cachedFile) {
                        cachedFile.delete()
                    }
                    speakWithLocalAndroidTts(spokenText, langCode, rawRate)
                    true
                }
                prepareAsync()
            }
            true
        } catch (e: Exception) {
            Log.w("TtsManager", "MediaPlayer init exception: ${e.message}")
            isNeuralPlaying = false
            releaseMediaPlayer()
            speakWithLocalAndroidTts(spokenText, langCode, rawRate)
            true
        }
    }

    private suspend fun trySpeakWithNeuralVoice(
        spokenText: String,
        langCode: String,
        rate: Float,
        requestGeneration: Long,
        voiceName: String = UNIFIED_GOOGLE_MALE_VOICE,
        onExternalPcm24kChunk: ((ByteArray) -> Unit)? = null,
        isExternalAvatarSpeaking: (() -> Boolean)? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val abortedByTimeout = AtomicBoolean(false)
        val firstAudioSignal = CompletableDeferred<Boolean>()
        var neuralJob: Job? = null
        try {
            val naturalSpeed = computeNaturalSpeed(rate)
            val cachedFile = getCachedVoiceFile(spokenText, langCode, naturalSpeed, voiceName)

            if (cachedFile.exists() && cachedFile.length() >= 200) {
                if (onExternalPcm24kChunk != null) {
                    return@withContext streamCachedWavToExternalSink(
                        cachedFile = cachedFile,
                        requestGeneration = requestGeneration,
                        onExternalPcm24kChunk = onExternalPcm24kChunk,
                        isExternalAvatarSpeaking = isExternalAvatarSpeaking
                    )
                }
                if (playCachedWavViaAudioTrack(cachedFile, naturalSpeed, requestGeneration)) {
                    return@withContext true
                }
                return@withContext playAudioFileWithMediaPlayer(
                    audioFileToPlay = cachedFile,
                    cachedFile = cachedFile,
                    naturalSpeed = naturalSpeed,
                    spokenText = spokenText,
                    langCode = langCode,
                    rawRate = rate
                )
            }

            if (!com.example.data.local.ApiKeyManager.hasActiveInternetConnection()) {
                return@withContext false
            }

            val inCooldown = consecutiveNeuralFailures >= MAX_CONSECUTIVE_NEURAL_FAILURES &&
                (System.currentTimeMillis() - lastNeuralFailureTimeMs) < NEURAL_COOLDOWN_MS
            if (inCooldown) {
                return@withContext false
            }

            // Course non-bloquante : si aucun octet audio n'arrive sous FIRST_CHUNK_TIMEOUT_MS,
            // on détache immédiatement le job sans attendre neuralJob.join()
            // et on bascule instantanément sur le moteur vocal local Android.
            neuralJob = scope.launch(Dispatchers.IO) {
                try {
                    streamAndPlayNeuralVoice(
                        spokenText = spokenText,
                        langCode = langCode,
                        naturalSpeed = naturalSpeed,
                        cachedFile = cachedFile,
                        requestGeneration = requestGeneration,
                        abortedByTimeout = abortedByTimeout,
                        firstAudioSignal = firstAudioSignal,
                        voiceName = voiceName,
                        onExternalPcm24kChunk = onExternalPcm24kChunk,
                        isExternalAvatarSpeaking = isExternalAvatarSpeaking
                    )
                } catch (ce: CancellationException) {
                    firstAudioSignal.complete(false)
                    throw ce
                } catch (t: Throwable) {
                    Log.w("TtsManager", "Exception Google Gemini TTS, repli local: ${t.message}")
                    firstAudioSignal.complete(false)
                } finally {
                    firstAudioSignal.complete(false)
                }
            }

            val gotFirstAudio = withTimeoutOrNull(FIRST_CHUNK_TIMEOUT_MS) {
                firstAudioSignal.await()
            } == true

            if (!gotFirstAudio || abortedByTimeout.get() || requestGeneration != activeSpeechGeneration.get()) {
                abortedByTimeout.set(true)
                neuralJob.cancel(CancellationException("FIRST_CHUNK_TIMEOUT"))
                consecutiveNeuralFailures++
                lastNeuralFailureTimeMs = System.currentTimeMillis()
                Log.w("TtsManager", "Bascule instantanée vers TTS local (${FIRST_CHUNK_TIMEOUT_MS}ms écoulés)")
                return@withContext false
            }

            // L'audio streaming joue déjà activement : on attend la fin propre de lecture
            neuralJob.join()
            consecutiveNeuralFailures = 0
            lastNeuralFailureTimeMs = 0L
            return@withContext true
        } catch (ce: CancellationException) {
            abortedByTimeout.set(true)
            neuralJob?.cancel(ce)
            throw ce
        } catch (e: Exception) {
            abortedByTimeout.set(true)
            neuralJob?.cancel(CancellationException("TTS_EXCEPTION"))
            consecutiveNeuralFailures++
            lastNeuralFailureTimeMs = System.currentTimeMillis()
            Log.w("TtsManager", "Exception Google Gemini TTS, repli local: ${e.message}")
            return@withContext false
        }
    }

    private fun requestPlaybackAudioFocus() {
        try {
            val am = audioManager ?: return
            if (am.mode == AudioManager.MODE_IN_COMMUNICATION) {
                am.mode = AudioManager.MODE_NORMAL
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attrs)
                    .build()
                audioFocusRequest = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            }
        } catch (_: Exception) {}
    }

    private fun abandonPlaybackAudioFocus() {
        try {
            val am = audioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
                audioFocusRequest = null
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(null)
            }
        } catch (_: Exception) {}
    }

    private fun warmUpVoiceCache() {
        try {
            val voices = tts?.voices ?: return
            val targetLangs = listOf("fr", "en", "de", "es", "ar", "it", "pt", "ru", "zh")
            for (lang in targetLangs) {
                if (cachedVoicesByLang.containsKey(lang)) continue
                val best = voices.asSequence()
                    .filter { v ->
                        v.locale.language.equals(lang, ignoreCase = true) &&
                            !v.isNetworkConnectionRequired &&
                            !v.features.contains("notInstalled")
                    }
                    .sortedWith(
                        compareByDescending<android.speech.tts.Voice> { v ->
                            val n = v.name.lowercase(Locale.ROOT)
                            when {
                                n.contains("frd") || n.contains("frb") || n.contains("male") ||
                                    n.contains("iom") || n.contains("thomas") || n.contains("cfb") ||
                                    n.contains("rjd") || n.contains("gba") || n.contains("nicolas") ||
                                    n.contains("remy") || n.contains("henri") || n.contains("alain") ||
                                    n.contains("bernard") || n.contains("guillaume") || n.contains("mathieu") ||
                                    n.contains("homme") -> 1
                                n.contains("fra") || n.contains("frc") || n.contains("vlf") || n.contains("female") -> -1
                                else -> 0
                            }
                        }.thenByDescending { it.quality }
                    )
                    .firstOrNull()
                if (best != null) {
                    cachedVoicesByLang[lang] = best
                }
            }
        } catch (_: Exception) {}
    }

    private fun selectBestVoiceForLocale(targetLocale: Locale) {
        try {
            val langKey = targetLocale.language.lowercase(Locale.ROOT)
            if (lastAppliedLangKey == langKey && cachedVoicesByLang.containsKey(langKey)) {
                return
            }
            val cached = cachedVoicesByLang[langKey]
            if (cached != null) {
                tts?.language = targetLocale
                tts?.voice = cached
                lastAppliedLangKey = langKey
                return
            }
            tts?.language = targetLocale
            lastAppliedLangKey = langKey
        } catch (_: Exception) {}
    }

    private fun speakWithLocalAndroidTts(
        spokenText: String,
        langCode: String,
        rate: Float
    ) {
        if (!isReady) {
            if (tts == null) {
                isGlobalTtsSpeaking = false
                _ttsSoundLevel.value = 0f
                abandonPlaybackAudioFocus()
                val errCb = activeOnErrorCallback
                activeOnErrorCallback = null
                activeOnDoneCallback = null
                errCb?.invoke()
                return
            }
            isGlobalTtsSpeaking = true
            _ttsSoundLevel.value = 0f
            pendingSpeech = {
                speakWithLocalAndroidTts(spokenText, langCode, rate)
            }
            pendingInitWatchdog?.let { mainHandler.removeCallbacks(it) }
            val watchdog = Runnable {
                if (!isReady && pendingSpeech != null) {
                    pendingSpeech = null
                    isGlobalTtsSpeaking = false
                    _ttsSoundLevel.value = 0f
                    abandonPlaybackAudioFocus()
                    val errCb = activeOnErrorCallback
                    activeOnErrorCallback = null
                    activeOnDoneCallback = null
                    errCb?.invoke()
                }
            }
            pendingInitWatchdog = watchdog
            mainHandler.postDelayed(watchdog, 2_500L)
            return
        }
        try {
            requestPlaybackAudioFocus()
            val targetLocale = when (langCode) {
                "en" -> Locale.ENGLISH
                "de" -> Locale.GERMAN
                "es" -> Locale.forLanguageTag("es-ES")
                "ar" -> Locale.forLanguageTag("ar")
                "it" -> Locale.ITALIAN
                "pt" -> Locale.forLanguageTag("pt-PT")
                "ru" -> Locale.forLanguageTag("ru")
                "zh" -> Locale.SIMPLIFIED_CHINESE
                // Pour le Mooré, le Dioula et le Haoussa, le texte est déjà converti en phonétique syllabique française
                "mos", "dyu", "ha", "fr" -> Locale.FRENCH
                else -> Locale.FRENCH
            }

            selectBestVoiceForLocale(targetLocale)

            val naturalSpeed = computeNaturalSpeed(rate)
            tts?.setSpeechRate(naturalSpeed)
            tts?.setPitch(0.96f)

            val params = android.os.Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
                putString(TextToSpeech.Engine.KEY_FEATURE_NETWORK_RETRIES_COUNT, "0")
            }
            val utteranceId = "sam_tts_${System.nanoTime()}"
            activeUtteranceId = utteranceId
            localTtsSawAudioAvailable = false
            clearLocalTtsWatchdog()
            val result = tts?.speak(ensureNaturalSentenceEnding(spokenText), TextToSpeech.QUEUE_FLUSH, params, utteranceId)
            if (result == TextToSpeech.ERROR) {
                activeUtteranceId = null
                isGlobalTtsSpeaking = false
                abandonPlaybackAudioFocus()
                val errCb = activeOnErrorCallback
                activeOnErrorCallback = null
                activeOnDoneCallback = null
                activeOnStartCallback = null
                errCb?.invoke()
            } else {
                val estimatedDurationMs = maxOf(900L, (spokenText.length * 64L / naturalSpeed).toLong())
                val startedMs = System.currentTimeMillis()
                localTtsProgressJob?.cancel()
                localTtsProgressJob = scope.launch {
                    delay(180L)
                    while (isActive && activeUtteranceId == utteranceId && isGlobalTtsSpeaking) {
                        val elapsedMs = System.currentTimeMillis() - startedMs
                        _ttsPlaybackProgress.value = (elapsedMs.toFloat() / estimatedDurationMs.toFloat()).coerceIn(0f, 0.96f)
                        if (!localTtsSawAudioAvailable) {
                            val sec = elapsedMs / 1000.0
                            val syllableWave = kotlin.math.abs(kotlin.math.sin(sec * 11.0)) * 0.42 + 0.18
                            _ttsSoundLevel.value = syllableWave.toFloat().coerceIn(0.14f, 0.68f)
                        }
                        delay(33L)
                    }
                }
                val watchdogTimeoutMs = maxOf(5_000L, spokenText.length * 115L).coerceAtMost(25_000L)
                val watchdog = Runnable {
                    if (activeUtteranceId == utteranceId) {
                        Log.w("TtsManager", "Watchdog TTS local expiré (${watchdogTimeoutMs}ms) -> libération état micro")
                        localTtsProgressJob?.cancel()
                        localTtsProgressJob = null
                        activeUtteranceId = null
                        isGlobalTtsSpeaking = false
                        _ttsSoundLevel.value = 0f
                        _ttsPlaybackProgress.value = -1f
                        lastGlobalTtsEndTimeMs = System.currentTimeMillis()
                        abandonPlaybackAudioFocus()
                        try { tts?.stop() } catch (_: Exception) {}
                        val doneCb = activeOnDoneCallback
                        val errCb = activeOnErrorCallback
                        activeOnDoneCallback = null
                        activeOnErrorCallback = null
                        activeOnStartCallback = null
                        (doneCb ?: errCb)?.invoke()
                    }
                }
                localTtsWatchdog = watchdog
                mainHandler.postDelayed(watchdog, watchdogTimeoutMs)
            }
        } catch (_: Exception) {
            clearLocalTtsWatchdog()
            activeUtteranceId = null
            isGlobalTtsSpeaking = false
            abandonPlaybackAudioFocus()
            val errCb = activeOnErrorCallback
            activeOnErrorCallback = null
            activeOnDoneCallback = null
            activeOnStartCallback = null
            errCb?.invoke()
        }
    }

    private fun clearLocalTtsWatchdog() {
        localTtsWatchdog?.let { mainHandler.removeCallbacks(it) }
        localTtsWatchdog = null
    }

    private fun prepareSpokenText(rawText: String, langCode: String): String {
        val cleaned = cleanGeneralTextForSpeech(rawText)
        if (cleaned.isBlank()) return ""
        return when (langCode) {
            "mos" -> toMooreSpokenPhonetics(cleaned)
            "dyu" -> toDioulaSpokenPhonetics(cleaned)
            "ha" -> toHausaSpokenPhonetics(cleaned)
            else -> cleaned
        }
    }

    /**
     * Moteur Phonétique & Prosodique Mooré Haute Fidélité.
     * Transforme l'orthographe écrite du Mooré en syllabes phonétiques pures
     * pour que la voix parle exactement comme un locuteur burkinabè naturel :
     * - Supprime les traductions entre parenthèses pour ne lire que le Mooré
     * - Élimine tous les symboles, astérisques, tirets et tildes (~)
     * - Remplace les pronoms d'une lettre (y -> i, m -> mam, f -> fo, d -> do, b -> ba)
     * - Convertit ʋ -> ou (jamais "vi"), ɩ -> i, ɛ -> è
     * - Applique la prononciation authentique des verbes en -ame/-dame/-lame -> -amé/-damé/-lamé
     */
    fun toMooreSpokenPhonetics(rawText: String): String = Companion.toMooreSpokenPhonetics(rawText)

    fun toDioulaSpokenPhonetics(rawText: String): String = Companion.toDioulaSpokenPhonetics(rawText)

    fun toHausaSpokenPhonetics(rawText: String): String = Companion.toHausaSpokenPhonetics(rawText)

    internal fun cleanGeneralTextForSpeech(rawText: String): String {
        return cleanSpeechText(rawText)
    }

    private fun releaseMediaPlayer() {
        try {
            audioVisualizer?.enabled = false
            audioVisualizer?.release()
        } catch (_: Exception) {}
        audioVisualizer = null
        try {
            mediaPlayer?.stop()
        } catch (_: Exception) {}
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {}
        mediaPlayer = null
        abandonPlaybackAudioFocus()
    }

    fun stop() {
        try {
            activeSpeechGeneration.incrementAndGet()
            activeUtteranceId = null
            localTtsSawAudioAvailable = false
            localTtsProgressJob?.cancel()
            localTtsProgressJob = null
            clearLocalTtsWatchdog()
            pendingInitWatchdog?.let { mainHandler.removeCallbacks(it) }
            pendingInitWatchdog = null
            if (isNeuralPlaying || isGlobalTtsSpeaking || (tts?.isSpeaking == true)) {
                lastGlobalTtsEndTimeMs = System.currentTimeMillis()
            }
            isGlobalTtsSpeaking = false
            _ttsSoundLevel.value = 0f
            _ttsPlaybackProgress.value = -1f
            isNeuralPlaying = false
            pendingSpeech = null
            speechJob?.cancel()
            speechJob = null
            activeOnDoneCallback = null
            activeOnErrorCallback = null
            activeOnStartCallback = null
            try {
                activeAudioTrack?.let { t ->
                    if (t.state == AudioTrack.STATE_INITIALIZED) {
                        t.pause()
                        t.flush()
                    }
                }
            } catch (_: Exception) {}
            releaseMediaPlayer()
            tts?.stop()
        } catch (_: Exception) {}
    }

    fun shutdown() {
        try {
            stop()
            tts?.shutdown()
            tts = null
            isReady = false
        } catch (_: Exception) {}
    }
}
