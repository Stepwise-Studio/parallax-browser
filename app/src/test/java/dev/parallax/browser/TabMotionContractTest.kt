package dev.parallax.browser

import org.junit.Assert.*
import org.junit.Test

class TabMotionContractTest {
    @Test fun shortTouchesAndFlingsDoNotAccidentallyClose() {
        assertFalse(tabSwipeCloses(0f, -5000f, 600f, 64f))
        assertFalse(tabSwipeCloses(-12f, -5000f, 600f, 64f))
        assertFalse(tabSwipeCloses(-25f, 400f, 600f, 64f))
        assertFalse(tabSwipeCloses(Float.NaN, -600f, 600f, 64f))
        assertFalse(tabSwipeCloses(-100f, 0f, Float.POSITIVE_INFINITY, 64f))
        assertFalse(tabSwipeCloses(-100f, 0f, 600f, Float.NaN))
    }
    @Test fun meaningfulDistanceOrDeliberateFlickCloses() {
        assertTrue(tabSwipeCloses(-100f, 0f, 600f, 64f))
        assertTrue(tabSwipeCloses(-35f, -700f, 600f, 64f))
        assertTrue(tabSwipeCloses(-65f, 0f, 240f, 64f))
    }

    @Test fun regrabbingInvalidatesPendingCloseAndLateCompletion() {
        val gate = TabCloseMotionGate()
        val moving = gate.start(remove = true)!!
        assertTrue(gate.pending)
        assertNull(gate.start(remove = true))
        gate.interrupt()
        assertFalse(gate.pending)
        assertFalse(gate.isCurrent(moving))
        assertFalse(gate.finish(moving))
        val returning = gate.start(remove = false)!!
        assertTrue(gate.isCurrent(returning))
        assertFalse(gate.finish(returning))
        assertFalse(gate.committed)
    }

    @Test fun onlyOneUninterruptedOffscreenCompletionCanRemove() {
        val gate = TabCloseMotionGate()
        val returning = gate.start(remove = false)!!
        val leaving = gate.start(remove = true)!!
        assertFalse(gate.finish(returning))
        assertTrue(gate.finish(leaving))
        assertTrue(gate.committed)
        assertFalse(gate.pending)
        assertFalse(gate.finish(leaving))
        gate.interrupt()
        assertNull(gate.start(remove = true))
        assertNull(gate.start(remove = false))
    }

    @Test fun acceptedCloseSurvivesLazyItemDisposalUntilLogicalRemoval() {
        val registry = TabMotionRegistry(::TabCloseMotionGate)
        val first = registry.forId("A")
        val exit = first.start(remove = true)!!
        // User pages several slots away. A is no longer a composed item, but
        // remains a logical tab until its accepted animation completes.
        registry.forId("D")
        assertTrue(registry.retain(setOf("A", "B", "C", "D")).isEmpty())
        assertSame(first, registry.forId("A"))
        assertTrue(first.finish(exit))
        assertFalse(first.finish(exit))
        assertEquals(listOf(first), registry.retain(setOf("B", "C", "D")))
        assertNotSame(first, registry.forId("A"))
    }

    @Test fun recomposedStableIdCanRegrabAndCancelAcceptedClose() {
        val registry = TabMotionRegistry(::TabCloseMotionGate)
        val beforeDisposal = registry.forId("A")
        val oldExit = beforeDisposal.start(remove = true)!!
        registry.forId("C")
        // Returning to A composes a new card around the same owner, not a
        // second independent close flight.
        val regrabbed = registry.forId("A")
        assertSame(beforeDisposal, regrabbed)
        regrabbed.interrupt()
        assertFalse(beforeDisposal.finish(oldExit))
        assertFalse(regrabbed.committed)
        val newExit = regrabbed.start(remove = true)!!
        assertTrue(regrabbed.finish(newExit))
        assertFalse(regrabbed.finish(newExit))
    }
}
