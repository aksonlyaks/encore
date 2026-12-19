package dev.abhi.riff.library

import android.content.Context
import android.content.SharedPreferences
import androidx.room.Room
import dev.abhi.riff.account.Accounts
import dev.abhi.riff.account.TvLibrary
import dev.abhi.riff.youtube.Track
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

enum class LikedSource(val label: String) {
    AUTO("Automatic"),
    MUSIC("Liked Music only"),
    VIDEOS("All liked videos"),
}

sealed interface SyncState {
    data object Idle : SyncState
    data class Running(val step: String) : SyncState
    data class Done(val atMs: Long, val summary: String) : SyncState
    data class Failed(val message: String) : SyncState
}

/**
 * The local-first library. Everything lives in Room on the phone and works offline; when signed
 * in, [sync] pulls likes and playlists from the YouTube account (via the TV client) and pushes
 * likes made in Riff back.
 */
@OptIn(ExperimentalCoroutinesApi::class)
object Library {

    private const val LOCAL = ""
    private lateinit var db: LibraryDb
    val dao: LibraryDao get() = db.dao()
    private lateinit var prefs: SharedPreferences
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncLock = Mutex()

    private val _sync = MutableStateFlow<SyncState>(SyncState.Idle)
    val syncState: StateFlow<SyncState> = _sync.asStateFlow()

    private val _wifiOnly = MutableStateFlow(true)
    val wifiOnlyDownloads: StateFlow<Boolean> = _wifiOnly.asStateFlow()

    private val _likedSource = MutableStateFlow(LikedSource.AUTO)
    val likedSource: StateFlow<LikedSource> = _likedSource.asStateFlow()

    /** Which remote list the last sync used for liked songs ("Liked Music" or "Liked videos"). */
    private val _likedFrom = MutableStateFlow<String?>(null)
    val likedFrom: StateFlow<String?> = _likedFrom.asStateFlow()

    lateinit var owner: StateFlow<String>
        private set
    lateinit var likedIds: StateFlow<Set<String>>
        private set

