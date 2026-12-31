package id.ai.aria.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProviderInputTest {
    @Test
    fun `multi line paste keeps only the first non blank line`() {
        val pasted = "https://api.prod.adaptionlabs.ai/api/v1\npt_live_abcdefgh12345678"
        assertEquals("https://api.prod.adaptionlabs.ai/api/v1", cleanProviderFieldInput(pasted))
        assertEquals("pt_live_abcdefgh12345678", cleanProviderFieldInput("\n\n  pt_live_abcdefgh12345678  \nhttps://example.com"))
    }

    @Test
    fun `paste cleanup trims edges and drops invisible characters`() {
        assertEquals("https://example.com/v1", cleanProviderFieldInput("\uFEFF  https://example\u200B.com/v1 \u200D"))
        assertEquals("", cleanProviderFieldInput(" \n \n"))
    }

    @Test
    fun `base url validation rejects whitespace inside the address`() {
        assertEquals(BaseUrlProblem.INVALID, baseUrlProblem("https://example.com/v1 extra"))
        assertEquals(BaseUrlProblem.INVALID, baseUrlProblem("https://example.com/v1\npt_live_abcdefgh12345678"))
        assertEquals(BaseUrlProblem.INVALID, baseUrlProblem("not a url"))
    }

    @Test
    fun `base url validation rejects a key stuck to the path`() {
        assertEquals(BaseUrlProblem.CONTAINS_KEY, baseUrlProblem("https://api.prod.adaptionlabs.ai/api/v1pt_live_abcdefgh12345678"))
        assertEquals(BaseUrlProblem.CONTAINS_KEY, baseUrlProblem("https://example.com/v1/sk-ant-abcdefgh12345678"))
        assertEquals(BaseUrlProblem.CONTAINS_KEY, baseUrlProblem("https://example.com/v1?key=AIzaSyAabcdefgh1234567890"))
    }

    @Test
    fun `base url validation accepts ordinary proxy paths`() {
        assertNull(baseUrlProblem("https://example.com/v1"))
        assertNull(baseUrlProblem("https://proxy.example.com/tenant-a/openai/v1"))
        assertNull(baseUrlProblem("https://example.com/sk-gateway/v1"))
        assertNull(baseUrlProblem(""))
    }
}
