package dev.parallax.browser

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.filters.SdkSuppress
import org.junit.*
import org.junit.Assert.*

class RecoveryTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    @SdkSuppress(minSdkVersion = 29)
    @Test fun rendererExit() {
        ui.waitUntil(10000) { ui.activity.integration.current != null }
        val page = ui.activity.integration.current!!
        ui.runOnIdle {
            assertTrue(page.web.settings.safeBrowsingEnabled)
            page.address = "https://example.org/"
            page.web.loadDataWithBaseURL(page.address,"<title>Recovery fixture</title>OK","text/html","UTF-8",page.address)
        }
        ui.waitUntil(10000) { page.title == "Recovery fixture" }
        ui.runOnIdle { assertTrue(page.web.webViewRenderProcess!!.terminate()) }
        ui.waitUntil(10000) { page.rendererLost }
        ui.onNodeWithText("Reload page").performClick()
        ui.waitUntil(10000) { !page.rendererLost && page.live != null }
    }
}
