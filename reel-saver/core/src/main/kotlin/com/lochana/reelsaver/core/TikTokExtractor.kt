package com.lochana.reelsaver.core

import org.json.JSONObject
import java.io.IOException

/** Reads the stream that TikTok's own web player shows, which carries no watermark. */
object TikTokExtractor {

    fun load(link: String): Reel {
        var last: Reel? = null
        // TikTok now and then answers with an empty shell page; asking again usually helps.
        for (attempt in 1..2) {
            val page = Http.page(link)
            last = parse(page)
            if (last != null) break
            if (attempt < 2) Thread.sleep(700L)
        }
        return last ?: throw ReelException(Failure.BLOCKED, "TikTok did not return the video")
    }

    /** Null when the page carries no video data at all. */
    fun parse(page: Page): Reel? {
        if ("/photo/" in page.url.substringBefore('?')) throw ReelException(Failure.PHOTOS, "Photo post")
        val json = dataScript.find(page.html)?.groupValues?.get(1) ?: return null
        val detail = runCatching { JSONObject(json) }.getOrNull()
            ?.optJSONObject("__DEFAULT_SCOPE__")?.optJSONObject("webapp.video-detail") ?: return null
        when (detail.optInt("statusCode")) {
            0 -> Unit
            10204 -> throw ReelException(Failure.NOT_FOUND, "Video not available")
            else -> throw ReelException(Failure.NOT_PUBLIC, detail.optString("statusMsg"))
        }
        val item = detail.optJSONObject("itemInfo")?.optJSONObject("itemStruct") ?: return null
        if (item.has("imagePost")) throw ReelException(Failure.PHOTOS, "Photo post")
        val video = item.optJSONObject("video") ?: return null
        // TikTok keeps the streams back from visitors who are not signed in.
        if (video.length() == 0 && item.optBoolean("isContentClassified")) throw ReelException(Failure.AGE, "Restricted video")
        val seconds = video.optDouble("duration", 0.0)

        val streams = ArrayList<VideoOption>()
        val list = video.optJSONArray("bitrateInfo")
        for (i in 0 until (list?.length() ?: 0)) {
            val s = list!!.optJSONObject(i) ?: continue
            val address = s.optJSONObject("PlayAddr") ?: continue
            val urls = address.optJSONArray("UrlList") ?: continue
            val url = (0 until urls.length()).map { urls.optString(it) }.firstOrNull(Links::isMedia) ?: continue
            val codec = codec(s.optString("CodecType"))
            if (codec == Codec.OTHER) continue // TikTok's private codec plays nowhere else.
            streams += VideoOption(
                url, address.optInt("Width"), address.optInt("Height"), codec,
                s.optInt("Bitrate"), address.optString("DataSize").toLongOrNull() ?: 0, separateAudio = false,
            )
        }
        if (streams.isEmpty()) {
            val url = video.optString("playAddr").takeIf(Links::isMedia) ?: return null
            streams += VideoOption(
                url, video.optInt("width"), video.optInt("height"),
                codec(video.optString("codecType")).takeIf { it != Codec.OTHER } ?: Codec.H264,
                video.optInt("bitrate"), 0, separateAudio = false,
            )
        }
        val videos = Ranking.pickBest(streams).sortedWith(Ranking.bestFirst)
        val best = videos.first()
        val author = item.optJSONObject("author")?.optString("uniqueId").orEmpty()
        val caption = item.optString("desc").replace(Regex("""\s+"""), " ").trim()
        return Reel(
            id = item.optString("id").ifEmpty { Links.videoId(page.url) ?: "tiktok" },
            title = caption.ifEmpty { if (author.isEmpty()) "TikTok video" else "TikTok by $author" },
            thumbnailUrl = video.optString("cover").takeIf(Links::isMedia),
            durationSec = seconds,
            videos = videos,
            audio = AudioTrack(best.url, 0, 0, insideVideo = true, sizeBytes = best.sizeBytes),
            // The video server only answers visitors who come from the page.
            headers = buildMap {
                put("Referer", "https://www.tiktok.com/")
                if (page.cookies.isNotEmpty()) put("Cookie", page.cookies)
            },
        )
    }

    private val dataScript = Regex(
        """<script[^>]*\bid="__UNIVERSAL_DATA_FOR_REHYDRATION__"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL,
    )

    private fun codec(name: String): Codec = name.lowercase().let {
        when {
            it.startsWith("h264") || it.startsWith("avc") -> Codec.H264
            it.startsWith("h265") || it.startsWith("hevc") || it.startsWith("bytevc1") -> Codec.HEVC
            else -> Codec.OTHER
        }
    }
}
