package dev.abhi.riff

import android.content.Context
import dev.abhi.riff.youtube.Track
import org.json.JSONArray

/** Phase 2's recently-played list. Phase 3 imports it once into the library database, then clears it. */
class RecentStore(context: Context) {
    private val prefs = context.getSharedPreferences("recent", Context.MODE_PRIVATE)

    fun load(): List<Track> = runCatching {
        val arr = JSONArray(prefs.getString(KEY, "[]"))
        (0 until arr.length()).map { i ->
            arr.getJSONObject(i).run {
                Track(
                    videoId = getString("id"),
                    title = optString("title"),
                    artist = optString("artist"),
                    durationSec = optLong("dur"),
                    thumbnailUrl = optString("thumb").ifBlank { null },
                )
            }
        }
    }.getOrDefault(emptyList())

    fun clear() = prefs.edit().clear().apply()

    private companion object {
        const val KEY = "tracks"
    }
}
