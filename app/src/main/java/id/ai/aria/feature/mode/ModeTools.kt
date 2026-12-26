package id.ai.aria.feature.mode

import id.ai.aria.data.settings.ChatMode
import id.ai.aria.data.settings.ModeSettings
import id.ai.aria.data.settings.ShellMode
import id.ai.aria.data.settings.ToolPermission
import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.data.settings.profile
import id.ai.aria.mcp.McpTool
import id.ai.aria.tools.phone.PhoneActionTool
import id.ai.aria.tools.phone.PhoneHandoffTool
import id.ai.aria.tools.phone.PhoneScreenTool
import id.ai.aria.tools.phone.PhoneScreenshotTool
import id.ai.aria.tools.system.RunCommandTool
import id.ai.aria.tools.system.RunPythonTool
import id.ai.aria.tools.system.StopCommandTool

private val PHONE_CONTROL_TOOLS = setOf(PhoneScreenTool.NAME, PhoneScreenshotTool.NAME, PhoneActionTool.NAME, PhoneHandoffTool.NAME)
private val SHELL_AND_FILES_TOOLS = setOf(RunCommandTool.NAME, StopCommandTool.NAME, RunPythonTool.NAME)

/** Deferred tools a Coding chat starts with already opened, instead of waiting for search_tools. */
val CODING_OPENED_TOOLS = setOf(StopCommandTool.NAME, RunPythonTool.NAME)

/**
 * The tool settings one run in [mode] actually uses, derived from the stored settings without
 * changing them. [toolNames] is every tool the registry knows, so dynamic MCP tools are covered.
 *
 * Shell and MCP follow the mode: hidden in Daily, present in Coding. The advanced switches in
 * [modeSettings] describe deviations from the global default mode, so they decide for chats in
 * that default mode (turning shell on brings it back in Daily; turning it off hides it in
 * Coding), while a chat in the other mode gets that mode's defaults cleanly. Phone control is
 * part of both modes, so its switch always decides. A permission the user set by hand wins over
 * the mode in both directions: an explicit allow stays visible in Daily, an explicit OFF stays
 * hidden in Coding. Stored permissions are only ever that manual layer — mode switches no
 * longer write OFF entries into them (older entries are cleared once by migration).
 *
 * The default shell follows the profile too, unless the user picked an environment that is
 * neither mode's default (Termux, Shizuku, root): that choice is kept in both modes.
 */
fun ToolSettings.forMode(mode: ChatMode, modeSettings: ModeSettings, toolNames: Collection<String>): ToolSettings {
    val inDefaultMode = mode == modeSettings.effectiveDefaultMode
    fun groupEnabled(switchOn: Boolean): Boolean = if (inDefaultMode) switchOn else mode == ChatMode.CODING

    val adjusted = applyingGroup(SHELL_AND_FILES_TOOLS, groupEnabled(modeSettings.shellAndFiles))
        .applyingGroup(toolNames.filter(McpTool::isMcpName).toSet(), groupEnabled(modeSettings.mcp))
        .applyingGroup(PHONE_CONTROL_TOOLS, modeSettings.phoneControl)

    val shell = if (access.shell == ShellMode.SANDBOX || access.shell == ShellMode.LINUX) {
        mode.profile().defaultShell
    } else {
        access.shell
    }
    return if (shell == adjusted.access.shell) adjusted else adjusted.copy(access = adjusted.access.copy(shell = shell))
}

private fun ToolSettings.applyingGroup(tools: Set<String>, enabled: Boolean): ToolSettings =
    if (enabled) {
        // Stored permissions stand as the user set them, OFF included.
        this
    } else {
        // Hide the group, unless the user explicitly allowed a tool by hand.
        copy(
            permissions = permissions + tools
                .filter { permissions[it] == null || permissions[it] == ToolPermission.OFF }
                .associateWith { ToolPermission.OFF },
        )
    }

/** Extra system-prompt block for Coding chats; null in Daily. */
fun modePromptBlock(mode: ChatMode, projectPath: String?): String? {
    if (mode != ChatMode.CODING) return null
    return buildString {
        append("Coding mode: you are working on a software project, by default in the Linux environment.\n")
        append("- Read the project structure and the relevant files before changing anything.\n")
        append("- Make the smallest change that solves the task; do not refactor unrelated code.\n")
        append("- After changing code, run the relevant tests or build, and report the results as they are, including failures.")
        if (!projectPath.isNullOrBlank()) {
            append("\n- The project folder for this chat is ").append(projectPath)
            append("; the Linux shell session starts there.")
        }
    }
}
