package dev.abhi.riff

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Saves crashes (and, on Android 11+, ANRs and native crashes reported by the system) as text files
 * that can be shared from Settings. Sign-in tokens and PoTokens are stripped from the log lines.
 */
object CrashLogs {

    data class Entry(val file: File, val time: Long, val kind: String, val summary: String)

    private const val MAX_FILES = 15
    private lateinit var dir: File
    private lateinit var app: Context

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    /** Crash from the previous run that the user hasn't seen yet. */
    private val _unseen = MutableStateFlow<Entry?>(null)
    val unseen: StateFlow<Entry?> = _unseen.asStateFlow()

    fun install(context: Context) {
        app = context.applicationContext
        dir = File(app.filesDir, "crash").apply { mkdirs() }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { writeCrash(thread, error) }
            previous?.uncaughtException(thread, error) ?: run {
                Process.killProcess(Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }
        runCatching { importSystemExits() }
        refresh()
        val prefs = app.getSharedPreferences("crash", Context.MODE_PRIVATE)
        val seen = prefs.getLong("seen", 0)
        _unseen.value = _entries.value.firstOrNull()?.takeIf { it.time > seen }
    }

    fun markSeen() {
        val latest = _entries.value.firstOrNull()?.time ?: System.currentTimeMillis()
        app.getSharedPreferences("crash", Context.MODE_PRIVATE).edit().putLong("seen", latest).apply()
        _unseen.value = null
    }

    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
        markSeen()
        refresh()
    }

    fun delete(e: Entry) { e.file.delete(); refresh() }

    fun share(context: Context, e: Entry) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", e.file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "Encore ${e.kind} — ${e.summary}")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Share crash log").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun read(e: Entry): String = runCatching { e.file.readText() }.getOrDefault("(couldn't read file)")

    private fun refresh() {
        val files = dir.listFiles { f -> f.name.endsWith(".txt") }.orEmpty().sortedByDescending { it.lastModified() }
        files.drop(MAX_FILES).forEach { it.delete() }
        _entries.value = files.take(MAX_FILES).map { f ->
            val head = runCatching { f.useLines { it.take(3).toList() } }.getOrDefault(emptyList())
            Entry(
                f, f.lastModified(),
                head.getOrNull(0)?.removePrefix("Encore ")?.removePrefix("Riff ")?.substringBefore(" ")?.ifBlank { null } ?: "Crash",
                head.getOrNull(2)?.take(120) ?: f.name,
            )
        }
    }

    private fun header(kind: String, summary: String, time: Long = System.currentTimeMillis()) = buildString {
        appendLine("Encore $kind report")
        appendLine(stamp(time))
        appendLine(summary)
        appendLine()
        appendLine("App: ${versionName()} (${versionCode()})")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        appendLine()
    }

    private fun writeCrash(thread: Thread, error: Throwable) {
        val root = generateSequence(error) { it.cause }.last()
        val summary = "${root.javaClass.simpleName}: ${root.message?.take(160) ?: ""}"
        val text = buildString {
            append(header("Crash", summary))
            appendLine("Thread: ${thread.name}")
            appendLine()
            appendLine(redact(error.stackTraceToString()))
            appendLine()
            appendLine("── Recent app log ──")
            appendLine(recentLog())
        }
        File(dir, "crash-${System.currentTimeMillis()}.txt").writeText(text)
    }

    /** Last few hundred lines this process wrote to logcat, minus anything token-like. */
    private fun recentLog(): String = runCatching {
        val p = ProcessBuilder("logcat", "-d", "-t", "400", "--pid=${Process.myPid()}", "-v", "time")
            .redirectErrorStream(true).start()
        val out = StringBuilder()
        val reader = Thread { runCatching { p.inputStream.bufferedReader().forEachLine { out.appendLine(it) } } }
        reader.start()
        if (!p.waitFor(2, TimeUnit.SECONDS)) p.destroy()
        reader.join(500)
        redact(out.toString())
    }.getOrDefault("(log unavailable)")

    private val secret = Regex(
        "(?i)(token|botguard|authorization|bearer|cookie|ya29\\.|refresh_|access_|x-api-key|x-goog-api-key|api[_-]?key|poToken)",
    )

    private val longSecret = Regex("ya29\\.[\\w.-]+|[A-Za-z0-9_\\-]{40,}")

    private fun redact(text: String): String = text.lineSequence().joinToString("\n") { raw ->
        val line = longSecret.replace(raw, "[removed]")
        val isFrame = line.trimStart().startsWith("at ")
        if (!isFrame && secret.containsMatchIn(line)) line.substringBefore(":", line.take(40)) + ": [removed]" else line
    }

    /** ANRs and native crashes never reach our handler; Android 11+ keeps a record we can copy. */
    private fun importSystemExits() {
        if (Build.VERSION.SDK_INT < 30) return
        val prefs = app.getSharedPreferences("crash", Context.MODE_PRIVATE)
        val since = prefs.getLong("exit_since", 0)
        val am = app.getSystemService(ActivityManager::class.java)
        val exits = am.getHistoricalProcessExitReasons(null, 0, 10)
        var newest = since
        for (e in exits) {
            if (e.timestamp <= since) continue
            newest = maxOf(newest, e.timestamp)
            val kind = when (e.reason) {
                ApplicationExitInfo.REASON_ANR -> "ANR"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "Native"
                else -> continue
            }
            val trace = runCatching { e.traceInputStream?.bufferedReader()?.use { r -> r.readText().take(200_000) } }.getOrNull()
            val text = buildString {
                append(header(kind, if (kind == "ANR") "App not responding: ${e.description ?: ""}" else "Native crash: ${e.description ?: ""}", e.timestamp))
                appendLine("Process: ${e.processName}  importance=${e.importance}")
                appendLine()
                appendLine(redact(trace ?: "(no trace from system)"))
            }
            File(dir, "${kind.lowercase()}-${e.timestamp}.txt").apply { writeText(text); setLastModified(e.timestamp) }
        }
        prefs.edit().putLong("exit_since", newest).apply()
    }

    private fun stamp(t: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date(t))

    @Suppress("DEPRECATION")
    private fun pkg() = app.packageManager.getPackageInfo(app.packageName, 0)
    fun versionName(): String = runCatching { pkg().versionName ?: "?" }.getOrDefault("?")
    fun versionCode(): Long = runCatching { if (Build.VERSION.SDK_INT >= 28) pkg().longVersionCode else pkg().versionCode.toLong() }.getOrDefault(0)
}
