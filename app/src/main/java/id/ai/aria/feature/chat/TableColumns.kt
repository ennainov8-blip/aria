package id.ai.aria.feature.chat

/**
 * Intrinsic results for one table grid, computed on first layout and reused
 * for every later layout of the same grid. A table inside a long reply is
 * remeasured on each scroll pass that keeps it composed; without this, every
 * cell's min/max intrinsic width and min intrinsic height are re-read each
 * time. The providers receive the flat cell index (line * columns + column);
 * heights also receive the column width they are measured at, and recompute
 * if the widths ever change. Results are identical to computing inline.
 */
internal class TableLayoutCache(
    private val lines: Int,
    private val columns: Int,
    private val available: Int,
    private val minColumn: Int,
    private val maxColumn: Int,
) {
    private var cachedWidths: List<Int>? = null
    private var cachedHeights: List<Int>? = null
    private var heightsForWidths: List<Int>? = null

    fun widths(minIntrinsicWidth: (Int) -> Int, maxIntrinsicWidth: (Int) -> Int): List<Int> {
        cachedWidths?.let { return it }
        val minimums = List(columns) { column ->
            (0 until lines).maxOf { line -> minIntrinsicWidth(line * columns + column) }.coerceAtLeast(minColumn)
        }
        val preferred = List(columns) { column ->
            (0 until lines).maxOf { line -> maxIntrinsicWidth(line * columns + column) }
                .coerceIn(minimums[column], maxOf(minimums[column], maxColumn))
        }
        return TableColumns.widths(minimums, preferred, available).also { cachedWidths = it }
    }

    fun heights(widths: List<Int>, minIntrinsicHeight: (Int, Int) -> Int): List<Int> {
        cachedHeights?.takeIf { heightsForWidths == widths }?.let { return it }
        val heights = List(lines) { line ->
            widths.indices.maxOf { column -> minIntrinsicHeight(line * columns + column, widths[column]) }
        }
        heightsForWidths = widths
        return heights.also { cachedHeights = it }
    }
}

object TableColumns {
    fun widths(minimums: List<Int>, preferred: List<Int>, available: Int): List<Int> {
        if (preferred.isEmpty() || available <= 0) return preferred
        val wanted = preferred.sum()
        val narrowest = minimums.sum()
        return when {
            wanted <= available -> distribute(preferred, preferred, available - wanted)
            narrowest <= available -> distribute(minimums, preferred.zip(minimums) { most, least -> most - least }, available - narrowest)
            else -> preferred
        }
    }

    private fun distribute(base: List<Int>, weights: List<Int>, spare: Int): List<Int> {
        val total = weights.sum()
        if (total == 0) return base
        val shares = weights.map { (spare.toLong() * it / total).toInt() }
        val leftover = spare - shares.sum()
        return base.mapIndexed { index, width -> width + shares[index] + if (index == base.lastIndex) leftover else 0 }
    }
}
