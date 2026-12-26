package com.lochana.reelsaver.core

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/**
 * Joins single-track MP4 files (what Facebook serves for each quality) into one ordinary MP4, and takes
 * the sound out of complete videos (what TikTok serves).
 *
 * Compressed samples are copied byte for byte, so neither picture nor sound loses any quality.
 * The index is written before the media data, which lets every gallery and player open the file at once.
 */
object Mp4Joiner {
    private const val MOVIE_TIMESCALE = 1000L
    private const val NON_SYNC = 0x10000

    fun join(inputs: List<File>, output: File) {
        val tracks = ArrayList<Track>()
        try {
            inputs.forEachIndexed { i, f -> tracks += Track(f, i + 1) }
            write(tracks, output)
        } finally {
            tracks.forEach { it.close() }
        }
    }

    /** Writes only the sound of a complete video. */
    fun extractSound(input: File, output: File) = Track(input, 1, "soun").use { write(listOf(it), output) }

    private class Box(val type: String, val start: Int, val body: Int, val end: Int)

    private fun boxes(b: ByteBuffer, from: Int, to: Int): List<Box> {
        val out = ArrayList<Box>()
        var p = from
        while (p + 8 <= to) {
            var size = b.getInt(p).toLong() and 0xffffffffL
            var header = 8
            if (size == 1L && p + 16 <= to) { size = b.getLong(p + 8); header = 16 }
            if (size == 0L) size = (to - p).toLong()
            if (size < header || size > to - p) throw IOException("Damaged MP4 file")
            val type = String(ByteArray(4) { b.get(p + 4 + it) }, Charsets.ISO_8859_1)
            out += Box(type, p, p + header, p + size.toInt())
            p += size.toInt()
        }
        return out
    }

    private fun List<Box>.need(type: String) =
        firstOrNull { it.type == type } ?: throw IOException("MP4 file has no '$type' box")

    private class Longs {
        var a = LongArray(4096); var size = 0
        fun add(v: Long) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
        operator fun get(i: Int) = a[i]
    }

    private class Chunk(val track: Track, val first: Int, val count: Int, val timeSec: Double)

    private class Track(file: File, val id: Int, kind: String? = null) : Closeable {
        val source = RandomAccessFile(file, "r")
        val offsets = Longs(); val sizes = Longs(); val durations = Longs(); val shifts = Longs(); val sync = Longs()
        private val moov: ByteBuffer
        private val tkhd: ByteArray
        private val mdhd: ByteArray
        private val elst: ByteArray?
        private val copiedMdia: ByteArray
        private val copiedMinf: ByteArray
        private val stsd: ByteArray
        private var defDuration = 0L
        private var defSize = 0L
        private var defFlags = 0
        val timescale: Long
        var mediaDuration = 0L
        /** When the last picture leaves the screen; later than [mediaDuration] if frames are stored out of order. */
        private var shownUntil = 0L
        val chunks = ArrayList<Chunk>()
        val chunkOffsets = Longs()

        init {
            try {
                var header: ByteBuffer? = null
                val moofs = ArrayList<Pair<Long, ByteBuffer>>()
                var p = 0L
                val length = source.length()
                while (p + 8 <= length) {
                    source.seek(p)
                    var size = source.readInt().toLong() and 0xffffffffL
                    val type = ByteArray(4).also(source::readFully).toString(Charsets.ISO_8859_1)
                    if (size == 1L) size = source.readLong()
                    if (size == 0L) size = length - p
                    if (size < 8 || p + size > length) throw IOException("Download is incomplete")
                    if (type == "moov" || type == "moof") {
                        if (size > 64 * 1024 * 1024) throw IOException("Damaged MP4 file")
                        source.seek(p)
                        val b = ByteBuffer.wrap(ByteArray(size.toInt()).also(source::readFully))
                        if (type == "moov") header = b else moofs += p to b
                    }
                    p += size
                }
                moov = header ?: throw IOException("MP4 file has no index")
                val top = boxes(moov, 8, moov.capacity())
                val traks = top.filter { it.type == "trak" }
                val trak = (if (kind == null) traks.singleOrNull() else traks.firstOrNull { handler(it) == kind })
                    ?: throw IOException(if (kind == null) "Expected exactly one track" else "This video has no sound")
                val inTrak = boxes(moov, trak.body, trak.end)
                val mdia = inTrak.need("mdia").let { boxes(moov, it.body, it.end) }
                val minf = mdia.need("minf").let { boxes(moov, it.body, it.end) }
                val stbl = minf.need("stbl").let { boxes(moov, it.body, it.end) }
                tkhd = bytes(inTrak.need("tkhd"))
                mdhd = bytes(mdia.need("mdhd"))
                val sourceId = ByteBuffer.wrap(tkhd).getInt(if (tkhd[8].toInt() == 1) 28 else 20)
                timescale = ByteBuffer.wrap(mdhd).let { it.getInt(if (mdhd[8].toInt() == 1) 28 else 20) }.toLong() and 0xffffffffL
                if (timescale == 0L) throw IOException("Damaged MP4 file")
                copiedMdia = bytes(mdia.need("hdlr"))
                copiedMinf = minf.filter { it.type != "stbl" }.map(::bytes).fold(ByteArray(0)) { a, b -> a + b }
                stsd = bytes(stbl.need("stsd"))
                elst = inTrak.firstOrNull { it.type == "edts" }
                    ?.let { e -> boxes(moov, e.body, e.end).firstOrNull { it.type == "elst" } }?.let(::bytes)
                top.firstOrNull { it.type == "mvex" }
                    ?.let { m -> boxes(moov, m.body, m.end).firstOrNull { it.type == "trex" && moov.getInt(it.body + 4) == sourceId } }
                    ?.let {
                        defDuration = moov.uint(it.body + 12)
                        defSize = moov.uint(it.body + 16)
                        defFlags = moov.getInt(it.body + 20)
                    }
                readTable(stbl, length)
                moofs.forEach { (at, b) -> readFragment(at, b, length, sourceId) }
                if (sizes.size == 0) throw IOException("MP4 file has no samples")
            } catch (e: Throwable) {
                source.close()
                throw e
            }
        }

