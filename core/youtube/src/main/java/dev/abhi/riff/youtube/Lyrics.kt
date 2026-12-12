package dev.abhi.riff.youtube

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

data class LyricLine(val timeMs: Long, val text: String)

data class Lyrics(
    val synced: List<LyricLine>?,
    val plain: String?,
    val instrumental: Boolean = false,
    val source: String = "LRCLIB",
) {
    val isEmpty get() = synced.isNullOrEmpty() && plain.isNullOrBlank() && !instrumental
}

/**
 * Lyrics from LRCLIB (free, no key). Tries an exact title/artist/duration match first, then
 * searches with cleaned-up YouTube titles ("Song | Movie | Artist", "(Official Video)" …),
 * accepting a result only when its duration is within a few seconds of the song's.
 * Results (including "not found") are cached on disk.
 */
object LyricsRepo {
    private const val TAG = "Lyrics"
    private const val API = "https://lrclib.net/api"
    private const val UA = "Encore/0.5 (personal YouTube Music player; https://github.com/)"
    private const val MISS_TTL_MS = 3L * 24 * 60 * 60 * 1000

    private val memory = ConcurrentHashMap<String, Lyrics>()
    @Volatile private var dir: File? = null

    fun init(cacheDir: File) {
        dir = File(cacheDir, "lyrics").apply { mkdirs() }
    }

    /** Returns lyrics, an empty [Lyrics] when none exist, or throws on network failure. */
    suspend fun get(videoId: String, title: String, artist: String, durationSec: Long): Lyrics =
        withContext(Dispatchers.IO) {
            memory[videoId]?.let { return@withContext it }
            readDisk(videoId)?.let { memory[videoId] = it; return@withContext it }
            val found = fetch(title, artist, durationSec)
            val result = found?.let(::toLyrics) ?: Lyrics(null, null)
            memory[videoId] = result
            writeDisk(videoId, found)
            result
        }

    private fun fetch(rawTitle: String, rawArtist: String, durationSec: Long): JSONObject? {
        val artist = cleanArtist(rawArtist)
        val titleParts = splitTitle(rawTitle)
        val title = titleParts.first()
        // Exact match only makes sense when the uploader is the artist (Topic channels, VEVO).

        // 1) Exact signature match.
        if (durationSec > 0) {
            getJson("$API/get", mapOf("track_name" to title, "artist_name" to artist, "duration" to "$durationSec"))
                ?.let { if (it.hasLyrics()) return it }
        }
        // 2) Searches, best first. "A - B" uploads are tried both ways round (song first is
        //    common for Indian labels: "Kesariya - Brahmastra | …", artist first elsewhere).
        val queries = buildList {
            for (t in titleParts) {
                add(mapOf("track_name" to t, "artist_name" to artist))
                add(mapOf("q" to "$t $artist"))
            }
            if (titleParts.size > 1) add(mapOf("track_name" to titleParts[0], "artist_name" to titleParts[1]))
            if (titleParts.size > 1) add(mapOf("track_name" to titleParts[1], "artist_name" to titleParts[0]))
            titleParts.forEach { add(mapOf("track_name" to it)) }
        }.distinct()
        for (params in queries) {
            val results = getArray("$API/search", params) ?: continue
            pick(results, durationSec)?.let { return it }
        }
        return null
    }

    private fun pick(results: JSONArray, durationSec: Long): JSONObject? {
        val items = (0 until results.length()).map { results.getJSONObject(it) }.filter { it.hasLyrics() }
        if (items.isEmpty()) return null
        val close = if (durationSec > 0) {
            items.filter { abs(it.optDouble("duration", 0.0) - durationSec) <= 4.0 }
        } else items
        return close.firstOrNull { !it.optString("syncedLyrics").isNullOrBlank() && it.optString("syncedLyrics") != "null" }
            ?: close.firstOrNull()
    }

    private fun JSONObject.hasLyrics() = optBoolean("instrumental") ||
        listOf("syncedLyrics", "plainLyrics").any { k -> !isNull(k) && optString(k).isNotBlank() }

