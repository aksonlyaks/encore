package dev.abhi.riff.playback

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dev.abhi.riff.youtube.AudioQuality
import dev.abhi.riff.youtube.AudioSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.pow

/** Streaming quality choice; AUTO picks High on unmetered networks (Wi-Fi) and Normal otherwise. */
enum class StreamQuality(val label: String, val detail: String) {
    AUTO("Automatic", "High on Wi-Fi, Normal on mobile data"),
    HIGH("High", AudioQuality.HIGH.detail),
    NORMAL("Normal", AudioQuality.NORMAL.detail),
    LOW("Data saver", AudioQuality.LOW.detail),
}

/** Ten reference bands, shared by the 10-band engine and (interpolated) the phone's own EQ. */
val EQ_BANDS_HZ = intArrayOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
const val EQ_MAX_DB = 12f

enum class EqPreset(val label: String, val gains: FloatArray) {
    FLAT("Flat", floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
    BASS("Bass boost", floatArrayOf(6f, 5f, 4f, 2f, 0f, 0f, 0f, 0f, 0f, 0f)),
    TREBLE("Treble", floatArrayOf(0f, 0f, 0f, 0f, 0f, 1f, 2f, 4f, 5f, 6f)),
    VOCAL("Vocal", floatArrayOf(-2f, -2f, -1f, 1f, 3f, 4f, 3f, 1f, 0f, -1f)),
    BOLLYWOOD("Bollywood", floatArrayOf(4f, 3f, 1f, 0f, 1f, 2f, 3f, 2f, 2f, 1f)),
    POP("Pop", floatArrayOf(-1f, 0f, 2f, 3f, 4f, 3f, 1f, 0f, -1f, -1f)),
    ROCK("Rock", floatArrayOf(5f, 4f, 3f, 1f, -1f, -1f, 1f, 3f, 4f, 5f)),
    HIPHOP("Hip-hop", floatArrayOf(6f, 5f, 2f, 3f, -1f, -1f, 1f, 0f, 2f, 3f)),
    ELECTRONIC("Electronic", floatArrayOf(5f, 4f, 1f, 0f, -2f, 1f, 0f, 1f, 4f, 5f)),
    JAZZ("Jazz", floatArrayOf(3f, 2f, 1f, 2f, -1f, -1f, 0f, 1f, 2f, 3f)),
    CLASSICAL("Classical", floatArrayOf(4f, 3f, 2f, 1f, 0f, 0f, 0f, 2f, 3f, 4f)),
    ACOUSTIC("Acoustic", floatArrayOf(4f, 3f, 2f, 1f, 1f, 1f, 2f, 3f, 3f, 2f)),
}

data class SoundConfig(
    val streamQuality: StreamQuality = StreamQuality.AUTO,
    val downloadQuality: AudioQuality = AudioQuality.HIGH,
    val eqEnabled: Boolean = false,
    /** Preset name, or null when the bands were edited by hand ("Custom"). */
    val eqPreset: EqPreset? = EqPreset.FLAT,
    val eqGains: List<Float> = EqPreset.FLAT.gains.toList(),
    val bassBoost: Float = 0f,      // 0..1
    val surround: Float = 0f,       // 0..1
    val loudnessBoostDb: Float = 0f, // 0..10
    val normalize: Boolean = true,
    val spatial: Boolean = true,
    /** Fade out/in around automatic song changes; 0 = off. */
    val transitionFadeSec: Int = 0,
    /** SponsorBlock: skip non-music sections of music videos. */
    val skipNonMusic: Boolean = true,
    /** SponsorBlock: also skip sponsor and self-promotion segments. */
    val skipSponsors: Boolean = false,
)

/** Technical details of the song playing now, for the Song info sheet. */
data class NowPlayingAudio(
    val videoId: String,
    val codec: String?,
    val kbps: Int?,
    val sampleRateHz: Int?,
    val channels: Int?,
    val downloaded: Boolean,
    val tier: String,
    val loudnessDb: Double?,
)

/** What the running effect engine supports, published by the playback service. */
data class SoundRuntime(
    val sessionId: Int = 0,
    val engine: String = "",
    val tenBand: Boolean = false,
    val bassSupported: Boolean = false,
    val surroundSupported: Boolean = false,
    val trackGainDb: Float = 0f,
)

/**
 * Sound settings and live audio state, shared in-process between the playback service and the
 * UI. Settings persist in SharedPreferences; [config] drives the effect engine reactively.
 */
object Sound {
    private lateinit var prefs: SharedPreferences
    private lateinit var info: SharedPreferences
    private var connectivity: ConnectivityManager? = null
    @Volatile private var ready = false