    @Volatile private var initialized = false

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val app = context.applicationContext
            db = Room.databaseBuilder(app, LibraryDb::class.java, "library.db")
                .addMigrations(LibraryDb.MIGRATION_1_2, LibraryDb.MIGRATION_2_3, LibraryDb.MIGRATION_3_4)
                .build()
            prefs = app.getSharedPreferences("library", Context.MODE_PRIVATE)
            _wifiOnly.value = prefs.getBoolean("wifi_only", true)
            _likedSource.value = runCatching { LikedSource.valueOf(prefs.getString("liked_source", "AUTO")!!) }
                .getOrDefault(LikedSource.AUTO)
            _likedFrom.value = prefs.getString("liked_from", null)
            prefs.getLong("last_sync", 0).takeIf { it > 0 }?.let {
                _sync.value = SyncState.Done(it, prefs.getString("last_sync_summary", "").orEmpty())
            }
            owner = Accounts.state.map { it.selectedId ?: LOCAL }.distinctUntilChanged()
                .stateIn(scope, SharingStarted.Eagerly, Accounts.state.value.selectedId ?: LOCAL)
            likedIds = owner.flatMapLatest { o ->
                combine(dao.likedIds(o), dao.likedIds(LOCAL)) { a, b -> (a + b).toSet() }
            }.stateIn(scope, SharingStarted.Eagerly, emptySet())
            initialized = true
        }
    }

    // ---------- Liked songs ----------

    val liked: Flow<List<Track>>
        get() = owner.flatMapLatest { o ->
            combine(dao.likedTracks(o), dao.likedTracks(LOCAL)) { a, b ->
                (if (o == LOCAL) a else a + b).distinctBy { it.videoId }.map { it.toTrack() }
            }
        }

    fun isLiked(videoId: String) = videoId in likedIds.value

    fun toggleLike(track: Track) {
        scope.launch {
            val account = Accounts.state.value.selectedId
            if (isLiked(track.videoId)) {
                dao.deleteLike(LOCAL, track.videoId)
                if (account != null) {
                    dao.deleteLike(account, track.videoId)
                    queue(account, track.videoId, like = false)
                }
            } else {
                dao.upsertTracks(listOf(track.toEntity()))
                dao.upsertLikes(listOf(LikeEntity(track.videoId, account ?: LOCAL, System.currentTimeMillis(), synced = false)))
                if (account != null) queue(account, track.videoId, like = true)
            }
        }
    }

    private suspend fun queue(account: String, videoId: String, like: Boolean) {
        // A like followed by an unlike (or the reverse) cancels out.
        dao.deletePendingFor(account, videoId)
        dao.insertPending(PendingActionEntity(accountId = account, videoId = videoId, like = like, createdAt = System.currentTimeMillis()))
        flushPending(account)
    }

    /** Sends queued likes/unlikes; stops at the first failure (usually offline) and retries next time. */
    suspend fun flushPending(account: String): Int {
        var sent = 0
        for (action in dao.pending(account)) {
            val ok = runCatching {
                if (action.like) TvLibrary.like(action.videoId) else TvLibrary.unlike(action.videoId)
            }.isSuccess
            if (!ok) break
            dao.deletePending(action.id)
            if (action.like) dao.markLikeSynced(account, action.videoId)
            sent++
        }
        return sent
    }

    val pendingCount: Flow<Int> get() = dao.pendingCount()

    // ---------- Playlists ----------

    val playlists: Flow<List<PlaylistSummary>> get() = owner.flatMapLatest { dao.playlists(it) }
    fun playlist(id: String): Flow<PlaylistEntity?> = dao.playlist(id)
    fun playlistTracks(id: String): Flow<List<Track>> = dao.playlistTracks(id).map { l -> l.map { it.toTrack() } }

    suspend fun localPlaylists(): List<PlaylistEntity> = dao.localPlaylists()

    suspend fun createPlaylist(title: String, first: Track? = null): String {
        val id = "local-" + UUID.randomUUID()
        dao.upsertPlaylist(PlaylistEntity(id, title.trim().ifBlank { "My playlist" }, "", null, LOCAL, null, System.currentTimeMillis()))
        first?.let { addToPlaylist(id, it) }
        return id
    }

    suspend fun addToPlaylist(id: String, track: Track): Boolean {
        val ids = dao.playlistTrackIds(id)
        if (track.videoId in ids) return false
        dao.upsertTracks(listOf(track.toEntity()))
        dao.replacePlaylistTracks(id, ids + track.videoId)
        dao.touchPlaylist(id, System.currentTimeMillis())
        return true
    }

    suspend fun removeFromPlaylist(id: String, index: Int) {
        val ids = dao.playlistTrackIds(id).toMutableList()
        if (index !in ids.indices) return
        ids.removeAt(index)
        dao.replacePlaylistTracks(id, ids)
    }

    suspend fun moveInPlaylist(id: String, from: Int, to: Int) {
        val ids = dao.playlistTrackIds(id).toMutableList()
        if (from !in ids.indices || to !in ids.indices) return
        ids.add(to, ids.removeAt(from))
        dao.replacePlaylistTracks(id, ids)
    }

    suspend fun renamePlaylist(id: String, title: String) = dao.renamePlaylist(id, title.trim(), System.currentTimeMillis())
    suspend fun deletePlaylist(id: String) = dao.deletePlaylist(id)

    /** Copies any playlist (e.g. an imported one or an album page) into an editable Riff playlist. */
    suspend fun saveCopy(title: String, tracks: List<Track>): String {
        val id = createPlaylist(title)
        dao.upsertTracks(tracks.map { it.toEntity() })
        dao.replacePlaylistTracks(id, tracks.map { it.videoId }.distinct())
        return id
    }

    // ---------- History ----------

    // Recents feed Home, Quick picks and Android Auto, so the content filter applies (re-evaluated when toggled).
    fun recent(limit: Int = 30): Flow<List<Track>> =
        kotlinx.coroutines.flow.combine(dao.recent(limit * 2), dev.abhi.riff.youtube.ContentFilter.enabled) { l, _ ->
            dev.abhi.riff.youtube.ContentFilter.filter(l.map { it.toTrack() }).take(limit)
        }
    fun history(limit: Int = 500): Flow<List<HistoryWithTrack>> = dao.history(limit)

    /** Called by the playback service whenever a song starts. Repeats within 30 s count once. */
    fun recordPlay(track: Track) {
        scope.launch {
            val now = System.currentTimeMillis()
            dao.upsertTracks(listOf(track.toEntity()))
            val last = dao.lastPlayed(track.videoId) ?: 0
            if (now - last > 30_000) dao.insertHistory(HistoryEntity(videoId = track.videoId, playedAt = now))
            dao.trimHistory(now - 180L * 24 * 3600 * 1000)
        }
    }

    /** One-time import of the Phase 2 "recently played" list. */
    suspend fun importRecent(tracks: List<Track>) {
        val now = System.currentTimeMillis()
        dao.upsertTracks(tracks.map { it.toEntity() })
        tracks.forEachIndexed { i, t -> dao.insertHistory(HistoryEntity(videoId = t.videoId, playedAt = now - (i + 1) * 60_000L)) }
    }

    suspend fun clearHistory() = dao.clearHistory()

    /** Plays from another service (JioSaavn, Amazon): counted in stats and taste, tagged with [source]. */
    suspend fun importPlays(source: String, plays: List<Pair<Track, Long>>, genreOf: (String) -> String? = { null }) {
        if (plays.isEmpty()) return
        dao.upsertTracks(plays.map { it.first.toEntity() })
        plays.forEach { (t, at) ->
            val hour = java.util.Calendar.getInstance().apply { timeInMillis = at }.get(java.util.Calendar.HOUR_OF_DAY)
            val ms = t.durationSec * 1000
            dao.insertPlayEvent(PlayEventEntity(videoId = t.videoId, playedAt = at, listenedMs = ms, durationMs = ms,
                skipped = false, completed = true, hour = hour, driving = false, genre = genreOf(t.videoId), source = source))
            dao.insertHistory(HistoryEntity(videoId = t.videoId, playedAt = at, source = source))
        }
    }

    suspend fun clearImportedPlays() { dao.clearImportedPlays(); dao.clearImportedHistory() }
    fun importedCount(source: String): Flow<Int> = dao.importedCount(source)

    // ---------- Downloads (state only; the downloader lives in core:playback) ----------

    val downloads: Flow<List<DownloadWithTrack>> get() = dao.downloads()

    // ---------- Settings ----------

    fun setWifiOnly(value: Boolean) {
        _wifiOnly.value = value
        prefs.edit().putBoolean("wifi_only", value).apply()
    }

    fun setLikedSource(value: LikedSource) {
        _likedSource.value = value
        prefs.edit().putString("liked_source", value.name).apply()
    }

    // ---------- Sync ----------

    fun syncIfStale(maxAgeMs: Long = 6 * 3600 * 1000L) {
        if (Accounts.state.value.selectedId == null) return
        if (System.currentTimeMillis() - prefs.getLong("last_sync", 0) < maxAgeMs) return
        scope.launch { sync() }
    }

    fun syncNow() { scope.launch { sync() } }

    suspend fun sync() {
        if (!syncLock.tryLock()) return
        try {
            val account = Accounts.state.value.selectedId ?: run {
                _sync.value = SyncState.Failed("Sign in to sync")
                return
            }
            runCatching { syncAccount(account) }
                .onSuccess { summary ->
                    val now = System.currentTimeMillis()
                    prefs.edit().putLong("last_sync", now).putString("last_sync_summary", summary).apply()
                    _sync.value = SyncState.Done(now, summary)
                }
                .onFailure { _sync.value = SyncState.Failed(it.message ?: it.javaClass.simpleName) }
        } finally {
            syncLock.unlock()
        }
    }

    private suspend fun syncAccount(account: String): String {
        _sync.value = SyncState.Running("Sending your likes")
        flushPending(account)

        _sync.value = SyncState.Running("Liked songs")
        val source = _likedSource.value
        var from = "Liked Music"
        var likedPage = if (source != LikedSource.VIDEOS) TvLibrary.tracks("VLLM") else null
        if (source == LikedSource.VIDEOS || (source == LikedSource.AUTO && likedPage?.tracks.isNullOrEmpty())) {
            likedPage = TvLibrary.tracks("VLLL")
            from = "Liked videos"
        }
        val remoteLikes = likedPage?.tracks.orEmpty()
        applyRemoteLikes(account, remoteLikes)
        _likedFrom.value = from
        prefs.edit().putString("liked_from", from).apply()

        _sync.value = SyncState.Running("Playlists")
        val remote = TvLibrary.playlists()
        val keep = mutableSetOf<String>()
        remote.forEachIndexed { i, p ->
            _sync.value = SyncState.Running("Playlist ${i + 1} of ${remote.size}: ${p.title}")
            val id = "$account:${p.browseId}"
            keep += id
            val tracks = runCatching { TvLibrary.tracks(p.browseId, maxPages = 25).tracks }.getOrNull()
            dao.upsertPlaylist(PlaylistEntity(id, p.title, p.subtitle, p.thumbnailUrl, account, p.browseId, System.currentTimeMillis() - i))
            if (tracks != null) {
                dao.upsertTracks(tracks.map { it.toEntity() })
                dao.replacePlaylistTracks(id, tracks.map { it.videoId })
            }
        }
        // Only prune when the playlist list itself came back, so a parsing miss never wipes data.
        if (remote.isNotEmpty()) {
            dao.remotePlaylists(account).filter { it.id !in keep }.forEach { dao.deletePlaylist(it.id) }
        }
        return "${remoteLikes.size} liked (from $from) • ${remote.size} playlists"
    }

    private suspend fun applyRemoteLikes(account: String, remote: List<Track>) {
        val existing = dao.likes(account)
        val pending = dao.pendingIds(account).toSet()
        if (remote.isEmpty()) {
            // Never treat an empty/unparsed response as "you unliked everything".
            return
        }
        dao.upsertTracks(remote.map { it.toEntity() })
        val base = System.currentTimeMillis()
        // The remote list is newest first; keep that order via likedAt.
        dao.upsertLikes(remote.filterNot { it.videoId in pending }.mapIndexed { i, t -> LikeEntity(t.videoId, account, base - i, synced = true) })
        val remoteIds = remote.mapTo(HashSet()) { it.videoId }
        val removed = existing.filter { it.synced && it.videoId !in remoteIds && it.videoId !in pending }.map { it.videoId }
        if (removed.isNotEmpty()) dao.deleteLikes(account, removed)
    }

    /**
     * Writes the raw TV responses (liked music, liked videos, playlists) to a file for debugging the
     * parser. Contains your library's titles and IDs, but no sign-in tokens.
     */
    suspend fun writeDebugDump(dir: File): File {
        if (Accounts.state.value.selectedId == null) error("Sign in first")
        val counts = JSONObject()
        for (id in listOf("VLLM", "VLLL")) {
            val page = runCatching { TvLibrary.tracks(id, maxPages = 2) }
            counts.put(id, page.fold({ "${it.tracks.size} tracks, ${it.pages} pages" }, { "error: ${it.message}" }))
        }
        counts.put("playlists", runCatching { TvLibrary.playlists().size.toString() }.getOrElse { "error: ${it.message}" })
        val out = JSONObject().put("app", "Encore").put("generatedAt", System.currentTimeMillis()).put("parsed", counts)
        val raw = JSONObject()
        TvLibrary.lastRaw.forEach { (k, v) -> raw.put(k, runCatching { JSONObject(v) }.getOrDefault(JSONObject().put("text", v))) }
        out.put("raw", raw)
        dir.mkdirs()
        return File(dir, "riff-library-debug.json").apply { writeText(out.toString(1)) }
    }
}
