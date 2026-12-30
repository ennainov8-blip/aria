package id.ai.aria.tools.weather

import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.data.settings.WeatherSettings
import id.ai.aria.llm.ToolSpec
import id.ai.aria.net.HttpClientProvider
import id.ai.aria.net.fetchText
import id.ai.aria.tools.Tool
import id.ai.aria.tools.ToolArgumentException
import id.ai.aria.tools.ToolOutcome
import id.ai.aria.tools.integerProperty
import id.ai.aria.tools.objectSchema
import id.ai.aria.tools.optionalInt
import id.ai.aria.tools.requireString
import id.ai.aria.tools.stringProperty
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

class WeatherTool(httpClients: HttpClientProvider) : Tool {
    private val api = WeatherApi(httpClients)

    override val spec = ToolSpec(
        name = NAME,
        description = "Current weather and daily forecast for a place.",
        parameters = objectSchema(required = listOf("location")) {
            stringProperty("location", "City or town, for example \"Yekaterinburg\"")
            integerProperty("days", "How many days of forecast to return", minimum = 1, maximum = MAX_DAYS)
        },
    )

    override suspend fun execute(arguments: JsonObject, settings: ToolSettings): ToolOutcome {
        val query = arguments.requireString("location")
        val days = (arguments.optionalInt("days") ?: DEFAULT_DAYS).coerceIn(1, MAX_DAYS)
        val place = api.geocode(query, settings.weather)
            ?: return ToolOutcome.error("Could not find a place called \"$query\"")
        val forecast = api.forecast(place, days, settings.weather)
        return ToolOutcome(WeatherReport.format(place, forecast))
    }

    companion object {
        const val NAME = "get_weather"
        private const val DEFAULT_DAYS = 3
        private const val MAX_DAYS = 7
    }
}

/**
 * The geocoding + forecast calls behind [WeatherTool], shared with the Layanan menu's
 * weather test so the probe exercises exactly the endpoints the tool would use.
 */
internal class WeatherApi(private val httpClients: HttpClientProvider) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun geocode(query: String, weather: WeatherSettings): Place? {
        val url = endpoint(weather.geocodingUrl).newBuilder()
            .addQueryParameter("name", query)
            .addQueryParameter("count", "1")
            .addQueryParameter("language", "en")
            .addQueryParameter("format", "json")
            .build()
        val body = httpClients.current().fetchText(Request.Builder().url(url).build())
        return json.decodeFromString(GeocodingResponse.serializer(), body).results.firstOrNull()
    }

    suspend fun forecast(place: Place, days: Int, weather: WeatherSettings): ForecastResponse {
        val url = endpoint(weather.forecastUrl).newBuilder()
            .addQueryParameter("latitude", place.latitude.toString())
            .addQueryParameter("longitude", place.longitude.toString())
            .addQueryParameter("current", "temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m")
            .addQueryParameter("daily", "weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max")
            .addQueryParameter("wind_speed_unit", "ms")
            .addQueryParameter("timezone", "auto")
            .addQueryParameter("forecast_days", days.toString())
            .build()
        val body = httpClients.current().fetchText(Request.Builder().url(url).build())
        return json.decodeFromString(ForecastResponse.serializer(), body)
    }

    private fun endpoint(raw: String): HttpUrl =
        raw.trim().toHttpUrlOrNull() ?: throw ToolArgumentException("Invalid address in weather settings: \"$raw\"")
}

@Serializable
internal data class GeocodingResponse(val results: List<Place> = emptyList())

@Serializable
internal data class Place(
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val country: String? = null,
    val admin1: String? = null,
)

@Serializable
internal data class ForecastResponse(val current: Current? = null, val daily: Daily? = null) {
    @Serializable
    data class Current(
        @SerialName("temperature_2m") val temperature: Double? = null,
        @SerialName("apparent_temperature") val feelsLike: Double? = null,
        @SerialName("relative_humidity_2m") val humidity: Int? = null,
        @SerialName("weather_code") val code: Int? = null,
        @SerialName("wind_speed_10m") val wind: Double? = null,
    )

    @Serializable
    data class Daily(
        val time: List<String> = emptyList(),
        @SerialName("weather_code") val code: List<Int?> = emptyList(),
        @SerialName("temperature_2m_max") val max: List<Double?> = emptyList(),
        @SerialName("temperature_2m_min") val min: List<Double?> = emptyList(),
        @SerialName("precipitation_probability_max") val precipitation: List<Int?> = emptyList(),
    )
}
