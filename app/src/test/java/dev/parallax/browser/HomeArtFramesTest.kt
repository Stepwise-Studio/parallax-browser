package dev.parallax.browser

import org.junit.Assert.*
import org.junit.Test

class HomeArtFramesTest {
    @Test fun orbitUsesFixedAsciiCellsEvenAtACompactWidth() {
        for (width in listOf(16, 24, 46)) {
            val compact = homeArtFrame(width, 9, 0)
            assertEquals(9, compact.size)
            assertTrue(compact.all { it.length == width })
            assertTrue(compact.joinToString("").count { it != ' ' } > 10)
            assertTrue(compact.all { line -> line.all { it.code in 32..126 } })
        }
    }

    @Test fun motionIsDeterministicPeriodicAndSubtle() {
        val still = homeArtFrame(45, 10, 0)
        val later = homeArtFrame(45, 10, 16)
        assertEquals(still, homeArtFrame(45, 10, homeArtPeriod))
        assertEquals(later, homeArtFrame(45, 10, 16))
        val changed = still.zip(later).sumOf { (a, b) -> a.zip(b).count { (x, y) -> x != y } }
        assertTrue("The moving parts should change a small portion of the artwork", changed in 1..42)
    }

    @Test fun motionRequiresVisibilityForegroundAndSystemPermission() {
        for (visible in listOf(false, true))
            for (resumed in listOf(false, true))
                for (system in listOf(false, true)) {
                    assertEquals(visible && resumed && system, homeArtShouldAnimate(visible, resumed, system))
                }
    }
}
