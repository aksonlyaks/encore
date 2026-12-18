package dev.abhi.riff.youtube

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory as Filter
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/** Phase 2 browsing: radio, charts, album/playlist/artist pages and typed search. */
object Browse {
    private val service get() = ServiceList.YouTube

    // ---------- Radio (YouTube Music "Start radio" mixes) ----------

    /** Continuation state for the radio currently feeding the queue. */
    data class Radio(val seedVideoId: String, val url: String, val nextPage: Page?)

    @Volatile var activeRadio: Radio? = null

    /** Signed-in radio from the account's own YouTube recommendations; null result = fall back. */
    @Volatile var personalRadio: (suspend (videoId: String) -> List<Track>?)? = null

    /** Re-orders suggestions with the listener's own signals (skips, likes); set by the playback module. */
    @Volatile var reranker: ((List<Track>) -> List<Track>)? = null

    /** Seeds by video ID, so later radio pages know which variants and duplicates to drop. */
    private val seeds = java.util.concurrent.ConcurrentHashMap<String, Track>()
    fun rememberSeed(t: Track) { seeds[t.videoId] = t }

    private fun polish(list: List<Track>, seedId: String?): List<Track> {
        val seed = seedId?.let { seeds[it] ?: list.firstOrNull { t -> t.videoId == it } }
        val cleaned = Versions.clean(list, seed)
        return reranker?.let { r -> runCatching { r(cleaned) }.getOrNull() } ?: cleaned
    }

    /** Starts a radio seeded by [videoId] and makes it the one that feeds the queue. */
    suspend fun startRadio(videoId: String): List<Track> {
        val (tracks, radio) = fetchRadio(videoId)
        activeRadio = radio
        return tracks
    }

    /** Starts a specific YouTube mix (e.g. one from the TV Music tab) and lets it feed the queue. */
    suspend fun startMix(videoId: String, playlistId: String): List<Track> = withContext(Dispatchers.IO) {
        val url = "https://www.youtube.com/watch?v=$videoId&list=$playlistId"
        val info = PlaylistInfo.getInfo(service, url)
        val tracks = polish(info.relatedItems.mapNotNull { it.toTrack() }.musicOnly(), videoId)
        if (tracks.isEmpty()) return@withContext startRadio(videoId)
        activeRadio = Radio(videoId, url, info.nextPage)
        tracks
    }

    /** Radio tracks for [videoId] without touching the queue (used for Home "Quick picks"). */
    suspend fun radioPreview(videoId: String): List<Track> = fetchRadio(videoId).first

    /** YouTube Music mixes (RDAMVM) first, regular YouTube mixes (RD) as a fallback. */
    private suspend fun fetchRadio(videoId: String): Pair<List<Track>, Radio> = withContext(Dispatchers.IO) {
        personalRadio?.let { p ->
            val mine = runCatching { kotlinx.coroutines.withTimeoutOrNull(8_000) { p(videoId) } }.getOrNull()
                ?.musicOnly()?.let { polish(it, videoId) }
            // Signed-in list first; the public radio still provides endless continuation pages.
            if (mine != null && mine.size >= 10) {
                val more = runCatching { publicRadio(videoId) }.getOrNull()
                val ids = mine.mapTo(HashSet()) { it.videoId }
                return@withContext (mine + more?.first.orEmpty().filter { it.videoId !in ids }) to
                    (more?.second ?: Radio(videoId, "https://www.youtube.com/watch?v=$videoId&list=RDAMVM$videoId", null))
            }
        }
        publicRadio(videoId)
    }

    private suspend fun publicRadio(videoId: String): Pair<List<Track>, Radio> = withContext(Dispatchers.IO) {
        val urls = listOf(
            "https://www.youtube.com/watch?v=$videoId&list=RDAMVM$videoId",
            "https://www.youtube.com/watch?v=$videoId&list=RD$videoId",
        )
        var lastError: Throwable? = null
        for (url in urls) {
            val info = runCatching { PlaylistInfo.getInfo(service, url) }
                .onFailure { lastError = it }.getOrNull() ?: continue
            val tracks = polish(info.relatedItems.mapNotNull { it.toTrack() }.musicOnly(), videoId)
            if (tracks.isEmpty()) continue
            return@withContext tracks to Radio(videoId, url, info.nextPage)
        }
        throw lastError ?: IllegalStateException("No radio for $videoId")
    }

