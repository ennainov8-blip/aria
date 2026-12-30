package id.ai.aria.tools.web

import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.data.settings.WeatherSettings
import id.ai.aria.data.settings.WebServiceSettings
import id.ai.aria.net.HttpClientProvider
import id.ai.aria.net.HttpStatusException
import id.ai.aria.tools.weather.WeatherApi
import kotlinx.coroutines.CancellationException
import java.io.IOException
import kotlin.math.roundToInt

/** Outcome of a Layanan menu service test; neither variant ever carries an API key. */
sealed interface ProbeResult {
    data class Ok(val summary: String) : ProbeResult
    data class Failed(val message: String) : ProbeResult
}

/**
 * One sample call against a not-yet-saved draft configuration, for the Tes buttons in the
 * Layanan menu. Search goes through [WebSearcher] and weather through [WeatherApi], so a
 * passing probe means the real tools would work with this draft. Failures are reported,
 * never thrown (cancellation aside), and their messages are scrubbed of the draft key:
 * a provider error body can echo the key it rejected, so HTTP failures name only the
 * status code and any other message has the key blanked out.
 */
class ServiceProbe(httpClients: HttpClientProvider) {
    private val searcher = WebSearcher(httpClients)
    private val weatherApi = WeatherApi(httpClients)

    suspend fun probeSearch(web: WebServiceSettings): ProbeResult {
        if (web.needsKey && web.apiKey.isBlank()) {
            return ProbeResult.Failed("The search API key is not set. Fill it in, then test again")
        }
        return try {
            val hits = searcher.search(SAMPLE_QUERY, SAMPLE_COUNT, ToolSettings(web = web))
            if (hits.isEmpty()) {
                ProbeResult.Failed("The search answered but returned no results; check the provider and address")
            } else {
                ProbeResult.Ok(scrub("${hits.size} results, first: \"${hits.first().title}\"", web.apiKey))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ProbeResult.Failed(scrub(failureMessage(e), web.apiKey))
        }
    }

    suspend fun probeWeather(weather: WeatherSettings): ProbeResult = try {
        val place = weatherApi.geocode(SAMPLE_CITY, weather)
        if (place == null) {
            ProbeResult.Failed("Geocoding found no place for \"$SAMPLE_CITY\"; check the geocoding address")
        } else {
            val temperature = weatherApi.forecast(place, SAMPLE_DAYS, weather).current?.temperature
            if (temperature == null) {
                ProbeResult.Failed("The forecast for ${place.name} carried no current temperature; check the forecast address")
            } else {
                ProbeResult.Ok("${place.name}, ${temperature.roundToInt()}°C")
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ProbeResult.Failed(failureMessage(e))
    }

    private fun failureMessage(e: Exception): String = when (e) {
        // The exception message carries a body excerpt; the status alone is safe to show.
        is HttpStatusException -> "HTTP ${e.code}"
        is IOException -> "Network error: ${e.message ?: e.javaClass.simpleName}"
        else -> e.message ?: e.javaClass.simpleName
    }

    private fun scrub(text: String, key: String): String {
        val secret = key.trim()
        return if (secret.isEmpty()) text else text.replace(secret, "***")
    }

    private companion object {
        const val SAMPLE_QUERY = "weather"
        const val SAMPLE_COUNT = 3
        const val SAMPLE_CITY = "Jakarta"
        const val SAMPLE_DAYS = 1
    }
}
