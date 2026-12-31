package dev.parallax.browser

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

internal const val MAX_DOWNLOAD_BYTES = 128L * 1024 * 1024
internal const val DOWNLOAD_DEADLINE_MS = 120_000L

/** Names are suggestions for Android's create-document UI, never filesystem paths. */
internal fun safeDownloadName(suggested: String): String =
    suggested.substringAfterLast('/').substringAfterLast('\\')
        .replace(Regex("[^A-Za-z0-9._ -]"), "_")
        .trim(' ', '.').take(160).trimEnd(' ', '.')
        .ifEmpty { "download" }

internal fun requireDownloadResponse(status: Int, length: Long, limit: Long = MAX_DOWNLOAD_BYTES) {
    if (status != 200) throw IOException("Direct HTTPS response required")
    if (length < -1 || length > limit) throw IOException("Unsupported file size")
}

/** Read only an approved bounded body. Do not open the destination until the complete
 * response is staged privately; check cancellation/deadline around every blocking read.
 */
internal fun copyDownloadBody(
    input: InputStream, output: OutputStream, length: Long,
    cancelled: () -> Boolean, expired: () -> Boolean,
    limit: Long = MAX_DOWNLOAD_BYTES
): Long {
    requireDownloadResponse(200, length, limit)
    val buffer = ByteArray(32 * 1024)
    var total = 0L
    fun checkActive() {
        if (cancelled() || expired()) throw IOException("Download canceled or timed out")
    }
    while (true) {
        checkActive()
        val count = input.read(buffer)
        checkActive()
        if (count < 0) break
        if (count == 0) continue
        if (count.toLong() > limit - total || (length >= 0 && count.toLong() > length - total))
            throw IOException("File exceeded expected size")
        output.write(buffer, 0, count)
        total += count
    }
    if (length >= 0 && total != length) throw IOException("Incomplete response")
    checkActive()
    output.flush()
    return total
}
