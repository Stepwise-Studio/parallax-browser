package dev.parallax.browser

import org.junit.Assert.*
import org.junit.Test

class LibraryTest {
    @Test fun activeAndRecentTabsSurvive() {
        val now = 100L * 86400000
        val active = Tab(active = true, touched = 1)
        val old = Tab(touched = 1)
        val recent = Tab(touched = now - 30L * 86400000)
        val (archive, keep) = listOf(active, old, recent).partitionByAge(now)
        assertEquals(listOf(old), archive)
        assertEquals(listOf(active, recent), keep)
    }
    @Test fun engineAppliesOnlyToSearches() {
        val engine = engines.getValue("DuckDuckGo")
        assertEquals(engine + "a+%26+b", destination("a & b",engine))
        assertEquals("https://example.org",destination("example.org",engine))
    }
}
