package dev.abhi.riff

import android.content.Context
import android.content.SharedPreferences
import dev.abhi.riff.account.AmazonMusicAccount
import dev.abhi.riff.library.Library
import dev.abhi.riff.playback.ExternalHistory
import dev.abhi.riff.playback.PlaylistImport
import dev.abhi.riff.youtube.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * One-button Amazon Music sync: the hidden web player ([AmazonCapture]) opens your playlists and
 * library songs; the rows it downloads are matched on YouTube Music and saved as local
 * "Amazon · …" playlists, kept after Disconnect.
 */
object AmazonSync {
    private const val PREFIX = "Amazon · "
    private const val DAY_MS = 20 * 60 * 60 * 1000L

    data class Status(val running: Boolean = false, val step: String = "", val done: Int = 0, val total: Int = 0,
                      val lastSync: Long = 0, val summary: String = "", val error: String? = null)

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private lateinit var prefs: SharedPreferences
    private lateinit var app: Context
    private val cache = mutableMapOf<String, Track?>()

    internal data class Row(val title: String, val artist: String, val durationSec: Long)

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        app = context.applicationContext
        prefs = app.getSharedPreferences("amazon_sync", Context.MODE_PRIVATE)
        _status.value = Status(lastSync = prefs.getLong("last", 0), summary = prefs.getString("summary", "").orEmpty())
    }

    fun syncIfDue() {
        if (AmazonMusicAccount.cookie() == null || job?.isActive == true) return
        if (System.currentTimeMillis() - prefs.getLong("last", 0) > DAY_MS) start()
    }

    fun start() {
        if (job?.isActive == true || AmazonMusicAccount.cookie() == null) return
        job = scope.launch {
            _status.value = _status.value.copy(running = true, step = "Opening Amazon Music", done = 0, total = 0, error = null)
            runCatching { sync() }.onFailure {
                _status.value = _status.value.copy(running = false, error = "Sync stopped: ${it.message ?: it.javaClass.simpleName}")
            }
        }
    }

    private suspend fun sync() {
        val lists = mutableListOf<Triple<String, String, List<Row>>>() // key, name, rows
        var hint = ""
        AmazonCapture.withSession(app) { s ->
            _status.value = _status.value.copy(step = "Reading your playlists")
            val home = s.open("my/playlists", scrolls = 2)
            val playlists = linkedMapOf<String, String>()
            home.forEach { body -> walk(parse(body)) { o -> playlistLink(o)?.let { (path, name) -> playlists.putIfAbsent(path, name) } } }
            _status.value = _status.value.copy(step = "Reading your library songs")
            val songs = rows(s.open("my/songs", scrolls = 6))
            if (songs.isNotEmpty()) lists += Triple("library", "Library songs", songs)
            else hint = firstRowKeys(home)
            _status.value = _status.value.copy(step = "Reading your recently played")
            var recent = recentRows(s.open("my/recently-played", waitMs = 8_000, scrolls = 2))
            if (recent.isEmpty()) recent = recentRows(s.open("", waitMs = 8_000, scrolls = 2))
            if (recent.isNotEmpty()) lists += Triple("recent", "Recently played", recent)
            for ((i, e) in playlists.entries.take(40).withIndex()) {
                _status.value = _status.value.copy(step = "Reading playlist ${i + 1} of ${minOf(playlists.size, 40)}")
                val r = rows(s.open(e.key, waitMs = 8_000, scrolls = 4))
                if (r.isNotEmpty()) lists += Triple("pl:${e.key}", e.value, r)
            }
        }
        if (lists.isEmpty()) error("no songs found in Amazon's pages" + if (hint.isNotBlank()) " (row fields: $hint)" else "")

        val total = lists.sumOf { it.third.size }
        var done = 0
        val gate = Semaphore(3)
        var historyAdded = 0
        val map = JSONObject(prefs.getString("map", "{}") ?: "{}")
        for ((key, name, rows) in lists) {
            _status.value = _status.value.copy(step = "Matching $name", done = done, total = total)
            val matched = coroutineScope {
                rows.map { r ->
                    async {
                        val t = gate.withPermit { match(r) }
                        synchronized(this@AmazonSync) { done++ }
                        _status.value = _status.value.copy(done = done)
                        t
                    }
                }.awaitAll()
            }.filterNotNull()
            if (key == "recent") historyAdded = ExternalHistory.record("amazon", matched)
            val tracks = matched.distinctBy { it.videoId }
            if (tracks.isEmpty()) continue
            map.optString(key).takeIf { it.isNotBlank() }?.let { old -> if (Library.playlist(old).first() != null) Library.deletePlaylist(old) }
            val id = Library.createPlaylist(PREFIX + name)
            tracks.forEach { Library.addToPlaylist(id, it) }
            map.put(key, id)
            prefs.edit().putString("map", map.toString()).apply()
        }
        val songs = lists.firstOrNull { it.first == "library" }?.third?.size ?: 0
        val recentCount = lists.firstOrNull { it.first == "recent" }?.third?.size ?: 0
        val summary = "${lists.count { it.first.startsWith("pl:") }} playlists · $songs library songs" +
            (if (recentCount > 0) " · $recentCount recently played (+$historyAdded to stats)" else "")
        val now = System.currentTimeMillis()
        prefs.edit().putLong("last", now).putString("summary", summary).apply()
        _status.value = Status(lastSync = now, summary = summary)
    }

    private suspend fun match(r: Row): Track? {
        val key = "${r.title}|${r.artist}".lowercase()
        synchronized(cache) { if (key in cache) return cache[key] }
        val m = PlaylistImport.match(PlaylistImport.Source(r.title, r.artist, r.durationSec))
        val t = if (m.quality == PlaylistImport.Quality.MISSING) null else m.track
        synchronized(cache) { cache[key] = t }
        return t
    }

    // ---------- Parsing the web player's JSON ----------

    private fun parse(body: String): Any? = runCatching { JSONTokener(body).nextValue() }.getOrNull()

    private fun walk(n: Any?, visit: (JSONObject) -> Unit) {
        when (n) {
            is JSONObject -> { visit(n); n.keys().forEach { walk(n.opt(it), visit) } }
            is JSONArray -> for (i in 0 until n.length()) walk(n.opt(i), visit)
        }
    }

    private fun text(v: Any?): String = when (v) {
        is String -> v
        is JSONObject -> v.optString("text").ifBlank { v.optString("label") }
        else -> ""
    }.trim()

    private fun isRow(o: JSONObject) = o.optString("interface").let { it.endsWith("RowItemElement") || it.endsWith("TrackRowElement") }

    /** Song rows: title in primaryText, artist in the first secondary text, duration "m:ss" anywhere among them. */
    private fun rows(bodies: List<String>): List<Row> {
        val out = linkedMapOf<String, Row>()
        bodies.forEach { b ->
            walk(parse(b)) { o ->
                if (!isRow(o)) return@walk
                val title = text(o.opt("primaryText"))
                if (title.isBlank()) return@walk
                val secondary = listOf("secondaryText1", "secondaryText", "secondaryText2", "secondaryText3", "subText")
                    .map { text(o.opt(it)) }.filter { it.isNotBlank() }
                val dur = secondary.firstNotNullOfOrNull { duration(it) } ?: 0
                val artist = secondary.firstOrNull { duration(it) == null }.orEmpty()
                out.putIfAbsent("$title|$artist".lowercase(), Row(title, artist, dur))
            }
        }
        return out.values.toList()
    }

    private val RECENT = Regex("recently played|recents|played recently", RegexOption.IGNORE_CASE)

    /**
     * Songs under a section headed "Recently played" (the dedicated page or the Home shelf), newest first:
     * song rows, or tiles that link to a track. Other shelves are ignored.
     */
    internal fun recentRows(bodies: List<String>): List<Row> {
        val out = linkedMapOf<String, Row>()
        bodies.forEach { b ->
            walk(parse(b)) { o ->
                val head = listOf("header", "headerText", "title", "label").map { text(o.opt(it)) }.firstOrNull { it.isNotBlank() }.orEmpty()
                if (!RECENT.containsMatchIn(head)) return@walk
                o.keys().forEach { k ->
                    if (k in setOf("header", "headerText", "title", "label")) return@forEach
                    walk(o.opt(k)) { c ->
                        val title = text(c.opt("primaryText"))
                        if (title.isBlank()) return@walk
                        val link = c.optJSONObject("primaryLink")?.let { l -> listOf("deeplink", "url", "path").joinToString(" ") { l.optString(it) } }.orEmpty()
                        if (!isRow(c) && "trackAsin" !in link && "/tracks/" !in link) return@walk
                        val secondary = listOf("secondaryText1", "secondaryText", "secondaryText2", "secondaryText3", "subText")
                            .map { text(c.opt(it)) }.filter { it.isNotBlank() }
                        val artist = secondary.firstOrNull { duration(it) == null }.orEmpty()
                        out.putIfAbsent("$title|$artist".lowercase(), Row(title, artist, secondary.firstNotNullOfOrNull { duration(it) } ?: 0))
                    }
                }
            }
        }
        return out.values.toList()
    }

    /** Section headings that mention recently played (for the test report). */
    internal fun recentHeadings(bodies: List<String>): Int {
        var n = 0
        bodies.forEach { b -> walk(parse(b)) { o -> if (listOf("header", "headerText", "title", "label").any { RECENT.containsMatchIn(text(o.opt(it))) }) n++ } }
        return n
    }

    private fun duration(s: String): Long? = Regex("^(?:(\\d+):)?(\\d{1,2}):(\\d{2})$").find(s.trim())?.destructured?.let { (h, m, sec) ->
        (h.toLongOrNull() ?: 0) * 3600 + m.toLong() * 60 + sec.toLong()
    }

    /** A playlist tile: a link whose deeplink/url points at a playlist page. */
    private fun playlistLink(o: JSONObject): Pair<String, String>? {
        val link = o.optJSONObject("primaryLink") ?: return null
        val path = listOf("deeplink", "url", "path").map { link.optString(it) }.firstOrNull { "playlists/" in it } ?: return null
        val clean = "/" + path.substringAfter("amazon.in/").trimStart('/').substringBefore('?')
        if (!Regex("/(my/)?playlists/[A-Za-z0-9_-]{6,}").containsMatchIn(clean)) return null
        val name = text(o.opt("primaryText")).ifBlank { return null }
        return clean to name
    }

    private fun firstRowKeys(bodies: List<String>): String {
        bodies.forEach { b -> var k = ""; walk(parse(b)) { o -> if (k.isEmpty() && isRow(o)) k = o.keys().asSequence().take(14).joinToString(",") }; if (k.isNotEmpty()) return k }
        return ""
    }
}
