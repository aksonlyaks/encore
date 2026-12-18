package dev.abhi.riff.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import dev.abhi.riff.youtube.LyricLine
import dev.abhi.riff.youtube.LyricsRepo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * "Lyrics in car": Android Auto only draws its own Now Playing card, so the current synced lyric
 * line is shown in place of the artist (the artist moves to the album line). Off by default, only
 * while a car is connected, only for songs with synced lyrics. The session sees this wrapper; the
 * raw ExoPlayer (history, stats, widgets) keeps the real metadata.
 */
@OptIn(UnstableApi::class)
class CarLyricsPlayer(private val raw: Player, private val scope: CoroutineScope) : ForwardingSimpleBasePlayer(raw) {
    /** True while an Android Auto / Automotive controller is connected. */
    @Volatile var carConnected = false
        set(value) { field = value; tick() }

    private var line: String? = null
    private var lyricsFor: String? = null
    private var lines: List<LyricLine>? = null
    private var loop: Job? = null

    override fun getState(): State {
        val state = super.getState()
        val text = line ?: return state
        val playlist = state.playlist
        val index = raw.currentMediaItemIndex.takeIf { it != C.INDEX_UNSET && it in playlist.indices } ?: return state
        val data = playlist[index]
        val base = data.mediaMetadata ?: data.mediaItem.mediaMetadata
        val withLine = base.buildUpon()
            .setArtist(text)
            .setSubtitle(text)
            .setAlbumTitle(base.artist)
            .build()
        val list = playlist.toMutableList().also { it[index] = data.buildUpon().setMediaMetadata(withLine).build() }
        return state.buildUpon().setPlaylist(list).build()
    }

    fun start() {
        loop = scope.launch {
            while (isActive) {
                tick()
                delay(if (carConnected && CarLyrics.enabled.value) 250 else 1_000)
            }
        }
    }

    fun stopTicking() { loop?.cancel(); loop = null }

    private fun tick() {
        val want = carConnected && CarLyrics.enabled.value
        val item = raw.currentMediaItem
        if (!want || item == null) { show(null); return }
        val id = item.mediaId
        if (id != lyricsFor) {
            lyricsFor = id
            lines = null
            show(null)
            val md = item.mediaMetadata
            scope.launch {
                val result = runCatching {
                    LyricsRepo.get(id, md.title?.toString().orEmpty(), md.artist?.toString().orEmpty(), (md.durationMs ?: 0L) / 1000)
                }
                if (lyricsFor != id) return@launch
                result.onSuccess { lines = it.synced?.takeIf { s -> s.isNotEmpty() } }
                    .onFailure {
                        // Network trouble (e.g. a tunnel): try this song again in 30 s.
                        delay(30_000)
                        if (lyricsFor == id && lines == null) lyricsFor = null
                    }
            }
            return
        }
        val l = lines ?: return
        val pos = raw.currentPosition + 200
        val i = l.indexOfLast { it.timeMs <= pos }
        show(if (i < 0) null else l[i].text.ifBlank { "♪" })
    }

    private fun show(text: String?) {
        if (text == line) return
        line = text
        invalidateState()
    }
}

/** The "Lyrics in car" switch (Settings › Sound, and the car's Lyrics button). */
object CarLyrics {
    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    private var prefs: android.content.SharedPreferences? = null

    fun init(context: Context) {
        if (prefs != null) return
        prefs = context.getSharedPreferences("car", Context.MODE_PRIVATE).also { _enabled.value = it.getBoolean("lyrics", false) }
    }

    fun setEnabled(on: Boolean) {
        _enabled.value = on
        prefs?.edit()?.putBoolean("lyrics", on)?.apply()
    }
}
