package dev.abhi.riff.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.abhi.riff.LyricsUi
import dev.abhi.riff.PlayerConnection
import dev.abhi.riff.PlayerUiState
import dev.abhi.riff.playback.SleepTimer
import dev.abhi.riff.playback.Sound
import kotlinx.coroutines.delay

/** Player position that advances smoothly between the controller's periodic updates. */
@Composable
private fun rememberLivePosition(state: PlayerUiState): State<Long> {
    val pos = remember { mutableLongStateOf(state.positionMs) }
    LaunchedEffect(state.positionMs, state.isPlaying, state.nowPlaying?.mediaId) {
        val base = state.positionMs
        pos.longValue = base
        if (!state.isPlaying) return@LaunchedEffect
        val start = withFrameMillis { it }
        while (true) {
            withFrameMillis { now -> pos.longValue = base + (now - start) }
        }
    }
    return pos
}

// ---------------------------------------------------------------- Now Playing action row

@Composable
fun NowPlayingActions(
    state: PlayerUiState,
    lyrics: LyricsUi,
    onLyrics: () -> Unit,
    onSleep: () -> Unit,
    onInfo: () -> Unit,
) {
    val timer by SleepTimer.state.collectAsStateWithLifecycle()
    val livePos by rememberLivePosition(state)
    val currentLine by remember(lyrics) {
        derivedStateOf {
            val lines = (lyrics as? LyricsUi.Ready)?.lyrics?.synced ?: return@derivedStateOf null
            lines.lastOrNull { it.timeMs <= livePos + 300 }?.text?.takeIf { it.isNotBlank() } ?: lines.firstOrNull()?.text
        }
    }

    // Lyrics preview card: current line for synced lyrics.
    val ready = lyrics as? LyricsUi.Ready
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.08f))
            .clickable(onClick = onLyrics).padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Lyrics, null, tint = Color.White, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Lyrics", color = Color.White, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
        }
        Text(
            when {
                lyrics is LyricsUi.Loading -> "Looking for lyrics…"
                ready?.lyrics?.instrumental == true -> "Instrumental"
                currentLine != null -> currentLine!!
                ready?.lyrics?.plain != null -> ready.lyrics.plain.orEmpty().lineSequence().firstOrNull { it.isNotBlank() } ?: "Tap to read"
                lyrics is LyricsUi.None -> "No lyrics found for this song"
                lyrics is LyricsUi.Error -> "Couldn't load lyrics · tap to retry"
                else -> "Tap to open"
            },
            color = Color.White.copy(alpha = 0.85f), maxLines = 2, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = 4.dp),
        )
    }

    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
        var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
        LaunchedEffect(timer) { while (timer.endsAtMs != null) { now = System.currentTimeMillis(); delay(1000) } }
        val sleepLabel = when {
            timer.endOfTrack -> "End of song"
            timer.endsAtMs != null -> formatDuration(((timer.endsAtMs!! - now).coerceAtLeast(0)))
            else -> "Sleep timer"
        }
        ActionChip(Icons.Filled.Bedtime, sleepLabel, highlighted = timer.active, onClick = onSleep)
        ActionChip(Icons.Filled.Info, "Song info", highlighted = false, onClick = onInfo)
    }
}

@Composable
private fun ActionChip(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, highlighted: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = if (highlighted) RiffGreen else Color.White, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, color = if (highlighted) RiffGreen else Color.White, style = MaterialTheme.typography.labelLarge)
    }
}

// ---------------------------------------------------------------- Full-screen lyrics

@Composable
fun LyricsScreen(
    state: PlayerUiState,
    lyrics: LyricsUi,
    player: PlayerConnection,
    onClose: () -> Unit,
    onRetry: () -> Unit,
) {
    val np = state.nowPlaying
    Column(
        Modifier.fillMaxSize().background(RiffSurface).clickable(enabled = false) {}
            .statusBarsPadding().navigationBarsPadding(),
    ) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Filled.KeyboardArrowDown, "Close lyrics", tint = Color.White) }
            Column(Modifier.weight(1f)) {
                Text(np?.title.orEmpty(), color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(np?.artist.orEmpty(), color = RiffMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (lyrics) {
                is LyricsUi.Ready -> {
                    val synced = lyrics.lyrics.synced
                    when {
                        lyrics.lyrics.instrumental && synced == null -> Centered("♪ Instrumental ♪")
                        synced != null -> SyncedLyrics(synced, state, player)
                        else -> Text(
                            lyrics.lyrics.plain.orEmpty(), color = Color.White,
                            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                        )
                    }
                }
                is LyricsUi.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Color.White)
                }
                is LyricsUi.None -> Centered("No lyrics found for this song")
                is LyricsUi.Error -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(lyrics.message, color = RiffMuted)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = onRetry) { Text("Retry") }
                }
                LyricsUi.Idle -> Centered("Nothing playing")
            }
        }
        if (lyrics is LyricsUi.Ready) {
            Text(
                (if (lyrics.lyrics.synced != null) "Synced lyrics" else "Lyrics") + " from ${lyrics.lyrics.source}",
                color = RiffMuted, style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.fillMaxWidth().padding(12.dp),
            )
        }
    }
}

