package dev.abhi.riff.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.provider.Settings
import androidx.media3.common.Player
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Optional full-screen player over the lock screen. When the screen turns off while music plays,
 * Riff opens its lock screen activity so it's what you see when you wake the phone. Android only lets
 * a background app open an activity if it may "display over other apps", so that permission is needed.
 */
object LockscreenPlayer {
    private const val PREFS = "ui"
    private const val KEY = "lockscreen_player"
    private const val ACTIVITY = "dev.abhi.riff.LockscreenActivity"

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    private var loaded = false

    fun init(context: Context) {
        if (loaded) return
        loaded = true
        _enabled.value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)
    }

    fun setEnabled(context: Context, on: Boolean) {
        _enabled.value = on
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
    }

    fun canShow(context: Context) = Settings.canDrawOverlays(context)

    /** Registered by the playback service for as long as it runs. */
    class Trigger(private val context: Context, private val player: Player) : BroadcastReceiver() {
        fun start() {
            init(context)
            val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
            if (android.os.Build.VERSION.SDK_INT >= 33) context.registerReceiver(this, filter, Context.RECEIVER_NOT_EXPORTED)
            else context.registerReceiver(this, filter)
        }

        fun release() = runCatching { context.unregisterReceiver(this) }

        override fun onReceive(ctx: Context, intent: Intent) {
            if (!_enabled.value || !player.isPlaying || !canShow(ctx)) return
            val launch = Intent().setClassName(ctx.packageName, ACTIVITY)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            runCatching { ctx.startActivity(launch) }
        }
    }
}
