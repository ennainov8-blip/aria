package id.ai.aria.tools.system

import id.ai.aria.data.settings.AccessSettings
import id.ai.aria.data.settings.ShellMode
import id.ai.aria.data.settings.ToolPermission
import id.ai.aria.data.settings.ToolSettings
import android.content.ContextWrapper
import id.ai.aria.llm.ToolSpec
import id.ai.aria.system.shell.AccessStatus
import id.ai.aria.system.shell.ShellAccess
import id.ai.aria.tools.Tool
import id.ai.aria.tools.ToolOutcome
import id.ai.aria.tools.ToolTier
import id.ai.aria.tools.ToolRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RunCommandEnvironmentTest {
    private fun settings(
        shell: ShellMode = ShellMode.SANDBOX,
        general: ToolPermission? = null,
        environmentPermissions: Map<ShellMode, ToolPermission> = emptyMap(),
    ) = ToolSettings(
        permissions = general?.let { mapOf(RunCommandTool.NAME to it) } ?: emptyMap(),
        access = AccessSettings(shell = shell, environmentPermissions = environmentPermissions),
    )

    private fun statuses(vararg ready: ShellMode): Map<ShellMode, AccessStatus> =
        ShellMode.entries.associateWith { if (it in ready) AccessStatus.READY else AccessStatus.UNAVAILABLE }

    private fun args(environment: String? = null): JsonObject = buildJsonObject {
        put("command", "echo hi")
        environment?.let { put("environment", it) }
    }

    @Test
    fun `environment names map to shell modes`() {
        assertEquals(ShellMode.SANDBOX, RunCommandTool.parseEnvironment("sandbox"))
        assertEquals(ShellMode.LINUX, RunCommandTool.parseEnvironment("linux"))
        assertEquals(ShellMode.TERMUX, RunCommandTool.parseEnvironment("termux"))
        assertEquals(ShellMode.SHIZUKU, RunCommandTool.parseEnvironment("shizuku"))
        assertEquals(ShellMode.ROOT, RunCommandTool.parseEnvironment("root"))
        assertNull(RunCommandTool.parseEnvironment("windows"))
        ShellMode.entries.forEach { assertEquals(it, RunCommandTool.parseEnvironment(RunCommandTool.environmentName(it))) }
    }

    @Test
    fun `empty environment uses the default shell from settings`() {
        // forMode() has already folded the mode profile into access.shell by the time a run starts.
        assertEquals(ShellMode.LINUX, RunCommandTool.resolveMode(args(), settings(shell = ShellMode.LINUX)))
        assertEquals(ShellMode.SANDBOX, RunCommandTool.resolveMode(args(), settings(shell = ShellMode.SANDBOX)))
        assertEquals(ShellMode.TERMUX, RunCommandTool.resolveMode(args("termux"), settings(shell = ShellMode.LINUX)))
        assertNull(RunCommandTool.resolveMode(args("windows"), settings()))
    }

    @Test
    fun `an environment that is not ready is rejected naming the available ones`() {
        val rejection = RunCommandTool.rejection(
            ShellMode.TERMUX,
            settings(),
            statuses(ShellMode.SANDBOX, ShellMode.LINUX),
        )
        assertNotNull(rejection)
        assertTrue(rejection!!.contains("sandbox"))
        assertTrue(rejection.contains("linux"))
        assertNull(RunCommandTool.rejection(ShellMode.LINUX, settings(), statuses(ShellMode.SANDBOX, ShellMode.LINUX)))
    }

    @Test
    fun `unverified root is rejected even when root is the configured default`() {
        val unverified = statuses(ShellMode.SANDBOX) + (ShellMode.ROOT to AccessStatus.UNKNOWN)
        // Explicit environment=root with another default: rejected, naming what is available.
        val explicit = RunCommandTool.rejection(ShellMode.ROOT, settings(), unverified)
        assertNotNull(explicit)
        assertTrue(explicit!!.contains("sandbox"))
        // Empty environment resolving to a root default: rejected the same way, with a hint
        // where root can be verified. No silent run, no new root prompt.
        val byDefault = RunCommandTool.rejection(ShellMode.ROOT, settings(shell = ShellMode.ROOT), unverified)
        assertNotNull(byDefault)
        assertTrue(byDefault!!.contains("sandbox"))
        assertTrue(byDefault.contains("Environment"))
        assertEquals(
            ToolPermission.OFF,
            RunCommandTool.callPermission(args(), settings(shell = ShellMode.ROOT), unverified),
        )
    }

    @Test
    fun `prompt note does not name unverified root`() {
        val unverified = statuses(ShellMode.SANDBOX) + (ShellMode.ROOT to AccessStatus.UNKNOWN)
        val note = RunCommandTool.promptNote(settings(shell = ShellMode.ROOT), unverified, "/workspace")
        assertFalse(note.lowercase().contains("root"))
        assertTrue(note.contains("configured default"))
        assertTrue(note.contains("sandbox"))
        // The available environments are listed once, not duplicated.
        assertEquals(1, note.lowercase().split("sandbox").size - 1)

        // Even another environment's note must not name root before it is verified.
        val sandboxNote = RunCommandTool.promptNote(settings(), unverified, "/workspace")
        assertFalse(sandboxNote.lowercase().contains("root"))

        val spec = RunCommandTool.specFor(settings(shell = ShellMode.ROOT), unverified)
        assertFalse(spec.description.lowercase().contains("root"))
        assertTrue(spec.description.contains("currently unavailable"))
    }

    @Test
    fun `prompt note still closes the sentence when linux is available but not the default`() {
        // Regression: the closing ")." hung off the else branch, so a note that listed linux
        // among the other environments ended without it.
        val withLinux = RunCommandTool.promptNote(settings(), statuses(ShellMode.SANDBOX, ShellMode.LINUX), "/workspace")
        assertTrue(withLinux.contains("except linux"))
        assertTrue(withLinux.endsWith(")."))
        // Without linux the same sentence closes the same way.
        val withoutLinux = RunCommandTool.promptNote(settings(), statuses(ShellMode.SANDBOX, ShellMode.TERMUX), "/workspace")
        assertTrue(withoutLinux.endsWith(")."))
        // A lone default environment has no "other" sentence at all.
        assertTrue(RunCommandTool.promptNote(settings(), statuses(ShellMode.SANDBOX), "/workspace").endsWith("."))
    }

    @Test
    fun `per-environment OFF rejects even when run_command in general is AUTO`() {
        val settings = settings(
            general = ToolPermission.AUTO,
            environmentPermissions = mapOf(ShellMode.ROOT to ToolPermission.OFF),
        )
        val ready = statuses(ShellMode.SANDBOX, ShellMode.ROOT)
        assertEquals(ToolPermission.OFF, RunCommandTool.effectivePermission(ShellMode.ROOT, settings))
        assertEquals(ToolPermission.AUTO, RunCommandTool.effectivePermission(ShellMode.SANDBOX, settings))
        assertNotNull(RunCommandTool.rejection(ShellMode.ROOT, settings, ready))
        assertEquals(ToolPermission.OFF, RunCommandTool.callPermission(args("root"), settings, ready))
    }

    @Test
    fun `per-environment permission decides approval for a call`() {
        val ready = statuses(ShellMode.SANDBOX, ShellMode.ROOT)
        val askRoot = settings(
            general = ToolPermission.AUTO,
            environmentPermissions = mapOf(ShellMode.ROOT to ToolPermission.ASK),
        )
        assertEquals(ToolPermission.ASK, RunCommandTool.callPermission(args("root"), askRoot, ready))
        assertEquals(ToolPermission.AUTO, RunCommandTool.callPermission(args("sandbox"), askRoot, ready))

        val autoSandbox = settings(
            general = ToolPermission.ASK,
            environmentPermissions = mapOf(ShellMode.SANDBOX to ToolPermission.AUTO),
        )
        assertEquals(ToolPermission.AUTO, RunCommandTool.callPermission(args(), autoSandbox, ready))
        // No per-environment entry: the general permission stands.
        assertEquals(ToolPermission.ASK, RunCommandTool.callPermission(args("root"), autoSandbox, ready))

        // A general OFF hides the tool; a per-environment AUTO cannot revive it.
        val generalOff = settings(
            general = ToolPermission.OFF,
            environmentPermissions = mapOf(ShellMode.SANDBOX to ToolPermission.AUTO),
        )
        assertEquals(ToolPermission.OFF, RunCommandTool.callPermission(args(), generalOff, ready))
    }

    @Test
    fun `approval for a session is remembered per environment`() {
        val settings = settings(shell = ShellMode.LINUX)
        assertEquals(RunCommandTool.approvalKey(args(), settings), RunCommandTool.approvalKey(args("linux"), settings))
        assertFalse(RunCommandTool.approvalKey(args("sandbox"), settings) == RunCommandTool.approvalKey(args("root"), settings))
    }

    @Test
    fun `instance approval key is per environment and does not recurse`() {
        // Regression: the instance override once called itself instead of the companion
        // function, so every run_command call died with StackOverflowError before the
        // permission check. The companion-only test above cannot see that; this goes
        // through a real tool instance, the path the runner takes.
        val context = object : ContextWrapper(null) {
            override fun getFilesDir() = java.io.File("/tmp/aria-test-files")
            override fun getCacheDir() = java.io.File("/tmp/aria-test-cache")
            override fun getPackageName() = "id.ai.aria.debug"
        }
        val tool = RunCommandTool(ShellAccess(context))
        val settings = settings(shell = ShellMode.LINUX)
        assertEquals("run_command:linux", tool.approvalKey(args(), settings))
        assertEquals("run_command:linux", tool.approvalKey(args("linux"), settings))
        assertEquals("run_command:sandbox", tool.approvalKey(args("sandbox"), settings))
        assertEquals("run_command:root", tool.approvalKey(args("root"), settings))
    }

    @Test
    fun `spec only names environments that are ready and allowed`() {
        val settings = settings(
            shell = ShellMode.LINUX,
            environmentPermissions = mapOf(ShellMode.SHIZUKU to ToolPermission.OFF),
        )
        val statuses = statuses(ShellMode.SANDBOX, ShellMode.LINUX, ShellMode.SHIZUKU) +
            (ShellMode.ROOT to AccessStatus.UNKNOWN)
        val spec = RunCommandTool.specFor(settings, statuses)

        assertEquals(listOf(ShellMode.SANDBOX, ShellMode.LINUX), RunCommandTool.availableEnvironments(settings, statuses))
        val description = spec.description.lowercase()
        assertTrue(description.contains("sandbox"))
        assertTrue(description.contains("linux"))
        assertFalse(description.contains("termux"))
        assertFalse(description.contains("shizuku"))
        assertFalse(description.contains("root"))

        val environment = spec.parameters["properties"]!!.jsonObject["environment"]!!.jsonObject
        val values = environment["enum"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("sandbox", "linux"), values)
    }

    @Test
    fun `spec does not mention linux when linux is not ready`() {
        val spec = RunCommandTool.specFor(settings(), statuses(ShellMode.SANDBOX))
        assertFalse(spec.description.lowercase().contains("linux"))
        val properties = spec.parameters["properties"]!!.jsonObject
        assertFalse(properties.toString().lowercase().contains("linux"))
        val values = properties["environment"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("sandbox"), values)
    }

    @Test
    fun `registry specs are built from the current settings`() {
        val dynamic = object : Tool {
            override val spec = ToolSpec("dynamic", "static", JsonObject(emptyMap()))
            override val tier = ToolTier.CORE
            override fun specFor(settings: ToolSettings) =
                ToolSpec("dynamic", "shell=${settings.access.shell}", JsonObject(emptyMap()))
            override suspend fun execute(arguments: JsonObject, settings: ToolSettings) = ToolOutcome("ok")
        }
        val registry = ToolRegistry(listOf(dynamic))
        val specs = registry.specs(settings(shell = ShellMode.LINUX), opened = emptySet())
        assertEquals("shell=LINUX", specs.single().description)
    }

    @Test
    fun `stored access settings without environment permissions still decode`() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val decoded = json.decodeFromString<AccessSettings>("""{"shell":"LINUX","files":"APP"}""")
        assertEquals(ShellMode.LINUX, decoded.shell)
        assertEquals(emptyMap<ShellMode, ToolPermission>(), decoded.environmentPermissions)

        val withPermissions = AccessSettings(
            shell = ShellMode.LINUX,
            environmentPermissions = mapOf(ShellMode.ROOT to ToolPermission.ASK, ShellMode.SANDBOX to ToolPermission.AUTO),
        )
        assertEquals(withPermissions, json.decodeFromString<AccessSettings>(json.encodeToString(withPermissions)))
        assertTrue(json.encodeToString(withPermissions).contains("\"ROOT\":\"ASK\""))
    }

    @Test
    fun `enum parameter helper shape is a string enum`() {
        // Guards the schema the model sees: environment is optional, command stays required.
        val spec = RunCommandTool.specFor(settings(), statuses(ShellMode.SANDBOX))
        val required = (spec.parameters["required"] as JsonArray).map { (it as JsonPrimitive).content }
        assertEquals(listOf("command"), required)
        val environment = spec.parameters["properties"]!!.jsonObject["environment"]!!.jsonObject
        assertEquals("string", environment["type"]!!.jsonPrimitive.content)
    }
}
