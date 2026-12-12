package dev.abhi.riff.youtube

import android.content.Context
import android.util.Log
import com.grack.nanojson.JsonObject
import dev.abhi.riff.youtube.potoken.PoTokenDebug
import dev.abhi.riff.youtube.potoken.PoTokenProviderImpl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamExtractor
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.concurrent.ConcurrentHashMap

/**
 * The single seam between Riff and NewPipeExtractor. Everything YouTube-specific lives behind
 * this object, so the extractor can be swapped later (yt-dlp, MediaServiceCore) without touching
 * the UI or the player.
 */
object YouTubeMusic {
    private const val TAG = "YouTubeMusic"
    private const val URL_TTL_MS = 4 * 60 * 60 * 1000L // refresh well before the ~6h expiry

    private val service get() = ServiceList.YouTube
    private val urlCache = ConcurrentHashMap<String, AudioSource>()
    private val trackCache = ConcurrentHashMap<String, Track>()
    @Volatile private var initialised = false

    lateinit var downloader: RiffDownloader
        private set

    fun init(context: Context, countryCode: String = "IN") {
        if (initialised) return
        PoTokenDebug.appContext = context.applicationContext
        downloader = RiffDownloader()
        NewPipe.init(downloader, Localization("en", countryCode), ContentCountry(countryCode))
        YoutubeStreamExtractor.setPoTokenProvider(PoTokenProviderImpl)
        initialised = true
    }

    /**
     * Searches YouTube Music songs. YouTube sometimes returns an empty "songs" shelf for
     * anonymous traffic, so this falls back to a regular YouTube search restricted to videos.
     */
    suspend fun searchSongs(query: String): List<Track> = withContext(Dispatchers.IO) {
        val music = runCatching { search(query, YoutubeSearchQueryHandlerFactory.MUSIC_SONGS) }
            .onFailure { Log.w(TAG, "YT Music search failed", it) }
            .getOrDefault(emptyList())
        music.ifEmpty { search(query, YoutubeSearchQueryHandlerFactory.VIDEOS) }
            .also { list -> list.forEach { trackCache[it.videoId] = it } }
    }

    private fun search(query: String, filter: String): List<Track> {
        val extractor = service.getSearchExtractor(query, listOf(filter), "")
        extractor.fetchPage()
        return extractor.initialPage.items
            .filterIsInstance<StreamInfoItem>()
            .mapNotNull { it.toTrack() }
    }

    fun cachedTrack(videoId: String): Track? = trackCache[videoId]

    /**
     * Another upload of the same song (for when [original] is unavailable): searches title +
     * artist and accepts a different video whose length is within 5 seconds.
     */
    suspend fun findAlternate(original: Track, exclude: Set<String>): Track? {
        val results = searchSongs("${original.title} ${original.artist}".trim())
        val titleWords = original.title.lowercase().split(Regex("\\W+")).filter { it.length > 2 }.toSet()
        return results.asSequence()
            .filter { it.videoId != original.videoId && it.videoId !in exclude }
            .filter { original.durationSec <= 0 || it.durationSec <= 0 || kotlin.math.abs(it.durationSec - original.durationSec) <= 5 }
            .filter { cand ->
                titleWords.isEmpty() || titleWords.count { it in cand.title.lowercase() } >= (titleWords.size + 1) / 2
            }
            .firstOrNull()
    }

    /** Called (on the resolving thread) whenever a fresh stream URL is resolved. */
    @Volatile var onResolved: ((videoId: String, source: AudioSource) -> Unit)? = null

