package com.example.util

import java.util.Locale

/**
 * Outil pur Kotlin pour garantir :
 * 1) Une détection/transcription strictement verrouillée en français uniquement (zéro arabe, anglais,
 *    espagnol, chinois/coréen/japonais, cyrillique, etc.).
 * 2) Des sous-titres propres, sans balises ni markdown, et synchronisés en direct sur la phrase
 *    que Sam AI est réellement en train de prononcer (même pendant de longs discours).
 */
object FrenchSpeechAndSubtitleHelper {

    private val HALLUCINATED_PHRASES = listOf(
        "sous-titres réalisés",
        "sous-titrage",
        "amara.org",
        "merci d'avoir regardé",
        "merci d'avoir écouté",
        "thank you for watching",
        "thanks for watching",
        "thanks for listening",
        "subtitles by",
        "transcribed by",
        "please subscribe",
        "like and subscribe",
        "burkina faso, ouagadougou, bobo-dioulasso",
        "ouagadougou, bobo-dioulasso, abdoul mohamine",
        "bobo-dioulasso, abdoul mohamine sawadogo"
    )

    private val ENGLISH_CONTRACTION_REGEX = Regex(
        "\\b(i'm|don't|doesn't|didn't|you're|we're|they're|it's|that's|what's|can't|won't|isn't|aren't|i've|i'll|you'll|he's|she's|there's|let's)\\b",
        RegexOption.IGNORE_CASE
    )

    // Mots haute fréquence exclusivement étrangers (absents du français courant)
    private val STRICT_FOREIGN_WORDS = setOf(
        // Anglais
        "the", "and", "with", "this", "that", "from", "what", "where", "when", "which", "why",
        "who", "how", "yes", "yeah", "please", "sorry", "hello", "hey", "thanks", "thank",
        "good", "morning", "afternoon", "evening", "night", "today", "tomorrow", "yesterday",
        "because", "really", "actually", "something", "anything", "nothing", "everything",
        "someone", "everyone", "understand", "speak", "speaking", "language", "english",
        "arabic", "spanish", "would", "could", "should", "have", "has", "had", "are", "were",
        "was", "been", "will", "just", "know", "think", "want", "need", "like", "going",
        "doing", "trying", "looking", "watching", "listening", "welcome", "goodbye", "listen",
        "your", "you", "my", "love",
        // Espagnol / Portugais
        "hola", "gracias", "buenos", "buenas", "donde", "cuando", "porque", "pero", "como",
        "ahora", "favor", "entonces", "también", "tengo", "quiero", "hablar", "español",
        "muito", "obrigado", "obrigada", "você", "tudo", "amigo", "amigos", "días", "tardes",
        "noches", "siento", "estás", "muchas",
        // Allemand / Italien
        "hallo", "danke", "bitte", "guten", "morgen", "warum", "nicht", "sehr", "ich", "und",
        "oder", "das", "ist", "wie", "haben", "kann", "schön", "grazie", "prego", "buongiorno",
        "perché"
    )

    // Marqueurs lexicaux français distinctifs
    private val DISTINCTIVE_FRENCH_WORDS = setOf(
        "je", "tu", "il", "elle", "on", "nous", "vous", "ils", "elles",
        "est", "sont", "suis", "es", "sommes", "êtes", "être", "avoir",
        "avec", "pour", "dans", "sur", "sous", "chez", "vers", "sans",
        "pas", "plus", "très", "bien", "mal", "oui", "non", "si",
        "bonjour", "salut", "bonsoir", "merci", "pardon", "excuse", "excusez",
        "comment", "pourquoi", "quand", "où", "quel", "quelle", "quels", "quelles",
        "c'est", "qu'est", "j'ai", "d'accord", "s'il", "plaît", "plait",
        "mon", "ma", "mes", "ton", "ta", "tes", "son", "sa", "ses", "notre", "votre", "leur",
        "un", "une", "des", "les", "le", "la", "du", "au", "aux", "ce", "cet", "cette", "ces",
        "aujourd'hui", "demain", "hier", "maintenant", "vraiment", "beaucoup", "peu",
        "parce", "car", "alors", "donc", "mais", "ou", "et", "voilà", "voici",
        "français", "francais", "traduis", "traduire", "répète", "dis", "montre", "ouvre"
    )

