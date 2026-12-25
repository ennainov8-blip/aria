package id.ai.aria.conversation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextCompactionTest {
    @Test
    fun `the threshold is 85 percent of the limit`() {
        assertFalse(ContextCompaction.shouldAutoCompact(84_999, 100_000))
        assertTrue(ContextCompaction.shouldAutoCompact(85_000, 100_000))
        assertTrue(ContextCompaction.shouldAutoCompact(85_001, 100_000))
        assertFalse(ContextCompaction.shouldAutoCompact(108_799, 128_000))
        assertTrue(ContextCompaction.shouldAutoCompact(108_800, 128_000))
    }

    @Test
    fun `a disabled toggle never compacts`() {
        assertFalse(ContextCompaction.shouldAutoCompact(200_000, 100_000, enabled = false))
    }

    @Test
    fun `missing or invalid numbers never compact`() {
        assertFalse(ContextCompaction.shouldAutoCompact(null, 100_000))
        assertFalse(ContextCompaction.shouldAutoCompact(50_000, 0))
        assertFalse(ContextCompaction.shouldAutoCompact(50_000, -1))
        assertFalse(ContextCompaction.shouldAutoCompact(0, 100_000))
    }

    @Test
    fun `a tiny limit still has a threshold of at least one token`() {
        assertTrue(ContextCompaction.shouldAutoCompact(1, 1))
    }
}
