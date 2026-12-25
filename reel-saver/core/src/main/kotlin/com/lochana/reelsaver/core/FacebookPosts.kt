package com.lochana.reelsaver.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder

/** Finds the photos of public Facebook posts, in the size Facebook itself shows full screen. */
internal object FacebookPosts {
    class Post(val id: String?, val photos: List<Photo>, val count: Int, val video: String?)
    class Photo(val id: String, val url: String, val owner: String?)

    private val postId = Regex("""/(?:posts|permalink)/(?:[^/?#]+/)?(\d{6,})|[?&]story_fbid=(\d{6,})""")
    private val photoId = Regex("""[?&]fbid=(\d{6,})|/photos/(?:[^/?#]+/)?(\d{6,})""")

    fun photoId(url: String) = photoId.first(url)
    fun isPost(url: String) = "/login" !in url.substringBefore('?') && postId.containsMatchIn(url)

    /** The photos of the post this page is about, or null if there are none. */
    fun load(page: Page, title: String, get: (String) -> Page = Http::page): Reel? {
        val wanted = photoId(page.url)
        single(page)?.takeIf { wanted == null || it.photo.id == wanted }?.let { return reel(listOf(it.photo), 1, it.photo.id, title) }
        val post = post(page) ?: return null
        if (post.photos.isEmpty()) return null
        val all = if (post.count > post.photos.size && post.id != null) rest(post, get) else post.photos
        return reel(all, maxOf(post.count, all.size), post.id ?: all.first().id, title)
    }

    fun only(reel: Reel, photo: String?): Reel {
        val at = reel.photoIds.indexOf(photo)
        return if (at < 0) reel else reel.copy(id = photo!!, photos = listOf(reel.photos[at]), photoIds = listOf(photo), photoCount = 1)
    }

    private fun reel(photos: List<Photo>, count: Int, id: String, title: String) = Reel(
        id, title, photos.first().url, 0.0, emptyList(), null,
        photos = photos.map { it.url }, photoIds = photos.map { it.id }, photoCount = count,
    )

    /**
     * Facebook asks visitors to sign in for some links to public posts. Its embed page, made for showing
     * public posts on other websites, names the address where the post is open to everyone.
     */
    fun openAddress(link: String, get: (String) -> Page = Http::page): String? {
        val target = if ("/login" in link.substringBefore('?')) Regex("""[?&]next=([^&#]+)""").find(link)?.groupValues?.get(1)
            ?.let { URLDecoder.decode(it, "UTF-8") } ?: return null else link
        val embed = get("https://www.facebook.com/plugins/post.php?show_text=true&width=500&href=" + URLEncoder.encode(target, "UTF-8"))
        return embeddedPost(embed.html)
    }

