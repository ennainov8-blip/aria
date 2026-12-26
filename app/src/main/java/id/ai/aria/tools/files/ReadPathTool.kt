package id.ai.aria.tools.files

import id.ai.aria.data.attachments.AttachmentStore
import id.ai.aria.data.attachments.ByteSize
import id.ai.aria.data.attachments.TextFormats
import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.llm.ToolSpec
import id.ai.aria.system.files.DeviceFiles
import id.ai.aria.system.files.FileAccessException
import id.ai.aria.tools.Tool
import id.ai.aria.tools.ToolContext
import id.ai.aria.tools.ToolOutcome
import id.ai.aria.tools.ToolTier
import id.ai.aria.tools.integerProperty
import id.ai.aria.tools.objectSchema
import id.ai.aria.tools.optionalInt
import id.ai.aria.tools.requireString
import id.ai.aria.tools.stringProperty
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ReadPathTool(private val files: DeviceFiles, private val store: AttachmentStore) : Tool {
    override val tier = ToolTier.CORE

    override val spec = ToolSpec(
        name = NAME,
        description = "Reads a path on the phone. A folder comes back as a listing of what is inside it. " +
            "A text file comes back with line numbers, in parts for long files: when the result says it is truncated, " +
            "call again with the given start_line; start_line and end_line pick a 1-based inclusive line range. " +
            "Images are shown to you so you can look at them. Binary files and text files over 4 MB cannot be read here; " +
            "inspect part of those with run_command instead.",
        parameters = objectSchema(required = listOf("path")) {
            stringProperty("path", "Folder or file path")
            integerProperty("start_line", "First line to show, 1-based, default 1", minimum = 1, maximum = Int.MAX_VALUE)
            integerProperty("end_line", "Last line to show, 1-based inclusive, default the end of the file", minimum = 1, maximum = Int.MAX_VALUE)
            integerProperty(
                "max_chars",
                "Character window for text, capped by the chat mode (Daily $DEFAULT_MAX_CHARS, Coding $MAX_MAX_CHARS) " +
                    "and clamped to $MIN_MAX_CHARS..$MAX_MAX_CHARS; the mode cap is the default",
                minimum = MIN_MAX_CHARS,
                maximum = MAX_MAX_CHARS,
            )
        },
    )

    override fun promptNote(settings: ToolSettings) = fileScopeNote(files, settings)

    override suspend fun execute(arguments: JsonObject, settings: ToolSettings): ToolOutcome =
        execute(arguments, settings, DEFAULT_MAX_CHARS)

    override suspend fun execute(arguments: JsonObject, settings: ToolSettings, context: ToolContext): ToolOutcome =
        execute(arguments, settings, context.readPathMaxChars)

    private suspend fun execute(arguments: JsonObject, settings: ToolSettings, maxCharsCap: Int): ToolOutcome {
        val file = files.resolve(arguments.requireString("path"))
        val scope = settings.access.files
        return if (files.isDirectory(file, scope)) {
            listFolder(file, settings)
        } else {
            readFile(file, arguments, settings, maxCharsCap)
        }
    }

    private suspend fun listFolder(folder: File, settings: ToolSettings): ToolOutcome {
        val entries = files.list(folder, settings.access.files).sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
        if (entries.isEmpty()) return ToolOutcome("${folder.path} is empty")
        val dateFormat = SimpleDateFormat(DATE_PATTERN, Locale.ROOT)
        val lines = entries.take(MAX_ENTRIES).map { entry ->
            if (entry.isDirectory) "${entry.name}/" else "${entry.name}  ${ByteSize.describe(entry.sizeBytes)}  ${dateFormat.format(Date(entry.modifiedAt))}"
        }
        val more = if (entries.size > MAX_ENTRIES) listOf("… ${entries.size - MAX_ENTRIES} more entries not shown") else emptyList()
        return ToolOutcome((listOf("${folder.path} (${entries.size} entries)") + lines + more).joinToString("\n"))
    }

    private suspend fun readFile(file: File, arguments: JsonObject, settings: ToolSettings, maxCharsCap: Int): ToolOutcome {
        val scope = settings.access.files
        val mimeType = TextFormats.guessMimeType(file.name)
        if (mimeType.startsWith("image/")) {
            val image = files.withLocalCopy(file, scope, MAX_IMAGE_BYTES) { store.importLocal(it, forModel = true) }
            return ToolOutcome("${file.path} is attached below as an image", attachments = listOf(image))
        }
        if (file.isFile && file.length() > MAX_TEXT_BYTES) throw tooLarge(file, mimeType, file.length())
        val bytes = try {
            files.withLocalCopy(file, scope, MAX_TEXT_BYTES) { it.readBytes() }
        } catch (e: FileAccessException) {
            // The root-copy path only learns the size cap was passed, not the exact size.
            if (e.message.orEmpty().contains("larger than")) throw tooLarge(file, mimeType, sizeBytes = null)
            throw e
        }
        if (bytes.take(BINARY_SNIFF_BYTES).any { it == NUL }) {
            throw FileAccessException(
                "${file.name} is a binary file ($mimeType, ${ByteSize.describe(bytes.size.toLong())}) and cannot be read as text; " +
                    "inspect part of it with run_command instead",
            )
        }
        return textPage(file, bytes.decodeToString(), arguments, maxCharsCap)
    }

    private fun tooLarge(file: File, mimeType: String, sizeBytes: Long?): FileAccessException {
        val size = sizeBytes?.let { ByteSize.describe(it) } ?: "over ${ByteSize.describe(MAX_TEXT_BYTES)}"
        return FileAccessException(
            "${file.name} is $size ($mimeType), over the ${ByteSize.describe(MAX_TEXT_BYTES)} limit for reading text here; " +
                "inspect part of it with run_command instead",
        )
    }

    private fun textPage(file: File, text: String, arguments: JsonObject, maxCharsCap: Int): ToolOutcome {
        if (text.isEmpty()) return ToolOutcome("${file.path} is empty")
        // lines() keeps a phantom empty line after a trailing newline; that is not a real line.
        val split = text.lines()
        val lines = if (text.endsWith("\n") || text.endsWith("\r")) split.dropLast(1) else split
        val total = lines.size
        val start = (arguments.optionalInt("start_line") ?: 1).coerceAtLeast(1)
        val end = (arguments.optionalInt("end_line") ?: total).coerceAtMost(total)
        if (start > total || start > end) {
            return ToolOutcome.error(
                "Invalid line range start_line=$start end_line=$end for ${file.name}: the file has $total lines. " +
                    "Pick a range within 1..$total.",
            )
        }
        // The mode window is both the default and the cap for this run.
        val cap = maxCharsCap.coerceIn(MIN_MAX_CHARS, MAX_MAX_CHARS)
        val maxChars = (arguments.optionalInt("max_chars") ?: cap).coerceIn(MIN_MAX_CHARS, cap)
        val shown = StringBuilder()
        var shownEnd = start - 1
        for (lineNumber in start..end) {
            val rendered = "$lineNumber: ${lines[lineNumber - 1]}"
            val extra = if (shown.isEmpty()) rendered.length else rendered.length + 1
            if (shown.length + extra > maxChars) break
            if (shown.isNotEmpty()) shown.append('\n')
            shown.append(rendered)
            shownEnd = lineNumber
        }
        if (shownEnd < start) {
            // A single line longer than the whole window: show its head so reading can still proceed.
            val rendered = "$start: ${lines[start - 1]}"
            shown.append(rendered.take(maxChars))
            shownEnd = start
            val next = if (start < total) ", or continue with start_line=${start + 1}" else ""
            val note = "…[truncated: line $start alone is longer than the $maxChars character window, showing its first $maxChars characters; " +
                "use a larger max_chars or run_command to see the rest of the line$next]"
            return ToolOutcome("${file.path} (lines $start-$shownEnd of $total)\n$shown\n$note")
        }
        val header = "${file.path} (lines $start-$shownEnd of $total)"
        val footer = if (shownEnd < end) {
            "\n…[truncated: showing lines $start-$shownEnd of $total; continue with start_line=${shownEnd + 1}]"
        } else {
            ""
        }
        return ToolOutcome("$header\n$shown$footer")
    }

    companion object {
        const val NAME = "read_path"
        private const val MAX_ENTRIES = 200
        private const val DATE_PATTERN = "yyyy-MM-dd HH:mm"
        private const val DEFAULT_MAX_CHARS = 16_000
        private const val MIN_MAX_CHARS = 1_000
        private const val MAX_MAX_CHARS = 32_000
        private const val MAX_TEXT_BYTES = 4L * 1024 * 1024
        private const val MAX_IMAGE_BYTES = 32L * 1024 * 1024
        private const val BINARY_SNIFF_BYTES = 8 * 1024
        private const val NUL: Byte = 0
    }
}
