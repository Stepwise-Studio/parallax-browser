package dev.parallax.browser

import android.Manifest.permission.*
import android.app.AlertDialog
import android.app.DownloadManager
import android.app.role.RoleManager
import android.content.*
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.view.View
import android.webkit.*
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.runtime.*

fun MainActivity.message(text: String) = Toast.makeText(this,text,Toast.LENGTH_SHORT).show()

class Integration(val activity: MainActivity) {
    var current: Page? = null
    var fullscreen by mutableStateOf<View?>(null)
    var incoming by mutableStateOf<String?>(null)
    var popup by mutableStateOf<String?>(null)
    private var closeVideo: WebChromeClient.CustomViewCallback? = null
    private var files: ValueCallback<Array<Uri>>? = null
    private var fileSource: Page? = null
    private var fileUrl: String? = null
    private val pick = activity.registerForActivityResult(OpenMultipleDocuments()) { list ->
        val valid = current === fileSource && current?.address == fileUrl
        val uris = list.filter { it.scheme == "content" && it.authority != activity.packageName }
        files?.onReceiveValue(if(valid && uris.isNotEmpty()) uris.toTypedArray() else null)
        files = null
        fileSource = null
    }
    private var pending: ((Boolean)->Unit)? = null
    private val permissions = activity.registerForActivityResult(RequestMultiplePermissions()) { result ->
        val cb = pending
        pending = null
        cb?.invoke(result.isNotEmpty() && result.values.all { it })
    }
    fun confirm(title: String, detail: String, reply: (Boolean)->Unit) {
        if (activity.isFinishing || activity.isDestroyed) return reply(false)
        AlertDialog.Builder(activity).setTitle(title).setMessage(detail)
            .setPositiveButton("Allow") { _,_-> reply(true) }
            .setNegativeButton("Cancel") { _,_-> reply(false) }
            .setOnCancelListener { reply(false) }.show()
    }
    fun origin(url: String): String? = runCatching {
        val uri = java.net.URI(url)
        if (uri.scheme != "https" || uri.host == null || uri.userInfo != null) null
        else "https://" + uri.host.lowercase() + if(uri.port in listOf(-1,443)) "" else ":${uri.port}"
    }.getOrNull()

    private fun ask(page: Page, source: String, required: List<String>, result: (Boolean)->Unit) {
        fun valid() = page === current && origin(source) != null && origin(source) == origin(page.address) &&
            origin(source) == origin(page.live?.url.orEmpty())
        if (!valid() || pending != null) return result(false)
        val labels = required.joinToString { it.substringAfterLast('.').replace('_',' ').lowercase() }
        confirm("Allow $labels?", "${origin(source)} requests access for this visit.") { allow ->
            if (!allow || !valid() || pending != null) result(false) else {
                pending = { result(it && valid()) }
                permissions.launch(required.toTypedArray())
            }
        }
    }

    fun video(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (fullscreen != null) return callback.onCustomViewHidden()
        fullscreen = view
        closeVideo = callback
    }
    fun exitVideo() {
        fullscreen = null
        val cb = closeVideo
        closeVideo = null
        cb?.onCustomViewHidden()
    }

    fun chrome(page: Page) = object : WebChromeClient() {
        private var media: PermissionRequest? = null
        override fun onProgressChanged(view: WebView, value: Int) = page.progressChanged(view,value)
        override fun onReceivedTitle(view: WebView, title: String?) { page.title = title.orEmpty() }
        override fun onReceivedIcon(view: WebView, icon: android.graphics.Bitmap?) {
            if (icon != null) page.icon = android.graphics.Bitmap.createScaledBitmap(icon,64,64,true)
        }
        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (current === page) video(view,callback) else callback.onCustomViewHidden()
        }
        override fun onHideCustomView() = exitVideo()
        override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
            if (files != null || current !== page) return false
            files = cb
            fileSource = page
            fileUrl = page.address
            val types = params.acceptTypes.filter { '/' in it }.ifEmpty { listOf("*/*") }
            try { pick.launch(types.toTypedArray()) }
            catch (_: ActivityNotFoundException) { files = null; cb.onReceiveValue(null) }
            return true
        }
        override fun onPermissionRequestCanceled(request: PermissionRequest) { if (media === request) media = null }
        override fun onPermissionRequest(request: PermissionRequest) {
            if (media != null) return request.deny()
            val required = request.resources.map {
                when (it) {
                    PermissionRequest.RESOURCE_AUDIO_CAPTURE -> RECORD_AUDIO
                    PermissionRequest.RESOURCE_VIDEO_CAPTURE -> CAMERA
                    else -> return request.deny()
                }
            }
            media = request
            ask(page,request.origin.toString(),required) { granted ->
                if (media === request) {
                    media = null
                    if (granted) request.grant(request.resources) else request.deny()
                }
            }
        }
        override fun onGeolocationPermissionsShowPrompt(origin: String, cb: GeolocationPermissions.Callback) {
            ask(page,origin,listOf(ACCESS_COARSE_LOCATION)) { cb.invoke(origin,it,false) }
        }
        override fun onCreateWindow(view: WebView, dialog: Boolean, gesture: Boolean, result: android.os.Message): Boolean {
            if (!gesture || current !== page) return false
            val child = WebView(view.context)
            child.webViewClient = object : WebViewClient() {
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    view.destroy()
                    return true
                }
                override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
                    val url = req.url.toString()
                    if (current === page && origin(url) != null) popup = url
                    v.post { v.destroy() }
                    return true
                }
            }
            (result.obj as WebView.WebViewTransport).webView = child
            result.sendToTarget()
            return true
        }
    }

    fun external(page: Page, uri: Uri) {
        if (page !== current || uri.scheme !in setOf("tel","mailto","geo","sms")) return
        confirm("Open another app?",uri.toString().take(240)) { ok ->
            if (ok && page === current) try {
                activity.startActivity(Intent(if(uri.scheme=="tel") Intent.ACTION_DIAL else Intent.ACTION_VIEW,uri))
            } catch (_: ActivityNotFoundException) { activity.message("No compatible app installed") }
        }
    }

    fun download(page: Page, url: String, disposition: String?, type: String?) {
        val host = origin(url) ?: return
        if(current !== page || privateSession) return activity.message("Downloads require a regular tab")
        val name = URLUtil.guessFileName(url,disposition,type).substringAfterLast('/').replace(Regex("[^A-Za-z0-9._ -]"),"_").take(160)
        confirm("Download file?", "$name from $host") { accepted ->
            if(accepted) runCatching {
                val request = DownloadManager.Request(Uri.parse(url))
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS,name)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                activity.getSystemService(DownloadManager::class.java).enqueue(request)
                activity.message("Download started")
            }.onFailure { activity.message("Download unavailable") }
        }
    }

    private val role = activity.registerForActivityResult(StartActivityForResult()) { }
    fun defaultBrowser() {
        if (Build.VERSION.SDK_INT >= 29) {
            val roles = activity.getSystemService(RoleManager::class.java)
            if(!roles.isRoleHeld(RoleManager.ROLE_BROWSER)) role.launch(roles.createRequestRoleIntent(RoleManager.ROLE_BROWSER))
            else activity.message("Already the default browser")
        } else activity.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
    }
}
