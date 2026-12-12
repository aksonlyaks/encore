package dev.abhi.riff.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import dev.abhi.riff.youtube.AudioQuality
import dev.abhi.riff.youtube.YouTubeMusic
import java.io.File

/**
 * Shared audio plumbing for playback and downloads.
 *
 * Reads go: downloads (permanent, read-only here) → stream cache (512 MB LRU) → googlevideo.
 * Both caches key entries by the stable `ytm://track/<id>` URI, so a downloaded song plays
 * offline without ever resolving a stream URL.
 */
@OptIn(UnstableApi::class)
object AudioPipeline {

    const val SCHEME = "ytm"
    private const val STREAM_CACHE_BYTES = 512L * 1024 * 1024

    lateinit var streamCache: SimpleCache
        private set
    lateinit var downloadCache: SimpleCache
        private set

    @Volatile private var ready = false

    fun init(context: Context) {
        Sound.init(context)
        if (ready) return
        synchronized(this) {
            if (ready) return
            val app = context.applicationContext
            val db = StandaloneDatabaseProvider(app)
            streamCache = SimpleCache(File(app.cacheDir, "audio"), LeastRecentlyUsedCacheEvictor(STREAM_CACHE_BYTES), db)
            downloadCache = SimpleCache(File(app.filesDir, "downloads"), NoOpCacheEvictor(), db)
            ready = true
        }
    }

    fun trackUri(videoId: String): Uri = Uri.parse("$SCHEME://track/$videoId")
    fun cacheKey(videoId: String): String = trackUri(videoId).toString()

    /** Songs whose Opus stream failed to decode on this phone: resolve AAC instead. */
    val forceAac: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Fired after any stream resolves (the effects engine refreshes loudness/format). */
    @Volatile var onTrackResolved: ((String) -> Unit)? = null

    /**
     * Turns `ytm://track/<id>` into a fresh googlevideo URL on the loader thread, at the quality
     * [quality] returns at that moment. [slot] tags the resolved info ("dl" for downloads).
     */
    fun resolvingUpstream(quality: () -> AudioQuality, download: Boolean): DataSource.Factory =
        ResolvingDataSource.Factory(YouTubeStreamDataSource.Factory(YouTubeMusic.downloader.client)) { spec ->
            if (spec.uri.scheme == SCHEME) {
                val videoId = spec.uri.lastPathSegment ?: error("Bad uri ${spec.uri}")
                val q = quality()
                val source = try {
                    YouTubeMusic.resolveAudioBlocking(videoId, q, preferAac = videoId in forceAac)
                } catch (e: java.io.IOException) {
                    throw e
                } catch (e: Exception) {
                    // Extraction errors (unavailable, age-restricted, YouTube changes) as IO so the
                    // player reports them as source errors; recovery inspects the cause.
                    throw ResolveException(videoId, e)
                }
                Sound.remember(videoId, if (download) "dl" else q.name, source)
                onTrackResolved?.invoke(videoId)
                spec.withUri(Uri.parse(source.url))
            } else {
                spec
            }
        }

    /** Stream-cache entries are per quality tier, so switching tiers never mixes bytes. */
    private val streamKeyFactory = CacheKeyFactory { spec ->
        val base = spec.key ?: spec.uri.toString()
        val id = spec.uri.lastPathSegment
        "$base#${Sound.effectiveStreamQuality().name}" + if (id != null && id in forceAac) "#AAC" else ""
    }

    /** Drops every streamed (not downloaded) copy of a song, e.g. after a corrupt read. */
    fun clearStreamCache(videoId: String) {
        if (!ready) return
        val base = cacheKey(videoId)
        dev.abhi.riff.youtube.AudioQuality.entries.forEach { q ->
            runCatching { streamCache.removeResource("$base#${q.name}") }
            runCatching { streamCache.removeResource("$base#${q.name}#AAC") }
        }
    }

    /** Data source for the player: downloads first, then the stream cache, then the network. */
    fun playbackFactory(context: Context): DataSource.Factory {
        init(context)
        val streaming = CacheDataSource.Factory()
            .setCache(streamCache)
            .setCacheKeyFactory(streamKeyFactory)
            .setUpstreamDataSourceFactory(resolvingUpstream({ Sound.effectiveStreamQuality() }, download = false))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        return CacheDataSource.Factory()
            .setCache(downloadCache)
            .setUpstreamDataSourceFactory(streaming)
            .setCacheWriteDataSinkFactory(null) // read-only: only the downloader writes here
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    /** Data source the downloader writes through: network straight into the download cache. */
    fun downloadFactory(context: Context): CacheDataSource.Factory {
        init(context)
        return CacheDataSource.Factory()
            .setCache(downloadCache)
            .setUpstreamDataSourceFactory(resolvingUpstream({ Sound.config.value.downloadQuality }, download = true))
    }

    fun isFullyDownloaded(videoId: String): Boolean {
        if (!ready) return false
        val key = cacheKey(videoId)
        val length = androidx.media3.datasource.cache.ContentMetadata.getContentLength(downloadCache.getContentMetadata(key))
        return length > 0 && downloadCache.isCached(key, 0, length)
    }
}

/** A stream URL couldn't be resolved for [videoId]; [cause] is the extractor's exception. */
class ResolveException(val videoId: String, cause: Throwable) :
    java.io.IOException("Couldn't get a stream for $videoId: ${cause.message}", cause)
