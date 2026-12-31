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

/**
 * A short intentional grip translation moves one slot. Further positions are
 * based on the actual rendered pager step (card width + spacing), not a tiny
 * fixed multiplier. Velocity can contribute at most one extra half-slot,
 * never turn a tap or a reversal into a destructive reorder.
 */
internal fun tabGripReorderStep(
    horizontal: Float, velocity: Float, slotWidth: Float, minIntent: Float, rightToLeft: Boolean
): Int? {
    if (!horizontal.isFinite() || !velocity.isFinite() || !slotWidth.isFinite() ||
        !minIntent.isFinite() || slotWidth <= 0f || minIntent <= 0f ||
        abs(horizontal) < minIntent) return null
    val direction = if (horizontal < 0f) -1 else 1
    val projected = abs(horizontal) +
        (velocity * direction).coerceAtLeast(0f).times(.10f).coerceAtMost(slotWidth * .5f)
    val slots = (1 + ((projected - minIntent).coerceAtLeast(0f) / slotWidth).toInt())
        .coerceAtLeast(1)
    return slots * direction * if (rightToLeft) -1 else 1
}

internal fun tabSwipeCloses(
    offset: Float, velocity: Float, cardHeight: Float, minDistance: Float
): Boolean {
    if (!offset.isFinite() || !velocity.isFinite() || !cardHeight.isFinite() ||
        !minDistance.isFinite() || cardHeight <= 0f || minDistance <= 0f) return false
    val threshold = maxOf(minDistance, cardHeight * .15f)
    // A meaningful direct swipe or a deliberate flick; a tiny accidental
    // high-velocity touch may not close a tab.
    val projection = offset + velocity.coerceAtMost(0f).coerceAtLeast(-5000f) * .10f
    return offset <= -threshold ||
        (offset <= -minDistance * .375f && projection <= -threshold)
}

/** Main-thread animation ownership; even a late completion cannot close twice. */
internal class TabCloseMotionGate {
    private var epoch = 0L
    var pending = false
        private set
    var committed = false
        private set

    fun start(remove: Boolean): Long? {
        if (committed || pending && remove) return null
        pending = remove
        return ++epoch
    }

    fun interrupt() {
        if (!committed) {
            ++epoch
            pending = false
        }
    }

    fun isCurrent(candidate: Long): Boolean = !committed && candidate == epoch

    /** True only when the current uninterrupted off-screen motion may mutate the list. */
    fun finish(candidate: Long): Boolean {
        if (!isCurrent(candidate)) return false
        val close = pending
        pending = false
        ++epoch
        if (close) committed = true
        return close
    }
}

/**
 * One overview-owned entry per stable tab ID. Pager composition visibility is
 * not logical membership: a flicked-away card may still be finishing an
 * accepted close. Prune only IDs no longer present in the actual tab list.
 */
internal class TabMotionRegistry<T>(private val create: () -> T) {
    private val entries = mutableMapOf<String, T>()

    fun forId(id: String): T = entries.getOrPut(id, create)

    fun retain(logicalIds: Set<String>): List<T> =
        entries.keys.filter { it !in logicalIds }.mapNotNull { entries.remove(it) }
}
