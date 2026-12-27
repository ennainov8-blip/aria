package id.ai.aria.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollProbeTest {
    @Test
    fun `ring buffer keeps newest events and reports dropped`() {
        val probe = ScrollProbe(capacity = 4, initialImmediate = true)
        repeat(6) { probe.mark(it + 1) }

        val dump = probe.dump()

        assertTrue(dump.contains("events=4"))
        assertTrue(dump.contains("dropped=3"))
        assertFalse(dump.contains("MARK code=1"))
        assertTrue(dump.contains("MARK code=6"))
    }

    @Test
    fun `reset clears events records first mode and increments session`() {
        val probe = ScrollProbe(capacity = 16, initialImmediate = true)
        probe.mark(99)
        probe.reset(immediate = false)

        val dump = probe.dump()

        assertEquals(false, probe.immediate)
        assertEquals(true, probe.firstImmediate)
        assertEquals(2, probe.session)
        assertTrue(dump.contains("session=2 immediate=off firstImmediate=on"))
        assertTrue(dump.contains("MODE session=2 firstImmediate=on"))
        assertFalse(dump.contains("MARK code=99"))
    }

    @Test
    fun `dump contains hashes not raw markdown or row key`() {
        val probe = ScrollProbe(capacity = 16, initialImmediate = false)
        val rawMarkdown = "rahasia chat yang tidak boleh masuk log"
        val rawKey = "message-secret-id#seg-3"
        probe.markdownState(
            slotId = 7,
            blockIndex = 0,
            stateCode = ScrollProbe.MD_SUCCESS,
            requestedHash = ScrollProbe.hash(rawMarkdown),
            displayedHash = ScrollProbe.hash("state lama"),
            requestedLength = rawMarkdown.length,
            displayedLength = 10,
        )
        probe.rowHeight(7, ScrollProbe.ROW_SEGMENT_TEXT, 3, 321, ScrollProbe.hash(rawKey))

        val dump = probe.dump()

        assertFalse(dump.contains(rawMarkdown))
        assertFalse(dump.contains(rawKey))
        assertTrue(dump.contains("MARKDOWN slot=7"))
        assertTrue(dump.contains("match=0"))
        assertTrue(dump.contains("ROW_HEIGHT slot=7"))
        assertTrue(dump.contains("height=321"))
    }

    @Test
    fun `hash is stable and distinguishes content`() {
        assertEquals(ScrollProbe.hash("aria"), ScrollProbe.hash("aria"))
        assertFalse(ScrollProbe.hash("aria") == ScrollProbe.hash("pocket"))
    }

    @Test
    fun `rows changed only logs on change`() {
        val probe = ScrollProbe(capacity = 16, initialImmediate = true)
        probe.rowsChanged(42, 123L)
        probe.rowsChanged(42, 123L)
        probe.rowsChanged(43, 124L)

        val rowsLines = probe.dump().lines().filter { it.contains(" ROWS ") }

        assertEquals(2, rowsLines.size)
        assertTrue(rowsLines[0].contains("size=42"))
        assertTrue(rowsLines[1].contains("size=43"))
    }
}
