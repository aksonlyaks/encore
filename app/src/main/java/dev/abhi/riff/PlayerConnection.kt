package dev.abhi.riff

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import dev.abhi.riff.playback.PlaybackService
import dev.abhi.riff.playback.toMediaItem
import dev.abhi.riff.playback.toTrack
import dev.abhi.riff.youtube.Browse
import dev.abhi.riff.youtube.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class NowPlaying(
    val mediaId: String,
    val title: String,
    val artist: String,
    val artworkUrl: String?,
)

data class PlayerUiState(
    val nowPlaying: NowPlaying? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val hasNext: Boolean = false,
    val hasPrevious: Boolean = false,
    val shuffle: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val error: String? = null,
    val queue: List<Track> = emptyList(),
    val currentIndex: Int = -1,
    /** Queue indices of the songs after the current one, in the order they will play (shuffled when shuffle is on). */
    val upNextOrder: List<Int> = emptyList(),
    val radioSeed: String? = null,
)

/** Thin MediaController wrapper that turns player callbacks into a single StateFlow for Compose. */
class PlayerConnection(private val context: Context, private val scope: CoroutineScope) {

    private var controller: MediaController? = null
    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    fun connect() {
        if (controller != null) return
        scope.launch {
            val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
            // A refused connection (service unavailable) must not crash the UI; playback just stays idle.
            val c = runCatching { MediaController.Builder(context, token).buildAsync().await() }
                .onFailure { android.util.Log.w("PlayerConnection", "MediaController connect failed", it) }
                .getOrNull() ?: return@launch
            controller = c
            c.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = refresh()
                override fun onPlayerError(error: PlaybackException) {
                    _state.value = _state.value.copy(error = error.message ?: error.errorCodeName)
                }
            })
            refresh()
            while (isActive) { // seek bar ticker
                if (c.isPlaying) refresh()
                delay(500)
            }
        }
    }

    fun release() {
        controller?.release()
        controller = null
    }

    /** Replaces the queue with [queue] and starts at [startIndex] (Spotify "play from list"). */
    fun playQueue(queue: List<Track>, startIndex: Int, fromRadio: Boolean = false) {
        val c = controller ?: return
        if (!fromRadio) Browse.activeRadio = null // autoplay will seed a fresh radio at the end
        c.setMediaItems(queue.map { it.toMediaItem() }, startIndex, 0L)
        c.prepare()
        c.play()
    }

    /** "Start radio": the seed song plays first, followed by its YouTube Music mix. */
    suspend fun startRadio(seed: Track) {
        val tracks = Browse.startRadio(seed.videoId)
        val queue = listOf(seed) + tracks.filterNot { it.videoId == seed.videoId }
        playQueue(queue, 0, fromRadio = true)
        refresh()
    }

    /** Keeps the current song playing and queues its radio after it (used after a search pick). */
    suspend fun appendRadio(seed: Track) {
        val radio = Browse.startRadio(seed.videoId).filterNot { it.videoId == seed.videoId }
        // Keep the radio close to the seed's genre: drop songs already known to be in another genre
        // (unknown ones stay), as long as enough remain. Their genres are looked up for next time.
        val G = dev.abhi.riff.playback.GenreResolver
        val seedGenre = G.resolveNow(seed, radio)
        val tracks = if (seedGenre == null) radio else {
            val kept = radio.filter { t -> G.cached(t.videoId, t.artist).let { it == null || it == seedGenre } }
            if (kept.size >= 10) kept else radio
        }
        radio.take(12).forEach(G::request)
        val c = controller ?: return
        // Only if the user is still on that song and hasn't queued other things meanwhile.
        if (c.currentMediaItem?.mediaId != seed.videoId) return
        c.removeMediaItems(c.currentMediaItemIndex + 1, c.mediaItemCount)
        c.addMediaItems(tracks.map { it.toMediaItem() })
        refresh()
    }

    suspend fun playMix(videoId: String, playlistId: String) {
        val tracks = Browse.startMix(videoId, playlistId)
        playQueue(tracks, 0, fromRadio = true)
        refresh()
    }

    fun playNext(track: Track) = controller?.run {
        if (mediaItemCount == 0) playQueue(listOf(track), 0)
        else addMediaItem(currentMediaItemIndex + 1, track.toMediaItem())
    }

    fun addToQueue(track: Track) = controller?.run {
        if (mediaItemCount == 0) playQueue(listOf(track), 0) else addMediaItem(track.toMediaItem())
    }

    fun skipTo(index: Int) = controller?.run { seekTo(index, 0L); play() }
    fun removeAt(index: Int) = controller?.removeMediaItem(index)
    fun move(from: Int, to: Int) = controller?.moveMediaItem(from, to)

    fun togglePlay() = controller?.run { if (isPlaying) pause() else { if (playbackState == Player.STATE_IDLE) prepare(); play() } }
    fun next() = controller?.seekToNextMediaItem()
    fun previous() = controller?.seekToPrevious()
    fun seekTo(ms: Long) = controller?.seekTo(ms)
    fun setShuffle(on: Boolean) = controller?.run { shuffleModeEnabled = on }
    fun toggleShuffle() = controller?.run { shuffleModeEnabled = !shuffleModeEnabled }
    fun cycleRepeat() = controller?.run {
        repeatMode = when (repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    /** Walks the timeline from the current song using the player's own (shuffle) order, without wrapping. */
    private fun upNextOrder(c: MediaController): List<Int> {
        val tl = c.currentTimeline
        if (tl.isEmpty) return emptyList()
        val out = ArrayList<Int>()
        var i = tl.getNextWindowIndex(c.currentMediaItemIndex, Player.REPEAT_MODE_OFF, c.shuffleModeEnabled)
        while (i != androidx.media3.common.C.INDEX_UNSET && out.size < tl.windowCount) {
            out += i
            i = tl.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, c.shuffleModeEnabled)
        }
        return out
    }

    private fun refresh() {
        val c = controller ?: return
        val item = c.currentMediaItem
        _state.value = PlayerUiState(
            nowPlaying = item?.let {
                NowPlaying(
                    mediaId = it.mediaId,
                    title = it.mediaMetadata.title?.toString().orEmpty(),
                    artist = it.mediaMetadata.artist?.toString().orEmpty(),
                    artworkUrl = it.mediaMetadata.artworkUri?.toString(),
                )
            },
            isPlaying = c.isPlaying,
            isBuffering = c.playbackState == Player.STATE_BUFFERING,
            positionMs = c.currentPosition.coerceAtLeast(0),
            durationMs = c.duration.takeIf { it > 0 } ?: 0,
            hasNext = c.hasNextMediaItem(),
            hasPrevious = c.hasPreviousMediaItem() || c.currentPosition > 3000,
            shuffle = c.shuffleModeEnabled,
            repeatMode = c.repeatMode,
            error = if (c.playerError != null) _state.value.error else null,
            queue = (0 until c.mediaItemCount).map { c.getMediaItemAt(it).toTrack() },
            currentIndex = c.currentMediaItemIndex,
            upNextOrder = upNextOrder(c),
            radioSeed = Browse.activeRadio?.seedVideoId,
        )
    }
}
