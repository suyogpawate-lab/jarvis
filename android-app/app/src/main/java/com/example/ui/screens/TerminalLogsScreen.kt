package com.example.ui.screens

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.model.LogLevel
import com.example.model.LogSource
import com.example.model.TerminalLogEntry
import com.example.ui.theme.AlertCrimson
import com.example.ui.theme.CarbonElevated
import com.example.ui.theme.CarbonSurface
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.JetBrainsMonoFont
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.StatusCyan
import com.example.ui.theme.StatusOnline
import com.example.ui.theme.StatusWarn
import com.example.ui.theme.TerminalStderr
import com.example.ui.theme.TerminalStdout
import com.example.viewmodel.JarvisUiState

private data class ShellMacro(val label: String, val command: String)

private val TERMUX_MACROS = listOf(
    ShellMacro("ps jarvis", "ps -ef | grep -E 'jarvis|omniroute|knowledge_hub|kitten|needle' | grep -v grep || echo 'No JARVIS processes running'"),
    ShellMacro("tail ui.log", "tail -n 30 data/ui.log 2>/dev/null || echo 'data/ui.log not found'"),
    ShellMacro("tail listener.log", "tail -n 30 voice/runtime/listener.log 2>/dev/null || echo 'listener.log not found'"),
    ShellMacro("tail services.log", "tail -n 30 data/services.log 2>/dev/null || echo 'services.log not found'"),
    ShellMacro("check voice", "ls -lh android-arm64/needle whistle.cact 2>&1; grep -E 'JARVIS_TTS|KITTEN' .env 2>/dev/null || true"),
    ShellMacro("git status", "git status -sb")
)

@Composable
fun TerminalLogsScreen(
    uiState: JarvisUiState,
    onSelectFilter: (LogSource?) -> Unit,
    onToggleAutoScroll: () -> Unit,
    onPullTermuxLogs: () -> Unit,
    onClearLogs: () -> Unit,
    onRunShellCommand: (String) -> Unit,
    onStartStack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val theme = uiState.settings.themeId
    val clipboard = LocalClipboardManager.current
    val listState = rememberLazyListState()
    var shellInput by rememberSaveable { mutableStateOf("") }

    val filteredLogs by remember(uiState.logs, uiState.logFilter) {
        derivedStateOf {
            val f = uiState.logFilter
            if (f == null) uiState.logs else uiState.logs.filter { it.source == f }
        }
    }

    LaunchedEffect(filteredLogs.size, uiState.autoScrollLogs) {
        if (uiState.autoScrollLogs && filteredLogs.isNotEmpty()) {
            listState.animateScrollToItem(filteredLogs.lastIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .padding(horizontal = 14.dp)
    ) {
        // Header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "TERMUX LIVE STREAM",
                    style = MaterialTheme.typography.titleMedium,
                    color = theme.accent
                )
                Text(
                    text = "${uiState.settings.jarvisDir} · ${filteredLogs.size} lines",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onStartStack,
                    modifier = Modifier.testTag("terminal_start_stack_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = stringResource(R.string.action_start_stack),
                        tint = StatusOnline
                    )
                }
                IconButton(
                    onClick = onPullTermuxLogs,
                    modifier = Modifier.testTag("terminal_pull_logs_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Download,
                        contentDescription = stringResource(R.string.action_tail_logs),
                        tint = theme.accent
                    )
                }
                IconButton(
                    onClick = onToggleAutoScroll,
                    modifier = Modifier.testTag("terminal_autoscroll_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.VerticalAlignBottom,
                        contentDescription = "Toggle auto scroll",
                        tint = if (uiState.autoScrollLogs) theme.accent else InkMuted
                    )
                }
                IconButton(
                    onClick = {
                        val dump = filteredLogs.joinToString("\n") {
                            "[${it.timestamp}] [${it.source.tag}] ${it.message}"
                        }
                        clipboard.setText(AnnotatedString(dump))
                    },
                    modifier = Modifier.testTag("terminal_copy_logs_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.ContentCopy,
                        contentDescription = stringResource(R.string.action_copy_logs),
                        tint = InkSecondary
                    )
                }
                IconButton(
                    onClick = onClearLogs,
                    modifier = Modifier.testTag("terminal_clear_logs_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = stringResource(R.string.action_clear_logs),
                        tint = InkSecondary
                    )
                }
            }
        }

        // Source Filter Chips
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(bottom = 8.dp)
        ) {
            item {
                FilterPill(
                    label = "ALL",
                    selected = uiState.logFilter == null,
                    accent = theme.accent,
                    onAccent = theme.onAccent,
                    edge = theme.edge,
                    onClick = { onSelectFilter(null) }
                )
            }
            items(LogSource.entries) { src ->
                FilterPill(
                    label = src.tag,
                    selected = uiState.logFilter == src,
                    accent = theme.accent,
                    onAccent = theme.onAccent,
                    edge = theme.edge,
                    onClick = { onSelectFilter(src) }
                )
            }
        }

        // Terminal Output Viewport
        Surface(
            color = Color(0xFF050708),
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, theme.edge),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            if (filteredLogs.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = stringResource(R.string.empty_logs_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = theme.accent
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.empty_logs_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = InkSecondary
                        )
                    }
                }
            } else {
                SelectionContainer {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("terminal_log_list")
                    ) {
                        items(filteredLogs, key = { it.id }) { entry ->
                            TerminalLogRow(entry = entry, accent = theme.accent)
                        }
                    }
                }
            }
        }

        // Quick Termux Diagnostic Macros
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            items(TERMUX_MACROS) { macro ->
                Surface(
                    onClick = { onRunShellCommand(macro.command) },
                    shape = RoundedCornerShape(8.dp),
                    color = CarbonSurface,
                    border = BorderStroke(1.dp, theme.edge),
                    modifier = Modifier.testTag("macro_${macro.label.replace(" ", "_")}")
                ) {
                    Text(
                        text = "$ ${macro.label}",
                        style = MaterialTheme.typography.labelSmall,
                        color = theme.replyText,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }

        // Interactive Termux Bash Prompt
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = shellInput,
                onValueChange = { shellInput = it },
                prefix = {
                    Text(
                        text = "$ ",
                        style = MaterialTheme.typography.bodySmall,
                        color = theme.accent,
                        fontWeight = FontWeight.Bold
                    )
                },
                placeholder = {
                    Text(
                        text = stringResource(R.string.terminal_placeholder),
                        style = MaterialTheme.typography.bodySmall,
                        color = InkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(
                    color = InkPrimary,
                    fontFamily = JetBrainsMonoFont
                ),
                shape = RoundedCornerShape(12.dp),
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
                        if (shellInput.isNotBlank()) {
                            onRunShellCommand(shellInput)
                            shellInput = ""
                        }
                    }
                ),
                modifier = Modifier
                    .weight(1f)
                    .testTag("terminal_shell_input")
            )

            Surface(
                onClick = {
                    if (shellInput.isNotBlank()) {
                        onRunShellCommand(shellInput)
                        shellInput = ""
                    }
                },
                shape = RoundedCornerShape(12.dp),
                color = CarbonElevated,
                border = BorderStroke(1.dp, theme.accent.copy(alpha = 0.6f)),
                modifier = Modifier
                    .size(50.dp)
                    .testTag("terminal_shell_run_button")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Execute Termux command",
                        tint = theme.accent
                    )
                }
            }
        }
    }
}

