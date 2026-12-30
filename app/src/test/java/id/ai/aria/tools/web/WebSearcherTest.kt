package id.ai.aria.tools.web

import id.ai.aria.data.settings.NetworkSettings
import id.ai.aria.data.settings.SearchProvider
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

class WebSearcherTest {
    private val server = MockWebServer()

    @Before
    fun setUp() = server.start()

    @After
    fun tearDown() = server.close()

    private fun searcher(locale: Locale = Locale.US) =
        WebSearcher(HttpClientProvider(flowOf(NetworkSettings()), TestScope())) { locale }

    private fun settings(web: WebServiceSettings) = ToolSettings(web = web)

    private fun web(provider: SearchProvider, apiKey: String = "secret") =
        WebServiceSettings(provider = provider, baseUrl = server.url("/").toString(), apiKey = apiKey)

    private fun enqueue(body: String) {
        server.enqueue(MockResponse.Builder().body(body).build())
    }

    @Test
    fun `you posts to v1 search with the key header and reads results web`() = runTest {
        enqueue(
            """{"results": {"web": [
                {"title": "One", "url": "https://one.example", "description": "first hit"},
                {"title": "Two", "url": "https://two.example", "snippets": ["alpha part", "beta part"]},
                {"title": "Dupe", "url": "https://one.example", "description": "same link again"}
            ]}}""",
        )

        val hits = searcher().search("say \"hi\"", 5, settings(web(SearchProvider.YOU)))

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/v1/search", recorded.url.encodedPath)
        assertEquals("secret", recorded.headers["X-API-Key"])
        val body = Json.parseToJsonElement(recorded.body!!.utf8()).jsonObject
        assertEquals("say \"hi\"", body.getValue("query").jsonPrimitive.content)
        assertEquals(5, body.getValue("count").jsonPrimitive.content.toInt())
        assertEquals(
            listOf(
                SearchHit("One", "https://one.example", "first hit"),
                SearchHit("Two", "https://two.example", "alpha part … beta part"),
            ),
            hits,
        )
    }

    @Test
    fun `exa posts query numResults type and highlights and joins highlights`() = runTest {
        enqueue(
            """{"results": [
                {"title": "One", "url": "https://one.example", "highlights": ["first part", "second part"]},
                {"title": "Two", "url": "https://two.example", "text": "<b>Full</b> text"},
                {"title": "No link"}
            ]}""",
        )

        val hits = searcher().search("exa query", 3, settings(web(SearchProvider.EXA)))

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/search", recorded.url.encodedPath)
        assertEquals("secret", recorded.headers["x-api-key"])
        val body = Json.parseToJsonElement(recorded.body!!.utf8()).jsonObject
        assertEquals("exa query", body.getValue("query").jsonPrimitive.content)
        assertEquals(3, body.getValue("numResults").jsonPrimitive.content.toInt())
        assertEquals("auto", body.getValue("type").jsonPrimitive.content)
        assertEquals(true, body.getValue("contents").jsonObject.getValue("highlights").jsonPrimitive.content.toBoolean())
        assertEquals(
            listOf(
                SearchHit("One", "https://one.example", "first part … second part"),
                SearchHit("Two", "https://two.example", "Full text"),
            ),
            hits,
        )
    }

    @Test
    fun `tavily posts max results and basic depth with a bearer key`() = runTest {
        enqueue("""{"results": [{"title": "One", "url": "https://one.example", "content": "the content"}]}""")

        val hits = searcher().search("tavily query", 4, settings(web(SearchProvider.TAVILY)))

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/search", recorded.url.encodedPath)
        assertEquals("Bearer secret", recorded.headers["Authorization"])
        val body = Json.parseToJsonElement(recorded.body!!.utf8()).jsonObject
        assertEquals("tavily query", body.getValue("query").jsonPrimitive.content)
        assertEquals(4, body.getValue("max_results").jsonPrimitive.content.toInt())
        assertEquals("basic", body.getValue("search_depth").jsonPrimitive.content)
        assertEquals(listOf(SearchHit("One", "https://one.example", "the content")), hits)
    }

    @Test
    fun `brave gets web search with count no decorations and the language`() = runTest {
        enqueue("""{"web": {"results": [{"title": "One", "url": "https://one.example", "description": "brave hit"}]}}""")

        val hits = searcher(Locale.GERMAN).search("brave query", 6, settings(web(SearchProvider.BRAVE)))

        val recorded = server.takeRequest()
        assertEquals("GET", recorded.method)
        assertEquals("/web/search", recorded.url.encodedPath)
        assertEquals("brave query", recorded.url.queryParameter("q"))
        assertEquals("6", recorded.url.queryParameter("count"))
        assertEquals("false", recorded.url.queryParameter("text_decorations"))
        assertEquals("de", recorded.url.queryParameter("search_lang"))
        assertEquals("secret", recorded.headers["X-Subscription-Token"])
        assertEquals(listOf(SearchHit("One", "https://one.example", "brave hit")), hits)
    }

