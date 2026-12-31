package dev.parallax.browser

import android.annotation.SuppressLint
import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import android.os.Bundle
import android.webkit.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.unit.IntRect
import kotlin.math.roundToInt
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import kotlin.math.abs
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.*
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.*
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

open class MainActivity : ComponentActivity() {
    val integration = Integration(this)
    // One-shot UI-only request. Never carry query/address text between modes.
    internal var blankEditorRequested by mutableStateOf(false)
        private set
    internal fun requestBlankEditor() {
        integration.webActionsAllowed = false
        blankEditorRequested = true
    }
    internal fun consumeBlankEditorRequest() { blankEditorRequested = false }
    override fun onResume() {
        super.onResume()
        (application as BrowserApp).cleanAbandonedSessions()
    }
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }
    private fun receive(intent: android.content.Intent) {
        if (!privateSession && intent.action == NORMAL_EDITOR_REQUEST && intent.data == null) {
            intent.action = null
            requestBlankEditor()
            return
        }
        if (!privateSession && intent.action == android.content.Intent.ACTION_VIEW) {
            val uri = intent.data ?: return
            // External links never silently repair malformed or insecure input.
            val target = httpsUrl(uri.toString())
            if (target != null) integration.incoming = target
            else message("Only valid HTTPS links are supported")
        }
    }
    override fun onDestroy() {
        integration.dispose()
        super.onDestroy()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!privateSession) LauncherIconController.reconcile(this)
        if (savedInstanceState == null) receive(intent)
        Filters.refresh(applicationContext)
        enableEdgeToEdge()
        setContent {
            val preferences by Library.get(this).prefs.collectAsState()
            val dark = privateSession || darkMode(preferences["Appearance"], isSystemInDarkTheme())
            ParallaxTheme(dark) {
                val selection = browserSelection(dark)
                CompositionLocalProvider(
                    LocalBrowserSelection provides selection,
                    LocalTextSelectionColors provides selection.selectionColors
                ) {
                    Browser(lifecycle, dark)
                }
            }
        }
    }
}

private class BrowserWebView(context: Context) : WebView(context) {
    // WebView's logical scroll range can be a few pixels beyond the final CSS position.
    fun nearVerticalEnd(): Boolean {
        val remaining = computeVerticalScrollRange() - computeVerticalScrollExtent() - computeVerticalScrollOffset()
        return !canScrollVertically(1) || (scrollY > 0 && remaining <= 3 * resources.displayMetrics.density)
    }

    // Distinguish real content growth from the scroll range introduced by our
    // temporary short-document chrome reservation.
    fun documentBeyondReservation(inset: Int): Boolean =
        computeVerticalScrollRange() > computeVerticalScrollExtent() + inset +
            3 * resources.displayMetrics.density
}

@SuppressLint("SetJavaScriptEnabled")
class Page(private val context: Context, val library: Library, val initial: Tab = Tab()) {
    @Volatile var site = android.net.Uri.parse(initial.url).host.orEmpty()
    fun filtering() = library.prefs.value["Blocking"] != "Off" &&
        library.prefs.value["Block on $site"] != "Off"
    val id = initial.id
    val integration = (context as MainActivity).integration
    var touched by mutableLongStateOf(initial.touched)
    var address by mutableStateOf(httpsUrl(initial.url).orEmpty())
    var title by mutableStateOf(initial.title)
    var icon by mutableStateOf<android.graphics.Bitmap?>(null)
    var desktop by mutableStateOf(false)
    var progress by mutableIntStateOf(if (address.isBlank()) 100 else 0)
    var scrollOffset by mutableIntStateOf(0)
    var compact by mutableStateOf(false)
    var atDocumentEnd by mutableStateOf(false)
        private set
    var back by mutableStateOf(false)
    var forward by mutableStateOf(false)
    var live by mutableStateOf<WebView?>(null)
        private set
    internal var navigation by mutableStateOf(NavigationState().begin(address))
        private set
    val rendererLost get() = navigation.failure == NavigationFailure.RendererGone
    val stopped get() = navigation.phase == NavigationPhase.Stopped
    var webDark = false

    private var defaultAgent = ""
    private var generation by mutableLongStateOf(0L)
    internal val visualGeneration: Long get() = generation
    // Called on Main before provider access and again after every asynchronous
    // visual result. A URL alone cannot distinguish a reloaded/replaced view.
    internal fun ownsVisualDocument(view: WebView, stamp: Long): Boolean =
        live === view && generation == stamp && navigation.phase == NavigationPhase.Ready
    private var historyToken = library.historyToken()
    private var pendingHistoryToken: Long? = null
    // A main-frame redirect for the explicit pending request, never a stale
    // unrelated restore. Evidence is bound to this Page's live-view generation.
    private var earlyRedirect: Pair<Long, String>? = null

    fun snapshot(active: Boolean, index: Int) = Tab(id, address, title, active, touched, index)

    private fun update(next: NavigationState) {
        navigation = next
        address = next.url
        if (next.phase != NavigationPhase.Loading) progress = 100
        if (next.phase == NavigationPhase.Failed || next.phase == NavigationPhase.Stopped) {
            compact = false
            atDocumentEnd = false
        }
    }

    private fun begin(target: String) {
        integration.documentChanged(this)
        generation += 1
        pendingHistoryToken = null
        earlyRedirect = null
        historyToken = library.historyToken()
        val next = NavigationState().begin(target)
        if (documentKey(address) != documentKey(next.url)) title = ""
        if (httpsOrigin(address) != httpsOrigin(next.url)) icon = null
        update(next)
        if (next.phase == NavigationPhase.Loading) progress = 0
        compact = false
        atDocumentEnd = false
        scrollOffset = 0
    }

    private fun fail(next: NavigationState) {
        if (next == navigation) return
        integration.documentChanged(this)
        generation += 1
        pendingHistoryToken = null
        update(next)
    }

    private fun ensureCreated(): WebView? {
        live?.let { return it }
        return try {
            create().also { live = it }
        } catch (_: RuntimeException) {
            fail(navigation.fail(NavigationFailure.ProviderUnavailable))
            null
        }
    }

    private fun load(view: WebView, target: String) {
        if (view !== live || httpsUrl(target) == null) return
        try {
            view.loadUrl(target)
        } catch (_: RuntimeException) {
            fail(navigation.fail(NavigationFailure.ProviderUnavailable))
            release()
        }
    }

