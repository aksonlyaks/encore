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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Volume shaping on top of the effects engine: fades songs out/in around automatic transitions
 * ("smooth transitions") and fades out before the sleep timer pauses playback.
 *
 * A true overlapping crossfade needs two players; this single-player fade avoids doubling
 * network use and keeps the queue simple.
 */
@OptIn(UnstableApi::class)
class PlaybackFader(
    private val player: ExoPlayer,
    private val effects: AudioEffectsController,
    private val scope: CoroutineScope,
) : Player.Listener {

    private var job: Job? = null
    private var timerJob: Job? = null
    private var lastAutoTransition = false

    fun start() {
        player.addListener(this)
        job = scope.launch {
            while (isActive) {
                tick()
                delay(if (player.isPlaying) 100 else 500)
            }
        }
        timerJob = scope.launch {
            SleepTimer.state.map { it.endOfTrack }.distinctUntilChanged().collect { eot ->
                player.pauseAtEndOfMediaItems = eot
            }
        }
    }

    fun release() {
        job?.cancel(); timerJob?.cancel()
        player.removeListener(this)
        player.pauseAtEndOfMediaItems = false
        effects.setFade(1f)
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        lastAutoTransition = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM &&
            SleepTimer.state.value.endOfTrack
        ) {
            SleepTimer.cancel()
            // Ready the next song so pressing play starts it from the top at full volume.
            if (player.hasNextMediaItem()) player.seekToNextMediaItem()
            effects.setFade(1f)
        }
    }

    private fun tick() {
        if (!player.isPlaying) {
            effects.setFade(1f)
            return
        }
        var fade = 1f
        val pos = player.currentPosition
        val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }

        // Smooth transitions between songs.
        val fadeMs = Sound.config.value.transitionFadeSec * 1000L
        if (fadeMs > 0) {
            if (lastAutoTransition && pos < fadeMs) fade *= (pos.toFloat() / fadeMs).coerceIn(0.05f, 1f)
            if (dur != null && player.hasNextMediaItem() && player.repeatMode != Player.REPEAT_MODE_ONE) {
                val left = dur - pos
                if (left < fadeMs) fade *= (left.toFloat() / fadeMs).coerceIn(0f, 1f)
            }
        }

        // Sleep timer.
        val timer = SleepTimer.state.value
        timer.endsAtMs?.let { endsAt ->
            val left = endsAt - System.currentTimeMillis()
            if (left <= 0) {
                player.pause()
                SleepTimer.cancel()
                effects.setFade(1f)
                return
            }
            if (left < SLEEP_FADE_MS) fade *= left.toFloat() / SLEEP_FADE_MS
        }
        if (timer.endOfTrack && dur != null) {
            val left = dur - pos
            if (left < SLEEP_FADE_MS) fade *= (left.toFloat() / SLEEP_FADE_MS).coerceIn(0f, 1f)
        }
        effects.setFade(fade)
    }

    private companion object { const val SLEEP_FADE_MS = 15_000L }
}
