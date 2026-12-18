package dev.abhi.riff.playback

import dev.abhi.riff.youtube.musicOnly
import dev.abhi.riff.library.ArtistCount
import dev.abhi.riff.library.HourCount
import dev.abhi.riff.library.LabelCount
import dev.abhi.riff.library.Library
import dev.abhi.riff.library.TrackCount
import dev.abhi.riff.youtube.Browse
import dev.abhi.riff.youtube.Genres
import dev.abhi.riff.youtube.Track
import dev.abhi.riff.youtube.YouTubeMusic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.concurrent.TimeUnit

/** Parts of the day the "For right now" mix adapts to. */
enum class Moment(val label: String, val title: String, val hours: IntRange, val genres: List<String>) {
    MORNING("Morning", "Morning boost", 5..11, listOf("pop", "bollywood", "indie", "devotional")),
    AFTERNOON("Afternoon", "Afternoon focus", 12..16, listOf("lofi", "indie", "chill", "pop")),
    EVENING("Evening", "Evening unwind", 17..21, listOf("romantic", "sufi", "chill", "90s")),
    NIGHT("Late night", "Late night", 22..28, listOf("lofi", "sad", "jazz", "romantic")), // 22..04
    DRIVE("Drive", "Drive mix", 0..23, listOf("punjabi", "party", "bollywood", "hiphop", "edm"));

    fun hourFrom() = hours.first % 24
    fun hourTo() = hours.last % 24

    companion object {
        fun now(driving: Boolean, hour: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)): Moment = when {
            driving -> DRIVE
            hour in 5..11 -> MORNING
            hour in 12..16 -> AFTERNOON
            hour in 17..21 -> EVENING
            else -> NIGHT
        }
    }
}

/**
 * Listening stats and the taste profile built from them. Everything is computed on the phone from
 * the play_events table; [Profile.summary] is the only part an online AI ever sees.
 */
object Taste {

    enum class Period(val label: String, val days: Int) { WEEK("This week", 7), MONTH("This month", 30), YEAR("This year", 365), ALL("All time", 36500) }

    data class Stats(
        val period: Period,
        val minutes: Long,
        val plays: Int,
        val topTracks: List<TrackCount>,
        val topArtists: List<ArtistCount>,
        val topGenres: List<LabelCount>,
        val byHour: List<HourCount>,
        val streakDays: Int,
        val forgotten: List<TrackCount>,
    )

    data class Profile(
        val favouriteArtists: List<String>,
        val favouriteGenres: List<String>,
        val skippedArtists: List<String>,
        val momentArtists: Map<Moment, List<String>>,
        val peakHours: List<Int>,
        val plays: Int,
    ) {
        val isEmpty get() = plays < 5

        /** Short, readable text: shown in Settings and sent (only this) to Gemini/Claude. */
        fun summary(moment: Moment? = null): String = buildString {
            if (isEmpty) return@buildString
            if (favouriteArtists.isNotEmpty()) appendLine("Favourite artists: ${favouriteArtists.take(12).joinToString()}.")
            if (favouriteGenres.isNotEmpty()) appendLine("Favourite genres: ${favouriteGenres.joinToString()}.")
            momentArtists.filterKeys { moment == null || it == moment }.forEach { (m, a) ->
                if (a.isNotEmpty()) appendLine("${m.label}: usually ${a.take(5).joinToString()}.")
            }
            if (skippedArtists.isNotEmpty()) appendLine("Often skips: ${skippedArtists.take(6).joinToString()}.")
            if (peakHours.isNotEmpty()) appendLine("Listens most around ${peakHours.joinToString { "%02d:00".format(it) }}.")
        }.trim()
    }

