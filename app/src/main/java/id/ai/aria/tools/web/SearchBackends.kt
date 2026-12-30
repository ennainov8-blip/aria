package id.ai.aria.tools.web

import id.ai.aria.data.settings.FetchBackend
import id.ai.aria.data.settings.FetchSettings
import id.ai.aria.data.settings.SearchBackend
import id.ai.aria.data.settings.SearchProvider
import id.ai.aria.data.settings.SearchSettings
import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.data.settings.WebServiceSettings
import id.ai.aria.net.HttpClientProvider
import id.ai.aria.net.HttpStatusException
import id.ai.aria.net.fetchText
import id.ai.aria.tools.ToolArgumentException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLDecoder
import java.util.Locale

@Serializable
data class SearchHit(val title: String, val url: String, val snippet: String = "")

@Serializable
data class SearchResults(val query: String, val results: List<SearchHit>)

/**
 * The one provider shape the existing backends can share: a custom API configured on both
 * sides. No named backend exists on both sides (Brave/Exa/Keenable search only, Jina Reader
 * extract only), so search and extract are unified only when both backends are CUSTOM and
 * their endpoint templates have the same origin — then the API key entered once, on either
 * side, serves both tools. A key entered on both sides, different origins, or any non-custom
 * backend keeps the separate configuration exactly as stored; in particular a key is never
 * lent to a different host. Resolution is a pure copy: stored settings are never rewritten.
 */
internal object UnifiedWebProvider {
    fun searchSettings(settings: ToolSettings): SearchSettings {
        if (!isShared(settings) || settings.search.custom.apiKey.isNotBlank()) return settings.search
        val key = settings.fetch.customApiKey.takeIf { it.isNotBlank() } ?: return settings.search
        return settings.search.copy(custom = settings.search.custom.copy(apiKey = key))
    }

    fun fetchSettings(settings: ToolSettings): FetchSettings {
        if (!isShared(settings) || settings.fetch.customApiKey.isNotBlank()) return settings.fetch
        val key = settings.search.custom.apiKey.takeIf { it.isNotBlank() } ?: return settings.fetch
        return settings.fetch.copy(customApiKey = key)
    }

    private fun isShared(settings: ToolSettings): Boolean {
        if (settings.search.backend != SearchBackend.CUSTOM || settings.fetch.backend != FetchBackend.CUSTOM) return false
        val search = originOf(settings.search.custom.url) ?: return false
        return search == originOf(settings.fetch.customUrl)
    }

    /**
     * Scheme, host and port of an endpoint template, with its placeholders neutralised.
     * A placeholder inside the authority (between `://` and the first `/`, `?` or `#`)
     * refuses unification: neutralising it would fake an origin match while the filled
     * template can point at a host or port the key was never configured for.
     */
    private fun originOf(template: String): String? {
        val trimmed = template.trim()
        val authority = trimmed.substringAfter("://", missingDelimiterValue = "")
            .takeWhile { it != '/' && it != '?' && it != '#' }
        if (authority.isEmpty() || '{' in authority) return null
        val filled = trimmed
            .replace("{query}", "x").replace("{count}", "1").replace("{key}", "x").replace("{url}", "x")
        val url = filled.toHttpUrlOrNull() ?: return null
        return "${url.scheme}://${url.host}:${url.port}"
    }
}

