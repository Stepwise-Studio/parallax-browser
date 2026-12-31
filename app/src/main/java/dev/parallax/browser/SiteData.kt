package dev.parallax.browser

import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

internal data class SiteDataStatus(val running: Boolean = false, val message: String? = null)

/** Call after all live regular documents are fenced/released. Never use this in
 * the private process. On older WebView, deleteAllData has no completion signal
 * for JavaScript storage and cannot guarantee service-worker/cache deletion. */
internal suspend fun deleteRegularSiteData(): String {
    check(!privateSession)
    return withTimeoutOrNull(20_000) {
        val storage = WebStorage.getInstance()
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
            suspendCancellableCoroutine<Unit> { continuation ->
                WebStorageCompat.deleteBrowsingData(storage, Runnable {
                    if (continuation.isActive) continuation.resume(Unit)
                })
            }
            "Site data cleared. Reopened pages may store new data."
        } else {
            storage.deleteAllData()
            suspendCancellableCoroutine<Unit> { continuation ->
                // False means there were no cookies to remove, not that the
                // request failed. The callback acknowledges completion.
                CookieManager.getInstance().removeAllCookies {
                    if (continuation.isActive) continuation.resume(Unit)
                }
            }
            withContext(Dispatchers.IO) { CookieManager.getInstance().flush() }
            "Cookies cleared; site storage deletion requested. Update Android System WebView for complete clearing."
        }
    } ?: "Deletion was not confirmed. Try again before opening sites."
}
