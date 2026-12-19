package dev.abhi.riff.playback

import android.content.Context
import android.content.SharedPreferences
import dev.abhi.riff.library.Library
import dev.abhi.riff.youtube.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray

/**
 * Imports "recently played" from JioSaavn / Amazon into Encore's listening stats (play_events tagged
 * with a source). The services only give a recent list, usually without times, so each sync imports
 * only the songs that appeared above what was on top last time, spread across the time since then.
 */
object ExternalHistory {
    private const val DAY = 24 * 3600 * 1000L
    private lateinit var prefs: SharedPreferences
    private val _enabled = MutableStateFlow(true)
    val enabled: StateFlow<Boolean> = _enabled

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.getSharedPreferences("external_history", Context.MODE_PRIVATE)
        _enabled.value = prefs.getBoolean("enabled", true)
    }

    /** Off removes every imported play; on starts again from the next sync. */
    suspend fun setEnabled(on: Boolean) {
        val e = prefs.edit().putBoolean("enabled", on)
        if (!on) listOf("jiosaavn", "amazon").forEach { e.remove("head_$it"); e.remove("at_$it") }
        e.apply()
        _enabled.value = on
        if (!on) Library.clearImportedPlays()
    }

    /**
     * [recent] is newest first; [times] holds a play time (ms) per song when the service gave one.
     * Returns how many plays were added.
     */
    suspend fun record(source: String, recent: List<Track>, times: List<Long?> = emptyList()): Int {
        if (!_enabled.value || recent.isEmpty()) return 0
        val now = System.currentTimeMillis()
        val prev = runCatching { JSONArray(prefs.getString("head_$source", "[]")) }.getOrDefault(JSONArray())
            .let { a -> (0 until a.length()).map { a.optString(it) } }
        val ids = recent.map { it.videoId }
        val fresh = if (prev.isEmpty()) recent.size else newCount(ids, prev)
        val last = prefs.getLong("at_$source", 0)
        val span = if (last == 0L) 3 * DAY else (now - last).coerceIn(3600_000L, 7 * DAY)
        val plays = recent.take(fresh).mapIndexed { i, t ->
            val at = times.getOrNull(i)?.takeIf { it in (now - 30 * DAY)..now } ?: (now - span * (i + 1) / (fresh + 1))
            t to at
        }
        Library.importPlays(source, plays) { GenreResolver.cached(it) }
        prefs.edit().putString("head_$source", JSONArray(ids.take(5)).toString()).putLong("at_$source", now).apply()
        if (plays.isNotEmpty()) Signals.refresh(force = true)
        return plays.size
    }

    /**
     * Songs above where last sync's top now sits: first look for last time's top two in a row,
     * then (a replayed song can split them) for last time's top song alone.
     */
    internal fun newCount(ids: List<String>, prev: List<String>): Int {
        if (prev.size >= 2) for (k in 0 until ids.size - 1) if (ids[k] == prev[0] && ids[k + 1] == prev[1]) return k
        prev.firstOrNull()?.let { top -> ids.indexOf(top).takeIf { it >= 0 }?.let { return it } }
        return ids.size
    }
}
