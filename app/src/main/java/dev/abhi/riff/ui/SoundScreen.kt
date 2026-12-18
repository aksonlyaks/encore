package dev.abhi.riff.ui

import androidx.compose.runtime.collectAsState
import android.content.ActivityNotFoundException
import android.content.Intent
import android.media.audiofx.AudioEffect
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.SurroundSound
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.abhi.riff.playback.EQ_BANDS_HZ
import dev.abhi.riff.playback.EQ_MAX_DB
import dev.abhi.riff.playback.EqPreset
import dev.abhi.riff.playback.Sound
import dev.abhi.riff.playback.StreamQuality
import dev.abhi.riff.youtube.AudioQuality
import kotlin.math.roundToInt

private val sliderColors @Composable get() = SliderDefaults.colors(
    thumbColor = Color.White, activeTrackColor = RiffGreen, inactiveTrackColor = Color.White.copy(alpha = 0.2f),
)

@Composable
fun SoundScreen(onBack: () -> Unit) {
    val config by Sound.config.collectAsStateWithLifecycle()
    val runtime by Sound.runtime.collectAsStateWithLifecycle()
    val format by Sound.nowPlayingFormat.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val panelLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    val systemPanel = remember(runtime.sessionId) {
        Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL)
            .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, runtime.sessionId)
            .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
            .putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
    }
    val hasSystemPanel = remember(systemPanel) {
        systemPanel.resolveActivity(context.packageManager) != null
    }

    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.padding(4.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
                }
                Text("Sound & quality", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
        }
        format?.let { f ->
            item {
                Text("Now playing: $f", color = RiffMuted, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp))
            }
        }

        // ---- Quality ----
        item { SectionHeader("Streaming quality") }
        items(StreamQuality.entries) { q ->
            RadioRow(q.label, q.detail, config.streamQuality == q) { Sound.setStreamQuality(q) }
        }
        item { SectionHeader("Download quality") }
        items(AudioQuality.entries) { q ->
            RadioRow(q.label, q.detail, config.downloadQuality == q) { Sound.setDownloadQuality(q) }
        }
        item { Hint("Applies to new downloads. Changing streaming quality takes effect from the next song.") }

        // ---- Equalizer ----
        item { SectionHeader("Equalizer") }
        item {
            SwitchRow(
                "Equalizer",
                when {
                    runtime.engine.isBlank() -> "Starts with playback"
                    runtime.tenBand -> "Encore 10-band with limiter"
                    else -> "${runtime.engine} (bands approximated)"
                },
                config.eqEnabled, Sound::setEqEnabled,
            )
        }
        item {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(EqPreset.entries) { p ->
                    FilterChip(
                        selected = config.eqEnabled && config.eqPreset == p,
                        onClick = { Sound.applyPreset(p) },
                        label = { Text(p.label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = RiffGreen, selectedLabelColor = Color.Black,
                        ),
                    )
                }
                if (config.eqPreset == null) {
                    item {
                        FilterChip(selected = config.eqEnabled, onClick = {}, label = { Text("Custom") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = RiffGreen, selectedLabelColor = Color.Black,
                            ))
                    }
                }
            }
        }
        itemsIndexed(EQ_BANDS_HZ.toList()) { i, hz ->
            val gain = config.eqGains[i]
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(if (hz >= 1000) "${hz / 1000}k" else "$hz", color = RiffMuted,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(40.dp))
                Slider(
                    value = gain, onValueChange = { Sound.setBand(i, (it * 2).roundToInt() / 2f) },
                    valueRange = -EQ_MAX_DB..EQ_MAX_DB, enabled = config.eqEnabled,
                    colors = sliderColors, modifier = Modifier.weight(1f),
                )
                Text(
                    (if (gain > 0) "+" else "") + (if (gain % 1f == 0f) gain.toInt().toString() else "%.1f".format(gain)) + " dB",
                    color = if (config.eqEnabled) Color.White else RiffMuted,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(56.dp).padding(start = 6.dp),
                )
            }
        }

        // ---- Effects ----
        item { SectionHeader("Effects") }
        item {
            LevelRow("Bass boost", if (runtime.bassSupported || runtime.engine.isBlank()) null else "Not supported on this phone",
                config.bassBoost, enabled = runtime.bassSupported, onChange = Sound::setBassBoost)
        }
        item {
            LevelRow("Surround", if (runtime.surroundSupported || runtime.engine.isBlank()) "Widens the stereo image" else "Not supported on this phone",
                config.surround, enabled = runtime.surroundSupported, onChange = Sound::setSurround)
        }
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Loudness boost", color = Color.White, modifier = Modifier.weight(1f))
                    Text("+${config.loudnessBoostDb.roundToInt()} dB", color = RiffMuted, style = MaterialTheme.typography.bodySmall)
                }
                Slider(config.loudnessBoostDb, { Sound.setLoudnessBoost(it.roundToInt().toFloat()) },
                    valueRange = 0f..10f, steps = 9, colors = sliderColors)
            }
        }
        item {
            SwitchRow(
                "Volume levelling",
                "Plays songs at a similar volume using YouTube's loudness data" +
                    (if (config.normalize && runtime.trackGainDb != 0f) " · this song ${"%+.1f".format(runtime.trackGainDb)} dB" else ""),
                config.normalize, Sound::setNormalize,
            )
        }
        item {
            SwitchRow("Spatial audio", "Android 13+ with supported headphones", config.spatial, Sound::setSpatial)
        }

        item { SectionHeader("Playback") }
        item {
            val lookup by dev.abhi.riff.playback.GenreResolver.enabled.collectAsState()
            SwitchRow(
                "Look up song genres",
                "Sends song title and artist to Apple's music catalogue and MusicBrainz to find each song's genre, for stats, mixes and radio. Off: only genre-mix plays get a genre.",
                lookup, dev.abhi.riff.playback.GenreResolver::setEnabled,
            )
        }
        item {
            val personal by dev.abhi.riff.account.TvPersonal.enabled.collectAsState()
            val last by dev.abhi.riff.account.TvPersonal.lastReport.collectAsState()
            SwitchRow(
                "Use my YouTube account for recommendations",
                "When signed in: songs you play for 10 s or more are added to your YouTube history, and radio asks your account for its personal mix, so YouTube's suggestions learn your taste like the official app. Off: nothing is sent to your account." +
                    (last?.let { "\n$it" } ?: ""),
                personal, dev.abhi.riff.account.TvPersonal::setEnabled,
            )
        }
        item {
            val carLyrics by dev.abhi.riff.playback.CarLyrics.enabled.collectAsState()
            SwitchRow(
                "Lyrics in car",
                "Shows the current lyric line on Android Auto's Now Playing screen, in place of the artist. Only for songs with synced lyrics. Reading while driving is distracting, so this is off by default.",
                carLyrics, dev.abhi.riff.playback.CarLyrics::setEnabled,
            )
        }
        item {
            val hide by dev.abhi.riff.youtube.ContentFilter.enabled.collectAsState()
            SwitchRow(
                "Hide non-music & kids content",
                "Keeps podcasts, interviews, long compilations and children's songs out of Home, mixes, radio and Android Auto. Search still shows everything.",
                hide, dev.abhi.riff.youtube.ContentFilter::setEnabled,
            )
        }
        item {
            SwitchRow(
                "Skip non-music sections",
                "Skips talking, intros and skits in music videos, using SponsorBlock community data (as in SmartTube)",
                config.skipNonMusic, Sound::setSkipNonMusic,
            )
        }
        item {
            SwitchRow("Also skip sponsors and self-promotion", "Same SponsorBlock data", config.skipSponsors, Sound::setSkipSponsors)
        }
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Smooth transitions", color = Color.White, modifier = Modifier.weight(1f))
                    Text(if (config.transitionFadeSec == 0) "Off" else "${config.transitionFadeSec} s",
                        color = RiffMuted, style = MaterialTheme.typography.bodySmall)
                }
                Text("Fades out the end of a song and fades in the next. Gapless playback is always on.",
                    color = RiffMuted, style = MaterialTheme.typography.bodySmall)
                Slider(config.transitionFadeSec.toFloat(), { Sound.setTransitionFade(it.roundToInt()) },
                    valueRange = 0f..12f, steps = 11, colors = sliderColors)
            }
        }
        item {
            TextButton(onClick = Sound::resetEffects, modifier = Modifier.padding(horizontal = 8.dp)) {
                Text("Reset equalizer and effects", color = RiffGreen)
            }
        }

        // ---- Phone effects ----
        item { SectionHeader("Phone sound effects") }
        item {
            Hint(
                "YouTube streams regular stereo, not Dolby Atmos tracks. If your phone has Dolby Atmos or its own " +
                    "sound effects, they already apply to Encore. Encore also shares its audio with apps like Wavelet.",
            )
        }
        if (hasSystemPanel) {
            item {
                LinkRow(Icons.Filled.SurroundSound, "Open phone sound effects", "Dolby, Dirac or your phone's own equalizer") {
                    try { panelLauncher.launch(systemPanel) } catch (_: ActivityNotFoundException) {}
                }
            }
        }
        item {
            LinkRow(Icons.Filled.Tune, "Open phone sound settings", "Find Dolby Atmos or Sound quality here") {
                try { context.startActivity(Intent(Settings.ACTION_SOUND_SETTINGS)) } catch (_: ActivityNotFoundException) {}
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, color = RiffMuted, style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
}

@Composable
private fun RadioRow(title: String, detail: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(8.dp))
        Column {
            Text(title, color = Color.White)
            Text(detail, color = RiffMuted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun SwitchRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White)
            Text(detail, color = RiffMuted, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked, onChange, colors = SwitchDefaults.colors(checkedTrackColor = RiffGreen))
    }
}

@Composable
private fun LevelRow(title: String, detail: String?, value: Float, enabled: Boolean, onChange: (Float) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = if (enabled) Color.White else RiffMuted, modifier = Modifier.weight(1f))
            Text("${(value * 100).roundToInt()}%", color = RiffMuted, style = MaterialTheme.typography.bodySmall)
        }
        detail?.let { Text(it, color = RiffMuted, style = MaterialTheme.typography.bodySmall) }
        Slider(value, onChange, enabled = enabled, colors = sliderColors)
    }
}

@Composable
private fun LinkRow(icon: ImageVector, title: String, detail: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = Color.White)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White)
            Text(detail, color = RiffMuted, style = MaterialTheme.typography.bodySmall)
        }
        Icon(Icons.AutoMirrored.Filled.OpenInNew, null, tint = RiffMuted)
    }
}