    /** UI uses this nullable accessor, not web, when the provider is unavailable.
     * Restored/evicted tabs create and load once on selection, never for blank home. */
    internal fun prepareView(): WebView? {
        if (library.siteDataStatus.value.running) return null
        live?.let { return it }
        if (navigation.phase == NavigationPhase.Failed || navigation.phase == NavigationPhase.Stopped) return null
        val target = address
        val view = ensureCreated() ?: return null
        if (target.isNotEmpty()) {
            begin(target)
            load(view, target)
        }
        return live
    }

    /** Existing instrumentation API. UI never calls this to construct a view. */
    val web: WebView get() = live ?: prepareView() ?: error("WebView unavailable; use Retry")

    fun release(rendererGone: Boolean = false): Boolean {
        val view = live ?: return true
        integration.documentChanged(this)
        generation += 1
        pendingHistoryToken = null
        live = null // No callbacks may mutate the tab after its owner is detached.
        back = false
        forward = false
        runCatching { (view.parent as? android.view.ViewGroup)?.removeView(view) }
        if (!rendererGone) runCatching { view.stopLoading() }
        runCatching { view.webChromeClient = null }
        runCatching { view.webViewClient = WebViewClient() }
        return runCatching { view.destroy() }.isSuccess
    }

    fun open(url: String) {
        if (library.siteDataStatus.value.running) return
        val target = httpsUrl(url)
        if (target == null) {
            fail(navigation.fail(NavigationFailure.InsecureAddress))
            return
        }
        begin(target)
        ensureCreated()?.let { load(it, target) }
    }

    fun reload() {
        if (library.siteDataStatus.value.running) return
        val target = httpsUrl(address)
        if (target != null) {
            // Reuse a working view for HTTP/network errors and history. A dead
            // or unavailable renderer gets a new view via open().
            val view = live
            val same = view != null && documentKey(view.url.orEmpty()) == documentKey(target)
            begin(target)
            if (same && view != null) {
                try { view.reload() } catch (_: RuntimeException) {
                    fail(navigation.fail(NavigationFailure.ProviderUnavailable)); release()
                }
            } else ensureCreated()?.let { load(it, target) }
        } else if (navigation.phase == NavigationPhase.Failed) {
            integration.documentChanged(this)
            generation += 1
            update(NavigationState())
            // Retry provider availability without an arbitrary network request.
            ensureCreated()
        }
    }

    fun stop() {
        val next = navigation.stop()
        if (next == navigation) return
        integration.documentChanged(this)
        generation += 1
        pendingHistoryToken = null
        update(next)
        runCatching { live?.stopLoading() }
        live?.let(::syncControls)
    }

    fun goBack() = moveInHistory(-1)
    fun goForward() = moveInHistory(1)
    private fun moveInHistory(step: Int) {
        val view = live ?: return
        val history = runCatching { view.copyBackForwardList() }.getOrNull() ?: return
        val index = history.currentIndex + step
        if (index !in 0 until history.size) return
        val target = httpsUrl(history.getItemAtIndex(index)?.url.orEmpty()) ?: return
        if (navigation.phase == NavigationPhase.Ready) {
            // History may be a JS/fragment change with no new page-start event.
            // Invalidate approvals immediately, but leave Ready until a real start.
            integration.documentChanged(this)
            pendingHistoryToken = library.historyToken()
        } else begin(target)
        try {
            view.goBackOrForward(step)
        } catch (_: RuntimeException) {
            fail(navigation.fail(NavigationFailure.ProviderUnavailable))
            release()
        }
    }

    fun toggleDesktop() {
        val view = live ?: return
        if (navigation.phase == NavigationPhase.Failed) return
        desktop = !desktop
        view.settings.apply {
            userAgentString = if (desktop) defaultAgent.replace(Regex("\\(Linux[^)]*\\)"), "(X11; Linux x86_64)").replace(" Mobile", "") else defaultAgent
            useWideViewPort = desktop
            loadWithOverviewMode = desktop
        }
        reload()
    }

    private fun syncControls(view: WebView) {
        if (view !== live) return
        back = runCatching { view.canGoBack() }.getOrDefault(false)
        forward = runCatching { view.canGoForward() }.getOrDefault(false)
    }

    fun progressChanged(view: WebView, value: Int) {
        if (view !== live) return
        if (navigation.phase == NavigationPhase.Loading) progress = value.coerceIn(0, 99)
        syncControls(view)
    }

    private fun finishVisit(view: WebView, next: NavigationState) {
        if (view !== live || next == navigation) return
        update(next)
        syncControls(view)
        if (!navigation.canRecordVisit) return
        title = view.title.orEmpty()
        library.recordVisit(Link(HISTORY_KIND, address, title), historyToken)
        navigation = navigation.recordVisit()
        if (filtering() && Filters.rules.selectors.isNotEmpty()) {
            // Only simple class and ID selectors survive parsing.
            val css = Filters.rules.selectors.joinToString(",") + "{display:none!important}"
            runCatching { view.evaluateJavascript("(()=>{const s=document.createElement('style');s.textContent='$css';document.head?.append(s)})()", null) }
        }
    }

