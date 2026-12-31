package id.ai.aria.data.settings

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class ToolPermission { OFF, ASK, AUTO }

@Serializable
data class ToolSettings(
    @SerialName("disabledTools") private val legacyDisabled: Set<String> = emptySet(),
    val permissions: Map<String, ToolPermission> = emptyMap(),
    val weather: WeatherSettings = WeatherSettings(),
    val search: SearchSettings = SearchSettings(),
    val fetch: FetchSettings = FetchSettings(),
    val access: AccessSettings = AccessSettings(),
    val mcpServers: List<McpServer> = emptyList(),
    val memory: MemorySettings = MemorySettings(),
    val phoneUse: PhoneUseSettings = PhoneUseSettings(),
    /** True once [migrated] has cleared the OFF entries older builds wrote for mode switches. */
    val modeOffMigrated: Boolean = false,
    /** Web search/extract service configured in the Layanan menu; derived once from [search]/[fetch] by [migrated]. */
    val web: WebServiceSettings = WebServiceSettings(),
    /** True once [migrated] has derived [web] from the legacy [search]/[fetch] fields. */
    val webServiceMigrated: Boolean = false,
) {
    fun permission(toolName: String, default: ToolPermission): ToolPermission = permissions[toolName] ?: default

    fun withPermission(toolName: String, permission: ToolPermission) = copy(permissions = permissions + (toolName to permission))

    fun migrated(): ToolSettings {
        val withPermissions =
            if (legacyDisabled.isEmpty()) this else copy(legacyDisabled = emptySet(), permissions = legacyDisabled.associateWith { ToolPermission.OFF } + permissions)
        val migrated = withPermissions.copy(permissions = withPermissions.permissions.withReadPathMigrated())
        return migrated.copy(
            weather = migrated.weather.withDefaultsIfBlank(),
            phoneUse = migrated.phoneUse.withCurrentPanelDefaults(),
            permissions = migrated.permissions.withModeOffCleared(modeOffMigrated),
            modeOffMigrated = true,
            web = (if (webServiceMigrated) web else migratedWebService()).withEndpointPathTrimmed(),
            webServiceMigrated = true,
        )
    }
}

/**
 * Defaults for an install with nothing stored yet (or unreadable stored data). Already
 * migrated: there are no legacy mode-written OFF entries to clear, so the first OFF the
 * user saves is manual and must not be cleared on the next load, and there is no legacy
 * search/fetch configuration to derive the web service from.
 */
internal fun freshToolSettings(): ToolSettings = ToolSettings(modeOffMigrated = true, webServiceMigrated = true)

/**
 * Tools whose OFF entry older builds wrote when a mode switch went off (shell and phone
 * control). Mode visibility is computed per run now, so a stored OFF for these can only be a
 * manual choice — except the ones those builds already wrote, cleared once by [migrated].
 */
internal val MODE_SWITCH_TOOL_NAMES = setOf(
    "run_command", "stop_command", "run_python",
    "phone_screen", "phone_screenshot", "phone_action", "phone_handoff",
)

private fun Map<String, ToolPermission>.withModeOffCleared(alreadyMigrated: Boolean): Map<String, ToolPermission> =
    if (alreadyMigrated) this else filterNot { (name, permission) -> name in MODE_SWITCH_TOOL_NAMES && permission == ToolPermission.OFF }

/** Tool names replaced by `read_path`; a stored permission for either must not silently reset to AUTO. */
internal val READ_PATH_LEGACY_NAMES = listOf("list_files", "read_file")

internal const val READ_PATH_NAME = "read_path"

/** Strictest of [permissions]; the enum is declared strictest first (OFF, ASK, AUTO). */
internal fun strictestPermission(permissions: Collection<ToolPermission>): ToolPermission? =
    permissions.minByOrNull { it.ordinal }

/**
 * Folds stored `list_files`/`read_file` permissions into `read_path`, taking the strictest, unless
 * `read_path` already has a stored permission. Legacy keys are dropped either way.
 */
