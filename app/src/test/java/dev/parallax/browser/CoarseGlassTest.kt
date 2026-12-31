package dev.parallax.browser

import org.junit.Assert.*
import org.junit.Test

class CoarseGlassTest {
    @Test fun keepsSolidColorsAndTinyDimensions() {
        val color = 0xff172135.toInt()
        val source = IntArray(6) { color }
        assertArrayEquals(source, coarseGlass(source, 3, 2))
        assertArrayEquals(intArrayOf(color), coarseGlass(intArrayOf(color), 1, 1))
    }
    @Test fun softensHighContrastOnceForAllControls() {
        val black = 0xff000000.toInt()
        val white = 0xffffffff.toInt()
        val source = IntArray(9) { black }; source[4] = white
        val before = source.copyOf()
        val filtered = coarseGlass(source, 3, 3)
        assertArrayEquals(before, source)
        assertEquals(0xff1c1c1c.toInt(), filtered[4])
        assertEquals(0xff1c1c1c.toInt(), filtered[0])
    }
    @Test(expected = IllegalArgumentException::class)
    fun rejectsUnboundedSample() { coarseGlass(IntArray(97), 97, 1) }
}
