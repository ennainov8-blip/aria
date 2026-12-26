package id.ai.aria.tools.system

import id.ai.aria.data.settings.ShellMode
import id.ai.aria.data.settings.ToolPermission
import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.llm.ToolSpec
import id.ai.aria.system.shell.ShellAccess
import id.ai.aria.system.shell.projectCdPrefix
import id.ai.aria.tools.ContextualTool
import id.ai.aria.tools.ToolContext
import id.ai.aria.tools.ToolOutcome
import id.ai.aria.tools.ToolTier
import id.ai.aria.tools.booleanProperty
import id.ai.aria.tools.integerProperty
import id.ai.aria.tools.objectSchema
import id.ai.aria.tools.optionalBoolean
import id.ai.aria.tools.optionalInt
import id.ai.aria.tools.requireString
import id.ai.aria.tools.stringProperty
import kotlinx.serialization.json.JsonObject

class RunCommandTool(private val access: ShellAccess) : ContextualTool {
    override val tier = ToolTier.CORE

    override val defaultPermission = ToolPermission.ASK

    override val timeoutMs = MAX_WAIT_S * MS_PER_SECOND + TIMEOUT_GRACE_MS

    override val spec = ToolSpec(
        name = NAME,
        description = "Runs a shell command on the user's phone and returns its exit code, stdout and stderr. " +
            "In the Linux shell mode, calls share one persistent shell session per chat: cd, export, variables and functions persist between calls. " +
            "Every other mode and stateless calls start a fresh non-interactive process: no TTY, no prompts, state does not carry over. " +
            "Chain steps with && in one command. See the device access notes for which shell runs it and what it can reach. " +
            "In the one-shot modes a command that does not finish within timeout_seconds is not killed: it moves to the background and the call returns its id. " +
            "In the persistent Linux session timeout_seconds is a hard limit: the session is killed and its state is lost, so use background=true for long-running commands. " +
            "When a background command finishes you receive its result as a new message, so do not poll or sleep. Use ${StopCommandTool.NAME} to kill it.",
        parameters = objectSchema(required = listOf("command")) {
            stringProperty("command", "Shell command line")
            integerProperty("timeout_seconds", "How long to wait for the result, default $DEFAULT_WAIT_S", 1, MAX_WAIT_S.toInt())
            booleanProperty("background", "Start the command in the background right away without waiting for it, in a fresh one-shot shell")
            booleanProperty("stateless", "Linux mode only: run this call in a fresh one-shot shell instead of the persistent session")
        },
    )

    override fun promptNote(settings: ToolSettings): String = when (settings.access.shell) {
        ShellMode.SANDBOX -> "$NAME runs /system/bin/sh (toybox) inside this app's own sandbox, without root. " +
            "The working directory is the app workspace ${access.workspace.path}; other apps' data and most of shared storage are not reachable."
        ShellMode.LINUX -> "$NAME runs /bin/sh in an Alpine Linux userland (proot, fake root, aarch64, musl) inside this app. " +
            "The working directory /workspace is the app workspace. Calls share one persistent shell session per chat: cd, export, variables and shell functions persist between calls. " +
            "There is no job control (&, jobs, fg) and commands that read stdin get EOF. " +
            "A command that does not finish within timeout_seconds kills the session and resets its state; pass background=true or stateless=true to run a fresh one-shot shell instead, without touching the session. " +
            "Install packages with apk add (for example apk add git python3 nodejs curl ffmpeg), they persist between calls. " +
            "No systemd, no docker; syscall-heavy tools run a few times slower than native."
        ShellMode.TERMUX -> "$NAME runs bash inside Termux as the Termux user, starting in its home directory. " +
            "Termux packages are available and more can be installed with pkg install -y. No root."
        ShellMode.SHIZUKU -> "$NAME runs sh through Shizuku with adb shell privileges: pm, am, cmd, settings, dumpsys, input and similar tools work, but there is no root."
        ShellMode.ROOT -> "$NAME runs as root (uid 0) through su. Everything on the device is reachable, so double check destructive commands."
    }

    override suspend fun execute(arguments: JsonObject, settings: ToolSettings, context: ToolContext): ToolOutcome {
        val command = arguments.requireString("command")
        val waitSeconds = (arguments.optionalInt("timeout_seconds") ?: DEFAULT_WAIT_S.toInt()).toLong().coerceIn(1, MAX_WAIT_S)
        val background = arguments.optionalBoolean("background") == true
        val stateless = arguments.optionalBoolean("stateless") == true
        val mode = settings.access.shell
        if (mode == ShellMode.LINUX && !stateless && !background) {
            val result = access.linux.session(context.chatId, context.projectPath).run(command, waitSeconds * MS_PER_SECOND)
            return ToolOutcome(result.describe(waitSeconds, clip = Int.MAX_VALUE), isError = result.exitCode == null)
        }
        // One-shot Linux shells start in /workspace; a Coding chat's project folder applies there too.
        val effectiveCommand = if (mode == ShellMode.LINUX && !context.projectPath.isNullOrBlank()) {
            projectCdPrefix(context.projectPath) + command
        } else {
            command
        }
        val commands = context.commands ?: return ToolOutcome.error("Background commands are unavailable here")
        val waitMs = if (background) 0L else waitSeconds * MS_PER_SECOND
        val oneShotNote = when {
            mode != ShellMode.LINUX -> ""
            background -> "It runs in a fresh one-shot shell: it neither sees nor changes the persistent session state."
            else -> "It ran in a fresh one-shot shell; the persistent session state was not changed."
        }
        return when (val outcome = commands.run(context.chatId, effectiveCommand, access.shell(mode), waitMs)) {
            is BackgroundCommands.Outcome.Finished -> ToolOutcome(
                outcome.result.describe(waitSeconds, clip = Int.MAX_VALUE) + if (oneShotNote.isEmpty()) "" else "\n$oneShotNote",
                isError = outcome.result.exitCode == null,
            )
            is BackgroundCommands.Outcome.Detached -> ToolOutcome(
                "Command #${outcome.id} is running in the background. You will get its result as a new message when it finishes. " +
                    "Carry on with other work or tell the user it is running; do not poll. Stop it with ${StopCommandTool.NAME}." +
                    if (oneShotNote.isEmpty()) "" else " $oneShotNote",
            )
        }
    }

    companion object {
        const val NAME = "run_command"
        private const val DEFAULT_WAIT_S = 60L
        private const val MAX_WAIT_S = 300L
        private const val MS_PER_SECOND = 1_000L
        private const val TIMEOUT_GRACE_MS = 10_000L
    }
}
