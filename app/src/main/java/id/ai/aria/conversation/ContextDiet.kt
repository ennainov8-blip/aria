package id.ai.aria.conversation

import id.ai.aria.data.attachments.Attachment
import id.ai.aria.data.db.MessageEntity
import id.ai.aria.data.db.MessageRole

/**
 * Shrinks the copy of the history that is sent to the model, without touching what is stored
 * or shown in the chat:
 *
 * - Images: only the images attached to the last user message take part; images on older user
 *   messages and on tool results from before that message are replaced by a short text note
 *   (they used to be sent again as base64 data URLs on every model call).
 * - Tool results: the newest [Limits.keepRecentToolResults] stay whole, older long ones keep
 *   head and tail around a compact notice, and results older than [Limits.clearAfterToolCalls]
 *   tool calls become the notice alone. A spill file path from tool output overflow is carried
 *   in the notice so the model can still read it.
 *
 * Pure Kotlin over [MessageEntity] so the rules can be unit tested on the JVM.
 */
object ContextDiet {
    data class Limits(
        val keepRecentToolResults: Int = 6,
        val staleToolChars: Int = 4_000,
        val clearAfterToolCalls: Int = 24,
    )

    private const val KEEP_CHARS = 2_000
    private val SPILL = Regex("""saved in (.+?): read the parts""")

    fun diet(history: List<MessageEntity>, limits: Limits = Limits()): List<MessageEntity> {
        val images = dropOldImages(history)
        return shrinkToolResults(images, limits)
    }

    // ---- images -------------------------------------------------------------

    private fun dropOldImages(history: List<MessageEntity>): List<MessageEntity> {
        val lastUser = history.indexOfLast { it.role == MessageRole.USER }
        if (lastUser < 0) return history
        var changed = false
        val out = history.mapIndexed { index, message ->
            if (index >= lastUser || message.role !in IMAGE_BEARING_ROLES) return@mapIndexed message
            val attachments = Attachment.decode(message.attachmentsJson)
            if (attachments.none { it.isImage }) return@mapIndexed message
            changed = true
            val dropped = attachments.filter { it.isImage }
            val kept = attachments.filterNot { it.isImage }
            val note = "\n\n[Earlier attached image no longer sent to save context: " +
                dropped.joinToString(", ") { "'${it.name}'" } +
                ". Ask the user to attach it again if you still need to see it.]"
            message.copy(
                content = message.content + note,
                attachmentsJson = Attachment.encode(kept),
            )
        }
        return if (changed) out else history
    }

    private val IMAGE_BEARING_ROLES = setOf(MessageRole.USER, MessageRole.TOOL)

    // ---- tool results -------------------------------------------------------

    private fun shrinkToolResults(history: List<MessageEntity>, limits: Limits): List<MessageEntity> {
        val toolIndices = history.indices.filter { history[it].role == MessageRole.TOOL }
        if (toolIndices.isEmpty()) return history
        val keepFrom = (toolIndices.size - limits.keepRecentToolResults).coerceAtLeast(0)
        val replacements = HashMap<Int, String>()
        toolIndices.forEachIndexed { position, index ->
            if (position >= keepFrom) return@forEachIndexed
            val content = history[index].content
            val age = toolIndices.size - 1 - position
            val spill = SPILL.find(content)?.groupValues?.get(1)
            when {
                age >= limits.clearAfterToolCalls -> {
                    val saved = spill?.let { "; full output saved at $it" }.orEmpty()
                    replacements[index] = "…[older tool result removed from context — originally ${content.length} characters$saved]…"
                }
                content.length > limits.staleToolChars -> {
                    val saved = spill?.let { "; full output saved at $it" }.orEmpty()
                    val notice = "\n\n…[older tool result compacted — originally ${content.length} characters$saved; " +
                        "rerun the tool or read the saved output if still needed]…\n\n"
                    val head = content.take(KEEP_CHARS)
                    val tail = content.takeLast(KEEP_CHARS)
                    replacements[index] = head + notice + tail
                }
            }
        }
        if (replacements.isEmpty()) return history
        return history.mapIndexed { index, message ->
            val replacement = replacements[index] ?: return@mapIndexed message
            message.copy(content = replacement)
        }
    }
}
