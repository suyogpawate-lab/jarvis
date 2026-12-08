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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Assistant
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Launch
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.ProviderApiKeys
import com.example.model.JarvisAiProvider
import com.example.model.SttEngine
import com.example.model.TtsProvider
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
import com.example.voice.EdgeNeuralTtsClient
import com.example.voice.OnnxNeuralTtsEngine
import com.example.voice.VoicePresetOption
import java.util.Locale

private val GROQ_MODEL_PRESETS = listOf(
    "openai/gpt-oss-120b",
    "openai/gpt-oss-20b",
    "llama-3.3-70b-versatile",
    "qwen/qwen3-32b"
)

private data class CustomProviderPreset(
    val name: String,
    val baseUrl: String,
    val model: String
)

private val CUSTOM_PROVIDER_PRESETS = listOf(
    CustomProviderPreset("OpenRouter", "https://openrouter.ai/api/v1", "anthropic/claude-sonnet-4"),
    CustomProviderPreset("OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"),
    CustomProviderPreset("DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"),
    CustomProviderPreset("Together", "https://api.together.xyz/v1", "meta-llama/Llama-3.3-70B-Instruct-Turbo"),
    CustomProviderPreset("Mistral", "https://api.mistral.ai/v1", "mistral-small-latest"),
    CustomProviderPreset("LM Studio", "http://127.0.0.1:1234/v1", "local-model")
)

private val CODING_COMMAND_PRESETS = listOf(
    "claude -p {prompt}",
    "codex {prompt}"
)

