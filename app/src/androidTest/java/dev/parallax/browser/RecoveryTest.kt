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
        val target = "https://recovery.fixture.test/"
        val html = "<!doctype html><title>Recovery fixture</title><main>Local recovery check</main>"
        ui.runOnIdle {
            assertTrue(page.web.settings.safeBrowsingEnabled)
            installFixture(page.web,"recovery.fixture.test",html)
            page.open(target)
        }
        ui.waitUntil(12000) { fixtureReady(page,target,"Recovery fixture") }
        val lost = ui.runOnIdle { page.live!! }
        ui.runOnIdle { assertTrue(lost.webViewRenderProcess!!.terminate()) }
        ui.waitUntil(10000) { page.rendererLost && page.navigation.failure == NavigationFailure.RendererGone &&
            page.live == null && page.integration.fullscreen == null }
        ui.onNodeWithText("This page stopped responding").assertIsDisplayed()
        ui.onNodeWithText("Reload page").assertIsDisplayed().performTouchInput { click(center) }
        ui.waitUntil(10000) { !page.rendererLost && page.live != null && page.live !== lost &&
            page.address == target }
        // Renderer replacement destroys the old interceptor. The first offline
        // retry proves a fresh WebView and target; install the responder before
        // the next synthetic navigation to prove the replacement can really load.
        ui.runOnIdle {
            installFixture(page.web,"recovery.fixture.test",html)
            page.open(target)
        }
        ui.waitUntil(12000) { fixtureReady(page,target,"Recovery fixture") }
        ui.onNodeWithTag("browser-address").assertIsDisplayed().assertHasClickAction()
    }
}
