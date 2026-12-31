package dev.parallax.browser

import kotlin.math.abs

internal fun <T> MutableList<T>.moveTabBy(tab: T, step: Int): Int? {
    if (step == 0) return null
    val from = indexOf(tab)
    if (from < 0) return null
    val to = from + step.coerceIn(-from, lastIndex - from)
    if (to == from) return null
    add(to, removeAt(from))
    return to
}

internal fun tabReorderStep(horizontal: Float, threshold: Float, rightToLeft: Boolean): Int? {
    if (!horizontal.isFinite() || threshold <= 0f || abs(horizontal) < threshold) return null
    val physical = (horizontal / threshold).toInt()
    return if (rightToLeft) -physical else physical
}
