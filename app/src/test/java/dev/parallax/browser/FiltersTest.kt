package dev.parallax.browser

import org.junit.Assert.*
import org.junit.Test
class FiltersTest {
    @Test fun conditionalDomains() {
        val rules = Rules.parse(sequenceOf("||metrics.example.org^\$third-party"))
        assertTrue(rules.blocked("metrics.example.org","other.net"))
        assertFalse(rules.blocked("metrics.example.org","www.example.org"))
    }
    @Test fun boundariesAndExceptions() {
        val rules = Rules.parse(sequenceOf("||ads.example.org^","@@||ok.ads.example.org^","##.ad","##.a';evil"))
        assertTrue(rules.blocked("a.ads.example.org"))
        assertFalse(rules.blocked("notads.example.org"))
        assertFalse(rules.blocked("ok.ads.example.org"))
        assertFalse(rules.blocked("ads.example.org.example.net"))
        assertEquals(listOf(".ad"),rules.selectors)
    }
    @Test(expected=IllegalArgumentException::class)
    fun badUpdate() { Rules.checked("<html>Error</html>") }
}
