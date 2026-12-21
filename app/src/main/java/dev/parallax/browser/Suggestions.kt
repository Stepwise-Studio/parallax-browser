package dev.parallax.browser

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONArray
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

@Composable
fun Suggestions(query: String, modifier: Modifier, submit: (String) -> Unit) {
    val values by produceState(emptyList<String>(), query) {
        value = emptyList()
        if (query.length !in 3..90 || query.any { it in "./:@?#" }) return@produceState
        delay(350)
        value = withContext(Dispatchers.IO) {
            try {
                val encoded = URLEncoder.encode(query, "UTF-8")
                val conn = URL("https://suggestqueries.google.com/complete/search?client=firefox&q=$encoded")
                    .openConnection() as HttpsURLConnection
                try {
                    conn.connectTimeout = 2500
                    conn.readTimeout = 2500
                    conn.instanceFollowRedirects = false
                    val rows = JSONArray(conn.inputStream.bufferedReader().use { it.readLine() }).getJSONArray(1)
                    List(minOf(3,rows.length())) { rows.getString(it) }
                } finally { conn.disconnect() }
            } catch (_: java.io.IOException) { emptyList() }
              catch (_: org.json.JSONException) { emptyList() }
        }
    }
    if (values.isNotEmpty()) Surface(modifier.padding(12.dp,0.dp,12.dp,80.dp),shape=RoundedCornerShape(20.dp)) {
        Column { values.forEach { text ->
            Text(text, Modifier.fillMaxWidth().clickable { submit(text) }.padding(16.dp), maxLines=1)
        } }
    }
}