class WebSearcher(private val httpClients: HttpClientProvider, private val locale: () -> Locale = Locale::getDefault) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun search(query: String, count: Int, settings: ToolSettings): List<SearchHit> {
        val web = settings.web
        val hits = if (web.provider == SearchProvider.HTML) {
            scrapeHtml(query)
        } else {
            val request = ProviderSearchApi.request(web, query, count, locale())
            val body = try {
                httpClients.current().fetchText(request)
            } catch (e: HttpStatusException) {
                if (web.provider == SearchProvider.SEARXNG && e.code == 403) {
                    throw ToolArgumentException(
                        "SearXNG refused the search (HTTP 403). The instance may not have format=json enabled " +
                            "for its search endpoint; check the instance settings or pick another provider in the Layanan menu",
                    )
                }
                throw e
            }
            ProviderSearchApi.hits(web.provider, json.parseToJsonElement(body))
        }
        return hits.distinctBy { it.url }.take(count)
    }

    private suspend fun scrapeHtml(query: String): List<SearchHit> {
        val request = Request.Builder()
            .url(HTML_SEARCH_URL)
            .header("User-Agent", BROWSER_USER_AGENT)
            .post(FormBody.Builder().add("q", query).apply { SearchLanguage.duckDuckGoRegion(locale())?.let { add("kl", it) } }.build())
            .build()
        val html = httpClients.current().fetchText(request)
        val hits = DuckDuckGoHtml.parse(html)
        if (hits.isEmpty() && html.contains("anomaly", ignoreCase = true)) {
            throw IllegalStateException(
                "The search engine asked for a captcha. Try again later or switch the search provider in the Layanan menu",
            )
        }
        return hits
    }

    private companion object {
        const val HTML_SEARCH_URL = "https://html.duckduckgo.com/html/"
        const val BROWSER_USER_AGENT = "Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0 Mobile Safari/537.36"
    }
}

/**
 * Pure request builder and response reader per named search provider, configured in the
 * Layanan menu ([WebServiceSettings]). Configuration errors name that menu and are raised
 * before any network call; the API key only ever goes into its auth header.
 */
internal object ProviderSearchApi {
    private val jsonBody = "application/json; charset=utf-8".toMediaType()

    fun request(web: WebServiceSettings, query: String, count: Int, locale: Locale): Request {
        if (web.provider == SearchProvider.HTML) {
            throw ToolArgumentException("HTML scrape has no search API; pick a provider in the Layanan menu in settings")
        }
        if (web.needsKey && web.apiKey.isBlank()) {
            throw ToolArgumentException("The search API key is not set. Add it in the Layanan menu in settings")
        }
        val base = baseUrl(web)
        val key = web.apiKey.trim()
        return when (web.provider) {
            SearchProvider.YOU -> post(base, listOf("v1", "search"), "X-API-Key", key) {
                put("query", query)
                put("count", count)
            }
            SearchProvider.EXA -> post(base, listOf("search"), "x-api-key", key) {
                put("query", query)
                put("numResults", count)
                put("type", "auto")
                putJsonObject("contents") { put("highlights", true) }
            }
            SearchProvider.TAVILY -> post(base, listOf("search"), "Authorization", "Bearer $key") {
                put("query", query)
                put("max_results", count)
                put("search_depth", "basic")
            }
            SearchProvider.BRAVE -> {
                val url = base.newBuilder()
                    .addPathSegment("web").addPathSegment("search")
                    .addQueryParameter("q", query)
                    .addQueryParameter("count", count.toString())
                    .addQueryParameter("text_decorations", "false")
                    .apply { SearchLanguage.braveLanguage(locale)?.let { addQueryParameter("search_lang", it) } }
                    .build()
                Request.Builder().url(url)
                    .header("Accept", "application/json")
                    .header("X-Subscription-Token", key)
                    .build()
            }
            SearchProvider.SEARXNG -> {
                val url = base.newBuilder()
                    .addPathSegment("search")
                    .addQueryParameter("q", query)
                    .addQueryParameter("format", "json")
                    .addQueryParameter("language", locale.toLanguageTag())
                    .build()
                Request.Builder().url(url).header("Accept", "application/json").build()
            }
            // Refused above, before the base address is read.
            SearchProvider.HTML -> error("unreachable")
        }
    }

