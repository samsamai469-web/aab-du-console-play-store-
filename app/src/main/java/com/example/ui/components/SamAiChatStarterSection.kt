package com.example.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

data class DailyFeaturePrompt(
    val featureLabel: String,
    val promptText: String
)

object SamAiDailyStarterPrompts {
    const val DAY_MILLIS = 86_400_000L

    val prompts: List<DailyFeaturePrompt> = listOf(
        DailyFeaturePrompt(
            featureLabel = "Traduire une phrase en Mooré",
            promptText = "Traduis « Bonjour, comment vas-tu aujourd'hui ? » en Mooré, Dioula et Fulfuldé avec la prononciation."
        ),
        DailyFeaturePrompt(
            featureLabel = "Résumer l’actu du Burkina Faso",
            promptText = "Résume-moi les dernières actualités importantes du Burkina Faso."
        ),
        DailyFeaturePrompt(
            featureLabel = "Apprendre 5 mots en Mooré",
            promptText = "Apprends-moi 5 mots utiles du quotidien en Mooré avec leur traduction et prononciation."
        ),
        DailyFeaturePrompt(
            featureLabel = "Lancer un quiz de culture",
            promptText = "Pose-moi un quiz rapide de 3 questions sur la culture et les langues du Burkina Faso."
        ),
        DailyFeaturePrompt(
            featureLabel = "Rédiger un message WhatsApp",
            promptText = "Aide-moi à rédiger un message professionnel clair et poli pour envoyer sur WhatsApp."
        ),
        DailyFeaturePrompt(
            featureLabel = "Apprendre des phrases en Dioula",
            promptText = "Traduis « Je te remercie beaucoup pour ton aide » en Dioula et explique comment bien le prononcer."
        ),
        DailyFeaturePrompt(
            featureLabel = "Expliquer un sujet simplement",
            promptText = "Explique-moi simplement comment fonctionne l'intelligence artificielle dans la vie de tous les jours."
        ),
        DailyFeaturePrompt(
            featureLabel = "Découvrir un proverbe africain",
            promptText = "Raconte-moi un proverbe inspirant d'Afrique de l'Ouest et explique sa signification."
        ),
        DailyFeaturePrompt(
            featureLabel = "Apprendre à saluer en Fulfuldé",
            promptText = "Apprends-moi comment saluer et remercier quelqu'un en Fulfuldé avec la prononciation."
        ),
        DailyFeaturePrompt(
            featureLabel = "Corriger et traduire un texte",
            promptText = "Aide-moi à corriger mes fautes d'orthographe et à traduire un texte en français ou en anglais."
        ),
        DailyFeaturePrompt(
            featureLabel = "Découvrir toutes les fonctions Sam AI",
            promptText = "Présente-moi tout ce que je peux faire avec Sam AI : appel vidéo, appel vocal, traduction et actualités."
        ),
        DailyFeaturePrompt(
            featureLabel = "Pratiquer le Mooré en 5 minutes",
            promptText = "Prépare-moi un mini exercice de 5 minutes pour pratiquer le Mooré aujourd'hui."
        ),
        DailyFeaturePrompt(
            featureLabel = "Organiser ma journée efficacement",
            promptText = "Donne-moi 3 astuces simples pour mieux organiser ma journée et rester productif."
        ),
        DailyFeaturePrompt(
            featureLabel = "Préparer une présentation multilingue",
            promptText = "Aide-moi à préparer une courte présentation personnelle en français, anglais et Mooré."
        )
    )

    fun getPromptForTimestamp(timestampMillis: Long = System.currentTimeMillis()): DailyFeaturePrompt {
        val dayIndex = ((timestampMillis / DAY_MILLIS) % prompts.size).toInt().let {
            if (it < 0) it + prompts.size else it
        }
        return prompts[dayIndex]
    }

    fun getTimeBasedGreeting(
        hourOfDay: Int = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
    ): String {
        return when (hourOfDay) {
            in 5..11 -> "Bonjour !"
            in 12..17 -> "Bon après-midi !"
            else -> "Bonsoir !"
        }
    }
}

@Composable
fun SamAiChatStarterSection(
    onStartVideoCall: () -> Unit,
    onStartVoiceCall: () -> Unit,
    onPromptClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val dailyPrompt = remember {
        SamAiDailyStarterPrompts.getPromptForTimestamp(System.currentTimeMillis())
    }
    val greeting = remember {
        SamAiDailyStarterPrompts.getTimeBasedGreeting()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState(), reverseScrolling = true)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        contentAlignment = Alignment.BottomStart
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalAlignment = Alignment.Start
        ) {
            Text(
                text = greeting,
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(start = 4.dp)
                    .testTag("chat_starter_greeting")
            )

            Text(
                text = "Comment puis-je vous aider ?",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(start = 4.dp, bottom = 18.dp)
            )

            ChatStarterMinimalRow(
                icon = Icons.Default.Videocam,
                iconTint = Color(0xFF2196F3),
                label = "Démarrer un appel vidéo",
                testTag = "chat_starter_video_call",
                onClick = onStartVideoCall
            )

            ChatStarterMinimalRow(
                icon = Icons.Default.Call,
                iconTint = Color(0xFF26A69A),
                label = "Démarrer un appel vocal",
                testTag = "chat_starter_voice_call",
                onClick = onStartVoiceCall
            )

            ChatStarterMinimalRow(
                icon = Icons.Default.AutoAwesome,
                iconTint = Color(0xFFFFB300),
                label = dailyPrompt.featureLabel,
                testTag = "chat_starter_daily_prompt",
                onClick = { onPromptClick(dailyPrompt.promptText) }
            )
        }
    }
}

@Composable
private fun ChatStarterMinimalRow(
    icon: ImageVector,
    iconTint: Color,
    label: String,
    testTag: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 10.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = iconTint,
            modifier = Modifier.size(21.dp)
        )
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Normal
            ),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
