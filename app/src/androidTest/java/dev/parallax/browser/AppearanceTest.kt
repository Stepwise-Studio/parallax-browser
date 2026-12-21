package dev.parallax.browser

import android.webkit.WebView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

class AppearanceTest {
    @Test fun nativeColorPreference() {
        val runner = InstrumentationRegistry.getInstrumentation()
        for (dark in listOf(false,true)) {
            lateinit var view: WebView
            val result = ArrayBlockingQueue<String>(1)
            runner.runOnMainSync {
                view = WebView(themedContext(runner.targetContext, dark))
                view.settings.javaScriptEnabled = true
                view.configureDarkening(mapOf("Force dark" to "On","Dark on example.org" to "Off"),"example.org")
                view.webViewClient = object : android.webkit.WebViewClient() {
                    override fun onPageFinished(v: WebView, url: String?) {
                        v.evaluateJavascript("matchMedia('(prefers-color-scheme: dark)').matches") { result.offer(it) }
                    }
                }
                view.loadDataWithBaseURL("https://example.org","<style>:root{color-scheme:light dark}</style>test","text/html","UTF-8",null)
            }
            val actual = result.poll(10,TimeUnit.SECONDS)
            runner.runOnMainSync { view.destroy() }
            assertEquals(dark.toString(),actual)
        }
    }
}
