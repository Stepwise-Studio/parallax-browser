package dev.parallax.browser

import android.graphics.Bitmap
import android.net.http.SslError
import android.os.Build
import android.os.SystemClock
import android.webkit.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.json.JSONObject
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.util.regex.Pattern

/**
 * Separate, opt-in trusted network smoke. Host operator MUST first prove the exact
 * dedicated synthetic emulator identity, use the bounded example.org-only CONNECT
 * transport (no MITM, no trust changes), and restore offline state after this method.
 * This method calls the real Integration.download callback directly; it does NOT
 * claim to test WebView's detection of a server attachment.
 */
class TrustedDownloadAcceptanceTest {
    @get:Rule(order = 0)
    val explicitSyntheticNetworkOnly = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                val args = InstrumentationRegistry.getArguments()
                Assume.assumeTrue("Explicit standalone trusted-download QA required",
                    args.getString("parallaxCloudQA") == "true" &&
                        args.getString("parallaxTrustedDownload") == "true")
                val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
                assertEquals("Dedicated emulator only", "1",
                    device.executeShellCommand("getprop ro.kernel.qemu").trim())
                assertEquals("This smoke is defined for the disposable API34 AVD", 34, Build.VERSION.SDK_INT)
                base.evaluate()
            }
        }
    }

    @get:Rule(order = 1)
    val ui = createAndroidComposeRule<MainActivity>()
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrument)
    private val target = "https://example.org/"
    private val fixture = "https://qa.parallax.test/trusted-download"
    private val documentsUi = setOf("com.google.android.documentsui", "com.android.documentsui")
    private val documentsUiRegex = Pattern.compile("com\\.(google\\.)?android\\.documentsui")

    private fun <T> main(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        instrument.runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun stagedFiles(): List<File> = instrument.targetContext.cacheDir.listFiles().orEmpty()
        .filter { it.name.startsWith("parallax-download-") && it.name.endsWith(".tmp") }

    private fun response(code: Int, reason: String, content: ByteArray) = WebResourceResponse(
        "text/html", "UTF-8", code, reason,
        mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff"), content.inputStream())

    private fun readyFixture(): Page {
        assertFalse("Do not run network smoke in private process", privateSession)
        ui.waitUntil(12000) { main { ui.activity.integration.current != null } }
        val page = main { requireNotNull(ui.activity.integration.current) }
        main {
            // Start from offline normal Home or a known synthetic fixture only.
            assertTrue("Host must prepare a synthetic active page before enabling the proxy",
                page.address.isBlank() || httpsOrigin(page.address) == "https://qa.parallax.test")
            page.library.set("Local suggestions", "Off")
            val web = page.web
            val original = web.webViewClient
            web.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse =
                    if (r.url.toString() == fixture) response(200, "OK",
                        "<!doctype html><title>Trusted download QA</title><h1>Local synthetic request origin</h1>".toByteArray())
                    else response(403, "Fixture Scope Only", byteArrayOf())

                override fun onPageStarted(v: WebView, u: String?, icon: Bitmap?) = original.onPageStarted(v, u, icon)
                override fun onPageCommitVisible(v: WebView, u: String?) = original.onPageCommitVisible(v, u)
                override fun onPageFinished(v: WebView, u: String?) = original.onPageFinished(v, u)
                override fun doUpdateVisitedHistory(v: WebView, u: String?, reload: Boolean) =
                    original.doUpdateVisitedHistory(v, u, reload)
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) =
                    original.shouldOverrideUrlLoading(v, r)
                override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) =
                    original.onReceivedError(v, r, e)
                override fun onReceivedHttpError(v: WebView, r: WebResourceRequest, e: WebResourceResponse) =
                    original.onReceivedHttpError(v, r, e)
                override fun onReceivedSslError(v: WebView, h: SslErrorHandler, e: SslError) =
                    original.onReceivedSslError(v, h, e)
                override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail) =
                    original.onRenderProcessGone(v, detail)
            }
            page.open(fixture)
        }
        ui.waitUntil(15000) { main {
            ui.activity.integration.current === page && page.navigation.phase == NavigationPhase.Ready &&
                page.address == fixture && page.live?.url == fixture && page.title == "Trusted download QA" &&
                ui.activity.integration.webActionsAllowed
        } }
        return page
    }

    private fun waitOs(label: String, timeoutMs: Long = 15000, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (predicate()) return
            SystemClock.sleep(100)
        }
        assertTrue("Timed out: $label", predicate())
    }

    /** Native DocumentsUI can replace accessibility objects throughout its
     * opening/drawer animation. Wait for two stable current visible bounds,
     * reacquire before acting, and tap the actual semantic target coordinates.
     * Never click a stale node, hardcoded coordinate, or ambiguous document. */
    private fun stableNativeTap(selector: BySelector, label: String, timeoutMs: Long = 10000) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var previous: android.graphics.Rect? = null
        fun visible(): android.graphics.Rect? {
            val candidates = device.findObjects(selector).mapNotNull { obj ->
                runCatching {
                    val bounds = obj.visibleBounds
                    if (bounds.width() <= 0 || bounds.height() <= 0 || !obj.isEnabled) return@runCatching null
                    var node: UiObject2? = obj
                    var actionable = false
                    // In DocumentsUI the title TextView in a root row can be
                    // non-clickable while its immediate row is clickable.
                    repeat(3) {
                        if (node?.isClickable == true && node?.isEnabled == true) actionable = true
                        node = node?.parent
                    }
                    if (actionable) android.graphics.Rect(bounds) else null
                }.getOrNull()
            }.filterNotNull().distinct()
            return candidates.singleOrNull()
        }
        while (SystemClock.elapsedRealtime() < deadline) {
            assertTrue("Only interact with the approved native DocumentsUI",device.currentPackageName in documentsUi)
            val current = visible()
            if (current != null && current == previous) {
                val fresh = visible()
                if (fresh != null && fresh == current) {
                    val px = fresh.centerX(); val py = fresh.centerY()
                    assertTrue("Actual $label within native display",px in 0 until device.displayWidth && py in 0 until device.displayHeight)
                    assertTrue("Actual native $label physical tap",device.click(px,py))
                    return
                }
            }
            previous = current
            SystemClock.sleep(160)
        }
        throw AssertionError("Native $label did not expose one stable actionable target")
    }

    @Test
    fun trustedHttpsConsentAndNativeSave() {
        val page = readyFixture()
        assertTrue("No unfinished staging work may predate this test", stagedFiles().isEmpty())
        val fileName = "parallax-trusted-qa-${UUID.randomUUID()}.html"
        assertTrue(fileName.matches(Regex("parallax-trusted-qa-[a-f0-9-]+\\.html")))
        val path = "/sdcard/Download/$fileName"
        fun exists() = device.executeShellCommand("test -e '$path' && echo PRESENT").trim() == "PRESENT"
        assertFalse("Refuse to overwrite any document", exists())
        var saveTapped = false
        var stagedObserved = false
        try {
            // Explicit synthetic callback, not a fake WebView attachment event.
            main {
                ui.activity.integration.download(page, requireNotNull(page.live), target,
                    "attachment; filename=\"$fileName\"", "text/html")
            }
            assertNotNull("Real consent dialog", device.wait(Until.findObject(By.text("Download file?")), 8000))
            val detail = requireNotNull(device.wait(Until.findObject(By.textContains(fileName)), 5000))
            assertTrue(detail.text.orEmpty().contains("https://example.org"))
            assertTrue(detail.text.orEmpty().contains("Requested by https://qa.parallax.test"))
            assertTrue("No bytes staged before consent", stagedFiles().isEmpty())
            val allow = requireNotNull(device.wait(Until.findObject(By.res("android", "button1")), 5000))
            assertTrue("Exact native approval button label", allow.text.equals("Allow", ignoreCase = true))
            allow.click()

            // Document picker is only presented after production's real bounded
            // HTTPS GET and staging have succeeded. Do not stub that transport.
            assertTrue("Actual native document destination picker",
                device.wait(Until.hasObject(By.pkg(documentsUiRegex)), 35000))
            assertTrue(device.currentPackageName in documentsUi)
            val staged = stagedFiles().single()
            assertTrue("Small public HTML only", staged.length() in 1L..65536L)
            val body = staged.readBytes()
            assertTrue("Expected public fixture body", body.toString(Charsets.UTF_8).contains("Example Domain"))
            val stagedHash = sha256(body)
            stagedObserved = true
            val dir = File(instrument.targetContext.filesDir, "qa-evidence")
            check(dir.isDirectory || dir.mkdirs())
            val stageEvidence = JSONObject().put("target",target).put("filename",fileName)
                .put("nativeConsent","Allow tapped").put("stagedBytes",body.size)
                .put("stagedSha256",stagedHash).put("publicFixtureMatched",true)
            File(dir,"trusted-staged-$fileName.json").writeText(stageEvidence.toString(2))
            println("PARALLAX_TRUSTED_STAGED $stageEvidence")

            // Select the system Downloads root explicitly, reacquiring native
            // controls after drawer animation. Never browse/save outside this
            // isolated synthetic location, and never use stale UiObject2.
            val roots = By.pkg(documentsUiRegex).desc("Show roots")
            val navigationDrawer = By.pkg(documentsUiRegex).desc("Open navigation drawer")
            val openedDrawer = when {
                device.hasObject(roots) -> { stableNativeTap(roots,"Show roots"); true }
                device.hasObject(navigationDrawer) -> { stableNativeTap(navigationDrawer,"Open navigation drawer"); true }
                else -> false
            }
            if (openedDrawer) {
                // Require one measured native actionable Downloads row rather
                // than guessing between a toolbar label and a folder name.
                stableNativeTap(By.pkg(documentsUiRegex).text("Downloads"),"Downloads root")
            } else assertNotNull("Downloads must already be the visible destination",
                device.findObject(By.pkg(documentsUiRegex).text("Downloads")))
            assertNotNull("System picker must retain exact unique filename",
                device.wait(Until.findObject(By.pkg(documentsUiRegex).text(fileName)), 5000))
            assertFalse("Destination did not preexist", exists())
            val saveSelector = By.pkg(documentsUiRegex).text(Pattern.compile("(?i)^save$"))
            saveTapped = true
            stableNativeTap(saveSelector,"Save")
            waitOs("native Save returned to normal browser", 15000) {
                device.currentPackageName == instrument.targetContext.packageName
            }
            waitOs("saved file and production cache cleanup", 15000) { exists() && stagedFiles().isEmpty() }
            val size = device.executeShellCommand("wc -c < '$path'").trim().toLong()
            val savedHash = device.executeShellCommand("sha256sum '$path'").trim().substringBefore(' ')
            assertEquals("Saved exact byte count", body.size.toLong(), size)
            assertEquals("Native SAF output equals actual staged HTTPS bytes", stagedHash, savedHash)
            assertTrue("Public fixture intact in the selected destination",
                device.executeShellCommand("cat '$path'").contains("Example Domain"))
            assertTrue("No staging file remains", stagedFiles().isEmpty())
            ui.waitUntil(8000) { main {
                ui.activity.integration.current === page && page.navigation.phase == NavigationPhase.Ready &&
                    page.address == fixture && !privateSession
            } }
            val evidence = JSONObject()
                .put("target", target).put("fixtureRequestOrigin", fixture)
                .put("trigger", "test invokes production Integration.download; no attachment detection claim")
                .put("consent", "native Allow tapped").put("destination", path)
                .put("savedBytes", size).put("stagedSha256", stagedHash).put("savedSha256", savedHash)
                .put("cacheCleanup", true)
            File(dir, "trusted-download-$fileName.json").writeText(evidence.toString(2))
            println("PARALLAX_TRUSTED_DOWNLOAD $evidence")
        } finally {
            // Only remove the exact test-created unique name, never wildcard or
            // reset shared storage. If Save was not tapped, do not delete anything.
            if (device.currentPackageName in documentsUi) device.pressBack()
            if (stagedObserved) waitOs("cache cleaned after native picker return/cancel",15000) { stagedFiles().isEmpty() }
            if (saveTapped && exists()) {
                device.executeShellCommand("rm -f '$path'")
                assertFalse("Test-created document cleanup", exists())
            }
        }
    }
}
