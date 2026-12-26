package id.ai.aria.data.settings

import kotlinx.serialization.Serializable

/** The two ways a chat/agent can work: everyday assistant, or coding in the Linux environment. */
@Serializable
enum class ChatMode { DAILY, CODING }

/**
 * Defaults a [ChatMode] brings with it. Advanced switches in [ModeSettings] and per-tool
 * permissions still win over these defaults.
 *
 * [autoCompactThreshold] is in tokens; null means no mode-specific threshold, so the global
 * auto-compact setting (and its 85% context-window guard) decides on its own.
 */
data class ModeProfile(
    val defaultShell: ShellMode,
    val toolResultMaxChars: Int,
    val readPathMaxChars: Int,
    val autoCompactThreshold: Int?,
    val codingPrompt: Boolean,
)

fun ChatMode.profile(): ModeProfile = when (this) {
    // Shizuku stays available through the existing switch/permission path; sandbox is the default.
    ChatMode.DAILY -> ModeProfile(
        defaultShell = ShellMode.SANDBOX,
        toolResultMaxChars = 12_000,
        readPathMaxChars = 16_000,
        autoCompactThreshold = null,
        codingPrompt = false,
    )
    ChatMode.CODING -> ModeProfile(
        defaultShell = ShellMode.LINUX,
        toolResultMaxChars = 24_000,
        readPathMaxChars = 32_000,
        autoCompactThreshold = 128_000,
        codingPrompt = true,
    )
}
