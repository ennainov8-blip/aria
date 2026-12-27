package id.ai.aria.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class HeightWatchTest {
    private val watch = HeightWatch()

    @Test
    fun `the first measure of an item is not a change`() {
        assertEquals(0, watch.change("a", 300))
    }

    @Test
    fun `growth past the tallest measure is reported`() {
        watch.change("a", 300)
        assertEquals(40, watch.change("a", 340))
        assertEquals(0, watch.change("a", 340))
        assertEquals(10, watch.change("a", 350))
    }

    @Test
    fun `shrinking is not a change`() {
        watch.change("a", 3640)
        assertEquals(0, watch.change("a", 359))
    }

    @Test
    fun `growing back up to the tallest measure is not a change`() {
        watch.change("a", 3640)
        watch.change("a", 359)
        assertEquals(0, watch.change("a", 2000))
        assertEquals(0, watch.change("a", 3640))
    }

    @Test
    fun `growth past the old maximum after a shrink reports only the excess`() {
        watch.change("a", 3640)
        watch.change("a", 359)
        assertEquals(60, watch.change("a", 3700))
    }

    @Test
    fun `another item starts over from its own height`() {
        watch.change("a", 3640)
        assertEquals(0, watch.change("b", 80))
        assertEquals(20, watch.change("b", 100))
        assertEquals(0, watch.change("b", 90))
    }
}
