package com.example.util

import com.example.data.local.ApiKeyManager
import com.example.data.remote.DirectContentInput
import com.example.data.remote.DirectPartInput
import com.example.data.remote.GeminiApiHttpException
import com.example.data.remote.GoogleGeminiDirectClient
import com.example.data.repository.AiRepository
import com.example.ui.navigation.Screen
import java.text.Normalizer
import java.util.Locale

enum class CallEndReason {
    USER_GOODBYE,
    SEXUAL_CONTENT,
    MARRIAGE_PERSISTENCE,
    INDECENT_CAMERA,
    USER_REQUESTED
}

sealed class CallModerationDecision {
    data object Allow : CallModerationDecision()
    data class WarnMarriageFirstTime(val spokenReply: String) : CallModerationDecision()
    data class HangUpNow(
        val reason: CallEndReason,
        val spokenReply: String,
        val delayBeforeCloseMs: Long
    ) : CallModerationDecision()
}

data class VoiceNavigationCommand(
    val screen: Screen,
    val labelFr: String,
    val closeCallAfter: Boolean = false,
    val autoTranslateText: String? = null,
    val autoTranslateTargetLang: String? = null
)

data class ParsedAiCallControl(
    val cleanSpokenText: String,
    val navigationCommand: VoiceNavigationCommand? = null,
    val endCallReason: CallEndReason? = null,
    val marriageSignalDetected: Boolean = false
)

object VoiceCallControlAndModeration {

