package dev.parallax.browser

import androidx.annotation.DrawableRes
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
private fun LinkBadge(label: String) {
    val p = LocalParallaxPalette.current
    Box(Modifier.size(36.dp).background(p.well.pxColor, RoundedCornerShape(10.dp))
        .border(.75.dp, p.line.pxColor, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
        Text(label.take(1).uppercase(), color = p.ink.pxColor, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun StartLinkRow(link: Link, open: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalParallaxPalette.current
    val host = displayHost(link.url).orEmpty()
    val title = link.title.ifBlank { host.ifBlank { link.url } }
    Row(modifier.heightIn(min = 56.dp).clickable(role = Role.Button, onClickLabel = "Open page", onClick = open)
        .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        LinkBadge(title)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, color = p.ink.pxColor, style = MaterialTheme.typography.titleMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (host.isNotBlank()) Text(host, color = p.meta.pxColor, style = MaterialTheme.typography.bodySmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun StartPage(page: Page, artUncovered: Boolean) {
    val links by remember { page.library.links() }.collectAsState(emptyList())
    val prefs by page.library.prefs.collectAsState()
    val p = LocalParallaxPalette.current
    val base = p.canvas.pxColor
    val tint = when (prefs["Wallpaper"]) {
        "Ocean" -> lerp(base, Color(0xff258ad0), .16f)
        "Plum" -> lerp(base, Color(0xffa04888), .16f)
        else -> base
    }
    val homeList = rememberLazyListState()
    val artOnScreen by remember(homeList) {
        derivedStateOf { homeList.layoutInfo.visibleItemsInfo.any { it.key == "start-page-orbital-chart" } }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val compact = maxHeight / scale < 560.dp
        val artHeight = minOf((maxWidth - 40.dp) * .48f, maxHeight * .22f / scale).coerceIn(40.dp, 176.dp)
        val columns = if (maxWidth >= 360.dp && scale <= 1.3f) 2 else 1
        val favourites = if (privateSession) emptyList() else links.filter { it.kind == "Favourites" }.take(6)
        val recents = if (privateSession || prefs["Recents"] != "On") emptyList()
            else links.filter { it.kind == HISTORY_KIND }.take(6)
        val listBackground = if (tint == base || privateSession) Modifier.background(base)
            else Modifier.background(Brush.verticalGradient(listOf(tint, base)))
        LazyColumn(Modifier.fillMaxSize().then(listBackground), state = homeList,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp,
                top = if (compact) 12.dp else 24.dp,
                bottom = chromeFieldMinHeight() + 36.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!privateSession) item(key = "start-page-orbital-chart") {
                val artwork = HomeArtwork.fromId(prefs[homeArtworkPreferenceKey])
                HomeArt(artOnScreen && artUncovered, page.integration.activity.lifecycle, artHeight, artwork)
            }
            item {
                Text(if (privateSession) "Private browsing" else "Parallax",
                    Modifier.padding(top = if (compact) 6.dp else 12.dp, bottom = 8.dp)
                        .semantics { heading() }, p.ink.pxColor, style = MaterialTheme.typography.headlineLarge)
            }
            if (privateSession) {
                item {
                    Text("Pages opened here don’t appear in normal history.",
                        color = p.meta.pxColor, style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                item {
                    Text("Favourites", Modifier.padding(top = if (compact) 4.dp else 12.dp)
                        .semantics { heading() }, color = p.ink.pxColor, style = MaterialTheme.typography.titleLarge)
                }
                if (favourites.isEmpty()) item {
                    Text("Save a page to Favourites from its menu.", color = p.meta.pxColor,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(bottom = 6.dp))
                }
                items(favourites.chunked(columns), key = { "favourite:${it.first().url}" }) { chunk ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (link in chunk) Surface(Modifier.weight(1f), shape = RoundedCornerShape(14.dp),
                            color = p.panel.pxColor, border = BorderStroke(.75.dp, p.line.pxColor)) {
                            StartLinkRow(link, open = { page.open(link.url) }, modifier = Modifier.fillMaxWidth())
                        }
                        repeat(columns - chunk.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                if (recents.isNotEmpty()) {
                    item {
                        Text("Recent", Modifier.padding(top = 16.dp).semantics { heading() },
                            color = p.ink.pxColor, style = MaterialTheme.typography.titleLarge)
                    }
                    item {
                        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
                            color = p.panel.pxColor, border = BorderStroke(.75.dp, p.line.pxColor)) {
                            Column {
                                recents.forEachIndexed { index, link ->
                                    if (index > 0) ParallaxPanelDivider(56)
                                    StartLinkRow(link, open = { page.open(link.url) }, modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuAction(label: String, @DrawableRes icon: Int, onClick: () -> Unit,
                       enabled: Boolean = true, navigates: Boolean = false) {
    DropdownMenuItem(text = { Text(label) }, onClick = onClick, enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp),
        leadingIcon = { Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(20.dp)) },
        trailingIcon = if (navigates) ({
            val resource = if (androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Ltr)
                R.drawable.hugeicons_arrow_right_01 else R.drawable.hugeicons_arrow_left_01
            Icon(painterResource(resource), contentDescription = null, modifier = Modifier.size(18.dp))
        }) else null)
}

private data class QuickMenuAction(val label: String, @DrawableRes val icon: Int,
                                   val enabled: Boolean = true, val invoke: () -> Unit)

@Composable
private fun NavTile(action: QuickMenuAction, modifier: Modifier = Modifier) {
    val p = LocalParallaxPalette.current
    Column(modifier.defaultMinSize(minHeight = 58.dp)
        .clip(RoundedCornerShape(13.dp))
        .clickable(enabled = action.enabled, role = Role.Button, onClick = action.invoke)
        .padding(vertical = 6.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically)) {
        Icon(painterResource(action.icon), contentDescription = null, modifier = Modifier.size(22.dp),
            tint = p.ink.pxColor.copy(alpha = if (action.enabled) 1f else .38f))
        Text(action.label, color = p.ink.pxColor.copy(alpha = if (action.enabled) 1f else .38f),
            style = MaterialTheme.typography.labelSmall,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

internal fun menuPanelBounds(viewport: IntRect, chrome: IntRect, density: Float, rtl: Boolean): IntRect? =
    menuGeometry(GlassRect(viewport.left, viewport.top, viewport.right, viewport.bottom),
        GlassRect(chrome.left, chrome.top, chrome.right, chrome.bottom), density, rtl)
        ?.let { IntRect(it.left, it.top, it.right, it.bottom) }

/** Same-window browser-owned overlay, anchored above measured chrome. The
 * panel's actual window coordinates also address the already mapped Frost
 * image. No native Popup window, no window readback, no web taps behind it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BrowserMenu(page: Page, visible: Boolean, showTabs: () -> Unit, showSettings: () -> Unit,
                         showHistory: () -> Unit, newTab: () -> Unit, openPrivate: () -> Unit,
                         bounds: IntRect?, viewport: IntRect?,
                         sample: FrostSample?, dismiss: () -> Unit) {
    var section by remember(page.id) { mutableStateOf("Page") }
    var expandedReturn by remember(page.id) { mutableStateOf(false) }
    var lastBounds by remember { mutableStateOf<IntRect?>(null) }
    var lastViewport by remember { mutableStateOf<IntRect?>(null) }
    SideEffect {
        if (visible && bounds != null && viewport != null) {
            lastBounds = bounds
            lastViewport = viewport
        }
    }
    val p = LocalParallaxPalette.current
    val lib = page.library
    val stream = remember(lib) { lib.links() }
    val links by stream.collectAsState(emptyList())
    val activity = page.integration.activity
    val available = page.address.isNotBlank()
    val contentAvailable = page.live != null && page.navigation.phase == NavigationPhase.Ready
    val clipboard = androidx.compose.ui.platform.LocalContext.current
        .getSystemService(android.content.ClipboardManager::class.java)
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl
    LaunchedEffect(visible) {
        if (!visible) {
            section = "Page"
            expandedReturn = false
        }
    }
    fun closeThen(action: () -> Unit): () -> Unit = {
        if (visible && section == "Page") { dismiss(); action() }
    }
    fun showSection(name: String): () -> Unit = {
        if (visible && section == "Page") { expandedReturn = true; section = name }
    }
    fun libraryAction(kind: String): () -> Unit {
        val existing = links.find { it.kind == kind && it.url == page.address }
        return closeThen {
            if (!privateSession && page.address.isNotBlank()) {
                if (existing == null) lib.save(Link(kind, page.address, page.title))
                else lib.remove(existing)
            }
        }
    }
    val bookmark = links.find { it.kind == "Bookmarks" && it.url == page.address }
    val favourite = links.find { it.kind == "Favourites" && it.url == page.address }
    val loading = page.navigation.phase == NavigationPhase.Loading
    val privateAvailable = android.os.Build.VERSION.SDK_INT >= 28
    val quick = if (available) listOf(
        QuickMenuAction(if (loading) "Stop loading" else "Refresh",
            if (loading) R.drawable.hugeicons_cancel_01 else R.drawable.hugeicons_reload,
            true, closeThen { if (loading) page.stop() else page.reload() }),
        QuickMenuAction("Copy link", R.drawable.hugeicons_copy_01, clipboard != null,
            closeThen { clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Address", page.address)) }),
        QuickMenuAction(if (bookmark == null) "Add bookmark" else "Remove bookmark",
            R.drawable.hugeicons_bookmark_01, !privateSession, libraryAction("Bookmarks")),
        QuickMenuAction("Back", if (rtl) R.drawable.hugeicons_arrow_right_01 else R.drawable.hugeicons_arrow_left_01,
            page.back, closeThen { page.goBack() }),
        QuickMenuAction("Forward", if (rtl) R.drawable.hugeicons_arrow_left_01 else R.drawable.hugeicons_arrow_right_01,
            page.forward, closeThen { page.goForward() }),
        QuickMenuAction("Share", R.drawable.hugeicons_share_01, true, closeThen {
            val share = android.content.Intent(android.content.Intent.ACTION_SEND)
                .setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, page.address)
            activity.startActivity(android.content.Intent.createChooser(share, null))
        })
    ) else if (privateSession) listOf(
        QuickMenuAction("New tab", R.drawable.hugeicons_add_01, true, closeThen(newTab)),
        QuickMenuAction("Tabs", R.drawable.hugeicons_layers_01, true, closeThen(showTabs)),
        QuickMenuAction("End private session", R.drawable.hugeicons_view_off, true,
            closeThen { activity.finishAndRemoveTask() })
    ) else listOf(
        QuickMenuAction("New tab", R.drawable.hugeicons_add_01, true, closeThen(newTab)),
        QuickMenuAction("Tabs", R.drawable.hugeicons_layers_01, true, closeThen(showTabs)),
        QuickMenuAction("History", R.drawable.hugeicons_clock_01, true, closeThen(showHistory)),
        QuickMenuAction("Bookmarks", R.drawable.hugeicons_bookmark_01, true, showSection("Bookmarks")),
        QuickMenuAction("Settings", R.drawable.hugeicons_settings_01, true, closeThen(showSettings)),
        QuickMenuAction("Private browsing", R.drawable.hugeicons_view_off, privateAvailable,
            closeThen(openPrivate))
    )

    AnimatedVisibility(visible && section == "Page",
        enter = fadeIn(tween(130)), exit = fadeOut(tween(100))) {
        DetentedMenuPanel(quick = quick, bounds = if (visible) bounds else lastBounds,
            viewport = if (visible) viewport else lastViewport, sample = sample,
            initialExpanded = expandedReturn, canExpand = available || !privateSession, active = visible && section == "Page",
            dismiss = dismiss) {
            if (available) {
                MenuAction("Find in page", R.drawable.hugeicons_search_01, showSection("Find in page"),
                    enabled = contentAvailable, navigates = true)
                MenuAction("Reader", R.drawable.hugeicons_file_01, showSection("Reader"),
                    enabled = contentAvailable, navigates = true)
                MenuAction(if (page.desktop) "Mobile site" else "Desktop site", R.drawable.hugeicons_computer,
                    closeThen { page.toggleDesktop() }, enabled = contentAvailable)
                if (!privateSession) MenuAction(
                    if (favourite == null) "Add to Favourites" else "Remove from Favourites",
                    R.drawable.hugeicons_favourite, libraryAction("Favourites"))
                ParallaxPanelDivider()
                MenuAction("New tab", R.drawable.hugeicons_add_01, closeThen(newTab))
                MenuAction("Tabs", R.drawable.hugeicons_layers_01, closeThen(showTabs))
                if (privateSession) MenuAction("End private session", R.drawable.hugeicons_view_off,
                    closeThen { activity.finishAndRemoveTask() })
                else {
                    MenuAction("History", R.drawable.hugeicons_clock_01, closeThen(showHistory))
                    MenuAction("Settings", R.drawable.hugeicons_settings_01, closeThen(showSettings))
                    if (privateAvailable) MenuAction("Private browsing", R.drawable.hugeicons_view_off,
                        closeThen(openPrivate))
                }
            }
            if (!privateSession) {
                ParallaxPanelDivider()
                Text("Library", Modifier.padding(start = 14.dp, top = 8.dp, bottom = 3.dp),
                    color = p.meta.pxColor, style = MaterialTheme.typography.labelMedium)
                if (available) MenuAction("Bookmarks", R.drawable.hugeicons_bookmark_01,
                    showSection("Bookmarks"), navigates = true)
                MenuAction("Favourites", R.drawable.hugeicons_favourite, showSection("Favourites"), navigates = true)
                MenuAction("Archive", R.drawable.hugeicons_archive_01, showSection("Archive"), navigates = true)
            }
        }
    }

    if (visible && section != "Page") {
        ModalBottomSheet(onDismissRequest = { section = "Page"; expandedReturn = true },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp), containerColor = p.panel.pxColor) {
            ParallaxPanelHeader(section, onBack = { section = "Page"; expandedReturn = true })
            LazyColumn(Modifier.fillMaxWidth().weight(1f, false),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 28.dp)) {
                when (section) {
                    "Reader" -> item { Reader(page) }
                    "Find in page" -> item { FindPanel(page) }
                    else -> {
                        val entries = if (privateSession) emptyList() else links.filter { it.kind == section }
                        if (entries.isEmpty()) item {
                            Text("Nothing in ${section.lowercase()} yet.", color = p.meta.pxColor,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 18.dp),
                                style = MaterialTheme.typography.bodyMedium)
                        }
                        items(entries, key = { "${it.kind}:${it.url}" }) { link ->
                            val title = link.title.ifBlank { displayHost(link.url) ?: link.url }
                            Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                StartLinkRow(link, modifier = Modifier.weight(1f),
                                    open = { if (!privateSession) { dismiss(); page.open(link.url) } })
                                ChromeIconAction(R.drawable.hugeicons_cancel_01, "Remove $title",
                                    onClick = { if (!privateSession) lib.remove(link) })
                            }
                            ParallaxPanelDivider(56)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetentedMenuPanel(quick: List<QuickMenuAction>, bounds: IntRect?, viewport: IntRect?,
                              sample: FrostSample?, initialExpanded: Boolean, canExpand: Boolean, active: Boolean,
                              dismiss: () -> Unit, fullActions: @Composable ColumnScope.() -> Unit) {
    val p = LocalParallaxPalette.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    BoxWithConstraints(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onTap = {}) }
        .testTag("page-actions-overlay").semantics {
        paneTitle = "Page actions"
    }) {
        // Use measured positions if available. During first layout or a
        // severely short viewport, keep a useful, safe neutral overlay.
        val hostWidth = with(density) { maxWidth.roundToPx() }.coerceAtLeast(1)
        val hostHeight = with(density) { maxHeight.roundToPx() }.coerceAtLeast(1)
        val margin = with(density) { 12.dp.roundToPx() }.coerceAtMost(hostWidth / 4)
        val known = bounds != null && viewport != null
        val width = if (known) bounds!!.width.coerceIn(1, hostWidth)
            else minOf(with(density) { 292.dp.roundToPx() }, (hostWidth - 2 * margin).coerceAtLeast(1))
        val bottom = if (known) (bounds!!.bottom - viewport!!.top).coerceIn(1, hostHeight)
            else (hostHeight - with(density) { 82.dp.roundToPx() }).coerceIn(maxOf(1, hostHeight / 2), hostHeight)
        val left = if (known) (bounds!!.left - viewport!!.left).coerceIn(0, hostWidth - width)
            else if (androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl) margin
            else (hostWidth - margin - width).coerceAtLeast(0)
        val maxHeightPx = (if (known) bounds!!.height else minOf(bottom, (hostHeight * .65f).roundToInt(),
            with(density) { 480.dp.roundToPx() })).coerceIn(1, bottom).toFloat()
        val lines = if (density.fontScale > 1.4f) 3 else 2
        val rowDp = maxOf(64f, 32f + 13f * density.fontScale * lines)
        val compactHeight = with(density) {
            (48.dp + (rowDp * ((quick.size + 2) / 3) + 12).dp).toPx()
        }.coerceAtMost(maxHeightPx)
        var expanded by remember { mutableStateOf(initialExpanded && canExpand) }
        var heightPx by remember { mutableFloatStateOf(if (initialExpanded && canExpand) maxHeightPx else compactHeight) }
        var settling by remember { mutableStateOf<Job?>(null) }
        var nestedDrag by remember { mutableStateOf(false) }
        val listScroll = rememberScrollState()

        // Recompute detents on rotation/font/inset changes, no invalid NaN
        // anchor, and no concurrent settling job after geometry moves.
        LaunchedEffect(compactHeight, maxHeightPx) {
            settling?.cancel()
            heightPx = if (expanded) maxHeightPx else compactHeight
            nestedDrag = false
        }
        LaunchedEffect(active) {
            if (active) {
                settling?.cancel()
                expanded = initialExpanded && canExpand
                heightPx = if (expanded) maxHeightPx else compactHeight
                listScroll.scrollTo(0)
                runCatching { focus.requestFocus() }
            }
        }
        fun settle(next: Boolean, velocityY: Float = 0f) {
            if (next && !canExpand) return
            settling?.cancel()
            expanded = next
            nestedDrag = false
            val target = if (next) maxHeightPx else compactHeight
            val from = heightPx
            settling = scope.launch {
                if (!next) listScroll.scrollTo(0)
                // Spring integrates direct finger velocity, with a bounded
                // range and near-critical damping; platform duration scale applies.
                animate(initialValue = from, targetValue = target,
                    initialVelocity = (-velocityY).takeIf { it.isFinite() }?.coerceIn(-5000f, 5000f) ?: 0f,
                    animationSpec = spring(dampingRatio = .94f, stiffness = 440f)) { value, _ ->
                    heightPx = value.coerceIn(compactHeight, maxHeightPx)
                }
                heightPx = target
            }
        }
        fun beginDrag() { settling?.cancel() }
        fun endDrag(velocity: Float) {
            if (maxHeightPx <= compactHeight) settle(velocity < 0f || expanded, velocity)
            else settle(menuTargetExpanded(expanded, heightPx, compactHeight, maxHeightPx,
                velocity, density.density), velocity)
        }
        val dragging = rememberDraggableState { delta ->
            heightPx = (heightPx - delta).coerceIn(compactHeight, maxHeightPx)
        }

        val showFull = canExpand && (expanded || heightPx > compactHeight + with(density) { 8.dp.toPx() })
        // Expanded content scrolls natively; only an unused downward delta at
        // scroll start can collapse the detent. Never consume WebView gestures.
        val nested = remember(listScroll, compactHeight, maxHeightPx, density.density) {
            object : NestedScrollConnection {
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    if (!expanded || source != NestedScrollSource.UserInput || available.y <= 0f ||
                        listScroll.value > 0 || maxHeightPx <= compactHeight) return Offset.Zero
                    if (!nestedDrag) { beginDrag(); nestedDrag = true }
                    val before = heightPx
                    heightPx = (heightPx - available.y).coerceIn(compactHeight, maxHeightPx)
                    return Offset(0f, (before - heightPx).coerceAtLeast(0f))
                }
                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (!nestedDrag) return Velocity.Zero
                    endDrag(available.y)
                    return Velocity(0f, available.y)
                }
            }
        }

        BackHandler(active) { if (expanded || heightPx > compactHeight + 1) settle(false) else dismiss() }

        // Full-window scrim intercepts outside taps; no opaque fake backdrop
        // and no pass-through. Keep the browser inactive at the shell too.
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .10f)).clickable(
            enabled = active, role = Role.Button, onClickLabel = "Dismiss page actions", onClick = dismiss))
        val panelHeight = heightPx.coerceIn(1f, maxHeightPx)
        FrostControl(if (known) sample else null,
            Modifier.absoluteOffset { IntOffset(left, bottom - panelHeight.roundToInt()) }
                .width(with(density) { width.toDp() }).height(with(density) { panelHeight.toDp() })
                .testTag("page-actions-panel")
                .semantics { stateDescription = if (expanded) "Expanded" else "Compact" }
                // Catch otherwise-empty card taps rather than falling through to scrim.
                .pointerInput(Unit) { detectTapGestures(onTap = {}) }
                .then(if (canExpand && !expanded) Modifier.draggable(dragging, Orientation.Vertical,
                    enabled = active,
                    // A sibling's real tap must win even during a spring. A
                    // drag still interrupts settling after vertical touch slop.
                    startDragImmediately = false,
                    onDragStarted = { beginDrag() }, onDragStopped = { endDrag(it) }) else Modifier),
            shape = RoundedCornerShape(25.dp), shadowDp = 5.dp,
            minimumOpacity = if (p.dark) .77f else .72f) {
            Column(Modifier.fillMaxSize().padding(horizontal = 9.dp, vertical = 4.dp)) {
                val label = if (!canExpand) "Page actions" else if (expanded) "Show fewer page actions" else "Show all page actions"
                // The fixed detent remains above the independently clipped
                // scrolling body for paint, hit testing and accessibility.
                // An offscreen list row must not occlude its 48dp target.
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).zIndex(1f)
                    .testTag("page-actions-detent").focusRequester(focus)
                    .semantics {
                        stateDescription = if (expanded) "Expanded" else "Compact"
                        if (canExpand) customActions = listOf(CustomAccessibilityAction(label) { settle(!expanded); true })
                    }
                    .then(if (expanded) Modifier.draggable(dragging, Orientation.Vertical,
                        enabled = active,
                        // Job.isActive is not observable Compose state and
                        // must never leave settled handle taps in drag mode.
                        startDragImmediately = false,
                        onDragStarted = { beginDrag() }, onDragStopped = { endDrag(it) }) else Modifier)
                    .clip(RoundedCornerShape(12.dp)).clickable(enabled = active && canExpand,
                        role = Role.Button, onClickLabel = label) { settle(!expanded) },
                    horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.width(28.dp).height(3.dp)
                            .background(p.secondary.pxColor.copy(alpha = .64f), RoundedCornerShape(3.dp)))
                        Spacer(Modifier.height(4.dp))
                        Text(label, style = MaterialTheme.typography.labelSmall, color = p.ink.pxColor)
                    }
                }
                // Compact content may scroll on an unusually tiny viewport to
                // keep all six genuine actions reachable; full body also has
                // nested collapse when scrolled to its start.
                Box(Modifier.fillMaxWidth().weight(1f).clipToBounds()
                    .testTag(if (showFull) "page-actions-expanded" else "page-actions-compact")) {
                    Column(Modifier.fillMaxSize()
                        .then(if (showFull) Modifier.testTag("page-actions-list").nestedScroll(nested)
                            else Modifier.testTag("page-actions-grid"))
                        .verticalScroll(listScroll, enabled = showFull || maxHeightPx <= compactHeight),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (row in quick.chunked(3)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                row.forEach { action ->
                                    NavTile(action.copy(enabled = active && action.enabled),
                                        Modifier.weight(1f).heightIn(min = rowDp.dp))
                                }
                                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                        if (showFull) {
                            ParallaxPanelDivider()
                            fullActions()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FindPanel(page: Page) {
    val web = page.live
    val p = LocalParallaxPalette.current
    if (web == null || page.navigation.phase != NavigationPhase.Ready) {
        Text("Open a page to find text.", color = p.meta.pxColor,
            modifier = Modifier.padding(16.dp))
        return
    }
    var term by remember { mutableStateOf(TextFieldValue()) }
    var status by remember { mutableStateOf("") }
    var hasMatches by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    DisposableEffect(web) {
        web.setFindListener { index, total, done ->
            if (done && page.live === web) {
                hasMatches = total > 0
                status = if (total == 0) "No matches" else "${index + 1} of $total"
            }
        }
        onDispose {
            if (page.live === web) {
                web.setFindListener(null)
                web.clearMatches()
            }
        }
    }
    ParallaxSearchField(term, { value ->
        val previous = term.text
        term = value
        if (value.text != previous && page.live === web) {
            hasMatches = false
            if (value.text.isEmpty()) { status = ""; web.clearMatches() }
            else web.findAllAsync(value.text)
        }
    }, placeholder = "Find text", inputDescription = "Find text",
        onSubmit = { focus.clearFocus() }, modifier = Modifier.fillMaxWidth(),
        keyboardType = KeyboardType.Text, imeAction = ImeAction.Search, privateInput = privateSession, focused = false)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { if (page.live === web) web.findNext(false) }, enabled = hasMatches,
            modifier = Modifier.heightIn(min = 48.dp)) { Text("Previous") }
        Text(status, color = p.meta.pxColor, style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { if (page.live === web) web.findNext(true) }, enabled = hasMatches,
            modifier = Modifier.heightIn(min = 48.dp)) { Text("Next") }
    }
}

@Composable
private fun Reader(page: Page) {
    val web = page.live
    val text by produceState<String?>(null, page.address, web) {
        if (web == null || page.navigation.phase != NavigationPhase.Ready) {
            value = "Open a readable page first."
            return@produceState
        }
        web.evaluateJavascript(
            """(() => {
                const node = document.querySelector('article') || document.querySelector('main') || document.body;
                return (node?.innerText || '').slice(0, 80000);
            })()"""
        ) { result ->
            if (page.live === web) value = (runCatching { org.json.JSONTokener(result).nextValue() as? String }
                .getOrNull().orEmpty().trim()).ifEmpty { "No readable text on this page." }
        }
    }
    Column(Modifier.padding(horizontal = 8.dp, vertical = 16.dp)) {
        Text(displayHost(page.address).orEmpty(), style = MaterialTheme.typography.labelLarge,
            color = LocalParallaxPalette.current.meta.pxColor)
        Spacer(Modifier.height(16.dp))
        androidx.compose.foundation.text.selection.SelectionContainer {
            Text(text ?: "Loading…", style = MaterialTheme.typography.bodyLarge)
        }
    }
}
