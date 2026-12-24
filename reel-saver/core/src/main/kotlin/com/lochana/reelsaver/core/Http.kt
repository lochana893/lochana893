package com.lochana.reelsaver.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

class Page(val url: String, val html: String)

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

    /** Follows redirects by hand so that a link can never lead outside Facebook. */
    fun page(start: String): Page {
        var url = start
        repeat(8) {
            if (!Links.isFacebook(url)) throw ReelException(Failure.BAD_LINK, "Not a Facebook link")
            val c = open(url)
            try {
                c.instanceFollowRedirects = false
                c.setRequestProperty("Accept", "text/html,application/xhtml+xml")
                c.setRequestProperty("Accept-Language", "en-US,en")
                c.setRequestProperty("Sec-Fetch-Mode", "navigate")
                c.setRequestProperty("Sec-Fetch-Site", "none")
                c.setRequestProperty("Sec-Fetch-Dest", "document")
                val code = c.responseCode
                if (code in 300..399) {
                    val next = c.getHeaderField("Location") ?: throw IOException("Redirect without a target")
                    url = URL(URL(url), next).toString().replaceFirst("http://", "https://")
                    return@repeat
                }
                if (code == 404) throw ReelException(Failure.NOT_FOUND, "Page not found")
                if (code != 200) throw IOException("Facebook answered HTTP $code")
                val out = ByteArrayOutputStream(2 * 1024 * 1024)
                c.inputStream.use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (out.size() < MAX_PAGE) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
                return Page(url, out.toString("UTF-8"))
            } finally {
                c.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }

    /** First [length] bytes of a file plus its total size (-1 if unknown). */
    fun head(url: String, length: Int): Pair<ByteArray, Long> {
        val c = openMedia(url)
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

    /** Downloads to [dest], resuming after dropped connections. [onBytes] gets each chunk's size and may throw to cancel. */
    fun download(url: String, dest: File, onBytes: (Int) -> Unit) {
        RandomAccessFile(dest, "rw").use { file ->
            file.setLength(0)
            var done = 0L
            var total = -1L
            var failures = 0
            while (total < 0 || done < total) {
                val before = done
                val c = openMedia(url)
                try {
                    if (done > 0) c.setRequestProperty("Range", "bytes=$done-")
                    val code = c.responseCode
                    if (code in 400..499 && code != 408 && code != 429) throw PermanentHttpError(code)
                    if (code !in 200..299) throw IOException("Server answered HTTP $code")
                    if (done > 0 && code != 206) { // The server ignored the range: start over.
                        onBytes(-done.toInt())
                        done = 0
                        file.setLength(0)
                    }
                    val length = c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1
                    if (length >= 0) total = done + length
                    file.seek(done)
                    c.inputStream.use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            file.write(buf, 0, n)
                            done += n
                            onBytes(n)
                        }
                    }
                    if (total < 0) return // No length was announced, so end of stream is the end.
                    if (done < total) throw IOException("Connection closed early")
                } catch (e: PermanentHttpError) {
                    throw e
                } catch (e: IOException) {
                    if (done > before) failures = 0
                    if (++failures >= 4) throw e
                    Thread.sleep(1000L * failures)
                } finally {
                    c.disconnect()
                }
            }
        }
    }

    private fun openMedia(url: String): HttpURLConnection {
        if (!Links.isMedia(url)) throw IOException("Unexpected media address")
        return open(url).apply { setRequestProperty("Accept-Encoding", "identity") }
    }
}
