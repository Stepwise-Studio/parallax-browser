package dev.parallax.browser

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import kotlinx.coroutines.flow.first
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

internal data class HistoryDay(val date: LocalDate, val visits: List<Link>)

internal fun groupHistory(links: List<Link>, query: String, zone: ZoneId): List<HistoryDay> {
    val terms = query.lowercase(Locale.ROOT).trim().split(Regex("\\s+")).filter(String::isNotEmpty)
    return links.asSequence()
        .filter { visit ->
            if (visit.kind != HISTORY_KIND) false
            else {
                val searchable = "${visit.title} ${visit.url}".lowercase(Locale.ROOT)
                terms.all { it in searchable }
            }
        }
        .sortedWith(compareByDescending<Link> { it.time }.thenBy { it.url })
        .groupBy { Instant.ofEpochMilli(it.time).atZone(zone).toLocalDate() }
        .map { (date, visits) -> HistoryDay(date, visits) }
}

internal fun historyDateLabel(date: LocalDate, today: LocalDate, locale: Locale): String = when (date) {
    today -> "Today"
    today.minusDays(1) -> "Yesterday"
    else -> date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
}

internal fun restorableVisit(removed: Link, current: List<Link>): Link? =
    removed.takeIf { it.kind == HISTORY_KIND && current.none { row ->
        row.kind == HISTORY_KIND && row.url == removed.url
    } }

@Composable
internal fun BrowserHistory(library: Library, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val p = LocalParallaxPalette.current
    val feed = remember(library) { library.browsingHistory() }
    val visits by feed.collectAsState(emptyList())
    var query by remember { mutableStateOf(TextFieldValue()) }
    var confirmClear by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    var removed by remember { mutableStateOf<HistoryUndo?>(null) }
    LaunchedEffect(removed) {
        val ticket = removed ?: return@LaunchedEffect
        if (snackbar.showSnackbar("Visit removed", "Undo", duration = SnackbarDuration.Short) ==
            SnackbarResult.ActionPerformed) library.undoHistory(ticket)
        removed = null
    }
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val locale = Locale.getDefault()
    val groups = remember(visits, query.text, zone) { groupHistory(visits, query.text, zone) }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current

    Column(Modifier.fillMaxSize()) {
        ParallaxPanelHeader("History", onBack = onBack) {
            if (visits.isNotEmpty()) ChromeTextAction("Clear history", onClick = { confirmClear = true })
        }
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp), contentAlignment = Alignment.TopCenter) {
            ParallaxSearchField(query, { query = it }, placeholder = "Search history",
                inputDescription = "Search history", onSubmit = { focus.clearFocus() },
                modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth(),
                fieldModifier = Modifier.testTag("history-query"),
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Text,
                imeAction = androidx.compose.ui.text.input.ImeAction.Search, focused = false) {
                if (query.text.isNotEmpty()) ChromeIconAction(R.drawable.hugeicons_cancel_01,
                    "Clear history search", onClick = { query = TextFieldValue() })
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
            LazyColumn(Modifier.widthIn(max = 680.dp).fillMaxWidth().fillMaxHeight().testTag("parallax-history"),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 84.dp)) {
                if (groups.isEmpty()) item {
                    val noVisits = visits.isEmpty()
                    Column(Modifier.padding(horizontal = 4.dp, vertical = 32.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(if (noVisits) "No browsing history" else "No results",
                            style = MaterialTheme.typography.titleLarge, color = p.ink.pxColor)
                        Text(if (noVisits) "Pages opened in normal tabs appear here."
                            else "Try another page title or address.",
                            color = p.meta.pxColor, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                for (day in groups) {
                    item(key = "date:${day.date}") {
                        Text(historyDateLabel(day.date, today, locale),
                            Modifier.padding(start = 4.dp, top = 20.dp, bottom = 8.dp).semantics { heading() },
                            color = p.meta.pxColor, style = MaterialTheme.typography.labelMedium)
                    }
                    itemsIndexed(day.visits, key = { _, visit -> "visit:${visit.url}" }) { index, visit ->
                        HistoryVisit(visit, first = index == 0, last = index == day.visits.lastIndex,
                            onOpen = { onOpen(visit.url) }, onRemove = { removed = library.removeHistory(visit) })
                    }
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter)
                .widthIn(max = 680.dp).padding(horizontal = 16.dp, vertical = 4.dp))
        }
    }

    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("Clear browsing history?") },
        text = { Text("This removes pages from History. Bookmarks and favourites are kept.") },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        confirmButton = {
            TextButton(onClick = {
                removed = null
                library.clearHistory()
                confirmClear = false
            }) { Text("Clear history now", color = p.danger.pxColor) }
        }
    )
}

@Composable
private fun HistoryVisit(visit: Link, first: Boolean, last: Boolean, onOpen: () -> Unit, onRemove: () -> Unit) {
    val p = LocalParallaxPalette.current
    val host = displayHost(visit.url) ?: visit.url
    val title = visit.title.ifBlank { host }
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(
        topStart = if (first) 16.dp else 0.dp, topEnd = if (first) 16.dp else 0.dp,
        bottomStart = if (last) 16.dp else 0.dp, bottomEnd = if (last) 16.dp else 0.dp
    ), color = p.panel.pxColor) {
        Column {
            Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(end = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "Open page", onClick = onOpen)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(36.dp).background(p.well.pxColor, RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center) {
                        Text(title.take(1).uppercase(), style = MaterialTheme.typography.titleMedium,
                            color = p.ink.pxColor)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(title, style = MaterialTheme.typography.titleMedium, color = p.ink.pxColor,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(visit.url.removePrefix("https://"), style = MaterialTheme.typography.bodySmall,
                            color = p.meta.pxColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                ChromeIconAction(R.drawable.hugeicons_cancel_01, "Remove $title from history", onClick = onRemove)
            }
            if (!last) ParallaxPanelDivider(58)
        }
    }
}
