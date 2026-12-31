package dev.parallax.browser

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.webkit.WebView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.roundToInt

internal data class FrostSample(
    val image: ImageBitmap, val origin: IntOffset, val area: IntSize,
    internal val identity: GlassIdentity,
    internal val isCurrent: () -> Boolean
)

internal data class FrostInput(
    val page: Page, val visualGeneration: Long, val eligible: Boolean,
    val menuOpen: Boolean, val chromeBounds: IntRect?
)

private fun IntRect.glassRect() = GlassRect(left, top, right, bottom)

private fun WebView.windowRect(): GlassRect? {
    if (!isAttachedToWindow || !isShown || width < 4 || height < 4) return null
    val location = IntArray(2)
    getLocationInWindow(location)
    return GlassRect(location[0], location[1], location[0] + width, location[1] + height)
}

/** One main-thread-owned coordinator for the browser shell, not one per pill.
 * UI state is fenced before touching WebView, after filtering and on draw.
 * Samples are transient blurred pixels; never stored or logged. */
internal class FrostController internal constructor(
    private val activity: MainActivity,
    private val scope: CoroutineScope,
    private val currentInput: () -> FrostInput
) {
    private var chrome by mutableStateOf<FrostSample?>(null)
    private var menu by mutableStateOf<FrostSample?>(null)
    private var menuPrepared by mutableStateOf(false)
    private val gate = GlassFlightGate()
    private var closed = false
    private var lastInput: FrostInput? = null
    private var lastOffsetAt = SystemClock.elapsedRealtime()
    private var lastOffset: Pair<Int, Int>? = null
    private var lastIdentity: GlassIdentity? = null
    internal var layoutRevision by mutableLongStateOf(0L)
        private set
    internal var focused by mutableStateOf(activity.hasWindowFocus())
        private set
    internal var resumed by mutableStateOf(activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        private set

    private fun identity(input: FrostInput = currentInput()): GlassIdentity? {
        val page = input.page
        val view = page.live ?: return null
        if (closed || !input.eligible || !resumed || !focused || privateSession ||
            activity.isFinishing || activity.isDestroyed || !activity.hasWindowFocus() ||
            !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0 ||
            page.integration.current !== page || page.visualGeneration != input.visualGeneration || page.navigation.phase != NavigationPhase.Ready ||
            page.progress != 100 || documentKey(page.address) == null ||
            documentKey(page.address) != view.url?.let(::documentKey)) return null
        val rect = view.windowRect() ?: return null
        val decor = activity.window.decorView
        if (rect.left < 0 || rect.top < 0 || rect.right > decor.width || rect.bottom > decor.height)
            return null
        return GlassIdentity(page, view, input.visualGeneration, view.scrollX, view.scrollY, rect, layoutRevision)
    }

    private fun displayable(stamp: GlassIdentity, kind: GlassKind): Boolean {
        val input = currentInput()
        val now = identity(input) ?: return false
        return stamp.matches(now) && (kind == GlassKind.Chrome || menuPrepared && input.menuOpen)
    }

    private fun accepts(stamp: GlassIdentity, kind: GlassKind, preopen: Boolean = false): Boolean {
        val input = currentInput()
        val now = identity(input) ?: return false
        return stamp.matches(now) && when (kind) {
            // Never initiate/publish a new chrome capture through our menu.
            GlassKind.Chrome -> !input.menuOpen && !menuPrepared
            GlassKind.Menu -> menuPrepared && (preopen || input.menuOpen)
        }
    }

    val chromeSample: FrostSample?
        // The already-filtered sample remains valid through our OWN menu iff
        // identical current page/geometry/scroll/window/lifecycle still match.
        get() = chrome?.takeIf { displayable(it.identity, GlassKind.Chrome) }
    val menuSample: FrostSample?
        get() = menu?.takeIf { displayable(it.identity, GlassKind.Menu) }

    private fun invalidateMenuOnly() {
        gate.invalidate()
        menu = null
        menuPrepared = false
    }

    internal fun invalidate() {
        invalidateMenuOnly()
        chrome = null
    }

    internal fun refreshLayout() {
        layoutRevision++
        invalidate()
    }

    internal fun setFocus(value: Boolean) {
        if (focused != value) {
            focused = value
            invalidate()
        }
    }

    internal fun setResumed(value: Boolean) {
        if (resumed != value) {
            resumed = value
            invalidate()
        }
    }

    internal fun close() {
        closed = true
        // Don't free an in-flight worker's arrays from under it; its finally
        // owns cleanup. The gate is invalidated immediately, so no stale result.
        invalidate()
    }

    /** Called from shell effect whenever observable eligibility/layout changes.
     * Own menu opening is special: a pre-open capture can remain pending until
     * actual menu is visible; closing or reopening invalidates that capture. */
    internal fun sync() {
        val input = currentInput()
        val previous = lastInput
        val current = identity(input)
        val changed = previous == null || previous.page !== input.page ||
            previous.visualGeneration != input.visualGeneration ||
            previous.chromeBounds != input.chromeBounds ||
            previous.eligible != input.eligible
        val identityChanged = current?.let { id -> lastIdentity?.let(id::matches) != true }
            ?: (lastIdentity != null)
        val offset = current?.let { it.scrollX to it.scrollY }
        if (lastOffset != offset || changed || identityChanged) {
            lastOffset = offset
            lastOffsetAt = SystemClock.elapsedRealtime()
        }
        if (changed || identityChanged || current == null) invalidate()
        else if (previous?.menuOpen == true && !input.menuOpen) invalidateMenuOnly()
        lastInput = input
        lastIdentity = current
    }

    private fun chromeRect(stamp: GlassIdentity): GlassRect? {
        val specified = currentInput().chromeBounds?.glassRect()
        // The integrator should supply actual measured chrome bounds. This
        // compatible default only maps the known WebView bottom band; controls
        // outside it receive the honest neutral fallback, not stretched pixels.
        if (specified != null) return specified.takeIf { it.valid }
        val view = stamp.view as WebView
        val band = (100 * view.resources.displayMetrics.density).toInt().coerceAtMost(stamp.web.height)
        return GlassRect(stamp.web.left, stamp.web.bottom - band, stamp.web.right, stamp.web.bottom)
    }

    internal fun requestChrome() {
        val stamp = identity() ?: return
        if (!accepts(stamp, GlassKind.Chrome) || chromeSample != null ||
            lastIdentity?.let(stamp::matches) != true ||
            SystemClock.elapsedRealtime() - lastOffsetAt < 170L) return
        val proposed = chromeRect(stamp) ?: return
        val plan = glassPlan(proposed, stamp.web, GlassKind.Chrome) ?: return
        val ticket = gate.begin(SystemClock.elapsedRealtime()) ?: return
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            try {
                val view = stamp.view as WebView
                // Wait for an actual ready draw, not a blind delay. Deadline
                // covers visual callback and frame; provider failure falls back.
                val ready = withTimeoutOrNull(120L) {
                    visualReady(view)
                    withFrameNanos {}
                    true
                } == true
                if (ready && gate.accepts(ticket) && accepts(stamp, GlassKind.Chrome)) {
                    val raw = captureRaw(stamp, plan) ?: return@launch
                    process(ticket, stamp, plan, GlassKind.Chrome, raw)
                }
            } finally { gate.end(ticket) }
        }
    }

    /** Invoke ONCE immediately before opening the own menu, with the exact
     * anticipated expanded panel rect in window coordinates. Never sample a
     * Window underneath already-open chrome. A busy/stale/unsafe draw yields
     * the menu's neutral fallback, without blocking on a visual callback. */
    fun prepareMenu(expandedBounds: IntRect?) {
        // A new trigger revokes an old pending menu even if it has not painted.
        // Keep only an already-blurred valid chrome image; it is separately
        // fenced by displayable() and consumes at most 160x48x4 bytes.
        invalidateMenuOnly()
        val stamp = identity() ?: return
        if (currentInput().menuOpen || expandedBounds == null ||
            SystemClock.elapsedRealtime() - lastOffsetAt < 160L) return
        val plan = glassPlan(expandedBounds.glassRect(), stamp.web, GlassKind.Menu) ?: return
        val ticket = gate.begin(SystemClock.elapsedRealtime()) ?: return
        menuPrepared = true
        val raw = if (accepts(stamp, GlassKind.Menu, preopen = true)) captureRaw(stamp, plan) else null
        if (raw == null) {
            menuPrepared = false
            gate.end(ticket)
            return
        }
        // Raw buffer is owned until coroutine begins; UNDISPATCHED guarantees
        // entry even if the composable scope is being disposed in this frame.
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            try { process(ticket, stamp, plan, GlassKind.Menu, raw) }
            finally { gate.end(ticket) }
        }
    }

    private fun captureRaw(stamp: GlassIdentity, plan: GlassPlan): IntArray? {
        // The source is the isolated WebView, not whole/window pixels.
        // Draw is necessarily on Main; only tiny destination is allocated.
        val web = stamp.view as WebView
        val bitmap = try { Bitmap.createBitmap(plan.width, plan.height, Bitmap.Config.ARGB_8888) }
        catch (_: RuntimeException) { return null }
        catch (_: OutOfMemoryError) { return null }
        return try {
            bitmap.eraseColor(android.graphics.Color.TRANSPARENT)
            AndroidCanvas(bitmap).apply {
                scale(plan.width.toFloat() / plan.source.width, plan.height.toFloat() / plan.source.height)
                translate(-(stamp.scrollX + plan.source.left - stamp.web.left).toFloat(),
                    -(stamp.scrollY + plan.source.top - stamp.web.top).toFloat())
                web.draw(this)
            }
            IntArray(plan.width * plan.height).also { bitmap.getPixels(it, 0, plan.width, 0, 0, plan.width, plan.height) }
        } catch (_: RuntimeException) { null }
        catch (_: OutOfMemoryError) { null }
        finally { bitmap.recycle() }
    }

    private suspend fun process(
        ticket: GlassFlightGate.Ticket, stamp: GlassIdentity, plan: GlassPlan,
        kind: GlassKind, raw: IntArray
    ) {
        var output: IntArray? = null
        try {
            // Assign inside worker so cancellation after computation still
            // reaches finally with the result; no raw data survives in logging.
            withContext(Dispatchers.Default) { output = blurGlass(raw, plan.width, plan.height, kind) }
            val pixels = output ?: return
            if (!gate.accepts(ticket) || !accepts(stamp, kind)) return
            val bitmap = try { Bitmap.createBitmap(pixels, plan.width, plan.height, Bitmap.Config.ARGB_8888) }
            catch (_: RuntimeException) { return }
            catch (_: OutOfMemoryError) { return }
            // Once published the ImageBitmap holds the bitmap. Never recycle it
            // under an active Compose draw; dropping references allows GC.
            val sample = FrostSample(bitmap.asImageBitmap(), IntOffset(plan.source.left, plan.source.top),
                IntSize(plan.source.width, plan.source.height), stamp) { displayable(stamp, kind) }
            if (kind == GlassKind.Menu) menu = sample else chrome = sample
        } catch (_: OutOfMemoryError) {
            // Keep the no-image material instead of crashing.
        } finally {
            raw.fill(0)
            output?.fill(0)
        }
    }
}

