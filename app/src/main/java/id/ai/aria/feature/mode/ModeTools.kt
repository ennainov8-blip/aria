package id.ai.aria.feature.mode

import id.ai.aria.data.settings.ModeSettings
import id.ai.aria.data.settings.ToolPermission
import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.tools.phone.PhoneActionTool
import id.ai.aria.tools.phone.PhoneHandoffTool
import id.ai.aria.tools.phone.PhoneScreenTool
import id.ai.aria.tools.phone.PhoneScreenshotTool
import id.ai.aria.tools.system.RunCommandTool
import id.ai.aria.tools.system.RunPythonTool
import id.ai.aria.tools.system.StopCommandTool

private val PHONE_CONTROL_TOOLS = setOf(PhoneScreenTool.NAME, PhoneScreenshotTool.NAME, PhoneActionTool.NAME, PhoneHandoffTool.NAME)
private val SHELL_AND_FILES_TOOLS = setOf(RunCommandTool.NAME, StopCommandTool.NAME, RunPythonTool.NAME)

fun ToolSettings.followingMode(previous: ModeSettings, current: ModeSettings): ToolSettings =
    following(PHONE_CONTROL_TOOLS, previous.phoneControl, current.phoneControl)
        .following(SHELL_AND_FILES_TOOLS, previous.shellAndFiles, current.shellAndFiles)

private fun ToolSettings.following(tools: Set<String>, wasOn: Boolean, isOn: Boolean): ToolSettings = when {
    wasOn == isOn -> this
    isOn -> copy(permissions = permissions.filterNot { (name, permission) -> name in tools && permission == ToolPermission.OFF })
    else -> copy(permissions = permissions + tools.filter { it !in permissions }.associateWith { ToolPermission.OFF })
}
