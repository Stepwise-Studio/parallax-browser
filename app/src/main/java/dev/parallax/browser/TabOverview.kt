package dev.parallax.browser

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.os.Looper
import android.webkit.WebView
import java.lang.ref.WeakReference
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Ephemeral single normal-tab snapshot. The caller stores it only while the
 * overview is visible, never on disk or in the private process.
 */
internal class TabPreview internal constructor(
    private val pageId: String,
    private val address: String,
    private val generation: Long,
    private val owner: WeakReference<WebView>,
    private val image: ImageBitmap
) {
    internal fun imageFor(page: Page): ImageBitmap? =
        image.takeIf {
            !privateSession && page.id == pageId && page.address == address &&
                page.visualGeneration == generation && page.live != null &&
                page.live === owner.get() && page.navigation.phase == NavigationPhase.Ready
        }
}

/**
 * Call immediately before entering overview, while the current normal view is
 * attached and actually visible. Never creates/reconstructs a released view.
 * Drawing is main-thread only; at most 320×480 pixels and a single bitmap,
 * with no repeated capture/recompose loop. If the software snapshot fails
 * or is visibly uniform/empty, use coherent metadata instead.
 */
internal fun captureCurrentTabPreview(page: Page): TabPreview? {
    if (privateSession || Looper.myLooper() != Looper.getMainLooper() ||
        page.navigation.phase != NavigationPhase.Ready || page.address.isBlank() ||
        page.progress != 100) return null
    val view = page.live ?: return null
    if (!view.isAttachedToWindow || !view.isShown || view.width < 3 || view.height < 3)
        return null
    val generation = page.visualGeneration
    val address = page.address
    val ratio = minOf(1f / 3f, 320f / view.width, 480f / view.height)
    val width = (view.width * ratio).toInt().coerceAtLeast(1)
    val height = (view.height * ratio).toInt().coerceAtLeast(1)
    val bitmap = try { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) }
        catch (_: IllegalArgumentException) { return null }
        catch (_: OutOfMemoryError) { return null }
    var retained = false
    try {
        AndroidCanvas(bitmap).apply {
            scale(width.toFloat() / view.width, height.toFloat() / view.height)
            translate(-view.scrollX.toFloat(), -view.scrollY.toFloat())
            view.draw(this)
        }
        if (privateSession || page.live !== view || page.visualGeneration != generation ||
            page.address != address || page.navigation.phase != NavigationPhase.Ready) return null
        // Bounded sample (192 pixels across viewport); reject a transparent/
        // blank compositor artifact without missing as many sparse text edges.
        // Real uniformly painted pages also get honest metadata.
        val first = bitmap.getPixel(width / 2, height / 2)
        var varied = false
        var opaque = 0
        for (x in 1..12) for (y in 1..16) {
            val color = bitmap.getPixel((width * x / 13).coerceAtMost(width - 1),
                (height * y / 17).coerceAtMost(height - 1))
            if ((color ushr 24) >= 240) opaque++
            if (abs((color and 255) - (first and 255)) > 12 ||
                abs((color ushr 8 and 255) - (first ushr 8 and 255)) > 12 ||
                abs((color ushr 16 and 255) - (first ushr 16 and 255)) > 12) varied = true
        }
        if (!varied || opaque < 154) return null
        val preview = TabPreview(page.id, address, generation, WeakReference(view), bitmap.asImageBitmap())
        retained = true
        return preview
    } catch (_: RuntimeException) {
        return null
    } finally {
        if (!retained) bitmap.recycle()
    }
}

/**
 * State belongs to the overview, not a lazy pager item's composition. An
 * accepted close continues if the user advances to another tab while its
 * card is exiting. A re-composed/re-grabbed card gets exactly the same gate
 * and presentation coordinates. The whole overview still cancels on exit.
 */
private class RecentCardMotion {
    val x = mutableFloatStateOf(0f)
    val y = mutableFloatStateOf(0f)
    val measuredHeight = mutableFloatStateOf(0f)
    val closeGate = TabCloseMotionGate()
    val settles = arrayOfNulls<Job>(2)

