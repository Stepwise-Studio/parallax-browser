package dev.parallax.browser

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class SelectionPaletteTest {
    private fun luminance(color: Int): Double {
        fun linear(shift: Int): Double {
            val channel = (color ushr shift and 255) / 255.0
            return if (channel <= .04045) channel / 12.92 else ((channel + .055) / 1.055).pow(2.4)
        }
        return .2126 * linear(16) + .7152 * linear(8) + .0722 * linear(0)
    }

    private fun contrast(a: Int, b: Int): Double {
        val first = luminance(a)
        val second = luminance(b)
        return (maxOf(first, second) + .05) / (minOf(first, second) + .05)
    }

    @Test fun selectedInkAndCaretRemainLegibleInBothThemes() {
        for ((dark, address, panel) in listOf(
            Triple(true, 0xff141619.toInt(), 0xff181b20.toInt()),
            Triple(false, 0xfff0f4f9.toInt(), 0xffe6edf6.toInt())
        )) {
            val palette = browserSelection(dark)
            assertTrue("Selected text contrast, dark=$dark", contrast(palette.inkArgb, palette.fillArgb) >= 4.5)
            for (surface in listOf(address, panel)) {
                assertTrue("Caret/handle contrast, dark=$dark", contrast(palette.inkArgb, surface) >= 4.5)
            }
        }
    }

    @Test fun selectedTextChangesOnlyPaintAndPreservesReversedSelectionOffsets() {
        val palette = browserSelection(dark = true)
        val original = AnnotatedString("Parallax")
        val rendered = palette.selectedText(TextRange(6, 2)).filter(original)
        assertEquals(original.text, rendered.text.text)
        val paint = rendered.text.spanStyles.single()
        assertEquals(2, paint.start)
        assertEquals(6, paint.end)
        assertEquals(palette.caret, paint.item.color)
        for (index in 0..original.length) {
            assertEquals(index, rendered.offsetMapping.originalToTransformed(index))
            assertEquals(index, rendered.offsetMapping.transformedToOriginal(index))
        }
        assertEquals(original, palette.selectedText(TextRange(2)).filter(original).text)
    }
}