@Composable
fun EngineConfigScreen(
    uiState: JarvisUiState,
    hasMicPermission: Boolean,
    hasOverlayPermission: Boolean,
    isDefaultAssistant: Boolean,
    onRequestDefaultAssistant: () -> Unit,
    onOpenAssistantSettings: () -> Unit,
    onPreviewGlobalAssistant: () -> Unit,
    onRequestMicPermission: (afterGrantAction: () -> Unit) -> Unit,
    onToggleBubble: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onSelectAiProvider: (JarvisAiProvider) -> Unit,
    onSaveAiProviderConfig: (
        groqBaseUrl: String,
        groqModel: String,
        groqKeysRaw: String,
        localBaseUrl: String,
        localModel: String,
        localApiKey: String,
        omniRouteBaseUrl: String,
        omniRouteModel: String,
        omniRouteApiKey: String,
        customProviderName: String,
        customBaseUrl: String,
        customModel: String,
        customApiKey: String
    ) -> Unit,
    onTestAiProvider: (
        groqBaseUrl: String,
        groqModel: String,
        groqKeysRaw: String,
        localBaseUrl: String,
        localModel: String,
        localApiKey: String,
        omniRouteBaseUrl: String,
        omniRouteModel: String,
        omniRouteApiKey: String,
        customProviderName: String,
        customBaseUrl: String,
        customModel: String,
        customApiKey: String
    ) -> Unit,
    onClearProviderKey: (JarvisAiProvider) -> Unit,
    onSaveCodingTemplate: (String) -> Unit,
    onToggleWakeWord: (Boolean) -> Unit,
    onStartStack: () -> Unit,
    onLaunchInteractiveUi: () -> Unit,
    onOpenTermux: () -> Unit,
    onOpenDeviceControls: () -> Unit,
    onRefreshHealth: () -> Unit,
    onSelectTtsProvider: (TtsProvider) -> Unit,
    onSelectEdgeVoice: (String) -> Unit,
    onSelectKittenVoice: (String) -> Unit,
    onSelectKokoroVoice: (String) -> Unit,
    onSelectSherpaVoice: (String) -> Unit,
    onSelectPiperVoice: (String) -> Unit,
    onSavePhononConfig: (voice: String, baseUrl: String) -> Unit,
    onDownloadTtsPack: (TtsProvider) -> Unit,
    onDeleteTtsPack: (TtsProvider) -> Unit,
    onSelectNativeVoice: (String) -> Unit,
    onSelectSttEngine: (SttEngine) -> Unit,
    onTestTts: () -> Unit,
    onClearMemories: () -> Unit,
    onSaveEndpoints: (String, Int, Int) -> Unit,
    onUpdateToggles: (Boolean?, Boolean?, Boolean?, Boolean?) -> Unit,
    modifier: Modifier = Modifier
) {
    val theme = uiState.settings.themeId
    val clipboard = LocalClipboardManager.current

    var groqBaseUrlField by rememberSaveable { mutableStateOf(uiState.settings.groqBaseUrl) }
    var groqModelField by rememberSaveable { mutableStateOf(uiState.settings.groqModel) }
    var groqKeysField by remember { mutableStateOf(uiState.providerKeys.groqKeysRaw) }

    var localBaseUrlField by rememberSaveable { mutableStateOf(uiState.settings.localBaseUrl) }
    var localModelField by rememberSaveable { mutableStateOf(uiState.settings.localModel) }
    var localApiKeyField by remember { mutableStateOf(uiState.providerKeys.localApiKey) }

    var omniBaseUrlField by rememberSaveable { mutableStateOf(uiState.settings.omniRouteBaseUrl) }
    var omniModelField by rememberSaveable { mutableStateOf(uiState.settings.omniRouteModel) }
    var omniApiKeyField by remember { mutableStateOf(uiState.providerKeys.omniRouteApiKey) }

    var customNameField by rememberSaveable { mutableStateOf(uiState.settings.customProviderName) }
    var customBaseUrlField by rememberSaveable { mutableStateOf(uiState.settings.customBaseUrl) }
    var customModelField by rememberSaveable { mutableStateOf(uiState.settings.customModel) }
    var customApiKeyField by remember { mutableStateOf(uiState.providerKeys.customApiKey) }

    var showApiKey by remember { mutableStateOf(false) }

    var phononUrlField by rememberSaveable { mutableStateOf(uiState.settings.phononBaseUrl) }
    var codingTemplateField by rememberSaveable { mutableStateOf(uiState.settings.codingCommandTemplate) }
    var dirField by rememberSaveable { mutableStateOf(uiState.settings.jarvisDir) }
    var webPortField by rememberSaveable { mutableStateOf(uiState.settings.webPort.toString()) }
    var bridgePortField by rememberSaveable { mutableStateOf(uiState.settings.bridgePort.toString()) }

    LaunchedEffect(
        uiState.settings.groqBaseUrl,
        uiState.settings.groqModel,
        uiState.settings.localBaseUrl,
        uiState.settings.localModel,
        uiState.settings.omniRouteBaseUrl,
        uiState.settings.omniRouteModel,
        uiState.settings.customProviderName,
        uiState.settings.customBaseUrl,
        uiState.settings.customModel
    ) {
        groqBaseUrlField = uiState.settings.groqBaseUrl
        groqModelField = uiState.settings.groqModel
        localBaseUrlField = uiState.settings.localBaseUrl
        localModelField = uiState.settings.localModel
        omniBaseUrlField = uiState.settings.omniRouteBaseUrl
        omniModelField = uiState.settings.omniRouteModel
        customNameField = uiState.settings.customProviderName
        customBaseUrlField = uiState.settings.customBaseUrl
        customModelField = uiState.settings.customModel
    }

    LaunchedEffect(uiState.providerKeys) {
        groqKeysField = uiState.providerKeys.groqKeysRaw
        localApiKeyField = uiState.providerKeys.localApiKey
        omniApiKeyField = uiState.providerKeys.omniRouteApiKey
        customApiKeyField = uiState.providerKeys.customApiKey
    }

    LaunchedEffect(
        uiState.settings.phononBaseUrl,
        uiState.settings.codingCommandTemplate,
        uiState.settings.jarvisDir,
        uiState.settings.webPort,
        uiState.settings.bridgePort
    ) {
        phononUrlField = uiState.settings.phononBaseUrl
        codingTemplateField = uiState.settings.codingCommandTemplate
        dirField = uiState.settings.jarvisDir
        webPortField = uiState.settings.webPort.toString()
        bridgePortField = uiState.settings.bridgePort.toString()
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = theme.accent,
        unfocusedBorderColor = theme.edge,
        focusedLabelColor = theme.accent,
        unfocusedLabelColor = InkSecondary,
        cursorColor = theme.accent
    )

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .padding(horizontal = 14.dp),
        contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Section 1: In-App AI Provider Configuration (Set / Switch / Custom Anytime)
        item {
            SectionCard(
                title = "AI PROVIDER CONFIG (IN-APP · NO TERMUX)",
                subtitle = "Set, rotate keys, or switch to Groq, Local, OmniRoute, or any Custom API anytime",
                accent = theme.accent,
                edge = theme.edge,
                trailing = {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = null,
                        tint = theme.accent,
                        modifier = Modifier.size(20.dp)
                    )
                }
            ) {
                JarvisAiProvider.entries.forEach { provider ->
                    val selected = uiState.settings.aiProvider == provider
                    val badgeText = when (provider) {
                        JarvisAiProvider.GROQ -> {
                            val n = ProviderApiKeys.parseKeyPool(groqKeysField).size
                            if (n > 0) "$n KEY${if (n == 1) "" else "S"}" else "SET KEY"
                        }
                        JarvisAiProvider.LOCAL -> if (uiState.health.localAiOnline) "ONLINE" else "LOCAL"
                        JarvisAiProvider.OMNIROUTE -> if (uiState.health.omniRouteOnline) "ONLINE" else "ROUTER"
                        JarvisAiProvider.CUSTOM -> if (customBaseUrlField.isNotBlank() && customModelField.isNotBlank()) "READY" else "CUSTOM"
                    }
                    val badgeColor = when {
                        badgeText.endsWith("KEY") || badgeText.endsWith("KEYS") && !badgeText.startsWith("SET") -> StatusOnline
                        badgeText == "ONLINE" || badgeText == "READY" -> StatusOnline
                        badgeText == "SET KEY" -> StatusWarn
                        else -> theme.accent
                    }

                    Surface(
                        onClick = { onSelectAiProvider(provider) },
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) theme.edge.copy(alpha = 0.65f) else CarbonElevated.copy(alpha = 0.5f),
                        border = BorderStroke(1.dp, if (selected) theme.accent else Color.Transparent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp)
                            .testTag("ai_provider_${provider.envKey}")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = { onSelectAiProvider(provider) },
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = theme.accent,
                                    unselectedColor = InkSecondary
                                )
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(provider.displayName, style = MaterialTheme.typography.titleSmall, color = InkPrimary)
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = badgeText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = badgeColor,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Text(provider.description, style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                            }
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))

                when (uiState.settings.aiProvider) {
                    JarvisAiProvider.GROQ -> {
                        Text(
                            text = "GROQ MODEL PRESETS (JARVIS_FAST_MODEL)",
                            style = MaterialTheme.typography.labelSmall,
                            color = theme.accent,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(6.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(GROQ_MODEL_PRESETS) { preset ->
                                val isSel = groqModelField.trim() == preset
                                Surface(
                                    onClick = { groqModelField = preset },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (isSel) theme.accent else CarbonElevated,
                                    border = BorderStroke(1.dp, if (isSel) theme.accent else theme.edge),
                                    modifier = Modifier.testTag("groq_preset_$preset")
                                ) {
                                    Text(
                                        text = preset,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isSel) theme.onAccent else InkSecondary,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        ApiKeyField(
                            value = groqKeysField,
                            onValueChange = { groqKeysField = it },
                            label = "Groq API Key(s) — comma-separated for rotation",
                            placeholder = "gsk_... (add multiple keys separated by commas)",
                            visible = showApiKey,
                            onToggleVisible = { showApiKey = !showApiKey },
                            onClear = {
                                groqKeysField = ""
                                onClearProviderKey(JarvisAiProvider.GROQ)
                            },
                            fieldColors = fieldColors,
                            tag = "settings_groq_keys_field"
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = groqModelField,
                            onValueChange = { groqModelField = it },
                            label = { Text("Groq Model ID", style = MaterialTheme.typography.labelSmall) },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(color = InkPrimary),
                            colors = fieldColors,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_groq_model_field")
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = groqBaseUrlField,
                            onValueChange = { groqBaseUrlField = it },
                            label = { Text("Groq Base URL", style = MaterialTheme.typography.labelSmall) },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(color = InkPrimary),
                            colors = fieldColors,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_groq_url_field")
                        )
                    }

                    JarvisAiProvider.LOCAL -> {
                        OutlinedTextField(
                            value = localBaseUrlField,
                            onValueChange = { localBaseUrlField = it },
                            label = { Text("Local AI Base URL (Ollama / LM Studio /v1)", style = MaterialTheme.typography.labelSmall) },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(color = InkPrimary),
                            colors = fieldColors,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_local_url_field")
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = localModelField,
                            onValueChange = { localModelField = it },
                            label = { Text("Local AI Model ID", style = MaterialTheme.typography.labelSmall) },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(color = InkPrimary),
                            colors = fieldColors,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_local_model_field")
                        )
                        Spacer(Modifier.height(8.dp))
                        ApiKeyField(
                            value = localApiKeyField,
                            onValueChange = { localApiKeyField = it },
                            label = "Local AI API Key (Optional)",
                            placeholder = "Leave blank for Ollama default",
                            visible = showApiKey,
                            onToggleVisible = { showApiKey = !showApiKey },
                            onClear = {
                                localApiKeyField = ""
                                onClearProviderKey(JarvisAiProvider.LOCAL)
                            },
                            fieldColors = fieldColors,
                            tag = "settings_local_key_field"
                        )
                    }

                    JarvisAiProvider.OMNIROUTE -> {
                        OutlinedTextField(
                            value = omniBaseUrlField,
                            onValueChange = { omniBaseUrlField = it },
                            label = { Text("OmniRoute Base URL", style = MaterialTheme.typography.labelSmall) },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(color = InkPrimary),
                            colors = fieldColors,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_omni_url_field")
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = omniModelField,
                            onValueChange = { omniModelField = it },
                            label = { Text("OmniRoute Model", style = MaterialTheme.typography.labelSmall) },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(color = InkPrimary),
                            colors = fieldColors,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_omni_model_field")
                        )
                        Spacer(Modifier.height(8.dp))
                        ApiKeyField(
                            value = omniApiKeyField,
                            onValueChange = { omniApiKeyField = it },
                            label = "OmniRoute API Key (Optional)",
                            placeholder = "Leave blank if router doesn't require auth",
                            visible = showApiKey,
                            onToggleVisible = { showApiKey = !showApiKey },
                            onClear = {
                                omniApiKeyField = ""
                                onClearProviderKey(JarvisAiProvider.OMNIROUTE)
                            },
                            fieldColors = fieldColors,
                            tag = "settings_omni_key_field"
                        )
                    }

                    JarvisAiProvider.CUSTOM -> {
                        Text(
                            text = "QUICK CUSTOM PROVIDER PRESETS",
                            style = MaterialTheme.typography.labelSmall,
                            color = theme.accent,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(6.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(CUSTOM_PROVIDER_PRESETS) { preset ->
                                val isSel = customBaseUrlField.trim().equals(preset.baseUrl, ignoreCase = true)
                                Surface(
                                    onClick = {
                                        customNameField = preset.name
                                        customBaseUrlField = preset.baseUrl
                                        customModelField = preset.model
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (isSel) theme.accent else CarbonElevated,
                                    border = BorderStroke(1.dp, if (isSel) theme.accent else theme.edge),
                                    modifier = Modifier.testTag("custom_preset_${preset.name.lowercase()}")
                                ) {
                                    Text(
                                        text = preset.name,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isSel) theme.onAccent else InkSecondary,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = customNameField,
                            onValueChange = { customNameField = it },
                            label = { Text("Provider Name", style = MaterialTheme.typography.labelSmall) },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(color = InkPrimary),
                            colors = fieldColors,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_custom_name_field")
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = customBaseUrlField,
                            onValueChange = { customBaseUrlField = it },
                            label = { Text("Base URL (https://.../v1)", style = MaterialTheme.typography.labelSmall) },
                            placeholder = { Text("https://openrouter.ai/api/v1", style = MaterialTheme.typography.bodySmall, color = InkSecondary) },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(color = InkPrimary),
                            colors = fieldColors,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_custom_url_field")
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = customModelField,
                            onValueChange = { customModelField = it },
                            label = { Text("Model ID", style = MaterialTheme.typography.labelSmall) },
                            placeholder = { Text("gpt-4o-mini / deepseek-chat / claude-sonnet-4", style = MaterialTheme.typography.bodySmall, color = InkSecondary) },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(color = InkPrimary),
                            colors = fieldColors,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_custom_model_field")
                        )
                        Spacer(Modifier.height(8.dp))
                        ApiKeyField(
                            value = customApiKeyField,
                            onValueChange = { customApiKeyField = it },
                            label = "API Key (Bearer Token)",
                            placeholder = "sk-... (stored encrypted on-device)",
                            visible = showApiKey,
                            onToggleVisible = { showApiKey = !showApiKey },
                            onClear = {
                                customApiKeyField = ""
                                onClearProviderKey(JarvisAiProvider.CUSTOM)
                            },
                            fieldColors = fieldColors,
                            tag = "settings_custom_key_field"
                        )
                    }
                }

                // Encrypted on-device storage note
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = null,
                        tint = StatusCyan,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = "API keys are encrypted on-device via Android Keystore, excluded from cloud backup, and never logged.",
                        style = MaterialTheme.typography.labelSmall,
                        color = InkSecondary
                    )
                }

                // Live save / connection test status banner
                uiState.providerTestResult?.let { resultText ->
                    Spacer(Modifier.height(8.dp))
                    val color = if (uiState.providerTestSuccess) StatusOnline else AlertCrimson
                    Surface(
                        color = color.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, color.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = resultText,
                            style = MaterialTheme.typography.labelSmall,
                            color = color,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            onSaveAiProviderConfig(
                                groqBaseUrlField,
                                groqModelField,
                                groqKeysField,
                                localBaseUrlField,
                                localModelField,
                                localApiKeyField,
                                omniBaseUrlField,
                                omniModelField,
                                omniApiKeyField,
                                customNameField,
                                customBaseUrlField,
                                customModelField,
                                customApiKeyField
                            )
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = theme.accent, contentColor = theme.onAccent),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("save_ai_provider_button")
                    ) {
                        Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Save Provider")
                    }

                    OutlinedButton(
                        onClick = {
                            onTestAiProvider(
                                groqBaseUrlField,
                                groqModelField,
                                groqKeysField,
                                localBaseUrlField,
                                localModelField,
                                localApiKeyField,
                                omniBaseUrlField,
                                omniModelField,
                                omniApiKeyField,
                                customNameField,
                                customBaseUrlField,
                                customModelField,
                                customApiKeyField
                            )
                        },
                        enabled = !uiState.isTestingProvider,
                        border = BorderStroke(1.dp, theme.accent),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("test_ai_provider_button")
                    ) {
                        if (uiState.isTestingProvider) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = theme.accent,
                                modifier = Modifier.size(16.dp)
                            )
                        } else {
                            Icon(Icons.Filled.NetworkCheck, contentDescription = null, tint = theme.accent, modifier = Modifier.size(17.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(if (uiState.isTestingProvider) "Testing…" else "Test Connection", color = theme.accent)
                    }
                }
            }
        }

        // Section 2: All 7 Repo TTS Engines + Offline Android TTS (100% Native ONNX / WebSocket — Zero Termux)
        item {
            val activeTts = uiState.settings.ttsProvider
            val activePackStatus = uiState.ttsPackStatuses[activeTts]
            val downloadProgress = uiState.ttsDownloadProgress

            SectionCard(
                title = "ALL JARVIS VOICE ENGINES (NO TERMUX)",
                subtitle = "Edge, KittenTTS 2 Pico, Kokoro-82M, Sherpa, Piper, ZIP-Say, Phonon & Offline Android running natively on-device",
                accent = theme.accent,
                edge = theme.edge,
                trailing = {
                    OutlinedButton(
                        onClick = onTestTts,
                        border = BorderStroke(1.dp, theme.accent.copy(alpha = 0.7f)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.testTag("test_tts_button")
                    ) {
                        Icon(Icons.Filled.VolumeUp, contentDescription = null, tint = theme.accent, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Test", style = MaterialTheme.typography.labelSmall, color = theme.accent)
                    }
                }
            ) {
                if (downloadProgress != null) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = theme.edge.copy(alpha = 0.55f),
                        border = BorderStroke(1.dp, theme.accent.copy(alpha = 0.7f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp)
                            .testTag("tts_download_progress_card")
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "DOWNLOADING ${downloadProgress.provider.displayName.uppercase(Locale.US)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = theme.accent,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "${(downloadProgress.fraction.coerceIn(0f, 1f) * 100).toInt()}%",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = InkPrimary
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            LinearProgressIndicator(
                                progress = { downloadProgress.fraction.coerceIn(0f, 1f) },
                                color = theme.accent,
                                trackColor = CarbonElevated,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(4.dp))
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = downloadProgress.detail,
                                style = MaterialTheme.typography.labelSmall,
                                color = InkSecondary
                            )
                        }
                    }
                }

                TtsProvider.entries.forEach { provider ->
                    val selected = activeTts == provider
                    val packStatus = uiState.ttsPackStatuses[provider]
                    val badgeText: String
                    val badgeColor: Color
                    when {
                        provider == TtsProvider.EDGE_NEURAL -> {
                            badgeText = "INSTANT"
                            badgeColor = StatusCyan
                        }
                        provider == TtsProvider.ANDROID_NEURAL -> {
                            badgeText = "OFFLINE"
                            badgeColor = StatusOnline
                        }
                        provider == TtsProvider.PHONON -> {
                            badgeText = "HTTP"
                            badgeColor = StatusWarn
                        }
                        packStatus?.installed == true -> {
                            val mb = String.format(Locale.US, "%.1f MB", packStatus.sizeMb)
                            badgeText = "INSTALLED · $mb"
                            badgeColor = StatusOnline
                        }
                        else -> {
                            badgeText = "ONNX ${provider.approxSizeLabel}"
                            badgeColor = theme.accent
                        }
                    }

                    Surface(
                        onClick = { onSelectTtsProvider(provider) },
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) theme.edge.copy(alpha = 0.65f) else CarbonElevated.copy(alpha = 0.5f),
                        border = BorderStroke(1.dp, if (selected) theme.accent else Color.Transparent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp)
                            .testTag("tts_provider_${provider.envKey}")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = { onSelectTtsProvider(provider) },
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = theme.accent,
                                    unselectedColor = InkSecondary
                                )
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = provider.displayName,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = InkPrimary
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = badgeText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = badgeColor,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Text(provider.spec, style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                            }
                        }
                    }
                }

                // Active engine ONNX pack actions (Download / Delete)
                if (activeTts.requiresOnnxPack) {
                    Spacer(Modifier.height(8.dp))
                    val installed = activePackStatus?.installed == true
                    val downloadingThis = downloadProgress?.provider == activeTts
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Button(
                            onClick = { onDownloadTtsPack(activeTts) },
                            enabled = downloadProgress == null,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (installed) CarbonElevated else theme.accent,
                                contentColor = if (installed) theme.accent else theme.onAccent
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("download_tts_pack_button")
                        ) {
                            Icon(
                                imageVector = if (installed) Icons.Filled.CheckCircle else Icons.Filled.Download,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = when {
                                    downloadingThis -> "Downloading…"
                                    installed -> "Re-verify ${activeTts.displayName}"
                                    else -> "Download ONNX Pack (${activeTts.approxSizeLabel})"
                                },
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                        if (installed) {
                            OutlinedButton(
                                onClick = { onDeleteTtsPack(activeTts) },
                                enabled = downloadProgress == null,
                                border = BorderStroke(1.dp, AlertCrimson.copy(alpha = 0.7f)),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier.testTag("delete_tts_pack_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.DeleteOutline,
                                    contentDescription = "Delete downloaded voice pack",
                                    tint = AlertCrimson,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                // Dynamic voice selector for the currently active TTS engine
                Spacer(Modifier.height(10.dp))
                when (activeTts) {
                    TtsProvider.EDGE_NEURAL -> {
                        Text(
                            text = "EDGE NEURAL VOICE (PITCH -20Hz · RATE -6%)",
                            style = MaterialTheme.typography.labelSmall,
                            color = theme.accent,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(6.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(EdgeNeuralTtsClient.PRESET_VOICES) { voice ->
                                val sel = uiState.settings.edgeVoiceName.equals(voice.id, ignoreCase = true)
                                Surface(
                                    onClick = { onSelectEdgeVoice(voice.id) },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (sel) theme.accent else CarbonElevated,
                                    border = BorderStroke(1.dp, if (sel) theme.accent else theme.edge),
                                    modifier = Modifier.testTag("edge_voice_${voice.id}")
                                ) {
                                    Text(
                                        text = voice.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (sel) theme.onAccent else InkSecondary,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                    }

                    TtsProvider.KITTEN -> {
                        VoicePresetStrip(
                            title = "KITTEN TTS 2 PICO VOICE (24kHz · SPEED 0.88x)",
                            presets = OnnxNeuralTtsEngine.KITTEN_VOICES,
                            selectedId = uiState.settings.kittenVoice,
                            accent = theme.accent,
                            onAccent = theme.onAccent,
                            edge = theme.edge,
                            tagPrefix = "kitten_voice",
                            onSelect = onSelectKittenVoice
                        )
                    }

                    TtsProvider.KOKORO -> {
                        VoicePresetStrip(
                            title = "KOKORO-82M INT8 VOICE (24kHz · JARVIS PRESETS)",
                            presets = OnnxNeuralTtsEngine.KOKORO_VOICES,
                            selectedId = uiState.settings.kokoroVoice,
                            accent = theme.accent,
                            onAccent = theme.onAccent,
                            edge = theme.edge,
                            tagPrefix = "kokoro_voice",
                            onSelect = onSelectKokoroVoice
                        )
                    }

                    TtsProvider.SHERPA, TtsProvider.SAY -> {
                        VoicePresetStrip(
                            title = if (activeTts == TtsProvider.SAY) {
                                "ZIP-SAY CHUNKED VOICE (50w → 15w STREAMING)"
                            } else {
                                "SHERPA DUAL-VOICE VITS (UK ALAN / US BRYCE)"
                            },
                            presets = OnnxNeuralTtsEngine.SHERPA_VOICES,
                            selectedId = uiState.settings.sherpaVoice,
                            accent = theme.accent,
                            onAccent = theme.onAccent,
                            edge = theme.edge,
                            tagPrefix = "sherpa_voice",
                            onSelect = onSelectSherpaVoice
                        )
                    }

                    TtsProvider.PIPER -> {
                        VoicePresetStrip(
                            title = "PIPER VITS NEURAL MODEL (22.05kHz ON-DEVICE)",
                            presets = OnnxNeuralTtsEngine.PIPER_VOICES,
                            selectedId = uiState.settings.piperVoice,
                            accent = theme.accent,
                            onAccent = theme.onAccent,
                            edge = theme.edge,
                            tagPrefix = "piper_voice",
                            onSelect = onSelectPiperVoice
                        )
                    }

                    TtsProvider.PHONON -> {
                        VoicePresetStrip(
                            title = "PHONON 31M VOICE PRESET",
                            presets = OnnxNeuralTtsEngine.PHONON_VOICES,
                            selectedId = uiState.settings.phononVoice,
                            accent = theme.accent,
                            onAccent = theme.onAccent,
                            edge = theme.edge,
                            tagPrefix = "phonon_voice",
                            onSelect = { chosen -> onSavePhononConfig(chosen, phononUrlField) }
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedTextField(
                                value = phononUrlField,
                                onValueChange = { phononUrlField = it },
                                label = { Text("Phonon Server URL (localhost or LAN)") },
                                singleLine = true,
                                colors = fieldColors,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("phonon_url_input")
                            )
                            Button(
                                onClick = { onSavePhononConfig(uiState.settings.phononVoice, phononUrlField) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = theme.accent,
                                    contentColor = theme.onAccent
                                ),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                                modifier = Modifier.testTag("save_phonon_url_button")
                            ) {
                                Icon(Icons.Filled.Save, contentDescription = "Save Phonon URL", modifier = Modifier.size(16.dp))
                            }
                        }
                    }

                    TtsProvider.ANDROID_NEURAL -> {
                        Text(
                            text = "OFFLINE ANDROID SYSTEM TTS ACTIVE (SELECT FALLBACK VOICE BELOW)",
                            style = MaterialTheme.typography.labelSmall,
                            color = StatusOnline,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // On-device Offline Android English Voice Picker (also serves as guaranteed fallback)
                if (uiState.availableNativeVoices.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "OFFLINE ON-DEVICE VOICE / FALLBACK",
                        style = MaterialTheme.typography.labelSmall,
                        color = theme.accent,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(6.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        item {
                            val autoSel = uiState.settings.nativeVoiceName.isBlank()
                            Surface(
                                onClick = { onSelectNativeVoice("") },
                                shape = RoundedCornerShape(8.dp),
                                color = if (autoSel) theme.accent else CarbonElevated,
                                border = BorderStroke(1.dp, if (autoSel) theme.accent else theme.edge)
                            ) {
                                Text(
                                    text = "Auto en-GB",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (autoSel) theme.onAccent else InkPrimary,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }
                        items(uiState.availableNativeVoices) { voice ->
                            val sel = uiState.settings.nativeVoiceName == voice.name
                            Surface(
                                onClick = { onSelectNativeVoice(voice.name) },
                                shape = RoundedCornerShape(8.dp),
                                color = if (sel) theme.accent else CarbonElevated,
                                border = BorderStroke(1.dp, if (sel) theme.accent else theme.edge)
                            ) {
                                Text(
                                    text = voice.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (sel) theme.onAccent else InkSecondary,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))
                ToggleRow(
                    title = "Auto-speak JARVIS replies",
                    subtitle = "Speak AI, intent, and coding replies aloud automatically",
                    checked = uiState.settings.autoSpeakReplies,
                    accent = theme.accent,
                    onCheckedChange = { onUpdateToggles(it, null, null, null) }
                )
                ToggleRow(
                    title = "Fallback to Edge / offline voice if active engine fails",
                    subtitle = "Ensures uninterrupted spoken replies even if a pack or server is unavailable",
                    checked = uiState.settings.fallbackAndroidTts,
                    accent = theme.accent,
                    onCheckedChange = { onUpdateToggles(null, null, null, it) }
                )
            }
        }

        // Section 2A: Global Device Assistant (Replaces Google Assistant System-Wide)
        item {
            SectionCard(
                title = "GLOBAL DEVICE ASSISTANT (SYSTEM-WIDE)",
                subtitle = "Set JARVIS as your Android Digital Assistant to summon over any app via Power/Home long-press, corner swipe, headset button, or Quick Settings tile",
                accent = theme.accent,
                edge = theme.edge,
                trailing = {
                    Icon(
                        imageVector = Icons.Filled.Assistant,
                        contentDescription = null,
                        tint = if (isDefaultAssistant) StatusOnline else theme.accent,
                        modifier = Modifier.size(20.dp)
                    )
                }
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (isDefaultAssistant) {
                            "DEFAULT DEVICE ASSISTANT: ACTIVE"
                        } else {
                            "DEFAULT DEVICE ASSISTANT: NOT SET YET"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isDefaultAssistant) StatusOnline else StatusWarn,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "• Long-press Power or Home button (or swipe from bottom corner) to pop up the floating JARVIS assistant sheet over any app.\n" +
                        "• Reads optional screen context (page URL & visible text, excluding passwords) so you can ask \"Summarize this screen\".\n" +
                        "• Also adds an \"Ask JARVIS\" Quick Settings tile to your Android notification shade.",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkSecondary
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = if (isDefaultAssistant) onOpenAssistantSettings else onRequestDefaultAssistant,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isDefaultAssistant) CarbonElevated else theme.accent,
                            contentColor = if (isDefaultAssistant) theme.accent else theme.onAccent
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("set_default_assistant_button")
                    ) {
                        Icon(
                            imageVector = if (isDefaultAssistant) Icons.Filled.CheckCircle else Icons.Filled.Assistant,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (isDefaultAssistant) "Assistant Settings" else "Set as Default",
                            style = MaterialTheme.typography.labelMedium
                        )
                    }

                    OutlinedButton(
                        onClick = onPreviewGlobalAssistant,
                        border = BorderStroke(1.dp, theme.accent),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("preview_global_assistant_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Launch,
                            contentDescription = null,
                            tint = theme.accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Preview Sheet", style = MaterialTheme.typography.labelMedium, color = theme.accent)
                    }
                }
            }
        }

        // Section 2B: Floating JARVIS Bubble (AssistiveTouch Style Over Other Apps)
        item {
            SectionCard(
                title = "FLOATING JARVIS BUBBLE (OVER OTHER APPS)",
                subtitle = "Compact AssistiveTouch-style orb that floats over any app, snaps to screen edges, and expands into mini JARVIS",
                accent = theme.accent,
                edge = theme.edge,
                trailing = {
                    Icon(
                        imageVector = Icons.Filled.PictureInPictureAlt,
                        contentDescription = null,
                        tint = if (uiState.isBubbleActive) StatusOnline else theme.accent,
                        modifier = Modifier.size(20.dp)
                    )
                }
            ) {
                ToggleRow(
                    title = "Show Floating JARVIS Bubble",
                    subtitle = "Tap bubble for compact JARVIS · Drag to snap to edges · Long-press for instant voice",
                    checked = uiState.isBubbleActive,
                    accent = theme.accent,
                    onCheckedChange = { onToggleBubble() }
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (hasOverlayPermission) {
                            "OVERLAY PERMISSION: GRANTED"
                        } else {
                            "OVERLAY PERMISSION: REQUIRED TO FLOAT OVER APPS"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (hasOverlayPermission) StatusOnline else StatusWarn,
                        fontWeight = FontWeight.Bold
                    )
                    if (!hasOverlayPermission) {
                        OutlinedButton(
                            onClick = onOpenOverlaySettings,
                            border = BorderStroke(1.dp, theme.accent),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.testTag("grant_overlay_permission_button")
                        ) {
                            Text("Allow Overlay", style = MaterialTheme.typography.labelSmall, color = theme.accent)
                        }
                    }
                }
            }
        }

        // Section 3: Standalone Wake Word, STT & Native Automations (Zero Termux)
        item {
            SectionCard(
                title = "STANDALONE WAKE WORD, STT & INTENTS (NO TERMUX)",
                subtitle = "Native Android 10+ wake listener, STT engines, intents & memory",
                accent = theme.accent,
                edge = theme.edge,
                trailing = {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(
                            imageVector = Icons.Filled.Hearing,
                            contentDescription = null,
                            tint = if (uiState.wakeWordActive) StatusOnline else theme.accent,
                            modifier = Modifier.size(20.dp)
                        )
                        Icon(
                            imageVector = Icons.Filled.Mic,
                            contentDescription = null,
                            tint = theme.accent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            ) {
                ToggleRow(
                    title = "Hands-Free \"Hey Jarvis\" Wake Word",
                    subtitle = "100% native standalone wake listener + exact 10 wake responses & 15s natural conversation",
                    checked = uiState.wakeWordActive,
                    accent = theme.accent,
                    onCheckedChange = { enable ->
                        if (!enable) {
                            onToggleWakeWord(false)
                        } else if (hasMicPermission) {
                            onToggleWakeWord(true)
                        } else {
                            onRequestMicPermission { onToggleWakeWord(true) }
                        }
                    }
                )
                ToggleRow(
                    title = "Strip \"Hey Jarvis\" wake phrase",
                    subtitle = "Clean wake prefix before executing intents or AI prompts",
                    checked = uiState.settings.stripWakeWord,
                    accent = theme.accent,
                    onCheckedChange = { onUpdateToggles(null, it, null, null) }
                )

                Spacer(Modifier.height(6.dp))
                Text(
                    text = "SPEECH-TO-TEXT ENGINE",
                    style = MaterialTheme.typography.labelSmall,
                    color = theme.accent,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(4.dp))

                SttEngine.entries.forEach { engine ->
                    val selected = uiState.settings.sttEngine == engine
                    Surface(
                        onClick = { onSelectSttEngine(engine) },
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) theme.edge.copy(alpha = 0.65f) else CarbonElevated.copy(alpha = 0.5f),
                        border = BorderStroke(1.dp, if (selected) theme.accent else Color.Transparent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp)
                            .testTag("stt_engine_${engine.id}")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = { onSelectSttEngine(engine) },
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = theme.accent,
                                    unselectedColor = InkSecondary
                                )
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(engine.displayName, style = MaterialTheme.typography.titleSmall, color = InkPrimary)
                                Text(engine.spec, style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                            }
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))
                Surface(
                    color = CarbonElevated.copy(alpha = 0.6f),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, theme.edge)
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "BUILT-IN STANDALONE INTENTS & MEMORY (${uiState.memories.size} saved)",
                            style = MaterialTheme.typography.labelSmall,
                            color = theme.accent,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "• Apps: open WhatsApp, YouTube, Spotify, Chrome, Maps, Settings…\n" +
                                "• Controls: flashlight on/off, volume 50%, wifi/bluetooth/sound panel\n" +
                                "• Actions: set alarm 7:30 am, set timer 5m, call/text/whatsapp, navigate\n" +
                                "• Automations: remind me in 10m to…, /remember <fact>, /project <fact>",
                            style = MaterialTheme.typography.labelSmall,
                            color = InkSecondary
                        )
                        if (uiState.memories.isNotEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            OutlinedButton(
                                onClick = onClearMemories,
                                border = BorderStroke(1.dp, AlertCrimson.copy(alpha = 0.6f)),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                modifier = Modifier.testTag("clear_memories_button")
                            ) {
                                Text("Clear Saved Memories (${uiState.memories.size})", style = MaterialTheme.typography.labelSmall, color = AlertCrimson)
                            }
                        }
                    }
                }
            }
        }

        // Section 4: Termux (Coding Tasks Only)
        item {
            SectionCard(
                title = "TERMUX (CODING TASKS ONLY)",
                subtitle = "Connected strictly for git, shell, Python, builds & coding CLI agents",
                accent = theme.accent,
                edge = theme.edge,
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.Code,
                            contentDescription = null,
                            tint = theme.accent,
                            modifier = Modifier.size(18.dp)
                        )
                        IconButton(
                            onClick = onRefreshHealth,
                            modifier = Modifier.testTag("engine_refresh_health_button")
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.action_refresh_health), tint = theme.accent)
                        }
                    }
                }
            ) {
                Text(
                    text = "CODING CLI TEMPLATE (JARVIS_CODING_COMMAND)",
                    style = MaterialTheme.typography.labelSmall,
                    color = theme.accent,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(CODING_COMMAND_PRESETS) { preset ->
                        val isSel = codingTemplateField.trim() == preset
                        Surface(
                            onClick = { codingTemplateField = preset },
                            shape = RoundedCornerShape(8.dp),
                            color = if (isSel) theme.accent else CarbonElevated,
                            border = BorderStroke(1.dp, if (isSel) theme.accent else theme.edge)
                        ) {
                            Text(
                                text = preset,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isSel) theme.onAccent else InkSecondary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = codingTemplateField,
                        onValueChange = { codingTemplateField = it },
                        label = { Text("Command with {prompt}", style = MaterialTheme.typography.labelSmall) },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall.copy(color = InkPrimary),
                        colors = fieldColors,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("settings_coding_template_field")
                    )
                    Button(
                        onClick = { onSaveCodingTemplate(codingTemplateField) },
                        colors = ButtonDefaults.buttonColors(containerColor = theme.accent, contentColor = theme.onAccent),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
                        modifier = Modifier.testTag("save_coding_template_button")
                    ) {
                        Text("Save", style = MaterialTheme.typography.labelMedium)
                    }
                }

                Spacer(Modifier.height(10.dp))
                ServiceStatusRow("Termux (com.termux)", uiState.health.termuxInstalled, "Coding & shell runtime")
                ServiceStatusRow("Local AI (:11434)", uiState.health.localAiOnline, "Optional Ollama/LFM endpoint")
                ServiceStatusRow("OmniRoute (:20128)", uiState.health.omniRouteOnline, "Optional router endpoint")
                ServiceStatusRow("jarvis_web.py (:${uiState.settings.webPort})", uiState.health.webServerOnline, "Optional Termux coding bridge")
                ServiceStatusRow("jarvis_http_bridge.py (:${uiState.settings.bridgePort})", uiState.health.httpBridgeOnline, "Optional REST /chat bridge")

                Spacer(Modifier.height(10.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onStartStack,
                        colors = ButtonDefaults.buttonColors(containerColor = theme.accent, contentColor = theme.onAccent),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("engine_start_stack_button")
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Start Bridge", style = MaterialTheme.typography.labelLarge)
                    }

                    OutlinedButton(
                        onClick = onLaunchInteractiveUi,
                        border = BorderStroke(1.dp, theme.accent),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("engine_launch_tui_button")
                    ) {
                        Icon(Icons.Filled.Terminal, contentDescription = null, tint = theme.accent, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("jarvis_ui.py", style = MaterialTheme.typography.labelLarge, color = theme.accent)
                    }
                }

                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onOpenTermux,
                    border = BorderStroke(1.dp, theme.edge),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("engine_open_termux_button")
                ) {
                    Icon(Icons.Filled.Launch, contentDescription = null, tint = InkSecondary, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.action_open_termux), color = InkPrimary)
                }

                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = dirField,
                    onValueChange = { dirField = it },
                    label = { Text("Termux Coding Directory", style = MaterialTheme.typography.labelSmall) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall.copy(color = InkPrimary),
                    colors = fieldColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_jarvis_dir_field")
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = webPortField,
                        onValueChange = { webPortField = it.filter(Char::isDigit) },
                        label = { Text("Web Port", style = MaterialTheme.typography.labelSmall) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        textStyle = MaterialTheme.typography.bodySmall.copy(color = InkPrimary),
                        colors = fieldColors,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("settings_web_port_field")
                    )
                    OutlinedTextField(
                        value = bridgePortField,
                        onValueChange = { bridgePortField = it.filter(Char::isDigit) },
                        label = { Text("Bridge Port", style = MaterialTheme.typography.labelSmall) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        textStyle = MaterialTheme.typography.bodySmall.copy(color = InkPrimary),
                        colors = fieldColors,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("settings_bridge_port_field")
                    )
                }
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        onSaveEndpoints(
                            dirField,
                            webPortField.toIntOrNull() ?: 8765,
                            bridgePortField.toIntOrNull() ?: 21339
                        )
                    },
                    border = BorderStroke(1.dp, theme.accent),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("save_endpoints_button")
                ) {
                    Icon(Icons.Filled.Save, contentDescription = null, tint = theme.accent, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Save Coding Workspace", color = theme.accent)
                }
            }
        }

        // Native screen capture, accessibility control and local Telecom calling companion.
        item {
            SectionCard(
                title = "ANDROID DEVICE CONTROLS",
                subtitle = "Screen casting, accessibility control and local JARVIS Phone calls",
                accent = theme.accent,
                edge = theme.edge
            ) {
                OutlinedButton(
                    onClick = onOpenDeviceControls,
                    border = BorderStroke(1.dp, theme.accent),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().testTag("engine_open_device_controls_button")
                ) {
                    Icon(Icons.Filled.Launch, contentDescription = null, tint = theme.accent, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Open Device Controls", color = theme.accent)
                }
            }
        }

        // Section 5: One-Time Termux Coding Setup Snippet
        item {
            val setupSnippet = """
mkdir -p ~/.termux && grep -q 'allow-external-apps=true' ~/.termux/termux.properties 2>/dev/null || echo 'allow-external-apps=true' >> ~/.termux/termux.properties
termux-reload-settings
            """.trimIndent()

            SectionCard(
                title = "ONE-TIME TERMUX CODING PERMISSION",
                subtitle = "Required only so JARVIS can run coding & git commands in Termux",
                accent = theme.accent,
                edge = theme.edge,
                trailing = {
                    IconButton(
                        onClick = { clipboard.setText(AnnotatedString(setupSnippet)) },
                        modifier = Modifier.testTag("copy_termux_setup_button")
                    ) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = "Copy Termux setup command", tint = theme.accent)
                    }
                }
            ) {
                Surface(
                    color = Color(0xFF050708),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, theme.edge)
                ) {
                    Text(
                        text = setupSnippet,
                        style = MaterialTheme.typography.bodySmall,
                        color = theme.replyText,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ApiKeyField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    visible: Boolean,
    onToggleVisible: () -> Unit,
    onClear: () -> Unit,
    fieldColors: androidx.compose.material3.TextFieldColors,
    tag: String
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
        placeholder = { Text(placeholder, style = MaterialTheme.typography.bodySmall, color = InkSecondary) },
        singleLine = true,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        textStyle = MaterialTheme.typography.bodySmall.copy(color = InkPrimary),
        colors = fieldColors,
        trailingIcon = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (value.isNotEmpty()) {
                    IconButton(onClick = onClear) {
                        Icon(
                            imageVector = Icons.Filled.Clear,
                            contentDescription = "Clear API key",
                            tint = AlertCrimson,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                IconButton(onClick = onToggleVisible) {
                    Icon(
                        imageVector = if (visible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                        contentDescription = if (visible) "Hide API key" else "Show API key",
                        tint = InkSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag)
    )
}

@Composable
private fun SectionCard(
    title: String,
    subtitle: String,
    accent: Color,
    edge: Color,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit
) {
    Surface(
        color = CarbonSurface,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, edge),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.labelLarge, color = accent, fontWeight = FontWeight.Bold)
                    Text(subtitle, style = MaterialTheme.typography.labelSmall, color = InkSecondary)
                }
                trailing?.invoke()
            }
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun ServiceStatusRow(
    name: String,
    online: Boolean,
    detail: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (online) StatusOnline else AlertCrimson.copy(alpha = 0.75f))
            )
            Spacer(Modifier.width(8.dp))
            Column {
                Text(name, style = MaterialTheme.typography.bodySmall, color = InkPrimary)
                Text(detail, style = MaterialTheme.typography.labelSmall, color = InkSecondary)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (online) {
                Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = StatusOnline, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(
                text = if (online) "ONLINE" else "OFFLINE",
                style = MaterialTheme.typography.labelSmall,
                color = if (online) StatusOnline else StatusWarn,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    accent: Color,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, color = InkPrimary)
            Text(text = subtitle, style = MaterialTheme.typography.labelSmall, color = InkSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = ObsidianBg,
                checkedTrackColor = accent
            )
        )
    }
}

@Composable
private fun VoicePresetStrip(
    title: String,
    presets: List<VoicePresetOption>,
    selectedId: String,
    accent: Color,
    onAccent: Color,
    edge: Color,
    tagPrefix: String,
    onSelect: (String) -> Unit
) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelSmall,
        color = accent,
        fontWeight = FontWeight.Bold
    )
    Spacer(Modifier.height(6.dp))
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(presets) { voice ->
            val sel = selectedId.equals(voice.id, ignoreCase = true)
            Surface(
                onClick = { onSelect(voice.id) },
                shape = RoundedCornerShape(8.dp),
                color = if (sel) accent else CarbonElevated,
                border = BorderStroke(1.dp, if (sel) accent else edge),
                modifier = Modifier.testTag("${tagPrefix}_${voice.id}")
            ) {
                Text(
                    text = voice.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (sel) onAccent else InkSecondary,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }
    }
}