@Composable
private fun Centered(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, color = RiffMuted, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun SyncedLyrics(lines: List<dev.abhi.riff.youtube.LyricLine>, state: PlayerUiState, player: PlayerConnection) {
    val livePos by rememberLivePosition(state)
    val current by remember(lines) {
        derivedStateOf { lines.indexOfLast { it.timeMs <= livePos + 300 } }
    }
    val listState = rememberLazyListState()
    val dragged by listState.interactionSource.collectIsDraggedAsState()
    var lastUserScroll by remember { mutableLongStateOf(0L) }
    LaunchedEffect(dragged) { if (dragged) lastUserScroll = System.currentTimeMillis() }

    LaunchedEffect(current) {
        if (current >= 0 && System.currentTimeMillis() - lastUserScroll > 3000) {
            listState.animateScrollToItem((current - 2).coerceAtLeast(0))
        }
    }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        itemsIndexed(lines) { i, line ->
            val past = i < current
            Text(
                line.text.ifBlank { "♪" },
                color = when {
                    i == current -> Color.White
                    past -> Color.White.copy(alpha = 0.45f)
                    else -> Color.White.copy(alpha = 0.3f)
                },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
                    .clickable { player.seekTo(line.timeMs); lastUserScroll = 0L },
            )
        }
        item { Spacer(Modifier.height(200.dp)) }
    }
}

// ---------------------------------------------------------------- Sleep timer

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SleepTimerSheet(onDismiss: () -> Unit) {
    val timer by SleepTimer.state.collectAsStateWithLifecycle()
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = RiffSurface) {
        Text("Sleep timer", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 20.dp))
        Text("Music fades out and pauses.", color = RiffMuted, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        val options = listOf(5, 10, 15, 30, 45, 60, 90)
        options.forEach { min ->
            SheetRow(if (min < 60) "$min minutes" else if (min == 60) "1 hour" else "1 hour 30 minutes") {
                SleepTimer.start(min); onDismiss()
            }
        }
        SheetRow("End of this song", selected = timer.endOfTrack) { SleepTimer.endOfTrack(); onDismiss() }
        if (timer.active) {
            HorizontalDivider(color = Color.White.copy(alpha = 0.1f))
            SheetRow("Turn off timer", color = RiffGreen) { SleepTimer.cancel(); onDismiss() }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SheetRow(label: String, selected: Boolean = false, color: Color = Color.White, onClick: () -> Unit) {
    Text(
        label, color = if (selected) RiffGreen else color, style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
    )
}

// ---------------------------------------------------------------- Song info

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongInfoSheet(state: PlayerUiState, onDismiss: () -> Unit, onOpenSound: () -> Unit) {
    val np = state.nowPlaying ?: return
    val audio by Sound.nowPlayingAudio.collectAsStateWithLifecycle()
    val runtime by Sound.runtime.collectAsStateWithLifecycle()
    val config by Sound.config.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val a = audio?.takeIf { it.videoId == np.mediaId }
    val link = "https://music.youtube.com/watch?v=${np.mediaId}"

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = RiffSurface) {
        Column(Modifier.padding(horizontal = 20.dp).verticalScroll(rememberScrollState())) {
            Text(np.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(np.artist, color = RiffMuted)
            Spacer(Modifier.height(12.dp))
            val genreVersion by dev.abhi.riff.playback.GenreResolver.version.collectAsStateWithLifecycle()
            val genre = remember(np.mediaId, genreVersion) {
                dev.abhi.riff.playback.GenreResolver.nameOf(dev.abhi.riff.playback.GenreResolver.cached(np.mediaId, np.artist))
            }
            InfoRow("Genre", genre ?: "Not known yet")
            InfoRow("Length", formatDuration(state.durationMs))
            InfoRow("Source", a?.tier ?: "—")
            InfoRow("Format", a?.codec ?: "—")
            InfoRow("Bitrate", a?.kbps?.let { "$it kbps" } ?: "—")
            InfoRow("Sample rate", a?.sampleRateHz?.let { "${it / 1000.0} kHz".replace(".0 ", " ") } ?: "—")
            InfoRow("Channels", a?.channels?.let { if (it == 2) "Stereo" else if (it == 1) "Mono" else "$it" } ?: "—")
            InfoRow(
                "Loudness",
                a?.loudnessDb?.let { "%+.1f dB vs YouTube reference".format(it) } ?: "Not reported",
            )
            if (config.normalize && runtime.trackGainDb != 0f) {
                InfoRow("Levelling", "%+.1f dB applied".format(runtime.trackGainDb))
            }
            InfoRow("Video ID", np.mediaId)
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    try { context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(link))) } catch (_: ActivityNotFoundException) {}
                }) { Text("Open in YouTube") }
                OutlinedButton(onClick = {
                    context.startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND).setType("text/plain")
                                .putExtra(Intent.EXTRA_TEXT, "${np.title} — ${np.artist}\n$link"),
                            "Share song",
                        ),
                    )
                }) { Text("Share") }
            }
            Row(
                Modifier.fillMaxWidth().clickable { onDismiss(); onOpenSound() }.padding(vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.GraphicEq, null, tint = Color.White)
                Spacer(Modifier.width(12.dp))
                Text("Sound & quality settings", color = Color.White)
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(label, color = RiffMuted, modifier = Modifier.width(110.dp))
        Text(value, color = Color.White, modifier = Modifier.weight(1f))
    }
}
