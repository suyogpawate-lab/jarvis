package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.assistant.GlobalAssistantHelper
import com.example.model.JarvisTab
import com.example.overlay.JarvisBubbleBus
import com.example.ui.screens.AutomateHubScreen
import com.example.ui.screens.EngineConfigScreen
import com.example.ui.screens.HudConsoleScreen
import com.example.ui.screens.TerminalLogsScreen
import com.example.ui.theme.CarbonSurface
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.JarvisTheme
import com.example.ui.theme.ObsidianBg
import com.example.viewmodel.JarvisViewModel
import com.example.update.NativeAppUpdater
import com.example.whatsapp.WhatsAppAutoReplyBus
import dev.jarvis.screencast.MainActivity as DeviceControlsActivity

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(ObsidianBg.toArgb()),
            navigationBarStyle = SystemBarStyle.dark(CarbonSurface.toArgb())
        )
        setContent {
            JarvisApp()
        }
        // Best-effort release check; never delays first-frame rendering.
        NativeAppUpdater.check(this)
    }
}

@Composable
private fun JarvisApp(viewModel: JarvisViewModel = viewModel()) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val theme = uiState.settings.themeId

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    var pendingMicAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
        if (granted) {
            pendingMicAction?.invoke()
        }
        pendingMicAction = null
    }

    val requestMicWithAction: (() -> Unit) -> Unit = { action ->
        pendingMicAction = action
        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    var hasOverlayPermission by remember { mutableStateOf(JarvisBubbleBus.canDrawOverlays(context)) }
    var hasNotificationAccess by remember { mutableStateOf(WhatsAppAutoReplyBus.isNotificationAccessGranted(context)) }
    var isDefaultAssistant by remember { mutableStateOf(GlobalAssistantHelper.isDefaultAssistant(context)) }
    var pendingStartBubbleAfterOverlayGrant by remember { mutableStateOf(false) }

    val assistantRoleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        isDefaultAssistant = GlobalAssistantHelper.isDefaultAssistant(context)
    }

    val requestDefaultAssistant: () -> Unit = {
        runCatching {
            assistantRoleLauncher.launch(GlobalAssistantHelper.buildDefaultAssistantIntent(context))
        }.onFailure {
            runCatching { context.startActivity(GlobalAssistantHelper.buildAssistantSettingsIntent()) }
        }
    }

    val openAssistantSettings: () -> Unit = {
        runCatching { context.startActivity(GlobalAssistantHelper.buildAssistantSettingsIntent()) }
    }

    val previewGlobalAssistant: () -> Unit = {
        GlobalAssistantHelper.launchAssistantOverlay(context, autoStartVoice = hasMicPermission)
    }

    val ragDocumentPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importRagDocument(uri)
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        // Proceed starting the floating bubble regardless; foreground service still functions cleanly
        viewModel.setFloatingBubbleEnabled(true)
    }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onContactsPermissionResult(granted)
    }

    LaunchedEffect(uiState.contactPermissionRequestId) {
        if (uiState.contactPermissionRequestId > 0) {
            contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val granted = JarvisBubbleBus.canDrawOverlays(context)
                hasOverlayPermission = granted
                hasNotificationAccess = WhatsAppAutoReplyBus.isNotificationAccessGranted(context)
                isDefaultAssistant = GlobalAssistantHelper.isDefaultAssistant(context)
                if (granted && pendingStartBubbleAfterOverlayGrant) {
                    pendingStartBubbleAfterOverlayGrant = false
                    viewModel.setFloatingBubbleEnabled(true)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val openOverlaySettings: () -> Unit = {
        pendingStartBubbleAfterOverlayGrant = true
        context.startActivity(JarvisBubbleBus.buildOverlayPermissionIntent(context))
    }

    val toggleFloatingBubble: () -> Unit = {
        if (uiState.isBubbleActive) {
            viewModel.setFloatingBubbleEnabled(false)
        } else if (!JarvisBubbleBus.canDrawOverlays(context)) {
            openOverlaySettings()
        } else if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            viewModel.setFloatingBubbleEnabled(true)
        }
    }

    BackHandler(enabled = uiState.activeTab != JarvisTab.HUD) {
        viewModel.selectTab(JarvisTab.HUD)
    }

    JarvisTheme(themeId = theme) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(ObsidianBg)
        ) {
            val useRail = maxWidth >= 680.dp

            val contentSlot: @Composable (Modifier) -> Unit = { contentModifier ->
                when (uiState.activeTab) {
                    JarvisTab.HUD -> HudConsoleScreen(
                        uiState = uiState,
                        hasMicPermission = hasMicPermission,
                        onRequestMicPermission = requestMicWithAction,
                        onSelectTheme = viewModel::selectTheme,
                        onToggleVoice = viewModel::toggleVoiceInput,
                        onToggleWakeWord = viewModel::setHandsFreeWakeWord,
                        onToggleBubble = toggleFloatingBubble,
                        onInterruptTts = viewModel::interruptTts,
                        onSendCommand = { viewModel.sendCommand(it, fromVoice = false) },
                        onSpeakMessage = viewModel::speakReply,
                        onDecideApproval = viewModel::decideApproval,
                        onSendWhatsAppReply = viewModel::approveWhatsAppReply,
                        onDismissWhatsAppReply = viewModel::dismissWhatsAppReply,
                        onCancelScheduled = viewModel::cancelScheduledTask,
                        onRefreshHealth = { viewModel.refreshHealth(silent = false) },
                        onClearChat = viewModel::clearChatHistory,
                        onDismissBanner = viewModel::dismissBanner,
                        onOpenEngineTab = { viewModel.selectTab(JarvisTab.ENGINE) },
                        modifier = contentModifier
                    )

                    JarvisTab.AUTOMATE -> AutomateHubScreen(
                        uiState = uiState,
                        hasNotificationAccess = hasNotificationAccess,
                        onOpenNotificationAccessSettings = {
                            context.startActivity(WhatsAppAutoReplyBus.buildNotificationListenerSettingsIntent())
                        },
                        onUpdateWhatsAppConfig = viewModel::updateWhatsAppConfig,
                        onSaveBaileysConfig = viewModel::saveBaileysBridgeConfig,
                        onConnectBaileysBridge = viewModel::startBaileysBridge,
                        onDisconnectBaileysBridge = viewModel::stopBaileysBridge,
                        onRequestBaileysPairingCode = viewModel::requestBaileysPairingCode,
                        onSyncBaileysGroups = viewModel::syncBaileysGroups,
                        onAddSelectedGroup = viewModel::addSelectedWhatsAppGroup,
                        onRemoveSelectedGroup = viewModel::removeSelectedWhatsAppGroup,
                        onApproveWhatsAppReply = viewModel::approveWhatsAppReply,
                        onDismissWhatsAppReply = viewModel::dismissWhatsAppReply,
                        onClearWhatsAppActivity = viewModel::clearWhatsAppActivity,
                        onPickRagDocument = {
                            ragDocumentPicker.launch(
                                arrayOf(
                                    "text/*",
                                    "application/pdf",
                                    "application/json",
                                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                                )
                            )
                        },
                        onAddRagNote = viewModel::addRagNote,
                        onDeleteRagDocument = viewModel::deleteRagDocument,
                        onSearchRag = viewModel::searchRag,
                        onSaveConnectorToken = viewModel::saveConnectorToken,
                        onSaveGmailCredentials = viewModel::saveGmailCredentials,
                        onDisconnectConnector = viewModel::disconnectConnector,
                        onTestConnector = viewModel::testConnector,
                        modifier = contentModifier
                    )

                    JarvisTab.TERMINAL -> TerminalLogsScreen(
                        uiState = uiState,
                        onSelectFilter = viewModel::setLogFilter,
                        onToggleAutoScroll = viewModel::toggleAutoScrollLogs,
                        onClearLogs = viewModel::clearLogs,
                        modifier = contentModifier
                    )

                    JarvisTab.ENGINE -> EngineConfigScreen(
                        uiState = uiState,
                        hasMicPermission = hasMicPermission,
                        hasOverlayPermission = hasOverlayPermission,
                        isDefaultAssistant = isDefaultAssistant,
                        onRequestDefaultAssistant = requestDefaultAssistant,
                        onOpenAssistantSettings = openAssistantSettings,
                        onPreviewGlobalAssistant = previewGlobalAssistant,
                        onRequestMicPermission = requestMicWithAction,
                        onToggleBubble = toggleFloatingBubble,
                        onOpenOverlaySettings = openOverlaySettings,
                        onSelectAiProvider = viewModel::selectAiProvider,
                        onSaveAiProviderConfig = viewModel::saveAiProviderConfig,
                        onTestAiProvider = viewModel::testAiProviderConnection,
                        onClearProviderKey = viewModel::clearProviderKey,
                        onToggleWakeWord = viewModel::setHandsFreeWakeWord,
                        onOpenDeviceControls = { context.startActivity(Intent(context, DeviceControlsActivity::class.java)) },
                        onRefreshHealth = { viewModel.refreshHealth(silent = false) },
                        onSelectTtsProvider = viewModel::selectTtsProvider,
                        onUpdateTtsParameters = viewModel::updateTtsParameters,
                        onSelectEdgeVoice = viewModel::selectEdgeVoice,
                        onSelectKittenVoice = viewModel::selectKittenVoice,
                        onSelectKokoroVoice = viewModel::selectKokoroVoice,
                        onSelectSherpaVoice = viewModel::selectSherpaVoice,
                        onSelectPiperVoice = viewModel::selectPiperVoice,
                        onSavePhononConfig = viewModel::savePhononConfig,
                        onDownloadTtsPack = viewModel::downloadTtsPack,
                        onDeleteTtsPack = viewModel::deleteTtsPack,
                        onSelectNativeVoice = viewModel::selectNativeVoice,
                        onSelectSttEngine = viewModel::selectSttEngine,
                        onTestTts = viewModel::testTtsVoice,
                        onClearMemories = viewModel::clearAllMemories,
                         onSaveSystemPrompt = viewModel::saveSystemPrompt,
                        onUpdateToggles = viewModel::updateToggles,
                        modifier = contentModifier
                    )
                }
            }

            if (useRail) {
                Scaffold(
                    containerColor = ObsidianBg,
                    contentWindowInsets = WindowInsets.safeDrawing
                ) { innerPadding ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        NavigationRail(
                            containerColor = CarbonSurface,
                            modifier = Modifier.fillMaxHeight()
                        ) {
                            JarvisTab.entries.forEach { tab ->
                                val selected = uiState.activeTab == tab
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = { viewModel.selectTab(tab) },
                                    icon = { TabIcon(tab = tab, selected = selected) },
                                    label = { Text(tabLabel(tab)) },
                                    colors = NavigationRailItemDefaults.colors(
                                        selectedIconColor = theme.onAccent,
                                        selectedTextColor = theme.accent,
                                        indicatorColor = theme.accent,
                                        unselectedIconColor = InkSecondary,
                                        unselectedTextColor = InkSecondary
                                    ),
                                    modifier = Modifier.testTag("nav_rail_${tab.name.lowercase()}")
                                )
                            }
                        }
                        contentSlot(Modifier.weight(1f))
                    }
                }
            } else {
                Scaffold(
                    containerColor = ObsidianBg,
                    contentWindowInsets = WindowInsets.safeDrawing,
                    bottomBar = {
                        NavigationBar(
                            containerColor = CarbonSurface,
                            tonalElevation = 0.dp
                        ) {
                            JarvisTab.entries.forEach { tab ->
                                val selected = uiState.activeTab == tab
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { viewModel.selectTab(tab) },
                                    icon = { TabIcon(tab = tab, selected = selected) },
                                    label = { Text(tabLabel(tab)) },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = theme.onAccent,
                                        selectedTextColor = theme.accent,
                                        indicatorColor = theme.accent,
                                        unselectedIconColor = InkSecondary,
                                        unselectedTextColor = InkSecondary
                                    ),
                                    modifier = Modifier.testTag("nav_tab_${tab.name.lowercase()}")
                                )
                            }
                        }
                    }
                ) { innerPadding ->
                    contentSlot(Modifier.padding(innerPadding))
                }
            }
        }
    }
}

@Composable
private fun TabIcon(tab: JarvisTab, selected: Boolean) {
    val icon = when (tab) {
        JarvisTab.HUD -> if (selected) Icons.Filled.GraphicEq else Icons.Outlined.GraphicEq
        JarvisTab.AUTOMATE -> if (selected) Icons.Filled.Hub else Icons.Outlined.Hub
        JarvisTab.TERMINAL -> if (selected) Icons.Filled.Terminal else Icons.Outlined.Terminal
        JarvisTab.ENGINE -> if (selected) Icons.Filled.Tune else Icons.Outlined.Tune
    }
    Icon(imageVector = icon, contentDescription = tabLabel(tab))
}

@Composable
private fun tabLabel(tab: JarvisTab): String = when (tab) {
    JarvisTab.HUD -> stringResource(R.string.tab_console)
    JarvisTab.AUTOMATE -> stringResource(R.string.tab_automate)
    JarvisTab.TERMINAL -> stringResource(R.string.tab_terminal)
    JarvisTab.ENGINE -> stringResource(R.string.tab_engine)
}
