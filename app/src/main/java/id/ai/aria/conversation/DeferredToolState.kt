package id.ai.aria.conversation

import id.ai.aria.tools.ToolCatalogEntry
import id.ai.aria.tools.ToolOutcome
import java.util.concurrent.ConcurrentHashMap

/**
 * Deferred tools opened per chat, for the lifetime of the app process only.
 * Not persisted: after a restart every chat starts from the core tools again
 * and reopens what it needs through search_tools.
 */
class OpenedTools {
    private val byChat = ConcurrentHashMap<String, Set<String>>()

    fun opened(chatId: String): Set<String> = byChat[chatId].orEmpty()

    fun open(chatId: String, names: Set<String>) {
        if (names.isEmpty()) return
        byChat.compute(chatId) { _, current -> current.orEmpty() + names }
    }

    /** A successful memory_search/memory_save also opens memory_update and memory_delete in that chat. */
    fun onToolOutcome(chatId: String, toolName: String, outcome: ToolOutcome) {
        if (outcome.isError) return
        if (toolName == "memory_search" || toolName == "memory_save") {
            open(chatId, setOf("memory_update", "memory_delete"))
        }
    }
}

/** One catalog line per unopened deferred tool; null when there is nothing left to open. */
fun deferredCatalogBlock(catalog: List<ToolCatalogEntry>): String? {
    if (catalog.isEmpty()) return null
    return buildString {
        append(
            "Additional tools exist but are not loaded in this chat yet. " +
                "Call search_tools with related keywords to load the ones you need, then call them:",
        )
        catalog.forEach { append("\n- ").append(it.name).append(": ").append(it.summary) }
    }
}
