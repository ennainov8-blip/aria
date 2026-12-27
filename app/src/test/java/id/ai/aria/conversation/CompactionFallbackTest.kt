package id.ai.aria.conversation

import id.ai.aria.data.db.MessageEntity
import id.ai.aria.data.db.MessageRole
import id.ai.aria.data.db.MessageStatus
import id.ai.aria.data.settings.ChatSettings
import id.ai.aria.data.settings.ModelSelection
import id.ai.aria.llm.ProviderException
import id.ai.aria.llm.ToolCall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

class CompactionFallbackTest {
    @Test
    fun `auxiliary success never touches main or deterministic`() = runTest {
        var mainCalls = 0
        var deterministicCalls = 0
        val result = withAuxiliaryFallback(
            auxiliary = { "aux" },
            main = { mainCalls++; "main" },
            deterministic = { deterministicCalls++; "local" },
        )
        assertEquals("aux", result)
        assertEquals(0, mainCalls)
        assertEquals(0, deterministicCalls)
    }

    @Test
    fun `auxiliary specific failure falls to main exactly once`() = runTest {
        var mainCalls = 0
        var deterministicCalls = 0
        val result = withAuxiliaryFallback(
            auxiliary = { throw ProviderException.Http(404, "HTTP 404: model not found") },
            main = { mainCalls++; "main" },
            deterministic = { deterministicCalls++; "local" },
        )
        assertEquals("main", result)
        assertEquals(1, mainCalls)
        assertEquals(0, deterministicCalls)
    }

    @Test
    fun `main specific failure after auxiliary falls to deterministic`() = runTest {
        var mainCalls = 0
        val result = withAuxiliaryFallback<String>(
            auxiliary = { throw ProviderException.Http(404, "HTTP 404: model not found") },
            main = { mainCalls++; throw EmptyModelOutputException() },
            deterministic = { "local" },
        )
        assertEquals("local", result)
        assertEquals(1, mainCalls)
    }

    @Test
    fun `auxiliary network failure stops without fallback`() = runTest {
        var mainCalls = 0
        var deterministicCalls = 0
        try {
            withAuxiliaryFallback<String>(
                auxiliary = { throw ProviderException.Network(IOException("connection reset")) },
                main = { mainCalls++; "main" },
                deterministic = { deterministicCalls++; "local" },
            )
            fail("expected the network failure to propagate")
        } catch (expected: ProviderException.Network) {
            // Best-effort skip: the caller leaves the history untouched.
        }
        assertEquals(0, mainCalls)
        assertEquals(0, deterministicCalls)
    }

    @Test
    fun `auxiliary bare auth failure stops without fallback`() = runTest {
        var mainCalls = 0
        var deterministicCalls = 0
        try {
            withAuxiliaryFallback<String>(
                auxiliary = { throw ProviderException.Http(401, "HTTP 401: unauthorized") },
                main = { mainCalls++; "main" },
                deterministic = { deterministicCalls++; "local" },
            )
            fail("expected the auth failure to propagate")
        } catch (expected: ProviderException.Http) {
            // A bare 401/403 is general: no main-model or deterministic fallback.
        }
        assertEquals(0, mainCalls)
        assertEquals(0, deterministicCalls)
    }

    @Test
    fun `auxiliary cancellation stops without fallback`() = runTest {
        var mainCalls = 0
        var deterministicCalls = 0
        try {
            withAuxiliaryFallback<String>(
                auxiliary = { throw CancellationException("cancelled") },
                main = { mainCalls++; "main" },
                deterministic = { deterministicCalls++; "local" },
            )
            fail("expected cancellation to propagate")
        } catch (expected: CancellationException) {
            // Cancellation is never a fallback trigger.
        }
        assertEquals(0, mainCalls)
        assertEquals(0, deterministicCalls)
    }

    @Test
    fun `main network failure after auxiliary stops without deterministic`() = runTest {
        var deterministicCalls = 0
        try {
            withAuxiliaryFallback<String>(
                auxiliary = { throw ProviderException.Http(404, "HTTP 404: model not found") },
                main = { throw ProviderException.Network(SocketTimeoutException("timed out")) },
                deterministic = { deterministicCalls++; "local" },
            )
            fail("expected the network failure to propagate")
        } catch (expected: ProviderException.Network) {
            // A general failure keeps the intact history instead of a lossy local summary.
        }
        assertEquals(0, deterministicCalls)
    }

    @Test
    fun `without auxiliary only main runs and its failure propagates`() = runTest {
        var deterministicCalls = 0
        assertEquals(
            "main",
            withAuxiliaryFallback(auxiliary = null, main = { "main" }, deterministic = { deterministicCalls++; "local" }),
        )
        try {
            withAuxiliaryFallback<String>(
                auxiliary = null,
                main = { throw EmptyModelOutputException() },
                deterministic = { deterministicCalls++; "local" },
            )
            fail("expected the empty summary to propagate")
        } catch (expected: EmptyModelOutputException) {
            // No auxiliary model means today's behavior: no deterministic summary.
        }
        assertEquals(0, deterministicCalls)
    }

