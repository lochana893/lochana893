package com.lochana.reelsaver.core

import org.json.JSONObject

/** Turns yt-dlp's description of a YouTube video into the choices this app offers. */
object YouTubeInfo {

    fun parse(json: String): Reel {
        val info = JSONObject(json)
        if (info.optString("live_status") in setOf("is_live", "is_upcoming")) throw ReelException(Failure.LIVE, "Live stream")
        val seconds = info.optDouble("duration", 0.0).let { if (it.isNaN()) 0.0 else it }
        val list = info.optJSONArray("formats")
        val formats = (0 until (list?.length() ?: 0)).mapNotNull { list!!.optJSONObject(it) }
            .filter { it.optString("protocol") == "https" && !it.optBoolean("has_drm") && Links.isMedia(it.optString("url")) }

        // Prefer stereo, since surround sound trips up many phone and chat apps, then the original
        // language over automatic dubs, then the highest bitrate.
        val sound = formats
            .filter { it.none("vcodec") && it.optString("acodec").startsWith("mp4a") && !it.optString("format_id").contains("drc") }
            .maxWithOrNull(compareBy({ it.optInt("audio_channels", 2) <= 2 }, { it.optInt("language_preference", -1) }, { it.rate("abr") }))

        val streams = formats.filter {
            it.optString("ext") == "mp4" && !it.none("vcodec") && it.none("acodec") &&
                it.optString("dynamic_range", "SDR") == "SDR"
        }.map { it.option(seconds, separateAudio = true) }.filter { it.codec != Codec.OTHER }

        val videos = if (sound != null && streams.isNotEmpty()) Ranking.pickBest(streams)
        else Ranking.pickBest(formats.filter { it.optString("ext") == "mp4" && !it.none("vcodec") && !it.none("acodec") }
            .map { it.option(seconds, separateAudio = false) })
        if (videos.isEmpty()) throw ReelException(Failure.BLOCKED, "YouTube offered no usable video")

        // Newer codecs are only worth listing for sizes that H.264 does not reach.
        val h264 = videos.filter { it.codec == Codec.H264 }.map { it.quality }.toSet()
        val best = videos.filter { it.codec == Codec.H264 || it.quality !in h264 }.sortedWith(Ranking.bestFirst)
        return Reel(
            id = info.optString("id"),
            title = info.optString("title").ifEmpty { "YouTube video" },
            thumbnailUrl = info.optString("thumbnail").takeIf(Links::isMedia),
            durationSec = seconds,
            videos = best,
            audio = sound?.let { AudioTrack(it.getString("url"), it.rate("abr"), it.optInt("asr"), sizeBytes = it.bytes(seconds)) },
            // The addresses are tied to the client that asked for them.
            headers = formats.firstNotNullOfOrNull { it.optJSONObject("http_headers")?.optString("User-Agent")?.ifEmpty { null } }
                ?.let { mapOf("User-Agent" to it) } ?: emptyMap(),
        )
    }

    /** The same for TikTok, whose files always contain their sound. */
    fun parseTikTok(json: String): Reel {
        val info = JSONObject(json)
        val seconds = info.optDouble("duration", 0.0).let { if (it.isNaN()) 0.0 else it }
        val list = info.optJSONArray("formats")
        val formats = (0 until (list?.length() ?: 0)).mapNotNull { list!!.optJSONObject(it) }.filter {
            it.optString("protocol") == "https" && Links.isMedia(it.optString("url")) && !it.none("vcodec") && !it.none("acodec") &&
                // The file behind TikTok's own save button carries the watermark.
                !it.optString("format_id").startsWith("download") && !it.optString("format_note").contains("watermark", ignoreCase = true)
        }
        val videos = Ranking.pickBest(formats.map { it.option(seconds, separateAudio = false) }.filter { it.codec != Codec.OTHER })
            .sortedWith(Ranking.bestFirst)
        val best = videos.firstOrNull() ?: throw ReelException(Failure.BLOCKED, "TikTok offered no usable video")
        val chosen = formats.first { it.optString("url") == best.url }
        return Reel(
            id = info.optString("id"),
            title = info.optString("title").replace(Regex("""\s+"""), " ").trim().ifEmpty { "TikTok video" },
            thumbnailUrl = info.optString("thumbnail").takeIf(Links::isMedia),
            durationSec = seconds,
            videos = videos,
            audio = AudioTrack(best.url, 0, 0, insideVideo = true, sizeBytes = best.sizeBytes),
            headers = buildMap {
                put("Referer", "https://www.tiktok.com/")
                chosen.optJSONObject("http_headers")?.optString("User-Agent")?.ifEmpty { null }?.let { put("User-Agent", it) }
                cookies(chosen.optString("cookies")).ifEmpty { null }?.let { put("Cookie", it) }
            },
        )
    }