internal fun Map<String, ToolPermission>.withReadPathMigrated(): Map<String, ToolPermission> {
    val legacy = READ_PATH_LEGACY_NAMES.mapNotNull { this[it] }
    if (legacy.isEmpty()) return this
    val withoutLegacy = this - READ_PATH_LEGACY_NAMES.toSet()
    if (READ_PATH_NAME in this) return withoutLegacy
    return withoutLegacy + (READ_PATH_NAME to strictestPermission(legacy)!!)
}

@Serializable
data class WeatherSettings(
    val forecastUrl: String = DEFAULT_FORECAST_URL,
    val geocodingUrl: String = DEFAULT_GEOCODING_URL,
) {
    /**
     * Older builds could store blank weather addresses, which the Layanan test masked by
     * trimming the draft to the defaults while `get_weather` failed on them. Heal on every
     * decode via [ToolSettings.migrated]; a filled custom address is kept untouched.
     */
    fun withDefaultsIfBlank(): WeatherSettings = copy(
        forecastUrl = forecastUrl.ifBlank { DEFAULT_FORECAST_URL },
        geocodingUrl = geocodingUrl.ifBlank { DEFAULT_GEOCODING_URL },
    )

    companion object {
        const val DEFAULT_FORECAST_URL = "https://api.open-meteo.com/v1/forecast"
        const val DEFAULT_GEOCODING_URL = "https://geocoding-api.open-meteo.com/v1/search"
    }
}

@Serializable
enum class SearchBackend { HTML_SCRAPE, SEARXNG, BRAVE_API, CUSTOM }

@Serializable
data class SearchSettings(
    val backend: SearchBackend = SearchBackend.HTML_SCRAPE,
    val searxngUrl: String = "",
    val apiKey: String = "",
    val custom: CustomSearch = CustomSearch(),
)

@Serializable
enum class SearchMethod { GET, POST }

@Serializable
data class CustomSearch(
    val url: String = "",
    val method: SearchMethod = SearchMethod.POST,
    val apiKey: String = "",
    val headers: List<HeaderEntry> = emptyList(),
    val body: String = "",
    val resultsPath: String = DEFAULT_RESULTS_PATH,
    val titleField: String = DEFAULT_TITLE_FIELD,
    val linkField: String = DEFAULT_LINK_FIELD,
    val snippetFields: String = DEFAULT_SNIPPET_FIELDS,
) {
    val needsKey: Boolean
        get() = listOf(url, body).plus(headers.map { it.value }).any { KEY_PLACEHOLDER in it }

    val isComplete: Boolean
        get() = url.isNotBlank() && (method == SearchMethod.GET || body.isNotBlank()) && (!needsKey || apiKey.isNotBlank())

    companion object {
        const val QUERY_PLACEHOLDER = "{query}"
        const val COUNT_PLACEHOLDER = "{count}"
        const val KEY_PLACEHOLDER = "{key}"
        const val DEFAULT_RESULTS_PATH = "results"
        const val DEFAULT_TITLE_FIELD = "title"
        const val DEFAULT_LINK_FIELD = "url"
        const val DEFAULT_SNIPPET_FIELDS = "snippet,content,description,text,highlights"
    }
}

@Serializable
enum class FetchBackend { DIRECT, JINA_READER, CUSTOM }

@Serializable
data class FetchSettings(
    val backend: FetchBackend = FetchBackend.JINA_READER,
    val jinaApiKey: String = "",
    val customUrl: String = "",
    val customApiKey: String = "",
) {
    companion object {
        const val URL_PLACEHOLDER = "{url}"
        const val JINA_READER_URL = "https://r.jina.ai/$URL_PLACEHOLDER"
    }
}

/** Search provider configured in the Layanan menu; [defaultBaseUrl] applies while no base URL is filled in. */
@Serializable
enum class SearchProvider(val defaultBaseUrl: String) {
    YOU("https://ydc-index.io"),
    EXA("https://api.exa.ai"),
    TAVILY("https://api.tavily.com"),
    BRAVE("https://api.search.brave.com/res/v1"),
    SEARXNG(""),
    HTML(""),
}

/**
 * Web search/extract service settings. [baseUrl] blank means the provider default; the
 * page reader falls back to Jina Reader with the optional [jinaApiKey]. The legacy
 * [SearchSettings]/[FetchSettings] fields stay stored untouched for rollback.
 */
