package dev.parallax.browser

import android.webkit.*
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.junit.*
import org.junit.Assert.*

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
            val original = page.web.webViewClient
            page.web.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(v: WebView, req: WebResourceRequest) =
                    if(req.url.host=="device.test") WebResourceResponse("text/html","utf-8",
                        ("<!doctype html><meta name=viewport content='width=device-width'><title>Ready</title>"+html).byteInputStream())
                    else original.shouldInterceptRequest(v,req)
                override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail) = original.onRenderProcessGone(v,detail)
                override fun onPageStarted(v: WebView, url: String?, icon: android.graphics.Bitmap?) =
                    original.onPageStarted(v, url, icon)
                override fun onPageFinished(v: WebView, u: String?) {
                    original.onPageFinished(v, u)
                    if (u == url) finished.set(true)
                }
            }
            page.open(url)
        }
        waitUntil(10000) {
            finished.get() && page.title == "Ready" && page.address == url && page.web.scrollY == 0
        }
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
                    window.lastPointer = null;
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
                assertEquals("Web content must reach the bottom safe edge", windowBounds.bottom - safeBottom,
                    webBounds.bottom)
                page.web.evaluateJavascript("window.scrollTo(0, document.scrollingElement.scrollHeight)", null)
            }
            waitUntil(5000) { page.atDocumentEnd }
            assertTrue("Floating toolbar still covers the document end",
                device.wait(Until.gone(By.desc("Page actions")), 5000))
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
                tapState = org.json.JSONArray(js("[document.title, window.lastPointer]"))
                if (tapState.getString(0) == "Final link tapped") break
                Thread.sleep(160)
            } while (android.os.SystemClock.elapsedRealtime() < deadline)
            assertEquals("Tap did not reach the final link: viewport=$target screen=($x,$y) state=$tapState",
                "Final link tapped", tapState.getString(0))
            instrumentation.runOnMainSync { page.web.scrollTo(0, 0) }
            assertTrue(device.wait(Until.hasObject(By.desc("Page actions")), 5000))
        }
    }

    @Test fun continuousStatusBarTracksPageContrast() {
        var page: Page? = null
        val cutout = InstrumentationRegistry.getArguments().getString("parallaxCutout") == "true"
        fun assertFrame(darkIcons: Boolean, landscape: Boolean, color: String) {
            val points = ArrayList<android.graphics.Point>()
            var actualDarkIcons = false
            var lastStatus = "No window metrics"
            waitUntil(10000, { "Window did not settle for $color: $lastStatus" }) {
                val decor = activity.window.decorView
                val mode = activity.resources.configuration.orientation
                val nowLandscape = mode == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                val controller = androidx.core.view.WindowCompat.getInsetsController(activity.window, decor)
                actualDarkIcons = controller.isAppearanceLightStatusBars
                lastStatus = "focused=${decor.hasWindowFocus()}, landscape=$nowLandscape, darkIcons=$actualDarkIcons, cutout=$cutout"
                decor.hasWindowFocus() && nowLandscape == landscape &&
                    (cutout || actualDarkIcons == darkIcons)
            }
            instrumentation.runOnMainSync {
                val decor = activity.window.decorView
                val insets = requireNotNull(androidx.core.view.ViewCompat.getRootWindowInsets(decor))
                val safe = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                    androidx.core.view.WindowInsetsCompat.Type.displayCutout())
                val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars())
                val webBounds = android.graphics.Rect()
                val windowBounds = android.graphics.Rect()
                assertTrue(requireNotNull(page).web.getGlobalVisibleRect(webBounds))
                assertTrue(decor.getGlobalVisibleRect(windowBounds))
                assertEquals("WebView should reach behind the status bar", windowBounds.top, webBounds.top)
                assertEquals("Keep the left cutout safe", windowBounds.left + safe.left, webBounds.left)
                assertEquals("Keep the right cutout safe", windowBounds.right - safe.right, webBounds.right)
                assertEquals("Keep the bottom controls safe", windowBounds.bottom - safe.bottom, webBounds.bottom)
                assertTrue("Status bar is visible", bars.top > 0)
                if (cutout) {
                    val notch = requireNotNull(insets.displayCutout) { "Missing emulated cutout" }
                    assertTrue("Keep the rotated notch safe",
                        !landscape || notch.safeInsetLeft > 0 || notch.safeInsetRight > 0)
                }
                if (!landscape) {
                    val notches = insets.displayCutout?.boundingRects.orEmpty()
                    val windowLocation = IntArray(2)
                    decor.getLocationOnScreen(windowLocation)
                    for (percent in listOf(34, 41, 50, 59, 66)) {
                        val x = webBounds.left + webBounds.width() * percent / 100
                        val y = windowBounds.top + bars.top / 2
                        if (notches.none { it.contains(x, y) }) {
                            points += android.graphics.Point(x - windowBounds.left + windowLocation[0],
                                y - windowBounds.top + windowLocation[1])
                        }
                    }
                }
            }

            if (!landscape) {
                val expected = android.graphics.Color.parseColor(color)
                val tinted = android.graphics.Color.rgb(
                    (android.graphics.Color.red(expected) * .43).toInt(),
                    (android.graphics.Color.green(expected) * .43).toInt(),
                    (android.graphics.Color.blue(expected) * .43).toInt())
                fun close(actual: Int, candidate: Int) = listOf(0, 8, 16).all { shift ->
                    kotlin.math.abs((actual ushr shift and 255) - (candidate ushr shift and 255)) <= 12
                }
                fun readable(actual: Int): Boolean {
                    val luma = androidx.core.graphics.ColorUtils.calculateLuminance(actual)
                    return (if (actualDarkIcons) (luma + .05) / .05 else 1.05 / (luma + .05)) >= 4.5
                }
                val deadline = android.os.SystemClock.elapsedRealtime() + 6000
                var matched = false
                var sampled = emptyList<String>()
                while (!matched && android.os.SystemClock.elapsedRealtime() < deadline) {
                    if (cutout) instrumentation.runOnMainSync {
                        val decor = activity.window.decorView
                        actualDarkIcons = androidx.core.view.WindowCompat.getInsetsController(activity.window, decor)
                            .isAppearanceLightStatusBars
                    }
                    val screen = instrumentation.uiAutomation.takeScreenshot()
                    if (screen != null) {
                        try {
                            val rgb = points.filter { it.x in 0 until screen.width && it.y in 0 until screen.height }
                                .map { screen.getPixel(it.x, it.y) }
                            sampled = rgb.map { "%08x".format(it) }
                            // A notch can produce a mixed sample. In that case the application's
                            // protective tint is allowed only if the observed icons still have contrast.
                            matched = rgb.any { sample ->
                                readable(sample) && (close(sample, expected) ||
                                    (cutout && !actualDarkIcons && close(sample, tinted)))
                            }
                        } finally { screen.recycle() }
                    }
                    if (!matched) Thread.sleep(200)
                }
                assertTrue("Status strip should show $color with readable icons; pixels=$sampled, " +
                    "screen points=$points, finalDarkIcons=$actualDarkIcons, window=$lastStatus", matched)
            }
        }

        device.setOrientationNatural()
        try {
            for ((color, darkIcons) in listOf("#f5f9ff" to true, "#172135" to false)) {
                page = fixture("""<body style="background:$color;margin:0"><main style="height:2200px"></main></body>""",
                    path = if (darkIcons) "status-light" else "status-dark")
                assertFrame(darkIcons, landscape = false, color)
            }
            device.setOrientationLeft()
            assertFrame(darkIcons = false, landscape = true, color = "#172135")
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
        val page = fixture("""<button style="width:240px;height:110px" onclick="v.requestFullscreen();v.play()">Play clip</button>
            <video id="v" muted loop ontimeupdate="if(this.currentTime>.3)document.title='Playing'" src="data:video/mp4;base64,$source"></video>""")
        device.wait(Until.findObject(By.text("Play clip")),6000).click()
        waitUntil(8000){page.title=="Playing" && page.integration.fullscreen!=null}
        if (crash && android.os.Build.VERSION.SDK_INT >= 29) {
            instrumentation.runOnMainSync { assertTrue(page.web.webViewRenderProcess!!.terminate()) }
            waitUntil(5000) { page.rendererLost }
            waitUntil(5000) { page.integration.fullscreen == null }
            device.wait(Until.findObject(By.text("Reload page")),5000).click()
            waitUntil(5000) { !page.rendererLost && page.live != null }
            device.wait(Until.findObject(By.desc("Page actions")),5000).click()
            device.wait(Until.findObject(By.text("Tabs")),5000).click()
            assertTrue(device.wait(Until.hasObject(By.text("Done")),4000))
            return
        }
        device.pressBack()
        waitUntil(5000){page.integration.fullscreen==null}
    }
    @Test fun filtering() {
        val page = fixture("<main>Filter check</main>")
        waitUntil(10000) { Filters.rules.selectors.size > 1 }
        for (host in listOf("doubleclick.net","googlesyndication.com","google-analytics.com","scorecardresearch.com")) {
            assertTrue(host, Filters.rules.blocked(host,"device.test"))
        }
        for (host in listOf("example.org","www.iana.org","developer.android.com","notdoubleclick.net")) {
            assertFalse(host, Filters.rules.blocked(host,"device.test"))
        }
        val blocked = object: WebResourceRequest {
            override fun getUrl()=android.net.Uri.parse("https://doubleclick.net/test")
            override fun isForMainFrame()=false
            override fun isRedirect()=false
            override fun hasGesture()=false
            override fun getMethod()="GET"
            override fun getRequestHeaders()=emptyMap<String,String>()
        }
        instrumentation.runOnMainSync {
            val client = page.web.webViewClient
            assertNotNull(client.shouldInterceptRequest(page.web,blocked))
            assertNull(client.shouldInterceptRequest(page.web,object:WebResourceRequest by blocked {
                override fun isForMainFrame()=true
            }))
        }
    }
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun document() {
        val page = fixture("""<input type="file" accept="text/plain" style="width:260px;height:100px"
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
            device.click(140,180)
            val doc = device.wait(Until.findObject(By.text(file)),7000)
            requireNotNull(doc) { "Document unavailable in Recents" }.click()
            device.wait(Until.findObject(By.text(java.util.regex.Pattern.compile("(?i)open|select|done"))),2000)?.click()
            waitUntil(7000) { page.title=="Selected by Parallax" }
        } finally { resolver.delete(uri,null,null) }
    }
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test fun memory() {
        val page = fixture("<p>Active</p>")
        instrumentation.runOnMainSync {
            assertTrue(page.web.settings.safeBrowsingEnabled)
            assertTrue(page.web.webViewRenderProcess!!.terminate())
        }
        waitUntil(7000) { page.rendererLost }
        device.wait(Until.findObject(By.text("Reload page")),5000).click()
        waitUntil(7000) { !page.rendererLost && page.live!=null }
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
