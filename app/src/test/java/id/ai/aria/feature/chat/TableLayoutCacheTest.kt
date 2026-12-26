package id.ai.aria.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class TableLayoutCacheTest {
    private fun cache() = TableLayoutCache(lines = 2, columns = 2, available = 800, minColumn = 72, maxColumn = 200)

    @Test
    fun `widths match the uncached intrinsic computation`() {
        val minimums = listOf(10, 90, 30, 20)
        val preferred = listOf(500, 100, 150, 120)

        val widths = cache().widths({ minimums[it] }, { preferred[it] })

        // Column minimums clamp to 72/90, preferred to 200/120, then the
        // 480px spare is distributed in proportion to preferred widths.
        assertEquals(listOf(500, 300), widths)
    }

    @Test
    fun `widths are computed once and later intrinsic reads are skipped`() {
        val cache = cache()
        var reads = 0
        val first = cache.widths({ reads++; 100 }, { reads++; 100 })
        val second = cache.widths({ reads++; 999 }, { reads++; 999 })

        assertEquals(first, second)
        assertEquals(8, reads)
    }

    @Test
    fun `heights are the tallest cell per line and computed once per widths`() {
        val cache = cache()
        val cellHeights = listOf(40, 55, 70, 35)
        var reads = 0

        val first = cache.heights(listOf(500, 300)) { index, _ -> reads++; cellHeights[index] }
        val second = cache.heights(listOf(500, 300)) { _, _ -> reads++; 999 }

        assertEquals(listOf(55, 70), first)
        assertEquals(first, second)
        assertEquals(4, reads)
    }

    @Test
    fun `heights recompute when the column widths change`() {
        val cache = cache()

        cache.heights(listOf(500, 300)) { _, _ -> 10 }
        val heights = cache.heights(listOf(100, 200)) { index, width -> width / 10 + index }

        assertEquals(listOf(21, 23), heights)
    }
}
