package com.example.ui.components

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

internal data class VisemeSegment(
    val open: Float,
    val width: Float,
    val u0: Float,
    val duration: Float,
    val isPause: Boolean = false,
    val isWordSpace: Boolean = false,
    val pucker: Float = 0f,
    val lipPress: Float = 0f,
    val bite: Float = 0f,
    val tongueLift: Float = 0f
)

internal data class CompiledLipSyncSequence(
    val segments: List<VisemeSegment>,
    val totalUnits: Float,
    val spokenEndUnits: Float = totalUnits
)

internal data class AvatarArticulationPose(
    val open: Float = 0f,
    val width: Float = 1f,
    val pucker: Float = 0f,
    val lipPress: Float = 0f,
    val bite: Float = 0f,
    val tongueLift: Float = 0f,
    val smile: Float = 0f,
    val eyeLidOpen: Float = 1f,
    val gazeX: Float = 0f,
    val gazeY: Float = 0f,
    val headLeanX: Float = 0f,
    val headNodY: Float = 0f,
    val headSwayDeg: Float = 0f,
    val browLiftY: Float = 0f,
    val bodyX: Float = 0f,
    val bodyY: Float = 0f,
    val bodyTiltDeg: Float = 0f,
    val leftShoulderX: Float = 86f,
    val leftShoulderY: Float = 388f,
    val leftElbowX: Float = 66f,
    val leftElbowY: Float = 442f,
    val leftHandX: Float = 108f,
    val leftHandY: Float = 474f,
    val leftHandRotDeg: Float = 20f,
    val leftHandOpen: Float = 0.25f,
    val rightShoulderX: Float = 314f,
    val rightShoulderY: Float = 388f,
    val rightElbowX: Float = 334f,
    val rightElbowY: Float = 442f,
    val rightHandX: Float = 292f,
    val rightHandY: Float = 474f,
    val rightHandRotDeg: Float = -20f,
    val rightHandOpen: Float = 0.25f
)

private val FR_UNITS_0_19 = arrayOf(
    "zéro", "un", "deux", "trois", "quatre", "cinq", "six", "sept", "huit", "neuf",
    "dix", "onze", "douze", "treize", "quatorze", "quinze", "seize", "dix sept", "dix huit", "dix neuf"
)

private val FR_TENS = arrayOf(
    "", "", "vingt", "trente", "quarante", "cinquante", "soixante", "soixante", "quatre vingt", "quatre vingt"
)

private data class VowelSpec(
    val open: Float,
    val width: Float,
    val duration: Float,
    val pucker: Float,
    val tongueLift: Float
)

private val FR_VOWELS: Map<Char, VowelSpec> = mapOf(
    'a' to VowelSpec(0.96f, 1.06f, 1.45f, 0.05f, 0f),
    'à' to VowelSpec(0.96f, 1.06f, 1.45f, 0.05f, 0f),
    'â' to VowelSpec(0.98f, 1.02f, 1.50f, 0.08f, 0f),
    'e' to VowelSpec(0.40f, 1.02f, 1.05f, 0.12f, 0f),
    'é' to VowelSpec(0.54f, 1.24f, 1.35f, 0f, 0f),
    'è' to VowelSpec(0.62f, 1.20f, 1.38f, 0f, 0f),
    'ê' to VowelSpec(0.64f, 1.18f, 1.40f, 0f, 0f),
    'ë' to VowelSpec(0.58f, 1.20f, 1.35f, 0f, 0f),
    'i' to VowelSpec(0.34f, 1.30f, 1.25f, 0f, 0.15f),
    'î' to VowelSpec(0.34f, 1.30f, 1.25f, 0f, 0.15f),
    'ï' to VowelSpec(0.34f, 1.30f, 1.25f, 0f, 0.15f),
    'y' to VowelSpec(0.36f, 1.28f, 1.25f, 0f, 0.15f),
    'o' to VowelSpec(0.72f, 0.64f, 1.45f, 0.72f, 0f),
    'ô' to VowelSpec(0.68f, 0.60f, 1.45f, 0.78f, 0f),
    'u' to VowelSpec(0.40f, 0.54f, 1.32f, 0.88f, 0f),
    'ù' to VowelSpec(0.40f, 0.54f, 1.32f, 0.88f, 0f),
    'û' to VowelSpec(0.40f, 0.54f, 1.32f, 0.88f, 0f),
    'œ' to VowelSpec(0.54f, 0.78f, 1.35f, 0.52f, 0f)
)

private val TIME_REGEX = Regex("(\\d{1,2})\\s*[hH]\\s*(\\d{2})")
private val PERCENT_REGEX = Regex("(\\d+)\\s*%")
private val EURO_REGEX = Regex("(\\d+)\\s*€")
private val DECIMAL_REGEX = Regex("(\\d+)[,.](\\d+)")
private val NUMBER_REGEX = Regex("\\b\\d+\\b")

