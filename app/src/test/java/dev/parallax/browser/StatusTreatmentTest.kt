package dev.parallax.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class StatusTreatmentTest {
    @Test fun usesDarkIconsOnLightPagesAndLightIconsOnDarkPages() {
        assertEquals(StatusTreatment(darkIcons = true),
            statusTreatment(intArrayOf(0xffeeeeee.toInt(), 0xfff9fafc.toInt())))
        assertEquals(StatusTreatment(darkIcons = false),
            statusTreatment(intArrayOf(0xff182232.toInt(), 0xff292935.toInt())))
    }

    @Test fun shadesMixedOrUnavailablePixelsRatherThanGuessingContrast() {
        val shaded = StatusTreatment(darkIcons = false, shade = true)
        assertEquals(shaded, statusTreatment(intArrayOf(0xff000000.toInt(), 0xffffffff.toInt())))
        assertEquals(shaded, statusTreatment(intArrayOf()))
    }

    @Test fun removesItsOwnShadeFromTheContrastSample() {
        assertEquals(StatusTreatment(darkIcons = true),
            statusTreatment(intArrayOf(0xff6d6d6d.toInt()), alreadyShaded = true))
        assertEquals(StatusTreatment(darkIcons = false),
            statusTreatment(intArrayOf(0xff0a0e17.toInt()), alreadyShaded = true))
    }
}
