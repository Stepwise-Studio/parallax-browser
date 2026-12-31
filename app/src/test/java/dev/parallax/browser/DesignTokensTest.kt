package dev.parallax.browser

import org.junit.Assert.*
import org.junit.Test

class DesignTokensTest {
    @Test
    fun fieldAndActionLayoutHaveRealSpaceAtPhoneWidths() {
        assertEquals(48, ParallaxMetrics.MinTouchDp)
        assertEquals(72, ParallaxMetrics.RestoreWidthDp)
        assertEquals(168, ParallaxMetrics.addressWidthDp(360))
        assertEquals(201, ParallaxMetrics.addressWidthDp(393))
        assertEquals(128, ParallaxMetrics.addressWidthDp(320))
        assertEquals(368, ParallaxMetrics.addressWidthDp(600))
        assertEquals(336, ParallaxMetrics.editorWidthDp(360))
        assertEquals(369, ParallaxMetrics.editorWidthDp(393))
        assertEquals(240, ParallaxMetrics.editorTextWidthDp(360))
        assertEquals(273, ParallaxMetrics.editorTextWidthDp(393))
        assertEquals(52, ParallaxMetrics.fieldMinHeightDp(1f))
        assertTrue(ParallaxMetrics.fieldMinHeightDp(2f) >= 62)
        assertTrue(ParallaxMetrics.shortAddressPrompt(320, 1.3f))
        assertTrue(ParallaxMetrics.shortAddressPrompt(360, 1f))
        assertEquals(153, ParallaxMetrics.addressTextWidthDp(393))
        assertTrue(ParallaxMetrics.shortAddressPrompt(393, 1f))
        assertFalse(ParallaxMetrics.shortAddressPrompt(432, 1f))
        assertTrue(ParallaxMetrics.shortPrivateAddressPrompt(320, 1.3f))
        assertFalse(ParallaxMetrics.shortPrivateAddressPrompt(393, 1f))
        assertTrue(ParallaxMetrics.shortAddressPrompt(393, 1.3f))
        assertFalse(ParallaxMetrics.shortEditorPrompt(240f, 1f))
        assertTrue(ParallaxMetrics.shortEditorPrompt(200f, 1.3f))
        for (width in listOf(320, 360, 393, 600)) {
            val available = minOf(width, ParallaxMetrics.ChromeMaxWidthDp) - 2 * ParallaxMetrics.ToolGutterDp
            assertEquals(available, ParallaxMetrics.addressWidthDp(width) +
                ParallaxMetrics.BrowserActions * (ParallaxMetrics.MinTouchDp + ParallaxMetrics.ChromeGapDp))
        }
    }

    @Test
    fun paletteContrastHoldsOnCanvasAndWorstTintEnvelopes() {
        for (palette in listOf(parallaxLight, parallaxDark)) {
            val backdrop = if (palette.dark) 0xffffffff.toInt() else 0xff000000.toInt()
            val glassWorst = tintOverOpaque(palette.glass, backdrop, ParallaxMetrics.GlassOpacity)
            for (foreground in listOf(palette.ink, palette.secondary, palette.meta, palette.accent)) {
                assertTrue("Canvas contrast", wcagContrast(foreground, palette.canvas) >= 4.5)
                assertTrue("Glass contrast", wcagContrast(foreground, glassWorst) >= 4.5)
            }
            assertTrue(wcagContrast(palette.selectionInk, palette.selectionFill) >= 4.5)
            assertTrue(wcagContrast(palette.danger, palette.canvas) >= 4.5)
            assertTrue(wcagContrast(palette.accent, palette.onAccent) >= 4.5)
            assertTrue(wcagContrast(palette.selectionInk, glassWorst) >= 4.5)
            for (value in listOf(palette.ink, palette.secondary, palette.meta, palette.accent,
                palette.selectionInk, palette.selectionFill)) {
                val channels = listOf(value ushr 16 and 255, value ushr 8 and 255, value and 255)
                assertTrue("Neutral roles must not reintroduce saturated focus/selection blue",
                    channels.max() - channels.min() <= 8)
            }
            assertEquals(palette.selectionInk, browserSelection(palette.dark).inkArgb)
            assertEquals(palette.selectionFill, browserSelection(palette.dark).fillArgb)
        }
    }
}
