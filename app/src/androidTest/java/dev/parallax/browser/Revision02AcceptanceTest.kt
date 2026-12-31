package dev.parallax.browser

import android.os.Build
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Shared UI helpers use real native interaction rather than the old
 * normal-process private-mode paint toggle. All addresses are synthetic. */
internal fun revisionMenuPanelHeight(ui: ComposeTestRule): Float =
    ui.onNodeWithTag("page-actions-panel").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.height

/** The detent tag describes the destination, not the spring's current geometry.
 * Advance frames and require a genuinely settled native panel before touching
 * clipped controls. Both expanded and compact states still require visible UI. */
internal fun awaitRevisionMenuDetent(ui: ComposeTestRule, expanded: Boolean, formerHeight: Float? = null) {
    val tag = if (expanded) "page-actions-expanded" else "page-actions-compact"
    val label = if (expanded) "Show fewer page actions" else "Show all page actions"
    var previous = -1f
    var sameFrames = 0
    var last = -1f
    repeat(12) {
        ui.mainClock.advanceTimeBy(160)
        val ready = try {
            ui.onNodeWithTag(tag).assertIsDisplayed()
            ui.onNodeWithText(label).assertIsDisplayed()
            last = revisionMenuPanelHeight(ui)
            true
        } catch (_: AssertionError) { false }
        val changed = formerHeight == null || if (expanded) last > formerHeight + 1f else last < formerHeight - 1f
        sameFrames = if (ready && changed && kotlin.math.abs(last - previous) <= 1f) sameFrames + 1 else 0
        if (sameFrames >= 2) return
        previous = last
    }
    throw AssertionError("Actual menu detent did not settle: expanded=$expanded former=$formerHeight measured=$last")
}

internal fun expandRevisionMenu(ui: ComposeTestRule) {
    ui.waitUntil(6000) {
        ui.onAllNodesWithTag("page-actions-compact").fetchSemanticsNodes().isNotEmpty() ||
            ui.onAllNodesWithTag("page-actions-expanded").fetchSemanticsNodes().isNotEmpty()
    }
    if (ui.onAllNodesWithTag("page-actions-compact").fetchSemanticsNodes().isNotEmpty()) {
        val compactHeight = revisionMenuPanelHeight(ui)
        ui.onNodeWithText("Show all page actions").assertIsDisplayed()
            .assertHasClickAction().performTouchInput { click(center) }
        awaitRevisionMenuDetent(ui, true, compactHeight)
    } else awaitRevisionMenuDetent(ui, true)
}

/** Bounded real in-list swipes, not performScrollTo during detent animation.
 * Re-query each target after scroll; require a visible actionable row. Reverse
 * only while there is actual list offset, to avoid intentionally collapsing
 * the panel via leftover downward input at the very top. */
internal fun revealExpandedAction(ui: ComposeTestRule, label: String): SemanticsNodeInteraction {
    val list = ui.onNodeWithTag("page-actions-list")
    val node = ui.onNode(hasText(label) and hasClickAction() and hasAnyAncestor(hasTestTag("page-actions-list")))
    var reverse = false
    repeat(18) {
        list.assertIsDisplayed()
        val frame = list.fetchSemanticsNode()
        val listBounds = frame.boundsInRoot
        try {
            node.assertIsDisplayed().assertHasClickAction().assertHeightIsAtLeast(48.dp)
            val visible = node.fetchSemanticsNode().boundsInRoot
            if (visible.height > 1f && visible.center.y > listBounds.top + 1f &&
                visible.center.y < listBounds.bottom - 1f) return node
        } catch (_: AssertionError) { /* Offscreen until a real swipe reveals it. */ }
        val range = requireNotNull(frame.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)) {
            "Expanded actions do not expose native vertical scroll range"
        }
        val value = range.value()
        val remaining = range.maxValue() - value
        if (!reverse && remaining <= 2f) reverse = true
        if (reverse && value <= 4f) throw AssertionError("Expanded action $label never became visible")
        val travel = minOf(listBounds.height * .64f,
            if (reverse) (value - 2f).coerceAtLeast(0f) else remaining)
        if (travel <= 1f) throw AssertionError("No reachable scroll distance for expanded action $label")
        list.performTouchInput {
            val signed = if (reverse) travel else -travel
            val from = center.copy(y = center.y - signed / 2f)
            down(from)
            repeat(12) { step ->
                moveTo(from.copy(y = from.y + signed * (step + 1) / 12f), delayMillis = 32)
            }
            advanceEventTime(240)
            up()
        }
        ui.mainClock.advanceTimeBy(320)
    }
    throw AssertionError("Expanded action $label remained outside the actual viewport")
}

