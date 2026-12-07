package com.example.viewmodel

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.CodingTaskClassifier
import com.example.ai.JarvisProviderClient
import com.example.automation.AndroidAutomationExecutor
import com.example.automation.AutomationOutcome
import com.example.data.JarvisSettingsRepository
import com.example.data.ProviderApiKeys
import com.example.data.ProviderSecretStore
import com.example.data.UserMemoryExtractor
import com.example.integrations.AppConnectorId
import com.example.integrations.AppConnectorsEngine
import com.example.model.ChatMessage
import com.example.model.JarvisAiProvider
import com.example.model.JarvisPresenceState
import com.example.model.JarvisSettings
import com.example.model.JarvisTab
import com.example.model.JarvisThemeId
import com.example.model.LogLevel
import com.example.model.LogSource
import com.example.model.MemoryFact
import com.example.model.PendingApproval
import com.example.model.ScheduledTaskItem
import com.example.model.ServiceHealth
import com.example.model.SttEngine
import com.example.model.TerminalLogEntry
import com.example.model.TtsProvider
import com.example.network.JarvisLocalClient
import com.example.overlay.BubbleUiSnapshot
import com.example.overlay.JarvisBubbleBus
import com.example.rag.LocalRagKnowledgeHub
import com.example.rag.RagDocument
import com.example.rag.RagSearchHit
import com.example.termux.TermuxBridge
import com.example.termux.TermuxCommandResult
import com.example.voice.AndroidSpeechController
import com.example.voice.JarvisAudioRecorder
import com.example.voice.JarvisTtsController
import com.example.voice.NativeVoiceOption
import com.example.voice.TtsDownloadProgress
import com.example.voice.TtsModelManager
import com.example.voice.TtsPackStatus
import com.example.voice.VoiceSessionMode
import com.example.voice.WakeWordEngine
import com.example.voice.WakeWordFilter
import com.example.whatsapp.BaileysBridgeStatus
import com.example.whatsapp.JarvisBaileysBridgeClient
import com.example.whatsapp.JarvisWhatsAppAlertNotifier
import com.example.whatsapp.JarvisWhatsAppBridgeService
import com.example.whatsapp.PendingWhatsAppReply
import com.example.whatsapp.WhatsAppActivityEntry
import com.example.whatsapp.WhatsAppAutoReplyBus
import com.example.whatsapp.WhatsAppAutoReplyConfig
import com.example.whatsapp.WhatsAppContextTurn
import com.example.whatsapp.WhatsAppOutgoingDispatcher
import com.example.whatsapp.WhatsAppOutgoingResult
import com.example.whatsapp.WhatsAppTransportMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

private const val TAG = "JarvisViewModel"

data class JarvisUiState(
    val activeTab: JarvisTab = JarvisTab.HUD,
    val presenceState: JarvisPresenceState = JarvisPresenceState.STANDBY,
    val settings: JarvisSettings = JarvisSettings(),
    val providerKeys: ProviderApiKeys = ProviderApiKeys(),
    val isTestingProvider: Boolean = false,
    val providerTestResult: String? = null,
    val providerTestSuccess: Boolean = false,
    val health: ServiceHealth = ServiceHealth(),
    val messages: List<ChatMessage> = emptyList(),
    val logs: List<TerminalLogEntry> = emptyList(),
    val memories: List<MemoryFact> = emptyList(),
    val scheduledTasks: List<ScheduledTaskItem> = emptyList(),
    val availableNativeVoices: List<NativeVoiceOption> = emptyList(),
    val ttsPackStatuses: Map<TtsProvider, TtsPackStatus> = emptyMap(),
    val ttsDownloadProgress: TtsDownloadProgress? = null,
    val logFilter: LogSource? = null,
    val pendingApprovals: List<PendingApproval> = emptyList(),
    val isListening: Boolean = false,
    val isSpeaking: Boolean = false,
    val isBusy: Boolean = false,
    val wakeWordActive: Boolean = false,
    val voiceSessionMode: VoiceSessionMode = VoiceSessionMode.OFF,
    val conversationSecondsRemaining: Int = 0,
    val isBubbleActive: Boolean = false,
    val liveAudioLevel: Float = 0f,
    val partialTranscript: String = "",
    val activeTtsLabel: String = "",
    val autoScrollLogs: Boolean = true,
    val statusBanner: String? = null,
    // Local RAG Knowledge Hub
    val ragDocuments: List<RagDocument> = emptyList(),
    val ragSearchResults: List<RagSearchHit> = emptyList(),
    val ragStatusMessage: String? = null,
    // Official Host-Pinned App Connectors
    val connectedConnectors: Set<String> = emptySet(),
    val gmailAddress: String = "",
    val connectorTestStatus: Map<String, String> = emptyMap(),
    val testingConnectorKey: String? = null,
    // WhatsApp Auto-Reply (DMs Only + Selected Groups Discussion + Direct Baileys Bridge)
    val whatsAppConfig: WhatsAppAutoReplyConfig = WhatsAppAutoReplyConfig(),
    val whatsAppListenerConnected: Boolean = false,
    val baileysStatus: BaileysBridgeStatus = BaileysBridgeStatus(),
    val whatsAppDiscoveredGroups: List<String> = emptyList(),
    val whatsAppPendingReplies: List<PendingWhatsAppReply> = emptyList(),
    val whatsAppActivity: List<WhatsAppActivityEntry> = emptyList()
) {
    val inVoiceConversation: Boolean
        get() = voiceSessionMode == VoiceSessionMode.CONVO_USER_SPEAKING ||
            voiceSessionMode == VoiceSessionMode.CONVO_TIMEOUT_WINDOW ||
            voiceSessionMode == VoiceSessionMode.CONVO_ASSISTANT_BUSY ||
            conversationSecondsRemaining > 0
}

/**
 * Coordinates JARVIS completely standalone on Android 10+:
 *  - User-configured AI providers (Groq with key rotation, Local AI, OmniRoute, Custom)
 *    running natively via OkHttp without bundled developer credentials.
 *  - All 7 JARVIS neural TTS engines & offline Android TTS (no Termux).
 *  - Native Live STT, Groq Whisper Turbo STT, and hands-free "Hey Jarvis" wake word (no Termux).
 *  - Native Android 10+ intents, automations, scheduler, and persistent memory (no Termux).
 *  - Termux is connected ONLY for coding, shell, git, and repository tasks.
 */
class JarvisViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsRepo = JarvisSettingsRepository(application)
    private val secretStore = ProviderSecretStore(application)
    private val termuxBridge = TermuxBridge(application)
    private val localClient = JarvisLocalClient()
    private val providerClient = JarvisProviderClient()
    private val audioRecorder = JarvisAudioRecorder()
    private val androidSpeech = AndroidSpeechController(application)
    private val automationExecutor = AndroidAutomationExecutor(application)
    private val ttsModelManager = TtsModelManager(application)
    private val ragHub = LocalRagKnowledgeHub(application)
    private val connectorsEngine = AppConnectorsEngine(secretStore)
    private val baileysClient = JarvisBaileysBridgeClient()
    private val whatsAppOutgoing = WhatsAppOutgoingDispatcher(application, secretStore)

    @Volatile
    private var openConversationAfterTts = false

    @Volatile
    private var didApplyInitialWakeSetting = false

    private val ttsController = JarvisTtsController(application, ttsModelManager) { speaking, label ->
        if (speaking) {
            wakeWordEngine.enterAssistantBusy()
            _uiState.update { state ->
                state.copy(
                    isSpeaking = true,
                    isListening = false,
                    activeTtsLabel = label,
                    presenceState = JarvisPresenceState.SPEAKING
                )
            }
        } else {
            val shouldOpenConversation = openConversationAfterTts
            openConversationAfterTts = false
            _uiState.update { state ->
                state.copy(
                    isSpeaking = false,
                    activeTtsLabel = "",
                    presenceState = when {
                        shouldOpenConversation -> JarvisPresenceState.LISTENING
                        state.isListening -> JarvisPresenceState.LISTENING
                        state.isBusy -> JarvisPresenceState.THINKING
                        else -> JarvisPresenceState.STANDBY
                    }
                )
            }
            if (shouldOpenConversation) {
                openNaturalConversationWindow()
            } else if (_uiState.value.wakeWordActive) {
                wakeWordEngine.returnToWakeStandby()
            }
        }
    }

    private val wakeWordEngine = WakeWordEngine(
        context = application,
        onWakeDetected = { inlineCommand ->
            if (inlineCommand != null) {
                appendLog(LogSource.VOICE_STT, LogLevel.SUCCESS, "Wake word + command: \"$inlineCommand\"")
                sendCommand(inlineCommand, fromVoice = true)
            } else {
                val ack = WakeWordEngine.randomWakeAck()
                appendLog(LogSource.VOICE_STT, LogLevel.SUCCESS, "Wake word detected -> \"$ack\"")
                _uiState.update {
                    it.copy(
                        presenceState = JarvisPresenceState.LISTENING,
                        partialTranscript = "Yes, sir — listening…"
                    )
                }
                if (_uiState.value.settings.autoSpeakReplies) {
                    openConversationAfterTts = true
                    speakReply(ack)
                } else {
                    openNaturalConversationWindow()
                }
            }
        },
        onFollowUpCommand = { command ->
            appendLog(LogSource.VOICE_STT, LogLevel.SUCCESS, "Conversation turn: \"$command\"")
            _uiState.update { it.copy(isListening = false, liveAudioLevel = 0f, partialTranscript = "") }
            sendCommand(command, fromVoice = true)
        },
        onSessionStateChanged = { mode, seconds ->
            _uiState.update { state ->
                val activeConvoListen = (mode == VoiceSessionMode.CONVO_USER_SPEAKING ||
                    mode == VoiceSessionMode.CONVO_TIMEOUT_WINDOW) &&
                    !state.isSpeaking && !state.isBusy
                val manualMicActive = voiceJob?.isActive == true
                state.copy(
                    voiceSessionMode = mode,
                    conversationSecondsRemaining = if (mode == VoiceSessionMode.CONVO_TIMEOUT_WINDOW) seconds else 0,
                    isListening = activeConvoListen || (state.isListening && manualMicActive),
                    presenceState = when {
                        state.isSpeaking -> JarvisPresenceState.SPEAKING
                        state.isBusy -> JarvisPresenceState.THINKING
                        activeConvoListen -> JarvisPresenceState.LISTENING
                        else -> JarvisPresenceState.STANDBY
                    }
                )
            }
        },
        onConversationEnded = { byVoiceExit ->
            _uiState.update { state ->
                state.copy(
                    voiceSessionMode = if (state.wakeWordActive) VoiceSessionMode.WAKEWORD_STANDBY else VoiceSessionMode.OFF,
                    conversationSecondsRemaining = 0,
                    isListening = false,
                    liveAudioLevel = 0f,
                    partialTranscript = "",
                    presenceState = when {
                        state.isSpeaking -> JarvisPresenceState.SPEAKING
                        state.isBusy -> JarvisPresenceState.THINKING
                        else -> JarvisPresenceState.STANDBY
                    }
                )
            }
            if (byVoiceExit && _uiState.value.settings.autoSpeakReplies) {
                openConversationAfterTts = false
                speakReply("Standing by, sir.")
            }
        },
        onRmsLevel = { lvl ->
            _uiState.update { it.copy(liveAudioLevel = lvl) }
        },
        onPartialText = { partial ->
            _uiState.update { it.copy(partialTranscript = partial) }
        },
        onLog = { msg ->
            appendLog(LogSource.VOICE_STT, LogLevel.INFO, msg)
        }
    )

    private val _uiState = MutableStateFlow(JarvisUiState())
    val uiState: StateFlow<JarvisUiState> = _uiState.asStateFlow()

    private val logIdSeq = AtomicLong(1L)
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val scheduledJobs = ConcurrentHashMap<String, Job>()

    private var voiceJob: Job? = null

    private val bubbleDelegate = object : JarvisBubbleBus.ActionDelegate {
        override fun onBubbleToggleVoice() = toggleVoiceInput()
        override fun onBubbleInterruptTts() = interruptTts()
        override fun onBubbleSendCommand(command: String) = sendCommand(command, fromVoice = false)
        override fun onBubbleToggleWakeWord() = setHandsFreeWakeWord(!_uiState.value.wakeWordActive)
    }

    init {
        val initialKeys = secretStore.currentKeys()
        val initialWaConfig = WhatsAppAutoReplyBus.ensureLoaded(application)
        _uiState.update {
            it.copy(
                providerKeys = initialKeys,
                isBubbleActive = JarvisBubbleBus.isServiceRunning.value,
                health = it.health.copy(
                    groqKeyCount = initialKeys.groqKeyCount,
                    knowledgeHubOnline = true
                ),
                ragDocuments = ragHub.currentDocuments(),
                connectedConnectors = secretStore.connectedConnectorsFlow.value,
                gmailAddress = secretStore.getGmailAddress(),
                whatsAppConfig = initialWaConfig,
                whatsAppListenerConnected = WhatsAppAutoReplyBus.isListenerConnected.value,
                baileysStatus = WhatsAppAutoReplyBus.baileysStatus.value
            )
        }
        if (initialWaConfig.enabled &&
            initialWaConfig.transportMode != WhatsAppTransportMode.AUTO_NATIVE &&
            initialWaConfig.baileysBridgeUrl.isNotBlank()
        ) {
            runCatching { JarvisWhatsAppBridgeService.start(application) }
        }
        appendLog(
            LogSource.SYSTEM,
            LogLevel.INFO,
            "JARVIS standalone ready (Groq keys=${initialKeys.groqKeyCount} · Local RAG · 6 Connectors · WhatsApp Auto-Reply · Floating Bubble)"
        )
        JarvisBubbleBus.actionDelegate = bubbleDelegate
        observeBubbleSync()
        observeSettings()
        observeProviderKeys()
        observeMemories()
        observeChatHistory()
        observeAutomationHub()
        startHealthLoop()
        refreshNativeVoicesDelayed()
    }

    private fun observeAutomationHub() {
        viewModelScope.launch {
            ragHub.documentsFlow.collect { docs ->
                _uiState.update {
                    it.copy(
                        ragDocuments = docs,
                        health = it.health.copy(knowledgeHubOnline = true)
                    )
                }
            }
        }
        viewModelScope.launch {
            secretStore.connectedConnectorsFlow.collect { connected ->
                _uiState.update { it.copy(connectedConnectors = connected) }
            }
        }
        viewModelScope.launch {
            secretStore.gmailAddressFlow.collect { email ->
                _uiState.update { it.copy(gmailAddress = email) }
            }
        }
        viewModelScope.launch {
            WhatsAppAutoReplyBus.configFlow.collect { cfg ->
                _uiState.update { it.copy(whatsAppConfig = cfg) }
            }
        }
        viewModelScope.launch {
            WhatsAppAutoReplyBus.isListenerConnected.collect { active ->
                _uiState.update { it.copy(whatsAppListenerConnected = active) }
            }
        }
        viewModelScope.launch {
            WhatsAppAutoReplyBus.baileysStatus.collect { st ->
                _uiState.update { it.copy(baileysStatus = st) }
            }
        }
        viewModelScope.launch {
            WhatsAppAutoReplyBus.discoveredGroups.collect { groups ->
                _uiState.update { it.copy(whatsAppDiscoveredGroups = groups) }
            }
        }
        viewModelScope.launch {
            WhatsAppAutoReplyBus.pendingReplies.collect { pending ->
                _uiState.update { it.copy(whatsAppPendingReplies = pending) }
            }
        }
        viewModelScope.launch {
            WhatsAppAutoReplyBus.userAlerts.collect { alert ->
                val who = if (alert.isGroup) "${alert.senderName} in ${alert.chatTitle}" else alert.chatTitle
                val question = alert.questionForUser.ifBlank {
                    "$who wrote: \"${alert.incomingText}\". What would you like me to reply?"
                }
                val draftHint = if (alert.draftReply.isNotBlank()) {
                    "\nSuggested reply: \"${alert.draftReply}\""
                } else {
                    ""
                }
                val chatPrompt = "[WhatsApp · ${alert.category.badge}]\n$question$draftHint\n" +
                    "(Type or say \"reply ...\" to send, or tap I'll Handle It above.)"
                appendAssistantReply(chatPrompt, "whatsapp-alert", 0L)
                _uiState.update { it.copy(statusBanner = "WhatsApp (${alert.category.badge}): $who needs your input") }
                appendLog(LogSource.AUTOMATION, LogLevel.WARN, "WhatsApp paused [${alert.category.badge}] for $who — asking user")

                val st = _uiState.value
                if (st.settings.autoSpeakReplies && !st.isSpeaking && !st.isListening && !st.isBusy) {
                    val spoken = "Sir, $who on WhatsApp needs your input. $question"
                    speakReply(spoken)
                }
            }
        }
        viewModelScope.launch {
            WhatsAppAutoReplyBus.activityLog.collect { items ->
                _uiState.update { it.copy(whatsAppActivity = items) }
            }
        }
    }

    private fun observeBubbleSync() {
        viewModelScope.launch {
            JarvisBubbleBus.isServiceRunning.collect { running ->
                _uiState.update { it.copy(isBubbleActive = running) }
            }
        }
        viewModelScope.launch {
            _uiState.collect { state ->
                val lastUser = state.messages.lastOrNull { it.role == "user" }?.text.orEmpty()
                val lastAssistant = state.messages.lastOrNull { it.role != "user" }?.text.orEmpty()
                val providerName = when (state.settings.aiProvider) {
                    JarvisAiProvider.GROQ -> "GROQ · ${state.settings.ttsProvider.displayName}"
                    JarvisAiProvider.LOCAL -> "LOCAL AI · ${state.settings.ttsProvider.displayName}"
                    JarvisAiProvider.OMNIROUTE -> "OMNIROUTE · ${state.settings.ttsProvider.displayName}"
                    JarvisAiProvider.CUSTOM -> "${state.settings.customProviderName} · ${state.settings.ttsProvider.displayName}"
                }
                JarvisBubbleBus.publishSnapshot(
                    BubbleUiSnapshot(
                        themeId = state.settings.themeId,
                        presenceState = state.presenceState,
                        audioLevel = state.liveAudioLevel,
                        isListening = state.isListening,
                        isSpeaking = state.isSpeaking,
                        isBusy = state.isBusy,
                        wakeWordActive = state.wakeWordActive,
                        inVoiceConversation = state.inVoiceConversation,
                        conversationSecondsRemaining = state.conversationSecondsRemaining,
                        partialTranscript = state.partialTranscript,
                        lastUserText = lastUser,
                        lastReplyText = lastAssistant,
                        providerBadge = providerName
                    )
                )
            }
        }
    }

    fun setFloatingBubbleEnabled(enable: Boolean): Boolean {
        val app = getApplication<Application>()
        return if (enable) {
            val started = JarvisBubbleBus.startBubble(app)
            if (started) {
                appendLog(LogSource.SYSTEM, LogLevel.SUCCESS, "Floating JARVIS bubble enabled over other apps")
                _uiState.update { it.copy(isBubbleActive = true, statusBanner = "Floating JARVIS bubble active over other apps") }
            }
            started
        } else {
            JarvisBubbleBus.stopBubble(app)
            appendLog(LogSource.SYSTEM, LogLevel.INFO, "Floating JARVIS bubble hidden")
            _uiState.update { it.copy(isBubbleActive = false, statusBanner = "Floating JARVIS bubble hidden") }
            true
        }
    }

    private fun observeProviderKeys() {
        viewModelScope.launch {
            secretStore.keysFlow.collect { keys ->
                _uiState.update {
                    it.copy(
                        providerKeys = keys,
                        health = it.health.copy(groqKeyCount = keys.groqKeyCount)
                    )
                }
            }
        }
    }

    private fun refreshNativeVoicesDelayed() {
        viewModelScope.launch {
            delay(1_200L)
            val voices = ttsController.getAvailableEnglishVoices()
            _uiState.update { it.copy(availableNativeVoices = voices) }
        }
    }

    private fun observeSettings() {
        viewModelScope.launch {
            settingsRepo.settingsFlow.collect { loaded ->
                ttsController.setPreferredNativeVoice(loaded.nativeVoiceName)
                val packs = ttsModelManager.allPackStatuses(loaded.sherpaVoice, loaded.piperVoice)
                _uiState.update { it.copy(settings = loaded, ttsPackStatuses = packs) }
                if (!didApplyInitialWakeSetting) {
                    didApplyInitialWakeSetting = true
                    if (loaded.handsFreeWakeWord && hasMicPermission() && wakeWordEngine.isAvailable()) {
                        _uiState.update { it.copy(wakeWordActive = true) }
                        wakeWordEngine.startWakeStandby(loaded.wakeWordPhrase)
                    }
                }
            }
        }
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(getApplication(), Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun openNaturalConversationWindow() {
        if (!hasMicPermission() || !wakeWordEngine.isAvailable()) {
            if (_uiState.value.wakeWordActive) wakeWordEngine.returnToWakeStandby()
            return
        }
        _uiState.update {
            it.copy(
                isListening = true,
                voiceSessionMode = VoiceSessionMode.CONVO_TIMEOUT_WINDOW,
                conversationSecondsRemaining = (WakeWordEngine.CONVERSATION_TIMEOUT_MS / 1000L).toInt(),
                presenceState = JarvisPresenceState.LISTENING
            )
        }
        wakeWordEngine.startPostTurnTimeoutWindow(WakeWordEngine.CONVERSATION_TIMEOUT_MS)
    }

    fun endVoiceConversation() {
        openConversationAfterTts = false
        audioRecorder.requestStop()
        androidSpeech.stopListening()
        wakeWordEngine.endConversation(byVoiceExit = false)
        _uiState.update {
            it.copy(
                isListening = false,
                voiceSessionMode = if (it.wakeWordActive) VoiceSessionMode.WAKEWORD_STANDBY else VoiceSessionMode.OFF,
                conversationSecondsRemaining = 0,
                liveAudioLevel = 0f,
                partialTranscript = "",
                presenceState = if (it.isBusy) JarvisPresenceState.THINKING else JarvisPresenceState.STANDBY
            )
        }
    }

    private fun finishVoiceTurn(replyToSpeak: String?, fromVoice: Boolean) {
        val speakEnabled = _uiState.value.settings.autoSpeakReplies
        if (speakEnabled && !replyToSpeak.isNullOrBlank()) {
            openConversationAfterTts = fromVoice
            speakReply(replyToSpeak)
        } else if (fromVoice) {
            openNaturalConversationWindow()
        } else if (_uiState.value.wakeWordActive) {
            wakeWordEngine.returnToWakeStandby()
        }
    }

    private fun observeMemories() {
        viewModelScope.launch {
            settingsRepo.memoriesFlow.collect { list ->
                _uiState.update { it.copy(memories = list) }
            }
        }
    }

    private fun observeChatHistory() {
        viewModelScope.launch {
            settingsRepo.chatHistoryFlow.collect { persisted ->
                if (persisted.isNotEmpty() && !_uiState.value.isBusy) {
                    val cur = _uiState.value.messages
                    if (cur.isEmpty() || persisted.lastOrNull()?.id != cur.lastOrNull()?.id) {
                        _uiState.update { it.copy(messages = persisted) }
                    }
                }
            }
        }
    }

    private fun persistChatHistoryAsync() {
        val snapshot = _uiState.value.messages.filterNot { it.text == "Thinking…" }
        viewModelScope.launch {
            settingsRepo.saveChatHistory(snapshot)
        }
    }

    private fun startHealthLoop() {
        viewModelScope.launch {
            while (isActive) {
                refreshHealth(silent = true)
                delay(10_000L)
            }
        }
    }

    fun selectTab(tab: JarvisTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(statusBanner = null) }
    }

    fun setLogFilter(source: LogSource?) {
        _uiState.update { it.copy(logFilter = source) }
    }

    fun toggleAutoScrollLogs() {
        _uiState.update { it.copy(autoScrollLogs = !it.autoScrollLogs) }
    }

    fun clearLogs() {
        _uiState.update { it.copy(logs = emptyList()) }
        appendLog(LogSource.SYSTEM, LogLevel.INFO, "Terminal log buffer cleared.")
    }

    fun selectAiProvider(provider: JarvisAiProvider) {
        viewModelScope.launch {
            settingsRepo.updateAiProvider(provider)
            _uiState.update { it.copy(providerTestResult = null) }
            appendLog(LogSource.AI, LogLevel.INFO, "AI provider -> ${provider.displayName}")
        }
    }

    fun saveAiProviderConfig(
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
    ) {
        viewModelScope.launch {
            settingsRepo.updateAiProviderConfig(
                groqBaseUrl = groqBaseUrl,
                groqModel = groqModel,
                localBaseUrl = localBaseUrl,
                localModel = localModel,
                omniRouteBaseUrl = omniRouteBaseUrl,
                omniRouteModel = omniRouteModel,
                customProviderName = customProviderName,
                customBaseUrl = customBaseUrl,
                customModel = customModel
            )
            secretStore.saveAll(
                groqKeysRaw = groqKeysRaw,
                localApiKey = localApiKey,
                omniRouteApiKey = omniRouteApiKey,
                customApiKey = customApiKey
            )
            val keyCount = secretStore.currentKeys().groqKeyCount
            _uiState.update {
                it.copy(
                    providerTestResult = "Saved provider settings (encrypted on-device).",
                    providerTestSuccess = true
                )
            }
            appendLog(LogSource.AI, LogLevel.SUCCESS, "Saved AI provider config in Engine Settings (Groq keys=$keyCount).")
            refreshHealth(silent = true)
        }
    }

    fun clearProviderKey(provider: JarvisAiProvider) {
        val slot = when (provider) {
            JarvisAiProvider.GROQ -> ProviderSecretStore.KEY_GROQ
            JarvisAiProvider.LOCAL -> ProviderSecretStore.KEY_LOCAL
            JarvisAiProvider.OMNIROUTE -> ProviderSecretStore.KEY_OMNIROUTE
            JarvisAiProvider.CUSTOM -> ProviderSecretStore.KEY_CUSTOM
        }
        secretStore.clearKey(slot)
        _uiState.update {
            it.copy(
                providerTestResult = "Cleared ${provider.displayName} API key.",
                providerTestSuccess = true
            )
        }
        appendLog(LogSource.AI, LogLevel.INFO, "Cleared API key for ${provider.displayName}.")
    }

    fun testAiProviderConnection(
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
    ) {
        viewModelScope.launch {
            // Save latest edits first so testing always checks what the user sees on screen
            settingsRepo.updateAiProviderConfig(
                groqBaseUrl = groqBaseUrl,
                groqModel = groqModel,
                localBaseUrl = localBaseUrl,
                localModel = localModel,
                omniRouteBaseUrl = omniRouteBaseUrl,
                omniRouteModel = omniRouteModel,
                customProviderName = customProviderName,
                customBaseUrl = customBaseUrl,
                customModel = customModel
            )
            secretStore.saveAll(
                groqKeysRaw = groqKeysRaw,
                localApiKey = localApiKey,
                omniRouteApiKey = omniRouteApiKey,
                customApiKey = customApiKey
            )

            val activeSettings = _uiState.value.settings.copy(
                groqBaseUrl = groqBaseUrl.trim().trimEnd('/').ifEmpty { JarvisAiProvider.GROQ.defaultBaseUrl },
                groqModel = groqModel.trim().ifEmpty { JarvisAiProvider.GROQ.defaultModel },
                localBaseUrl = localBaseUrl.trim().trimEnd('/').ifEmpty { JarvisAiProvider.LOCAL.defaultBaseUrl },
                localModel = localModel.trim().ifEmpty { JarvisAiProvider.LOCAL.defaultModel },
                omniRouteBaseUrl = omniRouteBaseUrl.trim().trimEnd('/').ifEmpty { JarvisAiProvider.OMNIROUTE.defaultBaseUrl },
                omniRouteModel = omniRouteModel.trim().ifEmpty { JarvisAiProvider.OMNIROUTE.defaultModel },
                customProviderName = customProviderName.trim().ifEmpty { "Custom AI" },
                customBaseUrl = customBaseUrl.trim().trimEnd('/'),
                customModel = customModel.trim()
            )
            val keys = secretStore.currentKeys()

            _uiState.update {
                it.copy(
                    isTestingProvider = true,
                    providerTestResult = "Testing ${activeSettings.aiProvider.displayName}…",
                    providerTestSuccess = true
                )
            }

            val res = providerClient.testConnection(activeSettings, keys)
            res.onSuccess { msg ->
                _uiState.update {
                    it.copy(
                        isTestingProvider = false,
                        providerTestResult = msg,
                        providerTestSuccess = true
                    )
                }
                appendLog(LogSource.AI, LogLevel.SUCCESS, "Provider test OK: $msg")
            }.onFailure { err ->
                val msg = err.message ?: "Connection failed"
                _uiState.update {
                    it.copy(
                        isTestingProvider = false,
                        providerTestResult = msg,
                        providerTestSuccess = false
                    )
                }
                appendLog(LogSource.AI, LogLevel.WARN, "Provider test failed: $msg")
            }
        }
    }

    fun saveCodingTemplate(template: String) {
        viewModelScope.launch {
            settingsRepo.updateCodingTemplate(template)
            appendLog(LogSource.TERMUX, LogLevel.SUCCESS, "Coding CLI template -> $template")
        }
    }

    fun selectTheme(theme: JarvisThemeId) {
        viewModelScope.launch {
            settingsRepo.updateTheme(theme)
            _uiState.update { it.copy(settings = it.settings.copy(themeId = theme)) }
            appendLog(LogSource.SYSTEM, LogLevel.INFO, "Orb style -> ${theme.displayName} (${theme.shape.name.lowercase()})")
        }
    }

    fun cycleTheme() {
        val list = JarvisThemeId.entries
        val currentIdx = list.indexOf(_uiState.value.settings.themeId)
        val next = list[(currentIdx + 1) % list.size]
        selectTheme(next)
    }

    fun selectTtsProvider(provider: TtsProvider) {
        viewModelScope.launch {
            settingsRepo.updateTtsProvider(provider)
            refreshTtsPackStatuses()
            appendLog(LogSource.VOICE_TTS, LogLevel.INFO, "Voice engine -> ${provider.displayName}")
        }
    }

    fun selectEdgeVoice(voiceId: String) {
        viewModelScope.launch {
            settingsRepo.updateEdgeVoiceName(voiceId)
            appendLog(LogSource.VOICE_TTS, LogLevel.INFO, "Edge Neural voice -> $voiceId")
        }
    }

    fun selectKittenVoice(voiceId: String) {
        viewModelScope.launch {
            settingsRepo.updateKittenVoice(voiceId)
            appendLog(LogSource.VOICE_TTS, LogLevel.INFO, "KittenTTS Pico voice -> $voiceId")
        }
    }

    fun selectKokoroVoice(voiceId: String) {
        viewModelScope.launch {
            settingsRepo.updateKokoroVoice(voiceId)
            appendLog(LogSource.VOICE_TTS, LogLevel.INFO, "Kokoro-82M voice -> $voiceId")
        }
    }

    fun selectSherpaVoice(voiceId: String) {
        viewModelScope.launch {
            settingsRepo.updateSherpaVoice(voiceId)
            refreshTtsPackStatuses()
            appendLog(LogSource.VOICE_TTS, LogLevel.INFO, "Sherpa / ZIP-Say voice -> $voiceId")
        }
    }

    fun selectPiperVoice(voiceId: String) {
        viewModelScope.launch {
            settingsRepo.updatePiperVoice(voiceId)
            refreshTtsPackStatuses()
            appendLog(LogSource.VOICE_TTS, LogLevel.INFO, "Piper VITS voice -> $voiceId")
        }
    }

    fun savePhononConfig(voice: String, baseUrl: String) {
        viewModelScope.launch {
            settingsRepo.updatePhononConfig(voice, baseUrl)
            appendLog(LogSource.VOICE_TTS, LogLevel.SUCCESS, "Phonon config -> $voice @ $baseUrl")
        }
    }

    fun downloadTtsPack(provider: TtsProvider) {
        val s = _uiState.value.settings
        val hint = when (provider) {
            TtsProvider.SHERPA, TtsProvider.SAY -> s.sherpaVoice
            TtsProvider.PIPER -> s.piperVoice
            else -> ""
        }
        viewModelScope.launch {
            appendLog(LogSource.VOICE_TTS, LogLevel.INFO, "Downloading ${provider.displayName} (${provider.approxSizeLabel})…")
            val res = ttsModelManager.ensurePackDownloaded(provider, hint) { prog ->
                _uiState.update { it.copy(ttsDownloadProgress = prog) }
            }
            _uiState.update { it.copy(ttsDownloadProgress = null) }
            refreshTtsPackStatuses()
            res.onSuccess {
                appendLog(LogSource.VOICE_TTS, LogLevel.SUCCESS, "${provider.displayName} ONNX pack installed offline.")
            }.onFailure { err ->
                val msg = err.message ?: "Voice pack download failed"
                appendLog(LogSource.VOICE_TTS, LogLevel.ERROR, msg)
                _uiState.update { it.copy(statusBanner = msg) }
            }
        }
    }

    fun deleteTtsPack(provider: TtsProvider) {
        ttsModelManager.deletePack(provider)
        refreshTtsPackStatuses()
        appendLog(LogSource.VOICE_TTS, LogLevel.INFO, "Removed cached ONNX files for ${provider.displayName}.")
    }

    private fun refreshTtsPackStatuses() {
        val s = _uiState.value.settings
        val packs = ttsModelManager.allPackStatuses(s.sherpaVoice, s.piperVoice)
        _uiState.update { it.copy(ttsPackStatuses = packs) }
    }

    fun selectNativeVoice(voiceName: String) {
        viewModelScope.launch {
            settingsRepo.updateNativeVoiceName(voiceName)
            ttsController.setPreferredNativeVoice(voiceName)
            appendLog(LogSource.VOICE_TTS, LogLevel.INFO, "Offline Android voice -> ${voiceName.ifBlank { "Auto en-GB" }}")
        }
    }

    fun selectSttEngine(engine: SttEngine) {
        viewModelScope.launch {
            settingsRepo.updateSttEngine(engine)
            appendLog(LogSource.VOICE_STT, LogLevel.INFO, "STT engine -> ${engine.displayName}")
        }
    }

    fun setHandsFreeWakeWord(enable: Boolean) {
        viewModelScope.launch {
            settingsRepo.updateToggles(handsFreeWakeWord = enable)
        }
        if (enable) {
            if (!hasMicPermission()) {
                _uiState.update {
                    it.copy(
                        wakeWordActive = false,
                        statusBanner = "Grant Microphone permission to enable \"Hey Jarvis\" wake word."
                    )
                }
                return
            }
            if (!wakeWordEngine.isAvailable()) {
                _uiState.update {
                    it.copy(
                        wakeWordActive = false,
                        statusBanner = "Android SpeechRecognizer is unavailable on this device for hands-free wake word."
                    )
                }
                return
            }
            _uiState.update { it.copy(wakeWordActive = true) }
            wakeWordEngine.startWakeStandby(_uiState.value.settings.wakeWordPhrase)
        } else {
            openConversationAfterTts = false
            wakeWordEngine.stopAll()
            _uiState.update {
                it.copy(
                    wakeWordActive = false,
                    voiceSessionMode = VoiceSessionMode.OFF,
                    conversationSecondsRemaining = 0,
                    isListening = false,
                    partialTranscript = "",
                    liveAudioLevel = 0f
                )
            }
            appendLog(LogSource.VOICE_STT, LogLevel.INFO, "Hands-free wake-word stopped.")
        }
    }

    fun saveEndpoints(jarvisDir: String, webPort: Int, bridgePort: Int) {
        viewModelScope.launch {
            settingsRepo.updateEndpoints(jarvisDir, webPort, bridgePort)
            localClient.clearToken()
            appendLog(LogSource.TERMUX, LogLevel.SUCCESS, "Saved Termux coding workspace: $jarvisDir (:$webPort / :$bridgePort)")
            refreshHealth(silent = false)
        }
    }

    fun updateToggles(
        autoSpeakReplies: Boolean? = null,
        stripWakeWord: Boolean? = null,
        autoTailLogs: Boolean? = null,
        fallbackAndroidTts: Boolean? = null
    ) {
        viewModelScope.launch {
            settingsRepo.updateToggles(autoSpeakReplies, stripWakeWord, autoTailLogs, fallbackAndroidTts)
        }
    }

    fun clearAllMemories() {
        viewModelScope.launch {
            settingsRepo.clearMemories(null)
            appendLog(LogSource.AUTOMATION, LogLevel.INFO, "Cleared all saved personal & project memories.")
        }
    }

    fun cancelScheduledTask(id: String) {
        scheduledJobs.remove(id)?.cancel()
        _uiState.update { cur -> cur.copy(scheduledTasks = cur.scheduledTasks.filterNot { it.id == id }) }
        appendLog(LogSource.AUTOMATION, LogLevel.INFO, "Cancelled scheduled automation [$id].")
    }

    fun refreshHealth(silent: Boolean = false) {
        viewModelScope.launch {
            val s = _uiState.value.settings
            val groqKeys = secretStore.currentKeys().groqKeyCount
            val termuxInstalled = termuxBridge.isTermuxInstalled()
            val termuxApiInstalled = termuxBridge.isTermuxApiInstalled()
            val localPort = extractLocalPort(s.localBaseUrl, 11434)
            val omniPort = extractLocalPort(s.omniRouteBaseUrl, 20128)
            val localAiUp = localPort != null && localClient.probeTcpPort(localPort)
            val omniUp = omniPort != null && localClient.probeTcpPort(omniPort)
            val webOnline = localClient.probeTcpPort(s.webPort)
            val bridgeHealth = localClient.checkBridgeHealth(s.bridgePort)

            _uiState.update { cur ->
                cur.copy(
                    health = cur.health.copy(
                        termuxInstalled = termuxInstalled,
                        termuxApiInstalled = termuxApiInstalled,
                        groqKeyCount = groqKeys,
                        localAiOnline = localAiUp,
                        omniRouteOnline = omniUp,
                        webServerOnline = webOnline,
                        httpBridgeOnline = bridgeHealth.isSuccess,
                        lastCheckedMs = System.currentTimeMillis()
                    )
                )
            }

            if (!silent) {
                val summary = "AI=${s.aiProvider.envKey.uppercase()} (GroqKeys=$groqKeys, LocalAI=${if (localAiUp) "UP" else "OFF"}, Omni=${if (omniUp) "UP" else "OFF"}) | " +
                    "Termux Coding=${if (termuxInstalled) "READY" else "NOT INSTALLED"}"
                appendLog(LogSource.SERVICES, LogLevel.SUCCESS, summary)
            }
        }
    }

    fun startJarvisStack() {
        viewModelScope.launch {
            val s = _uiState.value.settings
            appendLog(LogSource.TERMUX, LogLevel.INFO, "Starting optional Termux coding bridge in ${s.jarvisDir}...")
            _uiState.update { it.copy(presenceState = JarvisPresenceState.THINKING, isBusy = true) }
            val res = termuxBridge.startJarvisStack(s.jarvisDir, s.webPort, s.bridgePort)
            _uiState.update { it.copy(isBusy = false, presenceState = JarvisPresenceState.STANDBY) }

            res.onSuccess { cmd ->
                logTermuxCommandResult(cmd, "startJarvisStack")
                delay(1_000L)
                refreshHealth(silent = false)
            }.onFailure { err ->
                appendLog(LogSource.TERMUX, LogLevel.ERROR, err.message ?: "Failed to start Termux coding bridge")
                _uiState.update { it.copy(statusBanner = err.message) }
            }
        }
    }

    fun launchInteractiveTermuxUi() {
        viewModelScope.launch {
            val dir = _uiState.value.settings.jarvisDir
            appendLog(LogSource.TERMUX, LogLevel.INFO, "Opening Termux session in $dir")
            termuxBridge.launchInteractiveJarvisUi(dir).onFailure { err ->
                appendLog(LogSource.TERMUX, LogLevel.ERROR, err.message ?: "Cannot open Termux")
                _uiState.update { it.copy(statusBanner = err.message) }
            }
        }
    }

    fun openTermux() {
        termuxBridge.openTermuxApp()
            .onSuccess { appendLog(LogSource.TERMUX, LogLevel.INFO, "Opened Termux app.") }
            .onFailure { err ->
                appendLog(LogSource.TERMUX, LogLevel.ERROR, err.message ?: "Termux not installed")
                _uiState.update { it.copy(statusBanner = err.message) }
            }
    }

    fun sendCommand(rawInput: String, fromVoice: Boolean = false) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return

        val s = _uiState.value.settings
        val processed = if (fromVoice && s.stripWakeWord) {
            WakeWordFilter.cleanWakePhrase(trimmed, s.wakeWordPhrase).ifEmpty { trimmed }
        } else {
            trimmed
        }

        // Pause mic cleanly while JARVIS processes this command
        wakeWordEngine.enterAssistantBusy()

        // 1. Local HUD state preview & theme slash commands (matching jarvis_ui.py)
        when (processed.lowercase(Locale.US)) {
            "/standby", "/listening", "/thinking", "/speaking", "/alert" -> {
                val targetState = JarvisPresenceState.fromWire(processed.removePrefix("/"))
                _uiState.update { it.copy(presenceState = targetState) }
                appendLog(LogSource.SYSTEM, LogLevel.INFO, "Orb state -> ${targetState.label}")
                finishVoiceTurn(null, fromVoice = false)
                return
            }

            "/theme" -> {
                cycleTheme()
                val nowTheme = _uiState.value.settings.themeId
                val reply = "Switched orb style to ${nowTheme.displayName}."
                appendAssistantReply(reply, "hud", 1L)
                finishVoiceTurn(reply, fromVoice = fromVoice)
                return
            }
        }
        if (processed.startsWith("/theme ", ignoreCase = true)) {
            val themeName = processed.substringAfter("/theme ").trim()
            val resolved = JarvisThemeId.fromWire(themeName)
            selectTheme(resolved)
            val reply = "Switched orb style to ${resolved.displayName}."
            appendAssistantReply(reply, "hud", 1L)
            finishVoiceTurn(reply, fromVoice = fromVoice)
            return
        }

        val userMsg = ChatMessage(
            id = "u_${System.currentTimeMillis()}",
            role = "user",
            text = processed,
            timestampMs = System.currentTimeMillis(),
            transport = if (fromVoice) "voice/${s.sttEngine.id}" else "prompt"
        )
        _uiState.update {
            it.copy(
                messages = it.messages + userMsg,
                presenceState = JarvisPresenceState.THINKING,
                isBusy = true,
                isListening = false,
                partialTranscript = ""
            )
        }

        viewModelScope.launch {
            val startMs = System.currentTimeMillis()

            // 1b. Direct voice/chat response to a pending WhatsApp consent/context question
            if (handlePendingWhatsAppCommandIfMatched(processed, fromVoice, startMs)) {
                _uiState.update { it.copy(isBusy = false, presenceState = JarvisPresenceState.STANDBY) }
                return@launch
            }

            // 2. Standalone persistent /remember, /project, /memory, natural "remember that..." & auto durable facts
            if (handleMemoryCommandIfMatched(processed, fromVoice)) {
                _uiState.update { it.copy(isBusy = false, presenceState = JarvisPresenceState.STANDBY) }
                return@launch
            }
            val passiveFacts = UserMemoryExtractor.extractDurableFacts(processed)
            if (passiveFacts.isNotEmpty()) {
                passiveFacts.forEach { fact -> settingsRepo.addMemory(fact.scope, fact.text) }
                appendLog(LogSource.AUTOMATION, LogLevel.INFO, "Permanently remembered ${passiveFacts.size} user fact(s)")
            }

            // 2b. Smart outgoing WhatsApp commands ("WhatsApp Rahul saying...", "Send WhatsApp to Mom...")
            when (val waOut = whatsAppOutgoing.tryHandleOutgoingCommand(processed, _uiState.value.memories)) {
                is WhatsAppOutgoingResult.Handled -> {
                    val latency = System.currentTimeMillis() - startMs
                    _uiState.update { it.copy(isBusy = false, presenceState = JarvisPresenceState.STANDBY) }
                    appendLog(LogSource.AUTOMATION, LogLevel.SUCCESS, waOut.logDetail)
                    appendAssistantReply(waOut.reply, "whatsapp:send", latency)
                    finishVoiceTurn(waOut.reply, fromVoice = fromVoice)
                    return@launch
                }
                WhatsAppOutgoingResult.NotMatched -> Unit
            }
            if (processed.startsWith("/rag ", ignoreCase = true)) {
                val query = processed.substringAfter("/rag ").trim()
                val hits = ragHub.search(query, limit = 5)
                val latency = System.currentTimeMillis() - startMs
                val reply = if (hits.isEmpty()) {
                    "No Local RAG matches found for \"$query\". Import documents or notes in Automate → Local RAG."
                } else {
                    "Local RAG results for \"$query\":\n" + hits.mapIndexed { idx, hit ->
                        "${idx + 1}. [${hit.documentName} #${hit.chunkNo + 1}] ${hit.content.take(240)}"
                    }.joinToString("\n\n")
                }
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        presenceState = JarvisPresenceState.STANDBY,
                        ragSearchResults = hits
                    )
                }
                appendLog(LogSource.AUTOMATION, LogLevel.SUCCESS, "Local RAG search '$query' -> ${hits.size} hits")
                appendAssistantReply(reply, "local-rag", latency)
                val spoken = if (hits.isEmpty()) "No local documents matched that query."
                else "Found ${hits.size} matching excerpts in your local knowledge hub."
                finishVoiceTurn(spoken, fromVoice = fromVoice)
                return@launch
            }

            // 3. Standalone Android 10+ Native Intents & Automations (no Termux)
            when (val auto = automationExecutor.tryHandle(processed)) {
                is AutomationOutcome.Handled -> {
                    val latency = System.currentTimeMillis() - startMs
                    _uiState.update { it.copy(isBusy = false, presenceState = JarvisPresenceState.STANDBY) }
                    appendLog(LogSource.AUTOMATION, LogLevel.SUCCESS, auto.logDetail)
                    appendAssistantReply(auto.reply, "android:${auto.category}", latency)
                    finishVoiceTurn(auto.reply, fromVoice = fromVoice)
                    return@launch
                }

                is AutomationOutcome.ScheduleRequest -> {
                    val latency = System.currentTimeMillis() - startMs
                    _uiState.update { it.copy(isBusy = false, presenceState = JarvisPresenceState.STANDBY) }
                    scheduleNativeAutomation(auto)
                    appendAssistantReply(auto.reply, "android:scheduler", latency)
                    finishVoiceTurn(auto.reply, fromVoice = fromVoice)
                    return@launch
                }

                AutomationOutcome.NotMatched -> Unit
            }

            // 3b. Official Host-Pinned App Connectors (Gmail, GitHub, Reddit, YouTube, Meta, LinkedIn — no Termux)
            val connectorResult = connectorsEngine.tryExecuteNaturalCommand(processed)
            if (connectorResult != null) {
                val latency = System.currentTimeMillis() - startMs
                _uiState.update { it.copy(isBusy = false, presenceState = JarvisPresenceState.STANDBY) }
                connectorResult.onSuccess { res ->
                    appendLog(LogSource.AUTOMATION, LogLevel.SUCCESS, "Connector [${res.connector.displayName}] OK")
                    appendAssistantReply(res.summary, "connector:${res.connector.key}", latency)
                    finishVoiceTurn(res.summary.lineSequence().take(3).joinToString(". "), fromVoice = fromVoice)
                }.onFailure { err ->
                    val msg = err.message ?: "App connector request failed."
                    appendLog(LogSource.AUTOMATION, LogLevel.WARN, msg)
                    appendAssistantReply(msg, "connector:error", latency)
                    finishVoiceTurn(msg, fromVoice = fromVoice)
                }
                return@launch
            }

            // 4. ONLY coding/shell/git/repository tasks route to Termux!
            val isCodingTask = CodingTaskClassifier.isCodingOrTermuxTask(processed)
            if (isCodingTask) {
                val termuxCommand = CodingTaskClassifier.stripExplicitPrefix(processed)
                val handledByTermux = dispatchCodingTaskToTermux(termuxCommand, startMs, fromVoice)
                if (handledByTermux) return@launch
            }

            // 5. All non-coding requests (or coding fallback if Termux isn't installed) run
            //    natively using the exact Termux AI provider stack (Groq / Local / OmniRoute / Custom)
            //    with automatic Local RAG grounding and zero Termux dependency!
            runNativeAiProvider(processed, isCodingFallback = isCodingTask, startMs = startMs, fromVoice = fromVoice)
        }
    }

    private suspend fun handleMemoryCommandIfMatched(input: String, fromVoice: Boolean): Boolean {
        val lower = input.lowercase(Locale.US)
        return when {
            lower.startsWith("/remember ") -> {
                val fact = input.substring(10).trim()
                settingsRepo.addMemory("personal", fact)
                val reply = "Saved to personal memory: $fact"
                appendLog(LogSource.AUTOMATION, LogLevel.SUCCESS, "/remember -> $fact")
                appendAssistantReply(reply, "memory", 2L)
                finishVoiceTurn(reply, fromVoice = fromVoice)
                true
            }

            lower.startsWith("/project ") -> {
                val fact = input.substring(9).trim()
                settingsRepo.addMemory("project", fact)
                val reply = "Saved to project memory: $fact"
                appendLog(LogSource.AUTOMATION, LogLevel.SUCCESS, "/project -> $fact")
                appendAssistantReply(reply, "memory", 2L)
                finishVoiceTurn(reply, fromVoice = fromVoice)
                true
            }

            lower == "/memory clear" -> {
                settingsRepo.clearMemories(null)
                val reply = "Cleared all saved personal and project memory."
                appendLog(LogSource.AUTOMATION, LogLevel.INFO, reply)
                appendAssistantReply(reply, "memory", 2L)
                finishVoiceTurn(reply, fromVoice = fromVoice)
                true
            }

            lower == "/memory" || lower == "/memory personal" || lower == "/memory project" -> {
                val scopeFilter = when (lower) {
                    "/memory personal" -> "personal"
                    "/memory project" -> "project"
                    else -> null
                }
                val facts = _uiState.value.memories.filter { scopeFilter == null || it.scope == scopeFilter }
                val reply = if (facts.isEmpty()) {
                    "No saved memories yet. Use /remember <fact> or /project <fact>."
                } else {
                    facts.joinToString("\n") { "• [${it.scope}] ${it.text}" }
                }
                appendLog(LogSource.AUTOMATION, LogLevel.INFO, "Loaded ${facts.size} memory items")
                appendAssistantReply(reply, "memory", 2L)
                finishVoiceTurn(if (facts.isEmpty()) reply else "You have ${facts.size} saved memory items.", fromVoice = fromVoice)
                true
            }

            else -> {
                val naturalFact = UserMemoryExtractor.extractExplicitNaturalRemember(input)
                if (naturalFact != null) {
                    settingsRepo.addMemory("personal", naturalFact)
                    val reply = "Got it — I'll permanently remember that: $naturalFact"
                    appendLog(LogSource.AUTOMATION, LogLevel.SUCCESS, "Natural remember -> $naturalFact")
                    appendAssistantReply(reply, "memory", 2L)
                    finishVoiceTurn(reply, fromVoice = fromVoice)
                    true
                } else {
                    false
                }
            }
        }
    }

    private fun scheduleNativeAutomation(req: AutomationOutcome.ScheduleRequest) {
        val id = "auto_${System.currentTimeMillis()}"
        val item = ScheduledTaskItem(
            id = id,
            command = req.commandToRun,
            triggerAtMs = System.currentTimeMillis() + req.delayMs,
            label = req.label
        )
        _uiState.update { it.copy(scheduledTasks = it.scheduledTasks + item) }
        appendLog(LogSource.AUTOMATION, LogLevel.INFO, "Armed automation [$id] in ${req.delayMs / 1000}s -> ${req.commandToRun}")

        val job = viewModelScope.launch {
            delay(req.delayMs)
            scheduledJobs.remove(id)
            _uiState.update { cur -> cur.copy(scheduledTasks = cur.scheduledTasks.filterNot { it.id == id }) }
            if (req.commandToRun.startsWith("REMINDER: ")) {
                val msg = req.commandToRun.removePrefix("REMINDER: ").trim()
                val announcement = "Reminder: $msg"
                appendLog(LogSource.AUTOMATION, LogLevel.SUCCESS, announcement)
                appendAssistantReply(announcement, "scheduler", 0L)
                speakReply(announcement)
            } else {
                appendLog(LogSource.AUTOMATION, LogLevel.SUCCESS, "Executing scheduled automation -> ${req.commandToRun}")
                sendCommand(req.commandToRun, fromVoice = false)
            }
        }
        scheduledJobs[id] = job
    }

    /**
     * Termux is connected ONLY for coding tasks:
     * 1) Direct shell/git/python/build commands -> Termux bash in `jarvisDir`
     * 2) Coding agent requests -> `JARVIS_CODING_COMMAND` (`claude -p {prompt}` / `codex`)
     *    or `jarvis_http_bridge.py` / `jarvis_bridge.py` if configured.
     */
    private suspend fun dispatchCodingTaskToTermux(command: String, startMs: Long, fromVoice: Boolean): Boolean {
        val s = _uiState.value.settings
        if (!termuxBridge.isTermuxInstalled()) {
            appendLog(
                LogSource.TERMUX,
                LogLevel.WARN,
                "Coding task detected, but Termux is not installed — answering with standalone AI provider."
            )
            return false
        }

        appendLog(LogSource.TERMUX, LogLevel.INFO, "Coding task -> Termux (${s.jarvisDir})")

        // 1) Direct shell commands (git, python, pytest, gradle, ls, etc.)
        if (isDirectShellCommand(command)) {
            appendLog(LogSource.TERMUX, LogLevel.INFO, "$ $command")
            val res = termuxBridge.runBash(
                script = command,
                workdir = s.jarvisDir,
                label = "Coding Shell",
                background = true,
                awaitResult = true,
                timeoutMs = 40_000L
            )
            val latency = System.currentTimeMillis() - startMs
            _uiState.update { it.copy(isBusy = false, presenceState = JarvisPresenceState.STANDBY) }
            res.onSuccess { cmd ->
                logTermuxCommandResult(cmd, command)
                val out = buildString {
                    if (!cmd?.stdout.isNullOrBlank()) append(cmd!!.stdout.trim())
                    if (!cmd?.stderr.isNullOrBlank()) {
                        if (isNotEmpty()) append("\n")
                        append(cmd!!.stderr.trim())
                    }
                }.ifBlank { "Command exited with code ${cmd?.exitCode ?: 0}." }
                appendAssistantReply(out, "termux:shell", latency)
                val spoken = if (cmd?.isSuccess == true) "Coding shell command completed." else "The shell command returned an error."
                finishVoiceTurn(spoken, fromVoice = fromVoice)
            }.onFailure { err ->
                appendLog(LogSource.TERMUX, LogLevel.ERROR, err.message ?: "Termux coding shell failed")
                appendSystemNote("Termux coding error: ${err.message}")
                finishVoiceTurn(null, fromVoice = false)
            }
            return true
        }

        // 2) Coding Agent CLI (exact `JARVIS_CODING_COMMAND` from .env.example: e.g. `claude -p {prompt}`)
        if (s.codingCommandTemplate.isNotBlank()) {
            appendLog(LogSource.TERMUX, LogLevel.INFO, "Running coding agent: ${s.codingCommandTemplate}")
            val agentRes = termuxBridge.runCodingAgent(s.jarvisDir, s.codingCommandTemplate, command)
            val latency = System.currentTimeMillis() - startMs
            val cmd = agentRes.getOrNull()
            if (agentRes.isSuccess && cmd != null && cmd.isSuccess && cmd.stdout.isNotBlank()) {
                logTermuxCommandResult(cmd, "coding-agent")
                _uiState.update { it.copy(isBusy = false, presenceState = JarvisPresenceState.STANDBY) }
                val out = cmd.stdout.trim()
                appendAssistantReply(out, "termux:coding", latency)
                finishVoiceTurn("Coding task completed in Termux.", fromVoice = fromVoice)
                return true
            }
        }

        // 3) Fallback to jarvis_bridge.py in Termux if installed
        val cliRes = termuxBridge.dispatchViaJarvisBridge(s.jarvisDir, command)
        val latency = System.currentTimeMillis() - startMs
        val cliCmd = cliRes.getOrNull()
        if (cliRes.isSuccess && cliCmd != null && cliCmd.isSuccess && cliCmd.stdout.isNotBlank()) {
            logTermuxCommandResult(cliCmd, "jarvis_bridge.py")
            _uiState.update { it.copy(isBusy = false, presenceState = JarvisPresenceState.STANDBY) }
            val out = cliCmd.stdout.trim()
            appendAssistantReply(out, "termux:coding", latency)
            finishVoiceTurn(out, fromVoice = fromVoice)
            return true
        }

        appendLog(
            LogSource.TERMUX,
            LogLevel.WARN,
            "Termux coding CLI unavailable — falling back to standalone AI provider."
        )
        return false
    }

    private fun isDirectShellCommand(cmd: String): Boolean {
        val lower = cmd.lowercase(Locale.US)
        return listOf(
            "git ", "ls", "pwd", "cat ", "grep ", "find ", "ps ", "python ", "python3 ",
            "pytest", "pip ", "pkg ", "npm ", "node ", "gradle ", "tail ", "head ", "curl ", "bash ", "sh "
        ).any { lower == it.trim() || lower.startsWith(it) }
    }

    /**
     * Runs the user's configured AI provider natively on Android (ZERO bundled developer credentials):
     *   1) Selected provider: Groq, Local AI, OmniRoute, or Custom OpenAI-compatible.
     *   2) Matches `JARVIS_AI_FALLBACK_PROVIDER=local` if Groq fails and Local AI is reachable.
     *   3) Guides the user to add their own key or local server in the Engine tab if none is configured.
     */
    private suspend fun runNativeAiProvider(prompt: String, isCodingFallback: Boolean, startMs: Long, fromVoice: Boolean) {
        val s = _uiState.value.settings
        val streamId = "ai_${System.currentTimeMillis()}"
        val activeModelLabel = when (s.aiProvider) {
            JarvisAiProvider.GROQ -> "groq/${s.groqModel}"
            JarvisAiProvider.LOCAL -> "local/${s.localModel}"
            JarvisAiProvider.OMNIROUTE -> "omniroute/${s.omniRouteModel}"
            JarvisAiProvider.CUSTOM -> "custom/${s.customModel.ifBlank { "model" }}"
        }

        val ragContext = ragHub.buildRagPromptContext(prompt, maxHits = 4)
        if (ragContext.isNotBlank()) {
            appendLog(LogSource.AUTOMATION, LogLevel.INFO, "Grounded AI prompt with Local RAG knowledge excerpts")
        }

        val effectivePrompt = buildString {
            if (ragContext.isNotBlank()) {
                append(ragContext)
                append("\n\nUser request:\n")
            }
            append(prompt)
            if (isCodingFallback) {
                append("\n(Note: Termux coding runtime is not connected right now, so provide the exact code or commands clearly.)")
            }
        }

        val placeholder = ChatMessage(
            id = streamId,
            role = "assistant",
            text = "Thinking…",
            timestampMs = System.currentTimeMillis(),
            transport = activeModelLabel
        )
        _uiState.update { it.copy(messages = it.messages + placeholder) }

        // Drop the "Thinking…" placeholder AND the current user turn (which is sent as `prompt`)
        // so we never send two consecutive `role: "user"` messages to the LLM.
        val recentHistory = _uiState.value.messages.dropLast(2)
        val memories = _uiState.value.memories

        // Step A: Try the user's configured AI provider directly on Android (from Engine Settings)
        val keys = secretStore.currentKeys()
        val canTrySelected = when (s.aiProvider) {
            JarvisAiProvider.GROQ -> keys.groqKeyCount > 0
            JarvisAiProvider.CUSTOM -> s.customBaseUrl.isNotBlank() && s.customModel.isNotBlank()
            JarvisAiProvider.LOCAL, JarvisAiProvider.OMNIROUTE -> true
        }

        var lastProviderError: String? = null
        if (canTrySelected) {
            appendLog(LogSource.AI, LogLevel.INFO, "Streaming directly via $activeModelLabel (standalone, no Termux)")
            val primaryRes = providerClient.streamChat(
                settings = s,
                apiKeys = keys,
                prompt = effectivePrompt,
                recentMessages = recentHistory,
                memories = memories,
                onPartialText = { partial -> updateStreamingBubble(streamId, partial) }
            )
            if (primaryRes.isSuccess) {
                val res = primaryRes.getOrThrow()
                completeStreamMessage(
                    streamId = streamId,
                    text = res.text,
                    transport = "${res.providerLabel}/${res.modelUsed}",
                    usageSummary = res.usageSummary,
                    startMs = startMs,
                    fromVoice = fromVoice
                )
                return
            } else {
                lastProviderError = primaryRes.exceptionOrNull()?.message ?: "Provider request failed"
                appendLog(LogSource.AI, LogLevel.WARN, "$activeModelLabel failed ($lastProviderError)")
            }
        }

        // Step B: If Groq was primary and Local AI (Ollama :11434) is online, match JARVIS_AI_FALLBACK_PROVIDER=local
        if (s.aiProvider == JarvisAiProvider.GROQ && _uiState.value.health.localAiOnline) {
            val localSettings = s.copy(aiProvider = JarvisAiProvider.LOCAL)
            appendLog(LogSource.AI, LogLevel.INFO, "Falling back to Local AI (${s.localModel})")
            val localRes = providerClient.streamChat(
                settings = localSettings,
                apiKeys = keys,
                prompt = effectivePrompt,
                recentMessages = recentHistory,
                memories = memories,
                onPartialText = { partial -> updateStreamingBubble(streamId, partial) }
            )
            if (localRes.isSuccess) {
                val res = localRes.getOrThrow()
                completeStreamMessage(
                    streamId = streamId,
                    text = res.text,
                    transport = "local/${res.modelUsed}",
                    usageSummary = res.usageSummary,
                    startMs = startMs,
                    fromVoice = fromVoice
                )
                return
            }
        }

        // Step C: No bundled developer keys — instruct user cleanly to configure their own provider in Engine tab
        val setupMessage = if (!canTrySelected) {
            when (s.aiProvider) {
                JarvisAiProvider.GROQ ->
                    "No Groq API key is configured yet. Open the Engine tab to add your own Groq API key, or switch to Local AI / OmniRoute / Custom provider."
                JarvisAiProvider.CUSTOM ->
                    "Custom AI provider is incomplete. Open the Engine tab to set your Base URL, Model, and API key."
                else ->
                    "AI provider is not configured. Open the Engine tab to configure your provider."
            }
        } else {
            "Could not reach $activeModelLabel: ${lastProviderError ?: "Check your API key, URL, or network in the Engine tab."}"
        }
        failStreamMessage(streamId, setupMessage)
    }

    private fun updateStreamingBubble(streamId: String, partial: String) {
        val visiblePartial = partial.replace(Regex("""\[REMEMBER\|[^\]]*]"""), "").trimEnd()
        _uiState.update { cur ->
            cur.copy(
                messages = cur.messages.map { m ->
                    if (m.id == streamId) m.copy(text = visiblePartial) else m
                }
            )
        }
    }

    private fun completeStreamMessage(
        streamId: String,
        text: String,
        transport: String,
        usageSummary: String,
        startMs: Long,
        fromVoice: Boolean
    ) {
        val cleaned = UserMemoryExtractor.parseAndStripAiMemoryTags(text)
        if (cleaned.aiMemories.isNotEmpty()) {
            viewModelScope.launch {
                cleaned.aiMemories.forEach { mem ->
                    settingsRepo.addMemory(mem.scope, mem.text)
                }
            }
            appendLog(LogSource.AUTOMATION, LogLevel.INFO, "JARVIS permanently saved ${cleaned.aiMemories.size} fact(s) from chat")
        }
        val finalText = cleaned.visibleText
        val latency = System.currentTimeMillis() - startMs
        _uiState.update { cur ->
            cur.copy(
                isBusy = false,
                presenceState = JarvisPresenceState.STANDBY,
                health = if (usageSummary.isNotBlank()) cur.health.copy(tokenUsageText = usageSummary) else cur.health,
                messages = cur.messages.map { m ->
                    if (m.id == streamId) {
                        m.copy(text = finalText, transport = transport, latencyMs = latency)
                    } else {
                        m
                    }
                }
            )
        }
        persistChatHistoryAsync()
        appendLog(LogSource.AI, LogLevel.SUCCESS, "$transport replied (${latency}ms, ${finalText.length} chars)")
        finishVoiceTurn(finalText, fromVoice = fromVoice)
    }

    private fun failStreamMessage(streamId: String, errorText: String) {
        appendLog(LogSource.AI, LogLevel.ERROR, errorText)
        _uiState.update { cur ->
            cur.copy(
                isBusy = false,
                presenceState = JarvisPresenceState.ALERT,
                statusBanner = errorText,
                messages = cur.messages.map { m ->
                    if (m.id == streamId) m.copy(role = "system", text = errorText, transport = "error") else m
                }
            )
        }
        if (_uiState.value.wakeWordActive) {
            wakeWordEngine.returnToWakeStandby()
        }
    }

    fun toggleVoiceInput() {
        val cur = _uiState.value
        when {
            cur.isSpeaking -> {
                // Natural barge-in: tap orb while JARVIS is speaking -> mute and listen immediately for 15s
                openConversationAfterTts = true
                interruptTts()
            }
            cur.isListening || cur.inVoiceConversation -> {
                endVoiceConversation()
            }
            else -> {
                startVoiceInput()
            }
        }
    }

    /**
     * 100% standalone STT — zero Termux dependency:
     *  - `ANDROID_LIVE`: real-time Android SpeechRecognizer with partial streaming
     *  - `GROQ_WHISPER`: 16kHz PCM WAV recorded natively -> Groq `whisper-large-v3-turbo`
     *    (auto-falls back to Android Live STT if `GROQ_API_KEYS` is not yet configured)
     */
    fun startVoiceInput() {
        voiceJob?.cancel()
        val s = _uiState.value.settings
        wakeWordEngine.pauseForExternalMic()

        val currentKeys = secretStore.currentKeys()
        val effectiveStt = if (s.sttEngine == SttEngine.GROQ_WHISPER && currentKeys.groqKeyCount == 0) {
            appendLog(LogSource.VOICE_STT, LogLevel.WARN, "Add a Groq API key in Engine Settings for Groq Whisper — using Native Live STT.")
            SttEngine.ANDROID_LIVE
        } else {
            s.sttEngine
        }

        when (effectiveStt) {
            SttEngine.ANDROID_LIVE -> {
                if (!androidSpeech.isAvailable()) {
                    appendLog(LogSource.VOICE_STT, LogLevel.ERROR, "Android SpeechRecognizer unavailable on device.")
                    _uiState.update { it.copy(statusBanner = "Android SpeechRecognizer unavailable.") }
                    return
                }
                _uiState.update {
                    it.copy(
                        isListening = true,
                        presenceState = JarvisPresenceState.LISTENING,
                        partialTranscript = "Listening…"
                    )
                }
                appendLog(LogSource.VOICE_STT, LogLevel.INFO, "Listening via Native Live STT (standalone)")
                androidSpeech.startListening(
                    onRmsChanged = { lvl -> _uiState.update { it.copy(liveAudioLevel = lvl) } },
                    onPartial = { partial -> _uiState.update { it.copy(partialTranscript = partial) } },
                    onResult = { transcript ->
                        _uiState.update { it.copy(isListening = false, liveAudioLevel = 0f, partialTranscript = "") }
                        appendLog(LogSource.VOICE_STT, LogLevel.SUCCESS, "Recognized: \"$transcript\"")
                        sendCommand(transcript, fromVoice = true)
                    },
                    onError = { err ->
                        _uiState.update {
                            it.copy(
                                isListening = false,
                                liveAudioLevel = 0f,
                                partialTranscript = "",
                                presenceState = JarvisPresenceState.STANDBY
                            )
                        }
                        appendLog(LogSource.VOICE_STT, LogLevel.WARN, err)
                        if (_uiState.value.wakeWordActive) wakeWordEngine.returnToWakeStandby()
                    }
                )
            }

            SttEngine.GROQ_WHISPER -> {
                _uiState.update {
                    it.copy(
                        isListening = true,
                        presenceState = JarvisPresenceState.LISTENING,
                        partialTranscript = "Recording 16kHz PCM for Groq Whisper…"
                    )
                }
                voiceJob = viewModelScope.launch {
                    val wavResult = audioRecorder.recordCommandWav(
                        onRmsLevel = { lvl -> _uiState.update { it.copy(liveAudioLevel = lvl) } }
                    )
                    _uiState.update { it.copy(isListening = false, liveAudioLevel = 0f) }

                    wavResult.onFailure { err ->
                        appendLog(LogSource.VOICE_STT, LogLevel.ERROR, "Audio capture failed: ${err.message}")
                        _uiState.update {
                            it.copy(
                                partialTranscript = "",
                                presenceState = JarvisPresenceState.STANDBY,
                                statusBanner = err.message
                            )
                        }
                        if (_uiState.value.wakeWordActive) wakeWordEngine.returnToWakeStandby()
                        return@launch
                    }

                    val wavBytes = wavResult.getOrThrow()
                    _uiState.update {
                        it.copy(
                            presenceState = JarvisPresenceState.THINKING,
                            partialTranscript = "Transcribing via Groq Whisper Turbo…"
                        )
                    }

                    val sttRes = providerClient.transcribeAudioWithGroqWhisper(
                        wavBytes = wavBytes,
                        groqBaseUrl = s.groqBaseUrl,
                        apiKeys = secretStore.currentKeys()
                    )
                    _uiState.update { it.copy(partialTranscript = "") }
                    sttRes.onSuccess { transcript ->
                        if (transcript.isNotEmpty()) {
                            appendLog(LogSource.VOICE_STT, LogLevel.SUCCESS, "Groq Whisper: \"$transcript\"")
                            sendCommand(transcript, fromVoice = true)
                        } else {
                            _uiState.update { it.copy(presenceState = JarvisPresenceState.STANDBY) }
                            if (_uiState.value.wakeWordActive) wakeWordEngine.returnToWakeStandby()
                        }
                    }.onFailure { err ->
                        _uiState.update { it.copy(presenceState = JarvisPresenceState.ALERT, statusBanner = err.message) }
                        appendLog(LogSource.VOICE_STT, LogLevel.ERROR, err.message ?: "Groq Whisper STT failed")
                        if (_uiState.value.wakeWordActive) wakeWordEngine.returnToWakeStandby()
                    }
                }
            }
        }
    }

    fun stopVoiceInput() {
        endVoiceConversation()
    }

    fun speakReply(text: String) {
        val s = _uiState.value.settings
        viewModelScope.launch {
            ttsController.speak(
                text = text,
                settings = s,
                onDownloadProgress = { prog ->
                    _uiState.update { it.copy(ttsDownloadProgress = prog) }
                    if (prog == null) refreshTtsPackStatuses()
                }
            ) { msg, isWarn ->
                appendLog(LogSource.VOICE_TTS, if (isWarn) LogLevel.WARN else LogLevel.INFO, msg)
            }
        }
    }

    fun testTtsVoice() {
        val s = _uiState.value.settings
        val label = when (s.ttsProvider) {
            TtsProvider.EDGE_NEURAL -> "Edge Neural ${s.edgeVoiceName}"
            TtsProvider.KITTEN -> "Kitten Pico ${s.kittenVoice}"
            TtsProvider.KOKORO -> "Kokoro ${s.kokoroVoice}"
            TtsProvider.SHERPA -> "Sherpa ${s.sherpaVoice}"
            TtsProvider.PIPER -> "Piper ${s.piperVoice}"
            TtsProvider.SAY -> "Zip Say ${s.sherpaVoice}"
            TtsProvider.PHONON -> "Phonon ${s.phononVoice}"
            TtsProvider.ANDROID_NEURAL -> "offline British English"
        }
        speakReply("Systems online, sir. Jarvis speech engine calibrated to $label without Termux.")
    }

    fun interruptTts() {
        ttsController.interrupt { msg ->
            appendLog(LogSource.VOICE_TTS, LogLevel.INFO, msg)
        }
    }

    fun decideApproval(approval: PendingApproval, approve: Boolean) {
        viewModelScope.launch {
            val webPort = _uiState.value.settings.webPort
            localClient.decidePending(webPort, approval.kind, approval.code, approve)
                .onSuccess { res ->
                    appendLog(LogSource.JARVIS_WEB, LogLevel.SUCCESS, "Decision recorded: $res")
                    _uiState.update { cur ->
                        cur.copy(pendingApprovals = cur.pendingApprovals.filterNot { it.code == approval.code && it.kind == approval.kind })
                    }
                }
                .onFailure { err ->
                    appendLog(LogSource.JARVIS_WEB, LogLevel.ERROR, "Decision failed: ${err.message}")
                }
        }
    }

    fun clearChatHistory() {
        _uiState.update { it.copy(messages = emptyList()) }
        viewModelScope.launch { settingsRepo.clearChatHistory() }
        appendLog(LogSource.SYSTEM, LogLevel.INFO, "Cleared chat conversation.")
    }

    // -------------------------------------------------------------------------
    // Local RAG Knowledge Hub Actions (Automate Tab)
    // -------------------------------------------------------------------------

    fun importRagDocument(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(ragStatusMessage = "Indexing document into Local RAG…") }
            val res = ragHub.importDocumentUri(uri)
            res.onSuccess { info ->
                _uiState.update { it.copy(ragStatusMessage = info.message) }
                appendLog(LogSource.AUTOMATION, LogLevel.SUCCESS, info.message)
            }.onFailure { err ->
                val msg = err.message ?: "Failed to index document."
                _uiState.update { it.copy(ragStatusMessage = msg, statusBanner = msg) }
                appendLog(LogSource.AUTOMATION, LogLevel.ERROR, msg)
            }
        }
    }

    fun addRagNote(title: String, body: String) {
        viewModelScope.launch {
            val res = ragHub.addNote(title, body)
            res.onSuccess { info ->
                _uiState.update { it.copy(ragStatusMessage = info.message) }
                appendLog(LogSource.AUTOMATION, LogLevel.SUCCESS, info.message)
            }.onFailure { err ->
                val msg = err.message ?: "Could not save Local RAG note."
                _uiState.update { it.copy(ragStatusMessage = msg) }
            }
        }
    }

    fun deleteRagDocument(documentId: Long) {
        viewModelScope.launch {
            ragHub.deleteDocument(documentId)
            _uiState.update {
                it.copy(
                    ragStatusMessage = "Removed document from Local RAG.",
                    ragSearchResults = it.ragSearchResults.filterNot { hit -> hit.documentId == documentId }
                )
            }
            appendLog(LogSource.AUTOMATION, LogLevel.INFO, "Deleted Local RAG document #$documentId")
        }
    }

    fun searchRag(query: String) {
        viewModelScope.launch {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) {
                _uiState.update { it.copy(ragSearchResults = emptyList(), ragStatusMessage = null) }
                return@launch
            }
            val hits = ragHub.search(trimmed, limit = 8)
            _uiState.update {
                it.copy(
                    ragSearchResults = hits,
                    ragStatusMessage = if (hits.isEmpty()) "No local chunks matched \"$trimmed\"." else "Found ${hits.size} ranked chunks."
                )
            }
        }
    }

    // -------------------------------------------------------------------------
    // Official Host-Pinned App Connectors Actions (Automate Tab)
    // -------------------------------------------------------------------------

    fun saveConnectorToken(connector: AppConnectorId, token: String) {
        val clean = token.trim()
        if (clean.isEmpty()) return
        secretStore.saveConnectorToken(connector.key, clean)
        _uiState.update { cur ->
            cur.copy(
                connectorTestStatus = cur.connectorTestStatus + (connector.key to "Encrypted token saved in AndroidKeyStore.")
            )
        }
        appendLog(LogSource.AUTOMATION, LogLevel.SUCCESS, "Saved encrypted token for ${connector.displayName} connector.")
    }

    fun saveGmailCredentials(email: String, appPasswordOrToken: String) {
        val cleanEmail = email.trim()
        val cleanSecret = appPasswordOrToken.trim()
        val isOAuth = cleanSecret.startsWith("ya29.")
        if (!isOAuth && !cleanEmail.contains("@")) {
            _uiState.update { cur ->
                cur.copy(
                    connectorTestStatus = cur.connectorTestStatus + (
                        AppConnectorId.GMAIL.key to "Please enter a valid Gmail address (e.g. you@gmail.com)."
                    )
                )
            }
            return
        }
        secretStore.saveGmailCredentials(cleanEmail, cleanSecret)
        val label = if (cleanEmail.isNotBlank()) {
            "Saved encrypted Gmail credentials ($cleanEmail) — ready for direct TLS IMAP/SMTP."
        } else {
            "Saved encrypted Gmail OAuth2 token."
        }
        _uiState.update { cur ->
            cur.copy(connectorTestStatus = cur.connectorTestStatus + (AppConnectorId.GMAIL.key to label))
        }
        appendLog(LogSource.AUTOMATION, LogLevel.SUCCESS, label)
    }

    fun disconnectConnector(connector: AppConnectorId) {
        secretStore.clearConnectorToken(connector.key)
        _uiState.update { cur ->
            cur.copy(
                connectorTestStatus = cur.connectorTestStatus + (connector.key to "Disconnected & token wiped.")
            )
        }
        appendLog(LogSource.AUTOMATION, LogLevel.INFO, "Disconnected ${connector.displayName} connector.")
    }

    fun testConnector(connector: AppConnectorId) {
        viewModelScope.launch {
            _uiState.update { cur ->
                cur.copy(
                    testingConnectorKey = connector.key,
                    connectorTestStatus = cur.connectorTestStatus + (connector.key to "Testing ${connector.displayName} API…")
                )
            }
            val res = connectorsEngine.testConnector(connector)
            res.onSuccess { actionRes ->
                _uiState.update { cur ->
                    cur.copy(
                        testingConnectorKey = null,
                        connectorTestStatus = cur.connectorTestStatus + (connector.key to actionRes.summary)
                    )
                }
                appendLog(LogSource.AUTOMATION, LogLevel.SUCCESS, "${connector.displayName} live test OK")
            }.onFailure { err ->
                val msg = err.message ?: "Connector test failed."
                _uiState.update { cur ->
                    cur.copy(
                        testingConnectorKey = null,
                        connectorTestStatus = cur.connectorTestStatus + (connector.key to msg)
                    )
                }
                appendLog(LogSource.AUTOMATION, LogLevel.WARN, "${connector.displayName} test failed: $msg")
            }
        }
    }

    // -------------------------------------------------------------------------
    // WhatsApp Auto-Reply Actions (On-Device Direct + Direct Baileys Bridge)
    // -------------------------------------------------------------------------

    fun updateWhatsAppConfig(transform: (WhatsAppAutoReplyConfig) -> WhatsAppAutoReplyConfig) {
        val app = getApplication<Application>()
        WhatsAppAutoReplyBus.updateConfig(app, transform)
        val cfg = WhatsAppAutoReplyBus.configFlow.value
        if (cfg.transportMode == WhatsAppTransportMode.AUTO_NATIVE) {
            JarvisWhatsAppBridgeService.stop(app)
        } else if (cfg.enabled && cfg.baileysBridgeUrl.isNotBlank()) {
            runCatching { JarvisWhatsAppBridgeService.start(app) }
        }
    }

    fun saveBaileysBridgeConfig(url: String, authToken: String) {
        val cleanUrl = url.trim().trimEnd('/')
        WhatsAppAutoReplyBus.updateConfig(getApplication()) { cur ->
            cur.copy(baileysBridgeUrl = cleanUrl)
        }
        if (authToken.isNotBlank()) {
            secretStore.saveBaileysBridgeToken(authToken.trim())
        }
        appendLog(LogSource.AUTOMATION, LogLevel.SUCCESS, "Saved Baileys Bridge endpoint.")
    }

    fun startBaileysBridge() {
        val app = getApplication<Application>()
        val cfg = WhatsAppAutoReplyBus.configFlow.value
        val validRes = runCatching { baileysClient.validateBridgeUrl(cfg.baileysBridgeUrl) }
        validRes.onFailure { err ->
            val msg = err.message ?: "Enter a valid Baileys Bridge URL."
            WhatsAppAutoReplyBus.updateBaileysStatus { it.copy(statusMessage = msg) }
            _uiState.update { it.copy(statusBanner = msg) }
            return
        }
        if (cfg.transportMode == WhatsAppTransportMode.AUTO_NATIVE) {
            WhatsAppAutoReplyBus.updateConfig(app) { it.copy(transportMode = WhatsAppTransportMode.BAILEYS_BRIDGE) }
        }
        runCatching {
            JarvisWhatsAppBridgeService.start(app)
            appendLog(LogSource.AUTOMATION, LogLevel.INFO, "Starting Direct Baileys Bridge background service…")
        }.onFailure { err ->
            val msg = err.message ?: "Could not start Baileys Bridge service."
            WhatsAppAutoReplyBus.updateBaileysStatus { it.copy(statusMessage = msg) }
            _uiState.update { it.copy(statusBanner = msg) }
        }
    }

    fun stopBaileysBridge() {
        JarvisWhatsAppBridgeService.stop(getApplication())
        appendLog(LogSource.AUTOMATION, LogLevel.INFO, "Stopped Direct Baileys Bridge service.")
    }

    fun requestBaileysPairingCode(phoneNumber: String) {
        val cfg = WhatsAppAutoReplyBus.configFlow.value
        val token = secretStore.getBaileysBridgeToken()
        viewModelScope.launch {
            WhatsAppAutoReplyBus.updateBaileysStatus {
                it.copy(statusMessage = "Requesting 8-digit WhatsApp pairing code…")
            }
            val res = baileysClient.requestPairingCode(cfg.baileysBridgeUrl, token, phoneNumber)
            res.onSuccess { code ->
                val msg = "Pairing code ready: $code — enter in WhatsApp → Linked Devices."
                WhatsAppAutoReplyBus.updateBaileysStatus {
                    it.copy(pairingCode = code, statusMessage = msg)
                }
                _uiState.update { it.copy(statusBanner = msg) }
                appendLog(LogSource.AUTOMATION, LogLevel.SUCCESS, "Received Baileys 8-digit pairing code.")
            }.onFailure { err ->
                val msg = err.message ?: "Could not fetch pairing code from Baileys Bridge."
                WhatsAppAutoReplyBus.updateBaileysStatus { it.copy(statusMessage = msg) }
                _uiState.update { it.copy(statusBanner = msg) }
                appendLog(LogSource.AUTOMATION, LogLevel.WARN, msg)
            }
        }
    }

    fun syncBaileysGroups() {
        val cfg = WhatsAppAutoReplyBus.configFlow.value
        val token = secretStore.getBaileysBridgeToken()
        viewModelScope.launch {
            val res = baileysClient.fetchGroups(cfg.baileysBridgeUrl, token)
            res.onSuccess { groups ->
                WhatsAppAutoReplyBus.recordDiscoveredGroups(groups.map { it.name })
                val msg = if (groups.isEmpty()) {
                    "Connected to Baileys Bridge, but no joined WhatsApp groups were returned yet."
                } else {
                    "Synced ${groups.size} WhatsApp groups from Baileys Bridge."
                }
                _uiState.update { it.copy(statusBanner = msg) }
                appendLog(LogSource.AUTOMATION, LogLevel.SUCCESS, msg)
            }.onFailure { err ->
                val msg = err.message ?: "Failed to sync groups from Baileys Bridge."
                _uiState.update { it.copy(statusBanner = msg) }
                appendLog(LogSource.AUTOMATION, LogLevel.WARN, msg)
            }
        }
    }

    fun addSelectedWhatsAppGroup(groupName: String) {
        val clean = groupName.trim()
        if (clean.isEmpty()) return
        WhatsAppAutoReplyBus.updateConfig(getApplication()) { cur ->
            if (cur.selectedGroups.any { it.equals(clean, ignoreCase = true) }) {
                cur
            } else {
                cur.copy(selectedGroups = cur.selectedGroups + clean)
            }
        }
        appendLog(LogSource.AUTOMATION, LogLevel.SUCCESS, "Added WhatsApp group to allowlist: $clean")
    }

    fun removeSelectedWhatsAppGroup(groupName: String) {
        WhatsAppAutoReplyBus.updateConfig(getApplication()) { cur ->
            cur.copy(selectedGroups = cur.selectedGroups.filterNot { it.equals(groupName, ignoreCase = true) })
        }
        appendLog(LogSource.AUTOMATION, LogLevel.INFO, "Removed WhatsApp group from allowlist: $groupName")
    }

    fun approveWhatsAppReply(pendingId: String, customReply: String? = null) {
        val app = getApplication<Application>()
        val pending = WhatsAppAutoReplyBus.pendingReplies.value.firstOrNull { it.id == pendingId }
        val finalReply = customReply?.trim()?.takeIf { it.isNotBlank() } ?: pending?.draftReply?.trim().orEmpty()
        if (pending != null && pending.baileysJid.isNotBlank()) {
            if (finalReply.isBlank()) {
                _uiState.update { it.copy(statusBanner = "Type what you want JARVIS to reply first.") }
                return
            }
            val cfg = WhatsAppAutoReplyBus.configFlow.value
            val token = secretStore.getBaileysBridgeToken()
            viewModelScope.launch {
                val res = baileysClient.sendMessage(cfg.baileysBridgeUrl, token, pending.baileysJid, finalReply)
                res.onSuccess {
                    WhatsAppAutoReplyBus.removePendingReply(pendingId)
                    WhatsAppAutoReplyBus.mergeChatTurns(
                        app,
                        pending.chatKey.ifBlank { pending.baileysJid },
                        listOf(
                            WhatsAppContextTurn(
                                sender = cfg.ownerName,
                                text = finalReply,
                                isOutgoing = true,
                                timestampMs = System.currentTimeMillis()
                            )
                        )
                    )
                    WhatsAppAutoReplyBus.appendActivity(
                        chatTitle = pending.chatTitle,
                        senderName = pending.senderName,
                        isGroup = pending.isGroup,
                        incomingText = pending.incomingText,
                        replyText = finalReply,
                        status = if (pending.isGroup) "REPLIED_BAILEYS_GRP" else "REPLIED_BAILEYS_DM"
                    )
                    JarvisWhatsAppAlertNotifier.cancelAlert(app, pendingId)
                    val msg = "Sent WhatsApp reply to ${pending.chatTitle}: \"$finalReply\""
                    appendLog(LogSource.AUTOMATION, LogLevel.SUCCESS, msg)
                    _uiState.update { it.copy(statusBanner = msg) }
                }.onFailure { err ->
                    val msg = err.message ?: "Could not send Baileys WhatsApp reply."
                    appendLog(LogSource.AUTOMATION, LogLevel.WARN, msg)
                    _uiState.update { it.copy(statusBanner = msg) }
                }
            }
            return
        }

        val res = WhatsAppAutoReplyBus.approvePendingReply(app, pendingId, finalReply)
        res.onSuccess { msg ->
            appendLog(LogSource.AUTOMATION, LogLevel.SUCCESS, msg)
            _uiState.update { it.copy(statusBanner = msg) }
        }.onFailure { err ->
            val msg = err.message ?: "Could not send WhatsApp reply."
            appendLog(LogSource.AUTOMATION, LogLevel.WARN, msg)
            _uiState.update { it.copy(statusBanner = msg) }
        }
    }

    fun dismissWhatsAppReply(pendingId: String) {
        WhatsAppAutoReplyBus.dismissPendingReply(getApplication(), pendingId)
        appendLog(LogSource.AUTOMATION, LogLevel.INFO, "Dismissed pending WhatsApp alert (owner handling manually).")
    }

    private fun handlePendingWhatsAppCommandIfMatched(
        input: String,
        fromVoice: Boolean,
        startMs: Long
    ): Boolean {
        val pendingList = WhatsAppAutoReplyBus.pendingReplies.value
        if (pendingList.isEmpty()) return false

        val lower = input.trim().lowercase(Locale.US)
        val latest = pendingList.first()

        // 1. Dismiss / ignore pending WhatsApp prompt
        if (Regex("""^(skip|ignore|dismiss|cancel)\s+(that|whatsapp|it|message|reply)?$|^i'?ll handle it$""").matches(lower)) {
            dismissWhatsAppReply(latest.id)
            val ack = "Understood, sir. I won't reply to ${latest.chatTitle} — you can handle it directly."
            appendAssistantReply(ack, "whatsapp-alert", System.currentTimeMillis() - startMs)
            finishVoiceTurn(ack, fromVoice = fromVoice)
            return true
        }

        // 2. Approve existing suggested draft
        if (Regex("""^(send|approve)\s+(that|the\s+)?(draft|reply|whatsapp|it)$""").matches(lower)) {
            if (latest.draftReply.isBlank()) {
                val ack = "I didn't assume a draft for ${latest.chatTitle}. Tell me what you'd like me to say, for example: \"reply yes, I'll be there\"."
                appendAssistantReply(ack, "whatsapp-alert", System.currentTimeMillis() - startMs)
                finishVoiceTurn(ack, fromVoice = fromVoice)
                return true
            }
            approveWhatsAppReply(latest.id, latest.draftReply)
            val ack = "Sending your reply to ${latest.chatTitle}: \"${latest.draftReply}\"."
            appendAssistantReply(ack, "whatsapp-alert", System.currentTimeMillis() - startMs)
            finishVoiceTurn(ack, fromVoice = fromVoice)
            return true
        }

        // 3. Custom reply via voice or chat: "reply ...", "reply to Rahul ...", "tell him ...", "say ..."
        val namedMatch = Regex(
            """^(?:reply\s+to|respond\s+to|tell)\s+([a-zA-Z0-9 ._-]{2,32}?)\s*(?::|saying|that|,)\s*(.+)$""",
            RegexOption.IGNORE_CASE
        ).find(input.trim())
        if (namedMatch != null) {
            val targetName = namedMatch.groupValues[1].trim()
            val messageBody = namedMatch.groupValues[2].trim()
            val matchedPending = if (targetName.lowercase(Locale.US) in setOf("him", "her", "them", "back")) {
                latest
            } else {
                pendingList.firstOrNull {
                    it.chatTitle.contains(targetName, ignoreCase = true) ||
                        it.senderName.contains(targetName, ignoreCase = true)
                }
            }
            if (matchedPending != null && messageBody.isNotBlank()) {
                approveWhatsAppReply(matchedPending.id, messageBody)
                val ack = "Sent to ${matchedPending.chatTitle}: \"$messageBody\"."
                appendAssistantReply(ack, "whatsapp-alert", System.currentTimeMillis() - startMs)
                finishVoiceTurn(ack, fromVoice = fromVoice)
                return true
            }
        }

        val directMatch = Regex(
            """^(?:reply|tell\s+(?:him|her|them)|say)\s*(?::|that|saying)?\s+(.+)$""",
            RegexOption.IGNORE_CASE
        ).find(input.trim())
        if (directMatch != null) {
            val messageBody = directMatch.groupValues[1].trim()
            if (messageBody.isNotBlank()) {
                approveWhatsAppReply(latest.id, messageBody)
                val ack = "Sent to ${latest.chatTitle}: \"$messageBody\"."
                appendAssistantReply(ack, "whatsapp-alert", System.currentTimeMillis() - startMs)
                finishVoiceTurn(ack, fromVoice = fromVoice)
                return true
            }
        }

        return false
    }

    fun clearWhatsAppActivity() {
        WhatsAppAutoReplyBus.clearActivity()
    }

    fun runTermuxCommand(shellCommand: String) {
        val cmd = shellCommand.trim()
        if (cmd.isEmpty()) return
        val dir = _uiState.value.settings.jarvisDir
        appendLog(LogSource.TERMUX, LogLevel.INFO, "$ $cmd")
        viewModelScope.launch {
            termuxBridge.runBash(
                script = cmd,
                workdir = dir,
                label = "Coding Shell",
                background = true,
                awaitResult = true,
                timeoutMs = 30_000L
            ).onSuccess { res ->
                logTermuxCommandResult(res, cmd)
            }.onFailure { err ->
                appendLog(LogSource.TERMUX, LogLevel.ERROR, err.message ?: "Termux coding command failed")
                _uiState.update { it.copy(statusBanner = err.message) }
            }
        }
    }

    fun pullTermuxLogs() {
        val dir = _uiState.value.settings.jarvisDir
        viewModelScope.launch {
            appendLog(LogSource.TERMUX, LogLevel.INFO, "Tailing Termux coding logs in $dir...")
            termuxBridge.pullTermuxLogTail(dir, lines = 25)
                .onSuccess { res -> logTermuxCommandResult(res, "tail logs") }
                .onFailure { err -> appendLog(LogSource.TERMUX, LogLevel.ERROR, err.message ?: "Log tail failed") }
        }
    }

    private fun logTermuxCommandResult(result: TermuxCommandResult?, contextLabel: String) {
        if (result == null) return
        result.stdout.lineSequence().map { it.trimEnd() }.filter { it.isNotEmpty() }.forEach { line ->
            appendLog(LogSource.TERMUX, LogLevel.STDOUT, line)
        }
        result.stderr.lineSequence().map { it.trimEnd() }.filter { it.isNotEmpty() }.forEach { line ->
            appendLog(LogSource.TERMUX, LogLevel.STDERR, line)
        }
        if (!result.internalErrorMessage.isNullOrBlank()) {
            appendLog(LogSource.TERMUX, LogLevel.ERROR, "Termux internal error: ${result.internalErrorMessage}")
        }
        if (result.exitCode != 0) {
            appendLog(LogSource.TERMUX, LogLevel.WARN, "$contextLabel exited with code ${result.exitCode}")
        }
    }

    private fun appendAssistantReply(text: String, transport: String, latencyMs: Long) {
        val msg = ChatMessage(
            id = "a_${System.currentTimeMillis()}_${logIdSeq.incrementAndGet()}",
            role = "assistant",
            text = text,
            timestampMs = System.currentTimeMillis(),
            transport = transport,
            latencyMs = latencyMs
        )
        _uiState.update { it.copy(messages = it.messages + msg) }
        persistChatHistoryAsync()
    }

    private fun appendSystemNote(text: String) {
        val msg = ChatMessage(
            id = "s_${System.currentTimeMillis()}_${logIdSeq.incrementAndGet()}",
            role = "system",
            text = text,
            timestampMs = System.currentTimeMillis(),
            transport = "diagnostic"
        )
        _uiState.update { it.copy(messages = it.messages + msg) }
    }

    private fun appendLog(source: LogSource, level: LogLevel, message: String) {
        val entry = TerminalLogEntry(
            id = logIdSeq.incrementAndGet(),
            timestamp = timeFormat.format(Date()),
            source = source,
            level = level,
            message = message
        )
        _uiState.update { cur ->
            val updated = (cur.logs + entry).takeLast(500)
            cur.copy(logs = updated)
        }
    }

    private fun extractLocalPort(url: String, defaultPort: Int): Int? {
        return runCatching {
            val uri = URI(url.trim())
            val host = uri.host?.lowercase(Locale.US).orEmpty()
            if (host == "127.0.0.1" || host == "localhost") {
                if (uri.port > 0) uri.port else defaultPort
            } else {
                null
            }
        }.getOrNull()
    }

    override fun onCleared() {
        super.onCleared()
        if (JarvisBubbleBus.actionDelegate === bubbleDelegate) {
            JarvisBubbleBus.actionDelegate = null
        }
        voiceJob?.cancel()
        scheduledJobs.values.forEach { it.cancel() }
        scheduledJobs.clear()
        audioRecorder.requestStop()
        androidSpeech.release()
        wakeWordEngine.stopAll()
        ttsController.release()
    }
}