@Composable
private fun FilterPill(
    label: String,
    selected: Boolean,
    accent: Color,
    onAccent: Color,
    edge: Color,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        color = if (selected) accent else CarbonSurface,
        border = BorderStroke(1.dp, if (selected) accent else edge),
        modifier = Modifier.testTag("log_filter_$label")
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) onAccent else InkSecondary,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun TerminalLogRow(
    entry: TerminalLogEntry,
    accent: Color
) {
    val sourceColor = when (entry.source) {
        LogSource.AI -> Color(0xFF38BDF8)
        LogSource.AUTOMATION -> Color(0xFF34D399)
        LogSource.TERMUX -> StatusOnline
        LogSource.JARVIS_WEB -> accent
        LogSource.HTTP_BRIDGE -> StatusCyan
        LogSource.VOICE_STT -> Color(0xFFC58BFF)
        LogSource.VOICE_TTS -> Color(0xFFFFB02E)
        LogSource.SERVICES -> Color(0xFF7DD3FC)
        LogSource.SYSTEM -> InkSecondary
    }

    val messageColor = when (entry.level) {
        LogLevel.STDOUT -> TerminalStdout
        LogLevel.STDERR -> TerminalStderr
        LogLevel.ERROR -> AlertCrimson
        LogLevel.WARN -> StatusWarn
        LogLevel.SUCCESS -> StatusOnline
        LogLevel.INFO -> InkPrimary
    }

    val line = buildAnnotatedString {
        withStyle(SpanStyle(color = InkMuted)) {
            append(entry.timestamp.substring(0, 8))
            append(" ")
        }
        withStyle(SpanStyle(color = sourceColor, fontWeight = FontWeight.Bold)) {
            append("[")
            append(entry.source.tag)
            append("] ")
        }
        withStyle(SpanStyle(color = messageColor)) {
            append(entry.message)
        }
    }

    Text(
        text = line,
        fontFamily = JetBrainsMonoFont,
        fontSize = 11.5.sp,
        lineHeight = 16.sp
    )
}
