package com.lochana.reelsaver

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.lochana.reelsaver.core.Choice
import com.lochana.reelsaver.core.Failure
import com.lochana.reelsaver.core.Http
import com.lochana.reelsaver.core.Images
import com.lochana.reelsaver.core.Links
import com.lochana.reelsaver.core.Mp4Joiner
import com.lochana.reelsaver.core.Reel
import com.lochana.reelsaver.core.ReelException
import com.lochana.reelsaver.core.ReelExtractor
import com.lochana.reelsaver.core.VideoOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore

data class Progress(val done: Long, val total: Long) {
    /** Sizes are estimates, so never claim 100% before the file is saved. */
    val percent get() = if (total <= 0) 0 else (done * 100 / total).toInt().coerceIn(0, 99)
}

/** Works through the waiting links, several at a time, also while the app is in the background. */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var saved = 0
    private var lastStart = 0
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        if (Build.VERSION.SDK_INT >= 26) {
            notifications.createNotificationChannel(
                NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val first = notification("Starting", null)
        if (Build.VERSION.SDK_INT >= 29) startForeground(RUNNING, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(RUNNING, first)
        Library.open(this)
        fill()
        return START_NOT_STICKY
    }

    /** Starts as many waiting items as there is room for, and stops the service once nothing is left. */
    private fun fill() {
        while (running.size < PARALLEL) {
            val item = Library.nextWaiting() ?: break
            set(item) { it.copy(status = Status.FINDING, detail = "") }
            val job = scope.launch(start = CoroutineStart.LAZY) { if (handle(item)) saved++ }
            running[item.id] = job
            job.invokeOnCompletion {
                scope.launch {
                    if (running[item.id] === job) running.remove(item.id)
                    mutableProgress.update { it - item.id }
                    fill()
                }
            }
            job.start()
        }
        if (running.isNotEmpty()) return showProgress(force = true)
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (saved > 0) {
            val text = if (saved == 1) "1 download saved" else "$saved downloads saved"
            notifications.notify(FINISHED, notification(text, null, ongoing = false))
        }
        saved = 0
        // Does nothing if another start is already on its way.
        stopSelf(lastStart)
    }

    private suspend fun handle(item: Item): Boolean {
        for (attempt in 1..ATTEMPTS) try {
            save(item)
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failure = (e as? ReelException)?.failure
            val passing = failure == Failure.BLOCKED || failure == Failure.NETWORK || e is IOException
            if (!passing || attempt == ATTEMPTS) {
                set(item) { it.copy(status = Status.FAILED, detail = explain(e)) }
                return false
            }
            set(item) { it.copy(status = Status.FINDING, detail = "") }
            delay(3000L * attempt)
        }
        return false
    }

    private suspend fun save(item: Item) {
        val dir = File(cacheDir, "download/${item.id}")
        try {
            val reel = Library.takeFound(item.id) ?: runInterruptible(Dispatchers.IO) { find(this, item.link) }
            if (reel.photos.isNotEmpty()) return savePhotos(item, reel, dir)
            val video = Choice.pick(reel, item.want, Playback::canPlay)
            set(item) { it.copy(status = Status.DOWNLOADING, title = reel.title, detail = video?.label ?: "Sound only") }

            val mime = if (video != null) "video/mp4" else "audio/mp4"
            val uri = runInterruptible(Dispatchers.IO) {
                dir.deleteRecursively()
                dir.mkdirs()
                val ready = fetch(item, reel, video, dir)
                Gallery.save(this, ready, fileName(reel, video), mime)
            }
            set(item) { it.copy(status = Status.DONE, uri = uri.toString(), mime = mime) }
        } finally {
            dir.deleteRecursively()
        }
    }

    private suspend fun savePhotos(item: Item, reel: Reel, dir: File) {
        set(item) { it.copy(status = Status.DOWNLOADING, title = reel.title, detail = reel.photoLabel) }
        val saved = runInterruptible(Dispatchers.IO) {
            dir.deleteRecursively()
            dir.mkdirs()
            val files = List(reel.photos.size) { File(dir, "photo$it") }
            Http.download(reel.photos.zip(files), reel.headers, connections()) {}
            val types = files.map(Images::type)
            files.mapIndexed { i, file ->
                Gallery.save(this, file, "${baseName(reel)}${if (files.size > 1) " ${i + 1}" else ""}.${types[i].first}", types[i].second)
            }
        }
        set(item) { it.copy(status = Status.DONE, uri = saved.joinToString("\n"), mime = "image/*") }
    }

    private fun fetch(item: Item, reel: Reel, video: VideoOption?, dir: File): File {
        val audio = if (video == null || video.separateAudio) reel.audio else null
        val total = video?.let(reel::totalSize) ?: reel.audioSize()
        var done = 0L
        var lastShown = 0L
        val urls = listOfNotNull(video?.url, audio?.url)
        val parts = List(urls.size) { File(dir, "part$it.mp4") }
        Http.download(urls.zip(parts), reel.headers, connections()) { n ->
            done += n
            val now = System.currentTimeMillis()
            if (now - lastShown > 400) {
                lastShown = now
                mutableProgress.update { it + (item.id to Progress(done, total)) }
                showProgress()
            }
        }
        set(item) { it.copy(status = Status.SAVING) }
        if (video?.separateAudio == false) return parts.single()
        return File(dir, "joined.mp4").also {
            if (audio?.insideVideo == true) Mp4Joiner.extractSound(parts.single(), it) else Mp4Joiner.join(parts, it)
        }
    }

    /** Many downloads at once would otherwise open so many connections that each of them crawls. */
    private fun connections() = if (running.size > 2) 3 else 6

    private var lastNotified = 0L

    @Synchronized
    private fun showProgress(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotified < 700) return
        lastNotified = now
        val items = Library.items.value
        val active = items.filter { it.active }
        val waiting = items.count { it.status == Status.WAITING }
        val text = active.singleOrNull()?.title?.takeIf { waiting == 0 && it.isNotEmpty() }
            ?: ("${active.size} downloading" + if (waiting > 0) ", $waiting waiting" else "")
        notifications.notify(RUNNING, notification(text, active.singleOrNull()?.let { progress.value[it.id] }))
    }

    private fun set(item: Item, change: (Item) -> Item) = Library.update(item.id, change)

    /** Android 15+ limits how long this kind of service may run per day; the rest waits for the next opening. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        running.keys.forEach { id -> Library.update(id) { if (it.active) it.copy(status = Status.WAITING) else it } }
        running.clear()
        mutableProgress.value = emptyMap()
        super.onDestroy()
    }

    private fun fileName(reel: Reel, video: VideoOption?) = "${baseName(reel)} ${video?.let { "${it.label}.mp4" } ?: "audio.m4a"}"

    private fun baseName(reel: Reel): String {
        val title = reel.title.replace(Regex("""[\\/:*?"<>|\p{Cntrl}#%]"""), " ").replace(Regex("""\s+"""), " ").trim()
        // Cut by whole characters so that an emoji is never split in half.
        val short = if (title.codePointCount(0, title.length) <= 40) title
        else title.substring(0, title.offsetByCodePoints(0, 40)).trim()
        return "${short.trimStart('.').ifEmpty { "Reel" }} ${reel.id}"
    }

    private fun notification(text: String, progress: Progress?, ongoing: Boolean = true): Notification {
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        b.setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .setOnlyAlertOnce(true)
            .setContentIntent(
                PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
            )
        if (ongoing) b.setProgress(100, progress?.percent ?: 0, progress == null || progress.total <= 0)
        return b.build()
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val RUNNING = 1
        private const val FINISHED = 2

        private const val PARALLEL = 5
        private const val ATTEMPTS = 3

        private val running = ConcurrentHashMap<Long, Job>()
        private val mutableProgress = MutableStateFlow<Map<Long, Progress>>(emptyMap())
        /** Progress of the items being downloaded, by id. */
        val progress: StateFlow<Map<Long, Progress>> = mutableProgress

        /** Facebook pages are so large that reading many at once could use up the memory. */
        private val facebook = Semaphore(2)

        fun start(context: Context) {
            if (Library.nextWaiting() == null) return
            val intent = Intent(context, DownloadService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
        }

        /** Takes an item off the list, stopping it if it is under way. A saved file stays on the phone. */
        fun remove(id: Long) {
            Library.remove(id)
            running[id]?.cancel()
        }

        fun find(context: Context, link: String): Reel {
            if (Links.isYouTube(link)) return YtDlp.load(context, link)
            if (Links.isFacebook(link)) {
                facebook.acquire()
                try {
                    return ReelExtractor.load(link)
                } finally {
                    facebook.release()
                }
            }
            return try {
                ReelExtractor.load(link)
            } catch (e: ReelException) {
                // yt-dlp is much slower, but is kept up to date with TikTok's changes.
                if (e.failure != Failure.BLOCKED) throw e
                YtDlp.load(context, link)
            }
        }
    }
}
