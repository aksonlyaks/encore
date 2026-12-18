package dev.abhi.riff.account

import android.content.Context
import dev.abhi.riff.youtube.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * "Use my YouTube account for recommendations" (off by default, signed-in only):
 *  - plays are reported to the account's YouTube history, the same way the official apps do
 *    (the player response's `videostatsPlaybackUrl`), so YouTube's own suggestions learn from Encore;
 *  - radio asks the signed-in TV client for the account's personal "Up next" mix.
 * Both fail quietly; [lastReport] shows what happened for Settings.
 */
object TvPersonal {
    private const val PLAYER = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
    private const val NEXT = "https://www.youtube.com/youtubei/v1/next?prettyPrint=false"

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    private val _lastReport = MutableStateFlow<String?>(null)
    val lastReport: StateFlow<String?> = _lastReport.asStateFlow()
    private var prefs: android.content.SharedPreferences? = null

    fun init(context: Context) {
        if (prefs != null) return
        prefs = context.getSharedPreferences("youtube_personal", Context.MODE_PRIVATE)
            .also { _enabled.value = it.getBoolean("enabled", false) }
    }

    fun setEnabled(on: Boolean) {
        _enabled.value = on
        prefs?.edit()?.putBoolean("enabled", on)?.apply()
    }

    private suspend fun auth(): String? =
        if (!_enabled.value) null else runCatching { Accounts.authorizationHeader() }.getOrNull()

    /** Adds [videoId] to the account's watch history. */
    suspend fun reportPlay(videoId: String, title: String) = withContext(Dispatchers.IO) {
        val auth = auth() ?: return@withContext
        val result = runCatching {
            val player = TvLibrary.post(PLAYER, TvAuthClient.tvContext().put("videoId", videoId), auth)
            val base = player.optJSONObject("playbackTracking")?.optJSONObject("videostatsPlaybackUrl")
                ?.optString("baseUrl")?.ifBlank { null }
                ?: error("no tracking URL (${player.optJSONObject("playabilityStatus")?.optString("status")})")
            val url = base + "&ver=2&cpn=" + cpn() + "&c=" + TvAuthClient.TV_CLIENT_NAME + "&cver=" + TvAuthClient.TV_CLIENT_VERSION
            val req = Request.Builder().url(url)
                .apply { (TvAuthClient.tvHeaders() + ("Authorization" to auth)).forEach { (k, v) -> header(k, v) } }
                .build()
            Accounts.http.newCall(req).execute().use { r -> if (!r.isSuccessful) error("HTTP ${r.code}") }
        }
        val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
        _lastReport.value = result.fold(
            onSuccess = { "Last sent at $time: $title" },
            onFailure = { "Last attempt at $time failed: ${it.message}" },
        )
    }

    /** The account's personal radio for [videoId], or null when unavailable. */
    suspend fun radio(videoId: String): List<Track>? = withContext(Dispatchers.IO) {
        val auth = auth() ?: return@withContext null
        val body = TvAuthClient.tvContext().put("videoId", videoId).put("playlistId", "RDAMVM$videoId")
        val json = runCatching { TvLibrary.post(NEXT, body, auth) }.getOrNull() ?: return@withContext null
        // Only songs that belong to the radio playlist — the rest of the page is unrelated "pivot" shelves.
        val ids = LinkedHashSet<String>()
        TvLibrary.walk(json) { o ->
            for (key in listOf("tileRenderer", "playlistPanelVideoRenderer")) {
                val r = o.optJSONObject(key) ?: continue
                val endpoint = r.optJSONObject("onSelectCommand")?.optJSONObject("watchEndpoint")
                    ?: r.optJSONObject("navigationEndpoint")?.optJSONObject("watchEndpoint")
                val list = endpoint?.optString("playlistId").orEmpty()
                val id = endpoint?.optString("videoId").orEmpty().ifBlank { r.optString("videoId") }
                if (list.startsWith("RD") && id.isNotBlank()) ids += id
            }
        }
        if (ids.size < 10) return@withContext null
        val byId = TvLibrary.collectTracks(json).associateBy { it.videoId }
        ids.mapNotNull { byId[it] }.takeIf { it.size >= 10 }
    }

    private fun cpn(): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        val rnd = java.security.SecureRandom()
        return (1..16).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
    }
}
