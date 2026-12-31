package dev.parallax.browser

import kotlin.math.abs
import kotlin.math.roundToInt

/** Exact viewport and measured toolbar rectangle are window-space pixels.
 * Compact and expanded share the same bottom edge, width, and left offset. */
internal fun menuGeometry(viewport: GlassRect, chrome: GlassRect, density: Float, rtl: Boolean): GlassRect? {
    if (!viewport.valid || !chrome.valid || !density.isFinite() || density <= 0f) return null
    if (chrome.intersect(viewport) == null) return null
    val margin = (12 * density).roundToInt().coerceAtLeast(1)
    val gap = (8 * density).roundToInt().coerceAtLeast(1)
    val width = minOf((292 * density).roundToInt(), viewport.width - 2 * margin)
    if (width < (144 * density).roundToInt()) return null
    val bottom = minOf(chrome.top - gap, viewport.bottom - margin)
    val available = bottom - viewport.top - margin
    val height = minOf((480 * density).roundToInt(), (viewport.height * .65f).roundToInt(), available)
    if (height < (56 * density).roundToInt()) return null
    val desiredLeft = if (rtl) chrome.left else chrome.right - width
    val left = desiredLeft.coerceIn(viewport.left + margin, viewport.right - margin - width)
    return GlassRect(left, bottom - height, left + width, bottom)
}

/** Actual panel movement is one-to-one with finger travel; only settle uses
 * velocity projection, and a small accidental fling cannot toggle detent. */
internal fun menuTargetExpanded(
    wasExpanded: Boolean, current: Float, compact: Float, expanded: Float,
    velocityY: Float, density: Float
): Boolean {
    if (!current.isFinite() || !compact.isFinite() || !expanded.isFinite() ||
        !velocityY.isFinite() || !density.isFinite() || density <= 0 || expanded <= compact) return wasExpanded
    val start = if (wasExpanded) expanded else compact
    val distance = expanded - compact
    val delta = (current.coerceIn(compact, expanded) - start)
    val minDrag = minOf(16f * density, distance * .25f)
    val enoughDistance = abs(delta) >= distance * .35f
    val directionalFlick = abs(delta) >= minDrag && abs(velocityY) >= 650f * density &&
        (delta > 0f && velocityY < 0f || delta < 0f && velocityY > 0f)
    return if (enoughDistance || directionalFlick) delta > 0 else wasExpanded
}