    private val _config = MutableStateFlow(SoundConfig())
    val config: StateFlow<SoundConfig> = _config.asStateFlow()

    private val _runtime = MutableStateFlow(SoundRuntime())
    val runtime: StateFlow<SoundRuntime> = _runtime.asStateFlow()

    private val _nowPlayingAudio = MutableStateFlow<NowPlayingAudio?>(null)
    val nowPlayingAudio: StateFlow<NowPlayingAudio?> = _nowPlayingAudio.asStateFlow()

    /** e.g. "Opus · 160 kbps · 48 kHz" for the current song, or null when idle. */
    private val _nowPlayingFormat = MutableStateFlow<String?>(null)
    val nowPlayingFormat: StateFlow<String?> = _nowPlayingFormat.asStateFlow()

    fun init(context: Context) {
        if (ready) return
        synchronized(this) {
            if (ready) return
            val app = context.applicationContext
            prefs = app.getSharedPreferences("sound", Context.MODE_PRIVATE)
            info = app.getSharedPreferences("audio_info", Context.MODE_PRIVATE)
            connectivity = app.getSystemService(ConnectivityManager::class.java)
            _config.value = load()
            ready = true
        }
    }

    // ---- quality ----

    /** The tier to stream at right now (AUTO resolves against the current network). */
    fun effectiveStreamQuality(): AudioQuality = when (_config.value.streamQuality) {
        StreamQuality.HIGH -> AudioQuality.HIGH
        StreamQuality.NORMAL -> AudioQuality.NORMAL
        StreamQuality.LOW -> AudioQuality.LOW
        StreamQuality.AUTO -> if (isUnmetered()) AudioQuality.HIGH else AudioQuality.NORMAL
    }

