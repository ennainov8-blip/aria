package id.ai.aria.feature.chat

import id.ai.aria.conversation.ContextDiet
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
         * compaction, else that compaction's summary. Tool results are diet-adjusted:
         * the anchor prompt counted the then-newest results whole, so a new result aging
         * an old one out of the diet's recent keep subtracts that shrinkage instead of
         * over-triggering, and appended results beyond the keep count shrunk. Null when
         * nothing was ever reported, so callers do not compact blind. Attachment tokens
         * are not estimated.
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
            // Diet delta over the effective history's tool results: each contributes its
            // dieted length at its next-prompt age, minus what the base already counted
            // for it (its dieted length at anchor time, or its whole appended estimate).
            val toolIndices = (compactionAt + 1..messages.lastIndex).filter { messages[it].role == MessageRole.TOOL }
            val beforeAnchorCount = toolIndices.count { it < anchorAt }
            var beforeAnchorPosition = 0
            var dietDeltaChars = 0
            toolIndices.forEachIndexed { position, index ->
                val content = messages[index].content
                val charsNow = ContextDiet.toolResultCharsAfterDiet(content, age = toolIndices.size - 1 - position)
                dietDeltaChars += if (index < anchorAt) {
                    val charsAtAnchor = ContextDiet.toolResultCharsAfterDiet(
                        content,
                        age = beforeAnchorCount - 1 - beforeAnchorPosition++,
                    )
                    charsNow - charsAtAnchor
                } else {
                    charsNow - content.length
                }
            }
            return base + Math.floorDiv(appendedChars + dietDeltaChars, CHARS_PER_TOKEN)
        }

        // Same rough estimate the runner uses for summary usage.
        private const val CHARS_PER_TOKEN = 4
    }
}
