package dev.abhi.riff.account

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Beta: the user's JioSaavn web session. The user signs in on jiosaavn.com inside a WebView;
 * only the resulting cookie is kept, encrypted with [SecureStore], and only ever sent to jiosaavn.com.
 * [test] reports what signed-in requests return (counts and JSON key names only, never values).
 */
object JioSaavnAccount {
    const val HOME = "https://www.jiosaavn.com/"
    private const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"

    private var store: SecureStore? = null
    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected

    data class Probe(val label: String, val summary: String, val ok: Boolean)

    fun init(context: Context) {
        if (store != null) return
        store = SecureStore(context.applicationContext, "jiosaavn")
        _connected.value = !store?.read().isNullOrBlank()
    }

    fun cookie(): String? = store?.read()?.takeIf { it.isNotBlank() }

    fun save(cookie: String) {
        store?.write(cookie)
        _connected.value = true
    }

    fun disconnect() {
        store?.write(null)
        _connected.value = false
    }

    /** Cookie names only (no values), to see which ones a signed-in session has. */
    fun cookieNames(cookie: String? = cookie()): List<String> =
        cookie.orEmpty().split(';').map { it.substringBefore('=').trim() }.filter { it.isNotEmpty() }

    suspend fun test(mixLink: String?): List<Probe> = withContext(Dispatchers.IO) {
        val out = mutableListOf<Probe>()
        val c = cookie()
        out += Probe("Session", if (c == null) "not connected" else "cookies: ${cookieNames(c).joinToString()}", c != null)
        val token = mixLink?.let { Regex("https?://\\S+").find(it)?.value }?.let { URL(it).path.trim('/').split('/').last() }
        if (token != null) {
            val type = if ("/mix/" in mixLink) "mix" else if ("/album/" in mixLink) "album" else "playlist"
            out += probe("Link ($type)", "webapi.get", "token=${enc(token)}&type=$type&p=1&n=50&includeMetaTags=0")
        }
        for (call in listOf("user.getProfile", "library.getDetails", "user.getPlaylists", "user.getLibrary", "webapi.getLaunchData")) {
            out += probe(call, call, "")
        }
        out
    }

    private fun probe(label: String, call: String, params: String): Probe = runCatching {
        val url = "https://www.jiosaavn.com/api.php?__call=$call" + (if (params.isBlank()) "" else "&$params") +
            "&ctx=web6dot0&api_version=4&_format=json&_marker=0"
        val (code, body) = get(url)
        val summary = "HTTP $code · " + describe(body)
        Probe(label, summary, code in 200..299 && "error" !in summary)
    }.getOrElse { Probe(label, "failed: ${it.javaClass.simpleName}", false) }

    /** JSON shape without values: top-level keys, list sizes and any error message. */
    internal fun describe(body: String): String {
        val v = runCatching { JSONTokener(body.trim()).nextValue() }.getOrNull()
        return when (v) {
            is JSONArray -> "list of ${v.length()}"
            is JSONObject -> {
                val err = v.optJSONObject("error")?.optString("msg")?.takeIf { it.isNotBlank() }
                    ?: v.optString("error").takeIf { it.isNotBlank() && !it.startsWith("{") }
                val keys = v.keys().asSequence().take(14).map { k ->
                    when (val x = v.opt(k)) {
                        is JSONArray -> "$k[${x.length()}]"
                        is JSONObject -> "$k{${x.length()}}"
                        else -> k
                    }
                }.joinToString()
                (if (err != null) "error: ${err.take(80)} · " else "") + "keys: $keys"
            }
            else -> "not JSON (${body.length} chars)"
        }
    }

    private fun get(url: String): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Accept-Language", "en-IN,en;q=0.9")
        cookie()?.let { c.setRequestProperty("Cookie", it) }
        return try {
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            code to (stream?.bufferedReader()?.use { it.readText() } ?: "")
        } finally { c.disconnect() }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
