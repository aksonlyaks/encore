package dev.abhi.riff.account

import dev.abhi.riff.youtube.Track
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Reads and writes the signed-in account's library through the YouTube TV (TVHTML5) client, the
 * only client that accepted the TV sign-in token in the Phase 2.5 test.
 *
 * Parsing is deliberately broad: TV responses mix several renderer types depending on the page,
 * so every known song/video renderer is recognised wherever it appears in the response.
 */
object TvLibrary {

    data class RemotePlaylist(val browseId: String, val title: String, val subtitle: String, val thumbnailUrl: String?)

    data class TrackPage(val tracks: List<Track>, val pages: Int, val firstPageRaw: String?)

    /** Raw first-page JSON of the last browse per browseId, for the debug export. */
    val lastRaw = java.util.concurrent.ConcurrentHashMap<String, String>()

    internal const val BROWSE = "https://www.youtube.com/youtubei/v1/browse?prettyPrint=false"
    private const val LIKE = "https://www.youtube.com/youtubei/v1/like/like?prettyPrint=false"
    private const val UNLIKE = "https://www.youtube.com/youtubei/v1/like/removelike?prettyPrint=false"

    /** Every song in a playlist-like page (VLLM, VLLL, VL<playlistId>), following continuations. */
    suspend fun tracks(browseId: String, maxPages: Int = 60, requireAuth: Boolean = true): TrackPage = withContext(Dispatchers.IO) {
        val auth = if (requireAuth) auth() else Accounts.authorizationHeader()
        val seen = LinkedHashMap<String, Track>()
        val usedTokens = HashSet<String>()
        var json = post(BROWSE, TvAuthClient.tvContext().put("browseId", browseId), auth)
        lastRaw[browseId] = json.toString()
        var pages = 1
        while (true) {
            val before = seen.size
            collectTracks(json).forEach { seen.putIfAbsent(it.videoId, it) }
            val token = continuation(json)?.takeIf { usedTokens.add(it) } ?: break
            if (pages >= maxPages || (seen.size == before && pages > 1)) break
            json = post(BROWSE, TvAuthClient.tvContext().put("continuation", token), auth)
            pages++
        }
        TrackPage(seen.values.toList(), pages, lastRaw[browseId])
    }

    /** The account's saved and created playlists. */
    suspend fun playlists(): List<RemotePlaylist> = withContext(Dispatchers.IO) {
        val auth = auth()
        val found = LinkedHashMap<String, RemotePlaylist>()
        for (browseId in listOf("FEplaylist_aggregation", "FElibrary")) {
            val json = runCatching { post(BROWSE, TvAuthClient.tvContext().put("browseId", browseId), auth) }.getOrNull()
                ?: continue
            lastRaw[browseId] = json.toString()
            var page: JSONObject? = json
            var pages = 0
            val used = HashSet<String>()
            while (page != null && pages < 10) {
                walk(page) { o -> o.optJSONObject("tileRenderer")?.let(::playlistTile)?.let { found.putIfAbsent(it.browseId, it) } }
                walk(page) { o -> o.optJSONObject("gridPlaylistRenderer")?.let(::gridPlaylist)?.let { found.putIfAbsent(it.browseId, it) } }
                val token = continuation(page)?.takeIf { used.add(it) } ?: break
                page = runCatching { post(BROWSE, TvAuthClient.tvContext().put("continuation", token), auth) }.getOrNull()
                pages++
            }
            if (found.isNotEmpty()) break
        }
        // Liked music / liked videos are shown under "Liked songs", not as playlists.
        found.values.filterNot { it.browseId == "VLLM" || it.browseId == "VLLL" }
    }

    suspend fun like(videoId: String) = rate(LIKE, videoId)
    suspend fun unlike(videoId: String) = rate(UNLIKE, videoId)

    private suspend fun rate(url: String, videoId: String) = withContext(Dispatchers.IO) {
        val body = TvAuthClient.tvContext().put("target", JSONObject().put("videoId", videoId))
        post(url, body, auth())
        Unit
    }

    private suspend fun auth(): String = Accounts.authorizationHeader() ?: throw IOException("Not signed in")

    // ---------- Parsing ----------

    internal fun collectTracks(root: JSONObject): List<Track> {
        val out = mutableListOf<Track>()
        walk(root) { o ->
            for (key in o.keys()) {
                val r = o.optJSONObject(key) ?: continue
                val track = when (key) {
                    "tileRenderer" -> videoTile(r)
                    "playlistVideoRenderer", "videoRenderer", "gridVideoRenderer",
                    "compactVideoRenderer", "playlistPanelVideoRenderer" -> videoRenderer(r)
                    "musicResponsiveListItemRenderer" -> musicItem(r)
                    else -> null
                }
                track?.let(out::add)
            }
        }
        return out
    }

