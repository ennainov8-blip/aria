package id.ai.aria.feature.chat

import id.ai.aria.R
import id.ai.aria.llm.TokenUsage
import id.ai.aria.ui.text.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReplyMetaFormatTest {
    @Test
    fun `nothing is shown for cache when no token came from it`() {
        assertNull(ReplyMetaFormat.cached(TokenUsage(promptTokens = 2_300, completionTokens = 90)))
    }

    @Test
    fun `small cache counts are plain numbers with their share of the prompt`() {
        val shown = ReplyMetaFormat.cached(TokenUsage(promptTokens = 2_300, completionTokens = 90, cachedTokens = 640))

        assertEquals(UiText.Resource(R.string.chat_meta_cached, listOf(UiText.Raw("640"), 28)), shown)
    }

    @Test
    fun `large cache counts are shortened to thousands with their share of the prompt`() {
        val shown = ReplyMetaFormat.cached(TokenUsage(promptTokens = 12_300, completionTokens = 90, cachedTokens = 10_500))

        assertEquals(
            UiText.Resource(R.string.chat_meta_cached, listOf(UiText.Resource(R.string.chat_meta_tokens_thousands, listOf(10.5)), 85)),
            shown,
        )
    }

    @Test
    fun `the cache share is clamped and safe without prompt tokens`() {
        assertEquals(91, ReplyMetaFormat.cachePercent(cachedTokens = 11_100, promptTokens = 12_200))
        assertEquals(100, ReplyMetaFormat.cachePercent(cachedTokens = 500, promptTokens = 400))
        assertEquals(0, ReplyMetaFormat.cachePercent(cachedTokens = 100, promptTokens = 0))
    }

    @Test
    fun `cache from several rounds adds up`() {
        val total = TokenUsage(1_000, 50, 800) + TokenUsage(1_200, 60, 900)

        assertEquals(1_700, total.cachedTokens)
    }
}
