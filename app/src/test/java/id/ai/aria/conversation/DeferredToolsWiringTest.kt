package id.ai.aria.conversation

import id.ai.aria.data.settings.ToolPermission
import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.llm.ToolCall
import id.ai.aria.llm.ToolSpec
import id.ai.aria.tools.SearchToolsTool
import id.ai.aria.tools.Tool
import id.ai.aria.tools.ToolContext
import id.ai.aria.tools.ToolOutcome
import id.ai.aria.tools.ToolRegistry
import id.ai.aria.tools.ToolTier
import id.ai.aria.tools.objectSchema
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeferredToolsWiringTest {
    private var alarmRuns = 0

    private fun fakeTool(name: String, description: String, tier: ToolTier = ToolTier.DEFERRED): Tool = object : Tool {
        override val spec = ToolSpec(name, description, objectSchema(emptyList()) {})
        override val tier: ToolTier = tier

        override suspend fun execute(arguments: JsonObject, settings: ToolSettings): ToolOutcome {
            if (name == "set_alarm") alarmRuns++
            return ToolOutcome("ok $name")
        }
    }

    private val openedTools = OpenedTools()

    private lateinit var registry: ToolRegistry

    private val searchTool = SearchToolsTool(
        registryProvider = { registry },
        openedProvider = openedTools::opened,
        onOpened = openedTools::open,
    )

    init {
        registry = ToolRegistry(
            listOf(
                searchTool,
                fakeTool("ask_user", "Ask the user a question and wait.", ToolTier.CORE),
                fakeTool("memory_search", "Search saved memories.", ToolTier.CORE),
                fakeTool("memory_save", "Save a new memory.", ToolTier.CORE),
                fakeTool("memory_update", "Update an existing memory."),
                fakeTool("memory_delete", "Delete an existing memory."),
                fakeTool("set_alarm", "Sets an alarm in the phone clock app."),
                fakeTool("set_timer", "Starts a countdown timer."),
                fakeTool("secret_alarm", "A hidden alarm nobody should see."),
            ),
        )
    }

    private val settings = ToolSettings().withPermission("secret_alarm", ToolPermission.OFF)

    private fun specNames(chatId: String) = registry.specs(settings, openedTools.opened(chatId)).map { it.name }

    private fun run(chatId: String, name: String, arguments: String = "{}") = runBlocking {
        registry.run(ToolCall("call-$name", name, arguments), settings, ToolContext(chatId), openedTools.opened(chatId))
    }

    @Test
    fun `a new chat only sees core tools`() {
        assertEquals(
            listOf("search_tools", "ask_user", "memory_search", "memory_save"),
            specNames("chat-1"),
        )
    }

    @Test
    fun `direct call to an unopened deferred tool is rejected with the exact message and does not run`() {
        val outcome = run("chat-1", "set_alarm")

        assertTrue(outcome.isError)
        assertEquals(
            "Tool \"set_alarm\" is not loaded in this chat yet. " +
                "Call search_tools with related keywords to load it, then retry.",
            outcome.content,
        )
        assertEquals(0, alarmRuns)
    }

    @Test
    fun `unknown and OFF tools keep the old error without leaking deferred tool names`() {
        val unknown = run("chat-1", "nope")
        val off = run("chat-1", "secret_alarm")

        assertTrue(unknown.isError)
        assertTrue(unknown.content.startsWith("Tool \"nope\" does not exist or is turned off."))
        assertFalse(unknown.content.contains("set_alarm"))
        assertFalse(unknown.content.contains("set_timer"))
        assertTrue(off.isError)
        assertTrue(off.content.startsWith("Tool \"secret_alarm\" does not exist or is turned off."))
        assertFalse(off.content.contains("set_timer"))
    }

    @Test
    fun `search_tools opens set_alarm for that chat only and it stays open on the next run`() {
        val found = run("chat-1", "search_tools", """{"query":"alarm"}""")

        assertFalse(found.isError)
        assertTrue(specNames("chat-1").contains("set_alarm"))
        // Next run in the same chat recomputes specs from the same state.
        assertTrue(specNames("chat-1").contains("set_alarm"))
        assertFalse(specNames("chat-2").contains("set_alarm"))

        val ran = run("chat-1", "set_alarm")
        assertFalse(ran.isError)
        assertEquals(1, alarmRuns)

        val otherChat = run("chat-2", "set_alarm")
        assertTrue(otherChat.isError)
        assertEquals(1, alarmRuns)
    }

    @Test
    fun `memory_update and memory_delete open after memory_search or memory_save succeeds in that chat`() {
        assertFalse(specNames("chat-1").contains("memory_update"))
        assertTrue(run("chat-1", "memory_update").isError)

        val searched = run("chat-1", "memory_search")
        assertFalse(searched.isError)
        openedTools.onToolOutcome("chat-1", "memory_search", searched)

        assertTrue(specNames("chat-1").containsAll(listOf("memory_update", "memory_delete")))
        assertFalse(run("chat-1", "memory_update").isError)
        assertFalse(specNames("chat-2").contains("memory_update"))

        val saved = run("chat-2", "memory_save")
        openedTools.onToolOutcome("chat-2", "memory_save", saved)
        assertTrue(specNames("chat-2").containsAll(listOf("memory_update", "memory_delete")))
    }

    @Test
    fun `a failed memory_search does not open memory_update or memory_delete`() {
        openedTools.onToolOutcome("chat-1", "memory_search", ToolOutcome.error("boom"))
        openedTools.onToolOutcome("chat-1", "memory_save", ToolOutcome.denied())

        assertFalse(specNames("chat-1").contains("memory_update"))
        assertFalse(specNames("chat-1").contains("memory_delete"))
    }

    @Test
    fun `catalog block has one line per unopened deferred tool and drops opened ones`() {
        val block = deferredCatalogBlock(registry.deferredCatalog(settings, openedTools.opened("chat-1")))!!

        val lines = block.lines()
        assertTrue(lines.first().contains("search_tools"))
        assertEquals(
            listOf(
                "- memory_update: Update an existing memory",
                "- memory_delete: Delete an existing memory",
                "- set_alarm: Sets an alarm in the phone clock app",
                "- set_timer: Starts a countdown timer",
            ),
            lines.drop(1),
        )

        openedTools.open("chat-1", setOf("set_alarm"))
        val after = deferredCatalogBlock(registry.deferredCatalog(settings, openedTools.opened("chat-1")))!!
        assertFalse(after.contains("set_alarm"))
        assertTrue(after.contains("- set_timer: Starts a countdown timer"))
        // Another chat still gets the full catalog.
        assertTrue(
            deferredCatalogBlock(registry.deferredCatalog(settings, openedTools.opened("chat-2")))!!
                .contains("- set_alarm:"),
        )
    }

    @Test
    fun `catalog block is absent when nothing is left to open`() {
        assertNull(deferredCatalogBlock(emptyList()))

        openedTools.open("chat-1", setOf("memory_update", "memory_delete", "set_alarm", "set_timer"))
        assertNull(deferredCatalogBlock(registry.deferredCatalog(settings, openedTools.opened("chat-1"))))
    }
}