    private fun videoTile(r: JSONObject): Track? {
        val id = r.optJSONObject("onSelectCommand")?.optJSONObject("watchEndpoint")?.optString("videoId")
            ?.ifBlank { null } ?: return null
        val meta = r.optJSONObject("metadata")?.optJSONObject("tileMetadataRenderer")
        val title = Json.text(meta?.optJSONObject("title")) ?: id
        val lines = meta?.optJSONArray("lines")
        val artist = lines?.optJSONObject(0)?.optJSONObject("lineRenderer")
            ?.optJSONArray("items")?.optJSONObject(0)?.optJSONObject("lineItemRenderer")
            ?.optJSONObject("text")?.let(Json::text).orEmpty()
        val header = r.optJSONObject("header")?.optJSONObject("tileHeaderRenderer")
        val thumbs = header?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        var duration = 0L
        header?.optJSONArray("thumbnailOverlays")?.let { overlays ->
            for (i in 0 until overlays.length()) {
                val t = overlays.optJSONObject(i)?.optJSONObject("thumbnailOverlayTimeStatusRenderer") ?: continue
                duration = parseDuration(Json.text(t.optJSONObject("text")))
            }
        }
        return Track(id, title, artist, duration, thumbs?.bestUrl())
    }

    private fun videoRenderer(r: JSONObject): Track? {
        val id = r.optString("videoId").ifBlank { null } ?: return null
        val title = Json.text(r.optJSONObject("title")) ?: id
        val artist = listOf("shortBylineText", "longBylineText", "ownerText")
            .firstNotNullOfOrNull { Json.text(r.optJSONObject(it)) }.orEmpty()
        val duration = r.optString("lengthSeconds").toLongOrNull()
            ?: parseDuration(Json.text(r.optJSONObject("lengthText")))
        val thumbs = r.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        return Track(id, title, artist, duration, thumbs?.bestUrl() ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg")
    }

    private fun musicItem(r: JSONObject): Track? {
        val id = r.optJSONObject("playlistItemData")?.optString("videoId")?.ifBlank { null } ?: return null
        val columns = r.optJSONArray("flexColumns") ?: return null
        fun column(i: Int) = Json.text(columns.optJSONObject(i)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text"))
        val thumbs = r.optJSONObject("thumbnail")?.optJSONObject("musicThumbnailRenderer")
            ?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        return Track(id, column(0) ?: id, column(1).orEmpty(), 0, thumbs?.bestUrl())
    }

    private fun playlistTile(r: JSONObject): RemotePlaylist? {
        val browseId = r.optJSONObject("onSelectCommand")?.optJSONObject("browseEndpoint")?.optString("browseId")
            ?.takeIf { it.startsWith("VL") } ?: return null
        val meta = r.optJSONObject("metadata")?.optJSONObject("tileMetadataRenderer")
        val title = Json.text(meta?.optJSONObject("title")) ?: return null
        val subtitle = meta?.optJSONArray("lines")?.let { lines ->
            (0 until lines.length()).mapNotNull { i ->
                lines.optJSONObject(i)?.optJSONObject("lineRenderer")?.optJSONArray("items")?.let { items ->
                    (0 until items.length()).mapNotNull { j ->
                        Json.text(items.optJSONObject(j)?.optJSONObject("lineItemRenderer")?.optJSONObject("text"))
                    }.joinToString("")
                }
            }.joinToString(" • ")
        }.orEmpty()
        val thumbs = r.optJSONObject("header")?.optJSONObject("tileHeaderRenderer")
            ?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        return RemotePlaylist(browseId, title, subtitle, thumbs?.bestUrl())
    }

    private fun gridPlaylist(r: JSONObject): RemotePlaylist? {
        val id = r.optString("playlistId").ifBlank { null } ?: return null
        val title = Json.text(r.optJSONObject("title")) ?: return null
        val thumbs = r.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        return RemotePlaylist("VL$id", title, Json.text(r.optJSONObject("videoCountText")).orEmpty(), thumbs?.bestUrl())
    }

    /** First continuation token in the response, from either the old or the new format. */
    private fun continuation(root: JSONObject): String? {
        var token: String? = null
        walk(root) { o ->
            if (token != null) return@walk
            o.optJSONObject("nextContinuationData")?.optString("continuation")?.ifBlank { null }?.let { token = it }
            o.optJSONObject("continuationCommand")?.optString("token")?.ifBlank { null }?.let { token = it }
        }
        return token
    }

    internal fun parseDuration(text: String?): Long {
        val parts = text?.trim()?.split(':')?.map { it.toLongOrNull() ?: return 0 } ?: return 0
        return parts.fold(0L) { acc, p -> acc * 60 + p }
    }

    internal fun JSONArray.bestUrl(): String? =
        optJSONObject(length() - 1)?.optString("url")?.ifBlank { null }?.let { if (it.startsWith("//")) "https:$it" else it }

    internal fun walk(node: Any?, visit: (JSONObject) -> Unit) {
        when (node) {
            is JSONObject -> {
                visit(node)
                node.keys().forEach { walk(node.opt(it), visit) }
            }
            is JSONArray -> for (i in 0 until node.length()) walk(node.opt(i), visit)
        }
    }

    internal fun post(url: String, body: JSONObject, auth: String?): JSONObject {
        val headers = TvAuthClient.tvHeaders() + (auth?.let { mapOf("Authorization" to it) } ?: emptyMap())
        val request = Request.Builder().url(url)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .build()
        Accounts.http.newCall(request).execute().use { r ->
            val text = r.body.string()
            if (!r.isSuccessful) {
                val msg = runCatching { JSONObject(text).optJSONObject("error")?.optString("message") }.getOrNull()
                throw IOException("HTTP ${r.code}${msg?.let { ": $it" }.orEmpty()}")
            }
            return JSONObject(text)
        }
    }
}