    /** Next batch of the active radio, or empty when it has run out. */
    suspend fun moreRadio(): List<Track> = withContext(Dispatchers.IO) {
        val radio = activeRadio ?: return@withContext emptyList()
        val page = radio.nextPage ?: return@withContext emptyList()
        val more = PlaylistInfo.getMoreItems(service, radio.url, page)
        activeRadio = radio.copy(nextPage = more.nextPage)
        polish(more.items.mapNotNull { it.toTrack() }.musicOnly(), radio.seedVideoId)
    }

    // ---------- Charts ----------

    /** YouTube's music trending list for [country] (e.g. "IN", "US"); null = the app's default. */
    suspend fun trendingMusic(country: String? = null): List<Track> = withContext(Dispatchers.IO) {
        val kiosk = service.kioskList.getExtractorById("trending_music", null)
        country?.let { kiosk.forceContentCountry(org.schabi.newpipe.extractor.localization.ContentCountry(it)) }
        kiosk.fetchPage()
        val tracks = kiosk.initialPage.items.filterIsInstance<StreamInfoItem>().mapNotNull { it.toTrack() }.toMutableList()
        var next = kiosk.initialPage.nextPage
        while (next != null && tracks.size < 100) {
            val more = runCatching { kiosk.getPage(next) }.getOrNull() ?: break
            tracks += more.items.filterIsInstance<StreamInfoItem>().mapNotNull { it.toTrack() }
            next = more.nextPage
        }
        tracks.distinctBy { it.videoId }.musicOnly()
    }

    /** Videos for [query] uploaded within [maxAgeDays], newest first (for "New releases"). */
    suspend fun recentSongs(query: String, maxAgeDays: Int): List<Track> = withContext(Dispatchers.IO) {
        val extractor = service.getSearchExtractor(query, listOf(Filter.VIDEOS), "")
        extractor.fetchPage()
        val cutoff = java.time.OffsetDateTime.now().minusDays(maxAgeDays.toLong())
        extractor.initialPage.items.filterIsInstance<StreamInfoItem>()
            .mapNotNull { item ->
                val date = runCatching { item.uploadDate?.offsetDateTime() }.getOrNull() ?: return@mapNotNull null
                if (date.isBefore(cutoff)) null else item.toTrack()?.let { it to date }
            }
            .sortedByDescending { it.second }
            .map { it.first }
            .musicOnly()
    }

    // ---------- Typed search ----------

    suspend fun searchCollections(query: String, type: CollectionType): List<MusicCollection> =
        withContext(Dispatchers.IO) {
            val (musicFilter, fallback) = when (type) {
                CollectionType.ALBUM -> Filter.MUSIC_ALBUMS to Filter.PLAYLISTS
                CollectionType.PLAYLIST -> Filter.MUSIC_PLAYLISTS to Filter.PLAYLISTS
                CollectionType.ARTIST -> Filter.MUSIC_ARTISTS to Filter.CHANNELS
            }
            val primary = runCatching { search(query, musicFilter, type) }.getOrDefault(emptyList())
            primary.ifEmpty { search(query, fallback, type) }
        }

    private fun search(query: String, filter: String, type: CollectionType): List<MusicCollection> {
        val extractor = service.getSearchExtractor(query, listOf(filter), "")
        extractor.fetchPage()
        return extractor.initialPage.items.mapNotNull { it.toCollection(type) }
    }

    // ---------- Detail pages ----------

