package dev.parallax.browser

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class SettingChoice(val key: String, val title: String, val values: List<String>)

private val searchEngine = SettingChoice("Engine", "Search engine", engines.keys.toList())
private val appAppearance = SettingChoice("Appearance", "App appearance", listOf("System", "Light", "Dark"))
private val websiteAppearance = SettingChoice("Websites", "Website appearance", listOf("System", "Light", "Dark"))
private val wallpaper = SettingChoice("Wallpaper", "Start-page wallpaper", listOf("Night", "Ocean", "Plum"))
private enum class SettingsPicker { Icon, Artwork }

@Composable
private fun CompactSettingsSwitch(checked: Boolean, enabled: Boolean) {
    val p = LocalParallaxPalette.current
    val progress by animateFloatAsState(if (checked) 1f else 0f, tween(140), label = "settings switch")
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(Modifier.size(SettingsToggleMetrics.TrackWidthDp.dp, SettingsToggleMetrics.TrackHeightDp.dp)) {
        val alpha = if (enabled) 1f else .5f
        val track = lerp(p.well.pxColor, p.ink.pxColor, progress).copy(alpha = alpha)
        val thumb = lerp(p.meta.pxColor, p.canvas.pxColor, progress).copy(alpha = alpha)
        val corner = CornerRadius(size.height / 2f)
        drawRoundRect(track, cornerRadius = corner)
        val stroke = 1.dp.toPx()
        drawRoundRect(
            color = lerp(p.meta.pxColor, p.ink.pxColor, progress).copy(alpha = alpha),
            topLeft = Offset(stroke / 2f, stroke / 2f),
            size = Size(size.width - stroke, size.height - stroke),
            cornerRadius = CornerRadius((size.height - stroke) / 2),
            style = Stroke(stroke)
        )
        drawCircle(thumb, SettingsToggleMetrics.ThumbDiameterDp.dp.toPx() / 2,
            center = Offset(SettingsToggleMetrics.thumbCenterDp(progress, rtl).dp.toPx(), size.height / 2))
    }
}

