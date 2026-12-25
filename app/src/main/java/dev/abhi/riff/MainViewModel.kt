package dev.abhi.riff

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.abhi.riff.account.FeedItem
import dev.abhi.riff.account.FeedShelf
import dev.abhi.riff.account.TvLibrary
import dev.abhi.riff.account.TvMusicFeed
import dev.abhi.riff.library.DownloadState
import dev.abhi.riff.library.DownloadWithTrack
import dev.abhi.riff.library.HistoryWithTrack
import dev.abhi.riff.library.Library
import dev.abhi.riff.library.PlaylistSummary
import dev.abhi.riff.playback.Downloads
import dev.abhi.riff.youtube.ArtistDetail
import dev.abhi.riff.youtube.Browse
import dev.abhi.riff.youtube.Genre
import dev.abhi.riff.youtube.Genres
import dev.abhi.riff.youtube.CollectionType
import dev.abhi.riff.youtube.MusicCollection
import dev.abhi.riff.youtube.PlaylistDetail
import dev.abhi.riff.youtube.Track
import dev.abhi.riff.youtube.Lyrics
import dev.abhi.riff.youtube.LyricsRepo
import dev.abhi.riff.playback.PlaylistImport
import dev.abhi.riff.youtube.YouTubeMusic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Overflow-menu actions available on any track row. */
class TrackActions(
    val playNext: (Track) -> Unit,
    val addToQueue: (Track) -> Unit,
    val startRadio: (Track) -> Unit,
    val toggleLike: (Track) -> Unit,
    val addToPlaylist: (Track) -> Unit,
    val download: (Track) -> Unit,
    val removeDownload: (Track) -> Unit,
    val likedIds: StateFlow<Set<String>>,
    val downloadStates: StateFlow<Map<String, DownloadState>>,
)

enum class SearchFilter(val label: String) { Songs("Songs"), Albums("Albums"), Artists("Artists"), Playlists("Playlists") }

data class SearchUiState(
    val query: String = "",
    val filter: SearchFilter = SearchFilter.Songs,
    val loading: Boolean = false,
    val tracks: List<Track> = emptyList(),
    val collections: List<MusicCollection> = emptyList(),
    val error: String? = null,
)

data class HomeUiState(
    val loading: Boolean = true,
    val quickPicks: List<Track> = emptyList(),
    val quickPicksSeed: Track? = null,
    val charts: List<Track> = emptyList(),
    val error: String? = null,
    /** Shelves from the YouTube TV Music tab. */
    val feed: List<FeedShelf> = emptyList(),
    val feedNext: String? = null,
    val loadingMore: Boolean = false,
    val feedError: String? = null,
    /** Rows (by index in [feed]) currently fetching more items, and rows that have no more. */
    val shelfLoading: Set<Int> = emptySet(),
    val shelfDone: Set<Int> = emptySet(),
    /** "For right now". */
    val moment: dev.abhi.riff.playback.Moment = dev.abhi.riff.playback.Moment.now(false),
    val momentTracks: List<Track> = emptyList(),
    val momentLoading: Boolean = false,
    val trendingRegion: String = "IN",
    val chartsLoading: Boolean = false,
    val newReleases: List<Track> = emptyList(),
)

/** Loading state for a detail page (album, playlist or artist). */
sealed interface Loadable<out T> {
    data object Loading : Loadable<Nothing>
    data class Ready<T>(val value: T) : Loadable<T>
    data class Failed(val message: String) : Loadable<Nothing>
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    val player = PlayerConnection(app, viewModelScope).also { it.connect() }

    private val _search = MutableStateFlow(SearchUiState())
    val search: StateFlow<SearchUiState> = _search.asStateFlow()

    val recent: StateFlow<List<Track>> = Library.recent(30)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // ---------- Library state ----------
    val liked: StateFlow<List<Track>> = Library.liked.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val playlists: StateFlow<List<PlaylistSummary>> = Library.playlists.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val downloads: StateFlow<List<DownloadWithTrack>> = Library.downloads.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val history: StateFlow<List<HistoryWithTrack>> = Library.history().stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
    val pendingCount: StateFlow<Int> = Library.pendingCount.stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    private val downloadStates: StateFlow<Map<String, DownloadState>> =
        downloads.map { l -> l.associate { it.videoId to it.state } }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** Song waiting for the "Add to playlist" sheet, if open. */
    private val _addTarget = MutableStateFlow<Track?>(null)
    val addTarget: StateFlow<Track?> = _addTarget.asStateFlow()

