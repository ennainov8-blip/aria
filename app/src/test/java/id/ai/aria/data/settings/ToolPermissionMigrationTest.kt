package id.ai.aria.data.settings

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolPermissionMigrationTest {
    private fun global(vararg permissions: Pair<String, ToolPermission>) =
        ToolSettings(permissions = mapOf(*permissions)).migrated()

    @Test
    fun `only one legacy name set carries over to read_path`() {
        val migrated = global("read_file" to ToolPermission.ASK)

        assertEquals(ToolPermission.ASK, migrated.permission("read_path", ToolPermission.AUTO))
        assertFalse("read_file" in migrated.permissions)
    }

    @Test
    fun `both legacy names set takes the strictest`() {
        assertEquals(
            ToolPermission.OFF,
            global("list_files" to ToolPermission.ASK, "read_file" to ToolPermission.OFF)
                .permission("read_path", ToolPermission.AUTO),
        )
        assertEquals(
            ToolPermission.ASK,
            global("list_files" to ToolPermission.AUTO, "read_file" to ToolPermission.ASK)
                .permission("read_path", ToolPermission.AUTO),
        )
    }

    @Test
    fun `stored read_path is not overwritten by legacy names`() {
        val migrated = global(
            "read_path" to ToolPermission.AUTO,
            "list_files" to ToolPermission.OFF,
            "read_file" to ToolPermission.OFF,
        )

        assertEquals(ToolPermission.AUTO, migrated.permission("read_path", ToolPermission.ASK))
    }

    @Test
    fun `no legacy names keeps the default`() {
        val migrated = global("write_file" to ToolPermission.ASK)

        assertEquals(ToolPermission.AUTO, migrated.permission("read_path", ToolPermission.AUTO))
        assertFalse("read_path" in migrated.permissions)
    }

    @Test
    fun `legacy mode-written off entries for shell and phone are cleared once`() {
        // Builds before per-run mode visibility wrote OFF for these groups when a switch
        // went off; those entries must not count as a manual choice forever.
        val migrated = global(
            "run_command" to ToolPermission.OFF,
            "stop_command" to ToolPermission.OFF,
            "run_python" to ToolPermission.OFF,
            "phone_screen" to ToolPermission.OFF,
            "phone_action" to ToolPermission.OFF,
            "web_search" to ToolPermission.OFF,
            "mcp_docs_search" to ToolPermission.OFF,
        )

        assertFalse("run_command" in migrated.permissions)
        assertFalse("stop_command" in migrated.permissions)
        assertFalse("run_python" in migrated.permissions)
        assertFalse("phone_screen" in migrated.permissions)
        assertFalse("phone_action" in migrated.permissions)
        // Groups the mode switch never wrote keep their stored permission.
        assertEquals(ToolPermission.OFF, migrated.permissions["web_search"])
        assertEquals(ToolPermission.OFF, migrated.permissions["mcp_docs_search"])
    }

    @Test
    fun `a fresh install keeps the first manual off across save and reload`() {
        // No stored data yet: the defaults a fresh install starts from are already migrated,
        // so the first OFF the user saves is manual and must survive the next load.
        val json = Json { ignoreUnknownKeys = true }
        val saved = freshToolSettings().withPermission("run_command", ToolPermission.OFF)
        val reloaded = json.decodeFromString(
            ToolSettings.serializer(),
            json.encodeToString(ToolSettings.serializer(), saved),
        ).migrated()

        assertEquals(ToolPermission.OFF, reloaded.permissions["run_command"])
    }

    @Test
    fun `stored settings without the marker still migrate exactly once`() {
        val json = Json { ignoreUnknownKeys = true }
        val stored = """{"permissions":{"run_command":"OFF","web_search":"OFF"}}"""

        val migrated = json.decodeFromString(ToolSettings.serializer(), stored).migrated()
        assertFalse("run_command" in migrated.permissions)
        assertEquals(ToolPermission.OFF, migrated.permissions["web_search"])
        assertTrue(migrated.modeOffMigrated)

        val manualOff = migrated.withPermission("run_command", ToolPermission.OFF).migrated()
        assertEquals(ToolPermission.OFF, manualOff.permissions["run_command"])
    }

    @Test
    fun `a manual off set after the migration sticks`() {
        val migrated = global("run_command" to ToolPermission.OFF)
            .withPermission("run_command", ToolPermission.OFF)
            .migrated()

        assertEquals(ToolPermission.OFF, migrated.permissions["run_command"])
    }

    @Test
    fun `agent legacy permission carries over when the agent has no read_path`() {
        val agent = AgentProfile(toolPermissions = mapOf("list_files" to ToolPermission.ASK))

        val effective = agent.tools(ToolSettings())

        assertEquals(ToolPermission.ASK, effective.permission("read_path", ToolPermission.AUTO))
    }

    @Test
    fun `agent legacy stricter than the global read_path wins`() {
        val agent = AgentProfile(toolPermissions = mapOf("read_file" to ToolPermission.OFF))
        val base = ToolSettings(permissions = mapOf("read_path" to ToolPermission.ASK))

        assertEquals(ToolPermission.OFF, agent.tools(base).permission("read_path", ToolPermission.AUTO))
    }

    @Test
    fun `agent legacy looser than the global read_path does not loosen it`() {
        val agent = AgentProfile(toolPermissions = mapOf("list_files" to ToolPermission.AUTO))
        val base = ToolSettings(permissions = mapOf("read_path" to ToolPermission.OFF))

        assertEquals(ToolPermission.OFF, agent.tools(base).permission("read_path", ToolPermission.AUTO))
    }

    @Test
    fun `explicit agent read_path wins over legacy and global`() {
        val agent = AgentProfile(
            toolPermissions = mapOf("read_path" to ToolPermission.AUTO, "read_file" to ToolPermission.OFF),
        )
        val base = ToolSettings(permissions = mapOf("read_path" to ToolPermission.OFF))

        assertEquals(ToolPermission.AUTO, agent.tools(base).permission("read_path", ToolPermission.ASK))
    }
}