internal fun chooseExpandedAction(ui: ComposeTestRule, label: String) {
    expandRevisionMenu(ui)
    revealExpandedAction(ui, label).performTouchInput { click(center) }
}

internal fun nativeFrontActivity(device: UiDevice): String = device.executeShellCommand("dumpsys activity activities")
    .lineSequence().firstOrNull {
        ("topResumedActivity" in it || "mResumedActivity" in it) && "ActivityRecord" in it
    }?.trim().orEmpty()

/** Android dumpsys may name the actual installed launcher alias rather than
 * its MainActivity target. Match only exact approved normal components in the
 * signed manifest; an external task or PrivateActivity is never normal. */
internal fun nativeBrowserActivityMatches(front: String, activity: String): Boolean {
    val component = Regex("""(?:^|\s)dev\.parallax\.browser/(?:\.|dev\.parallax\.browser\.)([A-Za-z][A-Za-z0-9]*)\s""")
        .find(front)?.groupValues?.get(1) ?: return false
    return when (activity) {
        "MainActivity" -> component in setOf("MainActivity", "LauncherPenumbra", "LauncherRift",
            "LauncherFold", "LauncherBeacon")
        "PrivateActivity" -> component == "PrivateActivity"
        else -> false
    }
}

internal fun nativeKeyboardShown(device: UiDevice): Boolean =
    device.executeShellCommand("dumpsys input_method").contains("mInputShown=true")

/** Cross-process focus must be observed on the actual focused editable child,
 * not a container's contentDescription or stale global IME alone. Never force
 * focus by an extra tap: the user's mode switch must really autofocus. */
private fun awaitNativeFocusedEditor(
    device: UiDevice, input: String, activity: String,
    accepts: (String) -> Boolean = { true }
): UiObject2 {
    val deadline = android.os.SystemClock.elapsedRealtime() + 12000
    while (android.os.SystemClock.elapsedRealtime() < deadline) {
        if (nativeBrowserActivityMatches(nativeFrontActivity(device), activity) && nativeKeyboardShown(device)) {
            try {
                val marker = device.findObject(By.desc(input))
                if (marker != null) {
                    val field = if (marker.className == "android.widget.EditText" && marker.isFocused) marker
                        else marker.findObject(By.clazz("android.widget.EditText").focused(true))
                            ?: device.findObject(By.clazz("android.widget.EditText").focused(true))
                    if (field != null && field.isFocused && field.applicationPackage == marker.applicationPackage &&
                        marker.visibleBounds.contains(field.visibleBounds.centerX(), field.visibleBounds.centerY()) &&
                        accepts(field.text.orEmpty())) return field
                }
            } catch (_: StaleObjectException) {
                // Accessibility hierarchy changed during the real task/IME transition.
            }
        }
        android.os.SystemClock.sleep(120)
    }
    throw AssertionError("Actual foreground focused native editor did not reach expected field value: $activity / $input")
}

internal fun awaitNativeBlankEditor(device: UiDevice, activity: String = "PrivateActivity"): UiObject2 =
    awaitNativeFocusedEditor(device, "New tab search input", activity) { text ->
        text.isEmpty() || text in setOf("Search", "Search or enter address", "Private search", "Private search or address")
    }

/** Native shell keyboard input plus exact focused-child value. Synthetic safe
 * tokens only. Global By.text can miss the actual editable child's value. */
private fun typeNativeSyntheticText(device: UiDevice, input: String, activity: String, text: String,
                                    contains: Boolean = false): UiObject2 {
    require(text.matches(Regex("[a-zA-Z0-9.?=&/_:-]+")))
    awaitNativeFocusedEditor(device, input, activity)
    device.executeShellCommand("input text '$text'")
    return awaitNativeFocusedEditor(device, input, activity) { actual ->
        if (contains) actual.contains(text) else actual == text
    }
}

