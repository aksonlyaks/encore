package dev.abhi.riff.playback

import android.content.Context
import android.content.SharedPreferences
import dev.abhi.riff.account.JioSaavnAccount
import dev.abhi.riff.library.Library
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
import java.io.File

/**
 * Copies the user's JioSaavn library into local Encore playlists ("JioSaavn · …"):
 * personal and topic mixes, their own playlists and liked songs, each song matched on YouTube Music.
 * Everything is stored locally, so it stays after Disconnect (only the cookie is removed).
 */
object JioSaavnSync {
    private const val PREFIX = "JioSaavn · "
    private const val DAY_MS = 20 * 60 * 60 * 1000L

    data class Status(
        val running: Boolean = false,
        val step: String = "",
        val done: Int = 0,
        val total: Int = 0,
        val lastSync: Long = 0,
        val summary: String = "",
        val error: String? = null,
    )

    /** One synced JioSaavn list and the local playlist holding it. */
    data class Synced(val playlistId: String, val name: String, val category: String, val image: String?)

    private val _synced = MutableStateFlow<List<Synced>>(emptyList())
    val synced: StateFlow<List<Synced>> = _synced

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private lateinit var prefs: SharedPreferences
    private lateinit var cacheFile: File
    private val cache = mutableMapOf<String, Track?>()

