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
        out += probe("library.getAll", "library.getAll", "")
        // Signed-in launch data carries personal mixes (absent when signed out).
        runCatching {
            val (_, body) = get(api("webapi.getLaunchData", ""))
            val launch = JSONObject(body)
            for (key in listOf("mixes", "topic_mixes")) {
                val arr = launch.optJSONArray(key) ?: continue
                val first = arr.optJSONObject(0) ?: continue
                out += Probe("launch.$key", "${arr.length()} items · first type=${first.optString("type")} · keys: " +
                    first.keys().asSequence().take(14).joinToString(), arr.length() > 0)
                val id = first.optString("id")
                val more = first.optJSONObject("more_info")
                if (more != null) out += Probe("launch.$key more_info", "keys: " + more.keys().asSequence().take(16).joinToString(), true)
                if (id.isNotBlank()) {
                    out += probe("$key mix.getDetails(listid)", "mix.getDetails", "listid=${enc(id)}")
                    out += probe("$key webapi.get(id)", "webapi.get", "token=${enc(id)}&type=mix&p=1&n=50&includeMetaTags=0")
                }
                val perma = first.optString("perma_url")
                if (perma.isNotBlank()) {
                    val t = perma.trimEnd('/').substringAfterLast('/')
                    out += probe("$key webapi.get(url)", "webapi.get", "token=${enc(t)}&type=mix&p=1&n=50&includeMetaTags=0")
                }
            }
            // Recently played: any launch section named like history/recent, plus candidate calls.
            out += Probe("launch sections", launch.keys().asSequence().take(40).joinToString(), true)
            launch.keys().asSequence().filter { Regex("hist|recent", RegexOption.IGNORE_CASE).containsMatchIn(it) }.forEach { k ->
                val v = launch.opt(k)
                val first = (v as? JSONArray)?.opt(0) ?: (v as? JSONObject)
                out += Probe("history: launch.$k", when (v) {
                    is JSONArray -> "${v.length()} items"
                    is JSONObject -> "object, keys: " + v.keys().asSequence().take(12).joinToString()
                    else -> "empty"
                } + ((first as? JSONObject)?.let { " · first keys: " + it.keys().asSequence().take(16).joinToString() } ?: ""), true)
            }
        }.onFailure { out += Probe("launch", "failed: ${it.javaClass.simpleName}", false) }
        for (call in listOf("webapi.getHistory", "user.getHistory", "history.get", "library.getHistory")) {
            out += probe("history: $call", call, "n=50&p=1")
        }
        out
    }

    private fun probe(label: String, call: String, params: String): Probe = runCatching {
        val (code, body) = get(api(call, params))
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

    /** Signed-in API call; throws on HTTP or API errors. */
    fun call(call: String, params: String = ""): JSONObject {
        val (code, body) = get(api(call, params))
        if (code !in 200..299) error("JioSaavn HTTP $code")
        val json = JSONObject(body)
        json.optJSONObject("error")?.let { error(it.optString("msg").ifBlank { "JioSaavn error" }) }
        return json
    }

    private fun api(call: String, params: String) = "https://www.jiosaavn.com/api.php?__call=$call" +
        (if (params.isBlank()) "" else "&$params") + "&ctx=web6dot0&api_version=4&_format=json&_marker=0"

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