private fun frSub100(n: Int): String {
    if (n < 20) return FR_UNITS_0_19[n]
    val t = n / 10
    val u = n % 10
    if (t == 7 || t == 9) {
        return FR_TENS[t] + if (u == 1 && t == 7) " et onze" else " ${FR_UNITS_0_19[10 + u]}"
    }
    if (u == 0) return FR_TENS[t] + if (t == 8) "s" else ""
    if (u == 1 && t != 8) return "${FR_TENS[t]} et un"
    return "${FR_TENS[t]} ${FR_UNITS_0_19[u]}"
}

private fun frSub1000(n: Int): String {
    if (n < 100) return frSub100(n)
    val h = n / 100
    val r = n % 100
    val head = if (h == 1) "cent" else "${FR_UNITS_0_19[h]} cent"
    return if (r == 0) head else "$head ${frSub100(r)}"
}

internal fun intToFrenchWords(num: Int): String {
    if (num < 0) return ""
    if (num < 1000) return frSub1000(num)
    if (num < 1_000_000) {
        val k = num / 1000
        val r = num % 1000
        val kh = if (k == 1) "mille" else "${frSub1000(k)} mille"
        return if (r == 0) kh else "$kh ${frSub1000(r)}"
    }
    return num.toString().mapNotNull { ch ->
        val d = ch.digitToIntOrNull() ?: return@mapNotNull null
        FR_UNITS_0_19[d]
    }.joinToString(" ")
}

internal fun expandFrenchForLipSync(text: String): String {
    if (text.isEmpty()) return ""
    var out = TIME_REGEX.replace(text) { m ->
        val hw = m.groupValues[1].toIntOrNull()?.let(::intToFrenchWords).orEmpty()
        val mv = m.groupValues[2].toIntOrNull() ?: 0
        if (mv > 0) "$hw heures ${intToFrenchWords(mv)}" else "$hw heures"
    }
    out = PERCENT_REGEX.replace(out) { m ->
        val n = m.groupValues[1].toIntOrNull()?.let(::intToFrenchWords).orEmpty()
        "$n pour cent"
    }
    out = EURO_REGEX.replace(out) { m ->
        val n = m.groupValues[1].toIntOrNull()?.let(::intToFrenchWords).orEmpty()
        "$n euros"
    }
    out = DECIMAL_REGEX.replace(out) { m ->
        val a = m.groupValues[1].toIntOrNull()?.let(::intToFrenchWords).orEmpty()
        val b = m.groupValues[2].toIntOrNull()?.let(::intToFrenchWords).orEmpty()
        "$a virgule $b"
    }
    out = NUMBER_REGEX.replace(out) { m ->
        m.value.toIntOrNull()?.let(::intToFrenchWords) ?: m.value
    }
    return out
}

private fun isFrenchLetter(c: Char?): Boolean {
    if (c == null) return false
    return (c in 'a'..'z') || c in "àâäçéèêëîïôöùûüœ"
}

private fun isFrenchVowel(c: Char?): Boolean {
    return c != null && c in "aeiouyàâéèêëîïôùûœ"
}

