package dev.parallax.browser

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

class BrowserSecurityPolicyTest {
    @Test fun canonicalOriginAndAuthoritativeDisplay() {
        assertEquals("https://example.org:8443/path?a=1#fragment",
            httpsUrl("HTTPS://EXAMPLE.ORG:08443/path?a=1#fragment"))
        assertEquals("https://example.org", httpsOrigin("HTTPS://EXAMPLE.ORG:443/a"))
        assertEquals("example.org:8443", displayHost("https://EXAMPLE.org:8443/a"))
        assertEquals("https://xn--bcher-kva.example/", destination("bücher.example/"))
        assertEquals("xn--bcher-kva.example", displayHost("https://bücher.example/"))
        assertEquals("https://[::1]:8443/", destination("[::1]:8443/"))
        assertEquals("[::1]:8443", displayHost("https://[::1]:8443/"))
        assertEquals("https://127.0.0.1:8443/", destination("127.0.0.1:8443/"))
        assertEquals("https://localhost:8443", destination("localhost:8443"))
        assertEquals("https://www.google.com/search?q=read+example.org+docs",
            destination("read example.org docs"))
    }

    @Test fun rejectsAmbiguousAndUnsafeAuthorities() {
        listOf(
            "https://good.example@bad.example/",
            "https://good.example\\@bad.example/",
            "https://example.org%40bad.example/",
            "https://example.org:65536/",
            "https://example.org:/",
            "https://example.org:0/",
            "https://example..org/",
            "https://0177.0.0.1/",
            "https://127.1/",
            "https://2130706433/",
            "https://0x7f000001/",
            "https://[fe80::1%25wlan0]/",
            "https://exa\u202Emple.org/",
            "https://example.org/\npath",
            "file:///path", "javascript:alert(1)", "data:text/html,x"
        ).forEach {
            assertNull(it, httpsUrl(it))
            assertNull(it, displayHost(it))
            assertNull(it, destination(it))
        }
        assertNull(destination("example.org:bad"))
        assertNull(destination("example.org/invalid path"))
        assertNull(destination("user:password@example.org"))
        assertNull(httpsUrl("http://example.org/"))
        assertEquals("https://example.org/", destination("HTTP://example.org/"))
        assertNull(destination("normal words", "http://example.org/?q="))
    }

    @Test fun requestEpochRejectsLatePermissionAndFileChooserResults() {
        val epoch = SiteRequestEpoch()
        val page = Any()
        val view = Any()
        val url = "https://example.org/"
        val request = epoch.capture(page, view, "https://example.org:443", url)!!
        assertTrue(epoch.accepts(request, page, view, url, url))
        assertTrue(epoch.sameOrigin(request, "https://EXAMPLE.org:443/test"))
        assertFalse(epoch.sameOrigin(request, "https://example.org:444/test"))
        assertFalse(epoch.sameOrigin(request, "https://example.org.attacker.test/"))
        assertFalse(epoch.accepts(request, Any(), view, url, url))
        assertFalse(epoch.accepts(request, page, Any(), url, url))
        assertFalse(epoch.accepts(request, page, view, "$url?a", "$url?a"))
        assertFalse(epoch.accepts(request, page, view, url, "$url#other"))
        assertNull(epoch.capture(page, view, url, "https://wrong.example/"))
        // Even returning to the same page/view/address after navigation or tab
        // switch cannot make an earlier approval valid again.
        epoch.invalidate()
        assertFalse(epoch.accepts(request, page, view, url, url))
        val next = epoch.capture(page, view, url, url)!!
        assertTrue(epoch.accepts(next, page, view, url, url))
    }

    @Test fun mainFrameHistoryRequiresVisibleSuccessfulCommitAndFinish() {
        val a = "https://one.fixture.test/"
        val b = "https://two.fixture.test/"
        var state = NavigationState().begin(a)
        assertFalse(state.finish(a, a).canRecordVisit) // no start
        state = state.start(a).start(b)
        assertEquals(b, state.url)
        assertEquals(state, state.commit(a, b))
        assertEquals(state, state.finish(a, b))
        state = state.finish(b, b)
        assertFalse(state.canRecordVisit)
        state = state.commit(b, b)
        assertEquals(NavigationPhase.Ready, state.phase)
        assertTrue(state.canRecordVisit)
        state = state.recordVisit()
        assertFalse(state.canRecordVisit)
        assertEquals(state, state.finish(b, b))
        val reverseOrder = NavigationState().begin(a).start(a).commit(a, a).finish(a, a)
        assertTrue(reverseOrder.canRecordVisit)
        val withFragment = "$a#details"
        val fragmentReady = NavigationState().begin(withFragment).start(withFragment)
            .commit(a, withFragment).finish(a, withFragment)
        assertEquals(withFragment, fragmentReady.url)
        assertTrue(fragmentReady.canRecordVisit)
        assertEquals(NavigationFailure.Certificate,
            NavigationState().begin(withFragment).failMainFrame(a, NavigationFailure.Certificate).failure)
    }