@Serializable
data class WebServiceSettings(
    val provider: SearchProvider = SearchProvider.HTML,
    val baseUrl: String = "",
    val apiKey: String = "",
    val jinaApiKey: String = "",
) {
    val effectiveBaseUrl: String
        get() = baseUrl.trim().ifEmpty { provider.defaultBaseUrl }

    val needsKey: Boolean
        get() = when (provider) {
            SearchProvider.YOU, SearchProvider.EXA, SearchProvider.TAVILY, SearchProvider.BRAVE -> true
            SearchProvider.SEARXNG, SearchProvider.HTML -> false
        }

    val supportsExtract: Boolean
        get() = when (provider) {
            SearchProvider.YOU, SearchProvider.EXA, SearchProvider.TAVILY -> true
            SearchProvider.BRAVE, SearchProvider.SEARXNG, SearchProvider.HTML -> false
        }

    /**
     * Heals a stored [baseUrl] that still carries the endpoint path the search/extract
     * code appends itself (e.g. a legacy custom endpoint `https://ydc-index.io/v1/search`
     * copied or migrated whole), which would otherwise double the path and fail. Runs on
     * every decode via [ToolSettings.migrated], like the blank-weather healing. Only the
     * exact endpoint suffix for this provider is cut; any other path (a proxy prefix, a
     * SearXNG instance under a subpath, Brave's `/res/v1`) is kept untouched.
     */
    fun withEndpointPathTrimmed(): WebServiceSettings {
        val suffixes = when (provider) {
            SearchProvider.YOU -> listOf("/v1/search", "/v1/extract")
            SearchProvider.EXA -> listOf("/search", "/contents")
            SearchProvider.TAVILY -> listOf("/search", "/extract")
            SearchProvider.BRAVE -> listOf("/web/search")
            SearchProvider.SEARXNG -> listOf("/search")
            SearchProvider.HTML -> return this
        }
        val trimmed = baseUrl.trim().trimEnd('/')
        if ('?' in trimmed || '#' in trimmed) return this
        val suffix = suffixes.firstOrNull { trimmed.endsWith(it) } ?: return this
        return copy(baseUrl = trimmed.removeSuffix(suffix))
    }
}

/**
 * Derives the web service from the legacy search/fetch fields, run once by
 * [ToolSettings.migrated]. A custom search endpoint is recognised as a named provider
 * only by its exact host; anything else (including a placeholder in the authority)
 * falls back to HTML scrape and its key is dropped rather than lent to another host.
 * A key stored only on the fetch side carries over only when both custom templates
 * share an origin, mirroring the old unified-provider rule. The Jina key carries over
 * whatever the fetch backend was.
 */
private fun ToolSettings.migratedWebService(): WebServiceSettings {
    val jinaApiKey = fetch.jinaApiKey
    return when (search.backend) {
        SearchBackend.HTML_SCRAPE -> WebServiceSettings(jinaApiKey = jinaApiKey)
        SearchBackend.SEARXNG -> WebServiceSettings(
            provider = SearchProvider.SEARXNG,
            baseUrl = search.searxngUrl,
            jinaApiKey = jinaApiKey,
        )
        SearchBackend.BRAVE_API -> WebServiceSettings(
            provider = SearchProvider.BRAVE,
            apiKey = search.apiKey,
            jinaApiKey = jinaApiKey,
        )
        SearchBackend.CUSTOM -> {
            val provider = when (templateOrigin(search.custom.url)?.host) {
                "ydc-index.io" -> SearchProvider.YOU
                "api.exa.ai" -> SearchProvider.EXA
                "api.tavily.com" -> SearchProvider.TAVILY
                else -> null
            }
            if (provider == null) {
                WebServiceSettings(jinaApiKey = jinaApiKey)
            } else {
                WebServiceSettings(
                    provider = provider,
                    apiKey = search.custom.apiKey.ifBlank { fetchSideCustomKey() },
                    jinaApiKey = jinaApiKey,
                )
            }
        }
    }
}

