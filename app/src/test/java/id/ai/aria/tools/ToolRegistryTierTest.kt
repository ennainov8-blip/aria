package id.ai.aria.tools

import id.ai.aria.data.settings.ToolPermission
import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.llm.ToolSpec
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolRegistryTierTest {
    private fun fakeTool(name: String, description: String, tier: ToolTier): Tool = object : Tool {
        override val spec = ToolSpec(name, description, objectSchema(emptyList()) {})
        override val tier: ToolTier = tier

        override fun promptNote(settings: ToolSettings): String = "$name note"

        override suspend fun execute(arguments: JsonObject, settings: ToolSettings) = ToolOutcome("ok")
    }

    private val registry = ToolRegistry(
        listOf(
            fakeTool("ask_user", "Ask the user a question. Wait for the answer.", ToolTier.CORE),
            fakeTool("set_alarm", "Set an alarm for a given time. Use it when the user asks to be reminded.", ToolTier.DEFERRED),
            fakeTool("secret_tool", "A hidden tool. Nobody should see it.", ToolTier.DEFERRED),
        ),
    )

    private val settings = ToolSettings().withPermission("secret_tool", ToolPermission.OFF)

    @Test
    fun `specs only show core tools until a deferred tool is opened`() {
        assertEquals(listOf("ask_user"), registry.specs(settings, opened = emptySet()).map { it.name })
        assertEquals(
            listOf("ask_user", "set_alarm"),
            registry.specs(settings, opened = setOf("set_alarm")).map { it.name },
        )
    }

    @Test
    fun `specs never show OFF tools even when opened`() {
        assertEquals(
            listOf("ask_user"),
            registry.specs(settings, opened = setOf("secret_tool")).map { it.name },
        )
    }

    @Test
    fun `legacy specs still show every non-OFF tool`() {
        assertEquals(listOf("ask_user", "set_alarm"), registry.specs(settings).map { it.name })
    }

    @Test
    fun `deferred catalog lists unopened deferred tools and never OFF tools`() {
        assertEquals(
            listOf(ToolCatalogEntry("set_alarm", "Set an alarm for a given time")),
            registry.deferredCatalog(settings, opened = emptySet()),
        )
        assertEquals(emptyList<ToolCatalogEntry>(), registry.deferredCatalog(settings, opened = setOf("set_alarm")))
    }

    @Test
    fun `catalog summary is the first sentence cut at 120 characters`() {
        val longFirstSentence = "x".repeat(200)
        val longRegistry = ToolRegistry(
            listOf(fakeTool("long_tool", "$longFirstSentence. Second sentence.", ToolTier.DEFERRED)),
        )

        val entry = longRegistry.deferredCatalog(ToolSettings(), opened = emptySet()).single()

        assertEquals(120, entry.summary.length)
        assertEquals(longFirstSentence.take(120), entry.summary)
    }

    @Test
    fun `prompt notes follow the opened set`() {
        assertEquals(listOf("ask_user note"), registry.promptNotes(settings, opened = emptySet()))
        assertEquals(
            listOf("ask_user note", "set_alarm note"),
            registry.promptNotes(settings, opened = setOf("set_alarm")),
        )
        assertEquals(listOf("ask_user note", "set_alarm note"), registry.promptNotes(settings))
    }

    @Test
    fun `tools are deferred with no tags by default`() {
        val plain = object : Tool {
            override val spec = ToolSpec("plain", "", objectSchema(emptyList()) {})
            override suspend fun execute(arguments: JsonObject, settings: ToolSettings) = ToolOutcome("ok")
        }

        assertEquals(ToolTier.DEFERRED, plain.tier)
        assertTrue(plain.tags.isEmpty())
    }

    @Test
    fun `tier alone decides core visibility, not the core name list`() {
        val tierRegistry = ToolRegistry(
            listOf(
                fakeTool("ask_user", "Deferred tool reusing a core name. It stays deferred.", ToolTier.DEFERRED),
                fakeTool("custom_core", "Core tool outside the name list. It stays core.", ToolTier.CORE),
            ),
        )

        assertEquals(
            listOf("custom_core"),
            tierRegistry.specs(ToolSettings(), opened = emptySet()).map { it.name },
        )
        assertEquals(
            listOf(ToolCatalogEntry("ask_user", "Deferred tool reusing a core name")),
            tierRegistry.deferredCatalog(ToolSettings(), opened = emptySet()),
        )
    }

    @Test
    fun `core tool names are exactly the 15 core tools`() {
        assertEquals(
            setOf(
                "search_tools",
                "ask_user",
                "use_skill",
                "memory_search",
                "memory_save",
                "todo_write",
                "web_search",
                "read_webpage",
                "run_command",
                "read_path",
                "write_file",
                "edit_file",
                "send_files",
                "phone_screen",
                "phone_action",
            ),
            ToolRegistry.CORE_TOOL_NAMES,
        )
    }
}
