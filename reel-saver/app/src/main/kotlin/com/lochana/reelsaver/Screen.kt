package com.lochana.reelsaver

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lochana.reelsaver.core.Choice
import com.lochana.reelsaver.core.Links
import com.lochana.reelsaver.core.Reel
import com.lochana.reelsaver.core.VideoOption
import java.util.Locale

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val colors = if (isSystemInDarkTheme()) darkColorScheme(
        primary = Color(0xFF7FD8C3), onPrimary = Color(0xFF00382D),
        secondaryContainer = Color(0xFF1F4A41), onSecondaryContainer = Color(0xFFCDEBE2),
        background = Color(0xFF101413), surface = Color(0xFF101413),
        onBackground = Color(0xFFE0E4E1), onSurface = Color(0xFFE0E4E1), onSurfaceVariant = Color(0xFFB5BFBA),
        surfaceContainerHighest = Color(0xFF29322F), outline = Color(0xFF7E8A85), outlineVariant = Color(0xFF39433F),
    ) else lightColorScheme(
        primary = Color(0xFF0B5D4E), onPrimary = Color.White,
        secondaryContainer = Color(0xFFCBE6DD), onSecondaryContainer = Color(0xFF0A3B32),
        background = Color(0xFFFAFCFA), surface = Color(0xFFFAFCFA),
        onBackground = Color(0xFF181D1B), onSurface = Color(0xFF181D1B), onSurfaceVariant = Color(0xFF4B5752),
        surfaceContainerHighest = Color(0xFFDDE6E1), outline = Color(0xFF74807B), outlineVariant = Color(0xFFCBD5D0),
    )
    MaterialTheme(colorScheme = colors) {
        Surface(Modifier.fillMaxSize(), color = colors.background, content = content)
    }
}