    private val _home = MutableStateFlow(HomeUiState())
    val home: StateFlow<HomeUiState> = _home.asStateFlow()

    // Library › For you, and Home language playlists.
    /** Home "Your usuals" (most played this month, else recent) and artist stations (top artists + a seed song each). */
    data class Station(val artist: String, val thumbnailUrl: String?, val seed: Track)
    private val _usuals = MutableStateFlow<List<Track>>(emptyList())
    val usuals: StateFlow<List<Track>> = _usuals.asStateFlow()
    private val _stations = MutableStateFlow<List<Station>>(emptyList())
    val stations: StateFlow<List<Station>> = _stations.asStateFlow()
    /** Name of the list the current queue was started from (shown as "Playing from" in the player). */
    private val _playingFrom = MutableStateFlow<String?>(null)
    val playingFrom: StateFlow<String?> = _playingFrom.asStateFlow()
    /** Playlists suggested for the song now playing: its film/album, its artist, its genre. */
    private val _recommended = MutableStateFlow<Pair<String, List<MusicCollection>>>("" to emptyList())
    val recommended: StateFlow<Pair<String, List<MusicCollection>>> = _recommended.asStateFlow()
    private val recommendCache = java.util.concurrent.ConcurrentHashMap<String, List<MusicCollection>>()
    private var recommendJob: Job? = null
    private val _forYou = MutableStateFlow<List<dev.abhi.riff.playback.ForYou.Smart>>(emptyList())
    val forYou: StateFlow<List<dev.abhi.riff.playback.ForYou.Smart>> = _forYou.asStateFlow()
    private val _languages = MutableStateFlow<List<String>>(emptyList())
    val languages: StateFlow<List<String>> = _languages.asStateFlow()
    private val _editorial = MutableStateFlow<Map<String, List<MusicCollection>>>(emptyMap())
    val editorial: StateFlow<Map<String, List<MusicCollection>>> = _editorial.asStateFlow()

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()

    private var searchJob: Job? = null
    private val feedCache = File(app.filesDir, "home_feed.json")
    // Declared before init: init starts work on the main thread immediately and uses these.
    private val homePrefs = app.getSharedPreferences("home", android.content.Context.MODE_PRIVATE)

    /** Library section last open, so coming back (or reopening the app) returns to it. */
    private val _librarySection = MutableStateFlow(homePrefs.getString("library_section", "Playlists") ?: "Playlists")
    val librarySection: StateFlow<String> = _librarySection.asStateFlow()
    fun setLibrarySection(name: String) {
        _librarySection.value = name
        homePrefs.edit().putString("library_section", name).apply()
    }
    private var momentJob: Job? = null
    /** Title/artwork of TV playlists opened from Home, keyed by browse id. */
    private val tvPlaylistMeta = mutableMapOf<String, FeedItem.Playlist>()

    init {
        // Show the last Music feed instantly (and offline) while a fresh one loads.
        runCatching { TvMusicFeed.parse(feedCache.readText()) }.getOrNull()?.let { cached ->
            _home.update { it.copy(feed = cached.shelves, feedNext = cached.continuation) }
        }
        viewModelScope.launch {
            // One-time move of the Phase 2 "recently played" list into the library database.
            val legacy = RecentStore(app)
            legacy.load().takeIf { it.isNotEmpty() }?.let { Library.importRecent(it); legacy.clear() }
            refreshHome()
        }
        // Rebuild "For right now" when the part of the day changes or you get in / out of the car.
        viewModelScope.launch {
            dev.abhi.riff.playback.DriveDetector.driving.collect { driving ->
                val m = dev.abhi.riff.playback.Moment.now(driving)
                if (m != _home.value.moment || _home.value.momentTracks.isEmpty()) loadMoment(m)
            }
        }
        viewModelScope.launch {
            while (true) {
                delay(5 * 60_000L)
                val m = dev.abhi.riff.playback.Moment.now(dev.abhi.riff.playback.DriveDetector.driving.value)
                if (m != _home.value.moment) loadMoment(m)
            }
        }
        // Sync when the app opens and whenever the signed-in account changes.
        viewModelScope.launch {
            var first = true
            Library.owner.collect {
                if (it.isNotEmpty()) Library.syncIfStale()
                if (!first) refreshHome() // the Music feed is personalised per account
                first = false
            }
        }
    }

