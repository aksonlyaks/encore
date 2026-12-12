package dev.abhi.riff

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Checks a GitHub repo's latest release (or a small JSON file) for a newer Riff and installs it.
 *
 * JSON format: {"versionCode": 11, "versionName": "0.8.1", "changelog": "…", "apkUrl": "https://…"}
 * GitHub: the newest non-draft release; its tag (v0.8.1) is the version and the first .apk asset is used.
 * The new APK must be signed with the same key, or Android refuses to install it over this one.
 */
object Updater {

    data class Release(val versionName: String, val versionCode: Long?, val changelog: String, val apkUrl: String, val pageUrl: String?)

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data class UpToDate(val current: String) : State
        data class Available(val release: Release) : State
        data class Downloading(val release: Release, val progress: Float) : State
        data class ReadyToInstall(val release: Release, val file: File) : State
        data class Failed(val message: String) : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var app: Context
    private var job: Job? = null

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _source = MutableStateFlow("")
    val source: StateFlow<String> = _source.asStateFlow()

    private val _autoCheck = MutableStateFlow(true)
    val autoCheck: StateFlow<Boolean> = _autoCheck.asStateFlow()

    /** True when the daily check found something the user hasn't dismissed. */
    private val _prompt = MutableStateFlow<Release?>(null)
    val prompt: StateFlow<Release?> = _prompt.asStateFlow()

    private fun prefs() = app.getSharedPreferences("update", Context.MODE_PRIVATE)

    fun init(context: Context) {
        app = context.applicationContext
        _source.value = prefs().getString("source", "") ?: ""
        _autoCheck.value = prefs().getBoolean("auto", true)
        File(app.cacheDir, "updates").listFiles()?.forEach { it.delete() } // old APKs
    }

    fun setSource(s: String) {
        _source.value = s.trim()
        prefs().edit().putString("source", s.trim()).apply()
        _state.value = State.Idle
    }

    fun setAutoCheck(on: Boolean) {
        _autoCheck.value = on
        prefs().edit().putBoolean("auto", on).apply()
    }

    /** Called when the app opens: checks at most once a day, quietly. */
    fun maybeAutoCheck() {
        if (!_autoCheck.value || _source.value.isBlank()) return
        val last = prefs().getLong("last_check", 0)
        if (System.currentTimeMillis() - last < 20 * 3600_000L) return
        check(quiet = true)
    }

    fun check(quiet: Boolean = false) {
        if (job?.isActive == true) return
        val src = _source.value
        if (src.isBlank()) { _state.value = State.Failed("Add an update source first."); return }
        job = scope.launch {
            _state.value = State.Checking
            val result = withContext(Dispatchers.IO) { runCatching { fetch(src) } }
            prefs().edit().putLong("last_check", System.currentTimeMillis()).apply()
            result.onSuccess { r ->
                when {
                    r == null -> _state.value = State.Failed("No release with an APK found.")
                    isNewer(r) -> {
                        _state.value = State.Available(r)
                        val skipped = prefs().getString("skip", null)
                        if (!quiet || skipped != r.versionName) _prompt.value = r
                    }
                    else -> _state.value = State.UpToDate(CrashLogs.versionName())
                }
            }.onFailure {
                _state.value = if (quiet) State.Idle else State.Failed(it.message ?: it.javaClass.simpleName)
            }
        }
    }

    /** "Later" on the pop-up: don't nag about this version again (still shown in Settings). */
    fun dismissPrompt(skipThisVersion: Boolean) {
        val r = _prompt.value
        if (skipThisVersion && r != null) prefs().edit().putString("skip", r.versionName).apply()
        _prompt.value = null
    }

