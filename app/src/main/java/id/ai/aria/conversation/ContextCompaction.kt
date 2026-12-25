package id.ai.aria.conversation

/**
 * When the automatic compaction kicks in: the chat's context window is 85% full.
 * The manual suggestion threshold ("Suggest compacting at") is a separate setting and
 * does not affect this decision.
 */
object ContextCompaction {
    const val AUTO_COMPACT_AT = 0.85

    fun shouldAutoCompact(used: Int?, limit: Int, enabled: Boolean = true): Boolean {
        if (!enabled || used == null || used <= 0 || limit <= 0) return false
        val threshold = (limit * AUTO_COMPACT_AT).toInt().coerceAtLeast(1)
        return used >= threshold
    }
}
