package dev.abhi.riff.account

import dev.abhi.riff.account.TvLibrary.bestUrl
import dev.abhi.riff.youtube.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** One card in a Music-tab shelf. */
sealed interface FeedItem {
    val title: String
    val subtitle: String
    val thumbnailUrl: String?

    data class Song(val track: Track) : FeedItem {
        override val title get() = track.title
        override val subtitle get() = track.artist
        override val thumbnailUrl get() = track.thumbnailUrl
    }

    /** A saved/curated playlist, browsable as `VL<id>`. */
    data class Playlist(val browseId: String, override val title: String, override val subtitle: String, override val thumbnailUrl: String?) : FeedItem

    /** A YouTube mix (RD…): starts from [videoId] and continues as a radio. */
    data class Mix(val videoId: String, val playlistId: String, override val title: String, override val subtitle: String, override val thumbnailUrl: String?) : FeedItem

    data class Channel(val channelId: String, override val title: String, override val subtitle: String, override val thumbnailUrl: String?) : FeedItem
}

/** [continuation] loads more items for this row (when YouTube offers it). */
data class FeedShelf(val title: String, val items: List<FeedItem>, val continuation: String? = null)

data class FeedPage(val shelves: List<FeedShelf>, val continuation: String?, val raw: String)

/**
 * The YouTube TV "Music" tab (`FEtopics_music`), the same page SmartTube shows as its Music
 * section. Personalised when signed in; generic otherwise.
 */
object TvMusicFeed {

    private const val BROWSE_ID = "FEtopics_music"

    suspend fun firstPage(): FeedPage = withContext(Dispatchers.IO) {
        val auth = Accounts.authorizationHeader()
        var json = TvLibrary.post(TvLibrary.BROWSE, TvAuthClient.tvContext().put("browseId", BROWSE_ID), auth)
        TvLibrary.lastRaw[BROWSE_ID] = json.toString()
        var page = parse(json)
        // Some tabs arrive empty with only a "reload" token; fetch it once to get the shelves.
        if (page.shelves.isEmpty()) {
            reloadToken(json)?.let { token ->
                json = TvLibrary.post(TvLibrary.BROWSE, TvAuthClient.tvContext().put("continuation", token), auth)
                page = parse(json)
            }
        }
        page
    }

    suspend fun nextPage(token: String): FeedPage = withContext(Dispatchers.IO) {
        parse(TvLibrary.post(TvLibrary.BROWSE, TvAuthClient.tvContext().put("continuation", token), Accounts.authorizationHeader()))
    }

    /** Parses a stored response again (used for the offline cache). */
    fun parse(raw: String): FeedPage = parse(JSONObject(raw))

    private fun parse(json: JSONObject): FeedPage {
        val shelves = mutableListOf<FeedShelf>()
        TvLibrary.walk(json) { o ->
            val shelf = o.optJSONObject("shelfRenderer") ?: return@walk
            val title = Json.text(shelf.optJSONObject("title"))
                ?: shelf.optJSONObject("headerRenderer")?.optJSONObject("shelfHeaderRenderer")?.let { h ->
                    Json.text(h.optJSONObject("title"))
                        ?: Json.text(h.optJSONObject("avatarLockup")?.optJSONObject("avatarLockupRenderer")?.optJSONObject("title"))
                }
                ?: ""
            val list = shelf.optJSONObject("content")?.optJSONObject("horizontalListRenderer")
            val items = list?.optJSONArray("items")?.let(::parseItems).orEmpty()
            if (items.isNotEmpty()) shelves += FeedShelf(title.ifBlank { "For you" }, items, rowContinuation(list))
        }
        return FeedPage(shelves, sectionContinuation(json), json.toString())
    }

    private fun parseItems(arr: JSONArray): List<FeedItem> = (0 until arr.length()).mapNotNull { i ->
        arr.optJSONObject(i)?.optJSONObject("tileRenderer")?.let(::tile)
    }.distinctBy { it.title + it.subtitle }.filter { item ->
        // Home suggestions: no kids content and no non-music videos (search is never filtered).
        if (item is FeedItem.Song) dev.abhi.riff.youtube.ContentFilter.allows(item.track)
        else dev.abhi.riff.youtube.ContentFilter.allowsCollection(item.title, item.subtitle)
    }

