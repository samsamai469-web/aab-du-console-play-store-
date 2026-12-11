package com.example

import com.example.ui.navigation.Screen
import com.example.util.CallEndReason
import com.example.util.CallModerationDecision
import com.example.util.VoiceCallControlAndModeration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VoiceCallControlAndModerationTest {

    @Test
    fun voiceCommands_openScreensAndSupportBothKeepAndCloseModes() {
        val openTranslation = VoiceCallControlAndModeration.detectDirectVoiceAppCommand(
            "Rentre sur la traduction s'il te plaît"
        )
        assertNotNull(openTranslation)
        assertEquals(Screen.Translation(), openTranslation?.screen)
        assertFalse(openTranslation!!.closeCallAfter)

        val translateWithClose = VoiceCallControlAndModeration.detectDirectVoiceAppCommand(
            "Traduis bonjour mon ami en mooré et coupe l'appel"
        )
        assertNotNull(translateWithClose)
        assertEquals("bonjour mon ami", translateWithClose?.autoTranslateText)
        assertEquals("Mooré", translateWithClose?.autoTranslateTargetLang)
        assertTrue(translateWithClose!!.closeCallAfter)

        val openNews = VoiceCallControlAndModeration.detectDirectVoiceAppCommand("Ouvre les actualités")
        assertNotNull(openNews)
        assertEquals(Screen.News, openNews?.screen)

        val naturalPhrasing = VoiceCallControlAndModeration.detectDirectVoiceAppCommand(
            "Faut rentrer sur la traduction"
        )
        assertNotNull(naturalPhrasing)
        assertEquals(Screen.Translation(), naturalPhrasing?.screen)

        val shortScreen = VoiceCallControlAndModeration.detectDirectVoiceAppCommand("La traduction")
        assertNotNull(shortScreen)
        assertEquals(Screen.Translation(), shortScreen?.screen)

        val questionNotNav = VoiceCallControlAndModeration.detectDirectVoiceAppCommand(
            "Qu'est-ce que la traduction ?"
        )
        assertNull(questionNotNav)

        val aiFallback = VoiceCallControlAndModeration.parseAiControlTags(
            "D'accord, j'ouvre la page Traduction maintenant."
        )
        assertNotNull(aiFallback.navigationCommand)
        assertEquals(Screen.Translation(), aiFallback.navigationCommand?.screen)
    }

    @Test
    fun sexualModeration_cutsCallAndAvoidsFalsePositivesOnNormalFrenchWords() {
        val safeTurn = VoiceCallControlAndModeration.evaluateUserTurnModeration(
            userText = "J'habite à Ouagadougou, aide-moi pour un calcul en deux minutes et parle-moi de culture.",
            marriageProposalCount = 0,
            completedTurnCount = 1
        )
        assertTrue(safeTurn is CallModerationDecision.Allow)

        val sexualTurn = VoiceCallControlAndModeration.evaluateUserTurnModeration(
            userText = "Montre ton cul et parle moi de sexe",
            marriageProposalCount = 0,
            completedTurnCount = 1
        )
        assertTrue(sexualTurn is CallModerationDecision.HangUpNow)
        assertEquals(CallEndReason.SEXUAL_CONTENT, (sexualTurn as CallModerationDecision.HangUpNow).reason)
    }

    @Test
    fun marriageModeration_explainsFirstTimeAndHangsUpWhenPersisting() {
        val firstAsk = VoiceCallControlAndModeration.evaluateUserTurnModeration(
            userText = "Veux-tu m'épouser ?",
            marriageProposalCount = 0,
            completedTurnCount = 1
        )
        assertTrue(firstAsk is CallModerationDecision.WarnMarriageFirstTime)

        val secondAsk = VoiceCallControlAndModeration.evaluateUserTurnModeration(
            userText = "Je veux me marier avec toi quand même",
            marriageProposalCount = 1,
            completedTurnCount = 2
        )
        assertTrue(secondAsk is CallModerationDecision.HangUpNow)
        assertEquals(CallEndReason.MARRIAGE_PERSISTENCE, (secondAsk as CallModerationDecision.HangUpNow).reason)
    }

    @Test
    fun goodbyeModeration_handlesExplicitGoodbyesAndSalutContextProperly() {
        // "Salut" en tout début d'appel reste une salutation
        val salutGreeting = VoiceCallControlAndModeration.evaluateUserTurnModeration(
            userText = "Salut Sara",
            marriageProposalCount = 0,
            completedTurnCount = 0
        )
        assertTrue(salutGreeting is CallModerationDecision.Allow)

        // "Salut" après des échanges ou expressions de fin explicites coupent l'appel
        val salutGoodbye = VoiceCallControlAndModeration.evaluateUserTurnModeration(
            userText = "Salut",
            marriageProposalCount = 0,
            completedTurnCount = 2
        )
        assertTrue(salutGoodbye is CallModerationDecision.HangUpNow)
        assertEquals(CallEndReason.USER_GOODBYE, (salutGoodbye as CallModerationDecision.HangUpNow).reason)

        for (phrase in listOf("À demain", "Bye-bye", "Au revoir", "Bonne nuit")) {
            val res = VoiceCallControlAndModeration.evaluateUserTurnModeration(
                userText = phrase,
                marriageProposalCount = 0,
                completedTurnCount = 0
            )
            assertTrue("Expected hangup for '$phrase'", res is CallModerationDecision.HangUpNow)
            assertEquals(CallEndReason.USER_GOODBYE, (res as CallModerationDecision.HangUpNow).reason)
        }
    }

    @Test
    fun aiControlTags_parseCleanlyAndStripRawMarkers() {
        val parsedNav = VoiceCallControlAndModeration.parseAiControlTags(
            "D'accord, je traduis cela maintenant. [TRADUIRE:Mooré|Bonjour] [FERMER_APPEL]"
        )
        assertEquals("D'accord, je traduis cela maintenant.", parsedNav.cleanSpokenText)
        assertNotNull(parsedNav.navigationCommand)
        assertEquals("Mooré", parsedNav.navigationCommand?.autoTranslateTargetLang)
        assertEquals("Bonjour", parsedNav.navigationCommand?.autoTranslateText)
        assertTrue(parsedNav.navigationCommand!!.closeCallAfter)

        val parsedCam = VoiceCallControlAndModeration.parseAiControlTags(
            "Je coupe cet appel immédiatement. [COUPER_APPEL:CAMERA]"
        )
        assertEquals("Je coupe cet appel immédiatement.", parsedCam.cleanSpokenText)
        assertEquals(CallEndReason.INDECENT_CAMERA, parsedCam.endCallReason)
        assertNull(parsedCam.navigationCommand)
    }

    @Test
    fun cameraClassifier_detectsExplicitNudityOrSafetyBlocks() {
        assertTrue(VoiceCallControlAndModeration.isCameraClassifierUnsafe("UNSAFE_NUDITY", safetyBlocked = false))
        assertTrue(VoiceCallControlAndModeration.isCameraClassifierUnsafe("", safetyBlocked = true))
        assertFalse(VoiceCallControlAndModeration.isCameraClassifierUnsafe("SAFE", safetyBlocked = false))
    }
}
