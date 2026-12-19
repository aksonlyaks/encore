package dev.abhi.riff

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.abhi.riff.account.AmazonMusicAccount
import dev.abhi.riff.account.JioSaavnAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Collections

/**
 * Experimental: loads Amazon Music's own web player in a hidden WebView with the user's session,
 * and records the JSON the player itself downloads (it handles its own tokens). The test report
 * keeps only endpoint names, sizes, field names and schema/interface names — never values.
 */
object AmazonCapture {
    private val captured = Collections.synchronizedList(mutableListOf<Pair<String, String>>())

    private const val HOOK = """
(function(){
  if (window.__encoreHook) return; window.__encoreHook = true;
  function want(u){ return /skill\.music\.a2z\.com|\/api\//.test(u||''); }
  var f = window.fetch;
  if (f) window.fetch = function(){
    var u = (arguments[0] && arguments[0].url) || String(arguments[0]);
    return f.apply(this, arguments).then(function(r){
      if (want(u)) { try { r.clone().text().then(function(t){ EncoreCap.onData(u, t); }); } catch(e){} }
      return r;
    });
  };
  var o = XMLHttpRequest.prototype.open, s = XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.open = function(m, u){ this.__u = u; return o.apply(this, arguments); };
  XMLHttpRequest.prototype.send = function(){
    var x = this;
    x.addEventListener('load', function(){ if (want(x.__u)) { try { EncoreCap.onData(String(x.__u), x.responseText); } catch(e){} } });
    return s.apply(this, arguments);
  };
})();
"""

    private class Bridge {
        @JavascriptInterface
        fun onData(url: String, body: String) {
            if (body.length in 2..5_000_000) captured += url to body
        }
    }

    /** Hidden player session: [open] loads a page and returns the JSON the player fetched for it. */
    class Session internal constructor(private val web: WebView) {
        suspend fun open(path: String, waitMs: Long = 10_000, scrolls: Int = 3): List<String> {
            captured.clear()
            withContext(Dispatchers.Main) { web.loadUrl(AmazonMusicAccount.HOME + path.trimStart('/')) }
            delay(waitMs)
            repeat(scrolls) {
                withContext(Dispatchers.Main) { web.evaluateJavascript("window.scrollTo(0, document.body.scrollHeight)", null) }
                delay(3_000)
            }
            return synchronized(captured) { captured.filter { "skill.music" in it.first }.map { it.second } }
        }
    }

    suspend fun <T> withSession(context: Context, block: suspend (Session) -> T): T {
        val cookie = AmazonMusicAccount.cookie() ?: error("Amazon Music is not connected")
        val web = start(context, cookie)
        try { return block(Session(web)) } finally { stop(web) }
    }

    private suspend fun stop(web: WebView) = withContext(Dispatchers.Main) {
        web.destroy()
        val cm = CookieManager.getInstance()
        JioSaavnAccount.cookieNames(cm.getCookie(AmazonMusicAccount.HOME)).forEach {
            cm.setCookie(AmazonMusicAccount.HOME, "$it=; Max-Age=0; Path=/; Domain=.amazon.in")
        }
        cm.flush()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun start(context: Context, cookie: String): WebView = withContext(Dispatchers.Main) {
            val cm = CookieManager.getInstance()
            cookie.split(';').map { it.trim() }.filter { '=' in it }.forEach {
                cm.setCookie(AmazonMusicAccount.HOME, "$it; Domain=.amazon.in; Path=/; Secure")
            }
            cm.flush()
            WebView(context.applicationContext).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                layout(0, 0, 1080, 2200)
                addJavascriptInterface(Bridge(), "EncoreCap")
                val early = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
                if (early) WebViewCompat.addDocumentStartJavaScript(this, HOOK, setOf("https://music.amazon.in"))
                webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                        if (!early) view.evaluateJavascript(HOOK, null)
                    }
                    override fun onPageFinished(view: WebView, url: String?) { view.evaluateJavascript(HOOK, null) }
                }
            }
    }

    suspend fun test(context: Context): List<JioSaavnAccount.Probe> {
        val cookie = AmazonMusicAccount.cookie() ?: return listOf(JioSaavnAccount.Probe("Session", "not connected", false))
        captured.clear()
        val web = start(context, cookie)
        val pages = listOf("my/playlists", "my/songs", "my/recently-played", "")
        val out = mutableListOf<JioSaavnAccount.Probe>()
        try {
            for (p in pages) {
                val before = captured.size
                withContext(Dispatchers.Main) { web.loadUrl(AmazonMusicAccount.HOME + p) }
                delay(14_000)
                withContext(Dispatchers.Main) { web.evaluateJavascript("window.scrollTo(0, document.body.scrollHeight)", null) }
                delay(4_000)
                out += JioSaavnAccount.Probe("page ${p.ifBlank { "home" }}", "${captured.size - before} responses captured", captured.size > before)
            }
        } finally { stop(web) }
        val snapshot = synchronized(captured) { captured.toList() }
        val bodies = snapshot.map { it.second }
        val recent = AmazonSync.recentRows(bodies).size
        out += JioSaavnAccount.Probe("recently played", "$recent songs · ${AmazonSync.recentHeadings(bodies)} 'recently played' headings", recent > 0)
        snapshot.distinctBy { it.first.substringBefore('?') }.take(14).forEach { (url, body) ->
            out += JioSaavnAccount.Probe(url.substringBefore('?').substringAfter("://").take(70), shape(body), true)
        }
        if (snapshot.isEmpty()) out += JioSaavnAccount.Probe("capture", "nothing captured — the player may not have loaded", false)
        return out
    }

    /** Field names, array sizes and schema "interface" names only. */
    private fun shape(body: String): String {
        val root = runCatching { JSONTokener(body).nextValue() }.getOrNull() ?: return "not JSON, ${body.length} chars"
        val interfaces = linkedSetOf<String>()
        var biggest = 0
        var biggestKeys = ""
        fun walk(n: Any?, depth: Int) {
            if (depth > 14) return
            when (n) {
                is JSONObject -> n.keys().forEach { k ->
                    val v = n.opt(k)
                    if (k == "interface" && v is String) interfaces += v.substringAfterLast('.').take(50)
                    walk(v, depth + 1)
                }
                is JSONArray -> {
                    if (n.length() > biggest) {
                        biggest = n.length()
                        biggestKeys = (n.optJSONObject(0)?.keys()?.asSequence()?.take(12)?.joinToString(",")).orEmpty()
                    }
                    for (i in 0 until minOf(n.length(), 60)) walk(n.opt(i), depth + 1)
                }
            }
        }
        walk(root, 0)
        val top = (root as? JSONObject)?.keys()?.asSequence()?.take(8)?.joinToString(",").orEmpty()
        return "${body.length} chars · top: $top · largest list $biggest [$biggestKeys] · interfaces: ${interfaces.take(10).joinToString(",")}"
    }
}
