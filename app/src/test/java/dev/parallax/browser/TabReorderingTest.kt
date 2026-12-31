package dev.parallax.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TabReorderingTest {
    @Test fun movingPreservesAllOtherTabsAndReturnsTheNewIndex() {
        val tabs = mutableListOf("A", "B", "C", "D")
        assertEquals(1, tabs.moveTabBy("C", -1))
        assertEquals(listOf("A", "C", "B", "D"), tabs)
        assertEquals(2, tabs.moveTabBy("C", 1))
        assertEquals(listOf("A", "B", "C", "D"), tabs)
    }

    @Test fun edgesMissingTabsAndInvalidStepsAreNoOps() {
        val tabs = mutableListOf("A", "B", "C")
        assertNull(tabs.moveTabBy("A", -1))
        assertNull(tabs.moveTabBy("C", 1))
        assertNull(tabs.moveTabBy("missing", 1))
        assertNull(tabs.moveTabBy("B", 0))
        assertEquals(listOf("A", "B", "C"), tabs)
    }

    @Test fun longDragsMoveWholeSlotsAndClampAtBothEnds() {
        val tabs = mutableListOf("A", "B", "C", "D")
        assertEquals(2, tabReorderStep(167f, 56f, false))
        assertEquals(-3, tabReorderStep(168f, 56f, true))
        assertEquals(2, tabs.moveTabBy("A", 2))
        assertEquals(listOf("B", "C", "A", "D"), tabs)
        assertEquals(0, tabs.moveTabBy("A", -9))
        assertEquals(3, tabs.moveTabBy("A", 9))
        assertEquals(listOf("B", "C", "D", "A"), tabs)
    }

    @Test fun dragThresholdAndReadingDirectionAreRespected() {
        assertNull(tabReorderStep(-55f, threshold = 56f, rightToLeft = false))
        assertEquals(-1, tabReorderStep(-56f, threshold = 56f, rightToLeft = false))
        assertEquals(1, tabReorderStep(80f, threshold = 56f, rightToLeft = false))
        assertEquals(1, tabReorderStep(-80f, threshold = 56f, rightToLeft = true))
        assertEquals(-1, tabReorderStep(80f, threshold = 56f, rightToLeft = true))
    }

    @Test fun actualGripMovementUsesIntentThenRenderedSlots() {
        assertNull(tabGripReorderStep(10f, 9000f, 300f, 56f, false))
        assertNull(tabGripReorderStep(80f, 0f, Float.NaN, 56f, false))
        assertEquals(1, tabGripReorderStep(84f, 240f, 312f, 56f, false))
        assertEquals(-1, tabGripReorderStep(-200f, 0f, 312f, 56f, false))
        assertEquals(1, tabGripReorderStep(-200f, 0f, 312f, 56f, true))
        assertEquals(2, tabGripReorderStep(370f, 0f, 312f, 56f, false))
        assertEquals(3, tabGripReorderStep(680f, 0f, 312f, 56f, false))
        assertEquals(2, tabGripReorderStep(300f, 750f, 312f, 56f, false))
        assertEquals(1, tabGripReorderStep(300f, -10000f, 312f, 56f, false))
    }
}
