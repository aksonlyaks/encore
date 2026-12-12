package dev.abhi.riff.playback

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.widget.RemoteViews
import androidx.media3.common.Player
import androidx.palette.graphics.Palette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Home screen widgets: large (art on top, iOS lock screen style) and compact (art on the left). */
abstract class RiffWidgetBase : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = RiffWidgets.pushCached(context)
}

class RiffWidgetLarge : RiffWidgetBase()
class RiffWidgetCompact : RiffWidgetBase()

/** Widget buttons. The player lives in this process, so act on it directly. */
class RiffWidgetActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val player = PlaybackService.activePlayer ?: run { RiffWidgets.openApp(context); return }
        when (intent.action) {
            RiffWidgets.ACTION_PLAY -> if (player.isPlaying) player.pause() else {
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.play()
            }
            RiffWidgets.ACTION_NEXT -> player.seekToNextMediaItem()
            RiffWidgets.ACTION_PREV -> player.seekToPrevious()
        }
    }
}

object RiffWidgets {
    const val ACTION_PLAY = "dev.abhi.riff.widget.PLAY"
    const val ACTION_NEXT = "dev.abhi.riff.widget.NEXT"
    const val ACTION_PREV = "dev.abhi.riff.widget.PREV"
    private const val PREFS = "widget"

    private data class Snapshot(
        val title: String?, val artist: String?, val artUrl: String?,
        val playing: Boolean, val positionMs: Long, val durationMs: Long, val live: Boolean,
    )

    private var artUrl: String? = null
    private var art: Bitmap? = null
    private var backdrop: Bitmap? = null

