package id.ai.aria.data.settings

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatModeTest {
    @Test
    fun `there are exactly two modes`() {
        assertEquals(listOf(ChatMode.DAILY, ChatMode.CODING), ChatMode.entries)
    }

    @Test
    fun `the daily profile is the everyday assistant profile`() {
        val profile = ChatMode.DAILY.profile()
        assertEquals(ShellMode.SANDBOX, profile.defaultShell)
        assertEquals(12_000, profile.toolResultMaxChars)
        assertEquals(16_000, profile.readPathMaxChars)
        assertNull(profile.autoCompactThreshold)
        assertFalse(profile.codingPrompt)
    }

    @Test
    fun `the coding profile raises the limits and turns on the coding prompt`() {
        val profile = ChatMode.CODING.profile()
        assertEquals(ShellMode.LINUX, profile.defaultShell)
        assertEquals(24_000, profile.toolResultMaxChars)
        assertEquals(32_000, profile.readPathMaxChars)
        assertEquals(128_000, profile.autoCompactThreshold)
        assertTrue(profile.codingPrompt)
    }

    @Test
    fun `a mode survives a serialization round trip`() {
        ChatMode.entries.forEach { mode ->
            assertEquals(mode, Json.decodeFromString<ChatMode>(Json.encodeToString(mode)))
        }
    }
}
