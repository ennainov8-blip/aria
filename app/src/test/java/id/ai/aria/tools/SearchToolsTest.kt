package id.ai.aria.tools

import id.ai.aria.data.settings.ToolPermission
import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.llm.ToolSpec
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchToolsTest {
    private fun fakeTool(
        name: String,
        description: String,
        tier: ToolTier = ToolTier.DEFERRED,
        tags: Set<String> = emptySet(),
    ): Tool = object : Tool {
        override val spec = ToolSpec(name, description, objectSchema(emptyList()) {})
        override val tier: ToolTier = tier
        override val tags: Set<String> = tags

        override suspend fun execute(arguments: JsonObject, settings: ToolSettings) = ToolOutcome("ok")
    }

    private val registry = ToolRegistry(
        listOf(
            fakeTool("ask_user", "Ask the user a question and wait.", ToolTier.CORE),
            fakeTool("set_alarm", "Sets an alarm in the phone clock app, with sound and snooze.", tags = setOf("wake", "clock")),
            fakeTool("set_timer", "Starts a countdown timer in the phone clock app.", tags = setOf("countdown", "clock")),
            fakeTool("set_reminder", "Schedules a reminder notification for later.", tags = setOf("remind", "notification")),
            fakeTool("secret_alarm", "A hidden alarm nobody should see."),
        ),
    )

    private val settings = ToolSettings().withPermission("secret_alarm", ToolPermission.OFF)

    @Test
    fun `alarm query opens set_alarm`() {
        assertEquals(listOf("set_alarm"), registry.searchDeferred("alarm", settings, opened = emptySet()))
    }

    @Test
    fun `set alarm ranks set_alarm above set_timer`() {
        val results = registry.searchDeferred("set alarm", settings, opened = emptySet())

        assertEquals("set_alarm", results.first())
        assertTrue(results.indexOf("set_alarm") < results.indexOf("set_timer"))
    }

    @Test
    fun `empty, common-word-only and unmatched queries return nothing`() {
        assertEquals(emptyList<String>(), registry.searchDeferred("", settings, opened = emptySet()))
        assertEquals(emptyList<String>(), registry.searchDeferred("tool", settings, opened = emptySet()))
        assertEquals(emptyList<String>(), registry.searchDeferred("please the tools", settings, opened = emptySet()))
        assertEquals(emptyList<String>(), registry.searchDeferred("xyzzy tidak ada", settings, opened = emptySet()))
    }

    @Test
    fun `OFF tools never appear`() {
        assertFalse(registry.searchDeferred("alarm", settings, opened = emptySet()).contains("secret_alarm"))
        assertEquals(emptyList<String>(), registry.searchDeferred("secret", settings, opened = emptySet()))
    }

    @Test
    fun `already opened tools are not returned again`() {
        assertEquals(emptyList<String>(), registry.searchDeferred("alarm", settings, opened = setOf("set_alarm")))
    }

    @Test
    fun `tags and whole phrases score matches`() {
        assertEquals(listOf("set_alarm"), registry.searchDeferred("wake", settings, opened = emptySet()))
        assertEquals("set_timer", registry.searchDeferred("countdown timer", settings, opened = emptySet()).first())
    }

    @Test
    fun `core tools are not search results and results cap at eight`() {
        assertEquals(emptyList<String>(), registry.searchDeferred("ask", settings, opened = emptySet()))

        val many = ToolRegistry((1..10).map { fakeTool("alpha_$it", "Alpha helper number $it.") })
        assertEquals(8, many.searchDeferred("alpha", ToolSettings(), opened = emptySet()).size)
    }

    @Test
    fun `search_tools is core, opens matches via callback, and opens nothing on no match`() = runBlocking {
        val openedByChat = mutableMapOf<String, Set<String>>()
        lateinit var fullRegistry: ToolRegistry
        val searchTool = SearchToolsTool(
            registryProvider = { fullRegistry },
            openedProvider = { chatId -> openedByChat[chatId].orEmpty() },
            onOpened = { chatId, names -> openedByChat[chatId] = openedByChat[chatId].orEmpty() + names },
        )
        fullRegistry = ToolRegistry(
            listOf(
                searchTool,
                fakeTool("set_alarm", "Sets an alarm in the phone clock app.", tags = setOf("wake")),
            ),
        )

        assertEquals("search_tools", searchTool.spec.name)
        assertEquals(ToolTier.CORE, searchTool.tier)
        assertTrue(searchTool.spec.parameters.toString().contains("\"query\""))

        val found = searchTool.execute(
            buildJsonObject { put("query", JsonPrimitive("alarm")) },
            ToolSettings(),
            ToolContext(chatId = "chat-1"),
        )
        assertFalse(found.isError)
        assertTrue(found.content.contains("set_alarm"))
        assertEquals(setOf("set_alarm"), openedByChat["chat-1"])

        val none = searchTool.execute(
            buildJsonObject { put("query", JsonPrimitive("")) },
            ToolSettings(),
            ToolContext(chatId = "chat-1"),
        )
        assertFalse(none.isError)
        assertTrue(none.content.contains("No additional tools"))
        assertEquals(setOf("set_alarm"), openedByChat["chat-1"])
    }
}