/** The fetch-side custom key, only when the fetch template shares the search template's origin. */
private fun ToolSettings.fetchSideCustomKey(): String {
    if (fetch.backend != FetchBackend.CUSTOM) return ""
    val searchOrigin = templateOrigin(search.custom.url) ?: return ""
    return if (searchOrigin == templateOrigin(fetch.customUrl)) fetch.customApiKey else ""
}

private data class TemplateOrigin(val scheme: String, val host: String, val port: Int)

/**
 * Scheme, host and port of an endpoint template. A placeholder inside the authority
 * (between `://` and the first `/`, `?` or `#`) refuses recognition: filling it in
 * could point at a host or port the key was never configured for.
 */
private fun templateOrigin(template: String): TemplateOrigin? {
    val trimmed = template.trim()
    val scheme = trimmed.substringBefore("://", missingDelimiterValue = "").lowercase()
    val authority = trimmed.substringAfter("://", missingDelimiterValue = "")
        .takeWhile { it != '/' && it != '?' && it != '#' }
    if (scheme.isEmpty() || !scheme.first().isLetter() || !scheme.all { it.isLetterOrDigit() || it in "+-." }) return null
    if (authority.isEmpty() || '{' in authority) return null
    val hostPort = authority.substringAfterLast('@')
    val host: String
    val portText: String?
    if (hostPort.startsWith("[")) {
        host = hostPort.substringBefore(']', missingDelimiterValue = "") + "]"
        portText = hostPort.substringAfter("]:", missingDelimiterValue = "").ifEmpty { null }
        if (host == "]") return null
    } else {
        host = hostPort.substringBefore(':')
        portText = hostPort.substringAfter(':', missingDelimiterValue = "").ifEmpty { null }
    }
    val normalizedHost = host.lowercase().removeSuffix(".")
    if (normalizedHost.isEmpty()) return null
    val port = when {
        portText != null -> portText.toIntOrNull() ?: return null
        scheme == "https" -> 443
        scheme == "http" -> 80
        else -> -1
    }
    return TemplateOrigin(scheme, normalizedHost, port)
}

@Serializable
enum class ShellMode { SANDBOX, LINUX, TERMUX, SHIZUKU, ROOT }

@Serializable
enum class FileScope { APP, SHARED_STORAGE, ROOT }

@Serializable
data class AccessSettings(
    val shell: ShellMode = ShellMode.SANDBOX,
    val files: FileScope = FileScope.APP,
    /**
     * Per-environment permission for `run_command`. An environment with no entry follows the
     * general `run_command` permission; an empty map is exactly the old behaviour.
     */
    val environmentPermissions: Map<ShellMode, ToolPermission> = emptyMap(),
) {
    val usesRoot: Boolean get() = shell == ShellMode.ROOT || files == FileScope.ROOT
}

@Serializable
data class McpServer(
    val id: String,
    val name: String,
    val url: String,
    val apiKey: String = "",
    val headers: List<HeaderEntry> = emptyList(),
    val enabled: Boolean = true,
    val oauth: McpOAuthSession? = null,
    val iconKey: String? = null,
    val colorKey: String? = null,
) {
    fun requestHeaders(): List<HeaderEntry> =
        headers.filter { it.name.isNotBlank() } + listOfNotNull(apiKey.trim().takeIf { it.isNotEmpty() }?.let { HeaderEntry(AUTHORIZATION, "Bearer $it") })

    fun withoutTokenValues(): McpServer = copy(oauth = oauth?.copy(accessToken = "", refreshToken = null, expiresAt = null))

    private companion object {
        const val AUTHORIZATION = "Authorization"
    }
}

@Serializable
data class McpOAuthSession(
    val clientId: String,
    val clientSecret: String? = null,
    val tokenEndpoint: String,
    val accessToken: String,
    val refreshToken: String? = null,
    val expiresAt: Long? = null,
)

@Serializable
enum class EmbeddingKind { OFF, GEMINI, OPENAI }

