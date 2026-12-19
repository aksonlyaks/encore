package dev.abhi.riff.library

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import dev.abhi.riff.youtube.Track
import kotlinx.coroutines.flow.Flow

/** Song metadata shared by every other table. */
@Entity(tableName = "tracks")
data class TrackEntity(
    @PrimaryKey val videoId: String,
    val title: String,
    val artist: String,
    val durationSec: Long,
    val thumbnailUrl: String?,
) {
    fun toTrack() = Track(videoId, title, artist, durationSec, thumbnailUrl)
}

fun Track.toEntity() = TrackEntity(videoId, title, artist, durationSec, thumbnailUrl)

/**
 * A liked song. [accountId] is null for likes made while signed out (kept only on this phone);
 * otherwise the like belongs to that Google account. [synced] = the account is known to have it.
 */
@Entity(tableName = "likes", primaryKeys = ["videoId", "owner"])
data class LikeEntity(
    val videoId: String,
    /** Account id, or "" for a local-only like (Room primary keys can't be null). */
    val owner: String,
    val likedAt: Long,
    val synced: Boolean,
)

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey val id: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String?,
    /** "" for a playlist made in Riff; the account id for one imported from YouTube. */
    val owner: String,
    /** YouTube browse id (VL…) for imported playlists. */
    val remoteId: String?,
    val updatedAt: Long,
) {
    val isRemote get() = remoteId != null
}

@Entity(tableName = "playlist_tracks", primaryKeys = ["playlistId", "position"], indices = [Index("videoId")])
data class PlaylistTrackEntity(val playlistId: String, val position: Int, val videoId: String)

@Entity(tableName = "history", indices = [Index("videoId"), Index("playedAt")])
data class HistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val videoId: String,
    val playedAt: Long,
    /** null = played in Encore, else "jiosaavn" / "amazon" (imported). */
    val source: String? = null,
)

/** One listen, written when the song ends or is skipped. Feeds stats and the taste profile. */
@Entity(tableName = "play_events", indices = [Index("videoId"), Index("playedAt")])
data class PlayEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val videoId: String,
    val playedAt: Long,
    val listenedMs: Long,
    val durationMs: Long,
    val skipped: Boolean,
    val completed: Boolean,
    val hour: Int,
    val driving: Boolean,
    /** Genre id when played from a genre mix, else null. */
    val genre: String?,
    /** Where the play happened: null = in Encore, else "jiosaavn" / "amazon" (imported history). */
    val source: String? = null,
)

data class TrackCount(
    val videoId: String, val title: String, val artist: String, val durationSec: Long, val thumbnailUrl: String?,
    val plays: Int, val skips: Int, val listenedMs: Long, val lastPlayed: Long,
) {
    fun toTrack() = Track(videoId, title, artist, durationSec, thumbnailUrl)
}

data class SongSignal(val videoId: String, val skips: Int, val plays: Int)

data class ArtistCount(val artist: String, val plays: Int, val skips: Int, val listenedMs: Long, val thumbnailUrl: String?)

data class LabelCount(val label: String, val plays: Int)

data class HourCount(val hour: Int, val plays: Int, val listenedMs: Long)

enum class DownloadState { QUEUED, DOWNLOADING, DONE, FAILED }

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey val videoId: String,
    val state: DownloadState,
    val bytes: Long,
    val totalBytes: Long,
    val error: String?,
    val createdAt: Long,
)

/** A like/unlike made while offline (or that failed), waiting to be sent to YouTube. */
@Entity(tableName = "pending_actions")
data class PendingActionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: String,
    val videoId: String,
    val like: Boolean,
    val createdAt: Long,
)

data class PlaylistSummary(
    val id: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String?,
    val owner: String,
    val remoteId: String?,
    val trackCount: Int,
    val firstThumb: String?,
)

data class DownloadWithTrack(
    val videoId: String,
    val state: DownloadState,
    val bytes: Long,
    val totalBytes: Long,
    val error: String?,
    val title: String,
    val artist: String,
    val durationSec: Long,
    val thumbnailUrl: String?,
) {
    fun toTrack() = Track(videoId, title, artist, durationSec, thumbnailUrl)
}

data class HistoryWithTrack(
    val videoId: String,
    val playedAt: Long,
    val title: String,
    val artist: String,
    val durationSec: Long,
    val thumbnailUrl: String?,
    val source: String? = null,
) {
    fun toTrack() = Track(videoId, title, artist, durationSec, thumbnailUrl)
}

@Dao
interface LibraryDao {
    // ----- tracks -----
    @Upsert suspend fun upsertTracks(tracks: List<TrackEntity>)

    /** Keeps the existing row if one exists, so a thin entry never overwrites a richer one. */
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertTracksIfMissing(tracks: List<TrackEntity>)