    /** Album or playlist with up to [maxTracks] tracks (follows continuation pages). */
    suspend fun playlist(url: String, maxTracks: Int = 300): PlaylistDetail = withContext(Dispatchers.IO) {
        val webUrl = url.toWebUrl()
        val info = PlaylistInfo.getInfo(service, webUrl)
        val tracks = info.relatedItems.mapNotNull { it.toTrack() }.toMutableList()
        var next = info.nextPage
        while (next != null && tracks.size < maxTracks) {
            val more = PlaylistInfo.getMoreItems(service, webUrl, next)
            tracks += more.items.mapNotNull { it.toTrack() }
            next = more.nextPage
        }
        PlaylistDetail(
            url = url,
            title = info.name,
            subtitle = listOfNotNull(
                info.uploaderName?.removeSuffix(" - Topic")?.takeIf { it.isNotBlank() },
                "${tracks.size} songs",
            ).joinToString(" • "),
            thumbnailUrl = info.thumbnails.bestUrl() ?: tracks.firstOrNull()?.thumbnailUrl,
            tracks = tracks,
        )
    }

    suspend fun artist(url: String): ArtistDetail = withContext(Dispatchers.IO) {
        val info = ChannelInfo.getInfo(service, url.toWebUrl())
        fun tab(vararg names: String) = names.firstNotNullOfOrNull { name ->
            info.tabs.firstOrNull { it.contentFilters.contains(name) }
        }
        val songs = tab(ChannelTabs.TRACKS, ChannelTabs.VIDEOS)?.let { handler ->
            runCatching { ChannelTabInfo.getInfo(service, handler).relatedItems }.getOrNull()
        }.orEmpty().mapNotNull { it.toTrack() }
        val albums = tab(ChannelTabs.ALBUMS, ChannelTabs.PLAYLISTS)?.let { handler ->
            runCatching { ChannelTabInfo.getInfo(service, handler).relatedItems }.getOrNull()
        }.orEmpty().mapNotNull { it.toCollection(CollectionType.ALBUM) }
        ArtistDetail(
            url = url,
            name = info.name.removeSuffix(" - Topic"),
            avatarUrl = info.avatars.bestUrl(),
            bannerUrl = info.banners.bestUrl(),
            subscribers = info.subscriberCount,
            songs = songs,
            albums = albums,
        )
    }

    // ---------- Mapping ----------

    private fun List<org.schabi.newpipe.extractor.Image>.bestUrl(): String? =
        maxByOrNull { it.height }?.url

    /** NewPipe's link handlers expect youtube.com URLs; music.youtube.com links are equivalent. */
    private fun String.toWebUrl() = replace("://music.youtube.com/", "://www.youtube.com/")

    internal fun InfoItem.toTrack(): Track? {
        val item = this as? StreamInfoItem ?: return null
        val id = runCatching { service.streamLHFactory.getId(item.url) }.getOrNull() ?: return null
        return Track(
            videoId = id,
            title = item.name,
            artist = item.uploaderName.orEmpty().removeSuffix(" - Topic"),
            durationSec = item.duration,
            thumbnailUrl = item.thumbnails.bestUrl(),
        )
    }

    private fun InfoItem.toCollection(type: CollectionType): MusicCollection? = when (this) {
        is PlaylistInfoItem -> MusicCollection(
            url = url,
            title = name,
            subtitle = listOfNotNull(
                if (type == CollectionType.ALBUM) "Album" else "Playlist",
                uploaderName?.removeSuffix(" - Topic")?.takeIf { it.isNotBlank() },
            ).joinToString(" • "),
            thumbnailUrl = thumbnails.bestUrl(),
            type = type,
        )
        is ChannelInfoItem -> MusicCollection(
            url = url,
            title = name.removeSuffix(" - Topic"),
            subtitle = if (subscriberCount > 0) "Artist • ${compact(subscriberCount)} subscribers" else "Artist",
            thumbnailUrl = thumbnails.bestUrl(),
            type = CollectionType.ARTIST,
        )
        else -> null
    }

    fun compact(n: Long): String = when {
        n >= 1_000_000_000 -> "%.1fB".format(n / 1e9)
        n >= 1_000_000 -> "%.1fM".format(n / 1e6)
        n >= 1_000 -> "%.1fK".format(n / 1e3)
        else -> n.toString()
    }.replace(".0", "")
}
