package dev.parallax.browser

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect

/** Read-only presentation plus an ownership-checked selection action.
 * onOpen receives an already validated HTTPS target; the editor owner still
 * must be active/current before actually submitting it. */
internal class LocalAddressSuggestions(
    val rows: List<SuggestionRow>,
    val ticket: SuggestionTicket,
    val choose: (SuggestionRow) -> Unit
)

@Composable
internal fun rememberLocalAddressSuggestions(
    library: Library,
    request: LocalSuggestionRequest,
    onOpen: (String) -> Unit
): LocalAddressSuggestions {
    val ticket = remember(library, request) { SuggestionTicket(request) }
    val currentTicket by rememberUpdatedState(ticket)
    val currentOpen by rememberUpdatedState(onOpen)
    var open by remember { mutableStateOf(true) }
    DisposableEffect(Unit) {
        open = true
        onDispose { open = false }
    }
    // A new key has no previous local rows. A stale flow cannot write into
    // this key even if a Room emission is already queued during cancellation.
    var local by remember(ticket) { mutableStateOf(emptyList<SuggestionRow.LocalPage>()) }
    val query = localSuggestionQuery(request, privateSession)
    LaunchedEffect(ticket) {
        if (query == null) return@LaunchedEffect
        delay(LOCAL_SUGGESTION_DEBOUNCE_MS)
        if (!open || !acceptsLocalResult(ticket, currentTicket, privateSession)) return@LaunchedEffect
        library.localSuggestionCandidates(request).collect { candidates ->
            if (open && acceptsLocalResult(ticket, currentTicket, privateSession))
                local = rankLocalSuggestions(query, candidates)
        }
    }
    val rows = buildList<SuggestionRow> {
        if (suggestionContextMatches(request, privateSession)) explicitSearchRow(request)?.let(::add)
        if (query != null) addAll(local)
    }
    val currentRows by rememberUpdatedState(rows)
    return LocalAddressSuggestions(rows, ticket) { row ->
        if (open && acceptsSuggestionChoice(ticket, currentTicket, row, currentRows, privateSession))
            currentOpen(row.target)
    }
}

/** Optional content-only row renderer. Outer glass and geometry belong to the
 * composer, so there is no unrequested network or default surface here. */
@Composable
internal fun LocalAddressSuggestionRows(
    suggestions: LocalAddressSuggestions, modifier: Modifier = Modifier
) {
    val palette = LocalParallaxPalette.current
    Column(modifier) {
        suggestions.rows.forEach { row -> key(suggestions.ticket, row) {
            // Do not rebind the same Compose clickable/semantics node to a
            // new owner generation. A retained stale click is still checked
            // against its old immutable ticket, never the current query.
            Column(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clickable(role = Role.Button) { suggestions.choose(row) }
                .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.Center) {
                when (row) {
                    is SuggestionRow.ExplicitSearch -> {
                        Text("Search ${row.engine.label} for “${row.query}”",
                            color = palette.ink.pxColor, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                    is SuggestionRow.LocalPage -> {
                        Text(row.title, color = palette.ink.pxColor, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                        Text("${row.source.label} · ${row.host}", color = palette.meta.pxColor,
                            style = MaterialTheme.typography.labelSmall, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        } }
    }
}
