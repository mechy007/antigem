package ai.antigem.data.teams.run

import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.TokenUsage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TurnRunnerUsageTest {
    private fun assistant(
        id: String,
        usage: TokenUsage,
        modelId: String? = null
    ) = ChatMessage(
        id = id,
        conversationId = "test-conversation",
        role = MessageRole.ASSISTANT,
        content = "reply",
        tokenUsage = usage,
        modelId = modelId
    )

    @Test
    fun aggregatesOnlyNewAssistantRepliesAndPreservesProviderUsageSource() {
        val history = assistant(
            "old",
            TokenUsage(promptTokens = 900, outputTokens = 100, totalTokens = 1_000, model = "old-model")
        )
        val currentA = assistant(
            "current-a",
            TokenUsage(
                promptTokens = 120,
                outputTokens = 30,
                cachedTokens = 40,
                cacheCreationTokens = 10,
                totalTokens = 190,
                costUsd = 0.02,
                model = "provider/model-a"
            )
        )
        val currentB = assistant(
            "current-b",
            TokenUsage(
                promptTokens = 80,
                outputTokens = 20,
                cachedTokens = 10,
                totalTokens = 110,
                costUsd = 0.01,
                model = "provider/model-a",
                apiCalls = listOf(
                    ai.antigem.domain.model.ApiCallUsage(input = 80, output = 20, cacheRead = 10)
                )
            )
        )

        val result = TurnRunner.summarizeUsage(listOf(history, currentA, currentB), fromIndex = 1)

        assertEquals(200L, result?.inputTokens)
        assertEquals(50L, result?.outputTokens)
        assertEquals(50L, result?.cachedTokens)
        assertEquals(10L, result?.cacheCreationTokens)
        assertEquals(300L, result?.totalTokens)
        assertEquals(0.03, result?.costUsd!!, 0.000001)
        assertEquals("provider_reported", result.source)
        assertEquals("provider/model-a", result.modelId)
        assertEquals(2, result.requestCount)
    }

    @Test
    fun labelsEstimatedAndMixedUsageWithoutMisrepresentingIt() {
        val estimated = assistant(
            "estimated",
            TokenUsage(promptTokens = 10, outputTokens = 5, totalTokens = 15, isEstimated = true),
            modelId = "local-model"
        )
        val reported = assistant(
            "reported",
            TokenUsage(promptTokens = 20, outputTokens = 10, totalTokens = 30, model = "hosted-model")
        )

        assertEquals("estimated", TurnRunner.summarizeUsage(listOf(estimated))?.source)
        val mixed = TurnRunner.summarizeUsage(listOf(estimated, reported))
        assertEquals("mixed", mixed?.source)
        assertNull(mixed?.modelId)
    }

    @Test
    fun fallbackTotalIncludesCacheCreationWithoutIntOverflow() {
        val message = assistant(
            "cache-creation",
            TokenUsage(
                promptTokens = 2_000_000_000,
                outputTokens = 10,
                cachedTokens = 20,
                cacheCreationTokens = 30
            )
        )
        val result = TurnRunner.summarizeUsage(listOf(message))
        assertEquals(2_000_000_060L, result?.totalTokens)
    }

    @Test
    fun returnsUnknownWhenThereIsNoUsageRatherThanInventingZeroAsAReportedMeasurement() {
        val message = ChatMessage(
            id = "reply",
            conversationId = "test-conversation",
            role = MessageRole.ASSISTANT,
            content = "reply"
        )
        assertNull(TurnRunner.summarizeUsage(listOf(message)))
    }
}
