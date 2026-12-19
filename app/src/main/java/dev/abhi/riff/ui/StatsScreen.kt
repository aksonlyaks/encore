package dev.abhi.riff.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.abhi.riff.MainViewModel
import dev.abhi.riff.library.Library
import dev.abhi.riff.playback.DriveDetector
import dev.abhi.riff.playback.Taste
import kotlinx.coroutines.launch

/** Settings row → listening stats. */
@Composable
fun StatsRow(onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.BarChart, null, tint = Color.White)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text("Listening stats & taste profile", color = Color.White)
            Text("Top songs and artists, and what shapes your mixes", color = RiffMuted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Settings row → pick which Bluetooth device is the car. */
@Composable
fun CarDetectionRow() {
    val context = LocalContext.current
    val cars by DriveDetector.cars.collectAsStateWithLifecycle()
    val driving by DriveDetector.driving.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    val askBt = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) open = true }
    Row(
        Modifier.fillMaxWidth().clickable {
            if (DriveDetector.hasBluetoothPermission(context)) open = true
            else if (Build.VERSION.SDK_INT >= 31) askBt.launch(Manifest.permission.BLUETOOTH_CONNECT)
        }.padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.DirectionsCar, null, tint = if (driving) RiffGreen else Color.White)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text("My car", color = Color.White)
            Text(
                when {
                    driving -> "In the car now: Home shows a Drive mix"
                    cars.isEmpty() -> "Android Auto is detected automatically. Pick your car's Bluetooth to detect it without Auto."
                    else -> "${cars.size} device(s) marked as your car"
                },
                color = RiffMuted, style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    if (open) {
        val devices = remember { DriveDetector.pairedDevices(context) }
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text("Which is your car?") },
            text = {
                if (devices.isEmpty()) Text("No paired Bluetooth devices found.")
                else LazyColumn {
                    itemsIndexed(devices) { _, d ->
                        Row(
                            Modifier.fillMaxWidth().clickable { DriveDetector.setCar(d.address, d.address !in cars) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = d.address in cars, onCheckedChange = { DriveDetector.setCar(d.address, it) })
                            Text(d.name)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Done") } },
        )
    }
}

@Composable
fun StatsScreen(vm: MainViewModel, onBack: () -> Unit) {
    var period by remember { mutableStateOf(Taste.Period.MONTH) }
    var stats by remember { mutableStateOf<Taste.Stats?>(null) }
    var profile by remember { mutableStateOf<Taste.Profile?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var confirmReset by remember { mutableStateOf(false) }
    val events by Library.dao.playEventCount().collectAsStateWithLifecycle(initialValue = 0)
    val fromSaavn by Library.importedCount("jiosaavn").collectAsStateWithLifecycle(initialValue = 0)
    val fromAmazon by Library.importedCount("amazon").collectAsStateWithLifecycle(initialValue = 0)
    val scope = rememberCoroutineScope()
    val player by vm.player.state.collectAsStateWithLifecycle()

    LaunchedEffect(period, reload) {
        stats = null
        stats = runCatching { Taste.stats(period) }.getOrNull()
        Taste.invalidate()
        profile = runCatching { Taste.profile() }.getOrNull()
    }

    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.padding(4.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
                }
                Text("Your listening", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
        }
        if (fromSaavn + fromAmazon > 0) item {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Includes", color = RiffMuted, style = MaterialTheme.typography.bodySmall)
                if (fromSaavn > 0) { Spacer(Modifier.width(6.dp)); SourceBadge("jiosaavn"); Text(" $fromSaavn", color = RiffMuted, style = MaterialTheme.typography.bodySmall) }
                if (fromAmazon > 0) { Spacer(Modifier.width(8.dp)); SourceBadge("amazon"); Text(" $fromAmazon", color = RiffMuted, style = MaterialTheme.typography.bodySmall) }
                Text(" imported plays", color = RiffMuted, style = MaterialTheme.typography.bodySmall)
            }
        }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Taste.Period.entries.forEach { p ->
                    FilterChip(selected = p == period, onClick = { period = p }, label = { Text(p.label) })
                }
            }
        }

        val s = stats
        if (s == null) {
            item { Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
        } else if (s.plays == 0) {
            item {
                Text(
                    "Nothing yet for ${s.period.label.lowercase()}. Stats start from this version: play some music and come back.",
                    color = RiffMuted, modifier = Modifier.padding(16.dp),
                )
            }
        } else {
            item {
                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatTile("${s.minutes}", "minutes", Modifier.weight(1f))
                    StatTile("${s.plays}", "songs played", Modifier.weight(1f))
                    StatTile("${s.streakDays}", if (s.streakDays == 1) "day streak" else "day streak", Modifier.weight(1f))
                }
            }
            item { SectionHeader("When you listen") }
            item { HourChart(s.byHour) }

            if (s.topArtists.isNotEmpty()) {
                item { SectionHeader("Top artists") }
                itemsIndexed(s.topArtists.take(10), key = { _, a -> "a-" + a.artist }) { i, a ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${i + 1}", color = RiffMuted, modifier = Modifier.width(28.dp))
                        Artwork(a.thumbnailUrl, 44.dp, shape = CircleShape)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(a.artist, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${a.plays} plays · ${a.listenedMs / 60_000} min", color = RiffMuted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            if (s.topTracks.isNotEmpty()) {
                item { SectionHeader("Top songs") }
                val tracks = s.topTracks.map { it.toTrack() }
                itemsIndexed(s.topTracks.take(20), key = { _, t -> "t-" + t.videoId }) { i, t ->
                    TrackRow(tracks[i], player.nowPlaying?.mediaId == t.videoId, { vm.play(tracks, i) }, vm.trackActions, index = i)
                }
            }
            if (s.topGenres.isNotEmpty()) {
                item { SectionHeader("Top genres") }
                item {
                    Text(
                        s.topGenres.joinToString("  ·  ") { "${it.label} (${it.plays})" } + "\nFrom songs played via genre mixes.",
                        color = RiffMuted, modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
            }
            if (s.forgotten.isNotEmpty()) {
                item { SectionHeader("You used to love") }
                val tracks = s.forgotten.map { it.toTrack() }
                item {
                    androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        itemsIndexed(tracks, key = { _, t -> "f-" + t.videoId }) { i, t ->
                            ShelfCard(t.title, t.artist, t.thumbnailUrl) { vm.play(tracks, i) }
                        }
                    }
                }
            }
        }

        item { SectionHeader("Taste profile") }
        item {
            val p = profile
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).background(RiffSurface, RoundedCornerShape(12.dp)).padding(16.dp)) {
                Text(
                    when {
                        p == null -> "…"
                        p.isEmpty -> "Not enough listening yet. After a few songs, this summary starts shaping For right now, Quick picks and AI mixes."
                        else -> p.summary()
                    },
                    color = Color.White, style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Built on this phone from the last 90 days ($events listens recorded). When AI mixes use Gemini or Claude, " +
                        "only this text is sent, never your history.",
                    color = RiffMuted, style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        item {
            TextButton(onClick = { confirmReset = true }, modifier = Modifier.padding(8.dp)) { Text("Reset stats & profile") }
        }
        item { CarDetectionRow() }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset listening stats?") },
            text = { Text("Deletes every recorded listen on this phone. Your liked songs, playlists and history stay.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    scope.launch { Taste.reset(); reload++ }
                }) { Text("Reset") }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun StatTile(value: String, label: String, modifier: Modifier = Modifier) {
    Column(modifier.background(RiffSurface, RoundedCornerShape(12.dp)).padding(12.dp)) {
        Text(value, color = RiffGreen, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(label, color = RiffMuted, style = MaterialTheme.typography.bodySmall)
    }
}

/** 24 bars, one per hour of the day. */
@Composable
private fun HourChart(hours: List<dev.abhi.riff.library.HourCount>) {
    val byHour = IntArray(24).also { a -> hours.forEach { if (it.hour in 0..23) a[it.hour] = it.plays } }
    val max = (byHour.maxOrNull() ?: 0).coerceAtLeast(1)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().height(90.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            byHour.forEach { v ->
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.BottomCenter) {
                    Box(
                        Modifier.fillMaxWidth()
                            .fillMaxHeight((v.toFloat() / max).coerceAtLeast(0.03f))
                            .background(if (v == max && v > 0) RiffGreen else RiffGreen.copy(alpha = 0.45f), RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp)),
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            listOf("12a", "6a", "12p", "6p", "").forEach {
                Text(it, color = RiffMuted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
            }
        }
    }
    Spacer(Modifier.size(4.dp))
}
