package dev.parallax.browser

import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation

internal data class BrowserSelectionPalette(val inkArgb: Int, val fillArgb: Int) {
    val caret: Color get() = Color(inkArgb)
    val selectionColors: TextSelectionColors get() = TextSelectionColors(caret, Color(fillArgb))

    // Change the selected glyphs' paint, not their contents or the underlying IME offsets.
    fun selectedText(range: TextRange) = VisualTransformation { source ->
        if (range.collapsed || range.min < 0 || range.max > source.length) {
            TransformedText(source, OffsetMapping.Identity)
        } else {
            TransformedText(buildAnnotatedString {
                append(source)
                addStyle(SpanStyle(color = caret), range.min, range.max)
            }, OffsetMapping.Identity)
        }
    }
}

internal fun browserSelection(dark: Boolean): BrowserSelectionPalette =
    if (dark) BrowserSelectionPalette(0xff6ab0ff.toInt(), 0xff173656.toInt())
    else BrowserSelectionPalette(0xff005bc8.toInt(), 0xffddebff.toInt())

internal val LocalBrowserSelection = staticCompositionLocalOf { browserSelection(dark = false) }
