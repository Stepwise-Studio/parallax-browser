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
import androidx.compose.foundation.layout.*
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

/** The page is laid out in the system-safe region. Recreate only its coarse
 * leading-edge colour palette in the status inset, never the pixels of text or
 * controls hiding under the clock. Both samples are bounded, transient, normal
 * browsing only; no screenshot, URL or pixel data goes into storage or logs. */
@Composable
internal fun BoxScope.BrowserStatusStrip(
    window: Window, page: Page?, darkTheme: Boolean, gestureBottom: Boolean
) {
    val density = LocalDensity.current
    val statusPixels = WindowInsets.safeDrawing.getTop(density)
    val navigationPixels = WindowInsets.navigationBars.getBottom(density)
    val keyboardVisible = WindowInsets.ime.getBottom(density) > navigationPixels
    val viewport = LocalConfiguration.current
    val background = LocalParallaxPalette.current.canvas
    val fallback = StatusTreatment(darkIcons = !darkTheme)
    val capturedView = page?.live
    val generation = page?.visualGeneration
    var focused by remember(window) { mutableStateOf(window.decorView.hasWindowFocus()) }
    DisposableEffect(window) {
        val decor = window.decorView
        val listener = android.view.ViewTreeObserver.OnWindowFocusChangeListener { focused = it }
        decor.viewTreeObserver.addOnWindowFocusChangeListener(listener)
        focused = decor.hasWindowFocus()
        onDispose {
            if (decor.viewTreeObserver.isAlive)
                decor.viewTreeObserver.removeOnWindowFocusChangeListener(listener)
        }
    }
    var topColors by remember(page, page?.address, capturedView, generation, focused, darkTheme) {
        mutableStateOf<List<Int>?>(null)
    }
    var bottomTreatment by remember(page, page?.address, capturedView, generation, focused, darkTheme) {
        mutableStateOf(fallback)
    }
    val topTreatment = topColors?.let { statusTreatment(it.toIntArray()) } ?: fallback

    LaunchedEffect(page, page?.address, page?.navigation?.phase, page?.progress, page?.scrollOffset,
        page?.compact, capturedView, generation, focused, statusPixels, navigationPixels,
        gestureBottom, keyboardVisible, viewport.screenWidthDp, viewport.screenHeightDp, darkTheme) {
        fun reset() {
            topColors = null
            bottomTreatment = fallback
        }
        val owner = page
        val web = capturedView
        val stamp = generation
        if (owner == null || web == null || stamp == null) {
            reset()
            return@LaunchedEffect
        }
        val activity = owner.integration.activity
        fun current(): Boolean =
            // Ownership must be checked BEFORE touching the provider: release()
            // revokes the generation and clears live before it destroys the view.
            // Compose key cancellation cannot fence a callback in that same turn.
            owner.ownsVisualDocument(web, stamp) && owner.integration.current === owner &&
                owner.integration.webActionsAllowed && !owner.library.siteDataStatus.value.running &&
                !privateSession && focused && !activity.isFinishing && !activity.isDestroyed &&
                activity.hasWindowFocus() &&
                activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0 &&
                web.isAttachedToWindow && web.isShown && web.width >= 4 && web.height >= 2

        delay(120)
        if (!current()) {
            reset()
            return@LaunchedEffect
        }
        val sampled = withTimeoutOrNull(900) {
            if (!awaitStatusVisualState(web, ::current)) return@withTimeoutOrNull false
            delay(32)
            if (!current()) return@withTimeoutOrNull false
            val location = IntArray(2)
            web.getLocationInWindow(location)
            val width = web.width
            val height = web.height
            val scrollX = web.scrollX
            val scrollY = web.scrollY
            val decor = window.decorView
            val windowWidth = decor.width
            val windowHeight = decor.height

            // PixelCopy may finish after navigation, clipping, an overlay or
            // renderer loss. Decode/publish only the exact captured geometry.
            fun currentGeometry(): Boolean {
                if (!current() || web.width != width || web.height != height ||
                    web.scrollX != scrollX || web.scrollY != scrollY ||
                    decor.width != windowWidth || decor.height != windowHeight) return false
                val now = IntArray(2)
                web.getLocationInWindow(now)
                return now.contentEquals(location)
            }
            // Sample a shallow band from the first visible row, rather than
            // copying the viewport or the status overlay that we drew ourselves.
            val band = with(density) { 4.dp.roundToPx() }.coerceIn(1, height)
            if (statusPixels > 0) {
                val src = Rect(location[0], location[1], location[0] + width, location[1] + band)
                val pixels = copyColors(window, src, 24, 2, ::currentGeometry)
                if (!currentGeometry()) return@withTimeoutOrNull false
                // A second row reduces single-pixel noise, while averaging
                // into 24 broad swatches removes fine detail.
                topColors = pixels?.let { values ->
                    (0 until 24).map { i -> averageArgb(values[i], values[i + 24]) }
                }
            }
            if (gestureBottom && !keyboardVisible && navigationPixels > 0) {
                val center = windowWidth / 2
                val radius = with(density) { 76.dp.roundToPx() }.coerceAtMost(center)
                val bottom = windowHeight
                val top = (bottom - navigationPixels).coerceAtLeast(0)
                if (radius > 0 && top < bottom) {
                    val previousShade = bottomTreatment.shade
                    val src = Rect(center - radius, top, center + radius, bottom)
                    val pixels = copyColors(window, src, 16, 3, ::currentGeometry)
                    if (!currentGeometry()) return@withTimeoutOrNull false
                    bottomTreatment = pixels?.let { statusTreatment(it, alreadyShaded = previousShade) }
                        ?: protectedStatus
                }
            } else bottomTreatment = fallback
            true
        } == true
        if (!sampled) reset()
    }

    val nav = if (page != null && gestureBottom && !keyboardVisible) bottomTreatment else fallback
    SideEffect {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = topTreatment.darkIcons
            isAppearanceLightNavigationBars = nav.darkIcons
        }
    }
    if (page != null && statusPixels > 0) {
        val colors = topColors?.map { Color(it) }.orEmpty()
        Canvas(Modifier.align(Alignment.TopCenter).fillMaxWidth()
            .height(with(density) { statusPixels.toDp() })) {
            if (colors.size > 1) drawRect(Brush.horizontalGradient(colors))
            else drawRect(colors.firstOrNull() ?: Color(background))
            if (topTreatment.shade) drawRect(Color.Black.copy(alpha = shadeOpacity))
        }
    }
    // Retain the transparent gesture edge when its icons are readable. For mixed
    // backgrounds/failed sampling, shade only the OS navigation strip, not any
    // controls or page area above it. Never apply a shade to the private view.
    if (page != null && gestureBottom && !keyboardVisible && nav.shade && navigationPixels > 0) {
        Canvas(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .height(with(density) { navigationPixels.toDp() })) {
            drawRect(Color.Black.copy(alpha = shadeOpacity))
        }
    }
}