    fun embeddedPost(html: String): String? = Regex("""href="(https://www\.facebook\.com/[^"]*)"""").findAll(html)
        .map { ReelExtractor.unescape(it.groupValues[1]) }
        .firstOrNull { "/sharer" !in it && postId.containsMatchIn(it) }?.let { url ->
            val story = Regex("""[?&]story_fbid=(\d+)""").find(url)?.groupValues?.get(1)
            val owner = Regex("""[?&]id=(\d+)""").find(url)?.groupValues?.get(1)
            // permalink.php asks for a sign-in where this form of the same address does not.
            if (story != null && owner != null) "https://www.facebook.com/$owner/posts/$story" else url.substringBefore('?')
        }

    /** The page also holds other posts and the photos in comments, so only the post itself counts. */
    fun post(page: Page): Post? {
        val wanted = postId.first(page.url)
        var found: Post? = null
        for (root in blocks(page.html, "\"attachments\"")) if (found == null) root.walk { key, o ->
            if (found == null && (key == "node_v2" || wanted != null && o.optString("post_id") == wanted)) {
                found = read(o, wanted) ?: o.optJSONObject("attached_story")?.let { read(it, null) }
            }
        }
        return found
    }

    private fun read(story: JSONObject, wanted: String?): Post? {
        val shown = story.optJSONArray("attachments")?.optJSONObject(0)?.optJSONObject("styles")?.optJSONObject("attachment") ?: return null
        val several = shown.optJSONObject("all_subattachments")
        val nodes = several?.optJSONArray("nodes")
        val media = if (nodes != null && nodes.length() > 0) nodes.objects().mapNotNull { it.optJSONObject("media") }
        else listOfNotNull(shown.optJSONObject("media"))
        if (media.isEmpty()) return null
        return Post(
            wanted ?: story.optString("post_id").ifEmpty { null }, media.mapNotNull(::photo), several?.optInt("count") ?: 1,
            media.singleOrNull()?.takeIf { it.optString("__typename") == "Video" }?.optString("id"),
        )
    }

    private fun photo(media: JSONObject): Photo? {
        if (media.optString("__typename") != "Photo") return null
        val url = listOf("viewer_image", "photo_image", "image").firstNotNullOfOrNull {
            media.optJSONObject(it)?.optString("uri")?.takeIf(Links::isMedia)
        } ?: return null
        return Photo(media.optString("id"), fullSize(url), media.optJSONObject("owner")?.optString("id")?.ifEmpty { null })
    }

    /** "ctp" is the size to scale down to; without it the server sends the largest one it has. */
    fun fullSize(url: String) = url.replace(Regex("""&ctp=[^&]*"""), "")

    private class Single(val photo: Photo, val post: String?, val beside: List<String>)

    /** The page of one photo, which also names the photos before and after it. */
    private fun single(page: Page): Single? {
        var photo: Photo? = null
        var post: String? = null
        val beside = LinkedHashSet<String>()
        for (root in blocks(page.html, "\"currMedia\"")) root.walk { key, o ->
            if (key == "currMedia") {
                if (photo == null) photo = photo(o)
                if (post == null) post = o.optJSONObject("container_story")?.optString("post_id")?.ifEmpty { null }
            }
            if (key == "prevMedia" || key == "nextMedia") o.optJSONArray("edges")?.objects()
                ?.mapNotNullTo(beside) { e -> e.optJSONObject("node")?.takeIf { it.optString("__typename") == "Photo" }?.optString("id") }
        }
        return photo?.let { Single(it, post, beside.toList()) }
    }

    /** A post page lists only the first five photos; the others lie next to them in the album. */
    private fun rest(post: Post, get: (String) -> Page): List<Photo> {
        val owner = post.photos.firstNotNullOfOrNull { it.owner } ?: return post.photos
        val all = post.photos.toMutableList()
        val seen = all.map { it.id }.toMutableSet()
        val queue = ArrayDeque(all.map { it.id }.reversed())
        var pages = 0
        while (all.size < post.count && queue.isNotEmpty() && pages++ < 150) {
            val id = queue.removeFirst()
            // Now and then Facebook sends an empty page instead.
            val here = (1..3).firstNotNullOfOrNull {
                try {
                    single(get("https://www.facebook.com/$owner/photos/$id"))
                } catch (e: IOException) {
                    null
                } catch (e: ReelException) {
                    null
                }
            } ?: continue
            if (all.none { it.id == id }) {
                if (here.post != post.id || here.photo.id != id) continue
                all += here.photo
            }
            // What belongs to this post is checked when the neighbour's own page is read.
            here.beside.filter(seen::add).reversed().forEach(queue::addFirst)
        }
        return all
    }

    /** The page's JSON blocks that contain [needle]. These pages are large, so everything else is skipped unread. */
    private fun blocks(html: String, needle: String): Sequence<JSONObject> = sequence {
        var at = html.indexOf(needle)
        while (at >= 0) {
            val tag = html.lastIndexOf("<script", at)
            val start = if (tag < 0) -1 else html.indexOf('>', tag) + 1
            val end = html.indexOf("</script>", at)
            if (end < 0) break
            if (start in 1..at && html.startsWith("<script type=\"application/json\"", tag)) {
                runCatching { JSONObject(html.substring(start, end)) }.getOrNull()?.let { yield(it) }
            }
            at = html.indexOf(needle, end)
        }
    }

    private fun JSONObject.walk(visit: (String, JSONObject) -> Unit) {
        for (key in keys()) step(key, opt(key), visit)
    }

    private fun step(key: String, value: Any?, visit: (String, JSONObject) -> Unit) {
        when (value) {
            is JSONObject -> { visit(key, value); value.walk(visit) }
            is JSONArray -> for (i in 0 until value.length()) step("", value.opt(i), visit)
        }
    }

    private fun JSONArray.objects() = (0 until length()).mapNotNull { optJSONObject(it) }
    private fun Regex.first(text: String) = find(text)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
}
