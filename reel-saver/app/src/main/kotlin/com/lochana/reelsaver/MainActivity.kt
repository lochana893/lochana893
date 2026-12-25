package com.lochana.reelsaver

import android.Manifest
import android.content.ActivityNotFoundException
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
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lochana.reelsaver.core.Links
import com.lochana.reelsaver.core.Reel
import com.lochana.reelsaver.core.VideoOption
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { download() }
    private val askStorage = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) download() else toast("Storage permission is needed to save the file.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) openShared(intent)
        setContent {
            Theme {
                Screen(model, onPaste = ::paste, onDownload = ::requestDownload, onOpen = ::openFile, onShare = ::shareFile)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openShared(intent)
    }

    private fun openShared(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        if (DownloadService.busy) toast("Please wait for the current download to finish.") else model.open(text)
    }

    private fun paste() {
        val clip = getSystemService(ClipboardManager::class.java).primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        if (text.isNullOrBlank()) toast("Copy a video link first.") else model.open(text)
    }

    private fun requestDownload() {
        val missing = { p: String -> checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED }
        val prefs = getPreferences(MODE_PRIVATE)
        when {
            Build.VERSION.SDK_INT <= 28 && missing(Manifest.permission.WRITE_EXTERNAL_STORAGE) ->
                askStorage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            // Downloads work without notifications, so ask only once.
            Build.VERSION.SDK_INT >= 33 && missing(Manifest.permission.POST_NOTIFICATIONS) && !prefs.getBoolean("asked", false) -> {
                prefs.edit().putBoolean("asked", true).apply()
                askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            else -> download()
        }
    }

    private fun download() {
        val s = model.ui.value
        s.reel?.let { DownloadService.start(this, Request(it, s.selected)) }
    }

    private fun openFile(done: DownloadState.Done) = launch(
        Intent(Intent.ACTION_VIEW).setDataAndType(done.uri, done.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
    )

    private fun shareFile(done: DownloadState.Done) = launch(
        Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType(done.mime).putExtra(Intent.EXTRA_STREAM, done.uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            null,
        ),
    )

    private fun launch(intent: Intent) = try {
        startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        toast("No app on this phone can open the file.")
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
}

@Composable
private fun Theme(content: @Composable () -> Unit) {
    val colors = if (isSystemInDarkTheme()) darkColorScheme(
        primary = Color(0xFF7FD8C3), onPrimary = Color(0xFF00382D),
        background = Color(0xFF101413), surface = Color(0xFF101413),
        onBackground = Color(0xFFE0E4E1), onSurface = Color(0xFFE0E4E1), onSurfaceVariant = Color(0xFFB5BFBA),
        surfaceContainerHighest = Color(0xFF29322F), outline = Color(0xFF7E8A85), outlineVariant = Color(0xFF39433F),
    ) else lightColorScheme(
        primary = Color(0xFF0B5D4E), onPrimary = Color.White,
        background = Color(0xFFFAFCFA), surface = Color(0xFFFAFCFA),
        onBackground = Color(0xFF181D1B), onSurface = Color(0xFF181D1B), onSurfaceVariant = Color(0xFF4B5752),
        surfaceContainerHighest = Color(0xFFDDE6E1), outline = Color(0xFF74807B), outlineVariant = Color(0xFFCBD5D0),
    )
    MaterialTheme(colorScheme = colors) {
        Surface(Modifier.fillMaxSize(), color = colors.background, content = content)
    }
}

@Composable
private fun Screen(
    model: MainViewModel,
    onPaste: () -> Unit,
    onDownload: () -> Unit,
    onOpen: (DownloadState.Done) -> Unit,
    onShare: (DownloadState.Done) -> Unit,
) {
    val ui by model.ui.collectAsStateWithLifecycle()
    val download by DownloadService.state.collectAsStateWithLifecycle()
    val busy = download is DownloadState.Running || download is DownloadState.Saving

    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(
            Modifier.weight(1f).widthIn(max = 600.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Reel Saver", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(
                value = ui.link,
                onValueChange = model::setLink,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Video link") },
                singleLine = true,
                enabled = !busy,
                isError = ui.error != null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { model.open(ui.link) }),
            )
            ui.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = onPaste, enabled = !busy && !ui.loading, modifier = Modifier.weight(1f)) { Text("Paste link") }
                OutlinedButton(
                    onClick = { model.open(ui.link) },
                    enabled = !busy && !ui.loading && ui.link.isNotBlank(),
                    modifier = Modifier.weight(1f),
                ) { Text("Find video") }
            }
            val reel = ui.reel
            when {
                ui.loading -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                    Text(if (Links.isYouTube(ui.link)) "Finding the video. YouTube can take up to a minute…" else "Finding the video…")
                }
                reel != null -> {
                    Header(reel, ui)
                    Qualities(reel, ui.selected, !busy, model)
                }
                else -> Text(
                    "In Facebook, TikTok or YouTube, open a video, tap Share and choose Reel Saver. Or copy the link and tap Paste link.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (ui.reel != null || download !is DownloadState.Idle) {
            HorizontalDivider()
            Column(Modifier.widthIn(max = 600.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                Actions(download, ui.reel != null, onDownload, onOpen, onShare)
            }
        }
    }
}

@Composable
private fun Header(reel: Reel, ui: UiState) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        ui.thumbnail?.let {
            Image(
                it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.size(84.dp, 112.dp).clip(RoundedCornerShape(10.dp)),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(reel.title, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            val sec = Math.round(reel.durationSec)
            if (sec > 0) Text("%d:%02d".format(Locale.US, sec / 60, sec % 60), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Qualities(reel: Reel, selected: VideoOption?, enabled: Boolean, model: MainViewModel) {
    Column(Modifier.selectableGroup()) {
        Text("Quality", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 4.dp))
        reel.videos.forEach { v ->
            val note = if (model.canPlay(v)) "${v.codec.label} video" else "${v.codec.label} video, may not play on this phone"
            Option(v.label, note, reel.totalSize(v), v == selected, enabled) { model.select(v) }
        }
        reel.audio?.let {
            val note = if (it.bitrate > 0) "M4A, ${kbps(it.bitrate)}" else "M4A, original sound"
            Option("Sound only", note, if (it.insideVideo) 0 else reel.audioSize(), selected == null, enabled) { model.select(null) }
        }
        val sound = when {
            reel.audio?.insideVideo == true -> "Saved without the TikTok watermark, with the original sound. A logo that was already in the uploaded video stays."
            reel.audio != null -> "Every quality includes the best sound available for this video (${kbps(reel.audio!!.bitrate)} AAC), copied without any loss."
            reel.videos.any { it.separateAudio } -> "This video has no sound."
            else -> null
        }
        sound?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
private fun Option(title: String, note: String, bytes: Long, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 56.dp).padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null, enabled = enabled, modifier = Modifier.padding(8.dp))
        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (bytes > 0) Text(size(bytes), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Actions(
    state: DownloadState,
    hasReel: Boolean,
    onDownload: () -> Unit,
    onOpen: (DownloadState.Done) -> Unit,
    onShare: (DownloadState.Done) -> Unit,
) {
    val wide = Modifier.fillMaxWidth().heightIn(min = 52.dp)
    when (state) {
        DownloadState.Idle -> Button(onDownload, wide) { Text("Download") }
        is DownloadState.Running -> Row(verticalAlignment = Alignment.CenterVertically) {
            val percent = DownloadService.percent(state.done, state.total)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (state.total > 0) "Downloading $percent%" else "Downloading ${size(state.done)}")
                if (state.total > 0) LinearProgressIndicator({ percent / 100f }, Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            TextButton(DownloadService::cancel, Modifier.padding(start = 12.dp)) { Text("Cancel") }
        }
        DownloadState.Saving -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Saving…")
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        is DownloadState.Done -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val folder = if (state.mime.startsWith("video")) "Movies/ReelSaver" else "Music/ReelSaver"
            Text("Saved in $folder", modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (state.uri != Uri.EMPTY) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button({ onOpen(state) }, Modifier.weight(1f)) { Text("Open") }
                OutlinedButton({ onShare(state) }, Modifier.weight(1f)) { Text("Share") }
            }
        }
        is DownloadState.Failed -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(state.message, color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (hasReel) Button(onDownload, wide) { Text("Try again") }
        }
    }
}

private fun kbps(bits: Int) = "${Math.round(bits / 1000.0)} kbps"
private fun size(bytes: Long) =
    if (bytes >= 1_000_000) "%.1f MB".format(Locale.US, bytes / 1e6) else "${maxOf(1, bytes / 1000)} KB"
