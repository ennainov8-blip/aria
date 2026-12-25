package id.ai.aria.data.usage

import id.ai.aria.data.db.MessageEntity
import id.ai.aria.data.db.MessageRole
import id.ai.aria.data.db.MessageStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatUsageTest {
    private var clock = 0L

    private fun row(
        role: MessageRole = MessageRole.ASSISTANT,
        prompt: Int? = null,
        completion: Int? = null,
        cached: Int? = null,
        cost: Double? = null,
    ) = MessageEntity(
        id = "m${++clock}", chatId = "c", role = role, content = "", reasoning = null, status = MessageStatus.COMPLETE,
        errorText = null, createdAt = clock, modelId = null, toolCallsJson = null, toolCallId = null,
        promptTokens = prompt, completionTokens = completion, cachedTokens = cached, costUsd = cost,
    )

    @Test
    fun `every model call of the chat is added up, tool rounds included`() {
        val messages = listOf(
            row(MessageRole.USER),
            row(prompt = 1_000, completion = 50, cached = 800),
            row(prompt = 1_200, completion = 60, cached = 900),
            row(prompt = 1_500, completion = 100),
            row(MessageRole.USER),
            row(prompt = 12_300, completion = 28, cached = 11_100),
            row(MessageRole.COMPACTION, prompt = 4_000, completion = 500),
        )

        val usage = ChatUsage.of(messages)

        assertEquals(20_000L, usage.input)
        assertEquals(738L, usage.output)
        assertEquals(12_800L, usage.cached)
        assertEquals(5, usage.replies)
        assertEquals(20_738L, usage.total)
        assertEquals(64, usage.cachePercent)
    }

    @Test
    fun `messages without provider usage are skipped`() {
        val messages = listOf(
            row(prompt = null, completion = null),
            row(prompt = 900, completion = 10),
            row(role = MessageRole.TOOL, prompt = 100, completion = 100),
            row(role = MessageRole.USER, prompt = 100, completion = 10),
        )

        val usage = ChatUsage.of(messages)

        assertEquals(900L, usage.input)
        assertEquals(10L, usage.output)
        assertEquals(1, usage.replies)
        assertEquals(0, usage.cachePercent)
        assertEquals(0, usage.cached)
    }

    @Test
    fun `cost is only reported when a provider reported one`() {
        val priced = ChatUsage.of(listOf(row(prompt = 100, completion = 10, cost = 0.5), row(prompt = 100, completion = 10, cost = 0.25)))
        assertEquals(0.75, priced.costUsd!!, 0.0001)

        val unpriced = ChatUsage.of(listOf(row(prompt = 100, completion = 10)))
        assertNull(unpriced.costUsd)
    }

    @Test
    fun `the cache share is null without input and clamped to 100`() {
        assertNull(ChatUsage(input = 0, output = 0).cachePercent)
        assertEquals(50, ChatUsage(input = 1_000, output = 0, cached = 500).cachePercent)
        assertEquals(100, ChatUsage(input = 100, output = 0, cached = 200).cachePercent)
    }

    @Test
    fun `an empty chat has no usage`() {
        val usage = ChatUsage.of(emptyList())
        assertEquals(0L, usage.total)
        assertEquals(0, usage.replies)
        assertNull(usage.costUsd)
    }
}
