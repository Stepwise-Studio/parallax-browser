package dev.parallax.browser

import java.net.URLEncoder
import java.util.Locale

/** Native search is deliberately independent of the selected search provider's
 * private or undocumented services. These are only explicit search destinations. */
internal enum class SearchEngineId(val label: String, val searchPrefix: String) {
    Google("Google", "https://www.google.com/search?q="),
    DuckDuckGo("DuckDuckGo", "https://duckduckgo.com/?q="),
    Bing("Bing", "https://www.bing.com/search?q=");

    companion object {
        fun fromPreference(value: String?): SearchEngineId =
            entries.firstOrNull { it.label == value } ?: Google
    }
}

internal enum class EditorPurpose { EditPage, NewTab }
internal enum class BrowsingContext { Normal, Private }

internal data class SuggestionOwner(
    val pageId: String,
    val editorId: Long,
    val purpose: EditorPurpose,
    val mode: BrowsingContext,
    val documentGeneration: Long = 0L
)

/** Owner changes must clear results even if the typed text did not change.
 * typed is false for auto-filled addresses (and until the user changes text).
 * process privacy is separately checked at the data-access boundary. */
internal data class LocalSuggestionRequest(
    val owner: SuggestionOwner,
    val draft: String,
    val engine: SearchEngineId,
    val localEnabled: Boolean,
    val typed: Boolean,
    val active: Boolean
)

internal enum class LocalKind(val stored: String, val label: String, val priority: Int) {
    Favourite("Favourites", "Favourite", 0),
    Bookmark("Bookmarks", "Bookmark", 1),
    History("History", "History", 2);

    companion object {
        fun fromStored(value: String): LocalKind? = entries.firstOrNull { it.stored == value }
    }
}

internal data class LocalSuggestionCandidate(
    val kind: String, val url: String, val title: String, val time: Long
)

internal sealed interface SuggestionRow {
    val target: String

    data class LocalPage(
        override val target: String,
        val title: String,
        val host: String,
        val source: LocalKind
    ) : SuggestionRow

    /** This is the user's own query, never a remote prediction. */
    data class ExplicitSearch(
        override val target: String,
        val query: String,
        val engine: SearchEngineId
    ) : SuggestionRow
}

/** No old "Google suggestions" preference can grant online or local consent.
 * The separate local setting defaults on and only controls local links. */
internal fun localSuggestionsEnabled(preferences: Map<String, String>): Boolean =
    when (preferences["Local suggestions"]) {
        null, "On" -> true
        else -> false
    }

internal const val LOCAL_SUGGESTION_CANDIDATE_LIMIT = 64
internal const val LOCAL_SUGGESTION_ROW_LIMIT = 5
internal const val LOCAL_SUGGESTION_DEBOUNCE_MS = 110L

private fun hasUnsafeSuggestionCharacters(value: String) = value.any {
    Character.isISOControl(it) || Character.getType(it) == Character.FORMAT.toInt()
}

internal fun suggestionContextMatches(request: LocalSuggestionRequest, isPrivateProcess: Boolean): Boolean =
    (request.owner.mode == BrowsingContext.Private) == isPrivateProcess

internal fun localSuggestionQuery(request: LocalSuggestionRequest, isPrivateProcess: Boolean): String? {
    if (!request.active || !request.typed || !request.localEnabled || isPrivateProcess ||
        request.owner.mode != BrowsingContext.Normal) return null
    val raw = request.draft.trim()
    if (raw.length !in 2..128 || hasUnsafeSuggestionCharacters(raw)) return null
    return raw.lowercase(Locale.ROOT)
}

/** Bound parameters, not interpolated SQL. Escape the escape itself first. */
internal fun literalLikePattern(query: String, prefixOnly: Boolean = false): String? {
    if (query.length !in 2..128 || hasUnsafeSuggestionCharacters(query)) return null
    val escaped = query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
    return if (prefixOnly) "$escaped%" else "%$escaped%"
}

