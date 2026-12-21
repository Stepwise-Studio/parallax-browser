package dev.parallax.browser

import java.net.URI
import java.net.URLEncoder

fun destination(input: String, engine: String = "https://www.google.com/search?q="): String? {
    val value = input.trim()
    if (value.isEmpty()) return null
    val explicit = value.contains("://")
    val candidate = if (explicit) value else "https://$value"
    val uri = runCatching { URI(candidate) }.getOrNull()
    if (uri?.host != null && uri.userInfo == null && uri.port in -1..65535 &&
        (explicit || '.' in uri.host || uri.host == "localhost")) {
        return when (uri.scheme.lowercase()) {
            "https", "http" -> "https://" + candidate.substringAfter("://")
            else -> null
        }
    }
    if (explicit || Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(value)) return null
    return engine + URLEncoder.encode(value, "UTF-8")
}

fun displayHost(url: String): String? {
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    val host = uri.host ?: return null
    if (uri.scheme != "https" || uri.userInfo != null) return null
    return host.lowercase() + if (uri.port in listOf(-1,443)) "" else ":${uri.port}"
}