private suspend fun visualReady(view: WebView) = suspendCancellableCoroutine<Unit> { continuation ->
    try {
        view.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) {
                if (continuation.isActive) continuation.resume(Unit)
            }
        })
    } catch (_: RuntimeException) {
        continuation.cancel()
    }
}

/**
 * eligible means normal Ready without anything else obscuring the web page.
 * Own page menu is separately represented by menuOpen. Set false for editor,
 * IME, native dialogs, clearing, overview/panels, private/fullscreen, etc.
 * Pass measured window coordinates, not layout-local bounds. A new Page is
 * intentionally not a new controller: the old capture still owns its one slot.
 */
@Composable
internal fun rememberFrostController(
    page: Page, visualGeneration: Long, eligible: Boolean, menuOpen: Boolean,
    chromeBounds: IntRect? = null
): FrostController {
    val activity = page.integration.activity
    val input = rememberUpdatedState(FrostInput(page, visualGeneration, eligible, menuOpen, chromeBounds))
    val scope = rememberCoroutineScope()
    val controller = remember(activity) { FrostController(activity, scope) { input.value } }
    DisposableEffect(controller) {
        val lifecycleObserver = LifecycleEventObserver { _: LifecycleOwner, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> controller.setResumed(true)
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> controller.setResumed(false)
                else -> Unit
            }
        }
        activity.lifecycle.addObserver(lifecycleObserver)
        controller.setResumed(activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        val decor = activity.window.decorView
        val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { controller.setFocus(it) }
        decor.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
        controller.setFocus(activity.hasWindowFocus())
        val layoutListener = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (l != ol || t != ot || r != or || b != ob) controller.refreshLayout()
        }
        decor.addOnLayoutChangeListener(layoutListener)
        onDispose {
            activity.lifecycle.removeObserver(lifecycleObserver)
            if (decor.viewTreeObserver.isAlive) decor.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
            decor.removeOnLayoutChangeListener(layoutListener)
            controller.close()
        }
    }
    val web = page.live
    DisposableEffect(controller, web) {
        val listener = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (l != ol || t != ot || r != or || b != ob) controller.refreshLayout()
        }
        web?.addOnLayoutChangeListener(listener)
        // Horizontal-only scroll matters too; not all providers update the
        // Page's vertical scroll offset on an x-only move.
        var observedX = web?.scrollX
        var observedY = web?.scrollY
        var observedRect = web?.windowRect()
        val scrollListener = ViewTreeObserver.OnScrollChangedListener {
            val x = web?.scrollX
            val y = web?.scrollY
            val rect = web?.windowRect()
            if (x != observedX || y != observedY || rect != observedRect) {
                observedX = x
                observedY = y
                observedRect = rect
                controller.refreshLayout()
            }
        }
        web?.viewTreeObserver?.addOnScrollChangedListener(scrollListener)
        onDispose {
            web?.removeOnLayoutChangeListener(listener)
            web?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnScrollChangedListener(scrollListener)
        }
    }
    LaunchedEffect(page, visualGeneration, eligible, menuOpen, chromeBounds,
        web, page.address, page.progress, page.scrollOffset, page.navigation.phase,
        controller.layoutRevision, controller.focused, controller.resumed) {
        controller.sync()
        if (eligible && !menuOpen && controller.focused && controller.resumed) {
            delay(180)
            controller.requestChrome()
        }
    }
    return controller
}

