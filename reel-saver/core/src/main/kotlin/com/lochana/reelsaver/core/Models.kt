package com.lochana.reelsaver.core

enum class Codec(val label: String) {
    H264("H.264"), HEVC("H.265"), VP9("VP9"), AV1("AV1"), OTHER("Other");

    companion object {
        fun of(codecs: String): Codec = when (codecs.substringBefore('.').lowercase()) {
            "avc1", "avc3", "h264" -> H264
            "hvc1", "hev1", "h265" -> HEVC
            "vp09", "vp9" -> VP9
            "av01" -> AV1
            else -> OTHER
        }
    }
}

/** [insideVideo] means the sound must first be taken out of a complete video file. */
data class AudioTrack(
    val url: String,
    val bitrate: Int,
    val sampleRate: Int,
    val insideVideo: Boolean = false,
    val sizeBytes: Long = 0,
)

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
    val namedQuality: Int = 0,
) {
    /** Short side, which is what people mean by "720p" for portrait and landscape alike. */
    val quality: Int get() = if (namedQuality > 0) namedQuality else minOf(width, height)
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
    /** Request headers the video server insists on. */
    val headers: Map<String, String> = emptyMap(),
    /** Addresses of the pictures; a photo post has these instead of [videos]. */
    val photos: List<String> = emptyList(),
    val photoIds: List<String> = emptyList(),
    /** How many the post has, which can be more than could be found. */
    val photoCount: Int = photos.size,
) {
    val photoLabel: String get() = when {
        photoCount > photos.size -> "${photos.size} of $photoCount photos"
        photos.size == 1 -> "1 photo"
        else -> "${photos.size} photos"
    }

    fun audioSize(): Long = audio?.let { if (it.sizeBytes > 0) it.sizeBytes else (it.bitrate * durationSec / 8).toLong() } ?: 0
    fun totalSize(v: VideoOption): Long = v.sizeBytes + if (v.separateAudio) audioSize() else 0
}

internal object Ranking {
    // Bigger picture first; at the same size prefer the codec that plays everywhere.
    val bestFirst = compareByDescending<VideoOption> { it.quality }
        .thenBy { it.codec != Codec.H264 }
        .thenByDescending { it.bitrate }

    /** Sites may list one size at many bitrates; keep the best of each size and codec. */
    fun pickBest(all: List<VideoOption>) =
        all.groupBy { it.quality to it.codec }.map { (_, same) -> same.maxBy { it.bitrate } }
}

enum class Failure { BAD_LINK, NOT_PUBLIC, NOT_FOUND, LIVE, AGE, SILENT, BLOCKED, STORAGE, NETWORK }

class ReelException(val failure: Failure, message: String, cause: Throwable? = null) : Exception(message, cause)
