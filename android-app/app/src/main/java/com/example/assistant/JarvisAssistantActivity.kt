package com.example.assistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.ScreenSearchDesktop
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.MainActivity
import com.example.model.ChatMessage
import com.example.model.JarvisPresenceState
import com.example.overlay.MiniJarvisDustOrb
import com.example.ui.theme.AlertCrimson
import com.example.ui.theme.CarbonElevated
import com.example.ui.theme.CarbonSurface
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.JarvisTheme
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.StatusOnline

/**
 * Translucent Google Assistant-style global overlay activity summoned over any app
 * via long-press Power/Home, corner swipe, Quick Settings Tile, or `ACTION_ASSIST`.
 */
class JarvisAssistantActivity : ComponentActivity() {

    private var autoStartVoiceFlag = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        autoStartVoiceFlag = intent?.getBooleanExtra(EXTRA_AUTO_VOICE, true) ?: true

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )

        setContent {
            val vm: JarvisAssistantViewModel = viewModel()
            val uiState by vm.uiState.collectAsStateWithLifecycle()

            var hasMic by remember {
                mutableStateOf(
                    ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED
                )
            }

            val micLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission()
            ) { granted ->
                hasMic = granted
                if (granted) vm.startConversationWindow()
            }

            LaunchedEffect(autoStartVoiceFlag) {
                if (autoStartVoiceFlag && hasMic) {
                    vm.startConversationWindow()
                }
            }

            JarvisTheme(themeId = uiState.settings.themeId) {
                GlobalAssistantOverlaySheet(
                    uiState = uiState,
                    onDismiss = {
                        vm.stopVoiceSession()
                        GlobalAssistantBus.clearScreenContext()
                        finish()
                    },
                    onOpenFullApp = {
                        vm.stopVoiceSession()
                        val mainIntent = Intent(this, MainActivity::class.java).apply {
                            addFlags(
                                Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                    Intent.FLAG_ACTIVITY_CLEAR_TOP
                            )
                        }
                        startActivity(mainIntent)
                        finish()
                    },
                    onToggleVoice = {
                        if (hasMic) {
                            vm.toggleVoice()
                        } else {
                            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    onInterruptSpeech = vm::interruptSpeech,
                    onToggleScreenContext = vm::toggleIncludeScreenContext,
                    onSendCommand = { cmd -> vm.sendCommand(cmd, fromVoice = false) }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        autoStartVoiceFlag = intent.getBooleanExtra(EXTRA_AUTO_VOICE, true)
    }

    companion object {
        const val EXTRA_AUTO_VOICE = "extra_auto_voice"
    }
}

@Composable
private fun GlobalAssistantOverlaySheet(
    uiState: GlobalAssistantUiState,
    onDismiss: () -> Unit,
    onOpenFullApp: () -> Unit,
    onToggleVoice: () -> Unit,
    onInterruptSpeech: () -> Unit,
    onToggleScreenContext: () -> Unit,
    onSendCommand: (String) -> Unit
) {
    val theme = uiState.settings.themeId
    var draft by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(uiState.messages.size) {
        if (uiState.messages.isNotEmpty()) {
            listState.animateScrollToItem(uiState.messages.lastIndex)
        }
    }

    val submitDraft = {
        val clean = draft.trim()
        if (clean.isNotEmpty()) {
            onSendCommand(clean)
            draft = ""
        }
    }

    val quickPrompts = remember(uiState.screenContext) {
        buildList {
            if (uiState.screenContext?.hasUsefulContext == true) {
                add("Summarize what is on my screen")
                add("Explain this screen")
            }
            add("Set timer 5 minutes")
            add("Flashlight on")
            add("Battery")
            add("Open YouTube")
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0x55000000),
                        Color(0xA605070A)
                    )
                )
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            ),
        contentAlignment = Alignment.BottomCenter
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = Color(0xFA0B0D11),
            border = BorderStroke(1.2.dp, theme.accent.copy(alpha = 0.65f)),
            shadowElevation = 24.dp,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp)
                .imePadding()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { /* consume clicks inside sheet */ }
                )
                .testTag("global_assistant_sheet")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Top sleek handle
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(38.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(theme.accent.copy(alpha = 0.45f))
                )

                // Header: Orb + JARVIS Assistant Brand + Live Mode Pill + Actions
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(54.dp)
                                .clip(CircleShape)
                                .background(ObsidianBg)
                                .clickable(onClick = {
                                    if (uiState.isSpeaking) onInterruptSpeech() else onToggleVoice()
                                })
                                .testTag("global_assistant_orb")
                        ) {
                            MiniJarvisDustOrb(
                                themeId = theme,
                                presenceState = uiState.presenceState,
                                audioLevel = uiState.audioLevel,
                                orbSize = 52.dp
                            )
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "JARVIS",
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontWeight = FontWeight.Bold,
                                        brush = Brush.horizontalGradient(listOf(theme.gradStart, theme.gradEnd))
                                    )
                                )
                                val badgeText = when {
                                    uiState.conversationSecondsRemaining > 0 && !uiState.isSpeaking && !uiState.isBusy ->
                                        "CONVO · ${uiState.conversationSecondsRemaining}s"
                                    uiState.inVoiceConversation && !uiState.isSpeaking && !uiState.isBusy ->
                                        "CONVO · LIVE"
                                    else -> uiState.presenceState.label
                                }
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = theme.edge.copy(alpha = 0.65f),
                                    border = BorderStroke(0.8.dp, theme.accent.copy(alpha = 0.55f))
                                ) {
                                    Text(
                                        text = badgeText,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (uiState.presenceState == JarvisPresenceState.ALERT) AlertCrimson else theme.accent,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                    )
                                }
                            }

                            val subtitle = when {
                                uiState.partialTranscript.isNotBlank() -> "\"${uiState.partialTranscript}\""
                                uiState.conversationSecondsRemaining > 0 && !uiState.isSpeaking ->
                                    "15s window (${uiState.conversationSecondsRemaining}s) · keep talking"
                                uiState.inVoiceConversation && !uiState.isSpeaking ->
                                    "Listening — speak naturally…"
                                uiState.isBusy -> "Thinking…"
                                uiState.isSpeaking -> "Speaking — tap orb to interrupt"
                                else -> "Global Device Assistant · tap mic or type"
                            }
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (uiState.isListening || uiState.partialTranscript.isNotBlank()) InkPrimary else InkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (uiState.isSpeaking) {
                            IconButton(
                                onClick = onInterruptSpeech,
                                modifier = Modifier
                                    .size(40.dp)
                                    .testTag("global_assistant_mute")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.VolumeOff,
                                    contentDescription = "Mute JARVIS speech",
                                    tint = AlertCrimson,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        IconButton(
                            onClick = onOpenFullApp,
                            modifier = Modifier
                                .size(40.dp)
                                .testTag("global_assistant_open_app")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.OpenInFull,
                                contentDescription = "Open full JARVIS app",
                                tint = InkSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .size(40.dp)
                                .testTag("global_assistant_close")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Dismiss assistant",
                                tint = InkSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                // Captured On-Screen Context Pill (when invoked over another app)
                uiState.screenContext?.takeIf { it.hasUsefulContext }?.let { screenCtx ->
                    Surface(
                        onClick = onToggleScreenContext,
                        shape = RoundedCornerShape(12.dp),
                        color = if (uiState.includeScreenContext) theme.edge.copy(alpha = 0.55f) else CarbonSurface,
                        border = BorderStroke(
                            1.dp,
                            if (uiState.includeScreenContext) theme.accent.copy(alpha = 0.7f) else theme.edge
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("global_assistant_screen_context_chip")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ScreenSearchDesktop,
                                contentDescription = null,
                                tint = if (uiState.includeScreenContext) StatusOnline else InkSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = buildString {
                                    append(if (uiState.includeScreenContext) "Screen context ON" else "Screen context OFF")
                                    if (screenCtx.sourceAppLabel.isNotBlank()) {
                                        append(" · ${screenCtx.sourceAppLabel}")
                                    }
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (uiState.includeScreenContext) InkPrimary else InkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = if (uiState.includeScreenContext) "TAP TO HIDE" else "TAP TO USE",
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (uiState.includeScreenContext) theme.accent else InkSecondary
                            )
                        }
                    }
                }

                // Status / permission notice if any
                uiState.statusNotice?.let { notice ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = AlertCrimson.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, AlertCrimson.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = notice,
                            style = MaterialTheme.typography.labelSmall,
                            color = InkPrimary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                        )
                    }
                }

                // Compact live conversation stream inside the bottom sheet
                if (uiState.messages.isNotEmpty()) {
                    LazyColumn(
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                    ) {
                        items(uiState.messages, key = { it.id }) { msg ->
                            AssistantMiniMessageCard(message = msg, accent = theme.accent, edge = theme.edge, replyText = theme.replyText)
                        }
                    }
                }

                // Quick Assistant Action Chips
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(vertical = 2.dp)
                ) {
                    items(quickPrompts) { prompt ->
                        Surface(
                            onClick = { onSendCommand(prompt) },
                            shape = RoundedCornerShape(10.dp),
                            color = CarbonSurface,
                            border = BorderStroke(1.dp, theme.edge)
                        ) {
                            Text(
                                text = prompt,
                                style = MaterialTheme.typography.labelSmall,
                                color = theme.replyText,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }

                // Bottom Input + Mic + Send Bar
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Surface(
                        onClick = onToggleVoice,
                        shape = CircleShape,
                        color = if (uiState.isListening) AlertCrimson else theme.accent,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("global_assistant_mic_button")
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                            Icon(
                                imageVector = if (uiState.isListening) Icons.Filled.Stop else Icons.Filled.Mic,
                                contentDescription = if (uiState.isListening) "Stop listening" else "Speak to JARVIS",
                                tint = if (uiState.isListening) Color.White else theme.onAccent,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = CarbonElevated,
                        border = BorderStroke(1.dp, theme.edge),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            contentAlignment = Alignment.CenterStart,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp)
                        ) {
                            if (draft.isEmpty()) {
                                Text(
                                    text = "Ask JARVIS anything…",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = InkSecondary
                                )
                            }
                            BasicTextField(
                                value = draft,
                                onValueChange = { draft = it },
                                singleLine = true,
                                textStyle = TextStyle(color = InkPrimary, fontSize = 14.sp),
                                cursorBrush = SolidColor(theme.accent),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(onSend = { submitDraft() }),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("global_assistant_input")
                            )
                        }
                    }

                    Surface(
                        onClick = submitDraft,
                        shape = CircleShape,
                        color = if (draft.isNotBlank()) theme.accent else CarbonElevated,
                        border = BorderStroke(1.dp, theme.edge),
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("global_assistant_send_button")
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = "Send prompt",
                                tint = if (draft.isNotBlank()) theme.onAccent else InkSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AssistantMiniMessageCard(
    message: ChatMessage,
    accent: Color,
    edge: Color,
    replyText: Color
) {
    val isUser = message.role == "user"
    val isSystem = message.role == "system"
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = when {
            isUser -> edge.copy(alpha = 0.55f)
            isSystem -> AlertCrimson.copy(alpha = 0.14f)
            else -> CarbonSurface
        },
        border = BorderStroke(
            1.dp,
            when {
                isUser -> accent.copy(alpha = 0.45f)
                isSystem -> AlertCrimson.copy(alpha = 0.4f)
                else -> edge
            }
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp)) {
            Text(
                text = when {
                    isUser -> "YOU"
                    isSystem -> "NOTICE"
                    else -> "JARVIS"
                },
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = when {
                    isUser -> InkPrimary
                    isSystem -> AlertCrimson
                    else -> accent
                }
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = message.text,
                style = MaterialTheme.typography.bodySmall,
                color = if (isUser) InkPrimary else replyText
            )
        }
    }
}