/** Existing callsite stays source-compatible during the isolated integration. */
@Composable
internal fun rememberFrost(page: Page, enabled: Boolean): FrostSample? =
    rememberFrostController(page, page.visualGeneration, enabled && page.integration.webActionsAllowed,
        menuOpen = false).chromeSample

/** Render only spatially mapped source pixels; text and icons never blurred.
 * Missing or rejected capture uses truthful neutral material, not fake page
 * imagery or transparent unblurred text. Draw shape clips sample/gradient. */
@Composable
internal fun FrostControl(
    sample: FrostSample?, modifier: Modifier = Modifier, shape: Shape = CircleShape,
    shadowDp: Dp = 1.dp, minimumOpacity: Float? = null,
    textColors: List<Int> = emptyList(), content: @Composable () -> Unit
) {
    var position by remember { mutableStateOf<IntOffset?>(null) }
    val p = LocalParallaxPalette.current
    val base = p.glass.pxColor
    val rim = p.glassRim.pxColor
    val minOpacity = minimumOpacity ?: .74f
    val opacity = remember(p.glass, p.ink, p.secondary, p.meta, textColors, minOpacity) {
        glassTintOpacity(p.glass, (listOf(p.ink, p.secondary, p.meta) + textColors).distinct(), minOpacity) ?: 1f
    }
    val neutral = remember(p.glass, p.dark) {
        Brush.verticalGradient(listOf(lerp(base, if (p.dark) Color.White else Color.Black, .025f), base))
    }
    CompositionLocalProvider(LocalContentColor provides p.ink.pxColor) {
        Box(
            modifier.shadow(shadowDp, shape, clip = false)
                .onGloballyPositioned {
                    val point = it.positionInWindow()
                    if (point.x.isFinite() && point.y.isFinite())
                        position = IntOffset(point.x.roundToInt(), point.y.roundToInt())
                }
                .clip(shape).background(neutral).border(.75.dp, rim, shape),
            contentAlignment = Alignment.Center
        ) {
            val point = position
            if (sample != null && point != null && !privateSession) {
                Canvas(Modifier.matchParentSize()) {
                    if (sample.isCurrent()) drawImage(sample.image, dstOffset = sample.origin - point,
                        dstSize = sample.area, filterQuality = FilterQuality.Low)
                }
                Box(Modifier.matchParentSize().background(base.copy(alpha = opacity)))
            }
            content()
        }
    }
}
