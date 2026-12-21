package dev.parallax.browser

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun StartPage(page: Page) {
    val links by remember { page.library.dao.links() }.collectAsState(emptyList())
    val prefs by page.library.prefs.collectAsState()
    val base = MaterialTheme.colorScheme.background
    val ink = MaterialTheme.colorScheme.onBackground
    val tint = when (prefs["Wallpaper"]) {
        "Ocean" -> lerp(base,Color(0xff258ad0),.32f)
        "Plum" -> lerp(base,Color(0xffa04888),.32f)
        else -> base
    }
    LazyColumn(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(tint,base))),
        contentPadding = PaddingValues(26.dp,64.dp,26.dp,104.dp), verticalArrangement = Arrangement.Center) {
        item { Text(if (privateSession) "Private browsing" else "Parallax", Modifier.padding(vertical = 24.dp), ink, style = MaterialTheme.typography.headlineLarge) }
        for (kind in listOf("Favourites","History")) {
            if (kind == "History" && prefs["Recents"] != "On") continue
            val entries = links.filter { it.kind == kind }.take(6)
            if (entries.isNotEmpty()) item { Text(if (kind=="History") "Recent" else kind, Modifier.padding(vertical=12.dp), ink.copy(alpha=.75f)) }
            items(entries) { link ->
                Text(link.title.ifBlank { link.url }, Modifier.fillMaxWidth().clickable { page.open(link.url) }
                    .padding(vertical=14.dp), ink, maxLines=1, overflow=TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
fun Choice(page: Page, name: String, options: List<String>) {
    val prefs by page.library.prefs.collectAsState()
    val value = prefs[name] ?: options.first()
    Row(Modifier.fillMaxWidth().clickable { page.library.set(name,options[(options.indexOf(value)+1)%options.size]) }
        .padding(18.dp,14.dp)) {
        Text(name,Modifier.weight(1f))
        Text(value,color=MaterialTheme.colorScheme.primary)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserMenu(page: Page, visible: Boolean, showTabs: () -> Unit, dismiss: () -> Unit) {
    if (!visible) return
    var section by remember { mutableStateOf("Page") }
    val lib = page.library
    val stream = remember { lib.dao.links() }
    val links by stream.collectAsState(emptyList())
    val activity = page.integration.activity
    val available = page.address.isNotBlank()
    if (section == "Page") {
        val maxMenuHeight = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp - 110).coerceIn(100, 390).dp
        val gap = with(androidx.compose.ui.platform.LocalDensity.current) { 8.dp.roundToPx() }
        val position = remember(gap) {
            object : androidx.compose.ui.window.PopupPositionProvider {
                override fun calculatePosition(
                    anchorBounds: androidx.compose.ui.unit.IntRect,
                    windowSize: androidx.compose.ui.unit.IntSize,
                    layoutDirection: androidx.compose.ui.unit.LayoutDirection,
                    popupContentSize: androidx.compose.ui.unit.IntSize
                ) = androidx.compose.ui.unit.IntOffset(
                    (anchorBounds.right - popupContentSize.width).coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
                    (anchorBounds.top - popupContentSize.height - gap).coerceAtLeast(gap)
                )
            }
        }
        val clipboard = androidx.compose.ui.platform.LocalContext.current
            .getSystemService(android.content.ClipboardManager::class.java)
        androidx.compose.ui.window.Popup(position, dismiss,
            androidx.compose.ui.window.PopupProperties(focusable = true)) {
            val enter = remember { androidx.compose.animation.core.Animatable(.96f) }
            LaunchedEffect(Unit) { enter.animateTo(1f, androidx.compose.animation.core.tween(180)) }
            Surface(Modifier.width(224.dp).graphicsLayer {
                scaleX = enter.value
                scaleY = enter.value
                transformOrigin = TransformOrigin(1f, 1f)
            }, shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 8.dp) {
                Column(Modifier.heightIn(max = maxMenuHeight).verticalScroll(rememberScrollState()).padding(vertical = 5.dp)) {
                    fun closeThen(action: () -> Unit): () -> Unit = { dismiss(); action() }
                    DropdownMenuItem({ Text("Tabs") }, closeThen(showTabs))
                    if (!privateSession) DropdownMenuItem({ Text("Settings") }, { section = "Settings" })
                    if (available) {
                        DropdownMenuItem({ Text("Reload") }, closeThen { page.web.reload() })
                        DropdownMenuItem({ Text("Back") }, closeThen { page.web.goBack() }, enabled = page.back)
                        DropdownMenuItem({ Text("Forward") }, closeThen { page.web.goForward() }, enabled = page.forward)
                        HorizontalDivider(Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.outline.copy(alpha = .22f))
                        DropdownMenuItem({ Text("Copy address") }, closeThen {
                            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Address", page.address))
                        })
                        DropdownMenuItem({ Text("Share") }, closeThen {
                            val share = android.content.Intent(android.content.Intent.ACTION_SEND)
                                .setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT,page.address)
                            activity.startActivity(android.content.Intent.createChooser(share,null))
                        })
                        DropdownMenuItem({ Text("Find in page") }, { section = "Find in page" })
                        DropdownMenuItem({ Text("Reader") }, { section = "Reader" })
                        DropdownMenuItem({ Text(if (page.desktop) "Mobile site" else "Desktop site") }, closeThen { page.toggleDesktop() })
                        if (!privateSession) for (kind in listOf("Bookmarks", "Favourites")) {
                            val existing = links.find { it.kind == kind && it.url == page.address }
                            DropdownMenuItem({ Text(if (existing == null) "Add to $kind" else "Remove from $kind") }, closeThen {
                                if (existing == null) lib.save(Link(kind, page.address, page.title)) else lib.remove(existing)
                            })
                        }
                    }
                    if (privateSession) {
                        DropdownMenuItem({ Text("End private session") }, closeThen { activity.finishAndRemoveTask() })
                    } else {
                        if (android.os.Build.VERSION.SDK_INT >= 28) DropdownMenuItem({ Text("Private browsing") }, closeThen {
                            activity.startActivity(android.content.Intent(activity,PrivateActivity::class.java)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                        })
                        for (name in listOf("Bookmarks", "Favourites", "History", "Archive")) {
                            DropdownMenuItem({ Text(name) }, { section = name })
                        }
                    }
                }
            }
        }
        return
    }
    ModalBottomSheet(onDismissRequest=dismiss, sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)) {
        Row(Modifier.fillMaxWidth().padding(horizontal=16.dp), verticalAlignment=Alignment.CenterVertically) {
            Text(section, Modifier.weight(1f), style=MaterialTheme.typography.titleLarge)
            TextButton({ section = "Page" }) { Text("Back") }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f,false), contentPadding=PaddingValues(bottom=28.dp)) {
            when(section) {
                "Reader" -> item { Reader(page) }
                "Find in page" -> item { FindPanel(page) }
                "Settings" -> item {
                    TextButton({ page.integration.defaultBrowser() }) { Text("Set default browser") }
                    Choice(page,"Engine",engines.keys.toList())
                    Choice(page,"Recents",listOf("Off","On"))
                    Choice(page,"Google suggestions",listOf("Off","On"))
                    Choice(page,"Appearance",listOf("System","Light","Dark"))
                    Choice(page,"Websites",listOf("System","Light","Dark"))
                    Choice(page,"Force dark",listOf("Off","On"))
                    android.net.Uri.parse(page.address).host?.let {
                        Choice(page,"Dark on $it",listOf("Default","Off","On"))
                    }
                    Choice(page,"Blocking",listOf("On","Off"))
                    android.net.Uri.parse(page.address).host?.let {
                        Choice(page,"Block on $it",listOf("On","Off"))
                    }
                    Text("Reload after changing site controls. Filters by the EasyList authors at easylist.to (EasyList and EasyPrivacy).",Modifier.padding(16.dp),style=MaterialTheme.typography.bodySmall)
                    TextButton({ section = "Clear site data" }) { Text("Clear cookies and site storage") }
                    Choice(page,"Wallpaper",listOf("Night","Ocean","Plum"))
                }
                "Clear site data" -> item {
                    Text("This signs you out of sites. History and bookmarks are kept.",Modifier.padding(18.dp))
                    TextButton({
                        android.webkit.CookieManager.getInstance().removeAllCookies(null)
                        android.webkit.WebStorage.getInstance().deleteAllData()
                        page.web.clearCache(true)
                        dismiss()
                    }) { Text("Clear site data now") }
                }
                else -> {
                    val entries = links.filter { it.kind == section }
                    if (entries.isEmpty()) item { Text("Nothing here yet",Modifier.padding(20.dp)) }
                    if(section=="History" && entries.isNotEmpty()) item {
                        TextButton({lib.clear(section)}) { Text("Clear history") }
                    }
                    items(entries) { link ->
                        Row(Modifier.fillMaxWidth().padding(horizontal=16.dp), verticalAlignment=Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).clickable { page.open(link.url); dismiss() }.padding(vertical=12.dp)) {
                                Text(link.title.ifBlank { link.url },maxLines=1,overflow=TextOverflow.Ellipsis)
                                Text(link.url,style=MaterialTheme.typography.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis)
                            }
                            TextButton({lib.remove(link)}) { Text("Remove") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FindPanel(page: Page) {
    var term by remember { mutableStateOf(TextFieldValue()) }
    var status by remember { mutableStateOf("") }
    val selection = LocalBrowserSelection.current
    val web = page.web
    DisposableEffect(web) {
        web.setFindListener { index, total, done ->
            if (done) status = if (total == 0) "No matches" else "${index+1} of $total"
        }
        onDispose { web.setFindListener(null); web.clearMatches() }
    }
    OutlinedTextField(term, { value ->
        val previous = term.text
        term = value
        if (value.text != previous) {
            if (value.text.isEmpty()) { status = ""; web.clearMatches() }
            else web.findAllAsync(value.text)
        }
    }, Modifier.fillMaxWidth().padding(14.dp), singleLine = true, label = { Text("Find text") },
        colors = OutlinedTextFieldDefaults.colors(
            cursorColor = selection.caret,
            selectionColors = selection.selectionColors
        ),
        visualTransformation = selection.selectedText(term.selection))
    Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically) {
        TextButton({web.findNext(false)}) {Text("Previous")}
        Text(status)
        TextButton({web.findNext(true)}) {Text("Next")}
    }
}

@Composable
private fun Reader(page: Page) {
    val text by produceState<String?>(null, page.address) {
        page.web.evaluateJavascript(
            """(() => {
                const node = document.querySelector('article') || document.querySelector('main') || document.body;
                return (node?.innerText || '').slice(0, 80000);
            })()"""
        ) { result ->
            value = (runCatching { org.json.JSONTokener(result).nextValue() as? String }
                .getOrNull().orEmpty().trim()).ifEmpty { "No readable text on this page." }
        }
    }
    Column(Modifier.padding(horizontal=22.dp, vertical=16.dp)) {
        Text(displayHost(page.address).orEmpty(), style=MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(16.dp))
        androidx.compose.foundation.text.selection.SelectionContainer {
            Text(text ?: "Loading…", style=MaterialTheme.typography.bodyLarge)
        }
    }
}