    /** Finds the post in the web pages that yt-dlp printed, each as one line of Base64. */
    fun parseTikTokPages(output: String, url: String): Reel = output.lineSequence().map { it.trim() }.filter { it.length > 1000 }
        .mapNotNull { line -> runCatching { String(kotlin.io.encoding.Base64.Default.decode(line)) }.getOrNull() }
        .firstNotNullOfOrNull { TikTokExtractor.parse(Page(url, it)) }
        ?: throw ReelException(Failure.BLOCKED, "TikTok sent no post")

    private val cookieDetails = setOf("domain", "path", "secure", "expires", "version", "port", "httponly", "max-age", "samesite", "discard", "comment")

    /** Keeps the names and values from "a=1; Domain=.x; Path=/; Secure; b=2; Domain=.x". */
    internal fun cookies(text: String) = text.split("; ")
        .filter { '=' in it && it.substringBefore('=').lowercase() !in cookieDetails }
        // yt-dlp puts quotes around some values; TikTok refuses them that way.
        .joinToString("; ") { it.substringBefore('=') + "=" + it.substringAfter('=').removeSurrounding("\"") }

    /** Sorts out yt-dlp's error text. */
    fun failure(error: String): Failure = when {
        has(error, "not a bot", "HTTP Error 429", "rate-limited") -> Failure.BLOCKED
        has(error, "confirm your age", "age-restricted", "inappropriate for some users", "comfortable for some audiences") -> Failure.AGE
        has(error, "Private video", "members-only", "join this channel", "requires payment", "Sign in", "requiring login", "log in", "private") -> Failure.NOT_PUBLIC
        has(error, "live event", "Premieres in") -> Failure.LIVE
        has(error, "Unable to download webpage", "Failed to resolve", "timed out", "Connection refused", "Network is unreachable") -> Failure.NETWORK
        has(error, "Video unavailable", "has been removed", "not available", "does not exist") -> Failure.NOT_FOUND
        else -> Failure.BLOCKED
    }

    private fun has(text: String, vararg parts: String) = parts.any { text.contains(it, ignoreCase = true) }
    private fun JSONObject.none(key: String) = optString(key, "none").let { it == "none" || it == "null" || it.isEmpty() }
    private fun JSONObject.rate(key: String) = optDouble(key, 0.0).let { if (it.isNaN()) 0 else (it * 1000).toInt() }
    private fun JSONObject.bytes(seconds: Double): Long {
        val exact = optLong("filesize", 0).takeIf { it > 0 } ?: optLong("filesize_approx", 0)
        return if (exact > 0) exact else (rate("tbr") * seconds / 8).toLong()
    }

    private fun JSONObject.option(seconds: Double, separateAudio: Boolean) = VideoOption(
        getString("url"), optInt("width"), optInt("height"), Codec.of(optString("vcodec")),
        rate("tbr"), bytes(seconds), separateAudio,
        // Wide films are 1920x800 yet called 1080p, so trust YouTube's own name.
        namedQuality = Regex("""^(\d+)p""").find(optString("format_note"))?.groupValues?.get(1)?.toInt() ?: 0,
    )
}