    private class Collection(val key: String, val name: String, val songs: List<PlaylistImport.Source>, val category: String, val image: String?,
                             val times: List<Long?> = emptyList())

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.getSharedPreferences("jiosaavn_sync", Context.MODE_PRIVATE)
        cacheFile = File(context.filesDir, "jiosaavn_matches.json")
        _status.value = Status(lastSync = prefs.getLong("last", 0), summary = prefs.getString("summary", "").orEmpty())
        publish()
        scope.launch { migrate() }
        runCatching {
            val o = JSONObject(cacheFile.readText())
            o.keys().forEach { k ->
                val t = o.optJSONObject(k)
                cache[k] = t?.let { Track(it.getString("v"), it.getString("t"), it.getString("a"), it.optLong("d"), it.optString("i").ifBlank { null }) }
            }
        }
    }

    /** Daily refresh when connected (mixes change every day). */
    fun syncIfDue() {
        if (JioSaavnAccount.cookie() == null || job?.isActive == true) return
        if (System.currentTimeMillis() - prefs.getLong("last", 0) > DAY_MS) start()
    }

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            _status.value = _status.value.copy(running = true, step = "Reading your JioSaavn library", done = 0, total = 0, error = null)
            runCatching { sync() }.onFailure { e ->
                val msg = e.message.orEmpty()
                _status.value = _status.value.copy(
                    running = false,
                    error = if ("login" in msg.lowercase()) "JioSaavn signed you out — connect again to keep syncing." else "Sync stopped: ${msg.ifBlank { e.javaClass.simpleName }}",
                )
            }
        }
    }

    private suspend fun sync() {
        val launch = JioSaavnAccount.call("webapi.getLaunchData")
        val collections = mutableListOf<Collection>()
        for (key in listOf("mixes", "topic_mixes")) {
            val arr = launch.optJSONArray(key) ?: continue
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i) ?: continue
                val id = m.optString("id").ifBlank { continue }
                val songs = runCatching { songsOf(JioSaavnAccount.call("mix.getDetails", "listid=${enc(id)}&n=50&p=1")) }.getOrDefault(emptyList())
                if (songs.isNotEmpty()) collections += Collection("$key:${m.optString("title")}", unescape(m.optString("title")), songs,
                    if (key == "mixes") "mix" else "topic", big(m.optString("image")))
            }
        }
        _status.value = _status.value.copy(step = "Reading your recently played")
        val (recent, times) = runCatching { history(launch) }.getOrDefault(emptyList<PlaylistImport.Source>() to emptyList())
        if (recent.isNotEmpty()) collections += Collection("recent", "Recently played", recent, "recent", null, times)
        val lib = JioSaavnAccount.call("library.getAll")
        val playlists = lib.optJSONArray("playlist") ?: JSONArray()
        for (i in 0 until playlists.length()) {
            val id = idOf(playlists.opt(i)) ?: continue
            var name = "Playlist"
            var image: String? = null
            val songs = mutableListOf<PlaylistImport.Source>()
            var page = 1
            while (page <= 10) {
                val p = runCatching { JioSaavnAccount.call("playlist.getDetails", "listid=${enc(id)}&n=100&p=$page") }.getOrNull() ?: break
                name = unescape(p.optString("title").ifBlank { name })
                if (image == null) image = big(p.optString("image"))
                val got = songsOf(p)
                songs += got
                if (got.isEmpty() || songs.size >= (p.optString("list_count").toIntOrNull() ?: 0)) break
                page++
            }
            if (songs.isNotEmpty()) collections += Collection("playlist:$id", name, songs, "playlist", image)
        }
        val liked = lib.optJSONArray("song") ?: JSONArray()
        val likedSongs = mutableListOf<PlaylistImport.Source>()
        val ids = mutableListOf<String>()
        for (i in 0 until liked.length()) {
            val v = liked.opt(i)
            if (v is JSONObject && v.optString("title").isNotBlank()) likedSongs += PlaylistImport.jioSaavnSource(v) else idOf(v)?.let(ids::add)
        }
        ids.chunked(50).forEach { chunk ->
            runCatching { songsOf(JioSaavnAccount.call("song.getDetails", "pids=${enc(chunk.joinToString(","))}"), "songs") }
                .getOrNull()?.let(likedSongs::addAll)
        }
        if (likedSongs.isNotEmpty()) collections += Collection("liked", "Liked songs", likedSongs, "liked", null)

        val total = collections.sumOf { it.songs.size }
        var done = 0
        var historyAdded = 0
        val gate = Semaphore(3)
        for (c in collections) {
            _status.value = _status.value.copy(step = "Matching ${c.name}", done = done, total = total)
            val matched = coroutineScope {
                c.songs.map { s ->
                    async {
                        val t = gate.withPermit { matchCached(s) }
                        synchronized(this@JioSaavnSync) { done++ }
                        _status.value = _status.value.copy(done = done)
                        t
                    }
                }.awaitAll()
            }
            val tracks = matched.filterNotNull().distinctBy { it.videoId }
            if (c.category == "recent") {
                val idx = matched.indices.filter { matched[it] != null }
                historyAdded = ExternalHistory.record("jiosaavn", idx.map { matched[it]!! }, idx.map { c.times.getOrNull(it) })
            }
            writePlaylist(c, tracks)
            saveCache()
        }
        // Drop mixes JioSaavn no longer offers (topic mixes rotate).
        if (collections.any { it.category == "mix" || it.category == "topic" }) {
            val keep = collections.map { it.key }.toSet()
            val map = JSONObject(prefs.getString("map", "{}") ?: "{}")
            for (k in map.keys().asSequence().toList()) {
                val e = map.optJSONObject(k) ?: continue
                if (e.optString("cat") in setOf("mix", "topic") && k !in keep) {
                    runCatching { Library.deletePlaylist(e.optString("id")) }
                    map.remove(k)
                }
            }
            prefs.edit().putString("map", map.toString()).apply()
            publish()
        }
        val mixes = collections.count { it.key.startsWith("mixes") || it.key.startsWith("topic_mixes") }
        val pls = collections.count { it.key.startsWith("playlist:") }
        val summary = "$mixes mixes · $pls playlists · ${likedSongs.size} liked songs" +
            (if (recent.isNotEmpty()) " · ${recent.size} recently played (+$historyAdded to stats)" else "")
        val now = System.currentTimeMillis()
        prefs.edit().putLong("last", now).putString("summary", summary).apply()
        _status.value = Status(lastSync = now, summary = summary)
    }

    /**
     * Recently played, newest first. Taken from a launch-data section whose name mentions history/recent,
     * else from the first history call that answers. Play times are used when the items carry them.
     */
    private fun history(launch: JSONObject): Pair<List<PlaylistImport.Source>, List<Long?>> {
        val arrays = mutableListOf<JSONArray>()
        launch.keys().asSequence().filter { HISTORY_KEY.containsMatchIn(it) }.forEach { k -> listOf(launch.opt(k)).forEach { v -> arrayIn(v)?.let(arrays::add) } }
        if (arrays.none { it.length() > 0 }) for (call in HISTORY_CALLS) {
            val a = runCatching { arrayIn(JioSaavnAccount.call(call, "n=50&p=1")) }.getOrNull()
            if (a != null && a.length() > 0) { arrays += a; break }
        }
        val arr = arrays.firstOrNull { it.length() > 0 } ?: return emptyList<PlaylistImport.Source>() to emptyList()
        val songs = mutableListOf<PlaylistImport.Source>()
        val times = mutableListOf<Long?>()
        val ids = mutableListOf<Pair<String, Long?>>()
        for (i in 0 until minOf(arr.length(), 100)) {
            val v = arr.opt(i)
            val o = v as? JSONObject
            if (o != null && o.optString("type", "song") != "song") continue
            if (o != null && o.optString("title").isNotBlank()) { songs += PlaylistImport.jioSaavnSource(o); times += timeOf(o) }
            else idOf(v)?.let { ids += it to (o?.let(::timeOf)) }
        }
        if (songs.isEmpty() && ids.isNotEmpty()) ids.chunked(50).forEach { chunk ->
            val got = runCatching { JioSaavnAccount.call("song.getDetails", "pids=${enc(chunk.joinToString(",") { it.first })}") }.getOrNull()
            val byId = mutableMapOf<String, JSONObject>()
            got?.optJSONArray("songs")?.let { a -> for (j in 0 until a.length()) a.optJSONObject(j)?.let { byId[it.optString("id")] = it } }
            chunk.forEach { (id, t) -> byId[id]?.let { songs += PlaylistImport.jioSaavnSource(it); times += t } }
        }
        val keep = songs.indices.filter { songs[it].title.isNotBlank() }
        return keep.map { songs[it] } to keep.map { times[it] }
    }

    private fun arrayIn(v: Any?): JSONArray? = when (v) {
        is JSONArray -> v
        is JSONObject -> listOf("list", "songs", "data", "history", "items").firstNotNullOfOrNull { v.optJSONArray(it) }
        else -> null
    }

    /** A play time in ms from common field names (seconds or ms), else null. */
    private fun timeOf(o: JSONObject): Long? {
        val more = o.optJSONObject("more_info")
        for (k in listOf("played_at", "last_played", "lastPlayed", "timestamp", "ts", "time", "added_on")) {
            val raw = o.opt(k) ?: more?.opt(k) ?: continue
            val n = raw.toString().toLongOrNull() ?: continue
            return if (n < 10_000_000_000L) n * 1000 else n
        }
        return null
    }

    private suspend fun matchCached(s: PlaylistImport.Source): Track? {
        val key = "${s.title}|${s.artist}|${s.durationSec}".lowercase()
        synchronized(cache) { if (key in cache) return cache[key] }
        val m = PlaylistImport.match(s)
        val t = if (m.quality == PlaylistImport.Quality.MISSING) null else m.track
        synchronized(cache) { cache[key] = t }
        return t
    }

    /** Replaces the local copy of [c] (one Encore playlist per JioSaavn list). */
    private suspend fun writePlaylist(c: Collection, tracks: List<Track>) {
        if (tracks.isEmpty()) return
        val map = JSONObject(prefs.getString("map", "{}") ?: "{}")
        (map.optJSONObject(c.key)?.optString("id") ?: map.optString(c.key)).takeIf { it.isNotBlank() && !it.startsWith("{") }?.let { old ->
            if (Library.playlist(old).first() != null) Library.deletePlaylist(old)
        }
        val id = Library.createPlaylist(PREFIX + c.name)
        tracks.forEach { Library.addToPlaylist(id, it) }
        map.put(c.key, JSONObject().put("id", id).put("name", c.name).put("cat", c.category).put("img", c.image ?: tracks.first().thumbnailUrl ?: ""))
        prefs.edit().putString("map", map.toString()).apply()
        publish()
    }

    /** v0.9.9 stored plain playlist ids; turn them into entries with category and name so the tab and Home row see them. */
    private suspend fun migrate() {
        val map = runCatching { JSONObject(prefs.getString("map", "{}") ?: "{}") }.getOrNull() ?: return
        var changed = false
        for (k in map.keys().asSequence().toList()) {
            val id = map.opt(k) as? String ?: continue
            val pl = runCatching { Library.playlist(id).first() }.getOrNull()
            if (pl == null) { map.remove(k); changed = true; continue }
            val cat = when {
                k.startsWith("mixes:") -> "mix"
                k.startsWith("topic_mixes:") -> "topic"
                k == "liked" -> "liked"
                else -> "playlist"
            }
            val thumb = runCatching { Library.playlistTracks(id).first().firstOrNull()?.thumbnailUrl }.getOrNull()
            map.put(k, JSONObject().put("id", id).put("name", pl.title.removePrefix(PREFIX)).put("cat", cat).put("img", thumb ?: ""))
            changed = true
        }
        if (changed) { prefs.edit().putString("map", map.toString()).apply(); publish() }
    }

    private fun publish() {
        val map = runCatching { JSONObject(prefs.getString("map", "{}") ?: "{}") }.getOrDefault(JSONObject())
        val order = listOf("recent", "mix", "topic", "playlist", "liked")
        _synced.value = map.keys().asSequence().mapNotNull { k -> map.optJSONObject(k) }.map {
            Synced(it.optString("id"), it.optString("name"), it.optString("cat"), it.optString("img").ifBlank { null })
        }.filter { it.playlistId.isNotBlank() }.sortedBy { order.indexOf(it.category) }.toList()
    }

    private val HISTORY_KEY = Regex("hist|recent", RegexOption.IGNORE_CASE)
    private val HISTORY_CALLS = listOf("webapi.getHistory", "user.getHistory", "history.get", "library.getHistory")

    private fun big(url: String) = url.ifBlank { null }?.replace("150x150", "500x500")?.replace("50x50", "500x500")

    private fun saveCache() = runCatching {
        val o = JSONObject()
        synchronized(cache) {
            cache.forEach { (k, t) ->
                o.put(k, t?.let { JSONObject().put("v", it.videoId).put("t", it.title).put("a", it.artist).put("d", it.durationSec).put("i", it.thumbnailUrl ?: "") } ?: JSONObject.NULL)
            }
        }
        cacheFile.writeText(o.toString())
    }

    private fun songsOf(json: JSONObject, key: String = "list"): List<PlaylistImport.Source> {
        val list = json.optJSONArray(key) ?: return emptyList()
        return (0 until list.length()).mapNotNull { list.optJSONObject(it)?.let(PlaylistImport::jioSaavnSource) }
            .filter { it.title.isNotBlank() }
    }

    private fun idOf(v: Any?): String? = when (v) {
        is String -> v.ifBlank { null }
        is Number -> v.toString()
        is JSONObject -> v.optString("id").ifBlank { null }
        else -> null
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
    private fun unescape(s: String) = s.replace("&quot;", "\"").replace("&amp;", "&").replace("&#039;", "'").replace("&#39;", "'")
}
