package com.lochana.reelsaver.core

import org.json.JSONObject
import org.w3c.dom.Element
import java.io.IOException
import java.nio.ByteBuffer
import javax.xml.parsers.DocumentBuilderFactory

object ReelExtractor {

    fun load(sharedText: String): Reel {
        val link = Links.find(sharedText)
            ?: throw ReelException(Failure.BAD_LINK, "No Facebook or TikTok link found")
        try {
            if (Links.isTikTok(link)) return TikTokExtractor.load(link)
            val photo = FacebookPosts.photoId(link)
            val first = Http.page(link)
            (read(first) ?: if (FacebookPosts.isPost(first.url)) readPost(first.url) else null)?.let { return FacebookPosts.only(it, photo) }

            // Some links open a login or feed page, while the plain reel address still works.
            val id = Links.videoId(java.net.URLDecoder.decode(first.url.replace("+", "%2B"), "UTF-8")) ?: Links.videoId(link)
            if (id != null) {
                for (url in listOf("https://www.facebook.com/reel/$id/", "https://www.facebook.com/watch/?v=$id")) {
                    if (url != first.url) parse(Http.page(url))?.let { return probe(it) }
                }
            } else {
                val url = FacebookPosts.openAddress(first.url)
                if (url != null && url != first.url) {
                    readPost(url)?.let { return FacebookPosts.only(it, photo ?: FacebookPosts.photoId(java.net.URLDecoder.decode(first.url.replace("+", "%2B"), "UTF-8"))) }
                    // The embed page has just shown that the post is public.
                    throw ReelException(Failure.BLOCKED, "Facebook sent an empty page")
                }
            }
            throw ReelException(Failure.NOT_PUBLIC, "Nothing public on this page")
        } catch (e: IOException) {
            throw ReelException(Failure.NETWORK, e.message ?: "Network error", e)
        }
    }

    /** Facebook answers about every second request for a post with an empty page. */
    private fun readPost(url: String): Reel? {
        repeat(5) { attempt ->
            if (attempt > 0) Thread.sleep(400L * attempt)
            read(Http.page(url))?.let { return it }
        }
        return null
    }

    private fun read(page: Page): Reel? {
        if (Links.videoId(page.url) == null) FacebookPosts.load(page, postTitle(page.html))?.let { return it }
        return parse(page)?.let(::probe)
    }

    /** Returns null when the page holds no video that can be tied to the requested link. */
    fun parse(page: Page): Reel? {
        val html = page.html
        val wanted = Links.videoId(page.url) ?: meta(html, "og:url")?.let(Links::videoId) ?: FacebookPosts.post(page)?.video
        val found = deliveries(html)
        // A reel page also carries the next reels in the feed; never hand back one of those.
        val d = when {
            wanted != null -> found.firstOrNull { it.optString("id") == wanted }
                ?: found.singleOrNull()?.takeIf { it.optString("id").isEmpty() }
            else -> found.distinctBy { it.optString("id") }.singleOrNull()
        } ?: return null

        val manifest = d.text("dash_manifest_xml_string")?.let(::parseDash) ?: Manifest(0.0, emptyList(), null)
        val videos = Ranking.pickBest(manifest.videos).toMutableList()
        if (videos.none { it.codec == Codec.H264 }) {
            // Ready-made files are always H.264, which plays and shares everywhere.
            d.text("browser_native_hd_url")?.let { videos += readyMade(it, "HD") }
            d.text("browser_native_sd_url")?.let { videos += readyMade(it, "SD") }
        }
        if (videos.isEmpty()) return null
        return Reel(
            id = d.optString("id").ifEmpty { wanted ?: "reel" },
            title = title(html),
            thumbnailUrl = meta(html, "og:image")?.takeIf(Links::isMedia),
            durationSec = manifest.durationSec,
            videos = videos.sortedWith(Ranking.bestFirst),
            audio = manifest.audio,
        )
    }

    private fun readyMade(url: String, label: String) =
        VideoOption(url, 0, 0, Codec.H264, 0, 0, separateAudio = false, fallbackLabel = label)

    /** Reads the real picture size and file size of ready-made files, which the page does not state. */
    private fun probe(reel: Reel): Reel {
        val probed = reel.videos.map { v ->
            if (v.quality > 0) return@map v
            val (bytes, total) = runCatching { Http.head(v.url, 64 * 1024) }.getOrNull() ?: return@map v
            val (w, h) = pictureSize(bytes) ?: (0 to 0)
            v.copy(width = w, height = h, sizeBytes = maxOf(total, 0))
        }
        return reel.copy(videos = probed.sortedWith(Ranking.bestFirst))
    }

    internal fun pictureSize(bytes: ByteArray): Pair<Int, Int>? {
        var from = 0
        while (true) {
            val at = (from..bytes.size - 100).firstOrNull {
                bytes[it] == 't'.code.toByte() && bytes[it + 1] == 'k'.code.toByte() &&
                    bytes[it + 2] == 'h'.code.toByte() && bytes[it + 3] == 'd'.code.toByte()
            } ?: return null
            val size = if (bytes[at + 4].toInt() == 1) 104 else 92
            if (at - 4 + size > bytes.size) return null
            val b = ByteBuffer.wrap(bytes)
            val w = b.getInt(at - 4 + size - 8) ushr 16
            val h = b.getInt(at - 4 + size - 4) ushr 16
            if (w > 0 && h > 0) return w to h
            from = at + 4
        }
    }

