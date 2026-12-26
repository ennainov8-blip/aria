package id.ai.aria.tools

import id.ai.aria.llm.ToolCall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

class ToolOutputOverflow(
    private val directory: File,
    private val maxChars: Int = DEFAULT_MAX_CHARS,
    private val keptFiles: Int = DEFAULT_KEPT_FILES,
) {
    /** Bounds [outcome] to [maxChars] for this run; callers without a mode budget get the default. */
    suspend fun bound(call: ToolCall, outcome: ToolOutcome, maxChars: Int = this.maxChars): ToolOutcome {
        val content = outcome.content
        if (content.length <= maxChars) return outcome
        val saved = withContext(Dispatchers.IO) { save(call, content) }
        val headChars = maxChars * HEAD_SHARE / SHARE_TOTAL
        val tailChars = maxChars - headChars
        val where = saved?.let { "The full output (${content.length} characters) is saved in ${it.path}: read the parts you need with read_path, using start_line to continue." }
            ?: "The middle ${content.length - maxChars} characters were dropped."
        val bounded = content.take(headChars) + "\n\n…[output cut, $where]…\n\n" + content.takeLast(tailChars)
        return outcome.copy(content = bounded)
    }

    private fun save(call: ToolCall, content: String): File? = try {
        directory.mkdirs()
        val file = File(directory, "${call.name}-${call.id.filter(Char::isLetterOrDigit).take(ID_CHARS)}.txt")
        file.writeText(content)
        prune()
        file
    } catch (e: IOException) {
        null
    }

    private fun prune() {
        directory.listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(keptFiles).forEach { it.delete() }
    }

    companion object {
        const val DIRECTORY = ".tool-output"

        /** Compact by default, like zerolang's compact JSON: the full output goes to a file. */
        const val DEFAULT_MAX_CHARS = 12_000
        private const val DEFAULT_KEPT_FILES = 20
        private const val HEAD_SHARE = 4
        private const val SHARE_TOTAL = 5
        private const val ID_CHARS = 16
    }
}
