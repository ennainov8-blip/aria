package id.ai.aria.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Article
import com.composables.icons.materialsymbols.rounded.Partly_cloudy_day
import com.composables.icons.materialsymbols.rounded.Travel_explore
import id.ai.aria.App
import id.ai.aria.R
import id.ai.aria.data.settings.SearchProvider
import id.ai.aria.data.settings.ToolSettings
import id.ai.aria.data.settings.WeatherSettings
import id.ai.aria.data.settings.WebServiceSettings
import id.ai.aria.tools.web.ProbeResult
import id.ai.aria.tools.web.ServiceProbe
import id.ai.aria.ui.components.FormField
import id.ai.aria.ui.components.SaveAction
import id.ai.aria.ui.components.SettingsScaffold
import kotlinx.coroutines.launch

/**
 * The Layanan menu: web search provider, page reader and weather service. Only [ToolSettings.web]
 * and [ToolSettings.weather] are written here; every other field is taken from the persisted
 * settings at save time, so this screen can never overwrite the Tools menu's switches (or the
 * access, phone-use, MCP and memory settings owned by their own screens).
 */
@Composable
fun ServiceSettingsScreen(onBack: () -> Unit) {
    val container = (LocalContext.current.applicationContext as App).container
    val scope = rememberCoroutineScope()
    val probe = remember(container) { ServiceProbe(container.httpClients) }
    var tools by remember { mutableStateOf<ToolSettings?>(null) }
    var saved by remember { mutableStateOf<ToolSettings?>(null) }
    var searchProbe by remember { mutableStateOf<ProbeResult?>(null) }
    var searchRunning by remember { mutableStateOf(false) }
    var searchGeneration by remember { mutableIntStateOf(0) }
    var weatherProbe by remember { mutableStateOf<ProbeResult?>(null) }
    var weatherRunning by remember { mutableStateOf(false) }
    var weatherGeneration by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) { container.settings.current().tools.let { saved = it.trimmedServices(); tools = it } }

    val save = tools?.let { current ->
        val draft = current.trimmedServices()
        SaveAction(isDirty = draft != saved, canSave = draft.web.canSaveSearch()) {
            scope.launch {
                container.settings.updateTools { persisted -> persisted.copy(web = draft.web, weather = draft.weather) }
                saved = draft
                onBack()
            }
        }
    }

    SettingsScaffold(stringResource(R.string.settings_services), onBack, save = save) { padding ->
        val current = tools ?: return@SettingsScaffold
        val web = current.web
        val weather = current.weather

        fun updateWeb(transform: (WebServiceSettings) -> WebServiceSettings, affectsSearch: Boolean = true) {
            tools = current.copy(web = transform(web))
            if (affectsSearch) {
                searchGeneration++
                searchProbe = null
            }
        }

        fun updateWeather(transform: (WeatherSettings) -> WeatherSettings) {
            tools = current.copy(weather = transform(weather))
            weatherGeneration++
            weatherProbe = null
        }

        Column(Modifier.settingsPage(padding), verticalArrangement = Arrangement.spacedBy(GROUP_GAP)) {
            CardGroup {
                card("search-provider") { shape ->
                    SettingCard(
                        icon = MaterialSymbols.Rounded.Travel_explore,
                        title = stringResource(R.string.tools_web_search_title),
                        shape = shape,
                        indentBelow = false,
                        below = {
                            ChoicePill(
                                choices = PROVIDER_CHOICES,
                                selected = web.provider,
                                // A new provider starts from its own default address and no key, so one
                                // provider's key is never sent to another provider's host.
                                onSelect = { provider ->
                                    if (provider != web.provider) updateWeb({ it.copy(provider = provider, baseUrl = "", apiKey = "") })
                                },
                                modifier = Modifier.fillMaxWidth(),
                                fillWidth = true,
                                height = CHOICE_HEIGHT,
                            )
                        },
                    )
                }
                if (web.provider != SearchProvider.HTML) {
                    card("search-fields") { shape ->
                        FieldsCard(shape) {
                            FormField(
                                value = web.baseUrl,
                                onValueChange = { value -> updateWeb({ it.copy(baseUrl = value) }) },
                                label = stringResource(R.string.provider_base_url),
                                placeholder = web.provider.defaultBaseUrl.ifEmpty { stringResource(R.string.tools_searxng_url_placeholder) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (web.needsKey) {
                                SecretField(
                                    value = web.apiKey,
                                    onValueChange = { value -> updateWeb({ it.copy(apiKey = value) }) },
                                    label = stringResource(R.string.tools_search_api_key),
                                )
                            }
                        }
                    }
                    // No test card for HTML scrape: a real scrape can hit a captcha, so its result
                    // would not prove the configuration right or wrong.
                    card("search-test") { shape ->
                        ProbeCard(
                            result = searchProbe,
                            hint = stringResource(R.string.services_test_search_hint),
                            running = searchRunning,
                            enabled = web.canSaveSearch(),
                            onTest = {
                                val generation = searchGeneration
                                val draft = web.trimmed()
                                searchRunning = true
                                scope.launch {
                                    val result = probe.probeSearch(draft)
                                    if (generation == searchGeneration) searchProbe = result
                                    searchRunning = false
                                }
                            },
                            shape = shape,
                        )
                    }
                }
            }
            CardGroup {
                card("reader") { shape ->
                    FormCard(
                        icon = MaterialSymbols.Rounded.Article,
                        title = stringResource(R.string.services_reader_title),
                        summary = stringResource(R.string.services_reader_summary),
                        shape = shape,
                    ) {
                        SecretField(
                            value = web.jinaApiKey,
                            onValueChange = { value -> updateWeb({ it.copy(jinaApiKey = value) }, affectsSearch = false) },
                            label = stringResource(R.string.services_jina_key),
                        )
                    }
                }
            }
            CardGroup {
                card("weather") { shape ->
                    FormCard(
                        icon = MaterialSymbols.Rounded.Partly_cloudy_day,
                        title = stringResource(R.string.tools_weather_title),
                        shape = shape,
                    ) {
                        FormField(
                            value = weather.forecastUrl,
                            onValueChange = { value -> updateWeather { it.copy(forecastUrl = value) } },
                            label = stringResource(R.string.tools_weather_forecast_url),
                            placeholder = WeatherSettings.DEFAULT_FORECAST_URL,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        FormField(
                            value = weather.geocodingUrl,
                            onValueChange = { value -> updateWeather { it.copy(geocodingUrl = value) } },
                            label = stringResource(R.string.tools_weather_geocoding_url),
                            placeholder = WeatherSettings.DEFAULT_GEOCODING_URL,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                card("weather-test") { shape ->
                    ProbeCard(
                        result = weatherProbe,
                        hint = stringResource(R.string.services_test_weather_hint),
                        running = weatherRunning,
                        // Blank fields probe the Open-Meteo defaults, same as saving them does.
                        enabled = true,
                        onTest = {
                            val generation = weatherGeneration
                            val draft = weather.trimmed()
                            weatherRunning = true
                            scope.launch {
                                val result = probe.probeWeather(draft)
                                if (generation == weatherGeneration) weatherProbe = result
                                weatherRunning = false
                            }
                        },
                        shape = shape,
                    )
                }
            }
        }
    }
}

@Composable
private fun ProbeCard(
    result: ProbeResult?,
    hint: String,
    running: Boolean,
    enabled: Boolean,
    onTest: () -> Unit,
    shape: Shape,
) {
    val colors = MaterialTheme.colorScheme
    TestCard(
        title = stringResource(R.string.services_test),
        // Probe messages are already safe to show as they are; they never carry the key.
        summary = when (result) {
            is ProbeResult.Ok -> result.summary
            is ProbeResult.Failed -> result.message
            null -> hint
        },
        summaryColor = when (result) {
            is ProbeResult.Ok -> colors.primary
            is ProbeResult.Failed -> colors.error
            null -> null
        },
        running = running,
        enabled = enabled,
        onTest = onTest,
        shape = shape,
    )
}

/** A provider that needs a key needs it filled in, SearXNG needs its address; HTML needs nothing. */
private fun WebServiceSettings.canSaveSearch(): Boolean = when {
    needsKey -> apiKey.isNotBlank()
    provider == SearchProvider.SEARXNG -> baseUrl.isNotBlank()
    else -> true
}

private fun WebServiceSettings.trimmed() = copy(baseUrl = baseUrl.trim(), apiKey = apiKey.trim(), jinaApiKey = jinaApiKey.trim())

/** A blank weather field means the Open-Meteo default its placeholder shows, never an empty URL. */
private fun WeatherSettings.trimmed() = copy(
    forecastUrl = forecastUrl.trim().ifBlank { WeatherSettings.DEFAULT_FORECAST_URL },
    geocodingUrl = geocodingUrl.trim().ifBlank { WeatherSettings.DEFAULT_GEOCODING_URL },
)

private fun ToolSettings.trimmedServices() = copy(web = web.trimmed(), weather = weather.trimmed())

internal val SearchProvider.label: Int
    get() = when (this) {
        SearchProvider.YOU -> R.string.services_provider_you
        SearchProvider.EXA -> R.string.services_provider_exa
        SearchProvider.TAVILY -> R.string.services_provider_tavily
        SearchProvider.BRAVE -> R.string.services_provider_brave
        SearchProvider.SEARXNG -> R.string.services_provider_searxng
        SearchProvider.HTML -> R.string.services_provider_html
    }

private val PROVIDER_CHOICES = SearchProvider.entries.map { Choice(it, it.label) }

private val GROUP_GAP = 24.dp