internal fun averageArgb(a: Int, b: Int): Int {
    fun channel(shift: Int) = (((a ushr shift and 255) + (b ushr shift and 255) + 1) / 2) shl shift
    return 0xff000000.toInt() or channel(16) or channel(8) or channel(0)
}

/** Success always requires the real provider callback for the still-current document. */
internal suspend fun awaitStatusVisualState(view: WebView, current: () -> Boolean): Boolean =
    suspendCancellableCoroutine { continuation ->
        if (!current()) {
            continuation.resume(false)
            return@suspendCancellableCoroutine
        }
        try {
            view.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    if (continuation.isActive) continuation.resume(current())
                }
            })
        } catch (_: IllegalStateException) {
            // A renderer can invalidate its native peer before the main-thread
            // render-process-gone callback reaches Page.release(). A failed
            // registration is not a visual completion and must never sample.
            if (continuation.isActive) continuation.resume(false)
        }
    }

private suspend fun copyColors(window: Window, src: Rect, width: Int, height: Int,
                               current: () -> Boolean): IntArray? {
    if (!current()) return null
    // Rect must stay inside the actual window. Never broaden the sampled area
    // to screen capture or save a full-resolution intermediate.
    val decor = window.decorView
    if (src.left < 0 || src.top < 0 || src.right > decor.width ||
        src.bottom > decor.height || src.width() < 1 || src.height() < 1) return null
    val bitmap = try { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) }
    catch (_: RuntimeException) { return null }
    catch (_: OutOfMemoryError) { return null }
    return suspendCancellableCoroutine { continuation ->
        try {
            PixelCopy.request(window, src, bitmap, { result ->
                try {
                    if (continuation.isActive) {
                        val colors = if (current() && result == PixelCopy.SUCCESS) IntArray(width * height).also {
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
}
