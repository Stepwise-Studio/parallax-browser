package dev.parallax.browser

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
    val feed = remember(library) { library.browsingHistory() }
    val visits by feed.collectAsState(emptyList())
    var query by remember { mutableStateOf(TextFieldValue()) }
    var confirmClear by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    var removed by remember { mutableStateOf<Link?>(null) }
    LaunchedEffect(removed) {
        val visit = removed ?: return@LaunchedEffect
        if (snackbar.showSnackbar("Visit removed", "Undo", duration = SnackbarDuration.Short) ==
            SnackbarResult.ActionPerformed) {
            restorableVisit(visit, feed.first())?.let(library::save)
        }
        removed = null
    }
    val selection = LocalBrowserSelection.current
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val locale = Locale.getDefault()
    val groups = remember(visits, query.text, zone) { groupHistory(visits, query.text, zone) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("Back") }
            Spacer(Modifier.width(8.dp))
            Text("History", Modifier.weight(1f).semantics { heading() },
                color = MaterialTheme.colorScheme.onBackground,
                style = MaterialTheme.typography.headlineSmall)
            if (visits.isNotEmpty()) TextButton(onClick = { confirmClear = true }) { Text("Clear history") }
        }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                label = { Text("Search history") },
                trailingIcon = if (query.text.isNotEmpty()) ({
                    IconButton(onClick = { query = TextFieldValue() }, modifier = Modifier.size(48.dp)) {
                        Icon(painterResource(R.drawable.hugeicons_cancel_01), "Clear history search")
                    }
                }) else null,
                colors = OutlinedTextFieldDefaults.colors(
                    cursorColor = selection.caret,
                    selectionColors = selection.selectionColors
                ),
                visualTransformation = selection.selectedText(query.selection),
                modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)
                    .testTag("history-query")
            )
        }

        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                Modifier.widthIn(max = 680.dp).fillMaxWidth().testTag("parallax-history"),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (groups.isEmpty()) {
                    item {
                        val noVisits = visits.isEmpty()
                        Column(Modifier.padding(horizontal = 6.dp, vertical = 28.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(if (noVisits) "No browsing history" else "No results",
                                style = MaterialTheme.typography.titleMedium)
                            Text(if (noVisits) "Pages opened in normal tabs appear here."
                                else "Try another page title or address.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                for (day in groups) {
                    item(key = "date:${day.date}") {
                        Text(historyDateLabel(day.date, today, locale),
                            Modifier.padding(start = 6.dp, top = 10.dp, bottom = 2.dp).semantics { heading() },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelLarge)
                    }
                    items(day.visits, key = { "visit:${it.url}" }) { visit ->
                        HistoryVisit(visit, onOpen = { onOpen(visit.url) }, onRemove = {
                            library.removeHistory(visit)
                            removed = visit
                        })
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.CenterHorizontally).widthIn(max = 680.dp))
    }

    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("Clear browsing history?") },
        text = { Text("This removes pages from History. Bookmarks and favourites are kept.") },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        confirmButton = {
            TextButton(onClick = { removed = null; library.clearHistory(); confirmClear = false }) { Text("Clear history now") }
        }
    )
}

@Composable
private fun HistoryVisit(visit: Link, onOpen: () -> Unit, onRemove: () -> Unit) {
    val title = visit.title.ifBlank { displayHost(visit.url) ?: visit.url }
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "Open page", onClick = onOpen)
                .padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(visit.url.removePrefix("https://"), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = onRemove, modifier = Modifier.size(48.dp)) {
                Icon(painterResource(R.drawable.hugeicons_cancel_01), "Remove $title from history",
                    Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
