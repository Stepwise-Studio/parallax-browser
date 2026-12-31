package dev.parallax.browser

import android.webkit.*
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.junit.*
import org.junit.Assert.*

/**
 * Test-only local HTTPS responder. Only the requested reserved fixture origin may
 * produce HTML. Preserve every production navigation, security, filtering and
 * renderer callback. Unrecognized requests fail locally rather than reaching
 * any external server; inline data URLs (synthetic video) remain local.
 */
internal class FixtureClient(
    val production: WebViewClient,
    private val fixtureHost: String,
    private val html: String,
    private val finished: ((String?) -> Unit)? = null
) : WebViewClient() {
    override fun shouldInterceptRequest(v: WebView, req: WebResourceRequest): WebResourceResponse? {
        production.shouldInterceptRequest(v, req)?.let { return it }
        if (req.url.scheme == "data") return null
        if (req.url.scheme == "https" && req.url.host == fixtureHost &&
            req.url.userInfo == null && req.url.port in listOf(-1, 443) && req.isForMainFrame) {
            return WebResourceResponse("text/html", "utf-8", 200, "OK",
                mapOf("Cache-Control" to "no-store"), html.byteInputStream())
        }
        return WebResourceResponse("text/plain", "utf-8", 404, "Synthetic Missing",
            mapOf("Cache-Control" to "no-store"), byteArrayOf().inputStream())
    }
    override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) =
        production.shouldOverrideUrlLoading(v, r)
    @Suppress("DEPRECATION")
    override fun shouldOverrideUrlLoading(v: WebView, u: String?) =
        production.shouldOverrideUrlLoading(v, u)
    override fun onPageStarted(v: WebView, u: String?, icon: android.graphics.Bitmap?) =
        production.onPageStarted(v, u, icon)
    override fun onPageCommitVisible(v: WebView, u: String?) = production.onPageCommitVisible(v, u)
    override fun onPageFinished(v: WebView, u: String?) {
        production.onPageFinished(v, u)
        finished?.invoke(u)
    }
    override fun doUpdateVisitedHistory(v: WebView, u: String?, reload: Boolean) =
        production.doUpdateVisitedHistory(v, u, reload)
    override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) =
        production.onReceivedError(v, r, e)
    @Suppress("DEPRECATION")
    override fun onReceivedError(v: WebView, code: Int, desc: String?, failedUrl: String?) =
        production.onReceivedError(v, code, desc, failedUrl)
    override fun onReceivedHttpError(v: WebView, r: WebResourceRequest, e: WebResourceResponse) =
        production.onReceivedHttpError(v, r, e)
    override fun onReceivedSslError(v: WebView, h: SslErrorHandler, e: android.net.http.SslError) =
        production.onReceivedSslError(v, h, e)
    override fun onReceivedHttpAuthRequest(v: WebView, h: HttpAuthHandler, host: String, realm: String) =
        production.onReceivedHttpAuthRequest(v, h, host, realm)
    override fun onReceivedClientCertRequest(v: WebView, r: ClientCertRequest) =
        production.onReceivedClientCertRequest(v, r)
    override fun onSafeBrowsingHit(v: WebView, r: WebResourceRequest, threat: Int, cb: SafeBrowsingResponse) =
        production.onSafeBrowsingHit(v, r, threat, cb)
    override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail) =
        production.onRenderProcessGone(v, detail)
    override fun onLoadResource(v: WebView, u: String?) = production.onLoadResource(v, u)
    override fun onFormResubmission(v: WebView, dont: android.os.Message, resend: android.os.Message) =
        production.onFormResubmission(v, dont, resend)
    override fun onScaleChanged(v: WebView, old: Float, new: Float) =
        production.onScaleChanged(v, old, new)
}

/** Invoke on the UI thread. Never stack multiple responders on the same live view. */
internal fun installFixture(web: WebView, host: String, html: String, finished: ((String?) -> Unit)? = null) {
    require(host.endsWith(".test"))
    val current = web.webViewClient
    val production = (current as? FixtureClient)?.production ?: current
    web.webViewClient = FixtureClient(production, host, html, finished)
}

internal fun fixtureReady(page: Page, url: String, title: String) =
    page.navigation.phase == NavigationPhase.Ready && page.address == url &&
        page.title == title && page.progress == 100 && page.live != null

