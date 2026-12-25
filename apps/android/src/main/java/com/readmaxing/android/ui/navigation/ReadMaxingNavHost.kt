package com.readmaxing.android.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.readmaxing.android.data.ReaderPreferences
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.readmaxing.android.ui.audio.AudioPlayerRoute
import com.readmaxing.android.ui.audio.AudioPlayerViewModel
import com.readmaxing.android.ui.chat.ChatRoute
import com.readmaxing.android.ui.chat.ChatViewModel
import com.readmaxing.android.ui.home.CreateInstanceRoute
import com.readmaxing.android.ui.home.CreatePipelineWizardRoute
import com.readmaxing.android.ui.home.CreateStageRoute
import com.readmaxing.android.ui.home.HomeRoute
import com.readmaxing.android.ui.home.HomeViewModel
import com.readmaxing.android.ui.home.ImportEpubRoute
import com.readmaxing.android.ui.instance.NovelOverviewRoute
import com.readmaxing.android.ui.instance.OpenInstanceRoute
import com.readmaxing.android.ui.pairing.PairingRoute
import com.readmaxing.android.ui.pairing.PairingViewModel
import com.readmaxing.android.ui.reader.TextReaderRoute
import com.readmaxing.android.ui.reader.TextReaderViewModel
import com.readmaxing.android.ui.settings.AiProvidersSettingsRoute
import com.readmaxing.android.ui.settings.AiProvidersViewModel
import com.readmaxing.android.ui.settings.SettingsRoute
import com.readmaxing.android.ui.settings.SettingsViewModel
import com.readmaxing.core.ReadMaxingLibrary
import com.readmaxing.core.ReadingMode
import com.readmaxing.core.auth.AuthState
import com.readmaxing.core.auth.PairingLinkParseResult
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable

@Serializable
data class PairingDestination(
    val prefillUrl: String? = null,
    val prefillCode: String? = null,
)

@Serializable
data object HomeDestination

@Serializable
data object ImportEpubDestination

@Serializable
data class CreateInstanceDestination(
    val novelId: String? = null,
)
@Serializable
data class NovelOverviewDestination(
    val novelId: String,
)

@Serializable
data object CreatePipelineDestination

@Serializable
data object CreateStageDestination

@Serializable
data object SettingsDestination

@Serializable
data object AiProvidersSettingsDestination

@Serializable
data class OpenInstanceDestination(
    val instanceKey: String,
)

@Serializable
data class TextReaderDestination(
    val instanceKey: String,
)

@Serializable
data class AudioPlayerDestination(
    val instanceKey: String,
)

@Serializable
data class NovelChatDestination(
    val novelId: String,
)

private data class LaunchSnapshot(
    val authState: AuthState,
    val activeInstanceKey: String?,
    val activeInstanceLastMode: ReadingMode = ReadingMode.TEXT,
)

