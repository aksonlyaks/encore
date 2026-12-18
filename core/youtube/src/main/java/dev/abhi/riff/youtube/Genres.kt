package dev.abhi.riff.youtube

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

data class Genre(
    val id: String,
    val name: String,
    val color: Long,
    /** Playlist searches that represent the genre well. */
    val queries: List<String>,
    /** Words that point at this genre in a free-text prompt (on-device AI mixes). */
    val keywords: List<String>,
)

/**
 * YouTube Music's own "Moods & genres" pages need the web client, which is blocked for Riff, so
 * genres are curated playlist searches instead. Results are cached for the app session.
 */
object Genres {
    val all = listOf(
        Genre("bollywood", "Bollywood", 0xFFE8115B, listOf("bollywood hits playlist", "latest bollywood songs"), listOf("bollywood", "hindi", "filmi")),
        Genre("punjabi", "Punjabi", 0xFFF59B23, listOf("punjabi hits playlist", "punjabi pop 2026"), listOf("punjabi", "bhangra", "desi")),
        Genre("romantic", "Romantic", 0xFFDC148C, listOf("romantic hindi songs playlist", "love songs playlist"), listOf("romantic", "love", "romance", "date")),
        Genre("lofi", "Lo-fi", 0xFF7358FF, listOf("hindi lofi playlist", "lofi beats playlist"), listOf("lofi", "lo-fi", "study", "focus", "calm", "sleep")),
        Genre("indie", "Indian Indie", 0xFF1E3264, listOf("indian indie playlist", "hindi indie songs"), listOf("indie", "acoustic", "unplugged")),
        Genre("90s", "90s Bollywood", 0xFFAF2896, listOf("90s bollywood songs playlist", "evergreen hindi songs"), listOf("90s", "old", "retro", "evergreen", "classic")),
        Genre("sufi", "Sufi & Ghazal", 0xFF8D67AB, listOf("sufi songs playlist", "ghazal playlist"), listOf("sufi", "ghazal", "qawwali")),
        Genre("devotional", "Devotional", 0xFFE1118C, listOf("bhakti songs playlist", "devotional songs hindi"), listOf("devotional", "bhajan", "bhakti", "spiritual", "morning")),
        Genre("tamil", "Tamil", 0xFFBA5D07, listOf("tamil hits playlist", "latest tamil songs"), listOf("tamil", "kollywood")),
        Genre("telugu", "Telugu", 0xFF148A08, listOf("telugu hits playlist", "latest telugu songs"), listOf("telugu", "tollywood")),
        Genre("kpop", "K-pop", 0xFFFF4632, listOf("kpop hits playlist", "kpop 2026"), listOf("kpop", "k-pop", "korean")),
        Genre("pop", "Pop", 0xFF148A08, listOf("pop hits playlist", "top pop songs"), listOf("pop", "english", "top 40")),
        Genre("hiphop", "Hip-hop", 0xFFBC5900, listOf("desi hip hop playlist", "hip hop hits playlist"), listOf("hip hop", "hiphop", "rap", "desi rap")),
        Genre("rock", "Rock", 0xFFE91429, listOf("rock classics playlist", "indian rock playlist"), listOf("rock", "metal", "guitar")),
        Genre("edm", "EDM", 0xFF0D73EC, listOf("edm hits playlist", "bollywood remix playlist"), listOf("edm", "electronic", "dance", "remix", "club")),
        Genre("party", "Party", 0xFFD84000, listOf("party songs playlist hindi", "party hits playlist"), listOf("party", "celebration", "wedding", "sangeet")),
        Genre("workout", "Workout", 0xFF777777, listOf("gym workout songs playlist", "workout motivation playlist"), listOf("workout", "gym", "run", "running", "energy", "pump")),
        Genre("chill", "Chill", 0xFF477D95, listOf("chill hindi songs playlist", "chill vibes playlist"), listOf("chill", "relax", "drive", "night", "rain", "monsoon")),
        Genre("sad", "Sad", 0xFF4B4B8C, listOf("sad hindi songs playlist", "heartbreak songs playlist"), listOf("sad", "heartbreak", "breakup", "emotional")),
        Genre("jazz", "Jazz", 0xFF8C6D4B, listOf("jazz classics playlist", "smooth jazz playlist"), listOf("jazz", "blues", "saxophone")),
        Genre("classical", "Indian Classical", 0xFF6B4E3D, listOf("hindustani classical playlist", "carnatic music playlist"), listOf("classical", "hindustani", "carnatic", "raga", "instrumental")),
    )

    fun byId(id: String) = all.firstOrNull { it.id == id }

    private val playlistCache = ConcurrentHashMap<String, List<MusicCollection>>()

    suspend fun playlists(genre: Genre): List<MusicCollection> {
        playlistCache[genre.id]?.let { return it }
        val found = coroutineScope {
            genre.queries.map { q ->
                async { runCatching { Browse.searchCollections(q, CollectionType.PLAYLIST) }.getOrDefault(emptyList()) }
            }.awaitAll()
        }
        // Interleave so both queries are represented near the top.
        val merged = buildList {
            val max = found.maxOfOrNull { it.size } ?: 0
            for (i in 0 until max) found.forEach { list -> list.getOrNull(i)?.let(::add) }
        }.distinctBy { it.url }.take(24)
        if (merged.isNotEmpty()) playlistCache[genre.id] = merged
        return merged
    }

    /** A shuffled mix drawn from a few of the genre's playlists. */
    suspend fun mix(genre: Genre, size: Int = 50): List<Track> = withContext(Dispatchers.IO) {
        val sources = playlists(genre).shuffled().take(3)
        val tracks = coroutineScope {
            sources.map { p -> async { runCatching { Browse.playlist(p.url, maxTracks = 80).tracks }.getOrDefault(emptyList()) } }
                .awaitAll().flatten()
        }
        val pool = tracks.ifEmpty { YouTubeMusic.searchSongs(genre.queries.first().removeSuffix(" playlist")) }
        pool.musicOnly().filter { it.durationSec in 60..600 || it.durationSec == 0L }
            .distinctBy { it.videoId }
            .distinctBy { it.title.lowercase().take(24) }
            .shuffled()
            .take(size)
    }

    /** Genres whose keywords appear in [prompt]. */
    fun match(prompt: String): List<Genre> {
        val p = " ${prompt.lowercase()} "
        return all.filter { g -> g.keywords.any { k -> p.contains(" $k") } || p.contains(" ${g.name.lowercase()}") }
    }
}
