package id.ai.aria.tools.web

import id.ai.aria.data.settings.CustomSearch
import id.ai.aria.data.settings.FetchBackend
import id.ai.aria.data.settings.FetchSettings
import id.ai.aria.data.settings.HeaderEntry
import id.ai.aria.data.settings.NetworkSettings
import id.ai.aria.data.settings.SearchBackend
import id.ai.aria.data.settings.SearchMethod
import id.ai.aria.data.settings.SearchPresets
import id.ai.aria.data.settings.SearchProvider
import id.ai.aria.data.settings.SearchSettings
import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.data.settings.WebServiceSettings
import id.ai.aria.net.HttpClientProvider
import id.ai.aria.tools.ToolArgumentException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CustomSearchApiTest {
    private val server = MockWebServer()
    private val exa = SearchPresets.EXA.template.copy(apiKey = "secret")

    @Before
    fun setUp() = server.start()

    @After
    fun tearDown() = server.close()

    @Test
    fun `a post request fills the query and count into the body and the key into the header`() {
        val request = CustomSearchApi.request(exa, "say \"hi\"\nnow", 7)

        assertEquals("POST", request.method)
        assertEquals("https://api.exa.ai/search", request.url.toString())
        assertEquals("secret", request.header("x-api-key"))
        val body = Json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).jsonObject
        assertEquals("say \"hi\"\nnow", body.getValue("query").jsonPrimitive.content)
        assertEquals(7, body.getValue("numResults").jsonPrimitive.content.toInt())
    }

    @Test
    fun `a get request encodes the query in the address`() {
        val custom = CustomSearch(url = "https://search.example.com/v1?q={query}&n={count}&token={key}", method = SearchMethod.GET, apiKey = "a b")

        val request = CustomSearchApi.request(custom, "c++ & kotlin", 3)

        assertEquals("GET", request.method)
        assertEquals("https://search.example.com/v1?q=c%2B%2B+%26+kotlin&n=3&token=a+b", request.url.toString())
    }

    @Test(expected = ToolArgumentException::class)
    fun `a key placeholder without a key is refused`() {
        CustomSearchApi.request(exa.copy(apiKey = " "), "query", 5)
    }

    @Test(expected = ToolArgumentException::class)
    fun `a post without a body is refused`() {
        CustomSearchApi.request(CustomSearch(url = "https://search.example.com", method = SearchMethod.POST), "query", 5)
    }

    @Test
    fun `highlights are joined into the snippet and results without a link are skipped`() {
        val response = Json.parseToJsonElement(
            """{"results": [
                {"title": "One", "url": "https://one.example", "highlights": ["first part", "second part"]},
                {"title": "No link"},
                {"title": "Two", "url": "https://two.example", "text": "<b>Full</b> text"}
            ]}""",
        )

        val hits = CustomSearchApi.hits(response, exa)

        assertEquals(
            listOf(SearchHit("One", "https://one.example", "first part … second part"), SearchHit("Two", "https://two.example", "Full text")),
            hits,
        )
    }

    @Test
    fun `a nested results path and custom field names are followed`() {
        val custom = CustomSearch(url = "https://x.example", resultsPath = "data.web", titleField = "name", linkField = "meta.link", snippetFields = "summary")
        val response = Json.parseToJsonElement("""{"data": {"web": [{"name": "Page", "meta": {"link": "https://p.example"}, "summary": "About"}]}}""")

        assertEquals(listOf(SearchHit("Page", "https://p.example", "About")), CustomSearchApi.hits(response, custom))
    }

    @Test
    fun `a missing list names the keys the response has`() {
        val failure = runCatching { CustomSearchApi.hits(Json.parseToJsonElement("""{"error": "bad key", "code": 3}"""), exa) }.exceptionOrNull()

        assertTrue(failure is ToolArgumentException)
        assertTrue(failure?.message.orEmpty().contains("error, code"))
    }

    // Search execution reads settings.web now; UnifiedWebProvider still serves the page
    // reader and the old settings screen until they move, so its key lending stays tested
    // directly rather than through the removed legacy search path.
    @Test
    fun `a custom provider shared with the reader lends its key to the side that is blank`() {
        val settings = ToolSettings(
            search = SearchSettings(
                backend = SearchBackend.CUSTOM,
                custom = CustomSearch(url = "https://api.example.com/search?q={query}", method = SearchMethod.GET),
            ),
            fetch = FetchSettings(
                FetchBackend.CUSTOM,
                customUrl = "https://api.example.com/read/{url}",
                customApiKey = "shared-key",
            ),
        )

        assertEquals("shared-key", UnifiedWebProvider.searchSettings(settings).custom.apiKey)

        val keyOnSearchSide = settings.copy(
            search = settings.search.copy(custom = settings.search.custom.copy(apiKey = "search-key")),
            fetch = settings.fetch.copy(customApiKey = ""),
        )
        assertEquals("search-key", UnifiedWebProvider.fetchSettings(keyOnSearchSide).customApiKey)
    }

    @Test
    fun `a placeholder in the search host does not borrow the reader key`() {
        val settings = ToolSettings(
            search = SearchSettings(
                backend = SearchBackend.CUSTOM,
                custom = CustomSearch(
                    url = "https://{query}.example.com/search",
                    method = SearchMethod.GET,
                    headers = listOf(HeaderEntry("Authorization", "Bearer {key}")),
                ),
            ),
            fetch = FetchSettings(
                FetchBackend.CUSTOM,
                customUrl = "https://x.example.com/read/{url}",
                customApiKey = "reader-key",
            ),
        )

        // No key is lent across the placeholder host, where the filled template could
        // point at a host the key was never configured for.
        assertEquals("", UnifiedWebProvider.searchSettings(settings).custom.apiKey)
    }

    @Test
    fun `a failed extract does not change the stored settings`() = runTest {
        // Provider extract and the Jina fallback both fail.
        server.enqueue(MockResponse.Builder().code(500).body("extract down").build())
        server.enqueue(MockResponse.Builder().code(500).body("reader down").build())
        val clients = HttpClientProvider(flowOf(NetworkSettings()), TestScope())
        val settings = ToolSettings(
            web = WebServiceSettings(
                provider = SearchProvider.YOU,
                baseUrl = server.url("/").toString(),
                apiKey = "shared-key",
            ),
        )
        val stored = settings.copy()

        val fetcher = PageFetcher(clients, jinaReaderUrl = server.url("/r/").toString() + "{url}")
        val extract = runCatching { fetcher.fetch("https://hit.example".toHttpUrl(), settings) }

        assertTrue(extract.isFailure)
        assertEquals(stored, settings)
    }

    @Test
    fun `an extra header is sent with the key filled in and blank header names are dropped`() {
        val custom = CustomSearch(
            url = "https://x.example",
            method = SearchMethod.GET,
            apiKey = "k",
            headers = listOf(HeaderEntry("Authorization", "Bearer {key}"), HeaderEntry(" ", "ignored")),
        )

        val request = CustomSearchApi.request(custom, "q", 1)

        assertEquals("Bearer k", request.header("Authorization"))
    }

    @Test
    fun `the keenable preset needs no key and sends its title header and result limit`() {
        val keenable = SearchPresets.KEENABLE.template
        assertTrue(keenable.isComplete)

        val request = CustomSearchApi.request(keenable, "say \"hi\"", 4)

        assertEquals("POST", request.method)
        assertEquals("https://api.keenable.ai/v1/search/public", request.url.toString())
        assertEquals("Aria", request.header("X-Keenable-Title"))
        val body = Json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).jsonObject
        assertEquals("say \"hi\"", body.getValue("query").jsonPrimitive.content)
        assertEquals(4, body.getValue("max_results").jsonPrimitive.content.toInt())
    }

    @Test
    fun `keenable results are read from the snippet and fall back to the description`() {
        val response = Json.parseToJsonElement(
            """{"query": "q", "results": [
                {"title": "One", "url": "https://one.example", "description": "", "snippet": "first snippet"},
                {"title": "Two", "url": "https://two.example", "description": "only a description", "snippet": ""}
            ]}""",
        )

        assertEquals(
            listOf(SearchHit("One", "https://one.example", "first snippet"), SearchHit("Two", "https://two.example", "only a description")),
            CustomSearchApi.hits(response, SearchPresets.KEENABLE.template),
        )
    }
}
