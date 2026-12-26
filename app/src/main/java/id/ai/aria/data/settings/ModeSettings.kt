package id.ai.aria.data.settings

import kotlinx.serialization.Serializable

@Serializable
data class ModeSettings(
    val onboarded: Boolean = false,
    val phoneControl: Boolean = true,
    val shellAndFiles: Boolean = true,
    val mcp: Boolean = true,
    val multipleAgents: Boolean = true,
    /** Mode the user picked explicitly; null while only the legacy switches say anything. */
    val defaultMode: ChatMode? = null,
) {
    /**
     * The default mode for new chats/agents: [defaultMode] when the user has chosen one, otherwise
     * migrated from the legacy preset switches (every switch on was the old developer preset, so
     * that is [ChatMode.CODING]; everyday, both, and any manual mix are [ChatMode.DAILY]).
     * Deriving it never changes a switch.
     */
    val effectiveDefaultMode: ChatMode
        get() = defaultMode ?: if (phoneControl && shellAndFiles && mcp && multipleAgents) ChatMode.CODING else ChatMode.DAILY

    /** Applies an explicit Daily/Coding choice: records it and aligns the switches to its defaults. */
    fun with(mode: ChatMode, phoneControl: Boolean): ModeSettings = when (mode) {
        ChatMode.DAILY -> copy(defaultMode = mode, phoneControl = phoneControl, shellAndFiles = false, mcp = false, multipleAgents = false)
        ChatMode.CODING -> copy(defaultMode = mode, phoneControl = true, shellAndFiles = true, mcp = true, multipleAgents = true)
    }
}
