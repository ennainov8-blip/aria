package id.ai.aria.data.usage

import id.ai.aria.data.db.MessageEntity
import id.ai.aria.data.db.MessageRole
import kotlin.math.roundToInt

/**
 * Provider-reported token totals for one whole chat: every assistant and compaction message that
 * carries usage is added up, so this is the accumulated spend of all model calls in the chat
 * (each tool round is its own call), not the current context size.
 */
data class ChatUsage(
    val input: Long = 0L,
    val output: Long = 0L,
    val cached: Long = 0L,
    val costUsd: Double? = null,
    val replies: Int = 0,
) {
    val total: Long get() = input + output

    /** Share of the input tokens that came from the prompt cache, 0..100; null when input is unknown. */
    val cachePercent: Int?
        get() = if (input > 0) (cached * 100.0 / input).roundToInt().coerceIn(0, 100) else null

    companion object {
        fun of(messages: List<MessageEntity>): ChatUsage {
            var input = 0L
            var output = 0L
            var cached = 0L
            var priced = 0.0
            var hasPrice = false
            var replies = 0
            for (message in messages) {
                if (message.role != MessageRole.ASSISTANT && message.role != MessageRole.COMPACTION) continue
                val prompt = message.promptTokens ?: continue
                val completion = message.completionTokens ?: continue
                input += prompt
                output += completion
                cached += message.cachedTokens ?: 0
                replies++
                message.costUsd?.let { priced += it; hasPrice = true }
            }
            return ChatUsage(input, output, cached, if (hasPrice) priced else null, replies)
        }
    }
}
