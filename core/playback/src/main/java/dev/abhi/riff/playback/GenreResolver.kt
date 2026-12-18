package dev.abhi.riff.playback

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import dev.abhi.riff.library.Library
import dev.abhi.riff.youtube.Genres
import dev.abhi.riff.youtube.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Works out a song's genre, as one of Encore's genre ids ([Genres.all]). YouTube doesn't publish one, so:
 *  1. cache (per song, then per artist once an artist's songs agree),
 *  2. Apple's iTunes Search API (`primaryGenreName`, no key; ~20 calls/min, so we stay far below),
 *  3. MusicBrainz artist tags (no key; max 1 call/s),
 *  4. a vote among the song's radio neighbours whose genres are already known.
 * Lookups run in the background, throttled, and never block playback. Only the song title and
 * artist are sent. Turned off with [setEnabled].
 */
object GenreResolver {
    private const val TAG = "GenreResolver"
    private const val UNKNOWN = "-"
    private const val RETRY_UNKNOWN_MS = 14L * 24 * 3600 * 1000
    private const val APPLE_GAP_MS = 4_000L
    private const val MB_GAP_MS = 1_500L
    private const val UA = "Encore/0.9 ( https://github.com/aksonlyaks/encore )"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = Channel<Track>(capacity = 200)
    private val lock = Mutex()
    private var prefs: SharedPreferences? = null
    private var lastApple = 0L
    private var lastMb = 0L
    /** Apple answers 403 now and then; pause it for a while instead of hammering. */
    private var appleBlockedUntil = 0L
    /** Set when a lookup failed for network reasons, so the song isn't marked "unknown". */
    @Volatile private var transientFailure = false

    private val _enabled = MutableStateFlow(true)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    /** Bumps whenever a genre becomes known, so UI showing a genre can refresh. */
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version.asStateFlow()

    fun init(context: Context) {
        if (prefs != null) return
        prefs = context.applicationContext.getSharedPreferences("genres", Context.MODE_PRIVATE)
        _enabled.value = prefs!!.getBoolean("enabled", true)
        scope.launch { for (t in queue) runCatching { resolve(t) }.onFailure { Log.w(TAG, "lookup failed", it) } }
    }

    fun setEnabled(on: Boolean) {
        _enabled.value = on
        prefs?.edit()?.putBoolean("enabled", on)?.apply()
    }

    fun nameOf(id: String?): String? = id?.let { Genres.byId(it)?.name }

    /** Known genre id for this song (song cache, else a confident artist genre), or null. */
    fun cached(videoId: String, artist: String? = null): String? {
        val p = prefs ?: return null
        p.getString("v:$videoId", null)?.substringBefore('|')?.takeIf { it != UNKNOWN }?.let { return it }
        return artist?.let(::artistGenre)
    }

    /** Queue a background lookup if the genre isn't known yet. */
    fun request(track: Track) {
        if (!_enabled.value || prefs == null || track.videoId.isBlank()) return
        if (cached(track.videoId) != null || triedRecently(track.videoId)) return
        queue.trySend(track)
    }

    /** Look up now (for the song that seeds a radio), waiting at most [timeoutMs]. */
    suspend fun resolveNow(track: Track, neighbours: List<Track> = emptyList(), timeoutMs: Long = 4_000): String? {
        cached(track.videoId, track.artist)?.let { return it }
        if (!_enabled.value) return vote(neighbours)
        return withTimeoutOrNull(timeoutMs) { resolve(track, neighbours) } ?: vote(neighbours)
    }

    private fun triedRecently(id: String): Boolean {
        val v = prefs?.getString("v:$id", null) ?: return false
        val at = v.substringAfter('|', "0").toLongOrNull() ?: 0
        return v.startsWith(UNKNOWN) && System.currentTimeMillis() - at < RETRY_UNKNOWN_MS
    }

    private suspend fun resolve(t: Track, neighbours: List<Track> = emptyList()): String? = lock.withLock {
        cached(t.videoId)?.let { return it }
        val artist = cleanArtist(t.artist)
        transientFailure = false
        val found = artistGenre(t.artist)
            ?: apple(cleanTitle(t.title), artist)
            ?: musicBrainz(artist)
            ?: vote(neighbours)
        if (found != null || !transientFailure) store(t, found) // network trouble: try again another time
        found
    }

    private fun store(t: Track, genre: String?) {
        val p = prefs ?: return
        val e = p.edit()
        if (genre == null) {
            e.putString("v:${t.videoId}", "$UNKNOWN|${System.currentTimeMillis()}")
        } else {
            e.putString("v:${t.videoId}", genre)
            // Per-artist counts: after 3 songs agree (and dominate), the artist's genre is used directly.
            val key = "a:" + cleanArtist(t.artist).lowercase()
            val counts = JSONObject(p.getString(key, "{}")!!)
            counts.put(genre, counts.optInt(genre) + 1)
            e.putString(key, counts.toString())
        }
        e.apply()
        if (genre != null) {
            Library.scope.launch { runCatching { Library.dao.setPlayEventGenre(t.videoId, genre) } }
            _version.value++
        }
    }

    private fun artistGenre(artist: String): String? {
        val c = JSONObject(prefs?.getString("a:" + cleanArtist(artist).lowercase(), null) ?: return null)
        val entries = c.keys().asSequence().map { it to c.optInt(it) }.toList()
        val total = entries.sumOf { it.second }
        val (best, n) = entries.maxByOrNull { it.second } ?: return null
        return best.takeIf { n >= 3 && n * 3 >= total * 2 }
    }

    /** Majority genre among neighbours already known (at least 3 agreeing, and half of those known). */
    fun vote(neighbours: List<Track>): String? {
        val known = neighbours.mapNotNull { cached(it.videoId, it.artist) }
        val (best, n) = known.groupingBy { it }.eachCount().maxByOrNull { it.value }?.toPair() ?: return null
        return best.takeIf { n >= 3 && n * 2 >= known.size }
    }

    // ---------------------------------------------------------------- sources

    private suspend fun apple(title: String, artist: String): String? {
        if (title.isBlank()) return null
        if (System.currentTimeMillis() < appleBlockedUntil) { transientFailure = true; return null }
        waitGap(lastApple, APPLE_GAP_MS); lastApple = System.currentTimeMillis()
        val q = URLEncoder.encode("$title $artist".take(120), "UTF-8")
        val json = get("https://itunes.apple.com/search?term=$q&entity=song&limit=5&country=IN")
            ?: run { appleBlockedUntil = System.currentTimeMillis() + 120_000; return null }
        val results = JSONObject(json).optJSONArray("results") ?: return null
        val a = artist.lowercase()
        for (i in 0 until results.length()) {
            val r = results.getJSONObject(i)
            val ra = r.optString("artistName").lowercase()
            val artistMatches = a.isBlank() || ra.contains(a.substringBefore(' ')) || a.contains(ra.substringBefore(' '))
            if (!artistMatches) continue
            val year = r.optString("releaseDate").take(4).toIntOrNull()
            return mapName(r.optString("primaryGenreName"), year)
        }
        return null
    }

    private suspend fun musicBrainz(artist: String): String? {
        if (artist.isBlank()) return null
        waitGap(lastMb, MB_GAP_MS); lastMb = System.currentTimeMillis()
        val q = URLEncoder.encode("artist:\"$artist\"", "UTF-8")
        val json = get("https://musicbrainz.org/ws/2/artist?query=$q&fmt=json&limit=1") ?: return null
        val a = JSONObject(json).optJSONArray("artists")?.optJSONObject(0) ?: return null
        if (a.optInt("score") < 90) return null
        val tags = a.optJSONArray("tags") ?: return null
        val sorted = (0 until tags.length()).map { tags.getJSONObject(it) }.sortedByDescending { it.optInt("count") }
        return sorted.firstNotNullOfOrNull { mapName(it.optString("name"), null) }
    }

    private suspend fun waitGap(last: Long, gap: Long) {
        val wait = last + gap - System.currentTimeMillis()
        if (wait > 0) delay(wait)
    }

    private suspend fun get(url: String): String? = withContext(Dispatchers.IO) {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8_000; c.readTimeout = 8_000
            c.setRequestProperty("User-Agent", UA)
            c.setRequestProperty("Accept", "application/json")
            if (c.responseCode != 200) { transientFailure = true; null } else c.inputStream.bufferedReader().use { it.readText() }
        } catch (e: java.io.IOException) {
            transientFailure = true; null
        } finally { c.disconnect() }
    }

    // ---------------------------------------------------------------- mapping

    /** Maps a catalogue genre or tag onto Encore's genre ids; null if it doesn't fit any. */
    fun mapName(raw: String, year: Int?): String? {
        val g = raw.lowercase()
        fun has(vararg w: String) = w.any { g.contains(it) }
        val id = when {
            has("bollywood", "filmi", "hindi film") && year != null && year in 1988..2003 -> "90s"
            has("bollywood", "filmi", "hindi", "indian pop") -> "bollywood"
            has("punjabi", "bhangra") -> "punjabi"
            has("tamil", "kollywood") -> "tamil"
            has("telugu", "tollywood") -> "telugu"
            has("k-pop", "kpop", "korean") -> "kpop"
            has("sufi", "ghazal", "qawwali") -> "sufi"
            has("devotional", "bhajan", "bhakti", "spiritual", "religious", "christian", "gospel") -> "devotional"
            has("carnatic", "hindustani", "indian classical", "raga") -> "classical"
            has("lo-fi", "lofi", "chillhop") -> "lofi"
            has("hip-hop", "hip hop", "rap", "trap", "drill") -> "hiphop"
            has("rock", "metal", "punk", "grunge", "alternative") -> "rock"
            has("electronic", "dance", "edm", "house", "techno", "trance", "dubstep", "drum and bass") -> "edm"
            has("jazz", "blues", "swing") -> "jazz"
            has("indie", "singer/songwriter", "singer-songwriter", "acoustic", "folk") -> "indie"
            has("ambient", "chill", "downtempo") -> "chill"
            has("classical", "orchestral", "instrumental") -> "classical"
            has("pop", "r&b", "soul", "funk") -> "pop"
            else -> null
        }
        return id?.takeIf { Genres.byId(it) != null }
    }

    private fun cleanArtist(a: String) =
        a.replace(Regex("\\s*-\\s*Topic$", RegexOption.IGNORE_CASE), "").substringBefore(',').substringBefore(" & ").trim()

    private fun cleanTitle(t: String) =
        t.replace(Regex("[(\\[][^)\\]]*[)\\]]"), " ")
            .replace(Regex("(?i)official (music )?(video|audio|lyric(al)? video)|lyrics?|full (song|video)|hd|4k"), " ")
            .substringBefore(" | ").substringBefore(" - ").replace(Regex("\\s+"), " ").trim()
}
