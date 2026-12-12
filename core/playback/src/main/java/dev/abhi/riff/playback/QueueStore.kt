package dev.abhi.riff.playback

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import dev.abhi.riff.youtube.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Saves the queue and position so Android Auto, Bluetooth or the widget can resume after a restart. */
class QueueStore(context: Context, private val player: Player, private val scope: CoroutineScope) : Player.Listener {
    private val file = File(context.filesDir, "last_queue.json")
    private var pending: Job? = null

    fun start() {
        player.addListener(this)
        scope.launch { while (true) { delay(20_000); if (player.isPlaying) save() } }
    }

    fun release() { player.removeListener(this); saveNow() }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = schedule()
    override fun onIsPlayingChanged(isPlaying: Boolean) { if (!isPlaying) schedule() }
    override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) = schedule()

    private fun schedule() {
        pending?.cancel()
        pending = scope.launch { delay(1500); save() }
    }

    private suspend fun save() {
        val json = snapshot() ?: return
        withContext(Dispatchers.IO) { runCatching { file.writeText(json) } }
    }

    private fun saveNow() { snapshot()?.let { runCatching { file.writeText(it) } } }

    private fun snapshot(): String? {
        val count = player.mediaItemCount
        if (count == 0) return null
        val index = player.currentMediaItemIndex
        // Keep a window around the current song so huge radio queues stay small.
        val from = (index - 50).coerceAtLeast(0)
        val to = (index + 150).coerceAtMost(count)
        val items = JSONArray()
        for (i in from until to) {
            val t = player.getMediaItemAt(i).toTrack()
            items.put(JSONObject().put("id", t.videoId).put("t", t.title).put("a", t.artist).put("d", t.durationSec).put("img", t.thumbnailUrl ?: ""))
        }
        return JSONObject().put("items", items).put("index", index - from)
            .put("pos", player.currentPosition.coerceAtLeast(0)).toString()
    }

    companion object {
        data class Saved(val tracks: List<Track>, val index: Int, val positionMs: Long)

        fun load(context: Context): Saved? = runCatching {
            val o = JSONObject(File(context.filesDir, "last_queue.json").readText())
            val arr = o.getJSONArray("items")
            val tracks = (0 until arr.length()).map { i ->
                arr.getJSONObject(i).run { Track(getString("id"), optString("t"), optString("a"), optLong("d"), optString("img").ifBlank { null }) }
            }
            if (tracks.isEmpty()) null
            else Saved(tracks, o.optInt("index").coerceIn(0, tracks.lastIndex), o.optLong("pos"))
        }.getOrNull()
    }
}
