package com.lochana.reelsaver

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Puts finished files where the phone's gallery and music apps look for them. */
object Gallery {
    private const val FOLDER = "ReelSaver"

    fun save(context: Context, file: File, name: String, mime: String): Uri {
        val video = mime.startsWith("video")
        val parent = if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_MUSIC
        return if (Build.VERSION.SDK_INT >= 29) saveModern(context, file, name, mime, video, parent)
        else saveLegacy(context, file, name, mime, parent)
    }

    @androidx.annotation.RequiresApi(29)
    private fun saveModern(context: Context, file: File, name: String, mime: String, video: Boolean, parent: String): Uri {
        val resolver = context.contentResolver
        val target = if (video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$parent/$FOLDER")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(target, values) ?: throw IOException("Could not create the file")
        try {
            (resolver.openOutputStream(uri) ?: throw IOException("Could not open the file")).use { out ->
                file.inputStream().use { it.copyTo(out, 256 * 1024) }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    @Suppress("DEPRECATION")
    private fun saveLegacy(context: Context, file: File, name: String, mime: String, parent: String): Uri {
        val dir = File(Environment.getExternalStoragePublicDirectory(parent), FOLDER)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Storage permission is needed")
        var target = File(dir, name)
        var n = 1
        while (target.exists()) target = File(dir, "${name.substringBeforeLast('.')} (${n++}).${name.substringAfterLast('.')}")
        file.copyTo(target)
        var uri: Uri? = null
        val scanned = CountDownLatch(1)
        MediaScannerConnection.scanFile(context, arrayOf(target.path), arrayOf(mime)) { _, u -> uri = u; scanned.countDown() }
        scanned.await(15, TimeUnit.SECONDS)
        return uri ?: Uri.EMPTY
    }
}
