package com.lochana.reelsaver

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import com.lochana.reelsaver.core.Links

class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()
    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { DownloadService.start(this) }
    private val askStorage = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) DownloadService.start(this) else toast("Storage permission is needed to save files.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        Library.open(this)
        if (savedInstanceState == null) openShared(intent)
        // Carries on with links that were still waiting when the app was closed.
        if (Library.nextWaiting() != null) startDownloads()
        setContent {
            AppTheme {
                Screen(
                    model,
                    onLinks = { if (model.add(it)) startDownloads() },
                    onPaste = ::paste,
                    onDownload = { if (model.addChosen()) startDownloads() },
                    onRetry = ::retry,
                    onOpen = ::openFile,
                    onShare = ::shareFile,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openShared(intent)
    }

    /** Android lets an app read the clipboard only while its window has focus. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && model.ui.value.auto) takeCopiedLink()
    }

    private val clipboard get() = getSystemService(ClipboardManager::class.java)

    private fun takeCopiedLink() {
        val about = clipboard.primaryClipDescription ?: return
        if (!about.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) && !about.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML)) return
        // Look at each copied text once only.
        if (Build.VERSION.SDK_INT >= 26) {
            if (about.timestamp == prefs.getLong("clip", 0)) return
            prefs.edit().putLong("clip", about.timestamp).apply()
        }
        val text = copiedText() ?: return
        val fresh = Links.findAll(text).filterNot(Library::has)
        if (fresh.isNotEmpty() && model.add(fresh.joinToString(" "))) startDownloads()
    }

    private fun copiedText(): String? =
        clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.takeIf { it.isNotBlank() }

    private fun openShared(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND) return
        handle(intent.getStringExtra(Intent.EXTRA_TEXT) ?: return)
    }

    private fun paste() = copiedText()?.let(::handle) ?: toast("Copy a link first.")

    private fun handle(text: String) {
        if (!model.ui.value.auto) model.find(text) else if (model.add(text)) startDownloads()
    }

    private fun retry(item: Item) {
        Library.update(item.id) { it.copy(status = Status.WAITING, detail = "") }
        startDownloads()
    }

    private fun startDownloads() {
        val missing = { p: String -> checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED }
        when {
            Build.VERSION.SDK_INT <= 28 && missing(Manifest.permission.WRITE_EXTERNAL_STORAGE) ->
                askStorage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            // Downloads work without notifications, so ask only once.
            Build.VERSION.SDK_INT >= 33 && missing(Manifest.permission.POST_NOTIFICATIONS) && !prefs.getBoolean("asked", false) -> {
                prefs.edit().putBoolean("asked", true).apply()
                askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            else -> DownloadService.start(this)
        }
    }

    private fun exists(item: Item): Boolean {
        val there = runCatching { contentResolver.openFileDescriptor(Uri.parse(item.uris.first()), "r")?.use { true } }.getOrNull() == true
        if (!there) {
            toast("This file is no longer on the phone.")
            if (item.link.isNotEmpty()) {
                Library.update(item.id) { it.copy(status = Status.FAILED, detail = "This file is no longer on the phone.") }
            } else Library.remove(item.id)
        }
        return there
    }

    private fun openFile(item: Item) {
        if (exists(item)) launch(
            Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(item.uris.first()), item.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
        )
    }

    private fun shareFile(item: Item) {
        if (!exists(item)) return
        val uris = ArrayList(item.uris.map(Uri::parse))
        val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.first())
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        // Without this the receiving app may be allowed to read only the first photo.
        send.clipData = ClipData.newRawUri(null, uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        launch(Intent.createChooser(send.setType(item.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
    }

    private fun launch(intent: Intent) = try {
        startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        toast("No app on this phone can open the file.")
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
}
