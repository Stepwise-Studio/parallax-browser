package dev.parallax.browser

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import kotlin.math.pow

/**
 * Native Parallax design tokens. Color values are kept as ARGB ints so their
 * role contrast can be verified in ordinary JVM tests without rendering UI.
 * No web content is styled by these tokens.
 */
@Immutable
internal data class ParallaxPalette(
    val dark: Boolean,
    val canvas: Int,
    val panel: Int,
    val well: Int,
    val pressed: Int,
    val ink: Int,
    val secondary: Int,
    val meta: Int,
    val accent: Int, // neutral action/focus emphasis; no saturated browser chrome
    val onAccent: Int,
    val danger: Int,
    val onDanger: Int,
    val line: Int,
    val glass: Int,
    val glassRim: Int,
    val selectionInk: Int,
    val selectionFill: Int
)

internal val parallaxLight = ParallaxPalette(
    dark = false,
    canvas = 0xfff5f5f7.toInt(), panel = 0xffffffff.toInt(),
    well = 0xffececef.toInt(), pressed = 0xffe0e0e5.toInt(),
    ink = 0xff191a1a.toInt(), secondary = 0xff3f4240.toInt(),
    meta = 0xff414543.toInt(), accent = 0xff333634.toInt(),
    onAccent = 0xffffffff.toInt(), danger = 0xffb42318.toInt(),
    onDanger = 0xffffffff.toInt(), line = 0xffe0e0e3.toInt(),
    glass = 0xfffbfbfa.toInt(), glassRim = 0xffd4d4d4.toInt(),
    selectionInk = 0xff191a1a.toInt(), selectionFill = 0xffcdd1ce.toInt()
)
internal val parallaxDark = ParallaxPalette(
    dark = true,
    canvas = 0xff111113.toInt(), panel = 0xff19191c.toInt(),
    well = 0xff222225.toInt(), pressed = 0xff2a2a2f.toInt(),
    ink = 0xfff7f7f6.toInt(), secondary = 0xffd9dad8.toInt(),
    meta = 0xffd8d9d7.toInt(), accent = 0xffe5e6e4.toInt(),
    onAccent = 0xff191a1a.toInt(), danger = 0xffffb4ad.toInt(),
    onDanger = 0xff450b08.toInt(), line = 0xff363638.toInt(),
    glass = 0xff252627.toInt(), glassRim = 0xff444546.toInt(),
    selectionInk = 0xfff7f7f6.toInt(), selectionFill = 0xff4a4e4b.toInt()
)
internal val LocalParallaxPalette = staticCompositionLocalOf { parallaxLight }
internal val Int.pxColor: Color get() = Color(this)

/** Sizes describe actual layout/hit boxes, not optical icon sizes. */
internal object ParallaxMetrics {
    const val MinTouchDp = 48
    const val ToolGutterDp = 12
    const val ChromeGapDp = 8
    const val ChromeBottomGapDp = 8
    const val ChromeFieldDp = 52
    const val ChromeMaxWidthDp = 560
    const val RestoreWidthDp = 72
    const val IconDp = 20
    const val GlassOpacity = .74f
    const val BrowserActions = 3
    const val EditorSearchDecorationDp = 40
    const val EditorEyeDp = MinTouchDp

    fun addressWidthDp(viewportDp: Int): Int =
        (minOf(viewportDp, ChromeMaxWidthDp) - 2 * ToolGutterDp -
            BrowserActions * MinTouchDp - BrowserActions * ChromeGapDp).coerceAtLeast(0)

    // A single-line 22sp field needs extra room when fonts are enlarged. The
    // composable uses heightIn, so actual text metrics can still grow naturally.
    fun fieldMinHeightDp(fontScale: Float): Int {
        val scale = fontScale.takeIf { it.isFinite() && it > 0f } ?: 1f
        return maxOf(ChromeFieldDp, ceil(22 * scale + 18).toInt())
    }

    // Browsing uses one pill and three independent controls. No tab counter
    // is included in its text budget. The full-width editor is calculated separately.
    fun editorWidthDp(viewportDp: Int): Int =
        (minOf(viewportDp, ChromeMaxWidthDp) - 2 * ToolGutterDp).coerceAtLeast(0)

    fun editorTextWidthDp(viewportDp: Int): Int =
        (editorWidthDp(viewportDp) - EditorSearchDecorationDp - EditorEyeDp - ChromeGapDp)
            .coerceAtLeast(0)

    // Browser row uses 12dp side padding, 18dp decorative search/eye icon
    // and 6dp spacing. Count all of them before choosing a full prompt.
    fun addressTextWidthDp(viewportDp: Int): Int = (addressWidthDp(viewportDp) - 48).coerceAtLeast(0)

    fun shortAddressPrompt(viewportDp: Int, fontScale: Float): Boolean =
        addressTextWidthDp(viewportDp) < 176 * safeFontScale(fontScale)

    fun shortPrivateAddressPrompt(viewportDp: Int, fontScale: Float): Boolean =
        addressTextWidthDp(viewportDp) < 106 * safeFontScale(fontScale)

