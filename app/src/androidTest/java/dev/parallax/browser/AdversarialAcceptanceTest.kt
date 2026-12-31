package dev.parallax.browser

import android.graphics.Bitmap
import android.graphics.Rect
import android.net.http.SslError
import android.os.Message
import android.os.SystemClock
import android.webkit.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.rules.TestName
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import org.junit.*
import org.junit.Assert.*
import java.io.File
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Deliberately adversarial, offline, synthetic acceptance checks. The runner must explicitly
 * authorize a reserved disposable emulator and prove that it is disconnected before startup.
 * Never run these as a normal on-device user test. No capture from PrivateActivity.
 */
class AdversarialAcceptanceTest {
    // Guard before ActivityScenarioRule launches the app, not just in @Before.
    @get:Rule(order = 0) val syntheticOnly = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                Assume.assumeTrue("Explicit synthetic QA runner required",
                    InstrumentationRegistry.getArguments().getString("parallaxCloudQA") == "true")
                base.evaluate()
            }
        }
    }
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 2) val testName = TestName()
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrument)
    private val host = "qa.parallax.test"
    private val base = "https://$host"
    private val failHttp = AtomicBoolean(true)
    private val navigationTrace = java.util.concurrent.CopyOnWriteArrayList<String>()
    private fun trace(event: String, page: Page) {
        // Synthetic fixture URLs only. Callback ordering is evidence, not a
        // substitute for an actual UI assertion or a real network response.
        if (navigationTrace.size < 120)
            navigationTrace.add("$event phase=${page.navigation.phase} status=${page.navigation.httpStatus}")
    }
    private val token = UUID.randomUUID().toString()
    private val connectedTest = InstrumentationRegistry.getArguments().getString("parallaxCloudQA") == "true"

    @Before fun prepare() {
        Assume.assumeTrue("Use scripts/cloud-acceptance.py on an explicitly authorized, offline test emulator", connectedTest)
        assertFalse("Normal instrumentation must not start in the private process", privateSession)
        await("normal page restore") { main { ui.activity.integration.current != null } }
        main { ui.activity.integration.current!!.library.set("Local suggestions", "Off") }
        await("disable local suggestions during adversarial fixtures") { main {
            ui.activity.integration.current!!.library.prefs.value["Local suggestions"] == "Off"
        } }
        device.executeShellCommand("dumpsys gfxinfo ${instrument.targetContext.packageName} reset")
    }

    // Collect while the target is still alive. AndroidJUnitRunner may terminate it
    // on finishing, so post-instrumentation host gfxinfo is only a fallback.
    @After fun captureMetricsWhileAlive() {
        if (!connectedTest || privateSession) return
        val directory = evidenceDirectory()
        val pkg = instrument.targetContext.packageName
        val method = testName.methodName.orEmpty().lowercase()
        if (!method.matches(Regex("[a-z0-9]+"))) return
        val commands = mapOf(
            "gfxinfo" to "dumpsys gfxinfo $pkg framestats",
            "memory" to "dumpsys meminfo $pkg",
            "renderer" to "ps -A -o PID,PPID,NAME"
        )
        commands.forEach { (kind, command) ->
            runCatching { device.executeShellCommand(command) }.onSuccess { output ->
                File(directory, "$token-$method-$kind.txt").writeText(output)
            }.onFailure {
                println("PARALLAX_QA_METRIC_UNAVAILABLE $method $kind")
            }
        }
    }

    private fun evidenceDirectory(): File {
        val directory = File(instrument.targetContext.filesDir, "qa-evidence")
        check(directory.isDirectory || directory.mkdirs())
        return directory
    }

    private fun <T> main(block: () -> T): T {
        val result = java.util.concurrent.atomic.AtomicReference<Result<T>>()
        instrument.runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }

    private fun await(label: String, timeout: Long = 12000, predicate: () -> Boolean) {
        // Advance the Compose test clock/idling, unlike a raw wall-clock sleep.
        // The same bounded timeout and exact predicate remain mandatory.
        try {
            ui.waitUntil(timeout) { predicate() }
        } catch (error: ComposeTimeoutException) {
            throw AssertionError("Timed out: $label", error)
        }
    }

    private fun asset(path: String) = instrument.context.assets.open("qa/$path").use { it.readBytes() }

    private fun response(code: Int, reason: String, type: String, bytes: ByteArray) =
        WebResourceResponse(type, "UTF-8", code, reason,
            mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff"),
            bytes.inputStream())

    private fun attachFixture(page: Page) {
        val html = asset("fixture.html")
        val error = asset("error.html")
        main {
            val web = page.web
            val original = web.webViewClient
            // Keep production behavior, including block rules, committed navigation epochs,
            // security callbacks, error states and history. Never call original intercept
            // for a network fetch; it only returns a local blocking response or null.
            web.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(v: WebView, req: WebResourceRequest): WebResourceResponse {
                    original.shouldInterceptRequest(v, req)?.let { return it }
                    if (req.url.scheme != "https" || req.url.host != host ||
                        req.url.userInfo != null || req.url.port !in listOf(-1, 443)) {
                        return response(403, "Fixture Scope Only", "text/plain", byteArrayOf())
                    }
                    val path = req.url.path.orEmpty()
                    return when {
                        path == "/page/error" && failHttp.get() ->
                            response(503, "Synthetic Unavailable", "text/html", error)
                        path == "/missing-image" || path == "/favicon.ico" ->
                            response(404, "Synthetic Missing", "text/plain", byteArrayOf())
                        path.startsWith("/page/") && path.substringAfterLast('/') in setOf(
                            "short", "long", "fixed", "growth", "form", "spa", "spa-detail",
                            "redirect", "destination", "subresource", "storage", "error"
                        ) -> response(200, "OK", "text/html", html)
                        else -> response(404, "Unknown Fixture", "text/plain", byteArrayOf())
                    }
                }

                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) =
                    original.shouldOverrideUrlLoading(v, r)
                @Suppress("DEPRECATION")
                override fun shouldOverrideUrlLoading(v: WebView, u: String?) =
                    original.shouldOverrideUrlLoading(v, u)
                override fun onPageStarted(v: WebView, u: String?, icon: Bitmap?) {
                    original.onPageStarted(v, u, icon)
                    trace("start $u", page)
                }
                override fun onPageCommitVisible(v: WebView, u: String?) {
                    original.onPageCommitVisible(v, u)
                    trace("commit $u", page)
                }
                override fun onPageFinished(v: WebView, u: String?) {
                    original.onPageFinished(v, u)
                    trace("finish $u", page)
                }
                override fun doUpdateVisitedHistory(v: WebView, u: String?, reload: Boolean) =
                    original.doUpdateVisitedHistory(v, u, reload)
                override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) =
                    original.onReceivedError(v, r, e)
                @Suppress("DEPRECATION")
                override fun onReceivedError(v: WebView, code: Int, desc: String?, failingUrl: String?) =
                    original.onReceivedError(v, code, desc, failingUrl)
                override fun onReceivedHttpError(v: WebView, r: WebResourceRequest, e: WebResourceResponse) {
                    original.onReceivedHttpError(v, r, e)
                    trace("http ${e.statusCode} main=${r.isForMainFrame} ${r.url}", page)
                }
                override fun onReceivedSslError(v: WebView, h: SslErrorHandler, e: SslError) =
                    original.onReceivedSslError(v, h, e)
                override fun onReceivedHttpAuthRequest(v: WebView, h: HttpAuthHandler, host: String, realm: String) =
                    original.onReceivedHttpAuthRequest(v, h, host, realm)
                override fun onReceivedClientCertRequest(v: WebView, r: ClientCertRequest) =
                    original.onReceivedClientCertRequest(v, r)
                override fun onSafeBrowsingHit(v: WebView, r: WebResourceRequest, threat: Int, callback: SafeBrowsingResponse) =
                    original.onSafeBrowsingHit(v, r, threat, callback)
                override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail) =
                    original.onRenderProcessGone(v, detail)
                override fun onLoadResource(v: WebView, url: String?) = original.onLoadResource(v, url)
                override fun onFormResubmission(v: WebView, dontResend: Message, resend: Message) =
                    original.onFormResubmission(v, dontResend, resend)
                override fun onScaleChanged(v: WebView, old: Float, new: Float) =
                    original.onScaleChanged(v, old, new)
            }
        }
    }

    private fun page(): Page = main { requireNotNull(ui.activity.integration.current) }
    private fun url(name: String, query: String = "") = "$base/page/$name" + if (query.isEmpty()) "" else "?$query"
    private fun open(name: String, query: String = "", expectedReady: Boolean = true): Page {
        val page = page()
        // Every test method attaches once; consecutive navigations retain the same live view.
        if (attached !== main { page.live } || attached == null) {
            attachFixture(page)
            attached = main { page.live }
        }
        main { page.open(url(name, query)) }
        if (expectedReady) ready(page, url(name, query), "QA $name")
        return page
    }
    private var attached: WebView? = null

    private fun ready(page: Page, expectedUrl: String, expectedTitle: String) {
        await("actual committed and attached page $expectedUrl") {
            main { page.navigation.phase == NavigationPhase.Ready && page.address == expectedUrl &&
                page.title == expectedTitle && page.progress == 100 &&
                page.live?.isAttachedToWindow == true && page.live?.isShown == true }
        }
        visual(page)
        assertEquals("complete", JSONArray(js(page, "[document.readyState]")).getString(0))
    }

    private fun js(page: Page, source: String): String {
        val q = ArrayBlockingQueue<String>(1)
        main { requireNotNull(page.live).evaluateJavascript(source) { q.offer(it ?: "null") } }
        return requireNotNull(q.poll(5, TimeUnit.SECONDS)) { "Renderer did not answer fixture JS" }
    }

    private fun visual(page: Page) {
        await("live normal fixture attached for real visual state") { main {
            page.live?.isAttachedToWindow == true && page.live?.isShown == true
        } }
        val done = CountDownLatch(1)
        main {
            requireNotNull(page.live).postVisualStateCallback(SystemClock.elapsedRealtime(),
                object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) { done.countDown() }
                })
        }
        // Advancing the Compose test clock is essential when AndroidView is
        // just reattached after an actual fresh renderer. Callback still mandatory.
        await("WebView painted requested fixture", 9000) { done.count == 0L }
    }

    private fun physicalTap(page: Page, id: String) {
        visual(page)
        val result = JSONArray(js(page, """(() => {
          const e = document.getElementById('$id'); const r = e.getBoundingClientRect();
          const x = (r.left+r.right)/2, y = (r.top+r.bottom)/2;
          return [x,y,innerWidth,innerHeight,document.elementFromPoint(x,y)?.id||''];
        })()"""))
        assertEquals("Target not hit-testable: $result", id, result.getString(4))
        val (x, y) = main {
            val web = requireNotNull(page.live)
            val location = IntArray(2); web.getLocationOnScreen(location)
            val bounds = Rect(); assertTrue(web.getGlobalVisibleRect(bounds))
            val scale = web.width / result.getDouble(2)
            val targetX = location[0] + (result.getDouble(0) * scale).toInt()
            val targetY = location[1] + (result.getDouble(1) * scale).toInt()
            assertTrue("Tap for $id outside actual WebView: ($targetX,$targetY) / $bounds", bounds.contains(targetX, targetY))
            targetX to targetY
        }
        assertTrue("Physical tap failed for $id", device.click(x, y))
    }

    private fun scrollToEnd(page: Page) {
        fun geometry() = JSONArray(js(page, "[document.scrollingElement.scrollHeight, innerHeight, scrollY]"))
        fun remaining(g: JSONArray) = g.getDouble(0) - g.getDouble(1) - g.getDouble(2)
        // User-driven scrolling may continue after a reverse gesture or when
        // the toolbar/short-page reservation changes the viewport. A single
        // programmatic scrollTo can fight that animation. Reach the actual end
        // using bounded physical swipes, waiting for stable real DOM geometry.
        // Never loosen the <=3 CSS px end threshold or the later trusted tap.
        var g = geometry()
        repeat(12) {
            if (remaining(g) in -3.0..3.0 && main { page.atDocumentEnd }) {
                visual(page)
                return
            }
            physicalScroll(page, up = true)
            var stable = 0
            val deadline = SystemClock.elapsedRealtime() + 2500
            do {
                ui.waitForIdle()
                SystemClock.sleep(100)
                val next = geometry()
                stable = if ((0..2).all { kotlin.math.abs(next.getDouble(it) - g.getDouble(it)) <= .75 }) stable + 1 else 0
                g = next
                if (remaining(g) in -3.0..3.0 && main { page.atDocumentEnd }) {
                    visual(page)
                    return
                }
            } while(stable < 2 && SystemClock.elapsedRealtime() < deadline)
        }
        throw AssertionError("After 12 actual upward swipes: end geometry=$g residual=${remaining(g)}, appAtEnd=${main { page.atDocumentEnd }}")
    }

    private fun physicalScroll(page: Page, up: Boolean) {
        val bounds = main {
            Rect().also { assertTrue(requireNotNull(page.live).getGlobalVisibleRect(it)) }
        }
        val x = bounds.centerX()
        val start = bounds.top + (bounds.height() * if (up) 0.77 else 0.30).toInt()
        val end = bounds.top + (bounds.height() * if (up) 0.26 else 0.74).toInt()
        assertTrue(device.swipe(x, start, x, end, 24))
    }

    private fun state(page: Page, expected: String) = await("fixture state = $expected") {
        JSONArray(js(page, "[window.qa?.state]")).optString(0) == expected
    }

    private fun capture(name: String) {
        require(name.matches(Regex("[a-z0-9-]+")))
        assertTrue("Refusing any private / external screenshot", nativeBrowserActivityMatches(frontActivity(), "MainActivity"))
        // Compose semantics can become available one frame before Android's
        // SurfaceFlinger screenshot. Wait for idle and a real presented frame;
        // callers assert the target semantic before capturing.
        ui.waitForIdle()
        instrument.waitForIdleSync()
        SystemClock.sleep(180)
        val directory = evidenceDirectory()
        val bmp = requireNotNull(instrument.uiAutomation.takeScreenshot()) { "Screenshot unavailable" }
        try {
            File(directory, "$token-$name.png").outputStream().use { output ->
                assertTrue(bmp.compress(Bitmap.CompressFormat.PNG, 100, output))
            }
        } finally { bmp.recycle() }
        val metadata = main {
            val cfg = ui.activity.resources.configuration
            val metrics = ui.activity.resources.displayMetrics
            JSONObject().apply {
                put("screenWidthDp", cfg.screenWidthDp)
                put("screenHeightDp", cfg.screenHeightDp)
                put("orientation", cfg.orientation)
                put("fontScale", cfg.fontScale)
                put("uiMode", cfg.uiMode)
                put("densityDpi", metrics.densityDpi)
                put("displayWidthPx", device.displayWidth)
                put("displayHeightPx", device.displayHeight)
                put("normalActivityOnly", true)
            }
        }
        File(directory, "$token-$name.json").writeText(metadata.toString())
        println("PARALLAX_QA_SCREENSHOT $token-$name.png")
    }

    private fun frontActivity(): String = device.executeShellCommand("dumpsys activity activities")
        .lineSequence().firstOrNull {
            ("topResumedActivity" in it || "mResumedActivity" in it) && "ActivityRecord" in it
        }?.trim().orEmpty()

    @Test fun finalLinksAndCompactRestore() {
        capture(if (main { ui.activity.integration.current?.address.isNullOrEmpty() }) "home" else "initial-restored-state")
        for ((kind, theme) in listOf("short" to "light", "long" to "dark", "fixed" to "mixed", "growth" to "light")) {
            val p = open(kind, "theme=$theme")
            capture("$kind-expanded")
            if (kind == "short") {
                physicalTap(p, "top-edge")
                state(p, "top-edge-tapped")
                assertTrue("First-row action must receive actual trusted touch",
                    JSONArray(js(p, "[window.qa.topTrusted]")).getBoolean(0))
            }
            if (kind == "growth") {
                assertFalse("Growth fixture must start short", main { p.web.canScrollVertically(1) })
                physicalTap(p, "grow")
                state(p, "grown")
                await("dynamic height growth") { main { p.web.canScrollVertically(1) } }
            }
            if (kind in listOf("long", "growth")) {
                physicalScroll(p, up = true)
                await("compact chrome after real swipe") {
                    main { p.compact && p.web.scrollY > 0 && p.web.canScrollVertically(1) }
                }
                ui.onNodeWithTag("browser-address").assertDoesNotExist()
                ui.onNodeWithContentDescription("Page actions").assertDoesNotExist()
                ui.waitUntil(3000) {
                    ui.onAllNodesWithTag("browser-restore-chrome").fetchSemanticsNodes().isNotEmpty()
                }
                val restore = ui.onNodeWithTag("browser-restore-chrome").assertIsDisplayed()
                    .assertHasClickAction().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
                capture("$kind-compact")
                restore.performTouchInput { click(center) }
                ui.onNodeWithTag("browser-address").assertIsDisplayed()
                // Reverse an actual gesture too; user need not know the compact-control location.
                physicalScroll(p, up = true)
                physicalScroll(p, up = false)
                await("reverse-scroll restores normal chrome") { !main { p.compact } }
            }
            if (main { p.web.canScrollVertically(1) }) scrollToEnd(p)
            capture("$kind-end-before-tap")
            physicalTap(p, "last")
            state(p, "final-link-tapped")
            val pointer = JSONArray(js(p, "[window.qa.lastPointer, window.qa.lastTrusted, window.qa.taps]"))
            assertEquals("last", pointer.getString(0))
            assertTrue("Fixture click must originate from user touch, not JS", pointer.getBoolean(1))
            assertEquals(1, pointer.getInt(2))
            main { p.web.scrollTo(0, 0) }
            ui.onNodeWithTag("browser-address").assertIsDisplayed()
        }
    }

    @Test fun errorSubresourceRedirectSpaAndRecovery() {
        val p = open("subresource")
        state(p, "subresource-failed")
        physicalTap(p, "last")
        state(p, "final-link-tapped")
        open("redirect")
        physicalTap(p, "redirect")
        ready(p, url("destination", "source=client-redirect"), "QA destination")
        open("spa")
        physicalTap(p, "push")
        await("SPA address updates without a document load") { main { p.address == url("spa-detail") } }
        assertEquals("SPA detail", JSONArray(js(p, "[document.querySelector('#status').textContent]")).getString(0))
        device.pressBack()
        await("Android Back returns from SPA detail") { main { p.address == url("spa") } }
        val failureUrl = url("error", "run=$token")
        open("error", "run=$token", expectedReady = false)
        try {
            // Advance the Compose clock before waiting for the physical UI.
            // This also distinguishes an unreported intercepted HTTP error from
            // a failure state that was not yet painted during a raw wait.
            await("main-frame 503 reported by WebView") { main {
                p.navigation.phase == NavigationPhase.Failed &&
                    p.navigation.failure == NavigationFailure.Http && p.navigation.httpStatus == 503
            } }
        } catch (error: AssertionError) {
            throw AssertionError("503 callback trace: ${navigationTrace.joinToString(" | ")}", error)
        }
        ui.onNodeWithText("Retry").assertIsDisplayed().assertHasClickAction()
        val retry = requireNotNull(device.wait(Until.findObject(By.text("Retry")), 10000)) {
            "503 main-frame response did not reveal actionable error recovery"
        }
        capture("http-503-recovery")
        val links = runBlocking { p.library.dao.links().first() }
        assertFalse("Main-frame 503 masqueraded as a successful visit",
            links.any { it.kind == HISTORY_KIND && it.url == failureUrl })
        failHttp.set(false)
        retry.click()
        ready(p, failureUrl, "QA error")
        await("successful retry recorded in history") {
            runBlocking { p.library.dao.links().first().any { it.kind == HISTORY_KIND && it.url == failureUrl } }
        }
        // A failed reload of the same committed URL must not overwrite the last
        // successfully observed page title or its successful history record.
        val previous = runBlocking {
            p.library.dao.links().first().first { it.kind == HISTORY_KIND && it.url == failureUrl }
        }
        val previousTitle = main { p.title }
        failHttp.set(true)
        main { p.reload() }
        await("reload legitimately fails with original main-frame HTTP status") { main {
            p.navigation.phase == NavigationPhase.Failed &&
                p.navigation.failure == NavigationFailure.Http && p.navigation.httpStatus == 503
        } }
        ui.onNodeWithText("Retry").assertIsDisplayed()
        requireNotNull(device.wait(Until.findObject(By.text("Retry")), 10000)) {
            "Failed reload did not show explicit recovery"
        }
        assertEquals("Failed reload must retain the last valid title", previousTitle, main { p.title })
        assertEquals("Failed reload must not rewrite successful history", previous, runBlocking {
            p.library.dao.links().first().first { it.kind == HISTORY_KIND && it.url == failureUrl }
        })
    }

    @Test fun rapidExplicitNavigationSupersedesLateRestore() {
        val page = page()
        attachFixture(page)
        attached = main { page.live }
        val old = "https://late-restore.parallax.test/old-$token"
        val fresh = url("short", "new=$token")
        main {
            page.open(old)
            page.open(fresh)
            val pending = page.navigation
            val priorSite = page.site
            val priorTitle = page.title
            assertEquals(NavigationPhase.Loading,pending.phase)
            assertFalse("Newest explicit target is pending its own start",pending.started)
            assertEquals(fresh,pending.url)
            // Reproduce the precise late main-frame callback observed in an
            // earlier real restore-vs-open runtime race. The new load itself
            // then commits through the actual fixture WebView; this callback
            // injection is explicitly labelled, not claimed network traffic.
            println("PARALLAX_QA_INJECTED_LATE_START $old while awaiting $fresh")
            val view = requireNotNull(page.live)
            view.webViewClient.onPageStarted(view,old,null)
            assertEquals("Superseded callback cannot replace explicit URL",pending,page.navigation)
            assertEquals(priorSite,page.site)
            assertEquals(priorTitle,page.title)
        }
        ready(page,fresh,"QA short")
        assertEquals("Ready",JSONArray(js(page,"[document.querySelector('#status').textContent]")).getString(0))
        ui.waitForIdle()
        SystemClock.sleep(250)
        assertEquals(fresh,main { page.address })
        await("only new valid visit recorded") { runBlocking {
            page.library.dao.links().first().any { it.kind == HISTORY_KIND && it.url == fresh }
        } }
        assertFalse("Late superseded load must not create false History",runBlocking {
            page.library.dao.links().first().any { it.kind == HISTORY_KIND && it.url == old }
        })
    }

    @Test fun actualImeRotationAndForm() {
        val p = open("form")
        physicalTap(p, "entry")
        await("native IME visible on web input") { main {
            ViewCompat.getRootWindowInsets(ui.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        } }
        device.executeShellCommand("input text ParallaxSynthetic42")
        await("typed synthetic form value") {
            JSONArray(js(p, "[document.querySelector('#entry').value]")).getString(0) == "ParallaxSynthetic42"
        }
        capture("form-ime")
        device.pressBack()
        await("web IME closed") { main {
            ViewCompat.getRootWindowInsets(ui.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) != true
        } }
        physicalTap(p, "save")
        state(p, "form:ParallaxSynthetic42")

        val address = ui.onNodeWithTag("browser-address").assertIsDisplayed()
        address.performTouchInput { click(center) }
        val editor = ui.onNodeWithContentDescription("Search or enter address").assertIsFocused()
        editor.performTextReplacement("https://qa.parallax.test/page/short")
        await("native IME visible on address editor") { main {
            ViewCompat.getRootWindowInsets(ui.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        } }
        capture("address-ime-portrait")
        try {
            device.setOrientationLeft()
            await("landscape configuration") { main {
                ui.activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            } }
            editor.assertIsDisplayed().assertIsFocused().assertTextContains("qa.parallax.test/page/short", substring = true)
            capture("address-ime-landscape")
            ui.onNodeWithContentDescription("Cancel editing").assertDoesNotExist()
            ui.onNodeWithContentDescription("Clear address").assertDoesNotExist()
            device.pressBack()
            await("address composer dismissed without navigation") {
                ui.onAllNodesWithTag("address-composer").fetchSemanticsNodes().isEmpty()
            }
            assertEquals("Canceled editor must not navigate", url("form"), main { p.address })
        } finally {
            device.setOrientationNatural()
            device.unfreezeRotation()
        }
    }

    @Test fun permissionDenyAndSameOriginStaleRequest() {
        val p = open("form")
        physicalTap(p, "location")
        val cancel = requireNotNull(device.wait(Until.findObject(By.res("android", "button2")), 10000)) {
            "Expected site permission dialog, not silent grant/deny"
        }
        capture("site-permission-confirm")
        cancel.click()
        state(p, "denied:1")
        val result = ArrayBlockingQueue<Boolean>(1)
        // Trigger the real ChromeClient permission callback at a still-current document, then
        // navigate to a different path on the same origin before answering its native dialog.
        main { p.web.webChromeClient!!.onGeolocationPermissionsShowPrompt(base) { _, allow, _ -> result.offer(allow) } }
        assertTrue("Expected a second pending site permission confirmation",
            device.wait(Until.hasObject(By.res("android", "button1")), 5000))
        main { p.open(url("short", "epoch=$token")) }
        ready(p, url("short", "epoch=$token"), "QA short")
        // Correct implementation may proactively dismiss the stale dialog. If still visible,
        // tapping Allow is an adversarial action; it must not launch actual Android permission.
        device.findObject(By.res("android", "button1"))?.click()
        assertEquals("Same-origin navigation must invalidate the pending permission", false, result.poll(7, TimeUnit.SECONDS))
        assertFalse("Stale approval must not display a platform permission request",
            device.hasObject(By.pkg("com.android.permissioncontroller")))
    }

    @SdkSuppress(minSdkVersion = 28)
    @Test fun privateProcessIsolationAndReset() {
        val p = open("storage", "normal=$token")
        physicalTap(p, "seed")
        state(p, "stored")
        fun normalMarker() = JSONArray(js(p, "window.qa.storage()"))
        assertEquals("normal-only-marker", normalMarker().getString(0)); assertTrue(normalMarker().getBoolean(1))
        val pkg = instrument.targetContext.packageName
        fun profiles() = device.executeShellCommand("run-as $pkg ls -1 .").lineSequence()
            .filter { it.startsWith("app_webview_parallaxPrivate") }.toSet()
        val normalPid = android.os.Process.myPid().toString()
        val privateUrl = "$base/page/short?private=$token"
        val originalAddress = main { p.address }
        fun enterPrivate() {
            // UI flow, no plaintext credentials. The separate process will only see a reserved
            // unreachable .test URL under the runner's offline guard, never a real host.
            ui.onNodeWithContentDescription("New tab").performTouchInput { click(center) }
            ui.onNodeWithContentDescription("Switch to private browsing").performTouchInput { click(center) }
            await("private activity foreground") { nativeBrowserActivityMatches(frontActivity(), "PrivateActivity") }
            awaitNativeBlankEditor(device)
            submitNativeSyntheticAddress(device, privateUrl)
            assertTrue("Native private page rendered its actual origin",
                device.wait(Until.hasObject(By.descContains("Private address: qa.parallax.test")), 12000))
            await("separate private WebView profile") { profiles().isNotEmpty() }
            val privatePid = device.executeShellCommand("pidof $pkg:private").trim()
            assertTrue("Private process must be distinct from normal process",
                privatePid.isNotEmpty() && privatePid != normalPid)
            val windows = device.executeShellCommand("dumpsys window windows")
            val privateWindow = windows.split(Regex("(?m)^\\s*Window #"))
                .firstOrNull { it.lineSequence().first().contains(".PrivateActivity") }.orEmpty()
            assertTrue("Private window was not inspectable", privateWindow.isNotEmpty())
            val flags = Regex("fl=0x([0-9a-fA-F]+)").find(privateWindow)?.groupValues?.get(1)?.toLongOrNull(16)
            assertTrue("Private window is missing FLAG_SECURE",
                privateWindow.contains(Regex("\\bSECURE\\b")) || (flags != null && (flags and 0x2000L) != 0L))
            assertFalse("Private session must not expose normal settings",
                device.hasObject(By.text("Settings")))
        }
        fun endPrivate() {
            nativeChooseEndPrivate(device)
            await("back to normal activity") { nativeBrowserActivityMatches(frontActivity(), "MainActivity") }
            await("private process exited") { device.executeShellCommand("pidof $pkg:private").trim().isEmpty() }
            await("private profile directories cleaned") { profiles().isEmpty() }
        }
        try {
            await("cleanup before new session") { profiles().isEmpty() }
            enterPrivate()
            val first = profiles()
            endPrivate()
            assertEquals(originalAddress, main { p.address })
            assertEquals("normal-only-marker", normalMarker().getString(0))
            assertTrue(normalMarker().getBoolean(1))
            enterPrivate()
            assertTrue("New private session must use newly generated isolated storage", profiles().intersect(first).isEmpty())
            endPrivate()
            val links = runBlocking { p.library.dao.links().first() }
            val tabs = runBlocking { p.library.dao.tabs() }
            assertFalse("Private address persisted into normal library", links.any { it.url == privateUrl })
            assertFalse("Private address persisted into normal tabs", tabs.any { it.url == privateUrl })
        } finally {
            if (nativeBrowserActivityMatches(frontActivity(), "PrivateActivity")) {
                runCatching { endPrivate() }
            }
        }
    }

    @Test fun realRoomHistoryClearUndoRevisitRace() {
        val library = page().library
        val address = "$base/page/short?history-race=$token"
        val sentinelUrl = "$base/page/short?history-fence=$token"
        val now = System.currentTimeMillis()
        val older = Link(HISTORY_KIND, address, "QA older visit", now - 1000)
        val newer = Link(HISTORY_KIND, address, "QA newer visit", now)
        val bookmark = Link("Bookmarks", address, "QA protected bookmark", now)
        fun rows() = runBlocking { library.dao.links().first() }
        fun visit(expected: Link) = await("Room row: ${expected.title}") { expected in rows() }

        main {
            library.save(bookmark)
            library.recordVisit(older, library.historyToken())
        }
        visit(bookmark)
        visit(older)
        val ticket = main { requireNotNull(library.removeHistory(older)) }
        assertTrue("Original exact history row was not deleted", runBlocking { ticket.deleted.await() })
        await("old visit absent") { older !in rows() }
        main {
            library.recordVisit(newer, library.historyToken())
            library.undoHistory(ticket)
        }
        visit(newer)
        // A stale UI item referring to the old visit cannot delete the newer same-URL row.
        val staleDelete = main { requireNotNull(library.removeHistory(older)) }
        assertFalse("Stale delete removed the newer visit", runBlocking { staleDelete.deleted.await() })
        assertTrue("Undo/revisit must retain the newer time/title", newer in rows())
        assertFalse("Undo overwrote a newer same-URL visit", older in rows())

        // Clear acts as a generation fence. Enqueue the old ticket and old visit,
        // followed by a valid new-generation sentinel to prove Room processed them.
        val epoch = main { library.historyToken() }
        val newTicket = main { requireNotNull(library.removeHistory(newer)) }
        assertTrue(runBlocking { newTicket.deleted.await() })
        val sentinel = Link(HISTORY_KIND, sentinelUrl, "QA post-clear sentinel", now + 1)
        main {
            library.clearHistory()
            library.undoHistory(newTicket)
            library.recordVisit(older, epoch)
            library.recordVisit(sentinel, library.historyToken())
        }
        visit(sentinel)
        val after = rows()
        assertTrue("History clear must preserve the bookmark for the same URL", bookmark in after)
        assertFalse("Stale completion or Undo resurrected a cleared visit",
            after.any { it.kind == HISTORY_KIND && it.url == address })
    }

    @Test fun clearSiteDataStopsLiveTabsAndPreservesLibrary() {
        val first = open("storage", "clear=$token&tab=first")
        physicalTap(first, "seed")
        state(first, "stored")
        val firstView = main { requireNotNull(first.live) }
        val firstAddress = main { first.address }
        val library = first.library
        val bookmark = Link("Bookmarks", firstAddress, "Protected synthetic bookmark")
        main { library.save(bookmark) }
        await("fixture bookmark and successful history persisted") {
            runBlocking { library.dao.links().first().let { rows ->
                bookmark in rows && rows.any { it.kind == HISTORY_KIND && it.url == firstAddress }
            } }
        }
        // This active document would repopulate cookies/localStorage while
        // clearing if it were left running. Its timer is entirely synthetic.
        js(first, """(() => {
            const write=()=>{localStorage.setItem('parallax_repopulate','marker');
            document.cookie='parallax_repopulate=marker; Path=/; Secure; SameSite=Lax'};
            write(); window.qa.timer=setInterval(write,100); return true;
        })()""")
        ui.onNodeWithContentDescription("New tab").assertIsDisplayed().performTouchInput { click(center) }
        ui.onNodeWithText("Open blank tab").assertIsDisplayed().performTouchInput { click(center) }
        await("a distinct normal tab") { main { ui.activity.integration.current !== first } }
        val second = open("storage", "clear=$token&tab=second")
        val secondView = main { requireNotNull(second.live) }
        val secondAddress = main { second.address }
        assertNotSame(firstView, secondView)
        assertSame("First regular tab remains live before clear", firstView, main { first.live })
        physicalTap(second, "seed")
        state(second, "stored")
        js(second, """(() => {
            const write=()=>{localStorage.setItem('parallax_repopulate','marker');
            document.cookie='parallax_repopulate=marker; Path=/; Secure; SameSite=Lax'};
            write(); window.qa.timer=setInterval(write,100); return true;
        })()""")
        val marked = JSONArray(js(second, "window.qa.storage()"))
        assertEquals("normal-only-marker", marked.getString(0))
        assertTrue(marked.getBoolean(1))
        await("both synthetic successful visits") { runBlocking {
            library.dao.links().first().count { it.kind == HISTORY_KIND && it.url in setOf(firstAddress,secondAddress) } == 2
        } }
        val before = runBlocking { library.dao.links().first().filter {
            it == bookmark || (it.kind == HISTORY_KIND && it.url in setOf(firstAddress,secondAddress))
        }.toSet() }

        fun settingsClear() {
            ui.onNodeWithContentDescription("Page actions").assertIsDisplayed().performTouchInput { click(center) }
            chooseExpandedAction(ui, "Settings")
            await("settings visibly open") {
                runCatching { ui.onNodeWithTag("parallax-settings").assertIsDisplayed(); true }.getOrDefault(false)
            }
            ui.onNodeWithTag("parallax-settings").performScrollToNode(hasText("Clear cookies and site storage"))
            ui.onNodeWithText("Clear cookies and site storage").assertIsDisplayed().performTouchInput { click(center) }
            ui.onNodeWithText("Clear site data?").assertIsDisplayed()
        }
        settingsClear()
        ui.onNodeWithText("Cancel").assertIsDisplayed().performTouchInput { click(center) }
        assertSame("Cancel leaves first live tab intact", firstView, main { first.live })
        assertSame("Cancel leaves current page intact", secondView, main { second.live })
        ui.onNodeWithContentDescription("Back").assertIsDisplayed().performTouchInput { click(center) }
        await("same current page after cancel") { main { ui.activity.integration.current === second && second.live === secondView } }
        assertEquals("normal-only-marker", JSONArray(js(second, "window.qa.storage()")).getString(0))

        settingsClear()
        ui.onNodeWithText("Clear site data now").assertIsDisplayed().performTouchInput { click(center) }
        await("provider deletion acknowledged", 26000) {
            val value = library.siteDataStatus.value
            !value.running && value.message != null
        }
        val modern = main { androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DELETE_BROWSING_DATA) }
        val status = requireNotNull(library.siteDataStatus.value.message)
        if (modern) assertTrue(status, status.startsWith("Site data cleared."))
        else assertTrue("Legacy storage must state the provider limit: $status",
            status.startsWith("Cookies cleared; site storage deletion requested.") &&
                status.contains("Update Android System WebView"))
        assertNull("Inactive live document must be released", main { first.live })
        assertNull("Current live document must be released", main { second.live })
        assertEquals("Site data deletion is not history/bookmark deletion", before, runBlocking {
            library.dao.links().first().filter {
                it == bookmark || (it.kind == HISTORY_KIND && it.url in setOf(firstAddress,secondAddress))
            }.toSet()
        })
        await("cookie jar cleared") { main {
            android.webkit.CookieManager.getInstance().getCookie(base).orEmpty().let {
                !it.contains("parallax_qa=") && !it.contains("parallax_repopulate=")
            }
        } }
        println("PARALLAX_SITE_DATA providerFullDeletion=$modern observedStatus=$status")

        // Return to the same tab metadata, but require a newly created renderer;
        // attach the offline fixture to the fresh view and open it again.
        ui.onNodeWithContentDescription("Back").assertIsDisplayed().performTouchInput { click(center) }
        await("fresh current WebView after clearing") { main {
            ui.activity.integration.current === second && second.live != null && second.live !== secondView
        } }
        attached = null
        // The automatic restored URL may fail offline before the test can
        // attach its fixture interceptor. Open a distinct fresh document at the
        // same origin, retaining the same selected tab and fresh WebView, so
        // an old same-URL DNS callback cannot masquerade as fixture readiness.
        open("storage", "clear=$token&tab=second&fresh=true")
        assertSame(second, page())
        await("fresh document cannot see old cookie or localStorage") {
            val values = JSONArray(js(second,
                "[localStorage.getItem('parallax_qa'),document.cookie.includes('parallax_qa='),"+
                    "localStorage.getItem('parallax_repopulate'),document.cookie.includes('parallax_repopulate=')]"))
            values.isNull(0) && !values.getBoolean(1) && values.isNull(2) && !values.getBoolean(3)
        }
        assertNull("Background old page cannot repopulate after deletion", main { first.live })
    }

    @Test fun actionBoundsAndRepeatableMotionWorkload() {
        val p = open("long", "theme=mixed")
        val nodes = listOf(
            ui.onNodeWithTag("browser-address"),
            ui.onNodeWithContentDescription("New tab"),
            ui.onNodeWithContentDescription("Page actions"),
            ui.onNodeWithTag("browser-tabs")
        )
        val bounds = nodes.map {
            it.assertIsDisplayed().assertHasClickAction().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            it.fetchSemanticsNode().boundsInRoot
        }
        for (i in bounds.indices) for (j in i+1 until bounds.size) {
            val a = bounds[i]; val b = bounds[j]
            assertFalse("Overlapping browser hit targets $i and $j: $a / $b",
                a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom)
        }
        capture("browse-expanded-bounds")
        // This is a deterministic workload, not a measured frame-rate claim. The host records
        // framestats, renderer/memory and timings on the same runtime for baseline/candidate.
        val began = SystemClock.elapsedRealtime()
        repeat(5) { physicalScroll(p, up = true); physicalScroll(p, up = false) }
        main { p.web.scrollTo(0, 0) }
        repeat(10) { i ->
            ui.onNodeWithTag("browser-address").assertIsDisplayed().performTouchInput { click(center) }
            ui.onNodeWithContentDescription("Search or enter address")
                .assertIsFocused().performTextReplacement("synthetic edit $i")
            ui.onNodeWithContentDescription("Cancel editing").assertDoesNotExist()
            device.pressBack()
            await("dismiss repeated draft") { ui.onAllNodesWithTag("address-composer").fetchSemanticsNodes().isEmpty() }
            ui.onNodeWithTag("browser-address").assertIsDisplayed()
        }
        ui.onNodeWithContentDescription("Page actions").performTouchInput { click(center) }
        ui.onNodeWithTag("page-actions-compact").assertIsDisplayed()
        capture("page-menu")
        expandRevisionMenu(ui)
        capture("page-menu-expanded")
        revealExpandedAction(ui, "Tabs").assertIsDisplayed()
        revealExpandedAction(ui, "History").assertIsDisplayed()
        revealExpandedAction(ui, "Settings").assertIsDisplayed()
        revealExpandedAction(ui, "Tabs").performTouchInput { click(center) }
        ui.onNodeWithText("Done").assertIsDisplayed()
        capture("tab-overview")
        ui.onNodeWithText("Done").assertIsDisplayed().performTouchInput { click(center) }
        assertEquals(url("long", "theme=mixed"), main { p.address })
        println("PARALLAX_QA_WORKLOAD elapsed_ms=" + (SystemClock.elapsedRealtime() - began))
    }
}