@Composable
internal fun BrowserSettings(page: Page, onBack: () -> Unit,
                             siteData: SiteDataStatus, onClearSiteData: () -> Unit) {
    val library = page.library
    val activity = page.integration.activity
    val preferences by library.prefs.collectAsState()
    val host = remember(page.address) { Uri.parse(page.address).host }
    val regular = !privateSession
    var choice by remember { mutableStateOf<SettingChoice?>(null) }
    var picker by remember { mutableStateOf<SettingsPicker?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    val palette = LocalParallaxPalette.current

    // App-wide launcher choices never read or change their state from a private session.
    var launcherState by remember(activity, regular) {
        mutableStateOf(if (regular) LauncherIconController.read(activity) else null)
    }
    var changingIcon by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    DisposableEffect(activity, regular) {
        val observer = LifecycleEventObserver { _, event ->
            if (regular && event == Lifecycle.Event.ON_RESUME && !changingIcon)
                launcherState = LauncherIconController.read(activity)
        }
        if (regular) activity.lifecycle.addObserver(observer)
        onDispose { if (regular) activity.lifecycle.removeObserver(observer) }
    }

    BackHandler(enabled = picker != null) { if (!changingIcon) picker = null }

    @Composable
    fun ChoiceRow(setting: SettingChoice) {
        SettingsRow(setting.title,
            modifier = Modifier.clickable(enabled = regular, role = Role.Button) { choice = setting },
            currentValue = preferences[setting.key] ?: setting.values.first()) {
            SettingsChevron()
        }
    }

    @Composable
    fun ToggleRow(key: String, title: String, defaultOn: Boolean = false) {
        val checked = (regular || key != "Local suggestions") && (preferences[key]?.let { it == "On" } ?: defaultOn)
        SettingsRow(title, modifier = Modifier.toggleable(
            value = checked, enabled = regular, role = Role.Switch,
            onValueChange = { library.set(key, if (it) "On" else "Off") }
        )) {
            CompactSettingsSwitch(checked, enabled = regular)
        }
    }

    if (picker == SettingsPicker.Icon && regular) {
        IconPicker(launcherState ?: LauncherIconState(null, false, "Icon state unavailable."),
            changing = changingIcon, onBack = { if (!changingIcon) picker = null },
            onSelect = { icon ->
                if (!changingIcon && launcherState?.supportsChanging == true) {
                    changingIcon = true
                    scope.launch {
                        try {
                            launcherState = withContext(Dispatchers.IO) { LauncherIconController.choose(activity, icon) }
                        } finally {
                            changingIcon = false
                        }
                    }
                }
            })
        return
    }

    if (picker == SettingsPicker.Artwork && regular) {
        ArtworkPicker(HomeArtwork.fromId(preferences[homeArtworkPreferenceKey]), onBack = { picker = null },
            onSelect = { library.set(homeArtworkPreferenceKey, it.id) })
        return
    }

    Column(Modifier.fillMaxSize()) {
        ParallaxPanelHeader("Settings", onBack = onBack, backEnabled = !siteData.running)
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                Modifier.widthIn(max = 680.dp).fillMaxWidth().fillMaxHeight().testTag("parallax-settings"),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                if (!regular) item {
                    SettingsNote("App preferences can be changed in your regular browser session.")
                }
                item {
                    SettingsGroup("Search and home",
                        if (regular) "Suggestions use on-device history and saved links." else
                            "Private browsing does not use regular history or saved-link suggestions.") {
                        ChoiceRow(searchEngine)
                        SettingsDivider()
                        ToggleRow("Local suggestions", "Search suggestions", defaultOn = true)
                        SettingsDivider()
                        ToggleRow("Recents", "Recent links")
                    }
                }
                item {
                    SettingsGroup("Appearance",
                        "Darkening applies to sites without a dark theme where Android supports it.") {
                        ChoiceRow(appAppearance)
                        if (regular) {
                            SettingsDivider()
                            SettingsRow("App icon", modifier = Modifier.clickable(role = Role.Button) {
                                launcherState = LauncherIconController.read(activity)
                                picker = SettingsPicker.Icon
                            }, currentValue = launcherState?.selected?.title ?: "Unavailable") {
                                SettingsChevron()
                            }
                            SettingsDivider()
                            SettingsRow("Home artwork", modifier = Modifier.clickable(role = Role.Button) {
                                picker = SettingsPicker.Artwork
                            }, currentValue = HomeArtwork.fromId(preferences[homeArtworkPreferenceKey]).title) {
                                SettingsChevron()
                            }
                        }
                        SettingsDivider()
                        ChoiceRow(wallpaper)
                        SettingsDivider()
                        ChoiceRow(websiteAppearance)
                        SettingsDivider()
                        ToggleRow("Force dark", "Darken light websites")
                    }
                }
                item {
                    SettingsGroup("Site controls",
                        "Uses EasyList and EasyPrivacy. Reload after changes. Per-site blocking requires global blocking.") {
                        ToggleRow("Blocking", "Ad and tracker blocking", defaultOn = true)
                        if (host != null) {
                            SettingsDivider()
                            ChoiceRow(SettingChoice("Block on $host", "Blocking on $host", listOf("On", "Off")))
                            SettingsDivider()
                            ChoiceRow(SettingChoice("Dark on $host", "Darkening on $host", listOf("Default", "Off", "On")))
                        }
                    }
                }
                if (regular) item { PasswordProvidersGroup(activity) }
                item {
                    SettingsGroup("Browser and privacy",
                        "Clearing site data keeps your tabs, history and bookmarks.") {
                        SettingsRow("Set default browser", modifier = Modifier.clickable(role = Role.Button) {
                            page.integration.defaultBrowser()
                        }) { SettingsChevron() }
                        SettingsDivider()
                        SettingsRow("Clear cookies and site storage", description = siteData.message,
                            modifier = Modifier.clickable(enabled = regular && !siteData.running, role = Role.Button) {
                                confirmClear = true
                            }, destructive = true) { SettingsChevron() }
                    }
                }
            }
        }
    }

    choice?.let { setting ->
        val selected = preferences[setting.key] ?: setting.values.first()
        AlertDialog(onDismissRequest = { choice = null }, title = { Text(setting.title) },
            text = {
                Column(Modifier.selectableGroup()) {
                    setting.values.forEach { value ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                            selected = selected == value, role = Role.RadioButton,
                            onClick = { library.set(setting.key, value); choice = null }
                        ), verticalAlignment = Alignment.CenterVertically) {
                            SettingsRadioMark(selected == value)
                            Spacer(Modifier.width(12.dp))
                            Text(value)
                        }
                    }
                }
            }, confirmButton = { TextButton(onClick = { choice = null }) { Text("Cancel") } })
    }

    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false }, title = { Text("Clear site data?") },
        text = { Text("This closes live regular pages and signs you out. Unsaved forms may be lost. Tabs, history and bookmarks are kept. Reopened pages can store new data.") },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        confirmButton = {
            TextButton(onClick = { confirmClear = false; onClearSiteData() }) {
                Text("Clear site data now", color = palette.danger.pxColor)
            }
        }
    )
}

