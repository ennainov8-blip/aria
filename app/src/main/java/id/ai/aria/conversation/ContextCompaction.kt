package id.ai.aria.conversation

/**
 * When the automatic compaction kicks in: the chat's context use reaches the configured token
 * threshold, or 85% of its context window, whichever comes first. A null threshold is off.
 * The manual suggestion threshold ("Suggest compacting at") is a separate setting and
 * does not affect this decision.
 */
object ContextCompaction {
    const val AUTO_COMPACT_AT = 0.85

    /** The thresholds the settings picker offers; null is off. */
    val AUTO_COMPACT_OPTIONS: List<Int?> = listOf(null, 64_000, 128_000, 256_000, 512_000)

    fun shouldAutoCompact(used: Int?, limit: Int, threshold: Int?): Boolean {
        if (threshold == null || used == null || used <= 0 || limit <= 0) return false
        val guard = (limit * AUTO_COMPACT_AT).toInt().coerceAtLeast(1)
        return used >= minOf(threshold, guard)
    }
}
