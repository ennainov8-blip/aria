package id.ai.aria.conversation

import id.ai.aria.data.settings.ChatSettings
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextCompactionTest {
    @Test
    fun `off never compacts`() {
        assertFalse(ContextCompaction.shouldAutoCompact(200_000, 100_000, threshold = null))
        assertFalse(ContextCompaction.shouldAutoCompact(1_000_000, 1_000_000, threshold = null))
    }

    @Test
    fun `a 64k threshold triggers at 64k even with a large window`() {
        assertFalse(ContextCompaction.shouldAutoCompact(63_999, 1_000_000, threshold = 64_000))
        assertTrue(ContextCompaction.shouldAutoCompact(64_000, 1_000_000, threshold = 64_000))
    }

    @Test
    fun `the 85 percent guard triggers first on a small window`() {
        assertFalse(ContextCompaction.shouldAutoCompact(84_999, 100_000, threshold = 512_000))
        assertTrue(ContextCompaction.shouldAutoCompact(85_000, 100_000, threshold = 512_000))
        assertFalse(ContextCompaction.shouldAutoCompact(108_799, 128_000, threshold = 512_000))
        assertTrue(ContextCompaction.shouldAutoCompact(108_800, 128_000, threshold = 512_000))
    }

    @Test
    fun `missing or invalid numbers never compact`() {
        assertFalse(ContextCompaction.shouldAutoCompact(null, 100_000, threshold = 64_000))
        assertFalse(ContextCompaction.shouldAutoCompact(0, 100_000, threshold = 64_000))
        assertFalse(ContextCompaction.shouldAutoCompact(50_000, 0, threshold = 64_000))
        assertFalse(ContextCompaction.shouldAutoCompact(50_000, -1, threshold = 64_000))
    }

    @Test
    fun `a tiny limit still has a guard of at least one token`() {
        assertTrue(ContextCompaction.shouldAutoCompact(1, 1, threshold = 64_000))
    }

    @Test
    fun `a round boundary compacts once the threshold is crossed mid-run`() {
        val gate = AutoCompactRunGate()
        assertFalse(gate.decide(63_999, 1_000_000, threshold = 64_000, budgetSpent = false))
        assertTrue(gate.decide(64_000, 1_000_000, threshold = 64_000, budgetSpent = false))
    }

    @Test
    fun `a round boundary never compacts when off, guard included`() {
        val gate = AutoCompactRunGate()
        assertFalse(gate.decide(1_000_000, 1_000_000, threshold = null, budgetSpent = false))
        assertFalse(gate.decide(1_000_000, 1_000_000, threshold = null, budgetSpent = false))
    }

    @Test
    fun `a spent budget blocks the boundary compaction without consuming the gate`() {
        val gate = AutoCompactRunGate()
        assertFalse(gate.decide(200_000, 1_000_000, threshold = 64_000, budgetSpent = true))
        assertTrue(gate.decide(200_000, 1_000_000, threshold = 64_000, budgetSpent = false))
    }

    @Test
    fun `unknown usage at a boundary never compacts and does not latch`() {
        val gate = AutoCompactRunGate()
        assertFalse(gate.decide(null, 1_000_000, threshold = 64_000, budgetSpent = false))
        assertTrue(gate.decide(64_000, 1_000_000, threshold = 64_000, budgetSpent = false))
    }

    @Test
    fun `after compaction drops usage the gate re-arms for a later crossing`() {
        val gate = AutoCompactRunGate()
        assertTrue(gate.decide(64_000, 1_000_000, threshold = 64_000, budgetSpent = false))
        gate.onCompacted()
        assertFalse(gate.decide(10_000, 1_000_000, threshold = 64_000, budgetSpent = false))
        assertFalse(gate.decide(63_999, 1_000_000, threshold = 64_000, budgetSpent = false))
        assertTrue(gate.decide(64_000, 1_000_000, threshold = 64_000, budgetSpent = false))
    }

    @Test
    fun `compaction that does not drop usage below the trigger does not repeat on small growth`() {
        val gate = AutoCompactRunGate()
        assertTrue(gate.decide(64_000, 1_000_000, threshold = 64_000, budgetSpent = false))
        gate.onCompacted()
        assertFalse(gate.decide(70_000, 1_000_000, threshold = 64_000, budgetSpent = false))
        assertFalse(gate.decide(80_000, 1_000_000, threshold = 64_000, budgetSpent = false))
        // Only an observed drop below the trigger re-arms it.
        assertFalse(gate.decide(10_000, 1_000_000, threshold = 64_000, budgetSpent = false))
        assertTrue(gate.decide(64_000, 1_000_000, threshold = 64_000, budgetSpent = false))
    }

    @Test
    fun `substantial growth after compaction compacts again without dropping below first`() {
        val gate = AutoCompactRunGate()
        assertTrue(gate.decide(64_000, 1_000_000, threshold = 64_000, budgetSpent = false))
        gate.onCompacted()
        // First observed post-compaction level is 70k; the allowance is a quarter of the
        // 64k trigger, so growth must reach 86k before compacting again.
        assertFalse(gate.decide(70_000, 1_000_000, threshold = 64_000, budgetSpent = false))
        assertFalse(gate.decide(80_000, 1_000_000, threshold = 64_000, budgetSpent = false))
        assertFalse(gate.decide(85_999, 1_000_000, threshold = 64_000, budgetSpent = false))
        assertTrue(gate.decide(86_000, 1_000_000, threshold = 64_000, budgetSpent = false))
        // And again after that compaction, from its own post-compaction level.
        gate.onCompacted()
        assertFalse(gate.decide(90_000, 1_000_000, threshold = 64_000, budgetSpent = false))
        assertFalse(gate.decide(100_000, 1_000_000, threshold = 64_000, budgetSpent = false))
        assertTrue(gate.decide(106_000, 1_000_000, threshold = 64_000, budgetSpent = false))
    }

    @Test
    fun `a failed compaction is not retried again in the same run`() {
        val gate = AutoCompactRunGate()
        assertTrue(gate.decide(64_000, 1_000_000, threshold = 64_000, budgetSpent = false))
        gate.onFailed()
        assertFalse(gate.decide(70_000, 1_000_000, threshold = 64_000, budgetSpent = false))
        assertFalse(gate.decide(10_000, 1_000_000, threshold = 64_000, budgetSpent = false))
        assertFalse(gate.decide(64_000, 1_000_000, threshold = 64_000, budgetSpent = false))
        // Even substantial growth does not revive a failed gate in the same run.
        assertFalse(gate.decide(500_000, 1_000_000, threshold = 64_000, budgetSpent = false))
    }

    @Test
    fun `the options are off, 64k, 128k, 256k and 512k`() {
        assertEquals(listOf(null, 64_000, 128_000, 256_000, 512_000), ContextCompaction.AUTO_COMPACT_OPTIONS)
    }

    @Test
    fun `the legacy boolean migrates to a threshold`() {
        val json = Json { ignoreUnknownKeys = true }
        assertEquals(128_000, json.decodeFromString(ChatSettings.serializer(), """{"autoCompact":true}""").autoCompactThreshold)
        assertNull(json.decodeFromString(ChatSettings.serializer(), """{"autoCompact":false}""").autoCompactThreshold)
        assertEquals(128_000, json.decodeFromString(ChatSettings.serializer(), """{}""").autoCompactThreshold)
        assertNull(json.decodeFromString(ChatSettings.serializer(), """{"autoCompactThreshold":null}""").autoCompactThreshold)
        assertEquals(64_000, json.decodeFromString(ChatSettings.serializer(), """{"autoCompactThreshold":64000}""").autoCompactThreshold)
        assertEquals(64_000, json.decodeFromString(ChatSettings.serializer(), """{"autoCompact":null,"autoCompactThreshold":64000}""").autoCompactThreshold)
        assertNull(json.decodeFromString(ChatSettings.serializer(), """{"autoCompact":null,"autoCompactThreshold":null}""").autoCompactThreshold)
    }

    @Test
    fun `encoding with defaults never writes the legacy autoCompact key`() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        for (settings in listOf(
            ChatSettings(),
            ChatSettings(autoCompactThreshold = 64_000),
            ChatSettings(autoCompactThreshold = null),
            json.decodeFromString(ChatSettings.serializer(), """{"autoCompact":false}"""),
        )) {
            val encoded = json.encodeToString(ChatSettings.serializer(), settings)
            assertFalse(encoded, encoded.contains("\"autoCompact\":"))
            assertEquals(
                settings.autoCompactThreshold,
                json.decodeFromString(ChatSettings.serializer(), encoded).autoCompactThreshold,
            )
        }
    }
}
