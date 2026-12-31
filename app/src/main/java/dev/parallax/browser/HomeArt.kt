package dev.parallax.browser

import android.animation.ValueAnimator
import android.content.Context
import android.database.ContentObserver
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.delay

private fun systemArtMotionEnabled(context: Context) = ValueAnimator.areAnimatorsEnabled() &&
    runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }.getOrDefault(true)

@Composable
internal fun HomeAsciiArt(visible: Boolean, lifecycle: Lifecycle, artHeight: Dp) {
    val context = LocalContext.current
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    var motionAllowed by remember(context) { mutableStateOf(systemArtMotionEnabled(context)) }
    val phase = remember { mutableIntStateOf(0) }

    DisposableEffect(context) {
        val resolver = context.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { motionAllowed = systemArtMotionEnabled(context) }
        }
        val registered = runCatching {
            resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
                false, observer)
        }.isSuccess
        onDispose { if (registered) resolver.unregisterContentObserver(observer) }
    }
    LaunchedEffect(lifecycleState) {
        if (lifecycleState == Lifecycle.State.RESUMED) motionAllowed = systemArtMotionEnabled(context)
    }
    val animated = homeArtShouldAnimate(visible, lifecycleState == Lifecycle.State.RESUMED, motionAllowed)
    LaunchedEffect(animated) {
        if (!animated) return@LaunchedEffect
        while (true) {
            delay(homeArtFrameMillis)
            if (ValueAnimator.areAnimatorsEnabled()) phase.intValue = (phase.intValue + 1) % homeArtPeriod
        }
    }

    val colors = MaterialTheme.colorScheme
    val ink = lerp(colors.onBackground, colors.primary, .27f).toArgb()
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE } }
    // This is decorative, so expose no text or image description to accessibility services.
    Canvas(Modifier.fillMaxWidth().height(artHeight).testTag("home-ascii-art")) {
        paint.textSize = minOf(size.width / 24f, size.height / 11f).coerceIn(7f * density, 16f * density)
        paint.color = ink
        val glyphWidth = paint.measureText("M")
        val lineHeight = paint.fontMetrics.descent - paint.fontMetrics.ascent
        if (size.width < glyphWidth || size.height < lineHeight) return@Canvas
        val columns = (size.width / glyphWidth).toInt().coerceIn(1, 46)
        val rows = (size.height / lineHeight).toInt().coerceIn(1, 10)
        val left = (size.width - columns * glyphWidth) / 2
        val firstBaseline = (size.height - rows * lineHeight) / 2 - paint.fontMetrics.ascent
        val layout = homeArtFrame(columns, rows, if (motionAllowed) phase.intValue else 0)
        drawIntoCanvas { canvas ->
            for ((row, line) in layout.withIndex()) for ((column, value) in line.withIndex()) {
                if (value == ' ') continue
                paint.alpha = when (value) {
                    'o', '*' -> 232
                    '.', ':' -> 115
                    else -> 171
                }
                canvas.nativeCanvas.drawText(line, column, column + 1,
                    left + column * glyphWidth, firstBaseline + row * lineHeight, paint)
            }
        }
    }
}
