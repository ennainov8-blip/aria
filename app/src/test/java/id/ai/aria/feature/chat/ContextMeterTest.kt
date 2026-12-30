package id.ai.aria.feature.chat

import id.ai.aria.data.db.MessageEntity
import id.ai.aria.data.db.MessageRole
import id.ai.aria.data.db.MessageStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContextMeterTest {
    private fun row(
        role: MessageRole,
        prompt: Int? = null,
        completion: Int? = null,
        content: String = "",
        contextNote: String? = null,
    ) = MessageEntity(
        id = "m", chatId = "chat", role = role, content = content, reasoning = null, status = MessageStatus.COMPLETE,
        errorText = null, createdAt = 0, modelId = null, toolCallsJson = null, toolCallId = null,
        promptTokens = prompt, completionTokens = completion, contextNote = contextNote,
    )

    @Test
    fun `the context is the last round, not the sum of all rounds`() {
        val messages = listOf(
            row(MessageRole.USER),
            row(MessageRole.ASSISTANT, prompt = 1_000, completion = 200),
            row(MessageRole.TOOL),
            row(MessageRole.ASSISTANT, prompt = 1_400, completion = 100),
        )

        assertEquals(1_500, ContextMeter.usedBy(messages))
    }

    @Test
    fun `a failed round without usage falls back to the previous one`() {
        val messages = listOf(row(MessageRole.ASSISTANT, prompt = 900, completion = 50), row(MessageRole.ASSISTANT))

        assertEquals(950, ContextMeter.usedBy(messages))
    }

    @Test
    fun `nothing is known before the first reply finished`() {
        assertNull(ContextMeter.usedBy(listOf(row(MessageRole.USER))))
    }

    @Test
    fun `the projection adds tool results appended since the last reported round`() {
        val messages = listOf(
            row(MessageRole.USER),
            row(MessageRole.ASSISTANT, prompt = 1_000, completion = 200),
            row(MessageRole.TOOL, content = "x".repeat(4_000)),
        )

        assertEquals(1_200, ContextMeter.usedBy(messages))
        assertEquals(2_200, ContextMeter.projectedUsedBy(messages))
    }

    @Test
    fun `the projection adds an appended user message and its context note`() {
        val messages = listOf(
            row(MessageRole.ASSISTANT, prompt = 1_000, completion = 0),
            row(MessageRole.USER, content = "x".repeat(800), contextNote = "y".repeat(400)),
        )

        assertEquals(1_300, ContextMeter.projectedUsedBy(messages))
    }

    @Test
    fun `the projection anchors on the newest reported round only`() {
        val messages = listOf(
            row(MessageRole.ASSISTANT, prompt = 1_000, completion = 0),
            row(MessageRole.TOOL, content = "x".repeat(40_000)),
            row(MessageRole.ASSISTANT, prompt = 11_000, completion = 0),
            row(MessageRole.TOOL, content = "x".repeat(4_000)),
        )

        assertEquals(12_000, ContextMeter.projectedUsedBy(messages))
    }

    @Test
    fun `the projection after compaction is the summary plus what followed it`() {
        val messages = listOf(
            row(MessageRole.ASSISTANT, prompt = 100_000, completion = 1_000),
            row(MessageRole.TOOL, content = "x".repeat(40_000)),
            row(MessageRole.COMPACTION, prompt = 110_000, completion = 500),
            row(MessageRole.USER, content = "x".repeat(4_000)),
        )

        assertEquals(1_500, ContextMeter.projectedUsedBy(messages))
    }

    @Test
    fun `the projection is unknown without reported usage or a compaction`() {
        val messages = listOf(
            row(MessageRole.USER, content = "x".repeat(400_000)),
            row(MessageRole.TOOL, content = "x".repeat(400_000)),
        )

        assertNull(ContextMeter.projectedUsedBy(messages))
        assertNull(ContextMeter.projectedUsedBy(emptyList()))
    }

    @Test
    fun `the limit comes from the model or falls back to the default`() {
        assertEquals(200_000, ContextMeter.limitFor(200_000))
        assertEquals(ContextMeter.DEFAULT_LIMIT, ContextMeter.limitFor(null))
        assertEquals(ContextMeter.DEFAULT_LIMIT, ContextMeter.limitFor(0))
    }

    @Test
    fun `the ring never overflows`() {
        assertEquals(0.5f, ContextMeter(64_000, 128_000).fraction, 0f)
        assertEquals(1f, ContextMeter(150_000, 128_000).fraction, 0f)
    }
}
