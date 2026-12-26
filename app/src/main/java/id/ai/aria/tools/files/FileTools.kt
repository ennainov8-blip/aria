package id.ai.aria.tools.files

import id.ai.aria.data.attachments.ByteSize
import id.ai.aria.data.changes.ChangeSource
import id.ai.aria.data.changes.FileHistory
import id.ai.aria.data.settings.FileScope
import id.ai.aria.data.settings.ToolPermission
import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.llm.ToolSpec
import id.ai.aria.system.files.DeviceFiles
import id.ai.aria.tools.Tool
import id.ai.aria.tools.ToolContext
import id.ai.aria.tools.ToolArgumentException
import id.ai.aria.tools.ToolOutcome
import id.ai.aria.tools.ToolTier
import id.ai.aria.tools.booleanProperty
import id.ai.aria.tools.objectSchema
import id.ai.aria.tools.optionalBoolean
import id.ai.aria.tools.requireString
import id.ai.aria.tools.stringProperty
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import java.io.File

internal fun changeSource(context: ToolContext): ChangeSource? = context.callId?.let { ChangeSource(context.chatId, it) }

internal suspend fun FileHistory?.record(source: ChangeSource?, file: File, scope: FileScope, change: suspend () -> Unit) {
    if (this == null) change() else recording(source, file, scope, change)
}

internal fun fileScopeNote(files: DeviceFiles, settings: ToolSettings): String {
    val base = "File tools (${ReadPathTool.NAME}, ${WriteFileTool.NAME}, ${EditFileTool.NAME}, ${SendFilesTool.NAME}) take absolute paths; " +
        "relative paths resolve inside the app workspace ${files.workspace.path}. Files the user attached to the chat live in ${files.attachments.path} and are readable. " +
        "The user's own folder from the Files tab is ${files.uploads.path}, readable as well."
    val reach = when (settings.access.files) {
        FileScope.APP -> "Only the workspace, attachments and the user's folder are reachable, the rest of the device is not."
        FileScope.SHARED_STORAGE -> "The phone's shared storage ${files.sharedStoragePath} (Download, DCIM, Pictures, Documents and so on) is reachable too, without root."
        FileScope.ROOT -> "Any path on the device is reachable through root."
    }
    return "$base $reach To change part of an existing file use ${EditFileTool.NAME} instead of rewriting it with ${WriteFileTool.NAME}."
}

class WriteFileTool(private val files: DeviceFiles, private val history: FileHistory? = null) : Tool {
    override val tier = ToolTier.CORE

    override val defaultPermission = ToolPermission.ASK

    override val spec = ToolSpec(
        name = NAME,
        description = "Writes text to a file on the phone, creating missing folders. Replaces the file unless append is true.",
        parameters = objectSchema(required = listOf("path", "content")) {
            stringProperty("path", "File path")
            stringProperty("content", "Text to write")
            booleanProperty("append", "Add to the end of the file instead of replacing it")
        },
    )

    override fun promptNote(settings: ToolSettings) = fileScopeNote(files, settings)

    override suspend fun execute(arguments: JsonObject, settings: ToolSettings): ToolOutcome = write(arguments, settings, null)

    override suspend fun execute(arguments: JsonObject, settings: ToolSettings, context: ToolContext): ToolOutcome =
        write(arguments, settings, changeSource(context))

    private suspend fun write(arguments: JsonObject, settings: ToolSettings, source: ChangeSource?): ToolOutcome {
        val file = files.resolve(arguments.requireString("path"))
        val content = (arguments["content"] as? JsonPrimitive)?.contentOrNull
            ?: throw ToolArgumentException("A string parameter 'content' is required")
        val append = arguments.optionalBoolean("append") ?: false
        val bytes = content.encodeToByteArray()
        history.record(source, file, settings.access.files) { files.write(file, settings.access.files, bytes, append) }
        val verb = if (append) "Appended" else "Wrote"
        return ToolOutcome("$verb ${ByteSize.describe(bytes.size.toLong())} to ${file.path}")
    }

    companion object {
        const val NAME = "write_file"
    }
}
