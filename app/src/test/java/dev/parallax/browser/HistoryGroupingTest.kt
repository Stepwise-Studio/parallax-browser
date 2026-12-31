package dev.parallax.browser

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

class HistoryGroupingTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val beforeMidnight = Instant.parse("2026-12-21T18:29:00Z").toEpochMilli()
    private val afterMidnight = Instant.parse("2026-12-21T18:31:00Z").toEpochMilli()
    private val alder = Link(HISTORY_KIND, "https://docs.fixture.test/notes", "Alder launch", beforeMidnight)
    private val birch = Link(HISTORY_KIND, "https://pages.fixture.test/project", "Birch project", afterMidnight)

    @Test fun undoPreservesVisitTimeAndDoesNotOverwriteARevisit() {
        assertEquals(alder, restorableVisit(alder, listOf(birch, alder.copy(kind = "Bookmarks"))))
        assertEquals(null, restorableVisit(alder, listOf(alder.copy(time = afterMidnight))))
        assertEquals(null, restorableVisit(alder.copy(kind = "Bookmarks"), emptyList()))
    }

    @Test fun groupsByDeviceLocalDateAndKeepsOnlyHistory() {
        val groups = groupHistory(listOf(alder, birch, alder.copy(kind = "Bookmarks")), "", zone)
        assertEquals(listOf(LocalDate.of(2026, 12, 22), LocalDate.of(2026, 12, 21)), groups.map { it.date })
        assertEquals(listOf(birch, alder), groups.flatMap { it.visits })
        assertEquals("Today", historyDateLabel(groups[0].date, groups[0].date, Locale.US))
        assertEquals("Yesterday", historyDateLabel(groups[1].date, groups[0].date, Locale.US))
        assertEquals("Dec 18, 2026", historyDateLabel(LocalDate.of(2026, 12, 18), groups[0].date, Locale.US))
    }

    @Test fun searchMatchesCaseInsensitivelyAcrossTitleAndAddress() {
        val groups = groupHistory(listOf(birch, alder, alder.copy(kind = "Favourites")), "  DOCS alder ", zone)
        assertEquals(listOf(alder), groups.flatMap { it.visits })
        assertEquals(emptyList<HistoryDay>(), groupHistory(listOf(birch, alder), "not found", zone))
    }

    @Test fun equalTimesHaveStableOrderWithinTheDay() {
        val later = birch.copy(url = "https://zzz.fixture.test/")
        val earlier = birch.copy(url = "https://aaa.fixture.test/")
        assertEquals(listOf(earlier, later), groupHistory(listOf(later, earlier), "", zone).single().visits)
    }
}