@Composable
private fun SettingsChevron() {
    val chevron = if (LocalLayoutDirection.current == LayoutDirection.Ltr)
        R.drawable.hugeicons_arrow_right_01 else R.drawable.hugeicons_arrow_left_01
    Icon(painterResource(chevron), contentDescription = null, modifier = Modifier.size(16.dp),
        tint = LocalParallaxPalette.current.meta.pxColor)
}

@Composable
private fun SettingsRadioMark(selected: Boolean) {
    val p = LocalParallaxPalette.current
    Canvas(Modifier.size(18.dp)) {
        val stroke = 1.dp.toPx()
        if (selected) {
            drawCircle(p.ink.pxColor)
            val c = p.canvas.pxColor
            drawLine(c, Offset(size.width*.29f, size.height*.50f),
                Offset(size.width*.44f, size.height*.65f), strokeWidth = 1.8.dp.toPx())
            drawLine(c, Offset(size.width*.44f, size.height*.65f),
                Offset(size.width*.73f, size.height*.36f), strokeWidth = 1.8.dp.toPx())
        } else drawCircle(p.meta.pxColor, radius = size.minDimension / 2 - stroke / 2, style = Stroke(stroke))
    }
}

@Composable
private fun IconPicker(state: LauncherIconState, changing: Boolean, onBack: () -> Unit,
                       onSelect: (LauncherIcon) -> Unit) {
    Column(Modifier.fillMaxSize()) {
        ParallaxPanelHeader("App icon", onBack, backEnabled = !changing)
        PickerGrid(title = "Make Parallax yours.", caption = if (state.supportsChanging) "Choose a launcher icon."
            else "Launcher icon changes require Android 13 or later.",
            items = LauncherIcon.entries, selected = state.selected,
            enabled = state.supportsChanging && !changing,
            label = { it.title }, detail = { null }, onSelect = onSelect,
            footer = state.message ?: "Your launcher may refresh after you return Home. System settings and splash use the default icon.",
            busy = changing, testTag = "parallax-icon-picker") { icon ->
            Image(painterResource(icon.preview), contentDescription = null, modifier = Modifier.size(80.dp))
        }
    }
}

@Composable
private fun ArtworkPicker(selected: HomeArtwork, onBack: () -> Unit, onSelect: (HomeArtwork) -> Unit) {
    Column(Modifier.fillMaxSize()) {
        ParallaxPanelHeader("Home artwork", onBack)
        PickerGrid(title = "A quieter kind of motion.", caption = "Choose the art on your start page.",
            items = HomeArtwork.entries, selected = selected, enabled = true,
            label = { it.title }, detail = { it.subtitle }, onSelect = onSelect,
            footer = "Art previews are still. Return to your start page to see the selected animation.",
            testTag = "parallax-artwork-picker") { artwork ->
            HomeArtworkPreview(artwork, Modifier.fillMaxWidth().height(80.dp))
        }
    }
}

/** A grid of choices, not extra nested click actions: semantic selection on the
 * card, decorative images/mark, naturally growing height at large text. */
