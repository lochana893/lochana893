package com.lochana.reelsaver.core

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class CoreTest {
    private fun resource(name: String) = File(javaClass.getResource("/$name")!!.toURI())
    private fun temp(ext: String) = File.createTempFile("reel", ext).apply { deleteOnExit() }

    @Test fun findsLinksInSharedText() {
        assertEquals("https://www.facebook.com/share/r/1AbC/", Links.find("Look! https://www.facebook.com/share/r/1AbC/ nice"))
        assertEquals("https://fb.watch/xyz/", Links.find("fb.watch/xyz/"))
        assertEquals("https://m.facebook.com/reel/123456789", Links.find("http://m.facebook.com/reel/123456789"))
        assertNull(Links.find("https://example.com/reel/123456789"))
        assertNull(Links.find("hello"))
    }

    @Test fun rejectsLookalikeHosts() {
        assertFalse(Links.isFacebook("https://notfacebook.com/reel/1"))
        assertFalse(Links.isFacebook("https://facebook.com.evil.net/reel/1"))
        assertFalse(Links.isFacebook("https://facebook.com@evil.net/reel/1"))
        assertFalse(Links.isFacebook("http://facebook.com/reel/1"))
        assertTrue(Links.isFacebook("https://web.facebook.com/reel/1?x=a|b"))
    }

    @Test fun readsVideoIds() {
        assertEquals("1195289147628387", Links.videoId("https://www.facebook.com/reel/1195289147628387/?s=1"))
        assertEquals("647537299265662", Links.videoId("https://www.facebook.com/x/videos/some-title/647537299265662/"))
        assertEquals("647537299265662", Links.videoId("https://www.facebook.com/watch/?ref=a&v=647537299265662"))
    }

    private fun rep(id: String, rate: Int, codec: String, type: String, extra: String) =
        """<Representation id="$id" bandwidth="$rate" codecs="$codec" mimeType="$type" $extra><BaseURL>https://video.xx.fbcdn.net/$id.mp4?a=1&amp;b=2</BaseURL></Representation>"""

    private fun delivery(id: String, video: String) = JSONObject()
        .put("dash_manifest_xml_string", """<?xml version="1.0"?><MPD mediaPresentationDuration="PT1M20S"><Period><AdaptationSet>$video</AdaptationSet></Period></MPD>""")
        .put("browser_native_hd_url", "https://video.xx.fbcdn.net/$id-hd.mp4")
        .put("browser_native_sd_url", JSONObject.NULL).put("id", id)

    private fun html(vararg d: JSONObject) =
        """<meta property="og:title" content="9.9K views &#xb7; 339 reactions | Hello &amp; bye | Page" />""" +
            d.joinToString("") { """<script>{"videoDeliveryLegacyFields":$it}</script>""" }

    @Test fun choosesTheRequestedReelAndBestStreams() {
        val other = delivery("1111111111", rep("o", 9, "avc1.64", "video/mp4", """width="1080" height="1920""""))
        val mine = delivery("2222222222",
            rep("lo", 100_000, "avc1.4d", "video/mp4", """width="360" height="640"""") +
                rep("hi", 1_000_000, "avc1.64", "video/mp4", """width="720" height="1280"""") +
                rep("hi2", 2_000_000, "avc1.64", "video/mp4", """width="720" height="1280"""") +
                rep("a1", 32_000, "mp4a.40.5", "audio/mp4", """audioSamplingRate="44100"""") +
                rep("a2", 128_000, "mp4a.40.2", "audio/mp4", """audioSamplingRate="48000""""))
        val reel = ReelExtractor.parse(Page("https://www.facebook.com/reel/2222222222/", html(other, mine)))!!
        assertEquals("2222222222", reel.id)
        assertEquals("Hello & bye | Page", reel.title)
        assertEquals(80.0, reel.durationSec, 0.0)
        assertEquals(listOf("720p", "360p"), reel.videos.map { it.label })
        assertEquals("https://video.xx.fbcdn.net/hi2.mp4?a=1&b=2", reel.videos[0].url)
        assertEquals(128_000, reel.audio!!.bitrate)
        assertEquals(20_000_000L + 1_280_000L, reel.totalSize(reel.videos[0]))
    }

    @Test fun neverReturnsAnotherReel() {
        val other = delivery("1111111111", rep("o", 9, "avc1.64", "video/mp4", """width="1" height="1""""))
        assertNull(ReelExtractor.parse(Page("https://www.facebook.com/reel/2222222222/", html(other))))
    }

    @Test fun offersReadyMadeH264WhenOnlyNewCodecsAreStreamed() {
        val d = delivery("2222222222", rep("v", 9, "av01.0", "video/mp4", """width="720" height="1280""""))
        val v = ReelExtractor.parse(Page("https://www.facebook.com/reel/2222222222/", html(d)))!!.videos
        assertEquals(listOf(Codec.AV1, Codec.H264), v.map { it.codec })
        assertFalse(v[1].separateAudio)
    }

    @Test fun joinsVideoAndAudioIntoPlainMp4() {
        val out = temp(".mp4")
        Mp4Joiner.join(listOf(resource("video.mp4"), resource("audio.mp4")), out)
        val s = out.readBytes().toString(Charsets.ISO_8859_1)
        assertTrue(s.indexOf("moov") < s.indexOf("mdat"))
        assertFalse(s.contains("moof"))
        assertEquals(2, Regex("trak").findAll(s).count())
        assertEquals(180 to 320, ReelExtractor.pictureSize(out.readBytes()))
        System.getenv("JOIN_OUT")?.let { out.copyTo(File(it), overwrite = true) }
    }

    @Test fun refusesTruncatedDownload() {
        val cut = temp(".mp4")
        cut.writeBytes(resource("video.mp4").readBytes().let { it.copyOf(it.size - 500) })
        assertThrows(java.io.IOException::class.java) { Mp4Joiner.join(listOf(cut), temp(".mp4")) }
    }

    /** Talks to Facebook; runs only when REEL_URLS (space separated) and REEL_OUT are set. */
    @Test fun downloadsRealReels() {
        val urls = System.getenv("REEL_URLS")?.split(' ')?.filter { it.isNotBlank() }
        assumeTrue(urls != null)
        val dir = File(System.getenv("REEL_OUT")).apply { mkdirs() }
        val failures = ArrayList<String>()
        for (u in urls!!) try {
            val r = ReelExtractor.load(u)
            println("${r.id} '${r.title.take(60)}' ${r.durationSec}s audio=${r.audio?.bitrate}")
            r.videos.forEach { println("   ${it.label} ${it.codec} ${it.bitrate} ~${r.totalSize(it)}") }
            val v = r.videos.first()
            val raw = File(dir, "${r.id}.v.mp4"); val a = File(dir, "${r.id}.a.mp4")
            Http.download(v.url, raw) {}
            if (v.separateAudio) {
                r.audio?.let { Http.download(it.url, a) {}; Mp4Joiner.join(listOf(a), File(dir, "${r.id}.m4a")) }
                Mp4Joiner.join(listOfNotNull(raw, a.takeIf { r.audio != null }), File(dir, "${r.id}.mp4"))
            }
        } catch (e: ReelException) {
            println("$u -> ${e.failure}: ${e.message}"); failures += u
        } catch (e: java.io.IOException) {
            println("$u -> ${e.message}"); failures += u
        }
        println("failed: $failures")
    }
}