    fun download(r: Release) {
        if (job?.isActive == true && _state.value is State.Downloading) return
        _prompt.value = null
        job = scope.launch {
            _state.value = State.Downloading(r, 0f)
            val file = File(app.cacheDir, "updates/riff-${r.versionName.filter { it.isLetterOrDigit() || it == '.' }}.apk")
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    file.parentFile?.mkdirs()
                    val conn = open(r.apkUrl, accept = "application/octet-stream")
                    val total = conn.contentLengthLong
                    var done = 0L
                    var lastEmit = 0L
                    conn.inputStream.use { input ->
                        file.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (isActive) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                val now = System.currentTimeMillis()
                                if (total > 0 && now - lastEmit > 200) {
                                    lastEmit = now
                                    _state.value = State.Downloading(r, done.toFloat() / total)
                                }
                            }
                        }
                    }
                    if (total > 0 && done != total) error("Download incomplete")
                    verifyApk(file)
                    file
                }
            }
            result.onSuccess {
                _state.value = State.ReadyToInstall(r, it)
                install(it)
            }.onFailure {
                file.delete()
                _state.value = State.Failed("Download failed: ${it.message ?: it.javaClass.simpleName}")
            }
        }
    }

    fun cancel() {
        job?.cancel()
        _state.value = State.Idle
    }

    fun canInstall(): Boolean = Build.VERSION.SDK_INT < 26 || app.packageManager.canRequestPackageInstalls()

    /** Opens Android's "Install unknown apps" page for Riff. */
    fun openInstallPermission(context: Context) {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** Hands the APK to Android's package installer, which asks the user to confirm. */
    fun install(file: File, context: Context = app) {
        if (!canInstall()) { openInstallPermission(context); return }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        @Suppress("DEPRECATION")
        val intent = Intent(Intent.ACTION_INSTALL_PACKAGE)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(Intent.EXTRA_RETURN_RESULT, false)
        runCatching { context.startActivity(intent) }
            .onFailure { _state.value = State.Failed("Couldn't open the installer: ${it.message}") }
    }

    // ── fetching ───────────────────────────────────────────────────────────

    private fun fetch(src: String): Release? {
        val repo = githubRepo(src)
        return if (repo != null) fetchGithub(repo) else fetchJson(src)
    }

    /** Accepts "owner/repo", "github.com/owner/repo" or a full GitHub URL. */
    fun githubRepo(src: String): String? {
        val s = src.trim().removeSuffix("/").removeSuffix(".git")
        Regex("^[\\w.-]+/[\\w.-]+$").matchEntire(s)?.let { return s }
        Regex("^(?:https?://)?(?:www\\.)?github\\.com/([\\w.-]+)/([\\w.-]+)").find(s)?.let { return "${it.groupValues[1]}/${it.groupValues[2]}" }
        return null
    }

    private fun fetchGithub(repo: String): Release? {
        val body = read(open("https://api.github.com/repos/$repo/releases?per_page=10", accept = "application/vnd.github+json"))
        val list = org.json.JSONArray(body)
        for (i in 0 until list.length()) {
            val rel = list.getJSONObject(i)
            if (rel.optBoolean("draft")) continue
            val assets = rel.optJSONArray("assets") ?: continue
            val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.optString("name").endsWith(".apk", true) } ?: continue
            val tag = rel.optString("tag_name").ifBlank { rel.optString("name") }
            return Release(
                versionName = tag.trimStart('v', 'V'),
                versionCode = null,
                changelog = rel.optString("body").trim(),
                apkUrl = apk.getString("browser_download_url"),
                pageUrl = rel.optString("html_url").ifBlank { null },
            )
        }
        return null
    }

    private fun fetchJson(url: String): Release? {
        require(url.startsWith("https://")) { "The update URL must start with https://" }
        val o = JSONObject(read(open(url, accept = "application/json")))
        val apk = o.optString("apkUrl").ifBlank { return null }
        return Release(
            versionName = o.optString("versionName").trimStart('v', 'V'),
            versionCode = if (o.has("versionCode")) o.getLong("versionCode") else null,
            changelog = o.optString("changelog").trim(),
            apkUrl = URL(URL(url), apk).toString(),
            pageUrl = o.optString("page").ifBlank { null },
        )
    }

    private fun isNewer(r: Release): Boolean {
        r.versionCode?.let { return it > CrashLogs.versionCode() }
        return compareVersions(r.versionName, CrashLogs.versionName()) > 0
    }

    /** 0.10.0 > 0.9.2; "0.8.0-beta" counts as 0.8.0. */
    fun compareVersions(a: String, b: String): Int {
        fun parts(v: String) = v.substringBefore('-').substringBefore('+').split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val pa = parts(a); val pb = parts(b)
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val c = (pa.getOrElse(i) { 0 }).compareTo(pb.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }

    private fun verifyApk(file: File) {
        @Suppress("DEPRECATION")
        val info = app.packageManager.getPackageArchiveInfo(file.path, 0) ?: error("The file isn't a valid APK")
        require(info.packageName == app.packageName) { "That APK is a different app (${info.packageName})" }
    }

    private fun open(url: String, accept: String): HttpURLConnection {
        var current = URL(url)
        repeat(6) {
            val c = (current.openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("Accept", accept)
                setRequestProperty("User-Agent", "Encore-Updater")
            }
            when (c.responseCode) {
                in 200..299 -> return c
                301, 302, 303, 307, 308 -> {
                    val next = URL(current, c.getHeaderField("Location"))
                    require(next.protocol == "https") { "Refusing non-HTTPS redirect" }
                    c.disconnect(); current = next
                }
                404 -> error("Not found (check the repo name or URL)")
                403 -> error("Server refused (GitHub rate limit? try again later)")
                else -> error("HTTP ${c.responseCode}")
            }
        }
        error("Too many redirects")
    }

    private fun read(c: HttpURLConnection) = c.inputStream.bufferedReader().use { it.readText() }.also { c.disconnect() }
}