    // ----- likes -----
    @Query(
        "SELECT t.* FROM likes l JOIN tracks t ON t.videoId = l.videoId " +
            "WHERE l.owner = :owner ORDER BY l.likedAt DESC",
    )
    fun likedTracks(owner: String): Flow<List<TrackEntity>>

    @Query("SELECT videoId FROM likes WHERE owner = :owner")
    fun likedIds(owner: String): Flow<List<String>>

    @Query("SELECT * FROM likes WHERE owner = :owner")
    suspend fun likes(owner: String): List<LikeEntity>

    @Upsert suspend fun upsertLikes(likes: List<LikeEntity>)

    @Query("DELETE FROM likes WHERE owner = :owner AND videoId = :videoId")
    suspend fun deleteLike(owner: String, videoId: String)

    @Query("DELETE FROM likes WHERE owner = :owner AND videoId IN (:ids)")
    suspend fun deleteLikes(owner: String, ids: List<String>)

    @Query("UPDATE likes SET synced = 1 WHERE owner = :owner AND videoId = :videoId")
    suspend fun markLikeSynced(owner: String, videoId: String)

    // ----- playlists -----
    @Query(
        "SELECT p.id, p.title, p.subtitle, p.thumbnailUrl, p.owner, p.remoteId, " +
            "(SELECT COUNT(*) FROM playlist_tracks pt WHERE pt.playlistId = p.id) AS trackCount, " +
            "(SELECT t.thumbnailUrl FROM playlist_tracks pt JOIN tracks t ON t.videoId = pt.videoId " +
            " WHERE pt.playlistId = p.id ORDER BY pt.position LIMIT 1) AS firstThumb " +
            "FROM playlists p WHERE p.owner = '' OR p.owner = :owner ORDER BY p.remoteId IS NOT NULL, p.updatedAt DESC",
    )
    fun playlists(owner: String): Flow<List<PlaylistSummary>>

    @Query("SELECT * FROM playlists WHERE owner = '' ORDER BY updatedAt DESC")
    suspend fun localPlaylists(): List<PlaylistEntity>

    @Query("SELECT * FROM playlists WHERE id = :id")
    fun playlist(id: String): Flow<PlaylistEntity?>

    @Query("SELECT * FROM playlists WHERE owner = :owner AND remoteId IS NOT NULL")
    suspend fun remotePlaylists(owner: String): List<PlaylistEntity>

    @Query(
        "SELECT t.* FROM playlist_tracks pt JOIN tracks t ON t.videoId = pt.videoId " +
            "WHERE pt.playlistId = :id ORDER BY pt.position",
    )
    fun playlistTracks(id: String): Flow<List<TrackEntity>>

    @Query("SELECT videoId FROM playlist_tracks WHERE playlistId = :id ORDER BY position")
    suspend fun playlistTrackIds(id: String): List<String>

    @Upsert suspend fun upsertPlaylist(p: PlaylistEntity)

    @Query("UPDATE playlists SET title = :title, updatedAt = :now WHERE id = :id")
    suspend fun renamePlaylist(id: String, title: String, now: Long)

    @Query("UPDATE playlists SET updatedAt = :now WHERE id = :id")
    suspend fun touchPlaylist(id: String, now: Long)

    @Query("DELETE FROM playlists WHERE id = :id") suspend fun deletePlaylistRow(id: String)
    @Query("DELETE FROM playlist_tracks WHERE playlistId = :id") suspend fun clearPlaylist(id: String)
    @Insert suspend fun insertPlaylistTracks(rows: List<PlaylistTrackEntity>)

    @Transaction
    suspend fun replacePlaylistTracks(id: String, videoIds: List<String>) {
        clearPlaylist(id)
        insertPlaylistTracks(videoIds.mapIndexed { i, v -> PlaylistTrackEntity(id, i, v) })
    }

    @Transaction
    suspend fun deletePlaylist(id: String) {
        clearPlaylist(id)
        deletePlaylistRow(id)
    }

    // ----- history -----
    @Insert suspend fun insertHistory(h: HistoryEntity)

    @Query(
        "SELECT h.videoId, MAX(h.playedAt) AS playedAt, t.title, t.artist, t.durationSec, t.thumbnailUrl " +
            "FROM history h JOIN tracks t ON t.videoId = h.videoId WHERE h.source IS NULL GROUP BY h.videoId " +
            "ORDER BY playedAt DESC LIMIT :limit",
    )
    fun recent(limit: Int): Flow<List<HistoryWithTrack>>

    @Query(
        "SELECT h.videoId, h.playedAt, t.title, t.artist, t.durationSec, t.thumbnailUrl, h.source " +
            "FROM history h JOIN tracks t ON t.videoId = h.videoId ORDER BY h.playedAt DESC LIMIT :limit",
    )
    fun history(limit: Int): Flow<List<HistoryWithTrack>>

