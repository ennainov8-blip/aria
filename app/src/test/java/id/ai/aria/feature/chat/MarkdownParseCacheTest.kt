package id.ai.aria.feature.chat

import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class MarkdownParseCacheTest {
    @Test
    fun `same text returns the retained parse`() {
        val cache = MarkdownParseCache(capacity = 4) { Any() }
        val first = cache.parse("# Judul\n\nIsi **tebal**.")
        val second = cache.parse("# Judul\n\nIsi **tebal**.")
        assertSame(first, second)
    }

    @Test
    fun `different text parses separately`() {
        val cache = MarkdownParseCache(capacity = 4) { Any() }
        assertNotSame(cache.parse("satu"), cache.parse("dua"))
    }

    @Test
    fun `eldest entry is evicted beyond capacity`() {
        val cache = MarkdownParseCache(capacity = 2) { Any() }
        val eldest = cache.parse("pertama")
        cache.parse("kedua")
        cache.parse("ketiga")
        assertNotSame(eldest, cache.parse("pertama"))
    }

    @Test
    fun `recently used entry survives eviction`() {
        val cache = MarkdownParseCache(capacity = 2) { Any() }
        val kept = cache.parse("pertama")
        cache.parse("kedua")
        cache.parse("pertama")
        cache.parse("ketiga")
        assertSame(kept, cache.parse("pertama"))
    }
}
