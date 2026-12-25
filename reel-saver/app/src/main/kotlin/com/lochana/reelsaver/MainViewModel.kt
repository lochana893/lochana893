package com.lochana.reelsaver

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lochana.reelsaver.core.Choice
import com.lochana.reelsaver.core.Http
import com.lochana.reelsaver.core.Links
import com.lochana.reelsaver.core.Reel
import com.lochana.reelsaver.core.VideoOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

data class UiState(
    val auto: Boolean = true,
    /** The quality used for automatic downloads. */
    val want: String = Choice.BEST,
    val text: String = "",
    /** Good or bad news about the links just added. */
    val message: String? = null,
    val isError: Boolean = false,
    val loading: Boolean = false,
    val link: String = "",
    val reel: Reel? = null,
    val thumbnail: Bitmap? = null,
    /** Null means "sound only". */
    val selected: VideoOption? = null,
)

class MainViewModel(private val app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    val ui = MutableStateFlow(
        UiState(auto = prefs.getBoolean("auto", true), want = prefs.getString("want", null) ?: Choice.BEST),
    )
    private var job: Job? = null

    init { Library.open(app) }

    fun setAuto(on: Boolean) {
        prefs.edit().putBoolean("auto", on).apply()
        job?.cancel()
        ui.value = UiState(auto = on, want = ui.value.want)
    }

    fun setWant(want: String) {
        prefs.edit().putString("want", want).apply()
        ui.update { it.copy(want = want) }
    }

    fun select(v: VideoOption?) = ui.update { it.copy(selected = v) }

    /** Returns true if something was added to the queue. */
    fun type(text: String): Boolean {
        val pasted = text.length - ui.value.text.length >= 10
        // A link tapped in the keyboard's clipboard arrives in one go; the box then empties for the next one.
        if (ui.value.auto && pasted && Links.findAll(text).isNotEmpty()) return add(text)
        ui.update { it.copy(text = text, message = null) }
        return false
    }

    fun add(text: String): Boolean {
        val links = Links.findAll(text)
        if (links.isEmpty()) {
            say("That doesn't look like a Facebook, TikTok or YouTube video link.", error = true)
            return false
        }
        val added = links.count { Library.add(it, ui.value.want) }
        ui.update { it.copy(text = "") }
        say(
            when {
                added == 0 -> if (links.size == 1) "This video is already in your list." else "These videos are already in your list."
                added == 1 -> "Added 1 video."
                else -> "Added $added videos."
            },
        )
        return added > 0
    }

    private fun say(message: String, error: Boolean = false) = ui.update { it.copy(message = message, isError = error) }

    /** Looks a video up so that the user can choose its quality. */
    fun find(text: String) {
        val link = Links.find(text)
        if (link == null) {
            say("That doesn't look like a Facebook, TikTok or YouTube video link.", error = true)
            return
        }
        job?.cancel()
        val base = UiState(auto = ui.value.auto, want = ui.value.want, text = link, link = link)
        ui.value = base.copy(loading = true)
        job = viewModelScope.launch {
            try {
                val reel = runInterruptible(Dispatchers.IO) { DownloadService.find(app, link) }
                ui.value = base.copy(reel = reel, selected = Choice.pick(reel, Choice.BEST, Playback::canPlay))
                val picture = withContext(Dispatchers.IO) {
                    reel.thumbnailUrl?.let { url ->
                        runCatching {
                            Http.head(url, 3 * 1024 * 1024, reel.headers).first.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                        }.getOrNull()
                    }
                }
                ui.update { if (it.reel === reel) it.copy(thumbnail = picture) else it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ui.value = base.copy(message = explain(e), isError = true)
            }
        }
    }

    fun addChosen(): Boolean {
        val s = ui.value
        val added = Library.add(s.link, Choice.exactly(s.selected), s.reel ?: return false)
        say(if (added) "Added to your downloads." else "This video is already in your list in this quality.")
        return added
    }
}
