package id.ai.aria.conversation

import id.ai.aria.data.settings.ChatSettings
import id.ai.aria.llm.TokenUsage
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RunBudgetTest {
    @Test
    fun `null budget never stops`() {
        assertFalse(shouldStopForBudget(0, null))
        assertFalse(shouldStopForBudget(1_000_000, null))
    }

    @Test
    fun `exceeded budget stops before the next round`() {
        assertTrue(shouldStopForBudget(10_001, 10_000))
    }

    @Test
    fun `budget exactly equal to spent stops`() {
        assertTrue(shouldStopForBudget(10_000, 10_000))
        assertTrue(shouldStopForBudget(0, 0))
    }

    @Test
    fun `spent below budget keeps going`() {
        assertFalse(shouldStopForBudget(9_999, 10_000))
        assertFalse(shouldStopForBudget(0, 10_000))
    }

    @Test
    fun `spent is prompt plus completion without double counting cached`() {
        // Cached tokens are already part of promptTokens in every wire format.
        assertEquals(1_500, runSpentTokens(TokenUsage(promptTokens = 1_000, completionTokens = 500, cachedTokens = 800)))
        assertEquals(0, runSpentTokens(null))
    }

    @Test
    fun `run budget defaults to unlimited and round trips`() {
        assertNull(ChatSettings().runBudgetTokens)
        val json = Json { encodeDefaults = true }
        val decoded = json.decodeFromString<ChatSettings>(json.encodeToString(ChatSettings(runBudgetTokens = 25_000)))
        assertEquals(25_000, decoded.runBudgetTokens)
    }
}