        private fun bytes(b: Box) = moov.array().copyOfRange(b.start, b.end)
        private fun ByteBuffer.uint(at: Int) = getInt(at).toLong() and 0xffffffffL

        private fun handler(trak: Box): String {
            val hdlr = boxes(moov, trak.body, trak.end).need("mdia").let { boxes(moov, it.body, it.end) }.need("hdlr")
            return String(ByteArray(4) { moov.get(hdlr.body + 8 + it) }, Charsets.ISO_8859_1)
        }

        /** Reads the sample table of an ordinary (not fragmented) file. */
        private fun readTable(stbl: List<Box>, fileLength: Long) {
            fun find(type: String) = stbl.firstOrNull { it.type == type }
            val stsz = find("stsz") ?: return
            val fixed = moov.uint(stsz.body + 4)
            val count = moov.getInt(stsz.body + 8)
            if (count == 0) return
            for (i in 0 until count) sizes.add(if (fixed != 0L) fixed else moov.uint(stsz.body + 12 + 4 * i))

            fun spread(type: String, into: Longs, signed: Boolean) = find(type)?.let { b ->
                for (e in 0 until moov.getInt(b.body + 4)) {
                    val p = b.body + 8 + 8 * e
                    val value = if (signed) moov.getInt(p + 4).toLong() else moov.uint(p + 4)
                    repeat(minOf(moov.getInt(p), count - into.size)) { into.add(value) }
                }
            }
            spread("stts", durations, false)
            spread("ctts", shifts, true)
            while (shifts.size < count) shifts.add(0)
            if (durations.size != count) throw IOException("Damaged MP4 file")

            val stss = find("stss")
            repeat(count) { sync.add(if (stss == null) 1 else 0) }
            if (stss != null) for (e in 0 until moov.getInt(stss.body + 4)) {
                val n = moov.getInt(stss.body + 8 + 4 * e) - 1
                if (n in 0 until count) sync.a[n] = 1
            }

            val wide = find("co64")
            val stco = wide ?: stbl.need("stco")
            val stsc = stbl.need("stsc")
            val runs = moov.getInt(stsc.body + 4)
            var run = 0
            for (chunk in 0 until moov.getInt(stco.body + 4)) {
                while (run + 1 < runs && moov.getInt(stsc.body + 8 + 12 * (run + 1)) <= chunk + 1) run++
                var at = if (wide != null) moov.getLong(stco.body + 8 + 8 * chunk) else moov.uint(stco.body + 8 + 4 * chunk)
                repeat(moov.getInt(stsc.body + 12 + 12 * run)) {
                    if (offsets.size < count) {
                        val size = sizes[offsets.size]
                        if (at + size > fileLength) throw IOException("Download is incomplete")
                        offsets.add(at)
                        at += size
                    }
                }
            }
            if (offsets.size != count) throw IOException("Damaged MP4 file")
            for (i in 0 until count) {
                shownUntil = maxOf(shownUntil, mediaDuration + shifts[i] + durations[i])
                mediaDuration += durations[i]
            }
        }

