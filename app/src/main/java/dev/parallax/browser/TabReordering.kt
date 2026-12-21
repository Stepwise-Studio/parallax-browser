package dev.parallax.browser

import kotlin.math.abs

internal fun <T> MutableList<T>.moveTabBy(tab: T, step: Int): Int? {
    if (step != -1 && step != 1) return null
    val from = indexOf(tab)
    if (from < 0) return null
    val to = from + step
    if (to !in indices) return null
    add(to, removeAt(from))
    return to
}

internal fun tabReorderStep(horizontal: Float, threshold: Float, rightToLeft: Boolean): Int? {
    if (abs(horizontal) < threshold) return null
    val physical = if (horizontal < 0f) -1 else 1
    return if (rightToLeft) -physical else physical
}