    @Test
    fun `classification recognises auxiliary specific failures`() {
        assertTrue(isAuxiliarySpecific(EmptyModelOutputException()))
        assertTrue(isAuxiliarySpecific(ProviderException.InvalidConfiguration("bad provider address")))
        assertTrue(isAuxiliarySpecific(ProviderException.MalformedResponse("not json")))
        for (code in listOf(400, 404, 422)) {
            assertTrue("HTTP $code", isAuxiliarySpecific(ProviderException.Http(code, "HTTP $code: rejected")))
        }
        // Auth codes alone blame the key/account, not the model choice; they only
        // count as auxiliary-specific with an explicit model-rejection phrase.
        for (code in listOf(401, 403)) {
            assertTrue("HTTP $code model phrase", isAuxiliarySpecific(ProviderException.Http(code, "HTTP $code: model not found")))
        }
        assertTrue(isAuxiliarySpecific(ProviderException.Http(0, "model_not_found: no such model")))
        assertTrue(isAuxiliarySpecific(ProviderException.Http(500, "Unknown model: helper-1")))
    }

    @Test
    fun `classification leaves general failures alone`() {
        assertFalse(isAuxiliarySpecific(ProviderException.Network(IOException("reset"))))
        assertFalse(isAuxiliarySpecific(ProviderException.Network(SocketTimeoutException("timed out"))))
        for (code in listOf(401, 403, 408, 429, 500, 502, 503)) {
            assertFalse("HTTP $code", isAuxiliarySpecific(ProviderException.Http(code, "HTTP $code: try again later")))
        }
        assertFalse(isAuxiliarySpecific(CancellationException("cancelled")))
        assertFalse(isAuxiliarySpecific(RuntimeException("boom")))
    }

    @Test
    fun `manual compact failure reason never carries the provider message`() {
        val secret = "provider body echoing a credential"
        assertEquals(
            "The provider request failed (HTTP 401)",
            sanitizedCompactFailureReason(ProviderException.Http(401, "HTTP 401: $secret")),
        )
        for (error in listOf(
            ProviderException.Network(IOException(secret)),
            ProviderException.InvalidConfiguration(secret),
            ProviderException.MalformedResponse(secret),
            RuntimeException(secret),
        )) {
            val reason = sanitizedCompactFailureReason(error)
            assertEquals("The summary request failed", reason)
            assertFalse(reason.contains(secret))
        }
    }

    @Test
    fun `deterministic summary carries title last user message and tools`() {
        val history = listOf(
            message(MessageRole.USER, "first question"),
            message(MessageRole.ASSISTANT, "", calls = listOf(ToolCall("1", "read_path", "{}"), ToolCall("2", "run_command", "{}"))),
            message(MessageRole.ASSISTANT, "", calls = listOf(ToolCall("3", "read_path", "{}"))),
            message(MessageRole.USER, "last question"),
        )
        val summary = deterministicSummary("Trip planning", history)
        assertTrue(summary.isNotBlank())
        assertTrue(summary.contains("Trip planning"))
        assertTrue(summary.contains("last question"))
        assertFalse(summary.contains("first question"))
        assertTrue(summary.contains("read_path, run_command"))
    }

    @Test
    fun `deterministic summary is never empty and bounds the last user message`() {
        val bare = deterministicSummary(null, listOf(message(MessageRole.ASSISTANT, "hello")))
        assertTrue(bare.isNotBlank())

        val long = deterministicSummary("  ", listOf(message(MessageRole.USER, "x".repeat(10_000))))
        assertTrue(long.length < 3_000)
    }

    @Test
    fun `auxiliary model setting defaults to none and round trips`() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        assertNull(ChatSettings().auxiliaryModel)
        assertNull(json.decodeFromString(ChatSettings.serializer(), "{}").auxiliaryModel)
        val chosen = ChatSettings(auxiliaryModel = ModelSelection("provider-1", "helper-1"))
        val decoded = json.decodeFromString(ChatSettings.serializer(), json.encodeToString(ChatSettings.serializer(), chosen))
        assertEquals(ModelSelection("provider-1", "helper-1"), decoded.auxiliaryModel)
    }

    private var clock = 0L

    private fun message(role: MessageRole, content: String, calls: List<ToolCall> = emptyList()) = MessageEntity(
        id = "m${++clock}",
        chatId = "c",
        role = role,
        content = content,
        reasoning = null,
        status = MessageStatus.COMPLETE,
        errorText = null,
        createdAt = clock,
        modelId = null,
        toolCallsJson = TurnAssembler.encodeToolCalls(calls),
        toolCallId = null,
    )
}