internal fun fixtureJs(page: Page, source: String): String {
    val instrument = InstrumentationRegistry.getInstrumentation()
    val result = java.util.concurrent.ArrayBlockingQueue<String>(1)
    instrument.runOnMainSync {
        requireNotNull(page.live).evaluateJavascript(source) { result.offer(it ?: "null") }
    }
    return requireNotNull(result.poll(5, java.util.concurrent.TimeUnit.SECONDS)) { "Fixture JS did not return" }
}

/** Click the actual painted DOM target; never use a hardcoded screen coordinate or JS click. */
internal fun tapFixture(page: Page, id: String, device: UiDevice) {
    require(id.matches(Regex("[a-zA-Z0-9_-]+")))
    val result = org.json.JSONArray(fixtureJs(page, """(() => {
        const e=document.getElementById('$id'); const r=e.getBoundingClientRect();
        const x=(r.left+r.right)/2,y=(r.top+r.bottom)/2;
        return [x,y,innerWidth,document.elementFromPoint(x,y)?.id||''];
    })()"""))
    assertEquals("Fixture target '$id' not hit-testable: $result", id, result.getString(3))
    var x=0
    var y=0
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        val web = requireNotNull(page.live)
        val location = IntArray(2)
        val bounds = android.graphics.Rect()
        web.getLocationOnScreen(location)
        assertTrue(web.getGlobalVisibleRect(bounds))
        val scale = web.width / result.getDouble(2)
        x=location[0]+(result.getDouble(0)*scale).toInt()
        y=location[1]+(result.getDouble(1)*scale).toInt()
        assertTrue("Fixture click ($x,$y) outside $bounds", bounds.contains(x,y))
    }
    assertTrue("Physical tap not dispatched for '$id'",device.click(x,y))
}

