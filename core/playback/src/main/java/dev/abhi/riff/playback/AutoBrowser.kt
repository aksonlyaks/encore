package dev.abhi.riff.playback

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import dev.abhi.riff.account.FeedItem
import dev.abhi.riff.account.TvMusicFeed
import dev.abhi.riff.library.DownloadState
import dev.abhi.riff.library.Library
import dev.abhi.riff.youtube.Browse
import dev.abhi.riff.youtube.CollectionType
import dev.abhi.riff.youtube.MusicCollection
import dev.abhi.riff.youtube.Genres
import dev.abhi.riff.youtube.Track
import dev.abhi.riff.youtube.YouTubeMusic
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The Android Auto browse tree, voice search and "play this" handling.
 *
 * IDs: `tab:*` tabs · `liked`, `downloads`, `pl:<id>` folders · `t|<list>|<videoId>` a song within a
 * list (tapping it queues the whole list) · `genre:<id>`, `radio:<videoId>`, `mix:<videoId>:<playlistId>`
 * build a queue when played. Queue items themselves always use the plain video ID.
 */
@OptIn(UnstableApi::class)
class AutoBrowser(private val context: Context) {
    private val tracks = ConcurrentHashMap<String, Track>()
    @Volatile private var quickPicks: List<Track> = emptyList()
    @Volatile private var lastSearch: List<Track> = emptyList()
    private val searches = ConcurrentHashMap<String, List<Track>>()
    private val searchCollections = ConcurrentHashMap<String, List<MusicCollection>>()
    private val collections = ConcurrentHashMap<String, MusicCollection>()
    private val loaded = ConcurrentHashMap<String, List<Track>>()
    @Volatile private var downloaded: Set<String> = emptySet()

    // ---------- Tree ----------

    fun root(): MediaItem = folder(ROOT, "Encore")

    val rootExtras: Bundle
        get() = Bundle().apply {
            putBoolean("android.media.browse.SEARCH_SUPPORTED", true)
            putBoolean("android.media.browse.CONTENT_STYLE_SUPPORTED", true)
            putInt(BROWSABLE_HINT, STYLE_LIST)
            putInt(PLAYABLE_HINT, STYLE_LIST)
        }

    suspend fun children(parentId: String): List<MediaItem> = when (parentId) {
        ROOT -> listOf(
            folder("tab:home", "Home", childStyle = STYLE_GRID, playableStyle = STYLE_GRID),
            folder("tab:library", "Library", childStyle = STYLE_GRID),
            folder("tab:genres", "Genres", playableStyle = STYLE_GRID),
            folder("tab:radio", "Radio", playableStyle = STYLE_LIST),
        )
        "tab:home" -> home()
        "tab:library" -> library()
        "jiosaavn" -> JioSaavnSync.synced.value.filter { it.category == "recent" || it.category == "playlist" || it.category == "liked" }.map { j ->
            folder("pl:${j.playlistId}", j.name, when (j.category) { "liked" -> "Liked on JioSaavn"; "recent" -> "Played on JioSaavn"; else -> "JioSaavn playlist" },
                ArtworkProvider.art(context, j.image))
        }
        "home:saavn" -> JioSaavnSync.synced.value.filter { it.category == "mix" || it.category == "topic" }.take(30).map { j ->
            folder("pl:${j.playlistId}", j.name, if (j.category == "mix") "Daily mix" else "JioSaavn mix", ArtworkProvider.art(context, j.image))
        }
        "home:mixes" -> feedMixes(feed()).map { m ->
            playable("mix:${m.videoId}:${m.playlistId}", m.title, m.subtitle, ArtworkProvider.art(context, m.thumbnailUrl))
        }
        "home:moment" -> { refreshDownloaded(); loadMoment(Moment.now(DriveDetector.driving.value)).take(MAX).map { song(it, "moment") } }
        "trending" -> { refreshDownloaded(); loadTrending().take(MAX).map { song(it, "trending") } }
        "picks" -> {
            refreshDownloaded()
            val recent = list("recent").distinctBy { it.videoId }.take(20)
            loadQuickPicks(feed(), recent).take(MAX).map { song(it, "picks") }
        }
        "tab:genres" -> Genres.all.map { g ->
            playable("genre:${g.id}", g.name, "${g.name} Mix", ArtworkProvider.genre(context, g.id))
        }
        "tab:radio" -> list("recent").distinctBy { it.videoId }.take(12).map { t ->
            remember(t)
            playable("radio:${t.videoId}", t.title, "Radio · ${t.artist}", ArtworkProvider.art(context, t.thumbnailUrl))
        }
        else -> {
            refreshDownloaded()
            list(parentId).take(MAX).map { song(it, parentId) }
        }
    }

