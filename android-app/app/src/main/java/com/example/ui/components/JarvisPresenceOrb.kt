package com.example.ui.components

import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.model.JarvisPresenceState
import com.example.model.JarvisThemeId
import com.example.ui.theme.CarbonSurface
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.JetBrainsMonoFont
import com.example.ui.theme.ObsidianBg
import java.text.NumberFormat
import java.util.Locale

private val ORIGINAL_STATE_TABS = listOf(
    JarvisPresenceState.LISTENING,
    JarvisPresenceState.THINKING,
    JarvisPresenceState.SPEAKING,
    JarvisPresenceState.ALERT
)

private val OriginalAlertRed = Color(0xFFD64545)
private val OriginalChipBg = Color(0xFF16181A)
private val OriginalChipText = Color(0xFFC8CDC9)
private val OriginalTabInactive = Color(0xFFAAB0AC)

/**
 * Authentic JARVIS Presence Stage replicating the original `suyogpawate-lab/jarvis`
 * GPU dust-speck orb (`web/index.html`) + 4-state indicator strip (`#tabs`).
 */
@Composable
fun JarvisPresenceStage(
    themeId: JarvisThemeId,
    presenceState: JarvisPresenceState,
    audioLevel: Float,
    isListening: Boolean,
    isSpeaking: Boolean,
    wakeWordActive: Boolean,
    inVoiceConversation: Boolean = false,
    conversationSecondsRemaining: Int = 0,
    sttLabel: String,
    ttsLabel: String,
    partialTranscript: String,
    tokenUsageText: String,
    onOrbClick: () -> Unit,
    onInterruptClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var stats by remember { mutableStateOf(OrbRenderStats()) }
    val numberFmt = remember { NumberFormat.getIntegerInstance(Locale.US) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    val renderer = remember {
        JarvisOrbGlRenderer { next ->
            mainHandler.post { stats = next }
        }
    }

    // Push live theme, state, and mic energy into the GL thread lock-free
    LaunchedEffect(themeId, presenceState, audioLevel) {
        renderer.targetTheme = themeId
        renderer.targetState = presenceState
        renderer.targetAudioLevel = audioLevel
    }

    var glViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner, glViewRef) {
        val view = glViewRef
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> view?.onResume()
                Lifecycle.Event.ON_PAUSE -> view?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            view?.onPause()
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Pure #0A0B0C GPU dust stage matching #stage in web/index.html
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(248.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(ObsidianBg)
                .border(1.dp, themeId.edge, RoundedCornerShape(12.dp))
                .clickable(onClick = onOrbClick)
                .testTag("presence_orb_canvas")
                .semantics {
                    contentDescription = if (isListening) {
                        "Stop voice listening"
                    } else {
                        "Tap JARVIS orb to speak"
                    }
                }
        ) {
            if (stats.glError == null) {
                AndroidView(
                    factory = { ctx ->
                        GLSurfaceView(ctx).apply {
                            setEGLContextClientVersion(2)
                            setEGLConfigChooser(8, 8, 8, 8, 0, 0)
                            preserveEGLContextOnPause = true
                            setRenderer(renderer)
                            renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                            glViewRef = this
                        }
                    },
                    update = { view ->
                        renderer.targetTheme = themeId
                        renderer.targetState = presenceState
                        renderer.targetAudioLevel = audioLevel
                        view.requestRender()
                    },
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                // Safe fallback glow only if a headless device lacks OpenGL ES 2.0
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val radius = size.minDimension * 0.42f
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                themeId.accent.copy(alpha = 0.55f),
                                themeId.altAccent.copy(alpha = 0.18f),
                                Color.Transparent
                            ),
                            center = center,
                            radius = radius
                        ),
                        radius = radius,
                        center = center
                    )
                }
            }

            // Crisp border overlay so SurfaceView edges match #0A0B0C cleanly on Android 10-12
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .border(1.dp, themeId.edge, RoundedCornerShape(12.dp))
            )

            // Top-left `#sub` matching web/index.html: "<theme> · <fps> fps"
            Text(
                text = if (stats.glError != null) {
                    "${themeId.wireName} · fallback"
                } else {
                    "${themeId.wireName} · ${stats.fps} fps"
                },
                fontFamily = JetBrainsMonoFont,
                fontSize = 11.sp,
                color = themeId.dim,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 10.dp, top = 8.dp)
            )

            // Top-right `#chip` matching web/index.html + live 15s conversation countdown pill
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 8.dp, top = 8.dp)
            ) {
                Surface(
                    color = OriginalChipBg.copy(alpha = 0.90f),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = "${numberFmt.format(stats.specks)} specks of dust",
                        fontFamily = JetBrainsMonoFont,
                        fontSize = 11.sp,
                        color = OriginalChipText,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
                if ((conversationSecondsRemaining > 0 || inVoiceConversation) && !isSpeaking) {
                    val pillLabel = if (conversationSecondsRemaining > 0) {
                        "CONVO · ${conversationSecondsRemaining}s"
                    } else {
                        "CONVO · LIVE"
                    }
                    Surface(
                        onClick = onOrbClick,
                        color = themeId.accent.copy(alpha = 0.22f),
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, themeId.accent.copy(alpha = 0.85f)),
                        modifier = Modifier.testTag("conversation_countdown_pill")
                    ) {
                        Text(
                            text = pillLabel,
                            fontFamily = JetBrainsMonoFont,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = themeId.accent,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            // Unobtrusive bottom strip (keeps orb center 100% pure like the original)
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val caption = when {
                    partialTranscript.isNotBlank() -> "\"$partialTranscript\""
                    conversationSecondsRemaining > 0 && !isSpeaking ->
                        "15s window (${conversationSecondsRemaining}s) · keep talking or wait for wakeword"
                    inVoiceConversation && !isSpeaking ->
                        "Conversation active · listening…"
                    isListening -> "Listening ($sttLabel)… tap orb to stop"
                    isSpeaking -> "Speaking ($ttsLabel)… tap orb to interrupt"
                    wakeWordActive -> "Hey Jarvis wakeword standby"
                    tokenUsageText.isNotBlank() -> tokenUsageText
                    else -> "Tap orb for voice conversation · $sttLabel / $ttsLabel"
                }

                Text(
                    text = caption,
                    fontFamily = JetBrainsMonoFont,
                    fontSize = 10.5.sp,
                    color = if (partialTranscript.isNotBlank() || isListening) InkPrimary else themeId.dim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                Spacer(Modifier.width(8.dp))

                if (isSpeaking) {
                    Surface(
                        onClick = onInterruptClick,
                        shape = RoundedCornerShape(6.dp),
                        color = OriginalAlertRed.copy(alpha = 0.22f),
                        border = BorderStroke(1.dp, OriginalAlertRed.copy(alpha = 0.7f)),
                        modifier = Modifier.testTag("interrupt_tts_button")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.VolumeOff,
                                contentDescription = "Interrupt speech",
                                tint = OriginalAlertRed,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "MUTE",
                                fontFamily = JetBrainsMonoFont,
                                fontSize = 10.sp,
                                color = OriginalAlertRed,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                } else {
                    // Compact corner mic/wake indicator (keeps orb unobstructed)
                    Surface(
                        onClick = onOrbClick,
                        shape = CircleShape,
                        color = if (isListening) OriginalAlertRed.copy(alpha = 0.25f) else OriginalChipBg.copy(alpha = 0.85f),
                        border = BorderStroke(
                            1.dp,
                            if (isListening) OriginalAlertRed else themeId.edge
                        ),
                        modifier = Modifier
                            .size(32.dp)
                            .testTag("orb_mic_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = when {
                                    isListening -> Icons.Filled.Stop
                                    wakeWordActive -> Icons.Filled.Hearing
                                    else -> Icons.Filled.Mic
                                },
                                contentDescription = if (isListening) "Stop listening" else "Start voice command",
                                tint = if (isListening) OriginalAlertRed else themeId.accent,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                }
            }
        }

        // Exact original 4-state indicator bar (`#tabs` in web/index.html):
        // Listening | Thinking | Speaking | Alert
        Surface(
            color = CarbonSurface,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, themeId.edge),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("jarvis_state_tabs")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ORIGINAL_STATE_TABS.forEach { stateTab ->
                    val active = presenceState == stateTab
                    val isAlert = stateTab == JarvisPresenceState.ALERT
                    val pillBg = when {
                        active && isAlert -> OriginalAlertRed
                        active -> themeId.accent
                        else -> Color.Transparent
                    }
                    val pillFg = when {
                        active && isAlert -> Color.White
                        active -> themeId.onAccent
                        else -> OriginalTabInactive
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(pillBg)
                            .padding(vertical = 5.dp)
                    ) {
                        Text(
                            text = stateTab.wireName.replaceFirstChar { it.uppercaseChar() },
                            fontFamily = JetBrainsMonoFont,
                            fontSize = 11.5.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                            color = pillFg,
                            textAlign = TextAlign.Center,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}
