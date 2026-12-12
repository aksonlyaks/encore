package dev.abhi.riff

import android.content.Context
import dev.abhi.riff.account.SecureStore
import dev.abhi.riff.library.Library
import dev.abhi.riff.youtube.Browse
import dev.abhi.riff.youtube.CollectionType
import dev.abhi.riff.youtube.Genres
import dev.abhi.riff.youtube.Track
import dev.abhi.riff.youtube.YouTubeMusic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

enum class AiEngine(val label: String, val detail: String, val defaultModel: String) {
    ON_DEVICE("On-device", "Free and private. Matches your words to genres and blends in playlists.", ""),
    GEMINI("Gemini", "Your Google AI Studio key. Understands moods, eras and artists.", "gemini-3.5-flash-lite"),
    CLAUDE("Claude", "Your Anthropic API key. Understands moods, eras and artists.", "claude-haiku-5-5"),
}

data class AiSettings(val engine: AiEngine, val models: Map<AiEngine, String>, val keyed: Set<AiEngine>) {
    fun model(e: AiEngine) = models[e]?.takeIf { it.isNotBlank() } ?: e.defaultModel
    /** The engine that will actually run: falls back to on-device without a key. */
    val effective: AiEngine get() = if (engine == AiEngine.ON_DEVICE || engine in keyed) engine else AiEngine.ON_DEVICE
}

data class AiMixResult(val title: String, val tracks: List<Track>, val engine: AiEngine, val note: String? = null)

/**
 * "Make me a mix": a prompt becomes a ~25 song queue. With an API key, an LLM picks real songs
 * (sent: your prompt and the short taste summary shown in Settings › Listening stats; nothing else). Each pick is then matched on
 * YouTube Music. Without a key, or if the call fails, the on-device picker uses genre playlists.
 */
object AiMix {
    private lateinit var appContext: Context
    private val keys = mutableMapOf<AiEngine, SecureStore>()
    private val _settings = MutableStateFlow(AiSettings(AiEngine.ON_DEVICE, emptyMap(), emptySet()))
    val settings: StateFlow<AiSettings> = _settings.asStateFlow()

    fun init(context: Context) {
        appContext = context.applicationContext
        val prefs = prefs()
        listOf(AiEngine.GEMINI, AiEngine.CLAUDE).forEach { keys[it] = SecureStore(appContext, "ai_${it.name.lowercase()}") }
        _settings.value = AiSettings(
            engine = runCatching { AiEngine.valueOf(prefs.getString("engine", null) ?: "") }.getOrDefault(AiEngine.ON_DEVICE),
            models = AiEngine.entries.associateWith { prefs.getString("model_${it.name}", "").orEmpty() },
            keyed = keys.filterValues { !it.read().isNullOrBlank() }.keys,
        )
    }

    private fun prefs() = appContext.getSharedPreferences("ai", Context.MODE_PRIVATE)

    fun setEngine(e: AiEngine) {
        prefs().edit().putString("engine", e.name).apply()
        _settings.value = _settings.value.copy(engine = e)
    }

    fun setModel(e: AiEngine, model: String) {
        prefs().edit().putString("model_${e.name}", model.trim()).apply()
        _settings.value = _settings.value.copy(models = _settings.value.models + (e to model.trim()))
    }

    fun setKey(e: AiEngine, key: String?) {
        val store = keys[e] ?: return
        store.write(key?.trim()?.takeIf { it.isNotEmpty() })
        val keyed = if (key.isNullOrBlank()) _settings.value.keyed - e else _settings.value.keyed + e
        _settings.value = _settings.value.copy(keyed = keyed)
    }

    suspend fun build(prompt: String, onStatus: (String) -> Unit = {}): AiMixResult {
        val s = _settings.value
        val engine = s.effective
        if (engine != AiEngine.ON_DEVICE) {
            val result = runCatching { llmMix(prompt, engine, s.model(engine), onStatus) }
            result.getOrNull()?.takeIf { it.tracks.size >= 5 }?.let { return it }
            val why = result.exceptionOrNull()?.message?.take(80) ?: "too few matches"
            return onDevice(prompt, onStatus).copy(note = "${engine.label} didn't work ($why), so this mix was made on-device.")
        }
        return onDevice(prompt, onStatus)
    }

    /** Tries the key with a tiny request. */
    suspend fun test(e: AiEngine): String = runCatching {
        val reply = complete(e, _settings.value.model(e), "Reply with just the word OK.")
        "Works: ${reply.trim().take(30)}"
    }.getOrElse { "Failed: ${it.message?.take(120)}" }

    // ---------- On-device ----------

    private suspend fun onDevice(prompt: String, onStatus: (String) -> Unit): AiMixResult = withContext(Dispatchers.IO) {
        onStatus("Finding songs…")
        val genres = Genres.match(prompt).take(3)
        val liked = runCatching { Library.liked.first() }.getOrDefault(emptyList())
        val pools = coroutineScope {
            val fromGenres = genres.map { g -> async { runCatching { Genres.mix(g, 40) }.getOrDefault(emptyList()) } }
            // The prompt itself as a playlist search catches moods/artists no genre covers.
            val fromSearch = async {
                val lists = runCatching { Browse.searchCollections("$prompt playlist", CollectionType.PLAYLIST) }.getOrDefault(emptyList())
                lists.take(2).map { p -> async { runCatching { Browse.playlist(p.url, 60).tracks }.getOrDefault(emptyList()) } }
                    .awaitAll().flatten().shuffled()
            }
            val songs = async { runCatching { YouTubeMusic.searchSongs(prompt) }.getOrDefault(emptyList()) }
            fromGenres.awaitAll() + listOf(fromSearch.await(), songs.await())
        }
        // Liked songs by artists that turned up in the pools: a touch of your own taste.
        val artists = pools.flatten().map { it.artist.lowercase() }.toSet()
        val personal = liked.filter { it.artist.lowercase() in artists }.shuffled().take(5)
        val profile = runCatching { dev.abhi.riff.playback.Taste.profile() }.getOrNull()
        val skip = profile?.skippedArtists.orEmpty().map { it.lowercase() }.toSet()
        val favs = profile?.favouriteArtists.orEmpty().map { it.lowercase() }.toSet()
        val tuned = pools.map { pool -> pool.filter { it.artist.lowercase() !in skip }.sortedByDescending { if (it.artist.lowercase() in favs) 1 else 0 } }
        val mixed = roundRobin(tuned + listOf(personal))
            .filter { it.durationSec == 0L || it.durationSec in 60..600 }
            .distinctBy { it.videoId }
            .distinctBy { it.title.lowercase().take(24) }
            .take(25)
        AiMixResult(titleFor(prompt), mixed, AiEngine.ON_DEVICE)
    }

