package com.lochana.reelsaver

import android.media.MediaCodecList
import com.lochana.reelsaver.core.Codec
import com.lochana.reelsaver.core.Failure
import com.lochana.reelsaver.core.ReelException
import com.lochana.reelsaver.core.VideoOption

object Playback {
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
}

fun explain(e: Exception): String = when ((e as? ReelException)?.failure) {
    Failure.BAD_LINK -> "That doesn't look like a Facebook, TikTok or YouTube video link."
    Failure.NOT_FOUND -> "This video was not found. It may have been deleted."
    Failure.NOT_PUBLIC -> "No public video found at this link. Private and friends-only videos can't be downloaded."
    Failure.PHOTOS -> "This is a photo post. Only videos can be downloaded."
    Failure.BLOCKED -> "The site didn't send the video. Wait a few minutes and try again.\nDetails: ${e.message.orEmpty().replace(Regex("""\s+"""), " ").take(160)}"
    Failure.LIVE -> "Live videos can't be downloaded. Try again after the stream has ended."
    Failure.AGE -> "This video is restricted and only shown to signed-in people, so it can't be downloaded."
    Failure.SILENT -> "This video has no sound to save."
    Failure.STORAGE -> "Not enough free space. Free up about 200 MB and try again."
    Failure.NETWORK -> "Couldn't load the video. Check your internet connection and try again."
    null -> "Download failed. Check your connection and free space, then try again."
}
