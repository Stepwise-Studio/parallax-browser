package dev.parallax.browser

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.view.autofill.AutofillManager

internal enum class AutofillAvailability(val label: String) {
    Enabled("On"),
    Disabled("Off"),
    Unavailable("Unavailable"),
    PrivateSession("Off in private browsing")
}

internal fun autofillAvailability(privateSession: Boolean, supported: Boolean, enabled: Boolean) = when {
    privateSession -> AutofillAvailability.PrivateSession
    !supported -> AutofillAvailability.Unavailable
    enabled -> AutofillAvailability.Enabled
    else -> AutofillAvailability.Disabled
}

internal fun androidAutofillAvailability(context: Context, privateSession: Boolean): AutofillAvailability {
    if (privateSession) return AutofillAvailability.PrivateSession
    val manager = context.getSystemService(AutofillManager::class.java)
    val supported = manager?.isAutofillSupported == true
    return autofillAvailability(false, supported, supported && manager?.isEnabled == true)
}

// Provider choice, authentication and any saved passwords stay with Android/the provider.
// Only the public system Settings screen is opened, after the user explicitly asks for it.
internal fun androidSettingsIntent(context: Context): Intent? {
    val intent = Intent(Settings.ACTION_SETTINGS)
    @Suppress("DEPRECATION") // PackageManager's Int flags overload is needed on API 26–32.
    val systemSettings = context.packageManager.resolveActivity(
        intent, PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY
    )?.activityInfo ?: return null
    return intent.setClassName(systemSettings.packageName, systemSettings.name)
}

internal fun openAndroidPasswordSettings(activity: Activity): Boolean =
    try {
        val intent = androidSettingsIntent(activity)
        if (intent == null) false else {
            activity.startActivity(intent)
            true
        }
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
