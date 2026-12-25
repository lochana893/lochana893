package com.lochana.reelsaver

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodecList
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lochana.reelsaver.core.Codec
import com.lochana.reelsaver.core.Failure
import com.lochana.reelsaver.core.Http
import com.lochana.reelsaver.core.Links
import com.lochana.reelsaver.core.Reel
import com.lochana.reelsaver.core.ReelException
import com.lochana.reelsaver.core.ReelExtractor
import com.lochana.reelsaver.core.VideoOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

data class UiState(
    val link: String = "",
    val loading: Boolean = false,
    val error: String? = null,
    val reel: Reel? = null,
    val thumbnail: Bitmap? = null,
    /** Null means "sound only". */
    val selected: VideoOption? = null,
)

class MainViewModel(private val app: Application) : AndroidViewModel(app) {
    val ui = MutableStateFlow(UiState())
    private var job: Job? = null

    private val playable: Set<Codec> by lazy {
        val types = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { !it.isEncoder }.flatMap { it.supportedTypes.toList() }.map { it.lowercase() }.toSet()
        buildSet {
            add(Codec.H264)
            if ("video/hevc" in types) add(Codec.HEVC)
            if ("video/x-vnd.on2.vp9" in types) add(Codec.VP9)
            if ("video/av01" in types) add(Codec.AV1)
        }
    }

    fun canPlay(v: VideoOption) = v.codec in playable

    fun setLink(text: String) = ui.update { it.copy(link = text, error = null) }
    fun select(v: VideoOption?) {
        DownloadService.clear() // Brings the Download button back after a finished download.
        ui.update { it.copy(selected = v) }
    }

    fun open(text: String) {
        val link = Links.find(text)
        if (link == null) {
            ui.update { it.copy(link = text.trim().take(500), error = "That doesn't look like a Facebook, TikTok or YouTube video link.") }
            return
        }
        job?.cancel()
        DownloadService.clear()
        ui.value = UiState(link = link, loading = true)
        job = viewModelScope.launch {
            try {
                val reel = runInterruptible(Dispatchers.IO) {
                    if (Links.isYouTube(link)) YouTube.load(app, link) else ReelExtractor.load(link)
                }
                // H.264 plays smoothly and shares everywhere; go beyond it only if it comes in a poor size.
                val best = reel.videos.firstOrNull { it.codec == Codec.H264 && it.quality >= 720 }
                    ?: reel.videos.firstOrNull(::canPlay) ?: reel.videos.first()
                ui.value = UiState(link = link, reel = reel, selected = best)
                val picture = withContext(Dispatchers.IO) {
                    reel.thumbnailUrl?.let { url ->
                        runCatching { Http.head(url, 3 * 1024 * 1024, reel.headers).first.let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
                    }
                }
                ui.update { if (it.reel === reel) it.copy(thumbnail = picture) else it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ui.value = UiState(link = link, error = message(e))
            }
        }
    }

    private fun message(e: Exception) = when ((e as? ReelException)?.failure) {
        Failure.BAD_LINK -> "That doesn't look like a Facebook, TikTok or YouTube video link."
        Failure.NOT_FOUND -> "This video was not found. It may have been deleted."
        Failure.NOT_PUBLIC -> "No public video found at this link. Private and friends-only videos can't be downloaded."
        Failure.PHOTOS -> "This is a photo post. Only videos can be downloaded."
        Failure.BLOCKED -> "The site didn't send the video. Wait a few minutes and try again."
        Failure.LIVE -> "Live videos can't be downloaded. Try again after the stream has ended."
        Failure.AGE -> "This video is age-restricted and needs a sign-in, so it can't be downloaded."
        Failure.STORAGE -> "Not enough free space. Free up about 200 MB and try again."
        Failure.NETWORK -> "Couldn't load the video. Check your internet connection and try again."
        null -> "Something went wrong. Please try again."
    }
}
