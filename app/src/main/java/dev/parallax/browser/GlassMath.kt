package dev.parallax.browser

import kotlin.math.ceil
import kotlin.math.pow
import kotlin.math.roundToInt

/** Window coordinates in physical pixels; never stretch an unrelated source. */
internal data class GlassRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    val valid get() = width > 0 && height > 0
    fun intersect(other: GlassRect): GlassRect? = GlassRect(
        maxOf(left, other.left), maxOf(top, other.top),
        minOf(right, other.right), minOf(bottom, other.bottom)
    ).takeIf { it.valid }
}

internal enum class GlassKind(val maxWidth: Int, val maxHeight: Int) {
    Chrome(160, 48), Menu(128, 160)
}

internal data class GlassPlan(val source: GlassRect, val width: Int, val height: Int)

/** The physical crop and sample share the same spatial coordinates. Cap the
 * output, never allocate a full-resolution intermediate. */
internal fun glassPlan(requested: GlassRect, web: GlassRect, kind: GlassKind): GlassPlan? {
    val r = requested.intersect(web) ?: return null
    if (r.width < 4 || r.height < 4 || !web.valid) return null
    val maxHeight = (web.height * if (kind == GlassKind.Menu) .8 else .33).toInt()
    if (r.height > maxHeight) return null
    val scale = minOf(1.0 / 5.0, kind.maxWidth.toDouble() / r.width, kind.maxHeight.toDouble() / r.height)
    val width = ceil(r.width * scale).toInt().coerceIn(1, kind.maxWidth)
    val height = ceil(r.height * scale).toInt().coerceIn(1, kind.maxHeight)
    return GlassPlan(r, width, height)
}

/** Exact identity, not equals() of page/view or a matching URL. Window crop and
 * scroll coordinates belong to a specific rendered document generation. */
internal class GlassIdentity(
    val page: Any, val view: Any, val generation: Long, val scrollX: Int, val scrollY: Int,
    val web: GlassRect, val layout: Long
) {
    fun matches(other: GlassIdentity): Boolean =
        page === other.page && view === other.view && generation == other.generation &&
            scrollX == other.scrollX && scrollY == other.scrollY && web == other.web && layout == other.layout
}

/** Main-thread only, one outstanding task regardless of rejected invalidations.
 * Do not release the flight until the worker's finally block completes. */
internal class GlassFlightGate(private val intervalMs: Long = 240) {
    private var lastAttempt: Long? = null
    private var generation = 0L
    private var next = 0L
    private var outstanding: Ticket? = null
    internal data class Ticket(val serial: Long, val generation: Long)
    fun begin(now: Long): Ticket? {
        if (outstanding != null || lastAttempt?.let { now - it < intervalMs } == true) return null
        lastAttempt = now
        return Ticket(++next, generation).also { outstanding = it }
    }
    fun invalidate() { generation++ }
    fun accepts(ticket: Ticket): Boolean = outstanding == ticket && ticket.generation == generation
    fun end(ticket: Ticket) { if (outstanding == ticket) outstanding = null }
    val busy get() = outstanding != null
}

/** Two-pass separable box blur shared across every control.
 * Caller owns input; scratch/output are bounded and raw scratch zeroed. Reject
 * transparent software WebView output; it is not evidence of page paint. */
