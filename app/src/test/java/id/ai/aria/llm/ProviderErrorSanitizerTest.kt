package id.ai.aria.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderErrorSanitizerTest {
    @Test
    fun `own api key is redacted wherever the server echoes it`() {
        val key = "custom-secret-value-123"
        val sanitized = sanitizeProviderError("Cannot GET /api/v1$key/models", listOf(key))
        assertFalse(sanitized.contains(key))
        assertTrue(sanitized.contains("Cannot GET"))
    }

    @Test
    fun `known key shapes and bearer tokens are redacted without a known secret`() {
        val sanitized = sanitizeProviderError(
            "bad pt_live_abcdefgh12345678 and sk-ant-abcdefgh12345678 and Bearer abcdefgh12345678",
            emptyList(),
        )
        assertFalse(sanitized.contains("pt_live_"))
        assertFalse(sanitized.contains("sk-ant-"))
        assertFalse(sanitized.contains("abcdefgh12345678"))
    }

    @Test
    fun `ordinary provider messages pass through unchanged for classification`() {
        val message = "HTTP 400: model not found, reasoning_content must be passed back"
        assertEquals(message, sanitizeProviderError(message, listOf("some-key")))
    }
}