    private fun tile(r: JSONObject): FeedItem? {
        val meta = r.optJSONObject("metadata")?.optJSONObject("tileMetadataRenderer")
        val title = Json.text(meta?.optJSONObject("title")) ?: return null
        val subtitle = meta?.optJSONArray("lines")?.let { lines ->
            (0 until lines.length()).mapNotNull { li ->
                lines.optJSONObject(li)?.optJSONObject("lineRenderer")?.optJSONArray("items")?.let { items ->
                    (0 until items.length()).mapNotNull { j ->
                        Json.text(items.optJSONObject(j)?.optJSONObject("lineItemRenderer")?.optJSONObject("text"))
                    }.joinToString("").trim().ifBlank { null }
                }
            }.joinToString(" • ")
        }.orEmpty()
        val header = r.optJSONObject("header")?.optJSONObject("tileHeaderRenderer")
        val thumb = header?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")?.bestUrl()
        var duration = 0L
        header?.optJSONArray("thumbnailOverlays")?.let { overlays ->
            for (k in 0 until overlays.length()) {
                overlays.optJSONObject(k)?.optJSONObject("thumbnailOverlayTimeStatusRenderer")?.let {
                    duration = TvLibrary.parseDuration(Json.text(it.optJSONObject("text")))
                }
            }
        }
        val cmd = r.optJSONObject("onSelectCommand") ?: return null
        val contentType = r.optString("contentType")

        cmd.optJSONObject("watchEndpoint")?.let { w ->
            val videoId = w.optString("videoId").ifBlank { null }
            val playlistId = w.optString("playlistId").ifBlank { null }
            return when {
                videoId != null && playlistId != null && contentType.contains("PLAYLIST") ->
                    FeedItem.Mix(videoId, playlistId, title, subtitle, thumb)
                videoId != null -> FeedItem.Song(Track(videoId, title, firstLine(subtitle), duration, thumb))
                playlistId != null -> FeedItem.Playlist("VL$playlistId", title, subtitle, thumb)
                else -> null
            }
        }
        cmd.optJSONObject("watchPlaylistEndpoint")?.optString("playlistId")?.ifBlank { null }?.let { id ->
            return if (id.startsWith("RD")) null else FeedItem.Playlist("VL$id", title, subtitle, thumb)
        }
        cmd.optJSONObject("browseEndpoint")?.optString("browseId")?.ifBlank { null }?.let { id ->
            return when {
                id.startsWith("VL") -> FeedItem.Playlist(id, title, subtitle, thumb)
                id.startsWith("UC") -> FeedItem.Channel(id, title, subtitle, thumb)
                else -> null
            }
        }
        return null
    }

    /** Next batch of items for one row. Returns the items and the token for the batch after. */
    suspend fun moreItems(token: String): Pair<List<FeedItem>, String?> = withContext(Dispatchers.IO) {
        val json = TvLibrary.post(TvLibrary.BROWSE, TvAuthClient.tvContext().put("continuation", token), Accounts.authorizationHeader())
        var items: List<FeedItem> = emptyList()
        var next: String? = null
        TvLibrary.walk(json) { o ->
            val c = o.optJSONObject("horizontalListContinuation") ?: return@walk
            if (items.isEmpty()) {
                items = c.optJSONArray("items")?.let(::parseItems).orEmpty()
                next = rowContinuation(c)
            }
        }
        items to next?.takeIf { it != token }
    }

    private fun rowContinuation(list: JSONObject?): String? =
        list?.optJSONArray("continuations")?.optJSONObject(0)?.let { c ->
            (c.optJSONObject("nextContinuationData") ?: c.optJSONObject("nextContinuation"))
                ?.optString("continuation")?.ifBlank { null }
        }

    private fun firstLine(subtitle: String) = subtitle.substringBefore(" • ")

    /** Token for more shelves (not the per-row "more items" tokens). */
    private fun sectionContinuation(json: JSONObject): String? {
        var token: String? = null
        TvLibrary.walk(json) { o ->
            if (token != null) return@walk
            val list = o.optJSONObject("sectionListRenderer") ?: o.optJSONObject("sectionListContinuation") ?: return@walk
            token = list.optJSONArray("continuations")?.optJSONObject(0)
                ?.optJSONObject("nextContinuationData")?.optString("continuation")?.ifBlank { null }
        }
        return token
    }

    private fun reloadToken(json: JSONObject): String? {
        var token: String? = null
        TvLibrary.walk(json) { o ->
            if (token == null) {
                o.optJSONObject("reloadContinuationData")?.optString("continuation")?.ifBlank { null }?.let { token = it }
            }
        }
        return token
    }
}
