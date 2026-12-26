package com.lochana.reelsaver

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.lochana.reelsaver.core.Links
import com.lochana.reelsaver.core.Reel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class Status { WAITING, FINDING, DOWNLOADING, SAVING, DONE, FAILED }

data class Item(
    val id: Long,
    val link: String,
    /** Identifies the video, so that one copied twice is not downloaded twice. */
    val key: String,
    val want: String,
    val title: String = "",
    val status: Status = Status.WAITING,
    val detail: String = "",
    /** Several photos are separated by line breaks. */
    val uri: String = "",
    val mime: String = "",
) {
    val uris get() = uri.lines()
    val active get() = status == Status.FINDING || status == Status.DOWNLOADING || status == Status.SAVING
}

/** The download queue and history, newest first. Survives restarts. */
object Library {
    private const val LIMIT = 300
    const val MAY_IMPROVE = "The site didn't send the"
    private lateinit var file: File
    private val mutable = MutableStateFlow<List<Item>>(emptyList())
    val items: StateFlow<List<Item>> = mutable

    /** Lookups already done on screen, so that the download need not repeat them. */
    private val found = HashMap<Long, Reel>()

    @Synchronized
    fun open(context: Context) {
        if (::file.isInitialized) return
        file = File(context.filesDir, "library.json")
        if (file.exists()) {
            mutable.value = runCatching { read(file.readText()) }.getOrDefault(emptyList())
            // A new version may well manage what the last one could not, so give those links another go.
            val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            val version = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
            if (prefs.getLong("version", 0) != version) {
                prefs.edit().putLong("version", version).apply()
                mutable.value = items.value.map { if (it.status == Status.FAILED && MAY_IMPROVE in it.detail) it.copy(status = Status.WAITING, detail = "") else it }
                save()
            }
        } else {
            mutable.value = runCatching { earlierDownloads(context) }.getOrDefault(emptyList())
            save()
        }
    }

    fun has(link: String) = Links.key(link).let { key -> items.value.any { it.key == key || it.link == link } }

    /** Returns false if the video is already in the list. */
    @Synchronized
    fun add(link: String, want: String, reel: Reel? = null): Boolean {
        val key = reel?.id ?: Links.key(link)
        // The same video may be wanted again in another quality, but not twice at the same time.
        if (items.value.any { (it.key == key || it.link == link) && (it.want == want || reel == null) && it.status != Status.FAILED }) return false
        val id = (items.value.maxOfOrNull { it.id } ?: 0) + 1
        if (reel != null) found[id] = reel
        val kept = items.value.filterNot { it.status == Status.FAILED && it.key == key && it.want == want }
        mutable.value = (listOf(Item(id, link, key, want, title = reel?.title.orEmpty())) + kept).take(LIMIT)
        save()
        return true
    }

    @Synchronized fun takeFound(id: Long): Reel? = found.remove(id)

    /** Oldest first, so links download in the order they were added. */
    fun nextWaiting(): Item? = items.value.lastOrNull { it.status == Status.WAITING }

    @Synchronized
    fun update(id: Long, change: (Item) -> Item) {
        mutable.value = items.value.map { if (it.id == id) change(it) else it }
        save()
    }

    @Synchronized
    fun remove(id: Long) {
        mutable.value = items.value.filterNot { it.id == id }
        found.remove(id)
        save()
    }

    private fun save() {
        val list = JSONArray()
        items.value.forEach {
            list.put(
                JSONObject().put("id", it.id).put("link", it.link).put("key", it.key).put("want", it.want)
                    .put("title", it.title).put("status", it.status.name).put("detail", it.detail)
                    .put("uri", it.uri).put("mime", it.mime),
            )
        }
        runCatching {
            val next = File(file.path + ".new")
            next.writeText(list.toString())
            next.renameTo(file)
        }
    }

    private fun read(text: String): List<Item> {
        val list = JSONArray(text)
        return (0 until list.length()).map { i ->
            val o = list.getJSONObject(i)
            val status = Status.valueOf(o.getString("status"))
            Item(
                o.getLong("id"), o.getString("link"), o.getString("key"), o.getString("want"), o.getString("title"),
                // Whatever was under way when the app was closed starts again.
                if (status == Status.DONE || status == Status.FAILED) status else Status.WAITING,
                o.getString("detail"), o.getString("uri"), o.getString("mime"),
            )
        }
    }

    /** Lists files saved by app versions that kept no history. Android shows an app its own files without permission. */
    private fun earlierDownloads(context: Context): List<Item> {
        if (Build.VERSION.SDK_INT < 29) return emptyList()
        val name = Regex("""(.*) (\S+) (\S+)\.(mp4|m4a)""")
        val out = ArrayList<Pair<Long, Item>>()
        for (collection in listOf(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)) {
            context.contentResolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.MIME_TYPE),
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?", arrayOf("%/${Gallery.FOLDER}/"), null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val m = name.matchEntire(c.getString(1) ?: continue) ?: continue
                    val (title, key, label, ext) = m.destructured
                    out += c.getLong(2) to Item(
                        0, "", key, "", title, Status.DONE, if (ext == "m4a") "Sound only" else label,
                        Uri.withAppendedPath(collection, c.getString(0)).toString(),
                        if (ext == "m4a") "audio/mp4" else "video/mp4",
                    )
                }
            }
        }
        return out.sortedBy { it.first }.mapIndexed { i, (_, item) -> item.copy(id = i + 1L) }.reversed()
    }
}
