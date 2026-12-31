package dev.parallax.browser

import android.animation.ValueAnimator
import android.content.Context
import android.database.ContentObserver
import android.graphics.Canvas as AndroidCanvas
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.delay

private fun systemArtMotionEnabled(context: Context) = ValueAnimator.areAnimatorsEnabled() &&
    runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }.getOrDefault(true)

/** Actual mono text grid. No image decode, bitmap cache, gradient or thousands of per-glyph
 * draw calls. Each frame draws at most 25 predecoded strings using one reusable paint. */
private class HomeArtRenderer(private val frames: HomeArtFrames) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textSize = 100f
        style = Paint.Style.FILL
    }
    private val glyphWidth = paint.measureText("M")
    private val rowHeight = 100f * homeArtRowEm
    private val baseline = 82f

    fun draw(canvas: AndroidCanvas, width: Float, height: Float, density: Float,
             frame: Int, light: Boolean) {
        if (width <= 0f || height <= 0f || density <= 0f) return
        val grid = frames.choose(width/density,height/density)
        val contentWidth = glyphWidth * grid.columns
        val contentHeight = rowHeight * grid.rows + 40f
        val scale = minOf(width/contentWidth,height/contentHeight)
        if (!scale.isFinite() || scale <= 0f) return
        // Strict monochrome even if the rest of the browser has an accent theme.
        paint.color = if(light) 0xFF141414.toInt() else 0xFFE9E9E9.toInt()
        val save=canvas.save()
        try {
            canvas.clipRect(0f,0f,width,height)
            canvas.translate((width-contentWidth*scale)/2f,(height-contentHeight*scale)/2f)
            canvas.scale(scale,scale)
            val lines=grid.frame(frame)
            for (i in lines.indices) canvas.drawText(lines[i],0f,20f+baseline+i*rowHeight,paint)
        } finally {
            canvas.restoreToCount(save)
        }
    }
}

private fun loadArt(context: Context, artwork: HomeArtwork, preview: Boolean) =
    runCatching {
        context.assets.open("home-art/${artwork.id}.bin").use { HomeArtFrames.read(it,preview) }
    }.getOrElse { HomeArtFrames.fallback() }

/** Draw the selected ASCII artwork; retains instrumentation tag and pauses offscreen. */
@Composable
internal fun HomeArt(visible: Boolean, lifecycle: Lifecycle, artHeight: Dp,
                     artwork: HomeArtwork = HomeArtwork.Default) {
    val context = LocalContext.current
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    var motionAllowed by remember(context) { mutableStateOf(systemArtMotionEnabled(context)) }
    val phase = remember(artwork) { mutableIntStateOf(0) }
    val renderer = remember(context, artwork) { HomeArtRenderer(loadArt(context,artwork,false)) }
    DisposableEffect(context) {
        val resolver = context.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { motionAllowed = systemArtMotionEnabled(context) }
        }
        val registered = runCatching {
            resolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),false,observer)
        }.isSuccess
        onDispose { if (registered) resolver.unregisterContentObserver(observer) }
    }
    LaunchedEffect(lifecycleState) {
        if (lifecycleState == Lifecycle.State.RESUMED) motionAllowed = systemArtMotionEnabled(context)
    }
    val animated=homeArtShouldAnimate(visible,lifecycleState == Lifecycle.State.RESUMED,motionAllowed)
    LaunchedEffect(animated,artwork) {
        if (!animated) return@LaunchedEffect
        while (true) {
            delay(homeArtFrameMillis)
            if (ValueAnimator.areAnimatorsEnabled()) phase.intValue = (phase.intValue+1)%homeArtPeriod
        }
    }
    val light = MaterialTheme.colorScheme.background.luminance() > .45f
    Canvas(Modifier.fillMaxWidth().height(artHeight).testTag("home-ascii-art")
        .semantics { contentDescription = artwork.title }) {
        drawIntoCanvas {
            renderer.draw(it.nativeCanvas,size.width,size.height,density,
                if (motionAllowed) phase.intValue else 0,light)
        }
    }
}

@Composable
internal fun HomeAsciiArt(visible: Boolean, lifecycle: Lifecycle, artHeight: Dp) =
    HomeArt(visible,lifecycle,artHeight)

/** Tiny static ASCII sample of the actual selected artwork, no observer or animation. */
@Composable
internal fun HomeArtworkPreview(artwork: HomeArtwork, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val renderer = remember(context, artwork) { HomeArtRenderer(loadArt(context,artwork,true)) }
    val light = MaterialTheme.colorScheme.background.luminance() > .45f
    Canvas(modifier) {
        drawIntoCanvas { renderer.draw(it.nativeCanvas,size.width,size.height,density,0,light) }
    }
}
