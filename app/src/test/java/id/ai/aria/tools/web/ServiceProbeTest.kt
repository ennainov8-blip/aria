package id.ai.aria.tools.web

import id.ai.aria.data.settings.NetworkSettings
import id.ai.aria.data.settings.SearchProvider
import id.ai.aria.data.settings.WeatherSettings
import id.ai.aria.data.settings.WebServiceSettings
import id.ai.aria.net.HttpClientProvider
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ServiceProbeTest {
    private val server = MockWebServer()

    @Before
    fun setUp() = server.start()

    @After
    fun tearDown() = server.close()

    private fun probe() = ServiceProbe(HttpClientProvider(flowOf(NetworkSettings()), TestScope()))

    private fun web(provider: SearchProvider, apiKey: String = "secret") =
        WebServiceSettings(provider = provider, baseUrl = server.url("/").toString(), apiKey = apiKey)

    private fun enqueue(body: String, code: Int = 200) {
        server.enqueue(MockResponse.Builder().code(code).body(body).build())
    }

    @Test
    fun `search probe runs one sample search with the draft and summarizes the hits`() = runTest {
        enqueue(
            """{"results": [
                {"title": "First hit", "url": "https://one.example", "highlights": ["a"]},
                {"title": "Second hit", "url": "https://two.example", "highlights": ["b"]}
            ]}""",
        )

        val result = probe().probeSearch(web(SearchProvider.EXA))

        assertTrue(result is ProbeResult.Ok)
        val summary = (result as ProbeResult.Ok).summary
        assertTrue(summary, summary.contains("2"))
        assertTrue(summary, summary.contains("First hit"))
        assertFalse(summary, summary.contains("secret"))
        val recorded = server.takeRequest()
        assertEquals("secret", recorded.headers["x-api-key"])
        val body = Json.parseToJsonElement(recorded.body!!.utf8()).jsonObject
        assertEquals(3, body.getValue("numResults").jsonPrimitive.content.toInt())
        assertTrue(body.getValue("query").jsonPrimitive.content.isNotBlank())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `search probe http failure names the status and never the key`() = runTest {
        // The provider echoes the rejected key back; the failure message must not repeat it.
        enqueue("""{"error": "invalid api key: secret"}""", code = 401)

        val result = probe().probeSearch(web(SearchProvider.EXA))

        assertTrue(result is ProbeResult.Failed)
        val message = (result as ProbeResult.Failed).message
        assertTrue(message, message.contains("401"))
        assertFalse(message, message.contains("secret"))
    }

    @Test
    fun `search probe without a needed key fails without any network call`() = runTest {
        val result = probe().probeSearch(web(SearchProvider.EXA, apiKey = " "))

        assertTrue(result is ProbeResult.Failed)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `search probe with no results fails instead of reporting ok`() = runTest {
        enqueue("""{"results": []}""")

        val result = probe().probeSearch(web(SearchProvider.TAVILY))

        assertTrue(result is ProbeResult.Failed)
        assertFalse((result as ProbeResult.Failed).message.contains("secret"))
    }

    @Test
    fun `weather probe geocodes the sample city and summarizes place and temperature`() = runTest {
        enqueue("""{"results": [{"name": "Jakarta", "latitude": -6.2, "longitude": 106.8, "country": "Indonesia"}]}""")
        enqueue("""{"current": {"temperature_2m": 31.4, "weather_code": 1}}""")
        val weather = WeatherSettings(
            forecastUrl = server.url("/forecast").toString(),
            geocodingUrl = server.url("/search").toString(),
        )

        val result = probe().probeWeather(weather)

        assertTrue(result is ProbeResult.Ok)
        val summary = (result as ProbeResult.Ok).summary
        assertTrue(summary, summary.contains("Jakarta"))
        assertTrue(summary, summary.contains("31°C"))
        val geocode = server.takeRequest()
        assertEquals("/search", geocode.url.encodedPath)
        assertEquals("Jakarta", geocode.url.queryParameter("name"))
        val forecast = server.takeRequest()
        assertEquals("/forecast", forecast.url.encodedPath)
        assertEquals("-6.2", forecast.url.queryParameter("latitude"))
        assertEquals("106.8", forecast.url.queryParameter("longitude"))
    }

    @Test
    fun `weather probe fails when geocoding finds no place and never asks the forecast`() = runTest {
        enqueue("""{}""")
        val weather = WeatherSettings(
            forecastUrl = server.url("/forecast").toString(),
            geocodingUrl = server.url("/search").toString(),
        )

        val result = probe().probeWeather(weather)

        assertTrue(result is ProbeResult.Failed)
        assertEquals(1, server.requestCount)
    }
}