internal fun submitNativeSyntheticAddress(device: UiDevice, target: String) {
    require(target.matches(Regex("https://[a-zA-Z0-9.?=&/_:-]+")) && ".test" in target)
    typeNativeSyntheticText(device, "New tab search input", "PrivateActivity", target)
    val go = device.findObject(By.desc("Go")) ?: device.findObject(By.text("Go"))
    if (go != null) go.click() else device.pressEnter()
}

internal fun dismissNativeRevisionEditor(device: UiDevice, input: String) {
    assertTrue(device.wait(Until.hasObject(By.desc(input)), 8000))
    device.pressBack()
    if (!device.wait(Until.gone(By.desc(input)), 3000)) device.pressBack()
    assertTrue("Back must dismiss editing without submission", device.wait(Until.gone(By.desc(input)), 6000))
}

/** Use actual menu detent and bounded native scrolling. */
internal fun nativeChooseMenuAction(device: UiDevice, label: String, privateMenu: Boolean = false) {
    if (!device.hasObject(By.desc("Page actions")))
        device.findObject(By.desc("Show browser controls"))?.click()
    requireNotNull(device.wait(Until.findObject(By.desc("Page actions")), 10000)).click()
    var target = device.wait(Until.findObject(By.text(label)), 1800)
    if (target == null) {
        requireNotNull(device.wait(Until.findObject(By.text("Show all page actions")), 6000)).click()
        assertTrue(device.wait(Until.hasObject(By.text("Show fewer page actions")), 6000))
        repeat(5) {
            if (target == null) {
                target = device.wait(Until.findObject(By.text(label)), 1000)
                if (target == null) device.swipe(device.displayWidth / 2, (device.displayHeight * .78).toInt(),
                    device.displayWidth / 2, (device.displayHeight * .44).toInt(), 24)
            }
        }
    }
    if (privateMenu) assertFalse("Private menu must not show regular settings", device.hasObject(By.text("Settings")))
    requireNotNull(target) { "Menu action $label was not accessible" }
    requireNotNull(device.findObject(By.text(label))).click()
}

internal fun nativeChooseEndPrivate(device: UiDevice) =
    nativeChooseMenuAction(device, "End private session", privateMenu = true)

/** Exact revision acceptance on an explicitly opted-in disconnected synthetic
 * Android 14 emulator. No online suggestion probes and no private screenshots. */