internal fun compileFrenchLipSyncSequence(text: String): CompiledLipSyncSequence {
    val t = expandFrenchForLipSync(text).lowercase()
    val n = t.length
    var u = 0f
    val out = ArrayList<VisemeSegment>(n)

    fun add(
        open: Float,
        width: Float,
        duration: Float,
        pucker: Float = 0f,
        lipPress: Float = 0f,
        bite: Float = 0f,
        tongueLift: Float = 0f
    ) {
        out.add(
            VisemeSegment(
                open = open,
                width = width,
                u0 = u,
                duration = duration,
                isPause = false,
                isWordSpace = false,
                pucker = pucker,
                lipPress = lipPress,
                bite = bite,
                tongueLift = tongueLift
            )
        )
        u += duration
    }

    fun addPause(duration: Float, isWordSpace: Boolean) {
        out.add(
            VisemeSegment(
                open = 0.015f,
                width = 1f,
                u0 = u,
                duration = duration,
                isPause = true,
                isWordSpace = isWordSpace
            )
        )
        u += duration
    }

    var i = 0
    while (i < n) {
        val c = t[i]
        val nx = t.getOrNull(i + 1)
        val nx2 = t.getOrNull(i + 2)
        val nx3 = t.getOrNull(i + 3)

        if (c.isWhitespace() || c == '-' || c == '\'' || c == '\u2019') {
            addPause(0.24f, isWordSpace = true)
            i++
            continue
        }
        if (c in ".!?…") {
            addPause(2.4f, isWordSpace = false)
            i++
            continue
        }
        if (c in ",;:") {
            addPause(1.35f, isWordSpace = false)
            i++
            continue
        }
        if (!isFrenchLetter(c)) {
            i++
            continue
        }

        // Trigrammes français
        if (c == 'e' && nx == 'a' && nx2 == 'u') {
            add(0.68f, 0.58f, 1.40f, pucker = 0.78f)
            i += 3
            continue
        }
        if (c == 'o' && nx == 'i' && nx2 == 'n') {
            add(0.38f, 0.56f, 0.75f, pucker = 0.72f)
            add(0.46f, 1.16f, 1.15f)
            i += 3
            continue
        }
        if (c == 'i' && nx == 'e' && nx2 == 'n' && !(isFrenchLetter(nx3) && isFrenchVowel(nx3))) {
            add(0.32f, 1.24f, 0.68f, tongueLift = 0.1f)
            add(0.48f, 1.18f, 1.15f)
            i += 3
            continue
        }
        if ((c == 'a' || c == 'e') && nx == 'i' && (nx2 == 'n' || nx2 == 'm') && !(isFrenchLetter(nx3) && isFrenchVowel(nx3))) {
            add(0.48f, 1.18f, 1.35f)
            i += 3
            continue
        }
        if (c == 'e' && nx == 'u' && nx2 == 'r') {
            add(0.52f, 0.78f, 1.28f, pucker = 0.45f, tongueLift = 0.25f)
            i += 2
            continue
        }
        if (c == 't' && nx == 'i' && nx2 == 'o' && nx3 == 'n') {
            add(0.24f, 1.08f, 0.55f, tongueLift = 0.35f)
            add(0.32f, 1.22f, 0.52f)
            add(0.62f, 0.54f, 1.35f, pucker = 0.80f)
            i += 4
            continue
        }
        if (c == 'i' && nx == 'l' && nx2 == 'l') {
            add(0.34f, 1.28f, 0.90f, tongueLift = 0.25f)
            i += 3
            continue
        }

        // Digrammes français
        if (c == 'a' && nx == 'u') {
            add(0.68f, 0.58f, 1.40f, pucker = 0.78f)
            i += 2
            continue
        }
        if (c == 'o' && nx == 'u') {
            add(0.44f, 0.50f, 1.38f, pucker = 0.90f)
            i += 2
            continue
        }
        if (c == 'o' && nx == 'i') {
            add(0.46f, 0.56f, 0.70f, pucker = 0.75f)
            add(0.94f, 1.06f, 1.08f, pucker = 0.05f)
            i += 2
            continue
        }
        if (c == 'u' && nx == 'i') {
            add(0.38f, 0.54f, 0.64f, pucker = 0.82f)
            add(0.34f, 1.28f, 1.05f, tongueLift = 0.15f)
            i += 2
            continue
        }
        if ((c == 'a' || c == 'e') && nx == 'i') {
            add(0.56f, 1.22f, 1.32f)
            i += 2
            continue
        }
        if ((c == 'e' || c == 'œ') && nx == 'u') {
            add(0.48f, 0.74f, 1.28f, pucker = 0.55f)
            i += 2
            continue
        }
        if (c == 'c' && nx == 'h') {
            add(0.24f, 0.64f, 0.78f, pucker = 0.68f)
            i += 2
            continue
        }
        if (c == 'p' && nx == 'h') {
            add(0.16f, 1.06f, 0.72f, bite = 0.95f)
            i += 2
            continue
        }
        if (c == 't' && nx == 'h') {
            add(0.26f, 1.08f, 0.58f, tongueLift = 0.78f)
            i += 2
            continue
        }
        if (c == 'q' && nx == 'u') {
            add(0.22f, 0.98f, 0.52f, tongueLift = 0.12f)
            i += 2
            continue
        }
        if (c == 'g' && nx == 'u' && (nx2 == 'e' || nx2 == 'i' || nx2 == 'y')) {
            add(0.26f, 1.04f, 0.55f, tongueLift = 0.15f)
            i += 2
            continue
        }
        if (c == 'g' && nx == 'n') {
            add(0.24f, 1.14f, 0.74f, tongueLift = 0.55f)
            i += 2
            continue
        }

        // Nasales
        if (c in "aeiouy" && (nx == 'n' || nx == 'm') && !(isFrenchLetter(nx2) && isFrenchVowel(nx2)) && nx2 != 'n' && nx2 != 'm') {
            when (c) {
                'o' -> add(0.62f, 0.54f, 1.42f, pucker = 0.80f)
                'a', 'e' -> add(0.78f, 0.84f, 1.42f, pucker = 0.36f)
                else -> add(0.46f, 1.20f, 1.35f)
            }
            i += 2
            continue
        }

        val endW = !isFrenchLetter(nx)
        if (c == 'e' && nx == 'r' && endW) {
            add(0.54f, 1.22f, 1.32f)
            i += 2
            continue
        }
        if (c == 'e' && nx == 'z' && endW) {
            add(0.54f, 1.22f, 1.32f)
            i += 2
            continue
        }
        if (c == 'e' && nx == 's' && endW) {
            add(0.14f, 1.02f, 0.20f)
            i += 2
            continue
        }
        if (endW && i > 0 && c in "stxdzpg") {
            add(0.04f, 1.0f, 0.10f)
            i++
            continue
        }
        if (c == 'e' && endW) {
            var k = i
            while (k > 0 && isFrenchLetter(t[k - 1])) k--
            if (i - k + 1 > 2) add(0.16f, 1.02f, 0.22f)
            else add(0.40f, 1.08f, 0.72f, pucker = 0.12f)
            i++
            continue
        }
        if (c == 'h') {
            i++
            continue
        }
        FR_VOWELS[c]?.let { v ->
            add(v.open, v.width, v.duration, pucker = v.pucker, tongueLift = v.tongueLift)
            i++
            continue
        }
        when {
            c in "bpm" -> add(0f, 0.96f, 0.62f, lipPress = 0.98f)
            c in "fv" -> add(0.16f, 1.06f, 0.70f, bite = 0.95f)
            c in "tdln" -> add(0.24f, 1.08f, 0.56f, tongueLift = 0.78f)
            c in "szç" || (c == 'c' && (nx == 'e' || nx == 'i' || nx == 'y')) -> add(0.18f, 1.16f, 0.62f, tongueLift = 0.35f)
            c == 'j' || (c == 'g' && (nx == 'e' || nx == 'i' || nx == 'y')) -> add(0.24f, 0.68f, 0.68f, pucker = 0.62f, tongueLift = 0.20f)
            c == 'r' -> add(0.32f, 0.96f, 0.58f, pucker = 0.15f, tongueLift = 0.42f)
            else -> add(0.26f, 1.06f, 0.56f, tongueLift = 0.18f)
        }
        i++
    }
    val spokenEnd = out.lastOrNull { !it.isPause }?.let { it.u0 + it.duration } ?: u
    return CompiledLipSyncSequence(
        segments = out,
        totalUnits = max(u, 1f),
        spokenEndUnits = max(spokenEnd, 0.5f)
    )
}