    private suspend fun refreshDownloaded() {
        downloaded = runCatching {
            Library.downloads.first().filter { it.state == DownloadState.DONE }.map { it.videoId }.toSet()
        }.getOrDefault(downloaded)
    }

    /**
     * Home is a short list of section folders, not one long flat list: while driving, Android Auto
     * shows only the first few items of a list, so a flat Home showed just "For right now".
     */
    private suspend fun home(): List<MediaItem> = kotlinx.coroutines.coroutineScope {
        val moment = Moment.now(DriveDetector.driving.value)
        val momentJob = async { loadMoment(moment) }
        val trendingJob = async { loadTrending() }
        val recent = list("recent").distinctBy { it.videoId }.take(20)
        val feed = feed()
        val mixes = feedMixes(feed)
        val picks = loadQuickPicks(feed, recent)
        val momentTracks = momentJob.await()
        val trendingTracks = trendingJob.await()
        val saavn = JioSaavnSync.synced.value.filter { it.category == "mix" || it.category == "topic" }
        fun art(url: String?) = ArtworkProvider.art(context, url)
        buildList {
            if (momentTracks.isNotEmpty()) {
                add(playable("moment", moment.title, "Play ${momentTracks.size} songs picked for now", art(momentTracks.first().thumbnailUrl), style = STYLE_GRID))
                add(folder("home:moment", "For right now", "${moment.label} · ${momentTracks.size} songs", art(momentTracks.getOrNull(1)?.thumbnailUrl ?: momentTracks.first().thumbnailUrl), style = STYLE_GRID))
            }
            if (saavn.isNotEmpty()) add(folder("home:saavn", "Your JioSaavn mixes", "${saavn.size} mixes", art(saavn.first().image), childStyle = STYLE_GRID, style = STYLE_GRID))
            if (recent.isNotEmpty()) add(folder("recent", "Recently played", "${recent.size} songs", art(recent.first().thumbnailUrl), style = STYLE_GRID))
            if (mixes.isNotEmpty()) add(folder("home:mixes", "Your mixes", "${mixes.size} mixes", art(mixes.first().thumbnailUrl), childStyle = STYLE_GRID, style = STYLE_GRID))
            if (picks.isNotEmpty()) add(folder("picks", "Quick picks", "${minOf(picks.size, 40)} songs", art(picks.first().thumbnailUrl), style = STYLE_GRID))
            if (trendingTracks.isNotEmpty()) add(folder("trending", "Trending", "${minOf(trendingTracks.size, 30)} songs", art(trendingTracks.first().thumbnailUrl), style = STYLE_GRID))
        }
    }

    private fun feed() = runCatching { TvMusicFeed.parse(File(context.filesDir, "home_feed.json").readText()).shelves }.getOrDefault(emptyList())
    private fun feedMixes(feed: List<dev.abhi.riff.account.FeedShelf>) =
        feed.flatMap { it.items }.filterIsInstance<FeedItem.Mix>().distinctBy { it.playlistId }.take(20)

    private suspend fun loadMoment(m: Moment): List<Track> {
        momentCache?.takeIf { it.first == m && System.currentTimeMillis() - it.second < 30 * 60_000 }?.let { return it.third }
        val tracks = withTimeoutOrNull(10_000) { runCatching { Taste.momentMix(m) }.getOrNull() }.orEmpty()
        if (tracks.isNotEmpty()) momentCache = Triple(m, System.currentTimeMillis(), tracks)
        return tracks
    }