        private fun readFragment(moofAt: Long, b: ByteBuffer, fileLength: Long, sourceId: Int) {
            for (traf in boxes(b, 8, b.capacity()).filter { it.type == "traf" }) {
                val inTraf = boxes(b, traf.body, traf.end)
                val tfhd = inTraf.need("tfhd")
                if (b.getInt(tfhd.body + 4) != sourceId) continue
                val tf = b.getInt(tfhd.body)
                var p = tfhd.body + 8
                var base = moofAt
                var duration = defDuration; var size = defSize; var flags = defFlags
                if (tf and 0x1 != 0) { base = b.getLong(p); p += 8 }
                if (tf and 0x2 != 0) p += 4
                if (tf and 0x8 != 0) { duration = b.uint(p); p += 4 }
                if (tf and 0x10 != 0) { size = b.uint(p); p += 4 }
                if (tf and 0x20 != 0) flags = b.getInt(p)

                inTraf.firstOrNull { it.type == "tfdt" }?.let {
                    val start = if (b.get(it.body).toInt() == 1) b.getLong(it.body + 4) else b.uint(it.body + 4)
                    // Keep sound and picture aligned if a fragment starts later than the last one ended.
                    if (durations.size > 0 && start > mediaDuration) {
                        durations.a[durations.size - 1] += start - mediaDuration
                        mediaDuration = start
                    }
                }
                var next = base
                for (trun in inTraf.filter { it.type == "trun" }) {
                    val rf = b.getInt(trun.body)
                    val signed = rf ushr 24 != 0
                    val count = b.getInt(trun.body + 4)
                    var q = trun.body + 8
                    if (rf and 0x1 != 0) { next = base + b.getInt(q); q += 4 }
                    var firstFlags = flags
                    if (rf and 0x4 != 0) { firstFlags = b.getInt(q); q += 4 }
                    for (i in 0 until count) {
                        var d = duration; var s = size; var f = if (i == 0) firstFlags else flags; var c = 0L
                        if (rf and 0x100 != 0) { d = b.uint(q); q += 4 }
                        if (rf and 0x200 != 0) { s = b.uint(q); q += 4 }
                        if (rf and 0x400 != 0) { f = b.getInt(q); q += 4 }
                        if (rf and 0x800 != 0) { c = if (signed) b.getInt(q).toLong() else b.uint(q); q += 4 }
                        if (next < 0 || next + s > fileLength) throw IOException("Download is incomplete")
                        offsets.add(next); sizes.add(s); durations.add(d); shifts.add(c)
                        sync.add(if (f and NON_SYNC == 0) 1 else 0)
                        next += s
                        shownUntil = maxOf(shownUntil, mediaDuration + c + d)
                        mediaDuration += d
                    }
                }
            }
        }

        /** Half-second chunks, so a player never has to jump far between sound and picture. */
        fun planChunks() {
            var first = 0
            var start = 0L
            var t = 0L
            for (i in 0 until sizes.size) {
                t += durations[i]
                if (i == sizes.size - 1 || (t - start) * 2 >= timescale) {
                    chunks += Chunk(this, first, i - first + 1, start.toDouble() / timescale)
                    first = i + 1
                    start = t
                }
            }
        }

        private val editStart: Long
            get() = elst?.let { e ->
                val b = ByteBuffer.wrap(e)
                val wide = e[8].toInt() == 1
                if (b.getInt(12) != 1) 0 else if (wide) b.getLong(24) else b.getInt(20).toLong()
            }?.coerceAtLeast(0) ?: 0

        val playSeconds: Double get() = (shownUntil - editStart).coerceAtLeast(0).toDouble() / timescale
        private val movieDuration: Long get() = Math.round(playSeconds * MOVIE_TIMESCALE)

