package id.ai.aria.data.settings

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ChatSettings(
    val showTokenUsage: Boolean = false,
    val showContext: Boolean = false,
    val autoTitle: Boolean = true,
    val autoRetry: Boolean = false,
    val blockIncognitoScreenshots: Boolean = false,
    val attachMenu: AttachMenuStyle = AttachMenuStyle.COMPACT,
    val imageQuality: ImageQuality = ImageQuality.BALANCED,
    val changesStyle: ChangesStyle = ChangesStyle.COMPACT,
    val header: ChatHeaderStyle = ChatHeaderStyle.COMPACT,
    val decoration: HeaderDecoration = HeaderDecoration.OFF,
    val contextDisplay: ContextDisplay = ContextDisplay.NUMBERS,
    val typing: TypingStyle = TypingStyle(),
    val contextWindows: Map<String, Int> = emptyMap(),
    val compactSuggestAt: Int = DEFAULT_COMPACT_SUGGEST,
    /**
     * Cheap helper model for compaction summaries and chat titles; null keeps using
     * the chat's own model for both, exactly as before this setting existed.
     */
    val auxiliaryModel: ModelSelection? = null,
    /** Token budget for one reply run; null is unlimited, the default. */
    val runBudgetTokens: Int? = null,
    /**
     * Token count at which the chat compacts itself; null is off. A `var` only so [init] can
     * migrate the legacy Boolean below (a constructor property cannot declare a private setter) —
     * treat it as read-only and change it through `copy`.
     */
    var autoCompactThreshold: Int? = DEFAULT_AUTO_COMPACT_THRESHOLD,
    /**
     * The pre-threshold on/off switch; read once by [init], then cleared so it is never kept.
     * [EncodeDefault.Mode.NEVER] keeps the cleared null out of the encoded JSON even with
     * `encodeDefaults = true`, so older builds never see a null for their non-null Boolean.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    @SerialName("autoCompact") private var legacyAutoCompact: Boolean? = null,
) {
    init {
        legacyAutoCompact?.let { autoCompactThreshold = if (it) DEFAULT_AUTO_COMPACT_THRESHOLD else null }
        legacyAutoCompact = null
    }

    fun contextWindow(selection: ModelSelection): Int? = contextWindows[contextWindowKey(selection)]

    fun withContextWindow(selection: ModelSelection, tokens: Int?): ChatSettings {
        val key = contextWindowKey(selection)
        return copy(contextWindows = if (tokens == null) contextWindows - key else contextWindows + (key to tokens))
    }

    companion object {
        const val DEFAULT_COMPACT_SUGGEST = 100_000
        const val DEFAULT_AUTO_COMPACT_THRESHOLD = 128_000
    }

    private fun contextWindowKey(selection: ModelSelection) = "${selection.providerId}:${selection.modelId}"
}

@Serializable
enum class AttachMenuStyle { COMPACT, PANEL }

@Serializable
enum class ImageQuality(val maxSidePx: Int, val jpegQuality: Int) {
    SMALL(1024, 75),
    BALANCED(1600, 85),
    HIGH(2560, 92),
}

@Serializable
enum class ChangesStyle { COMPACT, BLOCK }

@Serializable
enum class ChatHeaderStyle { COMPACT, CLASSIC }

@Serializable
enum class HeaderDecoration { OFF, AUTO, SNOW, LEAVES, PETALS }

@Serializable
enum class ContextDisplay { NUMBERS, RING, MENU }

@Serializable
enum class TypingMode { FADE, TYPEWRITER, RAW }

@Serializable
data class TypingStyle(
    val mode: TypingMode = TypingMode.FADE,
    val charsPerSecond: Int = DEFAULT_CHARS_PER_SECOND,
) {
    val isAnimated: Boolean get() = mode != TypingMode.RAW

    companion object {
        const val MIN_CHARS_PER_SECOND = 30
        const val MAX_CHARS_PER_SECOND = 300
        const val DEFAULT_CHARS_PER_SECOND = 90
    }
}