    fun shortEditorPrompt(availableTextWidthDp: Float, fontScale: Float): Boolean =
        availableTextWidthDp < 184 * safeFontScale(fontScale)

    private fun safeFontScale(fontScale: Float): Float =
        fontScale.takeIf { it.isFinite() && it > 0f }?.coerceAtLeast(1f) ?: 1f
}

internal fun wcagContrast(a: Int, b: Int): Double {
    fun luminance(argb: Int): Double {
        fun linear(channel: Int): Double {
            val value = channel / 255.0
            return if (value <= .04045) value / 12.92 else ((value + .055) / 1.055).pow(2.4)
        }
        return .2126 * linear(argb ushr 16 and 255) +
            .7152 * linear(argb ushr 8 and 255) + .0722 * linear(argb and 255)
    }
    val l1 = luminance(a)
    val l2 = luminance(b)
    return (maxOf(l1, l2) + .05) / (minOf(l1, l2) + .05)
}

/** Conservative contrast envelope for a neutral tint over a webpage. */
internal fun tintOverOpaque(foreground: Int, background: Int, opacity: Float): Int {
    val a = opacity.coerceIn(0f, 1f)
    fun channel(shift: Int): Int {
        val front = (foreground ushr shift) and 255
        val back = (background ushr shift) and 255
        return (front * a + back * (1 - a) + .5f).toInt().coerceIn(0, 255)
    }
    return 0xff000000.toInt() or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}

internal fun parallaxColorScheme(p: ParallaxPalette): ColorScheme {
    val primaryContainer = p.selectionFill.pxColor
    val errorContainer = if (p.dark) Color(0xff512421) else Color(0xffffe0dc)
    val base = if (p.dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = p.accent.pxColor, onPrimary = p.onAccent.pxColor,
        primaryContainer = primaryContainer, onPrimaryContainer = p.ink.pxColor,
        inversePrimary = if (p.dark) parallaxLight.accent.pxColor else parallaxDark.accent.pxColor,
        secondary = p.secondary.pxColor, onSecondary = p.canvas.pxColor,
        secondaryContainer = p.well.pxColor, onSecondaryContainer = p.ink.pxColor,
        tertiary = p.secondary.pxColor, onTertiary = p.canvas.pxColor,
        tertiaryContainer = p.well.pxColor, onTertiaryContainer = p.ink.pxColor,
        background = p.canvas.pxColor, onBackground = p.ink.pxColor,
        surface = p.panel.pxColor, onSurface = p.ink.pxColor, surfaceVariant = p.well.pxColor,
        onSurfaceVariant = p.meta.pxColor, surfaceTint = p.accent.pxColor,
        surfaceBright = p.panel.pxColor, surfaceDim = p.canvas.pxColor,
        surfaceContainerLowest = p.canvas.pxColor, surfaceContainerLow = p.panel.pxColor,
        surfaceContainer = p.panel.pxColor, surfaceContainerHigh = p.well.pxColor,
        surfaceContainerHighest = p.pressed.pxColor,
        inverseSurface = p.ink.pxColor, inverseOnSurface = p.canvas.pxColor,
        outline = p.meta.pxColor, outlineVariant = p.line.pxColor,
        error = p.danger.pxColor, onError = p.onDanger.pxColor,
        errorContainer = errorContainer, onErrorContainer = p.ink.pxColor,
        scrim = Color.Black
    )
}

private fun style(size: Int, lineHeight: Int, weight: FontWeight = FontWeight.Normal,
                  tracking: Float = 0f): TextStyle = TextStyle(
    fontFamily = FontFamily.SansSerif, fontSize = size.sp,
    fontWeight = weight, lineHeight = lineHeight.sp, letterSpacing = tracking.sp
)

internal val parallaxTypography: Typography
    get() = Typography(
        displayLarge = style(34, 40, FontWeight.SemiBold, -.4f),
        displayMedium = style(28, 34, FontWeight.SemiBold, -.3f),
        displaySmall = style(28, 34, FontWeight.SemiBold, -.3f),
        headlineLarge = style(28, 34, FontWeight.SemiBold, -.3f),
        headlineMedium = style(24, 30, FontWeight.SemiBold, -.2f),
        headlineSmall = style(20, 26, FontWeight.SemiBold),
        titleLarge = style(20, 26, FontWeight.SemiBold),
        titleMedium = style(16, 22, FontWeight.Medium),
        titleSmall = style(13, 18, FontWeight.Medium),
        bodyLarge = style(16, 22),
        bodyMedium = style(15, 22),
        bodySmall = style(13, 18),
        labelLarge = style(15, 20, FontWeight.Medium),
        labelMedium = style(13, 18, FontWeight.Medium),
        labelSmall = style(12, 16)
    )

private val parallaxShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
internal fun ParallaxTheme(dark: Boolean, content: @Composable () -> Unit) {
    val palette = if (dark) parallaxDark else parallaxLight
    val scheme = remember(palette) { parallaxColorScheme(palette) }
    val typography = remember { parallaxTypography }
    CompositionLocalProvider(LocalParallaxPalette provides palette) {
        MaterialTheme(colorScheme = scheme,
            typography = typography, shapes = parallaxShapes, content = content)
    }
}
