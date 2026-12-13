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
    val totalUnits: Float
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
    val bodyY: Float = 0f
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
    return CompiledLipSyncSequence(segments = out, totalUnits = max(u, 1f))
}

internal class SamAvatarAnimationController {
    private var lastFrameMs: Double = 0.0
    private var smoothLevel = 0f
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
    private var segIdx = 0
    private var curU = 0f

    private val unitsPerSecond = 14.4f

    private fun expLerp(current: Float, target: Float, speed: Float, dt: Float): Float {
        return current + (target - current) * (1f - exp(-speed * dt))
    }

    fun updateTranscript(isSpeaking: Boolean, transcript: String) {
        if (!isSpeaking) {
            if (lastTranscript.isNotEmpty() || seq.isNotEmpty()) {
                lastTranscript = ""
                seq = emptyList()
                totalUnits = 1f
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

        var to = 0f
        var tw = 1f
        var tpk = 0f
        var tlp = 0f
        var tbt = 0f
        var ttg = 0f
        val tsmile = when {
            gesture == AvatarGesture.GREETING_WAVE || gesture == AvatarGesture.LAUGHING_WARM -> 0.52f
            gesture == AvatarGesture.ATTENTIVE_LISTENING || gesture == AvatarGesture.AGREEING_NOD -> 0.25f
            isSpeaking -> 0.12f
            else -> 0f
        }

        if (isSpeaking) {
            if (smoothLevel > 0.022f) {
                val energy = min(1.0f, smoothLevel.pow(0.68f) * 1.15f)
                if (seq.isNotEmpty()) {
                    if (audioProgress in 0f..1f) {
                        val targetU = (audioProgress * totalUnits).coerceIn(0f, max(0f, totalUnits - 0.02f))
                        val lerpSpeed = if (abs(targetU - curU) > 1.8f) 26f else 16f
                        curU = expLerp(curU, targetU, lerpSpeed, dt)
                    } else {
                        val cadence = unitsPerSecond * (0.78f + energy * 0.44f)
                        curU = min(curU + cadence * dt, max(0f, totalUnits - 0.02f))
                    }
                    val sg = segmentAt(curU)
                    if (sg != null) {
                        when {
                            sg.isPause -> {
                                to = if (sg.isWordSpace) 0.10f + energy * 0.18f else 0.02f + energy * 0.06f
                                tw = 1.0f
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
                } else {
                    val syll = 0.5f + 0.5f * sin(s * 15.0f)
                    to = min(0.92f, (0.20f + 0.66f * syll) * energy)
                    tw = 0.84f + 0.30f * sin(s * 9.0f)
                    tpk = max(0f, -sin(s * 9.0f)) * 0.45f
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
                targetGazeX = 2.5f + Random.nextFloat() * 1.5f
                targetGazeY = -1.6f - Random.nextFloat() * 0.7f
                gazeAtMs = nowMs + 1100.0 + Random.nextDouble() * 1400.0
            } else {
                targetGazeX = (Random.nextFloat() - 0.5f) * 4.0f
                targetGazeY = (Random.nextFloat() - 0.5f) * 1.9f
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

        val laughBounce = if (gesture == AvatarGesture.LAUGHING_WARM) sin(s * 14f) * 2.0f else 0f
        val agreeNod = if (gesture == AvatarGesture.AGREEING_NOD) sin(nodPhase) * 2.5f else 0f
        val thinkTilt = if (gesture == AvatarGesture.THINKING_REFLECTIVE) 3.0f else 0f
        val speakAccent = if (isSpeaking) (open * 1.1f + smoothLevel * 1.6f) else 0f

        val lean = sin(s * 0.55f) * 1.0f + if (isSpeaking) sin(s * 1.25f) * 0.85f else 0f
        val sway = sin(s * 0.65f) * 0.50f + (if (isSpeaking) sin(s * 1.55f) * 0.60f else 0f) + thinkTilt
        val nod = sin(s * 1.15f) * 0.70f + speakAccent + agreeNod + laughBounce + napFactor * 4.0f
        val browLift = (if (isSpeaking) -1.1f * open - smoothLevel * 1.5f else 0f) +
            (if (gesture == AvatarGesture.GREETING_WAVE || gesture == AvatarGesture.LAUGHING_WARM) -1.9f else 0f) +
            (if (gesture == AvatarGesture.THINKING_REFLECTIVE) -1.1f else 0f)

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
            bodyX = lean * 0.75f,
            bodyY = sin(s * 1.45f) * 0.85f + laughBounce * 0.4f
        )
    }
}