    private fun roundRobin(lists: List<List<Track>>): List<Track> = buildList {
        val max = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until max) lists.forEach { l -> l.getOrNull(i)?.let(::add) }
    }

    private fun titleFor(prompt: String) = prompt.trim().replaceFirstChar { it.uppercase() }.take(40)

    // ---------- LLM ----------

    private suspend fun llmMix(prompt: String, engine: AiEngine, model: String, onStatus: (String) -> Unit): AiMixResult {
        onStatus("Asking ${engine.label}…")
        val profile = runCatching { dev.abhi.riff.playback.Taste.profile() }.getOrNull()
        val topArtists = if (profile != null && !profile.isEmpty) emptyList() else runCatching {
            Library.history(300).first().groupingBy { it.artist }.eachCount()
                .entries.sortedByDescending { it.value }.map { it.key }.filter { it.isNotBlank() }.take(15)
        }.getOrDefault(emptyList())
        val moment = dev.abhi.riff.playback.Moment.now(dev.abhi.riff.playback.DriveDetector.driving.value)
        val instruction = buildString {
            appendLine("You are a music curator for a YouTube Music player used in India.")
            appendLine("Make a playlist of 25 real, existing songs for this request: \"$prompt\".")
            if (profile != null && !profile.isEmpty) {
                appendLine("About the listener (a light hint, not a rule; avoid artists they often skip):")
                appendLine(profile.summary())
                appendLine("Right now it's: ${moment.label.lowercase()}.")
            } else if (topArtists.isNotEmpty()) appendLine("The listener often plays: ${topArtists.joinToString()}. Use this as a light hint, not a rule.")
            appendLine("Vary the artists. Prefer official, well-known recordings.")
            appendLine("Reply with only JSON: {\"title\": \"short playlist name\", \"songs\": [{\"title\": \"...\", \"artist\": \"...\"}]}")
        }
        val raw = complete(engine, model, instruction)
        val json = JSONObject(raw.substring(raw.indexOf('{'), raw.lastIndexOf('}') + 1))
        val songs = json.optJSONArray("songs") ?: JSONArray()
        val picks = (0 until songs.length()).mapNotNull { i ->
            songs.optJSONObject(i)?.let { it.optString("title") to it.optString("artist") }?.takeIf { it.first.isNotBlank() }
        }.take(30)
        onStatus("Matching ${picks.size} songs…")
        val gate = Semaphore(6)
        val tracks = coroutineScope {
            picks.map { (title, artist) ->
                async(Dispatchers.IO) { gate.withPermit { match(title, artist) } }
            }.awaitAll()
        }.filterNotNull().distinctBy { it.videoId }
        return AiMixResult(json.optString("title").ifBlank { titleFor(prompt) }, tracks, engine)
    }

    /** First search result whose title shares a word with the pick and isn't a long video. */
    private suspend fun match(title: String, artist: String): Track? {
        val results = runCatching { YouTubeMusic.searchSongs("$title $artist") }.getOrDefault(emptyList())
        val words = title.lowercase().split(Regex("\\W+")).filter { it.length > 2 }
        return results.take(5).firstOrNull { r ->
            (r.durationSec == 0L || r.durationSec in 60..600) &&
                (words.isEmpty() || words.any { r.title.lowercase().contains(it) })
        }
    }

    private suspend fun complete(engine: AiEngine, model: String, text: String): String = withContext(Dispatchers.IO) {
        val key = keys[engine]?.read() ?: error("No API key")
        when (engine) {
            AiEngine.GEMINI -> {
                val body = JSONObject()
                    .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", text)))))
                    .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
                val res = post(
                    "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent",
                    mapOf("x-goog-api-key" to key), body,
                )
                val parts = res.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
                (0 until parts.length()).joinToString("") { parts.getJSONObject(it).optString("text") }
            }
            AiEngine.CLAUDE -> {
                val body = JSONObject()
                    .put("model", model)
                    .put("max_tokens", 2000)
                    .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", text)))
                val res = post(
                    "https://api.anthropic.com/v1/messages",
                    mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01"), body,
                )
                val content = res.getJSONArray("content")
                (0 until content.length()).map { content.getJSONObject(it) }
                    .filter { it.optString("type") == "text" }.joinToString("") { it.optString("text") }
            }
            AiEngine.ON_DEVICE -> error("Not an API engine")
        }
    }

    private fun post(url: String, headers: Map<String, String>, body: JSONObject): JSONObject {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            headers.forEach(conn::setRequestProperty)
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(text).getJSONObject("error").optString("message") }.getOrNull()
                error("HTTP $code${msg?.let { ": $it" } ?: ""}")
            }
            return JSONObject(text)
        } finally { conn.disconnect() }
    }
}