@Composable
private fun <T> PickerGrid(title: String, caption: String, items: List<T>, selected: T?,
                           enabled: Boolean, label: (T) -> String, detail: (T) -> String?,
                           onSelect: (T) -> Unit, footer: String, busy: Boolean = false,
                           testTag: String, preview: @Composable (T) -> Unit) {
    val p = LocalParallaxPalette.current
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        BoxWithConstraints(Modifier.widthIn(max = 680.dp).fillMaxWidth().fillMaxHeight()) {
            val single = maxWidth < 320.dp || LocalDensity.current.fontScale > 1.35f
            LazyColumn(Modifier.fillMaxSize().testTag(testTag).selectableGroup(), contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    Column(Modifier.padding(start = 6.dp, bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(title, style = MaterialTheme.typography.titleLarge, color = p.ink.pxColor)
                        Text(caption, style = MaterialTheme.typography.bodyMedium, color = p.meta.pxColor)
                    }
                }
                val rows = items.chunked(if (single) 1 else 2)
                items(rows.size) { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        for (item in rows[row]) {
                            val active = item == selected
                            Surface(Modifier.weight(1f).selectable(selected = active, enabled = enabled,
                                role = Role.RadioButton, onClick = { onSelect(item) }),
                                shape = RoundedCornerShape(16.dp), color = p.panel.pxColor,
                                border = BorderStroke(if (active) 1.5.dp else .75.dp,
                                    if (active) p.ink.pxColor else p.line.pxColor)) {
                                Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 14.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    preview(item)
                                    Text(label(item), style = MaterialTheme.typography.titleSmall, color = p.ink.pxColor)
                                    detail(item)?.let {
                                        Text(it, style = MaterialTheme.typography.bodySmall,
                                            color = p.meta.pxColor)
                                    }
                                    SettingsRadioMark(active)
                                }
                            }
                        }
                        if (!single && rows[row].size == 1) Spacer(Modifier.weight(1f))
                    }
                }
                item { SettingsNote(if (busy) "Applying launcher icon…" else footer) }
            }
        }
    }
}

@Composable
private fun PasswordProvidersGroup(activity: MainActivity) {
    var state by remember(activity) { mutableStateOf(androidAutofillAvailability(activity, privateSession)) }
    var manual by remember { mutableStateOf(false) }
    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) state = androidAutofillAvailability(activity, privateSession)
        }
        activity.lifecycle.addObserver(observer)
        onDispose { activity.lifecycle.removeObserver(observer) }
    }
    SettingsGroup("Passwords and autofill",
        if (manual) "Open Settings manually and search for passwords or autofill. Android and your provider handle saved passwords."
        else "Android and your chosen provider handle saved passwords. Parallax doesn’t read or store them. Search Android Settings for passwords or autofill.") {
        SettingsRow("Android autofill", modifier = Modifier.testTag("android-autofill-status")
            .semantics(mergeDescendants = true) {}, currentValue = state.label)
        SettingsDivider()
        SettingsRow("Open Android Settings", modifier = Modifier.clickable(role = Role.Button) {
            manual = !openAndroidPasswordSettings(activity)
        }) { SettingsChevron() }
    }
}

@Composable
private fun SettingsNote(text: String) {
    Text(text, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        color = LocalParallaxPalette.current.meta.pxColor, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun SettingsGroup(title: String, footer: String? = null,
                          content: @Composable ColumnScope.() -> Unit) {
    val p = LocalParallaxPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(title, Modifier.padding(start = 6.dp).semantics { heading() },
            color = p.meta.pxColor, style = MaterialTheme.typography.labelMedium)
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = p.panel.pxColor) {
            Column(content = content)
        }
        if (footer != null) SettingsNote(footer)
    }
}

@Composable
private fun SettingsDivider() = ParallaxPanelDivider()

@Composable
private fun SettingsRow(
    title: String, description: String? = null, modifier: Modifier = Modifier,
    currentValue: String? = null, destructive: Boolean = false,
    trailing: @Composable () -> Unit = {}
) {
    val p = LocalParallaxPalette.current
    BoxWithConstraints(modifier.fillMaxWidth().heightIn(min = SettingsToggleMetrics.RowMinHeightDp.dp)
        .padding(horizontal = 16.dp, vertical = 9.dp)) {
        val stackValue = currentValue != null && (maxWidth < 292.dp || LocalDensity.current.fontScale > 1.2f)
        Row(Modifier.fillMaxWidth().align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge,
                    color = if (destructive) p.danger.pxColor else p.ink.pxColor)
                if (stackValue && currentValue != null) Text(currentValue,
                    color = p.meta.pxColor, style = MaterialTheme.typography.bodySmall)
                if (description != null) Text(description,
                    color = p.meta.pxColor, style = MaterialTheme.typography.bodySmall)
            }
            if (!stackValue && currentValue != null) {
                Text(currentValue, Modifier.widthIn(max = 110.dp), maxLines = 2,
                    overflow = TextOverflow.Ellipsis, color = p.meta.pxColor,
                    style = MaterialTheme.typography.bodySmall)
            }
            trailing()
        }
    }
}