    private suspend fun loadTrending(): List<Track> {
        if (trending.isNotEmpty()) return trending
        val region = context.getSharedPreferences("home", android.content.Context.MODE_PRIVATE).getString("trending", "IN") ?: "IN"
        trending = withTimeoutOrNull(8_000) { runCatching { Browse.trendingMusic(region) }.getOrNull() }.orEmpty()
        return trending
    }

    private var momentCache: Triple<Moment, Long, List<Track>>? = null
    private var trending: List<Track> = emptyList()

    private suspend fun loadQuickPicks(feed: List<dev.abhi.riff.account.FeedShelf>, recent: List<Track>): List<Track> {
        val fromFeed = feed.firstOrNull { s -> s.items.count { it is FeedItem.Song } >= 4 }
            ?.items?.filterIsInstance<FeedItem.Song>()?.map { it.track }
        val picks = fromFeed ?: quickPicks.ifEmpty {
            recent.firstOrNull()?.let { seed ->
                withTimeoutOrNull(8_000) { runCatching { Browse.radioPreview(seed.videoId) }.getOrNull() }
            }.orEmpty().drop(1)
        }
        quickPicks = picks
        return picks
    }

    private suspend fun library(): List<MediaItem> {
        val liked = list("liked")
        val downloads = list("downloads")
        val saavn = JioSaavnSync.synced.value
        val saavnIds = saavn.map { it.playlistId }.toSet()
        val playlists = runCatching { Library.playlists.first() }.getOrDefault(emptyList()).filter { it.id !in saavnIds }
        return listOf(
            folder("liked", "Liked songs", "${liked.size} songs", ArtworkProvider.art(context, liked.firstOrNull()?.thumbnailUrl), group = "Your music"),
            folder("downloads", "Downloads", "${downloads.size} songs", ArtworkProvider.art(context, downloads.firstOrNull()?.thumbnailUrl), group = "Your music"),
        ) + (if (saavn.any { it.category == "recent" || it.category == "playlist" || it.category == "liked" }) listOf(
            folder("jiosaavn", "JioSaavn", "Your playlists and liked songs", ArtworkProvider.art(context, saavn.firstOrNull { it.category == "liked" }?.image ?: saavn.first().image),
                group = "Your music", childStyle = STYLE_GRID),
        ) else emptyList()) + playlists.take(MAX).map { p ->
            folder("pl:${p.id}", p.title, "${p.trackCount} songs", ArtworkProvider.art(context, p.thumbnailUrl ?: p.firstThumb), group = "Playlists")
        }
    }

    private suspend fun list(key: String): List<Track> = runCatching {
        when {
            key == "recent" -> Library.recent(60).first()
            key == "picks" -> quickPicks
            key == "moment" -> momentCache?.third.orEmpty()
            key == "trending" -> trending
            key == "liked" -> Library.liked.first()
            key == "downloads" -> Library.downloads.first().filter { it.state == DownloadState.DONE }.map { it.toTrack() }
            key == "search" -> lastSearch
            key.startsWith("pl:") -> Library.playlistTracks(key.removePrefix("pl:")).first()
            key.startsWith("col:") || key.startsWith("artist:") -> loaded[key] ?: load(key).also { loaded[key] = it }
            else -> emptyList()
        }
    }.getOrDefault(emptyList()).also { l -> l.forEach(::remember) }

    /** Albums and artists from search results, and "Go to artist" links from Now Playing. */
    private suspend fun load(key: String): List<Track> = withTimeoutOrNull(15_000) {
        runCatching {
            if (key.startsWith("artist:")) {
                val name = key.removePrefix("artist:")
                YouTubeMusic.searchSongs(name).take(MAX)
            } else {
                val c = collections[key] ?: return@runCatching emptyList()
                if (c.type == CollectionType.ARTIST) Browse.artist(c.url).songs else Browse.playlist(c.url, MAX).tracks
            }
        }.getOrDefault(emptyList())
    }.orEmpty()

    // ---------- Search ----------

