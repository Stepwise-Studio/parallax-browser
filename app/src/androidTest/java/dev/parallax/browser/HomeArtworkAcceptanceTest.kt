package dev.parallax.browser

import android.os.Build
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

/** Actual rendered glyphs via the real Settings selection and StartPage.
 * Source checkpoint was recovered after workspace reinitialization; this
 * reconstructs the native evidence gate without claiming byte-identical tests.
 * Never capture private, real user data, or an unknown foreground.
 */
class HomeArtworkAcceptanceTest {
    @get:Rule(order = 0)
    val syntheticOnly = org.junit.rules.TestRule { base, _ ->
        object : org.junit.runners.model.Statement() {
            override fun evaluate() {
                assumeTrue("Explicit synthetic offline QA required",
                    InstrumentationRegistry.getArguments().getString("parallaxCloudQA") == "true")
                val d = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
                assertEquals("1", d.executeShellCommand("getprop ro.kernel.qemu").trim())
                assertEquals(34, Build.VERSION.SDK_INT)
                assertEquals("1", d.executeShellCommand("settings get global airplane_mode_on").trim())
                assertEquals("0", d.executeShellCommand("settings get global wifi_on").trim())
                assertEquals("0", d.executeShellCommand("settings get global mobile_data").trim())
                assertTrue(d.executeShellCommand("dumpsys connectivity")
                    .contains("Active default network: none", ignoreCase = true))
                base.evaluate()
            }
        }
    }
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrument)
    private val token = UUID.randomUUID().toString()

    private fun captureNormal(name: String) {
        ui.waitForIdle()
        instrument.waitForIdleSync()
        assertFalse(privateSession)
        assertTrue("Normal task must be the actual foreground",
            nativeBrowserActivityMatches(nativeFrontActivity(device), "MainActivity"))
        val dir = File(instrument.targetContext.filesDir, "qa-evidence")
        check(dir.isDirectory || dir.mkdirs())
        val bitmap = requireNotNull(instrument.uiAutomation.takeScreenshot())
        try {
            File(dir, "$token-$name.png").outputStream().use {
                assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
        val metadata = ui.runOnIdle {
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
        File(dir, "$token-$name.json").writeText(metadata.toString())
        println("PARALLAX_QA_SCREENSHOT $token-$name.png")
    }

    private fun openArtPicker() {
        ui.onNodeWithContentDescription("Page actions").assertIsDisplayed()
            .performTouchInput { click(center) }
        chooseExpandedAction(ui, "Settings")
        val settings = ui.onNodeWithTag("parallax-settings")
        ui.waitUntil(6000) { runCatching { settings.assertIsDisplayed(); true }.getOrDefault(false) }
        settings.performScrollToNode(hasText("Home artwork"))
        ui.onNodeWithText("Home artwork").assertIsDisplayed().performTouchInput { click(center) }
        val picker = ui.onNodeWithTag("parallax-artwork-picker")
        ui.waitUntil(6000) { runCatching { picker.assertIsDisplayed(); true }.getOrDefault(false) }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun fourSelectedAsciiWorldsRenderDistinctNativeGlyphsAndMotion() {
        ui.waitUntil(10000) {
            ui.activity.integration.current?.library?.localPreferencesReady?.value == true
        }
        assertFalse(privateSession)
        assertEquals(HomeArtwork.TEMPEST, HomeArtwork.Default)
        assertEquals(listOf("rings", "crescent", "tempest", "eclipse"), HomeArtwork.entries.map { it.id })
        val before = ui.runOnIdle { requireNotNull(ui.activity.integration.current) }
        if (ui.runOnIdle { before.address.isNotEmpty() }) {
            ui.onNodeWithContentDescription("New tab").assertIsDisplayed().performTouchInput { click(center) }
            ui.onNodeWithText("Open blank tab").assertIsDisplayed().performTouchInput { click(center) }
            ui.waitUntil(7000) { ui.activity.integration.current?.let { it !== before && it.address.isEmpty() } == true }
        }
        val page = ui.runOnIdle { requireNotNull(ui.activity.integration.current) }
        assertEquals("", ui.runOnIdle { page.address })
        val original = ui.runOnIdle { HomeArtwork.fromId(page.library.prefs.value[homeArtworkPreferenceKey]) }
        // Observe both native platform motion gates used by HomeArt. Do not
        // change system settings or force the product's motion policy.
        val expectsMotion = ui.runOnIdle {
            android.animation.ValueAnimator.areAnimatorsEnabled() &&
                android.provider.Settings.Global.getFloat(ui.activity.contentResolver,
                    android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
        }
        val distinctFrames = ArrayList<IntArray>()
        try {
            HomeArtwork.entries.forEach { choice ->
                openArtPicker()
                val picker = ui.onNodeWithTag("parallax-artwork-picker")
                picker.performScrollToNode(hasText(choice.title))
                val card = ui.onNodeWithText(choice.title)
                card.assertIsDisplayed().assertHasClickAction().performTouchInput { click(center) }
                ui.waitUntil(6000) { page.library.prefs.value[homeArtworkPreferenceKey] == choice.id }
                card.assertIsSelected()
                if (choice == HomeArtwork.TEMPEST) captureNormal("ascii-art-picker")
                ui.onNodeWithContentDescription("Back").assertHasClickAction().performClick()
                ui.onNodeWithTag("parallax-settings").assertIsDisplayed()
                ui.onNodeWithContentDescription("Back").assertHasClickAction().performClick()
                val art = ui.onNodeWithTag("home-ascii-art")
                ui.waitUntil(6000) {
                    runCatching { art.assertIsDisplayed().assert(hasContentDescription(choice.title)); true }
                        .getOrDefault(false)
                }
                ui.onNodeWithContentDescription("Page actions").assertIsDisplayed()
                ui.onNodeWithTag("parallax-settings").assertDoesNotExist()
                ui.onNodeWithTag("parallax-artwork-picker").assertDoesNotExist()
                assertTrue("The actual normal home art must be resumed", ui.runOnIdle {
                    ui.activity.lifecycle.currentState == androidx.lifecycle.Lifecycle.State.RESUMED
                })
                val map = art.captureToImage().toPixelMap()
                val first = IntArray(map.width * map.height) { i -> map[i % map.width, i / map.width].toArgb() }
                var glyphPixels = 0
                fun contrast(a: Int, b: Int) = listOf(0, 8, 16).maxOf { shift ->
                    kotlin.math.abs((a ushr shift and 255) - (b ushr shift and 255))
                }
                for (y in 0 until map.height) for (x in 0 until map.width)
                    if (contrast(first[y * map.width + x], first[y * map.width]) > 18) glyphPixels++
                assertTrue("Actual native glyph paint was absent for ${choice.title}", glyphPixels > 25)
                assertTrue("Art must not render the same image as another selected asset",
                    distinctFrames.none { it.contentEquals(first) })
                distinctFrames.add(first)
                var moved = false
                repeat(7) {
                    if (!moved) {
                        // HomeArt advances through coroutine delay(120ms) in
                        // the composition. Sleeping the instrumentation thread
                        // did not advance its test scheduler. Advance real
                        // Compose test frames and inspect actual drawn pixels,
                        // never set the art phase or inject a rendered frame.
                        ui.mainClock.advanceTimeBy(homeArtFrameMillis * 2)
                        ui.waitForIdle()
                        val next = art.captureToImage().toPixelMap()
                        moved = !first.contentEquals(IntArray(next.width * next.height) { i ->
                            next[i % next.width, i / next.width].toArgb()
                        })
                    }
                }
                assertEquals("Native animation must reflect system reduced motion for ${choice.title}", expectsMotion, moved)
                captureNormal("ascii-${choice.id}")
                ui.runOnIdle { assertSame(page, ui.activity.integration.current); assertEquals("", page.address) }
            }
            assertEquals(4, distinctFrames.size)
        } finally {
            ui.runOnIdle { page.library.set(homeArtworkPreferenceKey, original.id) }
            ui.waitUntil(6000) { page.library.prefs.value[homeArtworkPreferenceKey] == original.id }
        }
    }
}
