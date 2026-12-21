package dev.parallax.browser

import org.junit.Assert.*
import org.junit.Test

class AddressTest {
    @Test fun displayShowsActualHost() {
        assertEquals("example.org.untrusted.test:9443", displayHost("https://example.org.untrusted.test:9443/example.org"))
        assertNull(displayHost("https://example.org@untrusted.test/"))
        assertEquals("example.org", displayHost("https://example.org:443/"))
    }
    @Test fun addresses() {
        assertEquals("https://example.org/a?b=1", destination(" example.org/a?b=1 "))
        assertEquals("https://example.org", destination("http://example.org"))
        assertEquals("https://example.org:8443", destination("example.org:8443"))
    }
    @Test fun searches() {
        assertEquals("https://www.google.com/search?q=a+%26+b", destination("a & b"))
    }
    @Test fun rejectsUnsafeInput() {
        listOf("", "javascript:alert(1)", "file:///etc", "https://a@b.com", "data:text/html,x")
            .forEach { assertNull(destination(it)) }
    }
}
