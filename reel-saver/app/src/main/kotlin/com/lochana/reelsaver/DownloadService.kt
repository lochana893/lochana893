package com.lochana.reelsaver

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import com.lochana.reelsaver.core.AudioTrack
import com.lochana.reelsaver.core.Http
import com.lochana.reelsaver.core.Mp4Joiner
import com.lochana.reelsaver.core.Reel
import com.lochana.reelsaver.core.VideoOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

/** What to save: a picture quality, or only the sound when [video] is null. */
class Request(val reel: Reel, val video: VideoOption?) {
    val audio: AudioTrack? get() = if (video == null || video.separateAudio) reel.audio else null
}

sealed interface DownloadState {
    data object Idle : DownloadState
    data class Running(val done: Long, val total: Long) : DownloadState
    data object Saving : DownloadState
    data class Done(val uri: Uri, val mime: String) : DownloadState
    data class Failed(val message: String) : DownloadState
}

/** Runs the download as a foreground service so that it survives leaving the app. */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT >= 26) {
            notifications.createNotificationChannel(
                NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val first = notification("Starting download", 0, 0)
        if (Build.VERSION.SDK_INT >= 29) startForeground(RUNNING, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(RUNNING, first)

        val request = pending
        pending = null
        if (request != null && job?.isActive != true) job = scope.launch { run(request) }
        else if (job?.isActive != true) stopSelf()
        return START_NOT_STICKY
    }

    private fun run(request: Request) {
        val dir = File(cacheDir, "download").apply { deleteRecursively(); mkdirs() }
        val result = try {
            val reel = request.reel
            val total = request.video?.let(reel::totalSize) ?: reel.audioSize()
            var done = 0L
            var lastShown = 0L
            val onBytes = { n: Int ->
                scope.ensureActive()
                if (cancelled) throw CancellationException()
                done += n
                val now = System.currentTimeMillis()
                if (now - lastShown > 250) {
                    lastShown = now
                    mutableState.value = DownloadState.Running(done, total)
                    notifications.notify(RUNNING, notification("Downloading", done, total))
                }
            }
            val parts = listOfNotNull(request.video?.url, request.audio?.url).mapIndexed { i, _ -> File(dir, "part$i.mp4") }
            Http.download(listOfNotNull(request.video?.url, request.audio?.url).zip(parts), reel.headers, onBytes)
            mutableState.value = DownloadState.Saving
            val ready = if (request.video?.separateAudio == false) parts.single()
            else File(dir, "joined.mp4").also {
                if (request.audio?.insideVideo == true) Mp4Joiner.extractSound(parts.single(), it) else Mp4Joiner.join(parts, it)
            }
            if (cancelled) throw CancellationException()

            val mime = if (request.video != null) "video/mp4" else "audio/mp4"
            val uri = Gallery.save(this, ready, fileName(request), mime)
            notifications.notify(FINISHED, notification("Saved to your phone", 0, 0, ongoing = false))
            DownloadState.Done(uri, mime)
        } catch (e: CancellationException) {
            DownloadState.Idle
        } catch (e: Exception) {
            DownloadState.Failed(
                "Download failed. Check your connection and free space, then try again.\n(${e.message ?: e.javaClass.simpleName})",
            )
        } finally {
            dir.deleteRecursively()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        // Last, so that the next download can only start once this one has fully cleaned up.
        mutableState.value = result
    }

    /** Android 15+ limits how long this kind of service may run per day. */
    override fun onTimeout(startId: Int, fgsType: Int) = cancel()

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun fileName(r: Request): String {
        val title = r.reel.title.replace(Regex("""[\\/:*?"<>|\p{Cntrl}#%]"""), " ").replace(Regex("""\s+"""), " ").trim()
        // Cut by whole characters so that an emoji is never split in half.
        val short = if (title.codePointCount(0, title.length) <= 40) title
        else title.substring(0, title.offsetByCodePoints(0, 40)).trim()
        val tail = r.video?.let { "${it.label}.mp4" } ?: "audio.m4a"
        return "${short.trimStart('.').ifEmpty { "Reel" }} ${r.reel.id} $tail"
    }

    private fun notification(text: String, done: Long, total: Long, ongoing: Boolean = true): Notification {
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
        if (ongoing) b.setProgress(100, percent(done, total), total <= 0)
        return b.build()
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val RUNNING = 1
        private const val FINISHED = 2

        @Volatile private var pending: Request? = null
        @Volatile private var cancelled = false
        private val mutableState = MutableStateFlow<DownloadState>(DownloadState.Idle)
        val state: StateFlow<DownloadState> = mutableState

        val busy get() = state.value is DownloadState.Running || state.value is DownloadState.Saving

        fun start(context: Context, request: Request) {
            if (busy) return
            cancelled = false
            pending = request
            mutableState.value = DownloadState.Running(0, 0)
            val intent = Intent(context, DownloadService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
        }

        fun cancel() { cancelled = true }

        fun clear() { if (!busy) mutableState.value = DownloadState.Idle }

        /** Sizes are estimates, so never claim 100% before the file is saved. */
        fun percent(done: Long, total: Long) = if (total <= 0) 0 else (done * 100 / total).toInt().coerceIn(0, 99)
    }
}