    fun hits(provider: SearchProvider, response: JsonElement): List<SearchHit> {
        val root = response as? JsonObject ?: return emptyList()
        val items = when (provider) {
            SearchProvider.YOU -> (root["results"] as? JsonObject)?.get("web") as? JsonArray
            SearchProvider.BRAVE -> (root["web"] as? JsonObject)?.get("results") as? JsonArray
            SearchProvider.EXA, SearchProvider.TAVILY, SearchProvider.SEARXNG -> root["results"] as? JsonArray
            SearchProvider.HTML -> null
        } ?: return emptyList()
        return items.mapNotNull { (it as? JsonObject)?.let { item -> hit(provider, item) } }
    }

    private fun hit(provider: SearchProvider, item: JsonObject): SearchHit? {
        val url = item.text("url").takeIf { it.startsWith("http") } ?: return null
        val title = HtmlText.inline(item.text("title")).ifEmpty { url }
        val snippet = when (provider) {
            SearchProvider.YOU -> item.text("description").ifBlank { item.joined("snippets") }
            SearchProvider.EXA -> item.joined("highlights").ifBlank { item.text("text") }
            SearchProvider.TAVILY, SearchProvider.SEARXNG -> item.text("content")
            SearchProvider.BRAVE -> item.text("description")
            SearchProvider.HTML -> ""
        }
        return SearchHit(title, url, HtmlText.inline(snippet).take(MAX_SNIPPET_CHARS))
    }

    private fun baseUrl(web: WebServiceSettings): HttpUrl {
        val raw = web.effectiveBaseUrl.trim().trimEnd('/')
        if (raw.isEmpty()) {
            throw ToolArgumentException("The SearXNG address is not set. Add it in the Layanan menu in settings")
        }
        return raw.toHttpUrlOrNull()
            ?: throw ToolArgumentException("The search service address is not a valid URL. Check it in the Layanan menu in settings")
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
            .post(buildJsonObject(body).toString().toRequestBody(jsonBody))
            .build()
    }

    // JsonNull is a JsonPrimitive whose content is "null"; only string primitives are text.
    private fun JsonElement?.stringText(): String =
        (this as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

    private fun JsonObject.text(key: String): String = this[key].stringText()

    private fun JsonObject.joined(key: String): String =
        (this[key] as? JsonArray)
            ?.map { it.stringText() }
            ?.filter { it.isNotBlank() }
            ?.joinToString(SNIPPET_JOINER)
            .orEmpty()

    private const val MAX_SNIPPET_CHARS = 600
    private const val SNIPPET_JOINER = " … "
}

object DuckDuckGoHtml {
    private val resultBlock = Regex("class=\"[^\"]*\\bresult__body\\b[^\"]*\"")
    private val titleLink = Regex("<a[^>]*class=\"[^\"]*\\bresult__a\\b[^\"]*\"[^>]*>([\\s\\S]*?)</a>")
    private val href = Regex("href=\"([^\"]+)\"")
    private val snippet = Regex("class=\"[^\"]*\\bresult__snippet\\b[^\"]*\"[^>]*>([\\s\\S]*?)</(a|div|td)>")

    fun parse(html: String): List<SearchHit> = html.split(resultBlock).drop(1).mapNotNull { block ->
        val link = titleLink.find(block) ?: return@mapNotNull null
        val target = href.find(link.value)?.groupValues?.get(1)?.let(HtmlText::decodeEntities)?.let(::unwrapRedirect)
            ?: return@mapNotNull null
        if (!target.startsWith("http") || target.contains("duckduckgo.com/y.js")) return@mapNotNull null
        SearchHit(
            title = HtmlText.inline(link.groupValues[1]).ifEmpty { target },
            url = target,
            snippet = snippet.find(block)?.groupValues?.get(1)?.let(HtmlText::inline).orEmpty(),
        )
    }

    private fun unwrapRedirect(link: String): String {
        val encoded = link.substringAfter("uddg=", missingDelimiterValue = "").substringBefore('&')
        return if (encoded.isEmpty()) link else URLDecoder.decode(encoded, Charsets.UTF_8.name())
    }
}
