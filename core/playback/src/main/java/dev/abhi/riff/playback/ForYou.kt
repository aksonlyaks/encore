package dev.abhi.riff.playback

import dev.abhi.riff.library.Library
import dev.abhi.riff.youtube.Browse
import dev.abhi.riff.youtube.Track
import dev.abhi.riff.youtube.Versions
import dev.abhi.riff.youtube.musicOnly
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/**
 * Library › For you: smart playlists built from Encore's own listening history
 * (On repeat, Most played, Forgotten favourites) and Daily Mixes, one per favourite artist,
 * mixing your songs by them with similar songs from their radio.
 */
object ForYou {
    data class Smart(val id: String, val title: String, val subtitle: String, val thumbnailUrl: String?)

    private fun daysAgo(d: Int) = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(d.toLong())

    suspend fun lists(): List<Smart> = withContext(Dispatchers.IO) {
        val dao = Library.dao
        val out = mutableListOf<Smart>()
        val artists = runCatching { dao.topArtists(daysAgo(90), 3) }.getOrDefault(emptyList()).filter { it.plays >= 3 }
        artists.forEachIndexed { i, a ->
            out += Smart("daily:${a.artist}", "Daily Mix ${i + 1}", "${a.artist} and similar artists", a.thumbnailUrl)
        }
        val onRepeat = runCatching { dao.topTracks(daysAgo(30), 50) }.getOrDefault(emptyList()).filter { it.plays >= 2 }
        if (onRepeat.size >= 5) out += Smart("repeat", "On repeat", "Songs you've played most this month", onRepeat.first().thumbnailUrl)
        val most = runCatching { dao.topTracks(0, 100) }.getOrDefault(emptyList())
        if (most.size >= 5) out += Smart("most", "Most played", "Your all-time top ${most.size}", most.first().thumbnailUrl)
        val forgotten = runCatching { dao.forgotten(daysAgo(60), 4, 50) }.getOrDefault(emptyList())
        if (forgotten.size >= 3) out += Smart("forgotten", "Forgotten favourites", "Loved before, not played for 2 months", forgotten.first().thumbnailUrl)
        out
    }

    suspend fun tracks(id: String): List<Track> = withContext(Dispatchers.IO) {
        val dao = Library.dao
        when {
            id == "repeat" -> dao.topTracks(daysAgo(30), 50).filter { it.plays >= 2 }.map { it.toTrack() }
            id == "most" -> dao.topTracks(0, 100).map { it.toTrack() }
            id == "forgotten" -> dao.forgotten(daysAgo(60), 4, 50).map { it.toTrack() }
            id.startsWith("daily:") -> dailyMix(id.removePrefix("daily:"))
            else -> emptyList()
        }
    }

    private suspend fun dailyMix(artist: String): List<Track> {
        val mine = Library.dao.topTracks(daysAgo(180), 400).filter { it.artist.equals(artist, true) }.map { it.toTrack() }
        val seed = mine.firstOrNull() ?: return emptyList()
        val radio = withTimeoutOrNull(12_000) { runCatching { Browse.radioPreview(seed.videoId) }.getOrNull() }.orEmpty()
            .musicOnly().filter { it.videoId != seed.videoId }
        // Two new songs for each familiar one, familiar first so the mix opens on a favourite.
        val familiar = mine.take(10).shuffled()
        val fresh = radio.filter { r -> mine.none { it.videoId == r.videoId } }
        val out = mutableListOf<Track>()
        var f = 0; var n = 0
        while (out.size < 40 && (f < familiar.size || n < fresh.size)) {
            if (f < familiar.size) out += familiar[f++]
            repeat(2) { if (n < fresh.size) out += fresh[n++] }
        }
        return Versions.clean(out)
    }
}
