package com.example.overlay

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.JarvisPresenceState
import com.example.model.JarvisThemeId
import com.example.ui.theme.AlertCrimson
import com.example.ui.theme.CarbonElevated
import com.example.ui.theme.CarbonSurface
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.StatusOnline
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

private data class MiniParticle(
    val theta: Float,
    val phi: Float,
    val radiusScale: Float,
    val sizeBias: Float,
    val phaseOffset: Float
)

private fun buildMiniSphereParticles(count: Int = 140): List<MiniParticle> {
    val goldenAngle = (PI * (3.0 - sqrt(5.0))).toFloat()
    return List(count) { i ->
        val t = (i + 0.5f) / count.toFloat()
        val y = 1f - 2f * t
        val phi = kotlin.math.acos(y.coerceIn(-1f, 1f))
        val theta = goldenAngle * i
        val radial = 0.72f + 0.34f * ((i * 37) % 100) / 100f
        val sizeBias = 0.65f + 0.9f * ((i * 53) % 100) / 100f
        val phase = ((i * 19) % 360) * (PI.toFloat() / 180f)
        MiniParticle(theta, phi, radial, sizeBias, phase)
    }
}

/**
 * Compact 60fps Canvas miniaturization of the JARVIS 3D particle dust orb.
 * Renders with true per-pixel alpha transparency for crisp floating over any Android app.
 */
@Composable
fun MiniJarvisDustOrb(
    themeId: JarvisThemeId,
    presenceState: JarvisPresenceState,
    audioLevel: Float,
    orbSize: Dp,
    modifier: Modifier = Modifier
) {
    val particles = remember { buildMiniSphereParticles(136) }
    val infinite = rememberInfiniteTransition(label = "jarvis_mini_orb")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 6800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orb_phase"
    )
    val pulse by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orb_pulse"
    )

    val energy = when (presenceState) {
        JarvisPresenceState.STANDBY -> 0.18f + 0.08f * pulse
        JarvisPresenceState.LISTENING -> 0.58f + audioLevel.coerceIn(0f, 1f) * 0.55f
        JarvisPresenceState.THINKING -> 0.64f + 0.22f * pulse
        JarvisPresenceState.SPEAKING -> 0.55f + 0.38f * pulse + audioLevel.coerceIn(0f, 1f) * 0.25f
        JarvisPresenceState.ALERT -> 0.72f + 0.25f * pulse
    }

    val coreColor = if (presenceState == JarvisPresenceState.ALERT) {
        AlertCrimson
    } else if (themeId.isRainbow) {
        Color.hsv((phase * 57.2958f) % 360f, 0.75f, 0.96f)
    } else {
        themeId.accent
    }
    val secondaryColor = if (presenceState == JarvisPresenceState.ALERT) {
        Color(0xFFFF7A7A)
    } else if (themeId.isRainbow) {
        Color.hsv(((phase * 57.2958f) + 120f) % 360f, 0.72f, 0.98f)
    } else {
        themeId.gradEnd
    }

    Canvas(modifier = modifier.size(orbSize)) {
        val cx = size.width * 0.5f
        val cy = size.height * 0.5f
        val baseRadius = (size.minDimension * 0.38f) * (1f + energy * 0.14f)

        // Ambient radial core haze
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    coreColor.copy(alpha = (0.42f + energy * 0.25f).coerceAtMost(0.82f)),
                    secondaryColor.copy(alpha = 0.18f),
                    Color.Transparent
                ),
                center = Offset(cx, cy),
                radius = size.minDimension * 0.50f
            ),
            radius = size.minDimension * 0.50f,
            center = Offset(cx, cy)
        )

        val spinSpeed = when (presenceState) {
            JarvisPresenceState.THINKING -> 2.4f
            JarvisPresenceState.SPEAKING -> 1.8f
            JarvisPresenceState.LISTENING -> 1.5f
            JarvisPresenceState.ALERT -> 2.1f
            JarvisPresenceState.STANDBY -> 1.0f
        }
        val rotY = phase * spinSpeed
        val rotX = 0.45f * sin(phase * 0.7f)
        val cosY = cos(rotY)
        val sinY = sin(rotY)
        val cosX = cos(rotX)
        val sinX = sin(rotX)

        // 3D dust cloud projection
        particles.forEach { p ->
            val wobble = 1f + 0.12f * energy * sin(phase * 3f + p.phaseOffset)
            val r = baseRadius * p.radiusScale * wobble
            val sinPhi = sin(p.phi)
            val x0 = r * sinPhi * cos(p.theta)
            val y0 = r * cos(p.phi)
            val z0 = r * sinPhi * sin(p.theta)

            // Rotate Y then X
            val x1 = x0 * cosY - z0 * sinY
            val z1 = x0 * sinY + z0 * cosY
            val y2 = y0 * cosX - z1 * sinX
            val z2 = y0 * sinX + z1 * cosX

            val depth = ((z2 / (baseRadius * 1.4f)) + 1f) * 0.5f
            val alpha = (0.24f + depth * 0.76f).coerceIn(0.15f, 1f)
            val px = cx + x1
            val py = cy + y2
            val dotRadius = (size.minDimension * 0.015f) * p.sizeBias * (0.65f + depth * 0.75f)
            val color = if (depth > 0.58f) coreColor else secondaryColor

            drawCircle(
                color = color.copy(alpha = alpha),
                radius = dotRadius.coerceAtLeast(0.8f),
                center = Offset(px, py)
            )
        }

        // Crisp subtle reactive halo ring when actively listening / speaking / thinking
        if (presenceState != JarvisPresenceState.STANDBY) {
            drawCircle(
                color = coreColor.copy(alpha = (0.35f + 0.35f * pulse).coerceAtMost(0.85f)),
                radius = baseRadius * (1.16f + 0.08f * pulse),
                center = Offset(cx, cy),
                style = Stroke(width = 1.6f)
            )
        }
    }
}

