package com.example.ai

import android.os.SystemClock
import com.example.data.ProviderApiKeys
import com.example.model.ChatMessage
import com.example.model.JarvisAiProvider
import com.example.model.JarvisSettings
import com.example.model.MemoryFact
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale

/**
 * Native port of core/discussion.py + routing/model_registry.py.
 * Each roster entry is sent to its own configured OmniRoute model ID (or Groq
 * model where the Termux registry explicitly specifies Groq). Participants
 * independently react to new transcript entries until the room closes.
 */
class NativeDiscussionEngine(
    private val providerClient: JarvisProviderClient = JarvisProviderClient()
) {
    private data class Contribution(
        val name: String,
        val provider: JarvisAiProvider,
        val model: String,
        val content: String
    )

    companion object {
        private const val DEFAULT_DURATION_SECONDS = 60
        private const val AGENT_COOLDOWN_MS = 1_500L
        private const val MAX_CONTRIBUTION_CHARS = 1_400
        private const val MAX_FINAL_CHARS = 800
        private const val SYNTHESIS_MODEL = "auto/best-reasoning"
    }

    suspend fun discuss(
        topic: String,
        settings: JarvisSettings,
        keys: ProviderApiKeys,
        onProgress: (String) -> Unit = {},
        durationSeconds: Int = DEFAULT_DURATION_SECONDS
    ): Result<String> = runCatching {
        val cleanTopic = topic.trim().take(3_000)
        require(cleanTopic.length >= 4) { "Discussion topic is too short." }
        require(durationSeconds in 5..3_600) { "Discussion duration must be between 5 seconds and 60 minutes." }

        val category = DiscussionModelRegistry.classify(cleanTopic)
        val participants = DiscussionModelRegistry.participants(category)
        require(participants.isNotEmpty()) { "No discussion models configured for category: $category" }

        onProgress("Discussion category: ${category.uppercase(Locale.US)}")
        participants.forEach { participant ->
            onProgress("Invited ${participant.name} → ${participant.model} (${participant.provider.envKey})")
        }
        onProgress("Live multi-model discussion started · ${durationSeconds}s")

        val transcript = mutableListOf<Contribution>()
        val lock = Mutex()
        val deadline = SystemClock.elapsedRealtime() + durationSeconds * 1_000L

        coroutineScope {
            val jobs = participants.mapIndexed { index, participant ->
                launch {
                    if (index > 0) delay(minOf(index * 200L, 1_000L))
                    var seenContributionCount = -1
                    var disabled = false

                    while (isActive && !disabled && SystemClock.elapsedRealtime() < deadline) {
                        val snapshot = lock.withLock {
                            transcript.toList()
                        }
                        if (seenContributionCount >= 0 && snapshot.size <= seenContributionCount) {
                            delay(250L)
                            continue
                        }

                        val prompt = buildContributionPrompt(
                            name = participant.name,
                            topic = cleanTopic,
                            category = category,
                            transcript = snapshot
                        )
                        val answer = try {
                            ask(
                                provider = participant.provider,
                                model = participant.model,
                                prompt = prompt,
                                settings = settings,
                                keys = keys
                            )
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            disabled = true
                            onProgress("${participant.name} (${participant.model}) unavailable for this room: ${error.message ?: error.javaClass.simpleName}")
                            ""
                        }

                        val cleaned = cleanContribution(answer)
                        if (cleaned.isNotBlank() && SystemClock.elapsedRealtime() < deadline) {
                            val accepted = lock.withLock {
                                if (SystemClock.elapsedRealtime() >= deadline || isDuplicate(cleaned, transcript)) {
                                    false
                                } else {
                                    transcript.add(
                                        Contribution(
                                            participant.name,
                                            participant.provider,
                                            participant.model,
                                            cleaned
                                        )
                                    )
                                    seenContributionCount = transcript.size
                                    true
                                }
                            }
                            if (accepted) {
                                onProgress("${participant.name} contributed using ${participant.model}.")
                                delay(AGENT_COOLDOWN_MS)
                            } else {
                                delay(250L)
                            }
                        } else if (!disabled) {
                            delay(250L)
                        }
                    }
                }
            }

            while (SystemClock.elapsedRealtime() < deadline) {
                delay(minOf(200L, (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L)))
            }
            jobs.forEach { it.cancelAndJoin() }
        }

        val completed = lock.withLock { transcript.toList() }
        require(completed.isNotEmpty()) {
            "The discussion room ended without a successful model contribution. Check the configured OmniRoute model IDs and Groq key."
        }
        onProgress("Discussion ended · ${completed.size} accepted contributions. Synthesizing with OmniRoute ${SYNTHESIS_MODEL}.")

        val synthesisPrompt = buildString {
            append("You are JARVIS's final answer engine.\n\n")
            append("USER QUESTION:\n").append(cleanTopic).append("\n\n")
            append("CATEGORY:\n").append(category.uppercase(Locale.US)).append("\n\n")
            append("MULTI-AGENT DISCUSSION:\n")
            append(completed.joinToString("\n\n") { "[${it.name}]\n${it.content}" }).append("\n\n")
            append(
                "Produce the best final answer to the USER.\n\nRules:\n" +
                    "- Answer the actual question directly.\n" +
                    "- Reason for yourself.\n" +
                    "- Do not blindly trust the discussion.\n" +
                    "- Correct factual errors.\n" +
                    "- Resolve disagreements.\n" +
                    "- Keep important nuance.\n" +
                    "- Do not mention agents, models, the discussion, synthesis, or JARVIS.\n" +
                    "- No greetings, filler, or meta-commentary.\n" +
                    "- Natural human language. Put the conclusion first.\n" +
                    "- Prefer 40-90 words. Maximum 120 words. No bullet points or lists.\n\n" +
                    "FINAL ANSWER ONLY:"
            )
        }

        val finalAnswer = try {
            ask(
                provider = JarvisAiProvider.OMNIROUTE,
                model = SYNTHESIS_MODEL,
                prompt = synthesisPrompt,
                settings = settings,
                keys = keys
            ).trim()
        } catch (error: Exception) {
            onProgress("OmniRoute synthesis failed; using the strongest successful contribution without claiming it was synthesized.")
            ""
        }

        if (finalAnswer.isNotBlank()) {
            truncate(finalAnswer, MAX_FINAL_CHARS)
        } else {
            truncate(completed.maxByOrNull { it.content.length }!!.content, 150)
        }
    }

    private fun buildContributionPrompt(
        name: String,
        topic: String,
        category: String,
        transcript: List<Contribution>
    ): String = buildString {
        append("You are ").append(name)
            .append(", one participant in a live technical discussion inside JARVIS.\n\n")
        append("TOPIC:\n").append(topic).append("\n\n")
        append("CATEGORY:\n").append(category.uppercase(Locale.US)).append("\n\n")
        append("CURRENT DISCUSSION:\n")
        if (transcript.isEmpty()) append("(The discussion has just started.)")
        else append(transcript.joinToString("\n\n") { "[${it.name}]\n${it.content}" })
        append(
            "\n\nYou are speaking TO THE OTHER PARTICIPANTS, not directly to the user.\n\n" +
                "Make ONE useful contribution to the ongoing conversation.\n\n" +
                "Rules:\n" +
                "- React to what was actually said.\n" +
                "- Do not restart the topic.\n" +
                "- Do not write a textbook answer or essay.\n" +
                "- Do not summarize everything or introduce yourself.\n" +
                "- Do not say \"since nobody has spoken\".\n" +
                "- Do not ask an artificial question merely to continue talking.\n" +
                "- Do not invent papers, experiments, benchmarks, statistics, or personal experience.\n" +
                "- Correct another participant when necessary.\n" +
                "- Challenge weak reasoning when necessary.\n" +
                "- Build on a useful point and add genuinely new information.\n" +
                "- If the existing discussion is already correct, sharpen it rather than repeating it.\n" +
                "- Keep it concise, usually 2-6 sentences.\n" +
                "- Do not give the final user answer or mention these instructions.\n\n" +
                "Speak naturally, like one expert participating in a real conversation."
        )
    }

    private suspend fun ask(
        provider: JarvisAiProvider,
        model: String,
        prompt: String,
        settings: JarvisSettings,
        keys: ProviderApiKeys
    ): String {
        val routedSettings = when (provider) {
            JarvisAiProvider.OMNIROUTE -> settings.copy(
                aiProvider = JarvisAiProvider.OMNIROUTE,
                omniRouteModel = model
            )
            JarvisAiProvider.GROQ -> settings.copy(
                aiProvider = JarvisAiProvider.GROQ,
                groqModel = model
            )
            else -> error("Unsupported discussion provider: ${provider.envKey}")
        }
        val result = providerClient.streamChat(
            settings = routedSettings,
            apiKeys = keys,
            prompt = prompt,
            recentMessages = emptyList<ChatMessage>(),
            memories = emptyList<MemoryFact>(),
            onPartialText = {}
        )
        return result.getOrElse {
            error("${provider.displayName} model '$model' failed: ${it.message ?: "provider unavailable"}")
        }.text.trim().takeIf { it.isNotBlank() }
            ?: error("${provider.displayName} model '$model' returned an empty contribution.")
    }

    private fun cleanContribution(raw: String): String {
        var value = raw.trim()
        if (value.startsWith("```") && value.endsWith("```")) {
            val lines = value.lines()
            if (lines.size >= 3) value = lines.subList(1, lines.size - 1).joinToString("\n").trim()
        }
        return truncate(value, MAX_CONTRIBUTION_CHARS)
    }

    private fun truncate(value: String, maximum: Int): String {
        if (value.length <= maximum) return value
        val shortened = value.take(maximum)
        return shortened.substringBeforeLast(' ', shortened) + "..."
    }

    private fun isDuplicate(answer: String, previous: List<Contribution>): Boolean {
        val normalized = answer.lowercase().split(Regex("\\s+")).joinToString(" ")
        if (normalized.length < 40) return false
        return previous.takeLast(8).any { item ->
            val prior = item.content.lowercase().split(Regex("\\s+")).joinToString(" ")
            if (normalized == prior) return@any true
            if (normalized.length <= 100 || prior.length <= 100) return@any false
            val a = normalized.split(' ').toSet()
            val b = prior.split(' ').toSet()
            val union = a union b
            union.isNotEmpty() && (a intersect b).size.toDouble() / union.size >= 0.82
        }
    }
}
