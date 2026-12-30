package id.ai.aria.system.shell

import android.content.Context
import id.ai.aria.data.settings.AccessSettings
import id.ai.aria.data.settings.ShellMode
import java.io.File

class ShellAccess(context: Context) {
    val workspace = File(context.filesDir, WORKSPACE_DIR)
    val termux = TermuxShell(context)
    val linux = LinuxShell(context, workspace)
    val shizuku = ShizukuShell(context)
    val root = RootShell()
    private val sandbox = SandboxShell(workspace, context.cacheDir)

    fun privilegedShell(access: AccessSettings): Shell? = when {
        access.usesRoot -> root
        access.shell == ShellMode.SHIZUKU -> shizuku
        else -> null
    }

    fun shell(mode: ShellMode): Shell = when (mode) {
        ShellMode.SANDBOX -> sandbox
        ShellMode.LINUX -> linux
        ShellMode.TERMUX -> termux
        ShellMode.SHIZUKU -> shizuku
        ShellMode.ROOT -> root
    }

    /**
     * True once a root probe in this process has succeeded. Checking root runs `su`, which can
     * prompt the user, so anything that merely wants to know whether root is available (the
     * run_command spec, per-call environment checks) reads this instead of probing again.
     */
    @Volatile
    var rootVerified: Boolean = false
        private set

    suspend fun status(mode: ShellMode, probeRoot: Boolean): AccessStatus = when (mode) {
        ShellMode.SANDBOX -> AccessStatus.READY
        ShellMode.LINUX -> linux.status()
        ShellMode.TERMUX -> termux.status()
        ShellMode.SHIZUKU -> shizuku.status()
        ShellMode.ROOT -> if (probeRoot) root.status().also { rootVerified = it == AccessStatus.READY } else AccessStatus.UNKNOWN
    }

    /**
     * Readiness of every environment without side effects: the non-root checks are cheap local
     * lookups, and root reports READY only when it was already verified (see [rootVerified]),
     * never by triggering a new root prompt.
     */
    fun readyStatuses(): Map<ShellMode, AccessStatus> = ShellMode.entries.associateWith { mode ->
        when (mode) {
            ShellMode.SANDBOX -> AccessStatus.READY
            ShellMode.LINUX -> linux.status()
            ShellMode.TERMUX -> termux.status()
            ShellMode.SHIZUKU -> shizuku.status()
            ShellMode.ROOT -> if (rootVerified) AccessStatus.READY else AccessStatus.UNKNOWN
        }
    }

    private companion object {
        const val WORKSPACE_DIR = "workspace"
    }
}
