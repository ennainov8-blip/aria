package id.ai.aria.tools.files

import android.content.ContextWrapper
import id.ai.aria.data.attachments.AttachmentStore
import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.system.files.DeviceFiles
import id.ai.aria.system.files.FileAccessException
import id.ai.aria.tools.ToolContext
import id.ai.aria.tools.ToolTier
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ReadPathToolTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val workspace by lazy { temp.newFolder("workspace") }
    private val files by lazy {
        DeviceFiles(
            workspace = workspace,
            attachments = temp.newFolder("attachments"),
            staging = temp.newFolder("staging"),
            uploads = temp.newFolder("uploads"),
            sharedStorage = temp.newFolder("sdcard"),
        )
    }
    private val tool by lazy {
        ReadPathTool(files, AttachmentStore(ContextWrapper(null), root = temp.newFolder("store")))
    }
    private val settings = ToolSettings()

    private fun args(path: String, startLine: Int? = null, endLine: Int? = null, maxChars: Int? = null): JsonObject =
        buildJsonObject {
            put("path", path)
            startLine?.let { put("start_line", it) }
            endLine?.let { put("end_line", it) }
            maxChars?.let { put("max_chars", it) }
        }

    private fun workspaceFile(name: String, content: String): File =
        File(workspace, name).apply { parentFile?.mkdirs(); writeText(content) }

    @Test
    fun `read_path is a core tool`() {
        assertEquals("read_path", ReadPathTool.NAME)
        assertEquals("read_path", tool.spec.name)
        assertEquals(ToolTier.CORE, tool.tier)
    }

    @Test
    fun `folder path lists subfolders first then files`() = runTest {
        workspaceFile("dir/b.txt", "bee")
        workspaceFile("dir/a.txt", "a")
        File(workspace, "dir/sub").mkdirs()

        val outcome = tool.execute(args("dir"), settings)

        assertFalse(outcome.isError)
        val lines = outcome.content.lines()
        assertTrue(lines.first().endsWith("(3 entries)"))
        assertEquals("sub/", lines[1])
        assertTrue(lines[2].startsWith("a.txt"))
        assertTrue(lines[3].startsWith("b.txt"))
    }

    @Test
    fun `folder listing caps at 200 entries with a remainder note`() = runTest {
        repeat(205) { workspaceFile("many/f%03d.txt".format(it), "x") }

        val outcome = tool.execute(args("many"), settings)

        assertTrue(outcome.content.contains("(205 entries)"))
        assertTrue(outcome.content.contains("5 more entries not shown"))
        assertFalse(outcome.content.contains("f204.txt"))
    }

    @Test
    fun `text file comes back whole with line numbers`() = runTest {
        workspaceFile("notes.txt", "alpha\nbeta\ngamma\n")

        val outcome = tool.execute(args("notes.txt"), settings)

        assertFalse(outcome.isError)
        assertTrue(outcome.content.contains("1: alpha"))
        assertTrue(outcome.content.contains("2: beta"))
        assertTrue(outcome.content.contains("3: gamma"))
        assertFalse(outcome.content.contains("truncated"))
    }

    @Test
    fun `long text is cut to the character window with a continuation hint`() = runTest {
        workspaceFile("long.txt", (1..100).joinToString("\n") { "line-$it " + "x".repeat(90) })

        val outcome = tool.execute(args("long.txt", maxChars = 1_000), settings)

        assertFalse(outcome.isError)
        assertTrue(outcome.content.contains("1: line-1 "))
        assertFalse(outcome.content.contains("line-100"))
        val footer = outcome.content.lines().last()
        assertTrue(footer, footer.contains("truncated"))
        assertTrue(footer, footer.contains("of 100"))
        val next = Regex("start_line=(\\d+)").find(footer)?.groupValues?.get(1)?.toInt()
        assertTrue(footer, next != null && next in 2..100)
        // Continuing from the hinted line shows the next chunk.
        val continued = tool.execute(args("long.txt", startLine = next, maxChars = 1_000), settings)
        assertTrue(continued.content.contains("$next: line-$next "))
    }

    @Test
    fun `max_chars below the floor is clamped up`() = runTest {
        workspaceFile("clamp.txt", (1..50).joinToString("\n") { "row-$it " + "y".repeat(90) })

        val outcome = tool.execute(args("clamp.txt", maxChars = 10), settings)

        // A 10-char window would show a single line; the 1_000 floor shows several.
        assertTrue(outcome.content.contains("5: row-5 "))
    }

    @Test
    fun `the mode window is the default when max_chars is not given`() = runTest {
        // About 20k characters: over the Daily window, inside the Coding one.
        workspaceFile("mode.txt", (1..200).joinToString("\n") { "line-$it " + "x".repeat(90) })

        val daily = tool.execute(args("mode.txt"), settings, ToolContext("chat", readPathMaxChars = 16_000))
        assertTrue(daily.content.contains("truncated"))
        assertFalse(daily.content.contains("line-200"))

        val coding = tool.execute(args("mode.txt"), settings, ToolContext("chat", readPathMaxChars = 32_000))
        assertFalse(coding.content.contains("truncated"))
        assertTrue(coding.content.contains("line-200"))

        // An explicit max_chars from the model still wins over the mode window.
        val explicit = tool.execute(args("mode.txt", maxChars = 1_000), settings, ToolContext("chat", readPathMaxChars = 32_000))
        assertTrue(explicit.content.contains("truncated"))
        assertFalse(explicit.content.contains("line-200"))

        // But the mode window is also the cap: Daily cannot be talked into a Coding window.
        val overCap = tool.execute(args("mode.txt", maxChars = 32_000), settings, ToolContext("chat", readPathMaxChars = 16_000))
        assertTrue(overCap.content.contains("truncated"))
        assertFalse(overCap.content.contains("line-200"))
    }

    @Test
    fun `valid line range shows only those lines`() = runTest {
        workspaceFile("range.txt", "one\ntwo\nthree\nfour\nfive\n")

        val outcome = tool.execute(args("range.txt", startLine = 2, endLine = 3), settings)

        assertFalse(outcome.isError)
        assertTrue(outcome.content.contains("2: two"))
        assertTrue(outcome.content.contains("3: three"))
        assertFalse(outcome.content.contains("one"))
        assertFalse(outcome.content.contains("four"))
    }

    @Test
    fun `binary file is refused with a run_command hint`() {
        File(workspace, "blob.txt").writeBytes(byteArrayOf(0x41, 0x00, 0x42) + ByteArray(64) { 0x43 })

        val failure = assertThrows(FileAccessException::class.java) {
            runBlocking { tool.execute(args("blob.txt"), settings) }
        }

        assertTrue(failure.message.orEmpty(), failure.message.orEmpty().contains("binary"))
        assertTrue(failure.message.orEmpty(), failure.message.orEmpty().contains("run_command"))
    }

    @Test
    fun `file over 4 MB is refused with size and a run_command hint`() {
        File(workspace, "huge.txt").writeBytes(ByteArray(4 * 1024 * 1024 + 1) { 'a'.code.toByte() })

        val failure = assertThrows(FileAccessException::class.java) {
            runBlocking { tool.execute(args("huge.txt"), settings) }
        }

        assertTrue(failure.message.orEmpty(), failure.message.orEmpty().contains("4"))
        assertTrue(failure.message.orEmpty(), failure.message.orEmpty().contains("run_command"))
    }

    @Test
    fun `start_line after end_line is an error naming the line count`() = runTest {
        workspaceFile("small.txt", "one\ntwo\nthree\n")

        val outcome = tool.execute(args("small.txt", startLine = 3, endLine = 2), settings)

        assertTrue(outcome.isError)
        assertTrue(outcome.content, outcome.content.contains("3 lines"))
    }

    @Test
    fun `start_line past the end is an error naming the line count`() = runTest {
        workspaceFile("small.txt", "one\ntwo\nthree\n")

        val outcome = tool.execute(args("small.txt", startLine = 99), settings)

        assertTrue(outcome.isError)
        assertTrue(outcome.content, outcome.content.contains("3 lines"))
    }
}
