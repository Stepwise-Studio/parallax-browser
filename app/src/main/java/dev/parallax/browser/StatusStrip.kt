package dev.parallax.browser

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Window
import android.view.WindowManager
import android.webkit.WebView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.pow
import kotlin.math.roundToInt

internal data class StatusTreatment(val darkIcons: Boolean, val shade: Boolean = false)
private val protectedStatus = StatusTreatment(darkIcons = false, shade = true)
private const val shadeOpacity = .57f

internal fun statusTreatment(pixels: IntArray, alreadyShaded: Boolean = false): StatusTreatment {
    if (pixels.isEmpty()) return protectedStatus

    fun linear(component: Int): Double {
        // PixelCopy sees the protective shade too. Recover the page color rather than
        // letting that shade bias the next decision and oscillate between treatments.
        val corrected = if (alreadyShaded)
            (component / (1f - shadeOpacity)).roundToInt().coerceAtMost(255) else component
        val value = corrected / 255.0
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
    val viewport = LocalConfiguration.current
    var treatment by remember(page, page?.address) { mutableStateOf(protectedStatus) }

    LaunchedEffect(page, page?.address, page?.progress, page?.scrollOffset, statusPixels,
        viewport.screenWidthDp, viewport.screenHeightDp) {
        if (page == null || statusPixels <= 0) return@LaunchedEffect
        // Use the app's actual rendered window, not a software draw of WebView, which
        // can paint its fallback background when the notch or viewport changes.
        delay(100)
        val web = page.live ?: return@LaunchedEffect
        val shaded = treatment.shade
        treatment = withTimeoutOrNull(900) {
            sampleStatus(window, web, statusPixels, shaded)
        } ?: protectedStatus
    }

    val darkIcons = if (page == null) !darkTheme else treatment.darkIcons
    SideEffect {
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = darkIcons
    }

    if (page != null && treatment.shade && statusPixels > 0) {
        val band = with(density) { statusPixels.toDp() }
        Canvas(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(band + 10.dp)) {
            val end = (statusPixels / size.height).coerceIn(0f, 1f)
            val shade = Color.Black.copy(alpha = shadeOpacity)
            // Protect readable white time/status icons on mixed backgrounds, fading below them.
            drawRect(Brush.verticalGradient(0f to shade, end to shade, 1f to Color.Transparent))
        }
    }
}

private suspend fun sampleStatus(window: Window, view: WebView, statusHeight: Int,
                                 shaded: Boolean): StatusTreatment {
    if (!view.isAttachedToWindow || view.width < 1 || view.height < statusHeight ||
        window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
        return protectedStatus
    }
    suspendCancellableCoroutine<Unit> { continuation ->
        view.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) {
                if (continuation.isActive) continuation.resume(Unit)
            }
        })
    }
    // The callback means the page is ready to draw; sample after the next frame was queued.
    delay(24)
    if (!view.isAttachedToWindow) return protectedStatus
    val location = IntArray(2)
    view.getLocationInWindow(location)
    val src = Rect(location[0], location[1], location[0] + view.width, location[1] + statusHeight)
    val width = 32
    val height = 6
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val pixels = suspendCancellableCoroutine<IntArray?> { continuation ->
        try {
            PixelCopy.request(window, src, bitmap, { result ->
                try {
                    if (continuation.isActive) {
                        val colors = if (result == PixelCopy.SUCCESS) IntArray(width * height).also {
                            bitmap.getPixels(it, 0, width, 0, 0, width, height)
                        } else null
                        continuation.resume(colors)
                    }
                } finally { bitmap.recycle() }
            }, Handler(Looper.getMainLooper()))
        } catch (_: IllegalArgumentException) {
            bitmap.recycle()
            if (continuation.isActive) continuation.resume(null)
        }
    }
    return pixels?.let { statusTreatment(it, alreadyShaded = shaded) } ?: protectedStatus
}
