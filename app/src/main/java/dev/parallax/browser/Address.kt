package dev.parallax.browser

import java.net.IDN
import java.net.URI
import java.net.URLEncoder
import java.util.Locale

private val explicitScheme = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
private val numericLabel = Regex("(?i)(?:[0-9]+|0x[0-9a-f]*)")
private fun hasUnsafeCharacters(value: String) = value.any {
    it == '\\' || Character.isISOControl(it) || Character.getType(it) == Character.FORMAT.toInt()
}

/**
 * A single authority parser for address entry, displayed origin, WebView policy, and
 * permission/download checks. Never accept credentials in URLs or browser-dependent
 * ambiguous IPv4 forms. IDNs are shown and opened in ASCII to reduce spoofing risk.
 * Explicit HTTP input can be upgraded by [destination], but in-page or externally
 * supplied URLs must pass [httpsUrl] (no implicit downgrade or repair).
 */
private fun canonicalWebUrl(raw: String, allowHttpUpgrade: Boolean): String? {
    if (hasUnsafeCharacters(raw)) return null
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    if (scheme != "https" && !(allowHttpUpgrade && scheme == "http")) return null
    val authority = uri.rawAuthority ?: return null
    if (authority.isEmpty() || '@' in authority || '%' in authority) return null
    val host: String
    val rawPort: String?
    if (authority.startsWith("[")) {
        val end = authority.indexOf(']')
        if (end < 0) return null
        val suffix = authority.substring(end + 1)
        if (suffix.isNotEmpty() && !suffix.startsWith(":")) return null
        host = uri.host?.lowercase(Locale.ROOT)?.takeIf { it.startsWith("[") && it.endsWith("]") }
            ?: return null
        rawPort = if (suffix.isEmpty()) null else suffix.substring(1)
    } else {
        if (authority.count { it == ':' } > 1) return null
        val parts = authority.split(':', limit = 2)
        host = runCatching { IDN.toASCII(parts[0], IDN.USE_STD3_ASCII_RULES).lowercase(Locale.ROOT) }
            .getOrNull()?.takeIf { it.isNotEmpty() && it.length <= 254 } ?: return null
        val labels = host.removeSuffix(".").split('.')
        if (labels.any { it.isEmpty() || it.length > 63 }) return null
        // WHATWG browsers can interpret numeric suffixes as IPv4. Require exactly
        // four canonical decimal octets for numeric hosts; don't display aliases.
        if (labels.last().matches(numericLabel)) {
            if (host.endsWith(".") || labels.size != 4 || labels.any {
                    it.toIntOrNull()?.let { n -> n !in 0..255 || n.toString() != it } != false
                }) return null
        }
        rawPort = parts.getOrNull(1)
    }
    val port = if (rawPort == null) null else {
        if (rawPort.isEmpty() || rawPort.any { it !in '0'..'9' }) return null
        rawPort.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
    }
    return buildString {
        append("https://")
        append(host)
        if (port != null) append(":").append(port)
        append(uri.rawPath.orEmpty())
        uri.rawQuery?.let { append("?").append(it) }
        uri.rawFragment?.let { append("#").append(it) }
    }
}

/** Strict URL validation; unlike address entry this never changes HTTP into HTTPS. */
internal fun httpsUrl(raw: String): String? = canonicalWebUrl(raw, allowHttpUpgrade = false)

internal fun httpsOrigin(raw: String): String? {
    val url = httpsUrl(raw) ?: return null
    val uri = URI(url)
    return "https://" + uri.host + if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
}

/** Empty and explicit root path are equivalent documents. Keep query/fragment. */
internal fun documentKey(raw: String): String? {
    val url = httpsUrl(raw) ?: return null
    val uri = URI(url)
    return buildString {
        append(httpsOrigin(url))
        append(uri.rawPath.orEmpty().ifEmpty { "/" })
        uri.rawQuery?.let { append("?").append(it) }
        uri.rawFragment?.let { append("#").append(it) }
    }
}

fun destination(input: String, engine: String = "https://www.google.com/search?q="): String? {
    val value = input.trim()
    if (value.isEmpty() || hasUnsafeCharacters(value)) return null
    val explicit = value.contains("://")
    val candidate = if (explicit) value else "https://$value"
    val url = canonicalWebUrl(candidate, allowHttpUpgrade = true)
    if (url != null) {
        val host = URI(url).host
        if (explicit || '.' in host || host == "localhost" || host.startsWith("[")) return url
    }
    // Malformed URL-like input must not be sent as a search query. In particular,
    // do not send inadvertently pasted credentials or explicit insecure schemes.
    val first = value.substringBefore(' ').substringBefore('/').substringBefore('?').substringBefore('#')
    val urlLike = first.contains('.') && (first == value || '/' in value || '@' in value || ':' in first)
    if (explicit || explicitScheme.containsMatchIn(value) || urlLike ||
        '@' in value && !value.any(Char::isWhitespace)) return null
    return httpsUrl(engine + URLEncoder.encode(value, "UTF-8"))
}

fun displayHost(url: String): String? = httpsOrigin(url)?.removePrefix("https://")
