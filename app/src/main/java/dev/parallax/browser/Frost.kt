package dev.parallax.browser

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay

internal val night = darkColorScheme(
    primary = Color(0xff78b5ff), onPrimary = Color(0xff07182b),
    primaryContainer = Color(0xff122949), onPrimaryContainer = Color(0xffa3cdff),
    secondary = Color(0xffa5c7ed), secondaryContainer = Color(0xff192638),
    onSecondaryContainer = Color(0xffd5e8ff), tertiary = Color(0xff9abce6),
    background = Color(0xff0c0d0f), surface = Color(0xff101215),
    surfaceVariant = Color(0xff1c2025), surfaceContainer = Color(0xff14171b),
    surfaceContainerHigh = Color(0xff181b20), surfaceContainerHighest = Color(0xff20242b),
    onSurface = Color(0xffeef2f7), onSurfaceVariant = Color(0xffaab4c0),
    outline = Color(0xff798492)
)
internal val day = lightColorScheme(
    primary = Color(0xff155db5), primaryContainer = Color(0xffd6e8ff),
    onPrimaryContainer = Color(0xff0b3465), secondary = Color(0xff405e7d),
    secondaryContainer = Color(0xffdceafa), tertiary = Color(0xff385f8b),
    background = Color(0xfff4f6f9), surface = Color(0xfff9fbfe),
    surfaceContainer = Color(0xffedf2f8), surfaceContainerHigh = Color(0xffe6edf6),
    surfaceContainerHighest = Color(0xffdce5ef), surfaceVariant = Color(0xffe0e8f2)
)

internal data class FrostSample(val image: ImageBitmap, val origin: IntOffset, val area: IntSize)

@Composable
internal fun rememberFrost(page: Page, enabled: Boolean): FrostSample? {
    var sample by remember(page) { mutableStateOf<FrostSample?>(null) }
    val offset = page.scrollOffset
    LaunchedEffect(page, enabled, offset, page.progress) {
        if (!enabled || android.os.Build.VERSION.SDK_INT < 31) {
            sample = null
            return@LaunchedEffect
        }
        // Wait for the page and bar to settle before taking a small local sample.
        delay(90)
        val view = page.live ?: return@LaunchedEffect
        val height = (100 * view.resources.displayMetrics.density).toInt().coerceAtMost(view.height)
        if (!view.isAttachedToWindow || height < 4 || view.width < 4) return@LaunchedEffect
        val top = view.height - height
        val bmp = Bitmap.createBitmap(view.width / 4, height / 4, Bitmap.Config.ARGB_8888)
        AndroidCanvas(bmp).apply {
            scale(bmp.width.toFloat() / view.width, bmp.height.toFloat() / height)
            translate(-view.scrollX.toFloat(), -(view.scrollY + top).toFloat())
            view.draw(this)
        }
        val location = IntArray(2)
        view.getLocationInWindow(location)
        // Web content now fills the viewport underneath the floating controls.
        sample = FrostSample(bmp.asImageBitmap(), IntOffset(location[0], location[1] + top),
            IntSize(view.width, height))
    }
    return sample
}

@Composable
internal fun FrostControl(sample: FrostSample?, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var position by remember { mutableStateOf(IntOffset.Zero) }
    val dark = MaterialTheme.colorScheme.background == night.background
    val ink = MaterialTheme.colorScheme.onSurface
    val base = if (dark) Color(0xff16191e) else Color(0xffeaf0f7)
    val rim = if (dark) Color.White.copy(alpha = .12f) else Color.White.copy(alpha = .60f)
    CompositionLocalProvider(LocalContentColor provides ink) {
        Box(modifier.onGloballyPositioned {
            val point = it.boundsInWindow().topLeft
            position = IntOffset(point.x.toInt(), point.y.toInt())
        }.clip(CircleShape).border(0.5.dp, rim, CircleShape), contentAlignment = Alignment.Center) {
            if (sample != null) {
                Canvas(Modifier.matchParentSize().blur(16.dp)) {
                    drawImage(sample.image, dstOffset = sample.origin - position, dstSize = sample.area)
                }
                Box(Modifier.matchParentSize().background(base.copy(alpha = if (dark) .52f else .64f)))
            } else {
                Box(Modifier.matchParentSize().background(base))
            }
            content()
        }
    }
}
