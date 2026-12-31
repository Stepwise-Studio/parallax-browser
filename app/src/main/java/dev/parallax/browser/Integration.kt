package dev.parallax.browser

import android.Manifest.permission.*
import android.app.AlertDialog
import android.app.role.RoleManager
import android.content.*
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.webkit.*
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.runtime.*
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import java.io.File
import java.io.IOException
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection

fun MainActivity.message(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

/**
 * All consent and WebView callbacks are main-thread scoped. Requests are tied to the
 * exact active tab, live WebView and document epoch, not merely a matching origin.
 * Android activity-result slots stay reserved after cancellation until their late
 * result arrives; a new request must never inherit an old picker/permission result.
 */
class Integration(val activity: MainActivity) {
    private val epoch = SiteRequestEpoch()
    private val main = Handler(Looper.getMainLooper())
    private val transfers = Executors.newSingleThreadExecutor()
    private val deadlines = ScheduledThreadPoolExecutor(1).apply {
        removeOnCancelPolicy = true
        setExecuteExistingDelayedTasksAfterShutdownPolicy(false)
    }
    private var disposed = false

    var current: Page? = null
        set(value) {
            if (field === value) return
            field = value
            if (!disposed) invalidateRequests()
        }
    // The selected page may be obscured by a browser-owned screen (overview,
    // settings, library or editor). Such a page must not present new consent UI.
    internal var webActionsAllowed: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            if (!value && !disposed) invalidateRequests()
        }
    var fullscreen by mutableStateOf<View?>(null)
        private set
    var incoming by mutableStateOf<String?>(null)
    var popup by mutableStateOf<String?>(null)
        private set
    private var popupRequest: SiteRequest? = null
    private var closeVideo: WebChromeClient.CustomViewCallback? = null
    private var videoOwner: WebView? = null

    private data class Prompt(
        val request: SiteRequest,
        val tag: Any?,
        val reply: (Boolean) -> Unit,
        var dialog: AlertDialog? = null
    )
    private var prompt: Prompt? = null

    private data class PermissionFlight(val request: SiteRequest, val tag: Any?, val required: List<String>,
                                        var reply: ((Boolean) -> Unit)?)
    private var permissionFlight: PermissionFlight? = null
    private val permissions = activity.registerForActivityResult(RequestMultiplePermissions()) { result ->
        val flight = permissionFlight
        permissionFlight = null
        val reply = flight?.reply
        flight?.reply = null
        if (flight != null) runCatching {
            reply?.invoke(flight.required.isNotEmpty() && flight.required.all { result[it] == true } && valid(flight.request))
        }
    }

    private data class FileFlight(
        val request: SiteRequest,
        val multiple: Boolean,
        var callback: ValueCallback<Array<Uri>>?
    )
    private var fileFlight: FileFlight? = null
    private val pick = activity.registerForActivityResult(OpenMultipleDocuments()) { list ->
        val flight = fileFlight
        fileFlight = null
        val callback = flight?.callback
        flight?.callback = null
        val uris = list.filter(::allowedContentUri).distinct()
        runCatching {
            callback?.onReceiveValue(if (flight != null && valid(flight.request) && uris.isNotEmpty())
                (if (flight.multiple) uris else uris.take(1)).toTypedArray() else null)
        }
    }

    private data class DownloadFlight(
        val request: SiteRequest,
        val url: String,
        val name: String,
        val canceled: AtomicBoolean = AtomicBoolean(false),
        val network: AtomicReference<HttpsURLConnection?> = AtomicReference(null),
        var staged: File? = null,
        var awaitingDocument: Boolean = false
    )
    private var downloadFlight: DownloadFlight? = null
    private val saveFile = activity.registerForActivityResult(CreateDocument("application/octet-stream")) { uri ->
        val flight = downloadFlight ?: return@registerForActivityResult
        if (!flight.awaitingDocument) return@registerForActivityResult
        flight.awaitingDocument = false
        val staged = flight.staged
        if (uri == null || !allowedContentUri(uri) || staged == null || !valid(flight.request) || flight.canceled.get()) {
            staged?.delete()
            downloadFlight = null
            if (!disposed && uri != null) activity.message("Download canceled")
            return@registerForActivityResult
        }
        // The system create-document picker explicitly creates a new destination.
        // Do not delete or reopen provider URIs on failure; they may be outside our storage.
        transfers.execute {
            val success = runCatching {
                val start = SystemClock.elapsedRealtime()
                if (flight.canceled.get()) throw IOException("Canceled")
                activity.contentResolver.openOutputStream(uri, "w")?.use { output ->
                    staged.inputStream().use { input ->
                        copyDownloadBody(input, output, staged.length(), flight.canceled::get,
                            { SystemClock.elapsedRealtime() - start >= DOWNLOAD_DEADLINE_MS })
                    }
                } ?: throw IOException("Cannot open selected document")
            }.isSuccess
            staged.delete()
            main.post {
                if (downloadFlight === flight) downloadFlight = null
                if (!disposed) activity.message(if (success && !flight.canceled.get()) "Download saved"
                    else "Download not completed. An incomplete file may remain.")
            }
        }
    }

    private data class PopupChild(val request: SiteRequest, val view: WebView, var destroyed: Boolean = false)
    private var popupChild: PopupChild? = null

    private val observer = object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) = dispose()
    }
    init { activity.lifecycle.addObserver(observer) }

    fun origin(url: String): String? = httpsOrigin(url)

    private fun allowedContentUri(uri: Uri): Boolean =
        uri.scheme == "content" && !uri.authority.isNullOrBlank() &&
            uri.authority != activity.packageName && uri.authority?.startsWith(activity.packageName + ".") != true

    private fun capture(page: Page, view: WebView? = page.live): SiteRequest? {
        if (disposed || !webActionsAllowed || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            activity.isFinishing || activity.isDestroyed || page !== current ||
            view == null || view !== page.live || page.navigation.phase != NavigationPhase.Ready) return null
        return epoch.capture(page, view, page.address, view.url)
    }

    private fun valid(request: SiteRequest): Boolean {
        val page = current ?: return false
        val view = page.live ?: return false
        return !disposed && webActionsAllowed && !activity.isFinishing && !activity.isDestroyed &&
            page.navigation.phase == NavigationPhase.Ready && epoch.accepts(request, page, view, page.address, view.url)
    }

    /** Invoke at explicit navigation initiation, main-frame start/change, stop,
     * page release and renderer loss, before changing or destroying its live view. */
    internal fun documentChanged(page: Page) {
        if (!disposed && current === page) invalidateRequests()
    }

    private fun completePrompt(value: Prompt, approved: Boolean) {
        if (prompt !== value) return
        prompt = null
        runCatching { value.dialog?.dismiss() }
        runCatching { value.reply(approved && valid(value.request)) }
    }

    private fun cancelPermission(flight: PermissionFlight) {
        val reply = flight.reply
        flight.reply = null
        runCatching { reply?.invoke(false) }
        // Leave the OS permission request slot occupied until its result arrives.
    }

    private fun invalidateRequests() {
        epoch.invalidate()
        prompt?.let { completePrompt(it, false) }
        permissionFlight?.let(::cancelPermission)
        fileFlight?.let {
            val callback = it.callback
            it.callback = null
            runCatching { callback?.onReceiveValue(null) }
        }
        popupRequest = null
        popup = null
        popupChild?.let { finishPopup(it, null) }
        downloadFlight?.let {
            it.canceled.set(true)
            // Abort a blocked header/body read off the main thread. The normal
            // read/connect timeouts still apply if a provider delays disconnect.
            val connection = it.network.get()
            if (connection != null) deadlines.execute { runCatching { connection.disconnect() } }
            if (it.awaitingDocument) {
                it.staged?.delete()
                it.staged = null
            }
        }
        exitVideo()
    }

    internal fun dispose() {
        if (disposed) return
        disposed = true
        invalidateRequests()
        activity.lifecycle.removeObserver(observer)
        transfers.shutdown()
        deadlines.shutdown()
    }

    private fun confirm(request: SiteRequest, title: String, detail: String, tag: Any? = null, reply: (Boolean) -> Unit) {
        if (!valid(request) || prompt != null || permissionFlight != null || fileFlight != null ||
            downloadFlight != null || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            reply(false)
            return
        }
        val pending = Prompt(request, tag, reply)
        prompt = pending
        try {
            val dialog = AlertDialog.Builder(activity).setTitle(title).setMessage(detail)
                .setPositiveButton("Allow") { _, _ -> completePrompt(pending, true) }
                .setNegativeButton("Cancel") { _, _ -> completePrompt(pending, false) }
                .setOnCancelListener { completePrompt(pending, false) }
                .create()
            pending.dialog = dialog
            dialog.setOnDismissListener { completePrompt(pending, false) }
            dialog.show()
        } catch (_: RuntimeException) {
            completePrompt(pending, false)
        }
    }

    private fun ask(page: Page, owner: WebView, source: String, required: List<String>, tag: Any? = null,
                    result: (Boolean) -> Unit) {
        val request = capture(page, owner)
        if (request == null || !epoch.sameOrigin(request, source) || required.isEmpty()) return result(false)
        val exact = required.distinct()
        val labels = exact.joinToString { it.substringAfterLast('.').replace('_', ' ').lowercase() }
        confirm(request, "Allow $labels?", "${httpsOrigin(source)} requests access for this visit.", tag) { allow ->
            if (!allow || !valid(request) || permissionFlight != null) result(false)
            else {
                val flight = PermissionFlight(request, tag, exact, result)
                permissionFlight = flight
                try {
                    permissions.launch(exact.toTypedArray())
                } catch (_: RuntimeException) {
                    permissionFlight = null
                    cancelPermission(flight)
                }
            }
        }
    }

    private fun cancelTag(tag: Any) {
        prompt?.takeIf { it.tag === tag }?.let { completePrompt(it, false) }
        permissionFlight?.takeIf { it.tag === tag }?.let(::cancelPermission)
    }

    private fun video(owner: WebView, view: View, callback: WebChromeClient.CustomViewCallback) {
        if (fullscreen != null) return callback.onCustomViewHidden()
        videoOwner = owner
        fullscreen = view
        closeVideo = callback
    }

    fun exitVideo() {
        fullscreen = null
        videoOwner = null
        val cb = closeVideo
        closeVideo = null
        runCatching { cb?.onCustomViewHidden() }
    }

    /** owner is required even for WebChromeClient callbacks lacking a WebView parameter. */
    fun chrome(page: Page, owner: WebView) = object : WebChromeClient() {
        private var media: PermissionRequest? = null
        private var geoTag: Any? = null
        private fun owns(view: WebView = owner) = !disposed && owner === view && owner === page.live

        override fun onProgressChanged(view: WebView, value: Int) {
            if (owns(view)) page.progressChanged(view, value)
        }
        override fun onReceivedTitle(view: WebView, title: String?) {
            // Only a committed successful document may change its saved title.
            // During restore/reload a failed WebView error document may emit
            // "Webpage not available" for the same URL; keep its last valid title.
            if (owns(view) && page.navigation.phase == NavigationPhase.Ready &&
                documentKey(view.url.orEmpty())?.let { it == documentKey(page.address) } == true)
                page.title = title.orEmpty()
        }
        override fun onReceivedIcon(view: WebView, icon: android.graphics.Bitmap?) {
            if (owns(view) && icon != null && documentKey(view.url.orEmpty())?.let { it == documentKey(page.address) } == true)
                page.icon = android.graphics.Bitmap.createScaledBitmap(icon, 64, 64, true)
        }
        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (capture(page, owner) != null) video(owner, view, callback) else callback.onCustomViewHidden()
        }
        override fun onHideCustomView() {
            if (videoOwner === owner) exitVideo()
        }
        override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
            val request = capture(page, owner)
            if (!owns(view) || request == null || fileFlight != null || prompt != null ||
                permissionFlight != null || downloadFlight != null ||
                params.mode !in setOf(FileChooserParams.MODE_OPEN, FileChooserParams.MODE_OPEN_MULTIPLE)) {
                cb.onReceiveValue(null)
                return true
            }
            val flight = FileFlight(request, params.mode == FileChooserParams.MODE_OPEN_MULTIPLE, cb)
            fileFlight = flight
            val types = params.acceptTypes.filter { '/' in it }.ifEmpty { listOf("*/*") }
            try {
                pick.launch(types.toTypedArray())
            } catch (_: RuntimeException) {
                fileFlight = null
                flight.callback = null
                cb.onReceiveValue(null)
            }
            return true
        }
        override fun onPermissionRequestCanceled(request: PermissionRequest) {
            if (media === request) {
                media = null
                cancelTag(request)
            }
        }
        override fun onPermissionRequest(request: PermissionRequest) {
            if (!owns() || media != null) return request.deny()
            val resources = request.resources.copyOf()
            val required = resources.map {
                when (it) {
                    PermissionRequest.RESOURCE_AUDIO_CAPTURE -> RECORD_AUDIO
                    PermissionRequest.RESOURCE_VIDEO_CAPTURE -> CAMERA
                    else -> return request.deny()
                }
            }
            media = request
            ask(page, owner, request.origin.toString(), required, request) { granted ->
                if (media === request) {
                    media = null
                    if (granted && owns()) request.grant(resources) else request.deny()
                }
            }
        }
        override fun onGeolocationPermissionsShowPrompt(origin: String, cb: GeolocationPermissions.Callback) {
            if (!owns() || geoTag != null) {
                cb.invoke(origin, false, false)
                return
            }
            val tag = Any()
            geoTag = tag
            ask(page, owner, origin, listOf(ACCESS_COARSE_LOCATION), tag) { granted ->
                if (geoTag === tag) {
                    geoTag = null
                    cb.invoke(origin, granted && owns(), false)
                }
            }
        }
        override fun onGeolocationPermissionsHidePrompt() {
            geoTag?.let {
                geoTag = null
                cancelTag(it)
            }
        }

        override fun onCreateWindow(view: WebView, dialog: Boolean, gesture: Boolean, result: android.os.Message): Boolean {
            val request = capture(page, owner)
            val transport = result.obj as? WebView.WebViewTransport
            if (!owns(view) || !gesture || request == null || transport == null ||
                popupChild != null || popup != null) return false
            // A temporary child only reveals its target. It must never load arbitrary page
            // content, execute scripts, access local resources or leak an unmanaged renderer.
            val child = try {
                WebView(view.context).apply {
                    settings.apply {
                        javaScriptEnabled = false
                        allowFileAccess = false
                        allowContentAccess = false
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        safeBrowsingEnabled = true
                        blockNetworkLoads = true
                    }
                }
            } catch (_: RuntimeException) { return false }
            val slot = PopupChild(request, child)
            popupChild = slot
            child.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
                    if (req.isForMainFrame) finishPopup(slot, req.url.toString())
                    return true
                }
                override fun onPageStarted(v: WebView, url: String?, icon: android.graphics.Bitmap?) {
                    // Some providers don't call shouldOverride for the first navigation.
                    if (url != null && url != "about:blank") finishPopup(slot, url)
                }
                override fun onReceivedError(v: WebView, req: WebResourceRequest, error: WebResourceError) {
                    if (req.isForMainFrame) finishPopup(slot, req.url.toString())
                }
                override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                    finishPopup(slot, null, rendererGone = true)
                    return true
                }
            }
            try {
                transport.webView = child
                result.sendToTarget()
            } catch (_: RuntimeException) {
                finishPopup(slot, null)
                return false
            }
            main.postDelayed({ finishPopup(slot, null) }, 5_000)
            return true
        }
    }

    private fun finishPopup(slot: PopupChild, raw: String?, rendererGone: Boolean = false) {
        if (popupChild !== slot) {
            if (rendererGone) destroyPopup(slot, true)
            return
        }
        popupChild = null
        val url = raw?.let(::httpsUrl)
        if (url != null && valid(slot.request) && popup == null) {
            popupRequest = slot.request
            popup = url
        }
        if (rendererGone) destroyPopup(slot, true) else main.post { destroyPopup(slot, false) }
    }

    private fun destroyPopup(slot: PopupChild, rendererGone: Boolean) {
        if (slot.destroyed) return
        slot.destroyed = true
        // Even if stopLoading/client cleanup throws, still attempt destroy.
        if (!rendererGone) runCatching { slot.view.stopLoading() }
        runCatching { slot.view.webChromeClient = null }
        runCatching { slot.view.webViewClient = WebViewClient() }
        runCatching { slot.view.destroy() }
    }

    /** Consume only while the originating page/document is still the active one. */
    internal fun consumePopup(): String? {
        val request = popupRequest
        val url = popup
        popup = null
        popupRequest = null
        return if (request != null && valid(request)) url else null
    }

    fun external(page: Page, owner: WebView, uri: Uri) {
        val request = capture(page, owner) ?: return
        if (uri.scheme !in setOf("tel", "mailto", "geo", "sms") ||
            uri.toString().length > 2048 ||
            uri.toString().any { Character.isISOControl(it) } ||
            Regex("(?i)%(?:0[0-9a-f]|1[0-9a-f]|7f)").containsMatchIn(uri.toString())) return
        confirm(request, "Open another app?", uri.toString().take(240)) { ok ->
            if (ok && valid(request)) try {
                activity.startActivity(Intent(if (uri.scheme == "tel") Intent.ACTION_DIAL else Intent.ACTION_VIEW, uri))
            } catch (_: ActivityNotFoundException) { activity.message("No compatible app installed") }
            catch (_: SecurityException) { activity.message("Cannot open this link") }
        }
    }

    fun download(page: Page, owner: WebView, url: String, disposition: String?, type: String?) {
        val request = capture(page, owner) ?: return
        if (privateSession) return activity.message("Downloads require a regular tab")
        val target = httpsUrl(url) ?: return activity.message("Only direct HTTPS downloads are supported")
        val name = safeDownloadName(URLUtil.guessFileName(target, disposition, type))
        confirm(request, "Download file?",
            "$name from ${httpsOrigin(target)}\nRequested by ${httpsOrigin(request.document)}\n" +
                "Direct HTTPS only, up to 128 MB. Sign-in and redirects are not supported.") { accepted ->
            if (!accepted || !valid(request) || downloadFlight != null) return@confirm
            val flight = DownloadFlight(request, target, name)
            downloadFlight = flight
            stageDownload(flight)
        }
    }

    private fun stageDownload(flight: DownloadFlight) {
        transfers.execute {
            var temp: File? = null
            var connection: HttpsURLConnection? = null
            val start = SystemClock.elapsedRealtime()
            val expired = { SystemClock.elapsedRealtime() - start >= DOWNLOAD_DEADLINE_MS }
            val success = runCatching {
                if (flight.canceled.get()) throw IOException("Canceled")
                temp = File.createTempFile("parallax-download-", ".tmp", activity.cacheDir)
                // Use default platform TLS/hostname verification. Do not copy
                // WebView cookies, referrer or authorization; absolutely no redirects.
                connection = (URL(flight.url).openConnection() as HttpsURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 15_000
                    readTimeout = 15_000
                    useCaches = false
                    allowUserInteraction = false
                    requestMethod = "GET"
                    setRequestProperty("Accept-Encoding", "identity")
                }
                val conn = connection ?: throw IOException("No HTTPS connection")
                flight.network.set(conn)
                if (flight.canceled.get() || expired()) throw IOException("Canceled")
                // Per-read timeout alone doesn't bound a trickled HTTP header.
                // Schedule an independent absolute deadline for the connection.
                val deadline = deadlines.schedule(Runnable { runCatching { conn.disconnect() } },
                    (DOWNLOAD_DEADLINE_MS - (SystemClock.elapsedRealtime() - start)).coerceAtLeast(1),
                    TimeUnit.MILLISECONDS)
                try {
                    val status = conn.responseCode
                    val length = conn.contentLengthLong
                    requireDownloadResponse(status, length)
                    conn.inputStream.use { input ->
                        temp!!.outputStream().use { output ->
                            copyDownloadBody(input, output, length, flight.canceled::get, expired)
                        }
                    }
                } finally {
                    deadline.cancel(false)
                }
            }.isSuccess
            flight.network.set(null)
            runCatching { connection?.disconnect() }
            val staged = temp
            if (!success || flight.canceled.get()) staged?.delete()
            main.post {
                if (downloadFlight !== flight || !success || staged == null || flight.canceled.get() ||
                    !valid(flight.request) || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    staged?.delete()
                    if (downloadFlight === flight) downloadFlight = null
                    if (!disposed && !flight.canceled.get()) activity.message("Download unavailable or canceled")
                } else {
                    flight.staged = staged
                    flight.awaitingDocument = true
                    try {
                        saveFile.launch(flight.name)
                    } catch (_: RuntimeException) {
                        staged.delete()
                        downloadFlight = null
                        if (!disposed) activity.message("No file destination available")
                    }
                }
            }
        }
    }

    private val role = activity.registerForActivityResult(StartActivityForResult()) { }
    fun defaultBrowser() {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val roles = activity.getSystemService(RoleManager::class.java)
                if (!roles.isRoleAvailable(RoleManager.ROLE_BROWSER)) activity.message("Browser role unavailable")
                else if (!roles.isRoleHeld(RoleManager.ROLE_BROWSER))
                    role.launch(roles.createRequestRoleIntent(RoleManager.ROLE_BROWSER))
                else activity.message("Already the default browser")
            } else activity.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        } catch (_: RuntimeException) {
            activity.message("Browser settings unavailable")
        }
    }
}
