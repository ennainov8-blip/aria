package id.ai.aria.feature.chat

import id.ai.aria.data.db.MessageEntity
import id.ai.aria.data.db.MessageRole

data class ContextMeter(val used: Int, val limit: Int, val custom: Int? = null) {
    val fraction: Float get() = (used.toFloat() / limit).coerceIn(0f, 1f)

    companion object {
        const val DEFAULT_LIMIT = 128_000

        fun limitFor(contextLength: Int?): Int = contextLength?.takeIf { it > 0 } ?: DEFAULT_LIMIT

        fun usedBy(messages: List<MessageEntity>): Int? {
            val reply = messages.asReversed().takeWhile { it.role != MessageRole.COMPACTION }.firstNotNullOfOrNull { row ->
                row.promptTokens?.takeIf { row.role == MessageRole.ASSISTANT }?.let { it + (row.completionTokens ?: 0) }
            }
            return reply ?: messages.lastOrNull { it.role == MessageRole.COMPACTION }?.completionTokens
        }

        /**
         * [usedBy] projected to the next model call: the last reported use plus an
         * estimate of the rows appended since that report (tool results, queued user
         * messages), which the provider has not counted yet. The anchor is the same one
         * [usedBy] picks — the newest assistant round with reported usage after the last
         * compaction, else that compaction's summary — and rows before it are never
         * re-estimated. Null when nothing was ever reported, so callers do not compact
         * blind. Attachment tokens are not estimated.
         */
        fun projectedUsedBy(messages: List<MessageEntity>): Int? {
            val compactionAt = messages.indexOfLast { it.role == MessageRole.COMPACTION }
            val replyAt = (messages.lastIndex downTo compactionAt + 1).firstOrNull { index ->
                val row = messages[index]
                row.role == MessageRole.ASSISTANT && row.promptTokens != null
            }
            val anchorAt: Int
            val base: Int
            if (replyAt != null) {
                anchorAt = replyAt
                base = messages[replyAt].let { (it.promptTokens ?: 0) + (it.completionTokens ?: 0) }
            } else if (compactionAt >= 0) {
                anchorAt = compactionAt
                base = messages[compactionAt].completionTokens ?: return null
            } else {
                return null
            }
            val appendedChars = (anchorAt + 1..messages.lastIndex).sumOf { index ->
                val row = messages[index]
                row.content.length + (row.contextNote?.length ?: 0)
            }
            return base + appendedChars / CHARS_PER_TOKEN
        }

        // Same rough estimate the runner uses for summary usage.
        private const val CHARS_PER_TOKEN = 4
    }
}
