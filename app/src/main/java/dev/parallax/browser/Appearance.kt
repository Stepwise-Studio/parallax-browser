package dev.parallax.browser

import android.content.Context
import android.view.ContextThemeWrapper
import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature

fun darkMode(value: String?, system: Boolean) = when(value) {
    "Light" -> false
    "Dark" -> true
    else -> system
}

fun themedContext(context: Context, dark: Boolean): Context =
    ContextThemeWrapper(context, if (dark) android.R.style.Theme_Material_NoActionBar
        else android.R.style.Theme_Material_Light_NoActionBar)

fun WebView.configureDarkening(prefs: Map<String,String>, host: String?) {
    if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
        val override = prefs["Dark on $host"]
        val enabled = when(override) {
            "On" -> true
            "Off" -> false
            else -> prefs["Force dark"] == "On"
        }
        WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, enabled)
    }
}