    @Query("DELETE FROM history WHERE source IS NOT NULL") suspend fun clearImportedHistory()

    @Query("SELECT MAX(playedAt) FROM history WHERE videoId = :videoId AND source IS NULL")
    suspend fun lastPlayed(videoId: String): Long?

    @Query("DELETE FROM history") suspend fun clearHistory()

    @Query("DELETE FROM history WHERE playedAt < :before") suspend fun trimHistory(before: Long)

    // ----- downloads -----
    @Query(
        "SELECT d.videoId, d.state, d.bytes, d.totalBytes, d.error, t.title, t.artist, t.durationSec, t.thumbnailUrl " +
            "FROM downloads d JOIN tracks t ON t.videoId = d.videoId ORDER BY d.createdAt DESC",
    )
    fun downloads(): Flow<List<DownloadWithTrack>>

    @Query("SELECT * FROM downloads WHERE state IN ('QUEUED', 'DOWNLOADING') ORDER BY createdAt LIMIT 1")
    suspend fun nextDownload(): DownloadEntity?

    @Query("SELECT * FROM downloads WHERE videoId = :id") suspend fun download(id: String): DownloadEntity?

    @Upsert suspend fun upsertDownload(d: DownloadEntity)

    @Query("UPDATE downloads SET state = :state, bytes = :bytes, totalBytes = :total, error = :error WHERE videoId = :id")
    suspend fun updateDownload(id: String, state: DownloadState, bytes: Long, total: Long, error: String?)

    @Query("UPDATE downloads SET state = 'QUEUED' WHERE state = 'DOWNLOADING'")
    suspend fun requeueInterrupted()

    @Query("DELETE FROM downloads WHERE videoId = :id") suspend fun deleteDownload(id: String)

    @Query("SELECT * FROM tracks WHERE videoId = :id") suspend fun track(id: String): TrackEntity?

    @Query("SELECT COUNT(*) FROM downloads WHERE state IN ('QUEUED', 'DOWNLOADING')") suspend fun unfinishedCount(): Int

    @Query("DELETE FROM downloads WHERE state IN ('QUEUED', 'DOWNLOADING')") suspend fun cancelUnfinished()

    // ----- pending actions -----
    @Insert suspend fun insertPending(a: PendingActionEntity)
    @Query("SELECT * FROM pending_actions WHERE accountId = :accountId ORDER BY id") suspend fun pending(accountId: String): List<PendingActionEntity>
    @Query("SELECT videoId FROM pending_actions WHERE accountId = :accountId") suspend fun pendingIds(accountId: String): List<String>
    @Query("DELETE FROM pending_actions WHERE id = :id") suspend fun deletePending(id: Long)
    @Query("DELETE FROM pending_actions WHERE accountId = :accountId AND videoId = :videoId")
    suspend fun deletePendingFor(accountId: String, videoId: String)
    @Query("SELECT COUNT(*) FROM pending_actions") fun pendingCount(): Flow<Int>

    // ---------- Stats ----------
    @Insert suspend fun insertPlayEvent(e: PlayEventEntity)

    /** Fills in a song's genre on plays recorded before it was known (genre-mix tags are kept). */
    @Query("UPDATE play_events SET genre = :genre WHERE videoId = :videoId AND genre IS NULL")
    suspend fun setPlayEventGenre(videoId: String, genre: String)

    @Query(
        """SELECT t.videoId, t.title, t.artist, t.durationSec, t.thumbnailUrl,
           SUM(CASE WHEN e.skipped = 0 THEN 1 ELSE 0 END) AS plays, SUM(e.skipped) AS skips,
           SUM(e.listenedMs) AS listenedMs, MAX(e.playedAt) AS lastPlayed
           FROM play_events e JOIN tracks t ON t.videoId = e.videoId
           WHERE e.playedAt >= :since AND (:hourFrom < 0 OR e.hour BETWEEN :hourFrom AND :hourTo OR (:hourFrom > :hourTo AND (e.hour >= :hourFrom OR e.hour <= :hourTo)))
             AND (:drivingOnly = 0 OR e.driving = 1)
           GROUP BY t.videoId HAVING plays > 0 ORDER BY plays DESC, listenedMs DESC LIMIT :limit""",
    )
    suspend fun topTracks(since: Long, limit: Int, hourFrom: Int = -1, hourTo: Int = -1, drivingOnly: Boolean = false): List<TrackCount>

