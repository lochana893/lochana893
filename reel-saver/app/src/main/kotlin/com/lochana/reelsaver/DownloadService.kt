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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.File

data class Progress(val done: Long, val total: Long) {
    /** Sizes are estimates, so never claim 100% before the file is saved. */
    val percent get() = if (total <= 0) 0 else (done * 100 / total).toInt().coerceIn(0, 99)
}

/** Works through the waiting links one by one, also while the app is in the background. */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var worker: Job? = null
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
        if (worker?.isActive != true) worker = scope.launch { work() }
        return START_NOT_STICKY
    }

    private suspend fun work() {
        var saved = 0
        while (true) {
            val item = Library.nextWaiting() ?: break
            val job = scope.launch { if (handle(item)) saved++ }
            current = item.id to job
            job.join()
            current = null
            mutableProgress.value = null
        }
        worker = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (saved > 0) {
            val text = if (saved == 1) "1 download saved" else "$saved downloads saved"
            notifications.notify(FINISHED, notification(text, null, ongoing = false))
        }
        // Does nothing if another start is already on its way.
        stopSelf(lastStart)
    }

    private suspend fun handle(item: Item): Boolean {
        val dir = File(cacheDir, "download")
        try {
            set(item) { it.copy(status = Status.FINDING, detail = "") }
            notifications.notify(RUNNING, notification("Looking up the link", null))
            val reel = Library.takeFound(item.id) ?: runInterruptible(Dispatchers.IO) { find(this, item.link) }
            if (reel.photos.isNotEmpty()) return savePhotos(item, reel, dir)
            val video = Choice.pick(reel, item.want, Playback::canPlay)
            val label = video?.label ?: "Sound only"
            set(item) { it.copy(status = Status.DOWNLOADING, title = reel.title, detail = label) }

            val mime = if (video != null) "video/mp4" else "audio/mp4"
            val uri = runInterruptible(Dispatchers.IO) {
                dir.deleteRecursively()
                dir.mkdirs()
                val ready = fetch(item, reel, video, dir)
                Gallery.save(this, ready, fileName(reel, video), mime)
            }
            set(item) { it.copy(status = Status.DONE, uri = uri.toString(), mime = mime) }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            set(item) { it.copy(status = Status.FAILED, detail = explain(e)) }
        } finally {
            dir.deleteRecursively()
        }
        return false
    }

    private suspend fun savePhotos(item: Item, reel: Reel, dir: File): Boolean {
        set(item) { it.copy(status = Status.DOWNLOADING, title = reel.title, detail = reel.photoLabel) }
        notifications.notify(RUNNING, notification(reel.title, null))
        val saved = runInterruptible(Dispatchers.IO) {
            dir.deleteRecursively()
            dir.mkdirs()
            val files = List(reel.photos.size) { File(dir, "photo$it") }
            Http.download(reel.photos.zip(files), reel.headers) {}
            val types = files.map(Images::type)
            files.mapIndexed { i, file ->
                Gallery.save(this, file, "${baseName(reel)}${if (files.size > 1) " ${i + 1}" else ""}.${types[i].first}", types[i].second)
            }
        }
        set(item) { it.copy(status = Status.DONE, uri = saved.joinToString("\n"), mime = "image/*") }
        return true
    }

    private fun fetch(item: Item, reel: Reel, video: VideoOption?, dir: File): File {
        val audio = if (video == null || video.separateAudio) reel.audio else null
        val total = video?.let(reel::totalSize) ?: reel.audioSize()
        var done = 0L
        var lastShown = 0L
        val urls = listOfNotNull(video?.url, audio?.url)
        val parts = List(urls.size) { File(dir, "part$it.mp4") }
        Http.download(urls.zip(parts), reel.headers) { n ->
            done += n
            val now = System.currentTimeMillis()
            if (now - lastShown > 400) {
                lastShown = now
                val p = Progress(done, total)
                mutableProgress.value = p
                notifications.notify(RUNNING, notification(reel.title, p))
            }
        }
        set(item) { it.copy(status = Status.SAVING) }
        if (video?.separateAudio == false) return parts.single()
        return File(dir, "joined.mp4").also {
            if (audio?.insideVideo == true) Mp4Joiner.extractSound(parts.single(), it) else Mp4Joiner.join(parts, it)
        }
    }

    private fun set(item: Item, change: (Item) -> Item) = Library.update(item.id, change)

    /** Android 15+ limits how long this kind of service may run per day; the rest waits for the next opening. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        current?.first?.let { id -> Library.update(id) { if (it.active) it.copy(status = Status.WAITING) else it } }
        current = null
        mutableProgress.value = null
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

        private var current: Pair<Long, Job>? = null
        private val mutableProgress = MutableStateFlow<Progress?>(null)
        /** Progress of the one item being downloaded. */
        val progress: StateFlow<Progress?> = mutableProgress

        fun start(context: Context) {
            if (Library.nextWaiting() == null) return
            val intent = Intent(context, DownloadService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
        }

        /** Takes an item off the list, stopping it if it is under way. A saved file stays on the phone. */
        fun remove(id: Long) {
            Library.remove(id)
            current?.takeIf { it.first == id }?.second?.cancel()
        }

        fun find(context: Context, link: String): Reel {
            if (Links.isYouTube(link)) return YtDlp.load(context, link)
            return try {
                ReelExtractor.load(link)
            } catch (e: ReelException) {
                // TikTok shows some visitors a "please wait" check first, which yt-dlp can get past.
                if (!Links.isTikTok(link) || e.failure != Failure.BLOCKED) throw e
                YtDlp.load(context, link)
            }
        }
    }
}
