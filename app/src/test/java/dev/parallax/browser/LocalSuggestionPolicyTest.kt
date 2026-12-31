package dev.parallax.browser

import org.junit.Assert.*
import org.junit.Test

class LocalSuggestionPolicyTest {
    private fun request(text: String = "Parallax", mode: BrowsingContext = BrowsingContext.Normal,
                        engine: SearchEngineId = SearchEngineId.Google, active: Boolean = true,
                        typed: Boolean = true, enabled: Boolean = true, page: String = "one",
                        editor: Long = 1) = LocalSuggestionRequest(
        SuggestionOwner(page, editor, EditorPurpose.EditPage, mode), text, engine, enabled, typed, active)

    private fun row(kind: String, url: String, title: String, time: Long = 1) =
        LocalSuggestionCandidate(kind, url, title, time)

    @Test fun legacyRemotePreferenceDoesNotControlLocalOrGrantAnything() {
        assertTrue(localSuggestionsEnabled(emptyMap()))
        assertTrue(localSuggestionsEnabled(mapOf("Google suggestions" to "Off")))
        assertTrue(localSuggestionsEnabled(mapOf("Google suggestions" to "On")))
        assertFalse(localSuggestionsEnabled(mapOf("Google suggestions" to "On", "Local suggestions" to "Off")))
        assertTrue(localSuggestionsEnabled(mapOf("Google suggestions" to "Off", "Local suggestions" to "On")))
        assertFalse(localSuggestionsEnabled(mapOf("Local suggestions" to "unexpected")))
    }

    @Test fun localLookupRequiresMatchingRealNormalActiveTypedOptedInScope() {
        assertEquals("parallax", localSuggestionQuery(request(), false))
        assertNull(localSuggestionQuery(request(mode = BrowsingContext.Private), false))
        assertNull(localSuggestionQuery(request(mode = BrowsingContext.Private), true))
        assertNull(localSuggestionQuery(request(), true))
        assertNull(localSuggestionQuery(request(active = false), false))
        assertNull(localSuggestionQuery(request(typed = false), false))
        assertNull(localSuggestionQuery(request(enabled = false), false))
        listOf("", "p", "  ", "a".repeat(129), "ab\u0000cd", "ab\u202ecd").forEach {
            assertNull(it, localSuggestionQuery(request(it), false))
        }
        assertEquals("ab", localSuggestionQuery(request(" AB "), false))
        assertEquals("मराठी", localSuggestionQuery(request("मराठी"), false))
    }

    @Test fun likePatternsAreLiteralBoundAndBounded() {
        assertEquals("%a\\%b\\_c\\\\d%", literalLikePattern("a%b_c\\d"))
        assertEquals("a\\%b\\_c\\\\d%", literalLikePattern("a%b_c\\d", prefixOnly = true))
        assertNull(literalLikePattern("x"))
        assertNull(literalLikePattern("x".repeat(129)))
        assertNull(literalLikePattern("q\nq"))
    }

    @Test fun rankingUsesActualSourcesRelevanceRecencyAndCanonicalDedup() {
        val candidates = listOf(
            row("History", "https://parallax.test/", "Parallax", 50),
            row("History", "https://parallax.test/news", "News", 80),
            row("Bookmarks", "https://parallax.test/:search", "The Parallax Browser", 4),
            row("Favourites", "https://parallax.test", "Parallax", 1),
            row("Bookmarks", "https://parallax.test:443/", "Duplicate", 9),
            row("History", "https://parallax.test/old", "News", 7),
            row("Archive", "https://parallax.test/archive", "Parallax archive", 999),
            row("History", "https://unrelated.test/", "Unrelated", 999)
        )
        val actual = rankLocalSuggestions("parallax", candidates)
        assertEquals(listOf("https://parallax.test", "https://parallax.test/:search",
            "https://parallax.test/news", "https://parallax.test/old"), actual.map { it.target })
        assertEquals(listOf(LocalKind.Favourite, LocalKind.Bookmark, LocalKind.History,
            LocalKind.History), actual.map { it.source })
        assertEquals("parallax.test", actual.first().host)
    }

    @Test fun invalidAndUnsafeLocalRecordsNeverBecomeTargets() {
        val bad = listOf("http://parallax.test", "file:///parallax", "javascript:parallax",
            "https://user:pw@parallax.test", "https://PARALLAX.test", "https://127.1/parallax",
            "https://parallax.test/%ZZ")
        val actual = rankLocalSuggestions("parallax",
            bad.map { row("Bookmarks", it, "Parallax") } +
                row("Bookmarks", "https://parallax.test/", "\u202eParallax\u0000"))
        assertEquals(1, actual.size)
        assertEquals("Parallax", actual.single().title)
    }

