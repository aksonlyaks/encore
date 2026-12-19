package dev.abhi.riff.playback

import dev.abhi.riff.library.Library
import dev.abhi.riff.youtube.Browse
import dev.abhi.riff.youtube.Track
import dev.abhi.riff.youtube.Versions
import dev.abhi.riff.youtube.YouTubeMusic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.abs

/**
 * Import a playlist from a link (JioSaavn, Spotify, Gaana, YouTube / YouTube Music, or any page
 * with schema.org playlist data such as Apple Music) or from pasted "Song – Artist" lines.
 * Only song names, artists and lengths are read; every song is then found on YouTube Music and
 * saved as a local Encore playlist. Nothing is downloaded from the other service.
 */
object PlaylistImport {
    data class Source(val title: String, val artist: String, val durationSec: Long)
    data class SourceList(val name: String, val service: String, val songs: List<Source>, val direct: List<Track>? = null)

    enum class Quality { GOOD, UNSURE, MISSING }
    data class Match(val source: Source, val track: Track?, val quality: Quality)

    sealed interface State {
        data object Idle : State
        data class Reading(val service: String) : State
        data class Matching(val name: String, val service: String, val done: Int, val total: Int) : State
        data class Ready(val name: String, val service: String, val matches: List<Match>) : State
        data class Saved(val name: String, val playlistId: String, val count: Int) : State
        data class Failed(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    fun reset() { _state.value = State.Idle }

    /** First link in shared text, e.g. "Check out this playlist on Spotify! https://…". */
    fun linkIn(text: String): String? = Regex("https?://\\S+").find(text)?.value?.trimEnd('.', ',', ')', '"')

    fun looksImportable(text: String): Boolean {
        val link = linkIn(text) ?: return text.lines().count { it.isNotBlank() } >= 2
        return listOf("jiosaavn.com", "saavn.com", "spotify.com", "spotify.link", "gaana.com", "music.apple.com", "youtube.com", "youtu.be")
            .any { link.contains(it) }
    }

    /** Reads [input] (a link or pasted lines) and matches every song on YouTube Music. */
    suspend fun start(input: String) {
        val text = input.trim()
        val link = linkIn(text)
        val service = link?.let(::serviceOf) ?: "Pasted list"
        _state.value = State.Reading(service)
        val list = runCatching { if (link != null) read(link) else pasted(text) }
            .getOrElse { _state.value = State.Failed("Couldn't read the playlist: ${it.message ?: it.javaClass.simpleName}"); return }
        list.direct?.let { tracks ->
            _state.value = State.Ready(list.name, list.service, tracks.map { Match(Source(it.title, it.artist, it.durationSec), it, Quality.GOOD) })
            return
        }
        if (list.songs.isEmpty()) {
            _state.value = State.Failed("No songs found. Private playlists can't be read — make it public or paste the song list instead.")
            return
        }
        val total = list.songs.size
        var done = 0
        _state.value = State.Matching(list.name, list.service, 0, total)
        val gate = Semaphore(3)
        val matches = coroutineScope {
            list.songs.map { s ->
                async {
                    gate.withPermit {
                        val m = match(s)
                        synchronized(this@PlaylistImport) { done++ }
                        _state.value = State.Matching(list.name, list.service, done, total)
                        m
                    }
                }
            }.awaitAll()
        }
        _state.value = State.Ready(list.name, list.service, matches)
    }

    /** Swap a match for another candidate the user picked. */
    fun choose(index: Int, track: Track) {
        val s = _state.value as? State.Ready ?: return
        _state.value = s.copy(matches = s.matches.toMutableList().also { it[index] = it[index].copy(track = track, quality = Quality.GOOD) })
    }

    suspend fun candidates(source: Source): List<Track> =
        runCatching { YouTubeMusic.searchSongs(query(source)) }.getOrDefault(emptyList()).take(8)

    suspend fun save(name: String) {
        val s = _state.value as? State.Ready ?: return
        val tracks = s.matches.mapNotNull { it.track }.distinctBy { it.videoId }
        val id = Library.createPlaylist(name)
        tracks.forEach { Library.addToPlaylist(id, it) }
        _state.value = State.Saved(name, id, tracks.size)
    }

    // ---------- Readers ----------

    private fun serviceOf(link: String) = when {
        "saavn" in link -> "JioSaavn"
        "spotify" in link -> "Spotify"
        "gaana" in link -> "Gaana"
        "music.apple.com" in link -> "Apple Music"
        "youtu" in link -> "YouTube"
        else -> "Web page"
    }

    suspend fun read(link: String): SourceList = withContext(Dispatchers.IO) {
        val url = if ("spotify.link" in link) resolveRedirect(link) else link
        when (serviceOf(url)) {
            "JioSaavn" -> jioSaavn(url)
            "Spotify" -> spotify(url)
            "YouTube" -> Browse.playlist(url, 500).let { SourceList(it.title, "YouTube", emptyList(), direct = it.tracks) }
            else -> schemaOrg(url, serviceOf(url))
        }
    }

    private fun jioSaavn(url: String): SourceList {
        val path = URL(url).path.trim('/').split('/')
        val token = path.last()
        val type = when {
            path.firstOrNull() == "album" -> "album"
            "mix" in path -> "mix"
            else -> "playlist"
        }
        val songs = mutableListOf<Source>()
        var name = "JioSaavn playlist"
        var page = 1
        while (page <= 10) {
            val api = "https://www.jiosaavn.com/api.php?__call=webapi.get&token=${enc(token)}&type=$type&p=$page&n=100" +
                "&includeMetaTags=0&ctx=web6dot0&api_version=4&_format=json&_marker=0"
            val json = JSONObject(get(api))
            name = unescape(json.optString("title").ifBlank { name })
            val list = json.optJSONArray("list") ?: break
            for (i in 0 until list.length()) {
                songs += jioSaavnSource(list.optJSONObject(i) ?: continue)
            }
            val count = json.optString("list_count").toIntOrNull() ?: songs.size
            if (list.length() == 0 || songs.size >= count || type == "album") break
            page++
        }
        if (songs.isEmpty() && type == "mix" && dev.abhi.riff.account.JioSaavnAccount.cookie() != null) {
            error("JioSaavn returned no songs for this mix even while signed in. Try Settings › JioSaavn › Test and send the report.")
        }
        if (songs.isEmpty() && type == "mix") {
            error(
                "JioSaavn makes Daily Mixes and other personal mixes for your account only, so they can't be read from a link. " +
                    "In JioSaavn, add the mix's songs to one of your playlists, make it public, and share that playlist link instead.",
            )
        }
        return SourceList(name, "JioSaavn", songs)
    }

    /** One song object from JioSaavn's web API. */
    fun jioSaavnSource(s: JSONObject): Source {
        val info = s.optJSONObject("more_info")
        val artists = info?.optJSONObject("artistMap")?.optJSONArray("primary_artists")
        val artist = artists?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("name") } }
            ?.joinToString(", ").orEmpty().ifBlank { s.optString("subtitle").substringBefore(" - ") }
        return Source(unescape(s.optString("title")), unescape(artist), info?.optString("duration")?.toLongOrNull() ?: 0)
    }

