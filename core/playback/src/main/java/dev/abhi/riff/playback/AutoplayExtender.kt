package dev.abhi.riff.playback

import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import dev.abhi.riff.youtube.Browse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Spotify-style autoplay: when the queue is about to run out, keep the music going.
 * If a radio is active its next page is appended; otherwise a radio is seeded from the last
 * track in the queue. Runs inside the service, so it also works from the notification,
 * Bluetooth and (Phase 4) Android Auto.
 */
class AutoplayExtender(
    private val player: Player,
    private val scope: CoroutineScope,
) : Player.Listener {

    private var extending = false

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = maybeExtend()
    override fun onTimelineChanged(timeline: Timeline, reason: Int) = maybeExtend()

    private fun maybeExtend() {
        val count = player.mediaItemCount
        if (extending || count == 0 || player.repeatMode != Player.REPEAT_MODE_OFF) return
        val remaining = count - 1 - player.currentMediaItemIndex
        if (remaining > 1) return

        extending = true
        scope.launch {
            runCatching {
                val existing = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }.toSet()
                val radio = Browse.activeRadio
                val more = if (radio?.nextPage != null) {
                    Browse.moreRadio()
                } else {
                    val seed = player.getMediaItemAt(player.mediaItemCount - 1).mediaId
                    Browse.startRadio(seed)
                }
                val fresh = more.filter { it.videoId !in existing }.distinctBy { it.videoId }
                if (fresh.isNotEmpty()) player.addMediaItems(fresh.map { it.toMediaItem() })
            }.onFailure { Log.w(TAG, "Autoplay could not extend the queue", it) }
            extending = false
        }
    }

    private companion object {
        const val TAG = "AutoplayExtender"
    }
}