    private fun create(): BrowserWebView {
        val owner = BrowserWebView(themedContext(context, webDark))
        try {
            return owner.apply {
                var anchor = 0
                setOnScrollChangeListener { _, _, y, _, previous ->
                    if (live !== this) return@setOnScrollChangeListener
                    scrollOffset = y
                    atDocumentEnd = nearVerticalEnd()
                    post { if (live === this) atDocumentEnd = nearVerticalEnd() }
                    val distance = 32 * resources.displayMetrics.density
                    if (y <= 0 || y < anchor - distance) compact = false
                    else if (y > anchor + distance) compact = true
                    anchor = if (compact) maxOf(y, previous, anchor) else minOf(y, previous, anchor)
                }
                if (privateSession) {
                    settings.cacheMode = WebSettings.LOAD_NO_CACHE
                    importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                }
                settings.apply {
                    safeBrowsingEnabled = true
                    defaultAgent = userAgentString
                    setSupportMultipleWindows(true)
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    builtInZoomControls = true
                    displayZoomControls = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                }
                webViewClient = object : WebViewClient() {
                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        if (view === live) {
                            fail(navigation.fail(NavigationFailure.RendererGone))
                            release(rendererGone = true)
                        }
                        return true
                    }

                    override fun onPageStarted(view: WebView, url: String?, icon: android.graphics.Bitmap?) {
                        if (view !== live || url == null || (url == "about:blank" && address.isBlank())) return
                        if (navigation.phase == NavigationPhase.Failed || navigation.phase == NavigationPhase.Stopped) {
                            view.stopLoading()
                            return
                        }
                        val candidate = httpsUrl(url)
                        val pending = navigation.phase == NavigationPhase.Loading && !navigation.started
                        val early = pending && candidate != null &&
                            ((earlyRedirect == (generation to candidate)) ||
                             (navigation.matchesLoad(view.originalUrl) &&
                                documentKey(candidate)?.substringBefore('#') ==
                                    view.url?.let(::documentKey)?.substringBefore('#')))
                        val next = navigation.start(url, confirmedEarlyRedirect = early)
                        // A superseded automatic restore can deliver a main-frame
                        // start on this same view after a newer explicit begin.
                        // Reject it before mutating title, host, epoch or address.
                        if (next == navigation) return
                        if (next.phase == NavigationPhase.Failed) {
                            fail(next)
                            view.stopLoading()
                            return
                        }
                        val target = next.url
                        earlyRedirect = null
                        integration.documentChanged(this@Page)
                        generation += 1
                        if (navigation.phase != NavigationPhase.Loading) {
                            historyToken = pendingHistoryToken ?: library.historyToken()
                        }
                        pendingHistoryToken = null
                        if (documentKey(address) != documentKey(target)) this@Page.title = ""
                        val nextSite = android.net.Uri.parse(target).host.orEmpty()
                        if (site != nextSite) this@Page.icon = null
                        site = nextSite
                        update(next)
                        this@Page.progress = 0
                        view.configureDarkening(library.prefs.value, nextSite)
                        compact = false
                        atDocumentEnd = false
                        anchor = 0
                        syncControls(view)
                    }

                    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: android.net.http.SslError) {
                        handler.cancel() // Never allow overriding certificate verification.
                        if (view === live) fail(navigation.failMainFrame(error.url, NavigationFailure.Certificate))
                    }

                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (view !== live || !request.isForMainFrame) return
                        val reason = when (error.errorCode) {
                            WebViewClient.ERROR_HOST_LOOKUP -> NavigationFailure.Dns
                            WebViewClient.ERROR_TIMEOUT -> NavigationFailure.Timeout
                            WebViewClient.ERROR_FAILED_SSL_HANDSHAKE -> NavigationFailure.Certificate
                            WebViewClient.ERROR_UNSUPPORTED_SCHEME -> NavigationFailure.InsecureAddress
                            else -> NavigationFailure.Network
                        }
                        fail(navigation.failMainFrame(request.url.toString(), reason))
                        syncControls(view)
                    }

                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                        if (view !== live || !request.isForMainFrame || response.statusCode < 400) return
                        fail(navigation.failMainFrame(request.url.toString(), NavigationFailure.Http, response.statusCode))
                        syncControls(view)
                    }

                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                        // shouldOverride does not cover every POST/initial request.
                        // Never issue an insecure/credential-bearing main-frame navigation.
                        if (request.isForMainFrame && httpsUrl(request.url.toString()) == null) {
                            return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(),
                                java.io.ByteArrayInputStream(byteArrayOf()))
                        }
                        val host = request.url.host ?: return null
                        if (!request.isForMainFrame && filtering() && host != site && Filters.rules.blocked(host, site)) {
                            return WebResourceResponse("text/plain", "utf-8", java.io.ByteArrayInputStream(byteArrayOf()))
                        }
                        return null
                    }

                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        if (view !== live) return true
                        val raw = request.url.toString()
                        val target = httpsUrl(raw)
                        if (request.isForMainFrame && navigation.phase == NavigationPhase.Loading &&
                            !navigation.started && !navigation.matchesLoad(raw)) {
                            // Only the current explicit request's verified
                            // redirect may change its pending first-load target.
                            // A late unrelated link/restore callback must not
                            // launch another navigation or fail the new one.
                            val redirectsCurrent = request.isRedirect &&
                                (navigation.matchesLoad(view.originalUrl) || navigation.matchesLoad(view.url))
                            if (!redirectsCurrent) return true
                            if (target != null) earlyRedirect = generation to target
                        }
                        if (target != null) {
                            if (request.isForMainFrame) {
                                if (navigation.phase == NavigationPhase.Failed || navigation.phase == NavigationPhase.Stopped) {
                                    if (!request.hasGesture()) return true
                                    begin(target)
                                } else {
                                    integration.documentChanged(this@Page)
                                    // Keep the source address until a real main-frame start.
                                    // Attachments can trigger onDownloadStart without one.
                                    if (navigation.phase != NavigationPhase.Loading) pendingHistoryToken = library.historyToken()
                                }
                            }
                            return false
                        }
                        if (request.isForMainFrame) {
                            if (request.url.scheme in setOf("tel", "mailto", "geo", "sms") && request.hasGesture()) {
                                integration.external(this@Page, view, request.url)
                            } else if (request.url.scheme.equals("http", true) || request.url.scheme.equals("https", true)) {
                                fail(navigation.fail(NavigationFailure.InsecureAddress))
                            }
                        }
                        return true
                    }

                    override fun doUpdateVisitedHistory(view: WebView, url: String?, reload: Boolean) {
                        if (view !== live) return
                        syncControls(view)
                        // Same-document updates have no start/commit callback. Defer
                        // one main-loop turn so a true main-frame start wins first.
                        val stamp = generation
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            if (view !== live || generation != stamp) return@post
                            val next = navigation.sameDocument(url, view.url, reload)
                            if (next != navigation) {
                                integration.documentChanged(this@Page)
                                generation += 1
                                historyToken = pendingHistoryToken ?: library.historyToken()
                                pendingHistoryToken = null
                                finishVisit(view, next)
                            }
                        }
                    }

                    override fun onPageCommitVisible(view: WebView, url: String?) {
                        if (view === live) finishVisit(view, navigation.commit(url, view.url))
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        if (view !== live) return
                        finishVisit(view, navigation.finish(url, view.url))
                        syncControls(view)
                        if (navigation.phase == NavigationPhase.Loading && navigation.finished && !navigation.committed) {
                            // Some providers don't emit a separate commit-visible
                            // event for a replacement document. A generation-bound
                            // visual state callback proves the finished DOM is ready
                            // to render without trusting progress alone.
                            val stamp = generation
                            view.postVisualStateCallback(stamp, object : WebView.VisualStateCallback() {
                                override fun onComplete(requestId: Long) {
                                    if (view === live && generation == stamp)
                                        finishVisit(view, navigation.commit(url, view.url))
                                }
                            })
                        }
                    }
                }
                webChromeClient = integration.chrome(this@Page, owner)
                setDownloadListener { url, _, disposition, type, _ ->
                    integration.download(this@Page, owner, url, disposition, type)
                }
            }
        } catch (error: RuntimeException) {
            runCatching { owner.destroy() }
            throw error
        }
    }
}

