package com.lochana.reelsaver.core

import java.io.File

object Images {
    /** File ending and type by content, since the address does not always tell the truth. */
    fun type(file: File): Pair<String, String> {
        val b = ByteArray(12)
        val n = file.inputStream().use { it.read(b) }
        val text = String(b, Charsets.ISO_8859_1)
        return when {
            n >= 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() -> "jpg" to "image/jpeg"
            text.startsWith("\u0089PNG") -> "png" to "image/png"
            text.startsWith("RIFF") && text.endsWith("WEBP") -> "webp" to "image/webp"
            text.startsWith("GIF8") -> "gif" to "image/gif"
            text.substring(4).startsWith("ftypavif") -> "avif" to "image/avif"
            text.substring(4).startsWith("ftyp") -> "heic" to "image/heic"
            else -> throw ReelException(Failure.BLOCKED, "The site sent something that is not a photo")
        }
    }
}