    @Query(
        """SELECT t.artist AS artist, SUM(CASE WHEN e.skipped = 0 THEN 1 ELSE 0 END) AS plays, SUM(e.skipped) AS skips,
           SUM(e.listenedMs) AS listenedMs, MAX(t.thumbnailUrl) AS thumbnailUrl
           FROM play_events e JOIN tracks t ON t.videoId = e.videoId
           WHERE e.playedAt >= :since AND t.artist != ''
           GROUP BY t.artist ORDER BY plays DESC, listenedMs DESC LIMIT :limit""",
    )
    suspend fun topArtists(since: Long, limit: Int): List<ArtistCount>

    @Query(
        """SELECT genre AS label, COUNT(*) AS plays FROM play_events
           WHERE playedAt >= :since AND genre IS NOT NULL AND skipped = 0 GROUP BY genre ORDER BY plays DESC LIMIT :limit""",
    )
    suspend fun topGenres(since: Long, limit: Int): List<LabelCount>

    @Query("SELECT hour, COUNT(*) AS plays, SUM(listenedMs) AS listenedMs FROM play_events WHERE playedAt >= :since GROUP BY hour")
    suspend fun byHour(since: Long): List<HourCount>

    @Query("SELECT COALESCE(SUM(listenedMs), 0) FROM play_events WHERE playedAt >= :since")
    suspend fun listenedSince(since: Long): Long

    @Query("SELECT COUNT(*) FROM play_events WHERE playedAt >= :since AND skipped = 0")
    suspend fun playsSince(since: Long): Int

    @Query("SELECT playedAt FROM play_events WHERE playedAt >= :since AND skipped = 0 ORDER BY playedAt DESC")
    suspend fun playTimes(since: Long): List<Long>

    /** Songs played a lot before [before] but not since: "you used to love". */
    @Query(
        """SELECT t.videoId, t.title, t.artist, t.durationSec, t.thumbnailUrl,
           SUM(CASE WHEN e.skipped = 0 THEN 1 ELSE 0 END) AS plays, SUM(e.skipped) AS skips,
           SUM(e.listenedMs) AS listenedMs, MAX(e.playedAt) AS lastPlayed
           FROM play_events e JOIN tracks t ON t.videoId = e.videoId
           GROUP BY t.videoId HAVING plays >= :minPlays AND lastPlayed < :before ORDER BY plays DESC LIMIT :limit""",
    )
    suspend fun forgotten(before: Long, minPlays: Int, limit: Int): List<TrackCount>

    /** Per-song skips and plays since [since], for re-ranking suggestions. */
    @Query(
        """SELECT videoId, SUM(skipped) AS skips, SUM(CASE WHEN skipped = 0 THEN 1 ELSE 0 END) AS plays
           FROM play_events WHERE playedAt >= :since GROUP BY videoId""",
    )
    suspend fun songSignals(since: Long): List<SongSignal>

    @Query("SELECT COUNT(*) FROM play_events") fun playEventCount(): Flow<Int>

    @Query("DELETE FROM play_events") suspend fun clearPlayEvents()

    @Query("DELETE FROM play_events WHERE source IS NOT NULL") suspend fun clearImportedPlays()
    @Query("SELECT COUNT(*) FROM play_events WHERE source = :source") fun importedCount(source: String): Flow<Int>
}

@Database(
    entities = [
        TrackEntity::class, LikeEntity::class, PlaylistEntity::class, PlaylistTrackEntity::class,
        HistoryEntity::class, DownloadEntity::class, PendingActionEntity::class, PlayEventEntity::class,
    ],
    version = 4,
    exportSchema = false,
)
abstract class LibraryDb : RoomDatabase() {
    abstract fun dao(): LibraryDao

    companion object {
        /** v0.9: listening stats. Must match Room's generated CREATE statements exactly. */
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `play_events` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`videoId` TEXT NOT NULL, `playedAt` INTEGER NOT NULL, `listenedMs` INTEGER NOT NULL, " +
                        "`durationMs` INTEGER NOT NULL, `skipped` INTEGER NOT NULL, `completed` INTEGER NOT NULL, " +
                        "`hour` INTEGER NOT NULL, `driving` INTEGER NOT NULL, `genre` TEXT)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_play_events_videoId` ON `play_events` (`videoId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_play_events_playedAt` ON `play_events` (`playedAt`)")
            }
        }

        /** v0.10.3: imported JioSaavn / Amazon history is tagged with its source. */
        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `play_events` ADD COLUMN `source` TEXT")
            }
        }

        /** v0.10.4: imported plays also appear in History, labelled with their service. */
        val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `history` ADD COLUMN `source` TEXT")
                // Plays imported by v0.10.3 had no History rows yet.
                db.execSQL("INSERT INTO `history` (`videoId`, `playedAt`, `source`) SELECT `videoId`, `playedAt`, `source` FROM `play_events` WHERE `source` IS NOT NULL")
            }
        }
    }
}
