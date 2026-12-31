package id.ai.aria.llm

import id.ai.aria.data.settings.ProviderProfile
import id.ai.aria.llm.auth.ProviderAuthorizer
import id.ai.aria.llm.wire.ChatRequest
import id.ai.aria.llm.wire.ChatStream
import id.ai.aria.llm.wire.ChatWire
import id.ai.aria.llm.wire.OpenAiImagesWire
import id.ai.aria.llm.wire.wireJson
import id.ai.aria.net.HttpClientProvider
import id.ai.aria.net.executeCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.Response
import java.io.IOException

class ChatCompletionClient(
    private val httpClients: HttpClientProvider,
    private val diagnostics: StreamDiagnostics = NoStreamDiagnostics,
    private val authorizer: ProviderAuthorizer = ProviderAuthorizer.None,
) {
    fun stream(
        provider: ProviderProfile,
        model: String,
        turns: List<ChatTurn>,
        tools: List<ToolSpec> = emptyList(),
        options: CompletionOptions = CompletionOptions(),
    ): Flow<CompletionEvent> = flow {
        val wire = ChatWire.of(provider.format)
        val authorized = authorizer.authorize(provider)
        val secrets = listOf(authorized.apiKey, authorized.chatGptAuth?.accessToken.orEmpty())
        val endpoint = ProviderEndpoint(authorized)
        val chat = ChatRequest(model, turns, tools, options)
        val imagesApi = OpenAiImagesWire.handles(provider, model)
        val request = if (imagesApi) OpenAiImagesWire.request(endpoint, chat) else wire.request(endpoint, chat)
        val call = httpClients.current().newCall(request)
        val trace = StreamTrace()
        try {
            call.executeCancellable { response ->
                if (!response.isSuccessful) throw httpError(response, secrets)
                trace.onResponse()
                if (imagesApi) OpenAiImagesWire.events(response.body.string()).forEach { emit(it) }
                else emitServerSentEvents(response, wire.newStream(), trace, secrets)
            }
        } catch (e: IOException) {
            if (call.isCanceled()) throw CancellationException("Stream cancelled", e)
            val failure = trace.failure(e)
            diagnostics.failed(failure)
            throw ProviderException.Network(e, failure.kind)
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun FlowCollector<CompletionEvent>.emitServerSentEvents(response: Response, stream: ChatStream, trace: StreamTrace, secrets: List<String>) {
        val source = response.body.source()
        var finished = false
        var usageSeen = false
        while (!(finished && usageSeen)) {
            val line = source.readUtf8Line()
            if (line == null) {
                if (!finished) diagnostics.endedWithoutFinish(trace.timings())
                break
            }
            trace.onChunk()
            if (!line.startsWith(SSE_DATA_PREFIX)) continue
            val data = line.removePrefix(SSE_DATA_PREFIX).trim()
            if (data == SSE_DONE) break
            if (data.isEmpty()) continue
            for (event in streamEvents(stream, data, secrets)) {
                emit(event)
                if (event is CompletionEvent.Finished) finished = true
                if (event is CompletionEvent.Usage) usageSeen = true
            }
        }
        if (!finished) emit(CompletionEvent.Finished(reason = null))
    }

    /** Wire failures carry server wording; redact credentials before they surface. */
    private fun streamEvents(stream: ChatStream, data: String, secrets: List<String>): List<CompletionEvent> =
        try {
            stream.events(parseChunk(data, secrets))
        } catch (e: ProviderException.Http) {
            throw ProviderException.Http(e.code, sanitizeProviderError(e.message.orEmpty(), secrets))
        } catch (e: ProviderException.MalformedResponse) {
            throw ProviderException.MalformedResponse(sanitizeProviderError(e.message.orEmpty(), secrets))
        }

    private fun parseChunk(data: String, secrets: List<String>): JsonObject {
        val chunk = try {
            wireJson.parseToJsonElement(data).jsonObject
        } catch (e: SerializationException) {
            throw ProviderException.MalformedResponse(sanitizeProviderError("Could not parse response chunk: ${data.take(ERROR_PREVIEW_CHARS)}", secrets))
        } catch (e: IllegalArgumentException) {
            throw ProviderException.MalformedResponse(sanitizeProviderError("Response chunk is not a JSON object: ${data.take(ERROR_PREVIEW_CHARS)}", secrets))
        }
        chunk["error"]?.let { throw ProviderException.Http(code = 0, message = sanitizeProviderError(errorMessageOf(chunk.toString()), secrets)) }
        return chunk
    }

    private fun httpError(response: Response, secrets: List<String>): ProviderException.Http {
        val body = response.body.string()
        return ProviderException.Http(response.code, sanitizeProviderError("HTTP ${response.code}: ${errorMessageOf(body)}", secrets))
    }

    private fun errorMessageOf(body: String): String {
        val parsed = runCatching { wireJson.parseToJsonElement(body) }.getOrNull()
        val root = (parsed as? JsonObject) ?: ((parsed as? JsonArray)?.firstOrNull() as? JsonObject)
        val message = when (val error = root?.get("error")) {
            is JsonObject -> (error["message"] as? JsonPrimitive)?.contentOrNull
            is JsonPrimitive -> error.contentOrNull
            else -> (root?.get("message") as? JsonPrimitive)?.contentOrNull
        }
        return message ?: body.take(ERROR_PREVIEW_CHARS).ifBlank { "empty response" }
    }

    private companion object {
        const val SSE_DATA_PREFIX = "data:"
        const val SSE_DONE = "[DONE]"
        const val ERROR_PREVIEW_CHARS = 300
    }
}
