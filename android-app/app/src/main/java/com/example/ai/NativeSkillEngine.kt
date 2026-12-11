package com.example.ai

import android.content.Context
import java.util.Locale

data class NativeSkillSummary(
    val name: String,
    val description: String
)

/**
 * Loads bundled SKILL.md guidance as inert text. Skills cannot execute scripts,
 * access files, or grant themselves permissions in the Android app.
 */
class NativeSkillEngine(private val context: Context) {
    private val bundled = linkedMapOf(
        "api-and-interface-design" to "skills/api-and-interface-design.md",
        "device-report" to "skills/device-report.md",
        "ui-ux-pro-max" to "skills/ui-ux-pro-max.md"
    )

    fun list(): List<NativeSkillSummary> = bundled.mapNotNull { (name, asset) ->
        val source = readAsset(asset) ?: return@mapNotNull null
        val description = Regex("""(?m)^description:\s*(.+)$""")
            .find(source)?.groupValues?.get(1)?.trim()
            ?: source.lineSequence().firstOrNull { it.startsWith("# ") }?.removePrefix("# ")?.trim()
            ?: "Bundled specialist guidance"
        NativeSkillSummary(name, description)
    }

    fun load(rawName: String): Result<String> = runCatching {
        val name = rawName.trim().lowercase(Locale.US)
            .replace(Regex("""[^a-z0-9-]"""), "")
        val asset = bundled[name] ?: error("Skill '$rawName' is not installed. Use list_skills to see bundled skills.")
        val content = readAsset(asset) ?: error("Bundled skill '$name' could not be read.")
        content.take(16_000)
    }

    fun catalogText(): String = list().joinToString("\n") { "- ${it.name}: ${it.description}" }

    private fun readAsset(path: String): String? = runCatching {
        context.assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() }
    }.getOrNull()
}