@Serializable
data class MemorySettings(
    val embeddingKind: EmbeddingKind = EmbeddingKind.OFF,
    val embeddingBaseUrl: String = "",
    val embeddingApiKey: String = "",
    val embeddingModel: String = "",
) {
    val canListModels: Boolean
        get() = embeddingKind != EmbeddingKind.OFF && embeddingApiKey.isNotBlank() && baseUrl.isNotBlank()

    val embeddingsReady: Boolean
        get() = canListModels && model.isNotBlank()

    val model: String
        get() = embeddingModel.trim().ifEmpty { if (embeddingKind == EmbeddingKind.GEMINI) GEMINI_MODEL else "" }

    val embeddingSignature: String
        get() = "$embeddingKind:$model"

    val baseUrl: String
        get() = embeddingBaseUrl.trim().ifEmpty { if (embeddingKind == EmbeddingKind.GEMINI) GEMINI_BASE_URL else "" }

    fun asEndpointProfile() = ProviderProfile(
        id = ENDPOINT_ID,
        name = ENDPOINT_ID,
        baseUrl = baseUrl.removeSuffix("/").removeSuffix("/embeddings"),
        apiKey = embeddingApiKey,
        format = if (embeddingKind == EmbeddingKind.GEMINI) ApiFormat.GEMINI else ApiFormat.OPENAI,
    )

    companion object {
        private const val ENDPOINT_ID = "embeddings"
        const val GEMINI_MODEL = "gemini-embedding-2"
        const val GEMINI_BASE_URL = "https://generativelanguage.googleapis.com/v1beta"
        const val GEMINI_KEY_URL = "https://aistudio.google.com/apikey"
    }
}

@Serializable
enum class TouchGuard { BLOCK, OBSERVE }

@Serializable
enum class TapSound { OFF, SOFT_A, SOFT_B, MOUSE }

@Serializable
enum class AgentPlacement { BESIDE_CURSOR, ON_CURSOR, HIDDEN }

@Serializable
enum class CursorShape { BIBATA_MODERN, BIBATA_ORIGINAL, ROUNDED }

@Serializable
data class PhoneUseSettings(
    val overlay: Boolean = true,
    val startGlow: Boolean = true,
    val helpSound: Boolean = true,
    val touchGuard: TouchGuard = TouchGuard.BLOCK,
    val keepAwake: Boolean = true,
    val dimScreen: Boolean = false,
    val panelOpacity: Float = DEFAULT_PANEL_OPACITY,
    val panelWidth: Float = DEFAULT_PANEL_WIDTH,
    val panelHeight: Float = DEFAULT_PANEL_HEIGHT,
    val cursorSize: Float = DEFAULT_CURSOR_SIZE,
    val cursorShape: CursorShape = CursorShape.BIBATA_MODERN,
    val cursorCaption: Boolean = true,
    val cursorTrail: Boolean = false,
    val agentPlacement: AgentPlacement = AgentPlacement.BESIDE_CURSOR,
    val tapSound: TapSound = TapSound.SOFT_A,
    val soundVolume: Float = DEFAULT_SOUND_VOLUME,
    val pythonControl: Boolean = false,
) {
    fun withCurrentPanelDefaults(): PhoneUseSettings =
        if (panelOpacity == FIRST_BUILD_PANEL_OPACITY && panelWidth == FIRST_BUILD_PANEL_WIDTH) {
            copy(panelOpacity = DEFAULT_PANEL_OPACITY, panelWidth = DEFAULT_PANEL_WIDTH)
        } else {
            this
        }

    companion object {
        const val FIRST_BUILD_PANEL_OPACITY = 0.82f
        const val FIRST_BUILD_PANEL_WIDTH = 0.94f
        const val MIN_PANEL_OPACITY = 0.3f
        const val DEFAULT_PANEL_OPACITY = 1f
        const val MIN_PANEL_WIDTH = 0.6f
        const val DEFAULT_PANEL_WIDTH = 0.75f
        const val MIN_PANEL_HEIGHT = 0.15f
        const val MAX_PANEL_HEIGHT = 0.5f
        const val DEFAULT_PANEL_HEIGHT = 0.3f
        const val MIN_CURSOR_SIZE = 0.7f
        const val MAX_CURSOR_SIZE = 1.8f
        const val DEFAULT_CURSOR_SIZE = 1f
        const val DEFAULT_SOUND_VOLUME = 0.6f
    }
}
