package id.ai.aria.tools.web

import id.ai.aria.data.settings.CustomSearch
import id.ai.aria.data.settings.FetchBackend
import id.ai.aria.data.settings.FetchSettings
import id.ai.aria.data.settings.NetworkSettings
import id.ai.aria.data.settings.SearchBackend
import id.ai.aria.data.settings.SearchSettings
import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.net.HttpClientProvider
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class PageFetcherTest {
    private val server = MockWebServer()
    private lateinit var fetcher: PageFetcher
    private val page = "https://example.com/post?id=1".toHttpUrl()

    @Before
    fun setUp() {
        server.start()
        fetcher = PageFetcher(HttpClientProvider(flowOf(NetworkSettings()), TestScope()))
    }

    @After
    fun tearDown() = server.close()

    private fun respond(body: String) = server.enqueue(MockResponse.Builder().body(body).build())

    @Test
    fun `custom reader gets the page address in place of the placeholder with the key as bearer`() = runTest {
        respond("# Post\n\nHello")
        val settings = FetchSettings(FetchBackend.CUSTOM, customUrl = server.url("/read/").toString() + "{url}", customApiKey = " k1 ")

        val result = fetcher.fetch(page, settings)

        val request = server.takeRequest()
        assertEquals("/read/https://example.com/post?id=1", request.target)
        assertEquals("Bearer k1", request.headers["Authorization"])
        assertEquals(FetchedPage(null, "# Post\n\nHello"), result)
    }

    @Test
    fun `reader without placeholder gets the address appended and no auth when key is blank`() = runTest {
        respond("text")
        fetcher.fetch(page, FetchSettings(FetchBackend.CUSTOM, customUrl = server.url("/r/").toString()))

        val request = server.takeRequest()
        assertEquals("/r/https://example.com/post?id=1", request.target)
        assertNull(request.headers["Authorization"])
    }

    @Test
    fun `a custom provider shared with search lends its key to the reader when the reader key is blank`() = runTest {
        respond("# Post\n\nHello")
        val settings = ToolSettings(
            search = SearchSettings(
                backend = SearchBackend.CUSTOM,
                custom = CustomSearch(url = server.url("/search").toString(), apiKey = "shared-key"),
            ),
            fetch = FetchSettings(FetchBackend.CUSTOM, customUrl = server.url("/read/").toString() + "{url}"),
        )

        val result = fetcher.fetch(page, settings)

        assertEquals("Bearer shared-key", server.takeRequest().headers["Authorization"])
        assertEquals(FetchedPage(null, "# Post\n\nHello"), result)
    }

    @Test
    fun `separate custom keys keep working exactly as before`() = runTest {
        respond("text")
        val settings = ToolSettings(
            search = SearchSettings(
                backend = SearchBackend.CUSTOM,
                custom = CustomSearch(url = server.url("/search").toString(), apiKey = "search-key"),
            ),
            fetch = FetchSettings(
                FetchBackend.CUSTOM,
                customUrl = server.url("/read/").toString() + "{url}",
                customApiKey = "reader-key",
            ),
        )

        fetcher.fetch(page, settings)

        assertEquals("Bearer reader-key", server.takeRequest().headers["Authorization"])
    }

    @Test
    fun `a custom search key is not lent to a reader on a different origin`() = runTest {
        respond("text")
        val settings = ToolSettings(
            search = SearchSettings(
                backend = SearchBackend.CUSTOM,
                custom = CustomSearch(url = "https://search.example.com/search", apiKey = "search-key"),
            ),
            fetch = FetchSettings(FetchBackend.CUSTOM, customUrl = server.url("/read/").toString() + "{url}"),
        )

        fetcher.fetch(page, settings)

        assertNull(server.takeRequest().headers["Authorization"])
    }

    @Test
    fun `a non-custom search key is not lent to the reader`() = runTest {
        respond("text")
        val settings = ToolSettings(
            search = SearchSettings(backend = SearchBackend.BRAVE_API, apiKey = "brave-key"),
            fetch = FetchSettings(FetchBackend.CUSTOM, customUrl = server.url("/read/").toString() + "{url}"),
        )

        fetcher.fetch(page, settings)

        assertNull(server.takeRequest().headers["Authorization"])
    }

    @Test
    fun `a placeholder in the reader host or port does not borrow the search key`() {
        for ((searchUrl, readerUrl) in listOf(
            "https://x.example.com/search" to "https://{query}.example.com/read/{url}",
            "https://x.example.com:143/search" to "https://x.example.com:{count}43/read/{url}",
        )) {
            val settings = ToolSettings(
                search = SearchSettings(
                    backend = SearchBackend.CUSTOM,
                    custom = CustomSearch(url = searchUrl, apiKey = "search-key"),
                ),
                fetch = FetchSettings(FetchBackend.CUSTOM, customUrl = readerUrl),
            )

            assertEquals(readerUrl, "", UnifiedWebProvider.fetchSettings(settings).customApiKey)
        }
    }

    @Test
    fun `a different scheme or port does not borrow the search key`() = runTest {
        val host = server.url("/").host
        val port = server.url("/").port
        for (searchUrl in listOf("https://$host:$port/search", "http://$host:${port + 1}/search")) {
            respond("text")
            val settings = ToolSettings(
                search = SearchSettings(
                    backend = SearchBackend.CUSTOM,
                    custom = CustomSearch(url = searchUrl, apiKey = "search-key"),
                ),
                fetch = FetchSettings(FetchBackend.CUSTOM, customUrl = server.url("/read/").toString() + "{url}"),
            )

            fetcher.fetch(page, settings)

            assertNull(searchUrl, server.takeRequest().headers["Authorization"])
        }
    }

    @Test
    fun `html answers are converted to text with the title`() = runTest {
        respond("<!DOCTYPE html><html><head><title>Hi</title></head><body><p>One</p><p>Two</p></body></html>")
        val result = fetcher.fetch(page, FetchSettings(FetchBackend.CUSTOM, customUrl = server.url("/").toString()))

        assertEquals("Hi", result.title)
        assertEquals("One\nTwo", result.text)
    }
}