    @Test
    fun `searxng gets json results with the language and cuts to count on the client`() = runTest {
        enqueue(
            """{"results": [
                {"title": "One", "url": "https://one.example", "content": "first"},
                {"title": "Two", "url": "https://two.example", "content": "second"},
                {"title": "Three", "url": "https://three.example", "content": "third"}
            ]}""",
        )

        val hits = searcher(Locale.forLanguageTag("id-ID")).search("searx query", 2, settings(web(SearchProvider.SEARXNG, apiKey = "")))

        val recorded = server.takeRequest()
        assertEquals("GET", recorded.method)
        assertEquals("/search", recorded.url.encodedPath)
        assertEquals("searx query", recorded.url.queryParameter("q"))
        assertEquals("json", recorded.url.queryParameter("format"))
        assertEquals("id-ID", recorded.url.queryParameter("language"))
        assertNull(recorded.headers["Authorization"])
        assertEquals(
            listOf(SearchHit("One", "https://one.example", "first"), SearchHit("Two", "https://two.example", "second")),
            hits,
        )
    }

    @Test
    fun `a searxng 403 names the possibly disabled json format`() = runTest {
        server.enqueue(MockResponse.Builder().code(403).body("Forbidden").build())

        val failure = runCatching {
            searcher().search("query", 3, settings(web(SearchProvider.SEARXNG, apiKey = "")))
        }.exceptionOrNull()

        assertTrue(failure?.message.orEmpty().contains("format=json"))
    }

    @Test
    fun `a provider error never echoes the response body or the key`() = runTest {
        server.enqueue(MockResponse.Builder().code(401).body("""{"error":"bad key secret"}""").build())

        val failure = runCatching {
            searcher().search("query", 3, settings(web(SearchProvider.EXA)))
        }.exceptionOrNull()

        assertTrue(failure is ToolArgumentException)
        assertTrue(failure?.message.orEmpty().contains("401"))
        assertTrue(failure?.message.orEmpty().contains("Layanan"))
        assertFalse(failure?.message.orEmpty().contains("secret"))
    }

    @Test
    fun `a provider that needs a key refuses without one and never calls the network`() = runTest {
        for (provider in listOf(SearchProvider.YOU, SearchProvider.EXA, SearchProvider.TAVILY, SearchProvider.BRAVE)) {
            val failure = runCatching {
                searcher().search("query", 3, settings(web(provider, apiKey = " ")))
            }.exceptionOrNull()

            assertTrue("$provider: $failure", failure is ToolArgumentException)
            assertTrue("$provider: ${failure?.message}", failure?.message.orEmpty().contains("Layanan"))
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `searxng without an address refuses and never calls the network`() = runTest {
        val failure = runCatching {
            searcher().search("query", 3, settings(WebServiceSettings(provider = SearchProvider.SEARXNG)))
        }.exceptionOrNull()

        assertTrue(failure is ToolArgumentException)
        assertTrue(failure?.message.orEmpty().contains("Layanan"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `an invalid base address names the layanan menu and never echoes the key`() = runTest {
        val failure = runCatching {
            searcher().search(
                "query",
                3,
                settings(WebServiceSettings(provider = SearchProvider.EXA, baseUrl = "not a url", apiKey = "secret")),
            )
        }.exceptionOrNull()

        assertTrue(failure is ToolArgumentException)
        assertTrue(failure?.message.orEmpty().contains("Layanan"))
        assertFalse(failure?.message.orEmpty().contains("secret"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `explicit null fields fall back instead of reading as the text null`() = runTest {
        enqueue(
            """{"results": {"web": [
                {"title": null, "url": "https://one.example", "description": null, "snippets": [null, "real snippet"]},
                {"title": "Two", "url": "https://two.example", "description": null, "snippets": null}
            ]}}""",
        )
        enqueue(
            """{"results": [
                {"title": null, "url": "https://exa.example", "highlights": [null], "text": "fallback text"}
            ]}""",
        )

        val youHits = searcher().search("query", 5, settings(web(SearchProvider.YOU)))
        val exaHits = searcher().search("query", 5, settings(web(SearchProvider.EXA)))

        assertEquals(
            listOf(
                SearchHit("https://one.example", "https://one.example", "real snippet"),
                SearchHit("Two", "https://two.example", ""),
            ),
            youHits,
        )
        assertEquals(listOf(SearchHit("https://exa.example", "https://exa.example", "fallback text")), exaHits)
    }

    @Test
    fun `snippets are cut to 600 characters`() = runTest {
        enqueue("""{"results": [{"title": "One", "url": "https://one.example", "content": "${"x".repeat(700)}"}]}""")

        val hits = searcher().search("query", 3, settings(web(SearchProvider.TAVILY)))

        assertEquals(600, hits.single().snippet.length)
    }

    @Test
    fun `the request builder uses the provider default base and joins a trailing slash base`() {
        val you = ProviderSearchApi.request(
            WebServiceSettings(provider = SearchProvider.YOU, apiKey = "secret"),
            "query",
            5,
            Locale.US,
        )
        assertEquals("https://ydc-index.io/v1/search", you.url.toString())

        val brave = ProviderSearchApi.request(
            WebServiceSettings(provider = SearchProvider.BRAVE, apiKey = "secret"),
            "query",
            5,
            Locale.forLanguageTag("id-ID"),
        )
        assertEquals("/res/v1/web/search", brave.url.encodedPath)
        assertNull(brave.url.queryParameter("search_lang"))

        val exa = ProviderSearchApi.request(
            WebServiceSettings(provider = SearchProvider.EXA, baseUrl = "https://proxy.example/api/", apiKey = "secret"),
            "query",
            5,
            Locale.US,
        )
        assertEquals("https://proxy.example/api/search", exa.url.toString())
    }
}
