package id.ai.aria.tools

import id.ai.aria.llm.ToolCall
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.io.File

class ToolOutputOverflowTest {
    private fun overflow(dir: File, maxChars: Int = ToolOutputOverflow.DEFAULT_MAX_CHARS) =
        ToolOutputOverflow(dir, maxChars = maxChars)

    private fun call(name: String = "run_command") = ToolCall("call_1", name, "{}")

    @Test
    fun `the default output budget is compact at twelve thousand characters`() {
        assertEquals(12_000, ToolOutputOverflow.DEFAULT_MAX_CHARS)
    }

    @Test
    fun `short output passes through untouched and writes no file`() = runBlocking {
        val dir = Files.createTempDirectory("overflow").toFile()
        try {
            val outcome = ToolOutcome("small output")

            val bounded = overflow(dir).bound(call(), outcome)

            assertEquals(outcome, bounded)
            assertTrue(dir.listFiles().orEmpty().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `long output keeps head and tail and saves the whole text to a file`() = runBlocking {
        val dir = Files.createTempDirectory("overflow").toFile()
        try {
            val full = (1..3_000).joinToString("\n") { "line $it with some text" }
            assertTrue(full.length > 12_000)

            val bounded = overflow(dir).bound(call(), ToolOutcome(full))

            assertTrue(bounded.content.startsWith(full.take(9_600)))
            assertTrue(bounded.content.endsWith(full.takeLast(2_400)))
            assertTrue(bounded.content.contains("saved in"))
            assertTrue(bounded.content.contains("${full.length} characters"))
            val saved = dir.listFiles().orEmpty().single()
            assertEquals(full, saved.readText())
            assertTrue(saved.name.startsWith("run_command-"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a per-run budget widens the bound beyond the default`() = runBlocking {
        val dir = Files.createTempDirectory("overflow").toFile()
        try {
            val content = "x".repeat(20_000)

            // Daily budget (the default) cuts it; the Coding budget lets it through whole.
            val daily = overflow(dir).bound(call(), ToolOutcome(content))
            assertTrue(daily.content.length < content.length)
            val coding = overflow(dir).bound(call(), ToolOutcome(content), maxChars = 24_000)
            assertEquals(content, coding.content)

            val longer = (1..2_000).joinToString("\n") { "line $it with some text" }
            assertTrue(longer.length > 24_000)
            val bounded = overflow(dir).bound(call(), ToolOutcome(longer), maxChars = 24_000)
            assertTrue(bounded.content.startsWith(longer.take(19_200)))
            assertTrue(bounded.content.endsWith(longer.takeLast(4_800)))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `without a directory the middle is dropped with a note`() = runBlocking {
        val full = "x".repeat(20_000)
        val overflow = ToolOutputOverflow(File("/dev/null/not-a-folder"), maxChars = 1_000)

        val bounded = overflow.bound(call(), ToolOutcome(full))

        assertTrue(bounded.content.contains("were dropped"))
        assertTrue(bounded.content.length < 1_200)
    }

    @Test
    fun `only the newest files are kept`() = runBlocking {
        val dir = Files.createTempDirectory("overflow").toFile()
        try {
            val overflow = ToolOutputOverflow(dir, maxChars = 100, keptFiles = 3)
            repeat(5) { index ->
                overflow.bound(ToolCall("call_$index", "run_command", "{}"), ToolOutcome("x".repeat(500) + index))
                Thread.sleep(5)
            }
            assertEquals(3, dir.listFiles().orEmpty().size)
        } finally {
            dir.deleteRecursively()
        }
    }
}
