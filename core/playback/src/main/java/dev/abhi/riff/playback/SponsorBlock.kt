package dev.abhi.riff.playback

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import dev.abhi.riff.youtube.YouTubeMusic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

data class Segment(
    val uuid: String,
    val category: String,
    val startMs: Long,
    val endMs: Long,
    val videoDurationMs: Long,
)

/**
 * Community-marked segments from SponsorBlock (the same source SmartTube uses).
 *
 * Uses the privacy-preserving endpoint: only the first 4 hex chars of SHA-256(videoId) are sent,
 * and the matching video is picked from the returned bucket locally. Results (including "none")
 * are cached for 3 days; categories are filtered at skip time so the cache ignores settings.
 */
object SponsorBlock {
    const val NON_MUSIC = "music_offtopic"
    val SPONSOR_CATEGORIES = setOf("sponsor", "selfpromo")
    private val ALL = listOf(NON_MUSIC) + SPONSOR_CATEGORIES

    private const val TAG = "SponsorBlock"
    private const val API = "https://sponsor.ajay.app/api/skipSegments/"
    private const val TTL_MS = 3L * 24 * 60 * 60 * 1000

    private val memory = ConcurrentHashMap<String, List<Segment>>()
    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        if (prefs == null) prefs = context.applicationContext.getSharedPreferences("sponsorblock", Context.MODE_PRIVATE)
    }

    suspend fun segments(videoId: String): List<Segment> = withContext(Dispatchers.IO) {
        memory[videoId]?.let { return@withContext it }
        readCache(videoId)?.let { memory[videoId] = it; return@withContext it }
        val fetched = runCatching { fetch(videoId) }
            .onFailure { Log.d(TAG, "Lookup failed for $videoId", it) }
            .getOrNull() ?: return@withContext emptyList() // don't cache failures
        memory[videoId] = fetched.first
        writeCache(videoId, fetched.second)
        fetched.first
    }

    private fun fetch(videoId: String): Pair<List<Segment>, String> {
        val prefix = MessageDigest.getInstance("SHA-256").digest(videoId.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(4)
        val categories = ALL.joinToString(",", "[", "]") { "\"$it\"" }
        val url = "$API$prefix?categories=${java.net.URLEncoder.encode(categories, "UTF-8")}"
        val req = Request.Builder().url(url).header("User-Agent", "Encore/0.5").build()
        YouTubeMusic.downloader.client.newCall(req).execute().use { resp ->
            if (resp.code == 404) return emptyList<Segment>() to "[]"
            if (!resp.isSuccessful) throw java.io.IOException("SponsorBlock HTTP ${resp.code}")
            val bucket = JSONArray(resp.body.string())
            for (i in 0 until bucket.length()) {
                val v = bucket.getJSONObject(i)
                if (v.optString("videoID") == videoId) {
                    val raw = v.getJSONArray("segments").toString()
                    return parse(raw) to raw
                }
            }
            return emptyList<Segment>() to "[]"
        }
    }

    private fun parse(raw: String): List<Segment> {
        val arr = JSONArray(raw)
        return (0 until arr.length()).map { arr.getJSONObject(it) }
            .filter { it.optString("actionType", "skip") == "skip" }
            .mapNotNull { o ->
                val seg = o.optJSONArray("segment") ?: return@mapNotNull null
                Segment(
                    uuid = o.optString("UUID"),
                    category = o.optString("category"),
                    startMs = (seg.getDouble(0) * 1000).toLong(),
                    endMs = (seg.getDouble(1) * 1000).toLong(),
                    videoDurationMs = (o.optDouble("videoDuration", 0.0) * 1000).toLong(),
                )
            }
            .filter { it.endMs > it.startMs }
            .sortedBy { it.startMs }
    }

    private fun readCache(videoId: String): List<Segment>? {
        val p = prefs ?: return null
        val at = p.getLong("$videoId@t", 0L)
        if (at == 0L || System.currentTimeMillis() - at > TTL_MS) return null
        return runCatching { parse(p.getString(videoId, "[]") ?: "[]") }.getOrNull()
    }

    private fun writeCache(videoId: String, raw: String) {
        val p = prefs ?: return
        if (p.all.size > 6000) p.edit().clear().apply()
        p.edit().putString(videoId, raw).putLong("$videoId@t", System.currentTimeMillis()).apply()
    }
}
