package dev.abhi.riff.playback

import android.app.PendingIntent
import kotlinx.coroutines.guava.future
import dev.abhi.riff.youtube.Browse
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionCommand
import androidx.media3.session.CommandButton
import android.os.Bundle
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.abhi.riff.library.Library
import dev.abhi.riff.youtube.YouTubeMusic
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * One service for every controller: the phone UI, the notification, Bluetooth, and (Phase 4)
 * Android Auto. Media items carry only a `ytm://track/<videoId>` URI; the real googlevideo URL is
 * resolved lazily on ExoPlayer's loader thread, so expired URLs never sit in the queue.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {

    private var session: MediaLibrarySession? = null
    private val scope = MainScope()
    private var effects: AudioEffectsController? = null
    private var fader: PlaybackFader? = null
    private var skipper: SegmentSkipper? = null
    private var recovery: PlaybackRecovery? = null
    private var bitmapLoader: RiffBitmapLoader? = null
    private var lockTrigger: LockscreenPlayer.Trigger? = null
    private var widgetJob: kotlinx.coroutines.Job? = null
    private var autoBrowser: AutoBrowser? = null
    private var queueStore: QueueStore? = null
    private var playStats: PlayStats? = null
    private var carLyrics: CarLyricsPlayer? = null
    /** Android Auto controllers currently connected (the car head unit). */
    private val carControllers = java.util.Collections.synchronizedSet(HashSet<String>())

    override fun onCreate() {
        super.onCreate()
        YouTubeMusic.init(this)

        Library.init(this)
        Downloads.init(this)
        val dataSourceFactory = AudioPipeline.playbackFactory(this)

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.addListener(AutoplayExtender(player, scope))
        player.addListener(HistoryRecorder())
        player.addListener(object : Player.Listener {
            private var report: kotlinx.coroutines.Job? = null
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                report?.cancel()
                val item = mediaItem?.takeIf { it.mediaId.isNotBlank() } ?: return
                // After 10 s of listening, add the song to the account's YouTube history (if switched on).
                report = scope.launch {
                    kotlinx.coroutines.delay(10_000)
                    if (player.currentMediaItem?.mediaId == item.mediaId && player.isPlaying) {
                        dev.abhi.riff.account.TvPersonal.reportPlay(item.mediaId, item.mediaMetadata.title?.toString().orEmpty())
                    }
                }
            }
        })
        effects = AudioEffectsController(this, player, scope).also { it.start() }
        fader = PlaybackFader(player, effects!!, scope).also { it.start() }
        SponsorBlock.init(this)
        dev.abhi.riff.youtube.ContentFilter.init(this) // Android Auto may start the service without the app
        GenreResolver.init(this)
        CarLyrics.init(this)
        dev.abhi.riff.account.TvPersonal.init(this)
        Signals.install()
        Browse.personalRadio = { id -> dev.abhi.riff.account.TvPersonal.radio(id) }
        dev.abhi.riff.youtube.LyricsRepo.init(filesDir)
        skipper = SegmentSkipper(player, scope).also { it.start() }
        recovery = PlaybackRecovery(this, player, scope).also { it.start() }
        // Resolve and buffer the next song early so transitions are gapless even when streaming.
        player.setPreloadConfiguration(ExoPlayer.PreloadConfiguration(10_000_000L))
        AudioPipeline.onTrackResolved = { id -> scope.launch { effects?.onTrackResolved(id) } }
        activePlayer = player
        widgetJob = RiffWidgets.attach(this, player, scope)
        lockTrigger = LockscreenPlayer.Trigger(this, player).also { it.start() }
        bitmapLoader = RiffBitmapLoader()
        autoBrowser = AutoBrowser(this)
        queueStore = QueueStore(this, player, scope).also { it.start() }
        playStats = PlayStats(player)
        if (packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_AUTOMOTIVE)) DriveDetector.setAutoConnected(true)
        player.addListener(object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                if (events.containsAny(
                        Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED,
                    )
                ) refreshButtons()
            }
        })
        scope.launch { runCatching { Library.likedIds.collect { refreshButtons() } } }
        scope.launch { CarLyrics.enabled.collect { refreshButtons() } }
        // The session sees a thin wrapper that can put the current lyric line on the car's screen.
        val sessionPlayer = CarLyricsPlayer(player, scope).also { carLyrics = it; it.start() }

        val sessionActivity = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(
                this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

        session = MediaLibrarySession.Builder(this, sessionPlayer, LibraryCallback())
            .apply { sessionActivity?.let(::setSessionActivity) }
            .setBitmapLoader(bitmapLoader!!)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        AudioPipeline.onTrackResolved = null
        activePlayer?.let { RiffWidgets.detach(this, it) }
        carLyrics?.stopTicking(); carLyrics = null
        widgetJob?.cancel(); widgetJob = null
        queueStore?.release(); queueStore = null
        playStats?.release(); playStats = null
        carControllers.clear()
        if (!packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_AUTOMOTIVE)) DriveDetector.setAutoConnected(false)
        lockTrigger?.release(); lockTrigger = null
        activePlayer = null
        recovery?.release(); recovery = null
        skipper?.release(); skipper = null
        fader?.release()
        fader = null
        effects?.release()
        effects = null
        scope.cancel()
        session?.run {
            player.release()
            release()
        }
        session = null
        bitmapLoader?.release(); bitmapLoader = null
        super.onDestroy()
    }

    /** Logs every song that starts (from the phone, notification, Bluetooth or Android Auto). */
    private class HistoryRecorder : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED && mediaItem == null) return
            mediaItem?.takeIf { it.mediaId.isNotBlank() }?.let {
                val t = it.toTrack()
                Library.recordPlay(t)
                Browse.rememberSeed(t)
            }
        }
    }

    // ---------- Car / Bluetooth / notification buttons ----------

    private fun buttons(): ImmutableList<CommandButton> {
        val player = session?.player ?: return ImmutableList.of()
        val id = player.currentMediaItem?.mediaId
        val liked = id != null && runCatching { Library.isLiked(id) }.getOrDefault(false)
        fun button(icon: Int, name: String, cmd: String) = CommandButton.Builder(icon)
            .setDisplayName(name).setSessionCommand(SessionCommand(cmd, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_OVERFLOW).build()
        val list = mutableListOf(
            button(if (liked) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED, if (liked) "Unlike" else "Like", CMD_LIKE),
            button(CommandButton.ICON_RADIO, "Start radio", CMD_RADIO),
            button(if (player.shuffleModeEnabled) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF, "Shuffle", CMD_SHUFFLE),
            button(
                when (player.repeatMode) {
                    Player.REPEAT_MODE_ONE -> CommandButton.ICON_REPEAT_ONE
                    Player.REPEAT_MODE_ALL -> CommandButton.ICON_REPEAT_ALL
                    else -> CommandButton.ICON_REPEAT_OFF
                },
                "Repeat", CMD_REPEAT,
            ),
        )
        // Only offered while a car is connected, so the phone notification stays unchanged.
        if (carControllers.isNotEmpty()) {
            val on = CarLyrics.enabled.value
            list += button(if (on) CommandButton.ICON_SUBTITLES else CommandButton.ICON_SUBTITLES_OFF, if (on) "Lyrics off" else "Lyrics on", CMD_LYRICS)
        }
        return ImmutableList.copyOf(list)
    }

    private fun refreshButtons() { session?.setMediaButtonPreferences(buttons()) }

    private fun startRadioFromCurrent(player: Player) {
        val current = player.currentMediaItem ?: return
        scope.launch {
            PlaybackEvents.post("Starting radio…")
            runCatching { Browse.startRadio(current.mediaId) }
                .onSuccess { radio ->
                    val fresh = radio.filterNot { it.videoId == current.mediaId }
                    val idx = player.currentMediaItemIndex
                    if (idx + 1 < player.mediaItemCount) player.removeMediaItems(idx + 1, player.mediaItemCount)
                    player.addMediaItems(fresh.map { it.toMediaItem() })
                }
                .onFailure { PlaybackEvents.post("Couldn't start radio") }
        }
    }

    private inner class LibraryCallback : MediaLibrarySession.Callback {
        private val browser get() = autoBrowser!!

        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            if (isCar(controller)) {
                carControllers += controller.packageName + "#" + controller.uid
                DriveDetector.setAutoConnected(true)
                carLyrics?.carConnected = true
                scope.launch { refreshButtons() }
            }
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon().apply {
                listOf(CMD_LIKE, CMD_SHUFFLE, CMD_REPEAT, CMD_RADIO, CMD_LYRICS).forEach { add(SessionCommand(it, Bundle.EMPTY)) }
            }.build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(commands)
                .setMediaButtonPreferences(buttons())
                .build()
        }

        override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
            if (isCar(controller)) {
                carControllers -= controller.packageName + "#" + controller.uid
                if (carControllers.isEmpty()) {
                    DriveDetector.setAutoConnected(false)
                    carLyrics?.carConnected = false
                    scope.launch { refreshButtons() }
                }
            }
        }

        private fun isCar(c: MediaSession.ControllerInfo) =
            c.packageName == "com.google.android.projection.gearhead" || c.packageName.startsWith("com.google.android.apps.automotive")

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            val player = session.player
            when (customCommand.customAction) {
                CMD_LIKE -> player.currentMediaItem?.let { item ->
                    Library.toggleLike(item.toTrack())
                    scope.launch { kotlinx.coroutines.delay(300); refreshButtons() }
                }
                CMD_SHUFFLE -> player.shuffleModeEnabled = !player.shuffleModeEnabled
                CMD_REPEAT -> player.repeatMode = when (player.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
                CMD_RADIO -> startRadioFromCurrent(player)
                CMD_LYRICS -> CarLyrics.setEnabled(!CarLyrics.enabled.value)
                else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            refreshButtons()
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> = Futures.immediateFuture(
            LibraryResult.ofItem(this.browser.root(), LibraryParams.Builder().setExtras(this.browser.rootExtras).build()),
        )

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
            val all = runCatching { this@LibraryCallback.browser.children(parentId) }.getOrDefault(emptyList())
            LibraryResult.ofItemList(ImmutableList.copyOf(all.page(page, pageSize)), params)
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = Futures.immediateFuture(
            LibraryResult.ofItem(this.browser.resolve(MediaItem.Builder().setMediaId(mediaId).build()), null),
        )

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> = scope.future {
            val results = this@LibraryCallback.browser.search(query)
            session.notifySearchResultChanged(browser, query, results.size, params)
            LibraryResult.ofVoid()
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
            this@LibraryCallback.browser.search(query)
            val items = this@LibraryCallback.browser.searchItems(query)
            LibraryResult.ofItemList(ImmutableList.copyOf(items.page(page, pageSize)), params)
        }

        /** Tapping a song in a list, a genre, a radio or a mix in the car builds the whole queue here. */
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            browser.expand(mediaItems, startIndex, startPositionMs)
        }

        /** Controllers strip local URIs, so rebuild the playable URI from the media ID. */
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(
            mediaItems.map(browser::resolve).toMutableList(),
        )

        /** The car connecting, a Bluetooth play button or the system "resume" card. */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val saved = browser.resume()
                ?: return Futures.immediateFailedFuture(UnsupportedOperationException("Nothing to resume"))
            return Futures.immediateFuture(saved)
        }
    }

    private fun <T> List<T>.page(page: Int, pageSize: Int): List<T> =
        if (pageSize <= 0 || pageSize == Int.MAX_VALUE) this else drop(page * pageSize).take(pageSize)

    companion object {
        const val SCHEME = AudioPipeline.SCHEME
        private const val CMD_LIKE = "riff.like"
        private const val CMD_SHUFFLE = "riff.shuffle"
        private const val CMD_REPEAT = "riff.repeat"
        private const val CMD_RADIO = "riff.radio"
        private const val CMD_LYRICS = "riff.lyrics"

        /** The live player while the service runs (same process as the UI and widgets). */
        @Volatile var activePlayer: Player? = null
            private set

        fun trackUri(videoId: String): Uri = AudioPipeline.trackUri(videoId)
    }
}
