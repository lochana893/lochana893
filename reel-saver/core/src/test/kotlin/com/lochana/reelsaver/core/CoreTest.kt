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
        assertEquals("https://vt.tiktok.com/ZSabc/", Links.find("Check https://vt.tiktok.com/ZSabc/ out"))
        assertNull(Links.find("https://example.com/reel/123456789"))
        assertNull(Links.find("hello"))
    }

    @Test fun findsEveryLinkOnce() {
        val text = "a https://www.facebook.com/reel/123456789/?s=1 https://m.facebook.com/reel/123456789 b\nhttps://vt.tiktok.com/ZSabc/?x=1 https://example.com/1"
        assertEquals(listOf("https://www.facebook.com/reel/123456789/?s=1", "https://vt.tiktok.com/ZSabc/?x=1"), Links.findAll(text))
        assertEquals("123456789", Links.key("https://www.facebook.com/reel/123456789/?s=1"))
        assertEquals(Links.key("https://vt.tiktok.com/ZSabc"), Links.key("https://vt.tiktok.com/ZSabc/?x=1"))
        assertNotEquals(Links.key("https://m.facebook.com/story.php?story_fbid=a1&id=2"), Links.key("https://m.facebook.com/story.php?story_fbid=b1&id=2"))
        assertEquals(Links.key("https://youtu.be/dQw4w9WgXcQ?si=1"), Links.key("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
    }

    @Test fun picksQualityForAutomaticDownloads() {
        fun v(q: Int, c: Codec) = VideoOption("u", q, q * 2, c, 1, 1, true)
        fun reel(vararg v: VideoOption, sound: Boolean = true) =
            Reel("1", "t", null, 1.0, v.toList(), if (sound) AudioTrack("a", 1, 1) else null)
        val r = reel(v(2160, Codec.AV1), v(1080, Codec.H264), v(360, Codec.H264), v(144, Codec.H264))
        assertEquals(1080, Choice.pick(r, Choice.BEST) { true }!!.quality)
        assertEquals(360, Choice.pick(r, Choice.SMALL) { true }!!.quality)
        assertNull(Choice.pick(r, Choice.SOUND) { true })
        assertEquals(2160, Choice.pick(r, Choice.exactly(r.videos[0])) { true }!!.quality)
        assertEquals(1080, Choice.pick(reel(v(1080, Codec.HEVC), v(576, Codec.H264)), Choice.BEST) { true }!!.quality)
        assertEquals(576, Choice.pick(reel(v(1080, Codec.HEVC), v(576, Codec.H264)), Choice.BEST) { it.codec == Codec.H264 }!!.quality)
        assertEquals(240, Choice.pick(reel(v(240, Codec.H264)), Choice.SMALL) { true }!!.quality)
        assertThrows(ReelException::class.java) { Choice.pick(reel(v(240, Codec.H264), sound = false), Choice.SOUND) { true } }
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

    @Test fun takesSoundOutOfCompleteVideo() {
        val whole = temp(".mp4")
        Mp4Joiner.join(listOf(resource("video.mp4"), resource("audio.mp4")), whole)
        val direct = temp(".m4a"); val extracted = temp(".m4a")
        Mp4Joiner.join(listOf(resource("audio.mp4")), direct)
        Mp4Joiner.extractSound(whole, extracted)
        assertArrayEquals(direct.readBytes(), extracted.readBytes())
        val silent = temp(".mp4").also { Mp4Joiner.join(listOf(resource("video.mp4")), it) }
        assertThrows(java.io.IOException::class.java) { Mp4Joiner.extractSound(silent, extracted) }
    }

    private fun tikTok(detail: String) = Page(
        "https://www.tiktok.com/@me/video/7300000000000000001",
        """<script id="__UNIVERSAL_DATA_FOR_REHYDRATION__" type="application/json">{"__DEFAULT_SCOPE__":{"webapp.video-detail":$detail}}</script>""",
        "tt_chain_token=abc",
    )

    @Test fun readsTikTokStreamsWithoutWatermark() {
        fun stream(name: String, codec: String, w: Int, h: Int, rate: Int) =
            """{"Bitrate":$rate,"CodecType":"$codec","PlayAddr":{"DataSize":"1000","Width":$w,"Height":$h,"UrlList":["https://v16-webapp-prime.tiktok.com/$name"]}}"""
        val r = TikTokExtractor.parse(tikTok("""{"statusCode":0,"itemInfo":{"itemStruct":{"id":"7300000000000000001","desc":"Hi  there",
            "video":{"duration":15,"downloadAddr":"https://v16-webapp-prime.tiktok.com/WATERMARK","bitrateInfo":[
            ${stream("a", "h264", 576, 1024, 5)},${stream("b", "h265_hvc1", 1080, 1920, 9)},${stream("c", "bytevc2", 1080, 1920, 7)}]}}}}"""))!!
        assertEquals(listOf("1080p" to Codec.HEVC, "576p" to Codec.H264), r.videos.map { it.label to it.codec })
        assertFalse(r.toString().contains("WATERMARK"))
        assertEquals("Hi there", r.title)
        assertTrue(r.audio!!.insideVideo)
        assertEquals("tt_chain_token=abc", r.headers["Cookie"])
    }

    @Test fun explainsRestrictedTikToks() {
        val e = assertThrows(ReelException::class.java) {
            TikTokExtractor.parse(tikTok("""{"statusCode":0,"itemInfo":{"itemStruct":{"id":"1","video":{},"isContentClassified":true}}}"""))
        }
        assertEquals(Failure.AGE, e.failure)
    }

    /** The page and the expected cookie come from running yt-dlp's own code on the same input. */
    @Test fun passesTikTokCheckLikeYtDlp() {
        val html = javaClass.getResource("/tiktok-check.html")!!.readText()
        val expected = javaClass.getResource("/tiktok-check.txt")!!.readText().trim()
        assertEquals(mapOf("_wafchallengeid" to expected, "waforiginalreid" to "R1"), TikTokCheck.solve(html))
        assertNull(TikTokCheck.solve("<html>Please wait...</html>"))

        val asked = ArrayList<Pair<String, String?>>()
        val r = TikTokExtractor.load("https://vt.tiktok.com/x/") { url, cookies ->
            asked += url to cookies["_wafchallengeid"]
            val at = if ("vt." in url) "https://www.tiktok.com/@a/photo/7?_r=1" else url
            cookies["ttwid"] = "1"
            val jar = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
            if ("_wafchallengeid" !in cookies) Page(at, html, jar)
            else Page(at, tikTok("""{"itemInfo":{"itemStruct":{"id":"7","imagePost":{"images":[{"imageURL":{"urlList":["https://p16.tiktokcdn.com/2"]}}]}}}}""").html, jar)
        }
        assertEquals(listOf("https://p16.tiktokcdn.com/2"), r.photos)
        assertEquals("ttwid=1", r.headers["Cookie"])
        assertEquals("https://www.tiktok.com/@a/video/7?_r=1" to expected, asked.last())
        assertEquals(3, asked.size)
    }

    @Test fun readsTikTokPhotos() {
        val r = TikTokExtractor.parse(tikTok("""{"statusCode":0,"itemInfo":{"itemStruct":{"id":"7","desc":"D","video":{},"imagePost":{"images":[
            {"imageURL":{"urlList":["https://evil.example/1","https://p16.tiktokcdn-us.com/1"]}},{"imageURL":{"urlList":["https://p16.tiktokcdn.com/2"]}}]}}}}"""))!!
        assertEquals(listOf("https://p16.tiktokcdn-us.com/1", "https://p16.tiktokcdn.com/2"), r.photos)
        assertEquals("2 photos", r.photoLabel)
    }

    private fun fbPhoto(id: Int, extra: String = "") =
        """{"__typename":"Photo","id":"${1000000 + id}","owner":{"id":"55"},"image":{"uri":"https://a.fbcdn.net/$id.jpg?x=1&ctp=s590x590&oh=2"}$extra}"""
    private fun fbPage(url: String, json: String) = Page(url, """<script type="application/json" data-x>{"a":[$json]}</script>""")

    @Test fun readsEveryPhotoOfOnlyTheRequestedPost() {
        fun story(post: String, count: Int, vararg ids: Int) = """{"post_id":"$post","attachments":[{"styles":{"attachment":{"all_subattachments":
            {"count":$count,"nodes":[${ids.joinToString { """{"media":${fbPhoto(it)}}""" }}]}}}}]}"""
        val page = fbPage("https://www.facebook.com/P/posts/words/2000001", story("9999999", 2, 8, 9) + "," + story("2000001", 4, 1, 2))
        // The album runs 9 3 1 2 4 8, of which 1 to 4 belong to the post.
        val album = listOf(9, 3, 1, 2, 4, 8)
        val r = FacebookPosts.load(page, "T") { url ->
            val id = url.substringAfterLast('/').toInt() - 1000000
            assertTrue(url.startsWith("https://www.facebook.com/55/photos/"))
            val at = album.indexOf(id)
            fun edge(i: Int) = """{"edges":[${album.getOrNull(i)?.let { """{"node":{"__typename":"Photo","id":"${1000000 + it}"}}""" } ?: ""}]}"""
            fbPage(url, """{"currMedia":${fbPhoto(id, ""","container_story":{"post_id":"${if (id < 5) "2000001" else "9999999"}"},"set":{"prevMedia":${edge(at - 1)},"nextMedia":${edge(at + 1)}}""")}}""")
        }!!
        assertEquals(setOf("1000001", "1000002", "1000003", "1000004"), r.photoIds.toSet())
        assertEquals("4 photos", r.photoLabel)
        assertEquals("https://a.fbcdn.net/1.jpg?x=1&oh=2", r.photos.first())
        assertEquals(listOf("1000003"), FacebookPosts.only(r, "1000003").photoIds)
        assertEquals(r, FacebookPosts.only(r, "7"))
        assertEquals("2 of 4 photos", FacebookPosts.load(page, "T") { throw java.io.IOException() }!!.photoLabel)
    }

    @Test fun findsTheOpenAddressOfAPost() {
        val html = """<a href="https://www.facebook.com/sharer/sharer.php?u=x/posts/1234567"></a><a href="https://www.facebook.com/P/posts/1234567?ref=embed_post">"""
        assertEquals("https://www.facebook.com/P/posts/1234567", FacebookPosts.embeddedPost(html))
        assertEquals("https://www.facebook.com/77/posts/1234567",
            FacebookPosts.embeddedPost("""<a href="https://www.facebook.com/permalink.php?story_fbid=1234567&amp;id=77&amp;ref=embed_post">"""))
        var asked = ""
        FacebookPosts.openAddress("https://www.facebook.com/login/?next=https%3A%2F%2Fwww.facebook.com%2Fphoto%2F%3Ffbid%3D1234567") { asked = it; Page(it, html) }
        assertTrue(asked.endsWith("href=https%3A%2F%2Fwww.facebook.com%2Fphoto%2F%3Ffbid%3D1234567"))
        assertNotEquals(Links.key("https://www.facebook.com/photo/?fbid=1234567"), Links.key("https://www.facebook.com/photo/?fbid=1234568"))
    }

    @Test fun readsTikTokThroughYtDlp() {
        fun f(id: String, v: String, h: Int, extra: String = "") =
            """{"format_id":"$id","protocol":"https","vcodec":"$v","acodec":"aac","width":$h,"height":${h * 2},"tbr":400,"filesize":9,"url":"https://v16.tiktok.com/$id","http_headers":{"User-Agent":"UA"},"cookies":"a=1; Domain=.tiktok.com; Path=/; Secure; Expires=5; b=\"x==\"; Domain=.tiktok.com; Path=/"$extra}"""
        val r = YouTubeInfo.parseTikTok("""{"id":"7","title":"T","duration":11,"formats":[${f("download", "h264", 1080, ""","format_note":"watermarked"""")},${f("p1", "h264", 576)},${f("p2", "h265", 720)}]}""")
        assertEquals(listOf(720, 576), r.videos.map { it.quality })
        assertEquals(listOf(Codec.HEVC, Codec.H264), r.videos.map { it.codec })
        assertEquals("a=1; b=x==", r.headers["Cookie"])
        assertEquals("UA", r.headers["User-Agent"])
        assertTrue(r.audio!!.insideVideo)
    }

    @Test fun explainsUnavailableTikToks() {
        fun failure(detail: String) = assertThrows(ReelException::class.java) { TikTokExtractor.parse(tikTok(detail)) }.failure
        assertEquals(Failure.NOT_FOUND, failure("""{"statusCode":10204}"""))
        assertEquals(Failure.NOT_PUBLIC, failure("""{"statusCode":10216}"""))
        assertNull(TikTokExtractor.parse(Page("https://www.tiktok.com/@a/video/1", "<html>Please wait</html>")))
    }

    @Test fun readsYouTubeIds() {
        for (u in listOf("https://youtu.be/dQw4w9WgXcQ?si=x", "https://www.youtube.com/watch?app=d&v=dQw4w9WgXcQ&list=PL1",
            "https://youtube.com/shorts/dQw4w9WgXcQ?feature=share", "https://m.youtube.com/live/dQw4w9WgXcQ")) {
            assertEquals("dQw4w9WgXcQ", Links.youTubeId(Links.find("see $u")!!))
        }
        assertNull(Links.youTubeId("https://www.youtube.com/@channel"))
        assertNull(Links.youTubeId("https://evil.net/watch?v=dQw4w9WgXcQ"))
    }

    private fun format(id: String, extra: String) =
        """{"format_id":"$id","protocol":"https","url":"https://r1---sn-a.googlevideo.com/$id","http_headers":{"User-Agent":"UA"},$extra}"""

    @Test fun choosesYouTubeStreams() {
        fun video(id: String, codec: String, w: Int, h: Int, note: String, range: String = "SDR") = format(id,
            """"ext":"mp4","vcodec":"$codec","acodec":"none","width":$w,"height":$h,"format_note":"$note","tbr":1000,"filesize":500,"dynamic_range":"$range"""")
        fun sound(id: String, abr: Double, pref: Int) = format(id,
            """"ext":"m4a","vcodec":"none","acodec":"mp4a.40.2","abr":$abr,"language_preference":$pref,"filesize":70""")
        val r = YouTubeInfo.parse("""{"id":"dQw4w9WgXcQ","title":"T","duration":10,"live_status":"not_live","formats":[
            ${format("sb", """"ext":"mhtml","vcodec":"none","acodec":"none"""")},
            ${format("18", """"ext":"mp4","vcodec":"avc1.4","acodec":"mp4a.40.2","width":640,"height":360""")},
            ${format("248", """"ext":"webm","vcodec":"vp9","acodec":"none","width":1920,"height":800""")},
            ${video("137", "avc1.64", 1920, 800, "1080p")},${video("399", "av01.0", 1920, 800, "1080p")},
            ${video("400", "av01.0", 2560, 1066, "1440p")},${video("701", "av01.0", 3840, 1600, "2160p HDR", "HDR10")},${video("136", "avc1.4d", 1280, 534, "720p")},
            ${sound("139", 48.0, 10)},${sound("140", 129.5, 10)},${sound("140-drc", 130.0, 10)},${sound("140-1", 131.0, -1)},
            ${format("258", """"ext":"m4a","vcodec":"none","acodec":"mp4a.40.2","abr":384,"language_preference":10,"audio_channels":6""")}]}""")
        assertEquals(listOf("1440p" to Codec.AV1, "1080p" to Codec.H264, "720p" to Codec.H264), r.videos.map { it.label to it.codec })
        assertTrue(r.audio!!.url.endsWith("/140"))
        assertEquals(129_500, r.audio!!.bitrate)
        assertEquals(570, r.totalSize(r.videos[0]))
        assertEquals("UA", r.headers["User-Agent"])
    }

    @Test fun explainsYouTubeFailures() {
        assertEquals(Failure.BLOCKED, YouTubeInfo.failure("ERROR: Sign in to confirm you’re not a bot."))
        assertEquals(Failure.AGE, YouTubeInfo.failure("ERROR: Sign in to confirm your age."))
        assertEquals(Failure.NOT_PUBLIC, YouTubeInfo.failure("ERROR: Private video. Sign in if you've been granted access"))
        assertEquals(Failure.NOT_FOUND, YouTubeInfo.failure("ERROR: Video unavailable"))
        assertThrows(ReelException::class.java) { YouTubeInfo.parse("""{"live_status":"is_live"}""") }
    }

    @Test fun refusesTruncatedDownload() {
        val cut = temp(".mp4")
        cut.writeBytes(resource("video.mp4").readBytes().let { it.copyOf(it.size - 500) })
        assertThrows(java.io.IOException::class.java) { Mp4Joiner.join(listOf(cut), temp(".mp4")) }
    }

    /** Checks saved `yt-dlp --dump-json` output; runs only when YT_JSON (a file) is set. With REEL_OUT it downloads too. */
    @Test fun handlesRealYouTubeData() {
        val file = System.getenv("YT_JSON")
        assumeTrue(file != null)
        val r = YouTubeInfo.parse(File(file!!).readText())
        println("${r.id} '${r.title}' ${r.durationSec}s audio=${r.audio?.bitrate} headers=${r.headers.keys}")
        r.videos.forEach { println("   ${it.label} ${it.codec} ${it.bitrate} ${r.totalSize(it)}") }
        val dir = File(System.getenv("REEL_OUT") ?: return).apply { mkdirs() }
        val v = File(dir, "${r.id}.v.mp4"); val a = File(dir, "${r.id}.a.mp4")
        Http.download(listOf(r.videos.first().url to v, r.audio!!.url to a), r.headers) {}
        Mp4Joiner.join(listOf(v, a), File(dir, "${r.id}.mp4"))
        Mp4Joiner.join(listOf(a), File(dir, "${r.id}.m4a"))
    }

    /** Runs only when FB_PAGE names a saved Facebook post page. */
    @Test fun readsBigPagesQuickly() {
        val file = System.getenv("FB_PAGE")
        assumeTrue(file != null)
        val page = Page("https://www.facebook.com/P/posts/" + System.getenv("FB_POST"), File(file!!).readText())
        repeat(3) {
            val t = System.nanoTime()
            val r = FacebookPosts.load(page, "T")
            println("${r?.photoLabel} in ${(System.nanoTime() - t) / 1_000_000} ms")
        }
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
            if (r.photos.isNotEmpty()) {
                val files = r.photos.indices.map { File(dir, "${r.id}.$it") }
                Http.download(r.photos.zip(files), r.headers) {}
                println("   ${r.photoLabel}: " + files.joinToString { "${Images.type(it).first} ${it.length()}" })
                continue
            }
            r.videos.forEach { println("   ${it.label} ${it.codec} ${it.bitrate} ~${r.totalSize(it)}") }
            val v = r.videos.first()
            val raw = File(dir, "${r.id}.v.mp4"); val a = File(dir, "${r.id}.a.mp4")
            val t = System.nanoTime()
            Http.download(listOf(v.url to raw), r.headers) {}
            println("   ${raw.length()} bytes in ${(System.nanoTime() - t) / 1_000_000} ms")
            if (v.separateAudio) {
                r.audio?.let { Http.download(listOf(it.url to a), r.headers) {}; Mp4Joiner.join(listOf(a), File(dir, "${r.id}.m4a")) }
                Mp4Joiner.join(listOfNotNull(raw, a.takeIf { r.audio != null }), File(dir, "${r.id}.mp4"))
            } else Mp4Joiner.extractSound(raw, File(dir, "${r.id}.m4a"))
        } catch (e: ReelException) {
            println("$u -> ${e.failure}: ${e.message}"); failures += u
        } catch (e: java.io.IOException) {
            println("$u -> ${e.message}"); failures += u
        }
        println("failed: $failures")
    }
}
