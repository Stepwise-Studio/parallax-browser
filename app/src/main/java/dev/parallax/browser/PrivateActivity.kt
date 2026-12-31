package dev.parallax.browser

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.*
import android.view.WindowManager
import android.webkit.WebView
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.util.concurrent.Executors

var privateSession = false
    private set

class BrowserApp : Application() {
    private val cleaner = Executors.newSingleThreadExecutor()
    private var sessionLock: FileLock? = null
    private fun channel() = RandomAccessFile(filesDir.resolve("private-session.lock"), "rw").channel

    // The OS releases this lock even if Android kills the private process.
    fun cleanAbandonedSessions() {
        if (privateSession) return
        cleaner.execute {
            try {
                channel().use { file -> file.tryLock()?.use { cleanDirectories() } }
            } catch (_: java.io.IOException) {
                android.util.Log.w("Parallax", "Private cleanup deferred")
            }
        }
    }

    fun cleanDirectories() {
        dataDir.listFiles()?.filter { it.name.startsWith("app_webview_parallaxPrivate") }
            ?.forEach { it.deleteRecursively() }
    }

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 28 && getProcessName() == "$packageName:private") {
            privateSession = true
            sessionLock = channel().lock()
            cleanDirectories()
            WebView.setDataDirectorySuffix("parallaxPrivate" + java.util.UUID.randomUUID().toString())
        }
    }
}

private const val privateNavigation = "dev.parallax.browser.PRIVATE_NAVIGATION"
private const val privateAddress = "dev.parallax.browser.PRIVATE_ADDRESS"
private const val privateEditorRequest = "dev.parallax.browser.PRIVATE_EDITOR"
internal const val NORMAL_EDITOR_REQUEST = "dev.parallax.browser.NORMAL_EDITOR"

internal fun Context.openPrivateBrowser(address: String? = null, focusEditor: Boolean = false) {
    if (Build.VERSION.SDK_INT < 28 || privateSession) return
    // The mode-eye request is deliberately a different action with no address extra.
    require(!focusEditor || address == null)
    val launch = Intent(this, PrivateActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    when {
        focusEditor -> launch.action = privateEditorRequest
        address != null -> launch.setAction(privateNavigation).putExtra(privateAddress, address)
    }
    if (focusEditor) launchBrowserMode(launch) else startActivity(launch)
}

/** Return to the existing normal task; preserve the secure isolated private task
 * until its explicit End private session action (or Android process death).
 * No URL, query, history, bitmap or browser data crosses tasks. */
internal fun Context.returnToNormalBrowser(focusEditor: Boolean = false) {
    if (!privateSession) return
    val launch = Intent(this, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    if (focusEditor) launch.action = NORMAL_EDITOR_REQUEST
    launchBrowserMode(launch)
}

private fun Context.launchBrowserMode(intent: Intent) {
    val options = android.app.ActivityOptions.makeCustomAnimation(this,
        R.anim.parallax_mode_enter, R.anim.parallax_mode_exit)
    startActivity(intent, options.toBundle())
}

class PrivateActivity : MainActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        check(privateSession)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (savedInstanceState == null) receivePrivateAddress(intent)
        super.onCreate(savedInstanceState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receivePrivateAddress(intent)
    }

    private fun receivePrivateAddress(intent: Intent) {
        if (intent.action == privateEditorRequest) {
            // Non-exported private Activity. Consume only a one-shot focus request.
            intent.action = null
            intent.removeExtra(privateAddress)
            requestBlankEditor()
            return
        }
        if (intent.action != privateNavigation) return
        val address = intent.getStringExtra(privateAddress)
        intent.removeExtra(privateAddress)
        // The private activity is not exported. Revalidate the local one-shot launch too.
        if (address != null && address.startsWith("https://") && destination(address) == address) {
            integration.incoming = address
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing && privateSession) {
            (application as BrowserApp).cleanDirectories()
            android.os.Process.killProcess(android.os.Process.myPid())
        }
    }
}