    private fun isUnmetered(): Boolean {
        val cm = connectivity ?: return true
        val caps = runCatching { cm.getNetworkCapabilities(cm.activeNetwork) }.getOrNull() ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    // ---- settings mutations (UI) ----

    fun setStreamQuality(q: StreamQuality) = edit { it.copy(streamQuality = q) }
    fun setDownloadQuality(q: AudioQuality) = edit { it.copy(downloadQuality = q) }
    fun setEqEnabled(on: Boolean) = edit { it.copy(eqEnabled = on) }
    fun applyPreset(p: EqPreset) = edit { it.copy(eqPreset = p, eqGains = p.gains.toList(), eqEnabled = true) }
    fun setBand(index: Int, db: Float) = edit {
        it.copy(eqPreset = null, eqGains = it.eqGains.toMutableList().also { g -> g[index] = db.coerceIn(-EQ_MAX_DB, EQ_MAX_DB) })
    }
    fun setBassBoost(v: Float) = edit { it.copy(bassBoost = v.coerceIn(0f, 1f)) }
    fun setSurround(v: Float) = edit { it.copy(surround = v.coerceIn(0f, 1f)) }
    fun setLoudnessBoost(db: Float) = edit { it.copy(loudnessBoostDb = db.coerceIn(0f, 10f)) }
    fun setNormalize(on: Boolean) = edit { it.copy(normalize = on) }
    fun setSpatial(on: Boolean) = edit { it.copy(spatial = on) }
    fun setSkipNonMusic(on: Boolean) = edit { it.copy(skipNonMusic = on) }
    fun setSkipSponsors(on: Boolean) = edit { it.copy(skipSponsors = on) }
    fun setTransitionFade(sec: Int) = edit { it.copy(transitionFadeSec = sec.coerceIn(0, 12)) }
    fun resetEffects() = edit {
        SoundConfig(
            streamQuality = it.streamQuality, downloadQuality = it.downloadQuality,
            normalize = it.normalize, spatial = it.spatial, transitionFadeSec = it.transitionFadeSec,
            skipNonMusic = it.skipNonMusic, skipSponsors = it.skipSponsors,
        )
    }

    private fun edit(block: (SoundConfig) -> SoundConfig) {
        _config.update(block)
        if (ready) save(_config.value)
    }

    private fun load(): SoundConfig {
        val d = SoundConfig()
        val gains = prefs.getString("eqGains", null)?.split(',')?.mapNotNull { it.toFloatOrNull() }
            ?.takeIf { it.size == EQ_BANDS_HZ.size } ?: d.eqGains
        return SoundConfig(
            streamQuality = enumOr(prefs.getString("streamQuality", null), d.streamQuality),
            downloadQuality = enumOr(prefs.getString("downloadQuality", null), d.downloadQuality),
            eqEnabled = prefs.getBoolean("eqEnabled", d.eqEnabled),
            eqPreset = prefs.getString("eqPreset", d.eqPreset?.name)?.let { n -> EqPreset.entries.firstOrNull { it.name == n } },
            eqGains = gains,
            bassBoost = prefs.getFloat("bassBoost", d.bassBoost),
            surround = prefs.getFloat("surround", d.surround),
            loudnessBoostDb = prefs.getFloat("loudnessBoostDb", d.loudnessBoostDb),
            normalize = prefs.getBoolean("normalize", d.normalize),
            spatial = prefs.getBoolean("spatial", d.spatial),
            transitionFadeSec = prefs.getInt("transitionFadeSec", d.transitionFadeSec),
            skipNonMusic = prefs.getBoolean("skipNonMusic", d.skipNonMusic),
            skipSponsors = prefs.getBoolean("skipSponsors", d.skipSponsors),
        )
    }

    private fun save(c: SoundConfig) {
        prefs.edit()
            .putString("streamQuality", c.streamQuality.name)
            .putString("downloadQuality", c.downloadQuality.name)
            .putBoolean("eqEnabled", c.eqEnabled)
            .putString("eqPreset", c.eqPreset?.name ?: "")
            .putString("eqGains", c.eqGains.joinToString(","))
            .putFloat("bassBoost", c.bassBoost)
            .putFloat("surround", c.surround)
            .putFloat("loudnessBoostDb", c.loudnessBoostDb)
            .putBoolean("normalize", c.normalize)
            .putBoolean("spatial", c.spatial)
            .putInt("transitionFadeSec", c.transitionFadeSec)
            .putBoolean("skipNonMusic", c.skipNonMusic)
            .putBoolean("skipSponsors", c.skipSponsors)
            .apply()
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        enumValues<E>().firstOrNull { it.name == name } ?: default

    // ---- per-track audio info (codec, bitrate, loudness), persisted so offline plays have it ----

    data class TrackAudio(val codec: String, val kbps: Int, val loudnessDb: Double?)

    /** [slot] is the quality tier for streams, or "dl" for the downloaded copy. */
    fun remember(videoId: String, slot: String, source: AudioSource) {
        if (!ready) return
        if (info.all.size > 4000) info.edit().clear().apply()
        info.edit().putString("$videoId/$slot", "${source.codec}|${source.bitrateKbps}|${source.loudnessDb ?: ""}").apply()
    }

    fun trackAudio(videoId: String, slot: String): TrackAudio? {
        if (!ready) return null
        val raw = info.getString("$videoId/$slot", null) ?: return null
        val parts = raw.split('|')
        return TrackAudio(parts[0], parts.getOrNull(1)?.toIntOrNull() ?: 0, parts.getOrNull(2)?.toDoubleOrNull())
    }

    /** Loudness for a song from whichever copy we've seen. */
    fun loudnessOf(videoId: String): Double? =
        (listOf("dl") + AudioQuality.entries.map { it.name }).firstNotNullOfOrNull { trackAudio(videoId, it)?.loudnessDb }

    // ---- service → UI ----

    internal fun publishRuntime(r: SoundRuntime) { _runtime.value = r }
    internal fun updateTrackGain(db: Float) = _runtime.update { it.copy(trackGainDb = db) }
    internal fun publishFormat(text: String?, details: NowPlayingAudio?) {
        _nowPlayingFormat.value = text
        _nowPlayingAudio.value = details
    }

    fun dbToLinear(db: Float): Float = 10f.pow(db / 20f)
}