@Composable
fun Screen(
    model: MainViewModel,
    onLinks: (String) -> Unit,
    onPaste: () -> Unit,
    onDownload: () -> Unit,
    onRetry: (Item) -> Unit,
    onOpen: (Item) -> Unit,
    onShare: (Item) -> Unit,
) {
    val ui by model.ui.collectAsStateWithLifecycle()
    val list by Library.items.collectAsStateWithLifecycle()

    Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 600.dp).fillMaxWidth().padding(horizontal = 20.dp)) {
        // Stays in place while the list scrolls, so that the keyboard stays open too.
        Column(Modifier.padding(top = 20.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Reel Saver", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
            LinkBox(ui, model, onLinks)
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            item(key = "top") {
                Column(Modifier.padding(top = 6.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Buttons(ui, model, onPaste)
                    AutoSettings(ui, model)
                    if (ui.loading) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                        Text(if (Links.isYouTube(ui.link)) "Looking it up. YouTube can take up to a minute…" else "Looking it up…")
                    }
                    ui.reel?.let {
                        Header(it, ui)
                        if (it.photos.isEmpty()) Qualities(it, ui.selected, model)
                        else Text("${it.photoLabel}, saved in full size", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(onDownload, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Download") }
                    }
                }
            }
            if (list.isNotEmpty()) item(key = "title") {
                val waiting = list.count { it.status == Status.WAITING }
                Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Downloads", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    if (waiting > 0) Text("$waiting waiting", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(list, key = { it.id }) { item ->
                HorizontalDivider()
                Download(item, onRetry, onOpen, onShare)
            }
        }
        }
    }
}

@Composable
private fun LinkBox(ui: UiState, model: MainViewModel, onLinks: (String) -> Unit) {
    if (ui.auto) AutoBox(onLinks) else OutlinedTextField(
        value = ui.text,
        onValueChange = model::type,
        modifier = Modifier.fillMaxWidth(),
        label = { Text("Link") },
        singleLine = true,
        isError = ui.isError && ui.message != null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { model.find(ui.text) }),
    )
    ui.message?.let {
        Text(
            it, color = if (ui.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

@Composable
private fun AutoBox(onLinks: (String) -> Unit) {
    val send by rememberUpdatedState(onLinks)
    val colors = MaterialTheme.colorScheme
    AndroidView(
        factory = { LinkField(it) { text -> send(text) }.apply { hint = "Tap here to add links"; textSize = 16f } },
        modifier = Modifier.fillMaxWidth().border(1.dp, colors.outline, RoundedCornerShape(4.dp)).heightIn(min = 56.dp).padding(horizontal = 12.dp),
        update = {
            it.setTextColor(colors.onSurface.toArgb())
            it.setHintTextColor(colors.onSurfaceVariant.toArgb())
        },
    )
}

@Composable
private fun Buttons(ui: UiState, model: MainViewModel, onPaste: () -> Unit) {
    if (ui.auto) Text(
        "The link you copied last is added when you open the app. For older ones, tap the box, open the clipboard on your keyboard and tap the links one by one.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(onPaste, Modifier.weight(1f), enabled = !ui.loading) { Text("Paste link") }
        if (!ui.auto) OutlinedButton(
            { model.find(ui.text) }, Modifier.weight(1f), enabled = !ui.loading && ui.text.isNotBlank(),
        ) { Text("Find") }
    }
}

@Composable
private fun AutoSettings(ui: UiState, model: MainViewModel) {
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(ui.auto, role = Role.Switch, onValueChange = model::setAuto),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Download automatically", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(
                    if (ui.auto) "Every link starts by itself" else "Look at each link before downloading",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(ui.auto, onCheckedChange = null)
        }
        if (ui.auto) Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((want, name) in listOf(Choice.BEST to "Best quality", Choice.SMALL to "Small file", Choice.SOUND to "Sound only")) {
                FilterChip(ui.want == want, onClick = { model.setWant(want) }, label = { Text(name) })
            }
        }
    }
}

@Composable
private fun Download(item: Item, onRetry: (Item) -> Unit, onOpen: (Item) -> Unit, onShare: (Item) -> Unit) {
    val site = when {
        Links.isTikTok(item.link) -> "TikTok"
        Links.isYouTube(item.link) -> "YouTube"
        Links.isFacebook(item.link) -> "Facebook"
        else -> null
    }
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp)) {
        Text(
            item.title.ifEmpty { item.link.removePrefix("https://") },
            style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        val about = listOfNotNull(site, item.detail.takeIf { it.isNotEmpty() && item.status != Status.FAILED })
        when (item.status) {
            Status.WAITING -> Text((about + "Waiting").joinToString(", "), color = quiet)
            Status.FINDING -> Working((about + "Looking it up…").joinToString(", "), null)
            Status.DOWNLOADING -> {
                val p by DownloadService.progress.collectAsStateWithLifecycle()
                val known = p[item.id]?.takeIf { it.total > 0 }
                Working((about + (known?.let { "${it.percent}%" } ?: "Downloading")).joinToString(", "), known?.let { it.percent / 100f })
            }
            Status.SAVING -> Working((about + "Saving…").joinToString(", "), null)
            Status.DONE -> Text((about + "Saved").joinToString(", "), color = quiet)
            Status.FAILED -> Text(item.detail, color = MaterialTheme.colorScheme.error)
        }
        Row {
            if (item.status == Status.DONE) {
                TextButton({ onOpen(item) }) { Text("Open") }
                TextButton({ onShare(item) }) { Text("Share") }
            }
            if (item.status == Status.FAILED && item.link.isNotEmpty()) TextButton({ onRetry(item) }) { Text("Try again") }
            val finished = item.status == Status.DONE || item.status == Status.FAILED
            TextButton({ DownloadService.remove(item.id) }) { Text(if (finished) "Remove from list" else "Cancel") }
        }
    }
}

@Composable
private fun Working(text: String, fraction: Float?) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
    if (fraction != null) LinearProgressIndicator({ fraction }, Modifier.fillMaxWidth())
    else LinearProgressIndicator(Modifier.fillMaxWidth())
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
private fun Qualities(reel: Reel, selected: VideoOption?, model: MainViewModel) {
    Column(Modifier.selectableGroup()) {
        Text("Quality", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 4.dp))
        reel.videos.forEach { v ->
            val note = if (Playback.canPlay(v)) "${v.codec.label} video" else "${v.codec.label} video, may not play on this phone"
            Option(v.label, note, reel.totalSize(v), v == selected) { model.select(v) }
        }
        reel.audio?.let {
            val note = if (it.bitrate > 0) "M4A, ${kbps(it.bitrate)}" else "M4A, original sound"
            Option("Sound only", note, if (it.insideVideo) 0 else reel.audioSize(), selected == null) { model.select(null) }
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
private fun Option(title: String, note: String, bytes: Long, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 56.dp).padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null, modifier = Modifier.padding(8.dp))
        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (bytes > 0) Text(size(bytes), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun kbps(bits: Int) = "${Math.round(bits / 1000.0)} kbps"
private fun size(bytes: Long) =
    if (bytes >= 1_000_000) "%.1f MB".format(Locale.US, bytes / 1e6) else "${maxOf(1, bytes / 1000)} KB"