    private fun toLyrics(o: JSONObject): Lyrics {
        val synced = o.takeUnless { it.isNull("syncedLyrics") }?.optString("syncedLyrics")?.let(::parseLrc)
        val plain = o.takeUnless { it.isNull("plainLyrics") }?.optString("plainLyrics")?.takeIf { it.isNotBlank() }
        return Lyrics(synced?.takeIf { it.isNotEmpty() }, plain, o.optBoolean("instrumental"))
    }

    private val TAG_RE = Regex("""\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?]""")

    fun parseLrc(lrc: String): List<LyricLine> = lrc.lineSequence().flatMap { line ->
        val tags = TAG_RE.findAll(line).toList()
        if (tags.isEmpty()) return@flatMap emptySequence()
        val text = line.substring(tags.last().range.last + 1).trim()
        tags.asSequence().map { m ->
            val (mm, ss, frac) = m.destructured
            val fracMs = when (frac.length) { 0 -> 0; 1 -> frac.toInt() * 100; 2 -> frac.toInt() * 10; else -> frac.take(3).toInt() }
            LyricLine(mm.toLong() * 60_000 + ss.toLong() * 1000 + fracMs, text)
        }
    }.sortedBy { it.timeMs }.toList()

    // ---- title cleanup ----

    private val NOISE = Regex(
        """\s*[(\[][^)\]]*(official|video|audio|lyric|visuali[sz]er|full song|hd|4k|remaster|mv|m/v|from|feat\.?|ft\.?)[^)\]]*[)\]]""",
        RegexOption.IGNORE_CASE,
    )
    private val FEAT = Regex("""\s+(feat\.?|ft\.?|featuring)\s+.*$""", RegexOption.IGNORE_CASE)

    /** Candidate titles: the main title first, then the other half of "A - B" uploads. */
    fun splitTitle(raw: String): List<String> {
        var t = NOISE.replace(raw, "")
        t = t.split('|', '•', '｜').first()
        t = FEAT.replace(t, "").trim()
        val dash = t.split(" - ", " – ", " — ").map { it.trim() }.filter { it.isNotEmpty() }
        return if (dash.size >= 2) listOf(dash.first(), dash.last()) else listOf(t)
    }

    fun cleanArtist(raw: String): String = raw
        .removeSuffix(" - Topic")
        .replace(Regex("""VEVO$""", RegexOption.IGNORE_CASE), "")
        .split(',', '&').first()
        .trim()

    // ---- network + disk ----

    private fun getJson(url: String, params: Map<String, String>): JSONObject? =
        request(url, params)?.let { runCatching { JSONObject(it) }.getOrNull() }

    private fun getArray(url: String, params: Map<String, String>): JSONArray? =
        request(url, params)?.let { runCatching { JSONArray(it) }.getOrNull() }

    private fun request(url: String, params: Map<String, String>): String? {
        val httpUrl = url.toHttpUrl().newBuilder().apply { params.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        val req = Request.Builder().url(httpUrl).header("User-Agent", UA).build()
        YouTubeMusic.downloader.client.newCall(req).execute().use { resp ->
            if (resp.code == 404) return null
            if (!resp.isSuccessful) throw java.io.IOException("LRCLIB HTTP ${resp.code}")
            return resp.body.string()
        }
    }

    private fun readDisk(videoId: String): Lyrics? {
        val f = File(dir ?: return null, "$videoId.json")
        if (!f.exists()) return null
        return runCatching {
            val text = f.readText()
            if (text == "{}") {
                if (System.currentTimeMillis() - f.lastModified() > MISS_TTL_MS) { f.delete(); null }
                else Lyrics(null, null)
            } else toLyrics(JSONObject(text))
        }.onFailure { Log.w(TAG, "Bad cache for $videoId", it) }.getOrNull()
    }

    private fun writeDisk(videoId: String, raw: JSONObject?) {
        val d = dir ?: return
        runCatching {
            val slim = raw?.let {
                JSONObject()
                    .put("syncedLyrics", it.opt("syncedLyrics"))
                    .put("plainLyrics", it.opt("plainLyrics"))
                    .put("instrumental", it.optBoolean("instrumental"))
            }
            File(d, "$videoId.json").writeText(slim?.toString() ?: "{}")
        }
    }
}
