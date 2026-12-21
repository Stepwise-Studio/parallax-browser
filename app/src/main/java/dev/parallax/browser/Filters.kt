package dev.parallax.browser

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.*
import java.io.File
import java.net.URL
import javax.net.ssl.HttpsURLConnection

class Rules(private val hosts: Set<String>, private val exceptions: Set<String>, val selectors: List<String>, private val thirdParty: Set<String>) {
    fun blocked(host: String, site: String = ""): Boolean {
        // Prefer allowing ambiguous same-suffix cases over breaking a first-party page.
        val suffix = host.lowercase().trimEnd('.').split('.').takeLast(2).joinToString(".")
        val external = site.isNotEmpty() && !site.equals(suffix,true) && !site.endsWith(".$suffix",true)
        var name = host.lowercase().trimEnd('.')
        var match = false
        while ('.' in name) {
            if (name in exceptions) return false
            if (name in hosts || (external && name in thirdParty)) match = true
            name = name.substringAfter('.')
        }
        return match
    }

    companion object {
        val seed = listOf("||doubleclick.net^","||googlesyndication.com^","||google-analytics.com^","##.adsbygoogle")
        private val domain = Regex("""(@@)?\|\|([a-z0-9.-]+\.[a-z]{2,})\^""")
        private val cosmetic = Regex("""##[.#][a-zA-Z_][a-zA-Z0-9_-]{1,70}""")
        fun parse(lines: Sequence<String>): Rules {
            val block = hashSetOf<String>()
            val allow = hashSetOf<String>()
            val third = hashSetOf<String>()
            val hide = mutableListOf<String>()
            lines.forEach { line ->
                if (line.startsWith("||") || line.startsWith("@@||")) {
                    val option = "^\$third-party"
                    val limited = line.endsWith(option)
                    val m = domain.matchEntire(if (limited) line.substringBefore('$') else line) ?: return@forEach
                    val target = when {
                        m.groupValues[1].isNotEmpty() -> allow
                        limited -> third
                        else -> block
                    }
                    target.add(m.groupValues[2])
                } else if (hide.size < 800 && cosmetic.matches(line)) hide.add(line.drop(2))
            }
            return Rules(block,allow,hide,third)
        }
        fun checked(body: String): Rules {
            require(body.startsWith("[Adblock Plus"))
            return parse(seed.asSequence() + body.lineSequence()).also { require(it.hosts.size > 1000) }
        }
    }
}

object Filters {
    @Volatile var rules = Rules.parse(Rules.seed.asSequence())
        private set
    private val scope = CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private var job: Job? = null
    @Synchronized fun refresh(context: Context) {
        if(job?.isActive == true) return
        val cache = AtomicFile(File(context.filesDir,"filters.txt"))
        job = scope.launch {
            val loaded = runCatching {
                val bytes = if (privateSession) cache.baseFile.readBytes() else cache.readFully()
                rules = Rules.checked(bytes.decodeToString())
            }.isSuccess
            if (privateSession) return@launch
            if (System.currentTimeMillis() - cache.baseFile.lastModified() < 4L * 86400000 && loaded) return@launch
            try {
                val body = listOf("easylist","easyprivacy").joinToString("\n") { name ->
                    val conn = URL("https://easylist.to/easylist/$name.txt").openConnection() as HttpsURLConnection
                    try {
                        conn.connectTimeout = 10000
                        conn.readTimeout = 20000
                        conn.instanceFollowRedirects = false
                        require(conn.responseCode == 200)
                        val bytes = conn.inputStream.use { stream ->
                            val out = java.io.ByteArrayOutputStream()
                            val buf = ByteArray(16384)
                            while(true) {
                                val count = stream.read(buf)
                                if (count < 0) break
                                require(out.size()+count <= 10_000_000)
                                out.write(buf,0,count)
                            }
                            out.toByteArray()
                        }
                        bytes.decodeToString().also { Rules.checked(it) }
                    } finally { conn.disconnect() }
                }
                val next = Rules.checked(body)
                val file = cache.startWrite()
                try {
                    file.write(body.toByteArray())
                    cache.finishWrite(file)
                    rules = next
                } catch (e: Exception) { cache.failWrite(file); throw e }
            } catch (_: Exception) { android.util.Log.w("Parallax","Keeping previous filter list") }
        }
    }
}
