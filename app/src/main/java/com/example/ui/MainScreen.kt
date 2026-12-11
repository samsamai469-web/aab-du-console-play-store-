package com.example.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Newspaper
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navDeepLink
import androidx.navigation.toRoute
import com.example.ui.navigation.Screen
import com.example.ui.screens.*
import com.example.util.TtsManager
import com.example.util.AppStrings
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.example.util.SmartNotificationManager
import androidx.compose.runtime.collectAsState

@Composable
fun MainScreen(viewModel: SamAiViewModel, ttsManager: TtsManager) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    val appLanguage by viewModel.appLanguage.collectAsState()
    val unreadAnnouncement by viewModel.unreadAnnouncement.collectAsState()
    val pendingDeepLinkUri by viewModel.pendingDeepLinkUri.collectAsState()
    val isSamAiModalOpen by viewModel.isSamAiModalOpen.collectAsState()
    val samAiInitialQuestion by viewModel.samAiInitialQuestion.collectAsState()
    val isBackgroundVoiceCallActive by viewModel.isBackgroundVoiceCallActive.collectAsState()
    val backgroundVoiceCallScreenLabel by viewModel.backgroundVoiceCallScreenLabel.collectAsState()
    val backgroundVoiceCallMuted by viewModel.backgroundVoiceCallMuted.collectAsState()
    val pendingVoiceNavCommand by viewModel.pendingVoiceNavCommand.collectAsState()
    val currentUserId by viewModel.currentUserId.collectAsState()

    LaunchedEffect(Unit) {
        viewModel.refreshAnnouncements(context)
    }

    LaunchedEffect(currentUserId) {
        com.example.util.VideoCallQuotaManager.syncAndMergeWithCloud(
            context = context,
            accountKey = currentUserId,
            firebaseUid = com.example.data.remote.FirebaseAuthService.currentFirebaseUser?.uid
        )
    }

    LaunchedEffect(pendingDeepLinkUri) {
        val uri = pendingDeepLinkUri ?: return@LaunchedEffect
        when {
            uri.startsWith("sam-ai://notifications") -> navController.navigate(Screen.Notifications) { launchSingleTop = true }
            uri.startsWith("sam-ai://news") -> navController.navigate(Screen.News) { launchSingleTop = true }
            uri.startsWith("sam-ai://learning") -> navController.navigate(Screen.Learning) { launchSingleTop = true }
            uri.startsWith("sam-ai://translation") -> navController.navigate(Screen.Translation()) { launchSingleTop = true }
            uri.startsWith("sam-ai://home") -> navController.navigate(Screen.Home) { launchSingleTop = true }
        }
        viewModel.consumeDeepLink()
    }

    LaunchedEffect(pendingVoiceNavCommand) {
        val cmd = pendingVoiceNavCommand ?: return@LaunchedEffect
        if (!cmd.autoTranslateText.isNullOrBlank()) {
            viewModel.setSourceText(cmd.autoTranslateText)
        }
        if (!cmd.autoTranslateTargetLang.isNullOrBlank()) {
            viewModel.setTargetLanguage(cmd.autoTranslateTargetLang, autoTrigger = !cmd.autoTranslateText.isNullOrBlank())
        }
        if (cmd.screen == Screen.Home) {
            navController.navigate(Screen.Home) {
                popUpTo(navController.graph.findStartDestination().id) {
                    inclusive = false
                }
                launchSingleTop = true
            }
        } else {
            val shouldRestore = cmd.autoTranslateText.isNullOrBlank() && cmd.autoTranslateTargetLang.isNullOrBlank()
            navController.navigate(cmd.screen) {
                popUpTo(navController.graph.findStartDestination().id) {
                    saveState = true
                }
                launchSingleTop = true
                restoreState = shouldRestore
            }
        }
        viewModel.consumeVoiceAppCommand()
    }

    LaunchedEffect(currentDestination) {
        if (!isBackgroundVoiceCallActive) {
            ttsManager.stop()
        }
        SmartNotificationManager.recordUserActivity(context)
    }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                AnimatedVisibility(
                    visible = isBackgroundVoiceCallActive && !isSamAiModalOpen,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .testTag("bar_background_voice_call"),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        tonalElevation = 2.dp
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.GraphicEq,
                                    contentDescription = "Appel vocal SAM AI actif",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (backgroundVoiceCallScreenLabel.isNotBlank()) {
                                        "Appel SAM AI • $backgroundVoiceCallScreenLabel"
                                    } else {
                                        "Appel vocal SAM AI actif"
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                TextButton(
                                    onClick = { viewModel.requestBackgroundCallAction("REOPEN_FULLSCREEN") },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("btn_reopen_background_call")
                                ) {
                                    Text(
                                        text = "Reprendre",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold
                                    )
                                }

                                IconButton(
                                    onClick = { viewModel.requestBackgroundCallAction("TOGGLE_MUTE") },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("btn_mute_background_call")
                                ) {
                                    Icon(
                                        imageVector = if (backgroundVoiceCallMuted) Icons.Default.MicOff else Icons.Default.Mic,
                                        contentDescription = if (backgroundVoiceCallMuted) "Réactiver le micro" else "Couper le micro",
                                        tint = if (backgroundVoiceCallMuted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }

                                IconButton(
                                    onClick = { viewModel.requestBackgroundCallAction("HANGUP") },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("btn_hangup_background_call")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CallEnd,
                                        contentDescription = "Raccrocher l'appel",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            },
            bottomBar = {
                val hideBottomBar = currentDestination?.hierarchy?.any {
                    it.hasRoute(Screen.AdminMoore::class)
                } == true

                if (!hideBottomBar) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                        tonalElevation = 4.dp
                    ) {
                        data class BottomBarItem(
                            val label: String,
                            val icon: ImageVector,
                            val screen: Screen,
                            val isSelected: Boolean
                        )

                        val items = listOf(
                            BottomBarItem(
                                label = AppStrings.navHome(appLanguage),
                                icon = Icons.Default.Home,
                                screen = Screen.Home,
                                isSelected = currentDestination?.hierarchy?.any { it.hasRoute(Screen.Home::class) } == true
                            ),
                            BottomBarItem(
                                label = AppStrings.navTranslation(appLanguage),
                                icon = Icons.Default.Translate,
                                screen = Screen.Translation(),
                                isSelected = currentDestination?.hierarchy?.any { it.hasRoute(Screen.Translation::class) } == true
                            ),
                            BottomBarItem(
                                label = AppStrings.navLearning(appLanguage),
                                icon = Icons.Default.School,
                                screen = Screen.Learning,
                                isSelected = currentDestination?.hierarchy?.any { it.hasRoute(Screen.Learning::class) } == true
                            ),
                            BottomBarItem(
                                label = AppStrings.navNews(appLanguage),
                                icon = Icons.Default.Newspaper,
                                screen = Screen.News,
                                isSelected = currentDestination?.hierarchy?.any { it.hasRoute(Screen.News::class) } == true
                            ),
                            BottomBarItem(
                                label = AppStrings.navProfile(appLanguage),
                                icon = Icons.Default.Person,
                                screen = Screen.Profile,
                                isSelected = currentDestination?.hierarchy?.any { it.hasRoute(Screen.Profile::class) } == true
                            )
                        )
                        items.forEach { item ->
                            NavigationBarItem(
                                icon = { Icon(item.icon, contentDescription = item.label) },
                                label = { Text(item.label, style = MaterialTheme.typography.labelSmall) },
                                selected = item.isSelected,
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer
                                ),
                                onClick = {
                                    ttsManager.stop()
                                    if (item.screen == Screen.Home) {
                                        navController.navigate(Screen.Home) {
                                            popUpTo(navController.graph.findStartDestination().id) {
                                                inclusive = false
                                            }
                                            launchSingleTop = true
                                        }
                                    } else if (!item.isSelected) {
                                        navController.navigate(item.screen) {
                                            popUpTo(navController.graph.findStartDestination().id) {
                                                saveState = true
                                            }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            NavHost(
                navController = navController,
                startDestination = Screen.Home,
                modifier = Modifier
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
            ) {
                composable<Screen.Home>(deepLinks = listOf(navDeepLink { uriPattern = "sam-ai://home" })) { HomeScreen(viewModel, ttsManager, navController) }
                composable<Screen.Translation>(deepLinks = listOf(navDeepLink { uriPattern = "sam-ai://translation" })) { backStackEntry ->
                    val translation: Screen.Translation = backStackEntry.toRoute()
                    TranslationScreen(viewModel, ttsManager, translation.initialText, translation.initialTargetLang)
                }
                composable<Screen.Learning>(deepLinks = listOf(navDeepLink { uriPattern = "sam-ai://learning" })) { LearningScreen(viewModel, ttsManager) }
                composable<Screen.News>(deepLinks = listOf(navDeepLink { uriPattern = "sam-ai://news" })) { NewsScreen(viewModel, ttsManager, navController) }
                composable<Screen.History>(deepLinks = listOf(navDeepLink { uriPattern = "sam-ai://history" })) { HistoryScreen(viewModel, ttsManager, navController) }
                composable<Screen.Profile> { ProfileScreen(viewModel, navController) }
                composable<Screen.Favorites> { com.example.ui.screens.FavoritesScreen(viewModel, ttsManager, navController) }
                composable<Screen.Notifications>(
                    deepLinks = listOf(navDeepLink { uriPattern = "sam-ai://notifications" })
                ) { com.example.ui.screens.NotificationsScreen(navController, viewModel) }
                composable<Screen.Storage> { com.example.ui.screens.StorageScreen(navController, viewModel) }
                composable<Screen.Language> { com.example.ui.screens.LanguageScreen(navController, viewModel) }
                composable<Screen.Support> { backStackEntry ->
                    val supportRoute: Screen.Support = backStackEntry.toRoute()
                    SupportScreen(viewModel, navController, supportRoute.initialType)
                }
                composable<Screen.About> { AboutScreen(viewModel, navController) }
                composable<Screen.AdminMoore> { AdminMooreScreen(viewModel, navController) }
            }
        }

        val currentUnread = unreadAnnouncement
        if (currentUnread != null) {
            AlertDialog(
                onDismissRequest = {
                    viewModel.dismissUnreadAnnouncement(context, currentUnread.id)
                },
                title = {
                    val prefix = when (currentUnread.category.lowercase()) {
                        "important", "urgent" -> "🚨 "
                        "update", "mise_a_jour" -> "🆕 "
                        else -> "📢 "
                    }
                    Text(
                        text = "$prefix${currentUnread.title}",
                        style = MaterialTheme.typography.titleMedium
                    )
                },
                text = {
                    Text(
                        text = currentUnread.message,
                        style = MaterialTheme.typography.bodyMedium
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            viewModel.dismissUnreadAnnouncement(context, currentUnread.id)
                        }
                    ) {
                        Text("Compris")
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            viewModel.dismissUnreadAnnouncement(context, currentUnread.id)
                            navController.navigate(Screen.Notifications) {
                                launchSingleTop = true
                            }
                        }
                    ) {
                        Text("Voir les annonces")
                    }
                }
            )
        }

        if (isSamAiModalOpen || isBackgroundVoiceCallActive) {
            com.example.ui.components.SamAiGeminiAssistantModal(
                viewModel = viewModel,
                ttsManager = ttsManager,
                isOverlayVisible = isSamAiModalOpen,
                onDismiss = {
                    viewModel.closeSamAiModal(clearChat = true)
                },
                initialQuestion = samAiInitialQuestion
            )
        }
    }
}
