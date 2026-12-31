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
    override fun onResume() {
        super.onResume()
        (application as BrowserApp).cleanAbandonedSessions()
    }
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }
    private fun receive(intent: android.content.Intent) {
        if (!privateSession && intent.action == android.content.Intent.ACTION_VIEW) {
            val uri = intent.data ?: return
            if (uri.scheme in setOf("http","https") && uri.host != null && uri.userInfo == null)
                integration.incoming = destination(uri.toString())
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) receive(intent)
        Filters.refresh(applicationContext)
        enableEdgeToEdge()
        setContent {
            val preferences by Library.get(this).prefs.collectAsState()
            val dark = darkMode(preferences["Appearance"], isSystemInDarkTheme())
            SideEffect {
                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightNavigationBars = !dark
                }
            }
            MaterialTheme(colorScheme = if (dark) night else day) {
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
}

@SuppressLint("SetJavaScriptEnabled")
class Page(private val context: Context, val library: Library, val initial: Tab = Tab()) {
    @Volatile var site = android.net.Uri.parse(initial.url).host.orEmpty()
    fun filtering() = library.prefs.value["Blocking"] != "Off" &&
        library.prefs.value["Block on $site"] != "Off"
    var rendererLost by mutableStateOf(false)
    var touched by mutableLongStateOf(initial.touched)
    fun snapshot(active: Boolean, index: Int) = Tab(id, address, title, active, touched, index)
    val integration = (context as MainActivity).integration
    var icon by mutableStateOf<android.graphics.Bitmap?>(null)
    var desktop by mutableStateOf(false)
    private var defaultAgent = ""
    fun toggleDesktop() {
        desktop = !desktop
        web.settings.apply {
            userAgentString = if (desktop) defaultAgent.replace(Regex("\\(Linux[^)]*\\)"), "(X11; Linux x86_64)").replace(" Mobile","") else defaultAgent
            useWideViewPort = desktop
            loadWithOverviewMode = desktop
        }
        web.reload()
    }
    fun progressChanged(view: WebView, value: Int) {
        progress = if (stopped) 100 else value
        sync(view)
    }
    var live: WebView? = null
        private set
    fun release() {
        live?.apply {
            (parent as? android.view.ViewGroup)?.removeView(this)
            webChromeClient = null
            webViewClient = WebViewClient()
            destroy()
        }
        live = null
        back = false
        forward = false
    }
    fun open(url: String) {
        rendererLost = false
        val view = web
        atDocumentEnd = false
        address = url
        view.loadUrl(url)
    }
    val id = initial.id
    var address by mutableStateOf(initial.url)
    var title by mutableStateOf(initial.title)
    var progress by mutableIntStateOf(100)
    var scrollOffset by mutableIntStateOf(0)
    var compact by mutableStateOf(false)
    var atDocumentEnd by mutableStateOf(false)
        private set
    var stopped by mutableStateOf(false)
    var back by mutableStateOf(false)
    var forward by mutableStateOf(false)

    private fun sync(view: WebView) {
        view.url?.takeIf { it.startsWith("https://") }?.let { address = it }
        back = view.canGoBack()
        forward = view.canGoForward()
    }

    val web: WebView get() = live ?: create().also {
        live = it
        if (address.isNotEmpty()) it.loadUrl(address)
    }

    var webDark = false
    private fun create() = BrowserWebView(themedContext(context, webDark)).apply {
        var anchor = 0
        setOnScrollChangeListener { _, _, y, _, previous ->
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
                    if (integration.current === this@Page) integration.exitVideo()
                    rendererLost = true
                    this@Page.progress = 100
                    release()
                }
                return true
            }
            override fun onPageStarted(view: WebView, url: String?, icon: android.graphics.Bitmap?) {
                val nextSite = android.net.Uri.parse(url.orEmpty()).host.orEmpty()
                if (site != nextSite) this@Page.icon = null
                site = nextSite
                view.configureDarkening(library.prefs.value, android.net.Uri.parse(url.orEmpty()).host)
                stopped = false
                compact = false
                atDocumentEnd = false
                anchor = 0
            }
            override fun onReceivedSslError(
                view: WebView, handler: SslErrorHandler, error: android.net.http.SslError
            ) {
                handler.cancel()
                val host = android.net.Uri.parse(error.url).host ?: "this site"
                android.widget.Toast.makeText(view.context,
                    "Connection blocked. Could not verify the certificate for $host.",
                    android.widget.Toast.LENGTH_LONG).show()
                if (error.url == address || error.url == view.url) {
                    stopped = true
                    this@Page.progress = 100
                    sync(view)
                }
            }
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val host = request.url.host ?: return null
                if (!request.isForMainFrame && filtering() && host != site && Filters.rules.blocked(host, site)) {
                    return WebResourceResponse("text/plain", "utf-8", java.io.ByteArrayInputStream(byteArrayOf()))
                }
                return null
            }
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.scheme == "https" && request.url.userInfo == null) return false
                if (request.isForMainFrame && request.hasGesture()) integration.external(this@Page, request.url)
                return true
            }
            override fun doUpdateVisitedHistory(view: WebView, url: String?, reload: Boolean) = sync(view)
            override fun onPageFinished(view: WebView, url: String?) {
                sync(view)
                if (url == address && filtering()) {
                    // Only simple class and ID selectors survive parsing.
                    val css = Filters.rules.selectors.joinToString(",") + "{display:none!important}"
                    view.evaluateJavascript("(()=>{const s=document.createElement('style');s.textContent='$css';document.head?.append(s)})()",null)
                }
                if (url == address && !stopped) library.save(Link(HISTORY_KIND, address, view.title.orEmpty()))
            }
        }
        webChromeClient = integration.chrome(this@Page)
        setDownloadListener { url, _, disposition, type, _ ->
            integration.download(this@Page,url,disposition,type)
        }
    }
}

