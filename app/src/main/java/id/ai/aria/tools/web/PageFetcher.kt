package id.ai.aria.tools.web

import id.ai.aria.data.settings.FetchSettings
import id.ai.aria.data.settings.SearchProvider
import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.data.settings.WebServiceSettings
import id.ai.aria.net.HttpClientProvider
import id.ai.aria.net.HttpStatusException
import id.ai.aria.net.fetchText
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

data class FetchedPage(val title: String?, val text: String)

/**
 * Reads a page through the configured provider's extract endpoint when it has one
 * ([WebServiceSettings.supportsExtract]) and a key is set, falling back to Jina Reader
 * on any extract failure — a key scoped to search only, for instance, is refused by
 * You.com extract with HTTP 403 and must not fail the read. Providers without extract
 * go straight to Jina. Keys only ever go into their auth headers.
 */
class PageFetcher(
    private val httpClients: HttpClientProvider,
    private val jinaReaderUrl: String = FetchSettings.JINA_READER_URL,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun fetch(url: HttpUrl, settings: ToolSettings): FetchedPage {
        val web = settings.web
        var extractFailure: String? = null
        if (web.supportsExtract && web.apiKey.isNotBlank()) {
            try {
                return extract(url, web)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                extractFailure = "${providerName(web.provider)} extract failed (${describe(e)})"
            }
        }
        return try {
            throughJina(url, web.jinaApiKey)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val jinaFailure = "Jina Reader failed (${describe(e)})"
            val routes = listOfNotNull(extractFailure, jinaFailure).joinToString(" and ")
            throw IllegalStateException("Could not read the page: $routes")
        }
    }

    private suspend fun extract(url: HttpUrl, web: WebServiceSettings): FetchedPage {
        val body = httpClients.current().fetchText(extractRequest(url, web))
        val root = json.parseToJsonElement(body) as? JsonObject
            ?: throw IllegalStateException("unexpected response")
        val page = when (web.provider) {
            SearchProvider.YOU -> {
                val markdown = ((root["contents"] as? JsonObject)?.get("full_page") as? JsonObject)
                    ?.text("markdown").orEmpty()
                FetchedPage(null, markdown.trim())
            }
            SearchProvider.EXA -> {
                val failed = (root["statuses"] as? JsonArray)?.any { status ->
                    val value = (status as? JsonObject)?.text("status").orEmpty()
                    value.isNotBlank() && value != "success"
                } == true
                if (failed) throw IllegalStateException("error status")
                val first = (root["results"] as? JsonArray)?.firstOrNull() as? JsonObject
                FetchedPage(first?.text("title")?.ifBlank { null }, first?.text("text").orEmpty().trim())
            }
            SearchProvider.TAVILY -> {
                if ((root["failed_results"] as? JsonArray)?.isNotEmpty() == true) {
                    throw IllegalStateException("failed result")
                }
                val first = (root["results"] as? JsonArray)?.firstOrNull() as? JsonObject
                FetchedPage(first?.text("title")?.ifBlank { null }, first?.text("raw_content").orEmpty().trim())
            }
            // fetch() only calls extract for providers that support it.
            SearchProvider.BRAVE, SearchProvider.SEARXNG, SearchProvider.HTML ->
                throw IllegalStateException("provider has no extract")
        }
        if (page.text.isBlank()) throw IllegalStateException("empty contents")
        return page
    }

    private fun extractRequest(url: HttpUrl, web: WebServiceSettings): Request {
        val base = web.effectiveBaseUrl.trim().trimEnd('/').toHttpUrlOrNull()
            ?: throw IllegalStateException("invalid service address")
        val key = web.apiKey.trim()
        return when (web.provider) {
            SearchProvider.YOU -> post(base, listOf("v1", "extract"), "X-API-Key", key) {
                put("url", url.toString())
            }
            SearchProvider.EXA -> post(base, listOf("contents"), "x-api-key", key) {
                putJsonArray("urls") { add(JsonPrimitive(url.toString())) }
                put("text", true)
            }
            SearchProvider.TAVILY -> post(base, listOf("extract"), "Authorization", "Bearer $key") {
                putJsonArray("urls") { add(JsonPrimitive(url.toString())) }
                put("format", "markdown")
            }
            SearchProvider.BRAVE, SearchProvider.SEARXNG, SearchProvider.HTML ->
                throw IllegalStateException("provider has no extract")
        }
    }

    private fun post(
        base: HttpUrl,
        path: List<String>,
        authHeader: String,
        authValue: String,
        body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit,
    ): Request {
        val url = base.newBuilder().apply { path.forEach(::addPathSegment) }.build()
        return Request.Builder().url(url)
            .header("Accept", "application/json")
            .header(authHeader, authValue)
            .post(buildJsonObject(body).toString().toRequestBody(JSON_BODY))
            .build()
    }

    private suspend fun throughJina(url: HttpUrl, jinaApiKey: String): FetchedPage {
        val template = jinaReaderUrl.trim()
        val filled = if (FetchSettings.URL_PLACEHOLDER in template) {
            template.replace(FetchSettings.URL_PLACEHOLDER, url.toString())
        } else {
            template + url.toString()
        }
        val readerUrl = filled.toHttpUrlOrNull()
            ?: throw IllegalStateException("invalid reader address")
        val request = Request.Builder().url(readerUrl)
            .apply { jinaApiKey.trim().takeIf { it.isNotEmpty() }?.let { header("Authorization", "Bearer $it") } }
            .build()
        return pageOf(httpClients.current().fetchText(request))
    }

    private fun pageOf(body: String): FetchedPage =
        if (looksLikeHtml(body)) FetchedPage(HtmlText.title(body), HtmlText.document(body)) else FetchedPage(null, body.trim())

    private fun looksLikeHtml(body: String): Boolean {
        val head = body.trimStart().take(HTML_SNIFF_CHARS).lowercase()
        return head.startsWith("<!doctype html") || head.startsWith("<html") || "<body" in head
    }

    // Failure reasons are composed from status codes and our own messages only, so a
    // response body (or a key echoed in one) never reaches the error.
    private fun describe(e: Exception): String = when (e) {
        is HttpStatusException -> "HTTP ${e.code}"
        is IllegalStateException -> e.message ?: "unexpected response"
        is IOException -> "network error"
        else -> "unexpected response"
    }

    private fun providerName(provider: SearchProvider): String = when (provider) {
        SearchProvider.YOU -> "You.com"
        SearchProvider.EXA -> "Exa"
        SearchProvider.TAVILY -> "Tavily"
        SearchProvider.BRAVE, SearchProvider.SEARXNG, SearchProvider.HTML -> provider.name
    }

    // JsonNull is a JsonPrimitive whose content is "null"; only string primitives are text.
    private fun JsonElement?.stringText(): String =
        (this as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

    private fun JsonObject.text(key: String): String = this[key].stringText()

    private companion object {
        const val HTML_SNIFF_CHARS = 1_024
        val JSON_BODY = "application/json; charset=utf-8".toMediaType()
    }
}
