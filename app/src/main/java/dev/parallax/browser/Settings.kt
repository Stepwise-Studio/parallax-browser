package dev.parallax.browser

import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.style.TextOverflow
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

private data class SettingChoice(
    val key: String,
    val title: String,
    val values: List<String>,
    val description: String? = null
)

private val searchEngine = SettingChoice("Engine", "Search engine", engines.keys.toList())
private val appAppearance = SettingChoice("Appearance", "App appearance", listOf("System", "Light", "Dark"))
private val websiteAppearance = SettingChoice("Websites", "Website appearance", listOf("System", "Light", "Dark"))
private val wallpaper = SettingChoice("Wallpaper", "Start-page wallpaper", listOf("Night", "Ocean", "Plum"))

@Composable
internal fun BrowserSettings(page: Page, onBack: () -> Unit) {
    val library = page.library
    val preferences by library.prefs.collectAsState()
    val host = remember(page.address) { Uri.parse(page.address).host }
    var choice by remember { mutableStateOf<SettingChoice?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    @Composable
    fun ChoiceRow(setting: SettingChoice) {
        val tint = MaterialTheme.colorScheme.onSurfaceVariant
        SettingsRow(setting.title, setting.description,
            modifier = Modifier.clickable(role = Role.Button) { choice = setting },
            currentValue = preferences[setting.key] ?: setting.values.first()) {
            Canvas(Modifier.size(18.dp)) {
                val dx = size.width * if (layoutDirection == LayoutDirection.Ltr) .14f else -.14f
                val tip = center + Offset(dx, 0f)
                for (dy in listOf(-.28f, .28f)) {
                    drawLine(tint, center + Offset(-dx, size.height * dy), tip,
                        strokeWidth = 1.75.dp.toPx(), cap = StrokeCap.Round)
                }
            }
        }
    }

    @Composable
    fun ToggleRow(key: String, title: String, description: String, defaultOn: Boolean = false) {
        val checked = preferences[key]?.let { it == "On" } ?: defaultOn
        SettingsRow(title, description, Modifier.toggleable(
            value = checked,
            role = Role.Switch,
            onValueChange = { library.set(key, if (it) "On" else "Off") }
        )) {
            Switch(checked = checked, onCheckedChange = null)
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("Back") }
            Spacer(Modifier.width(8.dp))
            Text("Settings", Modifier.semantics { heading() }, color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.headlineSmall)
        }

        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                Modifier.widthIn(max = 680.dp).fillMaxWidth().testTag("parallax-settings"),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                item {
                    SettingsGroup("Search and home") {
                        ChoiceRow(searchEngine)
                        SettingsDivider()
                        ToggleRow("Recents", "Recent links", "Show recently visited pages on the start page.")
                        SettingsDivider()
                        ToggleRow("Google suggestions", "Google suggestions",
                            "Send address-bar input to Google for search suggestions.")
                    }
                }
                item {
                    SettingsGroup("Appearance") {
                        ChoiceRow(appAppearance)
                        SettingsDivider()
                        ChoiceRow(websiteAppearance)
                        SettingsDivider()
                        ToggleRow("Force dark", "Darken light websites",
                            "Applies to sites without a dark theme where Android supports it.")
                        SettingsDivider()
                        ChoiceRow(wallpaper)
                    }
                }
                item {
                    SettingsGroup("Site controls") {
                        ToggleRow("Blocking", "Ad and tracker blocking",
                            "Uses EasyList and EasyPrivacy. Reload a page after changing its controls.", defaultOn = true)
                        if (host != null) {
                            SettingsDivider()
                            ChoiceRow(SettingChoice("Block on $host", "Blocking on $host", listOf("On", "Off"),
                                "Only applies when global blocking is on."))
                            SettingsDivider()
                            ChoiceRow(SettingChoice("Dark on $host", "Darkening on $host",
                                listOf("Default", "Off", "On")))
                        }
                    }
                }
                if (!privateSession) item {
                    PasswordProvidersGroup(page.integration.activity)
                }
                item {
                    SettingsGroup("Browser and privacy") {
                        SettingsRow("Set default browser", "Open Android’s browser chooser.",
                            Modifier.clickable(role = Role.Button) { page.integration.defaultBrowser() })
                        SettingsDivider()
                        SettingsRow("Clear cookies and site storage", "Keeps history and bookmarks.",
                            Modifier.clickable(role = Role.Button) { confirmClear = true })
                    }
                }
            }
        }
    }

    choice?.let { setting ->
        val selected = preferences[setting.key] ?: setting.values.first()
        AlertDialog(
            onDismissRequest = { choice = null },
            title = { Text(setting.title) },
            text = {
                Column(Modifier.selectableGroup()) {
                    for (value in setting.values) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                            selected = selected == value,
                            role = Role.RadioButton,
                            onClick = { library.set(setting.key, value); choice = null }
                        ), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected == value, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Text(value)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choice = null }) { Text("Cancel") } }
        )
    }

    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("Clear site data?") },
        text = { Text("This signs you out of sites. History and bookmarks are kept.") },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        confirmButton = {
            TextButton(onClick = {
                CookieManager.getInstance().removeAllCookies(null)
                WebStorage.getInstance().deleteAllData()
                page.web.clearCache(true)
                confirmClear = false
            }) { Text("Clear site data now") }
        }
    )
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
    SettingsGroup("Passwords and autofill") {
        SettingsRow(
            "Android autofill",
            "Android and your chosen provider handle saved passwords. Parallax doesn’t read or store them.",
            Modifier.testTag("android-autofill-status").semantics(mergeDescendants = true) {}
        ) {
            Text(state.label, color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium)
        }
        SettingsDivider()
        SettingsRow(
            "Open Android Settings",
            if (manual) "Open Settings manually and search for “passwords” or “autofill”."
            else "Search for “passwords” or “autofill”. Use your provider’s own sign-in to view saved passwords.",
            Modifier.clickable(role = Role.Button) { manual = !openAndroidPasswordSettings(activity) }
        )
    }
}

@Composable
private fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        Text(title, Modifier.padding(start = 16.dp, bottom = 8.dp).semantics { heading() },
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(vertical = 4.dp), content = content)
        }
    }
}

@Composable
private fun SettingsDivider() = HorizontalDivider(
    Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .55f)
)

@Composable
private fun SettingsRow(
    title: String, description: String?, modifier: Modifier = Modifier,
    currentValue: String? = null,
    trailing: @Composable () -> Unit = {}
) {
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (currentValue != null) Text(currentValue, color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (description != null) Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall)
        }
        trailing()
    }
}
