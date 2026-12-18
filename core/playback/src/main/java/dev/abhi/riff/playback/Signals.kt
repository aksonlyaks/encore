package dev.abhi.riff.playback

import dev.abhi.riff.library.Library
import dev.abhi.riff.youtube.Browse
import dev.abhi.riff.youtube.Track
import kotlinx.coroutines.launch

/**
 * Learns from skips: songs skipped within 30 s count against themselves and, when it keeps
 * happening, against their artist; liked and fully played songs count in favour. Radio and mixes
 * keep YouTube's order but move disliked songs down (or out) and favourites up.
 */
object Signals {
    private const val WINDOW_MS = 60L * 24 * 60 * 60 * 1000

    private data class Snapshot(
        val songs: Map<String, Pair<Int, Int>>, // videoId → skips, plays
        val artists: Map<String, Pair<Int, Int>>, // artist → skips, plays
        val at: Long,
    )

    @Volatile private var snap = Snapshot(emptyMap(), emptyMap(), 0)
    @Volatile private var loading = false

    fun install() {
        Browse.reranker = ::rerank
        refresh()
    }

    /** Called after each finished play; cheap enough to rebuild every few minutes. */
    fun refresh(force: Boolean = false) {
        if (loading || (!force && System.currentTimeMillis() - snap.at < 3 * 60_000)) return
        loading = true
        Library.scope.launch {
            runCatching {
                val since = System.currentTimeMillis() - WINDOW_MS
                val songs = Library.dao.songSignals(since).associate { it.videoId to (it.skips to it.plays) }
                val artists = Library.dao.topArtists(since, 1000).associate { it.artist.lowercase() to (it.skips to it.plays) }
                snap = Snapshot(songs, artists, System.currentTimeMillis())
            }
            loading = false
        }
    }

    fun rerank(list: List<Track>): List<Track> {
        refresh()
        val s = snap
        if (s.songs.isEmpty() && s.artists.isEmpty()) return list
        val liked = runCatching { Library.likedIds.value }.getOrDefault(emptySet())
        val scored = list.mapIndexedNotNull { i, t ->
            val (skips, plays) = s.songs[t.videoId] ?: (0 to 0)
            if (skips >= 2 && plays == 0 && t.videoId !in liked) return@mapIndexedNotNull null // clearly not wanted
            val (aSkips, aPlays) = s.artists[t.artist.lowercase()] ?: (0 to 0)
            var shift = 0.0
            shift += (skips - plays).coerceIn(-3, 4) * 4.0
            if (aSkips >= 3 && aSkips > aPlays * 2) shift += 8.0
            if (aPlays >= 5 && aPlays > aSkips * 3) shift -= 2.0
            if (t.videoId in liked) shift -= 3.0
            t to i + shift
        }
        if (scored.size < minOf(5, list.size)) return list
        return scored.sortedBy { it.second }.map { it.first }
    }
}
