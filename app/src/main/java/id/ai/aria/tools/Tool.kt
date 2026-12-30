package id.ai.aria.tools

import id.ai.aria.data.attachments.Attachment
import id.ai.aria.data.settings.ChatMode
import id.ai.aria.data.settings.ToolPermission
import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.data.settings.profile
import id.ai.aria.llm.ToolSpec
import id.ai.aria.tools.system.BackgroundCommands
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

interface Tool {
    val spec: ToolSpec

    val tier: ToolTier get() = ToolTier.DEFERRED

    val tags: Set<String> get() = emptySet()

    val endsTurn: Boolean get() = false

    val defaultPermission: ToolPermission get() = ToolPermission.AUTO

    val timeoutMs: Long get() = DEFAULT_TOOL_TIMEOUT_MS

    fun promptNote(settings: ToolSettings): String? = null

    /**
     * The spec shown to the model for a run with [settings]. Most tools are static; a tool whose
     * description depends on the current settings (run_command's available environments) builds
     * it here, at the moment specs are requested.
     */
    fun specFor(settings: ToolSettings): ToolSpec = spec

    /**
     * Permission for one specific call, when it can differ from the tool's general permission
     * (run_command per environment). Null means the general permission decides. OFF here means
     * the call will be rejected by the tool itself, so no approval is asked for it.
     */
    fun permissionFor(arguments: JsonObject, settings: ToolSettings): ToolPermission? = null

    /** Key an "allow for this session" approval is remembered under; defaults to the tool name. */
    fun approvalKey(arguments: JsonObject, settings: ToolSettings): String = spec.name

    suspend fun execute(arguments: JsonObject, settings: ToolSettings): ToolOutcome

    suspend fun execute(arguments: JsonObject, settings: ToolSettings, context: ToolContext): ToolOutcome = execute(arguments, settings)
}

/**
 * What a tool call needs to know about its run beyond the settings: the chat, the background
 * command registry, the mode's read_path window, and the chat's Coding project folder.
 */
data class ToolContext(
    val chatId: String,
    val commands: BackgroundCommands? = null,
    val callId: String? = null,
    val readPathMaxChars: Int = ChatMode.DAILY.profile().readPathMaxChars,
    val projectPath: String? = null,
)

interface ContextualTool : Tool {
    override suspend fun execute(arguments: JsonObject, settings: ToolSettings): ToolOutcome =
        ToolOutcome.error("This tool only works inside a chat")

    override suspend fun execute(arguments: JsonObject, settings: ToolSettings, context: ToolContext): ToolOutcome
}

const val DEFAULT_TOOL_TIMEOUT_MS = 45_000L

data class ToolOutcome(
    val content: String,
    val isError: Boolean = false,
    val isDenied: Boolean = false,
    val attachments: List<Attachment> = emptyList(),
) {
    companion object {
        fun error(message: String) = ToolOutcome(message, isError = true)

        fun denied() = ToolOutcome("The user declined this action. Do not retry it unless they ask.", isError = true, isDenied = true)
    }
}

class ToolArgumentException(message: String) : IllegalArgumentException(message)

fun JsonObject.requireString(name: String): String =
    optionalString(name) ?: throw ToolArgumentException("A non-empty string parameter '$name' is required")

fun JsonObject.optionalString(name: String): String? =
    (this[name] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

fun JsonObject.optionalInt(name: String): Int? = (this[name] as? JsonPrimitive)?.intOrNull

fun JsonObject.optionalBoolean(name: String): Boolean? = (this[name] as? JsonPrimitive)?.booleanOrNull

fun JsonObject.optionalArray(name: String): JsonArray = this[name] as? JsonArray ?: JsonArray(emptyList())

fun objectSchema(required: List<String>, properties: JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject {
    put("type", "object")
    putJsonObject("properties", properties)
    putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
}

fun JsonObjectBuilder.stringProperty(name: String, description: String, maxLength: Int? = null) = putJsonObject(name) {
    put("type", "string")
    put("description", description)
    maxLength?.let { put("maxLength", it) }
}

fun JsonObjectBuilder.enumProperty(name: String, description: String, values: List<String>) = putJsonObject(name) {
    put("type", "string")
    put("description", description)
    putJsonArray("enum") { values.forEach { add(JsonPrimitive(it)) } }
}

fun JsonObjectBuilder.integerProperty(name: String, description: String, minimum: Int, maximum: Int) = putJsonObject(name) {
    put("type", "integer")
    put("description", description)
    put("minimum", minimum)
    put("maximum", maximum)
}

fun JsonObjectBuilder.booleanProperty(name: String, description: String) = putJsonObject(name) {
    put("type", "boolean")
    put("description", description)
}

fun JsonObjectBuilder.stringArrayProperty(name: String, description: String) = putJsonObject(name) {
    put("type", "array")
    put("description", description)
    putJsonObject("items") { put("type", "string") }
}