    private fun since(days: Int) = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days.toLong())

    suspend fun stats(period: Period): Stats = withContext(Dispatchers.IO) {
        val dao = Library.dao
        val from = since(period.days)
        Stats(
            period = period,
            minutes = dao.listenedSince(from) / 60_000,
            plays = dao.playsSince(from),
            topTracks = dao.topTracks(from, 50),
            topArtists = dao.topArtists(from, 30),
            topGenres = dao.topGenres(from, 8).map { it.copy(label = Genres.byId(it.label)?.name ?: it.label) },
            byHour = dao.byHour(from),
            streakDays = streak(dao.playTimes(since(400))),
            forgotten = dao.forgotten(since(45), 4, 20),
        )
    }

    /** Consecutive days (ending today or yesterday) with at least one full listen. */
    private fun streak(times: List<Long>): Int {
        val days = times.map { TimeUnit.MILLISECONDS.toDays(it + Calendar.getInstance().timeZone.getOffset(it)) }.distinct().sortedDescending()
        if (days.isEmpty()) return 0
        val today = System.currentTimeMillis().let { TimeUnit.MILLISECONDS.toDays(it + Calendar.getInstance().timeZone.getOffset(it)) }
        var expect = if (days.first() == today) today else today - 1
        var n = 0
        for (d in days) { if (d == expect) { n++; expect-- } else if (d < expect) break }
        return n
    }

    @Volatile private var cached: Pair<Long, Profile>? = null

    suspend fun profile(): Profile = withContext(Dispatchers.IO) {
        cached?.takeIf { System.currentTimeMillis() - it.first < 10 * 60_000 }?.let { return@withContext it.second }
        val dao = Library.dao
        val from = since(90)
        val artists = dao.topArtists(from, 60)
        val favourites = artists.filter { it.plays >= 2 }.map { it.artist }.take(15)
        val skipped = artists.filter { it.skips >= 4 && it.skips > it.plays * 1.5 }.map { it.artist }.take(8)
        val genres = dao.topGenres(from, 5).mapNotNull { Genres.byId(it.label)?.name }
        val moments = Moment.entries.associateWith { m ->
            val tracks = if (m == Moment.DRIVE) dao.topTracks(from, 60, drivingOnly = true)
            else dao.topTracks(from, 60, m.hourFrom(), m.hourTo())
            tracks.groupingBy { it.artist }.eachCount().entries.sortedByDescending { it.value }.map { it.key }.filter { it.isNotBlank() }.take(6)
        }
        val hours = dao.byHour(from).sortedByDescending { it.plays }.take(2).map { it.hour }.sorted()
        val p = Profile(favourites, genres, skipped, moments, hours, dao.playsSince(from))
        cached = System.currentTimeMillis() to p
        p
    }

    fun invalidate() { cached = null }

    suspend fun reset() {
        Library.dao.clearPlayEvents()
        invalidate()
    }

    // ---------- "For right now" ----------

    /**
     * About [size] songs for the current moment: your own songs that you play at this time (or in
     * the car), mixed with genre playlists that fit the moment, leaning toward your favourite artists.
     */
    suspend fun momentMix(moment: Moment, size: Int = 40): List<Track> = withContext(Dispatchers.IO) {
        val dao = Library.dao
        val profile = profile()
        val from = since(120)
        val mine = (if (moment == Moment.DRIVE) dao.topTracks(from, 40, drivingOnly = true) else dao.topTracks(from, 40, moment.hourFrom(), moment.hourTo()))
            .filter { it.artist !in profile.skippedArtists && it.skips <= it.plays }
            .map { it.toTrack() }
            .ifEmpty { dao.topTracks(from, 30).map { it.toTrack() } }
        // Prefer the moment's genres you actually listen to, else the moment's defaults.
        val liked = Genres.all.filter { it.name in profile.favouriteGenres }.map { it.id }
        val genreIds = (moment.genres.filter { it in liked } + moment.genres).distinct().take(2)
        val fresh = coroutineScope {
            genreIds.mapNotNull(Genres::byId).map { g -> async { runCatching { Genres.mix(g, 40) }.getOrDefault(emptyList()) } }.awaitAll()
        }.flatten().filter { it.artist !in profile.skippedArtists }
        val favs = profile.favouriteArtists.map { it.lowercase() }.toSet()
        val (fromFavs, others) = fresh.partition { it.artist.lowercase() in favs }
        val ordered = interleave(mine.shuffled().take(size / 2), (fromFavs + others.shuffled()))
        ordered.musicOnly().filter { it.durationSec == 0L || it.durationSec in 90..540 }
            .distinctBy { it.videoId }.distinctBy { it.title.lowercase().take(24) }.take(size)
    }

    private fun interleave(a: List<Track>, b: List<Track>) = buildList {
        val ia = a.iterator(); val ib = b.iterator()
        while (ia.hasNext() || ib.hasNext()) {
            if (ia.hasNext()) add(ia.next())
            if (ib.hasNext()) add(ib.next())
            if (ib.hasNext()) add(ib.next())
        }
    }

    // ---------- New releases ----------

    /**
     * Recent uploads (last ~6 weeks) by your favourite artists, topped up with new songs in the genres
     * you play. Uses YouTube search dates, so it's approximate.
     */
    suspend fun newReleases(limit: Int = 40): List<Track> = withContext(Dispatchers.IO) {
        val profile = profile()
        val artists = profile.favouriteArtists.take(8)
        val genreWords = Genres.all.filter { it.name in profile.favouriteGenres }.map { it.name }.take(2)
            .ifEmpty { listOf("hindi", "punjabi") }
        val queries = artists.map { "$it new song" } + genreWords.map { "new $it songs" } + listOf("new music this week")
        val found = coroutineScope {
            queries.map { q -> async { runCatching { Browse.recentSongs(q, maxAgeDays = 45) }.getOrDefault(emptyList()) } }.awaitAll()
        }
        val favs = artists.map { it.lowercase() }.toSet()
        found.flatten()
            .distinctBy { it.videoId }
            .sortedByDescending { (if (it.artist.lowercase() in favs) 1 else 0) }
            .filter { it.durationSec == 0L || it.durationSec in 90..600 }
            .take(limit)
    }

    /** More songs like [seed]: used to keep a Home row going once YouTube has nothing more. */
    suspend fun moreLike(seed: Track?, exclude: Set<String>, query: String): List<Track> = withContext(Dispatchers.IO) {
        val fromRadio = seed?.let { runCatching { Browse.radioPreview(it.videoId) }.getOrNull() }.orEmpty()
        val list = fromRadio.ifEmpty { runCatching { YouTubeMusic.searchSongs(query) }.getOrDefault(emptyList()) }
        list.musicOnly().filter { it.videoId !in exclude }
    }

    /** Liked songs, for callers that need the user's own pool. */
    suspend fun liked(): List<Track> = runCatching { Library.liked.first() }.getOrDefault(emptyList())
}
