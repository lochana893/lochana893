package com.lochana.reelsaver.core

import org.json.JSONObject
import java.security.MessageDigest
import kotlin.io.encoding.Base64

/**
 * TikTok shows some visitors a "Please wait" page whose script finds a number and puts it in a cookie before
 * loading the real page. This does the same sum, following yt-dlp's version of it.
 */
internal object TikTokCheck {
    private val base64 = Base64.Default.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)

    /** The cookies to send along with the next request, or null if this is no such page. */
    fun solve(html: String): Map<String, String>? = runCatching {
        val text = String(base64.decode(value(html, "cs") ?: return null))
        val question = JSONObject(text).getJSONObject("v")
        val start = base64.decode(question.getString("a"))
        val goal = base64.decode(question.getString("c"))
        val name = value(html, "wci") ?: return null
        val sha = MessageDigest.getInstance("SHA-256")
        val number = (0..1_000_000).firstOrNull { n ->
            sha.update(start)
            sha.digest(n.toString().toByteArray()).contentEquals(goal)
        } ?: return null
        // Added as text, so that everything else stays exactly as TikTok wrote it.
        val answer = text.trimEnd().removeSuffix("}") + ",\"d\":\"" + Base64.Default.encode(number.toString().toByteArray()) + "\"}"
        buildMap {
            put(name, Base64.Default.encode(answer.toByteArray()))
            val second = value(html, "rci")
            val secondValue = value(html, "rs")
            if (!second.isNullOrEmpty() && !secondValue.isNullOrEmpty()) put(second, secondValue)
        }
    }.getOrNull()

    /** The page hides its values in the class names of a few elements. */
    private fun value(html: String, id: String): String? =
        Regex("""<[^>]*\bid="$id"[^>]*>""").find(html)?.value?.let { Regex("""\bclass="([^"]*)"""").find(it)?.groupValues?.get(1) }
}
