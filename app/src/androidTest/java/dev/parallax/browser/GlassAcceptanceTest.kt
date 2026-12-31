package dev.parallax.browser

import android.graphics.Bitmap
import android.graphics.Rect
import android.net.http.SslError
import android.os.Build
import android.os.Message
import android.os.SystemClock
import android.webkit.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Real pixel test, not a material token/preview assertion. Run ONLY on the
 * reserved offline synthetic API34 emulator. A provider returning a blank
 * software WebView draw will fail the source-correlation gate honestly. */
class GlassAcceptanceTest {
    @get:Rule(order = 0) val syntheticOnly = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                Assume.assumeTrue("Explicit offline synthetic QA required",
                    InstrumentationRegistry.getArguments().getString("parallaxCloudQA") == "true")
                val d = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
                assertEquals("Dedicated synthetic emulator only", "1",
                    d.executeShellCommand("getprop ro.kernel.qemu").trim())
                assertEquals(34, Build.VERSION.SDK_INT)
                assertEquals("Airplane mode required", "1", d.executeShellCommand("settings get global airplane_mode_on").trim())
                assertEquals("Wi-Fi off required", "0", d.executeShellCommand("settings get global wifi_on").trim())
                assertEquals("Mobile data off required", "0", d.executeShellCommand("settings get global mobile_data").trim())
                assertTrue("Active default network must be none",
                    d.executeShellCommand("dumpsys connectivity").contains("Active default network: none", ignoreCase = true))
                base.evaluate()
            }
        }
    }

    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrument)
    private val token = UUID.randomUUID().toString()
    private val host = "glass.fixture.test"
    private var attached: WebView? = null

    private fun <T> main(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        instrument.runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }

    private fun await(label: String, timeout: Long = 12000, check: () -> Boolean) {
        try { ui.waitUntil(timeout) { check() } }
        catch (e: ComposeTimeoutException) { throw AssertionError("Timed out: $label", e) }
    }

    private fun response(code: Int, body: String) = WebResourceResponse("text/html", "UTF-8", code,
        if (code == 200) "OK" else "Synthetic scope only",
        mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff"),
        body.toByteArray(Charsets.UTF_8).inputStream())

    /** Alternating broad dark teal/cream/slate/white bands, plus high-frequency
     * two-CSS-pixel horizontal stripes. Every y section shares broad x paint,
     * so a clean unobscured strip predicts actual pixels beneath bottom chrome.
     * Swapping A/B inverts the real source without changing URL host/UI theme. */
    private fun fixture(inverted: Boolean, short: Boolean): String {
        val colors = if (inverted) listOf("#f9f1c7", "#102820", "#ffffff", "#202431")
            else listOf("#102820", "#f9f1c7", "#202431", "#ffffff")
        val stops = colors.mapIndexed { i, c -> "$c ${i * 25}%, $c ${(i+1) * 25}%" }.joinToString(",")
        return """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Glass fixture</title><style>
*{box-sizing:border-box}html,body{margin:0;padding:0;color-scheme:light}
body{background-color:#fff}
#glass-fixture-paint{display:block;width:100%;height:${if (short) "40vh" else "280vh"};min-height:${if (short) "0" else "2400px"};
background-color:#fff;background-image:repeating-linear-gradient(to bottom,rgba(255,255,255,.30) 0 2px,rgba(0,0,0,.30) 2px 4px),linear-gradient(to right,$stops);background-size:100% 100%;background-repeat:no-repeat;}
#glass-fixture-marker{display:block;font:10px sans-serif;height:12px;padding-left:2px;color:#fff}
</style></head><body><main id="glass-fixture-paint"><span id="glass-fixture-marker">Synthetic glass pattern</span></main></body></html>"""
    }

    private fun bind(page: Page) {
        main {
            val web = page.web
            if (web === attached) return@main
            val original = web.webViewClient
            web.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(v: WebView, req: WebResourceRequest): WebResourceResponse {
                    // No endpoint outside this explicit synthetic origin ever
                    // sees a real network fetch from the wrapped renderer.
                    original.shouldInterceptRequest(v, req)?.let { return it }
                    if (req.url.scheme != "https" || req.url.host != host || req.url.userInfo != null ||
                        req.url.port !in listOf(-1,443)) return response(403, "")
                    val path = req.url.path.orEmpty()
                    if (path !in setOf("/a", "/b", "/short-a", "/short-b")) return response(404, "")
                    return response(200, fixture(path.endsWith("b"), path.startsWith("/short")))
                }
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = original.shouldOverrideUrlLoading(v,r)
                @Suppress("DEPRECATION")
                override fun shouldOverrideUrlLoading(v: WebView, u: String?) = original.shouldOverrideUrlLoading(v,u)
                override fun onPageStarted(v: WebView, u: String?, icon: Bitmap?) = original.onPageStarted(v,u,icon)
                override fun onPageCommitVisible(v: WebView, u: String?) = original.onPageCommitVisible(v,u)
                override fun onPageFinished(v: WebView, u: String?) = original.onPageFinished(v,u)
                override fun doUpdateVisitedHistory(v: WebView, u: String?, reload: Boolean) = original.doUpdateVisitedHistory(v,u,reload)
                override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) = original.onReceivedError(v,r,e)
                @Suppress("DEPRECATION")
                override fun onReceivedError(v: WebView, c: Int, d: String?, u: String?) = original.onReceivedError(v,c,d,u)
                override fun onReceivedHttpError(v: WebView, r: WebResourceRequest, e: WebResourceResponse) = original.onReceivedHttpError(v,r,e)
                override fun onReceivedSslError(v: WebView, h: SslErrorHandler, e: SslError) = original.onReceivedSslError(v,h,e)
                override fun onReceivedHttpAuthRequest(v: WebView, h: HttpAuthHandler, host: String, realm: String) =
                    original.onReceivedHttpAuthRequest(v,h,host,realm)
                override fun onReceivedClientCertRequest(v: WebView, r: ClientCertRequest) = original.onReceivedClientCertRequest(v,r)
                override fun onSafeBrowsingHit(v: WebView, r: WebResourceRequest, threat: Int, callback: SafeBrowsingResponse) =
                    original.onSafeBrowsingHit(v,r,threat,callback)
                override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail) = original.onRenderProcessGone(v,detail)
                override fun onLoadResource(v: WebView, u: String?) = original.onLoadResource(v,u)
                override fun onFormResubmission(v: WebView, dontResend: Message, resend: Message) =
                    original.onFormResubmission(v,dontResend,resend)
                override fun onScaleChanged(v: WebView, old: Float, new: Float) = original.onScaleChanged(v,old,new)
            }
            attached = web
        }
    }

    private fun current(): Page = main { requireNotNull(ui.activity.integration.current) }
    private fun visual(page: Page) {
        val done = CountDownLatch(1)
        main { requireNotNull(page.live).postVisualStateCallback(SystemClock.elapsedRealtime(),
            object : WebView.VisualStateCallback() { override fun onComplete(requestId: Long) { done.countDown() } }) }
        await("actual committed visual state", 9000) { done.count == 0L }
    }
    private fun open(path: String): Page {
        val page = current()
        bind(page)
        val url = "https://$host/$path?qa=$token"
        main { page.open(url) }
        await("committed $path") { main {
            page.navigation.phase == NavigationPhase.Ready && page.address == url &&
                page.title == "Glass fixture" && page.progress == 100 && page.live?.isAttachedToWindow == true
        } }
        visual(page)
        val short = path.startsWith("short")
        // The previous empty main produced body.scrollHeight=0 even though
        // title/commit were ready. Observe the actual painted nonempty element,
        // standards scrolling element, and native WebView scrollability.
        val deadline = SystemClock.elapsedRealtime() + 12000L
        var last: JSONArray? = null
        var lastNative = false
        var stable = 0
        while (SystemClock.elapsedRealtime() < deadline && stable < 2) {
            val actual = geometry(page)
            val native = main { requireNotNull(page.live).canScrollVertically(1) }
            val atTop = main { !requireNotNull(page.live).canScrollVertically(-1) }
            val ready = actual.getString(0) == "complete" &&
                actual.getDouble(1) > 0 && actual.getDouble(2) > 0 &&
                actual.getDouble(3) > 0 && actual.getDouble(4) > 0 &&
                actual.getDouble(7) > 0 && actual.getDouble(8) > 0 &&
                abs(actual.getDouble(9)) <= 2 && atTop &&
                actual.getString(10) == "Synthetic glass pattern" &&
                if (short) {
                    !native && actual.getDouble(3) - actual.getDouble(4) <= 2 &&
                        actual.getDouble(7) <= actual.getDouble(2) * .75
                } else {
                    native && actual.getDouble(3) > actual.getDouble(2) * 2 &&
                        actual.getDouble(7) > actual.getDouble(2) * 2
                }
            val unchanged = last?.let { previous ->
                (1..9).all { abs(actual.getDouble(it) - previous.getDouble(it)) <= 2 }
            } == true && native == lastNative
            stable = if (ready) (if (unchanged) stable + 1 else 1) else 0
            last = actual
            lastNative = native
            if (stable < 2) SystemClock.sleep(80)
        }
        assertTrue("Actual painted fixture geometry did not settle ($path, nativeScroll=$lastNative): $last",
            stable >= 2)
        visual(page)
        ui.onNodeWithTag("browser-address").assertIsDisplayed()
        return page
    }

    private fun geometry(page: Page): JSONArray {
        val result = AtomicReference<String?>()
        val done = CountDownLatch(1)
        main {
            requireNotNull(page.live).evaluateJavascript("""(() => {
                const p = document.getElementById('glass-fixture-paint');
                const s = document.scrollingElement;
                const r = p && p.getBoundingClientRect();
                return [document.readyState,innerWidth,innerHeight,
                    s ? s.scrollHeight : -1, s ? s.clientHeight : -1,
                    document.body ? document.body.scrollHeight : -1,
                    document.documentElement.scrollHeight,
                    r ? r.height : -1,r ? r.width : -1,scrollY,
                    p ? p.textContent.trim() : ''];
            })()""") { result.set(it); done.countDown() }
        }
        assertTrue("Actual renderer geometry callback did not return", done.await(3, TimeUnit.SECONDS))
        return JSONArray(requireNotNull(result.get()))
    }

    private fun evidenceDirectory() = File(instrument.targetContext.filesDir, "qa-evidence").also {
        check(it.isDirectory || it.mkdirs())
    }
    private fun frontActivity(): String = device.executeShellCommand("dumpsys activity activities").lineSequence()
        .firstOrNull { ("topResumedActivity" in it || "mResumedActivity" in it) && "ActivityRecord" in it }.orEmpty()
    private fun snapshot(label: String): Bitmap {
        require(label.matches(Regex("[a-z0-9-]+")))
        // Normal-only, actual committed synthetic content. No private screenshot
        // even in error/finally. Check foreground both before and after wait.
        assertFalse(privateSession)
        assertTrue(nativeBrowserActivityMatches(frontActivity(), "MainActivity"))
        ui.waitForIdle(); instrument.waitForIdleSync(); SystemClock.sleep(450)
        assertTrue(nativeBrowserActivityMatches(frontActivity(), "MainActivity"))
        val bitmap = requireNotNull(instrument.uiAutomation.takeScreenshot()) { "Native screenshot unavailable" }
        val dir = evidenceDirectory()
        File(dir,"$token-$label.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
        val cfg = main { ui.activity.resources.configuration }
        File(dir,"$token-$label.json").writeText(JSONObject().apply {
            put("normalActivityOnly",true); put("screenWidthDp",cfg.screenWidthDp); put("fontScale",cfg.fontScale)
            put("displayWidthPx",bitmap.width); put("displayHeightPx",bitmap.height); put("syntheticOrigin",host)
        }.toString())
        println("PARALLAX_QA_SCREENSHOT $token-$label.png")
        return bitmap
    }
    private fun bounds(tag: String): Rect {
        val node = ui.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val offset = main { IntArray(2).also { ui.activity.findViewById<android.view.View>(android.R.id.content).getLocationOnScreen(it) } }
        return Rect(node.left.roundToInt()+offset[0],node.top.roundToInt()+offset[1],
            node.right.roundToInt()+offset[0],node.bottom.roundToInt()+offset[1])
    }
    private fun density() = main { ui.activity.resources.displayMetrics.density }
    private fun webBounds(page: Page): Rect = main {
        val view = requireNotNull(page.live); val xy = IntArray(2); view.getLocationOnScreen(xy)
        Rect(xy[0],xy[1],xy[0]+view.width,xy[1]+view.height)
    }

    private data class Patch(val mean: Double, val rms: Double, val color: Int)
    private data class Pairing(val source: Patch, val glass: Patch)
    private data class Phase(val chrome: List<Pairing>, val menu: List<Pairing>, val toolbar: Rect)

    /** Average RGB plus brightness standard deviation in a narrow,
     * border/text-free patch. Source and material use same x coordinate;
     * source pre-open screenshot is real SurfaceFlinger, not DOM colors. */
    private fun patch(image: Bitmap, r: Rect): Patch {
        assertTrue("Patch outside actual image: $r",r.left >= 0 && r.top >= 0 &&
            r.right <= image.width && r.bottom <= image.height && r.width() >= 3 && r.height() >= 8)
        var n = 0; var sum = 0.0; var sq = 0.0; var rr=0L; var gg=0L; var bb=0L
        for (y in r.top until r.bottom) for (x in r.left until r.right) {
            val pixel = image.getPixel(x,y)
            val red=pixel ushr 16 and 255; val green=pixel ushr 8 and 255; val blue=pixel and 255
            val l=.2126*red+.7152*green+.0722*blue
            n++; sum+=l; sq+=l*l; rr+=red; gg+=green; bb+=blue
        }
        val mean = sum/n
        return Patch(mean,sqrt((sq/n-mean*mean).coerceAtLeast(0.0)),
            0xff000000.toInt() or ((rr/n).toInt() shl 16) or ((gg/n).toInt() shl 8) or (bb/n).toInt())
    }
    private fun chromePatches(image: Bitmap, address: Rect, web: Rect): List<Pairing> {
        val half = (density()*2).roundToInt().coerceAtLeast(2)
        val top = address.top + (.13*address.height()).roundToInt()
        val bottom = address.top + (.27*address.height()).roundToInt()
        // Clear row above entire toolbar, but identical synthetic x-band.
        val refBottom = minOf(address.top-(density()*14).roundToInt(),web.bottom)
        val refTop = refBottom-(density()*22).roundToInt()
        assertTrue("Unobscured page source must be real: web=$web address=$address",refTop >= web.top)
        return listOf(.28,.43,.57,.72).map { f ->
            val x=address.left+(address.width()*f).roundToInt()
            Pairing(patch(image,Rect(x-half,refTop,x+half,refBottom)),
                patch(image,Rect(x-half,top,x+half,bottom)))
        }
    }

    private fun menuPatches(before: Bitmap, after: Bitmap, panel: Rect, web: Rect): List<Pairing> {
        val d = density()
        val inset = (12*d).roundToInt()
        val half = (2*d).roundToInt().coerceAtLeast(2)
        val top = panel.top+(85*d).roundToInt()
        val bottom = panel.top+(115*d).roundToInt()
        assertTrue("Panel patch must correspond to actual unobscured source before open: panel=$panel web=$web",
            panel.height() > 140*d && top >= web.top && bottom <= web.bottom)
        return listOf(panel.left+inset,panel.right-inset).map { x ->
            val r=Rect(x-half,top,x+half,bottom)
            assertTrue(web.contains(r))
            Pairing(patch(before,r),patch(after,r))
        }
    }

    private fun capturePhase(name: String): Phase {
        val page = open(name)
        val address = bounds("browser-address")
        val web = webBounds(page)
        val toolbar = bounds("browser-toolbar")
        val pre = snapshot("glass-$name-page")
        try {
            val chrome = chromePatches(pre,address,web)
            val scrollBefore = main { page.scrollOffset }
            ui.onNodeWithContentDescription("Page actions").performTouchInput { click(center) }
            ui.onNodeWithTag("page-actions-compact").assertIsDisplayed()
            val compact = bounds("page-actions-panel")
            snapshot("glass-$name-compact").recycle()
            // Actual swipe from handle toward top, not a model setter. When
            // compact, only six genuine primary actions are initially exposed.
            val handle=bounds("page-actions-detent")
            assertTrue(device.swipe(handle.centerX(),handle.centerY(),handle.centerX(),
                (handle.centerY()-density()*155).roundToInt().coerceAtLeast(web.top+5),25))
            awaitRevisionMenuDetent(ui, true, compact.height().toFloat())
            await("actual expanded page actions and physical panel growth") {
                runCatching {
                    ui.onNodeWithTag("page-actions-expanded").assertIsDisplayed()
                    val panel = bounds("page-actions-panel")
                    panel.height() >= compact.height() + (48 * density()).roundToInt() &&
                        panel.top < compact.top
                }.getOrDefault(false)
            }
            ui.onNodeWithText("Show fewer page actions").assertIsDisplayed()
            val expanded=snapshot("glass-$name-expanded")
            try {
                val panel=bounds("page-actions-panel")
                assertEquals("Menu drag must not scroll underlying WebView",scrollBefore,main { page.scrollOffset })
                val menu=menuPatches(pre,expanded,panel,web)
                assertTrue(device.pressBack())
                awaitRevisionMenuDetent(ui, false, panel.height().toFloat())
                assertTrue(device.pressBack())
                await("menu dismissed") { ui.onAllNodesWithTag("page-actions-overlay").fetchSemanticsNodes().isEmpty() }
                return Phase(chrome,menu,toolbar)
            } finally { expanded.recycle() }
        } finally { pre.recycle() }
    }

    /** Color changes must correlate with the actual underlying source; a flat
     * fill fails, and merely transparent sharp content fails RMS attenuation.
     * Keep diagnostic numbers on failed runs as real pixel evidence. */
    private fun verifyMaterial(label: String, first: List<Pairing>, second: List<Pairing>, minimumPairs: Int) {
        assertEquals(first.size,second.size)
        var valid=0;var proven=0
        val rows=JSONArray()
        for (i in first.indices) {
            val a=first[i];val b=second[i]
            val delta=b.source.mean-a.source.mean
            val observed=b.glass.mean-a.glass.mean
            val validSource=abs(delta)>=110 && minOf(a.source.rms,b.source.rms)>=12
            val attenuation=a.glass.rms<=a.source.rms*.25+2 && b.glass.rms<=b.source.rms*.25+2
            val contrast=minOf(glassContrast(a.glass.color,parallaxLight.ink),
                glassContrast(b.glass.color,parallaxLight.ink))
            val correlated=abs(observed)>=8 && observed*delta>0
            if(validSource) valid++
            if(validSource && attenuation && correlated && contrast>=4.5) proven++
            rows.put(JSONObject().apply {
                put("patch",i);put("sourceA",a.source.mean);put("sourceB",b.source.mean);put("sourceDelta",delta)
                put("glassA",a.glass.mean);put("glassB",b.glass.mean);put("glassDelta",observed)
                put("sourceRmsA",a.source.rms);put("sourceRmsB",b.source.rms)
                put("glassRmsA",a.glass.rms);put("glassRmsB",b.glass.rms)
                put("validActualSource",validSource);put("sourceCorrelated",correlated)
                put("detailAttenuated",attenuation);put("minInkContrast",contrast)
            })
        }
        val result=JSONObject().put("surface",label).put("actualValidSourcePatches",valid)
            .put("provenGlassPatches",proven).put("required",minimumPairs).put("patches",rows)
        File(evidenceDirectory(),"$token-$label-pixels.json").writeText(result.toString(2))
        assertTrue("Fixture did not actually paint broad inversion and fine stripes: $result",valid>=minimumPairs)
        assertTrue("No native source-derived blur proof (flat/provider blank/incorrect spatial crop/transparent detail): $result",
            proven>=minimumPairs)
    }

    @Test fun nativeSourceDerivedChromeAndMenuAndFallbacks() {
        assertFalse(privateSession)
        await("normal current tab") { main { ui.activity.integration.current != null } }
        val p=current()
        main {
            p.library.set("Appearance","Light")
            p.library.set("Websites","Light")
            p.library.set("Force dark","Off")
            p.library.set("Local suggestions","Off")
        }
        await("fixed synthetic theme") { main {
            p.library.prefs.value["Appearance"]=="Light" &&
                p.library.prefs.value["Websites"]=="Light" &&
                p.library.prefs.value["Force dark"]=="Off" &&
                p.library.prefs.value["Local suggestions"]=="Off"
        } }
        device.executeShellCommand("dumpsys gfxinfo ${instrument.targetContext.packageName} reset")
        val a=capturePhase("a")
        val b=capturePhase("b")
        assertEquals("Source inversion must not move the actual toolbar",a.toolbar,b.toolbar)
        // Attempt/report BOTH surfaces even if one fails; preserve diagnostics.
        val chrome=runCatching { verifyMaterial("chrome",a.chrome,b.chrome,2) }
        val menu=runCatching { verifyMaterial("menu",a.menu,b.menu,1) }

        // Repeated actual user gestures with unchanged fixture followed by
        // navigation to the opposite pattern, not stale accepted pixels.
        repeat(3) {
            val page=current()
            val rect=webBounds(page)
            assertTrue(device.swipe(rect.centerX(),rect.top+rect.height()*3/4,
                rect.centerX(),rect.top+rect.height()/4,24))
            assertTrue(device.swipe(rect.centerX(),rect.top+rect.height()/4,
                rect.centerX(),rect.top+rect.height()*3/4,24))
            await("restored chrome") { runCatching {
                ui.onNodeWithTag("browser-toolbar").assertIsDisplayed();true
            }.getOrDefault(false) }
            ui.onNodeWithContentDescription("Page actions").performTouchInput { click(center) }
            ui.onNodeWithTag("page-actions-compact").assertIsDisplayed()
            device.pressBack()
            await("menu closed after repeat") { ui.onAllNodesWithTag("page-actions-overlay").fetchSemanticsNodes().isEmpty() }
        }
        val shortA=open("short-a")
        await("short-page safe reservation before sampling") {
            webBounds(shortA).bottom <= bounds("browser-address").top+2
        }
        val addrA=bounds("browser-address");val webA=webBounds(shortA)
        val sa=snapshot("glass-short-a")
        val fallbackA=try { chromePatches(sa,addrA,webA).map { it.glass } } finally { sa.recycle() }
        val shortB=open("short-b")
        await("fresh short-page safe reservation") {
            webBounds(shortB).bottom <= bounds("browser-address").top+2
        }
        val addrB=bounds("browser-address");val webB=webBounds(shortB)
        val sb=snapshot("glass-short-b")
        val fallbackB=try { chromePatches(sb,addrB,webB).map { it.glass } } finally { sb.recycle() }
        // Reservation must place short-document page surface above chrome.
        assertTrue("Short page did not reserve actual chrome region",webA.bottom <= addrA.top+2 && webB.bottom <= addrB.top+2)
        assertTrue("No page pixel lies behind short-page controls; old glass must not leak",
            fallbackA.zip(fallbackB).all { (x,y)->abs(x.mean-y.mean)<5 })
        ui.onNodeWithTag("browser-address").performTouchInput { click(center) }
        ui.onNodeWithTag("address-composer").assertIsDisplayed()
        await("actual native IME shown") { nativeKeyboardShown(device) }
        snapshot("glass-ime-neutral").recycle()
        device.pressBack()
        await("native editor dismissed") { ui.onAllNodesWithTag("address-composer").fetchSemanticsNodes().isEmpty() }

        // Actual lifecycle transition, never screenshot launcher/background.
        val preserved=main { shortB.address }
        assertTrue(device.pressHome())
        await("normal app backgrounded") { !nativeBrowserActivityMatches(frontActivity(), "MainActivity") &&
            main { !ui.activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) } }
        device.executeShellCommand("am start -n ${instrument.targetContext.packageName}/.MainActivity")
        await("normal app resumed") { nativeBrowserActivityMatches(frontActivity(), "MainActivity") &&
            main { ui.activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) } }
        assertEquals("Return to same synthetic document",preserved,current().address)
        ui.onNodeWithTag("browser-address").assertIsDisplayed()
        snapshot("glass-resumed-short").recycle()

        // Private-mode no-screenshot acceptance. Actual private activity /
        // secure window and separate process are also covered exhaustively in
        // AdversarialAcceptanceTest.privateProcessIsolationAndReset.
        ui.onNodeWithContentDescription("Page actions").performTouchInput { click(center) }
        chooseExpandedAction(ui,"Private browsing")
        try {
            await("private process foreground") { nativeBrowserActivityMatches(frontActivity(), "PrivateActivity") }
            assertFalse("Private process never exposes normal Settings",device.hasObject(By.text("Settings")))
            val windows=device.executeShellCommand("dumpsys window windows")
            val privateWindow=windows.split(Regex("(?m)^\\s*Window #")).firstOrNull {
                it.lineSequence().first().contains(".PrivateActivity")
            }.orEmpty()
            val flags=Regex("fl=0x([0-9a-fA-F]+)").find(privateWindow)?.groupValues?.get(1)?.toLongOrNull(16)
            assertTrue("Private window secure, never take a screenshot",privateWindow.contains(Regex("\\bSECURE\\b")) ||
                flags!=null && (flags and 0x2000L) != 0L)
        } finally {
            if(nativeBrowserActivityMatches(frontActivity(), "PrivateActivity")) {
                if (!runCatching { nativeChooseEndPrivate(device) }.isSuccess) device.pressBack()
                await("normal foreground restored") { nativeBrowserActivityMatches(frontActivity(), "MainActivity") }
            }
        }
        File(evidenceDirectory(),"$token-glass-framestats.txt")
            .writeText(device.executeShellCommand("dumpsys gfxinfo ${instrument.targetContext.packageName} framestats"))
        // Do not turn a failed pixel assertion into a provider pass.
        chrome.getOrThrow()
        menu.getOrThrow()
    }
}
