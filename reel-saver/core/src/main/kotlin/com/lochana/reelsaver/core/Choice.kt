package com.lochana.reelsaver.core

/** What the user wants from a video, in a form that can be stored and applied later. */
object Choice {
    const val BEST = "best"
    const val SMALL = "small"
    const val SOUND = "sound"
    const val PHOTOS = "photos"

    fun exactly(v: VideoOption?) = if (v == null) SOUND else "${v.label}/${v.codec}"

    /** Null means "sound only". */
    fun pick(reel: Reel, want: String, canPlay: (VideoOption) -> Boolean): VideoOption? {
        // H.264 plays smoothly and shares everywhere; go beyond it only if it comes in a poor size.
        val best = reel.videos.firstOrNull { it.codec == Codec.H264 && it.quality >= 720 }
            ?: reel.videos.firstOrNull(canPlay) ?: reel.videos.first()
        return when (want) {
            BEST -> best
            SMALL -> reel.videos.filter { canPlay(it) && it.quality >= 360 }
                .minWithOrNull(compareBy({ it.quality }, { it.codec != Codec.H264 })) ?: best
            SOUND -> if (reel.audio != null) null else throw ReelException(Failure.SILENT, "No sound")
            else -> reel.videos.firstOrNull { exactly(it) == want } ?: best
        }
    }
}