/**
 * Apple AssistiveTouch-inspired floating JARVIS bubble (collapsed state).
 * Translucent dark glass squircle with concentric AssistiveTouch bezel housing the live JARVIS orb.
 */
@Composable
fun CollapsedAssistiveBubble(
    snapshot: BubbleUiSnapshot,
    isIdleDimmed: Boolean,
    modifier: Modifier = Modifier
) {
    val theme = snapshot.themeId
    val isActive = snapshot.isListening || snapshot.isSpeaking || snapshot.isBusy
    val targetAlpha = if (isIdleDimmed && !isActive) 0.62f else 0.96f
    val animatedAlpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = tween(durationMillis = 320),
        label = "assistive_bubble_alpha"
    )
    val rimColor = when {
        snapshot.presenceState == JarvisPresenceState.ALERT -> AlertCrimson
        isActive -> theme.accent
        else -> theme.edge.copy(alpha = 0.92f)
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(62.dp)
            .alpha(animatedAlpha)
            .clip(RoundedCornerShape(19.dp))
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        Color(0xF015181C),
                        Color(0xE00A0B0E)
                    )
                )
            )
            .border(1.3.dp, rimColor, RoundedCornerShape(19.dp))
    ) {
        // Inner Apple AssistiveTouch concentric ring
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(Color(0x30FFFFFF))
                .border(1.dp, theme.accent.copy(alpha = if (isActive) 0.85f else 0.32f), CircleShape)
        ) {
            MiniJarvisDustOrb(
                themeId = theme,
                presenceState = snapshot.presenceState,
                audioLevel = snapshot.audioLevel,
                orbSize = 44.dp
            )
        }

        // Tiny live status dot (top-right corner)
        if (isActive || snapshot.wakeWordActive) {
            val dotColor = when {
                snapshot.presenceState == JarvisPresenceState.ALERT -> AlertCrimson
                snapshot.isListening -> theme.accent
                snapshot.isSpeaking -> StatusOnline
                snapshot.isBusy -> theme.gradStart
                else -> StatusOnline.copy(alpha = 0.85f)
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor)
                    .border(1.dp, ObsidianBg, CircleShape)
            )
        }
    }
}

