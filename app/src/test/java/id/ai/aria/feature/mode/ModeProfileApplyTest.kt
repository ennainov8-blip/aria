package id.ai.aria.feature.mode

import id.ai.aria.data.settings.AccessSettings
import id.ai.aria.data.settings.ChatMode
import id.ai.aria.data.settings.ModeSettings
import id.ai.aria.data.settings.ShellMode
import id.ai.aria.data.settings.ToolPermission
import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.llm.ToolCall
import id.ai.aria.llm.ToolSpec
import id.ai.aria.tools.SearchToolsTool
import id.ai.aria.tools.Tool
import id.ai.aria.tools.ToolContext
import id.ai.aria.tools.ToolOutcome
import id.ai.aria.tools.ToolRegistry
import id.ai.aria.tools.ToolSource
import id.ai.aria.tools.ToolTier
import id.ai.aria.tools.objectSchema
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModeProfileApplyTest {
    private fun fakeTool(name: String, description: String, tier: ToolTier = ToolTier.DEFERRED): Tool = object : Tool {
        override val spec = ToolSpec(name, description, objectSchema(emptyList()) {})
        override val tier: ToolTier = tier

        override suspend fun execute(arguments: JsonObject, settings: ToolSettings): ToolOutcome = ToolOutcome("ok $name")
    }

    private val registry = ToolRegistry(
        listOf(
            fakeTool("search_tools", "Searches for additional tools.", ToolTier.CORE),
            fakeTool("web_search", "Searches the web.", ToolTier.CORE),
            fakeTool("read_path", "Reads a folder or file.", ToolTier.CORE),
            fakeTool("phone_screen", "Shows the phone screen.", ToolTier.CORE),
            fakeTool("run_command", "Runs a shell command.", ToolTier.CORE),
            fakeTool("stop_command", "Stops a background command."),
            fakeTool("run_python", "Runs Python code."),
            fakeTool("set_alarm", "Sets an alarm in the phone clock app."),
            fakeTool("mcp_docs_search", "Searches the docs. (MCP server docs)"),
        ),
    )

    private val toolNames = registry.all.map { it.spec.name }

    private fun runSettings(
        mode: ChatMode,
        modeSettings: ModeSettings,
        tools: ToolSettings = ToolSettings(),
    ): ToolSettings = tools.forMode(mode, modeSettings, toolNames)

    private fun specNames(settings: ToolSettings, opened: Set<String> = emptySet()): Set<String> =
        registry.specs(settings, opened).map { it.name }.toSet()

    private fun catalogNames(settings: ToolSettings, opened: Set<String> = emptySet()): Set<String> =
        registry.deferredCatalog(settings, opened).map { it.name }.toSet()

    private val dailyDefault = ModeSettings().with(ChatMode.DAILY, phoneControl = true)
    private val codingDefault = ModeSettings().with(ChatMode.CODING, phoneControl = true)

    @Test
    fun `daily with default switches hides shell and mcp but keeps everyday tools`() {
        val settings = runSettings(ChatMode.DAILY, dailyDefault)

        val specs = specNames(settings)
        assertFalse("run_command" in specs)
        assertTrue("phone_screen" in specs)
        assertTrue("web_search" in specs)
        assertTrue("read_path" in specs)

        val catalog = catalogNames(settings)
        assertFalse("stop_command" in catalog)
        assertFalse("run_python" in catalog)
        assertFalse("mcp_docs_search" in catalog)
        assertTrue("set_alarm" in catalog)

        // search_tools must not open what the mode hides.
        assertTrue(registry.searchDeferred("shell command python", settings, emptySet()).isEmpty())
        assertEquals(listOf("set_alarm"), registry.searchDeferred("alarm", settings, emptySet()))
    }

    @Test
    fun `turning the advanced switches on brings shell and mcp back in daily`() {
        val switchesOn = dailyDefault.copy(shellAndFiles = true, mcp = true)
        val settings = runSettings(ChatMode.DAILY, switchesOn)

        assertTrue("run_command" in specNames(settings))
        val catalog = catalogNames(settings)
        assertTrue("stop_command" in catalog)
        assertTrue("run_python" in catalog)
        assertTrue("mcp_docs_search" in catalog)
    }

    @Test
    fun `a daily chat under a coding default still hides shell and mcp`() {
        val settings = runSettings(ChatMode.DAILY, codingDefault)

        assertFalse("run_command" in specNames(settings))
        val catalog = catalogNames(settings)
        assertFalse("stop_command" in catalog)
        assertFalse("run_python" in catalog)
        assertFalse("mcp_docs_search" in catalog)
        assertTrue("set_alarm" in catalog)
    }

    @Test
    fun `coding preopens stop_command and run_python and keeps mcp in the catalog`() {
        val settings = runSettings(ChatMode.CODING, codingDefault)

        val specs = specNames(settings, CODING_OPENED_TOOLS)
        assertTrue("run_command" in specs)
        assertTrue("stop_command" in specs)
        assertTrue("run_python" in specs)

        val catalog = catalogNames(settings, CODING_OPENED_TOOLS)
        assertFalse("stop_command" in catalog)
        assertFalse("run_python" in catalog)
        assertTrue("mcp_docs_search" in catalog)
    }

    @Test
    fun `a coding chat under a daily default gets shell and mcp despite the switches`() {
        val settings = runSettings(ChatMode.CODING, dailyDefault)

        val specs = specNames(settings, CODING_OPENED_TOOLS)
        assertTrue("run_command" in specs)
        assertTrue("stop_command" in specs)
        assertTrue("run_python" in specs)
        assertTrue("mcp_docs_search" in catalogNames(settings, CODING_OPENED_TOOLS))
    }

    @Test
    fun `turning the shell switch off under a coding default hides shell in coding too`() {
        val settings = runSettings(ChatMode.CODING, codingDefault.copy(shellAndFiles = false))

        assertFalse("run_command" in specNames(settings, CODING_OPENED_TOOLS))
        assertFalse("stop_command" in specNames(settings, CODING_OPENED_TOOLS))
        assertTrue("mcp_docs_search" in catalogNames(settings, CODING_OPENED_TOOLS))
    }

    @Test
    fun `a manual permission wins over the mode default`() {
        val manualOn = runSettings(
            ChatMode.DAILY,
            dailyDefault,
            ToolSettings().withPermission("run_command", ToolPermission.AUTO),
        )
        assertTrue("run_command" in specNames(manualOn))

        val manualOff = runSettings(
            ChatMode.CODING,
            codingDefault,
            ToolSettings().withPermission("run_command", ToolPermission.OFF),
        )
        assertFalse("run_command" in specNames(manualOff, CODING_OPENED_TOOLS))

        // A hand-set OFF is never lifted by the mode, whichever group the tool is in:
        // shell under a Daily default, MCP (whose OFF can only be manual), and phone.
        val shellOffUnderDaily = runSettings(
            ChatMode.CODING,
            dailyDefault,
            ToolSettings()
                .withPermission("run_command", ToolPermission.OFF)
                .withPermission("stop_command", ToolPermission.OFF),
        )
        assertFalse("run_command" in specNames(shellOffUnderDaily, CODING_OPENED_TOOLS))
        assertFalse("stop_command" in specNames(shellOffUnderDaily, CODING_OPENED_TOOLS))
        assertTrue("run_python" in specNames(shellOffUnderDaily, CODING_OPENED_TOOLS))

        val mcpOff = runSettings(
            ChatMode.CODING,
            dailyDefault,
            ToolSettings().withPermission("mcp_docs_search", ToolPermission.OFF),
        )
        assertFalse("mcp_docs_search" in catalogNames(mcpOff, CODING_OPENED_TOOLS))
        assertTrue(registry.searchDeferred("docs search", mcpOff, CODING_OPENED_TOOLS).isEmpty())

        val phoneOff = runSettings(
            ChatMode.DAILY,
            dailyDefault,
            ToolSettings().withPermission("phone_screen", ToolPermission.OFF),
        )
        assertFalse("phone_screen" in specNames(phoneOff))
    }

    @Test
    fun `mcp tools that finish loading after the run starts stay hidden in daily`() = runBlocking {
        // McpToolbox only exposes Ready servers; while loading, the names are invisible.
        val source = object : ToolSource {
            var ready = false
            override fun tools(): List<Tool> =
                if (ready) listOf(fakeTool("mcp_docs_search", "Searches the docs. (MCP server docs)")) else emptyList()
            override suspend fun awaitReady() {
                ready = true
            }
        }
        val loadingRegistry = ToolRegistry(
            listOf(
                fakeTool("search_tools", "Searches for additional tools.", ToolTier.CORE),
                fakeTool("set_alarm", "Sets an alarm in the phone clock app."),
            ),
            sources = listOf(source),
        )
        assertFalse(loadingRegistry.all.any { it.spec.name == "mcp_docs_search" })

        // The runner awaits readiness before computing the run settings, so the
        // snapshot forMode sees includes the MCP names it must hide.
        loadingRegistry.awaitReady()
        val settings = ToolSettings().forMode(ChatMode.DAILY, dailyDefault, loadingRegistry.all.map { it.spec.name })

        assertFalse("mcp_docs_search" in loadingRegistry.deferredCatalog(settings, emptySet()).map { it.name })
        assertTrue(loadingRegistry.searchDeferred("docs search", settings, emptySet()).isEmpty())
        assertEquals(listOf("set_alarm"), loadingRegistry.searchDeferred("alarm", settings, emptySet()))
    }

    @Test
    fun `mcp ready after the await timeout is hidden by recomputing at tool time`() = runBlocking {
        // awaitReady gives up after its timeout while a server is still Loading; settings
        // computed then cannot name the MCP tools. The server can become Ready at any later
        // suspension — during streaming, or while approval and the lock gate wait — so the
        // settings that decide execution are recomputed right before the registry runs the
        // call, with no suspension in between. (runTools itself is private with no test
        // harness; this pins the contract its recompute relies on, and proves the stale
        // settings really would leak.)
        val source = object : ToolSource {
            var ready = false
            override fun tools(): List<Tool> =
                if (ready) listOf(fakeTool("mcp_docs_search", "Searches the docs. (MCP server docs)")) else emptyList()
            override suspend fun awaitReady() = Unit // timed out, still loading
        }
        lateinit var lateRegistry: ToolRegistry
        val opened = mutableSetOf<String>()
        val searchTool = SearchToolsTool(
            registryProvider = { lateRegistry },
            openedProvider = { opened },
            onOpened = { _, names -> opened += names },
        )
        lateRegistry = ToolRegistry(
            listOf(searchTool, fakeTool("set_alarm", "Sets an alarm in the phone clock app.")),
            sources = listOf(source),
        )

        // Settings at the start of the tool call, used for the unopened/approval decisions
        // while the server is still Loading.
        val approvalSettings = ToolSettings().forMode(ChatMode.DAILY, dailyDefault, lateRegistry.all.map { it.spec.name })
        // Approval and the lock gate suspend here; the server becomes Ready meanwhile.
        source.ready = true
        // The pre-approval settings really would leak: search finds the MCP tool.
        assertEquals(listOf("mcp_docs_search"), lateRegistry.searchDeferred("docs search", approvalSettings, opened))

        // runTools recomputes once more after approval+gate, immediately before tools.run.
        val toolTimeSettings = ToolSettings().forMode(ChatMode.DAILY, dailyDefault, lateRegistry.all.map { it.spec.name })
        val searchOutcome = lateRegistry.run(
            ToolCall("1", "search_tools", """{"query":"docs search"}"""),
            toolTimeSettings,
            ToolContext("chat"),
            opened,
        )
        assertTrue(searchOutcome.content, searchOutcome.content.contains("No additional tools matched"))
        assertTrue(opened.isEmpty())

        val mcpOutcome = lateRegistry.run(
            ToolCall("2", "mcp_docs_search", "{}"),
            toolTimeSettings,
            ToolContext("chat"),
            opened,
        )
        assertTrue(mcpOutcome.isError)

        // Even a tool opened earlier in this chat (say under Coding) does not execute in
        // Daily once the recomputed settings name it OFF.
        opened += "mcp_docs_search"
        val openedOutcome = lateRegistry.run(
            ToolCall("3", "mcp_docs_search", "{}"),
            toolTimeSettings,
            ToolContext("chat"),
            opened,
        )
        assertTrue(openedOutcome.isError)
    }

    @Test
    fun `phone control follows its switch in both modes`() {
        val phoneOff = dailyDefault.copy(phoneControl = false)
        assertFalse("phone_screen" in specNames(runSettings(ChatMode.DAILY, phoneOff)))
        assertFalse("phone_screen" in specNames(runSettings(ChatMode.CODING, phoneOff)))
        assertTrue("phone_screen" in specNames(runSettings(ChatMode.DAILY, dailyDefault)))
    }

    @Test
    fun `the mode picks the default shell unless another environment was chosen by hand`() {
        fun shellOf(mode: ChatMode, modeSettings: ModeSettings, shell: ShellMode): ShellMode =
            runSettings(mode, modeSettings, ToolSettings(access = AccessSettings(shell = shell))).access.shell

        assertEquals(ShellMode.LINUX, shellOf(ChatMode.CODING, dailyDefault, ShellMode.SANDBOX))
        assertEquals(ShellMode.SANDBOX, shellOf(ChatMode.DAILY, codingDefault, ShellMode.LINUX))
        assertEquals(ShellMode.SHIZUKU, shellOf(ChatMode.CODING, codingDefault, ShellMode.SHIZUKU))
        assertEquals(ShellMode.ROOT, shellOf(ChatMode.DAILY, dailyDefault, ShellMode.ROOT))
    }

    @Test
    fun `the coding prompt block only appears in coding and names the project folder`() {
        assertNull(modePromptBlock(ChatMode.DAILY, "/workspace/app"))

        val withProject = modePromptBlock(ChatMode.CODING, "/workspace/app")!!
        assertTrue(withProject.contains("/workspace/app"))
        assertTrue(withProject.contains("smallest change"))
        assertTrue(withProject.contains("tests"))

        val withoutProject = modePromptBlock(ChatMode.CODING, null)!!
        assertFalse(withoutProject.contains("project folder for this chat"))
    }
}