private enum class BrowserPanel { Settings, History }

@Composable
private fun Browser(lifecycle: Lifecycle, darkTheme: Boolean) {
    val context = LocalContext.current
    val library = remember { Library.get(context) }
    val prefs by library.prefs.collectAsState()
    val webDark = darkMode(prefs["Websites"], isSystemInDarkTheme())
    val restored by produceState<List<Tab>?>(null) { value = library.restore() }
    val saved = restored ?: return
    val pages = remember { saved.map { Page(context, library, it) }.toMutableStateList() }
    var page by remember { mutableStateOf(pages.find { it.initial.active } ?: pages.first()) }
    val bridge = (context as MainActivity).integration
    SideEffect { bridge.current = page }
    var overview by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf<BrowserPanel?>(null) }
    var tabSearchVisible by remember { mutableStateOf(false) }

    fun openFromSearch(address: String?, privately: Boolean) {
        if (!tabSearchVisible) return
        tabSearchVisible = false
        if (privately && !privateSession) {
            context.openPrivateBrowser(address)
        } else {
            bridge.exitVideo()
            overview = false
            page = Page(context, library).also { tab ->
                tab.webDark = webDark
                pages.add(tab)
                address?.let(tab::open)
            }
        }
    }

    LaunchedEffect(bridge.incoming, bridge.popup) {
        val url = bridge.incoming ?: bridge.popup ?: return@LaunchedEffect
        bridge.exitVideo()
        if (bridge.incoming != null) bridge.incoming = null else bridge.popup = null
        if (page.address.isNotEmpty()) {
            page = Page(context, library)
            pages.add(page)
        }
        overview = false
        panel = null
        tabSearchVisible = false
        page.open(url)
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
                if (level >= 10) pages.filter { it !== page }.forEach { it.release() }
            }
        }
        context.registerComponentCallbacks(trim)
        onDispose {
            context.unregisterComponentCallbacks(trim)
            pages.forEach { it.release() }
        }
    }
    BackHandler(tabSearchVisible || panel != null || overview || page.back) {
        when {
            tabSearchVisible -> tabSearchVisible = false
            panel != null -> panel = null
            overview -> overview = false
            else -> page.web.goBack()
        }
    }
    val edgeWeb = panel == null && !overview && !page.rendererLost && page.address.isNotEmpty()
    val safeSides = WindowInsetsSides.Horizontal + WindowInsetsSides.Top
    val safeArea = WindowInsets.safeDrawing.only(if (edgeWeb) safeSides else safeSides + WindowInsetsSides.Bottom)
    val outer = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
    Box(outer) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(safeArea).imePadding()) {
        if (panel == BrowserPanel.Settings) {
            BrowserSettings(page, onBack = { panel = null })
        } else if (panel == BrowserPanel.History) {
            BrowserHistory(library, onBack = { panel = null }, onOpen = { address ->
                if (address.startsWith("https://") && destination(address) == address) {
                    panel = null
                    page.open(address)
                }
            })
        } else if (overview) {
            Cards(pages, page, select = {
                page = it
                overview = false
            }, add = { tabSearchVisible = true }, close = { removed ->
                val index = pages.indexOf(removed)
                pages.remove(removed)
                if (pages.isEmpty()) pages.add(Page(context, library))
                if (page == removed) page = pages[index.coerceAtMost(pages.lastIndex)]
                removed.release()
                if (pages.size == 1 && page.address.isBlank()) overview = false
            }, reorder = { tab, step -> Snapshot.withMutableSnapshot { pages.moveTabBy(tab, step) } })
        } else if (page.rendererLost) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("This page stopped responding",color=MaterialTheme.colorScheme.onBackground)
                Button({ page.rendererLost = false }) { Text("Reload page") }
                TextButton({ overview = true }) { Text("Show tabs") }
            }
        } else key(page, webDark) {
            if (page.webDark != webDark) {
                page.release()
                page.webDark = webDark
            }
            LaunchedEffect(prefs, page.address) {
                page.web.configureDarkening(prefs, android.net.Uri.parse(page.address).host)
            }
            DisposableEffect(page, lifecycle) {
                val current = page
                val web = current.web
                val observer = LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_RESUME -> web.onResume()
                        Lifecycle.Event.ON_PAUSE -> web.onPause()
                        else -> return@LifecycleEventObserver
                    }
                    if (web.context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                        android.util.Log.d("ParallaxLifecycle", "WebView $event")
                    }
                }
                lifecycle.addObserver(observer)
                onDispose {
                    lifecycle.removeObserver(observer)
                    if (current.live === web) web.onPause()
                }
            }
            val frost = rememberFrost(page, page.address.isNotEmpty() && !privateSession)
            if (page.address.isEmpty()) {
                StartPage(page, artUncovered = !tabSearchVisible)
            } else {
                WebContent(page)
            }
            key(page.address.isEmpty()) {
                val barModifier = if (edgeWeb) Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                else Modifier.align(Alignment.BottomCenter)
                Bar(page, barModifier, frost,
                    showTabs = { overview = true },
                    showSettings = { panel = BrowserPanel.Settings },
                    showHistory = { panel = BrowserPanel.History },
                    newTab = { tabSearchVisible = true },
                    switchTab = { step ->
                        pages.getOrNull(pages.indexOf(page) + step)?.let { page = it }
                    })
            }
        }
        }
        BrowserStatusStrip((context as MainActivity).window, darkTheme = darkTheme)
    }
    if (tabSearchVisible) {
        NewTabSearch(
            initialPrivate = privateSession,
            privateAvailable = android.os.Build.VERSION.SDK_INT >= 28,
            engine = engines[prefs["Engine"]] ?: engines.getValue("Google"),
            onDismiss = { tabSearchVisible = false },
            onOpen = ::openFromSearch
        )
    }
    bridge.fullscreen?.let { video ->
        BackHandler { bridge.exitVideo() }
        AndroidView({ video }, Modifier.fillMaxSize().background(Color.Black))
    }
}

