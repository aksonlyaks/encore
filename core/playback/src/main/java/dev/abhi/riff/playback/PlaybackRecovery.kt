package dev.abhi.riff.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import dev.abhi.riff.youtube.YouTubeMusic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Turns playback errors into recoveries instead of a silent stop:
 *
 * 1. Offline → wait for the network, then resume at the same position.
 * 2. Decoder failure → re-resolve the song as AAC instead of Opus.
 * 3. Expired URL / network hiccup / corrupt cache → fresh URL, clear cached bytes, retry (×2, backoff).
 * 4. Unavailable / blocked / repeated failure → play another upload of the same song.
 * 5. Nothing works → say so and skip to the next song.
 *
 * Also watches for stalls: buffering for 20 s with a working network counts as a failure.
 */
@OptIn(UnstableApi::class)
class PlaybackRecovery(
    private val context: Context,
    private val player: ExoPlayer,
    private val scope: CoroutineScope,
) : Player.Listener {

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val attempts = mutableMapOf<String, Int>()
    private val alternateTried = mutableSetOf<String>()
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var recoveryJob: Job? = null
    private var stallJob: Job? = null

    fun start() = player.addListener(this)

    fun release() {
        player.removeListener(this)
        recoveryJob?.cancel(); stallJob?.cancel()
        unregisterNetwork()
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        attempts.clear()
    }

    override fun onPlaybackStateChanged(state: Int) {
        stallJob?.cancel()
        if (state == Player.STATE_BUFFERING && player.playWhenReady) {
            stallJob = scope.launch {
                delay(STALL_MS)
                if (player.playbackState == Player.STATE_BUFFERING && player.playWhenReady && isOnline()) {
                    Log.w(TAG, "Stalled buffering; reloading")
                    val id = player.currentMediaItem?.mediaId ?: return@launch
                    YouTubeMusic.invalidate(id)
                    retryHere("Connection stalled, reloading…")
                }
            }
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        val item = player.currentMediaItem ?: return
        val id = item.mediaId
        val n = attempts.getOrDefault(id, 0)
        attempts[id] = n + 1
        val kind = classify(error)
        Log.w(TAG, "Playback error for $id (attempt ${n + 1}, $kind)", error)

        recoveryJob?.cancel()
        recoveryJob = scope.launch {
            when {
                kind == Kind.OFFLINE || (kind == Kind.NETWORK && !isOnline()) -> {
                    attempts[id] = n // waiting isn't a failed attempt
                    waitForNetwork()
                }
                kind == Kind.DECODER && id !in AudioPipeline.forceAac -> {
                    AudioPipeline.forceAac += id
                    YouTubeMusic.invalidate(id)
                    retryHere(null)
                }
                kind == Kind.UNAVAILABLE -> tryAlternateOrSkip(item, "This upload isn't playable")
                n < MAX_RETRIES -> {
                    YouTubeMusic.invalidate(id)
                    if (kind == Kind.CORRUPT || n >= 1) AudioPipeline.clearStreamCache(id)
                    delay(1000L * (n + 1))
                    retryHere(if (n == 0) null else "Retrying…")
                }
                else -> tryAlternateOrSkip(item, "Couldn't play this upload")
            }
        }
    }

    /** Re-prepares the current item; ExoPlayer keeps the position. */
    private fun retryHere(message: String?) {
        message?.let(PlaybackEvents::post)
        player.prepare()
        player.play()
    }

    private suspend fun tryAlternateOrSkip(item: MediaItem, reason: String) {
        val original = item.toTrack()
        if (original.videoId !in alternateTried && original.title.isNotBlank()) {
            alternateTried += original.videoId
            val alternate = runCatching { YouTubeMusic.findAlternate(original, alternateTried) }
                .onFailure { Log.w(TAG, "Alternate search failed", it) }.getOrNull()
            if (alternate != null && player.currentMediaItem?.mediaId == original.videoId) {
                alternateTried += alternate.videoId
                PlaybackEvents.post("$reason, playing another version")
                val index = player.currentMediaItemIndex
                player.replaceMediaItem(index, alternate.toMediaItem())
                player.prepare()
                player.play()
                return
            }
        }
        skip(original.title)
    }

    private fun skip(title: String) {
        PlaybackEvents.post("Couldn't play “$title”, skipping")
        if (player.hasNextMediaItem()) {
            player.seekToNextMediaItem()
            player.prepare()
            player.play()
        } else {
            player.stop()
        }
    }

    // ---- network ----

    private fun isOnline(): Boolean {
        val cm = connectivity ?: return true
        val caps = runCatching { cm.getNetworkCapabilities(cm.activeNetwork) }.getOrNull() ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun waitForNetwork() {
        if (isOnline()) { retryHere(null); return }
        PlaybackEvents.post("No internet. Will resume when you're back online")
        if (networkCallback != null) return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scope.launch {
                    delay(1500) // let the network settle
                    unregisterNetwork()
                    if (player.playerError != null || player.playbackState == Player.STATE_IDLE) {
                        PlaybackEvents.post("Back online, resuming")
                        retryHere(null)
                    }
                }
            }
        }
        networkCallback = cb
        runCatching { connectivity?.registerDefaultNetworkCallback(cb) }
    }

    private fun unregisterNetwork() {
        networkCallback?.let { cb -> runCatching { connectivity?.unregisterNetworkCallback(cb) } }
        networkCallback = null
    }

    // ---- classification ----

    private enum class Kind { OFFLINE, NETWORK, DECODER, CORRUPT, UNAVAILABLE, OTHER }

    private fun classify(error: PlaybackException): Kind {
        val chain = generateSequence<Throwable>(error) { it.cause }.toList()
        val names = chain.map { it.javaClass.simpleName }
        val http = chain.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
        return when {
            names.any { it in UNAVAILABLE_EXCEPTIONS } -> Kind.UNAVAILABLE
            chain.any { it is ResolveException && it.cause?.message?.contains("No progressive audio") == true } -> Kind.UNAVAILABLE
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED && !isOnline() -> Kind.OFFLINE
            error.errorCode in 4000..4999 -> Kind.DECODER
            error.errorCode in 3000..3999 -> Kind.CORRUPT
            http != null || error.errorCode in 2000..2999 -> Kind.NETWORK
            else -> Kind.OTHER
        }
    }

    private companion object {
        const val TAG = "PlaybackRecovery"
        const val MAX_RETRIES = 2
        const val STALL_MS = 20_000L
        val UNAVAILABLE_EXCEPTIONS = setOf(
            "ContentNotAvailableException", "AgeRestrictedContentException", "GeographicRestrictionException",
            "PaidContentException", "PrivateContentException", "YoutubeMusicPremiumContentException",
            "UnsupportedContentInCountryException", "AccountTerminatedException", "ContentNotSupportedException",
        )
    }
}
