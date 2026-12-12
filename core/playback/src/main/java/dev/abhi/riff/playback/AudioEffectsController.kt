package dev.abhi.riff.playback

import android.content.Context
import android.content.Intent
import android.media.audiofx.AudioEffect
import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Virtualizer
import android.os.Build
import android.util.Log
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Applies [Sound.config] to the player's audio session.
 *
 * Android 9+: one DynamicsProcessing effect does the 10-band EQ, volume levelling, loudness boost
 * and a limiter (so boosts never clip). Older phones fall back to the platform Equalizer
 * (interpolated onto its bands) plus LoudnessEnhancer, with negative gain applied as volume.
 * Bass boost and surround use the platform effects where the phone supports them.
 *
 * The session is also announced to the system, so Dolby / Wavelet / OEM sound apps can attach.
 */
@OptIn(UnstableApi::class)
class AudioEffectsController(
    private val context: Context,
    private val player: ExoPlayer,
    private val scope: CoroutineScope,
) : Player.Listener, AnalyticsListener {

    private var sessionId = C.AUDIO_SESSION_ID_UNSET
    private var dynamics: DynamicsProcessing? = null
    private var equalizer: Equalizer? = null
    private var loudness: LoudnessEnhancer? = null
    private var bass: BassBoost? = null
    private var surround: Virtualizer? = null
    private var trackGainDb = 0f
    private var baseVolume = 1f
    private var fade = 1f
    private var lastInputFormat: Format? = null
    private val jobs = mutableListOf<Job>()

    fun start() {
        player.addListener(this)
        player.addAnalyticsListener(this)
        attach(player.audioSessionId)
        jobs += scope.launch { Sound.config.collect { apply(it) } }
        jobs += scope.launch {
            Sound.config.map { it.spatial }.distinctUntilChanged().collect(::applySpatial)
        }
        refreshTrackGain()
    }

    fun release() {
        jobs.forEach { it.cancel() }
        player.removeListener(this)
        player.removeAnalyticsListener(this)
        detach()
    }

    // ---- session lifecycle ----

    override fun onAudioSessionIdChanged(audioSessionId: Int) {
        if (audioSessionId != sessionId) {
            detach()
            attach(audioSessionId)
            apply(Sound.config.value)
        }
    }

    private fun attach(id: Int) {
        if (id == C.AUDIO_SESSION_ID_UNSET || id == 0) return
        sessionId = id
        var engine = "Phone equalizer"
        var tenBand = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            dynamics = runCatching { createDynamics(id) }
                .onFailure { Log.w(TAG, "DynamicsProcessing unavailable", it) }.getOrNull()
            if (dynamics != null) { engine = "Encore 10-band"; tenBand = true }
        }
        if (dynamics == null) {
            equalizer = runCatching { Equalizer(0, id) }.onFailure { Log.w(TAG, "Equalizer unavailable", it) }.getOrNull()
            loudness = runCatching { LoudnessEnhancer(id) }.getOrNull()
            if (equalizer == null) engine = "Not available"
        }
        bass = runCatching { BassBoost(0, id).takeIf { it.strengthSupported } }.getOrNull()
        surround = runCatching { Virtualizer(0, id).takeIf { it.strengthSupported } }.getOrNull()
        Sound.publishRuntime(
            SoundRuntime(
                sessionId = id, engine = engine, tenBand = tenBand,
                bassSupported = bass != null, surroundSupported = surround != null, trackGainDb = trackGainDb,
            ),
        )
        broadcast(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
    }

    private fun detach() {
        if (sessionId == C.AUDIO_SESSION_ID_UNSET) return
        broadcast(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
        listOfNotNull(dynamics, equalizer, loudness, bass, surround).forEach { runCatching { it.release() } }
        dynamics = null; equalizer = null; loudness = null; bass = null; surround = null
        sessionId = C.AUDIO_SESSION_ID_UNSET
    }

    /** Lets Dolby, Wavelet and OEM sound-effect apps attach to Riff's audio. */
    private fun broadcast(action: String) {
        runCatching {
            context.sendBroadcast(
                Intent(action)
                    .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
                    .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
                    .putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC),
            )
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun createDynamics(id: Int): DynamicsProcessing {
        val config = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            /* channelCount = */ 2,
            /* preEqInUse = */ true, EQ_BANDS_HZ.size,
            /* mbcInUse = */ false, 0,
            /* postEqInUse = */ false, 0,
            /* limiterInUse = */ true,
        ).build()
        return DynamicsProcessing(0, id, config).apply {
            setLimiterAllChannelsTo(
                DynamicsProcessing.Limiter(
                    /* inUse = */ true, /* enabled = */ true, /* linkGroup = */ 0,
                    /* attackTime = */ 1f, /* releaseTime = */ 60f,
                    /* ratio = */ 10f, /* threshold = */ -1f, /* postGain = */ 0f,
                ),
            )
            enabled = true
        }
    }

    // ---- applying settings ----

    private fun apply(c: SoundConfig) {
        val eqGains = if (c.eqEnabled) c.eqGains else List(EQ_BANDS_HZ.size) { 0f }
        val levelling = if (c.normalize) trackGainDb else 0f
        val totalGain = levelling + c.loudnessBoostDb

        val dp = dynamics
        if (dp != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                eqGains.forEachIndexed { i, g ->
                    dp.setPreEqBandAllChannelsTo(i, DynamicsProcessing.EqBand(true, bandCutoff(i), g))
                }
                // Positive EQ bands add energy; pull the input down by part of the peak boost so the
                // limiter has less work, then add levelling and loudness boost.
                val preamp = -(eqGains.maxOrNull() ?: 0f).coerceAtLeast(0f) * 0.5f
                dp.setInputGainAllChannelsTo(totalGain + preamp)
            }.onFailure { Log.w(TAG, "DynamicsProcessing apply failed", it) }
            setBaseVolume(1f)
        } else {
            equalizer?.let { eq ->
                runCatching {
                    eq.enabled = c.eqEnabled
                    val range = eq.bandLevelRange // millibels
                    for (band in 0 until eq.numberOfBands) {
                        val hz = eq.getCenterFreq(band.toShort()) / 1000f
                        val mb = (interpolate(eqGains, hz) * 100).roundToInt()
                            .coerceIn(range[0].toInt(), range[1].toInt())
                        eq.setBandLevel(band.toShort(), mb.toShort())
                    }
                }.onFailure { Log.w(TAG, "Equalizer apply failed", it) }
            }
            // LoudnessEnhancer only boosts; cut with player volume.
            loudness?.let { le ->
                runCatching {
                    val boost = totalGain.coerceAtLeast(0f)
                    le.setTargetGain((boost * 100).roundToInt())
                    le.enabled = boost > 0f
                }
            }
            setBaseVolume(if (totalGain < 0f) Sound.dbToLinear(totalGain) else 1f)
        }

        bass?.let { b ->
            runCatching {
                b.setStrength((c.bassBoost * 1000).roundToInt().toShort())
                b.enabled = c.bassBoost > 0f
            }
        }
        surround?.let { v ->
            runCatching {
                v.setStrength((c.surround * 1000).roundToInt().toShort())
                v.enabled = c.surround > 0f
            }
        }
    }

    private fun setBaseVolume(v: Float) {
        baseVolume = v
        player.volume = baseVolume * fade
    }

    /** Fade multiplier from [PlaybackFader] (transitions, sleep timer). */
    fun setFade(f: Float) {
        val clamped = f.coerceIn(0f, 1f)
        if (kotlin.math.abs(clamped - fade) < 0.005f && !(clamped == 1f && fade != 1f)) return
        fade = clamped
        player.volume = baseVolume * fade
    }

    private fun applySpatial(on: Boolean) {
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .setSpatializationBehavior(if (on) C.SPATIALIZATION_BEHAVIOR_AUTO else C.SPATIALIZATION_BEHAVIOR_NEVER)
                .build(),
            /* handleAudioFocus = */ true,
        )
    }

    /** Upper edge of reference band [i]: geometric midpoint to the next band. */
    private fun bandCutoff(i: Int): Float =
        if (i == EQ_BANDS_HZ.lastIndex) 20000f
        else kotlin.math.sqrt(EQ_BANDS_HZ[i].toFloat() * EQ_BANDS_HZ[i + 1])

    /** Gain at [hz] by log-frequency interpolation between the reference bands. */
    private fun interpolate(gains: List<Float>, hz: Float): Float {
        if (hz <= EQ_BANDS_HZ.first()) return gains.first()
        if (hz >= EQ_BANDS_HZ.last()) return gains.last()
        val i = EQ_BANDS_HZ.indexOfLast { it <= hz }
        val lo = EQ_BANDS_HZ[i].toFloat(); val hi = EQ_BANDS_HZ[i + 1].toFloat()
        val t = (ln(hz) - ln(lo)) / (ln(hi) - ln(lo))
        return gains[i] + (gains[i + 1] - gains[i]) * t
    }

    // ---- per-track levelling + format readout ----

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        lastInputFormat = null
        refreshTrackGain()
        publishFormat()
    }

    /** Called by the pipeline when a stream URL resolves (we may now know its loudness). */
    fun onTrackResolved(videoId: String) {
        if (player.currentMediaItem?.mediaId == videoId) {
            refreshTrackGain()
            publishFormat()
        }
    }

    /**
     * YouTube reports how much louder than its reference a song is; turn loud songs down by that
     * amount (as YouTube does), and lift quiet ones a little — the limiter keeps that clean.
     */
    private fun refreshTrackGain() {
        val id = player.currentMediaItem?.mediaId
        val loud = id?.let(Sound::loudnessOf)
        val maxLift = if (dynamics != null) 4f else 0f
        trackGainDb = loud?.let { (-it).toFloat().coerceIn(-12f, maxLift) } ?: 0f
        Sound.updateTrackGain(trackGainDb)
        apply(Sound.config.value)
    }

    override fun onAudioInputFormatChanged(
        eventTime: AnalyticsListener.EventTime,
        format: Format,
        decoderReuseEvaluation: DecoderReuseEvaluation?,
    ) {
        lastInputFormat = format
        publishFormat()
    }

    private fun publishFormat() {
        val id = player.currentMediaItem?.mediaId
        if (id.isNullOrBlank()) { Sound.publishFormat(null, null); return }
        val downloaded = AudioPipeline.isFullyDownloaded(id)
        val stored = Sound.trackAudio(id, if (downloaded) "dl" else Sound.effectiveStreamQuality().name)
        val f = lastInputFormat
        val codec = when (f?.sampleMimeType) {
            "audio/opus" -> "Opus"
            "audio/mp4a-latm" -> "AAC"
            "audio/vorbis" -> "Vorbis"
            null -> stored?.codec
            else -> f.sampleMimeType?.substringAfter('/')?.uppercase()
        }
        val kbps = stored?.kbps?.takeIf { it > 0 }
            ?: f?.let { if (it.averageBitrate > 0) it.averageBitrate / 1000 else if (it.bitrate > 0) it.bitrate / 1000 else null }
        val khz = f?.sampleRate?.takeIf { it > 0 }?.let { "${(it / 1000.0).let { k -> if (k % 1.0 == 0.0) k.toInt() else k }} kHz" }
        val parts = listOfNotNull(
            codec,
            kbps?.let { "$it kbps" },
            khz,
            if (downloaded) "Downloaded" else null,
        )
        val tier = if (downloaded) "Downloaded"
        else "Streaming · ${Sound.effectiveStreamQuality().label}"
        Sound.publishFormat(
            parts.takeIf { it.isNotEmpty() }?.joinToString(" · "),
            NowPlayingAudio(
                videoId = id, codec = codec, kbps = kbps,
                sampleRateHz = f?.sampleRate?.takeIf { it > 0 }, channels = f?.channelCount?.takeIf { it > 0 },
                downloaded = downloaded, tier = tier, loudnessDb = Sound.loudnessOf(id),
            ),
        )
    }

    private companion object { const val TAG = "AudioEffects" }
}
