package id.ai.aria.data.settings

import id.ai.aria.data.db.ChatEntity
import id.ai.aria.data.db.resolveMode
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AgentModeTest {
    private fun chat(mode: String?) = ChatEntity(
        id = "chat-1",
        title = "Chat",
        createdAt = 0L,
        updatedAt = 0L,
        providerId = null,
        modelId = null,
        mode = mode,
    )

    @Test
    fun `the chat mode wins over the agent mode and the fallback`() {
        val agent = AgentProfile(mode = ChatMode.DAILY)
        assertEquals(ChatMode.CODING, resolveMode(chat("CODING"), agent, ChatMode.DAILY))
        assertEquals(ChatMode.DAILY, resolveMode(chat("DAILY"), AgentProfile(mode = ChatMode.CODING), ChatMode.CODING))
    }

    @Test
    fun `the agent mode is used when the chat has none set`() {
        val agent = AgentProfile(mode = ChatMode.CODING)
        assertEquals(ChatMode.CODING, resolveMode(chat(null), agent, ChatMode.DAILY))
        assertEquals(ChatMode.CODING, resolveMode(null, agent, ChatMode.DAILY))
    }

    @Test
    fun `the fallback is used when neither chat nor agent set a mode`() {
        assertEquals(ChatMode.CODING, resolveMode(chat(null), AgentProfile(), ChatMode.CODING))
        assertEquals(ChatMode.DAILY, resolveMode(null, AgentProfile(), ChatMode.DAILY))
    }

    @Test
    fun `an unknown stored chat mode is ignored instead of crashing`() {
        val agent = AgentProfile(mode = ChatMode.CODING)
        assertEquals(ChatMode.CODING, resolveMode(chat("DEVELOPER"), agent, ChatMode.DAILY))
        assertEquals(ChatMode.DAILY, resolveMode(chat(""), AgentProfile(), ChatMode.DAILY))
    }

    @Test
    fun `an old agent profile without a mode reads as unset and follows the fallback`() {
        val old = """{"id":"main","name":"Assistant"}"""
        val agent = Json { ignoreUnknownKeys = true }.decodeFromString<AgentProfile>(old)
        assertNull(agent.mode)
        assertEquals(ChatMode.DAILY, resolveMode(chat(null), agent, ChatMode.DAILY))
        assertEquals(ChatMode.CODING, resolveMode(chat(null), agent, ChatMode.CODING))
    }

    @Test
    fun `an agent mode survives a json round trip`() {
        val json = Json { ignoreUnknownKeys = true }
        val agent = AgentProfile(mode = ChatMode.CODING)
        assertEquals(agent, json.decodeFromString<AgentProfile>(json.encodeToString(agent)))
    }
}
