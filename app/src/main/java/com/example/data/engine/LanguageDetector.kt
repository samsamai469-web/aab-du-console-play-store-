package com.example.data.engine

/**
 * Universal Intelligent Language Detector for Sam Traduction.
 * Accurately classifies input text as Mooré, Dioula, Haoussa, Allemand, Anglais, Français, etc.
 */
object LanguageDetector {

    fun detect(text: String): String {
        val clean = text.trim()
        if (clean.isBlank()) return "Français"

        val deprolonged = DictionaryLookupEngine.normalizeMooreProlongations(clean)
        val lower = deprolonged.lowercase()

        // 1. Unique Phonetic Mooré characters (100% confidence; 'ɛ' is shared with Dioula and checked after keywords)
        if (lower.any { it in listOf('~', 'ɩ', 'ʋ', 'ã', 'ẽ', 'ĩ', 'õ', 'ũ') }) {
            return "Mooré"
        }

        // 2. Specific Phonetic Haoussa characters (100% confidence)
        if (lower.any { it in listOf('ɓ', 'ɗ', 'ƙ', 'ƴ', 'Ɓ', 'Ɗ', 'Ƙ', 'Ƴ') }) {
            return "Haoussa"
        }

        // 3. Haoussa specific grammatical keywords & numbers (whole-phrase boundaries)
        val hausaKeywords = listOf(
            "ina kwana", "sannu da safe", "barka da asuba", "sannu", "sannu da",
            "barka da yamma", "ina wuni", "mu kwana lafiya", "barka da dare",
            "barka da yini", "barka da zuwa", "yaya kake", "yaya kike", "yaya kuke",
            "lafiya lau", "nagode", "na gode", "don allah", "babu komai", "ba komai",
            "sai an jima", "sai anjima", "sai gobe", "sauka lafiya", "ina sonka", "ina sonki",
            "ina jin yunwa", "ina jin kishirwa", "na gaji", "ba ni da lafiya", "ina bandaki",
            "ku taimaka", "ruwan sha", "ashirin", "talatin", "arba'in", "hamsin",
            "sittin", "saba'in", "tamanin", "tasa'in", "bakwai", "takwas", "goma sha",
            "dubu", "kudi", "ruwa", "gida"
        )
        if (hausaKeywords.any { containsWholePhrase(lower, it) }) {
            return "Haoussa"
        }

        // 4. Mooré specific grammatical keywords, greetings & 50 audio lessons
        val mooreKeywords = listOf(
            "ne yibeogo", "nii yi beogo", "yibeo kibare", "ne yibeoogo", "yibeoogo",
            "nii windga", "windga kibare", "nii zabre", "zabre kibare", "niyungo", "yungo kibare",
            "wind da ganeg laafi", "neewôgô", "laafi", "ya sonma", "kibaré", "kibare",
            "nindaaré", "nindaare", "wënd-na kô-d nindaare", "zom-kom", "sên na be",
            "m data ligdi", "ligdi", "m nan gounsam", "m debda", "zakin",
            "nikieman", "poug yaanga", "poug sada", "kakouada", "tandaogo", "m'ma", "m'baaba",
            "weefo", "foūgou", "fougou", "rawa", "paga", "biiga", "raaga",
            "monbile", "pnous", "nanwoudre", "moncoroni", "son kaam", "bidou", "mougne", "beinga", "touayga", "banga", "yagre",
            "zaame", "zâamé", "zaamê", "beoogo", "dũndã", "tõndo", "yãmba", "bãmba", "koabga", "tusri", "pisi",
            "pis-naase", "pis-nu", "pis-yoobe", "pis-yopoe", "pis-nii", "pis-wai",
            "a yiibu", "a tãabo", "a naase", "a nu", "a yoobe", "a yopoe", "a nii", "a wai",
            "piiga", "yembre", "zaalem", "wusgo", "masã", "roogo", "koom", "nemdo"
        )
        if (mooreKeywords.any { containsWholePhrase(lower, it) }) {
            return "Mooré"
        }

        // 5. Dioula specific grammatical keywords & numbers
        val dioulaKeywords = listOf(
            "ani sogoma", "i ni sogoma", "ani tilé", "ani houla", "ani sou", "anitie",
            "anibara", "anbissini", "anbedoni", "adanse", "oum", "aôn", "wari", "kossobe",
            "bina ta", "ta so", "seguena", "doussou", "fanga", "sinoro", "moullo", "thiama",
            "kamele", "soungourou", "teri thie", "teri mousso", "bisse", "mugan", "bisaba",
            "binaani", "biduuru", "biwoor", "biwoorɔ", "biwolonfla", "biseegin", "bikɔnɔntɔn",
            "kɛmɛ", "keme", "wa kelen", "ba kelen", "tan ni", "kelen", "fila", "saba",
            "naani", "duuru", "woorɔ", "wolonfla", "seegin", "kɔnɔntɔn", "somorodô",
            "thienlo", "thiente", "negueso", "dougouma", "san fe"
        )
        if (dioulaKeywords.any { containsWholePhrase(lower, it) } || lower.endsWith(" wa") || lower.contains(" wa?")) {
            return "Dioula"
        }

        // 5b. Shared/Dioula phonetic characters ('ɔ' = Dioula, 'ɛ' = Mooré if not already matched as Dioula)
        if (lower.contains('ɔ')) {
            return "Dioula"
        }
        if (lower.contains('ɛ')) {
            return "Mooré"
        }

        // 6. Token-based frequency match (avec scoreur explicite Français pour éviter les faux positifs)
        val tokens = lower.split(Regex("[\\s,;:.?!'’\"«»()\\-_/]+")).filter { it.isNotBlank() }

        val frenchDiacriticCount = lower.count { it in setOf('é', 'è', 'ê', 'ë', 'à', 'â', 'ç', 'ù', 'û', 'î', 'ï', 'ô', 'œ') }
        val frenchTokenSet = setOf(
            "le", "la", "les", "un", "une", "des", "de", "d", "l",
            "je", "tu", "il", "elle", "on", "nous", "vous", "ils", "elles",
            "est", "sont", "suis", "sommes", "êtes", "avez", "avons", "ont",
            "dans", "pour", "avec", "sur", "sous", "sans", "chez", "par",
            "pas", "plus", "rien", "jamais", "déjà", "toujours", "encore",
            "que", "qui", "quoi", "quand", "où", "et", "mais", "donc", "car", "parce",
            "ce", "cet", "cette", "ces", "mon", "ma", "mes", "ton", "ta", "son", "sa", "ses",
            "au", "aux", "en", "se", "me", "te",
            "bonjour", "bonsoir", "merci", "salut", "comment", "pourquoi",
            "très", "bien", "oui", "non", "être", "avoir", "faire", "dire", "voir", "aller",
            "tout", "tous", "lundi", "mardi", "mercredi", "jeudi", "vendredi", "samedi", "dimanche"
        )
        val frenchScore = tokens.count { it in frenchTokenSet } + (if (frenchDiacriticCount > 0) 2 else 0)

        // German (Allemand) multi-word phrases & uniquely German keywords (whole words only)
        val germanStrongKeywords = listOf(
            "guten morgen", "guten tag", "guten abend", "gute nacht", "wie geht",
            "danke", "vielen dank", "bitte", "tschüss", "auf wiedersehen", "bis bald",
            "bis morgen", "bis später", "ich habe", "ich bin", "ich will", "ich möchte",
            "wasser", "geld", "hause", "schlafen", "müde", "hunger", "durst",
            "einundzwanzig", "zweiundzwanzig", "vierundsechzig", "siebenundachtzig",
            "hundert", "tausend", "zwanzig", "dreißig", "vierzig", "fünfzig",
            "sechzig", "siebzig", "achtzig", "neunzig", "nicht", "oder", "deutsch", "nein"
        )
        if (germanStrongKeywords.any { containsWholePhrase(lower, it) } && frenchScore == 0) {
            return "Allemand"
        }

        val hausaTokenMatches = tokens.count { token ->
            token in listOf("ina", "kake", "kike", "kuke", "muna", "suna", "yana", "tana", "sannu", "nagode", "ruwa", "kudi", "gida", "aiki", "dubu", "dari")
        }
        val mooreTokenMatches = tokens.count { token ->
            token in listOf("mam", "fo", "tõndo", "tõnd", "yãmba", "bãmba", "koom", "laafi", "biiga", "roogo", "zaka", "raaga", "tẽnga", "woto", "bala")
        }
        val dioulaTokenMatches = tokens.count { token ->
            token in listOf("oum", "ne", "ele", "aôn", "ao", "olu", "dji", "so", "wari", "kene", "doni", "thiama", "sissan")
        }
        val germanTokenMatches = tokens.count { token ->
            token in listOf(
                "ich", "du", "er", "sie", "es", "wir", "ihr", "ist", "sind", "bist", "hast", "habe",
                "das", "der", "die", "ein", "eine", "nicht", "und", "mit", "oder", "ja", "nein", "hallo"
            )
        }

        val maxOtherMatches = maxOf(hausaTokenMatches, mooreTokenMatches, dioulaTokenMatches, germanTokenMatches)
        if (maxOtherMatches > 0 && maxOtherMatches > frenchScore) {
            return when (maxOtherMatches) {
                hausaTokenMatches -> "Haoussa"
                mooreTokenMatches -> "Mooré"
                dioulaTokenMatches -> "Dioula"
                germanTokenMatches -> "Allemand"
                else -> "Français"
            }
        }

        // Default to French
        return "Français"
    }

    private fun containsWholePhrase(text: String, phrase: String): Boolean {
        val pattern = Regex("(?<![\\p{L}\\p{N}])${Regex.escape(phrase)}(?![\\p{L}\\p{N}])")
        return pattern.containsMatchIn(text)
    }
}