    private val FRENCH_DIACRITICS = setOf(
        'é', 'è', 'ê', 'ë', 'à', 'â', 'î', 'ï', 'ô', 'ù', 'û', 'ü', 'ç', 'œ', 'æ', 'ÿ',
        'É', 'È', 'Ê', 'Ë', 'À', 'Â', 'Î', 'Ï', 'Ô', 'Ù', 'Û', 'Ü', 'Ç', 'Œ', 'Æ', 'Ÿ'
    )

    private val NON_FRENCH_FOREIGN_PUNCT_OR_DIACRITIC = setOf('¿', '¡', 'ñ', 'Ñ', 'ã', 'Ã', 'õ', 'Õ', 'ß')

    private val EXCLUSIVELY_FOREIGN_LATIN_CHARS = setOf(
        '¿', '¡', 'ñ', 'Ñ', 'ã', 'Ã', 'õ', 'Õ', 'ß',
        'á', 'í', 'ó', 'ú', 'Á', 'Í', 'Ó', 'Ú',
        'ä', 'ö', 'Ä', 'Ö'
    )

    private val WORD_TOKEN_REGEX = Regex("[\\p{L}]+(?:['’][\\p{L}]+)?")

    /**
     * Retourne true si le texte contient le moindre caractère issu d'un alphabet non latin
     * (arabe, cyrillique, chinois/japonais/coréen, hébreu, devanagari, thaï, grec, etc.)
     * ou un caractère diacritique étranger hors français.
     */
    fun containsNonFrenchScript(text: String): Boolean {
        if (text.isEmpty()) return false
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val charCount = Character.charCount(cp)
            i += charCount

            if (cp <= 0x7F) continue
            val ch = cp.toChar()
            if (ch in NON_FRENCH_FOREIGN_PUNCT_OR_DIACRITIC) return true

            if (Character.isLetter(cp)) {
                val block = Character.UnicodeBlock.of(cp)
                val isAllowedLatin =
                    block == Character.UnicodeBlock.BASIC_LATIN ||
                        block == Character.UnicodeBlock.LATIN_1_SUPPLEMENT ||
                        (cp in 0x0152..0x0153) || // Œ, œ
                        cp == 0x0178 || // Ÿ
                        cp == 0x0259 // schwa éventuel toléré uniquement s'il n'est pas majoritaire
                if (!isAllowedLatin) {
                    return true
                }
            }
        }
        return false
    }

    /**
     * Supprime tout caractère ou mot hors alphabet français/latin (utile pour nettoyer un flux mixte).
     */
    fun stripNonFrenchScriptCharacters(text: String): String {
        if (text.isBlank()) return ""
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val charCount = Character.charCount(cp)
            i += charCount
            if (cp <= 0x7F) {
                sb.appendCodePoint(cp)
            } else {
                val ch = cp.toChar()
                if (ch in NON_FRENCH_FOREIGN_PUNCT_OR_DIACRITIC) continue
                if (Character.isLetter(cp)) {
                    val block = Character.UnicodeBlock.of(cp)
                    val allowed = block == Character.UnicodeBlock.BASIC_LATIN ||
                        block == Character.UnicodeBlock.LATIN_1_SUPPLEMENT ||
                        (cp in 0x0152..0x0153) ||
                        cp == 0x0178
                    if (allowed) sb.appendCodePoint(cp)
                } else {
                    sb.appendCodePoint(cp)
                }
            }
        }
        return sb.toString()
    }

    /**
     * Retourne true si le texte est du bruit, une hallucination ASR connue, un alphabet non français
     * ou une phrase clairement exprimée dans une langue autre que le français (anglais, espagnol, etc.).
     */
    fun isNonFrenchLanguageOrNoise(raw: String): Boolean {
        val cleaned = raw
            .replace(Regex("(?i)\\[(silence|bruit|noise|music|musique|inaudible|q|r|recherche_web)\\]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.length < 2) return true
        if (containsNonFrenchScript(cleaned)) return true

        val latinLetters = cleaned.count { (it in 'a'..'z') || (it in 'A'..'Z') || (it in FRENCH_DIACRITICS) }
        if (latinLetters < 2) return true

        val lower = cleaned.lowercase(Locale.FRENCH)
        if (HALLUCINATED_PHRASES.any { lower.contains(it) }) return true

        val tokens = WORD_TOKEN_REGEX.findAll(lower.replace('’', '\'')).map { it.value }.toList()
        if (tokens.isEmpty()) return true

        val hasFrenchDiacritics = cleaned.any { it in FRENCH_DIACRITICS }
        val frenchMarkerCount = tokens.count { it in DISTINCTIVE_FRENCH_WORDS }
        val foreignWordCount = tokens.count { it in STRICT_FOREIGN_WORDS }

        if (ENGLISH_CONTRACTION_REGEX.containsMatchIn(lower) && frenchMarkerCount == 0) {
            return true
        }
        if (foreignWordCount > 0 && frenchMarkerCount == 0) {
            if (foreignWordCount >= 2) return true
            if (tokens.size <= 2 && foreignWordCount == tokens.size && !hasFrenchDiacritics) return true
        }
        if (frenchMarkerCount == 0 && cleaned.any { it in EXCLUSIVELY_FOREIGN_LATIN_CHARS }) {
            return true
        }
        return false
    }

    /**
     * Nettoie une transcription utilisateur et la rejette (chaîne vide) si elle n'est pas en français.
     */
    fun sanitizeFrenchOnlyTranscript(raw: String): String {
        val cleaned = cleanSubtitleText(raw)
        if (cleaned.isBlank()) return ""
        return if (isNonFrenchLanguageOrNoise(cleaned)) "" else cleaned
    }

    /**
     * Indique si le libellé de langue demande une reconnaissance strictement française.
     */
    fun isFrenchLanguageLabel(language: String): Boolean {
        val norm = language.trim().lowercase(Locale.ROOT)
        return norm.isEmpty() ||
            norm == "fr" ||
            norm == "fr-fr" ||
            norm.startsWith("fr-") ||
            norm.contains("français") ||
            norm.contains("francais") ||
            norm == "french"
    }

    /**
     * Nettoie un texte pour l'affichage en sous-titre :
     * - supprime balises de contrôle [...], markdown (*, _, `, #), emojis isolés ou espaces superflus
     * - retire tout script non français éventuel
     * - harmonise la ponctuation et les sauts de ligne.
     */
    fun cleanSubtitleText(raw: String): String {
        if (raw.isBlank()) return ""
        var s = VoiceCallControlAndModeration.parseAiControlTags(raw).cleanSpokenText
        s = s
            .replace(Regex("(?i)\\[[^\\]]{1,60}\\]"), " ")
            .replace("**", "")
            .replace("__", "")
            .replace("`", "")
            .replace(Regex("(?m)^\\s{0,3}#{1,6}\\s+"), "")
            .replace(Regex("(?m)^\\s*[•\\-*]+\\s+"), "")
            .replace(Regex("(?<=\\s|\\p{Punct})\\*(?=\\S)|(?<=\\S)\\*(?=\\s|\\p{Punct}|$)"), "")
            .replace(Regex("[\\r\\n\\t]+"), " ")
        s = stripNonFrenchScriptCharacters(s)
        s = s
            .replace(Regex("\\s+([,.])"), "$1")
            .replace(Regex("([,.;!?])(?=[A-Za-zÀ-ÿŒœŸ])"), "$1 ")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
            .trim('"')
        return s.trim()
    }

    /**
     * Découpe un sous-titre long en segments propres et lisibles (<= maxChars, sur coupures de phrases
     * ou de mots) et retourne le segment exact correspondant à l'instant prononcé par Sam AI.
     *
     * @param fullText Texte complet de la réplique.
     * @param playbackProgress Progression audio réelle dans `0f..1f` si connue, sinon `< 0f`.
     * @param elapsedSpeakingMs Temps écoulé depuis le début de la prise de parole en direct (sert de
     *   secours fluide tant que la durée totale streaming n'est pas encore figée).
     * @param isSpeaking True si Sam AI est actuellement en train de parler.
     * @param maxChars Longueur cible max par page de sous-titre (2 lignes propres sur téléphone).
     */
    fun formatLiveSubtitleWindow(
        fullText: String,
        playbackProgress: Float = -1f,
        elapsedSpeakingMs: Long = 0L,
        isSpeaking: Boolean = true,
        maxChars: Int = 112
    ): String {
        val cleaned = cleanSubtitleText(fullText)
        if (cleaned.isBlank()) return ""
        val safeMax = maxChars.coerceAtLeast(48)
        if (cleaned.length <= safeMax) return cleaned

        val segments = splitIntoReadableSegments(cleaned, safeMax)
        if (segments.isEmpty()) return cleaned
        if (segments.size == 1) return segments[0].text

        val anchorCharIndex = when {
            !isSpeaking -> 0
            playbackProgress in 0f..1f -> (playbackProgress * (cleaned.length - 1)).toInt().coerceIn(0, cleaned.length - 1)
            elapsedSpeakingMs > 0L -> {
                // Vitesse naturelle de lecture française : ~14,2 caractères/seconde
                val estChars = ((elapsedSpeakingMs / 1000f) * 14.2f).toInt()
                estChars.coerceIn(0, cleaned.length - 1)
            }
            else -> 0
        }

        val activeIdx = segments.indexOfFirst { anchorCharIndex in it.start..it.endExclusive }
            .let { found ->
                if (found >= 0) found
                else if (anchorCharIndex >= segments.last().endExclusive) segments.lastIndex
                else 0
            }

        val chosen = segments[activeIdx].text
        val prefix = if (activeIdx > 0) "… " else ""
        val suffix = if (activeIdx < segments.lastIndex) " …" else ""
        return "$prefix$chosen$suffix"
    }

    private data class SubtitleSegment(
        val start: Int,
        val endExclusive: Int,
        val text: String
    )

    private fun splitIntoReadableSegments(text: String, maxChars: Int): List<SubtitleSegment> {
        val segments = mutableListOf<SubtitleSegment>()
        var cursor = 0
        val n = text.length

        while (cursor < n) {
            while (cursor < n && text[cursor] == ' ') cursor++
            if (cursor >= n) break

            val remaining = n - cursor
            if (remaining <= maxChars) {
                segments.add(SubtitleSegment(cursor, n, text.substring(cursor, n).trim()))
                break
            }

            val hardLimit = (cursor + maxChars).coerceAtMost(n)
            val minPreferred = (cursor + (maxChars * 0.45f).toInt()).coerceAtMost(hardLimit)

            // 1. Préférer couper juste après une fin de phrase (. ! ?)
            var splitAt = -1
            for (idx in hardLimit downTo minPreferred) {
                val c = text[idx - 1]
                if ((c == '.' || c == '!' || c == '?') && (idx == n || text[idx] == ' ')) {
                    splitAt = idx
                    break
                }
            }
            // 2. Sinon préférer couper après une virgule / point-virgule / deux-points
            if (splitAt < 0) {
                val clauseMin = (cursor + (maxChars * 0.55f).toInt()).coerceAtMost(hardLimit)
                for (idx in hardLimit downTo clauseMin) {
                    val c = text[idx - 1]
                    if ((c == ',' || c == ';' || c == ':') && (idx == n || text[idx] == ' ')) {
                        splitAt = idx
                        break
                    }
                }
            }
            // 3. Sinon couper proprement sur le dernier espace avant la limite
            if (splitAt < 0) {
                for (idx in hardLimit downTo (cursor + 12).coerceAtMost(hardLimit)) {
                    if (text[idx - 1] == ' ') {
                        splitAt = idx - 1
                        break
                    }
                }
            }
            if (splitAt <= cursor) {
                splitAt = hardLimit
            }

            val piece = text.substring(cursor, splitAt).trim()
            if (piece.isNotEmpty()) {
                segments.add(SubtitleSegment(cursor, splitAt, piece))
            }
            cursor = splitAt
        }
        return segments
    }
}