    // ---------- Home ----------


    private fun loadMoment(m: dev.abhi.riff.playback.Moment) {
        momentJob?.cancel()
        _home.update { it.copy(moment = m, momentLoading = true) }
        momentJob = viewModelScope.launch {
            val tracks = runCatching { dev.abhi.riff.playback.Taste.momentMix(m) }.getOrDefault(emptyList())
            _home.update { it.copy(momentTracks = tracks, momentLoading = false) }
        }
    }

    fun playMoment() {
        val tracks = _home.value.momentTracks
        if (tracks.isNotEmpty()) play(tracks, 0, shuffle = false, from = "For right now · ${_home.value.moment.title}")
    }

    fun setTrendingRegion(code: String) {
        if (code == _home.value.trendingRegion) return
        homePrefs.edit().putString("trending", code).apply()
        _home.update { it.copy(trendingRegion = code, chartsLoading = true) }
        viewModelScope.launch {
            val charts = runCatching { Browse.trendingMusic(code) }.getOrDefault(emptyList())
            _home.update { it.copy(charts = charts.ifEmpty { it.charts }, chartsLoading = false) }
        }
    }

    /** Called when a Home row is scrolled to its end: more from YouTube, else similar songs. */
    fun loadMoreShelf(index: Int) {
        val state = _home.value
        val shelf = state.feed.getOrNull(index) ?: return
        if (index in state.shelfLoading || index in state.shelfDone) return
        if (shelf.items.size >= 100) { _home.update { it.copy(shelfDone = it.shelfDone + index) }; return }
        _home.update { it.copy(shelfLoading = it.shelfLoading + index) }
        viewModelScope.launch {
            val token = shelf.continuation
            var more: List<FeedItem> = emptyList()
            var next: String? = null
            if (token != null) {
                runCatching { TvMusicFeed.moreItems(token) }.getOrNull()?.let { (items, n) -> more = items; next = n }
            }
            if (more.isEmpty()) {
                // YouTube has no more for this row: continue with similar songs.
                val songs = shelf.items.filterIsInstance<FeedItem.Song>().map { it.track }
                if (songs.isNotEmpty()) {
                    val exclude = songs.mapTo(HashSet()) { it.videoId }
                    more = dev.abhi.riff.playback.Taste.moreLike(songs.random(), exclude, shelf.title).take(20).map { FeedItem.Song(it) }
                }
            }
            _home.update { s ->
                val current = s.feed.getOrNull(index)
                if (current == null || current.title != shelf.title) return@update s.copy(shelfLoading = s.shelfLoading - index)
                val seen = current.items.mapTo(HashSet()) { it.title + it.subtitle }
                val fresh = more.filter { seen.add(it.title + it.subtitle) }
                val merged = current.copy(items = (current.items + fresh).take(100), continuation = next)
                val done = fresh.isEmpty() || merged.items.size >= 100 || (next == null && current.items.none { it is FeedItem.Song })
                s.copy(
                    feed = s.feed.toMutableList().also { it[index] = merged },
                    shelfLoading = s.shelfLoading - index,
                    shelfDone = if (done) s.shelfDone + index else s.shelfDone,
                )
            }
        }
    }

