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

/**
 * One run's auto-compact gate, checked before the first round and at every round boundary
 * (after tool results are saved, before the next model call). Pure state so the anti-loop
 * rules are unit-testable without the runner:
 *
 * - A spent run budget never compacts, and does not consume or latch the gate.
 * - After a compaction the gate disarms until a check observes usage back below the
 *   trigger, so a summary that stays over the threshold cannot compact every round,
 *   while a long run that grows over the threshold again still can.
 * - A failed compaction latches off for the rest of the run; the next run tries again.
 */
class AutoCompactRunGate {
    private var armed = true
    private var failed = false

    fun decide(used: Int?, limit: Int, threshold: Int?, budgetSpent: Boolean): Boolean {
        if (failed || budgetSpent) return false
        if (!ContextCompaction.shouldAutoCompact(used, limit, threshold)) {
            // Below the trigger (or off/unknown): a real drop re-arms after a compaction.
            if (used != null && threshold != null) armed = true
            return false
        }
        return armed
    }

    fun onCompacted() {
        armed = false
    }

    fun onFailed() {
        failed = true
    }
}
