package dev.parallax.browser

import android.os.Build
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** Additional bounded existing-feature smoke. Host must prove exact dedicated
 * synthetic AVD and disconnected state before running; no external requests. */
class BrowserToolsAcceptanceTest {
    @get:Rule(order = 0)
    val syntheticOnly = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                Assume.assumeTrue("Explicit synthetic offline QA required",
                    InstrumentationRegistry.getArguments().getString("parallaxCloudQA") == "true")
                val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
                assertEquals("Dedicated emulator only", "1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
                assertEquals(34, Build.VERSION.SDK_INT)
                assertEquals("1", device.executeShellCommand("settings get global airplane_mode_on").trim())
                assertEquals("0", device.executeShellCommand("settings get global wifi_on").trim())
                assertEquals("0", device.executeShellCommand("settings get global mobile_data").trim())
                base.evaluate()
            }
        }
    }
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrument)
    private val host = "tools.fixture.test"
    private val title = "Parallax Tools QA"
    private val marker = UUID.randomUUID().toString()
    private val html = """<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>Parallax Tools QA</title><article><h1>Quiet orbital reading fixture</h1>
        <p>quartzmarker one</p><p>quartzmarker two</p><p>quartzmarker three</p>
        <p>Read without navigation clutter.</p></article>"""

    private fun <T> main(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        instrument.runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }
    private fun current(): Page {
        ui.waitUntil(10000) { main { ui.activity.integration.current != null } }
        assertFalse(privateSession)
        return main { requireNotNull(ui.activity.integration.current) }
    }
    private fun openFixture(page: Page, suffix: String): String {
        require(suffix.matches(Regex("[a-z0-9-]+")))
        val address = "https://$host/$marker/$suffix"
        main {
            val web = page.web
            installFixture(web, host, html)
            page.open(address)
        }
        ui.waitUntil(16000) { main {
            fixtureReady(page, address, title) && page.live?.isAttachedToWindow == true
        } }
        assertTrue(fixtureJs(page, "document.querySelector('h1').textContent").contains("Quiet orbital reading fixture"))
        return address
    }
    private fun menu() = ui.onNodeWithContentDescription("Page actions")
        .assertIsDisplayed().performTouchInput { click(center) }
    private fun action(label: String) = chooseExpandedAction(ui, label)

    @Test
    fun actualFindReaderAndDesktopToggle() {
        val page = current()
        val address = openFixture(page, "tools")
        val mobileUa = main { page.web.settings.userAgentString }
        menu()
        action("Find in page")
        val find = ui.onNodeWithContentDescription("Find text").assertIsDisplayed()
        find.performClick().assertIsFocused().performTextInput("quartzmarker")
        fun found(status: String) {
            ui.waitUntil(10000) { ui.onAllNodesWithText(status).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(status).assertIsDisplayed()
        }
        found("1 of 3")
        ui.onNodeWithText("Next").assertIsDisplayed().performTouchInput { click(center) }
        found("2 of 3")
        ui.onNodeWithText("Previous").assertIsDisplayed().performTouchInput { click(center) }
        found("1 of 3")
        find.performTextReplacement("notpresentfixture")
        found("No matches")
        find.performImeAction()
        ui.onNodeWithContentDescription("Back").assertIsDisplayed().performTouchInput { click(center) }

        // The submenu Back returns to the real Page menu.
        expandRevisionMenu(ui)
        revealExpandedAction(ui, "Tabs").assertIsDisplayed()
        action("Reader")
        ui.waitUntil(10000) {
            ui.onAllNodesWithText("Quiet orbital reading fixture", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("Quiet orbital reading fixture", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Read without navigation clutter.", substring = true).assertIsDisplayed()
        ui.onNodeWithContentDescription("Back").assertIsDisplayed().performTouchInput { click(center) }
        action("Desktop site")
        ui.waitUntil(15000) { main {
            page.desktop && fixtureReady(page,address,title) && page.web.settings.useWideViewPort &&
                page.web.settings.loadWithOverviewMode && page.web.settings.userAgentString != mobileUa
        } }
        assertFalse("Actual desktop navigator UA must not report mobile", fixtureJs(page,"navigator.userAgent").contains(" Mobile"))
        menu()
        action("Mobile site")
        ui.waitUntil(15000) { main {
            !page.desktop && fixtureReady(page,address,title) && page.web.settings.userAgentString == mobileUa &&
                !page.web.settings.useWideViewPort && !page.web.settings.loadWithOverviewMode
        } }
        assertSame(page,current())
        assertEquals(address,main { page.address })
    }

    private fun blankTab(): Page {
        val before = current()
        ui.waitUntil(12000) {
            nativeBrowserActivityMatches(nativeFrontActivity(device), "MainActivity") &&
                main { ui.activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                    ui.activity.hasWindowFocus() && ui.activity.integration.current === before }
        }
        ui.onNodeWithContentDescription("New tab").assertIsDisplayed().performTouchInput { click(center) }
        ui.onNodeWithContentDescription("New tab search input").assertIsDisplayed().assertIsFocused()
        ui.mainClock.advanceTimeBy(320)
        ui.onNodeWithText("Open blank tab").assertIsDisplayed().assertHasClickAction()
            .performTouchInput { click(center) }
        ui.waitUntil(10000) { main { ui.activity.integration.current !== before } }
        ui.waitUntil(6000) { ui.onAllNodesWithContentDescription("New tab search input").fetchSemanticsNodes().isEmpty() }
        return current().also { assertEquals("",main { it.address }) }
    }

    @Test
    fun actualTwelveTabLiveRendererBound() {
        val tracked = mutableListOf<Page>()
        val addresses = mutableListOf<String>()
        val first = blankTab()
        var maxLive = 0
        fun checkBound(active: Page) {
            ui.waitUntil(6000) { main {
                ui.activity.integration.current === active && tracked.count { it.live != null } <= 4
            } }
            val live = main { tracked.count { it.live != null } }
            assertTrue("Current must have a real live WebView", main { active.live != null })
            assertTrue("Live WebView bound: $live", live in 1..4)
            maxLive = maxOf(maxLive,live)
        }
        repeat(12) { index ->
            val page = if (index == 0) first else blankTab()
            tracked.add(page)
            addresses.add(openFixture(page,"stress-$index"))
            checkBound(page)
        }
        val ids = tracked.map { it.id }
        assertEquals("Twelve distinct tabs",12,ids.distinct().size)
        assertNull("Oldest normal view must have been evicted",main { tracked.first().live })
        assertNull("Fifth-most recent must be evicted",main { tracked[7].live })
        val library = tracked.last().library
        ui.waitUntil(8000) { runBlocking { library.dao.tabs().filter { it.id in ids }.map { it.id } == ids } }
        val saved = runBlocking { library.dao.tabs().filter { it.id in ids } }
        assertEquals(ids,saved.map { it.id })
        assertEquals(addresses,saved.map { it.url })
        assertEquals(ids.last(),saved.single { it.active }.id)

        // Four user-driven horizontal address swipes select the fifth-most
        // recent tab, forcing an actual evicted view to be recreated. Each
        // selected page must still show the saved URL before fixture re-open.
        for (index in 10 downTo 7) {
            val expected = tracked[index]
            ui.onNodeWithTag("browser-address").assertIsDisplayed().performTouchInput {
                swipe(Offset(width * .13f,center.y),Offset(width * .87f,center.y),300L)
            }
            ui.waitUntil(12000) { main { ui.activity.integration.current === expected && expected.live != null } }
            assertEquals(addresses[index],main { expected.address })
            // Unintercepted offline restore may show a fail-closed page. Use a
            // fresh distinct same-origin synthetic document for actual content,
            // not a false timing assumption or cached previous body.
            openFixture(expected,"return-$index")
            checkBound(expected)
        }
        val pss = device.executeShellCommand("dumpsys meminfo ${instrument.targetContext.packageName}")
            .lineSequence().firstOrNull { "TOTAL PSS:" in it }.orEmpty().trim()
        println("PARALLAX_TAB_CAP created=12 peak_tracked_live=$maxLive current_index=7 $pss")
        assertEquals(ids[7],current().id)
    }
}