internal class SamAvatarAnimationController {
    private var lastFrameMs: Double = 0.0
    private var smoothLevel = 0f
    private var slowEnvelope = 0f
    private var open = 0f
    private var width = 1f
    private var pucker = 0f
    private var lipPress = 0f
    private var bite = 0f
    private var tongueLift = 0f
    private var smile = 0f
    private var eyeLid = 1f
    private var napFactor = 0f

    private var blinkActive = false
    private var blinkPhase = 0f
    private var blinkAtMs = 2400.0

    private var gazeX = 0f
    private var gazeY = 0f
    private var targetGazeX = 0f
    private var targetGazeY = 0f
    private var gazeAtMs = 0.0

    private var nodPhase = 0f
    private var lastTranscript = ""
    private var seq: List<VisemeSegment> = emptyList()
    private var totalUnits = 1f
    private var spokenEndUnits = 0.5f
    private var segIdx = 0
    private var curU = 0f

    // Position et articulation lissées des deux bras et des deux mains + inclinaison du buste
    private var bodyTiltDeg = 0f
    private var lElbowX = 68f
    private var lElbowY = 442f
    private var lHandX = 108f
    private var lHandY = 472f
    private var lHandRotDeg = 20f
    private var lHandOpen = 0.25f

    private var rElbowX = 332f
    private var rElbowY = 442f
    private var rHandX = 292f
    private var rHandY = 472f
    private var rHandRotDeg = -20f
    private var rHandOpen = 0.25f

    private val unitsPerSecond = 11.4f

    private fun expLerp(current: Float, target: Float, speed: Float, dt: Float): Float {
        return current + (target - current) * (1f - exp(-speed * dt))
    }

    fun updateTranscript(isSpeaking: Boolean, transcript: String) {
        if (!isSpeaking) {
            if (lastTranscript.isNotEmpty() || seq.isNotEmpty()) {
                lastTranscript = ""
                seq = emptyList()
                totalUnits = 1f
                spokenEndUnits = 0.5f
                segIdx = 0
                curU = 0f
            }
            return
        }
        val clean = transcript.trim()
        if (clean == lastTranscript) return
        if (clean.isEmpty()) {
            lastTranscript = ""
            seq = emptyList()
            totalUnits = 1f
            spokenEndUnits = 0.5f
            segIdx = 0
            curU = 0f
            return
        }
        val normNew = clean.lowercase()
        val normOld = lastTranscript.lowercase()
        val isExtension = normOld.isNotEmpty() && normNew.startsWith(normOld)
        val compiled = compileFrenchLipSyncSequence(clean)
        seq = compiled.segments
        totalUnits = compiled.totalUnits
        spokenEndUnits = compiled.spokenEndUnits
        lastTranscript = clean
        if (!isExtension) {
            segIdx = 0
            curU = 0f
        } else {
            if (segIdx >= seq.size) segIdx = max(0, seq.size - 1)
            if (curU > totalUnits) curU = max(0f, totalUnits - 1f)
        }
    }

    private fun segmentAt(u: Float): VisemeSegment? {
        if (seq.isEmpty()) return null
        val clamped = min(u, totalUnits - 0.01f)
        while (segIdx < seq.size - 1 && seq[segIdx + 1].u0 <= clamped) segIdx++
        while (segIdx > 0 && seq[segIdx].u0 > clamped) segIdx--
        return seq[segIdx]
    }

