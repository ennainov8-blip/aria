package id.ai.aria.data.attachments

import kotlin.math.roundToInt

/**
 * Size budget for images that are sent to the model as base64 data URLs.
 *
 * A model image keeps the user's [id.ai.aria.data.settings.ImageQuality] as its starting point;
 * when the encoded file is still larger than [MAX_MODEL_IMAGE_BYTES], the image is compressed
 * again in small steps: lower JPEG quality first, then smaller dimensions down to [MIN_SIDE_PX].
 * The image is never dropped, only made smaller. Kept free of Android types so the step order
 * can be unit tested on the JVM.
 */
object ImageBudget {
    const val MAX_MODEL_IMAGE_BYTES = 400 * 1024
    const val MIN_SIDE_PX = 320
    private val QUALITY_STEPS = listOf(85, 80, 75, 70, 65, 60, 55, 50)
    private const val SCALED_QUALITY = 70
    private const val SCALE_STEP = 0.85f
    private const val EPSILON = 0.0001f

    data class Attempt(val quality: Int, val scale: Float)

    fun fits(bytes: Long): Boolean = bytes <= MAX_MODEL_IMAGE_BYTES

    /**
     * Compression attempts in order, starting with the user's own quality at full size.
     * Any attempt may already fit; stop at the first one that does.
     */
    fun attempts(startQuality: Int, longestSidePx: Int): List<Attempt> {
        val start = startQuality.coerceIn(1, 100)
        val list = mutableListOf(Attempt(start, 1f))
        QUALITY_STEPS.forEach { step -> if (step < start) list += Attempt(step, 1f) }
        val minScale = if (longestSidePx > MIN_SIDE_PX) MIN_SIDE_PX.toFloat() / longestSidePx else 1f
        var scale = 1f
        while (scale > minScale + EPSILON) {
            scale = maxOf(scale * SCALE_STEP, minScale)
            list += Attempt(SCALED_QUALITY, scale)
        }
        return list
    }

    /** Pixel size of a bitmap after applying an attempt; never below one pixel. */
    fun scaledSide(sidePx: Int, scale: Float): Int = (sidePx * scale).roundToInt().coerceAtLeast(1)
}
