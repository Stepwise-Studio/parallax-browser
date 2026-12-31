package dev.parallax.browser

/** Smaller visual switch; the entire enclosing settings row remains the
 * single accessible toggle target. Thumb diameter does not depend on state. */
internal object SettingsToggleMetrics {
    const val TrackWidthDp = 34
    const val TrackHeightDp = 20
    const val ThumbDiameterDp = 14
    const val RowMinHeightDp = 52

    fun thumbCenterDp(progress: Float, rtl: Boolean): Float {
        val inset = (TrackHeightDp - ThumbDiameterDp) / 2f
        val start = inset + ThumbDiameterDp / 2f
        val x = start + (TrackWidthDp - 2 * start) * progress.coerceIn(0f, 1f)
        return if (rtl) TrackWidthDp - x else x
    }
}
