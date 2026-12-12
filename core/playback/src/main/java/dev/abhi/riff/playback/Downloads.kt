package dev.abhi.riff.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.CacheWriter
import dev.abhi.riff.library.DownloadEntity
import dev.abhi.riff.library.DownloadState
import dev.abhi.riff.library.Library
import dev.abhi.riff.library.toEntity
import dev.abhi.riff.youtube.Track
import dev.abhi.riff.youtube.YouTubeMusic
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible

/**
 * Downloads songs for offline play, one at a time, into the permanent download cache.
 * Respects the "Wi-Fi only" setting and resumes queued downloads when Wi-Fi returns.
 */
@OptIn(UnstableApi::class)
object Downloads {

    private lateinit var app: Context
    private var worker: Job? = null
    @Volatile private var currentWriter: CacheWriter? = null
    @Volatile private var currentId: String? = null

    private val _waitingForWifi = MutableStateFlow(false)
    val waitingForWifi: StateFlow<Boolean> = _waitingForWifi.asStateFlow()

    /** What the background download service shows in its notification. */
    data class Status(
        val active: Boolean = false,
        val paused: Boolean = false,
        val waitingForWifi: Boolean = false,
        val videoId: String? = null,
        val title: String? = null,
        val bytes: Long = 0,
        val total: Long = 0,
        val remaining: Int = 0,
    )

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    private val _paused = MutableStateFlow(false)
    val paused: StateFlow<Boolean> = _paused.asStateFlow()

    @Volatile private var started = false

    fun init(context: Context) {
        if (started) return
        started = true
        app = context.applicationContext
        AudioPipeline.init(app)
        _paused.value = app.getSharedPreferences("downloads", Context.MODE_PRIVATE).getBoolean("paused", false)
        val cm = app.getSystemService(ConnectivityManager::class.java)
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { kick() }
            override fun onAvailable(network: Network) { kick() }
        })
        Library.scope.launch {
            Library.dao.requeueInterrupted()
            kick()
        }
        Library.scope.launch { Library.wifiOnlyDownloads.collect { kick() } }
    }

    fun download(track: Track) {
        Library.scope.launch {
            Library.dao.upsertTracks(listOf(track.toEntity()))
            val existing = Library.dao.download(track.videoId)
            if (existing?.state == DownloadState.DONE && AudioPipeline.isFullyDownloaded(track.videoId)) return@launch
            Library.dao.upsertDownload(
                DownloadEntity(track.videoId, DownloadState.QUEUED, 0, 0, null, existing?.createdAt ?: System.currentTimeMillis()),
            )
            kick()
        }
    }

    fun downloadAll(tracks: List<Track>) = tracks.forEach(::download)

    fun remove(videoId: String) {
        Library.scope.launch {
            if (currentId == videoId) currentWriter?.cancel()
            Library.dao.deleteDownload(videoId)
            runCatching { AudioPipeline.downloadCache.removeResource(AudioPipeline.cacheKey(videoId)) }
        }
    }

    fun retry(videoId: String) {
        Library.scope.launch {
            Library.dao.updateDownload(videoId, DownloadState.QUEUED, 0, 0, null)
            kick()
        }
    }

    /** Stops after the current chunk; partial data stays in the cache and resumes later. */
    fun pause() {
        setPaused(true)
        currentWriter?.cancel()
    }

    fun resume() {
        setPaused(false)
        kick()
    }

    /** Removes everything that hasn't finished yet. */
    fun cancelAll() {
        Library.scope.launch {
            Library.dao.cancelUnfinished()
            currentWriter?.cancel()
            setPaused(false)
        }
    }

    private fun setPaused(p: Boolean) {
        _paused.value = p
        app.getSharedPreferences("downloads", Context.MODE_PRIVATE).edit().putBoolean("paused", p).apply()
        publish(null)
    }

    private fun publish(idle: Boolean?) {
        Library.scope.launch {
            val remaining = Library.dao.unfinishedCount()
            val active = worker?.isActive == true && idle != true
            _status.value = _status.value.copy(
                active = active, paused = _paused.value, waitingForWifi = _waitingForWifi.value, remaining = remaining,
            ).let { if (!active) it.copy(videoId = null, title = null, bytes = 0, total = 0) else it }
        }
    }

    private fun allowedNow(): Boolean {
        if (!Library.wifiOnlyDownloads.value) return true
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    @Synchronized
    private fun kick() {
        if (!started || worker?.isActive == true) return
        if (_paused.value) { publish(true); return }
        worker = Library.scope.launch {
            var startedService = false
            while (isActive && !_paused.value) {
                val next = Library.dao.nextDownload() ?: break
                if (!allowedNow()) {
                    _waitingForWifi.value = true
                    break
                }
                _waitingForWifi.value = false
                if (!startedService) { DownloadService.start(app); startedService = true }
                runOne(next.videoId)
            }
            publish(true)
        }
        publish(null)
    }

    private suspend fun runOne(videoId: String) {
        currentId = videoId
        val title = Library.dao.track(videoId)?.title
        _status.value = _status.value.copy(
            active = true, paused = false, videoId = videoId, title = title, bytes = 0, total = 0,
            remaining = Library.dao.unfinishedCount(),
        )
        var attempt = 0
        while (true) {
            val result = runCatching { write(videoId) }
            val error = result.exceptionOrNull()
            val stillWanted = Library.dao.download(videoId) != null
            when {
                !stillWanted -> break
                _paused.value && error != null -> {
                    Library.dao.updateDownload(videoId, DownloadState.QUEUED, 0, 0, null)
                    break
                }
                error == null -> {
                    val len = androidx.media3.datasource.cache.ContentMetadata.getContentLength(
                        AudioPipeline.downloadCache.getContentMetadata(AudioPipeline.cacheKey(videoId)),
                    )
                    Library.dao.updateDownload(videoId, DownloadState.DONE, len, len, null)
                    break
                }
                is403(error) && attempt == 0 -> {
                    // Expired or revoked stream URL: resolve a fresh one and resume.
                    YouTubeMusic.invalidate(videoId)
                    attempt++
                }
                else -> {
                    Library.dao.updateDownload(videoId, DownloadState.FAILED, 0, 0, error?.message ?: error?.javaClass?.simpleName)
                    break
                }
            }
        }
        currentId = null
        currentWriter = null
    }

    private suspend fun write(videoId: String) {
        val source = AudioPipeline.downloadFactory(app).createDataSource()
        var lastReport = 0L
        val writer = CacheWriter(source, DataSpec(AudioPipeline.trackUri(videoId)), null) { requestLength, cached, _ ->
            val now = System.currentTimeMillis()
            if (now - lastReport > 700) {
                lastReport = now
                // Called on the writer's background thread, so blocking briefly is fine and keeps order.
                _status.value = _status.value.copy(bytes = cached, total = requestLength.coerceAtLeast(0))
                runBlocking {
                    Library.dao.updateDownload(videoId, DownloadState.DOWNLOADING, cached, requestLength.coerceAtLeast(0), null)
                }
            }
        }
        currentWriter = writer
        Library.dao.updateDownload(videoId, DownloadState.DOWNLOADING, 0, 0, null)
        runInterruptible { writer.cache() }
    }

    private fun is403(e: Throwable?): Boolean = generateSequence(e) { it.cause }
        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
        .any { it.responseCode == 403 }
}
