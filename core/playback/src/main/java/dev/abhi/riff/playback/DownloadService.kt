package dev.abhi.riff.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Keeps downloads running while Riff is in the background. The work itself happens in [Downloads];
 * this service only holds the process in the foreground and shows progress with Pause / Cancel.
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        channel(this)
        goForeground(build(Downloads.status.value))
        scope.launch {
            Downloads.status.collectLatest { st ->
                if (!st.active && !st.paused) {
                    // Give the worker a moment to pick up the next song before deciding we're idle.
                    delay(1500)
                    if (!Downloads.status.value.active) { finish(); return@collectLatest }
                }
                if (st.paused && !st.active) {
                    // Leave a non-ongoing "paused" notification and drop the foreground state.
                    stopForeground(STOP_FOREGROUND_DETACH)
                    manager().notify(NOTIF_ID, build(st))
                    stopSelf()
                    return@collectLatest
                }
                manager().notify(NOTIF_ID, build(st))
                delay(800) // throttle notification updates
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> Downloads.pause()
            ACTION_RESUME -> Downloads.resume()
            ACTION_CANCEL -> Downloads.cancelAll()
        }
        return START_NOT_STICKY
    }

    /** Android 15 caps dataSync services at 6 hours a day; the worker keeps going while the app lives. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        finish()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun finish() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        manager().cancel(NOTIF_ID)
        stopSelf()
    }

    private fun goForeground(n: Notification) {
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(NOTIF_ID, n)
        }.onFailure { Log.w(TAG, "Couldn't go foreground", it); stopSelf() }
    }

    private fun manager() = getSystemService(NotificationManager::class.java)

    private fun build(st: Downloads.Status): Notification {
        val open = packageManager.getLaunchIntentForPackage(packageName)
            ?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        val left = if (st.remaining > 1) " · ${st.remaining - 1} more" else ""
        when {
            st.paused -> b.setContentTitle("Downloads paused")
                .setContentText(if (st.remaining > 0) "${st.remaining} song(s) waiting" else "Nothing waiting")
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setOngoing(false)
                .addAction(0, "Resume", action(ACTION_RESUME))
                .addAction(0, "Cancel all", action(ACTION_CANCEL))
            else -> {
                b.setContentTitle(st.title ?: "Downloading")
                    .setContentText(progressText(st) + left)
                    .setOngoing(true)
                    .addAction(0, "Pause", action(ACTION_PAUSE))
                    .addAction(0, "Cancel all", action(ACTION_CANCEL))
                if (st.total > 0) b.setProgress(1000, (st.bytes * 1000 / st.total).toInt(), false)
                else b.setProgress(0, 0, true)
            }
        }
        return b.build()
    }

    private fun progressText(st: Downloads.Status): String =
        if (st.total > 0) "${mb(st.bytes)} of ${mb(st.total)} MB" else "Starting…"

    private fun mb(b: Long) = String.format(java.util.Locale.US, "%.1f", b / 1_048_576.0)

    private fun action(a: String) = PendingIntent.getService(
        this, a.hashCode(), Intent(this, DownloadService::class.java).setAction(a),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        private const val TAG = "RiffDownloads"
        private const val CHANNEL = "downloads"
        private const val NOTIF_ID = 4201
        const val ACTION_PAUSE = "riff.dl.pause"
        const val ACTION_RESUME = "riff.dl.resume"
        const val ACTION_CANCEL = "riff.dl.cancel"

        private fun channel(ctx: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Progress of songs saving for offline play"
                    setShowBadge(false)
                },
            )
        }

        /**
         * Android blocks starting foreground services from the background (for example when Wi-Fi
         * returns while Riff is closed). Then the download still runs while the process lives.
         */
        fun start(ctx: Context) {
            runCatching { ctx.startForegroundService(Intent(ctx, DownloadService::class.java)) }
                .onFailure { Log.i(TAG, "Foreground start not allowed now; downloading in-process", it) }
        }
    }
}
