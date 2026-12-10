package com.example.ai

import com.example.model.JarvisAiProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscussionModelRegistryTest {
    @Test
    fun complexTopicsUseTermuxComplexRoster() {
        assertEquals("complex", DiscussionModelRegistry.classify("Analyze the physics of black holes"))
        val roster = DiscussionModelRegistry.participants("complex")
        assertEquals(listOf("gpt-5.6-luna-xhigh", "openai/gpt-oss-20b"), roster.map { it.model })
        assertEquals(JarvisAiProvider.OMNIROUTE, roster.first().provider)
        assertEquals(JarvisAiProvider.GROQ, roster.last().provider)
    }

    @Test
    fun creativeAndSimpleTopicsUseTheirOwnCuratedRosters() {
        assertEquals("creative", DiscussionModelRegistry.classify("Brainstorm names for my robotics project"))
        assertEquals(
            listOf("gpt-5.6-luna", "cfp/qwen/qwen3-30b-a3b-fp8", "dva/kimi-k3-max", "openai/gpt-oss-20b"),
            DiscussionModelRegistry.participants("creative").map { it.model }
        )
        assertEquals("simple", DiscussionModelRegistry.classify("What is the capital of France?"))
        assertEquals(
            listOf(
                "cfp/qwen/qwen3-30b-a3b-fp8",
                "cfp/meta-llama/llama-3.3-70b-instruct-fp8-fast",
                "openai/gpt-oss-20b"
            ),
            DiscussionModelRegistry.participants("simple").map { it.model }
        )
    }

    @Test
    fun ambiguousTopicsFallBackToComplexRoster() {
        assertEquals("complex", DiscussionModelRegistry.classify("Compare these two approaches"))
        assertTrue(DiscussionModelRegistry.participants("complex").isNotEmpty())
    }
}