        fun trak(): ByteArray {
            val head = ByteBuffer.wrap(tkhd.copyOf())
            val wide = tkhd[8].toInt() == 1
            head.putInt(8, (tkhd[8].toInt() shl 24) or 7)
            if (wide) { head.putInt(28, id); head.putLong(36, movieDuration) }
            else { head.putInt(20, id); head.putInt(28, movieDuration.toInt()) }

            val media = ByteBuffer.wrap(mdhd.copyOf())
            if (mdhd[8].toInt() == 1) media.putLong(32, mediaDuration) else media.putInt(24, mediaDuration.toInt())

            // Skips encoder warm-up samples; without it, sound would lag behind the picture.
            val edit = if (editStart > 0) box("edts") {
                write(full("elst") { int(1); int(movieDuration.toInt()); int(editStart.toInt()); int(0x10000) })
            } else ByteArray(0)

            val table = box("stbl") {
                write(stsd)
                write(runs("stts", durations))
                if ((0 until shifts.size).any { shifts[it] != 0L }) {
                    write(runs("ctts", shifts, if ((0 until shifts.size).any { shifts[it] < 0 }) 1 else 0))
                }
                val keys = (0 until sync.size).filter { sync[it] == 1L }
                if (keys.size < sync.size) write(full("stss") { int(keys.size); keys.forEach { int(it + 1) } })
                write(full("stsc") {
                    val starts = chunks.indices.filter { it == 0 || chunks[it].count != chunks[it - 1].count }
                    int(starts.size)
                    starts.forEach { int(it + 1); int(chunks[it].count); int(1) }
                })
                write(full("stsz") { int(0); int(sizes.size); for (i in 0 until sizes.size) int(sizes[i].toInt()) })
                write(full("stco") { int(chunkOffsets.size); for (i in 0 until chunkOffsets.size) int(chunkOffsets[i].toInt()) })
            }
            return box("trak") {
                write(head.array())
                write(edit)
                write(box("mdia") {
                    write(media.array())
                    write(copiedMdia)
                    write(box("minf") { write(copiedMinf); write(table) })
                })
            }
        }

        private fun runs(type: String, values: Longs, version: Int = 0) = full(type, version) {
            val body = ByteArrayOutputStream()
            var n = 0
            var i = 0
            while (i < values.size) {
                var j = i
                while (j < values.size && values[j] == values[i]) j++
                body.int(j - i); body.int(values[i].toInt())
                n++; i = j
            }
            int(n); write(body.toByteArray())
        }

        override fun close() = source.close()
    }

    private fun write(tracks: List<Track>, output: File) {
        tracks.forEach { it.planChunks() }
        val order = tracks.flatMap { it.chunks }.sortedBy { it.timeSec }
        val ftyp = box("ftyp") {
            write("isom".toByteArray()); int(0x200); write("isomiso2mp41".toByteArray())
        }
        fun place(start: Long): Long {
            tracks.forEach { it.chunkOffsets.size = 0 }
            var at = start
            for (c in order) {
                c.track.chunkOffsets.add(at)
                for (i in c.first until c.first + c.count) at += c.track.sizes[i]
            }
            return at
        }
        // The index has the same size whatever the offsets are, so build once to measure and once for real.
        place(0)
        val dataStart = ftyp.size + moov(tracks).size + 8L
        val end = place(dataStart)
        if (end > 0xffffffffL) throw IOException("Video is larger than 4 GB")

        BufferedOutputStream(output.outputStream(), 256 * 1024).use { out ->
            out.write(ftyp)
            out.write(moov(tracks))
            out.write(ByteArrayOutputStream().apply { int((end - dataStart + 8).toInt()); write("mdat".toByteArray()) }.toByteArray())
            var buf = ByteArray(256 * 1024)
            for (c in order) {
                var i = c.first
                val last = c.first + c.count
                while (i < last) {
                    // Samples that sit side by side are copied with one read.
                    val from = c.track.offsets[i]
                    var size = c.track.sizes[i++]
                    while (i < last && c.track.offsets[i] == from + size) size += c.track.sizes[i++]
                    if (size > buf.size) buf = ByteArray(size.toInt())
                    c.track.source.seek(from)
                    c.track.source.readFully(buf, 0, size.toInt())
                    out.write(buf, 0, size.toInt())
                }
            }
        }
    }

    private fun moov(tracks: List<Track>) = box("moov") {
        write(full("mvhd") {
            int(0); int(0); int(MOVIE_TIMESCALE.toInt())
            int(Math.round(tracks.maxOf { it.playSeconds } * MOVIE_TIMESCALE).toInt())
            int(0x10000); int(0x01000000); int(0); int(0)
            intArrayOf(0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000).forEach { int(it) }
            repeat(6) { int(0) }
            int(tracks.size + 1)
        })
        tracks.forEach { write(it.trak()) }
    }

    private fun ByteArrayOutputStream.int(v: Int) {
        write(v ushr 24); write(v ushr 16); write(v ushr 8); write(v)
    }

    private fun box(type: String, body: ByteArrayOutputStream.() -> Unit): ByteArray {
        val b = ByteArrayOutputStream().apply(body).toByteArray()
        return ByteArrayOutputStream(b.size + 8).apply { int(b.size + 8); write(type.toByteArray()); write(b) }.toByteArray()
    }

    private fun full(type: String, version: Int = 0, body: ByteArrayOutputStream.() -> Unit) =
        box(type) { int(version shl 24); body() }
}
