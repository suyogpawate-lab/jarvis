package com.example.assistant

import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.text.InputType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Sanitized snapshot of the active screen passed by Android when the user invokes
 * JARVIS as the global device assistant (long-press power/home or corner swipe).
 * Password/secret input fields are strictly excluded.
 */
data class ScreenAssistContext(
    val sourcePackage: String = "",
    val sourceAppLabel: String = "",
    val webUrl: String = "",
    val screenTextExcerpt: String = "",
    val capturedAtMs: Long = 0L
) {
    val hasUsefulContext: Boolean
        get() = webUrl.isNotBlank() || screenTextExcerpt.isNotBlank() || sourceAppLabel.isNotBlank()

    fun buildPromptPreamble(): String {
        if (!hasUsefulContext) return ""
        return buildString {
            append("Current Android screen context")
            if (sourceAppLabel.isNotBlank()) append(" (App: $sourceAppLabel)")
            append(":\n")
            if (webUrl.isNotBlank()) append("URL: $webUrl\n")
            if (screenTextExcerpt.isNotBlank()) {
                append("Visible screen text:\n")
                append(screenTextExcerpt.take(1400))
                append("\n")
            }
        }.trim()
    }
}

/**
 * Shared state bus for screen context captured by [JarvisVoiceInteractionSession]
 * and consumed by [JarvisAssistantActivity].
 */
object GlobalAssistantBus {
    private val _screenContext = MutableStateFlow<ScreenAssistContext?>(null)
    val screenContext: StateFlow<ScreenAssistContext?> = _screenContext.asStateFlow()

    fun publishScreenContext(ctx: ScreenAssistContext?) {
        _screenContext.value = ctx
    }

    fun clearScreenContext() {
        _screenContext.value = null
    }
}

/**
 * Helper for checking & requesting Android's official Default Digital Assistant role
 * (`RoleManager.ROLE_ASSISTANT` / `ACTION_VOICE_INPUT_SETTINGS`), plus safely extracting
 * non-sensitive visible text from Android's [AssistStructure].
 */
object GlobalAssistantHelper {

    /**
     * Returns true if JARVIS is currently selected as the device's default digital assistant.
     */
    fun isDefaultAssistant(context: Context): Boolean {
        val roleHeld = runCatching {
            val rm = context.getSystemService(RoleManager::class.java)
            rm != null && rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT) &&
                rm.isRoleHeld(RoleManager.ROLE_ASSISTANT)
        }.getOrDefault(false)
        if (roleHeld) return true

        val assistantSetting = runCatching {
            Settings.Secure.getString(context.contentResolver, "assistant")
        }.getOrNull().orEmpty()
        if (assistantSetting.isNotBlank()) {
            val comp = ComponentName.unflattenFromString(assistantSetting)
            if (comp?.packageName.equals(context.packageName, ignoreCase = true)) {
                return true
            }
        }
        val voiceInteractionSetting = runCatching {
            Settings.Secure.getString(context.contentResolver, "voice_interaction_service")
        }.getOrNull().orEmpty()
        if (voiceInteractionSetting.isNotBlank()) {
            val comp = ComponentName.unflattenFromString(voiceInteractionSetting)
            if (comp?.packageName.equals(context.packageName, ignoreCase = true)) {
                return true
            }
        }
        return false
    }

    /**
     * Builds the system RoleManager request intent for `ROLE_ASSISTANT` if available,
     * falling back to Android's Digital Assistant settings screen.
     */
    fun buildDefaultAssistantIntent(context: Context): Intent {
        val roleIntent = runCatching {
            val rm = context.getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) {
                rm.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT)
            } else {
                null
            }
        }.getOrNull()

        return roleIntent ?: buildAssistantSettingsIntent()
    }

    /**
     * Direct intent to Android's "Default digital assistant app" settings page.
     */
    fun buildAssistantSettingsIntent(): Intent =
        Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /**
     * Launches the translucent global JARVIS assistant overlay immediately (e.g., from test button or tile).
     */
    fun launchAssistantOverlay(context: Context, autoStartVoice: Boolean = true) {
        val intent = Intent(context, JarvisAssistantActivity::class.java).apply {
            action = Intent.ACTION_ASSIST
            putExtra(JarvisAssistantActivity.EXTRA_AUTO_VOICE, autoStartVoice)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
        }
        context.startActivity(intent)
    }

    /**
     * Extracts readable, non-sensitive text and URL from Android's [AssistStructure] and [AssistContent].
     * Password inputs and empty/duplicate nodes are filtered out.
     */
    fun extractScreenContext(
        context: Context,
        structure: AssistStructure?,
        content: AssistContent?
    ): ScreenAssistContext? {
        val pkg = structure?.activityComponent?.packageName.orEmpty()
        if (pkg.equals(context.packageName, ignoreCase = true)) {
            return null
        }

        val appLabel = if (pkg.isNotBlank()) {
            runCatching {
                val ai = context.packageManager.getApplicationInfo(pkg, 0)
                context.packageManager.getApplicationLabel(ai).toString()
            }.getOrDefault(pkg.substringAfterLast('.'))
        } else {
            ""
        }

        val webUrl = content?.webUri?.toString().orEmpty()
        val collected = LinkedHashSet<String>()
        var charBudget = 1400

        if (structure != null) {
            val windowCount = structure.windowNodeCount.coerceAtMost(4)
            for (i in 0 until windowCount) {
                val root = structure.getWindowNodeAt(i)?.rootViewNode ?: continue
                charBudget = collectVisibleText(root, collected, charBudget, depth = 0)
                if (charBudget <= 0) break
            }
        }

        val excerpt = collected.joinToString(" · ").take(1400).trim()
        val ctx = ScreenAssistContext(
            sourcePackage = pkg,
            sourceAppLabel = appLabel,
            webUrl = webUrl,
            screenTextExcerpt = excerpt,
            capturedAtMs = System.currentTimeMillis()
        )
        return if (ctx.hasUsefulContext) ctx else null
    }

    private fun collectVisibleText(
        node: AssistStructure.ViewNode,
        out: LinkedHashSet<String>,
        remainingChars: Int,
        depth: Int
    ): Int {
        if (remainingChars <= 0 || depth > 18) return remainingChars
        if (node.visibility != android.view.View.VISIBLE) return remainingChars
        if (isSensitivePasswordNode(node)) return remainingChars

        var budget = remainingChars
        val text = node.text?.toString()?.trim().orEmpty()
        val hintOrDesc = if (text.isBlank()) node.contentDescription?.toString()?.trim().orEmpty() else ""
        val candidate = text.ifBlank { hintOrDesc }

        if (candidate.length in 2..280) {
            if (out.add(candidate)) {
                budget -= (candidate.length + 3)
            }
        }

        val childCount = node.childCount.coerceAtMost(40)
        for (i in 0 until childCount) {
            val child = node.getChildAt(i) ?: continue
            budget = collectVisibleText(child, out, budget, depth + 1)
            if (budget <= 0) break
        }
        return budget
    }

    private fun isSensitivePasswordNode(node: AssistStructure.ViewNode): Boolean {
        val inputType = node.inputType
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        val cls = inputType and InputType.TYPE_MASK_CLASS
        if (cls == InputType.TYPE_CLASS_TEXT && (
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                )
        ) {
            return true
        }
        if (cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) {
            return true
        }
        val idEntry = node.idEntry.orEmpty().lowercase()
        if (idEntry.contains("password") || idEntry.contains("passcode") || idEntry.contains("otp") || idEntry.contains("pin")) {
            return true
        }
        return false
    }
}