    suspend fun search(query: String): List<Track> {
        searches[query]?.let { lastSearch = it; return it }
        val (results, extra) = kotlinx.coroutines.coroutineScope {
            val albums = async { withTimeoutOrNull(8_000) { runCatching { Browse.searchCollections(query, CollectionType.ALBUM) }.getOrNull() }.orEmpty().take(6) }
            val artists = async { withTimeoutOrNull(8_000) { runCatching { Browse.searchCollections(query, CollectionType.ARTIST) }.getOrNull() }.orEmpty().take(4) }
            val songs = runCatching { YouTubeMusic.searchSongs(query) }.getOrDefault(emptyList()).take(40)
            songs to (artists.await() + albums.await())
        }
        results.forEach(::remember)
        searchCollections[query] = extra
        searches[query] = results
        lastSearch = results
        return results
    }

    /** Search results in groups: Songs first, then Artists and Albums as folders. */
    fun searchItems(query: String): List<MediaItem> =
        (searches[query] ?: emptyList()).map { song(it, "search", "Songs") } +
            searchCollections[query].orEmpty().map { c ->
                val id = "col:" + Integer.toHexString(c.url.hashCode())
                collections[id] = c
                val artist = c.type == CollectionType.ARTIST
                folder(
                    id, c.title, c.subtitle.ifBlank { null }, ArtworkProvider.art(context, c.thumbnailUrl),
                    group = if (artist) "Artists" else "Albums", childStyle = STYLE_LIST,
                )
            }

    // ---------- Turning a tapped item (or a voice request) into a queue ----------

    suspend fun expand(items: List<MediaItem>, startIndex: Int, startPositionMs: Long): MediaItemsWithStartPosition {
        val single = items.singleOrNull()
        if (single != null) {
            val id = single.mediaId
            val query = single.requestMetadata.searchQuery
            if (id.isEmpty() && query != null) return voice(query)
            special(id)?.let { return it }
        }
        return MediaItemsWithStartPosition(items.map(::resolve), startIndex, startPositionMs)
    }

    private suspend fun special(id: String): MediaItemsWithStartPosition? = when {
        id.startsWith("t|") -> {
            val key = id.substring(2, id.lastIndexOf('|'))
            val videoId = id.substringAfterLast('|')
            val queue = list(key).take(MAX_QUEUE)
            val index = queue.indexOfFirst { it.videoId == videoId }
            Browse.activeRadio = null
            PlayStats.currentGenre = null
            if (index >= 0) queue(queue, index) else queue(listOfNotNull(tracks[videoId]), 0)
        }
        id.startsWith("genre:") -> {
            val genre = Genres.byId(id.removePrefix("genre:"))
            Browse.activeRadio = null
            PlayStats.currentGenre = genre?.id
            genre?.let { queue(Genres.mix(it), 0) }
        }
        id == "moment" -> {
            Browse.activeRadio = null
            PlayStats.currentGenre = null
            val tracks = loadMoment(Moment.now(DriveDetector.driving.value))
            if (tracks.isEmpty()) null else queue(tracks, 0)
        }
        id.startsWith("radio:") -> {
            PlayStats.currentGenre = null
            val videoId = id.removePrefix("radio:")
            val seed = tracks[videoId] ?: YouTubeMusic.cachedTrack(videoId)
            val radio = Browse.startRadio(videoId).filterNot { it.videoId == videoId }
            queue(listOfNotNull(seed) + radio, 0)
        }
        id.startsWith("mix:") -> {
            val parts = id.removePrefix("mix:").split(":", limit = 2)
            queue(Browse.startMix(parts[0], parts.getOrElse(1) { "RDAMVM${parts[0]}" }), 0)
        }
        else -> null
    }

    /** "Hey Google, play … on Encore". An empty query means "play some music": resume, else recents. */
    private suspend fun voice(query: String): MediaItemsWithStartPosition {
        Browse.activeRadio = null
        if (query.isBlank()) {
            resume()?.let { return it }
            return queue(list("recent").distinctBy { it.videoId }.shuffled(), 0)
        }
        val results = search(query)
        if (results.isEmpty()) return queue(emptyList(), 0)
        // The top hit plays first; the rest of the results follow, then autoplay radio takes over.
        return queue(results, 0)
    }

