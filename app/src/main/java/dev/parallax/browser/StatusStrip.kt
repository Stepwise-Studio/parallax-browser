package dev.parallax.browser

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.view.Window
import android.webkit.WebView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import kotlinx.coroutines.delay
import kotlin.math.pow

internal data class StatusTreatment(val darkIcons: Boolean, val shade: Boolean = false)
private val protectedStatus = StatusTreatment(darkIcons = false, shade = true)

internal fun statusTreatment(pixels: IntArray): StatusTreatment {
    if (pixels.isEmpty()) return protectedStatus

    fun linear(component: Int): Double {
        val value = component / 255.0
        return if (value <= .04045) value / 12.92 else ((value + .055) / 1.055).pow(2.4)
    }

    var lo = 1.0
    var hi = 0.0
    for (pixel in pixels) {
        val luma = .2126 * linear(pixel ushr 16 and 255) +
            .7152 * linear(pixel ushr 8 and 255) + .0722 * linear(pixel and 255)
        lo = minOf(lo, luma)
        hi = maxOf(hi, luma)
    }
    val darkContrast = (lo + .05) / .05
    val lightContrast = 1.05 / (hi + .05)
    return when {
        darkContrast >= 4.5 && darkContrast >= lightContrast -> StatusTreatment(darkIcons = true)
        lightContrast >= 4.5 -> StatusTreatment(darkIcons = false)
        else -> protectedStatus
    }
}

@Composable
internal fun BoxScope.BrowserStatusStrip(window: Window, page: Page?, darkTheme: Boolean) {
    val density = LocalDensity.current
    val statusPixels = WindowInsets.statusBars.getTop(density)
    val background = MaterialTheme.colorScheme.background.toArgb()
    val viewport = LocalConfiguration.current
    var treatment by remember(page, page?.address) { mutableStateOf(protectedStatus) }

    LaunchedEffect(page, page?.address, page?.progress, page?.scrollOffset, statusPixels,
        viewport.screenWidthDp, viewport.screenHeightDp, background) {
        if (page == null || statusPixels <= 0) return@LaunchedEffect
        // Sample settled WebView content, not the scrim or system icons; the sample stays local.
        delay(100)
        val web = page.live ?: return@LaunchedEffect
        treatment = sampleStatus(web, statusPixels, background)
    }

    val darkIcons = if (page == null) !darkTheme else treatment.darkIcons
    SideEffect {
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = darkIcons
    }

    if (page != null && treatment.shade && statusPixels > 0) {
        val band = with(density) { statusPixels.toDp() }
        Canvas(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(band + 10.dp)) {
            val end = (statusPixels / size.height).coerceIn(0f, 1f)
            val shade = Color.Black.copy(alpha = .57f)
            // Protect readable white time/status icons on mixed backgrounds, fading below them.
            drawRect(Brush.verticalGradient(0f to shade, end to shade, 1f to Color.Transparent))
        }
    }
}

private fun sampleStatus(view: WebView, statusHeight: Int, background: Int): StatusTreatment {
    if (!view.isAttachedToWindow || view.width < 1 || view.height < statusHeight) return protectedStatus
    val width = 32
    val height = 6
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    return try {
        bitmap.eraseColor(background)
        AndroidCanvas(bitmap).apply {
            scale(width.toFloat() / view.width, height.toFloat() / statusHeight)
            translate(-view.scrollX.toFloat(), -view.scrollY.toFloat())
            view.draw(this)
        }
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        statusTreatment(pixels)
    } finally {
        bitmap.recycle()
    }
}
