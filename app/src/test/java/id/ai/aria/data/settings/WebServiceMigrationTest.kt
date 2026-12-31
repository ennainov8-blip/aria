package id.ai.aria.data.settings

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebServiceMigrationTest {
    private fun customSearch(url: String, apiKey: String = "") = SearchSettings(
        backend = SearchBackend.CUSTOM,
        custom = CustomSearch(url = url, apiKey = apiKey),
    )

    @Test
    fun `custom you endpoint migrates to you provider with its key and default base url`() {
        val migrated = ToolSettings(
            search = customSearch("https://ydc-index.io/v1/search", apiKey = "you-key"),
        ).migrated()

        assertEquals(SearchProvider.YOU, migrated.web.provider)
        assertEquals("you-key", migrated.web.apiKey)
        assertEquals("", migrated.web.baseUrl)
        assertEquals("https://ydc-index.io", migrated.web.effectiveBaseUrl)
        assertTrue(migrated.webServiceMigrated)
    }

    @Test
    fun `custom exa endpoint migrates to exa provider`() {
        val migrated = ToolSettings(
            search = customSearch("https://api.exa.ai/search", apiKey = "exa-key"),
        ).migrated()

        assertEquals(SearchProvider.EXA, migrated.web.provider)
        assertEquals("exa-key", migrated.web.apiKey)
        assertEquals("", migrated.web.baseUrl)
        assertEquals("https://api.exa.ai", migrated.web.effectiveBaseUrl)
    }

    @Test
    fun `custom tavily endpoint migrates to tavily provider`() {
        val migrated = ToolSettings(
            search = customSearch("https://api.tavily.com/search", apiKey = "tavily-key"),
        ).migrated()

        assertEquals(SearchProvider.TAVILY, migrated.web.provider)
        assertEquals("tavily-key", migrated.web.apiKey)
        assertEquals("", migrated.web.baseUrl)
        assertEquals("https://api.tavily.com", migrated.web.effectiveBaseUrl)
    }

    @Test
    fun `custom endpoint on an unknown host falls back to html without the key`() {
        for (url in listOf("https://api.keenable.ai/v1/search", "https://search.example.com/api")) {
            val migrated = ToolSettings(search = customSearch(url, apiKey = "some-key")).migrated()

            assertEquals(url, SearchProvider.HTML, migrated.web.provider)
            assertEquals(url, "", migrated.web.apiKey)
            assertEquals(url, "", migrated.web.baseUrl)
        }
    }

    @Test
    fun `placeholder in the authority refuses provider recognition`() {
        val migrated = ToolSettings(
            search = customSearch("https://{key}.ydc-index.io/v1/search", apiKey = "you-key"),
        ).migrated()

        assertEquals(SearchProvider.HTML, migrated.web.provider)
        assertEquals("", migrated.web.apiKey)

        val placeholderScheme = ToolSettings(
            search = customSearch("{scheme}://ydc-index.io/v1/search", apiKey = "you-key"),
        ).migrated()
        assertEquals(SearchProvider.HTML, placeholderScheme.web.provider)
        assertEquals("", placeholderScheme.web.apiKey)
    }

    @Test
    fun `brave backend migrates to brave provider with the search api key`() {
        val migrated = ToolSettings(
            search = SearchSettings(backend = SearchBackend.BRAVE_API, apiKey = "brave-key"),
        ).migrated()

        assertEquals(SearchProvider.BRAVE, migrated.web.provider)
        assertEquals("brave-key", migrated.web.apiKey)
        assertEquals("", migrated.web.baseUrl)
        assertEquals("https://api.search.brave.com/res/v1", migrated.web.effectiveBaseUrl)
    }

    @Test
    fun `searxng backend migrates to searxng provider keeping its url as base url`() {
        val migrated = ToolSettings(
            search = SearchSettings(backend = SearchBackend.SEARXNG, searxngUrl = "https://searx.example.com"),
        ).migrated()

        assertEquals(SearchProvider.SEARXNG, migrated.web.provider)
        assertEquals("https://searx.example.com", migrated.web.baseUrl)
        assertEquals("https://searx.example.com", migrated.web.effectiveBaseUrl)
        assertEquals("", migrated.web.apiKey)
    }

    @Test
    fun `html scrape backend migrates to html provider`() {
        val migrated = ToolSettings(search = SearchSettings(backend = SearchBackend.HTML_SCRAPE)).migrated()

        assertEquals(SearchProvider.HTML, migrated.web.provider)
        assertEquals("", migrated.web.baseUrl)
        assertEquals("", migrated.web.apiKey)
    }

    @Test
    fun `jina key carries over whatever the fetch backend`() {
        for (backend in FetchBackend.entries) {
            val migrated = ToolSettings(
                fetch = FetchSettings(backend = backend, jinaApiKey = "jina-key"),
            ).migrated()

            assertEquals(backend.name, "jina-key", migrated.web.jinaApiKey)
        }
    }

    @Test
    fun `key stored only on the fetch side is taken when the custom origins match`() {
        val migrated = ToolSettings(
            search = customSearch("https://ydc-index.io/v1/search"),
            fetch = FetchSettings(
                backend = FetchBackend.CUSTOM,
                customUrl = "https://ydc-index.io/v1/contents?url={url}",
                customApiKey = "fetch-side-key",
            ),
        ).migrated()

        assertEquals(SearchProvider.YOU, migrated.web.provider)
        assertEquals("fetch-side-key", migrated.web.apiKey)
    }

    @Test
    fun `key stored only on the fetch side is not lent to a different origin`() {
        val migrated = ToolSettings(
            search = customSearch("https://ydc-index.io/v1/search"),
            fetch = FetchSettings(
                backend = FetchBackend.CUSTOM,
                customUrl = "https://api.exa.ai/contents?url={url}",
                customApiKey = "exa-key",
            ),
        ).migrated()

        assertEquals(SearchProvider.YOU, migrated.web.provider)
        assertEquals("", migrated.web.apiKey)
    }

    @Test
    fun `already migrated settings are not migrated again when legacy fields change`() {
        val migrated = ToolSettings(
            search = customSearch("https://ydc-index.io/v1/search", apiKey = "you-key"),
            web = WebServiceSettings(provider = SearchProvider.EXA, apiKey = "exa-key"),
            webServiceMigrated = true,
        ).migrated()

        assertEquals(SearchProvider.EXA, migrated.web.provider)
        assertEquals("exa-key", migrated.web.apiKey)
        assertTrue(migrated.webServiceMigrated)
    }

    @Test
    fun `fresh install is already migrated with the html provider`() {
        val fresh = freshToolSettings()

        assertTrue(fresh.webServiceMigrated)
        assertEquals(SearchProvider.HTML, fresh.web.provider)
        assertEquals(fresh.web, fresh.migrated().web)
    }

    @Test
    fun `migration leaves the legacy search and fetch fields untouched`() {
        val search = customSearch("https://ydc-index.io/v1/search", apiKey = "you-key")
        val fetch = FetchSettings(
            backend = FetchBackend.CUSTOM,
            jinaApiKey = "jina-key",
            customUrl = "https://ydc-index.io/v1/contents?url={url}",
            customApiKey = "fetch-side-key",
        )

        val migrated = ToolSettings(search = search, fetch = fetch).migrated()

        assertEquals(search, migrated.search)
        assertEquals(fetch, migrated.fetch)
    }

    @Test
    fun `stored settings without the web fields decode and migrate once`() {
        val json = Json { ignoreUnknownKeys = true }
        val stored = """{"search":{"backend":"BRAVE_API","apiKey":"brave-key"},"fetch":{"jinaApiKey":"jina-key"}}"""

        val migrated = json.decodeFromString(ToolSettings.serializer(), stored).migrated()

        assertEquals(SearchProvider.BRAVE, migrated.web.provider)
        assertEquals("brave-key", migrated.web.apiKey)
        assertEquals("jina-key", migrated.web.jinaApiKey)
        assertTrue(migrated.webServiceMigrated)
    }

    @Test
    fun `provider defaults and capabilities`() {
        assertEquals("https://ydc-index.io", SearchProvider.YOU.defaultBaseUrl)
        assertEquals("https://api.exa.ai", SearchProvider.EXA.defaultBaseUrl)
        assertEquals("https://api.tavily.com", SearchProvider.TAVILY.defaultBaseUrl)
        assertEquals("https://api.search.brave.com/res/v1", SearchProvider.BRAVE.defaultBaseUrl)
        assertEquals("", SearchProvider.SEARXNG.defaultBaseUrl)
        assertEquals("", SearchProvider.HTML.defaultBaseUrl)

        for (provider in listOf(SearchProvider.YOU, SearchProvider.EXA, SearchProvider.TAVILY, SearchProvider.BRAVE)) {
            assertTrue(provider.name, WebServiceSettings(provider = provider).needsKey)
        }
        for (provider in listOf(SearchProvider.SEARXNG, SearchProvider.HTML)) {
            assertFalse(provider.name, WebServiceSettings(provider = provider).needsKey)
        }
        for (provider in listOf(SearchProvider.YOU, SearchProvider.EXA, SearchProvider.TAVILY)) {
            assertTrue(provider.name, WebServiceSettings(provider = provider).supportsExtract)
        }
        for (provider in listOf(SearchProvider.BRAVE, SearchProvider.SEARXNG, SearchProvider.HTML)) {
            assertFalse(provider.name, WebServiceSettings(provider = provider).supportsExtract)
        }
    }

    @Test
    fun `blank stored weather addresses heal to the open meteo defaults on every decode`() {
        val migrated = ToolSettings(
            weather = WeatherSettings(forecastUrl = "", geocodingUrl = "  "),
            modeOffMigrated = true,
            webServiceMigrated = true,
        ).migrated()

        assertEquals(WeatherSettings.DEFAULT_FORECAST_URL, migrated.weather.forecastUrl)
        assertEquals(WeatherSettings.DEFAULT_GEOCODING_URL, migrated.weather.geocodingUrl)
        assertEquals(migrated, migrated.migrated())
    }

    @Test
    fun `custom weather addresses survive migration untouched`() {
        val weather = WeatherSettings(
            forecastUrl = "https://weather.example.com/forecast",
            geocodingUrl = "https://geo.example.com/search",
        )

        val migrated = ToolSettings(weather = weather).migrated()

        assertEquals(weather, migrated.weather)
    }

    @Test
    fun `stored base url carrying the endpoint path heals on every decode`() {
        val cases = mapOf(
            SearchProvider.YOU to ("https://ydc-index.io/v1/search" to "https://ydc-index.io"),
            SearchProvider.EXA to ("https://api.exa.ai/search" to "https://api.exa.ai"),
            SearchProvider.TAVILY to ("https://api.tavily.com/search/" to "https://api.tavily.com"),
            SearchProvider.BRAVE to ("https://api.search.brave.com/res/v1/web/search" to "https://api.search.brave.com/res/v1"),
            SearchProvider.SEARXNG to ("https://searx.example.com/search" to "https://searx.example.com"),
        )
        for ((provider, urls) in cases) {
            val migrated = ToolSettings(
                web = WebServiceSettings(provider = provider, baseUrl = urls.first),
                webServiceMigrated = true,
            ).migrated()

            assertEquals(provider.name, urls.second, migrated.web.baseUrl)
            assertEquals(provider.name, migrated, migrated.migrated())
        }
    }

    @Test
    fun `legacy searxng address carrying the search endpoint migrates trimmed`() {
        val migrated = ToolSettings(
            search = SearchSettings(backend = SearchBackend.SEARXNG, searxngUrl = "https://searx.example.com/searxng/search"),
        ).migrated()

        assertEquals("https://searx.example.com/searxng", migrated.web.baseUrl)
    }

    @Test
    fun `legitimate base url paths survive healing untouched`() {
        val cases = mapOf(
            SearchProvider.YOU to "https://proxy.example.com/you",
            SearchProvider.EXA to "https://proxy.example.com/exa",
            SearchProvider.TAVILY to "https://proxy.example.com/tavily",
            SearchProvider.BRAVE to "https://api.search.brave.com/res/v1",
            SearchProvider.SEARXNG to "https://example.com/searxng",
        )
        for ((provider, url) in cases) {
            val migrated = ToolSettings(
                web = WebServiceSettings(provider = provider, baseUrl = url),
                webServiceMigrated = true,
            ).migrated()

            assertEquals(provider.name, url, migrated.web.baseUrl)
        }
    }

    @Test
    fun `effective base url prefers a filled base url over the provider default`() {
        val settings = WebServiceSettings(provider = SearchProvider.EXA, baseUrl = "https://proxy.example.com/exa")

        assertEquals("https://proxy.example.com/exa", settings.effectiveBaseUrl)
        assertEquals(
            "https://api.exa.ai",
            WebServiceSettings(provider = SearchProvider.EXA, baseUrl = "  ").effectiveBaseUrl,
        )
    }
}
