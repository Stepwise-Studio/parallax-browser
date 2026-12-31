package dev.parallax.browser

import org.junit.Assert.*
import org.junit.Test

class GlassMathTest {
    private val black = 0xff000000.toInt()
    private val white = 0xffffffff.toInt()

    @Test fun chromeAndMenuUseBoundedExactIntersectionNotUnrelatedBand() {
        val web = GlassRect(12, 90, 1092, 2390)
        val chrome = glassPlan(GlassRect(0, 2200, 1104, 2410), web, GlassKind.Chrome)!!
        assertEquals(GlassRect(12, 2200, 1092, 2390), chrome.source)
        assertTrue(chrome.width <= 160 && chrome.height <= 48)
        val menu = glassPlan(GlassRect(55, 1100, 1025, 2200), web, GlassKind.Menu)!!
        assertEquals(GlassRect(55, 1100, 1025, 2200), menu.source)
        assertTrue(menu.width <= 128 && menu.height <= 160)
        assertEquals(null, glassPlan(GlassRect(0, 2400, 500, 2500), web, GlassKind.Menu))
        assertEquals(null, glassPlan(web, web, GlassKind.Menu)) // no full-view menus
        assertEquals(null, glassPlan(web, web, GlassKind.Chrome)) // no full-view chrome
        assertEquals(null, glassPlan(GlassRect(20, 100, 22, 102), web, GlassKind.Chrome))
    }

    @Test fun exactViewDocumentScrollLayoutAndWindowIdentity() {
        val page = Any(); val view = Any()
        val rect = GlassRect(0, 10, 200, 400)
        val original = GlassIdentity(page, view, 7, 0, 12, rect, 3)
        assertTrue(original.matches(GlassIdentity(page, view, 7, 0, 12, rect, 3)))
        assertFalse(original.matches(GlassIdentity(Any(), view, 7, 0, 12, rect, 3)))
        assertFalse(original.matches(GlassIdentity(page, Any(), 7, 0, 12, rect, 3)))
        assertFalse(original.matches(GlassIdentity(page, view, 8, 0, 12, rect, 3)))
        assertFalse(original.matches(GlassIdentity(page, view, 7, 1, 12, rect, 3)))
        assertFalse(original.matches(GlassIdentity(page, view, 7, 0, 13, rect, 3)))
        assertFalse(original.matches(GlassIdentity(page, view, 7, 0, 12, rect.copy(top = 11), 3)))
        assertFalse(original.matches(GlassIdentity(page, view, 7, 0, 12, rect, 4)))
    }

    @Test fun invalidationRejectsLateResultButDoesNotPermitSecondFlight() {
        val gate = GlassFlightGate()
        val first = gate.begin(100L)!!
        assertTrue(gate.accepts(first))
        assertNull(gate.begin(1000L))
        gate.invalidate()
        assertFalse(gate.accepts(first))
        assertTrue(gate.busy)
        assertNull(gate.begin(1000L))
        gate.end(first)
        assertFalse(gate.busy)
        assertNull(gate.begin(339L))
        val second = gate.begin(340L)!!
        gate.end(first)
        assertTrue(gate.accepts(second))
        gate.end(second)
        assertFalse(gate.accepts(second))
    }

    @Test fun removesFineCheckerboardWithoutDestroyingBroadColorBands() {
        val w = 32; val h = 16
        val fine = IntArray(w*h) { i -> if ((i % w + i / w) % 2 == 0) black else white }
        val before = fine.copyOf()
        val output = blurGlass(fine, w, h, GlassKind.Chrome)!!
        assertArrayEquals(before, fine)
        val interior = (4 until h-4).flatMap { y -> (4 until w-4).map { x -> output[y*w+x] and 255 } }
        // <5% checker contrast remains after filter, much less than required 25%.
        assertTrue(interior.maxOrNull()!! - interior.minOrNull()!! <= 13)
        val bands = IntArray(w*h) { i -> if (i % w < w/2) black else white }
        val blurred = blurGlass(bands, w, h, GlassKind.Menu)!!
        val row = blurred.sliceArray((h/2*w) until ((h/2+1)*w)).map { it and 255 }
        assertEquals(0, row.first())
        assertEquals(255, row.last())
        assertTrue(row.count { it in 1..254 } >= 2)
        assertTrue(row.zipWithNext().all { (a,b) -> a <= b })
        assertArrayEquals(IntArray(9) { white }, blurGlass(IntArray(9) { white }, 3, 3, GlassKind.Chrome))
    }

    @Test fun noTransparentCaptureAcceptedAndBoundsAreEnforced() {
        assertNull(blurGlass(intArrayOf(0, white, white, white), 2, 2, GlassKind.Chrome))
        assertThrows(IllegalArgumentException::class.java) { blurGlass(IntArray(161), 161, 1, GlassKind.Chrome) }
        assertThrows(IllegalArgumentException::class.java) { blurGlass(IntArray(161), 1, 161, GlassKind.Menu) }
        assertThrows(IllegalArgumentException::class.java) { blurGlass(IntArray(5), 2, 2, GlassKind.Chrome) }
    }

    @Test fun newNeutralTintHasRealSourceContributionAndContrastEnvelope() {
        for ((base, fg, minimum) in listOf(
            Triple(0xfffbfbfa.toInt(), 0xff18181b.toInt(), .68f),
            Triple(0xff252627.toInt(), 0xfffafafa.toInt(), .74f)
        )) {
            val alpha = glassTintOpacity(base, listOf(fg), minimum)!!
            assertTrue(alpha >= minimum && alpha < .9f)
            for (background in listOf(black, white, 0xffff0000.toInt(), 0xff00ff00.toInt(), 0xff0000ff.toInt()))
                assertTrue(glassContrast(glassComposite(base, background, alpha), fg) >= 4.5)
            val low = glassComposite(base, black, alpha) and 255
            val high = glassComposite(base, white, alpha) and 255
            assertTrue(high - low >= 8)
        }
        assertNull(glassTintOpacity(0xff888888.toInt(), listOf(0xff777777.toInt()), .7f))
    }
}
