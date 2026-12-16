package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.data.remote.RemoteAnnouncement
import com.example.data.remote.RemoteAnnouncementManager
import com.example.ui.SamAiViewModel
import kotlinx.coroutines.launch

@Suppress("UNUSED_PARAMETER")
@Composable
fun AdminBroadcastTab(
    viewModel: SamAiViewModel,
    onNavigateToProfile: () -> Unit = {}
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    val defaultServerUrl = remember {
        RemoteAnnouncementManager.getConfiguredBuildUrl()
            .ifBlank { RemoteAnnouncementManager.DEFAULT_FALLBACK_URL }
    }
    var savedServerUrl by remember {
        mutableStateOf(
            RemoteAnnouncementManager.getSavedServerUrl(context).ifBlank { defaultServerUrl }
        )
    }
    var savedServerSecret by remember {
        mutableStateOf(RemoteAnnouncementManager.getSavedServerSecret(context))
    }

    var serverUrlInput by remember { mutableStateOf(savedServerUrl) }
    var serverSecretInput by remember { mutableStateOf(savedServerSecret) }
    var showServerSetup by remember {
        mutableStateOf(savedServerUrl.isBlank() || savedServerSecret.isBlank())
    }
    var showSecretPlain by remember { mutableStateOf(false) }

    var liveAnnouncement by remember { mutableStateOf<RemoteAnnouncement?>(null) }
    var isFetchingLive by remember { mutableStateOf(false) }

    var actifInput by remember { mutableStateOf(true) }
    var idInput by remember { mutableStateOf("1") }
    var titreInput by remember { mutableStateOf("Information Sam AI") }
    var messageInput by remember { mutableStateOf("") }
    var boutonInput by remember { mutableStateOf("Compris") }
    var lienInput by remember { mutableStateOf("") }

    var isPublishing by remember { mutableStateOf(false) }
    var statusFeedback by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    fun activeReadUrl(): String {
        val candidate = serverUrlInput.trim().ifBlank { savedServerUrl }
        return if (candidate.startsWith("https://", ignoreCase = true)) {
            candidate
        } else {
            RemoteAnnouncementManager.getAnnouncementReadUrl(context)
        }
    }

    fun loadLiveAnnouncement(autoFillNextId: Boolean) {
        coroutineScope.launch {
            isFetchingLive = true
            val current = RemoteAnnouncementManager.fetchLatestAnnouncement(activeReadUrl())
            liveAnnouncement = current
            if (autoFillNextId && current != null) {
                idInput = (current.id + 1).coerceAtLeast(1).toString()
            }
            isFetchingLive = false
        }
    }

    LaunchedEffect(Unit) {
        loadLiveAnnouncement(autoFillNextId = true)
    }

    fun buildDraftAnnouncement(): RemoteAnnouncement {
        val parsedId = idInput.trim().toIntOrNull()?.coerceAtLeast(1) ?: 1
        return RemoteAnnouncement(
            actif = actifInput,
            id = parsedId,
            titre = titreInput.trim().ifBlank { "Information Sam AI" },
            message = messageInput.trim(),
            texteBouton = boutonInput.trim().ifBlank { "Compris" },
            lien = lienInput.trim()
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Statut du serveur gratuit en direct
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = "Serveur d'annonces gratuit (sans GitHub ni Firebase)",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = activeReadUrl(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                                )
                            }
                        }
                        IconButton(
                            onClick = { loadLiveAnnouncement(autoFillNextId = false) },
                            enabled = !isFetchingLive
                        ) {
                            if (isFetchingLive) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = "Actualiser l'annonce"
                                )
                            }
                        }
                    }

                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.18f)
                    )

                    val current = liveAnnouncement
                    if (current != null) {
                        Text(
                            text = "En ligne actuellement : ID #${current.id} • ${if (current.actif) "Actif" else "Inactif"}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = current.titre,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (current.message.isNotBlank()) {
                            Text(
                                text = current.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.9f)
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                actifInput = current.actif
                                idInput = (current.id + 1).toString()
                                titreInput = current.titre
                                messageInput = current.message
                                boutonInput = current.texteBouton
                                lienInput = current.lien
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text("Reprendre (ID +1)")
                        }
                    } else {
                        Text(
                            text = if (isFetchingLive) {
                                "Lecture du serveur en cours..."
                            } else {
                                "Aucune annonce active détectée ou serveur non joignable."
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }

        // 2. Formulaire d'envoi direct depuis la page Admin
        item {
            ElevatedCard(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Campaign,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Envoyer un message aux utilisateurs",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Text(
                        text = "Le message sera envoyé sous forme de notification Android sur le téléphone des utilisateurs (sans pop-up dans l'application) dès que Actif est coché et que l'ID augmente.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Annonce active",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (actifInput) "Sera affichée aux utilisateurs" else "Désactivée (masquée)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = actifInput,
                            onCheckedChange = { actifInput = it },
                            modifier = Modifier.testTag("server_announcement_active_switch")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = idInput,
                            onValueChange = { raw ->
                                idInput = raw.filter { it.isDigit() }.take(6)
                            },
                            label = { Text("ID *") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("server_announcement_id_input")
                        )
                        OutlinedButton(
                            onClick = {
                                val next = (idInput.toIntOrNull() ?: 0) + 1
                                idInput = next.toString()
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("ID +1")
                        }
                    }

                    OutlinedTextField(
                        value = titreInput,
                        onValueChange = { if (it.length <= 80) titreInput = it },
                        label = { Text("Titre *") },
                        placeholder = { Text("Ex : Information Sam AI") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("server_announcement_title_input")
                    )

                    OutlinedTextField(
                        value = messageInput,
                        onValueChange = { if (it.length <= 600) messageInput = it },
                        label = { Text("Message *") },
                        placeholder = { Text("Écrivez le message à afficher aux utilisateurs...") },
                        supportingText = { Text("${messageInput.length}/600 caractères") },
                        minLines = 3,
                        maxLines = 6,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("server_announcement_message_input")
                    )

                    OutlinedTextField(
                        value = boutonInput,
                        onValueChange = { if (it.length <= 40) boutonInput = it },
                        label = { Text("Texte du bouton *") },
                        placeholder = { Text("Compris") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("server_announcement_button_input")
                    )

                    OutlinedTextField(
                        value = lienInput,
                        onValueChange = { lienInput = it },
                        label = { Text("Lien web (optionnel)") },
                        placeholder = { Text("https://...") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("server_announcement_link_input")
                    )

                    HorizontalDivider()

                    // Configuration unique du serveur gratuit Cloudflare Worker
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Cloud,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (savedServerUrl.isNotBlank() && savedServerSecret.isNotBlank()) {
                                    "Serveur gratuit configuré sur cet appareil"
                                } else {
                                    "Configuration du serveur gratuit (Cloudflare Worker)"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        TextButton(onClick = { showServerSetup = !showServerSetup }) {
                            Text(if (showServerSetup) "Masquer" else "Configurer")
                        }
                    }

                    if (showServerSetup) {
                        OutlinedTextField(
                            value = serverUrlInput,
                            onValueChange = { serverUrlInput = it },
                            label = { Text("URL du serveur gratuit (HTTPS)") },
                            placeholder = { Text("https://sam-annonce.xxx.workers.dev") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = serverSecretInput,
                            onValueChange = { serverSecretInput = it },
                            label = { Text("Mot de passe serveur (ADMIN_SECRET)") },
                            placeholder = { Text("Mot de passe choisi sur Cloudflare") },
                            leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null) },
                            visualTransformation = if (showSecretPlain) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            trailingIcon = {
                                IconButton(onClick = { showSecretPlain = !showSecretPlain }) {
                                    Icon(
                                        imageVector = if (showSecretPlain) {
                                            Icons.Default.VisibilityOff
                                        } else {
                                            Icons.Default.Visibility
                                        },
                                        contentDescription = if (showSecretPlain) "Masquer" else "Afficher"
                                    )
                                }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    RemoteAnnouncementManager.saveServerConfig(
                                        context = context,
                                        serverUrl = serverUrlInput,
                                        adminSecret = serverSecretInput
                                    )
                                    savedServerUrl = serverUrlInput.trim()
                                    savedServerSecret = serverSecretInput.trim()
                                    showServerSetup = false
                                    loadLiveAnnouncement(autoFillNextId = true)
                                    Toast.makeText(context, "Configuration serveur enregistrée.", Toast.LENGTH_SHORT).show()
                                },
                                enabled = serverUrlInput.trim().startsWith("https://", ignoreCase = true) &&
                                    serverSecretInput.trim().isNotBlank(),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                            ) {
                                Text("Enregistrer")
                            }
                            if (savedServerUrl.isNotBlank() || savedServerSecret.isNotBlank()) {
                                TextButton(
                                    onClick = {
                                        RemoteAnnouncementManager.clearServerConfig(context)
                                        savedServerUrl = defaultServerUrl
                                        savedServerSecret = ""
                                        serverUrlInput = defaultServerUrl
                                        serverSecretInput = ""
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text("Effacer")
                                }
                            }
                        }
                    }

                    if (statusFeedback != null) {
                        val (isSuccess, msg) = statusFeedback!!
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isSuccess) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.errorContainer
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = msg,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isSuccess) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = { statusFeedback = null }
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "Fermer le message")
                                }
                            }
                        }
                    }

                    Button(
                        onClick = {
                            statusFeedback = null
                            val targetUrl = serverUrlInput.trim().ifBlank { savedServerUrl }
                            val targetSecret = serverSecretInput.trim().ifBlank { savedServerSecret }
                            if (targetUrl.startsWith("https://", ignoreCase = true) && targetSecret.isNotBlank()) {
                                RemoteAnnouncementManager.saveServerConfig(context, targetUrl, targetSecret)
                                savedServerUrl = targetUrl
                                savedServerSecret = targetSecret
                            }
                            val draft = buildDraftAnnouncement()
                            coroutineScope.launch {
                                isPublishing = true
                                val result = RemoteAnnouncementManager.publishAnnouncementToFreeServer(
                                    serverUrl = targetUrl,
                                    adminSecret = targetSecret,
                                    announcement = draft
                                )
                                isPublishing = false
                                result.fold(
                                    onSuccess = { published ->
                                        liveAnnouncement = published
                                        idInput = (published.id + 1).toString()
                                        statusFeedback = true to "Annonce #${published.id} envoyée sur le serveur ! Les utilisateurs recevront une notification Android."
                                    },
                                    onFailure = { err ->
                                        statusFeedback = false to (err.message ?: "Impossible d'envoyer sur le serveur.")
                                    }
                                )
                            }
                        },
                        enabled = !isPublishing && messageInput.trim().isNotEmpty(),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("btn_publish_server_announcement")
                    ) {
                        if (isPublishing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Envoi...")
                        } else {
                            Icon(
                                Icons.AutoMirrored.Filled.Send,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Envoyer", maxLines = 1)
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            val json = RemoteAnnouncementManager.buildFormattedJson(buildDraftAnnouncement())
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            clipboard?.setPrimaryClip(ClipData.newPlainText("annonce.json", json))
                            Toast.makeText(context, "JSON copié dans le presse-papiers.", Toast.LENGTH_SHORT).show()
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Copier le JSON", maxLines = 1)
                    }
                }
            }
        }

        // 3. Aperçu JSON généré
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Aperçu du JSON envoyé",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = RemoteAnnouncementManager.buildFormattedJson(buildDraftAnnouncement()),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
