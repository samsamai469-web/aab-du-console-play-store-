package com.example

import com.example.util.ConversationCleaner
import com.example.util.TtsManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class TtsAndErrorSanitizationTest {

    @Test
    fun ttsManager_stripsVoiceAndPhoneticsMetaDirections() {
        val cases = listOf(
            "Voix masculine claire et phonétiques : Bonjour, comment vas-tu ?" to "Bonjour, comment vas-tu ?",
            "[voix masculine claire] Nii yi beogo" to "Nii yi beogo",
            "(voix masculine, naturelle) Merci beaucoup." to "Merci beaucoup.",
            "Phonétiques : barka wousgô" to "barka wousgô",
            "Lis cette phonétique en mooré : lafi bala" to "lafi bala",
            "Voix d'homme claire, phonétiques : Je m'appelle Sam AI." to "Je m'appelle Sam AI."
        )

        for ((input, expected) in cases) {
            val cleaned = TtsManager.cleanSpeechText(input)
            assertFalse("Meta-text leaked for input '$input': '$cleaned'", cleaned.lowercase().contains("voix masculine"))
            assertFalse("Phonetic label leaked for input '$input': '$cleaned'", cleaned.lowercase().contains("phonétique"))
            assertEquals(expected, cleaned)
        }
    }

    @Test
    fun conversationCleaner_cleansTranscriptsAndTranslationsWithoutLeakingMetaText() {
        val cleanedTranslation = ConversationCleaner.polishTranslatedText("« Nii yi beogo »")
        assertEquals("Nii yi beogo", cleanedTranslation)

        val cleanedTranscript = ConversationCleaner.cleanVoiceTranscript("  bonjour comment   ça va  ", "Français")
        assertEquals("Bonjour comment ça va", cleanedTranscript)
    }

    @Test
    fun ttsManager_formatsMoorePhoneticsDeterministicallyWithoutRawOrthography() {
        val rawCases = listOf(
            "Foūgou" to "fougou",
            "Kʋɩɩlgo" to "kouïlgô",
            "Rũmga" to "roumga",
            "Yĩngri" to "yingri",
            "Kãnde" to "kandé",
            "Wẽnnaam" to "ouèn-name",
            "Woto" to "ouotô",
            "Lay" to "laï",
            "Bõanga" to "bon-anga",
            "Kẽ" to "kin",
            "Kũum" to "koum",
            "Sũuri" to "sounri",
            "Sɛɛlgo / zʋg-pekre" to "sèlgô / zoug pèkré"
        )

        val specialMooreChars = Regex("[ʋɩɛãẽĩõũūñɲŋɔɓɗƙƴ]")
        for ((input, expected) in rawCases) {
            val formatted = TtsManager.formatPhoneticGuide(input, "Mooré")
            assertFalse("Raw Mooré character leaked for '$input': '$formatted'", specialMooreChars.containsMatchIn(formatted))
            assertEquals("Unexpected phonetic output for '$input'", expected, formatted.lowercase())
        }
    }
}
