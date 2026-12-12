package dev.abhi.riff.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Skips SponsorBlock segments (non-music sections; optionally sponsors / self-promotion).
 * Each segment is skipped once per play, so seeking back into one is respected. Segments are
 * ignored when the video length doesn't match what they were marked against.
 */
@OptIn(UnstableApi::class)
class SegmentSkipper(private val player: ExoPlayer, private val scope: CoroutineScope) : Player.Listener {

    private var segments: List<Segment> = emptyList()
    private var segmentsFor: String? = null
    private val skipped = mutableSetOf<String>()
    private var loadJob: Job? = null
    private var tickJob: Job? = null

    fun start() {
        player.addListener(this)
        load(player.currentMediaItem)
        tickJob = scope.launch {
            while (isActive) {
                if (player.isPlaying) check()
                delay(250)
            }
        }
    }

    fun release() {
        loadJob?.cancel(); tickJob?.cancel()
        player.removeListener(this)
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = load(mediaItem)

    private fun load(item: MediaItem?) {
        loadJob?.cancel()
        segments = emptyList()
        skipped.clear()
        val id = item?.mediaId?.takeIf { it.isNotBlank() }
        segmentsFor = id
        if (id == null) return
        loadJob = scope.launch {
            val found = SponsorBlock.segments(id)
            if (segmentsFor == id) { segments = found; check() }
        }
    }

    private fun check() {
        if (segments.isEmpty()) return
        val c = Sound.config.value
        val wanted = buildSet {
            if (c.skipNonMusic) add(SponsorBlock.NON_MUSIC)
            if (c.skipSponsors) addAll(SponsorBlock.SPONSOR_CATEGORIES)
        }
        if (wanted.isEmpty()) return
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return
        val pos = player.currentPosition

        val seg = segments.firstOrNull { s ->
            s.category in wanted && s.uuid !in skipped &&
                pos >= s.startMs - 150 && pos < s.endMs - 500 &&
                (s.videoDurationMs <= 0 || abs(s.videoDurationMs - duration) <= 2500) &&
                (s.endMs - s.startMs) < duration * 0.8 // never cut most of a song
        } ?: return
        skipped += seg.uuid

        val seconds = ((seg.endMs - maxOf(pos, seg.startMs)) / 1000.0).roundToInt()
        val what = if (seg.category == SponsorBlock.NON_MUSIC) "non-music section" else "sponsor segment"
        if (seg.endMs >= duration - 1500) {
            if (player.hasNextMediaItem()) player.seekToNextMediaItem() else player.seekTo(duration)
        } else {
            player.seekTo(seg.endMs)
        }
        PlaybackEvents.post("Skipped $what (${seconds}s)")
    }
}
