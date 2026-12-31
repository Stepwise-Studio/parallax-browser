package dev.parallax.browser

import org.junit.Assert.*
import org.junit.Test

class SettingsToggleMetricsTest {
    @Test fun thumbNeverChangesSizeAndEndsInsideTrack() {
        assertEquals(34, SettingsToggleMetrics.TrackWidthDp)
        assertEquals(20, SettingsToggleMetrics.TrackHeightDp)
        assertEquals(14, SettingsToggleMetrics.ThumbDiameterDp)
        assertTrue(SettingsToggleMetrics.RowMinHeightDp >= 48)
        assertEquals(10f, SettingsToggleMetrics.thumbCenterDp(0f, false), .001f)
        assertEquals(24f, SettingsToggleMetrics.thumbCenterDp(1f, false), .001f)
        assertEquals(17f, SettingsToggleMetrics.thumbCenterDp(.5f, false), .001f)
        assertEquals(24f, SettingsToggleMetrics.thumbCenterDp(0f, true), .001f)
        assertEquals(10f, SettingsToggleMetrics.thumbCenterDp(1f, true), .001f)
    }
}