class DeviceCheck {
    @get:Rule val ui = ActivityScenarioRule(MainActivity::class.java)
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val device = UiDevice.getInstance(instrumentation)
    private lateinit var activity: MainActivity
    @Before fun setup() { ui.scenario.onActivity { activity = it } }
    private fun waitUntil(timeout: Long, failure: () -> String = { "Timed out" }, condition: () -> Boolean) {
        val end = android.os.SystemClock.elapsedRealtime() + timeout
        while (android.os.SystemClock.elapsedRealtime() < end) {
            var ok = false
            instrumentation.runOnMainSync { ok = condition() }
            if (ok) return
            Thread.sleep(80)
        }
        fail(failure())
    }
    private fun fixture(html:String, path: String = ""): Page {
        val url = "https://device.test/$path"
        waitUntil(10000) { activity.integration.current != null }
        val page = activity.integration.current!!
        val finished = java.util.concurrent.atomic.AtomicBoolean()
        instrumentation.runOnMainSync {
            installFixture(page.web, "device.test",
                "<!doctype html><meta name=viewport content='width=device-width'><title>Ready</title>$html") {
                if (it == url) finished.set(true)
            }
            page.open(url)
        }
        waitUntil(12000, { "Fixture settle: finished=${finished.get()} navigation=${page.navigation}" +
            " address=${page.address} title=${page.title} progress=${page.progress}" }) {
            finished.get() && fixtureReady(page, url, "Ready")
        }
        // Same-document/history reloads may preserve a scroll position. The
        // fixture always starts at its top using real renderer scrolling.
        instrumentation.runOnMainSync { page.web.scrollTo(0, 0) }
        waitUntil(4000, { "Fixture did not return to top" }) { page.live?.scrollY == 0 }
        val presented = java.util.concurrent.CountDownLatch(1)
        instrumentation.runOnMainSync {
            requireNotNull(page.live).postVisualStateCallback(android.os.SystemClock.elapsedRealtime(),
                object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) { presented.countDown() }
                })
        }
        assertTrue("Fixture renderer did not present visual state", presented.await(8, java.util.concurrent.TimeUnit.SECONDS))
        instrumentation.waitForIdleSync()
        return page
    }
    @Test fun transparentBottomChromeAndLastLink() {
        for ((background, text) in listOf("#f5fcff" to "#102133", "#202445" to "#fff")) {
            val page = fixture("""<body style="margin:0;background:$background;color:$text">
                <main style="display:block;min-height:2600px">Top of page</main>
                <a id="last" href="#last" onclick="event.preventDefault();document.title='Final link tapped'"
                    style="display:block;padding:8px;line-height:26px;color:$text">Last test link</a>
                <script>
                    window.lastPointer = null; window.lastTrusted = false;
                    document.querySelector('#last').addEventListener('click',e=>window.lastTrusted=e.isTrusted);
                    document.addEventListener('pointerdown', e => {
                        window.lastPointer = [e.target.id, e.clientX, e.clientY];
                    }, true);
                </script>
            </body>""", path = if (background == "#f5fcff") "chrome-light" else "chrome-dark")
            waitUntil(5000) { page.progress == 100 && page.web.canScrollVertically(1) }
            instrumentation.runOnMainSync {
                val webBounds = android.graphics.Rect()
                val decor = activity.window.decorView
                val windowBounds = android.graphics.Rect()
                val safeBottom = androidx.core.view.ViewCompat.getRootWindowInsets(decor)?.getInsets(
                    androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                        androidx.core.view.WindowInsetsCompat.Type.displayCutout())?.bottom ?: 0
                assertTrue(page.web.getGlobalVisibleRect(webBounds))
                assertTrue(decor.getGlobalVisibleRect(windowBounds))
                val density = page.web.resources.displayMetrics.density
                val nav = androidx.core.view.ViewCompat.getRootWindowInsets(decor)!!
                    .getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars()).bottom
                val expectedBottom = windowBounds.bottom - if (nav > 32 * density) safeBottom else 0
                assertEquals("Gesture navigation retains edge-to-edge; tall button navigation must reserve its inset",
                    expectedBottom, webBounds.bottom)
                page.web.evaluateJavascript("window.scrollTo(0, document.scrollingElement.scrollHeight)", null)
            }
            waitUntil(5000) { page.atDocumentEnd }
            assertTrue("Floating toolbar still covers the document end",
                device.wait(Until.gone(By.desc("Page actions")), 5000))
            assertTrue("Compact restore must not occlude the actual final-link region",
                device.wait(Until.gone(By.desc("Show browser controls")),5000))
            val visible = java.util.concurrent.CountDownLatch(1)
            instrumentation.runOnMainSync {
                page.web.postVisualStateCallback(1L, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) = visible.countDown()
                })
            }
            assertTrue("The final WebView frame did not settle",
                visible.await(5, java.util.concurrent.TimeUnit.SECONDS))

            fun js(code: String): String {
                val results = java.util.concurrent.ArrayBlockingQueue<String>(1)
                instrumentation.runOnMainSync {
                    page.web.evaluateJavascript(code) { results.offer(it ?: "null") }
                }
                return requireNotNull(results.poll(4, java.util.concurrent.TimeUnit.SECONDS))
            }
            val target = org.json.JSONArray(js("""(() => {
                const r = document.querySelector('#last').getBoundingClientRect();
                const x = (r.left + r.right) / 2;
                const y = (r.top + r.bottom) / 2;
                return [x, y, window.innerWidth, window.innerHeight, document.elementFromPoint(x, y)?.id || ''];
            })()"""))
            assertEquals("Final link is not hit-testable in the painted viewport: $target",
                "last", target.getString(4))
            val location = IntArray(2)
            val webBounds = android.graphics.Rect()
            var scale = 0.0
            instrumentation.runOnMainSync {
                page.web.getLocationOnScreen(location)
                assertTrue(page.web.getGlobalVisibleRect(webBounds))
                scale = page.web.width / target.getDouble(2)
            }
            val x = location[0] + (target.getDouble(0) * scale).toInt()
            val y = location[1] + (target.getDouble(1) * scale).toInt()
            assertTrue("Fixture tap ($x,$y) outside $webBounds for $target", webBounds.contains(x, y))
            assertTrue("Could not dispatch the final-link tap on $background", device.click(x, y))
            val deadline = android.os.SystemClock.elapsedRealtime() + 6000
            var tapState: org.json.JSONArray
            do {
                tapState = org.json.JSONArray(js("[document.title, window.lastPointer, window.lastTrusted]"))
                if (tapState.getString(0) == "Final link tapped") break
                Thread.sleep(160)
            } while (android.os.SystemClock.elapsedRealtime() < deadline)
            assertEquals("Tap did not reach the final link: viewport=$target screen=($x,$y) state=$tapState",
                "Final link tapped", tapState.getString(0))
            assertEquals("Pointer must actually reach the final link", "last", tapState.getJSONArray(1).getString(0))
            assertTrue("Final link activation must be a real touch event", tapState.getBoolean(2))
            instrumentation.runOnMainSync { page.web.scrollTo(0, 0) }
            assertTrue(device.wait(Until.hasObject(By.desc("Page actions")), 5000))
        }
    }

    private fun saveStatusFrame(bitmap: android.graphics.Bitmap, label: String) {
        // Synthetic acceptance runner only; don't persist ordinary-user screenshots.
        if (InstrumentationRegistry.getArguments().getString("parallaxCloudQA") != "true" ||
            privateSession || device.currentPackageName != instrumentation.targetContext.packageName) return
        val directory = java.io.File(instrumentation.targetContext.filesDir, "qa-evidence")
        check(directory.isDirectory || directory.mkdirs())
        val name = "${java.util.UUID.randomUUID()}-$label"
        java.io.File(directory, "$name.png").outputStream().use {
            check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        }
        val metadata = org.json.JSONObject().apply {
            put("normalActivityOnly", true)
            put("displayWidthPx", bitmap.width)
            put("displayHeightPx", bitmap.height)
            put("fontScale", activity.resources.configuration.fontScale)
            put("orientation", activity.resources.configuration.orientation)
            put("screenWidthDp", activity.resources.configuration.screenWidthDp)
            put("screenHeightDp", activity.resources.configuration.screenHeightDp)
        }
        java.io.File(directory, "$name.json").writeText(metadata.toString())
    }

    @Test fun continuousStatusBarTracksPageContrast() {
        var page: Page? = null
        val cutout = InstrumentationRegistry.getArguments().getString("parallaxCutout") == "true"
        waitUntil(10000) { activity.integration.current != null }
        val library = activity.integration.current!!.library
        instrumentation.runOnMainSync {
            library.set("Websites", "Light")
            library.set("Force dark", "Off")
            library.set("Dark on device.test", "Off")
        }
        waitUntil(10000) { library.prefs.value["Websites"] == "Light" &&
            library.prefs.value["Force dark"] == "Off" && library.prefs.value["Dark on device.test"] == "Off" }

        fun assertFrame(landscape: Boolean, color: String) {
            val light = color == "#f5f9ff"
            var lastStatus = "No window metrics"
            waitUntil(12000, { "Window/status icons did not settle for $color: $lastStatus" }) {
                val decor = activity.window.decorView
                val mode = activity.resources.configuration.orientation
                val nowLandscape = mode == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                val controller = androidx.core.view.WindowCompat.getInsetsController(activity.window, decor)
                val darkIcons = controller.isAppearanceLightStatusBars
                val nav = androidx.core.view.ViewCompat.getRootWindowInsets(decor)
                    ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
                val gesture = nav in 1..(32 * decor.resources.displayMetrics.density).toInt()
                val navIcons = controller.isAppearanceLightNavigationBars
                lastStatus = "focused=${decor.hasWindowFocus()}, landscape=$nowLandscape, cutout=$cutout, darkIcons=$darkIcons, gesture=$gesture, navIcons=$navIcons"
                decor.hasWindowFocus() && nowLandscape == landscape && darkIcons == light &&
                    (!gesture || navIcons == light)
            }
            var windowBounds = android.graphics.Rect()
            var left = 0
            var right = 0
            var statusHeight = 0
            var notchRects = listOf<android.graphics.Rect>()
            instrumentation.runOnMainSync {
                val decor = activity.window.decorView
                val insets = requireNotNull(androidx.core.view.ViewCompat.getRootWindowInsets(decor))
                val safe = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                    androidx.core.view.WindowInsetsCompat.Type.displayCutout())
                val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars())
                val nav = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars())
                val web = requireNotNull(page).web
                val webBounds = android.graphics.Rect()
                assertTrue(web.getGlobalVisibleRect(webBounds))
                assertTrue(decor.getGlobalVisibleRect(windowBounds))
                // Status colors must still match the page, but the page's first
                // heading and fixed controls cannot lie beneath OS status/cutout pixels.
                assertEquals("The actual page starts below the protected system top inset",
                    windowBounds.top + safe.top, webBounds.top)
                assertEquals("Keep the left cutout safe", windowBounds.left + safe.left, webBounds.left)
                assertEquals("Keep the right cutout safe", windowBounds.right - safe.right, webBounds.right)
                val bottom = windowBounds.bottom - if (nav.bottom > 32 * web.resources.displayMetrics.density) safe.bottom else 0
                assertEquals("Gesture edge or nonoverlapping tall navigation inset", bottom, webBounds.bottom)
                assertTrue("Status bar is visible", bars.top > 0)
                statusHeight = bars.top
                left = webBounds.left
                right = webBounds.right
                notchRects = insets.displayCutout?.boundingRects.orEmpty()
                if (cutout) {
                    val notch = requireNotNull(insets.displayCutout) { "Missing emulated cutout" }
                    assertTrue("Keep the rotated notch safe",
                        !landscape || notch.safeInsetLeft > 0 || notch.safeInsetRight > 0)
                }
            }
            // Actual normal-window pixels, not a mockup or statusTreatment() unit
            // call. Sample across safe central band, reject notch and transient
            // status glyphs using the median channel distance to the fixture.
            val expected = android.graphics.Color.parseColor(color)
            fun delta(actual: Int) = listOf(0,8,16).maxOf { shift ->
                kotlin.math.abs((actual ushr shift and 255) - (expected ushr shift and 255))
            }
            var differences = listOf<Int>()
            var consecutive = 0
            val deadline = android.os.SystemClock.elapsedRealtime() + 10000
            do {
                assertFalse(privateSession)
                assertTrue("Normal foreground required before status capture", nativeBrowserActivityMatches(nativeFrontActivity(device), "MainActivity"))
                val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                try {
                    val sample = mutableListOf<Int>()
                    for (ix in 25..75 step 5) {
                        val px = left + (right-left)*ix/100
                        for (iy in listOf(25,50,75)) {
                            val py = windowBounds.top + statusHeight*iy/100
                            if (px in 0 until bitmap.width && py in 0 until bitmap.height &&
                                notchRects.none { it.contains(px,py) }) sample.add(delta(bitmap.getPixel(px,py)))
                        }
                    }
                    differences = sample.sorted()
                    val good = differences.size >= 9 && differences[differences.size/2] <= 20
                    consecutive = if (good) consecutive + 1 else 0
                    if (consecutive >= 2 || android.os.SystemClock.elapsedRealtime() >= deadline) {
                        saveStatusFrame(bitmap, "status-" + if (landscape) "landscape" else color.removePrefix("#"))
                    }
                } finally { bitmap.recycle() }
                if (consecutive >= 2) break
                Thread.sleep(150)
            } while(android.os.SystemClock.elapsedRealtime() < deadline)
            assertTrue("No usable status samples outside display cutout",differences.size >= 9)
            assertTrue("Painted status band is discontinuous with $color: $differences", consecutive >= 2)

        }

        device.setOrientationNatural()
        try {
            for ((color, path) in listOf("#f5f9ff" to "status-light", "#172135" to "status-dark")) {
                page = fixture("<body style='background:$color;margin:0'><main style='height:2200px'></main></body>",path)
                assertFrame(landscape = false, color)
            }
            // A deliberately mixed black/white band must retain readable light
            // system glyphs over the bright side, without hiding the whole page.
            page = fixture("""<body style='margin:0;background:#000'>
                <main style='height:2200px;width:100%;background:linear-gradient(to right,#000 0%,#000 50%,#fff 50%,#fff 100%)'></main></body>""","status-mixed")
            assertTrue("Fixture must define a genuine two-color page", fixtureJs(requireNotNull(page),
                "getComputedStyle(document.querySelector('main')).backgroundImage").contains("linear-gradient"))
            waitUntil(10000) {
                val decor=activity.window.decorView
                decor.hasWindowFocus() && !androidx.core.view.WindowCompat.getInsetsController(activity.window,decor)
                    .isAppearanceLightStatusBars
            }
            var statusHeight=0
            val windowBounds=android.graphics.Rect()
            var notchRects=listOf<android.graphics.Rect>()
            instrumentation.runOnMainSync {
                val decor=activity.window.decorView
                assertTrue(decor.getGlobalVisibleRect(windowBounds))
                val insets=requireNotNull(androidx.core.view.ViewCompat.getRootWindowInsets(decor))
                statusHeight=insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars()).top
                notchRects=insets.displayCutout?.boundingRects.orEmpty()
            }
            assertTrue(statusHeight>0)
            var ratios = listOf<Double>()
            var pageLuma = 0f
            var leftPageLuma = 1f
            var leftStatusLuma = 1f
            var rightStatusLuma = 0f
            var consecutive = 0
            val deadline = android.os.SystemClock.elapsedRealtime() + 10000
            do {
                assertFalse(privateSession)
                assertTrue("Normal foreground required before mixed status capture", nativeBrowserActivityMatches(nativeFrontActivity(device), "MainActivity"))
                val screenshot=requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                try {
                    val sample=mutableListOf<Double>()
                    for (ix in 60..75 step 3) {
                        val px=windowBounds.left+windowBounds.width()*ix/100
                        for (iy in listOf(25,50,75)) {
                            val py=windowBounds.top+statusHeight*iy/100
                            if (px in 0 until screenshot.width && py in 0 until screenshot.height &&
                                notchRects.none { it.contains(px,py) }) {
                                sample.add(1.05/(android.graphics.Color.luminance(screenshot.getPixel(px,py))+.05))
                            }
                        }
                    }
                    ratios=sample.sorted()
                    fun edgeMedian(from: Int, to: Int): Float? {
                        val lum = mutableListOf<Float>()
                        for (ix in from..to step 3) for (iy in listOf(25,50,75)) {
                            val px = windowBounds.left + windowBounds.width()*ix/100
                            val py = windowBounds.top + statusHeight*iy/100
                            if (px in 0 until screenshot.width && py in 0 until screenshot.height &&
                                notchRects.none { it.contains(px,py) })
                                lum.add(android.graphics.Color.luminance(screenshot.getPixel(px,py)))
                        }
                        return if (lum.size >= 6) lum.sorted()[lum.size/2] else null
                    }
                    leftStatusLuma = edgeMedian(25,40) ?: 1f
                    rightStatusLuma = edgeMedian(60,75) ?: 0f
                    pageLuma = android.graphics.Color.luminance(screenshot.getPixel(
                        windowBounds.left+windowBounds.width()*70/100,
                        (windowBounds.top+statusHeight+40).coerceAtMost(screenshot.height-1)))
                    leftPageLuma = android.graphics.Color.luminance(screenshot.getPixel(
                        windowBounds.left+windowBounds.width()*30/100,
                        (windowBounds.top+statusHeight+40).coerceAtMost(screenshot.height-1)))
                    // A safe uniform fallback remains readable, but does not
                    // prove *adaptive mixed* continuity. Require the protected
                    // brighter side to remain measurably brighter than dark.
                    val mixedEdge = leftStatusLuma < .06f && rightStatusLuma - leftStatusLuma > .06f
                    val good = ratios.size >= 6 && ratios[ratios.size/2] >= 4.5 && mixedEdge &&
                        pageLuma > .65f && leftPageLuma < .25f
                    consecutive = if (good) consecutive + 1 else 0
                    if (consecutive >= 2 || android.os.SystemClock.elapsedRealtime() >= deadline)
                        saveStatusFrame(screenshot, "status-mixed")
                } finally { screenshot.recycle() }
                if (consecutive >= 2) break
                Thread.sleep(150)
            } while(android.os.SystemClock.elapsedRealtime() < deadline)
            assertTrue("Mixed status sample area is visible",ratios.size>=6)
            assertTrue("Protected status background cannot provide 4.5:1 light-icon contrast: $ratios", ratios[ratios.size/2]>=4.5)
            assertTrue("Protective status shade must not obscure bright page content, luma=$pageLuma", pageLuma > .65f)
            assertTrue("Actual painted left half must be dark, not stale white renderer content, luma=$leftPageLuma", leftPageLuma < .25f)
            assertTrue("Mixed system edge must reflect both protected halves, left=$leftStatusLuma right=$rightStatusLuma",
                leftStatusLuma < .06f && rightStatusLuma-leftStatusLuma > .06f)
            assertTrue("Two actual stable mixed-status samples required",consecutive>=2)
            page = fixture("<body style='background:#172135;margin:0'><main style='height:2200px'></main></body>","status-rotate-dark")
            device.setOrientationLeft()
            assertFrame(landscape = true, color = "#172135")
        } finally {
            device.setOrientationNatural()
            device.unfreezeRotation()
        }
    }

    @Test fun media() = playClip(false)

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun fullscreenRecovery() = playClip(true)

    private fun playClip(crash: Boolean) {
        val bytes = instrumentation.context.assets.open("playback.mp4").use { it.readBytes() }
        val source = android.util.Base64.encodeToString(bytes,android.util.Base64.NO_WRAP)
        val page = fixture("""<button id="play" style="width:240px;height:110px" onclick="v.requestFullscreen();v.play()">Play clip</button>
            <video id="v" muted loop ontimeupdate="if(this.currentTime>.3)document.title='Playing'" src="data:video/mp4;base64,$source"></video>""",
            path = if (crash) "media-renderer-recovery" else "media-play")
        // Different local documents and actual hit-tested physical click; no
        // dependence on a lagging WebView accessibility tree or shared URL.
        tapFixture(page,"play",device)
        waitUntil(8000){page.title=="Playing" && page.integration.fullscreen!=null}
        if (crash && android.os.Build.VERSION.SDK_INT >= 29) {
            recoverRendererWithFixture(page)
            assertNull("Lost fullscreen view must not survive renderer replacement",page.integration.fullscreen)
            nativeChooseMenuAction(device, "Tabs")
            assertTrue(device.wait(Until.hasObject(By.text("Done")),4000))
            return
        }
        device.pressBack()
        waitUntil(5000){page.integration.fullscreen==null}
    }
    @Test fun filtering() {
        val page = fixture("<main>Filter check</main><div id='synthetic-ad' class='adsbygoogle'>Ad fixture</div>")
        // Built-in seed must be effective even on a disconnected clean emulator.
        // A representative non-seed rule is tested via the real parser rather than
        // relying on a live EasyList download or mutating the production cache.
        for (host in listOf("doubleclick.net","googlesyndication.com","google-analytics.com")) {
            assertTrue(host, Filters.rules.blocked(host,"device.test"))
        }
        val deterministic = Rules.parse(Rules.seed.asSequence() + sequenceOf(
            "||scorecardresearch.com^", "##.synthetic-ad", "@@||safe.scorecardresearch.com^"))
        assertTrue("Non-seed domain rule parser",deterministic.blocked("scorecardresearch.com","device.test"))
        assertFalse("Explicit exception",deterministic.blocked("safe.scorecardresearch.com","device.test"))
        assertTrue("Cosmetic selector parser",deterministic.selectors.contains(".synthetic-ad"))
        for (host in listOf("example.org","www.iana.org","developer.android.com","notdoubleclick.net")) {
            assertFalse(host, Filters.rules.blocked(host,"device.test"))
            assertFalse(host, deterministic.blocked(host,"device.test"))
        }
        instrumentation.runOnMainSync {
            page.library.set("Blocking","On")
            page.library.set("Block on device.test","On")
        }
        waitUntil(10000) { page.library.prefs.value["Blocking"] == "On" &&
            page.library.prefs.value["Block on device.test"] == "On" }
        val blocked = object: WebResourceRequest {
            override fun getUrl()=android.net.Uri.parse("https://doubleclick.net/test")
            override fun isForMainFrame()=false
            override fun isRedirect()=false
            override fun hasGesture()=false
            override fun getMethod()="GET"
            override fun getRequestHeaders()=emptyMap<String,String>()
        }
        instrumentation.runOnMainSync {
            // Query the actual app policy underneath the fixture's defensive 404
            // for all non-fixture requests; do not mistake harness denial for filtering.
            val client = (page.web.webViewClient as FixtureClient).production
            assertNotNull(client.shouldInterceptRequest(page.web,blocked))
            assertNull(client.shouldInterceptRequest(page.web,object:WebResourceRequest by blocked {
                override fun isForMainFrame()=true
            }))
            assertNull(client.shouldInterceptRequest(page.web,object:WebResourceRequest by blocked {
                override fun getUrl()=android.net.Uri.parse("https://notdoubleclick.net/test")
            }))
            page.reload()
        }
        waitUntil(12000) { fixtureReady(page,"https://device.test/","Ready") }
        val deadline = android.os.SystemClock.elapsedRealtime()+5000
        var actual=""
        do {
            actual=fixtureJs(page,"getComputedStyle(document.getElementById('synthetic-ad')).display")
            if(actual=="\"none\"") break
            Thread.sleep(80)
        } while(android.os.SystemClock.elapsedRealtime()<deadline)
        assertEquals("Production cosmetic filter did not hide fixture element","\"none\"", actual)
    }
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun document() {
        val page = fixture("""<input id="pick" type="file" accept="text/plain" style="width:260px;height:100px"
            onchange="this.files[0].text().then(t=>document.title=t.trim())">""")
        val resolver = activity.contentResolver
        val file = "Parallax-${System.nanoTime()}.txt"
        val values = android.content.ContentValues().apply {
            put("_display_name",file)
            put("mime_type","text/plain")
            put("relative_path","Download/")
        }
        val uri = requireNotNull(resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,values))
        try {
            resolver.openOutputStream(uri)!!.use { it.write("Selected by Parallax".toByteArray()) }
            tapFixture(page,"pick",device)
            val doc = device.wait(Until.findObject(By.text(file)),7000)
            requireNotNull(doc) { "Document unavailable in Recents" }.click()
            device.wait(Until.findObject(By.text(java.util.regex.Pattern.compile("(?i)open|select|done"))),2000)?.click()
            waitUntil(7000) { page.title=="Selected by Parallax" }
        } finally { resolver.delete(uri,null,null) }
    }
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun memory() {
        val page = fixture("<p>Active</p>")
        recoverRendererWithFixture(page)
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    private fun recoverRendererWithFixture(page: Page) {
        val original = page.live!!
        val address = page.address
        instrumentation.runOnMainSync {
            assertTrue(original.settings.safeBrowsingEnabled)
            assertTrue(original.webViewRenderProcess!!.terminate())
        }
        waitUntil(10000) { page.navigation.failure == NavigationFailure.RendererGone &&
            page.rendererLost && page.live == null && page.integration.fullscreen == null }
        requireNotNull(device.wait(Until.findObject(By.text("Reload page")),8000)).click()
        waitUntil(10000) { !page.rendererLost && page.live != null && page.live !== original &&
            page.address == address }
        // Relaunch creates a new WebView; the old test interceptor was deliberately
        // destroyed with the old renderer. Its initial offline load may fail DNS.
        // Install the fixture on the fresh view, then test a real second load.
        instrumentation.runOnMainSync {
            installFixture(page.web,"device.test","<!doctype html><title>Recovered</title><main>Recovered renderer</main>")
            page.open(address)
        }
        waitUntil(12000) { fixtureReady(page,address,"Recovered") }
    }
    // Use fake callbacks so the permission broker never reads camera or microphone data.
    @androidx.test.filters.SdkSuppress(minSdkVersion = 26)
    @Test fun broker() {
        val page = fixture("<main>Permission test</main>")
        fun request(host:String, resource:String): java.util.concurrent.ArrayBlockingQueue<Boolean> {
            val answer = java.util.concurrent.ArrayBlockingQueue<Boolean>(1)
            instrumentation.runOnMainSync {
                page.web.webChromeClient!!.onPermissionRequest(object: PermissionRequest() {
                    override fun getOrigin() = android.net.Uri.parse("https://$host/")
                    override fun getResources() = arrayOf(resource)
                    override fun grant(resources:Array<String>) { answer.offer(resources.contentEquals(getResources())) }
                    override fun deny() { answer.offer(false) }
                })
            }
            return answer
        }
        val mic = PermissionRequest.RESOURCE_AUDIO_CAPTURE
        assertEquals(false, request("other.test",mic).poll())
        assertEquals(false, request("device.test",PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID).poll())
        for (resource in listOf(mic, PermissionRequest.RESOURCE_VIDEO_CAPTURE)) {
            val result = request("device.test",resource)
            device.wait(Until.findObject(By.res("android","button2")),4000).click()
            assertEquals(false,result.poll(4,java.util.concurrent.TimeUnit.SECONDS))
        }
    }
    @Test fun temporaryPermission() {
        val kind = InstrumentationRegistry.getArguments().getString("sensor")
        Assume.assumeTrue(kind in listOf("audio","video","location"))
        val action = if (kind == "location") {
            "navigator.geolocation.getCurrentPosition(()=>document.title='Granted',e=>document.title='Location'+e.code,{timeout:12000})"
        } else {
            "navigator.mediaDevices.getUserMedia({$kind:true}).then(s=>{s.getTracks().forEach(t=>t.stop());document.title='Granted'}).catch(e=>document.title=e.name)"
        }
        val page = fixture("""<button onclick="$action">Check</button>""")
        device.wait(Until.findObject(By.text("Check")),5000).click()
        device.wait(Until.findObject(By.res("android","button1")),5000).click()
        val oneTime = device.wait(Until.findObject(By.res(java.util.regex.Pattern.compile(".*:id/permission_allow_one_time_button"))),5000)
        requireNotNull(oneTime) { "No one-time permission control" }.click()
        waitUntil(17000) { page.title != "Ready" }
        assertEquals("Granted",page.title)
    }
    @Test fun autofillEligibility() {
        val page = fixture("""<form><input autocomplete="username" name="username">
            <input type="password" name="password" autocomplete="current-password"></form>""")
        instrumentation.runOnMainSync {
            val manager = activity.getSystemService(android.view.autofill.AutofillManager::class.java)
            val expected = when {
                manager?.isAutofillSupported != true -> AutofillAvailability.Unavailable
                manager.isEnabled -> AutofillAvailability.Enabled
                else -> AutofillAvailability.Disabled
            }
            assertEquals(expected, androidAutofillAvailability(activity, privateSession = false))
            assertEquals(AutofillAvailability.PrivateSession,
                androidAutofillAvailability(activity, privateSession = true))
            assertTrue("WebView excluded from autofill",page.web.isImportantForAutofill)
            assertTrue(page.web.isAttachedToWindow)
        }
    }
}