class Revision02AcceptanceTest {
    @get:Rule(order = 0)
    val syntheticOnly = org.junit.rules.TestRule { base, _ ->
        object : org.junit.runners.model.Statement() {
            override fun evaluate() {
                org.junit.Assume.assumeTrue("Explicit synthetic offline QA required",
                    InstrumentationRegistry.getArguments().getString("parallaxCloudQA") == "true")
                val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
                assertEquals("Dedicated emulator only", "1", device.executeShellCommand("getprop ro.kernel.qemu").trim())
                assertEquals(34, Build.VERSION.SDK_INT)
                assertEquals("1", device.executeShellCommand("settings get global airplane_mode_on").trim())
                assertEquals("0", device.executeShellCommand("settings get global wifi_on").trim())
                assertEquals("0", device.executeShellCommand("settings get global mobile_data").trim())
                assertTrue(device.executeShellCommand("dumpsys connectivity").contains("Active default network: none", ignoreCase = true))
                base.evaluate()
            }
        }
    }
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrument)
    private val evidenceToken = java.util.UUID.randomUUID().toString()
    private val marker = evidenceToken.take(8)
    private val host = "revision-$marker.fixture.test"
    private val fixtureTitle = "Revision native fixture"
    private val fixtureHtml = """
        <!doctype html><meta name=viewport content="width=device-width,initial-scale=1">
        <title>Revision native fixture</title><article style="height:2400px">
        <h1>Native revision visibility fixture</h1><p>Offline synthetic content only.</p>
        </article>
    """.trimIndent()

    private fun <T> main(block: () -> T): T {
        val result = java.util.concurrent.atomic.AtomicReference<Result<T>>()
        instrument.runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }
    private fun page(): Page {
        ui.waitUntil(10000) { main { ui.activity.integration.current != null } }
        assertFalse(privateSession)
        return main { requireNotNull(ui.activity.integration.current) }
    }
    private fun openFixture(page: Page, suffix: String): String {
        val address = "https://$host/$suffix"
        main { installFixture(page.web, host, fixtureHtml); page.open(address) }
        ui.waitUntil(16000) { main { fixtureReady(page, address, fixtureTitle) && page.live?.isAttachedToWindow == true } }
        assertTrue(fixtureJs(page, "document.querySelector('h1').textContent")
            .contains("Native revision visibility fixture"))
        return address
    }
    private fun openMenu() {
        ui.onNodeWithContentDescription("Page actions").assertIsDisplayed().performTouchInput { click(center) }
        ui.waitUntil(6000) {
            runCatching { ui.onNodeWithTag("page-actions-compact").assertIsDisplayed(); true }.getOrDefault(false)
        }
    }
    private fun hasTextNow(text: String) = ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private fun showEditor() = ui.onNodeWithTag("browser-address").assertIsDisplayed()
        .performTouchInput { click(center) }.let {
            ui.onNodeWithContentDescription("Search or enter address").assertIsFocused()
        }
    private fun waitText(text: String) {
        ui.waitUntil(6000) { hasTextNow(text) }
        ui.onNodeWithText(text).assertIsDisplayed()
    }
    private fun dismissEditor() {
        device.pressBack()
        ui.waitUntil(8000) { ui.onAllNodesWithTag("address-composer").fetchSemanticsNodes().isEmpty() }
    }

    private fun captureNormal(name: String) {
        require(name.matches(Regex("[a-z0-9-]+")))
        // Only normal synthetic foreground, never a private Activity or
        // an external chooser. Frame verification remains host-side.
        ui.waitForIdle()
        instrument.waitForIdleSync()
        android.os.SystemClock.sleep(180)
        assertFalse(privateSession)
        assertTrue(nativeBrowserActivityMatches(nativeFrontActivity(device), "MainActivity"))
        val directory = java.io.File(instrument.targetContext.filesDir, "qa-evidence")
        check(directory.isDirectory || directory.mkdirs())
        val bitmap = requireNotNull(instrument.uiAutomation.takeScreenshot())
        try {
            java.io.File(directory, "$evidenceToken-$name.png").outputStream().use {
                assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
        val metadata = main {
            val cfg = ui.activity.resources.configuration
            org.json.JSONObject().apply {
                put("screenWidthDp", cfg.screenWidthDp)
                put("screenHeightDp", cfg.screenHeightDp)
                put("orientation", cfg.orientation)
                put("fontScale", cfg.fontScale)
                put("uiMode", cfg.uiMode)
                put("densityDpi", ui.activity.resources.displayMetrics.densityDpi)
                put("displayWidthPx", device.displayWidth)
                put("displayHeightPx", device.displayHeight)
                put("normalActivityOnly", true)
            }
        }
        java.io.File(directory, "$evidenceToken-$name.json").writeText(metadata.toString())
        println("PARALLAX_QA_SCREENSHOT $evidenceToken-$name.png")
    }

    @Test fun localRoomSuggestionsRealClickAndOwnerInvalidation() {
        val page = page()
        val library = page.library
        val initial = openFixture(page, "initial")
        val queryA = "quartz$marker"
        val queryB = "agate$marker"
        val titleA = "$queryA favourite"
        val titleB = "$queryB bookmark"
        val a = Link("Favourites", "https://$host/favourite", titleA)
        val b = Link("Bookmarks", "https://$host/bookmark", titleB)
        val duplicate = Link(HISTORY_KIND, a.url, "$queryA previous visit")
        val archive = Link("Archive", "https://$host/archive", "$queryA archive")
        val seeds = listOf(a, b, duplicate, archive)
        val old = library.prefs.value
        try {
            main {
                library.set("Engine", "Google")
                library.set("Local suggestions", "On")
                // This old setting is inert; it cannot reactivate provider data.
                library.set("Google suggestions", "On")
            }
            ui.waitUntil(6000) {
                val p = library.prefs.value
                p["Engine"] == "Google" && p["Local suggestions"] == "On" && p["Google suggestions"] == "On"
            }
            runBlocking { seeds.forEach { library.dao.save(it) } }
            val editor = showEditor()
            ui.onNodeWithContentDescription("Switch to private browsing").assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            ui.onNodeWithContentDescription("Cancel editing").assertDoesNotExist()
            ui.onNodeWithContentDescription("Clear address").assertDoesNotExist()
            ui.onNodeWithTag("browser-tabs").assertDoesNotExist()
            editor.performTextReplacement(queryA)
            waitText(titleA)
            waitText("Search Google for “$queryA”")
            captureNormal("revision-local-suggestions")
            ui.onNodeWithText(duplicate.title).assertDoesNotExist()
            ui.onNodeWithText(archive.title).assertDoesNotExist()
            val formerClick = ui.onNodeWithText(titleA).fetchSemanticsNode().config[
                androidx.compose.ui.semantics.SemanticsActions.OnClick]
            editor.performTextReplacement(queryB)
            waitText(titleB)
            ui.onNodeWithText(titleA).assertDoesNotExist()
            ui.runOnIdle { requireNotNull(formerClick.action).invoke() }
            assertEquals("Stale dismissed row must not navigate", initial, main { page.address })
            waitText(titleB)

            // Same Page object, genuinely new document generation; old
            // captured semantics action must stay invalid even if text/row match.
            val oldDocumentClick = ui.onNodeWithText(titleB).fetchSemanticsNode().config[
                androidx.compose.ui.semantics.SemanticsActions.OnClick]
            val generation = main { page.visualGeneration }
            main { page.open(initial) }
            ui.waitUntil(16000) { main { page.visualGeneration != generation && fixtureReady(page, initial, fixtureTitle) } }
            waitText(titleB)
            ui.runOnIdle { requireNotNull(oldDocumentClick.action).invoke() }
            assertEquals("Old generation row must not navigate", initial, main { page.address })
            ui.onNodeWithText(titleB).assertHasClickAction().performTouchInput { click(center) }
            ui.waitUntil(16000) { main { fixtureReady(page, b.url, fixtureTitle) } }
            assertSame(page, main { ui.activity.integration.current })

            // Real user setting controls local display; explicit current
            // engine action remains. No provider requests are made.
            openMenu()
            chooseExpandedAction(ui, "Settings")
            ui.onNodeWithTag("parallax-settings").performScrollToNode(hasText("Search suggestions"))
            ui.onNodeWithText("Search suggestions").assertIsOn().assertHeightIsAtLeast(48.dp)
                .performTouchInput { click(center) }
            ui.waitUntil(6000) { library.prefs.value["Local suggestions"] == "Off" }
            ui.onNodeWithContentDescription("Back").performTouchInput { click(center) }
            showEditor().performTextReplacement(queryA)
            waitText("Search Google for “$queryA”")
            ui.onNodeWithText(titleA).assertDoesNotExist()
            dismissEditor()
            assertEquals(b.url, main { page.address })
        } finally {
            runBlocking { seeds.forEach { library.dao.remove(it) } }
            main {
                library.set("Engine", old["Engine"] ?: "Google")
                library.set("Local suggestions", old["Local suggestions"] ?: "On")
                library.set("Google suggestions", old["Google suggestions"] ?: "Off")
            }
        }
    }

    @SdkSuppress(minSdkVersion = 28)
    @Test fun realEyeSwitchRetainsIsolatedPrivateTaskUntilExplicitEnd() {
        val page = page()
        val normal = openFixture(page, "normal-retained")
        val library = page.library
        val pkg = instrument.targetContext.packageName
        val normalPid = android.os.Process.myPid().toString()
        val term = "privatecheck$marker"
        val localNormal = Link("Bookmarks", "https://$host/normal-bookmark", "$term normal saved")
        val privateUrl = "https://private-$marker.fixture.test/retained"
        val privateHost = "private-$marker.fixture.test"
        fun privatePid() = device.executeShellCommand("pidof $pkg:private").trim()
        fun profiles() = device.executeShellCommand("run-as $pkg ls -1 .").lineSequence()
            .filter { it.startsWith("app_webview_parallaxPrivate") }.toSet()
        fun front(name: String) = ui.waitUntil(12000) { nativeBrowserActivityMatches(nativeFrontActivity(device), name) }
        fun privateOrigin() = assertTrue("Retained private address must still be active", device.wait(
            Until.hasObject(By.descContains("Private address: $privateHost")), 12000))
        fun secure() {
            val window = device.executeShellCommand("dumpsys window windows").split(Regex("(?m)^\\s*Window #"))
                .firstOrNull { it.lineSequence().first().contains(".PrivateActivity") }.orEmpty()
            val flags = Regex("fl=0x([0-9a-fA-F]+)").find(window)?.groupValues?.get(1)?.toLongOrNull(16)
            assertTrue("Private window must actually be secure", window.isNotBlank() &&
                (window.contains(Regex("\\bSECURE\\b")) || (flags != null && (flags and 0x2000L) != 0L)))
        }
        val old = library.prefs.value["Local suggestions"]
        runBlocking { library.dao.save(localNormal) }
        try {
            main { library.set("Local suggestions", "On") }
            ui.waitUntil(6000) { library.prefs.value["Local suggestions"] == "On" }
            val input = showEditor()
            input.performTextReplacement(term)
            waitText(localNormal.title)
            ui.onNodeWithContentDescription("Switch to private browsing").performTouchInput { click(center) }
            front("PrivateActivity")
            awaitNativeBlankEditor(device)
            secure()
            assertFalse("Normal marker must not appear in private composer", device.hasObject(By.textContains(localNormal.title)))
            typeNativeSyntheticText(device, "New tab search input", "PrivateActivity", term)
            assertFalse("Private must not read regular saved-link rows",
                device.wait(Until.hasObject(By.textContains(localNormal.title)), 900))
            // Native accessibility clear followed by actual keyboard input.
            awaitNativeFocusedEditor(device, "New tab search input", "PrivateActivity") { it == term }.clear()
            awaitNativeBlankEditor(device)
            submitNativeSyntheticAddress(device, privateUrl)
            privateOrigin()
            ui.waitUntil(12000) { profiles().isNotEmpty() }
            val pid = privatePid()
            val profile = profiles()
            assertTrue(pid.isNotBlank() && pid != normalPid)
            secure()

            requireNotNull(device.findObject(By.descContains("Private address: $privateHost"))).click()
            assertTrue(device.wait(Until.hasObject(By.desc("Search or enter address")), 5000))
            typeNativeSyntheticText(device, "Search or enter address", "PrivateActivity",
                "privateonlydraft$marker", contains = true)
            requireNotNull(device.wait(Until.findObject(By.desc("Switch to normal browsing")), 5000)).click()
            front("MainActivity")
            awaitNativeBlankEditor(device, "MainActivity")
            assertFalse(device.hasObject(By.textContains("privateonlydraft$marker")))
            dismissNativeRevisionEditor(device, "New tab search input")
            assertSame(page, main { ui.activity.integration.current })
            assertEquals(normal, main { page.address })
            assertEquals("Eye switch must not destroy private process", pid, privatePid())
            assertEquals("Eye switch must not delete private profile", profile, profiles())

            // Two real round-trips: retain the exact same private task/profile
            // and page, but never retain the draft between modes.
            repeat(2) {
                showEditor()
                ui.onNodeWithContentDescription("Switch to private browsing").performTouchInput { click(center) }
                front("PrivateActivity")
                awaitNativeBlankEditor(device)
                secure()
                assertEquals(pid, privatePid())
                assertEquals(profile, profiles())
                dismissNativeRevisionEditor(device, "New tab search input")
                privateOrigin()
                if (it == 0) {
                    requireNotNull(device.findObject(By.descContains("Private address: $privateHost"))).click()
                    requireNotNull(device.wait(Until.findObject(By.desc("Switch to normal browsing")), 5000)).click()
                    front("MainActivity")
                    awaitNativeBlankEditor(device, "MainActivity")
                    dismissNativeRevisionEditor(device, "New tab search input")
                    assertSame(page, main { ui.activity.integration.current })
                    assertEquals(normal, main { page.address })
                }
            }
            nativeChooseEndPrivate(device)
            front("MainActivity")
            ui.waitUntil(12000) { privatePid().isEmpty() && profiles().isEmpty() }
            val links = runBlocking { library.dao.links().first() }
            val tabs = runBlocking { library.dao.tabs() }
            assertTrue(localNormal in links)
            assertFalse(links.any { it.url == privateUrl })
            assertFalse(tabs.any { it.url == privateUrl })
            assertEquals(normal, main { page.address })
        } finally {
            // If a test failure occurs during a normal->private round-trip,
            // return through the same native eye before explicitly ending the
            // synthetic private session. Do not clear regular app data.
            if (privatePid().isNotBlank()) runCatching {
                if (!nativeBrowserActivityMatches(nativeFrontActivity(device), "PrivateActivity")) {
                    if (!device.hasObject(By.desc("Switch to private browsing"))) {
                        device.findObject(By.descContains("Edit address:"))?.click()
                            ?: device.findObject(By.desc("New tab"))?.click()
                    }
                    requireNotNull(device.wait(Until.findObject(By.desc("Switch to private browsing")),5000)).click()
                    front("PrivateActivity")
                }
                if (device.hasObject(By.desc("New tab search input")))
                    dismissNativeRevisionEditor(device, "New tab search input")
                if (device.hasObject(By.desc("Search or enter address")))
                    dismissNativeRevisionEditor(device, "Search or enter address")
                nativeChooseEndPrivate(device)
                front("MainActivity")
            }.onFailure { println("PARALLAX_REVISION_QA private cleanup failed: ${it.javaClass.simpleName}") }
            runBlocking { library.dao.remove(localNormal) }
            main { library.set("Local suggestions", old ?: "On") }
        }
    }

    @SdkSuppress(minSdkVersion = 28)
    @Test fun actualCompactSixActionsExpandSwipeAndFullInventory() {
        val page = page()
        val address = openFixture(page, "menu")
        val library = page.library
        try {
            openMenu()
            val compact = ui.onNodeWithTag("page-actions-compact").assertIsDisplayed()
            listOf("Refresh", "Copy link", "Add bookmark", "Back", "Forward", "Share").forEach { label ->
                ui.onNode(hasText(label) and hasAnyAncestor(hasTestTag("page-actions-compact")))
                    .assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            }
            ui.onNodeWithText("Settings").assertDoesNotExist()
            ui.onNodeWithText("History").assertDoesNotExist()
            ui.onNodeWithTag("page-actions-expanded").assertDoesNotExist()
            captureNormal("revision-menu-compact")
            val beforeRefresh = main { page.visualGeneration }
            ui.onNodeWithText("Refresh").assertHasClickAction().performTouchInput { click(center) }
            ui.waitUntil(16000) { main { page.visualGeneration != beforeRefresh && fixtureReady(page, address, fixtureTitle) } }
            ui.waitUntil(6000) { ui.onAllNodesWithTag("page-actions-panel").fetchSemanticsNodes().isEmpty() }

            openMenu()
            ui.onNodeWithText("Copy link").assertHasClickAction().performTouchInput { click(center) }
            ui.waitUntil(6000) { ui.onAllNodesWithTag("page-actions-panel").fetchSemanticsNodes().isEmpty() }
            val clipboard = ui.activity.getSystemService(android.content.ClipboardManager::class.java)
            val copied = main { requireNotNull(clipboard).primaryClip?.getItemAt(0)?.text?.toString() }
            assertEquals("Actual copied link must match the fixture", address, copied)

            openMenu()
            ui.onNodeWithText("Add bookmark").assertHasClickAction().performTouchInput { click(center) }
            ui.waitUntil(6000) { runBlocking { library.dao.links().first().any { it.kind == "Bookmarks" && it.url == address } } }
            // Bookmark action dismisses; reopen and read actual changed state.
            ui.waitUntil(6000) { ui.onAllNodesWithTag("page-actions-panel").fetchSemanticsNodes().isEmpty() }
            openMenu()
            ui.onNodeWithText("Remove bookmark").assertIsDisplayed()
            val compactHeight = revisionMenuPanelHeight(ui)
            ui.onNodeWithTag("page-actions-detent").assertIsDisplayed().performTouchInput {
                swipe(center, center.copy(y = center.y - height * 3f), durationMillis = 320)
            }
            awaitRevisionMenuDetent(ui, true, compactHeight)
            val expandedHeight = revisionMenuPanelHeight(ui)
            ui.onNodeWithText("Show fewer page actions").assertHasClickAction()
            captureNormal("revision-menu-expanded")
            listOf("Tabs", "History", "Settings", "Private browsing", "Find in page",
                "Reader", "Desktop site", "Bookmarks", "Favourites", "Archive").forEach { label ->
                revealExpandedAction(ui, label).assertIsDisplayed().assertHasClickAction()
            }
            // Reproduce the exact native scrolled-header defect. Compose's
            // un-clipped bounds alone missed the 25dp tappable accessibility
            // target; require the system's actual visible clickable ancestor
            // and non-overlap with the scroll viewport before a physical tap.
            ui.mainClock.advanceTimeBy(640)
            ui.waitForIdle()
            assertTrue(nativeBrowserActivityMatches(nativeFrontActivity(device), "MainActivity"))
            val appPackage = instrument.targetContext.packageName
            val nativeLabel = requireNotNull(device.wait(
                Until.findObject(By.text("Show fewer page actions").pkg(appPackage)), 6000))
            var header: UiObject2? = nativeLabel
            while (header != null && !header.isClickable) header = header.parent
            val clickableHeader = requireNotNull(header) { "Native collapse header is not clickable" }
            assertEquals(appPackage, clickableHeader.applicationPackage)
            assertTrue(clickableHeader.isEnabled)
            val headerBounds = clickableHeader.visibleBounds
            val minHeader = main { kotlin.math.ceil(48f * ui.activity.resources.displayMetrics.density).toInt() }
            assertTrue("Native visible collapse target smaller than 48dp: $headerBounds",
                headerBounds.height() >= minHeader - 1 && headerBounds.width() >= minHeader - 1)
            val nativeList = requireNotNull(device.wait(Until.findObject(By.clazz("android.widget.ScrollView")
                .pkg(appPackage).scrollable(true)), 6000)) { "Actual expanded list viewport absent" }
            assertTrue("Scrolled native action list overlaps collapse header: $headerBounds / ${nativeList.visibleBounds}",
                headerBounds.bottom <= nativeList.visibleBounds.top)
            assertTrue(device.click(headerBounds.centerX(), headerBounds.centerY()))
            awaitRevisionMenuDetent(ui, false, expandedHeight)
            compact.assertIsDisplayed()
            assertEquals("Collapse must return to the actual compact height",
                compactHeight, revisionMenuPanelHeight(ui), 3f)
            listOf("Refresh", "Copy link", "Remove bookmark", "Back", "Forward", "Share").forEach { label ->
                ui.onNode(hasText(label) and hasAnyAncestor(hasTestTag("page-actions-compact"))).assertIsDisplayed()
            }
            expandRevisionMenu(ui)
            val reopenedHeight = revisionMenuPanelHeight(ui)
            device.pressBack()
            awaitRevisionMenuDetent(ui, false, reopenedHeight)
            device.pressBack()
            ui.waitUntil(6000) { ui.onAllNodesWithTag("page-actions-panel").fetchSemanticsNodes().isEmpty() }
            assertEquals(address, main { page.address })
        } finally {
            runBlocking { library.dao.links().first().filter { it.kind == "Bookmarks" && it.url == address }
                .forEach { library.dao.remove(it) } }
            // Only remove the exact synthetic clipboard value. A later unrelated
            // value must not be altered.
            main {
                val manager = requireNotNull(ui.activity.getSystemService(android.content.ClipboardManager::class.java))
                if (manager.primaryClip?.getItemAt(0)?.text?.toString() == address) manager.clearPrimaryClip()
            }
        }
    }
}
