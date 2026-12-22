package id.ai.aria.tools.system

import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.llm.ToolSpec
import id.ai.aria.tools.ContextualTool
import id.ai.aria.tools.ToolContext
import id.ai.aria.tools.ToolArgumentException
import id.ai.aria.tools.ToolOutcome
import id.ai.aria.tools.integerProperty
import id.ai.aria.tools.objectSchema
import id.ai.aria.tools.optionalInt
import kotlinx.serialization.json.JsonObject

class StopCommandTool : ContextualTool {
    override val spec = ToolSpec(
        name = NAME,
        description = "Stops a command that ${RunCommandTool.NAME} moved to the background. Pass the id it reported.",
        parameters = objectSchema(required = listOf("id")) {
            integerProperty("id", "Background command id", 1, MAX_ID)
        },
    )

    override suspend fun execute(arguments: JsonObject, settings: ToolSettings, context: ToolContext): ToolOutcome {
        val id = arguments.optionalInt("id") ?: throw ToolArgumentException("An integer parameter 'id' is required")
        val commands = context.commands ?: return ToolOutcome.error("Background commands are unavailable here")
        return if (commands.stop(context.chatId, id)) {
            ToolOutcome("Stopped background command #$id")
        } else {
            ToolOutcome.error("No running background command #$id in this chat")
        }
    }

    companion object {
        const val NAME = "stop_command"
        private const val MAX_ID = 1_000_000
    }
}