    fun resetTiming() {
        lastFrameMs = 0.0
    }

    fun step(
        nowMs: Double,
        isSpeaking: Boolean,
        rawSoundLevel: Float,
        audioProgress: Float,
        gesture: AvatarGesture
    ): AvatarArticulationPose {
        val dt = if (lastFrameMs > 0.0) {
            ((nowMs - lastFrameMs) / 1000.0).toFloat().coerceIn(0.001f, 0.05f)
        } else {
            0.016f
        }
        lastFrameMs = nowMs
        val s = (nowMs / 1000.0).toFloat()

        val clampedLevel = if (isSpeaking) rawSoundLevel.coerceIn(0f, 1f) else 0f
        smoothLevel = expLerp(smoothLevel, clampedLevel, if (isSpeaking) 28f else 20f, dt)
        slowEnvelope = expLerp(slowEnvelope, smoothLevel, if (isSpeaking) 3.4f else 10f, dt)

        var to = 0f
        var tw = 1f
        var tpk = 0f
        var tlp = 0f
        var tbt = 0f
        var ttg = 0f
        val tsmile = when {
            gesture == AvatarGesture.GREETING_WAVE || gesture == AvatarGesture.LAUGHING_WARM -> 0.52f
            gesture == AvatarGesture.ATTENTIVE_LISTENING || gesture == AvatarGesture.AGREEING_NOD -> 0.25f
            isSpeaking -> 0.14f
            else -> 0f
        }

        val energy = min(1.0f, smoothLevel.pow(0.68f) * 1.15f)
        val syllablePulse = ((smoothLevel - slowEnvelope * 0.72f) * 2.5f).coerceIn(0f, 1f)

        fun applyAcousticSyllabicArticulation() {
            val syllA = 0.5f + 0.5f * sin(s * 13.8f + cos(s * 4.7f) * 0.9f)
            val syllB = 0.5f + 0.5f * cos(s * 8.4f)
            val envBoost = (0.42f + 0.36f * syllA + 0.28f * syllablePulse)
            to = min(0.92f, (0.16f + 0.72f * envBoost) * energy)
            tw = 0.84f + 0.30f * (syllB * 2f - 1f)
            tpk = max(0f, -sin(s * 8.1f)) * 0.48f * (0.5f + 0.5f * energy)
            ttg = if (syllA < 0.32f) 0.28f else 0f
            tlp = if (syllA < 0.08f && smoothLevel < 0.16f) 0.55f else 0f
        }

        if (isSpeaking) {
            if (smoothLevel > 0.022f) {
                if (seq.isNotEmpty()) {
                    val hasKnownProgress = audioProgress in 0f..1f
                    if (hasKnownProgress) {
                        val targetU = (audioProgress * totalUnits).coerceIn(0f, max(0f, totalUnits - 0.02f))
                        val lerpSpeed = if (abs(targetU - curU) > 1.8f) 26f else 16f
                        curU = expLerp(curU, targetU, lerpSpeed, dt)
                    } else {
                        val remainingToSpokenEnd = (spokenEndUnits - curU).coerceAtLeast(0f)
                        val paceScale = if (remainingToSpokenEnd < 3.0f) {
                            (0.35f + 0.65f * (remainingToSpokenEnd / 3.0f)).coerceIn(0.25f, 1f)
                        } else {
                            1.0f
                        }
                        val cadence = unitsPerSecond * (0.72f + energy * 0.46f) * paceScale
                        curU = min(curU + cadence * dt, max(0f, totalUnits - 0.02f))
                    }

                    val tailExhaustedStreaming = !hasKnownProgress && curU >= max(0f, spokenEndUnits - 0.14f)
                    val tailExhaustedSynced = hasKnownProgress &&
                        curU >= max(0f, spokenEndUnits - 0.05f) &&
                        smoothLevel > 0.085f

                    if (tailExhaustedStreaming || tailExhaustedSynced) {
                        // La voix parle toujours après la fin du texte reçu/compilé :
                        // bascule fluide sur une articulation pilotée en direct par l'énergie audio.
                        applyAcousticSyllabicArticulation()
                    } else {
                        val sg = segmentAt(curU)
                        if (sg != null) {
                            when {
                                sg.isPause -> {
                                    if (!sg.isWordSpace && smoothLevel > 0.12f) {
                                        // Décalage ponctuel sur un long monologue : la voix est encore forte,
                                        // on évite de fermer la bouche pendant qu'une syllabe est prononcée.
                                        applyAcousticSyllabicArticulation()
                                    } else {
                                        to = if (sg.isWordSpace) 0.10f + energy * 0.20f else 0.02f + energy * 0.06f
                                        tw = 1.0f
                                    }
                                }
                                sg.lipPress > 0.5f -> {
                                    to = 0f
                                    tw = 0.95f
                                    tlp = sg.lipPress
                                }
                                sg.bite > 0.5f -> {
                                    to = 0.14f + energy * 0.10f
                                    tw = 1.06f
                                    tbt = sg.bite
                                }
                                sg.open <= 0.24f -> {
                                    to = 0.12f + energy * 0.16f
                                    tw = sg.width
                                    tpk = sg.pucker
                                    ttg = sg.tongueLift
                                }
                                else -> {
                                    to = min(1.0f, sg.open * (0.34f + 0.74f * energy))
                                    tw = sg.width
                                    tpk = sg.pucker * (0.7f + 0.3f * energy)
                                    ttg = sg.tongueLift
                                }
                            }
                        }
                    }
                } else {
                    applyAcousticSyllabicArticulation()
                }
            } else {
                to = 0.015f
                tw = 1.0f
            }
        }

        open = expLerp(open, to, if (isSpeaking) 36f else 22f, dt)
        width = expLerp(width, tw, if (isSpeaking) 28f else 18f, dt)
        pucker = expLerp(pucker, tpk, 26f, dt)
        lipPress = expLerp(lipPress, tlp, 34f, dt)
        bite = expLerp(bite, tbt, 30f, dt)
        tongueLift = expLerp(tongueLift, ttg, 28f, dt)
        smile = expLerp(smile, tsmile, 8f, dt)

        val targetNap = if (gesture == AvatarGesture.RESTING_NAP) 1f else 0f
        napFactor = expLerp(napFactor, targetNap, 4f, dt)

        if (nowMs > blinkAtMs && !blinkActive) {
            blinkActive = true
            blinkPhase = 0f
            blinkAtMs = nowMs + 2200.0 + Random.nextDouble() * 3600.0
        }
        var blinkFactor = 1f
        if (blinkActive) {
            blinkPhase += dt * 8.2f
            if (blinkPhase >= 1f) {
                blinkActive = false
                blinkFactor = 1f
            } else {
                blinkFactor = max(0.02f, abs(cos(blinkPhase * PI.toFloat())))
            }
        }
        val targetEyeOpen = blinkFactor * (1f - 0.84f * napFactor)
        eyeLid = expLerp(eyeLid, targetEyeOpen, 48f, dt)

        if (nowMs > gazeAtMs) {
            if (gesture == AvatarGesture.THINKING_REFLECTIVE) {
                targetGazeX = 2.6f + Random.nextFloat() * 1.4f
                targetGazeY = -1.8f - Random.nextFloat() * 0.7f
                gazeAtMs = nowMs + 1100.0 + Random.nextDouble() * 1400.0
            } else {
                targetGazeX = (Random.nextFloat() - 0.5f) * 3.8f
                targetGazeY = (Random.nextFloat() - 0.5f) * 1.8f
                gazeAtMs = nowMs + 950.0 + Random.nextDouble() * 2000.0
            }
        }
        gazeX = expLerp(gazeX, targetGazeX, 7f, dt)
        gazeY = expLerp(gazeY, targetGazeY, 7f, dt)

        if (gesture == AvatarGesture.AGREEING_NOD || gesture == AvatarGesture.LAUGHING_WARM) {
            nodPhase += dt * 6.5f
        } else {
            nodPhase = 0f
        }

        // Mouvements expressifs de la tête et du buste synchronisés sur la parole et les gestes
        val laughBounce = if (gesture == AvatarGesture.LAUGHING_WARM) sin(s * 13.5f) * 2.8f else 0f
        val agreeNod = if (gesture == AvatarGesture.AGREEING_NOD) sin(nodPhase) * 4.4f else 0f
        val listenNod = if (gesture == AvatarGesture.ATTENTIVE_LISTENING && napFactor < 0.2f) {
            max(0f, sin(s * 0.95f)) * 1.4f
        } else {
            0f
        }
        val thinkTilt = if (gesture == AvatarGesture.THINKING_REFLECTIVE) 5.2f else 0f
        val greetTilt = if (gesture == AvatarGesture.GREETING_WAVE) -3.6f else 0f
        val speakAccent = if (isSpeaking) (open * 2.2f + smoothLevel * 2.8f + syllablePulse * 1.6f) else 0f

        val lean = sin(s * 0.55f) * 1.6f + if (isSpeaking) sin(s * 1.15f) * 2.4f + cos(s * 0.43f) * 1.2f else 0f
        val sway = sin(s * 0.65f) * 1.2f +
            (if (isSpeaking) sin(s * 1.05f) * 2.9f + cos(s * 0.52f) * 1.7f else 0f) +
            thinkTilt +
            greetTilt
        val nod = sin(s * 1.15f) * 1.0f +
            (if (isSpeaking) sin(s * 2.35f) * 1.35f else 0f) +
            speakAccent +
            agreeNod +
            listenNod +
            laughBounce +
            napFactor * 5.0f
        val browLift = (if (isSpeaking) -1.5f * open - smoothLevel * 2.1f else 0f) +
            (if (gesture == AvatarGesture.GREETING_WAVE || gesture == AvatarGesture.LAUGHING_WARM) -2.2f else 0f) +
            (if (gesture == AvatarGesture.THINKING_REFLECTIVE) -1.3f else 0f)

        val targetBodyTilt = sway * 0.28f
        bodyTiltDeg = expLerp(bodyTiltDeg, targetBodyTilt, 7f, dt)
        val bodyShiftX = lean * 0.65f
        val bodyShiftY = sin(s * 1.45f) * 1.1f - (if (isSpeaking) smoothLevel * 1.2f else 0f) + laughBounce * 0.45f

        // Cinématique naturelle des deux mains et avant-bras selon l'attitude et le rythme vocal
        val pulseLift = if (isSpeaking) (smoothLevel * 14f + syllablePulse * 9f) else 0f
        val convCycle = s * 0.85f
        val convAlt = 0.5f + 0.5f * sin(s * 0.42f) // Alterne doucement main droite / deux mains

        var tlElbowX = 68f
        var tlElbowY = 442f
        var tlHandX = 110f
        var tlHandY = 472f
        var tlHandRot = 20f
        var tlHandOpen = 0.22f

        var trElbowX = 332f
        var trElbowY = 442f
        var trHandX = 290f
        var trHandY = 472f
        var trHandRot = -20f
        var trHandOpen = 0.22f

        when {
            gesture == AvatarGesture.RESTING_NAP -> {
                tlElbowX = 68f; tlElbowY = 446f
                tlHandX = 108f; tlHandY = 478f; tlHandRot = 14f; tlHandOpen = 0.14f
                trElbowX = 332f; trElbowY = 446f
                trHandX = 292f; trHandY = 478f; trHandRot = -14f; trHandOpen = 0.14f
            }
            gesture == AvatarGesture.GREETING_WAVE -> {
                // Main droite levée à côté de l'épaule pour saluer franchement sans cacher le visage
                val wave = sin(s * 6.4f)
                trElbowX = 342f
                trElbowY = 374f + sin(s * 3.2f) * 3f
                trHandX = 318f + wave * 18f
                trHandY = 282f - abs(wave) * 6f
                trHandRot = 12f + wave * 24f
                trHandOpen = 0.98f

                tlElbowX = 72f
                tlElbowY = 438f
                tlHandX = 132f
                tlHandY = 430f + sin(s * 2.0f) * 4f
                tlHandRot = 36f
                tlHandOpen = 0.52f
            }
            gesture == AvatarGesture.THINKING_REFLECTIVE -> {
                // Main droite levée vers le menton en posture réflexive, main gauche posée
                trElbowX = 324f
                trElbowY = 406f
                trHandX = 248f + sin(s * 0.9f) * 3f
                trHandY = 318f + cos(s * 0.7f) * 3f
                trHandRot = -34f
                trHandOpen = 0.28f

                tlElbowX = 70f
                tlElbowY = 442f
                tlHandX = 124f
                tlHandY = 462f
                tlHandRot = 24f
                tlHandOpen = 0.22f
            }
            gesture == AvatarGesture.DEMONSTRATING -> {
                // Gestuelle ample de présentation des deux mains devant le buste
                val sweep = sin(s * 2.1f)
                trElbowX = 334f
                trElbowY = 414f - pulseLift * 0.35f
                trHandX = 250f + sweep * 22f
                trHandY = 368f - pulseLift * 0.65f + cos(s * 2.4f) * 10f
                trHandRot = -26f + sweep * 18f
                trHandOpen = 0.88f

                tlElbowX = 68f
                tlElbowY = 420f - pulseLift * 0.25f
                tlHandX = 148f - sweep * 14f
                tlHandY = 384f - pulseLift * 0.45f + sin(s * 2.1f) * 8f
                tlHandRot = 28f - sweep * 14f
                tlHandOpen = 0.80f
            }
            gesture == AvatarGesture.AGREEING_NOD -> {
                val beat = sin(nodPhase)
                trElbowX = 332f
                trElbowY = 422f
                trHandX = 262f + beat * 8f
                trHandY = 396f - abs(beat) * 12f
                trHandRot = -28f
                trHandOpen = 0.78f

                tlElbowX = 68f
                tlElbowY = 424f
                tlHandX = 138f - beat * 8f
                tlHandY = 400f - abs(beat) * 10f
                tlHandRot = 28f
                tlHandOpen = 0.75f
            }
            gesture == AvatarGesture.LAUGHING_WARM -> {
                val bounce = sin(s * 7.5f) * 7f
                trElbowX = 332f
                trElbowY = 420f + bounce * 0.5f
                trHandX = 258f + cos(s * 3.1f) * 10f
                trHandY = 398f + bounce
                trHandRot = -24f + sin(s * 4.2f) * 10f
                trHandOpen = 0.86f

                tlElbowX = 68f
                tlElbowY = 420f + bounce * 0.5f
                tlHandX = 142f - cos(s * 3.1f) * 10f
                tlHandY = 400f + bounce
                tlHandRot = 24f - sin(s * 4.2f) * 10f
                tlHandOpen = 0.84f
            }
            isSpeaking -> {
                // Parle naturellement avec les mains : mouvements rythmés sur l'intensité et le phrasé
                val rWave = sin(convCycle * 1.45f)
                val lWave = cos(convCycle * 1.12f)
                val rLift = pulseLift * (0.65f + 0.35f * convAlt)
                val lLift = pulseLift * (0.45f + 0.45f * (1f - convAlt))

                trElbowX = 330f + rWave * 6f
                trElbowY = 424f - rLift * 0.30f
                trHandX = 260f + rWave * 16f - convAlt * 10f
                trHandY = 396f - rLift * 0.80f + sin(s * 3.2f) * 6f * (0.35f + smoothLevel)
                trHandRot = -26f + rWave * 16f
                trHandOpen = (0.50f + 0.44f * energy + 0.12f * syllablePulse).coerceIn(0.30f, 0.98f)

                tlElbowX = 70f - lWave * 6f
                tlElbowY = 428f - lLift * 0.25f
                tlHandX = 138f + lWave * 14f + (1f - convAlt) * 10f
                tlHandY = 406f - lLift * 0.68f + cos(s * 2.7f) * 5f * (0.35f + smoothLevel)
                tlHandRot = 26f + lWave * 14f
                tlHandOpen = (0.42f + 0.42f * energy + 0.10f * syllablePulse).coerceIn(0.26f, 0.94f)
            }
            else -> {
                // Écoute attentive : mains posées mais vivantes (respiration légère)
                val breathe = sin(s * 1.4f)
                trElbowX = 330f
                trElbowY = 440f + breathe * 2f
                trHandX = 282f + sin(s * 0.5f) * 4f
                trHandY = 456f + breathe * 3.5f
                trHandRot = -22f + sin(s * 0.6f) * 4f
                trHandOpen = 0.28f

                tlElbowX = 70f
                tlElbowY = 440f + breathe * 2f
                tlHandX = 118f - sin(s * 0.5f) * 4f
                tlHandY = 456f + breathe * 3.5f
                tlHandRot = 22f - sin(s * 0.6f) * 4f
                tlHandOpen = 0.28f
            }
        }

        val armLerpSpeed = if (gesture == AvatarGesture.GREETING_WAVE) 12.5f else 9.0f
        lElbowX = expLerp(lElbowX, tlElbowX, armLerpSpeed, dt)
        lElbowY = expLerp(lElbowY, tlElbowY, armLerpSpeed, dt)
        lHandX = expLerp(lHandX, tlHandX, armLerpSpeed, dt)
        lHandY = expLerp(lHandY, tlHandY, armLerpSpeed, dt)
        lHandRotDeg = expLerp(lHandRotDeg, tlHandRot, armLerpSpeed, dt)
        lHandOpen = expLerp(lHandOpen, tlHandOpen, 10f, dt)

        rElbowX = expLerp(rElbowX, trElbowX, armLerpSpeed, dt)
        rElbowY = expLerp(rElbowY, trElbowY, armLerpSpeed, dt)
        rHandX = expLerp(rHandX, trHandX, armLerpSpeed, dt)
        rHandY = expLerp(rHandY, trHandY, armLerpSpeed, dt)
        rHandRotDeg = expLerp(rHandRotDeg, trHandRot, armLerpSpeed, dt)
        rHandOpen = expLerp(rHandOpen, trHandOpen, 10f, dt)

        return AvatarArticulationPose(
            open = open,
            width = width,
            pucker = pucker,
            lipPress = lipPress,
            bite = bite,
            tongueLift = tongueLift,
            smile = smile,
            eyeLidOpen = eyeLid,
            gazeX = gazeX,
            gazeY = gazeY,
            headLeanX = lean + sway * 0.75f,
            headNodY = nod,
            headSwayDeg = sway,
            browLiftY = browLift,
            bodyX = bodyShiftX,
            bodyY = bodyShiftY,
            bodyTiltDeg = bodyTiltDeg,
            leftShoulderX = 86f + bodyShiftX,
            leftShoulderY = 386f + bodyShiftY,
            leftElbowX = lElbowX + bodyShiftX,
            leftElbowY = lElbowY + bodyShiftY,
            leftHandX = lHandX + bodyShiftX,
            leftHandY = lHandY + bodyShiftY,
            leftHandRotDeg = lHandRotDeg,
            leftHandOpen = lHandOpen,
            rightShoulderX = 314f + bodyShiftX,
            rightShoulderY = 386f + bodyShiftY,
            rightElbowX = rElbowX + bodyShiftX,
            rightElbowY = rElbowY + bodyShiftY,
            rightHandX = rHandX + bodyShiftX,
            rightHandY = rHandY + bodyShiftY,
            rightHandRotDeg = rHandRotDeg,
            rightHandOpen = rHandOpen
        )
    }
}