    fun refreshHome() {
        viewModelScope.launch {
            loadEditorial()
            _home.update { it.copy(loading = true, error = null, shelfDone = emptySet(), trendingRegion = homePrefs.getString("trending", "IN") ?: "IN") }
            loadMoment(dev.abhi.riff.playback.Moment.now(dev.abhi.riff.playback.DriveDetector.driving.value))
            launch {
                val releases = runCatching { dev.abhi.riff.playback.Taste.newReleases() }.getOrDefault(emptyList())
                _home.update { it.copy(newReleases = releases) }
            }
            val seed = recent.value.firstOrNull() ?: Library.recent(1).first().firstOrNull()
            val feed = async { runCatching { TvMusicFeed.firstPage() } }
            val region = _home.value.trendingRegion
            val charts = async { runCatching { Browse.trendingMusic(region) } }
            val picks = async { seed?.let { s -> runCatching { Browse.radioPreview(s.videoId) } } }
            val feedResult = feed.await()
            feedResult.getOrNull()?.let { page ->
                if (page.shelves.isNotEmpty()) runCatching { feedCache.writeText(page.raw) }
            }
            val chartsResult = charts.await()
            val picksResult = picks.await()
            _home.update {
                it.copy(
                    loading = false,
                    feed = feedResult.getOrNull()?.shelves?.takeIf { s -> s.isNotEmpty() } ?: it.feed,
                    feedNext = feedResult.getOrNull()?.continuation ?: it.feedNext,
                    feedError = feedResult.exceptionOrNull()?.let { e -> e.message ?: e.javaClass.simpleName },
                    charts = chartsResult.getOrDefault(emptyList()),
                    quickPicks = picksResult?.getOrNull()?.filterNot { t -> t.videoId == seed?.videoId }.orEmpty(),
                    quickPicksSeed = seed,
                    error = (chartsResult.exceptionOrNull() ?: picksResult?.exceptionOrNull())
                        ?.let { e -> e.message ?: e.javaClass.simpleName },
                )
            }
        }
    }

    /** Loads more Music-tab shelves when the user scrolls near the end of Home. */
    fun loadMoreFeed() {
        val token = _home.value.feedNext ?: return
        if (_home.value.loadingMore) return
        _home.update { it.copy(loadingMore = true) }
        viewModelScope.launch {
            runCatching { TvMusicFeed.nextPage(token) }
                .onSuccess { page ->
                    _home.update { s ->
                        val titles = s.feed.mapTo(HashSet()) { it.title }
                        s.copy(
                            feed = s.feed + page.shelves.filterNot { it.title in titles },
                            feedNext = page.continuation?.takeIf { it != token },
                            loadingMore = false,
                        )
                    }
                }
                .onFailure { _home.update { it.copy(loadingMore = false, feedNext = null) } }
        }
    }

    /** Import playlist screen: null = closed, else text to start with (a shared link, or ""). */
    private val _importRequest = MutableStateFlow<String?>(null)
    val importRequest: StateFlow<String?> = _importRequest.asStateFlow()

    fun openImport(prefill: String = "") {
        val busy = PlaylistImport.state.value.let { it is PlaylistImport.State.Reading || it is PlaylistImport.State.Matching }
        if (!busy && prefill.isNotBlank()) PlaylistImport.reset()
        _importRequest.value = prefill
    }

    fun closeImport() {
        _importRequest.value = null
        val s = PlaylistImport.state.value
        if (s is PlaylistImport.State.Saved || s is PlaylistImport.State.Failed) PlaylistImport.reset()
    }

    fun startImport(text: String) { viewModelScope.launch { PlaylistImport.start(text) } }

    fun saveImport(name: String) { viewModelScope.launch { PlaylistImport.save(name) } }

