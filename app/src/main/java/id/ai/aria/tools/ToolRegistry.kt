package id.ai.aria.tools

import android.util.Log
import id.ai.aria.data.settings.ToolPermission
import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.llm.ToolCall
import id.ai.aria.llm.ToolSpec
import id.ai.aria.net.HttpStatusException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.IOException

interface ToolSource {
    fun tools(): List<Tool>

    suspend fun awaitReady()
}

data class ToolCatalogEntry(val name: String, val summary: String)

class ToolRegistry(
    private val builtIn: List<Tool>,
    private val sources: List<ToolSource> = emptyList(),
    private val overflow: ToolOutputOverflow? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val builtInByName = builtIn.associateBy { it.spec.name }

    init {
        require(builtInByName.size == builtIn.size) { "Tool names must be unique" }
    }

    val all: List<Tool> get() = builtIn + connected().filter { it.spec.name !in builtInByName }

    fun specs(settings: ToolSettings): List<ToolSpec> = specs(settings, opened = all.map { it.spec.name }.toSet())

    fun specs(settings: ToolSettings, opened: Set<String>): List<ToolSpec> =
        visible(settings, opened).map { it.spec }

    fun deferredCatalog(settings: ToolSettings, opened: Set<String>): List<ToolCatalogEntry> =
        all.filter { !isCore(it) && it.spec.name !in opened && permission(it, settings) != ToolPermission.OFF }
            .map { ToolCatalogEntry(it.spec.name, summaryOf(it.spec.description)) }

    fun permission(tool: Tool, settings: ToolSettings): ToolPermission = settings.permission(tool.spec.name, tool.defaultPermission)

    fun permission(toolName: String, settings: ToolSettings): ToolPermission =
        find(toolName)?.let { permission(it, settings) } ?: ToolPermission.OFF

    fun promptNotes(settings: ToolSettings): List<String> = promptNotes(settings, opened = all.map { it.spec.name }.toSet())

    fun promptNotes(settings: ToolSettings, opened: Set<String>): List<String> =
        visible(settings, opened).mapNotNull { it.promptNote(settings) }.distinct()

    private fun visible(settings: ToolSettings, opened: Set<String>): List<Tool> =
        all.filter { permission(it, settings) != ToolPermission.OFF && (isCore(it) || it.spec.name in opened) }

    private fun isCore(tool: Tool): Boolean = tool.tier == ToolTier.CORE

    private fun summaryOf(description: String): String =
        description.replace(WHITESPACE, " ").trim().substringBefore(". ").trim().removeSuffix(".")
            .take(MAX_CATALOG_SUMMARY_CHARS)

    fun endsTurn(call: ToolCall): Boolean = find(call.name)?.endsTurn == true

    suspend fun run(call: ToolCall, settings: ToolSettings, context: ToolContext): ToolOutcome {
        val outcome = execute(call, settings, context)
        return overflow?.bound(call, outcome) ?: outcome
    }

    private suspend fun execute(call: ToolCall, settings: ToolSettings, context: ToolContext): ToolOutcome {
        val tool = find(call.name)?.takeIf { permission(it, settings) != ToolPermission.OFF }
            ?: return ToolOutcome.error(
                "Tool \"${call.name}\" does not exist or is turned off. Available tools: ${specs(settings).joinToString { it.name }}. " +
                    "Pick one of them or answer without a tool.",
            )
        val arguments = parseArguments(call.arguments)
            ?: return ToolOutcome.error("Arguments are not a JSON object: ${call.arguments.take(ARGUMENT_PREVIEW_CHARS)}")
        return try {
            withTimeout(tool.timeoutMs) { tool.execute(arguments, settings, context) }
        } catch (e: TimeoutCancellationException) {
            ToolOutcome.error("Tool did not respond within ${tool.timeoutMs / MS_PER_SECOND} s")
        } catch (e: CancellationException) {
            throw e
        } catch (e: ToolArgumentException) {
            ToolOutcome.error(e.message.orEmpty())
        } catch (e: HttpStatusException) {
            ToolOutcome.error("Service responded with an error: ${e.message}")
        } catch (e: IOException) {
            ToolOutcome.error("Network error: ${e.message ?: e.javaClass.simpleName}")
        } catch (e: SerializationException) {
            ToolOutcome.error("Service returned an unexpected response: ${e.message}")
        } catch (e: IllegalStateException) {
            ToolOutcome.error(e.message ?: e.javaClass.simpleName)
        } catch (e: Exception) {
            Log.w(TAG, "Tool ${call.name} failed", e)
            ToolOutcome.error("Tool failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    suspend fun awaitReady() = sources.forEach { it.awaitReady() }

    private fun connected(): List<Tool> = sources.flatMap { it.tools() }

    fun find(name: String): Tool? = builtInByName[name] ?: connected().firstOrNull { it.spec.name == name }

    private fun parseArguments(raw: String): JsonObject? =
        runCatching { json.parseToJsonElement(raw.ifBlank { "{}" }) as? JsonObject }.getOrNull()

    companion object {
        // Declarative list of core tool names; visibility is decided by Tool.tier alone.
        val CORE_TOOL_NAMES: Set<String> = setOf(
            "ask_user",
            "use_skill",
            "memory_search",
            "memory_save",
            "todo_write",
            "web_search",
            "read_webpage",
            "run_command",
            "write_file",
            "edit_file",
            "send_files",
            "phone_screen",
            "phone_action",
        )

        private val WHITESPACE = Regex("\\s+")
        private const val TAG = "ToolRegistry"
        private const val MS_PER_SECOND = 1_000L
        private const val ARGUMENT_PREVIEW_CHARS = 200
        private const val MAX_CATALOG_SUMMARY_CHARS = 120
    }
}