    @Test fun candidateAndResultLimitsAndDeterministicTies() {
        val many = (1..90).map { row("History", "https://parallax.test/$it",
            "Parallax", it.toLong()) }
        val actual = rankLocalSuggestions("parallax", many)
        assertEquals(LOCAL_SUGGESTION_ROW_LIMIT, actual.size)
        assertEquals((64 downTo 60).map { "https://parallax.test/$it" }, actual.map { it.target })
        val tied = listOf(row("History", "https://parallax.test/b", "Parallax"),
            row("History", "https://parallax.test/a", "Parallax"))
        assertEquals("https://parallax.test/a", rankLocalSuggestions("parallax", tied).first().target)
    }

    @Test fun explicitTypedQueryIsProviderSpecificAndDoesNotNeedLocalAccess() {
        val q = "rust programming"
        val google = explicitSearchRow(request(q, enabled = false))!!
        assertEquals("https://www.google.com/search?q=rust+programming", google.target)
        assertEquals(q, google.query)
        assertEquals(SearchEngineId.Google, google.engine)
        assertEquals("https://www.bing.com/search?q=rust+programming",
            explicitSearchRow(request(q, engine = SearchEngineId.Bing))?.target)
        assertEquals("https://duckduckgo.com/?q=rust+programming",
            explicitSearchRow(request(q, mode = BrowsingContext.Private, engine = SearchEngineId.DuckDuckGo))?.target)
        assertNull(explicitSearchRow(request(q, typed = false)))
        assertNull(explicitSearchRow(request(q, active = false)))
        listOf("", "https://parallax.test/", "parallax.test", "https://user:p@parallax.test",
            "javascript:bad", "a".repeat(4097)).forEach {
            assertNull(it, explicitSearchRow(request(it)))
        }
    }

    @Test fun staleTicketsNeverCommitEvenEqualDraftOrOwnerReenters() {
        val a = SuggestionTicket(request())
        val b = SuggestionTicket(request("Rust"))
        val aAgain = SuggestionTicket(request())
        assertTrue(acceptsLocalResult(a, a, false))
        assertFalse(acceptsLocalResult(a, b, false))
        assertFalse(acceptsLocalResult(a, aAgain, false))
        assertFalse(acceptsLocalResult(a, null, false))
        assertFalse(acceptsLocalResult(a, a, true))
        assertFalse(acceptsLocalResult(a, SuggestionTicket(request(page = "other")), false))
        assertFalse(acceptsLocalResult(a, SuggestionTicket(request(editor = 2)), false))
        val generationChanged = a.request.copy(owner = a.request.owner.copy(documentGeneration = 1L))
        assertNotEquals(a.request, generationChanged)
        assertFalse(acceptsLocalResult(a, SuggestionTicket(generationChanged), false))
        assertFalse(acceptsLocalResult(a, SuggestionTicket(request(engine = SearchEngineId.Bing)), false))
    }

    @Test fun choiceRevalidatesTicketActualModeAndDisplayedRow() {
        val normal = SuggestionTicket(request())
        val local = rankLocalSuggestions("parallax", listOf(
            row("Bookmarks", "https://parallax.test/", "Parallax"))).single()
        val explicit = explicitSearchRow(normal.request)!!
        val shown = listOf(local, explicit)
        assertTrue(acceptsSuggestionChoice(normal, normal, local, shown, false))
        assertTrue(acceptsSuggestionChoice(normal, normal, explicit, shown, false))
        assertFalse(acceptsSuggestionChoice(normal, normal, local, listOf(explicit), false))
        assertFalse(acceptsSuggestionChoice(normal, SuggestionTicket(normal.request), local, shown, false))
        assertFalse(acceptsSuggestionChoice(normal, normal, explicit, shown, true))
        assertFalse(acceptsSuggestionChoice(normal, normal, local, shown, true))
        val private = SuggestionTicket(request(mode = BrowsingContext.Private))
        val privateExplicit = explicitSearchRow(private.request)!!
        assertFalse(acceptsSuggestionChoice(private, private, local, listOf(local), true))
        assertFalse(acceptsSuggestionChoice(private, private, privateExplicit, listOf(privateExplicit), false))
        assertTrue(acceptsSuggestionChoice(private, private, privateExplicit, listOf(privateExplicit), true))
        val altered = explicit.copy(target = "https://other.test/")
        assertFalse(acceptsSuggestionChoice(normal, normal, altered, listOf(altered), false))
    }

    @Test fun debounceAndEngineDefaultsAreStable() {
        assertEquals(110L, LOCAL_SUGGESTION_DEBOUNCE_MS)
        assertEquals(SearchEngineId.Google, SearchEngineId.fromPreference(null))
        assertEquals(SearchEngineId.DuckDuckGo, SearchEngineId.fromPreference("DuckDuckGo"))
        assertEquals(SearchEngineId.Google, SearchEngineId.fromPreference("unknown"))
    }
}
