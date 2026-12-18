package dev.abhi.riff.playback

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import dev.abhi.riff.library.Library
import dev.abhi.riff.library.PlayEventEntity
import kotlinx.coroutines.launch
import java.util.Calendar

/**
 * Records one [PlayEventEntity] per listen: how long it actually played, whether it was skipped
 * or finished, the hour, and whether the phone was in the car. Stored on the phone only.
 */
class PlayStats(private val player: Player) : Player.Listener {

    private var currentId: String? = null
    private var startedAt = 0L
    private var playingSince = 0L
    private var listened = 0L
    private var duration = 0L
    private var genre: String? = null
    private var drivingSeen = false

    init {
        player.addListener(this)
        begin(player.currentMediaItem)
        if (player.isPlaying) playingSince = now()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (isPlaying) {
            playingSince = now()
            if (DriveDetector.driving.value) drivingSeen = true
        } else flushPlaying()
    }

    override fun onEvents(player: Player, events: Player.Events) {
        val d = player.duration
        if (d != C.TIME_UNSET && d > 0 && player.currentMediaItem?.mediaId == currentId) duration = d
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        val naturalEnd = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
            reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
        finish(naturalEnd)
        begin(mediaItem)
        if (player.isPlaying) playingSince = now()
    }

    fun release() {
        finish(naturalEnd = false)
        player.removeListener(this)
    }

    private fun begin(item: MediaItem?) {
        currentId = item?.mediaId?.takeIf { it.isNotBlank() }
        startedAt = now()
        listened = 0
        playingSince = 0
        duration = 0
        // Genre-mix plays keep the mix's genre; anything else uses the song's own genre (looked up if needed).
        genre = currentGenre ?: currentId?.let { id -> GenreResolver.cached(id, item?.mediaMetadata?.artist?.toString()) }
        if (genre == null && item != null && currentId != null) {
            GenreResolver.request(
                dev.abhi.riff.youtube.Track(
                    currentId!!, item.mediaMetadata.title?.toString().orEmpty(),
                    item.mediaMetadata.artist?.toString().orEmpty(), 0, null,
                ),
            )
        }
        drivingSeen = DriveDetector.driving.value
    }

    private fun flushPlaying() {
        if (playingSince > 0) {
            listened += now() - playingSince
            playingSince = 0
        }
    }

    private fun finish(naturalEnd: Boolean) {
        flushPlaying()
        val id = currentId ?: return
        val dur = duration
        val completed = naturalEnd || (dur > 0 && listened >= dur * 0.85)
        // A skip: left the song early, before 30 s or half of it, without it ending on its own.
        val skipped = !completed && listened < minOf(30_000L, if (dur > 0) dur / 2 else 30_000L)
        if (!skipped && listened < 10_000 && !completed) return // too short to say anything
        val hour = Calendar.getInstance().apply { timeInMillis = startedAt }.get(Calendar.HOUR_OF_DAY)
        val event = PlayEventEntity(
            videoId = id, playedAt = startedAt, listenedMs = listened, durationMs = dur,
            skipped = skipped, completed = completed, hour = hour, driving = drivingSeen,
            genre = genre ?: GenreResolver.cached(id),
        )
        currentId = null
        Library.scope.launch { runCatching { Library.dao.insertPlayEvent(event) }; Signals.refresh(force = true) }
    }

    private fun now() = System.currentTimeMillis()

    companion object {
        /** Genre of the queue now playing (set when a genre mix starts, cleared by other queues). */
        @Volatile var currentGenre: String? = null
    }
}
