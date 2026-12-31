package dev.parallax.browser

/**
 * The main-frame state is independent of progress, titles, and subresources.
 * A visited URL is eligible for history only once BOTH a visible main-frame commit
 * and a finish for the current URL have arrived. Stop/failure/renderer loss invalidate
 * that eligibility. Page must additionally reject callbacks from anything but its
 * current live WebView; Android callbacks do not carry a reliable per-load ID.
 */
internal enum class NavigationPhase { Home, Loading, Ready, Stopped, Failed }

internal enum class NavigationFailure {
    Offline, Dns, Timeout, Network, InsecureAddress, Certificate, Http, RendererGone, ProviderUnavailable
}

internal data class NavigationState(
    val phase: NavigationPhase = NavigationPhase.Home,
    val url: String = "",
    val failure: NavigationFailure? = null,
    val httpStatus: Int? = null,
    val started: Boolean = false,
    val committed: Boolean = false,
    val finished: Boolean = false,
    val visitRecorded: Boolean = false
) {
    fun begin(target: String): NavigationState =
        if (target.isEmpty()) NavigationState()
        else httpsUrl(target)?.let { NavigationState(NavigationPhase.Loading, it) }
            ?: NavigationState(NavigationPhase.Failed, "", NavigationFailure.InsecureAddress)

    fun start(target: String, confirmedEarlyRedirect: Boolean = false): NavigationState {
        // After stop/failure, do not let late callbacks (even late redirects)
        // restart a request. Explicit user navigation/reload must call begin().
        if (phase in setOf(NavigationPhase.Stopped, NavigationPhase.Failed)) return this
        // begin() names the explicit newest target. Before its first start,
        // a previous queued restore/start (including about:blank) cannot
        // replace that URL. Providers may report the first start at an HTTP
        // redirect destination: Page must independently confirm lineage.
        if (phase == NavigationPhase.Loading && !started &&
            !matchesLoad(target) && !confirmedEarlyRedirect) return this
        val valid = httpsUrl(target) ?: return fail(NavigationFailure.InsecureAddress)
        return NavigationState(NavigationPhase.Loading, valid, started = true)
    }

    fun matches(candidate: String?): Boolean =
        documentKey(url)?.let { it == candidate?.let(::documentKey) } == true

    // Fragments aren't part of network request URLs; providers can omit them
    // from error/commit callbacks. The live URL still owns the displayed fragment.
    internal fun matchesLoad(candidate: String?): Boolean =
        documentKey(url)?.substringBefore('#')?.let { it == candidate?.let(::documentKey)?.substringBefore('#') } == true

    fun commit(callbackUrl: String?, liveUrl: String?): NavigationState {
        if (phase != NavigationPhase.Loading || !started || !matchesLoad(callbackUrl) || !matchesLoad(liveUrl)) return this
        return copy(url = httpsUrl(liveUrl.orEmpty()) ?: url, committed = true).completeIfReady()
    }

    fun finish(callbackUrl: String?, liveUrl: String?): NavigationState {
        if (phase != NavigationPhase.Loading || !started || !matchesLoad(callbackUrl) || !matchesLoad(liveUrl)) return this
        return copy(url = httpsUrl(liveUrl.orEmpty()) ?: url, finished = true).completeIfReady()
    }

    private fun completeIfReady() =
        if (committed && finished) copy(phase = NavigationPhase.Ready) else this

    /** Use only for a validated, current-view same-document history callback,
     * not initial loads/reloads or a URL sampled from progress. */
    fun sameDocument(target: String?, liveUrl: String?, reload: Boolean): NavigationState {
        val next = target?.let(::httpsUrl) ?: return this
        if (phase != NavigationPhase.Ready || reload || matches(next) ||
            documentKey(next) != liveUrl?.let(::documentKey) ||
            httpsOrigin(next) != httpsOrigin(url)) return this
        return copy(url = next, visitRecorded = false)
    }

    fun stop(): NavigationState =
        if (phase == NavigationPhase.Loading) copy(phase = NavigationPhase.Stopped, committed = false, finished = false)
        else this

    fun fail(reason: NavigationFailure, status: Int? = null): NavigationState =
        copy(phase = NavigationPhase.Failed, failure = reason, httpStatus = status,
            committed = false, finished = false, visitRecorded = false)

    fun failMainFrame(callbackUrl: String?, reason: NavigationFailure, status: Int? = null): NavigationState =
        if (phase == NavigationPhase.Loading && matchesLoad(callbackUrl)) fail(reason, status) else this

    val canRecordVisit: Boolean get() = phase == NavigationPhase.Ready && !visitRecorded
    fun recordVisit(): NavigationState = if (canRecordVisit) copy(visitRecorded = true) else this
}

/** A request belongs to one active page, one live view, one document and one epoch.
 * Even navigating away and back to the same URL or tab invalidates pending grants.
 * Object identity avoids mixing two tabs or two WebViews displaying identical URLs.
 * Only main-thread callers may mutate Integration and its epoch.
 */
internal data class SiteRequest(
    val epoch: Long,
    val page: Any,
    val view: Any,
    val document: String
)

internal class SiteRequestEpoch {
    private var generation = 0L
    fun invalidate() { generation += 1 }

    fun capture(page: Any, view: Any, pageUrl: String, webUrl: String?): SiteRequest? {
        val key = documentKey(pageUrl) ?: return null
        if (key != webUrl?.let(::documentKey)) return null
        return SiteRequest(generation, page, view, key)
    }

    fun accepts(request: SiteRequest, page: Any?, view: Any?, pageUrl: String?, webUrl: String?): Boolean =
        generation == request.epoch && request.page === page && request.view === view &&
            request.document == pageUrl?.let(::documentKey) && request.document == webUrl?.let(::documentKey)

    fun sameOrigin(request: SiteRequest, origin: String): Boolean =
        httpsOrigin(request.document)?.let { it == httpsOrigin(origin) } == true
}

/** Clear-history is a fence, including against a load already in flight. */
internal class HistoryEpoch {
    private var generation = 0L
    fun token(): Long = generation
    fun clear() { generation += 1 }
    fun accepts(token: Long): Boolean = token == generation
}