private enum class BrowserPanel { Settings, History }

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Browser(lifecycle: Lifecycle, darkTheme: Boolean) {
    val context = LocalContext.current
    val library = remember { Library.get(context) }
    val prefs by library.prefs.collectAsState()
    val siteData by library.siteDataStatus.collectAsState()
    val webDark = darkMode(prefs["Websites"], isSystemInDarkTheme())
    var restoreAttempt by remember { mutableIntStateOf(0) }
    val restored by produceState<Result<List<Tab>>?>(null, restoreAttempt) {
        value = null
        value = try {
            Result.success(library.restore())
        } catch (canceled: kotlinx.coroutines.CancellationException) {
            throw canceled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }
    val storageIssue by library.storageIssue.collectAsState()
    LaunchedEffect(storageIssue) {
        storageIssue?.let { (context as MainActivity).message(it) }
    }
    val saved = restored?.getOrNull() ?: run {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.Center) {
            if (restored?.isFailure == true) Column(
                Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Couldn’t restore your tabs", style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground)
                Text("Your saved tabs have not been replaced. Try opening them again.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = { restoreAttempt += 1 }) { Text("Retry") }
            } else Text("Parallax", color = MaterialTheme.colorScheme.onBackground,
                style = MaterialTheme.typography.headlineLarge)
        }
        return
    }
    val pages = remember { saved.map { Page(context, library, it) }.toMutableStateList() }
    var page by remember { mutableStateOf(pages.find { it.initial.active } ?: pages.first()) }
    val bridge = (context as MainActivity).integration
    var overview by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf<BrowserPanel?>(null) }
    var editor by remember { mutableStateOf<BrowserEditor?>(null) }
    var editorSerial by remember { mutableLongStateOf(0L) }
    var menuVisible by remember { mutableStateOf(false) }
    var menuBounds by remember { mutableStateOf<IntRect?>(null) }
    var viewportBounds by remember { mutableStateOf<IntRect?>(null) }
    var chromeBounds by remember { mutableStateOf<IntRect?>(null) }
    var overviewPreview by remember { mutableStateOf<TabPreview?>(null) }
    var switchingMode by remember { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    val activity = context as MainActivity
    val errorPage = page.navigation.phase == NavigationPhase.Failed || page.stopped
    SideEffect {
        bridge.current = page
        // Native permission/file/SAF results can legitimately return after an
        // Activity pause. Integration.capture already gates new requests on
        // RESUMED. Don't cancel an existing approved flight merely because its
        // native UI paused the activity. An explicit mode switch is different.
        bridge.webActionsAllowed = !switchingMode && !activity.blankEditorRequested && !siteData.running &&
            !overview && panel == null && editor == null && !menuVisible && !errorPage
    }
    fun selectPage(next: Page) {
        if (library.siteDataStatus.value.running) return
        if (page !== next) { editor = null; menuVisible = false }
        bridge.current = next // Fence permissions immediately, before recomposition.
        page = next
    }
    fun showOverview() {
        overviewPreview = if (resumed && !privateSession && editor == null && panel == null &&
            bridge.fullscreen == null && activity.hasWindowFocus()) captureCurrentTabPreview(page) else null
        bridge.webActionsAllowed = false
        menuVisible = false
        editor = null
        overview = true
    }
    fun showPanel(next: BrowserPanel) {
        bridge.webActionsAllowed = false; menuVisible = false; editor = null
        overviewPreview = null; panel = next
    }
    fun showEditor(purpose: EditorPurpose, initialText: String = "", selectAll: Boolean = false,
                   typed: Boolean = false) {
        if (!resumed || switchingMode || library.siteDataStatus.value.running || bridge.fullscreen != null) return
        bridge.webActionsAllowed = false
        menuVisible = false
        page.compact = false
        editorSerial += 1
        editor = BrowserEditor(editorSerial, page.id, purpose, initialText, selectAll, typed)
    }
    fun showSearch() { showEditor(EditorPurpose.NewTab) }

    fun openFromSearch(entry: BrowserEditor, address: String?) {
        if (editor?.id != entry.id || page.id != entry.pageId || library.siteDataStatus.value.running ||
            !resumed || (address != null && httpsUrl(address) != address)) return
        if (entry.purpose == EditorPurpose.EditPage) {
            if (address == null) return
            editor = null
            page.open(address)
        } else {
            editor = null
            bridge.exitVideo()
            overview = false
            overviewPreview = null
            val tab = Page(context, library).also { it.webDark = webDark; pages.add(it) }
            selectPage(tab)
            address?.let(tab::open)
        }
    }
    fun switchMode(entry: BrowserEditor) {
        if (editor?.id != entry.id || page.id != entry.pageId || !resumed || switchingMode ||
            library.siteDataStatus.value.running || android.os.Build.VERSION.SDK_INT < 28) return
        switchingMode = true
        bridge.webActionsAllowed = false
        editor = null
        menuVisible = false
        overviewPreview = null
        try {
            if (privateSession) context.returnToNormalBrowser(focusEditor = true)
            else context.openPrivateBrowser(focusEditor = true)
        } catch (_: RuntimeException) {
            switchingMode = false
            activity.message("Couldn’t switch browsing mode. Try again.")
        }
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> { resumed = true; switchingMode = false }
                Lifecycle.Event.ON_PAUSE -> {
                    resumed = false
                    editor = null
                    menuVisible = false
                    menuBounds = null
                    overviewPreview = null
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); bridge.webActionsAllowed = false }
    }
    LaunchedEffect(activity.blankEditorRequested, resumed, siteData.running) {
        if (activity.blankEditorRequested && resumed && !siteData.running) {
            // The eye explicitly requests a fresh composer even if the retained
            // destination task was previously left while playing fullscreen video.
            bridge.exitVideo()
            activity.consumeBlankEditorRequest()
            panel = null
            overview = false
            overviewPreview = null
            showSearch() // Always empty; no query or URL passed across tasks.
        }
    }

    LaunchedEffect(bridge.incoming, bridge.popup, siteData.running) {
        if (library.siteDataStatus.value.running) return@LaunchedEffect
        val incoming = bridge.incoming
        val url = incoming ?: bridge.consumePopup() ?: return@LaunchedEffect
        bridge.exitVideo()
        if (incoming != null) bridge.incoming = null
        if (page.address.isNotEmpty() || errorPage) {
            val tab = Page(context, library).also { it.webDark = webDark; pages.add(it) }
            selectPage(tab)
        }
        overview = false
        overviewPreview = null
        panel = null
        editor = null
        menuVisible = false
        menuBounds = null
        page.open(url)
    }
    LaunchedEffect(page, webDark, panel, overview, siteData.running) {
        if (page.webDark != webDark && page.live != null) page.release()
        page.webDark = webDark
        if (!library.siteDataStatus.value.running && panel == null && !overview && page.address.isNotBlank() &&
            page.navigation.phase != NavigationPhase.Failed && !page.stopped) page.prepareView()
    }
    LaunchedEffect(page) {
        page.touched = System.currentTimeMillis()
        pages.filter { it != page && it.live != null }.sortedByDescending { it.touched }
            .drop(3).forEach { it.release() }
    }
    LaunchedEffect(Unit) {
        snapshotFlow { pages.mapIndexed { i, tab -> tab.snapshot(tab == page, i) } }
            .collect { library.persist(it) }
    }
    DisposableEffect(Unit) {
        val trim = object : android.content.ComponentCallbacks2 {
            override fun onConfigurationChanged(c: android.content.res.Configuration) = Unit
            override fun onLowMemory() = onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
            override fun onTrimMemory(level: Int) {
                if (level >= 10) {
                    overviewPreview = null
                    pages.filter { it !== page }.forEach { it.release() }
                }
            }
        }
        context.registerComponentCallbacks(trim)
        onDispose {
            context.unregisterComponentCallbacks(trim)
            pages.forEach { it.release() }
        }
    }
    BackHandler(siteData.running || editor != null || menuVisible || panel != null || overview || page.back || privateSession) {
        when {
            siteData.running -> Unit
            editor != null -> editor = null
            menuVisible -> menuVisible = false
            panel != null -> panel = null
            overview -> { overview = false; overviewPreview = null }
            page.back -> page.goBack()
            privateSession -> {
                switchingMode = true
                bridge.webActionsAllowed = false
                runCatching { context.returnToNormalBrowser() }.onFailure {
                    switchingMode = false
                    activity.message("Couldn’t switch browsing mode. Try again.")
                }
            }
        }
    }
    val edgeWeb = !siteData.running && panel == null && !overview && !errorPage && page.address.isNotEmpty() && page.live != null
    val safeSides = WindowInsetsSides.Horizontal
    // A tall (three-button) system navigation area must never cover webpage
    // touches; gesture navigation continues the original edge-to-edge layout.
    val navDensity = LocalDensity.current
    val tallNavigation = WindowInsets.navigationBars.getBottom(navDensity) >
        with(navDensity) { 32.dp.roundToPx() }
    // Keep the actual first page row and fixed controls below clock/cutout
    // pixels. The native system edge samples only coarse colours from that row
    // so it still appears continuous; no DOM modification or hidden heading.
    // Private browsing reserves both edges rather than sampling its content.
    val safeArea = WindowInsets.safeDrawing.only(
        if (edgeWeb && !privateSession && !tallNavigation) safeSides + WindowInsetsSides.Top
        else safeSides + WindowInsetsSides.Top + WindowInsetsSides.Bottom
    )
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val glass = rememberFrostController(page, page.visualGeneration,
        eligible = resumed && !switchingMode && !activity.blankEditorRequested && !siteData.running &&
            !overview && panel == null &&
            editor == null && !errorPage && !privateSession && bridge.fullscreen == null &&
            page.address.isNotEmpty() && !page.compact && !page.atDocumentEnd,
        menuOpen = menuVisible, chromeBounds = chromeBounds)
    fun closeMenu() { menuVisible = false; menuBounds = null }
    fun openPrivateFromMenu() {
        if (privateSession || android.os.Build.VERSION.SDK_INT < 28 || switchingMode || !resumed) return
        switchingMode = true
        bridge.webActionsAllowed = false
        overviewPreview = null
        closeMenu()
        try { activity.openPrivateBrowser() }
        catch (_: RuntimeException) {
            switchingMode = false
            activity.message("Couldn’t open private browsing. Try again.")
        }
    }
    fun openMenu() {
        if (!resumed || switchingMode || editor != null || siteData.running || overview || panel != null) return
        val viewport = viewportBounds
        val chrome = chromeBounds
        val rect = if (viewport != null && chrome != null) menuPanelBounds(viewport, chrome,
            navDensity.density, rtl) else null
        menuBounds = rect
        glass.prepareMenu(rect)
        bridge.webActionsAllowed = false
        menuVisible = true
    }
    LaunchedEffect(viewportBounds, chromeBounds) {
        // Rotation/size changes invalidate a window-space atlas and panel
        // position. Do not stretch an old snapshot into a new overlay.
        if (menuVisible) {
            val viewport = viewportBounds
            val chrome = chromeBounds
            val rect = if (viewport != null && chrome != null)
                menuPanelBounds(viewport, chrome, navDensity.density, rtl) else null
            if (rect != menuBounds) { glass.invalidate(); menuBounds = rect }
        }
    }
    LaunchedEffect(siteData.running) {
        if (siteData.running) { editor = null; closeMenu(); overviewPreview = null }
    }
    val outer = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
    Box(outer) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(safeArea).imePadding().onGloballyPositioned {
            val r = it.boundsInWindow()
            val next = IntRect(r.left.roundToInt(), r.top.roundToInt(), r.right.roundToInt(), r.bottom.roundToInt())
            if (next != viewportBounds) viewportBounds = next
        }) {
        // Menu/composer are siblings of this browser underlay, so keyboard and
        // TalkBack cannot act on an obscured page or toolbar through the overlay.
        Box(Modifier.fillMaxSize().then(if (menuVisible || editor != null)
            Modifier.clearAndSetSemantics { invisibleToUser() } else Modifier)) {
        if (panel == BrowserPanel.Settings) {
            BrowserSettings(page, onBack = { if (!siteData.running) panel = null },
                siteData = siteData, onClearSiteData = {
                    bridge.webActionsAllowed = false
                    library.clearRegularSiteData(pages.toList())
                })
        } else if (siteData.running) {
            // If the Activity was recreated during asynchronous provider
            // deletion, avoid recreating or displaying any live document.
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Clearing site data…", style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground)
            }
        } else if (panel == BrowserPanel.History) {
            BrowserHistory(library, onBack = { panel = null }, onOpen = { address ->
                httpsUrl(address)?.let { validated ->
                    panel = null
                    page.open(validated)
                }
            })
        } else if (overview) {
            Cards(pages, page, select = {
                selectPage(it)
                overview = false
                overviewPreview = null
            }, add = ::showSearch, close = closeTab@ { removed ->
                val index = pages.indexOf(removed)
                if (index < 0) return@closeTab
                overviewPreview = null
                pages.remove(removed)
                if (pages.isEmpty()) pages.add(Page(context, library))
                if (page == removed) selectPage(pages[index.coerceAtMost(pages.lastIndex)])
                removed.release()
                if (pages.size == 1 && page.address.isBlank()) overview = false
            }, reorder = { tab, step -> Snapshot.withMutableSnapshot { pages.moveTabBy(tab, step) } },
                preview = overviewPreview)
        } else key(page, webDark) {
            val web = page.live
            if (!errorPage && web != null && page.address.isNotEmpty()) {
                DisposableEffect(web, menuVisible, editor != null) {
                    val previous = web.importantForAccessibility
                    if (menuVisible || editor != null)
                        web.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    onDispose { if (page.live === web) web.importantForAccessibility = previous }
                }
                LaunchedEffect(prefs, page.address, web) {
                    if (page.live === web) web.configureDarkening(prefs, android.net.Uri.parse(page.address).host)
                }
                DisposableEffect(page, web, lifecycle) {
                    val current = page
                    val observer = LifecycleEventObserver { _, event ->
                        if (current.live === web) {
                            when (event) {
                                Lifecycle.Event.ON_RESUME -> web.onResume()
                                Lifecycle.Event.ON_PAUSE -> web.onPause()
                                else -> Unit
                            }
                            if (event == Lifecycle.Event.ON_RESUME || event == Lifecycle.Event.ON_PAUSE) {
                                if (web.context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
                                    android.util.Log.d("ParallaxLifecycle", "WebView $event")
                            }
                        }
                    }
                    lifecycle.addObserver(observer)
                    onDispose {
                        lifecycle.removeObserver(observer)
                        if (current.live === web) web.onPause()
                    }
                }
            }
            when {
                errorPage -> Box(Modifier.fillMaxSize().padding(bottom = 88.dp)) {
                    ParallaxPageError(page.navigation.failure, displayHost(page.address).orEmpty(),
                        page.navigation.httpStatus, onRetry = page::reload, onTabs = ::showOverview)
                }
                page.address.isEmpty() -> StartPage(page, artUncovered = editor == null && !menuVisible && resumed)
                web != null -> key(web) { WebContent(page, web) }
                else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Opening page…", color = MaterialTheme.colorScheme.onBackground)
                }
            }
            key(page.address.isEmpty()) {
                val barModifier = if (edgeWeb) Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                else Modifier.align(Alignment.BottomCenter)
                Bar(page, barModifier, glass.chromeSample, tabCount = pages.size,
                    editing = editor != null, menu = menuVisible,
                    onMenu = ::openMenu,
                    onBounds = { next -> if (next != chromeBounds) chromeBounds = next },
                    showTabs = ::showOverview,
                    newTab = ::showSearch,
                    editAddress = { initial, selected, typed ->
                        showEditor(EditorPurpose.EditPage, initial, selected, typed)
                    },
                    switchTab = { step ->
                        pages.getOrNull(pages.indexOf(page) + step)?.let(::selectPage)
                    })
            }
        }
        }
        BrowserMenu(page, visible = menuVisible && !overview && panel == null && editor == null,
            showTabs = ::showOverview,
            showSettings = { showPanel(BrowserPanel.Settings) },
            showHistory = { showPanel(BrowserPanel.History) }, newTab = ::showSearch,
            openPrivate = ::openPrivateFromMenu, bounds = menuBounds, viewport = viewportBounds, sample = glass.menuSample,
            dismiss = ::closeMenu)
        }
        BrowserStatusStrip(activity.window,
            page = page.takeIf { edgeWeb && !privateSession && bridge.fullscreen == null &&
                editor == null && !menuVisible && resumed && !switchingMode },
            darkTheme = darkTheme, gestureBottom = !tallNavigation && edgeWeb && !privateSession &&
                editor == null && !menuVisible && resumed && !switchingMode)
        editor?.let { entry -> key(entry.id) {
            AddressComposer(entry, page,
                onDismiss = { if (editor?.id == entry.id) editor = null },
                onOpen = { openFromSearch(entry, it) },
                onSwitchMode = { switchMode(entry) })
        } }
        bridge.fullscreen?.let { video ->
            BackHandler { bridge.exitVideo() }
            AndroidView({ video }, Modifier.fillMaxSize().background(Color.Black))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Bar(page: Page, modifier: Modifier, frost: FrostSample?, tabCount: Int,
                editing: Boolean, menu: Boolean, onMenu: () -> Unit, onBounds: (IntRect) -> Unit,
                showTabs: () -> Unit,
                newTab: () -> Unit, editAddress: (String, Boolean, Boolean) -> Unit,
                switchTab: (Int) -> Unit) {
    val density = LocalDensity.current
    val viewport = LocalConfiguration.current
    val palette = LocalParallaxPalette.current
    val fieldHeight = chromeFieldMinHeight()
    val prompt = if (privateSession) {
        if (ParallaxMetrics.shortPrivateAddressPrompt(viewport.screenWidthDp, density.fontScale)) "Private" else "Private search"
    } else if (ParallaxMetrics.shortAddressPrompt(viewport.screenWidthDp, density.fontScale)) "Search"
        else "Search or enter address"
    var clipboardMenu by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
    LaunchedEffect(editing, menu) { if (editing || menu) clipboardMenu = false }

    val accessibility = context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
    var touchExploration by remember(accessibility) {
        mutableStateOf(accessibility?.isTouchExplorationEnabled == true)
    }
    DisposableEffect(accessibility) {
        val listener = android.view.accessibility.AccessibilityManager.TouchExplorationStateChangeListener {
            touchExploration = it
        }
        accessibility?.addTouchExplorationStateChangeListener(listener)
        onDispose { accessibility?.removeTouchExplorationStateChangeListener(listener) }
    }

    fun paste(go: Boolean) {
        clipboardMenu = false
        val value = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty().take(4096)
        if (go && value.isNotBlank()) {
            val target = destination(value, SearchEngineId.fromPreference(page.library.prefs.value["Engine"]).searchPrefix)
            if (target != null) page.open(target) else editAddress(value, false, true)
        } else editAddress(value, false, true)
    }

    // Reserve only for genuinely short pages and touch exploration, using actual
    // field and navigation height instead of a magic 76dp. A page which grows
    // after load releases temporary padding once its document genuinely exceeds
    // the full viewport, rather than permanently disabling scroll collapse.
    val rawNavigationInset = WindowInsets.navigationBars.getBottom(density)
    val navigationInset = rawNavigationInset.takeUnless { it > with(density) { 32.dp.roundToPx() } } ?: 0
    var measuredChromePx by remember(page, viewport.screenWidthDp, density.fontScale) {
        mutableIntStateOf(0)
    }
    val inset = maxOf(measuredChromePx, with(density) {
        (fieldHeight + (2 * ParallaxMetrics.ChromeBottomGapDp).dp).roundToPx()
    }) + navigationInset
    val visualView = page.live as? BrowserWebView
    val visualStamp = page.visualGeneration
    var reserved by remember(page, page.address, page.progress, visualView, visualStamp, inset,
        touchExploration, viewport.screenWidthDp, viewport.screenHeightDp) { mutableStateOf(false) }
    var initialEnd by remember(page, page.address, page.progress, page.scrollOffset, visualView,
        visualStamp) { mutableStateOf(false) }
    DisposableEffect(page, page.address, page.progress, visualView, visualStamp, inset,
        touchExploration, viewport.screenWidthDp, viewport.screenHeightDp) {
        val web = visualView
        val host = web?.takeIf { page.ownsVisualDocument(it, visualStamp) }
            ?.parent as? androidx.swiperefreshlayout.widget.SwipeRefreshLayout
        var active = true
        if (web != null && host != null && page.address.isNotEmpty() && page.progress == 100 &&
            page.ownsVisualDocument(web, visualStamp) && page.integration.current === page) {
            try {
                web.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        if (!active || !page.ownsVisualDocument(web, visualStamp) ||
                            page.integration.current !== page || !web.isAttachedToWindow ||
                            web.parent !== host || web.height <= inset) return
                        val short = !web.canScrollVertically(-1) && !web.canScrollVertically(1)
                        reserved = short || touchExploration
                        if (reserved) host.setPadding(0, 0, 0, inset)
                        initialEnd = !short && web.nearVerticalEnd()
                    }
                })
            } catch (_: IllegalStateException) {
                // Native renderer invalidated before its loss notification.
                // No reservation is inferred without real completion.
            }
        }
        onDispose {
            active = false
            if (host?.paddingBottom == inset) host.setPadding(0, 0, 0, 0)
        }
    }

    LaunchedEffect(reserved, page.scrollOffset, touchExploration) {
        if (reserved && !touchExploration && page.scrollOffset > 0) {
            val web = page.live as? BrowserWebView ?: return@LaunchedEffect
            val host = web.parent as? androidx.swiperefreshlayout.widget.SwipeRefreshLayout
            if (host?.paddingBottom == inset && web.documentBeyondReservation(inset)) {
                host.setPadding(0, 0, 0, 0)
                reserved = false
            }
        }
    }

    val hide = page.navigation.phase != NavigationPhase.Failed && !page.stopped &&
        page.address.isNotEmpty() && (page.compact || page.atDocumentEnd || initialEnd) &&
        !editing && !menu && !clipboardMenu && page.progress == 100 && !reserved && !touchExploration

    // The small restore control is deliberately absent at a document's end and
    // when the region is unknown/unsafe. Reverse scroll still restores the row.
    // A bounded geometry-only probe checks the current 72×48dp rectangle for
    // tappable/fixed content. No DOM values, snapshots or page text are retained.
    // Never run this probe in private browsing.
    var restoreSafe by remember(page, page.address, visualView, visualStamp) { mutableStateOf(false) }
    LaunchedEffect(hide, page.address, page.scrollOffset, page.atDocumentEnd, initialEnd,
        visualView, visualStamp, navigationInset, viewport.screenWidthDp, viewport.screenHeightDp) {
        restoreSafe = false
        if (!hide || page.atDocumentEnd || initialEnd || privateSession || page.scrollOffset <= 0)
            return@LaunchedEffect
        val web = visualView ?: return@LaunchedEffect
        fun current() = page.ownsVisualDocument(web, visualStamp) &&
            page.integration.current === page && page.integration.webActionsAllowed &&
            !page.library.siteDataStatus.value.running && !privateSession && web.isAttachedToWindow
        kotlinx.coroutines.delay(180)
        if (!current() || !web.canScrollVertically(-1) || !web.canScrollVertically(1))
            return@LaunchedEffect
        val x = web.scrollX
        val y = web.scrollY
        val width = web.width
        val height = web.height
        val widthPx = with(density) { ParallaxMetrics.RestoreWidthDp.dp.toPx() }
        val heightPx = with(density) { ParallaxMetrics.MinTouchDp.dp.toPx() }
        val gapPx = with(density) { ParallaxMetrics.ChromeBottomGapDp.dp.toPx() }
        val safe = compactRestoreRegionSafe(web, widthPx, heightPx, navigationInset + gapPx)
        restoreSafe = safe && current() && web.scrollX == x && web.scrollY == y &&
            web.width == width && web.height == height
    }

    if (hide && restoreSafe) ChromeRestoreAction(onClick = { page.compact = false },
        modifier = modifier.padding(bottom = ParallaxMetrics.ChromeBottomGapDp.dp))

    AnimatedVisibility(
        visible = !hide && !editing, modifier = modifier,
        enter = slideInVertically(tween(190)) { it } + fadeIn(tween(140)),
        exit = slideOutVertically(tween(160)) { it } + fadeOut(tween(130))
    ) {
        Row(Modifier.widthIn(max = ParallaxMetrics.ChromeMaxWidthDp.dp).fillMaxWidth()
            .testTag("browser-toolbar").onSizeChanged { if (!editing) measuredChromePx = it.height }
            .onGloballyPositioned {
                val r = it.boundsInWindow()
                onBounds(IntRect(r.left.roundToInt(), r.top.roundToInt(), r.right.roundToInt(), r.bottom.roundToInt()))
            }.padding(horizontal = ParallaxMetrics.ToolGutterDp.dp,
                vertical = ParallaxMetrics.ChromeBottomGapDp.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ParallaxMetrics.ChromeGapDp.dp)) {
                FrostControl(frost, Modifier.weight(1f).heightIn(min = fieldHeight)) {
                    Box {
                        Row(Modifier.fillMaxWidth().heightIn(min = fieldHeight),
                            verticalAlignment = Alignment.CenterVertically) {
                            val host = displayHost(page.address)
                            val label = host ?: prompt
                            Row(Modifier.weight(1f).heightIn(min = fieldHeight)
                                .testTag("browser-address")
                                .addressSwipes(showTabs, switchTab)
                                .combinedClickable(onClickLabel = "Edit address",
                                    role = androidx.compose.ui.semantics.Role.Button,
                                    onLongClickLabel = "Address options", onLongClick = { clipboardMenu = true },
                                    onClick = {
                                        page.compact = false
                                        editAddress(page.address, true, false)
                                    }).semantics {
                                    contentDescription = if (privateSession) "Private address: $label" else "Edit address: $label"
                                    customActions = listOf(CustomAccessibilityAction("Show tabs") { showTabs(); true })
                                }.padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(painterResource(if (privateSession) R.drawable.hugeicons_view_off
                                    else R.drawable.hugeicons_search_01), contentDescription = null,
                                    tint = palette.secondary.pxColor, modifier = Modifier.size(18.dp))
                                ChromeHostLabel(label, placeholder = host == null, modifier = Modifier.weight(1f))
                            }
                            // Tab access is a separate touch target, never part of the address field.
                        }
                        DropdownMenu(clipboardMenu, { clipboardMenu = false }) {
                            DropdownMenuItem({ Text("Copy address") }, {
                                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Address", page.address))
                                clipboardMenu = false
                            }, enabled = page.address.isNotBlank())
                            DropdownMenuItem({ Text("Paste") }, { paste(false) })
                            DropdownMenuItem({ Text("Paste and go") }, { paste(true) })
                        }
                        if (page.progress < 100) LinearProgressIndicator({ page.progress / 100f },
                            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp),
                            trackColor = Color.Transparent)
                    }
                }
                FrostControl(frost, Modifier.size(ParallaxMetrics.MinTouchDp.dp)) {
                    ChromeTabsAction(tabCount, showTabs)
                }
                FrostControl(frost, Modifier.size(ParallaxMetrics.MinTouchDp.dp)) {
                    ChromeIconAction(R.drawable.hugeicons_add_01, "New tab", onClick = newTab)
                }
                Box {
                    FrostControl(frost, Modifier.size(ParallaxMetrics.MinTouchDp.dp)) {
                        ChromeIconAction(R.drawable.hugeicons_more_vertical, "Page actions",
                            onClick = onMenu)
                    }
                }
        }
    }
}

