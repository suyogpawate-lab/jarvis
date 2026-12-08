package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.ChatMessage
import com.example.model.JarvisAiProvider
import com.example.model.JarvisThemeId
import com.example.model.PendingApproval
import com.example.model.SttEngine
import com.example.model.TtsProvider
import com.example.ui.components.JarvisPresenceStage
import com.example.ui.theme.AlertCrimson
import com.example.ui.theme.CarbonElevated
import com.example.ui.theme.CarbonSurface
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.StatusCyan
import com.example.ui.theme.StatusOnline
import com.example.ui.theme.StatusWarn
import com.example.viewmodel.JarvisUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val QUICK_COMMANDS = listOf(
    "diagnostics",
    "battery",
    "flashlight on",
    "set timer 2 minutes",
    "open youtube",
    "/theme",
    "/memory",
    "git status"
)

@Composable
fun HudConsoleScreen(
    uiState: JarvisUiState,
    hasMicPermission: Boolean,
    onRequestMicPermission: (afterGrantAction: () -> Unit) -> Unit,
    onSelectTheme: (JarvisThemeId) -> Unit,
    onToggleVoice: () -> Unit,
    onToggleWakeWord: (Boolean) -> Unit,
    onToggleBubble: () -> Unit,
    onInterruptTts: () -> Unit,
    onSendCommand: (String) -> Unit,
    onSpeakMessage: (String) -> Unit,
    onDecideApproval: (PendingApproval, Boolean) -> Unit,
    onSendWhatsAppReply: (pendingId: String, customReply: String?) -> Unit,
    onDismissWhatsAppReply: (String) -> Unit,
    onCancelScheduled: (String) -> Unit,
    onRefreshHealth: () -> Unit,
    onClearChat: () -> Unit,
    onDismissBanner: () -> Unit,
    onOpenEngineTab: () -> Unit,
    modifier: Modifier = Modifier
) {
    var inputText by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    val theme = uiState.settings.themeId

    LaunchedEffect(uiState.messages.size) {
        if (uiState.messages.isNotEmpty()) {
            listState.animateScrollToItem(uiState.messages.lastIndex)
        }
    }

    val handleVoiceClick = {
        if (hasMicPermission) {
            onToggleVoice()
        } else {
            onRequestMicPermission { onToggleVoice() }
        }
    }

    val handleWakeToggle = {
        val next = !uiState.wakeWordActive
        if (!next) {
            onToggleWakeWord(false)
        } else if (hasMicPermission) {
            onToggleWakeWord(true)
        } else {
            onRequestMicPermission { onToggleWakeWord(true) }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .padding(horizontal = 14.dp)
    ) {
        // Top Brand, Standalone/Termux Telemetry & Wake-Word Toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "JARVIS",
                    style = MaterialTheme.typography.headlineSmall.copy(
                        brush = Brush.horizontalGradient(listOf(theme.gradStart, theme.gradEnd))
                    )
                )
                val provider = uiState.settings.aiProvider
                val activeModel = when (provider) {
                    JarvisAiProvider.GROQ -> uiState.settings.groqModel.ifBlank { provider.defaultModel }
                    JarvisAiProvider.LOCAL -> uiState.settings.localModel.ifBlank { provider.defaultModel }
                    JarvisAiProvider.OMNIROUTE -> uiState.settings.omniRouteModel.ifBlank { provider.defaultModel }
                    JarvisAiProvider.CUSTOM -> uiState.settings.customModel.ifBlank { "custom" }
                }
                val providerReady = when (provider) {
                    JarvisAiProvider.GROQ -> uiState.health.groqKeyCount > 0
                    JarvisAiProvider.LOCAL -> uiState.health.localAiOnline
                    JarvisAiProvider.OMNIROUTE -> uiState.health.omniRouteOnline
                    JarvisAiProvider.CUSTOM -> uiState.settings.customBaseUrl.isNotBlank() && uiState.settings.customModel.isNotBlank()
                }
                val statusColor = when {
                    providerReady -> StatusOnline
                    else -> StatusCyan
                }
                val statusLabel = when {
                    provider == JarvisAiProvider.GROQ && uiState.health.groqKeyCount > 0 ->
                        "GROQ (${uiState.health.groqKeyCount} KEYS) · ${activeModel.substringAfterLast('/')} · CODE→TERMUX"
                    provider == JarvisAiProvider.GROQ ->
                        "GROQ · ADD API KEY IN ENGINE"
                    provider == JarvisAiProvider.CUSTOM ->
                        "${uiState.settings.customProviderName.uppercase()} · ${activeModel.substringAfterLast('/')} · CODE→TERMUX"
                    else ->
                        "${provider.envKey.uppercase()} · ${activeModel.substringAfterLast('/')} · CODE→TERMUX"
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 2.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                // One-tap Floating AssistiveTouch-Style JARVIS Bubble Toggle
                Surface(
                    onClick = onToggleBubble,
                    shape = RoundedCornerShape(999.dp),
                    color = if (uiState.isBubbleActive) theme.accent else CarbonSurface,
                    border = BorderStroke(1.dp, if (uiState.isBubbleActive) theme.accent else theme.edge),
                    modifier = Modifier.testTag("jarvis_bubble_toggle")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PictureInPictureAlt,
                            contentDescription = "Toggle floating JARVIS bubble over other apps",
                            tint = if (uiState.isBubbleActive) theme.onAccent else theme.accent,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (uiState.isBubbleActive) "BUBBLE ON" else "BUBBLE",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (uiState.isBubbleActive) theme.onAccent else InkPrimary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // One-tap Hands-Free "Hey Jarvis" Wake-Word Toggle Pill
                Surface(
                    onClick = handleWakeToggle,
                    shape = RoundedCornerShape(999.dp),
                    color = if (uiState.wakeWordActive) theme.accent else CarbonSurface,
                    border = BorderStroke(1.dp, if (uiState.wakeWordActive) theme.accent else theme.edge),
                    modifier = Modifier.testTag("hud_wakeword_toggle")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Hearing,
                            contentDescription = "Toggle Hey Jarvis wake word",
                            tint = if (uiState.wakeWordActive) theme.onAccent else theme.accent,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (uiState.wakeWordActive) "WAKE ON" else "WAKE",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (uiState.wakeWordActive) theme.onAccent else InkPrimary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                IconButton(
                    onClick = onRefreshHealth,
                    modifier = Modifier.testTag("hud_refresh_health_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = stringResource(R.string.action_refresh_health),
                        tint = InkSecondary
                    )
                }
                IconButton(
                    onClick = onClearChat,
                    modifier = Modifier.testTag("hud_clear_chat_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteSweep,
                        contentDescription = stringResource(R.string.action_clear_chat),
                        tint = InkSecondary
                    )
                }
            }
        }

        // All 17 jarvis_ui.py Visual Styles Ribbon
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            contentPadding = PaddingValues(bottom = 10.dp)
        ) {
            items(JarvisThemeId.entries) { candidate ->
                val selected = candidate == theme
                Surface(
                    onClick = { onSelectTheme(candidate) },
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) candidate.accent else CarbonSurface,
                    border = BorderStroke(
                        1.dp,
                        if (selected) candidate.accent else candidate.edge
                    ),
                    modifier = Modifier.testTag("theme_chip_${candidate.wireName}")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (selected) candidate.onAccent else candidate.accent)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = candidate.displayName,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) candidate.onAccent else InkSecondary,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }
        }

        // Diagnostic / Status Banner
        AnimatedVisibility(visible = uiState.statusBanner != null) {
            uiState.statusBanner?.let { banner ->
                Surface(
                    color = AlertCrimson.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, AlertCrimson.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = banner,
                            style = MaterialTheme.typography.bodySmall,
                            color = InkPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = onDismissBanner,
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Dismiss message",
                                tint = InkSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }

        // Hero Holographic Presence Stage (all 17 visual geometries!)
        JarvisPresenceStage(
            themeId = theme,
            presenceState = uiState.presenceState,
            audioLevel = uiState.liveAudioLevel,
            isListening = uiState.isListening,
            isSpeaking = uiState.isSpeaking,
            wakeWordActive = uiState.wakeWordActive,
            inVoiceConversation = uiState.inVoiceConversation,
            conversationSecondsRemaining = uiState.conversationSecondsRemaining,
            sttLabel = when (uiState.settings.sttEngine) {
                SttEngine.ANDROID_LIVE -> "LIVE"
                SttEngine.GROQ_WHISPER -> "WHISPER"
                SttEngine.WHISTLE_NEEDLE -> "WHISTLE"
            },
            ttsLabel = when (uiState.settings.ttsProvider) {
                TtsProvider.EDGE_NEURAL -> "EDGE"
                TtsProvider.KITTEN -> "KITTEN"
                TtsProvider.KOKORO -> "KOKORO"
                TtsProvider.SHERPA -> "SHERPA"
                TtsProvider.PIPER -> "PIPER"
                TtsProvider.SAY -> "SAY"
                TtsProvider.PHONON -> "PHONON"
                TtsProvider.ANDROID_NEURAL -> "OFFLINE"
            },
            partialTranscript = uiState.partialTranscript,
            tokenUsageText = uiState.health.tokenUsageText,
            onOrbClick = handleVoiceClick,
            onInterruptClick = onInterruptTts
        )

        // Armed Scheduled Automations Strip
        AnimatedVisibility(visible = uiState.scheduledTasks.isNotEmpty()) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(top = 8.dp)
            ) {
                items(uiState.scheduledTasks, key = { it.id }) { task ->
                    Surface(
                        color = StatusCyan.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, StatusCyan.copy(alpha = 0.45f))
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
                        ) {
                            Icon(Icons.Filled.Alarm, contentDescription = null, tint = StatusCyan, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(task.label, style = MaterialTheme.typography.labelSmall, color = InkPrimary)
                            IconButton(
                                onClick = { onCancelScheduled(task.id) },
                                modifier = Modifier.size(26.dp)
                            ) {
                                Icon(Icons.Filled.Close, contentDescription = "Cancel scheduled task", tint = InkSecondary, modifier = Modifier.size(14.dp))
                            }
                        }
                    }
                }
            }
        }

        // Pending Approvals from jarvis_web.py (/api/decide)
        AnimatedVisibility(visible = uiState.pendingApprovals.isNotEmpty()) {
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(top = 8.dp)
            ) {
                uiState.pendingApprovals.forEach { approval ->
                    PendingApprovalCard(
                        approval = approval,
                        onApprove = { onDecideApproval(approval, true) },
                        onDeny = { onDecideApproval(approval, false) }
                    )
                }
            }
        }

        // Proactive WhatsApp Consent / Missing-Context / User-Required Input Card
        AnimatedVisibility(visible = uiState.whatsAppPendingReplies.isNotEmpty()) {
            val topPending = uiState.whatsAppPendingReplies.firstOrNull()
            if (topPending != null) {
                Column(modifier = Modifier.padding(top = 8.dp)) {
                    PendingWhatsAppCard(
                        theme = theme,
                        item = topPending,
                        onSendReply = { custom -> onSendWhatsAppReply(topPending.id, custom) },
                        onDismiss = { onDismissWhatsAppReply(topPending.id) }
                    )
                }
            }
        }

        // Conversation Stream
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(top = 10.dp)
        ) {
            if (uiState.messages.isEmpty()) {
                EmptyHudState(
                    theme = theme,
                    onOpenEngineTab = onOpenEngineTab
                )
            } else {
                LazyColumn(
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 8.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(uiState.messages, key = { it.id }) { msg ->
                        ChatBubble(
                            message = msg,
                            theme = theme,
                            onSpeak = { onSpeakMessage(msg.text) }
                        )
                    }
                }
            }
        }

        // Quick Standalone Intent & Coding Command Chips
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(vertical = 6.dp)
        ) {
            items(QUICK_COMMANDS) { cmd ->
                Surface(
                    onClick = { onSendCommand(cmd) },
                    shape = RoundedCornerShape(8.dp),
                    color = CarbonSurface,
                    border = BorderStroke(1.dp, theme.edge.copy(alpha = 0.8f)),
                    modifier = Modifier.testTag("quick_cmd_$cmd")
                ) {
                    Text(
                        text = cmd,
                        style = MaterialTheme.typography.labelSmall,
                        color = theme.replyText,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }

        // Command Input Dock
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                onClick = handleVoiceClick,
                shape = RoundedCornerShape(14.dp),
                color = if (uiState.isListening) AlertCrimson else CarbonElevated,
                border = BorderStroke(
                    1.dp,
                    if (uiState.isListening) AlertCrimson else theme.accent.copy(alpha = 0.55f)
                ),
                modifier = Modifier
                    .size(50.dp)
                    .testTag("dock_voice_button")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (uiState.isListening) Icons.Filled.Stop else Icons.Filled.Mic,
                        contentDescription = stringResource(
                            if (uiState.isListening) R.string.action_voice_stop else R.string.action_voice_start
                        ),
                        tint = if (uiState.isListening) InkPrimary else theme.accent
                    )
                }
            }

            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                placeholder = {
                    Text(
                        text = stringResource(R.string.prompt_placeholder),
                        style = MaterialTheme.typography.bodyMedium,
                        color = InkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = InkPrimary),
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = CarbonSurface,
                    unfocusedContainerColor = CarbonSurface,
                    focusedBorderColor = theme.accent,
                    unfocusedBorderColor = theme.edge,
                    cursorColor = theme.accent
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = {
                        if (inputText.isNotBlank()) {
                            onSendCommand(inputText)
                            inputText = ""
                        }
                    }
                ),
                modifier = Modifier
                    .weight(1f)
                    .testTag("command_input_field")
            )

            Surface(
                onClick = {
                    if (inputText.isNotBlank()) {
                        onSendCommand(inputText)
                        inputText = ""
                    }
                },
                shape = RoundedCornerShape(14.dp),
                color = theme.accent,
                modifier = Modifier
                    .size(50.dp)
                    .testTag("send_command_button")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = stringResource(R.string.action_send),
                        tint = theme.onAccent
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatBubble(
    message: ChatMessage,
    theme: JarvisThemeId,
    onSpeak: () -> Unit
) {
    val isUser = message.role == "user"
    val isSystem = message.role == "system"
    val timeText = SimpleDateFormat("HH:mm", Locale.US).format(Date(message.timestampMs))

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = when {
            isUser -> theme.edge.copy(alpha = 0.55f)
            isSystem -> AlertCrimson.copy(alpha = 0.12f)
            else -> CarbonSurface
        },
        border = BorderStroke(
            1.dp,
            when {
                isUser -> theme.accent.copy(alpha = 0.45f)
                isSystem -> AlertCrimson.copy(alpha = 0.35f)
                else -> theme.edge
            }
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = when {
                            isUser -> "YOU"
                            isSystem -> "DIAGNOSTIC"
                            else -> "JARVIS"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = when {
                            isUser -> theme.gradStart
                            isSystem -> AlertCrimson
                            else -> theme.accent
                        },
                        fontWeight = FontWeight.Bold
                    )
                    if (message.transport.isNotBlank()) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = buildString {
                                append(message.transport)
                                message.latencyMs?.let { append(" · ${it}ms") }
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = InkSecondary
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = timeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = InkSecondary
                    )
                    if (!isUser) {
                        IconButton(
                            onClick = onSpeak,
                            modifier = Modifier
                                .size(32.dp)
                                .testTag("speak_reply_${message.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.VolumeUp,
                                contentDescription = "Speak reply with JARVIS TTS",
                                tint = theme.accent,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(4.dp))
            Text(
                text = message.text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (isUser) InkPrimary else theme.replyText
            )
        }
    }
}

@Composable
private fun PendingApprovalCard(
    approval: PendingApproval,
    onApprove: () -> Unit,
    onDeny: () -> Unit
) {
    Surface(
        color = StatusWarn.copy(alpha = 0.12f),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, StatusWarn.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = "APPROVAL REQUIRED · ${approval.kind.uppercase()} [${approval.code}]",
                style = MaterialTheme.typography.labelMedium,
                color = StatusWarn,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(4.dp))
            Text(text = approval.summary, style = MaterialTheme.typography.bodySmall, color = InkPrimary)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onApprove,
                    colors = ButtonDefaults.buttonColors(containerColor = StatusOnline, contentColor = ObsidianBg),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("approve_${approval.code}")
                ) {
                    Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.action_approve), style = MaterialTheme.typography.labelMedium)
                }
                OutlinedButton(
                    onClick = onDeny,
                    border = BorderStroke(1.dp, AlertCrimson),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("deny_${approval.code}")
                ) {
                    Icon(Icons.Filled.Close, contentDescription = null, tint = AlertCrimson, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.action_deny), style = MaterialTheme.typography.labelMedium, color = AlertCrimson)
                }
            }
        }
    }
}

@Composable
private fun EmptyHudState(
    theme: JarvisThemeId,
    onOpenEngineTab: () -> Unit
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = CarbonSurface,
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(1.dp, theme.edge),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    imageVector = Icons.Outlined.AutoAwesome,
                    contentDescription = null,
                    tint = theme.accent,
                    modifier = Modifier.size(30.dp)
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "JARVIS Standalone Core",
                    style = MaterialTheme.typography.titleMedium,
                    color = InkPrimary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Native voice engines, hands-free \"Hey Jarvis\" wake word, floating assistant bubble, Android intents and coding assistance run in the app. Coding requests use your selected AI provider; shell commands are not executed by the app.",
                    style = MaterialTheme.typography.bodySmall,
                    color = InkSecondary
                )
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onOpenEngineTab,
                    border = BorderStroke(1.dp, theme.accent),
                    modifier = Modifier.testTag("open_engine_setup_button")
                ) {
                    Text(
                        text = "AI Provider, Voice & Coding Engine",
                        style = MaterialTheme.typography.labelMedium,
                        color = theme.accent
                    )
                }
            }
        }
    }
}
