package id.ai.aria.tools.system

import id.ai.aria.system.shell.ShellResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandReportTest {
    @Test
    fun `a full report keeps exit code and both streams`() {
        val result = ShellResult(exitCode = 0, stdout = "out\n", stderr = "err\n")

        val text = result.describe(60, clip = Int.MAX_VALUE)

        assertEquals("Exit code: 0\nstdout:\nout\nstderr:\nerr", text)
    }

    @Test
    fun `a tool report keeps the whole stream so the tool overflow saves it`() {
        val big = (1..5_000).joinToString("\n") { "line $it" }

        val text = ShellResult(exitCode = 0, stdout = big, stderr = "").describe(60, clip = Int.MAX_VALUE)

        assertTrue(text.contains(big))
    }

    @Test
    fun `a compact report keeps head and tail with a cut notice`() {
        val big = "a".repeat(10_000)

        val text = ShellResult(exitCode = 0, stdout = big, stderr = "").describe(60, clip = 1_000)

        assertTrue(text.startsWith("Exit code: 0\nstdout:\n" + "a".repeat(500)))
        assertTrue(text.endsWith("a".repeat(500)))
        assertTrue(text.contains("… 9000 characters cut …"))
        assertTrue(text.length < 1_100)
    }

    @Test
    fun `a timed out command says it was killed`() {
        val text = ShellResult(exitCode = null, stdout = "", stderr = "", timedOut = true).describe(5)

        assertEquals("Killed after 5 s without finishing\nNo output", text)
    }

    @Test
    fun `unknown exit code and empty output are reported plainly`() {
        val text = ShellResult(exitCode = null, stdout = "", stderr = "").describe(60)

        assertEquals("Exit code: unknown\nNo output", text)
    }
}
