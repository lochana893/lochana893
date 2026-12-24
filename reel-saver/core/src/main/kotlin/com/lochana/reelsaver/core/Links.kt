package com.lochana.reelsaver.core

import java.net.URI

object Links {
    private val urlInText = Regex("""(?:https?://)?(?:[\w-]+\.)*(?:facebook\.com|fb\.watch|fb\.com|tiktok\.com)/[^\s"'<>]+""", RegexOption.IGNORE_CASE)
    private val idPatterns = listOf(
        Regex("""/reels?/(\d{6,})"""),
        Regex("""/videos/(?:[^/?#]+/)?(\d{6,})"""),
        Regex("""/video/(\d{6,})"""),
        Regex("""[?&]v=(\d{6,})"""),
        Regex("""[?&]video_id=(\d{6,})"""),
    )

    /** Finds the Facebook or TikTok link inside whatever the user pasted or another app shared. */
    fun find(text: String): String? {
        val raw = urlInText.find(text)?.value?.trimEnd('.', ',', ')', '!') ?: return null
        val url = "https://" + raw.replaceFirst(Regex("^https?://", RegexOption.IGNORE_CASE), "")
        return url.takeIf(::isSupported)
    }

    fun videoId(url: String): String? = idPatterns.firstNotNullOfOrNull { it.find(url)?.groupValues?.get(1) }

    fun isFacebook(url: String) = hostIs(url, "facebook.com", "fb.watch", "fb.com")
    fun isTikTok(url: String) = hostIs(url, "tiktok.com")
    fun isSupported(url: String) = isFacebook(url) || isTikTok(url)
    fun isMedia(url: String) = hostIs(
        url, "fbcdn.net", "facebook.com",
        "tiktok.com", "tiktokcdn.com", "tiktokcdn-us.com", "tiktokcdn-eu.com", "tiktokv.com", "tiktokv.us", "tiktokv.eu",
    )

    private fun hostIs(url: String, vararg domains: String): Boolean {
        if (!url.startsWith("https://", ignoreCase = true)) return false
        // Query strings from Facebook are not always valid URIs, so only the authority is parsed.
        val authority = url.substring(8).takeWhile { it != '/' && it != '?' && it != '#' }
        val host = runCatching { URI("https://$authority").host }.getOrNull()?.lowercase() ?: return false
        return domains.any { host == it || host.endsWith(".$it") }
    }
}