    private fun spotify(url: String): SourceList {
        val m = Regex("spotify\\.com/(?:intl-\\w+/)?(?:embed/)?(playlist|album)/([A-Za-z0-9]+)").find(url)
            ?: error("not a Spotify playlist or album link")
        val html = get("https://open.spotify.com/embed/${m.groupValues[1]}/${m.groupValues[2]}")
        val data = Regex("<script id=\"__NEXT_DATA__\" type=\"application/json\">(.*?)</script>", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.get(1) ?: error("Spotify page changed")
        val root = JSONObject(data)
        var list: JSONArray? = null
        var name: String? = null
        walk(root) { o ->
            if (list == null) o.optJSONArray("trackList")?.let { list = it }
            if (name == null && o.optString("type") in setOf("playlist", "album")) o.optString("name").ifBlank { null }?.let { name = it }
        }
        val songs = list?.let { l ->
            (0 until l.length()).mapNotNull { i ->
                val t = l.optJSONObject(i) ?: return@mapNotNull null
                Source(t.optString("title"), t.optString("subtitle"), t.optLong("duration") / 1000)
            }
        }.orEmpty()
        val title = name ?: Regex("<title[^>]*>(.*?)</title>").find(html)?.groupValues?.get(1)?.substringBefore(" - Spotify") ?: "Spotify playlist"
        return SourceList(unescape(title), "Spotify", songs)
    }

    /** Gaana, Apple Music and other pages that publish schema.org MusicPlaylist / MusicAlbum data. */
    private fun schemaOrg(url: String, service: String): SourceList {
        val html = get(url)
        val blocks = Regex("<script[^>]*type=\"application/ld\\+json\"[^>]*>(.*?)</script>", RegexOption.DOT_MATCHES_ALL)
            .findAll(html).map { it.groupValues[1].trim() }
        for (b in blocks) {
            val node = runCatching { JSONObject(b) }.getOrNull() ?: continue
            val tracks = node.optJSONArray("track") ?: node.optJSONObject("track")?.optJSONArray("itemListElement") ?: continue
            val songs = (0 until tracks.length()).mapNotNull { i ->
                val t = tracks.optJSONObject(i)?.let { it.optJSONObject("item") ?: it } ?: return@mapNotNull null
                val by = t.opt("byArtist")
                val artist = when (by) {
                    is JSONObject -> by.optString("name")
                    is JSONArray -> (0 until by.length()).joinToString(", ") { by.optJSONObject(it)?.optString("name").orEmpty() }
                    else -> ""
                }
                Source(unescape(t.optString("name")), unescape(artist), isoDuration(t.optString("duration")))
            }.filter { it.title.isNotBlank() }
            if (songs.isNotEmpty()) return SourceList(unescape(node.optString("name").ifBlank { "$service playlist" }), service, songs)
        }
        return SourceList("$service playlist", service, emptyList())
    }

    private fun pasted(text: String): SourceList {
        val songs = text.lines().map { it.trim().trimStart('-', '•', '*', ' ').replace(Regex("^\\d+[.)]\\s*"), "") }
            .filter { it.isNotBlank() }
            .map { line ->
                val parts = line.split(Regex("\\s+[-–—|]\\s+|\\s+by\\s+"), limit = 2)
                Source(parts[0].trim(), parts.getOrElse(1) { "" }.trim(), 0)
            }
        return SourceList("Imported playlist", "Pasted list", songs)
    }

    // ---------- Matching ----------

    private fun query(s: Source) = (s.title.substringBefore(" (From").substringBefore(" (from") + " " +
        s.artist.split(',', '&').firstOrNull().orEmpty()).trim()

    suspend fun match(s: Source): Match {
        val results = runCatching { YouTubeMusic.searchSongs(query(s)) }.getOrDefault(emptyList()).take(8)
        val best = results.maxByOrNull { score(s, it) } ?: return Match(s, null, Quality.MISSING)
        val sc = score(s, best)
        return Match(s, best, if (sc >= 1.2) Quality.GOOD else if (sc >= 0.6) Quality.UNSURE else Quality.MISSING)
            .let { if (it.quality == Quality.MISSING) it.copy(track = null) else it }
    }

    private fun words(x: String) = Versions.core(x).split(' ').filter { it.length > 1 }.toSet()

    private fun score(s: Source, t: Track): Double {
        val a = words(s.title); val b = words(t.title)
        val title = if (a.isEmpty()) 0.0 else a.intersect(b).size.toDouble() / a.size
        val artistsS = s.artist.lowercase().split(',', '&').map { it.trim() }.filter { it.isNotBlank() }
        val artistT = t.artist.lowercase()
        val artist = if (artistsS.isEmpty()) 0.3 else if (artistsS.any { it in artistT || artistT.removeSuffix(" - topic") in it }) 0.6 else 0.0
        val duration = when {
            s.durationSec <= 0 || t.durationSec <= 0 -> 0.2
            abs(s.durationSec - t.durationSec) <= 4 -> 0.5
            abs(s.durationSec - t.durationSec) <= 15 -> 0.2
            else -> -0.3
        }
        val variants = (Versions.kinds(t.title) - Versions.kinds(s.title)).size * 0.5
        return title + artist + duration - variants
    }

    // ---------- HTTP ----------

    private const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Accept-Language", "en-IN,en;q=0.9")
        if (c.url.host.endsWith("jiosaavn.com")) {
            dev.abhi.riff.account.JioSaavnAccount.cookie()?.let { c.setRequestProperty("Cookie", it) }
        }
        try {
            if (c.responseCode !in 200..299) error("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }

    private fun resolveRedirect(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false
        c.setRequestProperty("User-Agent", UA)
        return try { c.getHeaderField("Location") ?: url } finally { c.disconnect() }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun isoDuration(s: String): Long {
        val m = Regex("PT(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?").find(s) ?: return 0
        val (h, mi, se) = m.destructured
        return (h.toLongOrNull() ?: 0) * 3600 + (mi.toLongOrNull() ?: 0) * 60 + (se.toLongOrNull() ?: 0)
    }

    private fun unescape(s: String) = s.replace("&quot;", "\"").replace("&amp;", "&").replace("&#039;", "'").replace("&#39;", "'")

    private fun walk(node: Any?, visit: (JSONObject) -> Unit) {
        when (node) {
            is JSONObject -> { visit(node); node.keys().forEach { walk(node.opt(it), visit) } }
            is JSONArray -> for (i in 0 until node.length()) walk(node.opt(i), visit)
        }
    }
}