    private val deliveryKeys = listOf("\"browser_native_hd_url\":", "\"browser_native_sd_url\":", "\"dash_manifest_xml_string\":")

    /** Every JSON object in the page that directly holds video addresses. */
    private fun deliveries(html: String): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        // No regular expressions here: Android copies the whole page, often 8 MB, for each match.
        val next = deliveryKeys.map { html.indexOf(it) }.toMutableList()
        while (true) {
            val at = next.filter { it >= 0 }.minOrNull() ?: break
            val open = html.lastIndexOf('{', at)
            val end = if (open < 0) at + 1 else objectEnd(html, open)
            if (end < 0) break
            for (i in next.indices) if (next[i] in 0 until end) next[i] = html.indexOf(deliveryKeys[i], end)
            if (open < 0) continue
            runCatching { JSONObject(html.substring(open, end)) }.getOrNull()?.let(out::add)
        }
        return out
    }

    private fun objectEnd(s: String, open: Int): Int {
        var depth = 0
        var inString = false
        var i = open
        while (i < s.length) {
            val c = s[i]
            if (inString) {
                if (c == '\\') i++ else if (c == '"') inString = false
            } else when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> if (--depth == 0) return i + 1
            }
            i++
        }
        return -1
    }

    internal class Manifest(val durationSec: Double, val videos: List<VideoOption>, val audio: AudioTrack?)

    internal fun parseDash(xml: String): Manifest? {
        if ("<!DOCTYPE" in xml || "<!ENTITY" in xml) return null
        val root = runCatching {
            DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream()).documentElement
        }.getOrNull() ?: return null
        val seconds = isoDuration(root.getAttribute("mediaPresentationDuration"))
        val videos = ArrayList<VideoOption>()
        val audios = ArrayList<AudioTrack>()
        val nodes = root.getElementsByTagName("Representation")
        for (i in 0 until nodes.length) {
            val r = nodes.item(i) as Element
            val url = r.getElementsByTagName("BaseURL").item(0)?.textContent?.trim() ?: continue
            if (!Links.isMedia(url)) continue
            val rate = r.getAttribute("bandwidth").toIntOrNull() ?: 0
            val codecs = r.getAttribute("codecs")
            when {
                r.getAttribute("mimeType") == "video/mp4" -> videos += VideoOption(
                    url,
                    r.getAttribute("width").toIntOrNull() ?: 0,
                    r.getAttribute("height").toIntOrNull() ?: 0,
                    Codec.of(codecs), rate, (rate * seconds / 8).toLong(), separateAudio = true,
                )
                r.getAttribute("mimeType") == "audio/mp4" && codecs.startsWith("mp4a") -> audios += AudioTrack(
                    url, rate, r.getAttribute("audioSamplingRate").toIntOrNull() ?: 0,
                )
            }
        }
        return Manifest(seconds, videos, audios.maxByOrNull { it.bitrate })
    }

    internal fun isoDuration(s: String): Double {
        val m = Regex("""PT(?:(\d+)H)?(?:(\d+)M)?(?:([\d.]+)S)?""").matchEntire(s) ?: return 0.0
        fun g(i: Int) = m.groupValues[i].toDoubleOrNull() ?: 0.0
        return g(1) * 3600 + g(2) * 60 + g(3)
    }

    private fun title(html: String): String {
        val raw = meta(html, "og:title") ?: meta(html, "og:description") ?: ""
        // "9.9K views · 339 reactions | Caption | Page name" -> "Caption | Page name"
        val t = raw.replace(Regex("""^[^|]*\b(?:views?|reactions?|likes?|comments?|shares?)\s*\|\s*"""), "")
        return t.replace(Regex("""\s+"""), " ").trim().ifEmpty { "Facebook reel" }
    }

    /** For posts the preview's title is only the page's name, so prefer the words of the post. */
    private fun postTitle(html: String): String =
        (meta(html, "og:description") ?: meta(html, "og:title") ?: "").replace(Regex("""\s+"""), " ").trim().ifEmpty { "Facebook photos" }

    private fun meta(html: String, property: String): String? =
        Regex("""<meta property="${Regex.escape(property)}" content="([^"]*)"""")
            .find(html.indexOf("</head>").let { if (it < 0) html else html.substring(0, it) })
            ?.groupValues?.get(1)?.let(::unescape)?.takeIf { it.isNotBlank() }

    private val entity = Regex("""&(?:#x([0-9a-fA-F]{1,6})|#(\d{1,7})|(amp|lt|gt|quot|apos));""")
    internal fun unescape(s: String) = entity.replace(s) { m ->
        val (hex, dec, name) = m.destructured
        val cp = when {
            hex.isNotEmpty() -> hex.toInt(16)
            dec.isNotEmpty() -> dec.toInt()
            else -> mapOf("amp" to '&', "lt" to '<', "gt" to '>', "quot" to '"', "apos" to '\'').getValue(name).code
        }
        if (Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else ""
    }

    private fun JSONObject.text(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }
}
