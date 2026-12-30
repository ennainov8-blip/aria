package id.ai.aria.tools.web

import id.ai.aria.data.settings.FetchBackend
import id.ai.aria.data.settings.FetchSettings
import id.ai.aria.data.settings.SearchBackend
import id.ai.aria.data.settings.SearchSettings
import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.net.HttpClientProvider
import id.ai.aria.net.fetchText
import id.ai.aria.tools.ToolArgumentException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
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

    suspend fun search(query: String, count: Int, settings: ToolSettings): List<SearchHit> =
        search(query, count, UnifiedWebProvider.searchSettings(settings))

    suspend fun search(query: String, count: Int, settings: SearchSettings): List<SearchHit> {
        val hits = when (settings.backend) {
            SearchBackend.HTML_SCRAPE -> scrapeHtml(query)
            SearchBackend.SEARXNG -> searxng(query, settings)
            SearchBackend.BRAVE_API -> braveApi(query, settings)
            SearchBackend.CUSTOM -> customApi(query, count, settings)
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
            throw IllegalStateException("The search engine asked for a captcha. Try again later or switch search to SearXNG in settings")
        }
        return hits
    }

    private suspend fun searxng(query: String, settings: SearchSettings): List<SearchHit> {
        val base = settings.searxngUrl.trim().toHttpUrlOrNull()
            ?: throw ToolArgumentException("SearXNG address is not set in tool settings")
        val url = base.newBuilder().addPathSegment("search")
            .addQueryParameter("q", query)
            .addQueryParameter("format", "json")
            .addQueryParameter("language", locale().toLanguageTag())
            .build()
        val body = httpClients.current().fetchText(Request.Builder().url(url).build())
        val results = json.parseToJsonElement(body).jsonObject["results"] as? JsonArray ?: return emptyList()
        return results.mapNotNull { (it as? JsonObject)?.toHit(titleKey = "title", urlKey = "url", snippetKey = "content") }
    }

    private suspend fun braveApi(query: String, settings: SearchSettings): List<SearchHit> {
        if (settings.apiKey.isBlank()) throw ToolArgumentException("Search API key is not set in tool settings")
        val url = BRAVE_SEARCH_URL.toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("count", MAX_API_RESULTS.toString())
            .apply { SearchLanguage.braveLanguage(locale())?.let { addQueryParameter("search_lang", it) } }
            .build()
        val request = Request.Builder().url(url)
            .header("Accept", "application/json")
            .header("X-Subscription-Token", settings.apiKey.trim())
            .build()
        val body = httpClients.current().fetchText(request)
        val web = json.parseToJsonElement(body).jsonObject["web"] as? JsonObject ?: return emptyList()
        val results = web["results"] as? JsonArray ?: return emptyList()
        return results.mapNotNull { (it as? JsonObject)?.toHit(titleKey = "title", urlKey = "url", snippetKey = "description") }
    }

    private suspend fun customApi(query: String, count: Int, settings: SearchSettings): List<SearchHit> {
        val request = CustomSearchApi.request(settings.custom, query, count)
        val body = httpClients.current().fetchText(request)
        return CustomSearchApi.hits(json.parseToJsonElement(body), settings.custom)
    }

    private fun JsonObject.toHit(titleKey: String, urlKey: String, snippetKey: String): SearchHit? {
        val url = this[urlKey]?.jsonPrimitive?.content?.takeIf { it.startsWith("http") } ?: return null
        val title = this[titleKey]?.jsonPrimitive?.content?.let(HtmlText::inline).orEmpty().ifEmpty { url }
        val snippet = this[snippetKey]?.jsonPrimitive?.content?.let(HtmlText::inline).orEmpty()
        return SearchHit(title, url, snippet)
    }

    private companion object {
        const val HTML_SEARCH_URL = "https://html.duckduckgo.com/html/"
        const val BRAVE_SEARCH_URL = "https://api.search.brave.com/res/v1/web/search"
        const val MAX_API_RESULTS = 10
        const val BROWSER_USER_AGENT = "Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0 Mobile Safari/537.36"
    }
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
