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
        return used >= trigger(limit, threshold)
    }

    /** The effective trigger: the threshold or the 85% guard, whichever comes first. */
    internal fun trigger(limit: Int, threshold: Int): Int {
        val guard = (limit * AUTO_COMPACT_AT).toInt().coerceAtLeast(1)
        return minOf(threshold, guard)
    }
}

/**
 * One run's auto-compact gate, checked before the first round and at every round boundary
 * (after tool results are saved, before the next model call). Pure state so the anti-loop
 * rules are unit-testable without the runner:
 *
 * - A spent run budget never compacts, and does not consume or latch the gate.
 * - After a compaction the gate disarms. It re-arms when a check observes usage back
 *   below the trigger, or when usage has grown substantially above the post-compaction
 *   level — a quarter of the effective trigger (64k threshold → 16k, Coding 128k → 32k)
 *   — so a summary that stays over the threshold cannot compact every round on small
 *   growth, but a run whose context keeps growing is not barred for its whole length.
 *   The post-compaction level is the first usage observed after the compaction, measured
 *   on the same scale as later checks (a summary-only figure would miss the system and
 *   tool-spec tokens the next prompt carries and could re-trigger on that offset alone).
 * - A failed compaction latches off for the rest of the run, growth included; the next
 *   run tries again.
 */
class AutoCompactRunGate {
    private var armed = true
    private var failed = false
    private var postCompactionUsed: Int? = null

    fun decide(used: Int?, limit: Int, threshold: Int?, budgetSpent: Boolean): Boolean {
        if (failed || budgetSpent) return false
        if (!ContextCompaction.shouldAutoCompact(used, limit, threshold)) {
            // Below the trigger (or off/unknown): a real drop re-arms after a compaction.
            if (used != null && threshold != null) {
                armed = true
                postCompactionUsed = null
            }
            return false
        }
        if (armed) return true
        val level = postCompactionUsed ?: run {
            postCompactionUsed = used
            return false
        }
        val allowance = (ContextCompaction.trigger(limit, threshold!!) / 4).coerceAtLeast(1)
        return used!! - level >= allowance
    }

    fun onCompacted() {
        armed = false
        postCompactionUsed = null
    }

    fun onFailed() {
        failed = true
    }
}
