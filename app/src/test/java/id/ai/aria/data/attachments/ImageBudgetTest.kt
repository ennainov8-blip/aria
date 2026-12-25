package id.ai.aria.data.attachments

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageBudgetTest {
    @Test
    fun `the limit is 400 kibibytes`() {
        assertEquals(400 * 1024, ImageBudget.MAX_MODEL_IMAGE_BYTES)
        assertTrue(ImageBudget.fits(400L * 1024))
        assertFalse(ImageBudget.fits(400L * 1024 + 1))
    }

    @Test
    fun `the first attempt is the user's own quality at full size`() {
        val first = ImageBudget.attempts(85, 1600).first()
        assertEquals(ImageBudget.Attempt(85, 1f), first)
        assertEquals(ImageBudget.Attempt(75, 1f), ImageBudget.attempts(75, 1600).first())
    }

    @Test
    fun `quality steps come before any dimension step`() {
        val attempts = ImageBudget.attempts(85, 1600)
        val qualities = attempts.takeWhile { it.scale == 1f }.map { it.quality }
        assertEquals(listOf(85, 80, 75, 70, 65, 60, 55, 50), qualities)
        assertTrue(attempts.drop(qualities.size).all { it.scale < 1f })
        assertTrue(attempts.drop(qualities.size).all { it.quality == 70 })
    }

    @Test
    fun `quality steps never go up from a lower starting quality`() {
        val qualities = ImageBudget.attempts(75, 1600).takeWhile { it.scale == 1f }.map { it.quality }
        assertEquals(listOf(75, 70, 65, 60, 55, 50), qualities)
    }

    @Test
    fun `scales shrink by about 15 percent and stop at the minimum side`() {
        val scaled = ImageBudget.attempts(85, 1600).filter { it.scale < 1f }
        assertTrue(scaled.isNotEmpty())
        assertTrue(scaled.first().scale in 0.84f..0.86f)
        val last = scaled.last().scale
        assertEquals(320f / 1600f, last, 0.0005f)
        assertTrue(scaled.all { it.scale >= 320f / 1600f - 0.0001f })
        assertEquals(320, ImageBudget.scaledSide(1600, last))
        // strictly decreasing until the clamp
        scaled.zipWithNext().forEach { (a, b) -> assertTrue("${a.scale} -> ${b.scale}", b.scale < a.scale) }
    }

    @Test
    fun `a bitmap no longer than the minimum side is never scaled`() {
        assertTrue(ImageBudget.attempts(85, 200).all { it.scale == 1f })
        assertTrue(ImageBudget.attempts(85, 320).all { it.scale == 1f })
        assertEquals(85, ImageBudget.attempts(85, 200).first().quality)
        assertEquals(50, ImageBudget.attempts(85, 200).last().quality)
    }

    @Test
    fun `a one megabyte image is brought under the limit in order`() {
        fun size(attempt: ImageBudget.Attempt): Long =
            (1_000_000.0 * attempt.scale * attempt.scale * (attempt.quality / 85.0)).toLong()

        val attempts = ImageBudget.attempts(85, 1600)
        val fit = attempts.first { ImageBudget.fits(size(it)) }

        // Quality alone cannot get there from 1 MB; dimensions have to shrink too.
        assertTrue(fit.scale < 1f)
        assertEquals(70, fit.quality)
        assertTrue(attempts.none { it != fit && it.scale == fit.scale && it.quality == fit.quality })
        assertFalse(ImageBudget.fits(size(attempts.first())))
    }
}
