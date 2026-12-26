package com.lochana.reelsaver.core

import java.net.URI

object Links {
    private val urlInText = Regex("""(?:https?://)?(?:[\w-]+\.)*(?:facebook\.com|fb\.watch|fb\.com|tiktok\.com|youtube\.com|youtu\.be)/[^\s"'<>]+""", RegexOption.IGNORE_CASE)
    private val idPatterns = listOf(
        Regex("""/reels?/(\d{6,})"""),
        Regex("""/videos/(?:[^/?#]+/)?(\d{6,})"""),
        Regex("""/video/(\d{6,})"""),
        Regex("""[?&]v=(\d{6,})"""),
        Regex("""[?&]video_id=(\d{6,})"""),
    )

    /** Finds the supported link inside whatever the user pasted or another app shared. */
    fun find(text: String): String? = findAll(text).firstOrNull()

    fun findAll(text: String): List<String> = urlInText.findAll(text).map { m ->
        "https://" + m.value.trimEnd('.', ',', ')', '!').replaceFirst(Regex("^https?://", RegexOption.IGNORE_CASE), "")
    }.filter(::isSupported).distinctBy(::key).toList()

    /** The same for every link to one video, as far as the link itself tells. */
    fun key(link: String): String = youTubeId(link) ?: videoId(link)
        // In story.php?story_fbid=… the query names the video; in short links it is only tracking.
        ?: (if (".php" in link || "fbid=" in link) link else link.substringBefore('?')).substringBefore('#').trimEnd('/').substringAfter("://")

    fun videoId(url: String): String? = idPatterns.firstNotNullOfOrNull { it.find(url)?.groupValues?.get(1) }

    fun isFacebook(url: String) = hostIs(url, "facebook.com", "fb.watch", "fb.com")
    fun isTikTok(url: String) = hostIs(url, "tiktok.com")
    fun isSupported(url: String) = isFacebook(url) || isTikTok(url) || isYouTube(url)
    fun isYouTube(url: String) = hostIs(url, "youtube.com", "youtu.be")

    private val youTubePatterns = listOf(
        Regex("""youtu\.be/([\w-]{11})(?![\w-])""", RegexOption.IGNORE_CASE),
        Regex("""/(?:shorts|live|embed|v)/([\w-]{11})(?![\w-])"""),
        Regex("""[?&]v=([\w-]{11})(?![\w-])"""),
    )
    fun youTubeId(url: String): String? =
        if (isYouTube(url)) youTubePatterns.firstNotNullOfOrNull { it.find(url)?.groupValues?.get(1) } else null

    fun isMedia(url: String) = hostIs(
        url, "fbcdn.net", "facebook.com",
        "tiktok.com", "tiktokcdn.com", "tiktokcdn-us.com", "tiktokcdn-eu.com", "tiktokv.com", "tiktokv.us", "tiktokv.eu",
        "googlevideo.com", "ytimg.com",
    )

    private fun hostIs(url: String, vararg domains: String): Boolean {
        if (!url.startsWith("https://", ignoreCase = true)) return false
        // Query strings from Facebook are not always valid URIs, so only the authority is parsed.
        val authority = url.substring(8).takeWhile { it != '/' && it != '?' && it != '#' }
        val host = runCatching { URI("https://$authority").host }.getOrNull()?.lowercase() ?: return false
        return domains.any { host == it || host.endsWith(".$it") }
    }
}