@Composable
private fun Cards(pages: List<Page>, selected: Page, select: (Page) -> Unit,
                  add: () -> Unit, close: (Page) -> Unit, reorder: (Page, Int) -> Int?) {
    val pager = rememberPagerState(initialPage = pages.indexOf(selected)) { pages.size }
    val rightToLeft = LocalLayoutDirection.current == LayoutDirection.Rtl
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(pager, selected.id) {
        // A saved pager index can belong to the previous overview, not the active browser tab.
        // Re-anchor when entering or when closing the active tab selects its neighbour.
        val selectedIndex = pages.indexOf(selected)
        if (selectedIndex >= 0) pager.scrollToPage(selectedIndex)
        entered = true
    }
    val scale by animateFloatAsState(if (entered) 1f else .94f, tween(180), label = "Tab overview")
    Column(Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale },
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Tabs · ${pages.size}", Modifier.padding(top = 20.dp, bottom = 4.dp),
            MaterialTheme.colorScheme.onBackground)
        Text("Swipe card up to close · Drag the grip to reorder",
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        HorizontalPager(pager, Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 36.dp),
            pageSpacing = 14.dp, key = { pages[it].id }) { index ->
            val tab = pages[index]
            val title = tab.title.ifBlank { "New tab" }
            val preview = remember(tab) {
                val view = tab.live
                if (privateSession || view == null || view.width < 3 || view.height < 3 || tab.address.isEmpty()) null else {
                    val bitmap = android.graphics.Bitmap.createBitmap(view.width / 3, view.height / 3,
                        android.graphics.Bitmap.Config.ARGB_8888)
                    val canvas = android.graphics.Canvas(bitmap)
                    canvas.scale(1f / 3, 1f / 3)
                    canvas.translate(-view.scrollX.toFloat(), -view.scrollY.toFloat())
                    view.draw(canvas)
                    bitmap.asImageBitmap()
                }
            }
            val closeCurrent by rememberUpdatedState({ close(tab) })
            val moveCurrent by rememberUpdatedState<(Int) -> Boolean>({ step ->
                val destination = reorder(tab, step)
                if (destination != null) pager.requestScrollToPage(destination)
                destination != null
            })
            var dragX by remember(tab.id) { mutableFloatStateOf(0f) }
            var dragY by remember(tab.id) { mutableFloatStateOf(0f) }

            // Compose applies the system animation duration scale to the return tween.
            val offsetX by animateFloatAsState(dragX, tween(if (dragX == 0f) 170 else 0), label = "Grip return")
            val offsetY by animateFloatAsState(dragY, tween(if (dragY == 0f) 170 else 0), label = "Card return")
            Surface(
                Modifier.fillMaxSize().testTag("recent-tab-${tab.id}")
                    .graphicsLayer {
                        translationX = offsetX * .56f
                        translationY = offsetY
                        if (size.height > 0f) alpha = (1f + offsetY / size.height).coerceIn(.6f, 1f)
                    }
                    .semantics {
                        this.selected = pager.settledPage == index
                        stateDescription = "Tab ${index + 1} of ${pages.size}"
                        customActions = buildList {
                            add(CustomAccessibilityAction("Close tab") { closeCurrent(); true })
                            if (index > 0) add(CustomAccessibilityAction("Move tab earlier") { moveCurrent(-1) })
                            if (index < pages.lastIndex) add(CustomAccessibilityAction("Move tab later") { moveCurrent(1) })
                        }
                    }
                    .pointerInput(tab.id) {
                        // Wait for vertical slop; horizontal swipes on the card body are left to the pager.
                        detectVerticalDragGestures(
                            onDragStart = { dragY = 0f },
                            onDragCancel = { dragY = 0f },
                            onDragEnd = {
                                val shouldClose = dragY <= -maxOf(64.dp.toPx(), size.height * .15f)
                                dragY = 0f
                                if (shouldClose) closeCurrent()
                            }
                        ) { _, amount -> dragY = minOf(0f, dragY + amount) }
                    }
                    .clickable(role = Role.Button, onClickLabel = "Open tab") { select(tab) },
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurface
            ) {
                Box(Modifier.fillMaxSize()) {
                    Column {
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            tab.icon?.let { Image(it.asImageBitmap(), null, Modifier.size(20.dp)) }
                            Text(title, Modifier.weight(1f), maxLines = 1)
                        }
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            if (preview != null) Image(preview, null, Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop, alignment = Alignment.TopCenter)
                            else Text(android.net.Uri.parse(tab.address).host ?: "Parallax")
                        }
                    }
                    val ink = MaterialTheme.colorScheme.onSurfaceVariant
                    Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp).size(48.dp)
                        .testTag("recent-tab-grip-${tab.id}")
                        .pointerInput(tab.id, rightToLeft) {
                            awaitEachGesture {
                                // Leave vertical gestures to the card until horizontal intent is clear.
                                val finger = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                var claimed = false
                                var horizontal = 0f
                                var vertical = 0f
                                var step: Int? = null
                                try {
                                    while (true) {
                                        val update = awaitPointerEvent(PointerEventPass.Initial)
                                        val change = update.changes.firstOrNull { it.id == finger.id } ?: break
                                        if (change.isConsumed || update.changes.any { it.id != finger.id && it.pressed }) break
                                        val delta = change.positionChange()
                                        horizontal += delta.x
                                        vertical += delta.y
                                        if (!claimed) {
                                            if (!change.pressed) break
                                            if (maxOf(abs(horizontal), abs(vertical)) < viewConfiguration.touchSlop) continue
                                            if (abs(vertical) >= abs(horizontal)) break
                                            claimed = true
                                        }
                                        change.consume()
                                        if (!change.pressed) {
                                            step = tabReorderStep(horizontal, 56.dp.toPx(), rightToLeft)
                                            break
                                        }
                                        dragX = horizontal
                                    }
                                } finally {
                                    dragX = 0f
                                }
                                step?.let { moveCurrent(it) }
                            }
                        }, contentAlignment = Alignment.Center) {
                        Canvas(Modifier.size(28.dp).background(MaterialTheme.colorScheme.surfaceContainer, CircleShape)) {
                            for (row in -1..1) for (column in listOf(-.5f, .5f)) {
                                drawCircle(ink, 1.2.dp.toPx(), center = center + Offset(
                                    column * 5.dp.toPx(), row * 5.dp.toPx()
                                ))
                            }
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            FilledTonalButton(add) {
                Icon(painterResource(R.drawable.hugeicons_add_01), contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("New tab")
            }
            TextButton({ select(pages[pager.currentPage.coerceAtMost(pages.lastIndex)]) }) { Text("Done") }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Bar(page: Page, modifier: Modifier, frost: FrostSample?, showTabs: () -> Unit,
                showSettings: () -> Unit, showHistory: () -> Unit, newTab: () -> Unit,
                switchTab: (Int) -> Unit) {
    val prompt = if (privateSession) "Private search" else if (LocalDensity.current.fontScale > 1.25f) "Search" else "Search or enter address"
    val selection = LocalBrowserSelection.current
    val ink = MaterialTheme.colorScheme.onSurface
    var menu by remember { mutableStateOf(false) }
    var clipboardMenu by remember { mutableStateOf(false) }
    val clipboard = LocalContext.current.getSystemService(android.content.ClipboardManager::class.java)
    val focus = LocalFocusManager.current
    var editing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(TextFieldValue()) }
    var invalid by remember { mutableStateOf(false) }
    val requester = remember { androidx.compose.ui.focus.FocusRequester() }
    fun cancel() {
        editing = false
        focus.clearFocus()
    }
    fun submit(value: String) {
        val target = destination(value, engines[page.library.prefs.value["Engine"]] ?: engines.getValue("Google"))
        if (target == null) {
            invalid = true
            editing = true
        } else {
            page.open(target)
            cancel()
        }
    }
    fun paste(go: Boolean) {
        clipboardMenu = false
        val value = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        draft = TextFieldValue(value, TextRange(value.length))
        invalid = false
        if (go && value.isNotBlank()) submit(value) else editing = true
    }
    if (editing) {
        val ime = WindowInsets.ime
        val density = LocalDensity.current
        LaunchedEffect(Unit) {
            var shown = false
            snapshotFlow { ime.getBottom(density) }.collect { height ->
                if (height > 0) shown = true else if (shown) cancel()
            }
        }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .18f))
            .clickable(onClickLabel = "Dismiss address editor") { cancel() })
        if (!privateSession && page.library.prefs.collectAsState().value["Google suggestions"] == "On") Suggestions(draft.text,modifier,::submit)
    }
    BackHandler(editing) { cancel() }
    // A short document has no scroll gesture to reveal hidden controls. Reserve
    // space once per load, before the inset itself changes the scroll range.
    val inset = with(LocalDensity.current) { 76.dp.roundToPx() }
    val viewport = LocalConfiguration.current
    var reserved by remember(page, page.address, page.progress, inset,
        viewport.screenWidthDp, viewport.screenHeightDp) { mutableStateOf(false) }
    var initialEnd by remember(page, page.address, page.progress, page.scrollOffset) { mutableStateOf(false) }
    DisposableEffect(page, page.address, page.progress, inset,
        viewport.screenWidthDp, viewport.screenHeightDp) {
        val web = page.live as? BrowserWebView
        val host = web?.parent as? androidx.swiperefreshlayout.widget.SwipeRefreshLayout
        var active = true
        if (web != null && host != null && page.address.isNotEmpty() && page.progress == 100) {
            web.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    if (!active || web.parent !== host || web.height <= inset) return
                    val short = !web.canScrollVertically(-1) && !web.canScrollVertically(1)
                    reserved = short
                    if (short) host.setPadding(0, 0, 0, inset)
                    initialEnd = !short && web.nearVerticalEnd()
                }
            })
        }
        onDispose {
            active = false
            if (host?.paddingBottom == inset) host.setPadding(0, 0, 0, 0)
        }
    }
    val hide = page.address.isNotEmpty() && (page.compact || page.atDocumentEnd || initialEnd) &&
        !editing && !menu && !clipboardMenu && page.progress == 100 && !reserved
    AnimatedVisibility(
        visible = !hide, modifier = modifier,
        enter = slideInVertically(tween(190)) { it } + fadeIn(tween(140)),
        exit = slideOutVertically(tween(160)) { it } + fadeOut(tween(130))
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FrostControl(if (editing) null else frost, Modifier.weight(1f)) {
                Box(contentAlignment = Alignment.Center) {
                    if (editing) {
                        LaunchedEffect(Unit) { requester.requestFocus() }
                        TextField(draft, { draft = it; invalid = false },
                            Modifier.fillMaxWidth().focusRequester(requester).semantics { contentDescription = "Search or enter address" },
                            singleLine = true, isError = invalid,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                errorContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                                errorIndicatorColor = Color.Transparent,
                                cursorColor = selection.caret,
                                selectionColors = selection.selectionColors
                            ),
                            visualTransformation = selection.selectedText(draft.selection),
                            placeholder = { Text(prompt) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = {
                                submit(draft.text)
                            }))
                    } else {
                        Box(Modifier.fillMaxWidth().height(46.dp).testTag("browser-address")
                            .addressSwipes(showTabs, switchTab)
                            .combinedClickable(onClickLabel = "Edit address", role = androidx.compose.ui.semantics.Role.Button, onLongClickLabel = "Address options",
                                onLongClick = { clipboardMenu = true }, onClick = {
                            page.compact = false
                            draft = TextFieldValue(page.address, TextRange(0, page.address.length))
                            editing = true
                        }).semantics {
                                customActions = listOf(CustomAccessibilityAction("Show tabs") { showTabs(); true })
                            }, contentAlignment = Alignment.CenterStart) {
                            val host = displayHost(page.address)
                            val labelColor = if (host != null) ink else MaterialTheme.colorScheme.onSurfaceVariant
                            val label = host ?: prompt
                            AndroidView(factory = { ctx ->
                                android.widget.TextView(ctx).apply {
                                    setTextColor(labelColor.toArgb())
                                    textSize = 15f
                                    gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
                                    setSingleLine()
                                    ellipsize = android.text.TextUtils.TruncateAt.START
                                    isClickable = false
                                }
                            }, update = { it.text = label; it.setTextColor(labelColor.toArgb()) },
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))

                        }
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
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp))
                }
            }
            if (!editing) FrostControl(frost, Modifier.size(46.dp)) {
                IconButton(newTab, Modifier.size(48.dp)) { Icon(painterResource(R.drawable.hugeicons_add_01), "New tab", Modifier.size(20.dp)) }
            }
            Box {
                FrostControl(if (editing) null else frost, Modifier.size(46.dp)) {
                    IconButton({
                    if (editing) cancel() else if (page.progress < 100) {
                        page.stopped = true
                        page.web.stopLoading()
                        page.progress = 100
                    } else menu = true
                }, Modifier.size(48.dp)) {
                    if (editing || page.progress < 100) Icon(painterResource(R.drawable.hugeicons_cancel_01), if (editing) "Cancel editing" else "Stop loading", Modifier.size(20.dp))
                    else Icon(painterResource(R.drawable.hugeicons_more_vertical), "Page actions", Modifier.size(20.dp))
                }
                }
                BrowserMenu(page, menu, showTabs, showSettings, showHistory) { menu = false }

            }
        }
    }
}

@Composable
private fun WebContent(page: Page) {
    AndroidView(factory = {
        (page.web.parent as? android.view.ViewGroup)?.removeView(page.web)
        androidx.swiperefreshlayout.widget.SwipeRefreshLayout(it).apply {
            addView(page.web)
            setOnRefreshListener {
                isRefreshing = false
                page.web.reload()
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
