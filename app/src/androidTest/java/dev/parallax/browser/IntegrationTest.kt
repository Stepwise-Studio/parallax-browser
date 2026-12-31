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
        val tabs = ui.onNodeWithTag("browser-tabs")
        val editor = ui.onNodeWithContentDescription("Search or enter address")

        ui.runOnIdle {
            installFixture(page.web,"toolbar.fixture.test",
                "<!doctype html><meta name=viewport content='width=device-width'>" +
                    "<title>Scroll fixture</title><main style='height:3000px'>Scroll fixture</main>") {
                if (it == url) loaded.set(true)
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
            for (node in listOf(address, newTab, actions, tabs)) {
                if (visible) node.assertIsDisplayed().assertHasClickAction() else node.assertDoesNotExist()
            }
        }

        check { loaded.get() && fixtureReady(page,url,"Scroll fixture") &&
            page.web.canScrollVertically(1) && page.web.scrollY == 0 }
        assertControls(true)
        scroll(520)
        check { page.compact && !page.atDocumentEnd }
        assertControls(false)
        // Comparison-only runs use exactly the old scroll/typing/paging sequence
        // (520, 420, 650, 0) to compare baseline and candidate. Full acceptance
        // also exercises the approved new independent compact restore action.
        val comparisonOnly = InstrumentationRegistry.getArguments()
            .getString("parallaxComparison") == "true"
        if (!comparisonOnly) {
            val restore = ui.onNodeWithTag("browser-restore-chrome")
            ui.waitUntil(3000) { ui.onAllNodesWithTag("browser-restore-chrome").fetchSemanticsNodes().isNotEmpty() }
            restore.assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
                .assertHasClickAction().performTouchInput { click(center) }
            check { !page.compact }
            assertControls(true)
            scroll(850)
            check { page.compact && !page.atDocumentEnd }
            assertControls(false)
        }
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

    /** Intentional empty-tab creation replaces the old ambiguous drawer dismissal. */
    private fun openBlankTab() {
        val original = ui.activity.integration.current
        ui.onNodeWithContentDescription("New tab").assertIsDisplayed().performTouchInput { click(center) }
        ui.onNodeWithContentDescription("New tab search input").assertIsFocused()
        ui.onNodeWithText("Open blank tab").assertIsDisplayed().assertHasClickAction()
            .assertHeightIsAtLeast(48.dp).performTouchInput { click(center) }
        ui.waitUntil(7000) {
            val page = ui.activity.integration.current
            page != null && page !== original && page.address.isEmpty()
        }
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
        ui.onNodeWithTag("browser-tabs").assertIsDisplayed().assertHasClickAction()
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performTouchInput { click(center) }
        ui.onNodeWithText("Done").assertIsDisplayed().performTouchInput { click(center) }
        checkTarget("Page actions").performClick()
        chooseExpandedAction(ui, "Tabs")
        ui.onNodeWithContentDescription("Close new tab").assertDoesNotExist()
        val activeId = ui.activity.integration.current!!.id
        assertTrue(tabCard(activeId).actions().single { it.label == "Close tab" }.let { action ->
            ui.runOnIdle { action.action() }
        })
        ui.waitUntil(6000) {
            ui.activity.integration.current?.id != activeId &&
                runBlocking { Library.get(ui.activity).dao.tabs().none { it.id == activeId } }
        }
        // Closing one tab intentionally keeps overview open if other tabs
        // remain. Verify actual removal, then explicitly return to browsing.
        if (ui.onAllNodesWithText("Done").fetchSemanticsNodes().isNotEmpty())
            ui.onNodeWithText("Done").assertIsDisplayed().performTouchInput { click(center) }
        val original = ui.activity.integration.current
        checkTarget("New tab").performTouchInput { click(center) }
        ui.onNodeWithContentDescription("New tab search input").assertIsDisplayed()
        val eye = ui.onNodeWithContentDescription("Switch to private browsing").assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        if (android.os.Build.VERSION.SDK_INT >= 28) eye.assertHasClickAction().assertIsEnabled()
        else eye.assertIsNotEnabled()
        ui.onNodeWithContentDescription("Cancel new tab").assertDoesNotExist()
        ui.onNodeWithContentDescription("Clear new tab address").assertDoesNotExist()
        device.pressBack()
        ui.waitUntil(5000) { ui.onAllNodesWithContentDescription("New tab search input").fetchSemanticsNodes().isEmpty() }
        ui.runOnIdle { assertSame("Cancel must not create even an empty tab",original,ui.activity.integration.current) }
        openBlankTab()
    }

    private fun tabCard(id: String) = ui.onNodeWithTag("recent-tab-$id")

    private fun SemanticsNodeInteraction.actions() =
        fetchSemanticsNode().config[SemanticsActions.CustomActions]

    private fun openTabs() {
        ui.onNodeWithContentDescription("Page actions").assertIsDisplayed().performClick()
        chooseExpandedAction(ui, "Tabs")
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
        val tabActions = ui.onNode(hasContentDescription("Tab actions") and
            hasAnyAncestor(hasTestTag("recent-tab-${a.id}")),useUnmergedTree=true)
        tabActions.assertIsDisplayed().assertHasClickAction().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            .performTouchInput { click(center) }
        ui.onNodeWithText("Close tab").assertIsDisplayed()
        ui.onNodeWithText("Move tab later").assertIsDisplayed()
        device.pressBack()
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
        if (ui.activity.integration.current!!.address.isNotEmpty()) openBlankTab()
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
        ui.onNodeWithContentDescription("Cancel editing").assertDoesNotExist()
        ui.onNodeWithContentDescription("Clear address").assertDoesNotExist()
        device.pressBack()
        ui.waitUntil(6000) { ui.onAllNodesWithTag("address-composer").fetchSemanticsNodes().isEmpty() }
        ui.runOnIdle {
            installFixture(page.web,"home-art.fixture.test",
                "<!doctype html><title>Local art fixture</title><p>Local</p>")
        }
        runBlocking { page.library.dao.save(Link("Favourites", url, title)) }
        ui.waitUntil(6000) { ui.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(title).assertIsDisplayed().assertHasClickAction().performClick()
        ui.waitUntil(10000) { fixtureReady(page,url,"Local art fixture") }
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
            assertTrue("Selected neutral foreground was not rendered in $theme", sawInk)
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
        chooseExpandedAction(ui, "Settings")
        ui.waitUntil(6000) { runCatching { ui.onNodeWithTag("parallax-settings").assertIsDisplayed(); true }.getOrDefault(false) }
        ui.onNodeWithTag("parallax-settings").assertIsDisplayed()
    }

    private fun settingsRow(title: String): SemanticsNodeInteraction {
        ui.onNodeWithTag("parallax-settings").performScrollToNode(hasText(title))
        return ui.onNodeWithText(title).assertIsDisplayed()
    }

    private fun selectSetting(title: String, value: String) {
        settingsRow(title).assertIsDisplayed().performTouchInput { click(center) }
        // A background Settings row can legitimately show the same current
        // value (e.g. On). Select only the visible native dialog choice.
        ui.onNode(hasText(value) and hasAnyAncestor(isDialog()))
            .assertIsDisplayed().assertHasClickAction().performTouchInput { click(center) }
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
        ui.waitUntil(12000) { nativeBrowserActivityMatches(frontActivity(), "MainActivity") }
        ui.onNodeWithTag("parallax-settings").assertIsDisplayed()
        ui.onNodeWithTag("parallax-settings").performScrollToNode(hasTestTag("android-autofill-status"))
        ui.onNodeWithTag("android-autofill-status").assertTextContains(expected.label)
        ui.onNodeWithContentDescription("Back").performTouchInput { click(center) }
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
        ui.waitUntil(12000) { nativeBrowserActivityMatches(frontActivity(), "PrivateActivity") }
        assertTrue(nativeBrowserActivityMatches(frontActivity(), "PrivateActivity"))
        nativeChooseEndPrivate(device)
        ui.waitUntil(8000) { nativeBrowserActivityMatches(frontActivity(), "MainActivity") }
    }

    @Test fun dedicatedSettingsShowsOptionsAndPersistsChanges() {
        val library = Library.get(ui.activity)
        ui.runOnIdle { library.set("Recents","Off") }
        ui.waitUntil(5000) { library.prefs.value["Recents"] == "Off" }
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
        ui.onNodeWithContentDescription("Back").assertIsDisplayed().performTouchInput { click(center) }
        ui.onNodeWithTag("parallax-settings").assertDoesNotExist()
        ui.onNodeWithContentDescription("New tab").assertIsDisplayed()
    }

    @Test fun settingsKeepsSiteSpecificKeysAndReturnsToThePage() {
        val host = "prefs.fixture.test"
        val url = "https://$host/"
        ui.waitUntil(10000) { ui.activity.integration.current != null }
        val page = ui.activity.integration.current!!
        ui.runOnIdle {
            installFixture(page.web,host,
                "<!doctype html><title>Settings fixture</title><p>Local settings check</p>")
            page.open(url)
        }
        ui.waitUntil(12000) { fixtureReady(page,url,"Settings fixture") }

        openSettings()
        selectSetting("Blocking on $host", "Off")
        selectSetting("Darkening on $host", "On")
        ui.waitUntil(10000) {
            val prefs = page.library.prefs.value
            prefs["Block on $host"] == "Off" && prefs["Dark on $host"] == "On"
        }
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithTag("parallax-settings").assertDoesNotExist()
        ui.runOnIdle {
            assertSame(page, ui.activity.integration.current)
            assertEquals(url, page.address)
        }
    }

    @SdkSuppress(minSdkVersion = 28)
    @Test fun newTabDrawerFocusesKeyboardAndDiscardsCancelledDrafts() {
        val input = "New tab search input"
        val privateToggle = ui.onNodeWithContentDescription("Switch to private browsing")
        ui.waitUntil(10000) { ui.activity.integration.current != null }
        val original = ui.activity.integration.current!!
        fun keyboardShown() = nativeKeyboardShown(device)
        fun drawerPresent() = ui.onAllNodes(hasContentDescription(input)).fetchSemanticsNodes().isNotEmpty()

        ui.onNodeWithContentDescription("New tab").performClick()
        val editor = ui.onNodeWithContentDescription(input).assertIsFocused()
        ui.waitUntil(8000) { keyboardShown() }
        editor.performTextInput("cancelled normal draft")
        privateToggle.assertIsEnabled().assertHasClickAction()
        editor.assertTextContains("cancelled normal draft")
        ui.onNodeWithContentDescription("Cancel new tab").assertDoesNotExist()
        ui.onNodeWithContentDescription("Clear new tab address").assertDoesNotExist()
        device.pressBack()
        ui.waitUntil(8000) { !keyboardShown() }
        if (drawerPresent()) device.pressBack()
        ui.waitUntil(5000) { !drawerPresent() }
        ui.runOnIdle { assertSame(original, ui.activity.integration.current) }

        ui.onNodeWithContentDescription("New tab").performClick()
        privateToggle.assertIsEnabled()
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
        ui.onNodeWithContentDescription("New tab search input").assertIsFocused()
            .performTextInput("normal draft must not follow")
        ui.onNodeWithContentDescription("Switch to private browsing").performTouchInput { click(center) }
        ui.waitUntil(12000) { nativeBrowserActivityMatches(frontActivity(), "PrivateActivity") }
        awaitNativeBlankEditor(device)
        submitNativeSyntheticAddress(device, target)
        val privateAddress = requireNotNull(device.wait(Until.findObject(
            By.descContains("Private address: private-drawer.fixture.test")),12000)) {
            "Private browser must expose the correct origin, including under offline failure"
        }
        privateAddress.click()
        assertTrue("The address editor did not open in the isolated private browser",
            device.wait(Until.hasObject(By.desc("Search or enter address")),5000))
        assertTrue("The submitted address was not editable in the isolated private Activity",
            device.wait(Until.hasObject(By.textContains("private-drawer.fixture.test")),5000))
        dismissNativeRevisionEditor(device, "Search or enter address")
        nativeChooseEndPrivate(device)
        ui.waitUntil(8000) { nativeBrowserActivityMatches(frontActivity(), "MainActivity") }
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
            chooseExpandedAction(ui, "History")
            ui.waitUntil(6000) { runCatching { ui.onNodeWithTag("parallax-history").assertIsDisplayed(); true }.getOrDefault(false) }
            ui.onNodeWithTag("parallax-history").assertIsDisplayed()
        }
        openHistory()
        for (label in listOf("Today", "Yesterday", "Alder release notes", "Birch audit")) {
            ui.onNodeWithTag("parallax-history").performScrollToNode(hasText(label))
            ui.onNodeWithText(label).assertIsDisplayed()
        }

        val search = ui.onNodeWithTag("history-query").performClick()
        search.performTextInput("  DOCS Birch  ")
        ui.onNodeWithText("Birch audit").assertIsDisplayed()
        ui.onNodeWithText("Alder release notes").assertDoesNotExist()
        search.performTextReplacement("does-not-match")
        ui.onNodeWithText("No results").assertIsDisplayed()
        ui.onNodeWithContentDescription("Clear history search").assertIsDisplayed().performTouchInput { click(center) }
        // A restored query displays all prior fixture history again; the
        // Yesterday row can be outside the lazy viewport with the IME open.
        search.performImeAction()
        ui.onNodeWithTag("parallax-history").performScrollToNode(hasContentDescription("Remove Birch audit from history"))
        ui.onNodeWithContentDescription("Remove Birch audit from history")
            .assertIsDisplayed().assertHasClickAction().performTouchInput { click(center) }
        val afterRemove = runBlocking {
            withTimeout(5000) { library.dao.links().first { rows -> rows.none { it == previous } } }
        }
        assertTrue("Deleting history should keep the bookmark for the same URL", keptBookmark in afterRemove)
        ui.onNodeWithText("Birch audit").assertDoesNotExist()

        ui.runOnIdle {
            installFixture(page.web,"logs.fixture.test",
                "<!doctype html><title>Reopened fixture</title><main>Local visit</main>")
        }
        ui.onNodeWithTag("parallax-history").performScrollToNode(hasText("Alder release notes"))
        ui.onNodeWithText("Alder release notes").assertIsDisplayed().performTouchInput { click(center) }
        ui.onNodeWithTag("parallax-history").assertDoesNotExist()
        ui.waitUntil(10000) {
            ui.activity.integration.current === page && fixtureReady(page,recent.url,"Reopened fixture")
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
        openBlankTab()
        val page = ui.activity.integration.current!!
        val target = "https://fixture.test/"
        ui.runOnIdle {
            val html =
                """<!doctype html><meta name="viewport" content="width=device-width"><title>Chooser fixture</title>
                   <input id="pick" type="file" aria-label="Pick">
                   <button id="mic" onclick="testMedia('audio')">Microphone</button>
                   <button id="location" onclick="navigator.geolocation.getCurrentPosition(()=>result.location='unexpected-grant',e=>result.location=e.code)">Location</button>
                   <button id="camera" onclick="testMedia('video')">Camera</button>
                   <a id="phone" href="tel:5550100">Telephone</a>
                   <script>
                     window.result={};
                     function testMedia(kind) {
                       navigator.mediaDevices.getUserMedia({[kind]:true}).then(stream=>{
                         stream.getTracks().forEach(t=>t.stop()); result[kind]='unexpected-grant';
                       }).catch(e=>result[kind]=e.name);
                     }
                   </script>
                   <style>body{padding:64px 12px 8px;margin:0}
                   button,input,a{display:block;margin:10px 0;font-size:18px;min-height:50px;max-width:100%}</style>"""
            installFixture(page.web,"fixture.test",html)
        }
        // Address editing still handles a bare HTTPS host, as before.
        ui.onNodeWithTag("browser-address").assertIsDisplayed().performTouchInput { click(center) }
        ui.onNodeWithContentDescription("Search or enter address").assertIsFocused().performTextInput("fixture.test")
        ui.onNodeWithContentDescription("Search or enter address").performImeAction()
        ui.waitUntil(12000) { fixtureReady(page,target,"Chooser fixture") }
        tapFixture(page,"pick",device)
        try {
            assertTrue(device.wait(Until.hasObject(By.pkg("com.google.android.documentsui")),5000) ||
                device.hasObject(By.pkg("com.android.documentsui")))
        } finally { device.pressBack() }
        ui.waitForIdle()
        ui.runOnIdle {
            assertEquals(target,page.address)
            assertEquals(page.address,page.web.url)
            assertSame(page,ui.activity.integration.current)
        }
        // A synthetic virtual camera and microphone are prerequisites for the page's
        // real requests reaching the browser broker. They are never granted here.
        fun cancelDialog() {
            requireNotNull(device.wait(Until.findObject(By.res("android","button2")),7000)) {
                "The real browser permission/external confirmation did not appear"
            }.click()
        }
        tapFixture(page,"mic",device)
        cancelDialog()
        ui.waitUntil(7000) {
            val result = org.json.JSONArray(fixtureJs(page,"[window.result.audio]"))
            !result.isNull(0) && result.getString(0) != "unexpected-grant"
        }
        tapFixture(page,"camera",device)
        cancelDialog()
        ui.waitUntil(7000) {
            val result = org.json.JSONArray(fixtureJs(page,"[window.result.video]"))
            !result.isNull(0) && result.getString(0) != "unexpected-grant"
        }
        tapFixture(page,"location",device)
        cancelDialog()
        ui.waitUntil(7000) { org.json.JSONArray(fixtureJs(page,"[window.result.location]")).optInt(0,-1)==1 }
        tapFixture(page,"phone",device)
        cancelDialog()
        ui.waitUntil(5000) { nativeBrowserActivityMatches(frontActivity(), "MainActivity") && page.address == target }
        ui.runOnIdle { assertSame(page, ui.activity.integration.current) }
    }
}
