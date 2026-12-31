package dev.parallax.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Mutating launcher-alias tests are restricted to the explicitly opted-in,
 * dedicated emulator. Never run this mutation on a user's normal device.
 */
class IdentitySettingsAcceptanceTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun settings() {
        ui.waitUntil(10000) { ui.activity.integration.current != null }
        ui.onNodeWithContentDescription("Page actions").performClick()
        chooseExpandedAction(ui, "Settings")
        ui.onNodeWithTag("parallax-settings").assertIsDisplayed()
    }

    @Suppress("DEPRECATION")
    private fun resolvedLauncher(context: Context): List<String> =
        context.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName), 0
        ).map { it.activityInfo.name }

    @SdkSuppress(minSdkVersion = 33)
    @Test fun iconChoiceUpdatesOneActualLauncherAliasAndPreservesPage() {
        val fixture = InstrumentationRegistry.getArguments().getString("parallaxLauncherFixture")
        assumeTrue("Dedicated synthetic launcher fixture explicitly required", fixture == "true" &&
            (Build.HARDWARE.contains("ranchu") || Build.HARDWARE.contains("goldfish")))
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val original = LauncherIconController.read(ctx).selected
        assertNotNull(original)
        val old = original!!
        assertEquals(listOf("Penumbra", "Rift", "Fold", "Beacon"), LauncherIcon.entries.map { it.name })
        assertEquals(LauncherIcon.Penumbra, LauncherIcon.Default)
        settings()
        val page = ui.runOnIdle { ui.activity.integration.current!! }
        val originalId = page.id
        val originalAddress = ui.runOnIdle { page.address }
        val originalPreferences = ui.runOnIdle { page.library.prefs.value }
        ui.onNodeWithTag("parallax-settings").performScrollToNode(hasText("App icon"))
        ui.onNodeWithText("App icon").performClick()
        ui.onNodeWithTag("parallax-icon-picker").assertIsDisplayed()
        try {
            val renderedIcons = ArrayList<IntArray>()
            LauncherIcon.entries.forEach { icon ->
                ui.onNodeWithTag("parallax-icon-picker").performScrollToNode(hasText(icon.title))
                val choice = ui.onNodeWithText(icon.title)
                choice.assertIsDisplayed().assertHasClickAction().performClick()
                ui.waitUntil(6000) {
                    LauncherIconController.read(ctx).selected == icon &&
                        resolvedLauncher(ctx) == listOf(icon.componentClass) &&
                        runCatching { choice.assertIsSelected(); true }.getOrDefault(false)
                }
                choice.assertIsSelected()
                // Native PACKAGE drawable, including its adaptive foreground and
                // real API33 monochrome layer, is loaded and painted rather than
                // using an unrelated design mock. Distinct glyphs must actually draw.
                val actual = ctx.packageManager.getActivityInfo(
                    android.content.ComponentName(ctx.packageName, icon.componentClass), 0)
                    .loadIcon(ctx.packageManager)
                assertTrue("Launcher must be an adaptive drawable on API34", actual is AdaptiveIconDrawable)
                assertNotNull((actual as AdaptiveIconDrawable).monochrome)
                val bitmap = Bitmap.createBitmap(144, 144, Bitmap.Config.ARGB_8888)
                val pixels = IntArray(144 * 144)
                try {
                    actual.setBounds(0, 0, 144, 144)
                    actual.draw(Canvas(bitmap))
                    bitmap.getPixels(pixels, 0, 144, 0, 0, 144, 144)
                } finally { bitmap.recycle() }
                assertTrue("Actual launcher glyph and background must both paint", pixels.toSet().size > 12)
                assertTrue("Distinct launcher marks must not render an identical icon",
                    renderedIcons.none { it.contentEquals(pixels) })
                renderedIcons.add(pixels)
                ui.runOnIdle {
                    assertEquals(originalId, ui.activity.integration.current?.id)
                    assertEquals(originalAddress, ui.activity.integration.current?.address)
                    assertEquals(originalPreferences, page.library.prefs.value)
                }
            }
        } finally {
            LauncherIconController.choose(ctx, old)
            assertEquals(listOf(old.componentClass), resolvedLauncher(ctx))
        }
    }

    @Test fun compactSwitchIsSingleAccessibleRowAndArtworkChoicePersists() {
        settings()
        val page = ui.runOnIdle { ui.activity.integration.current!! }
        val oldArt = ui.runOnIdle { HomeArtwork.fromId(page.library.prefs.value[homeArtworkPreferenceKey]) }
        val oldToggle = ui.runOnIdle { page.library.prefs.value["Recents"] == "On" }
        val list = ui.onNodeWithTag("parallax-settings")
        list.performScrollToNode(hasText("Recent links"))
        val toggle = ui.onNodeWithText("Recent links")
        toggle.assertHeightIsAtLeast(SettingsToggleMetrics.RowMinHeightDp.dp)
        if (oldToggle) toggle.assertIsOn() else toggle.assertIsOff()
        toggle.performClick()
        ui.waitUntil(6000) { (page.library.prefs.value["Recents"] == "On") != oldToggle }
        if (oldToggle) toggle.assertIsOff() else toggle.assertIsOn()
        try {
            list.performScrollToNode(hasText("Home artwork"))
            ui.onNodeWithText("Home artwork").performClick()
            ui.onNodeWithTag("parallax-artwork-picker").assertIsDisplayed()
            val next = HomeArtwork.entries.first { it != oldArt }
            ui.onNodeWithTag("parallax-artwork-picker").performScrollToNode(hasText(next.title))
            ui.onNodeWithText(next.title).performClick()
            ui.waitUntil(6000) { page.library.prefs.value[homeArtworkPreferenceKey] == next.id }
            ui.onNodeWithText(next.title).assertIsSelected()
        } finally {
            ui.runOnIdle {
                page.library.set(homeArtworkPreferenceKey, oldArt.id)
                page.library.set("Recents", if (oldToggle) "On" else "Off")
            }
        }
    }
}
