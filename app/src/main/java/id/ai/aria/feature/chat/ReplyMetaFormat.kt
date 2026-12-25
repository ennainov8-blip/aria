package id.ai.aria.feature.chat

import id.ai.aria.R
import id.ai.aria.llm.TokenUsage
import id.ai.aria.ui.text.UiText
import kotlin.math.roundToInt

object ReplyMetaFormat {
    private const val MS_PER_SECOND = 1_000.0
    private const val SECONDS_PER_MINUTE = 60
    private const val THOUSAND = 1_000

    fun duration(millis: Long): UiText {
        val seconds = millis / MS_PER_SECOND
        if (seconds < SECONDS_PER_MINUTE) return UiText.Resource(R.string.chat_meta_duration_seconds, listOf(seconds))
        val whole = seconds.toLong()
        return UiText.Resource(R.string.chat_meta_duration_minutes, listOf(whole / SECONDS_PER_MINUTE, whole % SECONDS_PER_MINUTE))
    }

    fun usage(usage: TokenUsage): UiText =
        UiText.Resource(R.string.chat_meta_usage, listOf(tokens(usage.promptTokens), tokens(usage.completionTokens)))

    fun cached(usage: TokenUsage): UiText? =
        usage.cachedTokens.takeIf { it > 0 }?.let {
            UiText.Resource(R.string.chat_meta_cached, listOf(tokens(it), cachePercent(it, usage.promptTokens)))
        }

    /** Share of the prompt tokens that came from the cache, 0..100. */
    fun cachePercent(cachedTokens: Int, promptTokens: Int): Int =
        if (promptTokens <= 0) 0 else (cachedTokens * 100.0 / promptTokens).roundToInt().coerceIn(0, 100)

    fun tokens(count: Int): UiText =
        if (count < THOUSAND) UiText.Raw(count.toString()) else UiText.Resource(R.string.chat_meta_tokens_thousands, listOf(count.toDouble() / THOUSAND))

    fun tokens(count: Long): UiText =
        if (count < THOUSAND) UiText.Raw(count.toString()) else UiText.Resource(R.string.chat_meta_tokens_thousands, listOf(count.toDouble() / THOUSAND))
}