    /**
     * Resolves an audio-only progressive stream for [videoId] at [quality]. Blocking: call from
     * a background thread (ExoPlayer's loader thread does this via ResolvingDataSource).
     */
    fun resolveAudioBlocking(
        videoId: String,
        quality: AudioQuality = AudioQuality.HIGH,
        preferAac: Boolean = false,
    ): AudioSource {
        val key = "$videoId/$quality" + if (preferAac) "/aac" else ""
        urlCache[key]?.let { cached ->
            if (System.currentTimeMillis() - cached.resolvedAtMs < URL_TTL_MS) return cached
        }
        val extractor = service.getStreamExtractor("https://www.youtube.com/watch?v=$videoId")
        extractor.fetchPage()
        val info = StreamInfo.getInfo(extractor)
        val streams = if (preferAac) {
            info.audioStreams.filterNot { it.isOpus() }.ifEmpty { info.audioStreams }
        } else info.audioStreams
        val picked = pickAudio(streams, quality)
            ?: error("No progressive audio stream for $videoId")
        val source = AudioSource(
            url = picked.content,
            mimeType = picked.format?.mimeType,
            bitrateKbps = picked.kbps(),
            contentLength = picked.itagItem?.contentLength ?: -1L,
            resolvedAtMs = System.currentTimeMillis(),
            loudnessDb = (extractor as? YoutubeStreamExtractor)?.let(::loudnessOf),
            quality = quality,
        )
        urlCache[key] = source
        trackCache.putIfAbsent(
            videoId,
            Track(
                videoId = videoId,
                title = info.name,
                artist = info.uploaderName.orEmpty().removeSuffix(" - Topic"),
                durationSec = info.duration,
                thumbnailUrl = info.thumbnails.maxByOrNull { it.height }?.url,
            ),
        )
        runCatching { onResolved?.invoke(videoId, source) }
        return source
    }

    fun invalidate(videoId: String) {
        AudioQuality.entries.forEach { urlCache.remove("$videoId/$it"); urlCache.remove("$videoId/$it/aac") }
    }

    private fun AudioStream.kbps(): Int = when {
        averageBitrate > 0 -> averageBitrate
        bitrate > 0 -> bitrate / 1000
        else -> 0
    }

    private fun AudioStream.isOpus() = format?.name?.contains("OPUS") == true || format?.name?.contains("WEBMA") == true

    /** Only direct progressive URLs of the original audio track; picks by quality tier. */
    private fun pickAudio(streams: List<AudioStream>, quality: AudioQuality): AudioStream? {
        val candidates = streams
            .filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.isUrl }
            .filter { it.audioTrackType.let { t -> t == null || t.name == "ORIGINAL" } }
        if (candidates.isEmpty()) return null
        val best = compareBy<AudioStream> { it.kbps() }.thenBy { if (it.isOpus()) 1 else 0 }
        return when (quality) {
            AudioQuality.HIGH -> candidates.maxWithOrNull(best)
            AudioQuality.NORMAL -> candidates.filter { it.kbps() in 1..135 }.maxWithOrNull(best)
                ?: candidates.minByOrNull { it.kbps().takeIf { k -> k > 0 } ?: Int.MAX_VALUE }
            AudioQuality.LOW -> candidates.minWithOrNull(
                compareBy<AudioStream> { it.kbps().takeIf { k -> k > 0 } ?: Int.MAX_VALUE }
                    .thenByDescending { if (it.isOpus()) 1 else 0 },
            )
        }
    }

    /**
     * YouTube reports per-video loudness (`playerConfig.audioConfig.loudnessDb`, or per format).
     * NewPipeExtractor doesn't expose it, so read the player response it already fetched.
     */
    private fun loudnessOf(extractor: YoutubeStreamExtractor): Double? = runCatching {
        val field = YoutubeStreamExtractor::class.java.getDeclaredField("playerResponse")
        field.isAccessible = true
        val response = field.get(extractor) as? JsonObject ?: return null
        val audioConfig = response.getObject("playerConfig").getObject("audioConfig")
        when {
            audioConfig.has("loudnessDb") -> audioConfig.getDouble("loudnessDb")
            else -> response.getObject("streamingData").getArray("adaptiveFormats")
                .filterIsInstance<JsonObject>()
                .firstOrNull { it.getString("mimeType", "").startsWith("audio") && it.has("loudnessDb") }
                ?.getDouble("loudnessDb")
        }
    }.onFailure { Log.d(TAG, "No loudness data", it) }.getOrNull()

    private fun StreamInfoItem.toTrack(): Track? {
        val id = runCatching { service.streamLHFactory.getId(url) }.getOrNull() ?: return null
        return Track(
            videoId = id,
            title = name,
            artist = uploaderName.orEmpty().removeSuffix(" - Topic"),
            durationSec = duration,
            thumbnailUrl = thumbnails.maxByOrNull { it.height }?.url,
        )
    }
}