internal fun blurGlass(pixels: IntArray, width: Int, height: Int, kind: GlassKind, radius: Int = 2): IntArray? {
    require(width in 1..kind.maxWidth && height in 1..kind.maxHeight &&
        pixels.size == width * height && radius in 1..4)
    if (pixels.any { it ushr 24 != 255 }) return null
    val scratch = IntArray(pixels.size)
    val out = IntArray(pixels.size)
    val divisor = radius * 2 + 1
    fun pass(source: IntArray, dest: IntArray, horizontal: Boolean) {
        for (y in 0 until height) for (x in 0 until width) {
            var r = 0; var g = 0; var b = 0
            for (d in -radius..radius) {
                val ix = if (horizontal) (x + d).coerceIn(0, width - 1) else x
                val iy = if (horizontal) y else (y + d).coerceIn(0, height - 1)
                val color = source[iy * width + ix]
                r += color ushr 16 and 255; g += color ushr 8 and 255; b += color and 255
            }
            dest[y * width + x] = 0xff000000.toInt() or
                (((r + divisor / 2) / divisor) shl 16) or
                (((g + divisor / 2) / divisor) shl 8) or ((b + divisor / 2) / divisor)
        }
    }
    try {
        pass(pixels, scratch, horizontal = true)
        pass(scratch, out, horizontal = false)
    } finally { scratch.fill(0) }
    return out
}

/** Retained original filter contract and tests; not the new material path. */
internal fun coarseGlass(pixels: IntArray, width: Int, height: Int): IntArray {
    require(width in 1..96 && height in 1..28 && pixels.size == width * height)
    val out = IntArray(pixels.size)
    for (y in 0 until height) for (x in 0 until width) {
        var a = 0; var r = 0; var g = 0; var b = 0
        for (dy in -1..1) for (dx in -1..1) {
            val c = pixels[(y + dy).coerceIn(0, height - 1) * width + (x + dx).coerceIn(0, width - 1)]
            a += c ushr 24 and 255; r += c ushr 16 and 255; g += c ushr 8 and 255; b += c and 255
        }
        out[y * width + x] = (((a + 4) / 9) shl 24) or (((r + 4) / 9) shl 16) or
            (((g + 4) / 9) shl 8) or ((b + 4) / 9)
    }
    return out
}

internal fun glassComposite(base: Int, background: Int, alpha: Float): Int {
    val a = alpha.coerceIn(0f, 1f)
    fun channel(shift: Int): Int =
        ((((base ushr shift and 255) * a + (background ushr shift and 255) * (1 - a))
            .roundToInt().coerceIn(0, 255)) shl shift)
    return 0xff000000.toInt() or channel(16) or channel(8) or channel(0)
}

internal fun glassContrast(a: Int, b: Int): Double {
    fun luminance(color: Int): Double {
        fun linear(shift: Int): Double {
            val v = (color ushr shift and 255) / 255.0
            return if (v <= .04045) v / 12.92 else ((v + .055) / 1.055).pow(2.4)
        }
        return .2126 * linear(16) + .7152 * linear(8) + .0722 * linear(0)
    }
    val one = luminance(a); val two = luminance(b)
    return (maxOf(one, two) + .05) / (minOf(one, two) + .05)
}

/** Choose a conservative monotonic tint against black AND white. A foreground
 * may sit between colors, so its luminance must not lie between extremes.
 * Return null if even opaque base can't meet the requested text contrast. */
internal fun glassTintOpacity(base: Int, foregrounds: List<Int>, minimum: Float): Float? {
    require(foregrounds.isNotEmpty() && minimum.isFinite())
    val start = ceil(minimum.coerceIn(0f, 1f) * 100).toInt()
    for (n in start..100) {
        val opacity = n / 100f
        val low = glassComposite(base, 0xff000000.toInt(), opacity)
        val high = glassComposite(base, 0xffffffff.toInt(), opacity)
        // If both extremal contrast ratios meet 4.5, a foreground could still
        // lie between them; with fixed tint and monotonic RGB endpoints, also
        // require that foreground contrasts on the same luminance side.
        if (foregrounds.all { fg ->
                val l = glassContrast(fg, low); val h = glassContrast(fg, high)
                // Black/white ratio increases monotonically with luminance.
                val black = 0xff000000.toInt()
                val f = glassContrast(fg, black)
                val a = glassContrast(low, black); val b = glassContrast(high, black)
                (f <= a || f >= b) && l >= 4.5 && h >= 4.5
            }) return opacity
    }
    return null
}