    /** Keeps widgets in step with the player while the service runs. */
    fun attach(context: Context, player: Player, scope: CoroutineScope): Job {
        val app = context.applicationContext
        val listener = object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                if (hasWidgets(app)) scope.launch { push(app, snapshot(p)) }
            }
        }
        player.addListener(listener)
        return scope.launch {
            try {
                while (isActive) {
                    if (player.isPlaying && hasWidgets(app)) push(app, snapshot(player))
                    delay(2_000)
                }
            } finally {
                player.removeListener(listener)
            }
        }
    }

    /** Called when the service stops: keep the last song shown, buttons now open the app. */
    fun detach(context: Context, player: Player) {
        if (!hasWidgets(context)) return
        val s = snapshot(player).copy(playing = false, live = false)
        render(context.applicationContext, s)
    }

    private fun snapshot(p: Player): Snapshot {
        val md = p.currentMediaItem?.mediaMetadata
        return Snapshot(
            title = md?.title?.toString(), artist = md?.artist?.toString(), artUrl = md?.artworkUri?.toString(),
            playing = p.isPlaying, positionMs = p.currentPosition.coerceAtLeast(0),
            durationMs = p.duration.takeIf { it > 0 } ?: 0, live = true,
        )
    }

    private suspend fun push(context: Context, s: Snapshot) {
        if (s.artUrl != artUrl) {
            artUrl = s.artUrl
            val loaded = withContext(Dispatchers.IO) { ArtworkBitmaps.load(s.artUrl, 640) }
            setArt(context, loaded, persist = true)
        }
        render(context, s)
    }

    private fun setArt(context: Context, bmp: Bitmap?, persist: Boolean) {
        if (bmp == null) { art = null; backdrop = null; return }
        val small = ArtworkBitmaps.scaled(bmp, 320)
        val tint = Palette.from(small).generate().let { it.getVibrantColor(it.getDominantColor(0xFF2A2232.toInt())) }
        art = ArtworkBitmaps.rounded(small, 22f)
        backdrop = ArtworkBitmaps.backdrop(small, tint)
        if (persist) runCatching {
            ArtworkBitmaps.cacheFile(context).outputStream().use { small.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun render(context: Context, s: Snapshot) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("title", s.title).putString("artist", s.artist).putString("art", s.artUrl).apply()
        val manager = AppWidgetManager.getInstance(context)
        listOf(
            RiffWidgetLarge::class.java to R.layout.riff_widget_large,
            RiffWidgetCompact::class.java to R.layout.riff_widget_compact,
        ).forEach { (cls, layout) ->
            val ids = manager.getAppWidgetIds(ComponentName(context, cls))
            if (ids.isNotEmpty()) runCatching { manager.updateAppWidget(ids, views(context, layout, s)) }
        }
    }

    /** After a reboot or when a widget is first added (service not running). */
    fun pushCached(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (art == null) {
            val file = ArtworkBitmaps.cacheFile(context)
            if (file.exists()) setArt(context, BitmapFactory.decodeFile(file.path), persist = false)
        }
        val player = PlaybackService.activePlayer
        val s = if (player != null) snapshot(player) else Snapshot(
            prefs.getString("title", null), prefs.getString("artist", null), prefs.getString("art", null),
            playing = false, positionMs = 0, durationMs = 0, live = false,
        )
        render(context, s)
    }

    private fun views(context: Context, layout: Int, s: Snapshot) = RemoteViews(context.packageName, layout).apply {
        setTextViewText(R.id.w_title, s.title ?: "Encore")
        setTextViewText(R.id.w_artist, s.artist ?: "Tap to play music")
        art?.let { setImageViewBitmap(R.id.w_art, it) } ?: setImageViewResource(R.id.w_art, R.drawable.riff_w_note)
        backdrop?.let { setImageViewBitmap(R.id.w_backdrop, it) } ?: setImageViewBitmap(R.id.w_backdrop, blank())
        val progress = if (s.durationMs > 0) (s.positionMs * 1000 / s.durationMs).toInt() else 0
        setProgressBar(R.id.w_progress, 1000, progress, false)
        if (layout == R.layout.riff_widget_large) {
            setTextViewText(R.id.w_elapsed, if (s.durationMs > 0) fmt(s.positionMs) else "")
            setTextViewText(R.id.w_remaining, if (s.durationMs > 0) "-" + fmt(s.durationMs - s.positionMs) else "")
        }
        setImageViewResource(R.id.w_play, if (s.playing) R.drawable.riff_w_pause else R.drawable.riff_w_play)
        setContentDescription(R.id.w_play, if (s.playing) "Pause" else "Play")
        val open = launchIntent(context)
        setOnClickPendingIntent(R.id.w_root, open)
        if (s.live) {
            setOnClickPendingIntent(R.id.w_play, action(context, ACTION_PLAY, 1))
            setOnClickPendingIntent(R.id.w_next, action(context, ACTION_NEXT, 2))
            setOnClickPendingIntent(R.id.w_prev, action(context, ACTION_PREV, 3))
        } else {
            listOf(R.id.w_play, R.id.w_next, R.id.w_prev).forEach { setOnClickPendingIntent(it, open) }
        }
    }

    private var blankBitmap: Bitmap? = null
    private fun blank() = blankBitmap ?: Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        .also { it.eraseColor(Color.TRANSPARENT); blankBitmap = it }

    private fun fmt(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }

    private fun action(context: Context, action: String, code: Int): PendingIntent = PendingIntent.getBroadcast(
        context, code, Intent(action).setClass(context, RiffWidgetActionReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun launchIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 10,
        (context.packageManager.getLaunchIntentForPackage(context.packageName) ?: Intent())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("open_player", true),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun openApp(context: Context) = runCatching { launchIntent(context).send() }

    private fun hasWidgets(context: Context): Boolean {
        val m = AppWidgetManager.getInstance(context)
        return m.getAppWidgetIds(ComponentName(context, RiffWidgetLarge::class.java)).isNotEmpty() ||
            m.getAppWidgetIds(ComponentName(context, RiffWidgetCompact::class.java)).isNotEmpty()
    }
}
