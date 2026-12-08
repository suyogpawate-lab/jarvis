package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NoteAdd
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.integrations.AppConnectorId
import com.example.model.JarvisThemeId
import com.example.ui.theme.AlertCrimson
import com.example.ui.theme.CarbonHighest
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.StatusOnline
import com.example.viewmodel.JarvisUiState
import java.util.Locale

@Composable
internal fun LocalRagSection(
    theme: JarvisThemeId,
    uiState: JarvisUiState,
    onPickDocument: () -> Unit,
    onAddNote: (String, String) -> Unit,
    onDeleteDocument: (Long) -> Unit,
    onSearch: (String) -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var showNoteForm by remember { mutableStateOf(false) }
    var noteTitle by remember { mutableStateOf("") }
    var noteBody by remember { mutableStateOf("") }
    val totalChunks = remember(uiState.ragDocuments) { uiState.ragDocuments.sumOf { it.chunkCount } }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 1. Knowledge Hub Overview & Actions
        AutomateCard(theme = theme) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "On-Device Local RAG Hub",
                        style = MaterialTheme.typography.titleSmall,
                        color = theme.accent
                    )
                    Text(
                        text = "${uiState.ragDocuments.size} documents · $totalChunks indexed chunks · BM25 hybrid search",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkSecondary
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = CarbonHighest,
                    border = BorderStroke(1.dp, StatusOnline.copy(alpha = 0.5f))
                ) {
                    Text(
                        text = "SQLITE LOCAL",
                        style = MaterialTheme.typography.labelSmall,
                        color = StatusOnline,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "JARVIS automatically injects top matching excerpts into chat, voice, bubble, and WhatsApp replies. You can also run /rag <query> directly.",
                style = MaterialTheme.typography.bodySmall,
                color = InkSecondary
            )

            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onPickDocument,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = theme.accent,
                        contentColor = theme.onAccent
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("rag_import_doc_button")
                ) {
                    Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Import File")
                }
                OutlinedButton(
                    onClick = { showNoteForm = !showNoteForm },
                    border = BorderStroke(1.dp, theme.edge),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("rag_toggle_note_button")
                ) {
                    Icon(Icons.Outlined.NoteAdd, contentDescription = null, tint = theme.accent, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (showNoteForm) "Hide Note" else "Quick Note", color = theme.accent)
                }
            }

            if (!uiState.ragStatusMessage.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = uiState.ragStatusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = theme.replyText
                )
            }
        }

        // 2. Quick Note Ingest Card
        if (showNoteForm) {
            AutomateCard(theme = theme) {
                Text(
                    text = "Add Knowledge Note",
                    style = MaterialTheme.typography.titleSmall,
                    color = theme.accent
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = noteTitle,
                    onValueChange = { noteTitle = it },
                    label = { Text("Note title", color = InkSecondary) },
                    singleLine = true,
                    colors = automateTextFieldColors(theme),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("rag_note_title_input")
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = noteBody,
                    onValueChange = { noteBody = it },
                    label = { Text("Facts, specs, schedule, FAQ, or notes…", color = InkSecondary) },
                    minLines = 3,
                    maxLines = 6,
                    colors = automateTextFieldColors(theme),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("rag_note_body_input")
                )
                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = {
                        if (noteBody.isNotBlank()) {
                            onAddNote(noteTitle, noteBody)
                            noteTitle = ""
                            noteBody = ""
                            showNoteForm = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = theme.accent,
                        contentColor = theme.onAccent
                    ),
                    modifier = Modifier.testTag("rag_save_note_button")
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Index Note")
                }
            }
        }

        // 3. Local BM25 Search Card
        AutomateCard(theme = theme) {
            Text(
                text = "Search Local Knowledge Hub",
                style = MaterialTheme.typography.titleSmall,
                color = theme.accent
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search PDFs, DOCX, notes, code…", color = InkMuted) },
                    singleLine = true,
                    colors = automateTextFieldColors(theme),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("rag_search_input")
                )
                Button(
                    onClick = { onSearch(searchQuery) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = theme.accent,
                        contentColor = theme.onAccent
                    ),
                    modifier = Modifier.testTag("rag_search_button")
                ) {
                    Icon(Icons.Filled.Search, contentDescription = "Search Local RAG", modifier = Modifier.size(18.dp))
                }
            }

            if (uiState.ragSearchResults.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    uiState.ragSearchResults.forEach { hit ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = CarbonHighest,
                            border = BorderStroke(1.dp, theme.edge)
                        ) {
                            Column(modifier = Modifier.fillMaxWidth().padding(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "${hit.documentName} · chunk #${hit.chunkNo + 1}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = theme.accent,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = String.format(Locale.US, "score %.2f", hit.score),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = InkMuted
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = hit.content,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = InkPrimary,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        // 4. Indexed Documents List
        AutomateCard(theme = theme) {
            Text(
                text = "Indexed Documents (${uiState.ragDocuments.size})",
                style = MaterialTheme.typography.titleSmall,
                color = theme.accent
            )
            Spacer(modifier = Modifier.height(8.dp))
            if (uiState.ragDocuments.isEmpty()) {
                Text(
                    text = "No local documents indexed yet. Tap Import File to index PDF, DOCX, TXT, Markdown, CSV, JSON, or code files using Android's zero-permission picker.",
                    style = MaterialTheme.typography.bodySmall,
                    color = InkMuted
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    uiState.ragDocuments.forEach { doc ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = CarbonHighest,
                            border = BorderStroke(1.dp, theme.edge.copy(alpha = 0.6f))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Description,
                                    contentDescription = null,
                                    tint = theme.accent,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = doc.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = InkPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${doc.chunkCount} chunks · ${doc.charCount} chars",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = InkSecondary
                                    )
                                }
                                IconButton(
                                    onClick = { onDeleteDocument(doc.id) },
                                    modifier = Modifier.testTag("rag_delete_${doc.id}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Delete,
                                        contentDescription = "Delete ${doc.name}",
                                        tint = AlertCrimson
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AppConnectorsSection(
    theme: JarvisThemeId,
    uiState: JarvisUiState,
    onSaveToken: (AppConnectorId, String) -> Unit,
    onSaveGmailCredentials: (email: String, appPasswordOrToken: String) -> Unit,
    onDisconnect: (AppConnectorId) -> Unit,
    onTestConnector: (AppConnectorId) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Security + Natural Command Guide
        AutomateCard(theme = theme) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Outlined.Lock, contentDescription = null, tint = StatusOnline)
                Text(
                    text = "Official Host-Pinned App Connectors",
                    style = MaterialTheme.typography.titleSmall,
                    color = InkPrimary
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Credentials are encrypted on-device with AndroidKeyStore AES-256-GCM. Gmail runs direct TLS IMAP/SMTP on Android (zero Termux), and REST connectors enforce strict HTTPS host-pinning.",
                style = MaterialTheme.typography.bodySmall,
                color = InkSecondary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Automatic Voice / Chat triggers: \"Check my Gmail\", \"Send email to name@gmail.com subject Update body Ready\", \"GitHub notifications\", \"My GitHub repos\", \"Check Reddit hot feed\", \"My YouTube subscriptions\", \"Meta pages\", \"My LinkedIn profile\".",
                style = MaterialTheme.typography.bodySmall,
                color = theme.replyText
            )
        }

        // All 6 Official Connectors
        AppConnectorId.entries.forEach { connector ->
            ConnectorCard(
                theme = theme,
                connector = connector,
                isConnected = connector.key in uiState.connectedConnectors,
                savedGmailAddress = if (connector == AppConnectorId.GMAIL) uiState.gmailAddress else "",
                isTesting = uiState.testingConnectorKey == connector.key,
                statusText = uiState.connectorTestStatus[connector.key],
                onSaveToken = { token -> onSaveToken(connector, token) },
                onSaveGmailCredentials = onSaveGmailCredentials,
                onDisconnect = { onDisconnect(connector) },
                onTest = { onTestConnector(connector) }
            )
        }
    }
}

@Composable
private fun ConnectorCard(
    theme: JarvisThemeId,
    connector: AppConnectorId,
    isConnected: Boolean,
    savedGmailAddress: String,
    isTesting: Boolean,
    statusText: String?,
    onSaveToken: (String) -> Unit,
    onSaveGmailCredentials: (email: String, appPasswordOrToken: String) -> Unit,
    onDisconnect: () -> Unit,
    onTest: () -> Unit
) {
    val isGmail = connector == AppConnectorId.GMAIL
    // Strictly in-memory remember (never rememberSaveable) so sensitive credentials never hit SavedState
    var expanded by remember(connector.key) { mutableStateOf(false) }
    var gmailEmailInput by remember(connector.key, savedGmailAddress) { mutableStateOf(savedGmailAddress) }
    var tokenInput by remember(connector.key) { mutableStateOf("") }
    var showToken by remember(connector.key) { mutableStateOf(false) }
    var validationError by remember(connector.key) { mutableStateOf<String?>(null) }

    AutomateCard(
        theme = theme,
        borderColor = if (isConnected) StatusOnline.copy(alpha = 0.55f) else theme.edge
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = connector.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        color = InkPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (isConnected) StatusOnline.copy(alpha = 0.16f) else CarbonHighest
                    ) {
                        Text(
                            text = if (isConnected) "CONNECTED" else "DISCONNECTED",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isConnected) StatusOnline else InkMuted,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
                if (isGmail && savedGmailAddress.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Account: $savedGmailAddress",
                        style = MaterialTheme.typography.labelMedium,
                        color = theme.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = connector.capabilities,
                    style = MaterialTheme.typography.bodySmall,
                    color = InkSecondary
                )
                Text(
                    text = "Pinned host: ${connector.allowedHosts.joinToString(", ")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = InkMuted
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = {
                    expanded = !expanded
                    validationError = null
                },
                border = BorderStroke(1.dp, theme.edge),
                modifier = Modifier.testTag("connector_configure_${connector.key}")
            ) {
                Icon(Icons.Outlined.Key, contentDescription = null, tint = theme.accent, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = when {
                        expanded -> "Hide"
                        isConnected && isGmail -> "Update Gmail"
                        isConnected -> "Update Token"
                        else -> "Connect"
                    },
                    color = theme.accent
                )
            }
            if (isConnected) {
                Button(
                    onClick = onTest,
                    enabled = !isTesting,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = theme.accent,
                        contentColor = theme.onAccent
                    ),
                    modifier = Modifier.testTag("connector_test_${connector.key}")
                ) {
                    if (isTesting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = theme.onAccent
                        )
                    } else {
                        Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Test")
                }
                OutlinedButton(
                    onClick = {
                        gmailEmailInput = ""
                        tokenInput = ""
                        validationError = null
                        onDisconnect()
                    },
                    border = BorderStroke(1.dp, AlertCrimson.copy(alpha = 0.6f)),
                    modifier = Modifier.testTag("connector_disconnect_${connector.key}")
                ) {
                    Icon(Icons.Outlined.LinkOff, contentDescription = "Disconnect", tint = AlertCrimson, modifier = Modifier.size(16.dp))
                }
            }
        }

        if (expanded) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = connector.tokenHelp,
                style = MaterialTheme.typography.labelSmall,
                color = InkSecondary
            )
            if (isGmail) {
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = gmailEmailInput,
                    onValueChange = {
                        gmailEmailInput = it
                        validationError = null
                    },
                    label = { Text("Gmail Address", color = InkSecondary) },
                    placeholder = { Text("you@gmail.com", color = InkMuted) },
                    singleLine = true,
                    colors = automateTextFieldColors(theme),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("connector_gmail_address_input")
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = tokenInput,
                onValueChange = {
                    tokenInput = it
                    validationError = null
                },
                label = {
                    Text(
                        text = if (isGmail) "16-char Google App Password (or OAuth2 Token)" else "OAuth / Personal Access Token",
                        color = InkSecondary
                    )
                },
                placeholder = {
                    Text(
                        text = if (isGmail) "xxxx xxxx xxxx xxxx" else "Paste OAuth / Personal Access Token…",
                        color = InkMuted
                    )
                },
                singleLine = true,
                visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showToken = !showToken }) {
                        Icon(
                            imageVector = if (showToken) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                            contentDescription = if (showToken) "Hide secret" else "Show secret",
                            tint = InkSecondary
                        )
                    }
                },
                colors = automateTextFieldColors(theme),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("connector_token_input_${connector.key}")
            )
            if (!validationError.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = validationError!!,
                    style = MaterialTheme.typography.labelSmall,
                    color = AlertCrimson
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Button(
                onClick = {
                    if (isGmail) {
                        val cleanEmail = gmailEmailInput.trim()
                        val cleanSecret = tokenInput.trim()
                        val isOAuth = cleanSecret.startsWith("ya29.")
                        when {
                            !isOAuth && !cleanEmail.contains("@") -> {
                                validationError = "Enter your full Gmail address (e.g. you@gmail.com) along with your 16-char App Password."
                            }
                            cleanSecret.isBlank() && !isConnected -> {
                                validationError = "Enter your 16-character Google App Password (from myaccount.google.com/apppasswords)."
                            }
                            else -> {
                                onSaveGmailCredentials(cleanEmail, cleanSecret)
                                tokenInput = ""
                                validationError = null
                                expanded = false
                            }
                        }
                    } else if (tokenInput.isNotBlank()) {
                        onSaveToken(tokenInput)
                        tokenInput = ""
                        validationError = null
                        expanded = false
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = theme.accent,
                    contentColor = theme.onAccent
                ),
                modifier = Modifier.testTag("connector_save_${connector.key}")
            ) {
                Text(if (isGmail) "Save Encrypted Gmail" else "Save Encrypted Token")
            }
        }

        if (!statusText.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = CarbonHighest,
                border = BorderStroke(1.dp, theme.edge.copy(alpha = 0.6f))
            ) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = theme.replyText,
                    modifier = Modifier.fillMaxWidth().padding(10.dp)
                )
            }
        }
    }
}

