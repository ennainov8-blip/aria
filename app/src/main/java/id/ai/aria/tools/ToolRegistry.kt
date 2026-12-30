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

    fun specs(settings: ToolSettings, opened: Set<String>): List<ToolSpec> =
        visible(settings, opened).map { it.specFor(settings) }

    fun deferredCatalog(settings: ToolSettings, opened: Set<String>): List<ToolCatalogEntry> =
        all.filter { !isCore(it) && it.spec.name !in opened && permission(it, settings) != ToolPermission.OFF }
            .map { ToolCatalogEntry(it.spec.name, summaryOf(it.spec.description)) }

    fun searchDeferred(query: String, settings: ToolSettings, opened: Set<String>): List<String> {
        val words = query.lowercase().split(NON_WORD).filter { it.isNotEmpty() && it !in COMMON_QUERY_WORDS }.distinct()
        if (words.isEmpty()) return emptyList()
        val phrase = words.joinToString(" ").takeIf { words.size > 1 }
        return all.asSequence()
            .filter { !isCore(it) && it.spec.name !in opened && permission(it, settings) != ToolPermission.OFF }
            .map { it.spec.name to score(it, words, phrase) }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .take(MAX_SEARCH_RESULTS)
            .map { it.first }
            .toList()
    }

    private fun score(tool: Tool, words: List<String>, phrase: String?): Int {
        val name = tool.spec.name.lowercase()
        val nameTokens = name.split('_').toSet()
        val description = tool.spec.description.lowercase()
        val tags = tool.tags.map { it.lowercase() }.toSet()
        var score = 0
        if (phrase != null && (phrase in name.replace('_', ' ') || phrase in description)) score += PHRASE_SCORE
        for (word in words) {
            if (word in nameTokens) score += NAME_TOKEN_SCORE
            if (word in tags) score += TAG_SCORE
            if (word in description) score += DESCRIPTION_SCORE
        }
        return score
    }

    fun permission(tool: Tool, settings: ToolSettings): ToolPermission = settings.permission(tool.spec.name, tool.defaultPermission)

    fun permission(toolName: String, settings: ToolSettings): ToolPermission =
        find(toolName)?.let { permission(it, settings) } ?: ToolPermission.OFF

    /**
     * Permission for one call, letting the tool narrow it for that call's arguments
     * (run_command's per-environment permission). Unparseable arguments fall back to the
     * general permission; the call itself is then rejected when executed.
     */
    fun permission(call: ToolCall, settings: ToolSettings): ToolPermission {
        val tool = find(call.name) ?: return ToolPermission.OFF
        val arguments = parseArguments(call.arguments) ?: return permission(tool, settings)
        return tool.permissionFor(arguments, settings) ?: permission(tool, settings)
    }

    /** Key an "allow for this session" approval for [call] is remembered under. */
    fun approvalKey(call: ToolCall, settings: ToolSettings): String {
        val tool = find(call.name) ?: return call.name
        val arguments = parseArguments(call.arguments) ?: return call.name
        return tool.approvalKey(arguments, settings)
    }

    fun promptNotes(settings: ToolSettings, opened: Set<String>): List<String> =
        visible(settings, opened).mapNotNull { it.promptNote(settings) }.distinct()

    private fun visible(settings: ToolSettings, opened: Set<String>): List<Tool> =
        all.filter { permission(it, settings) != ToolPermission.OFF && (isCore(it) || it.spec.name in opened) }

    private fun isCore(tool: Tool): Boolean = tool.tier == ToolTier.CORE

    private fun summaryOf(description: String): String =
        description.replace(WHITESPACE, " ").trim().substringBefore(". ").trim().removeSuffix(".")
            .take(MAX_CATALOG_SUMMARY_CHARS)

    fun endsTurn(call: ToolCall): Boolean = find(call.name)?.endsTurn == true

    /** True when [name] is a deferred tool that exists, is not OFF, and is not opened in this chat yet. */
    fun isUnopenedDeferred(name: String, settings: ToolSettings, opened: Set<String>): Boolean {
        val tool = find(name) ?: return false
        return !isCore(tool) && name !in opened && permission(tool, settings) != ToolPermission.OFF
    }

    suspend fun run(
        call: ToolCall,
        settings: ToolSettings,
        context: ToolContext,
        opened: Set<String>,
        maxToolResultChars: Int = ToolOutputOverflow.DEFAULT_MAX_CHARS,
    ): ToolOutcome {
        val outcome = execute(call, settings, context, opened)
        return overflow?.bound(call, outcome, maxToolResultChars) ?: outcome
    }

    private suspend fun execute(call: ToolCall, settings: ToolSettings, context: ToolContext, opened: Set<String>): ToolOutcome {
        val tool = find(call.name)?.takeIf { permission(it, settings) != ToolPermission.OFF }
            ?: return ToolOutcome.error(
                "Tool \"${call.name}\" does not exist or is turned off. Available tools: ${specs(settings, opened).joinToString { it.name }}. " +
                    "Pick one of them, call search_tools to load additional tools, or answer without a tool.",
            )
        if (!isCore(tool) && call.name !in opened) {
            return ToolOutcome.error(
                "Tool \"${call.name}\" is not loaded in this chat yet. " +
                    "Call search_tools with related keywords to load it, then retry.",
            )
        }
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
            "search_tools",
            "ask_user",
            "use_skill",
            "memory_search",
            "memory_save",
            "todo_write",
            "web_search",
            "read_webpage",
            "run_command",
            "read_path",
            "write_file",
            "edit_file",
            "send_files",
            "phone_screen",
            "phone_action",
        )

        private val WHITESPACE = Regex("\\s+")
        private val NON_WORD = Regex("[^a-z0-9]+")
        private val COMMON_QUERY_WORDS = setOf("tool", "tools", "the", "a", "please")
        private const val PHRASE_SCORE = 100
        private const val NAME_TOKEN_SCORE = 40
        private const val TAG_SCORE = 30
        private const val DESCRIPTION_SCORE = 10
        private const val MAX_SEARCH_RESULTS = 8
        private const val TAG = "ToolRegistry"
        private const val MS_PER_SECOND = 1_000L
        private const val ARGUMENT_PREVIEW_CHARS = 200
        private const val MAX_CATALOG_SUMMARY_CHARS = 120
    }
}
