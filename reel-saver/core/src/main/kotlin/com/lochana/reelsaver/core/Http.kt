package com.lochana.reelsaver.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class Page(val url: String, val html: String, val cookies: String = "")

object Http {
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private const val MAX_PAGE = 30 * 1024 * 1024

    /** Status codes worth trying again; anything else (403 expired link, 404) will not improve. */
    private class PermanentHttpError(code: Int) : IOException("Server answered HTTP $code")

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", UA)
        return c
    }

    /** Follows redirects by hand so that a link can never lead outside the supported sites. */
    fun page(start: String): Page = page(start, LinkedHashMap())

    /** [cookies] are sent to TikTok only, and gain whatever it sets. */
    fun page(start: String, cookies: MutableMap<String, String>): Page {
        var url = start
        repeat(8) {
            if (!Links.isSupported(url)) throw ReelException(Failure.BAD_LINK, "Not a supported link")
            val c = open(url)
            try {
                c.instanceFollowRedirects = false
                c.setRequestProperty("Accept", "text/html,application/xhtml+xml")
                c.setRequestProperty("Accept-Language", "en-US,en")
                c.setRequestProperty("Sec-Fetch-Mode", "navigate")
                c.setRequestProperty("Sec-Fetch-Site", "none")
                c.setRequestProperty("Sec-Fetch-Dest", "document")
                val tikTok = Links.isTikTok(url)
                if (tikTok && cookies.isNotEmpty()) c.setRequestProperty("Cookie", cookies.header())
                val code = c.responseCode
                if (tikTok) c.headerFields.filterKeys { it.equals("Set-Cookie", ignoreCase = true) }.values.flatten().forEach {
                    val pair = it.substringBefore(';')
                    if ('=' in pair) cookies[pair.substringBefore('=').trim()] = pair.substringAfter('=').trim()
                }
                if (code in 300..399) {
                    val next = c.getHeaderField("Location") ?: throw IOException("Redirect without a target")
                    url = URL(URL(url), next).toString().replaceFirst("http://", "https://")
                    return@repeat
                }
                if (code == 404) throw ReelException(Failure.NOT_FOUND, "Page not found")
                if (code != 200) throw IOException("The site answered HTTP $code")
                val out = ByteArrayOutputStream(2 * 1024 * 1024)
                c.inputStream.use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (out.size() < MAX_PAGE) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
                return Page(url, out.toString("UTF-8"), cookies.header())
            } finally {
                c.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }

    private fun Map<String, String>.header() = entries.joinToString("; ") { "${it.key}=${it.value}" }

    /** First [length] bytes of a file plus its total size (-1 if unknown). */
    fun head(url: String, length: Int, headers: Map<String, String> = emptyMap()): Pair<ByteArray, Long> {
        val c = openMedia(url, headers)
        try {
            c.setRequestProperty("Range", "bytes=0-${length - 1}")
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            val total = c.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: -1
            val out = ByteArrayOutputStream(length)
            val buf = ByteArray(16 * 1024)
            c.inputStream.use { input ->
                while (out.size() < length) {
                    val n = input.read(buf, 0, minOf(buf.size, length - out.size()))
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
            }
            return out.toByteArray() to total
        } finally {
            c.disconnect()
        }
    }

    private const val CONNECTIONS = 6
    private const val MIN_PIECE = 512 * 1024L
    /** YouTube slows down requests for more than about 10 MB. */
    private const val MAX_PIECE = 8 * 1024 * 1024L

    /**
     * Downloads all [files] together, each split into pieces over several connections, because these
     * servers limit the speed of a single one. [onBytes] gets each chunk's size and may throw to cancel.
     */
    fun download(
        files: List<Pair<String, File>>, headers: Map<String, String> = emptyMap(), connections: Int = CONNECTIONS, onBytes: (Int) -> Unit,
    ) {
        val lock = Any()
        val stop = AtomicBoolean(false)
        val report = { n: Int ->
            if (stop.get()) throw IOException("Stopped")
            synchronized(lock) { onBytes(n) }
        }
        val pool = Executors.newFixedThreadPool(connections)
        try {
            val sizes = files.map { (url, _) -> pool.submit(Callable { runCatching { head(url, 1, headers).second }.getOrDefault(-1L) }) }
                .map { it.get() }
            val work = ExecutorCompletionService<Unit>(pool)
            var tasks = 0
            files.forEachIndexed { i, (url, dest) ->
                val total = sizes[i]
                RandomAccessFile(dest, "rw").use { it.setLength(maxOf(total, 0)) }
                val pieces = if (total <= 0) 1 else maxOf((total / MIN_PIECE).coerceIn(1, connections.toLong()), (total + MAX_PIECE - 1) / MAX_PIECE)
                for (p in 0 until pieces) {
                    val from = if (total <= 0) 0 else total * p / pieces
                    val to = if (total <= 0) -1 else total * (p + 1) / pieces
                    work.submit { piece(url, dest, headers, from, to, report) }
                    tasks++
                }
            }
            repeat(tasks) { work.take().get() }
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } finally {
            stop.set(true)
            pool.shutdownNow()
            pool.awaitTermination(35, TimeUnit.SECONDS)
        }
    }

    /** Fetches bytes [from] until [to], or the whole file if [to] is -1, resuming after dropped connections. */
    private fun piece(url: String, dest: File, headers: Map<String, String>, from: Long, to: Long, onBytes: (Int) -> Unit) {
        RandomAccessFile(dest, "rw").use { file ->
            var at = from
            var failures = 0
            while (to < 0 || at < to) {
                val before = at
                val c = openMedia(url, headers)
                try {
                    if (to >= 0) c.setRequestProperty("Range", "bytes=$at-${to - 1}")
                    val code = c.responseCode
                    if (code in 400..499 && code != 408 && code != 429) throw PermanentHttpError(code)
                    if (code != if (to >= 0) 206 else 200) throw IOException("Server answered HTTP $code")
                    val length = c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1
                    file.seek(at)
                    c.inputStream.use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (to < 0 || at < to) {
                            val n = input.read(buf, 0, if (to < 0) buf.size else minOf(buf.size.toLong(), to - at).toInt())
                            if (n < 0) break
                            file.write(buf, 0, n)
                            at += n
                            onBytes(n)
                        }
                    }
                    if (to < 0) {
                        if (length < 0 || at >= length) return
                        throw IOException("Connection closed early")
                    }
                    if (at < to) throw IOException("Connection closed early")
                } catch (e: PermanentHttpError) {
                    throw e
                } catch (e: IOException) {
                    if (Thread.currentThread().isInterrupted) throw e
                    if (to < 0) { // Without ranges there is nothing to resume from.
                        onBytes(-at.toInt())
                        at = 0
                    } else if (at > before) failures = 0
                    if (++failures >= 4) throw e
                    Thread.sleep(1000L * failures)
                } finally {
                    c.disconnect()
                }
            }
        }
    }

    private fun openMedia(url: String, headers: Map<String, String>): HttpURLConnection {
        if (!Links.isMedia(url)) throw IOException("Unexpected media address")
        return open(url).apply {
            setRequestProperty("Accept-Encoding", "identity")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
    }
}
