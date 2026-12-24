package com.lochana.reelsaver.core

enum class Codec(val label: String) {
    H264("H.264"), HEVC("H.265"), VP9("VP9"), AV1("AV1"), OTHER("Other");

    companion object {
        fun of(codecs: String): Codec = when (codecs.substringBefore('.').lowercase()) {
            "avc1", "avc3" -> H264
            "hvc1", "hev1" -> HEVC
            "vp09", "vp9" -> VP9
            "av01" -> AV1
            else -> OTHER
        }
    }
}

data class AudioTrack(val url: String, val bitrate: Int, val sampleRate: Int)

/** One downloadable quality. [separateAudio] is false when the file already contains its sound. */
data class VideoOption(
    val url: String,
    val width: Int,
    val height: Int,
    val codec: Codec,
    val bitrate: Int,
    val sizeBytes: Long,
    val separateAudio: Boolean,
    val fallbackLabel: String = "Video",
) {
    /** Short side, which is what people mean by "720p" for portrait and landscape alike. */
    val quality: Int get() = minOf(width, height)
    val label: String get() = if (quality > 0) "${quality}p" else fallbackLabel
}

data class Reel(
    val id: String,
    val title: String,
    val thumbnailUrl: String?,
    val durationSec: Double,
    /** Best first. */
    val videos: List<VideoOption>,
    /** Highest-bitrate audio Facebook offers, or null if there is no separate audio stream. */
    val audio: AudioTrack?,
) {
    fun audioSize(): Long = ((audio?.bitrate ?: 0) * durationSec / 8).toLong()
    fun totalSize(v: VideoOption): Long = v.sizeBytes + if (v.separateAudio) audioSize() else 0
}

enum class Failure { BAD_LINK, NOT_PUBLIC, NOT_FOUND, NETWORK }

class ReelException(val failure: Failure, message: String, cause: Throwable? = null) : Exception(message, cause)