@Composable
fun ReadMaxingApp(
    library: ReadMaxingLibrary,
    pendingDeepLink: PairingLinkParseResult.Valid?,
    onDeepLinkConsumed: () -> Unit,
) {
    var launchSnapshot by remember { mutableStateOf<LaunchSnapshot?>(null) }

    LaunchedEffect(Unit) {
        val auth = library.authState.first()
        var activeMode = ReadingMode.TEXT
        val activeKey = if (auth is AuthState.Paired) {
            val candidate = library.activeInstanceKey.first()
            val instance = if (candidate != null) library.observeInstance(candidate).first() else null
            if (instance != null) {
                activeMode = instance.lastMode
                candidate
            } else {
                null
            }
        } else {
            null
        }
        launchSnapshot = LaunchSnapshot(
            authState = auth,
            activeInstanceKey = activeKey,
            activeInstanceLastMode = activeMode,
        )
    }

    val snapshot = launchSnapshot
    if (snapshot == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    val navController = rememberNavController()
    var confirmRePairLink by remember { mutableStateOf<PairingLinkParseResult.Valid?>(null) }

    val startDestination: Any = when {
        snapshot.authState is AuthState.Unpaired -> PairingDestination(
            prefillUrl = pendingDeepLink?.serverUrl,
            prefillCode = pendingDeepLink?.code,
        )
        else -> HomeDestination
    }

    // Consume deep link on initial unpaired start or handle incoming deep links while running.
    LaunchedEffect(pendingDeepLink, snapshot) {
        val link = pendingDeepLink ?: return@LaunchedEffect
        val currentAuth = library.authState.first()
        if (currentAuth is AuthState.Paired) {
            confirmRePairLink = link
        } else {
            navController.navigate(
                PairingDestination(prefillUrl = link.serverUrl, prefillCode = link.code),
            ) {
                launchSingleTop = true
            }
        }
        onDeepLinkConsumed()
    }

    // If launching while paired with an active novel, open it directly into its lastMode with Home on the backstack.
    LaunchedEffect(snapshot.activeInstanceKey) {
        val activeKey = snapshot.activeInstanceKey
        if (snapshot.authState is AuthState.Paired && activeKey != null && pendingDeepLink == null) {
            val dest: Any = if (snapshot.activeInstanceLastMode == ReadingMode.AUDIO) {
                AudioPlayerDestination(instanceKey = activeKey)
            } else {
                TextReaderDestination(instanceKey = activeKey)
            }
            navController.navigate(dest) {
                launchSingleTop = true
            }
        }
    }

    NavHost(
        navController = navController,
        startDestination = startDestination,
    ) {
        composable<PairingDestination> { backStackEntry ->
            val dest = backStackEntry.toRoute<PairingDestination>()
            val vm: PairingViewModel = viewModel(
                factory = PairingViewModel.factory(
                    library = library,
                    initialUrl = dest.prefillUrl,
                    initialCode = dest.prefillCode,
                ),
            )
            LaunchedEffect(dest.prefillUrl, dest.prefillCode) {
                if (!dest.prefillUrl.isNullOrBlank() && !dest.prefillCode.isNullOrBlank()) {
                    vm.applyDeepLink(dest.prefillUrl, dest.prefillCode)
                }
            }
            PairingRoute(
                viewModel = vm,
                canNavigateBack = navController.previousBackStackEntry != null,
                onNavigateBack = { navController.popBackStack() },
                onPaired = {
                    navController.navigate(HomeDestination) {
                        popUpTo(0) { inclusive = true }
                    }
                },
            )
        }

        composable<HomeDestination> {
            val vm: HomeViewModel = viewModel(factory = HomeViewModel.factory(library))
            val chatVm: ChatViewModel = viewModel(factory = ChatViewModel.factory(library))
            val cloudVm: com.readmaxing.android.ui.cloud.CloudViewModel = viewModel(
                factory = com.readmaxing.android.ui.cloud.CloudViewModel.factory(library),
            )
            HomeRoute(
                viewModel = vm,
                cloudViewModel = cloudVm,
                onOpenSettings = { navController.navigate(SettingsDestination) },
                onOpenInstance = { key, lastMode ->
                    val dest: Any = if (lastMode == ReadingMode.AUDIO) {
                        AudioPlayerDestination(instanceKey = key)
                    } else {
                        TextReaderDestination(instanceKey = key)
                    }
                    navController.navigate(dest)
                },
                onOpenNovel = { novelId ->
                    navController.navigate(NovelOverviewDestination(novelId = novelId))
                },
                onOpenImportEpub = { navController.navigate(ImportEpubDestination) },
                onOpenCreateInstance = { novelId ->
                    navController.navigate(CreateInstanceDestination(novelId = novelId))
                },
                onOpenCreatePipeline = { navController.navigate(CreatePipelineDestination) },
                onOpenCreateStage = { navController.navigate(CreateStageDestination) },
                chatContent = {
                    ChatRoute(
                        viewModel = chatVm,
                        onOpenSettings = { navController.navigate(SettingsDestination) },
                        includeNavigationBarPadding = false,
                    )
                },
            )
        }

        composable<NovelOverviewDestination> { backStackEntry ->
            val dest = backStackEntry.toRoute<NovelOverviewDestination>()
            NovelOverviewRoute(
                novelId = dest.novelId,
                library = library,
                onNavigateBack = { navController.popBackStack() },
                onOpenCreateInstance = { novelId ->
                    navController.navigate(CreateInstanceDestination(novelId = novelId))
                },
                onOpenTextReader = { instanceKey ->
                    navController.navigate(TextReaderDestination(instanceKey = instanceKey))
                },
            )
        }

        composable<ImportEpubDestination> { backStackEntry ->
            val homeEntry = remember(backStackEntry) {
                navController.getBackStackEntry(HomeDestination)
            }
            val vm: HomeViewModel = viewModel(
                viewModelStoreOwner = homeEntry,
                factory = HomeViewModel.factory(library),
            )
            ImportEpubRoute(
                viewModel = vm,
                onNavigateBack = { navController.popBackStack() },
            )
        }

        composable<CreateInstanceDestination> { backStackEntry ->
            val dest = backStackEntry.toRoute<CreateInstanceDestination>()
            val homeEntry = remember(backStackEntry) {
                navController.getBackStackEntry(HomeDestination)
            }
            val vm: HomeViewModel = viewModel(
                viewModelStoreOwner = homeEntry,
                factory = HomeViewModel.factory(library),
            )
            CreateInstanceRoute(
                viewModel = vm,
                initialNovelId = dest.novelId,
                onNavigateBack = { navController.popBackStack() },
                onOpenCreatePipeline = { navController.navigate(CreatePipelineDestination) },
            )
        }

        composable<CreatePipelineDestination> { backStackEntry ->
            val homeEntry = remember(backStackEntry) {
                navController.getBackStackEntry(HomeDestination)
            }
            val vm: HomeViewModel = viewModel(
                viewModelStoreOwner = homeEntry,
                factory = HomeViewModel.factory(library),
            )
            CreatePipelineWizardRoute(
                viewModel = vm,
                onNavigateBack = { navController.popBackStack() },
                onOpenCreateStage = { navController.navigate(CreateStageDestination) },
            )
        }

        composable<CreateStageDestination> { backStackEntry ->
            val homeEntry = remember(backStackEntry) {
                navController.getBackStackEntry(HomeDestination)
            }
            val vm: HomeViewModel = viewModel(
                viewModelStoreOwner = homeEntry,
                factory = HomeViewModel.factory(library),
            )
            CreateStageRoute(
                viewModel = vm,
                onNavigateBack = { navController.popBackStack() },
            )
        }

        composable<SettingsDestination> {
            val vm: SettingsViewModel = viewModel(factory = SettingsViewModel.factory(library))
            SettingsRoute(
                viewModel = vm,
                onNavigateBack = { navController.popBackStack() },
                onNavigateToPairing = { navController.navigate(PairingDestination()) },
                onOpenAiProviders = { navController.navigate(AiProvidersSettingsDestination) },
                onSignedOut = {
                    navController.navigate(PairingDestination()) {
                        popUpTo(0) { inclusive = true }
                    }
                },
            )
        }

        composable<AiProvidersSettingsDestination> {
            val vm: AiProvidersViewModel = viewModel(factory = AiProvidersViewModel.factory(library))
            AiProvidersSettingsRoute(
                viewModel = vm,
                onNavigateBack = { navController.popBackStack() },
            )
        }

        composable<OpenInstanceDestination> { backStackEntry ->
            val dest = backStackEntry.toRoute<OpenInstanceDestination>()
            OpenInstanceRoute(
                instanceKey = dest.instanceKey,
                library = library,
                onNavigateBackToHome = {
                    if (!navController.popBackStack()) {
                        navController.navigate(HomeDestination) {
                            popUpTo(0) { inclusive = true }
                        }
                    }
                },
                onOpenTextReader = { key ->
                    navController.navigate(TextReaderDestination(instanceKey = key))
                },
                onOpenAudioPlayer = { key ->
                    navController.navigate(AudioPlayerDestination(instanceKey = key))
                },
                onOpenChat = { novelId ->
                    navController.navigate(NovelChatDestination(novelId = novelId))
                },
            )
        }

        composable<NovelChatDestination> { backStackEntry ->
            val dest = backStackEntry.toRoute<NovelChatDestination>()
            val vm: ChatViewModel = viewModel(
                factory = ChatViewModel.factory(
                    library = library,
                    initialNovelId = dest.novelId,
                ),
            )
            ChatRoute(
                viewModel = vm,
                onNavigateBack = { navController.popBackStack() },
                onOpenSettings = { navController.navigate(SettingsDestination) },
                includeNavigationBarPadding = true,
            )
        }

        composable<AudioPlayerDestination> { backStackEntry ->
            val dest = backStackEntry.toRoute<AudioPlayerDestination>()
            val context = LocalContext.current
            val prefs = remember(context) { ReaderPreferences(context) }
            val vm: AudioPlayerViewModel = viewModel(
                factory = AudioPlayerViewModel.factory(
                    instanceKey = dest.instanceKey,
                    library = library,
                    prefs = prefs,
                ),
            )
            AudioPlayerRoute(
                viewModel = vm,
                onNavigateBack = { navController.popBackStack() },
                onSwitchToText = {
                    navController.navigate(TextReaderDestination(instanceKey = dest.instanceKey)) {
                        popUpTo<AudioPlayerDestination> { inclusive = true }
                    }
                },
            )
        }

        composable<TextReaderDestination> { backStackEntry ->
            val dest = backStackEntry.toRoute<TextReaderDestination>()
            val context = LocalContext.current
            val prefs = remember(context) { ReaderPreferences(context) }
            val vm: TextReaderViewModel = viewModel(
                factory = TextReaderViewModel.factory(
                    instanceKey = dest.instanceKey,
                    library = library,
                    prefs = prefs,
                ),
            )
            TextReaderRoute(
                viewModel = vm,
                onNavigateBack = { navController.popBackStack() },
                onSwitchToAudio = {
                    navController.navigate(AudioPlayerDestination(instanceKey = dest.instanceKey)) {
                        popUpTo<TextReaderDestination> { inclusive = true }
                    }
                },
            )
        }
    }

    val pendingConfirm = confirmRePairLink
    if (pendingConfirm != null) {
        AlertDialog(
            onDismissRequest = { confirmRePairLink = null },
            title = { Text("Re-pair device?") },
            text = {
                Text(
                    "A pairing link was opened for ${pendingConfirm.serverUrl}. Continue to replace this device's current credentials?",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRePairLink = null
                        navController.navigate(
                            PairingDestination(
                                prefillUrl = pendingConfirm.serverUrl,
                                prefillCode = pendingConfirm.code,
                            ),
                        )
                    },
                ) {
                    Text("Continue")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRePairLink = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}
