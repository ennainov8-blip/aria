package id.ai.aria.conversation

import id.ai.aria.mcp.McpTool
import id.ai.aria.tools.files.EditFileTool
import id.ai.aria.tools.chats.ExportChatTool
import id.ai.aria.tools.chats.ListChatsTool
import id.ai.aria.tools.chats.ReadChatTool
import id.ai.aria.tools.chats.SearchMessagesTool
import id.ai.aria.tools.files.ListFilesTool
import id.ai.aria.tools.files.ReadFileTool
import id.ai.aria.tools.files.SendFilesTool
import id.ai.aria.tools.files.WriteFileTool
import id.ai.aria.tools.memory.MemoryDeleteTool
import id.ai.aria.tools.memory.MemorySaveTool
import id.ai.aria.tools.memory.MemorySearchTool
import id.ai.aria.tools.memory.MemoryUpdateTool
import id.ai.aria.tools.phone.PhoneActionTool
import id.ai.aria.tools.phone.PhoneScreenTool
import id.ai.aria.tools.phone.PhoneScreenshotTool
import id.ai.aria.tools.system.RunCommandTool
import id.ai.aria.tools.system.RunPythonTool

object ApprovalRisk {
    private val SENSITIVE_TOOLS = setOf(
        RunCommandTool.NAME,
        RunPythonTool.NAME,
        WriteFileTool.NAME,
        EditFileTool.NAME,
        PhoneScreenTool.NAME,
        PhoneScreenshotTool.NAME,
        PhoneActionTool.NAME,
    )

    private val PRIVATE_TOOLS = setOf(
        ListFilesTool.NAME,
        ReadFileTool.NAME,
        SendFilesTool.NAME,
        MemorySaveTool.NAME,
        MemoryUpdateTool.NAME,
        MemoryDeleteTool.NAME,
        MemorySearchTool.NAME,
        ListChatsTool.NAME,
        ReadChatTool.NAME,
        SearchMessagesTool.NAME,
        ExportChatTool.NAME,
    )

    fun requiresUnlock(toolName: String): Boolean = toolName in SENSITIVE_TOOLS || McpTool.isMcpName(toolName)

    fun requiresConfirmationWhenLocked(toolName: String): Boolean = requiresUnlock(toolName) || toolName in PRIVATE_TOOLS
}