    @Test fun supersededRestoreCannotReplaceExplicitPendingNavigation() {
        val old = "https://old.fixture.test/restored"
        val fresh = "https://new.fixture.test/requested"
        val redirect = "https://redirect.fixture.test/final"
        val explicit = NavigationState().begin(old).start(old).begin(fresh)
        assertEquals(explicit, explicit.start(old))
        assertEquals(explicit, explicit.start("about:blank"))
        assertEquals(explicit, explicit.failMainFrame(old, NavigationFailure.Dns))
        assertFalse(explicit.finish(old, old).commit(old, old).canRecordVisit)
        val current = explicit.start(fresh)
        assertEquals(fresh,current.url)
        assertTrue(current.commit(fresh,fresh).finish(fresh,fresh).canRecordVisit)
        // Unproved mismatch cannot become success; independently verified
        // provider lineage permits a server redirect's first main-frame start.
        assertEquals(explicit, explicit.start(redirect))
        val early = explicit.start(redirect,confirmedEarlyRedirect=true)
        assertEquals(redirect,early.url)
        assertTrue(early.commit(redirect,redirect).finish(redirect,redirect).canRecordVisit)
        val subsequent = current.start(redirect)
        assertTrue(subsequent.commit(redirect,redirect).finish(redirect,redirect).canRecordVisit)
        assertEquals(NavigationFailure.InsecureAddress,
            explicit.start("http://redirect.fixture.test/",confirmedEarlyRedirect=true).failure)
    }

    @Test fun stoppedAndFailedNavigationCannotAppearSuccessfulFromLateCallbacks() {
        val url = "https://one.fixture.test/"
        val redirect = "https://two.fixture.test/"
        val loading = NavigationState().begin(url).start(url)
        assertEquals(loading, loading.failMainFrame("https://images.fixture.test/", NavigationFailure.Certificate))
        val stopped = loading.stop()
        val failures = listOf(
            stopped,
            loading.failMainFrame(url, NavigationFailure.Certificate),
            loading.failMainFrame(url, NavigationFailure.Http, 503),
            loading.failMainFrame(url, NavigationFailure.Dns),
            loading.fail(NavigationFailure.RendererGone)
        )
        failures.forEach { state ->
            assertEquals(state, state.start(redirect))
            assertFalse(state.finish(url, url).commit(url, url).canRecordVisit)
            assertFalse(state.finish(redirect, redirect).canRecordVisit)
            assertTrue(state.begin(url).start(url).finish(url, url).commit(url, url).canRecordVisit)
        }
        assertEquals(503, failures[2].httpStatus)
    }

    @Test fun sameDocumentHistoryDoesNotRequireAnotherPageCommit() {
        val start = "https://one.fixture.test/"
        val next = "$start#details"
        val ready = NavigationState().begin(start).start(start).finish(start, start).commit(start, start).recordVisit()
        val moved = ready.sameDocument(next, next, reload = false)
        assertEquals(NavigationPhase.Ready, moved.phase)
        assertEquals(next, moved.url)
        assertTrue(moved.canRecordVisit)
        assertEquals(ready, ready.sameDocument(next, start, reload = false))
        assertEquals(ready, ready.sameDocument(next, next, reload = true))
        assertEquals(ready, ready.sameDocument("https://other.fixture.test/", "https://other.fixture.test/", false))
        assertFalse(ready.begin(next).sameDocument(next, next, false).canRecordVisit)
    }

    @Test fun historyClearFenceRejectsOutstandingVisitAndUndoTickets() {
        val history = HistoryEpoch()
        val pendingNavigation = history.token()
        val removedVisit = history.token()
        assertTrue(history.accepts(removedVisit))
        history.clear()
        assertFalse(history.accepts(pendingNavigation))
        assertFalse(history.accepts(removedVisit))
        assertTrue(history.accepts(history.token()))
    }

    @Test fun filenamesAreHintsNotPaths() {
        assertEquals("manual.pdf", safeDownloadName("../../manual.pdf"))
        assertEquals("manual.pdf", safeDownloadName("..\\..\\manual.pdf"))
        assertEquals("download", safeDownloadName(".."))
        assertEquals("download", safeDownloadName(" . "))
        assertFalse(safeDownloadName("foo\u0000bar").contains('\u0000'))
        assertTrue(safeDownloadName("a".repeat(500)).length <= 160)
    }

    @Test fun transferRejectsRedirectAuthErrorsAndOversizeBeforeBody() {
        listOf(206, 301, 302, 307, 308, 400, 401, 403, 404, 500).forEach { status ->
            assertThrows(IOException::class.java) { requireDownloadResponse(status, 1) }
        }
        assertThrows(IOException::class.java) { requireDownloadResponse(200, 11, limit = 10) }
        requireDownloadResponse(200, -1, limit = 10)
        requireDownloadResponse(200, 10, limit = 10)
    }

    @Test fun transferBoundsUnknownLengthAndRejectsIncompleteOrCanceledBodies() {
        val data = "synthetic".toByteArray()
        fun copy(expected: Long, limit: Long = 32, canceled: () -> Boolean = { false },
                 expired: () -> Boolean = { false }): ByteArray {
            val output = ByteArrayOutputStream()
            copyDownloadBody(ByteArrayInputStream(data), output, expected, canceled, expired, limit)
            return output.toByteArray()
        }
        assertArrayEquals(data, copy(data.size.toLong()))
        assertArrayEquals(data, copy(-1))
        assertThrows(IOException::class.java) { copy(-1, limit = 3) }
        assertThrows(IOException::class.java) { copy(data.size.toLong() + 1) }
        assertThrows(IOException::class.java) { copy(data.size.toLong() - 1) }
        assertThrows(IOException::class.java) { copy(-1, canceled = { true }) }
        assertThrows(IOException::class.java) { copy(-1, expired = { true }) }
        var reads = 0
        assertThrows(IOException::class.java) { copy(-1, canceled = { ++reads > 1 }) }
    }
}
