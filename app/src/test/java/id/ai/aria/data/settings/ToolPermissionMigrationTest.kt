package id.ai.aria.data.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