/**
 * Concise, compact floating JARVIS Mini Console (expanded bubble over other apps).
 * Mirrors the exact JARVIS app aesthetic & live orb in a sleek 300dp floating glass panel.
 */
@Composable
fun ExpandedJarvisMiniPanel(
    snapshot: BubbleUiSnapshot,
    onCollapse: () -> Unit,
    onCloseBubble: () -> Unit,
    onOpenFullApp: () -> Unit,
    onToggleVoice: () -> Unit,
    onInterruptTts: () -> Unit,
    onToggleWakeWord: () -> Unit,
    onSendCommand: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val theme = snapshot.themeId
    var draft by remember { mutableStateOf("") }
    val replyScroll = rememberScrollState()

    val submitDraft = {
        val clean = draft.trim()
        if (clean.isNotEmpty()) {
            onSendCommand(clean)
            draft = ""
        }
    }

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = Color(0xF50B0D10),
        border = BorderStroke(1.2.dp, theme.accent.copy(alpha = 0.65f)),
        shadowElevation = 18.dp,
        modifier = modifier.width(304.dp)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 1. Compact Header Row: JARVIS brand + state badge + App / Collapse / Close
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    val dotColor = when (snapshot.presenceState) {
                        JarvisPresenceState.ALERT -> AlertCrimson
                        JarvisPresenceState.LISTENING, JarvisPresenceState.SPEAKING -> theme.accent
                        JarvisPresenceState.THINKING -> theme.gradStart
                        JarvisPresenceState.STANDBY -> StatusOnline
                    }
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Text(
                        text = "JARVIS",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            brush = Brush.horizontalGradient(listOf(theme.gradStart, theme.gradEnd))
                        )
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = theme.edge.copy(alpha = 0.6f),
                        border = BorderStroke(0.8.dp, theme.accent.copy(alpha = 0.45f))
                    ) {
                        Text(
                            text = when {
                                snapshot.conversationSecondsRemaining > 0 && !snapshot.isSpeaking && !snapshot.isBusy ->
                                    "CONVO · ${snapshot.conversationSecondsRemaining}s"
                                snapshot.inVoiceConversation && !snapshot.isSpeaking && !snapshot.isBusy ->
                                    "CONVO · LIVE"
                                else -> snapshot.presenceState.label
                            },
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (snapshot.presenceState == JarvisPresenceState.ALERT) AlertCrimson else theme.accent,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onOpenFullApp,
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.OpenInFull,
                            contentDescription = "Open full JARVIS app",
                            tint = InkSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    IconButton(
                        onClick = onCollapse,
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Remove,
                            contentDescription = "Minimize to bubble",
                            tint = theme.accent,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = onCloseBubble,
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Close JARVIS bubble",
                            tint = InkSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            // 2. Compact Interactive Orb Stage + Quick Status / Controls
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = ObsidianBg,
                border = BorderStroke(1.dp, theme.edge),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(78.dp)
                            .clip(CircleShape)
                            .clickable(onClick = {
                                if (snapshot.isSpeaking) onInterruptTts() else onToggleVoice()
                            })
                    ) {
                        MiniJarvisDustOrb(
                            themeId = theme,
                            presenceState = snapshot.presenceState,
                            audioLevel = snapshot.audioLevel,
                            orbSize = 76.dp
                        )
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = when {
                                snapshot.partialTranscript.isNotBlank() -> snapshot.partialTranscript
                                snapshot.conversationSecondsRemaining > 0 && !snapshot.isSpeaking && !snapshot.isBusy ->
                                    "15s window (${snapshot.conversationSecondsRemaining}s) · keep talking"
                                snapshot.inVoiceConversation && !snapshot.isSpeaking && !snapshot.isBusy ->
                                    "Conversation active · listening…"
                                snapshot.isListening -> "Listening… tap orb to stop"
                                snapshot.isBusy -> "Processing command…"
                                snapshot.isSpeaking -> "Speaking… tap orb to interrupt"
                                else -> "Tap orb to speak or type below"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (snapshot.isListening) theme.accent else InkPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = snapshot.providerBadge,
                            fontSize = 10.sp,
                            color = InkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Surface(
                                onClick = onToggleWakeWord,
                                shape = RoundedCornerShape(999.dp),
                                color = if (snapshot.wakeWordActive) theme.accent else CarbonElevated,
                                border = BorderStroke(0.8.dp, if (snapshot.wakeWordActive) theme.accent else theme.edge)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Hearing,
                                        contentDescription = null,
                                        tint = if (snapshot.wakeWordActive) theme.onAccent else theme.accent,
                                        modifier = Modifier.size(11.dp)
                                    )
                                    Spacer(Modifier.width(3.dp))
                                    Text(
                                        text = if (snapshot.wakeWordActive) "WAKE ON" else "WAKE",
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (snapshot.wakeWordActive) theme.onAccent else InkPrimary
                                    )
                                }
                            }
                            if (snapshot.isSpeaking) {
                                Surface(
                                    onClick = onInterruptTts,
                                    shape = RoundedCornerShape(999.dp),
                                    color = AlertCrimson.copy(alpha = 0.2f),
                                    border = BorderStroke(0.8.dp, AlertCrimson.copy(alpha = 0.7f))
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.VolumeOff,
                                            contentDescription = null,
                                            tint = AlertCrimson,
                                            modifier = Modifier.size(11.dp)
                                        )
                                        Spacer(Modifier.width(3.dp))
                                        Text(
                                            text = "STOP",
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = AlertCrimson
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 3. Concise Conversation Preview (latest prompt & JARVIS reply)
            if (snapshot.lastReplyText.isNotBlank() || snapshot.lastUserText.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = CarbonSurface,
                    border = BorderStroke(1.dp, theme.edge.copy(alpha = 0.85f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 108.dp)
                            .verticalScroll(replyScroll)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        if (snapshot.lastUserText.isNotBlank()) {
                            Text(
                                text = "YOU: ${snapshot.lastUserText}",
                                fontSize = 10.sp,
                                color = InkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (snapshot.lastReplyText.isNotBlank()) {
                            Text(
                                text = snapshot.lastReplyText,
                                style = MaterialTheme.typography.bodySmall,
                                color = theme.replyText
                            )
                        }
                    }
                }
            }

            // 4. Compact Command Input + Mic + Send Bar
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = CarbonElevated,
                    border = BorderStroke(1.dp, theme.edge),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        contentAlignment = Alignment.CenterStart,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
                    ) {
                        if (draft.isEmpty()) {
                            Text(
                                text = "Ask JARVIS…",
                                style = MaterialTheme.typography.bodySmall,
                                color = InkSecondary
                            )
                        }
                        BasicTextField(
                            value = draft,
                            onValueChange = { draft = it },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = InkPrimary,
                                fontSize = 13.sp
                            ),
                            cursorBrush = SolidColor(theme.accent),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = { submitDraft() }),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                // Mic toggle button
                Surface(
                    onClick = onToggleVoice,
                    shape = CircleShape,
                    color = if (snapshot.isListening) AlertCrimson else theme.accent,
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Icon(
                            imageVector = if (snapshot.isListening) Icons.Filled.Stop else Icons.Filled.Mic,
                            contentDescription = if (snapshot.isListening) "Stop listening" else "Voice command",
                            tint = if (snapshot.isListening) Color.White else theme.onAccent,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                // Send button
                Surface(
                    onClick = submitDraft,
                    shape = CircleShape,
                    color = if (draft.isNotBlank()) theme.accent else CarbonElevated,
                    border = BorderStroke(1.dp, theme.edge),
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Send command",
                            tint = if (draft.isNotBlank()) theme.onAccent else InkSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}
