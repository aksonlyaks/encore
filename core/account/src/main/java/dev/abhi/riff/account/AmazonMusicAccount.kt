package dev.abhi.riff.account

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Experimental: the user's Amazon Music web session (music.amazon.in), signed in inside a WebView.
 * Only the cookie is kept (encrypted) and sent only to Amazon Music. [test] reports shapes, never values.
 */
object AmazonMusicAccount {
    const val HOME = "https://music.amazon.in/"
    private const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"

    private var store: SecureStore? = null
    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected

    fun init(context: Context) {
        if (store != null) return
        store = SecureStore(context.applicationContext, "amazon_music")
        _connected.value = !store?.read().isNullOrBlank()
    }

    fun cookie(): String? = store?.read()?.takeIf { it.isNotBlank() }
    fun save(cookie: String) { store?.write(cookie); _connected.value = true }
    fun disconnect() { store?.write(null); _connected.value = false }

    suspend fun test(): List<JioSaavnAccount.Probe> = withContext(Dispatchers.IO) {
        val out = mutableListOf<JioSaavnAccount.Probe>()
        val c = cookie()
        out += JioSaavnAccount.Probe("Session", if (c == null) "not connected" else "cookies: ${JioSaavnAccount.cookieNames(c).joinToString()}", c != null)
        // config.json is what the web player boots from; signed in it should carry a customer id and access token.
        runCatching {
            val (code, body) = get(HOME + "config.json")
            val cfg = JSONObject(body)
            val flags = listOf("customerId", "accessToken", "csrf", "deviceId", "sessionId", "isRecognizedCustomer").joinToString { k ->
                val v = cfg.opt(k)
                "$k=" + when {
                    v == null || v == JSONObject.NULL -> "absent"
                    v is JSONObject -> "{${v.keys().asSequence().joinToString("/")}}"
                    v.toString().isBlank() -> "empty"
                    else -> "set(${v.toString().length})"
                }
            }
            out += JioSaavnAccount.Probe("config.json", "HTTP $code · $flags · ${cfg.length()} keys · region=${cfg.optString("siteRegion")}",
                cfg.optString("customerId").isNotBlank())
            out += JioSaavnAccount.Probe("config keys", cfg.keys().asSequence().filter { !it.startsWith("is") }.joinToString(), true)
        }.onFailure { out += JioSaavnAccount.Probe("config.json", "failed: ${it.javaClass.simpleName}", false) }
        for (path in listOf("my/playlists", "my/library", "my/songs")) {
            runCatching {
                val (code, body) = get(HOME + path)
                out += JioSaavnAccount.Probe(path, "HTTP $code · ${body.length} chars", code in 200..299)
            }.onFailure { out += JioSaavnAccount.Probe(path, "failed: ${it.javaClass.simpleName}", false) }
        }
        out
    }

    private fun get(url: String): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Accept-Language", "en-IN,en;q=0.9")
        cookie()?.let { c.setRequestProperty("Cookie", it) }
        return try {
            val code = c.responseCode
            code to ((if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: "")
        } finally { c.disconnect() }
    }
}