    fun resume(): MediaItemsWithStartPosition? {
        val saved = QueueStore.load(context) ?: return null
        saved.tracks.forEach(::remember)
        return MediaItemsWithStartPosition(saved.tracks.map { it.toMediaItem() }, saved.index, saved.positionMs)
    }

    /** Plain video IDs from controllers lose their URI; browse IDs map back to the song. */
    fun resolve(item: MediaItem): MediaItem {
        val id = item.mediaId
        if (id.startsWith("t|")) {
            val videoId = id.substringAfterLast('|')
            return tracks[videoId]?.toMediaItem() ?: item.buildUpon().setMediaId(videoId).setUri(PlaybackService.trackUri(videoId)).build()
        }
        return item.buildUpon().setUri(PlaybackService.trackUri(id)).build()
    }

    private fun queue(list: List<Track>, index: Int) = MediaItemsWithStartPosition(
        list.map { it.toMediaItem() }, if (list.isEmpty()) C.INDEX_UNSET else index, C.TIME_UNSET,
    )

    private fun remember(t: Track) { tracks[t.videoId] = t }

    // ---------- Item builders ----------

    private fun song(t: Track, list: String, group: String? = null, style: Int? = null): MediaItem {
        remember(t)
        val extras = Bundle().apply {
            group?.let { putString(GROUP_TITLE, it) }
            style?.let { putInt(SINGLE_ITEM_HINT, it) }
            if (t.videoId in downloaded) putLong(DOWNLOAD_STATUS, STATUS_DOWNLOADED)
        }
        return MediaItem.Builder()
            .setMediaId("t|$list|${t.videoId}")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(t.title).setArtist(t.artist)
                    .setArtworkUri(ArtworkProvider.art(context, t.thumbnailUrl))
                    .setDurationMs(if (t.durationSec > 0) t.durationSec * 1000 else null)
                    .setIsPlayable(true).setIsBrowsable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .setExtras(extras)
                    .build(),
            ).build()
    }

    private fun playable(id: String, title: String, subtitle: String, art: Uri?, group: String? = null, style: Int? = null) = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title).setSubtitle(subtitle).setArtist(subtitle).setArtworkUri(art)
                .setIsPlayable(true).setIsBrowsable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                .setExtras(Bundle().apply {
                    group?.let { putString(GROUP_TITLE, it) }
                    style?.let { putInt(SINGLE_ITEM_HINT, it) }
                })
                .build(),
        ).build()

    private fun folder(
        id: String, title: String, subtitle: String? = null, art: Uri? = null, group: String? = null,
        childStyle: Int? = null, playableStyle: Int? = null, style: Int? = null,
    ) = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title).setSubtitle(subtitle).setArtworkUri(art)
                .setIsPlayable(false).setIsBrowsable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                .setExtras(Bundle().apply {
                    group?.let { putString(GROUP_TITLE, it) }
                    childStyle?.let { putInt(BROWSABLE_HINT, it) }
                    (playableStyle ?: childStyle)?.let { putInt(PLAYABLE_HINT, it) }
                    style?.let { putInt(SINGLE_ITEM_HINT, it) }
                })
                .build(),
        ).build()

    companion object {
        const val ROOT = "root"
        private const val MAX = 100
        private const val MAX_QUEUE = 300
        private const val BROWSABLE_HINT = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
        private const val PLAYABLE_HINT = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT"
        private const val GROUP_TITLE = "android.media.browse.CONTENT_STYLE_GROUP_TITLE_HINT"
        private const val STYLE_LIST = 1
        private const val STYLE_GRID = 2
        private const val SINGLE_ITEM_HINT = "android.media.browse.CONTENT_STYLE_SINGLE_ITEM_HINT"
        private const val DOWNLOAD_STATUS = "android.media.extra.DOWNLOAD_STATUS"
        private const val STATUS_DOWNLOADED = 2L

        /** Now Playing "Go to artist" link (shown by head units that support content links). */
        const val SUBTITLE_LINK = "androidx.media.MediaItem.Extras.KEY_SUBTITLE_LINK_MEDIA_ID"
        fun artistLink(artist: String) = "artist:" + artist.substringBefore(",").substringBefore(" & ").trim()
    }
}