private fun safeSuggestionTitle(value: String): String =
    value.take(512).filterNot {
        Character.isISOControl(it) || Character.getType(it) == Character.FORMAT.toInt()
    }.trim()

private fun matchQuality(query: String, title: String, host: String, target: String): Int? {
    val text = title.lowercase(Locale.ROOT)
    val address = target.lowercase(Locale.ROOT)
    val site = host.lowercase(Locale.ROOT)
    return when {
        query == text || query == site || query == address -> 0
        text.startsWith(query) || site.startsWith(query) || address.startsWith(query) -> 1
        text.split(Regex("\\s+")).any { it.startsWith(query) } -> 2
        text.contains(query) || site.contains(query) || address.contains(query) -> 3
        else -> null
    }
}

/** Pure ranking/canonical target policy. Callers may supply fewer than the
 * candidate cap. Avoid exposing archive, malformed targets or duplicate pages. */
internal fun rankLocalSuggestions(
    query: String, candidates: List<LocalSuggestionCandidate>
): List<SuggestionRow.LocalPage> {
    if (literalLikePattern(query) == null) return emptyList()
    val normalized = query.lowercase(Locale.ROOT)
    data class Match(val row: SuggestionRow.LocalPage, val quality: Int, val time: Long)
    return candidates.asSequence().take(LOCAL_SUGGESTION_CANDIDATE_LIMIT).mapNotNull { candidate ->
        val kind = LocalKind.fromStored(candidate.kind) ?: return@mapNotNull null
        val validated = httpsUrl(candidate.url) ?: return@mapNotNull null
        // The local repository is data, not authority to repair a target;
        // only the address editor may explicitly upgrade/adapt an entered URL.
        if (validated != candidate.url) return@mapNotNull null
        val host = displayHost(validated) ?: return@mapNotNull null
        val title = safeSuggestionTitle(candidate.title).ifBlank { host }
        val quality = matchQuality(normalized, title, host, validated) ?: return@mapNotNull null
        Match(SuggestionRow.LocalPage(validated, title, host, kind), quality, candidate.time)
    }.sortedWith(compareBy<Match> { it.row.source.priority }
        .thenBy { it.quality }.thenByDescending { it.time }.thenBy { it.row.target })
        .distinctBy { documentKey(it.row.target) }
        .take(LOCAL_SUGGESTION_ROW_LIMIT).map { it.row }.toList()
}

internal fun explicitSearchRow(request: LocalSuggestionRequest): SuggestionRow.ExplicitSearch? {
    if (!request.active || !request.typed) return null
    val value = request.draft.trim()
    if (value.isEmpty() || value.length > 4096 || hasUnsafeSuggestionCharacters(value)) return null
    val target = destination(value, request.engine.searchPrefix) ?: return null
    // A URL is an ordinary address/Go submission, not a search prediction.
    if (target != request.engine.searchPrefix + URLEncoder.encode(value, "UTF-8")) return null
    return SuggestionRow.ExplicitSearch(target, value, request.engine)
}

/** Unique identity even when A -> B -> A produces equal request data.
 * A stale non-cooperative callback cannot commit to a later ticket. */
internal class SuggestionTicket(val request: LocalSuggestionRequest)

internal fun acceptsLocalResult(
    issued: SuggestionTicket, current: SuggestionTicket?, isPrivateProcess: Boolean
): Boolean = issued === current && localSuggestionQuery(issued.request, isPrivateProcess) != null

internal fun acceptsSuggestionChoice(
    issued: SuggestionTicket,
    current: SuggestionTicket?,
    row: SuggestionRow,
    displayed: List<SuggestionRow>,
    isPrivateProcess: Boolean
): Boolean {
    if (issued !== current || !issued.request.active || !issued.request.typed ||
        !suggestionContextMatches(issued.request, isPrivateProcess) ||
        row !in displayed || httpsUrl(row.target) != row.target) return false
    return when (row) {
        is SuggestionRow.LocalPage -> acceptsLocalResult(issued, current, isPrivateProcess)
        is SuggestionRow.ExplicitSearch -> explicitSearchRow(issued.request) == row
    }
}
