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
    private fun waitUntil(timeout:Long, condition:()->Boolean) {
        val end = android.os.SystemClock.elapsedRealtime() + timeout
        while (android.os.SystemClock.elapsedRealtime() < end) {
            var ok = false
            instrumentation.runOnMainSync { ok = condition() }
            if (ok) return
            Thread.sleep(80)
        }
        fail("Timed out")
    }
    private fun fixture(html:String, path: String = ""): Page {
        val url = "https://device.test/$path"
        waitUntil(10000) { activity.integration.current != null }
        val page = activity.integration.current!!
        instrumentation.runOnMainSync {
            val original = page.web.webViewClient
            page.web.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(v: WebView, req: WebResourceRequest) =
                    if(req.url.host=="device.test") WebResourceResponse("text/html","utf-8",
                        ("<!doctype html><meta name=viewport content='width=device-width'><title>Ready</title>"+html).byteInputStream())
                    else original.shouldInterceptRequest(v,req)
                override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail) = original.onRenderProcessGone(v,detail)
                override fun onPageFinished(v: WebView,url:String?) = original.onPageFinished(v,url)
            }
            page.open(url)
        }
        waitUntil(10000){page.title=="Ready" && page.address==url}
        instrumentation.waitForIdleSync()
        return page
    }
    @Test fun transparentBottomChromeAndLastLink() {
        for ((background, text) in listOf("#f5fcff" to "#102133", "#202445" to "#fff")) {
            val page = fixture("""<body style="margin:0;background:$background;color:$text">
                <main style="display:block;min-height:2600px">Top of page</main>
                <a id="last" href="#last" onclick="event.preventDefault();document.title='Final link tapped'"
                    style="display:block;padding:8px;line-height:26px;color:$text">Last test link</a>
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
            val tapResult = java.util.concurrent.ArrayBlockingQueue<android.graphics.Point>(1)
            instrumentation.runOnMainSync {
                val location = IntArray(2)
                page.web.getLocationOnScreen(location)
                val viewWidth = page.web.width
                page.web.evaluateJavascript("""(() => {
                    const r = document.querySelector('#last').getBoundingClientRect();
                    return [r.left + 40, r.top + r.height / 2, window.innerWidth];
                })()""") { value ->
                    val point = org.json.JSONArray(value)
                    val scale = viewWidth / point.getDouble(2)
                    tapResult.offer(android.graphics.Point(
                        location[0] + (point.getDouble(0) * scale).toInt(),
                        location[1] + (point.getDouble(1) * scale).toInt()))
                }
            }
            val tap = requireNotNull(tapResult.poll(4, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue("Could not tap last link on $background", device.click(tap.x, tap.y))
            waitUntil(5000) { page.title == "Final link tapped" }
            instrumentation.runOnMainSync { page.web.scrollTo(0, 0) }
            assertTrue(device.wait(Until.hasObject(By.desc("Page actions")), 5000))
        }
    }

    @Test fun wholeToolbarHidesAndRestoresOnScroll() {
        val page = fixture("""<main style="height:3000px">Toolbar scroll fixture</main>""", path = "toolbar-scroll")
        val address = By.text("device.test")
        val newTab = By.desc("New tab")
        val pageActions = By.desc("Page actions")
        val editor = By.desc("Search or enter address")

        fun scrollTo(dp: Int) {
            instrumentation.runOnMainSync {
                val y = (dp * page.web.resources.displayMetrics.density).toInt()
                page.web.scrollTo(0, y)
            }
        }

        fun assertToolbarVisible() {
            for (control in listOf(address, newTab, pageActions)) {
                assertTrue("Missing $control", device.wait(Until.hasObject(control), 5000))
            }
        }

        fun assertToolbarHidden() {
            waitUntil(5000) { page.compact && !page.atDocumentEnd }
            for (control in listOf(address, newTab, pageActions)) {
                assertTrue("Still visible: $control", device.wait(Until.gone(control), 5000))
            }
        }

        waitUntil(5000) { page.progress == 100 && page.web.canScrollVertically(1) }
        assertToolbarVisible()
        scrollTo(520)
        assertToolbarHidden()
        scrollTo(420)
        waitUntil(5000) { !page.compact && page.web.scrollY > 0 }
        assertToolbarVisible()
        scrollTo(650)
        assertToolbarHidden()
        scrollTo(0)
        assertToolbarVisible()

        val screenDensity = instrumentation.targetContext.resources.displayMetrics.density
        val addressNode = requireNotNull(device.wait(Until.findObject(address), 5000))
        val addressCenter = addressNode.visibleCenter
        assertTrue(device.click(addressCenter.x, addressCenter.y))
        assertTrue("Address editor is not exposed", device.wait(Until.hasObject(editor), 5000))
        waitUntil(5000) {
            val decor = activity.window.decorView
            androidx.core.view.ViewCompat.getRootWindowInsets(decor)
                ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
        }
        // Send keyboard events to the focused field, not ACTION_SET_TEXT on the
        // wrapper semantics node that exposes the address editor description.
        device.executeShellCommand("input text toolbarcheck")
        assertTrue("Typed characters did not reach the address field",
            device.wait(Until.hasObject(By.textContains("toolbarcheck")), 5000))
        device.pressBack()
        assertTrue(device.wait(Until.gone(editor), 5000))
        assertToolbarVisible()

        // The address pill is still a drag and accessibility target after restoration.
        assertTrue(device.swipe(addressCenter.x, addressCenter.y, addressCenter.x,
            addressCenter.y - (110 * screenDensity).toInt(), 20))
        assertTrue("Address swipe did not show tab overview",
            device.wait(Until.hasObject(By.textStartsWith("Tabs · ")), 5000))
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
            assertTrue("Autofill service disabled", manager.isEnabled)
            assertTrue("WebView excluded from autofill",page.web.isImportantForAutofill)
            assertTrue(page.web.isAttachedToWindow)
        }
    }
}
