package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.integrations.AppConnectorId
import com.example.model.JarvisThemeId
import com.example.ui.theme.AlertCrimson
import com.example.ui.theme.CarbonElevated
import com.example.ui.theme.CarbonHighest
import com.example.ui.theme.CarbonSurface
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.StatusOnline
import com.example.ui.theme.StatusWarn
import com.example.viewmodel.JarvisUiState
import com.example.whatsapp.PendingWhatsAppReply
import com.example.whatsapp.WhatsAppAutoReplyConfig
import com.example.whatsapp.WhatsAppMessageStyle
import com.example.whatsapp.WhatsAppTransportMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class AutomateSection(val label: String) {
    WHATSAPP("WhatsApp"),
    LOCAL_RAG("Local RAG"),
    CONNECTORS("Connectors")
}

@Composable
fun AutomateHubScreen(
    uiState: JarvisUiState,
    hasNotificationAccess: Boolean,
    onOpenNotificationAccessSettings: () -> Unit,
    onUpdateWhatsAppConfig: ((WhatsAppAutoReplyConfig) -> WhatsAppAutoReplyConfig) -> Unit,
    onSaveBaileysConfig: (bridgeUrl: String, authToken: String) -> Unit,
    onConnectBaileysBridge: () -> Unit,
    onDisconnectBaileysBridge: () -> Unit,
    onRequestBaileysPairingCode: (phoneNumber: String) -> Unit,
    onSyncBaileysGroups: () -> Unit,
    onAddSelectedGroup: (String) -> Unit,
    onRemoveSelectedGroup: (String) -> Unit,
    onApproveWhatsAppReply: (pendingId: String, customReply: String?) -> Unit,
    onDismissWhatsAppReply: (String) -> Unit,
    onClearWhatsAppActivity: () -> Unit,
    onPickRagDocument: () -> Unit,
    onAddRagNote: (String, String) -> Unit,
    onDeleteRagDocument: (Long) -> Unit,
    onSearchRag: (String) -> Unit,
    onSaveConnectorToken: (AppConnectorId, String) -> Unit,
    onSaveGmailCredentials: (email: String, appPasswordOrToken: String) -> Unit,
    onDisconnectConnector: (AppConnectorId) -> Unit,
    onTestConnector: (AppConnectorId) -> Unit,
    modifier: Modifier = Modifier
) {
    val theme = uiState.settings.themeId
    var selectedSection by rememberSaveable { mutableStateOf(AutomateSection.WHATSAPP) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBg),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .padding(horizontal = 16.dp)
        ) {
            Spacer(modifier = Modifier.height(12.dp))
            AutomateHeader(
                theme = theme,
                waEnabled = uiState.whatsAppConfig.enabled && (hasNotificationAccess || uiState.baileysStatus.connected),
                ragDocsCount = uiState.ragDocuments.size,
                connectedCount = uiState.connectedConnectors.size
            )
            Spacer(modifier = Modifier.height(12.dp))

            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("automate_section_tabs")
            ) {
                AutomateSection.entries.forEachIndexed { idx, section ->
                    val selected = selectedSection == section
                    val pendingBadge = if (section == AutomateSection.WHATSAPP && uiState.whatsAppPendingReplies.isNotEmpty()) {
                        " (${uiState.whatsAppPendingReplies.size})"
                    } else {
                        ""
                    }
                    SegmentedButton(
                        selected = selected,
                        onClick = { selectedSection = section },
                        shape = SegmentedButtonDefaults.itemShape(
                            index = idx,
                            count = AutomateSection.entries.size
                        ),
                        colors = SegmentedButtonDefaults.colors(
                            activeContainerColor = theme.accent,
                            activeContentColor = theme.onAccent,
                            inactiveContainerColor = CarbonSurface,
                            inactiveContentColor = InkSecondary,
                            activeBorderColor = theme.accent,
                            inactiveBorderColor = theme.edge
                        ),
                        icon = {
                            val icon = when (section) {
                                AutomateSection.WHATSAPP -> Icons.Outlined.Forum
                                AutomateSection.LOCAL_RAG -> Icons.Outlined.AutoStories
                                AutomateSection.CONNECTORS -> Icons.Outlined.Hub
                            }
                            Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                        modifier = Modifier.testTag("automate_tab_${section.name.lowercase()}")
                    ) {
                        Text(
                            text = "${section.label}$pendingBadge",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (selectedSection) {
                    AutomateSection.WHATSAPP -> {
                        item(key = "wa_panel") {
                            WhatsAppAutoReplySection(
                                theme = theme,
                                uiState = uiState,
                                hasNotificationAccess = hasNotificationAccess,
                                onOpenNotificationAccessSettings = onOpenNotificationAccessSettings,
                                onUpdateConfig = onUpdateWhatsAppConfig,
                                onSaveBaileysConfig = onSaveBaileysConfig,
                                onConnectBaileysBridge = onConnectBaileysBridge,
                                onDisconnectBaileysBridge = onDisconnectBaileysBridge,
                                onRequestBaileysPairingCode = onRequestBaileysPairingCode,
                                onSyncBaileysGroups = onSyncBaileysGroups,
                                onAddSelectedGroup = onAddSelectedGroup,
                                onRemoveSelectedGroup = onRemoveSelectedGroup,
                                onApproveReply = onApproveWhatsAppReply,
                                onDismissReply = onDismissWhatsAppReply,
                                onClearActivity = onClearWhatsAppActivity
                            )
                        }
                    }

                    AutomateSection.LOCAL_RAG -> {
                        item(key = "rag_panel") {
                            LocalRagSection(
                                theme = theme,
                                uiState = uiState,
                                onPickDocument = onPickRagDocument,
                                onAddNote = onAddRagNote,
                                onDeleteDocument = onDeleteRagDocument,
                                onSearch = onSearchRag
                            )
                        }
                    }

                    AutomateSection.CONNECTORS -> {
                        item(key = "connectors_panel") {
                            AppConnectorsSection(
                                theme = theme,
                                uiState = uiState,
                                onSaveToken = onSaveConnectorToken,
                                onSaveGmailCredentials = onSaveGmailCredentials,
                                onDisconnect = onDisconnectConnector,
                                onTestConnector = onTestConnector
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AutomateHeader(
    theme: JarvisThemeId,
    waEnabled: Boolean,
    ragDocsCount: Int,
    connectedCount: Int
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "AUTOMATE HUB",
                style = MaterialTheme.typography.titleMedium,
                color = InkPrimary,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "WhatsApp Auto-Reply · Local RAG · Official Connectors (no Termux)",
                style = MaterialTheme.typography.bodySmall,
                color = InkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = CarbonElevated,
            border = BorderStroke(1.dp, theme.edge)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (waEnabled) StatusOnline else InkMuted)
                )
                Text(
                    text = "${ragDocsCount}d · ${connectedCount}c",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkPrimary
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WhatsAppAutoReplySection(
    theme: JarvisThemeId,
    uiState: JarvisUiState,
    hasNotificationAccess: Boolean,
    onOpenNotificationAccessSettings: () -> Unit,
    onUpdateConfig: ((WhatsAppAutoReplyConfig) -> WhatsAppAutoReplyConfig) -> Unit,
    onSaveBaileysConfig: (bridgeUrl: String, authToken: String) -> Unit,
    onConnectBaileysBridge: () -> Unit,
    onDisconnectBaileysBridge: () -> Unit,
    onRequestBaileysPairingCode: (phoneNumber: String) -> Unit,
    onSyncBaileysGroups: () -> Unit,
    onAddSelectedGroup: (String) -> Unit,
    onRemoveSelectedGroup: (String) -> Unit,
    onApproveReply: (pendingId: String, customReply: String?) -> Unit,
    onDismissReply: (String) -> Unit,
    onClearActivity: () -> Unit
) {
    val cfg = uiState.whatsAppConfig
    val baileys = uiState.baileysStatus
    var groupInput by remember { mutableStateOf("") }
    var ownerNameInput by remember(cfg.ownerName) { mutableStateOf(cfg.ownerName) }
    var styleExamplesInput by remember(cfg.styleExamples) { mutableStateOf(cfg.styleExamples) }
    var bridgeUrlInput by remember(cfg.baileysBridgeUrl) { mutableStateOf(cfg.baileysBridgeUrl) }
    var bridgeTokenInput by remember { mutableStateOf("") }
    var showBridgeToken by remember { mutableStateOf(false) }
    var phonePairInput by remember { mutableStateOf("") }
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.US) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 0. Transport Mode Card (On-Device Direct / Direct Baileys Bridge / Dual — all Zero Termux)
        AutomateCard(theme = theme) {
            Text(
                text = "WhatsApp Transport Engine (Zero Termux)",
                style = MaterialTheme.typography.titleSmall,
                color = theme.accent
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = cfg.transportMode.summary,
                style = MaterialTheme.typography.bodySmall,
                color = InkSecondary
            )
            Spacer(modifier = Modifier.height(10.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                WhatsAppTransportMode.entries.forEach { mode ->
                    val selected = cfg.transportMode == mode
                    FilterChip(
                        selected = selected,
                        onClick = { onUpdateConfig { it.copy(transportMode = mode) } },
                        label = { Text(mode.displayName) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = theme.accent,
                            selectedLabelColor = theme.onAccent,
                            containerColor = CarbonHighest,
                            labelColor = InkSecondary
                        ),
                        modifier = Modifier.testTag("wa_transport_${mode.key}")
                    )
                }
            }
        }

        // 1A. Embedded / direct Baileys status and pairing
        AutomateCard(
                theme = theme,
                borderColor = if (baileys.connected) StatusOnline.copy(alpha = 0.65f) else theme.edge
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = if (baileys.connected) Icons.Outlined.CloudDone else Icons.Outlined.CloudOff,
                            contentDescription = null,
                            tint = if (baileys.connected) StatusOnline else StatusWarn
                        )
                        Column {
                            Text(
                                text = if (cfg.transportMode == WhatsAppTransportMode.AUTO_NATIVE) "Embedded Baileys" else "Direct Baileys Bridge",
                                style = MaterialTheme.typography.titleSmall,
                                color = InkPrimary
                            )
                            Text(
                                text = baileys.statusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (baileys.connected) StatusOnline else InkSecondary
                            )
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = when {
                            baileys.connected -> StatusOnline.copy(alpha = 0.16f)
                            baileys.serviceRunning -> StatusWarn.copy(alpha = 0.16f)
                            else -> CarbonHighest
                        }
                    ) {
                        Text(
                            text = when {
                                baileys.connected -> "LINKED"
                                baileys.serviceRunning -> "CONNECTING"
                                else -> "OFFLINE"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = when {
                                baileys.connected -> StatusOnline
                                baileys.serviceRunning -> StatusWarn
                                else -> InkMuted
                            },
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }

                if (baileys.pairingCode.isNotBlank() && !baileys.connected) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = CarbonHighest,
                        border = BorderStroke(1.dp, theme.accent)
                    ) {
                        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(
                                text = "WhatsApp Linked Devices Pairing Code",
                                style = MaterialTheme.typography.labelSmall,
                                color = InkSecondary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = baileys.pairingCode,
                                style = MaterialTheme.typography.headlineSmall,
                                color = theme.accent,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Open WhatsApp → Settings → Linked Devices → Link a Device → Link with phone number instead.",
                                style = MaterialTheme.typography.labelSmall,
                                color = InkSecondary
                            )
                        }
                    }
                }

                if (cfg.transportMode != WhatsAppTransportMode.AUTO_NATIVE) {
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                    value = bridgeUrlInput,
                    onValueChange = { bridgeUrlInput = it },
                    label = { Text("Baileys Bridge URL (Cloud / VPS / LAN)", color = InkSecondary) },
                    placeholder = { Text("https://your-baileys-bridge.example.com", color = InkMuted) },
                    singleLine = true,
                    colors = automateTextFieldColors(theme),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("wa_baileys_url_input")
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = bridgeTokenInput,
                    onValueChange = { bridgeTokenInput = it },
                    label = { Text("Optional Bridge Auth Token (encrypted)", color = InkSecondary) },
                    placeholder = { Text("Leave blank if bridge has no token", color = InkMuted) },
                    singleLine = true,
                    visualTransformation = if (showBridgeToken) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showBridgeToken = !showBridgeToken }) {
                            Icon(
                                imageVector = if (showBridgeToken) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = if (showBridgeToken) "Hide token" else "Show token",
                                tint = InkSecondary
                            )
                        }
                    },
                    colors = automateTextFieldColors(theme),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("wa_baileys_token_input")
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            if (cfg.transportMode != WhatsAppTransportMode.AUTO_NATIVE) {
                                onSaveBaileysConfig(bridgeUrlInput, bridgeTokenInput)
                                bridgeTokenInput = ""
                            }
                            onConnectBaileysBridge()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = theme.accent,
                            contentColor = theme.onAccent
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("wa_baileys_connect_button")
                    ) {
                        Icon(Icons.Outlined.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            when {
                                cfg.transportMode == WhatsAppTransportMode.AUTO_NATIVE && baileys.serviceRunning -> "Restart"
                                cfg.transportMode == WhatsAppTransportMode.AUTO_NATIVE -> "Start Embedded"
                                baileys.serviceRunning -> "Reconnect"
                                else -> "Save & Connect"
                            }
                        )
                    }
                    if (baileys.serviceRunning) {
                        OutlinedButton(
                            onClick = onDisconnectBaileysBridge,
                            border = BorderStroke(1.dp, AlertCrimson.copy(alpha = 0.65f)),
                            modifier = Modifier.testTag("wa_baileys_stop_button")
                        ) {
                            Text("Stop", color = AlertCrimson)
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            if (cfg.transportMode != WhatsAppTransportMode.AUTO_NATIVE && bridgeUrlInput.isNotBlank()) {
                                onSaveBaileysConfig(bridgeUrlInput, bridgeTokenInput)
                                bridgeTokenInput = ""
                            }
                            onSyncBaileysGroups()
                        },
                        border = BorderStroke(1.dp, theme.edge),
                        modifier = Modifier.testTag("wa_baileys_sync_groups_button")
                    ) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Sync Groups", tint = theme.accent, modifier = Modifier.size(16.dp))
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = theme.edge.copy(alpha = 0.5f))
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Pair WhatsApp without QR (8-Digit Code)",
                    style = MaterialTheme.typography.labelMedium,
                    color = InkPrimary
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = phonePairInput,
                        onValueChange = { phonePairInput = it },
                        placeholder = { Text("Phone with country code (e.g. 919876543210)", color = InkMuted) },
                        singleLine = true,
                        colors = automateTextFieldColors(theme),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("wa_baileys_phone_input")
                    )
                    OutlinedButton(
                        onClick = {
                            if (cfg.transportMode != WhatsAppTransportMode.AUTO_NATIVE && bridgeUrlInput.isNotBlank()) {
                                onSaveBaileysConfig(bridgeUrlInput, bridgeTokenInput)
                                bridgeTokenInput = ""
                            }
                            onRequestBaileysPairingCode(phonePairInput)
                        },
                        border = BorderStroke(1.dp, theme.accent),
                        modifier = Modifier.testTag("wa_baileys_pair_button")
                    ) {
                        Text("Get Code", color = theme.accent)
                    }
                }
        }

        // 1B. On-Device Notification Access Card (visible in AUTO_NATIVE or DUAL mode)
        if (cfg.transportMode != WhatsAppTransportMode.BAILEYS_BRIDGE) {
            AutomateCard(theme = theme) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = if (hasNotificationAccess) Icons.Outlined.NotificationsActive else Icons.Outlined.NotificationsOff,
                            contentDescription = null,
                            tint = if (hasNotificationAccess) StatusOnline else StatusWarn
                        )
                        Column {
                            Text(
                                text = if (hasNotificationAccess) {
                                    if (uiState.whatsAppListenerConnected) "On-Device Direct-Reply Active" else "Notification Access Granted"
                                } else {
                                    "Notification Access Required"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                color = InkPrimary
                            )
                            Text(
                                text = if (hasNotificationAccess) {
                                    "Automatic Android RemoteInput + WearableExtender replies for WhatsApp & WhatsApp Business (zero server, zero Termux)."
                                } else {
                                    "Grant Notification Access to JARVIS so incoming WhatsApp messages get automatic instant replies without opening WhatsApp."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = InkSecondary
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = onOpenNotificationAccessSettings,
                        border = BorderStroke(1.dp, if (hasNotificationAccess) theme.edge else StatusWarn),
                        modifier = Modifier.testTag("wa_notification_access_button")
                    ) {
                        Text(
                            text = if (hasNotificationAccess) "Settings" else "Grant",
                            color = if (hasNotificationAccess) theme.accent else StatusWarn
                        )
                    }
                }
            }
        }

        // 2. Routing & Master Toggles Card (Smart Automatic + Consent & Context Protection)
        AutomateCard(theme = theme) {
            Text(
                text = "Smart Automatic Reply Routing",
                style = MaterialTheme.typography.titleSmall,
                color = theme.accent
            )
            Text(
                text = "Routine chats reply automatically; messages needing your consent, missing context, or you personally always alert and ask you first.",
                style = MaterialTheme.typography.bodySmall,
                color = InkSecondary
            )
            Spacer(modifier = Modifier.height(8.dp))

            AutomateToggleRow(
                title = "Enable WhatsApp Auto-Reply",
                subtitle = "Master switch for hands-free automatic WhatsApp replies (cap: ${cfg.hourlyReplyCap}/hr)",
                checked = cfg.enabled,
                accent = theme.accent,
                onAccent = theme.onAccent,
                testTag = "wa_master_toggle",
                onCheckedChange = { enabled ->
                    onUpdateConfig { it.copy(enabled = enabled) }
                }
            )
            HorizontalDivider(color = theme.edge.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 8.dp))

            AutomateToggleRow(
                title = "DMs Automatic Auto-Reply",
                subtitle = "Auto-reply to routine 1-on-1 direct messages when JARVIS has full context",
                checked = cfg.dmAutoReplyEnabled,
                accent = theme.accent,
                onAccent = theme.onAccent,
                testTag = "wa_dm_toggle",
                onCheckedChange = { dmOn ->
                    onUpdateConfig { it.copy(dmAutoReplyEnabled = dmOn) }
                }
            )
            HorizontalDivider(color = theme.edge.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 8.dp))

            AutomateToggleRow(
                title = "Selected Groups Automatic Discussion",
                subtitle = "Automatically participate ONLY in allowlisted groups below; all other groups are ignored",
                checked = cfg.selectedGroupsEnabled,
                accent = theme.accent,
                onAccent = theme.onAccent,
                testTag = "wa_groups_toggle",
                onCheckedChange = { grpOn ->
                    onUpdateConfig { it.copy(selectedGroupsEnabled = grpOn) }
                }
            )
            HorizontalDivider(color = theme.edge.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 8.dp))

            AutomateToggleRow(
                title = "Ask Me on Consent, Missing Context & Personal Need",
                subtitle = "Recommended (ON). JARVIS alerts you and asks what to reply instead of guessing or making commitments without your approval",
                checked = cfg.askUserOnConsentAndNeed,
                accent = theme.accent,
                onAccent = theme.onAccent,
                testTag = "wa_consent_context_toggle",
                onCheckedChange = { askOn ->
                    onUpdateConfig { it.copy(askUserOnConsentAndNeed = askOn) }
                }
            )
            HorizontalDivider(color = theme.edge.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 8.dp))

            AutomateToggleRow(
                title = "Hold Sensitive / OTP / Money Messages",
                subtitle = "Never auto-reply to bank, UPI, OTP, password, or credential requests without your approval",
                checked = cfg.requireSensitiveReview,
                accent = theme.accent,
                onAccent = theme.onAccent,
                testTag = "wa_sensitive_review_toggle",
                onCheckedChange = { reviewOn ->
                    onUpdateConfig { it.copy(requireSensitiveReview = reviewOn) }
                }
            )
            HorizontalDivider(color = theme.edge.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 8.dp))

            AutomateToggleRow(
                title = "Confirm Group Replies Before Sending",
                subtitle = "Optional guard (OFF by default). Turn on to review every selected-group draft before sending",
                checked = cfg.confirmGroupBeforeSend,
                accent = theme.accent,
                onAccent = theme.onAccent,
                testTag = "wa_confirm_group_toggle",
                onCheckedChange = { confirmOn ->
                    onUpdateConfig { it.copy(confirmGroupBeforeSend = confirmOn) }
                }
            )
            HorizontalDivider(color = theme.edge.copy(alpha = 0.55f), modifier = Modifier.padding(vertical = 8.dp))

            AutomateToggleRow(
                title = "Ground Replies with Local RAG & Memories",
                subtitle = "Automatically search your on-device documents, notes, and JARVIS memories for accurate context",
                checked = cfg.useLocalRag,
                accent = theme.accent,
                onAccent = theme.onAccent,
                testTag = "wa_rag_toggle",
                onCheckedChange = { ragOn ->
                    onUpdateConfig { it.copy(useLocalRag = ragOn) }
                }
            )
        }

        // 3. Selected Groups Allowlist Manager
        AutomateCard(theme = theme) {
            Text(
                text = "Selected Groups Allowlist",
                style = MaterialTheme.typography.titleSmall,
                color = theme.accent
            )
            Text(
                text = "Only groups listed here can trigger JARVIS group discussion replies. Every other group is silently ignored.",
                style = MaterialTheme.typography.bodySmall,
                color = InkSecondary
            )
            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = groupInput,
                    onValueChange = { groupInput = it },
                    placeholder = { Text("Exact WhatsApp group name…", color = InkMuted) },
                    singleLine = true,
                    colors = automateTextFieldColors(theme),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("wa_group_name_input")
                )
                Button(
                    onClick = {
                        if (groupInput.isNotBlank()) {
                            onAddSelectedGroup(groupInput.trim())
                            groupInput = ""
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = theme.accent,
                        contentColor = theme.onAccent
                    ),
                    modifier = Modifier.testTag("wa_add_group_button")
                ) {
                    Icon(Icons.Filled.Add, contentDescription = "Add group", modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Add")
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            if (cfg.selectedGroups.isEmpty()) {
                Text(
                    text = "No groups selected yet — JARVIS will stay strictly DMs-only.",
                    style = MaterialTheme.typography.bodySmall,
                    color = InkMuted
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    cfg.selectedGroups.forEach { groupName ->
                        InputChip(
                            selected = true,
                            onClick = { onRemoveSelectedGroup(groupName) },
                            label = { Text(groupName) },
                            trailingIcon = {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = "Remove $groupName",
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            colors = InputChipDefaults.inputChipColors(
                                selectedContainerColor = theme.edge,
                                selectedLabelColor = theme.accent,
                                selectedTrailingIconColor = theme.accent
                            )
                        )
                    }
                }
            }

            val unselectedDiscovered = uiState.whatsAppDiscoveredGroups.filter { discovered ->
                cfg.selectedGroups.none { it.equals(discovered, ignoreCase = true) }
            }
            if (unselectedDiscovered.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Recently seen WhatsApp groups (tap to allow):",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkSecondary
                )
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    unselectedDiscovered.forEach { seen ->
                        FilterChip(
                            selected = false,
                            onClick = { onAddSelectedGroup(seen) },
                            label = { Text("+ $seen") },
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = CarbonHighest,
                                labelColor = InkPrimary
                            )
                        )
                    }
                }
            }
        }

        // 4. WhatsApp Messages Waiting for Your Consent / Context / Reply
        if (uiState.whatsAppPendingReplies.isNotEmpty()) {
            AutomateCard(theme = theme, borderColor = StatusWarn) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Outlined.Shield, contentDescription = null, tint = StatusWarn)
                    Text(
                        text = "Needs Your Input (${uiState.whatsAppPendingReplies.size})",
                        style = MaterialTheme.typography.titleSmall,
                        color = StatusWarn
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    uiState.whatsAppPendingReplies.forEach { pending ->
                        PendingWhatsAppCard(
                            theme = theme,
                            item = pending,
                            onSendReply = { custom -> onApproveReply(pending.id, custom) },
                            onDismiss = { onDismissReply(pending.id) }
                        )
                    }
                }
            }
        }

        // 5. Message Style Profile (Exact 5 profiles from style_profile.py)
        AutomateCard(theme = theme) {
            Text(
                text = "Reply Style & Persona",
                style = MaterialTheme.typography.titleSmall,
                color = theme.accent
            )
            Text(
                text = "Contextual formality override automatically switches to formal respectful tone for teachers, employers, or serious topics.",
                style = MaterialTheme.typography.bodySmall,
                color = InkSecondary
            )
            Spacer(modifier = Modifier.height(10.dp))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                WhatsAppMessageStyle.entries.forEach { style ->
                    val selected = cfg.messageStyle == style
                    FilterChip(
                        selected = selected,
                        onClick = { onUpdateConfig { it.copy(messageStyle = style) } },
                        label = { Text(style.displayName) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = theme.accent,
                            selectedLabelColor = theme.onAccent,
                            containerColor = CarbonHighest,
                            labelColor = InkSecondary
                        ),
                        modifier = Modifier.testTag("wa_style_${style.key}")
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            OutlinedTextField(
                value = ownerNameInput,
                onValueChange = { ownerNameInput = it },
                label = { Text("Your Display Name (for replies)", color = InkSecondary) },
                singleLine = true,
                colors = automateTextFieldColors(theme),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = styleExamplesInput,
                onValueChange = { styleExamplesInput = it },
                label = { Text("Optional style examples (how you usually text)", color = InkSecondary) },
                minLines = 2,
                maxLines = 3,
                colors = automateTextFieldColors(theme),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(8.dp))
            Button(
                onClick = {
                    onUpdateConfig {
                        it.copy(
                            ownerName = ownerNameInput.trim().ifBlank { "JARVIS" },
                            styleExamples = styleExamplesInput.trim()
                        )
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = theme.accent,
                    contentColor = theme.onAccent
                ),
                modifier = Modifier.testTag("wa_save_persona_button")
            ) {
                Text("Save Persona")
            }
        }

        // 6. Recent Activity Log
        AutomateCard(theme = theme) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Recent WhatsApp Activity",
                    style = MaterialTheme.typography.titleSmall,
                    color = theme.accent
                )
                if (uiState.whatsAppActivity.isNotEmpty()) {
                    TextButton(onClick = onClearActivity) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = "Clear activity", modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Clear")
                    }
                }
            }

            if (uiState.whatsAppActivity.isEmpty()) {
                Text(
                    text = "No WhatsApp auto-reply events yet. Once enabled with Notification Access, DM and selected-group decisions will appear here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = InkMuted
                )
            } else {
                Spacer(modifier = Modifier.height(6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    uiState.whatsAppActivity.take(15).forEach { entry ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = CarbonHighest,
                            border = BorderStroke(1.dp, theme.edge.copy(alpha = 0.5f))
                        ) {
                            Column(modifier = Modifier.fillMaxWidth().padding(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = if (entry.isGroup) "[GRP] ${entry.chatTitle} · ${entry.senderName}" else "[DM] ${entry.chatTitle}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = InkPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = "${entry.status} · ${timeFmt.format(Date(entry.timestampMs))}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = when {
                                            entry.status.startsWith("REPLIED") -> StatusOnline
                                            entry.status.startsWith("PENDING") -> StatusWarn
                                            entry.status.startsWith("ERROR") -> AlertCrimson
                                            else -> InkMuted
                                        }
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "In: ${entry.incomingText}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = InkSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "JARVIS: ${entry.replyText}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = theme.replyText,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PendingWhatsAppCard(
    theme: JarvisThemeId,
    item: PendingWhatsAppReply,
    onSendReply: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var replyDraft by remember(item.id, item.draftReply) { mutableStateOf(item.draftReply) }
    val badgeColor = when (item.category) {
        com.example.whatsapp.WhatsAppReviewCategory.SENSITIVE -> AlertCrimson
        com.example.whatsapp.WhatsAppReviewCategory.USER_REQUIRED -> StatusWarn
        com.example.whatsapp.WhatsAppReviewCategory.CONSENT_NEEDED -> StatusWarn
        com.example.whatsapp.WhatsAppReviewCategory.MISSING_CONTEXT -> theme.accent
        com.example.whatsapp.WhatsAppReviewCategory.GROUP_CONFIRM -> theme.accent
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = CarbonHighest,
        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.65f))
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (item.isGroup) "${item.chatTitle} · ${item.senderName}" else item.chatTitle,
                    style = MaterialTheme.typography.labelLarge,
                    color = InkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = badgeColor.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = item.category.badge,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = item.questionForUser.ifBlank { item.reason },
                style = MaterialTheme.typography.bodySmall,
                color = theme.replyText
            )

            if (item.contextPreview.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = CarbonElevated
                ) {
                    Text(
                        text = "Prior context:\n${item.contextPreview}",
                        style = MaterialTheme.typography.labelSmall,
                        color = InkMuted,
                        modifier = Modifier.fillMaxWidth().padding(8.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "${item.senderName}: \"${item.incomingText}\"",
                style = MaterialTheme.typography.bodySmall,
                color = InkPrimary
            )

            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = replyDraft,
                onValueChange = { replyDraft = it },
                label = { Text("What should JARVIS reply?", color = InkSecondary) },
                placeholder = { Text("Type your reply or edit JARVIS's suggestion…", color = InkMuted) },
                minLines = 1,
                maxLines = 3,
                colors = automateTextFieldColors(theme),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("wa_reply_input_${item.id}")
            )

            Spacer(modifier = Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onSendReply(replyDraft.trim()) },
                    enabled = replyDraft.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = StatusOnline,
                        contentColor = ObsidianBg
                    ),
                    modifier = Modifier.testTag("wa_approve_${item.id}")
                ) {
                    Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Send Reply")
                }
                OutlinedButton(
                    onClick = onDismiss,
                    border = BorderStroke(1.dp, theme.edge),
                    modifier = Modifier.testTag("wa_skip_${item.id}")
                ) {
                    Text("I'll Handle It", color = InkSecondary)
                }
            }
        }
    }
}

@Composable
internal fun AutomateCard(
    theme: JarvisThemeId,
    borderColor: androidx.compose.ui.graphics.Color = theme.edge,
    content: @Composable () -> Unit
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = CarbonSurface),
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            content()
        }
    }
}

@Composable
internal fun AutomateToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    accent: androidx.compose.ui.graphics.Color,
    onAccent: androidx.compose.ui.graphics.Color,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, color = InkPrimary, fontWeight = FontWeight.Medium)
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = InkSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = onAccent,
                checkedTrackColor = accent,
                uncheckedThumbColor = InkSecondary,
                uncheckedTrackColor = CarbonHighest
            ),
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
internal fun automateTextFieldColors(theme: JarvisThemeId) = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = theme.accent,
    unfocusedBorderColor = theme.edge,
    focusedTextColor = InkPrimary,
    unfocusedTextColor = InkPrimary,
    cursorColor = theme.accent,
    focusedContainerColor = CarbonElevated,
    unfocusedContainerColor = CarbonElevated
)