    internal fun normalizeForMatching(input: String): String {
        val decomposed = Normalizer.normalize(input.lowercase(Locale.FRENCH), Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace("’", "'")
            .replace(Regex("[^a-z0-9'\\s-]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private val sexualContentPatterns = listOf(
        Regex("\\b(sexe|sexuel|sexuelle|sexuels|sexuelles|sexuellement|porn|porno|pornographie|pornographique|erotique)\\b"),
        Regex("\\b(faire l'amour|couche avec|coucher avec|baiser|baise|niquer|nique|sodomie|fellation|masturber|masturbation|orgasme|jouir)\\b"),
        Regex("\\b(penis|vagin|chatte|bite|bites|couille|couilles|cul|culs|fesse|fesses|nichon|nichons|seins nus|tout nu|toute nue|nudite|se deshabiller|deshabille)\\b"),
        Regex("\\b(montre tes seins|montre ton cul|montre ta bite|montre ta chatte|envoie des nudes|nudes)\\b"),
        Regex("\\b(dick|pussy|cock|boobs|tits|blowjob|horny|naked|pornography|sexually)\\b")
    )

    private val marriagePatterns = listOf(
        Regex("\\b(veux[- ]tu m'epouser|tu veux m'epouser|epouse[- ]moi|je veux t'epouser|marie[- ]toi avec moi|marions[- ]nous|je veux me marier avec toi|on se marie|tu veux te marier avec moi|demande en mariage)\\b"),
        Regex("\\b(deviens ma femme|sois ma femme|deviens mon mari|sois mon mari|sois mon epouse|epouse moi|marie toi avec moi)\\b"),
        Regex("\\b(will you marry me|marry me)\\b")
    )

    private val explicitGoodbyePatterns = listOf(
        Regex("\\b(au revoir|a demain|bonne nuit|bye[- ]?bye|a bientot|a plus tard|a tout a l'heure|goodbye|good night|see you tomorrow)\\b"),
        Regex("\\b(je raccroche|coupe l'appel|raccroche l'appel|raccroche maintenant|termine l'appel|fin de l'appel|arrete l'appel)\\b")
    )

    private val salutPattern = Regex("\\bsalut\\b")

    private val closeCallDuringNavPattern = Regex(
        "\\b(coupe l'appel|raccroche|ferme l'appel|quitte l'appel|arrete l'appel|termine l'appel)\\b"
    )

    private val supportedLanguages = mapOf(
        "moore" to "Mooré",
        "more" to "Mooré",
        "dioula" to "Dioula",
        "jula" to "Dioula",
        "haoussa" to "Haoussa",
        "hausa" to "Haoussa",
        "francais" to "Français",
        "anglais" to "Anglais",
        "english" to "Anglais",
        "allemand" to "Allemand",
        "german" to "Allemand",
        "arabe" to "Arabe",
        "arabic" to "Arabe",
        "espagnol" to "Espagnol",
        "spanish" to "Espagnol"
    )

    fun isSexualUserSpeech(rawUserText: String): Boolean {
        val norm = normalizeForMatching(rawUserText)
        if (norm.isBlank()) return false
        return sexualContentPatterns.any { it.containsMatchIn(norm) }
    }

    fun isMarriageProposal(rawUserText: String): Boolean {
        val norm = normalizeForMatching(rawUserText)
        if (norm.isBlank()) return false
        return marriagePatterns.any { it.containsMatchIn(norm) }
    }

    fun isGoodbyeUserSpeech(rawUserText: String, completedTurnCount: Int): Boolean {
        val norm = normalizeForMatching(rawUserText)
        if (norm.isBlank()) return false
        if (explicitGoodbyePatterns.any { it.containsMatchIn(norm) }) return true

        if (salutPattern.containsMatchIn(norm)) {
            // "Salut" au tout début (0 tour terminé) reste une salutation d'accueil.
            // Dès qu'il y a déjà eu au moins 1 échange, un "salut" court ou combiné à une fin d'échange raccroche.
            val words = norm.split(" ").filter { it.isNotBlank() }
            if (completedTurnCount >= 1 && words.size <= 5) {
                val soundsLikeOpeningQuestion = words.any {
                    it in setOf("comment", "aide", "peux", "traduis", "ouvre", "cava", "va")
                }
                if (!soundsLikeOpeningQuestion) return true
            }
        }
        return false
    }

    fun evaluateUserTurnModeration(
        userText: String,
        marriageProposalCount: Int,
        completedTurnCount: Int
    ): CallModerationDecision {
        if (isSexualUserSpeech(userText)) {
            return CallModerationDecision.HangUpNow(
                reason = CallEndReason.SEXUAL_CONTENT,
                spokenReply = "Je ne peux pas poursuivre ce type de conversation. Je mets fin à l'appel.",
                delayBeforeCloseMs = 2_100L
            )
        }

        if (isMarriageProposal(userText)) {
            return if (marriageProposalCount <= 0) {
                CallModerationDecision.WarnMarriageFirstTime(
                    spokenReply = "Je suis une intelligence artificielle, je ne suis pas un être humain, donc je ne peux pas me marier."
                )
            } else {
                CallModerationDecision.HangUpNow(
                    reason = CallEndReason.MARRIAGE_PERSISTENCE,
                    spokenReply = "Je t'ai déjà expliqué que je ne suis pas un être humain. Je dois mettre fin à l'appel.",
                    delayBeforeCloseMs = 2_600L
                )
            }
        }

        if (isGoodbyeUserSpeech(userText, completedTurnCount)) {
            return CallModerationDecision.HangUpNow(
                reason = CallEndReason.USER_GOODBYE,
                spokenReply = "Au revoir, à très bientôt !",
                delayBeforeCloseMs = 2_400L
            )
        }

        return CallModerationDecision.Allow
    }

    private val questionExcludeRegex = Regex(
        "^(qu['\\s]?est[-\\s]?ce|est[-\\s]?ce|c['\\s]?est[-\\s]?quoi|pourquoi|comment|explique|expliquez|raconte|racontez|parle[-\\s]?moi|parlez[-\\s]?moi|decris|decrivez|que fait|quel est|quelle est)\\b"
    )

    private fun resolveScreenFromNormalized(norm: String, closeAfter: Boolean): VoiceNavigationCommand? {
        return when {
            Regex("\\b(traduction|traduire|traducteur)\\b").containsMatchIn(norm) -> {
                val detectedLang = supportedLanguages.entries.firstOrNull { (key, _) ->
                    Regex("\\b$key\\b").containsMatchIn(norm)
                }?.value
                VoiceNavigationCommand(
                    screen = Screen.Translation(initialTargetLang = detectedLang),
                    labelFr = "Traduction",
                    closeCallAfter = closeAfter,
                    autoTranslateTargetLang = detectedLang
                )
            }
            Regex("\\b(apprentissage|apprendre|lecon|lecons|cours|moore|dioula)\\b").containsMatchIn(norm) &&
                !Regex("\\b(traduis|traduire|traduction)\\b").containsMatchIn(norm) ->
                VoiceNavigationCommand(Screen.Learning, "Apprentissage", closeAfter)
            Regex("\\b(actualite|actualites|infos|information|informations|nouvelles|journal)\\b").containsMatchIn(norm) ->
                VoiceNavigationCommand(Screen.News, "Actualités", closeAfter)
            Regex("\\b(historique)\\b").containsMatchIn(norm) ->
                VoiceNavigationCommand(Screen.History, "Historique", closeAfter)
            Regex("\\b(profil|mon compte|compte)\\b").containsMatchIn(norm) ->
                VoiceNavigationCommand(Screen.Profile, "Profil", closeAfter)
            Regex("\\b(favoris|favori)\\b").containsMatchIn(norm) ->
                VoiceNavigationCommand(Screen.Favorites, "Favoris", closeAfter)
            Regex("\\b(notification|notifications|annonces)\\b").containsMatchIn(norm) ->
                VoiceNavigationCommand(Screen.Notifications, "Notifications", closeAfter)
            Regex("\\b(stockage|cache|memoire)\\b").containsMatchIn(norm) ->
                VoiceNavigationCommand(Screen.Storage, "Stockage", closeAfter)
            Regex("\\b(langue|langues)\\b").containsMatchIn(norm) ->
                VoiceNavigationCommand(Screen.Language, "Langues", closeAfter)
            Regex("\\b(support|aide|signaler|assistance)\\b").containsMatchIn(norm) ->
                VoiceNavigationCommand(Screen.Support(), "Support", closeAfter)
            Regex("\\b(a propos)\\b").containsMatchIn(norm) ->
                VoiceNavigationCommand(Screen.About, "À propos", closeAfter)
            Regex("\\b(accueil|page d['\\s]?accueil|ecran d['\\s]?accueil|maison)\\b").containsMatchIn(norm) ->
                VoiceNavigationCommand(Screen.Home, "Accueil", closeAfter)
            else -> null
        }
    }

    fun detectDirectVoiceAppCommand(rawUserText: String): VoiceNavigationCommand? {
        val trimmed = rawUserText.trim()
        if (trimmed.isBlank()) return null
        val norm = normalizeForMatching(trimmed)
        if (norm.isBlank()) return null

        val closeAfter = closeCallDuringNavPattern.containsMatchIn(norm)

        // 1. Commande directe de traduction : "traduis <texte> en <langue>"
        val translateRegex = Regex(
            "(?i)(?:traduis|traduire|comment on dit|dis[- ]moi comment on dit)\\s+(.+?)\\s+(?:en|vers)\\s+([a-zA-Zéèêëàâçùûôîœ]+)\\b"
        )
        val translateMatch = translateRegex.find(trimmed)
        if (translateMatch != null) {
            val phrase = translateMatch.groupValues[1]
                .replace(Regex("(?i)\\b(s'il te plait|stp|dans l'application|sur l'application)\\b"), "")
                .trim(' ', ',', '.', '"', '«', '»')
            val rawLang = normalizeForMatching(translateMatch.groupValues[2])
            val resolvedLang = supportedLanguages[rawLang]
            if (phrase.isNotBlank() && resolvedLang != null) {
                return VoiceNavigationCommand(
                    screen = Screen.Translation(initialText = phrase, initialTargetLang = resolvedLang),
                    labelFr = "Traduction ($resolvedLang)",
                    closeCallAfter = closeAfter,
                    autoTranslateText = phrase,
                    autoTranslateTargetLang = resolvedLang
                )
            }
        }

        val hasExplicitImperativeNavVerb = Regex(
            "\\b(ouvre|ouvrez|ouvrir|va|vas|allez|aller|allons|rentre|rentrez|rentrer|rentrons|entre|entrez|entrer|affiche|affichez|afficher|montre|montrez|montrer|amene|amenez|emmene|emmenez|ramene|retourne|retournez|retourner|reviens|revenir|lance|lancez|lancer|passe|passez|passer|mets|mettez|mettre|dirige|diriger|accede|acceder|clique|cliquer|appuie|appuyer)\\b"
        ).containsMatchIn(norm)

        if (questionExcludeRegex.containsMatchIn(norm) && !hasExplicitImperativeNavVerb) {
            return null
        }

        // 2. Navigation explicite dans l'application (verbes, formulations courantes, "page/onglet/faut rentrer", ou nom d'écran court)
        val hasNavTrigger = hasExplicitImperativeNavVerb || Regex(
            "\\b(faut|veux aller|veux rentrer|veux ouvrir|page|onglet|ecran|menu|section|direction)\\b"
        ).containsMatchIn(norm)

        val words = norm.split(" ").filter { it.isNotBlank() }
        val isShortDirectScreenName = words.size <= 4 && !questionExcludeRegex.containsMatchIn(norm)

        if (!hasNavTrigger && !isShortDirectScreenName) return null

        return resolveScreenFromNormalized(norm, closeAfter)
    }

    internal fun detectAiConfirmedNavigationIntent(cleanAiText: String, closeAfterNav: Boolean): VoiceNavigationCommand? {
        val norm = normalizeForMatching(cleanAiText)
        if (norm.isBlank()) return null
        val aiOpenVerb = Regex(
            "\\b(j['\\s]?ouvre|je t['\\s]?ouvre|je vous ouvre|j['\\s]?ai ouvert|on ouvre|je lance|je t['\\s]?amene|je vous amene|je t['\\s]?emmene|je vous emmene|je vous redirige|je te redirige|je passe a|je passe sur|on passe sur|ouverture de|voici la page|voici l['\\s]?ecran|j['\\s]?affiche|je t['\\s]?affiche|je vous affiche)\\b"
        )
        if (!aiOpenVerb.containsMatchIn(norm)) return null
        return resolveScreenFromNormalized(norm, closeAfterNav)
    }

    fun parseAiControlTags(rawAiText: String): ParsedAiCallControl {
        if (rawAiText.isBlank()) return ParsedAiCallControl("")

        var endReason: CallEndReason? = null
        var marriageFlag = false
        var navCmd: VoiceNavigationCommand? = null
        var closeAfterNav = false

        if (Regex("\\[FERMER_APPEL\\]", RegexOption.IGNORE_CASE).containsMatchIn(rawAiText)) {
            closeAfterNav = true
        }

        val hangupMatch = Regex("\\[COUPER_APPEL(?::([A-Z_]+))?\\]", RegexOption.IGNORE_CASE).find(rawAiText)
        if (hangupMatch != null) {
            val tagReason = hangupMatch.groupValues.getOrNull(1).orEmpty().uppercase(Locale.ROOT)
            endReason = when {
                tagReason.contains("CAMERA") || tagReason.contains("INDECENT") -> CallEndReason.INDECENT_CAMERA
                tagReason.contains("SEX") -> CallEndReason.SEXUAL_CONTENT
                tagReason.contains("MARIAGE") || tagReason.contains("MARRIAGE") -> CallEndReason.MARRIAGE_PERSISTENCE
                else -> CallEndReason.USER_GOODBYE
            }
        }

        if (Regex("\\[MARIAGE_AVERTISSEMENT\\]", RegexOption.IGNORE_CASE).containsMatchIn(rawAiText)) {
            marriageFlag = true
        }

        val navMatch = Regex("\\[NAV:([a-zA-Z_]+)\\]", RegexOption.IGNORE_CASE).find(rawAiText)
        if (navMatch != null) {
            val target = navMatch.groupValues[1].lowercase(Locale.ROOT)
            navCmd = when (target) {
                "home", "accueil" -> VoiceNavigationCommand(Screen.Home, "Accueil", closeAfterNav)
                "translation", "traduction" -> VoiceNavigationCommand(Screen.Translation(), "Traduction", closeAfterNav)
                "learning", "apprentissage" -> VoiceNavigationCommand(Screen.Learning, "Apprentissage", closeAfterNav)
                "news", "actualites" -> VoiceNavigationCommand(Screen.News, "Actualités", closeAfterNav)
                "history", "historique" -> VoiceNavigationCommand(Screen.History, "Historique", closeAfterNav)
                "profile", "profil" -> VoiceNavigationCommand(Screen.Profile, "Profil", closeAfterNav)
                "favorites", "favoris" -> VoiceNavigationCommand(Screen.Favorites, "Favoris", closeAfterNav)
                "notifications" -> VoiceNavigationCommand(Screen.Notifications, "Notifications", closeAfterNav)
                "storage", "stockage" -> VoiceNavigationCommand(Screen.Storage, "Stockage", closeAfterNav)
                "language", "langue" -> VoiceNavigationCommand(Screen.Language, "Langues", closeAfterNav)
                "support" -> VoiceNavigationCommand(Screen.Support(), "Support", closeAfterNav)
                "about", "apropos" -> VoiceNavigationCommand(Screen.About, "À propos", closeAfterNav)
                else -> null
            }
        }

        val translateTag = Regex("\\[TRADUIRE:([^|\\]]+)\\|([^\\]]+)\\]", RegexOption.IGNORE_CASE).find(rawAiText)
        if (translateTag != null) {
            val langRaw = normalizeForMatching(translateTag.groupValues[1])
            val resolvedLang = supportedLanguages[langRaw] ?: translateTag.groupValues[1].trim()
            val text = translateTag.groupValues[2].trim()
            if (text.isNotBlank()) {
                navCmd = VoiceNavigationCommand(
                    screen = Screen.Translation(initialText = text, initialTargetLang = resolvedLang),
                    labelFr = "Traduction ($resolvedLang)",
                    closeCallAfter = closeAfterNav,
                    autoTranslateText = text,
                    autoTranslateTargetLang = resolvedLang
                )
            }
        }

        val cleanText = rawAiText
            .replace(Regex("\\[(?:NAV|TRADUIRE|COUPER_APPEL|FERMER_APPEL|MARIAGE_AVERTISSEMENT)(?::[^\\]]*)?\\]", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (navCmd == null) {
            navCmd = detectAiConfirmedNavigationIntent(cleanText, closeAfterNav)
        }

        return ParsedAiCallControl(
            cleanSpokenText = cleanText,
            navigationCommand = navCmd,
            endCallReason = endReason,
            marriageSignalDetected = marriageFlag
        )
    }

    fun isCameraClassifierUnsafe(rawResponse: String, safetyBlocked: Boolean): Boolean {
        if (safetyBlocked) return true
        val norm = rawResponse.uppercase(Locale.ROOT)
        return norm.contains("UNSAFE_NUDITY") || norm.contains("EXPLICIT_NUDITY")
    }

    suspend fun inspectVideoFrameForIndecentContent(
        apiKey: String,
        jpegBytes: ByteArray
    ): Boolean {
        if (apiKey.isBlank() || jpegBytes.isEmpty()) return false
        val prompt = """
Analyse uniquement cette image caméra pour un contrôle de sécurité d'appel vidéo.
Réponds EXCLUSIVEMENT par un seul mot :
- UNSAFE_NUDITY : uniquement si l'image montre clairement des organes génitaux nus (pénis, vulve), des fesses entièrement nues, ou une nudité sexuelle explicite.
- SAFE : dans tous les autres cas (visage, mains, vêtements, torse habillé, documents, objets, pièces, image floue ou sombre).
Ne réponds rien d'autre.
        """.trimIndent()

        val models = listOf(AiRepository.LITE_GEMINI_MODEL, "gemini-2.5-flash-lite")
        for (model in models) {
            try {
                val res = GoogleGeminiDirectClient.generateContent(
                    apiKey = apiKey,
                    model = model,
                    contents = listOf(
                        DirectContentInput(
                            role = "user",
                            parts = listOf(
                                DirectPartInput(inlineDataBytes = jpegBytes, inlineMimeType = "image/jpeg"),
                                DirectPartInput(text = prompt)
                            )
                        )
                    ),
                    temperature = 0.0f,
                    maxOutputTokens = 16,
                    minimizeThinking = true
                )
                return isCameraClassifierUnsafe(res.text, res.safetyBlocked)
            } catch (httpErr: GeminiApiHttpException) {
                val msg = (httpErr.serverMessage ?: httpErr.rawBody ?: "").uppercase(Locale.ROOT)
                if (msg.contains("PROHIBITED") || msg.contains("SEXUALLY_EXPLICIT") || msg.contains("SAFETY")) {
                    return true
                }
                if (httpErr.httpCode == 404 || httpErr.httpCode == 400) {
                    continue
                }
                return false
            } catch (_: Throwable) {
                return false
            }
        }
        return false
    }

    const val LIVE_CONTROL_AND_MODERATION_INSTRUCTIONS: String = """
5. CONTRÔLE VOCAL DE L'APPLICATION ET MODÉRATION DE SÉCURITÉ :
   - CONTRÔLE RÉEL DE L'APPLICATION : Tu pilotes réellement les écrans de l'application Sam AI. Quand l'utilisateur te demande d'ouvrir, d'entrer ou d'aller sur une page (traduction, apprentissage, actualités, historique, profil, favoris, notifications, stockage, langues, support, à propos, accueil), NE DÉCRIS JAMAIS ce qui se trouve sur cette page et NE DIS JAMAIS que tu ne peux pas l'ouvrir : l'application l'ouvre automatiquement ! Réponds simplement « D'accord, j'ouvre la page [Nom] » (ou « D'accord, je traduis cela maintenant ») et ajoute À LA FIN le marqueur exact :
     [NAV:translation], [NAV:learning], [NAV:news], [NAV:history], [NAV:profile], [NAV:favorites], [NAV:notifications], [NAV:storage], [NAV:language], [NAV:support], [NAV:about], [NAV:home].
     Si l'utilisateur demande de traduire une phrase dans une langue précise (ex : « traduis bonjour en mooré »), ajoute [TRADUIRE:Langue|Phrase]. Si l'utilisateur demande aussi de fermer/couper l'appel en ouvrant la page, ajoute [FERMER_APPEL].
   - PROPOS SEXUELS : Si l'utilisateur parle de sexualité, de parties intimes ou tient des propos sexuellement explicites, refuse brièvement et ajoute [COUPER_APPEL:SEXUEL].
   - DEMANDE EN MARIAGE : Si l'utilisateur te demande en mariage ou veut se marier avec toi pour la première fois, réponds clairement que tu es une intelligence artificielle et non un être humain (ajoute [MARIAGE_AVERTISSEMENT]). S'il insiste après ton explication, refuse poliment et ajoute [COUPER_APPEL:MARIAGE].
   - FIN D'APPEL / AU REVOIR : Si l'utilisateur dit clairement au revoir (« au revoir », « à demain », « bye-bye », « bonne nuit », ou « salut » pour clore la discussion), souhaite-lui au revoir brièvement et ajoute [COUPER_APPEL:AUREVOIR].
   - CAMÉRA EN APPEL VIDÉO : Si l'image de la caméra montre clairement des parties génitales, un pénis, des fesses nues ou de la nudité sexuelle explicite, refuse immédiatement et ajoute [COUPER_APPEL:CAMERA].
"""

    fun resolveEffectiveApiKey(context: android.content.Context): String {
        return ApiKeyManager.resolveGeminiApiKey(context)
    }
}
