package dev.parallax.browser

import org.junit.Assert.*
import org.junit.Test

class MenuDetentPolicyTest {
    @Test fun panelAnchorsAboveChromeUsesWidthCapAndWindowOrigin() {
        val viewport = GlassRect(20, 100, 1100, 2400)
        val chrome = GlassRect(40, 2200, 1080, 2340)
        val panel = menuGeometry(viewport, chrome, 3f, false)!!
        assertEquals(876, panel.width)
        assertEquals(2176, panel.bottom)
        assertEquals(1440, panel.height)
        assertEquals(1064, panel.right) // 12dp safe margin clamps to viewport
        val rtl = menuGeometry(viewport, chrome, 3f, true)!!
        assertEquals(56, rtl.left)
        assertEquals(panel.bottom, rtl.bottom)
        assertEquals(panel.height, rtl.height)
    }
    @Test fun adaptsToShortLandscapeAndRejectsUnknownImpossibleGeometry() {
        val viewport = GlassRect(17, 90, 1017, 510)
        val chrome = GlassRect(29, 350, 1005, 486)
        val actual = menuGeometry(viewport, chrome, 2f, false)!!
        assertEquals(334, actual.bottom)
        assertEquals(220, actual.height)
        assertEquals(null, menuGeometry(viewport, chrome.copy(top = 120), 2f, false))
        assertEquals(null, menuGeometry(viewport, chrome, Float.NaN, false))
    }
    @Test fun directMeaningfulDragOrIntentionalFlickOnly() {
        assertFalse(menuTargetExpanded(false, 200f, 200f, 600f, -4000f, 1f))
        assertFalse(menuTargetExpanded(false, 207f, 200f, 600f, -4000f, 1f))
        assertTrue(menuTargetExpanded(false, 220f, 200f, 600f, -700f, 1f))
        assertTrue(menuTargetExpanded(false, 345f, 200f, 600f, 0f, 1f))
        assertTrue(menuTargetExpanded(true, 595f, 200f, 600f, 4000f, 1f))
        assertFalse(menuTargetExpanded(true, 580f, 200f, 600f, 700f, 1f))
        assertFalse(menuTargetExpanded(true, 450f, 200f, 600f, 0f, 1f))
        assertTrue(menuTargetExpanded(true, Float.NaN, 200f, 600f, 0f, 1f))
    }
}
