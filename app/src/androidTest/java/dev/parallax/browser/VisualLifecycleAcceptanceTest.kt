package dev.parallax.browser

import android.os.Build
import android.os.SystemClock
import android.webkit.WebView
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import java.util.concurrent.atomic.AtomicReference

/** Exercise the actual provider callback and synchronous revocation on the
 * explicitly authorized, disconnected, disposable synthetic Android device. */
@SdkSuppress(minSdkVersion = 26)
class VisualLifecycleAcceptanceTest {
    @get:Rule(order = 0) val syntheticOnly = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                Assume.assumeTrue("Explicit synthetic QA runner required",
                    InstrumentationRegistry.getArguments().getString("parallaxCloudQA") == "true")
                val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
                assertEquals("Dedicated synthetic emulator only", "1",
                    device.executeShellCommand("getprop ro.kernel.qemu").trim())
                assertEquals(34, Build.VERSION.SDK_INT)
                assertEquals("Airplane mode required", "1",
                    device.executeShellCommand("settings get global airplane_mode_on").trim())
                assertEquals("Wi-Fi off required", "0",
                    device.executeShellCommand("settings get global wifi_on").trim())
                assertEquals("Mobile data off required", "0",
                    device.executeShellCommand("settings get global mobile_data").trim())
                assertTrue("Active default network must be none",
                    device.executeShellCommand("dumpsys connectivity")
                        .contains("Active default network: none", ignoreCase = true))
                base.evaluate()
            }
        }
    }
    @get:Rule(order = 1) val ui = ActivityScenarioRule(MainActivity::class.java)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private fun <T> main(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }

    private fun await(label: String, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 12_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            if (main(predicate)) return
            SystemClock.sleep(32)
        }
        fail("Timed out: $label")
    }

    private suspend fun realVisual(page: Page, web: WebView, stamp: Long): Boolean? =
        withTimeoutOrNull(4_000L) {
            val activity = page.integration.activity
            awaitStatusVisualState(web) {
                // Reject the stale owner before accessing any native view property.
                page.ownsVisualDocument(web, stamp) && page.integration.current === page &&
                    activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                    !activity.isFinishing && !activity.isDestroyed && activity.hasWindowFocus() &&
                    web.isAttachedToWindow && web.isShown && web.width > 0 && web.height > 0
            }
        }

    @Test fun visualOwnerIsRevokedBeforeAndDuringCallbackWithoutLosingRealReadiness() {
        assertFalse(privateSession)
        lateinit var activity: MainActivity
        ui.scenario.onActivity { activity = it }
        await("restored selected normal page") { activity.integration.current != null }
        val page = main { requireNotNull(activity.integration.current) }
        val host = "visual.lifecycle.test"
        val url = "https://$host/"
        val title = "Visual lifecycle fixture"
        val html = """
            <!doctype html><title>$title</title>
            <main style="height:180vh;background:#eeeeee;color:#111111">Synthetic visual lifecycle</main>
        """.trimIndent()

        fun loadFixture(): Pair<WebView, Long> {
            main {
                installFixture(page.web, host, html)
                page.open(url)
            }
            await("real fixture visible") {
                activity.integration.current === page &&
                    activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                    activity.hasWindowFocus() && fixtureReady(page, url, title) &&
                    page.live?.let {
                        it.isAttachedToWindow && it.isShown && it.width > 0 && it.height > 0
                    } == true
            }
            return main { requireNotNull(page.live) to page.visualGeneration }
        }

        val (old, oldStamp) = loadFixture()
        assertEquals("A current real visual callback must succeed", true,
            runBlocking { withContext(Dispatchers.Main) { realVisual(page, old, oldStamp) } })

        // Request a real callback, then release on the same main-loop turn.
        // Unlike a pure fake predicate, this actually revokes a native view
        // while the provider has an outstanding visual-state request.
        val pending = runBlocking {
            withContext(Dispatchers.Main) {
                coroutineScope {
                    val result = async(start = CoroutineStart.UNDISPATCHED) {
                        realVisual(page, old, oldStamp)
                    }
                    assertFalse("Real provider callback must still be pending", result.isCompleted)
                    assertTrue("Old WebView must be released", page.release())
                    assertNull(page.live)
                    assertFalse(page.ownsVisualDocument(old, oldStamp))
                    result.await()
                }
            }
        }
        // A destroyed provider may not deliver its callback. Either rejection
        // or bounded timeout is permitted; a visual success for it never is.
        assertNotEquals("Destroyed pending owner must not report ready", true, pending)
        assertEquals("Stale pre-registration owner is rejected without touching WebView", false,
            runBlocking { withContext(Dispatchers.Main) { realVisual(page, old, oldStamp) } })

        // Same URL/title is deliberately reused. Only live identity and the
        // document generation distinguish this from the destroyed owner.
        val (replacement, replacementStamp) = loadFixture()
        assertNotSame(old, replacement)
        assertNotEquals(oldStamp, replacementStamp)
        assertEquals("Replacement has its own real visual callback", true,
            runBlocking { withContext(Dispatchers.Main) { realVisual(page, replacement, replacementStamp) } })
        assertEquals("Old generation remains rejected with replacement active", false,
            runBlocking { withContext(Dispatchers.Main) { realVisual(page, old, oldStamp) } })
    }
}
