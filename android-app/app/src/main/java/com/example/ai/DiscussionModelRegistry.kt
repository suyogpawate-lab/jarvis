package com.example.ai

import com.example.model.JarvisAiProvider

/**
 * Direct native port of routing/model_registry.py and routing/router.py.
 * Keep participant IDs and category membership aligned with the Termux build.
 */
internal object DiscussionModelRegistry {
    data class Participant(
        val name: String,
        val provider: JarvisAiProvider,
        val model: String
    )

    private val models = mapOf(
        "simple" to listOf(
            Participant("Qwen", JarvisAiProvider.OMNIROUTE, "cfp/qwen/qwen3-30b-a3b-fp8"),
            Participant("Llama", JarvisAiProvider.OMNIROUTE, "cfp/meta-llama/llama-3.3-70b-instruct-fp8-fast"),
            Participant("Groq", JarvisAiProvider.GROQ, "openai/gpt-oss-20b")
        ),
        "creative" to listOf(
            Participant("GPT-5.6 Luna", JarvisAiProvider.OMNIROUTE, "gpt-5.6-luna"),
            Participant("Qwen", JarvisAiProvider.OMNIROUTE, "cfp/qwen/qwen3-30b-a3b-fp8"),
            Participant("Kimi", JarvisAiProvider.OMNIROUTE, "dva/kimi-k3-max"),
            Participant("Groq", JarvisAiProvider.GROQ, "openai/gpt-oss-20b")
        ),
        "complex" to listOf(
            Participant("GPT-5.6 Luna", JarvisAiProvider.OMNIROUTE, "gpt-5.6-luna-xhigh"),
            Participant("Groq", JarvisAiProvider.GROQ, "openai/gpt-oss-20b")
        )
    )

    fun classify(topic: String): String {
        val text = topic.lowercase().trim()
        val creative = listOf(
            "write a story", "write me a story", "story about", "fiction",
            "science fiction", "sci-fi", "brainstorm", "brainstorming",
            "give me names", "name my", "names for my", "design an",
            "design a", "creative ideas", "invent", "imagine", "plot ideas"
        )
        if (creative.any { phrase -> text.contains(phrase) }) return "creative"

        val complexDomains = listOf(
            "physics", "quantum", "relativity", "mechanics", "mathematics", "math",
            "calculus", "programming", "python", "coding", "algorithm", "robotics",
            "engineering", "chemistry", "organic chemistry", "neural network",
            "machine learning", "deep learning", "artificial intelligence", "ai",
            "thermodynamics", "electromagnetism", "astrophysics", "cosmology",
            "cosmological", "universe", "multiverse", "big bang", "big crunch",
            "inflation", "black hole", "dark matter", "dark energy", "spacetime",
            "gravity", "biology", "genetics", "photosynthesis", "research"
        )
        if (complexDomains.any { domain -> text.contains(domain) }) return "complex"

        val simple = listOf(
            "what is ", "who is ", "where is ", "when is ", "define ",
            "meaning of ", "meaning?", "how many ", "how much ",
            "what does ", "what are "
        )
        if (simple.any { phrase -> text.contains(phrase) }) return "simple"
        return "complex"
    }

    fun participants(category: String): List<Participant> =
        models[category.lowercase().trim()].orEmpty()
}