private suspend fun compactRestoreRegionSafe(
    web: WebView, controlWidthPx: Float, controlHeightPx: Float, bottomPx: Float
): Boolean {
    if (!web.isAttachedToWindow || web.width < controlWidthPx || web.height < controlHeightPx + bottomPx)
        return false
    val x0 = (web.width - controlWidthPx) / (2f * web.width)
    val x1 = 1f - x0
    val y0 = 1f - (controlHeightPx + bottomPx) / web.height
    val y1 = 1f - bottomPx / web.height
    // Booleans only. Unknown zoom, nested/cross-origin frames, sticky/fixed
    // elements or action-like targets conservatively suppress the affordance.
    val script = """(() => {
        try {
            if (window.visualViewport && Math.abs(window.visualViewport.scale - 1) > 0.02) return false;
            const selector = 'a[href],button,input,textarea,select,summary,iframe,video,audio,[role],[contenteditable],[onclick],[tabindex]';
            for (let i=0; i<5; i++) for (let j=0; j<3; j++) {
                const x = innerWidth * ($x0 + ($x1 - $x0) * (i + .5) / 5);
                const y = innerHeight * ($y0 + ($y1 - $y0) * (j + .5) / 3);
                let e = document.elementFromPoint(x, y);
                if (!e || e.closest(selector)) return false;
                for (; e && e !== document.documentElement; e = e.parentElement) {
                    const style = getComputedStyle(e);
                    if (style.position === 'fixed' || style.position === 'sticky' || style.cursor === 'pointer') return false;
                }
            }
            return true;
        } catch (_) { return false; }
    })()""".trimIndent()
    return kotlinx.coroutines.withTimeoutOrNull(450L) {
        kotlinx.coroutines.suspendCancellableCoroutine<Boolean> { continuation ->
            try {
                web.evaluateJavascript(script) { result ->
                    if (continuation.isActive) continuation.resumeWith(Result.success(result == "true"))
                }
            } catch (_: RuntimeException) {
                if (continuation.isActive) continuation.resumeWith(Result.success(false))
            }
        }
    } == true
}
@Composable
private fun WebContent(page: Page, web: WebView) {
    AndroidView(factory = {
        (web.parent as? android.view.ViewGroup)?.removeView(web)
        androidx.swiperefreshlayout.widget.SwipeRefreshLayout(it).apply {
            addView(web)
            setOnRefreshListener {
                isRefreshing = false
                if (page.live === web) page.reload()
            }
        }
    }, modifier = Modifier.fillMaxSize())
}

private fun Modifier.addressSwipes(showTabs: () -> Unit, switchTab: (Int) -> Unit) = pointerInput(showTabs, switchTab) {
    val threshold = 36.dp.toPx()
    var travel = Offset.Zero
    detectDragGestures(
        onDragStart = { travel = Offset.Zero },
        onDragEnd = {
            when {
                -travel.y >= threshold && -travel.y > abs(travel.x) -> showTabs()
                abs(travel.x) >= threshold && abs(travel.x) > abs(travel.y) ->
                    switchTab(if (travel.x < 0) 1 else -1)
            }
        }
    ) { change, delta ->
        change.consume()
        travel += delta
    }
}
