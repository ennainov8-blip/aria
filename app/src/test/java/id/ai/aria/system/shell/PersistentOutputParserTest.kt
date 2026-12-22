package id.ai.aria.system.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersistentOutputParserTest {
    private val marker = PersistentProtocol.marker("0123456789abcdef")

    private fun parser() = PersistentOutputParser(marker)

    @Test
    fun `reads the exit code and strips the marker line`() {
        val parser = parser()
        parser.feed(("hello\n\n$marker 0\n").toByteArray())
        assertTrue(parser.finished)
        assertEquals(0, parser.exitCode)
        assertEquals("hello\n", parser.text())
    }

    @Test
    fun `preserves output without a trailing newline`() {
        val parser = parser()
        parser.feed(("no newline\n$marker 3\n").toByteArray())
        assertTrue(parser.finished)
        assertEquals(3, parser.exitCode)
        assertEquals("no newline", parser.text())
    }

    @Test
    fun `empty output has no text`() {
        val parser = parser()
        parser.feed(("\n$marker 0\n").toByteArray())
        assertEquals(0, parser.exitCode)
        assertEquals("", parser.text())
    }

    @Test
    fun `finds the marker split across single byte chunks`() {
        val parser = parser()
        val bytes = ("some output\n$marker 7\n").toByteArray()
        for (byte in bytes) parser.feed(byteArrayOf(byte))
        assertTrue(parser.finished)
        assertEquals(7, parser.exitCode)
        assertEquals("some output\n", parser.text())
    }

    @Test
    fun `ignores bytes after the marker line`() {
        val parser = parser()
        parser.feed(("x\n\n$marker 0\nextra\n").toByteArray())
        assertTrue(parser.finished)
        assertEquals("x\n", parser.text())
    }

    @Test
    fun `keeps output under the limit exactly`() {
        val parser = parser()
        val payload = ByteArray(200 * 1024) { 'a'.code.toByte() }
        parser.feed(payload)
        parser.feed(("\n$marker 0\n").toByteArray())
        assertEquals(String(payload, Charsets.UTF_8), parser.text())
    }

    @Test
    fun `keeps head and tail and reports the cut middle`() {
        val parser = parser()
        val headSize = 128 * 1024
        val total = 300 * 1024
        val payload = ByteArray(total) { i ->
            when {
                i < headSize -> 'H'.code.toByte()
                i >= total - headSize -> 'T'.code.toByte()
                else -> 'M'.code.toByte()
            }
        }
        parser.feed(payload)
        parser.feed(("\n$marker 0\n").toByteArray())
        val text = parser.text()
        assertTrue(text.startsWith("H".repeat(headSize)))
        assertTrue(text.endsWith("T".repeat(headSize)))
        assertTrue(text.contains("${total - 256 * 1024} bytes cut"))
        assertFalse(text.contains("M"))
    }

    @Test
    fun `truncation holds across many small chunks`() {
        val parser = parser()
        val chunk = ByteArray(4096) { 'x'.code.toByte() }
        repeat(500) { parser.feed(chunk) } // 2 MB streamed
        parser.feed(("\n$marker 0\n").toByteArray())
        val text = parser.text()
        assertTrue(parser.finished)
        assertTrue(text.contains("bytes cut"))
        assertTrue(text.length <= 256 * 1024 + 64)
    }
}
