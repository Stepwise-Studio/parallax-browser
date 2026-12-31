package dev.parallax.browser

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import androidx.test.uiautomator.*
import org.junit.*
import org.junit.Assert.*

class IntegrationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    @Test fun originsAndRole() {
        val integration = ui.activity.integration
        assertNull(integration.origin("intent://example.org"))
        assertNull(integration.origin("https://good.example@other.example"))
        assertNull(integration.origin("file:///test"))
        assertEquals("https://example.org:8443",integration.origin("https://example.org:8443/page"))
        ui.runOnIdle { integration.defaultBrowser() }
        try { assertTrue(device.wait(Until.hasObject(By.textContains("Parallax")),5000)) }
        finally { device.pressBack() }
    }

    @Test fun wholeToolbarHidesAndRestoresOnScroll() {
        val url = "https://toolbar.fixture.test/"
        val instrument = InstrumentationRegistry.getInstrumentation()
        ui.waitUntil(10000) { ui.activity.integration.current != null }
        val page = ui.activity.integration.current!!
        val loaded = java.util.concurrent.atomic.AtomicBoolean()
        val address = ui.onNodeWithTag("browser-address")
        val newTab = ui.onNodeWithContentDescription("New tab")
        val actions = ui.onNodeWithContentDescription("Page actions")
        val editor = ui.onNodeWithContentDescription("Search or enter address")

        ui.runOnIdle {
            val original = page.web.webViewClient
            page.web.webViewClient = object : android.webkit.WebViewClient() {
                override fun shouldInterceptRequest(v: android.webkit.WebView, req: android.webkit.WebResourceRequest) =
                    if (req.url.host == "toolbar.fixture.test") android.webkit.WebResourceResponse(
                        "text/html", "utf-8",
                        ("<!doctype html><meta name=viewport content='width=device-width'>" +
                            "<title>Scroll fixture</title><main style='height:3000px'>Scroll fixture</main>").byteInputStream()
                    ) else original.shouldInterceptRequest(v, req)

                override fun onPageStarted(v: android.webkit.WebView, u: String?, icon: android.graphics.Bitmap?) =
                    original.onPageStarted(v, u, icon)

                override fun onPageFinished(v: android.webkit.WebView, u: String?) {
                    original.onPageFinished(v, u)
                    if (u == url) loaded.set(true)
                }
            }
            page.open(url)
        }

        fun check(timeout: Long = 8000, condition: () -> Boolean) {
            ui.waitUntil(timeout) {
                var ready = false
                instrument.runOnMainSync { ready = condition() }
                ready
            }
        }
        fun scroll(dp: Int) = ui.runOnIdle {
            val density = page.web.resources.displayMetrics.density
            page.web.scrollTo(0, (dp * density).toInt())
        }
        fun assertControls(visible: Boolean) {
            for (node in listOf(address, newTab, actions)) {
                if (visible) node.assertIsDisplayed().assertHasClickAction() else node.assertDoesNotExist()
            }
        }

        check { loaded.get() && page.progress == 100 && page.web.canScrollVertically(1) && page.web.scrollY == 0 }
        assertControls(true)
        scroll(520)
        check { page.compact && !page.atDocumentEnd }
        assertControls(false)
        scroll(420)
        check { !page.compact && page.web.scrollY > 0 }
        assertControls(true)
        scroll(650)
        check { page.compact && !page.atDocumentEnd }
        assertControls(false)
        scroll(0)
        check { !page.compact && page.web.scrollY == 0 }
        assertControls(true)

        address.performClick()
        editor.assertIsFocused()
        check {
            androidx.core.view.ViewCompat.getRootWindowInsets(ui.activity.window.decorView)
                ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
        }
        editor.performTextReplacement("toolbarcheck")
        editor.assertTextContains("toolbarcheck")
        device.pressBack()
        ui.waitUntil(5000) {
            ui.onAllNodes(hasContentDescription("Search or enter address")).fetchSemanticsNodes().isEmpty()
        }
        assertControls(true)
        address.performTouchInput { swipe(center, center.copy(y = -2f * height), 220L) }
        ui.onNodeWithText("Done").assertIsDisplayed()
    }

    @Test fun hugeiconsKeepBrowserControlTargetsAndLabels() {
        ui.waitUntil(10000) { ui.activity.integration.current != null }
        ui.runOnIdle {
            for (icon in listOf(R.drawable.hugeicons_add_01, R.drawable.hugeicons_cancel_01, R.drawable.hugeicons_more_vertical)) {
                val vector = ui.activity.getDrawable(icon)!!
                val bitmap = android.graphics.Bitmap.createBitmap(48, 48, android.graphics.Bitmap.Config.ARGB_8888)
                try {
                    vector.setBounds(0, 0, bitmap.width, bitmap.height)
                    vector.draw(android.graphics.Canvas(bitmap))
                    val all = IntArray(bitmap.width * bitmap.height)
                    bitmap.getPixels(all, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                    assertTrue("Vector $icon did not render", all.any { android.graphics.Color.alpha(it) > 128 })
                    for (i in 0 until bitmap.width) {
                        assertEquals(0, android.graphics.Color.alpha(bitmap.getPixel(i, 0)))
                        assertEquals(0, android.graphics.Color.alpha(bitmap.getPixel(i, bitmap.height - 1)))
                        assertEquals(0, android.graphics.Color.alpha(bitmap.getPixel(0, i)))
                        assertEquals(0, android.graphics.Color.alpha(bitmap.getPixel(bitmap.width - 1, i)))
                    }
                } finally { bitmap.recycle() }
            }
        }

        fun checkTarget(description: String) = ui.onNodeWithContentDescription(description)
            .assertIsDisplayed().assertHasClickAction().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)

        checkTarget("New tab")
        checkTarget("Page actions").performClick()
        ui.onNodeWithText("Tabs").assertIsDisplayed().performClick()
        ui.onNodeWithContentDescription("Close new tab").assertDoesNotExist()
        val activeId = ui.activity.integration.current!!.id
        assertTrue(tabCard(activeId).actions().single { it.label == "Close tab" }.let { action ->
            ui.runOnIdle { action.action() }
        })
        val original = ui.activity.integration.current
        checkTarget("New tab").performTouchInput { click(center) }
        ui.onNodeWithContentDescription("New tab search input").assertIsDisplayed()
        ui.onNodeWithContentDescription("Private search").assertIsDisplayed()
        device.pressBack()
        ui.waitForIdle()
        ui.waitUntil(5000) { ui.activity.integration.current != null && ui.activity.integration.current !== original }
    }

    private fun tabCard(id: String) = ui.onNodeWithTag("recent-tab-$id")

    private fun SemanticsNodeInteraction.actions() =
        fetchSemanticsNode().config[SemanticsActions.CustomActions]

    private fun openTabs() {
        ui.onNodeWithContentDescription("Page actions").assertIsDisplayed().performClick()
        ui.onNodeWithText("Tabs").assertIsDisplayed().performClick()
    }

    private fun waitForFrontTab(id: String) {
        try {
            ui.waitUntil(6000) {
                ui.onAllNodes(hasTestTag("recent-tab-$id")).fetchSemanticsNodes()
                    .any { it.config.getOrNull(SemanticsProperties.Selected) == true }
            }
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            val current = ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))
                .fetchSemanticsNodes().map { node ->
                    node.config.getOrNull(SemanticsProperties.TestTag) to
                        node.config.getOrNull(SemanticsProperties.Selected)
                }
            throw AssertionError("Expected front tab $id; composed cards: $current", failure)
        }
        tabCard(id).assertIsDisplayed().assertIsSelected()
    }

    private fun dragTabGrip(id: String, right: Boolean) {
        val direction = if (right) 1f else -1f
        val distance = 84f * ui.activity.resources.displayMetrics.density * direction
        ui.onNodeWithTag("recent-tab-grip-$id", useUnmergedTree = true)
            .assertIsDisplayed().performTouchInput {
                swipe(center, center + Offset(distance, 0f), 350L)
            }
    }

    @Test fun recentTabSwipesPageCloseAndReorderWithoutLosingSavedOrder() {
        val library = Library.get(ui.activity)
        ui.waitUntil(10000) { ui.activity.integration.current != null }
        ui.waitUntil(5000) { runBlocking { library.dao.tabs().isNotEmpty() } }
        val a = Tab(id = "fixture-a", title = "Fixture Alpha", active = true, position = 0)
        val b = Tab(id = "fixture-b", title = "Fixture Birch", position = 1)
        val c = Tab(id = "fixture-c", title = "Fixture Cedar", position = 2)
        runBlocking { library.dao.replace(listOf(a, b, c)) }
        ui.activityRule.scenario.recreate()
        ui.waitUntil(10000) { ui.activity.integration.current?.id == a.id }

        fun order() = runBlocking { library.dao.tabs().map { it.id } }
        fun checkOrder(vararg tabs: Tab) {
            val expected = tabs.map { it.id }
            try { ui.waitUntil(6000) { order() == expected } }
            catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
                throw AssertionError("Expected tab order $expected; persisted order was ${order()}", failure)
            }
        }

        openTabs()
        waitForFrontTab(a.id)
        ui.onNodeWithContentDescription("Close Fixture Alpha").assertDoesNotExist()
        assertEquals(listOf("Close tab", "Move tab later"), tabCard(a.id).actions().map { it.label })

        tabCard(a.id).performTouchInput {
            swipe(Offset(width * .85f, center.y), Offset(width * .12f, center.y), 220L)
        }
        waitForFrontTab(b.id)
        assertEquals(listOf(a.id, b.id, c.id), order())

        dragTabGrip(b.id, right = true)
        checkOrder(a, c, b)
        waitForFrontTab(b.id)
        dragTabGrip(b.id, right = false)
        checkOrder(a, b, c)
        waitForFrontTab(b.id)
        dragTabGrip(b.id, right = false)
        checkOrder(b, a, c)
        waitForFrontTab(b.id)
        assertEquals(listOf("Close tab", "Move tab later"), tabCard(b.id).actions().map { it.label })

        ui.activityRule.scenario.recreate()
        ui.waitUntil(10000) { ui.activity.integration.current?.id == a.id }
        assertEquals(listOf(b.id, a.id, c.id), order())
        openTabs()
        waitForFrontTab(a.id)

        val moveLater = tabCard(a.id).actions().single { it.label == "Move tab later" }
        assertTrue(ui.runOnIdle { moveLater.action() })
        checkOrder(b, c, a)
        waitForFrontTab(a.id)

        tabCard(a.id).performTouchInput {
            swipe(Offset(center.x, height * .8f), Offset(center.x, height * .18f), 250L)
        }
        checkOrder(b, c)
        waitForFrontTab(c.id)
        assertFalse(tabCard(c.id).actions().any { it.label == "Move tab later" })
        val closeC = tabCard(c.id).actions().single { it.label == "Close tab" }
        assertTrue(ui.runOnIdle { closeC.action() })
        checkOrder(b)
        ui.waitUntil(5000) { ui.activity.integration.current?.id == b.id }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun homeAsciiArtRespectsMotionAndKeepsSearchAndFavouritesUsable() {
        ui.waitUntil(10000) { ui.activity.integration.current != null }
        val page = ui.activity.integration.current!!
        val url = "https://home-art.fixture.test/"
        val title = "Favourite fixture page"
        if (InstrumentationRegistry.getArguments().getString("compact") == "true") {
            assertTrue("The compact run did not use a narrow screen",
                ui.activity.resources.configuration.screenWidthDp < 360)
        }
        val expectsMotion = ui.runOnIdle { android.animation.ValueAnimator.areAnimatorsEnabled() }
        if (InstrumentationRegistry.getArguments().getString("motion") != null) {
            assertEquals(InstrumentationRegistry.getArguments().getString("motion") == "true", expectsMotion)
        }

        val art = ui.onNodeWithTag("home-ascii-art").assertIsDisplayed()
        fun frame(): IntArray {
            val map = art.captureToImage().toPixelMap()
            return IntArray(map.width * map.height) { i -> map[i % map.width, i / map.width].toArgb() }
        }
        val map = art.captureToImage().toPixelMap()
        var glyphPixels = 0
        fun contrast(a: Int, b: Int) = listOf(0, 8, 16).maxOf { shift ->
            kotlin.math.abs((a ushr shift and 255) - (b ushr shift and 255))
        }
        for (y in 0 until map.height) for (x in 0 until map.width) {
            if (contrast(map[x, y].toArgb(), map[0, y].toArgb()) > 18) glyphPixels++
        }
        assertTrue("The ASCII glyphs did not render inside the art area", glyphPixels > 25)
        val before = frame()
        var moved = false
        repeat(7) {
            if (!moved) {
                android.os.SystemClock.sleep(190)
                moved = !before.contentEquals(frame())
            }
        }
        assertEquals("Rendered art disagrees with Android's animation preference", expectsMotion, moved)

        ui.onNodeWithTag("browser-address").assertIsDisplayed().performClick()
        ui.onNodeWithContentDescription("Search or enter address").assertIsFocused()
        ui.onNodeWithContentDescription("Cancel editing").assertIsDisplayed().performClick()
        ui.runOnIdle {
            val original = page.web.webViewClient
            page.web.webViewClient = object : android.webkit.WebViewClient() {
                override fun shouldInterceptRequest(view: android.webkit.WebView, request: android.webkit.WebResourceRequest) =
                    if (request.url.host == "home-art.fixture.test") android.webkit.WebResourceResponse(
                        "text/html", "utf-8", "<!doctype html><title>Local art fixture</title><p>Local</p>".byteInputStream()
                    ) else original.shouldInterceptRequest(view, request)
                override fun onPageStarted(view: android.webkit.WebView, url: String?, icon: android.graphics.Bitmap?) =
                    original.onPageStarted(view, url, icon)
                override fun onPageFinished(view: android.webkit.WebView, url: String?) = original.onPageFinished(view, url)
            }
        }
        runBlocking { page.library.dao.save(Link("Favourites", url, title)) }
        ui.waitUntil(6000) { ui.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(title).assertIsDisplayed().assertHasClickAction().performClick()
        ui.waitUntil(8000) { page.address == url && page.title == "Local art fixture" }
        art.assertDoesNotExist()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun addressSelectionColorsAreRenderedAndEditableInBothThemes() {
        val value = "PARALLAX TEST FIELD"
        val title = "Search or enter address"
        ui.waitUntil(10000) { ui.activity.integration.current != null }
        val library = Library.get(ui.activity)

        for ((dark, theme) in listOf(false to "Light", true to "Dark")) {
            ui.runOnIdle { library.set("Appearance", theme) }
            ui.waitUntil(10000) { library.prefs.value["Appearance"] == theme }
            ui.onNodeWithTag("browser-address").performClick()
            val editor = ui.onNodeWithContentDescription(title).assertIsFocused()
            editor.performTextInput(value)
            editor.assertTextContains(value)
            // Exercise actual hardware-key events through the focused editor and IME.
            editor.performKeyInput {
                keyDown(Key.CtrlLeft)
                pressKey(Key.A)
                keyUp(Key.CtrlLeft)
            }
            ui.waitUntil(5000) {
                editor.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange] ==
                    TextRange(0, value.length)
            }
            val pixels = editor.captureToImage().toPixelMap()
            val palette = browserSelection(dark)
            fun close(a: Int, b: Int) = listOf(0, 8, 16).all { shift ->
                kotlin.math.abs((a ushr shift and 255) - (b ushr shift and 255)) <= 8
            }
            var sawInk = false
            var sawFill = false
            for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
                val pixel = pixels[x, y].toArgb()
                if (!sawInk && close(pixel, palette.inkArgb)) sawInk = true
                if (!sawFill && close(pixel, palette.fillArgb)) sawFill = true
            }
            assertTrue("Selected foreground blue was not rendered in $theme", sawInk)
            assertTrue("Selection fill was not rendered in $theme", sawFill)

            editor.performKeyInput {
                pressKey(Key.DirectionLeft)
                repeat(7) { pressKey(Key.DirectionRight) }
            }
            ui.waitUntil(5000) {
                editor.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange] == TextRange(7)
            }
            editor.performTextInput("X")
            editor.assertTextContains(value.take(7) + "X" + value.drop(7))
            device.pressBack()
            ui.waitUntil(5000) { ui.onAllNodes(hasContentDescription(title)).fetchSemanticsNodes().isEmpty() }
        }
    }

    private fun openSettings() {
        ui.waitUntil(10000) { ui.activity.integration.current != null }
        ui.onNodeWithContentDescription("Page actions").performClick()
        ui.onNodeWithText("Settings").performClick()
        ui.onNodeWithTag("parallax-settings").assertIsDisplayed()
    }

    private fun settingsRow(title: String): SemanticsNodeInteraction {
        ui.onNodeWithTag("parallax-settings").performScrollToNode(hasText(title))
        return ui.onNodeWithText(title).assertIsDisplayed()
    }

    private fun selectSetting(title: String, value: String) {
        settingsRow(title).performClick()
        ui.onNodeWithText(value).assertIsDisplayed().performClick()
    }

    @Test fun passwordSettingsShowsSystemStatusAndReturnsFromAndroidSettings() {
        openSettings()
        val expected = ui.runOnIdle { androidAutofillAvailability(ui.activity, privateSession = false) }
        val systemTarget = ui.runOnIdle { androidSettingsIntent(ui.activity)?.component }
        assertNotNull("The emulator should have Android Settings", systemTarget)
        assertNotEquals(ui.activity.packageName, systemTarget!!.packageName)
        ui.onNodeWithTag("parallax-settings").performScrollToNode(hasTestTag("android-autofill-status"))
        ui.onNodeWithTag("android-autofill-status").assertIsDisplayed().assertTextContains(expected.label)
        val original = ui.activity.integration.current

        settingsRow("Open Android Settings").assertHasClickAction().performTouchInput { click(center) }
        ui.waitUntil(15000) { frontActivity().contains("${systemTarget.packageName}/") }
        assertTrue("Android Settings did not expose a visible window after launch",
            device.wait(Until.hasObject(By.pkg(systemTarget.packageName)), 8000))
        device.pressBack()
        ui.waitUntil(12000) { frontActivity().contains(".MainActivity ") }
        ui.onNodeWithTag("parallax-settings").assertIsDisplayed()
        ui.onNodeWithTag("parallax-settings").performScrollToNode(hasTestTag("android-autofill-status"))
        ui.onNodeWithTag("android-autofill-status").assertTextContains(expected.label)
        ui.onNodeWithText("Back").performTouchInput { click(center) }
        ui.onNodeWithTag("parallax-settings").assertDoesNotExist()
        ui.runOnIdle { assertSame(original, ui.activity.integration.current) }
    }

    private fun frontActivity(): String = device.executeShellCommand("dumpsys activity activities")
        .lineSequence().firstOrNull {
            ("topResumedActivity" in it || "mResumedActivity" in it) && "ActivityRecord" in it
        }?.trim().orEmpty()

    @SdkSuppress(minSdkVersion = 28)
    @Test fun passwordSettingsStayOutOfPrivateBrowsing() {
        ui.waitUntil(10000) { ui.activity.integration.current != null }
        ui.runOnIdle { ui.activity.openPrivateBrowser() }
        ui.waitUntil(12000) { frontActivity().contains(".PrivateActivity ") }
        requireNotNull(device.wait(Until.findObject(By.desc("Page actions")), 12000)) {
            "The blank isolated private session did not show its menu"
        }.click()
        val end = requireNotNull(device.wait(Until.findObject(By.text("End private session")), 5000))
        assertFalse("The browser must not offer password settings in private mode",
            device.hasObject(By.text("Settings")))
        end.click()
        ui.waitUntil(8000) { frontActivity().contains(".MainActivity ") }
    }

    @Test fun dedicatedSettingsShowsOptionsAndPersistsChanges() {
        val library = Library.get(ui.activity)
        openSettings()
        selectSetting("Search engine", "DuckDuckGo")
        settingsRow("Recent links").assertIsOff().performClick()
        selectSetting("App appearance", "Dark")
        selectSetting("Start-page wallpaper", "Ocean")
        ui.waitUntil(10000) {
            val prefs = library.prefs.value
            prefs["Engine"] == "DuckDuckGo" && prefs["Recents"] == "On" &&
                prefs["Appearance"] == "Dark" && prefs["Wallpaper"] == "Ocean"
        }

        settingsRow("Clear cookies and site storage").performClick()
        ui.onNodeWithText("Clear site data?").assertIsDisplayed()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Clear site data now").assertDoesNotExist()
        settingsRow("Set default browser").assertHasClickAction()

        ui.waitForIdle()
        ui.activityRule.scenario.recreate()
        ui.waitForIdle()
        openSettings()
        settingsRow("Recent links").assertIsOn()
        settingsRow("Search engine").assertTextContains("DuckDuckGo")
        settingsRow("App appearance").assertTextContains("Dark")
        settingsRow("Start-page wallpaper").assertTextContains("Ocean")
        ui.onNodeWithText("Back").assertIsDisplayed().performTouchInput { click(center) }
        ui.onNodeWithTag("parallax-settings").assertDoesNotExist()
        ui.onNodeWithContentDescription("New tab").assertIsDisplayed()
    }

    @Test fun settingsKeepsSiteSpecificKeysAndReturnsToThePage() {
        val host = "prefs.fixture.test"
        val url = "https://$host/"
        ui.waitUntil(10000) { ui.activity.integration.current != null }
        val page = ui.activity.integration.current!!
        ui.runOnIdle {
            val original = page.web.webViewClient
            page.web.webViewClient = object : android.webkit.WebViewClient() {
                override fun shouldInterceptRequest(v: android.webkit.WebView, req: android.webkit.WebResourceRequest) =
                    if (req.url.host == host) android.webkit.WebResourceResponse("text/html", "utf-8",
                        "<!doctype html><title>Settings fixture</title><p>Local settings check</p>".byteInputStream())
                    else original.shouldInterceptRequest(v, req)
                override fun onPageFinished(v: android.webkit.WebView, u: String?) = original.onPageFinished(v, u)
            }
            page.open(url)
        }
        ui.waitUntil(10000) { page.address == url && page.title == "Settings fixture" && page.progress == 100 }

        openSettings()
        selectSetting("Blocking on $host", "Off")
        selectSetting("Darkening on $host", "On")
        ui.waitUntil(10000) {
            val prefs = page.library.prefs.value
            prefs["Block on $host"] == "Off" && prefs["Dark on $host"] == "On"
        }
        ui.onNodeWithText("Back").performClick()
        ui.onNodeWithTag("parallax-settings").assertDoesNotExist()
        ui.runOnIdle {
            assertSame(page, ui.activity.integration.current)
            assertEquals(url, page.address)
        }
    }

    @SdkSuppress(minSdkVersion = 28)
    @Test fun newTabDrawerFocusesKeyboardAndDiscardsCancelledDrafts() {
        val input = "New tab search input"
        val privateToggle = ui.onNodeWithContentDescription("Private search")
        ui.waitUntil(10000) { ui.activity.integration.current != null }
        val original = ui.activity.integration.current!!
        fun keyboardShown() = device.executeShellCommand("dumpsys input_method").contains("mInputShown=true")
        fun drawerPresent() = ui.onAllNodes(hasContentDescription(input)).fetchSemanticsNodes().isNotEmpty()

        ui.onNodeWithContentDescription("New tab").performClick()
        val editor = ui.onNodeWithContentDescription(input).assertIsFocused()
        ui.waitUntil(8000) { keyboardShown() }
        editor.performTextInput("cancelled private draft")
        privateToggle.assertIsOff().performClick()
        privateToggle.assertIsOn()
        editor.assertTextContains("cancelled private draft")
        device.pressBack()
        ui.waitUntil(8000) { !keyboardShown() }
        if (drawerPresent()) device.pressBack()
        ui.waitUntil(5000) { !drawerPresent() }
        ui.runOnIdle { assertSame(original, ui.activity.integration.current) }

        ui.onNodeWithContentDescription("New tab").performClick()
        privateToggle.assertIsOff()
        val clean = ui.onNodeWithContentDescription(input).assertIsFocused()
        assertTrue(clean.fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty().isEmpty())
        val target = "https://normal-drawer.fixture.test/"
        clean.performTextInput(target)
        clean.performImeAction()
        ui.waitUntil(10000) {
            val current = ui.activity.integration.current
            current !== original && current?.address == target
        }
    }

    @SdkSuppress(minSdkVersion = 28)
    @Test fun privateDrawerRoutesToIsolatedSessionWithoutNormalHistory() {
        val target = "https://private-drawer.fixture.test/"
        ui.waitUntil(10000) { ui.activity.integration.current != null }
        val original = ui.activity.integration.current!!
        val originalAddress = original.address
        ui.runOnIdle { original.library.set("Google suggestions", "On") }
        ui.waitUntil(5000) { original.library.prefs.value["Google suggestions"] == "On" }

        ui.onNodeWithContentDescription("New tab").performClick()
        ui.onNodeWithContentDescription("Private search").assertIsOff().performClick()
        ui.onNodeWithContentDescription("Private search").assertIsOn()
        ui.onNodeWithContentDescription("New tab search input").assertIsFocused().performTextInput(target)
        ui.onNodeWithContentDescription("New tab search input").performImeAction()

        ui.waitUntil(12000) { frontActivity().contains(".PrivateActivity ") }

        val pageActions = By.desc("Page actions")
        if (!device.wait(Until.hasObject(By.text("private-drawer.fixture.test")), 4000)) {
            // The compact WebView can omit its native host label while settling.
            // Inspect the actual address field rather than the non-editing label.
            if (!device.hasObject(pageActions)) {
                val x = device.displayWidth / 2
                val h = device.displayHeight
                device.swipe(x, h / 3, x, h * 2 / 3, 16)
            }
            val actions = requireNotNull(device.wait(Until.findObject(pageActions), 8000)) {
                "The isolated private browser did not expose page actions"
            }
            device.click(device.displayWidth / 3, actions.visibleCenter.y)
            assertTrue("The address editor did not open in the isolated private browser",
                device.wait(Until.hasObject(By.desc("Search or enter address")), 5000))
            assertTrue("The submitted address was not editable in the isolated private Activity",
                device.wait(Until.hasObject(By.textContains("private-drawer.fixture.test")), 5000))
            requireNotNull(device.wait(Until.findObject(By.desc("Cancel editing")), 5000)).click()
        }
        requireNotNull(device.wait(Until.findObject(pageActions), 12000)).click()
        val end = requireNotNull(device.wait(Until.findObject(By.text("End private session")), 5000)) {
            "The browser did not enter its private profile"
        }
        end.click()
        ui.waitUntil(8000) { frontActivity().contains(".MainActivity ") }
        assertTrue(device.wait(Until.gone(By.text("End private session")), 8000))
        ui.runOnIdle {
            assertSame(original, ui.activity.integration.current)
            assertEquals(originalAddress, original.address)
        }
        val links = runBlocking { withTimeout(5000) { original.library.dao.links().first() } }
        assertTrue("Private destination entered normal history", links.none { it.url.contains("private-drawer.fixture.test") })
    }

    @Test fun historyGroupsSearchesReopensAndDeletesOnlyHistory() {
        ui.waitUntil(10000) { ui.activity.integration.current != null }
        val page = ui.activity.integration.current!!
        val library = page.library
        val zone = java.time.ZoneId.systemDefault()
        val today = java.time.LocalDate.now(zone)
        val sameDay = today.atStartOfDay(zone).plusMinutes(25).toInstant().toEpochMilli()
        val priorDay = today.minusDays(1).atStartOfDay(zone).plusMinutes(25).toInstant().toEpochMilli()
        val recent = Link(HISTORY_KIND, "https://logs.fixture.test/recent", "Alder release notes", sameDay)
        val previous = Link(HISTORY_KIND, "https://docs.fixture.test/prior", "Birch audit", priorDay)
        val keptBookmark = previous.copy(kind = "Bookmarks", title = "Saved Birch link")
        runBlocking {
            for (row in listOf(previous, keptBookmark, recent)) library.dao.save(row)
        }
        fun openHistory() {
            ui.onNodeWithContentDescription("Page actions").performClick()
            ui.onNodeWithText("History").performClick()
            ui.onNodeWithTag("parallax-history").assertIsDisplayed()
        }
        openHistory()
        ui.onNodeWithText("Today").assertIsDisplayed()
        ui.onNodeWithText("Yesterday").assertIsDisplayed()
        ui.onNodeWithText("Alder release notes").assertIsDisplayed()
        ui.onNodeWithText("Birch audit").assertIsDisplayed()

        val search = ui.onNodeWithTag("history-query").performClick()
        search.performTextInput("  DOCS Birch  ")
        ui.onNodeWithText("Birch audit").assertIsDisplayed()
        ui.onNodeWithText("Alder release notes").assertDoesNotExist()
        search.performTextReplacement("does-not-match")
        ui.onNodeWithText("No results").assertIsDisplayed()
        ui.onNodeWithContentDescription("Clear history search").performClick()
        ui.onNodeWithContentDescription("Remove Birch audit from history").performClick()
        val afterRemove = runBlocking {
            withTimeout(5000) { library.dao.links().first { rows -> rows.none { it == previous } } }
        }
        assertTrue("Deleting history should keep the bookmark for the same URL", keptBookmark in afterRemove)
        ui.onNodeWithText("Birch audit").assertDoesNotExist()

        ui.runOnIdle {
            val original = page.web.webViewClient
            page.web.webViewClient = object : android.webkit.WebViewClient() {
                override fun shouldInterceptRequest(v: android.webkit.WebView, req: android.webkit.WebResourceRequest) =
                    if (req.url.host == "logs.fixture.test") android.webkit.WebResourceResponse("text/html", "utf-8",
                        "<!doctype html><title>Reopened fixture</title><main>Local visit</main>".byteInputStream())
                    else original.shouldInterceptRequest(v, req)
                override fun onPageStarted(v: android.webkit.WebView, u: String?, icon: android.graphics.Bitmap?) =
                    original.onPageStarted(v, u, icon)
                override fun onPageFinished(v: android.webkit.WebView, u: String?) = original.onPageFinished(v, u)
            }
        }
        ui.onNodeWithText("Alder release notes").performClick()
        ui.onNodeWithTag("parallax-history").assertDoesNotExist()
        ui.waitUntil(10000) {
            ui.activity.integration.current === page && page.address == recent.url &&
                page.title == "Reopened fixture" && page.progress == 100
        }
        runBlocking {
            withTimeout(5000) { library.dao.links().first { rows ->
                rows.any { it.kind == HISTORY_KIND && it.url == recent.url && it.title == "Reopened fixture" }
            } }
        }

        openHistory()
        ui.onNodeWithText("Clear history").performClick()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Reopened fixture").assertIsDisplayed()
        ui.onNodeWithText("Clear history").performClick()
        ui.onNodeWithText("Clear history now").performClick()
        val afterClear = runBlocking {
            withTimeout(5000) { library.dao.links().first { rows -> rows.none { it.kind == HISTORY_KIND } } }
        }
        assertTrue("Clearing history should not clear bookmarks", keptBookmark in afterClear)
        ui.onNodeWithText("No browsing history").assertIsDisplayed()
    }

    @Test fun chooserAndDenials() {
        ui.waitUntil(10000) { ui.activity.integration.current != null }
        val previous = ui.activity.integration.current
        ui.onNodeWithContentDescription("New tab").performClick()
        ui.onNodeWithContentDescription("New tab search input").assertIsDisplayed()
        ui.onNodeWithContentDescription("Private search").assertIsDisplayed()
        device.pressBack()
        ui.waitForIdle()
        ui.waitUntil(5000) { ui.activity.integration.current != null && ui.activity.integration.current !== previous }
        val page = ui.activity.integration.current!!
        ui.runOnIdle {
            val html =
                """<meta name="viewport" content="width=device-width">
                   <input type="file" aria-label="Pick">
                   <button onclick="navigator.mediaDevices.getUserMedia({audio:true})">Microphone</button>
                   <button onclick="navigator.geolocation.getCurrentPosition(()=>{})">Location</button>
                   <button onclick="navigator.mediaDevices.getUserMedia({video:true})">Camera</button>
                   <a href="tel:5550100">Telephone</a>
                   <style>button,input,a{display:block;margin:10px;font-size:18px;height:50px}</style>"""
            val client = page.web.webViewClient
            page.web.webViewClient = object : android.webkit.WebViewClient() {
                override fun shouldInterceptRequest(v: android.webkit.WebView, req: android.webkit.WebResourceRequest) =
                    android.webkit.WebResourceResponse("text/html","utf-8",html.byteInputStream())
                override fun onRenderProcessGone(v: android.webkit.WebView, detail: android.webkit.RenderProcessGoneDetail) = client.onRenderProcessGone(v,detail)
                override fun onPageFinished(v: android.webkit.WebView, url: String?) = client.onPageFinished(v,url)
                override fun shouldOverrideUrlLoading(v: android.webkit.WebView, req: android.webkit.WebResourceRequest) =
                    client.shouldOverrideUrlLoading(v,req)
            }
        }
        device.click(540,2230)
        ui.waitForIdle()
        ui.onNodeWithContentDescription("Search or enter address").performTextInput("fixture.test")
        ui.onNodeWithContentDescription("Search or enter address").performImeAction()
        ui.waitUntil(8000) { page.address == "https://fixture.test" || page.address == "https://fixture.test/" }
        ui.waitForIdle()
        fun button(name: String) = requireNotNull(device.wait(Until.findObject(By.text(java.util.regex.Pattern.compile(name,java.util.regex.Pattern.CASE_INSENSITIVE))),5000)) { name }
        button("Microphone")
        device.waitForIdle()
        device.click(145,186)
        try {
            assertTrue(device.wait(Until.hasObject(By.pkg("com.google.android.documentsui")),5000) ||
                device.hasObject(By.pkg("com.android.documentsui")))
        } finally { device.pressBack() }
        device.waitForIdle()
        ui.runOnIdle {
            assertEquals("https://fixture.test/",page.address)
            assertEquals(page.address,page.web.url)
            assertSame(page,ui.activity.integration.current)
        }
        button("Microphone").click()
        button("Cancel").click()
        button("Camera").click()
        button("Cancel").click()
        button("Location").click()
        button("Cancel").click()
        button("Telephone").click()
        button("Cancel").click()

    }
}
