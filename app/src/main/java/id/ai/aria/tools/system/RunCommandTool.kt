package id.ai.aria.tools.system

import id.ai.aria.data.settings.ShellMode
import id.ai.aria.data.settings.ToolPermission
import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.llm.ToolSpec
import id.ai.aria.system.shell.AccessStatus
import id.ai.aria.system.shell.ShellAccess
import id.ai.aria.system.shell.projectCdPrefix
import id.ai.aria.tools.ContextualTool
import id.ai.aria.tools.ToolContext
import id.ai.aria.tools.ToolOutcome
import id.ai.aria.tools.ToolTier
import id.ai.aria.tools.booleanProperty
import id.ai.aria.tools.enumProperty
import id.ai.aria.tools.integerProperty
import id.ai.aria.tools.objectSchema
import id.ai.aria.tools.optionalBoolean
import id.ai.aria.tools.optionalInt
import id.ai.aria.tools.optionalString
import id.ai.aria.tools.requireString
import id.ai.aria.tools.stringProperty
import kotlinx.serialization.json.JsonObject

class RunCommandTool(private val access: ShellAccess) : ContextualTool {
    override val tier = ToolTier.CORE

    override val defaultPermission = ToolPermission.ASK

    override val timeoutMs = MAX_WAIT_S * MS_PER_SECOND + TIMEOUT_GRACE_MS

    /**
     * Static fallback for name/catalogue lookups. What the model actually sees is [specFor],
     * built when specs are requested so it only names environments that are ready and allowed.
     */
    override val spec = ToolSpec(
        name = NAME,
        description = "Runs a shell command on the user's phone and returns its exit code, stdout and stderr. " +
            "Chain steps with && in one command. See the device access notes for which shell runs it and what it can reach.",
        parameters = objectSchema(required = listOf("command")) {
            stringProperty("command", "Shell command line")
            stringProperty("environment", "Shell environment to run in; omit to use the configured default")
            integerProperty("timeout_seconds", "How long to wait for the result, default $DEFAULT_WAIT_S", 1, MAX_WAIT_S.toInt())
            booleanProperty("background", "Start the command in the background right away without waiting for it, in a fresh one-shot shell")
            booleanProperty("stateless", "Run this call in a fresh one-shot shell instead of the persistent session, where one exists")
        },
    )

    override fun specFor(settings: ToolSettings): ToolSpec = specFor(settings, access.readyStatuses())

    override fun permissionFor(arguments: JsonObject, settings: ToolSettings): ToolPermission =
        callPermission(arguments, settings, access.readyStatuses())

    override fun approvalKey(arguments: JsonObject, settings: ToolSettings): String =
        Companion.approvalKey(arguments, settings)

    override fun promptNote(settings: ToolSettings): String =
        promptNote(settings, access.readyStatuses(), access.workspace.path)