    /**
     * Builds "Recommended for this song" for [track]: playlists for its film/album (taken from titles like
     * `Song (From "Film")` or `Song - Film`), the main artist's hits, and its genre. Cached per song.
     */
    fun recommendFor(track: Track) {
        // First = the song's id once loaded, "…id" while loading.
        if (_recommended.value.first.removePrefix("…") == track.videoId) return
        recommendCache[track.videoId]?.let { _recommended.value = track.videoId to it; return }
        recommendJob?.cancel()
        _recommended.value = "…${track.videoId}" to emptyList()
        recommendJob = viewModelScope.launch {
            delay(1200) // skip songs that are only passed through
            val film = Regex("""\((?:From|from)\s+["“]([^"”]+)["”]\)""").find(track.title)?.groupValues?.get(1)
                ?: Regex("""\s[-|]\s([^-|()]{3,40})$""").find(track.title)?.groupValues?.get(1)?.trim()
            val artist = track.artist.substringBefore(",").substringBefore(" & ").substringBefore(" x ").trim()
            val genre = dev.abhi.riff.playback.GenreResolver.cached(track.videoId)?.let { dev.abhi.riff.youtube.Genres.byId(it) }
            val queries = listOfNotNull(
                film?.let { "$it songs" },
                artist.takeIf { it.isNotBlank() }?.let { "$it hits" },
                genre?.queries?.firstOrNull(),
                if (film == null && genre == null) "songs like ${track.title.substringBefore("(").trim()}" else null,
            )
            val lists = queries.map { q ->
                async { runCatching { Browse.searchCollections(q, dev.abhi.riff.youtube.CollectionType.PLAYLIST) }.getOrDefault(emptyList()).take(4) }
            }.awaitAll()
            // Interleave so each reason (film, artist, genre) shows near the front.
            val merged = (0 until 4).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } }.distinctBy { it.url }.take(12)
            if (merged.isNotEmpty()) recommendCache[track.videoId] = merged
            _recommended.value = track.videoId to merged
        }
    }

    fun loadHomeExtras() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val month = System.currentTimeMillis() - 30L * 24 * 3600 * 1000
            val top = runCatching { Library.dao.topTracks(month, 60) }.getOrDefault(emptyList())
            val usual = top.filter { it.plays >= 2 }.map { it.toTrack() }
            val recentTracks = runCatching { Library.recent(20).first() }.getOrDefault(emptyList())
            _usuals.value = (usual + recentTracks).distinctBy { it.videoId }.take(6)
            val artists = runCatching { Library.dao.topArtists(System.currentTimeMillis() - 90L * 24 * 3600 * 1000, 10) }.getOrDefault(emptyList())
            val pool = (top.map { it.toTrack() } + recentTracks)
            _stations.value = artists.mapNotNull { a ->
                pool.firstOrNull { it.artist == a.artist }?.let { Station(a.artist.substringBefore(",").substringBefore(" & ").trim(), a.thumbnailUrl ?: it.thumbnailUrl, it) }
            }.distinctBy { it.artist }.take(8)
            _forYou.value = runCatching { dev.abhi.riff.playback.ForYou.lists() }.getOrDefault(_forYou.value)
        }
    }

    fun loadForYou() {
        viewModelScope.launch { _forYou.value = runCatching { dev.abhi.riff.playback.ForYou.lists() }.getOrDefault(emptyList()) }
    }

    fun playSmart(id: String) {
        viewModelScope.launch {
            val tracks = runCatching { dev.abhi.riff.playback.ForYou.tracks(id) }.getOrDefault(emptyList())
            if (tracks.isNotEmpty()) play(tracks, 0, shuffle = false, from = _forYou.value.firstOrNull { it.id == id }?.title) else _toast.value = "Couldn't build this mix right now"
        }
    }

    fun toggleLanguage(language: String) {
        val now = _languages.value.let { if (language in it) it - language else it + language }
        _languages.value = now
        homePrefs.edit().putString("languages", now.joinToString(",")).apply()
        loadEditorial()
    }

    private fun loadEditorial() {
        if (_languages.value.isEmpty()) {
            _languages.value = (homePrefs.getString("languages", null) ?: "Hindi,Punjabi,English").split(",").filter { it.isNotBlank() }
        }
        val langs = _languages.value
        _editorial.update { m -> m.filterKeys { it in langs } }
        langs.filter { it !in _editorial.value }.forEach { lang ->
            viewModelScope.launch {
                val lists = runCatching { dev.abhi.riff.youtube.Editorial.playlists(lang) }.getOrDefault(emptyList())
                if (lists.isNotEmpty() && lang in _languages.value) _editorial.update { it + (lang to lists) }
            }
        }
    }

    fun playMix(mix: FeedItem.Mix) {
        viewModelScope.launch {
            dev.abhi.riff.playback.PlayStats.currentGenre = null
            _toast.value = "Starting ${mix.title}…"
            runCatching { player.playMix(mix.videoId, mix.playlistId) }
                .onFailure { _toast.value = "Couldn't start mix: ${it.message}" }
        }
    }

    /** Route URL for a TV playlist; [loadPlaylist] recognises the `tv:` prefix. */
    fun tvPlaylistUrl(p: FeedItem.Playlist): String {
        tvPlaylistMeta[p.browseId] = p
        return "tv:${p.browseId}"
    }

    private suspend fun loadTvPlaylist(browseId: String): PlaylistDetail {
        val meta = tvPlaylistMeta[browseId]
        val viaTv = runCatching { TvLibrary.tracks(browseId, maxPages = 10, requireAuth = false).tracks }.getOrDefault(emptyList())
        if (viaTv.isEmpty()) {
            return Browse.playlist("https://www.youtube.com/playlist?list=${browseId.removePrefix("VL")}")
        }
        return PlaylistDetail(
            url = "tv:$browseId",
            title = meta?.title ?: "Playlist",
            subtitle = listOfNotNull(meta?.subtitle?.ifBlank { null }, "${viaTv.size} songs").joinToString(" • "),
            thumbnailUrl = meta?.thumbnailUrl ?: viaTv.first().thumbnailUrl,
            tracks = viaTv,
        )
    }

    // ---------- Search ----------

    fun onQueryChange(query: String) {
        _search.update { it.copy(query = query) }
        searchJob?.cancel()
        if (query.isBlank()) {
            _search.update { it.copy(tracks = emptyList(), collections = emptyList(), loading = false, error = null) }
            return
        }
        searchJob = viewModelScope.launch {
            delay(450) // debounce typing
            runSearch()
        }
    }

    fun onFilterChange(filter: SearchFilter) {
        if (filter == _search.value.filter) return
        _search.update { it.copy(filter = filter, tracks = emptyList(), collections = emptyList()) }
        submit()
    }

    fun submit() {
        searchJob?.cancel()
        if (_search.value.query.isNotBlank()) searchJob = viewModelScope.launch { runSearch() }
    }

    private suspend fun runSearch() {
        val (query, filter) = _search.value.let { it.query to it.filter }
        _search.update { it.copy(loading = true, error = null) }
        runCatching {
            when (filter) {
                SearchFilter.Songs -> YouTubeMusic.searchSongs(query) to emptyList()
                SearchFilter.Albums -> emptyList<Track>() to Browse.searchCollections(query, CollectionType.ALBUM)
                SearchFilter.Artists -> emptyList<Track>() to Browse.searchCollections(query, CollectionType.ARTIST)
                SearchFilter.Playlists -> emptyList<Track>() to Browse.searchCollections(query, CollectionType.PLAYLIST)
            }
        }.onSuccess { (tracks, collections) ->
            if (isStale(query, filter)) return
            _search.update { it.copy(loading = false, tracks = tracks, collections = collections) }
        }.onFailure { e ->
            // A newer keystroke / Search tap cancels this job: that's not an error, and an old
            // search finishing late must not overwrite the newer one's results.
            if (e is kotlinx.coroutines.CancellationException) throw e
            if (isStale(query, filter)) return
            _search.update { it.copy(loading = false, error = e.message ?: e.javaClass.simpleName) }
        }
    }

    private suspend fun isStale(query: String, filter: SearchFilter): Boolean {
        val s = _search.value
        return !kotlin.coroutines.coroutineContext.isActive || s.query != query || s.filter != filter
    }

    // ---------- Detail pages ----------

    fun loadPlaylist(url: String): StateFlow<Loadable<PlaylistDetail>> = load {
        if (url.startsWith("tv:")) loadTvPlaylist(url.removePrefix("tv:")) else Browse.playlist(url)
    }
    fun loadArtist(url: String): StateFlow<Loadable<ArtistDetail>> = load { Browse.artist(url) }

    private fun <T> load(block: suspend () -> T): StateFlow<Loadable<T>> {
        val flow = MutableStateFlow<Loadable<T>>(Loadable.Loading)
        viewModelScope.launch {
            flow.value = runCatching { block() }.fold(
                { Loadable.Ready(it) },
                { Loadable.Failed(it.message ?: it.javaClass.simpleName) },
            )
        }
        return flow
    }

    // ---------- Genres & AI mixes ----------

    fun genrePlaylists(genre: Genre): StateFlow<Loadable<List<MusicCollection>>> = load { Genres.playlists(genre) }

    private val _genreMixLoading = MutableStateFlow<String?>(null)
    /** Id of the genre whose mix is being built. */
    val genreMixLoading: StateFlow<String?> = _genreMixLoading.asStateFlow()

    fun playGenreMix(genre: Genre) {
        if (_genreMixLoading.value != null) return
        _genreMixLoading.value = genre.id
        viewModelScope.launch {
            val tracks = runCatching { Genres.mix(genre) }.getOrDefault(emptyList())
            _genreMixLoading.value = null
            if (tracks.isEmpty()) _toast.value = "Couldn't build a ${genre.name} mix right now"
            else {
                play(tracks, 0, shuffle = false, from = "${genre.name} Mix")
                dev.abhi.riff.playback.PlayStats.currentGenre = genre.id
                _toast.value = "${genre.name} Mix · ${tracks.size} songs"
            }
        }
    }

    data class AiUi(val running: Boolean = false, val status: String? = null, val result: AiMixResult? = null)

    private val _ai = MutableStateFlow(AiUi())
    val ai: StateFlow<AiUi> = _ai.asStateFlow()
    private var aiJob: Job? = null

    fun aiMix(prompt: String, autoplay: Boolean = true) {
        if (prompt.isBlank()) return
        aiJob?.cancel()
        _ai.value = AiUi(running = true, status = "Thinking…")
        aiJob = viewModelScope.launch {
            val result = runCatching { AiMix.build(prompt) { s -> _ai.update { it.copy(status = s) } } }
            result.onSuccess { r ->
                _ai.value = AiUi(result = r)
                if (r.tracks.isEmpty()) _toast.value = "No songs found for that. Try different words."
                else {
                    if (autoplay) play(r.tracks, 0, shuffle = false, from = "AI mix")
                    r.note?.let { _toast.value = it }
                }
            }.onFailure {
                if (it is CancellationException) throw it
                _ai.value = AiUi()
                _toast.value = "Couldn't make that mix: ${it.message}"
            }
        }
    }

    fun cancelAi() { aiJob?.cancel(); _ai.value = AiUi() }

    // ---------- Playback actions ----------

    /** [shuffle] = null keeps whatever shuffle mode the user last chose. */
    fun play(queue: List<Track>, index: Int, shuffle: Boolean? = null, from: String? = null) {
        _playingFrom.value = from
        dev.abhi.riff.playback.PlayStats.currentGenre = null
        shuffle?.let(player::setShuffle)
        player.playQueue(queue, index)
    }

    /**
     * A song picked in search plays right away, then continues with its YouTube Music radio,
     * which follows the song's genre and mood (instead of the other search hits, which are
     * usually other versions of the same song). The radio is filtered, the picked song is not.
     */
    fun playFromSearch(track: Track) {
        SearchHistory.add(_search.value.query, track.title, "Song · ${track.artist}", track.thumbnailUrl)
        _playingFrom.value = "${track.title} radio"
        dev.abhi.riff.playback.PlayStats.currentGenre = null
        player.playQueue(listOf(track), 0)
        viewModelScope.launch {
            runCatching { player.appendRadio(track) }
                .onFailure { android.util.Log.w("MainViewModel", "radio after search failed", it) }
        }
    }

    fun startRadio(track: Track) {
        viewModelScope.launch {
            dev.abhi.riff.playback.PlayStats.currentGenre = null
            _toast.value = "Starting radio for ${track.title}…"
            _playingFrom.value = "${track.title} radio"
            runCatching { player.startRadio(track) }
                .onFailure { _toast.value = "Couldn't start radio: ${it.message}" }
        }
    }

    fun playNext(track: Track) { player.playNext(track); _toast.value = "Playing next" }
    fun addToQueue(track: Track) { player.addToQueue(track); _toast.value = "Added to queue" }
    fun consumeToast() { _toast.value = null }

    private val _openPlayer = MutableStateFlow(false)
    val openPlayer: StateFlow<Boolean> = _openPlayer.asStateFlow()
    fun requestOpenPlayer() {
        _openPlayer.value = true
        // If nothing is playing yet (cold start), don't pop the player open much later.
        viewModelScope.launch { kotlinx.coroutines.delay(6000); _openPlayer.value = false }
    }
    fun consumeOpenPlayer() { _openPlayer.value = false }

    // ---------- Library actions ----------

    fun toggleLike(track: Track) {
        val wasLiked = Library.isLiked(track.videoId)
        Library.toggleLike(track)
        _toast.value = if (wasLiked) "Removed from Liked songs" else "Added to Liked songs"
    }

    fun openAddToPlaylist(track: Track) { _addTarget.value = track }
    fun closeAddToPlaylist() { _addTarget.value = null }

    fun addToPlaylist(playlistId: String, title: String, track: Track) {
        _addTarget.value = null
        viewModelScope.launch {
            _toast.value = if (Library.addToPlaylist(playlistId, track)) "Added to $title" else "Already in $title"
        }
    }

    fun createPlaylist(title: String, first: Track? = null) {
        _addTarget.value = null
        viewModelScope.launch {
            Library.createPlaylist(title, first)
            _toast.value = if (first != null) "Added to ${title.ifBlank { "My playlist" }}" else "Playlist created"
        }
    }

    fun saveCopy(title: String, tracks: List<Track>) {
        viewModelScope.launch {
            Library.saveCopy(title, tracks)
            _toast.value = "Saved to Your Library"
        }
    }

    fun renamePlaylist(id: String, title: String) = viewModelScope.launch { Library.renamePlaylist(id, title) }
    fun deletePlaylist(id: String) = viewModelScope.launch { Library.deletePlaylist(id); _toast.value = "Playlist deleted" }
    fun removeFromPlaylist(id: String, index: Int) = viewModelScope.launch { Library.removeFromPlaylist(id, index) }
    fun moveInPlaylist(id: String, from: Int, to: Int) = viewModelScope.launch { Library.moveInPlaylist(id, from, to) }
    suspend fun localPlaylists() = Library.localPlaylists()

    fun download(track: Track) { Downloads.download(track); _toast.value = "Downloading ${track.title}" }
    fun downloadAll(tracks: List<Track>) { Downloads.downloadAll(tracks); _toast.value = "Downloading ${tracks.size} songs" }
    fun removeDownload(track: Track) { Downloads.remove(track.videoId); _toast.value = "Download removed" }
    fun retryDownload(videoId: String) = Downloads.retry(videoId)
    fun clearHistory() = viewModelScope.launch { Library.clearHistory() }

    val trackActions = TrackActions(
        playNext = ::playNext,
        addToQueue = ::addToQueue,
        startRadio = ::startRadio,
        toggleLike = ::toggleLike,
        addToPlaylist = ::openAddToPlaylist,
        download = ::download,
        removeDownload = ::removeDownload,
        likedIds = Library.likedIds,
        downloadStates = downloadStates,
    )

    // ---- Lyrics (LRCLIB), loaded for whatever is playing ----

    private val _lyrics = MutableStateFlow<LyricsUi>(LyricsUi.Idle)
    val lyrics: StateFlow<LyricsUi> = _lyrics.asStateFlow()
    private val lyricsRetry = MutableStateFlow(0)

    init {
        viewModelScope.launch {
            dev.abhi.riff.playback.PlaybackEvents.messages.collect { _toast.value = it }
        }
        viewModelScope.launch {
            combine(player.state.map { it.nowPlaying?.mediaId }.distinctUntilChanged(), lyricsRetry) { id, _ -> id }
                .collectLatest { id -> loadLyrics(id) }
        }
    }

    fun retryLyrics() { lyricsRetry.value++ }

    private suspend fun loadLyrics(id: String?) {
        if (id == null) { _lyrics.value = LyricsUi.Idle; return }
        _lyrics.value = LyricsUi.Loading(id)
        // Wait briefly for the duration, which disambiguates versions of a song.
        val state = withTimeoutOrNull(4000) {
            player.state.first { it.nowPlaying?.mediaId != id || it.durationMs > 0 }
        } ?: player.state.value
        if (state.nowPlaying?.mediaId != id) return
        val np = state.nowPlaying
        val track = state.queue.getOrNull(state.currentIndex)?.takeIf { it.videoId == id }
        val durationSec = track?.durationSec?.takeIf { it > 0 } ?: (state.durationMs / 1000)
        _lyrics.value = try {
            val l = LyricsRepo.get(id, track?.title ?: np.title, track?.artist ?: np.artist, durationSec)
            if (l.isEmpty) LyricsUi.None(id) else LyricsUi.Ready(id, l)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LyricsUi.Error(id, e.message ?: "Couldn't load lyrics")
        }
    }

    override fun onCleared() {
        player.release()
    }
}

sealed interface LyricsUi {
    data object Idle : LyricsUi
    data class Loading(val videoId: String) : LyricsUi
    data class Ready(val videoId: String, val lyrics: Lyrics) : LyricsUi
    data class None(val videoId: String) : LyricsUi
    data class Error(val videoId: String, val message: String) : LyricsUi
}