    fun cancel() { settles.forEach { it?.cancel() } }
}

@Composable
internal fun Cards(pages: List<Page>, selected: Page, select: (Page) -> Unit,
                  add: () -> Unit, close: (Page) -> Unit, reorder: (Page, Int) -> Int?,
                  preview: TabPreview? = null) {
    if (pages.isEmpty()) return
    val palette = LocalParallaxPalette.current
    val overviewScope = rememberCoroutineScope()
    val motions = remember { TabMotionRegistry(::RecentCardMotion) }
    val closeTab by rememberUpdatedState(close)
    // Actual tab membership, not the subset the lazy pager currently composes.
    // Close completion can remove an ID and release its animation holder.
    SideEffect { motions.retain(pages.map { it.id }.toSet()).forEach { it.cancel() } }
    val pager = rememberPagerState(initialPage = pages.indexOf(selected).coerceAtLeast(0)) { pages.size }
    val rightToLeft = LocalLayoutDirection.current == LayoutDirection.Rtl
    LaunchedEffect(pager, selected.id) {
        val selectedIndex = pages.indexOf(selected)
        if (selectedIndex >= 0) pager.scrollToPage(selectedIndex)
    }
    Column(Modifier.fillMaxSize().background(Brush.verticalGradient(
        listOf(palette.canvas.pxColor, palette.canvas.pxColor, palette.panel.pxColor))),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Text(if (privateSession) "Private tabs" else "Tabs",
                color = palette.ink.pxColor, style = MaterialTheme.typography.headlineLarge,
                modifier = Modifier.semantics { heading() }.weight(1f))
            Text("${pages.size} open", color = palette.meta.pxColor,
                style = MaterialTheme.typography.bodySmall)
        }
        HorizontalPager(pager, Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 30.dp),
            pageSpacing = 12.dp, key = { pages[it].id }) { index ->
            val tab = pages[index]
            val host = displayHost(tab.address)
            val title = tab.title.ifBlank { host ?: "New tab" }
            val thumbnail = preview?.imageFor(tab)
            val closeCurrent: () -> Unit = {
                if (pages.any { it === tab }) closeTab(tab)
            }
            val moveCurrent by rememberUpdatedState<(Int) -> Boolean>({ step ->
                val destination = reorder(tab, step)
                if (destination != null) pager.requestScrollToPage(destination)
                destination != null
            })
            val motion = remember(tab.id) { motions.forId(tab.id) }
            var dragX by motion.x
            var dragY by motion.y
            var actionsOpen by remember(tab.id) { mutableStateOf(false) }
            val closeGate = motion.closeGate
            var measuredCardHeight by motion.measuredHeight
            val scope = overviewScope
            val settles = motion.settles
            // Re-grabbing cancels settling and keeps the current presentation
            // coordinate. No tween-to-zero on down and no finger multiplier.
            fun settleX(velocity: Float) {
                settles[0]?.cancel()
                val from = dragX
                settles[0] = scope.launch {
                    animate(initialValue = from, targetValue = 0f,
                        initialVelocity = (velocity.takeIf { it.isFinite() } ?: 0f).coerceIn(-5000f, 5000f),
                        animationSpec = spring(dampingRatio = .95f, stiffness = 520f)) { value, _ ->
                        dragX = value
                    }
                    dragX = 0f
                }
            }
            // Cancellation epoch protects against a late animation completion
            // after a re-grab. The actual list mutation occurs once, only when
            // the card has left the viewport. Accessible Close uses the same path.
            fun settleY(velocity: Float, target: Float = 0f, remove: Boolean = false) {
                val epoch = closeGate.start(remove) ?: return
                settles[1]?.cancel()
                val from = dragY
                settles[1] = scope.launch {
                    animate(initialValue = from, targetValue = target,
                        initialVelocity = (velocity.takeIf { it.isFinite() } ?: 0f).coerceIn(-5000f, 5000f),
                        animationSpec = spring(dampingRatio = 1f, stiffness = 590f)) { value, _ ->
                        if (closeGate.isCurrent(epoch)) dragY = value.coerceAtMost(0f)
                    }
                    if (closeGate.isCurrent(epoch)) {
                        dragY = target
                        if (closeGate.finish(epoch)) closeCurrent()
                    }
                }
            }
            fun cancelVerticalMotion() {
                closeGate.interrupt()
                settles[1]?.cancel()
            }
            val focused = pager.settledPage == index
            BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                val cardHeight = minOf(maxHeight, maxWidth * 1.62f)
                val density = LocalDensity.current
                val exitTarget = with(density) { -(maxHeight.toPx() + 128.dp.toPx()) }
                val slotWidth = with(density) { maxWidth.toPx() + 12.dp.toPx() }
                val currentExitTarget by rememberUpdatedState(exitTarget)
                val currentSlotWidth by rememberUpdatedState(slotWidth)
                fun requestClose(velocity: Float = 0f) {
                    if (!closeGate.pending && !closeGate.committed) {
                        settleY(velocity, currentExitTarget, remove = true)
                    }
                }
                Surface(
                    Modifier.fillMaxWidth().height(cardHeight).testTag("recent-tab-${tab.id}")
                        .onSizeChanged { measuredCardHeight = it.height.toFloat() }
                        .graphicsLayer {
                            translationX = dragX
                            translationY = dragY
                            val distance = abs(pager.currentPage - index + pager.currentPageOffsetFraction)
                                .coerceIn(0f, 1f)
                            scaleX = 1f - .035f * distance
                            scaleY = 1f - .035f * distance
                            if (size.height > 0f) alpha = (1f + .35f * dragY / size.height).coerceIn(.45f, 1f)
                        }
                        .semantics {
                            this.selected = focused
                            stateDescription = "Tab ${index + 1} of ${pages.size}"
                            customActions = buildList {
                                add(CustomAccessibilityAction("Close tab") { requestClose(); true })
                                if (index > 0) add(CustomAccessibilityAction("Move tab earlier") { moveCurrent(-1) })
                                if (index < pages.lastIndex) add(CustomAccessibilityAction("Move tab later") { moveCurrent(1) })
                            }
                        }
                        .pointerInput(tab.id) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                if (closeGate.committed) return@awaitEachGesture
                                // A grab arrests the presented closing or returning card
                                // immediately, before slop. Horizontal paging stays unclaimed.
                                val interrupted = closeGate.pending || dragY != 0f
                                if (interrupted) cancelVerticalMotion()
                                val origin = dragY
                                val velocity = VelocityTracker()
                                velocity.addPosition(down.uptimeMillis, down.position)
                                var totalX = 0f
                                var totalY = 0f
                                var claimed = false
                                var released = false
                                try {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Main)
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (change.isConsumed || event.changes.any { it.id != down.id && it.pressed }) break
                                        val delta = change.positionChange()
                                        totalX += delta.x
                                        totalY += delta.y
                                        velocity.addPosition(change.uptimeMillis, change.position)
                                        if (!claimed) {
                                            if (!change.pressed) break
                                            if (maxOf(abs(totalX), abs(totalY)) < viewConfiguration.touchSlop) continue
                                            // Only intercept vertical motion. Horizontal paging
                                            // and a child grip's deliberate drag stay independent.
                                            if (abs(totalX) >= abs(totalY)) break
                                            if (totalY > 0f && origin == 0f) break
                                            claimed = true
                                            cancelVerticalMotion()
                                        }
                                        change.consume()
                                        if (!change.pressed) {
                                            released = true
                                            break
                                        }
                                        dragY = minOf(0f, origin + totalY)
                                    }
                                } finally {
                                    if (claimed || interrupted) {
                                        val speed = runCatching { velocity.calculateVelocity().y }.getOrDefault(0f)
                                        if (claimed && released &&
                                            tabSwipeCloses(dragY, speed, measuredCardHeight, 64.dp.toPx())) {
                                            requestClose(speed)
                                        } else settleY(if (claimed) speed else 0f)
                                    }
                                }
                            }
                        }
                        .clickable(role = Role.Button, onClickLabel = "Open tab") {
                            if (!closeGate.pending && !closeGate.committed && dragY == 0f) select(tab)
                        },
                    shape = RoundedCornerShape(24.dp),
                    border = BorderStroke(.75.dp, palette.glassRim.pxColor),
                    shadowElevation = if (focused) 5.dp else 1.dp,
                    color = palette.panel.pxColor, contentColor = palette.ink.pxColor
                ) {
                    Box(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxSize()) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 14.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Box(Modifier.size(28.dp).background(palette.well.pxColor, RoundedCornerShape(9.dp)),
                                    contentAlignment = Alignment.Center) {
                                    val icon = tab.icon
                                    if (icon != null && !privateSession) Image(icon.asImageBitmap(), null, Modifier.size(20.dp))
                                    else Icon(painterResource(R.drawable.hugeicons_layers_01), null,
                                        tint = palette.secondary.pxColor, modifier = Modifier.size(17.dp))
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(title, style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(host ?: if (privateSession) "Private tab" else "Start page",
                                        style = MaterialTheme.typography.bodySmall, color = palette.meta.pxColor,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Box {
                                    ChromeIconAction(R.drawable.hugeicons_more_vertical, "Tab actions",
                                        onClick = { actionsOpen = true })
                                    DropdownMenu(actionsOpen, { actionsOpen = false }) {
                                        DropdownMenuItem({ Text("Close tab") }, {
                                            actionsOpen = false
                                            requestClose()
                                        })
                                        DropdownMenuItem({ Text("Move tab earlier") }, {
                                            actionsOpen = false
                                            moveCurrent(-1)
                                        }, enabled = index > 0)
                                        DropdownMenuItem({ Text("Move tab later") }, {
                                            actionsOpen = false
                                            moveCurrent(1)
                                        }, enabled = index < pages.lastIndex)
                                    }
                                }
                            }
                            Box(Modifier.fillMaxWidth().weight(1f).padding(start = 7.dp, end = 7.dp, bottom = 7.dp)
                                .clip(RoundedCornerShape(16.dp)).background(palette.well.pxColor),
                                contentAlignment = Alignment.Center) {
                                if (thumbnail != null) Image(thumbnail, null, Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Fit, alignment = Alignment.TopCenter)
                                else Column(horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.padding(16.dp)) {
                                    val (primary, secondary) = when {
                                        privateSession -> "Private tab" to "Open to view page"
                                        tab.address.isBlank() -> "Start page" to "Open tab"
                                        tab.navigation.phase == NavigationPhase.Failed -> "Page unavailable" to "Open to retry"
                                        tab.navigation.phase == NavigationPhase.Stopped -> "Loading stopped" to "Open to retry"
                                        tab.navigation.phase == NavigationPhase.Loading -> "Opening page" to "Open tab to continue"
                                        else -> "Saved tab" to "Open to view page"
                                    }
                                    Icon(painterResource(if (privateSession) R.drawable.hugeicons_view_off
                                        else R.drawable.hugeicons_layers_01), null,
                                        tint = palette.secondary.pxColor, modifier = Modifier.size(28.dp))
                                    Text(primary, color = palette.ink.pxColor,
                                        style = MaterialTheme.typography.titleMedium, maxLines = 2,
                                        overflow = TextOverflow.Ellipsis)
                                    Text(secondary, color = palette.meta.pxColor,
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        if (focused) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp).size(48.dp)
                            .testTag("recent-tab-grip-${tab.id}")
                            .pointerInput(tab.id, rightToLeft) {
                                awaitEachGesture {
                                    val finger = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                    val velocity = VelocityTracker()
                                    velocity.addPosition(finger.uptimeMillis, Offset.Zero)
                                    var claimed = false
                                    var horizontal = 0f
                                    var vertical = 0f
                                    val interrupted = dragX != 0f
                                    if (interrupted) settles[0]?.cancel()
                                    var origin = dragX
                                    var step: Int? = null
                                    try {
                                        while (true) {
                                            val update = awaitPointerEvent(PointerEventPass.Initial)
                                            val change = update.changes.firstOrNull { it.id == finger.id } ?: break
                                            if (change.isConsumed || update.changes.any { it.id != finger.id && it.pressed }) break
                                            val delta = change.positionChange()
                                            horizontal += delta.x
                                            vertical += delta.y
                                            velocity.addPosition(change.uptimeMillis, Offset(horizontal, vertical))
                                            if (!claimed) {
                                                if (!change.pressed) break
                                                if (maxOf(abs(horizontal), abs(vertical)) < viewConfiguration.touchSlop) continue
                                                if (abs(vertical) >= abs(horizontal)) break
                                                claimed = true
                                                settles[0]?.cancel()
                                                origin = dragX
                                            }
                                            change.consume()
                                            if (!change.pressed) {
                                                // First deliberate short translation moves one
                                                // slot. Additional slots use actual pager geometry.
                                                val speed = runCatching { velocity.calculateVelocity().x }.getOrDefault(0f)
                                                step = tabGripReorderStep(origin + horizontal, speed,
                                                    currentSlotWidth, 56.dp.toPx(), rightToLeft)
                                                break
                                            }
                                            dragX = origin + horizontal
                                        }
                                    } finally {
                                        if (claimed || interrupted) {
                                            // Pager keys retain the moved card's identity and
                                            // re-anchor it to the same center. Keep its current
                                            // finger translation, then spring to the new slot;
                                            // never zero the card abruptly on successful reorder.
                                            step?.let { moveCurrent(it) }
                                            settleX(runCatching { velocity.calculateVelocity().x }.getOrDefault(0f))
                                        }
                                    }
                                }
                            }, contentAlignment = Alignment.Center) {
                            // Tiny neutral grip with trusted backing, always legible
                            // against arbitrary white/black thumbnail pixels. Hit box
                            // stays 48dp; the visual mark is not an oversized button.
                            Box(Modifier.size(width = 32.dp, height = 14.dp)
                                .clip(CircleShape).background(palette.glass.pxColor)
                                .border(.5.dp, palette.glassRim.pxColor, CircleShape),
                                contentAlignment = Alignment.Center) {
                                Box(Modifier.size(width = 22.dp, height = 3.dp)
                                    .clip(CircleShape).background(palette.ink.pxColor))
                            }
                        }
                    }
                }
            }
        }
        if (pages.size in 2..7) Row(horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(vertical = 8.dp).clearAndSetSemantics {}) {
            repeat(pages.size) { index ->
                val active = pager.settledPage == index
                Box(Modifier.size(width = if (active) 13.dp else 5.dp, height = 4.dp)
                    .background(if (active) palette.ink.pxColor else palette.glassRim.pxColor, CircleShape))
            }
        } else if (pages.size > 7) Text("${pager.settledPage + 1} of ${pages.size}",
            color = palette.meta.pxColor, style = MaterialTheme.typography.labelSmall)
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            RecentFooterAction("New tab", R.drawable.hugeicons_add_01, false, add)
            RecentFooterAction("Done", null, true) {
                if (pages.isNotEmpty()) select(pages[pager.settledPage.coerceIn(0, pages.lastIndex)])
            }
        }
    }
}

@Composable
private fun RecentFooterAction(label: String, icon: Int?, emphasized: Boolean, onClick: () -> Unit) {
    val p = LocalParallaxPalette.current
    Row(Modifier.defaultMinSize(minWidth = if (icon != null) 114.dp else 88.dp, minHeight = 48.dp)
        .clip(CircleShape).background(p.glass.pxColor)
        .border(.75.dp, p.glassRim.pxColor, CircleShape)
        .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically) {
        icon?.let {
            Icon(painterResource(it), null, tint = p.ink.pxColor, modifier = Modifier.size(20.dp))
        }
        Text(label, color = p.ink.pxColor,
            style = if (emphasized) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelMedium)
    }
}