    override suspend fun execute(arguments: JsonObject, settings: ToolSettings, context: ToolContext): ToolOutcome {
        val command = arguments.requireString("command")
        val waitSeconds = (arguments.optionalInt("timeout_seconds") ?: DEFAULT_WAIT_S.toInt()).toLong().coerceIn(1, MAX_WAIT_S)
        val background = arguments.optionalBoolean("background") == true
        val stateless = arguments.optionalBoolean("stateless") == true
        val statuses = access.readyStatuses()
        val mode = resolveMode(arguments, settings)
            ?: return ToolOutcome.error(
                "Unknown environment \"${arguments.optionalString("environment")}\". " +
                    availableText(settings, statuses),
            )
        // A call for an environment that is not ready or not allowed is rejected outright;
        // it never runs in a different environment instead.
        rejection(mode, settings, statuses)?.let { return ToolOutcome.error(it) }
        // Only linux calls touch the chat's persistent linux session; every other environment
        // is a fresh one-shot shell, so the session's cwd/env survive them untouched.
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

        fun environmentName(mode: ShellMode): String = mode.name.lowercase()

        fun parseEnvironment(name: String): ShellMode? =
            ShellMode.entries.firstOrNull { environmentName(it) == name.trim().lowercase() }

        /**
         * The environment one call runs in: the explicit `environment` argument, or the default
         * in [settings] when omitted. By run time the mode profile has already been folded into
         * `access.shell` (Coding defaults to linux, Daily to sandbox, a Termux/Shizuku/root
         * choice is kept), so the stored shell is the profile default. Null for an unknown name.
         */
        fun resolveMode(arguments: JsonObject, settings: ToolSettings): ShellMode? {
            val requested = arguments.optionalString("environment") ?: return settings.access.shell
            return parseEnvironment(requested)
        }

        /** Permission for [mode]: its own entry when set, otherwise the general run_command one. */
        fun effectivePermission(mode: ShellMode, settings: ToolSettings): ToolPermission =
            settings.access.environmentPermissions[mode] ?: settings.permission(NAME, ToolPermission.ASK)

        /** Environments the model may be told about: ready (root only once verified) and not OFF. */
        fun availableEnvironments(settings: ToolSettings, statuses: Map<ShellMode, AccessStatus>): List<ShellMode> =
            ShellMode.entries.filter { statuses[it] == AccessStatus.READY && effectivePermission(it, settings) != ToolPermission.OFF }

        /**
         * Why a call in [mode] must not run, or null when it may. The message names the
         * environments that are available instead. Root is gated like every other environment:
         * until it has been verified in this process (see ShellAccess.rootVerified) a call for
         * it — explicit, or empty resolving to a root default — is rejected rather than run or
         * allowed to trigger a root prompt.
         */
        fun rejection(mode: ShellMode, settings: ToolSettings, statuses: Map<ShellMode, AccessStatus>): String? {
            if (effectivePermission(mode, settings) == ToolPermission.OFF) {
                return "Environment \"${environmentName(mode)}\" is turned off. ${availableText(settings, statuses)}"
            }
            if (statuses[mode] != AccessStatus.READY) {
                val hint = if (mode == ShellMode.ROOT) {
                    " Root can be verified in the Environment settings."
                } else {
                    ""
                }
                return "Environment \"${environmentName(mode)}\" is not available. ${availableText(settings, statuses)}$hint"
            }
            return null
        }

        /**
         * Device-access note for the model. Like the spec, it only names environments that are
         * ready and allowed: an unverified root default is just "the configured default", and
         * no other environment's note mentions root before it is verified either.
         */
        fun promptNote(settings: ToolSettings, statuses: Map<ShellMode, AccessStatus>, workspacePath: String): String {
            val available = availableEnvironments(settings, statuses)
            if (available.isEmpty()) return "$NAME has no shell environment available right now; calls will be rejected."
            val default = settings.access.shell
            if (default !in available) {
                return "$NAME's configured default environment is currently unavailable, so pass environment explicitly. " +
                    "Available environments: ${available.joinToString { environmentName(it) }}."
            }
            val note = defaultNote(default, workspacePath, rootAvailable = ShellMode.ROOT in available)
            val others = available.filter { it != default }
            return if (others.isEmpty()) {
                note
            } else {
                note + " Other available environments: ${others.joinToString { environmentName(it) }} " +
                    "(pass environment to $NAME to use one; each call there starts a fresh one-shot shell" +
                    (if (ShellMode.LINUX in others) ", except linux, whose calls share the persistent session described for it" else "") +
                    ")."
            }
        }

        private fun defaultNote(mode: ShellMode, workspacePath: String, rootAvailable: Boolean): String = when (mode) {
            ShellMode.SANDBOX -> "$NAME runs /system/bin/sh (toybox) inside this app's own sandbox" +
                (if (rootAvailable) ", without root" else "") + ". " +
                "The working directory is the app workspace $workspacePath; other apps' data and most of shared storage are not reachable."
            ShellMode.LINUX -> "$NAME runs /bin/sh in an Alpine Linux userland (proot, " +
                (if (rootAvailable) "fake root, " else "") + "aarch64, musl) inside this app. " +
                "The working directory /workspace is the app workspace. Calls share one persistent shell session per chat: cd, export, variables and shell functions persist between calls. " +
                "There is no job control (&, jobs, fg) and commands that read stdin get EOF. " +
                "A command that does not finish within timeout_seconds kills the session and resets its state; pass background=true or stateless=true to run a fresh one-shot shell instead, without touching the session. " +
                "Install packages with apk add (for example apk add git python3 nodejs curl ffmpeg), they persist between calls. " +
                "No systemd, no docker; syscall-heavy tools run a few times slower than native."
            ShellMode.TERMUX -> "$NAME runs bash inside Termux as the Termux user, starting in its home directory. " +
                "Termux packages are available and more can be installed with pkg install -y." +
                if (rootAvailable) " No root." else ""
            ShellMode.SHIZUKU -> "$NAME runs sh through Shizuku with adb shell privileges: pm, am, cmd, settings, dumpsys, input and similar tools work" +
                if (rootAvailable) ", but there is no root." else "."
            ShellMode.ROOT -> "$NAME runs as root (uid 0) through su. Everything on the device is reachable, so double check destructive commands."
        }

        /**
         * Permission deciding approval for one call. A call that [rejection] will refuse reports
         * OFF, so the user is not asked to approve something that will not run.
         */
        fun callPermission(arguments: JsonObject, settings: ToolSettings, statuses: Map<ShellMode, AccessStatus>): ToolPermission {
            // The general OFF hides the tool entirely; a per-environment entry cannot revive it.
            if (settings.permission(NAME, ToolPermission.ASK) == ToolPermission.OFF) return ToolPermission.OFF
            val mode = resolveMode(arguments, settings) ?: return ToolPermission.OFF
            if (rejection(mode, settings, statuses) != null) return ToolPermission.OFF
            return effectivePermission(mode, settings)
        }

        /** "Allow for this session" is remembered per environment, never carried across them. */
        fun approvalKey(arguments: JsonObject, settings: ToolSettings): String {
            val mode = resolveMode(arguments, settings) ?: return NAME
            return "$NAME:${environmentName(mode)}"
        }

        fun specFor(settings: ToolSettings, statuses: Map<ShellMode, AccessStatus>): ToolSpec {
            val available = availableEnvironments(settings, statuses)
            val names = available.map(::environmentName)
            val default = settings.access.shell.takeIf { it in available }
            val linuxAvailable = ShellMode.LINUX in available
            val description = buildString {
                append("Runs a shell command on the user's phone and returns its exit code, stdout and stderr. ")
                if (names.isEmpty()) {
                    append("No shell environment is currently available, so calls will be rejected. ")
                } else {
                    append("Available environments: ${names.joinToString()}. ")
                    if (default != null) {
                        append("The default environment is ${environmentName(default)}; pass environment to choose another, or omit it to use the default. ")
                    } else {
                        append("The configured default environment is currently unavailable, so pass environment explicitly. ")
                    }
                }
                if (linuxAvailable) {
                    append("In the linux environment, calls share one persistent shell session per chat: cd, export, variables and functions persist between calls. ")
                    append("Every other environment and stateless calls start a fresh non-interactive process: no TTY, no prompts, state does not carry over. ")
                } else {
                    append("Each call starts a fresh non-interactive process: no TTY, no prompts, state does not carry over. ")
                }
                append("Chain steps with && in one command. See the device access notes for what each environment can reach. ")
                append("In a one-shot shell a command that does not finish within timeout_seconds is not killed: it moves to the background and the call returns its id. ")
                if (linuxAvailable) {
                    append("In the persistent linux session timeout_seconds is a hard limit: the session is killed and its state is lost, so use background=true for long-running commands. ")
                }
                append("When a background command finishes you receive its result as a new message, so do not poll or sleep. Use ${StopCommandTool.NAME} to kill it.")
            }
            return ToolSpec(
                name = NAME,
                description = description,
                parameters = objectSchema(required = listOf("command")) {
                    stringProperty("command", "Shell command line")
                    if (names.isNotEmpty()) {
                        enumProperty(
                            "environment",
                            if (default != null) {
                                "Shell environment to run in; omit to use the default (${environmentName(default)})"
                            } else {
                                "Shell environment to run in"
                            },
                            names,
                        )
                    }
                    integerProperty("timeout_seconds", "How long to wait for the result, default $DEFAULT_WAIT_S", 1, MAX_WAIT_S.toInt())
                    booleanProperty("background", "Start the command in the background right away without waiting for it, in a fresh one-shot shell")
                    booleanProperty(
                        "stateless",
                        if (linuxAvailable) {
                            "Linux environment only: run this call in a fresh one-shot shell instead of the persistent session"
                        } else {
                            "Run this call in a fresh one-shot shell instead of the persistent session, where one exists"
                        },
                    )
                },
            )
        }

        private fun availableText(settings: ToolSettings, statuses: Map<ShellMode, AccessStatus>): String {
            val available = availableEnvironments(settings, statuses)
            return if (available.isEmpty()) {
                "No shell environment is currently available."
            } else {
                "Available environments: ${available.joinToString { environmentName(it) }}."
            }
        }
    }
}
