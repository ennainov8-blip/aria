package id.ai.aria.tools

import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.llm.ToolSpec
import kotlinx.serialization.json.JsonObject

class SearchToolsTool(
    private val registryProvider: () -> ToolRegistry,
    private val openedProvider: (chatId: String) -> Set<String> = { emptySet() },
    private val onOpened: (chatId: String, names: Set<String>) -> Unit = { _, _ -> },
) : ContextualTool {
    override val tier = ToolTier.CORE

    override val spec = ToolSpec(
        name = NAME,
        description = "Searches for additional tools by keyword or phrase and opens the matches for this chat. " +
            "Use it when a capability you need is not among your current tools, for example \"alarm\", \"set timer\" or \"screenshot\". " +
            "Tools it opens become available to call right away and stay available in this chat.",
        parameters = objectSchema(required = listOf("query")) {
            stringProperty("query", "Keywords or a short phrase describing the capability you need")
        },
    )

    override suspend fun execute(arguments: JsonObject, settings: ToolSettings, context: ToolContext): ToolOutcome {
        val query = arguments.optionalString("query").orEmpty()
        val opened = openedProvider(context.chatId)
        val matches = registryProvider().searchDeferred(query, settings, opened)
        if (matches.isEmpty()) {
            return ToolOutcome(
                "No additional tools matched \"$query\". Nothing was opened. " +
                    "Try different keywords, or answer with the tools you already have.",
            )
        }
        onOpened(context.chatId, matches.toSet())
        return ToolOutcome(
            "Opened these tools for this chat: ${matches.joinToString(", ")}. " +
                "They are now available to call and stay available in this chat.",
        )
    }

    companion object {
        const val NAME = "search_tools"
    }
}
