package com.example.ai

import android.content.Context
import com.example.data.ProviderApiKeys
import com.example.model.JarvisAiProvider
import com.example.model.JarvisSettings
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Durable multi-step native task orchestration.
 * Plans are created by OmniRoute (Groq fallback), persisted locally, and executed one
 * verified native-tool step at a time. No shell, Termux, Python, or arbitrary code execution.
 */
class NativeAgentTaskEngine(
    context: Context,
    private val providerClient: JarvisProviderClient = JarvisProviderClient()
) {
    private val appContext = context.applicationContext
    private val root = File(appContext.filesDir, "agent_tasks")

    init {
        root.mkdirs()
        recoverInterrupted()
    }

    suspend fun plan(
        goal: String,
        settings: JarvisSettings,
        keys: ProviderApiKeys
    ): Result<JSONObject> = runCatching {
        val cleanGoal = goal.trim().replace(Regex("\\s+"), " ").take(3000)
        require(cleanGoal.length >= 4) { "Task goal must contain at least four characters." }
        NativeWebSearchEngine().validateQuery(cleanGoal)
        val prompt = """
You are JARVIS's native Android task planner. Create an executable, sequential workflow for this goal:
$cleanGoal

Return ONLY valid JSON:
{"goal":"...","steps":[{"title":"short label","action":"one atomic instruction"}]}

Rules:
- Produce 1 to 8 steps, in dependency order.
- Every action must be one atomic instruction that can be carried out using JARVIS's existing native Android tools.
- Use public-web search, web page reading, Local RAG, Android app intents, screen tools, Gmail, WhatsApp, and other available native tools only when relevant.
- Never request shell, terminal, Termux, Python, arbitrary scripts, file-system access outside app-owned research storage, or unsupported tools.
- Prefer inspect/read/search before actions that change state.
- Avoid sending messages, posting, deleting, purchasing, calling, sharing, or changing settings unless essential; those steps will require typed approval.
- Do not invent contacts, recipients, URLs, or personal facts.
- Do not create tasks that locate, acquire, use, or facilitate restricted dangerous content or activities.
- No nested task commands. Do not claim anything has been executed.
""".trimIndent()
        val omni = providerClient.streamChat(
            settings = settings.copy(aiProvider = JarvisAiProvider.OMNIROUTE),
            apiKeys = keys,
            prompt = prompt,
            recentMessages = emptyList(),
            memories = emptyList(),
            onPartialText = {}
        )
        val raw = if (omni.isSuccess) omni.getOrThrow().text else {
            if (keys.groqKeyList.isEmpty()) error("OmniRoute planning failed and no Groq fallback key is configured: ${omni.exceptionOrNull()?.message}")
            providerClient.streamChat(
                settings = settings.copy(aiProvider = JarvisAiProvider.GROQ),
                apiKeys = keys,
                prompt = prompt,
                recentMessages = emptyList(),
                memories = emptyList(),
                onPartialText = {}
            ).getOrElse { error("Task planning failed: ${it.message ?: "provider unavailable"}") }.text
        }
        val parsed = extractObject(raw)
        val rawSteps = parsed.optJSONArray("steps") ?: error("Planner returned no steps array.")
        require(rawSteps.length() in 1..MAX_STEPS) { "Planner must return between 1 and $MAX_STEPS steps." }
        val steps = JSONArray()
        for (index in 0 until rawSteps.length()) {
            val item = rawSteps.optJSONObject(index)
            val action = (item?.optString("action")?.takeIf { it.isNotBlank() }
                ?: rawSteps.optString(index)).trim()
            val title = item?.optString("title")?.trim().orEmpty().ifBlank { "Step ${index + 1}" }
            require(action.isNotBlank() && action.length <= MAX_ACTION_CHARS) { "Step ${index + 1} is empty or too long." }
            require(!Regex("(?i)^\\s*/(?:agent|task)\\b").containsMatchIn(action)) { "Nested task commands are not allowed." }
            require(!Regex("(?i)\\b(shell|terminal|termux|python script|execute code|run a script)\\b").containsMatchIn(action)) {
                "Planner requested a shell or script action, which this standalone app does not support."
            }
            val approval = REQUIRES_APPROVAL.containsMatchIn(action)
            steps.put(JSONObject()
                .put("number", index + 1)
                .put("title", title.take(100))
                .put("action", action)
                .put("requires_approval", approval)
                .put("status", "PENDING")
                .put("result", JSONObject.NULL))
        }
        val id = "task-" + UUID.randomUUID().toString().replace("-", "").take(8)
        val task = JSONObject()
            .put("id", id)
            .put("goal", cleanGoal)
            .put("planner", if (omni.isSuccess) "OmniRoute" else "Groq fallback")
            .put("status", "PLANNED")
            .put("current_step", 0)
            .put("steps", steps)
            .put("created_at_ms", System.currentTimeMillis())
            .put("updated_at_ms", System.currentTimeMillis())
        save(task)
        event(id, "planned", "Created ${steps.length()} sequential steps.")
        task
    }

    suspend fun run(
        taskId: String,
        executeStep: suspend (String) -> Result<String>,
        onProgress: (String) -> Unit = {}
    ): String {
        val task = read(taskId) ?: return "Task not found: $taskId"
        if (task.optString("status") !in setOf("PLANNED", "PAUSED_RECOVERY")) {
            return "Task $taskId cannot run from status ${task.optString("status")}."
        }
        val steps = task.optJSONArray("steps") ?: return "Task record has no steps."
        var index = task.optInt("current_step").coerceIn(0, steps.length())
        if (index >= steps.length()) {
            task.put("status", "COMPLETED")
            save(task)
            return render(task)
        }

        while (index < steps.length()) {
            val latestTask = read(taskId)
            if (latestTask?.optString("status") == "CANCELLED") return render(latestTask)
            val step = steps.optJSONObject(index) ?: break
            val stepStatus = step.optString("status")
            if (stepStatus == "NEEDS_REVIEW") {
                task.put("status", "PAUSED_RECOVERY")
                save(task)
                return render(task) + "\nThe interrupted step may already have changed device state. Inspect it before using /agent retry $taskId."
            }
            if (step.optBoolean("requires_approval") && stepStatus != "APPROVED") {
                step.put("status", "WAITING_APPROVAL")
                task.put("status", "WAITING_APPROVAL")
                task.put("current_step", index)
                save(task)
                event(taskId, "approval_required", "Step ${index + 1} requires typed approval.")
                return render(task)
            }

            step.put("status", "RUNNING")
            step.put("started_at_ms", System.currentTimeMillis())
            task.put("status", "RUNNING")
            task.put("current_step", index)
            save(task)
            onProgress("Agent task $taskId: step ${index + 1}/${steps.length()} — ${step.optString("title")}")
            val result = try {
                executeStep(step.optString("action"))
            } catch (error: Exception) {
                Result.failure(error)
            }
            val cancelledDuringStep = read(taskId)
            if (cancelledDuringStep?.optString("status") == "CANCELLED") {
                if (result.isSuccess) {
                    step.put("status", "COMPLETED")
                    step.put("result", result.getOrThrow().take(1600))
                } else {
                    step.put("status", "FAILED")
                    step.put("result", (result.exceptionOrNull()?.message ?: "Step stopped during cancellation.").take(1000))
                }
                step.put("finished_at_ms", System.currentTimeMillis())
                task.put("status", "CANCELLED")
                save(task)
                return render(task)
            }
            if (result.isFailure) {
                val message = result.exceptionOrNull()?.message ?: "Native step failed."
                step.put("status", "FAILED")
                step.put("result", message.take(1000))
                step.put("finished_at_ms", System.currentTimeMillis())
                task.put("status", "FAILED")
                task.put("error", message.take(500))
                save(task)
                event(taskId, "step_failed", "Step ${index + 1}: $message")
                return render(task)
            }
            val verified = result.getOrThrow()
            step.put("status", "COMPLETED")
            step.put("result", verified.take(1600))
            step.put("finished_at_ms", System.currentTimeMillis())
            index++
            task.put("current_step", index)
            save(task)
            event(taskId, "step_completed", "Step $index completed.")
        }

        task.put("status", "COMPLETED")
        task.put("completed_at_ms", System.currentTimeMillis())
        save(task)
        event(taskId, "completed", "All steps completed.")
        return render(task)
    }

    fun approve(taskId: String, typedInput: Boolean): String {
        if (!typedInput) return "Approval is accepted only from typed chat input, not voice."
        val task = read(taskId) ?: return "Task not found: $taskId"
        if (task.optString("status") != "WAITING_APPROVAL") return "Task is not waiting for approval."
        val steps = task.optJSONArray("steps") ?: return "Task has no steps."
        val step = steps.optJSONObject(task.optInt("current_step")) ?: return "Current task step is missing."
        step.put("status", "APPROVED")
        task.put("status", "PLANNED")
        save(task)
        event(taskId, "approved", "User approved step ${step.optInt("number")}.")
        return "Approved step ${step.optInt("number")} for $taskId. Run /agent run $taskId to continue."
    }

    fun retryInterruptedStep(taskId: String, typedInput: Boolean): String {
        if (!typedInput) return "Retry approval is accepted only from typed chat input."
        val task = read(taskId) ?: return "Task not found: $taskId"
        if (task.optString("status") != "PAUSED_RECOVERY") return "Task is not paused for recovery."
        val steps = task.optJSONArray("steps") ?: return "Task has no steps."
        val step = steps.optJSONObject(task.optInt("current_step")) ?: return "Current step is missing."
        if (step.optString("status") != "NEEDS_REVIEW") return "No interrupted step needs an explicit retry."
        step.put("status", "PENDING")
        step.put("result", "User explicitly authorized retry after reviewing possible prior side effects.")
        task.put("status", "PLANNED")
        save(task)
        event(taskId, "retry_authorized", "User explicitly authorized retry of step ${step.optInt("number")}.")
        return "Retry authorized for step ${step.optInt("number")}. Run /agent run $taskId to continue."
    }

    fun deny(taskId: String, typedInput: Boolean): String {
        if (!typedInput) return "Denial is accepted only from typed chat input."
        val task = read(taskId) ?: return "Task not found: $taskId"
        if (task.optString("status") != "WAITING_APPROVAL") return "Task is not waiting for approval."
        val steps = task.optJSONArray("steps") ?: return "Task has no steps."
        val step = steps.optJSONObject(task.optInt("current_step"))
        step?.put("status", "DENIED")
        task.put("status", "CANCELLED")
        task.put("error", "A step was denied; later steps were not executed.")
        save(task)
        event(taskId, "denied", "User denied the pending step.")
        return render(task)
    }

    fun cancel(taskId: String): String {
        val task = read(taskId) ?: return "Task not found: $taskId"
        if (task.optString("status") in setOf("COMPLETED", "FAILED", "CANCELLED")) return "Task is already ${task.optString("status")}."
        task.put("status", "CANCELLED")
        save(task)
        event(taskId, "cancelled", "Task cancelled by user.")
        return render(task)
    }

    fun status(taskId: String): String = read(taskId)?.let(::render) ?: "Task not found: $taskId"

    fun list(): String {
        val tasks = root.listFiles()?.filter { it.name.matches(Regex("task-[a-f0-9]{8}\\.json")) }
            ?.mapNotNull { runCatching { JSONObject(it.readText()) }.getOrNull() }
            ?.sortedByDescending { it.optLong("updated_at_ms") }
            ?.take(20).orEmpty()
        if (tasks.isEmpty()) return "No saved agent tasks."
        return tasks.joinToString("\n") { "${it.optString("id")} — ${it.optString("status")} — ${it.optString("goal").take(90)}" }
    }

    fun history(limit: Int = 20): String {
        val file = File(root, "events.jsonl")
        val rows = runCatching { file.readLines().takeLast(limit.coerceIn(1, 50)) }.getOrDefault(emptyList())
        return if (rows.isEmpty()) "No agent task events have been recorded."
        else "Recent agent task events:\n" + rows.joinToString("\n") { it.take(240) }
    }

    fun recoverInterrupted() {
        root.listFiles()?.filter { it.name.matches(Regex("task-[a-f0-9]{8}\\.json")) }?.forEach { file ->
            val task = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return@forEach
            if (task.optString("status") != "RUNNING") return@forEach
            val steps = task.optJSONArray("steps") ?: return@forEach
            val step = steps.optJSONObject(task.optInt("current_step"))
            step?.put("status", "NEEDS_REVIEW")
            step?.put("result", "Interrupted before completion was verified. The action was not automatically repeated.")
            task.put("status", "PAUSED_RECOVERY")
            task.put("error", "Process interruption; inspect current step before retry.")
            save(task)
            event(task.optString("id"), "recovered", "Interrupted task paused for review.")
        }
    }

    private fun createTaskFile(id: String) = File(root, "$id.json")

    private fun read(id: String): JSONObject? {
        if (!id.matches(Regex("task-[a-f0-9]{8}"))) return null
        return runCatching { JSONObject(createTaskFile(id).readText()) }.getOrNull()
    }

    private fun save(task: JSONObject) {
        root.mkdirs()
        task.put("updated_at_ms", System.currentTimeMillis())
        val file = createTaskFile(task.getString("id"))
        val temp = File(root, file.name + ".tmp")
        temp.writeText(task.toString(2))
        if (!temp.renameTo(file)) {
            file.writeText(task.toString(2))
            temp.delete()
        }
    }

    private fun event(taskId: String, name: String, detail: String) {
        runCatching {
            root.mkdirs()
            File(root, "events.jsonl").appendText(
                JSONObject().put("at_ms", System.currentTimeMillis())
                    .put("task_id", taskId).put("event", name).put("detail", detail.take(240)).toString() + "\n"
            )
        }
    }

    private fun render(task: JSONObject): String {
        val steps = task.optJSONArray("steps") ?: JSONArray()
        val completed = (0 until steps.length()).count { steps.optJSONObject(it)?.optString("status") == "COMPLETED" }
        return buildString {
            append("Agent task ").append(task.optString("id")).append(" — ").append(task.optString("status")).append("\n")
            append("Goal: ").append(task.optString("goal")).append("\n")
            append("Progress: ").append(completed).append("/").append(steps.length()).append("\n")
            for (i in 0 until steps.length()) {
                val step = steps.optJSONObject(i) ?: continue
                append(step.optInt("number")).append(". [").append(step.optString("status")).append("] ")
                    .append(step.optString("title")).append(": ").append(step.optString("action")).append("\n")
                if (step.optString("result").isNotBlank() && step.optString("result") != "null") {
                    append("   Result: ").append(step.optString("result").take(220)).append("\n")
                }
            }
            if (task.optString("status") == "WAITING_APPROVAL") {
                append("Type /agent approve ${task.optString("id")} to approve this exact step, or /agent deny ${task.optString("id")} to stop.")
            }
        }
    }

    companion object {
        private const val MAX_STEPS = 8
        private const val MAX_ACTION_CHARS = 320
        private val REQUIRES_APPROVAL = Regex(
            "(?i)\\b(send|delete|remove|post|publish|purchase|transfer|modify|change|install|uninstall|call|share|submit|clear|reset|rename|move|edit|write)\\b"
        )

        private fun extractObject(raw: String): JSONObject {
            val clean = raw.trim().replace(Regex("^\\x60{3}(?:json)?\\s*|\\s*\\x60{3}$", RegexOption.IGNORE_CASE), "")
            val candidate = if (clean.startsWith("{")) clean else {
                val start = clean.indexOf('{')
                val end = clean.lastIndexOf('}')
                if (start < 0 || end <= start) error("Planner did not return a JSON object.")
                clean.substring(start, end + 1)
            }
            return JSONObject(candidate)
        }
    }
}
