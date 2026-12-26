package com.lochana.reelsaver

import android.content.Context
import com.lochana.reelsaver.core.Failure
import com.lochana.reelsaver.core.Http
import com.lochana.reelsaver.core.Links
import com.lochana.reelsaver.core.Reel
import com.lochana.reelsaver.core.ReelException
import com.lochana.reelsaver.core.TikTokExtractor
import com.lochana.reelsaver.core.YouTubeInfo
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONException

/** Looks up videos with yt-dlp, which keeps up with the sites' frequent changes. */
object YtDlp {
    private const val DAY = 24 * 60 * 60 * 1000L

    @Synchronized
    fun load(context: Context, link: String): Reel {
        // Only the id is passed on, so a pasted link can't pull in playlists or extra options.
        val id = if (Links.isTikTok(link)) null
        else Links.youTubeId(link) ?: throw ReelException(Failure.BAD_LINK, "No video in this link")
        val look = { if (id == null) lookTikTok(link) else look(id) }
        try {
            YoutubeDL.init(context)
        } catch (e: YoutubeDLException) {
            throw ReelException(Failure.STORAGE, "Could not unpack the video tools", e)
        }
        return try {
            look().also { if (updateAge(context) > 7 * DAY) update(context) }
        } catch (e: ReelException) {
            // Most sudden failures mean YouTube changed something and a newer yt-dlp already copes.
            val mayBeOutdated = e.failure == Failure.BLOCKED || e.failure == Failure.NOT_FOUND
            if (!mayBeOutdated || updateAge(context) < DAY / 4 || !update(context)) throw e
            look()
        }
    }

    /**
     * YouTube's usual player makes yt-dlp run heavy JavaScript, which is slow on a phone. This client
     * needs none and offers the same streams, so the slow way is only the fallback.
     */
    private const val QUICK = "youtube:player_client=visionos;skip=hls,dash,translated_subs"

    private fun look(id: String): Reel = try {
        look(id, QUICK)
    } catch (e: ReelException) {
        if (e.failure != Failure.BLOCKED && e.failure != Failure.NOT_FOUND) throw e
        look(id, "youtube:skip=hls,dash,translated_subs")
    }

    private fun look(id: String, extractorArgs: String) =
        run("https://www.youtube.com/watch?v=$id", YouTubeInfo::parse) { addOption("--extractor-args", extractorArgs) }

    private fun lookTikTok(link: String): Reel {
        // yt-dlp does not know photo posts, but it does get their page.
        val url = Http.page(link).url
        if (TikTokExtractor.asVideo(url) == url) return run(url, YouTubeInfo::parseTikTok) {}
        val video = TikTokExtractor.asVideo(url).substringBefore('?')
        val out = execute(YoutubeDLRequest(video).addOption("--simulate").addOption("--dump-pages").addOption("--ignore-no-formats-error"))
        return YouTubeInfo.parseTikTokPages(out, video)
    }

    private fun execute(request: YoutubeDLRequest): String = try {
        YoutubeDL.execute(request.addOption("--no-playlist").addOption("--no-warnings").addOption("--socket-timeout", "20")).out
    } catch (e: YoutubeDLException) {
        val text = e.message.orEmpty()
        throw ReelException(YouTubeInfo.failure(text), text.take(300), e)
    }

    private fun run(url: String, parse: (String) -> Reel, options: YoutubeDLRequest.() -> Unit): Reel {
        val out = execute(YoutubeDLRequest(url).addOption("--dump-json").apply(options))
        val json = out.lineSequence().firstOrNull { it.startsWith("{") }
            ?: throw ReelException(Failure.BLOCKED, "The site sent no data")
        return try {
            parse(json)
        } catch (e: JSONException) {
            throw ReelException(Failure.BLOCKED, "The site sent unexpected data", e)
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences("youtube", Context.MODE_PRIVATE)
    private fun updateAge(context: Context) = System.currentTimeMillis() - prefs(context).getLong("checked", 0)

    /** True when a newer version was installed. */
    private fun update(context: Context): Boolean = try {
        val done = YoutubeDL.updateYoutubeDL(context) == YoutubeDL.UpdateStatus.DONE
        prefs(context).edit().putLong("checked", System.currentTimeMillis()).apply()
        done
    } catch (e: YoutubeDLException) {
        false
    }
}
