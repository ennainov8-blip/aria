package id.ai.aria.tools.web

import id.ai.aria.data.settings.NetworkSettings
import id.ai.aria.data.settings.SearchProvider
import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.data.settings.WebServiceSettings
import id.ai.aria.net.HttpClientProvider
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PageFetcherTest {
    private val server = MockWebServer()
    private lateinit var fetcher: PageFetcher
    private val page = "https://example.com/post?id=1".toHttpUrl()

    @Before
    fun setUp() {
        server.start()
        fetcher = PageFetcher(
            HttpClientProvider(flowOf(NetworkSettings()), TestScope()),
            jinaReaderUrl = server.url("/r/").toString() + "{url}",
        )
    }

    @After
    fun tearDown() = server.close()

    private fun respond(body: String, code: Int = 200) =
        server.enqueue(MockResponse.Builder().code(code).body(body).build())

    private fun settings(
        provider: SearchProvider,
        apiKey: String = "extract-key",
        jinaApiKey: String = "",
    ) = ToolSettings(
        web = WebServiceSettings(
            provider = provider,
            baseUrl = server.url("/").toString(),
            apiKey = apiKey,
            jinaApiKey = jinaApiKey,
        ),
    )

    @Test
    fun `you extract posts the url with the key header and reads full page markdown`() = runTest {
        respond("""{"contents": {"full_page": {"markdown": "# Post\n\nHello from You"}}}""")

        val result = fetcher.fetch(page, settings(SearchProvider.YOU))

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/extract", request.url.encodedPath)
        assertEquals("extract-key", request.headers["X-API-Key"])
        val body = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
        assertEquals(page.toString(), body.getValue("url").jsonPrimitive.content)
        assertEquals(FetchedPage(null, "# Post\n\nHello from You"), result)
    }

    @Test
    fun `exa extract posts urls with text and reads the first result text`() = runTest {
        respond(
            """{"results": [{"title": "Post", "url": "$page", "text": "Hello from Exa"}],
                "statuses": [{"id": "$page", "status": "success"}]}""",
        )

        val result = fetcher.fetch(page, settings(SearchProvider.EXA))

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/contents", request.url.encodedPath)
        assertEquals("extract-key", request.headers["x-api-key"])
        val body = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
        assertEquals(page.toString(), body.getValue("urls").jsonArray[0].jsonPrimitive.content)
        assertTrue(body.getValue("text").jsonPrimitive.content.toBoolean())
        assertEquals("Hello from Exa", result.text)
    }

    @Test
    fun `tavily extract posts urls as markdown with bearer and reads raw content`() = runTest {
        respond("""{"results": [{"url": "$page", "raw_content": "Hello from Tavily"}], "failed_results": []}""")

        val result = fetcher.fetch(page, settings(SearchProvider.TAVILY))

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/extract", request.url.encodedPath)
        assertEquals("Bearer extract-key", request.headers["Authorization"])
        val body = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
        assertEquals(page.toString(), body.getValue("urls").jsonArray[0].jsonPrimitive.content)
        assertEquals("markdown", body.getValue("format").jsonPrimitive.content)
        assertEquals("Hello from Tavily", result.text)
    }

    @Test
    fun `extract refused with 403 falls back to jina`() = runTest {
        respond("key is search-only", code = 403)
        respond("# Post\n\nHello from Jina")

        val result = fetcher.fetch(page, settings(SearchProvider.YOU))

        assertEquals("/v1/extract", server.takeRequest().url.encodedPath)
        assertEquals("/r/$page", server.takeRequest().target)
        assertEquals(FetchedPage(null, "# Post\n\nHello from Jina"), result)
    }

    @Test
    fun `empty extract contents fall back to jina`() = runTest {
        respond("""{"contents": {"full_page": {"markdown": null}}}""")
        respond("Hello from Jina")

        val result = fetcher.fetch(page, settings(SearchProvider.YOU))

        server.takeRequest()
        assertEquals("/r/$page", server.takeRequest().target)
        assertEquals("Hello from Jina", result.text)
    }

    @Test
    fun `exa error status falls back to jina even when text is present`() = runTest {
        respond(
            """{"results": [{"url": "$page", "text": "partial"}],
                "statuses": [{"id": "$page", "status": "error", "error": {"tag": "CRAWL_NOT_FOUND"}}]}""",
        )
        respond("Hello from Jina")

        val result = fetcher.fetch(page, settings(SearchProvider.EXA))

        server.takeRequest()
        assertEquals("/r/$page", server.takeRequest().target)
        assertEquals("Hello from Jina", result.text)
    }

    @Test
    fun `tavily failed result falls back to jina`() = runTest {
        respond("""{"results": [], "failed_results": [{"url": "$page", "error": "could not extract"}]}""")
        respond("Hello from Jina")

        val result = fetcher.fetch(page, settings(SearchProvider.TAVILY))

        server.takeRequest()
        assertEquals("/r/$page", server.takeRequest().target)
        assertEquals("Hello from Jina", result.text)
    }

    @Test
    fun `provider without extract goes straight to jina without auth when jina key is blank`() = runTest {
        respond("Hello from Jina")

        val result = fetcher.fetch(page, settings(SearchProvider.BRAVE))

        val request = server.takeRequest()
        assertEquals("/r/$page", request.target)
        assertNull(request.headers["Authorization"])
        assertEquals(1, server.requestCount)
        assertEquals("Hello from Jina", result.text)
    }

    @Test
    fun `extract provider without a key goes straight to jina`() = runTest {
        respond("Hello from Jina")

        fetcher.fetch(page, settings(SearchProvider.YOU, apiKey = " "))

        assertEquals("/r/$page", server.takeRequest().target)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `jina key is sent as bearer`() = runTest {
        respond("Hello from Jina")

        fetcher.fetch(page, settings(SearchProvider.HTML, apiKey = "", jinaApiKey = " jina-key "))

        assertEquals("Bearer jina-key", server.takeRequest().headers["Authorization"])
    }

    @Test
    fun `html from jina is converted to text with the title`() = runTest {
        respond("<!DOCTYPE html><html><head><title>Hi</title></head><body><p>One</p><p>Two</p></body></html>")

        val result = fetcher.fetch(page, settings(SearchProvider.BRAVE))

        assertEquals("Hi", result.title)
        assertEquals("One\nTwo", result.text)
    }

    @Test
    fun `both extract and jina failing names both routes without leaking keys`() = runTest {
        respond("forbidden", code = 403)
        respond("reader down", code = 500)

        val outcome = runCatching {
            fetcher.fetch(page, settings(SearchProvider.YOU, jinaApiKey = "jina-key"))
        }

        val message = outcome.exceptionOrNull()?.message.orEmpty()
        assertTrue(message, outcome.isFailure)
        assertTrue(message, "extract" in message && "403" in message)
        assertTrue(message, "Jina" in message && "500" in message)
        assertFalse(message, "extract-key" in message)
        assertFalse(message, "jina-key" in message)
    }
}
