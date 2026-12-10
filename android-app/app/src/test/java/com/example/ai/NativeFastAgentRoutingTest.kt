package com.example.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeFastAgentRoutingTest {
    @Test
    fun complexTaskRequestsAreRoutedToOmniRoute() {
        assertTrue(NativeFastAgent.requiresOmniRouteReasoning("Handle the complex tasks."))
        assertTrue(NativeFastAgent.requiresOmniRouteReasoning("Please think through these complex tasks carefully."))
        assertTrue(NativeFastAgent.requiresOmniRouteReasoning("Do a technical analysis of the root cause."))
        assertFalse(NativeFastAgent.requiresOmniRouteReasoning("What is the capital of France?"))
    }

    @Test
    fun explicitAgentDiscussionsUseTheOmniRouteDiscussionPath() {
        assertTrue(NativeFastAgent.requiresDiscussion("Run a multi-agent discussion about the design."))
        assertTrue(NativeFastAgent.requiresDiscussion("Have multiple agents debate this."))
        assertFalse(NativeFastAgent.requiresDiscussion("Explain the concept briefly."))
    }
}
