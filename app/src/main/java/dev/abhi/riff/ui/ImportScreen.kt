package dev.abhi.riff.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.abhi.riff.MainViewModel
import dev.abhi.riff.playback.PlaylistImport
import dev.abhi.riff.playback.PlaylistImport.Quality
import dev.abhi.riff.playback.PlaylistImport.State
import dev.abhi.riff.youtube.Track
import kotlinx.coroutines.launch

/** Full-screen "Import playlist": paste or share a link (or a song list), review matches, save. */
@Composable
fun ImportPlaylistScreen(vm: MainViewModel, prefill: String, onClose: () -> Unit, onOpenPlaylist: (String) -> Unit) {
    val state by PlaylistImport.state.collectAsStateWithLifecycle()
    var input by remember(prefill) { mutableStateOf(prefill) }
    var picking by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(prefill) { if (prefill.isNotBlank() && state is State.Idle) vm.startImport(prefill) }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(RiffBackground).statusBarsPadding().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Import playlist", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.weight(1f))
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Close", tint = Color.White) }
            }
            Spacer(Modifier.height(8.dp))
            when (val s = state) {
                State.Idle, is State.Failed -> {
                    Text(
                        "Paste or share a playlist link from JioSaavn, Spotify, Gaana, Apple Music or YouTube — or paste a list of songs, one \"Song – Artist\" per line. Encore reads only the song names and finds each one on YouTube Music.",
                        color = RiffMuted, style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(input, { input = it }, Modifier.fillMaxWidth().height(180.dp), placeholder = { Text("https://www.jiosaavn.com/featured/…") })
                    if (s is State.Failed) Text(s.message, color = Color(0xFFFF8A80), modifier = Modifier.padding(top = 8.dp))
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = { vm.startImport(input) }, enabled = input.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = RiffGreen, contentColor = Color.Black),
                    ) { Text("Find songs") }
                }
                is State.Reading -> Progress("Reading the ${s.service} playlist…", null)
                is State.Matching -> Progress("Finding ${s.total} songs from “${s.name}” on YouTube Music… ${s.done}/${s.total}", s.done.toFloat() / s.total.coerceAtLeast(1))
                is State.Ready -> Review(s, onPick = { picking = it }, onSave = { name -> vm.saveImport(name) })
                is State.Saved -> {
                    Text("Saved ${s.count} songs to “${s.name}”.", color = Color.White, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(
                            onClick = { onClose(); onOpenPlaylist(s.playlistId) },
                            colors = ButtonDefaults.buttonColors(containerColor = RiffGreen, contentColor = Color.Black),
                        ) { Text("Open playlist") }
                        TextButton(onClick = { PlaylistImport.reset(); input = "" }) { Text("Import another", color = RiffMuted) }
                    }
                }
            }
        }
    }
    val ready = state as? State.Ready
    val index = picking
    if (ready != null && index != null) {
        CandidatePicker(ready.matches[index].source, onDismiss = { picking = null }) { t ->
            PlaylistImport.choose(index, t)
            picking = null
        }
    }
}

@Composable
private fun Progress(text: String, fraction: Float?) {
    Column(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (fraction == null) CircularProgressIndicator(color = RiffGreen)
        else LinearProgressIndicator(progress = { fraction }, Modifier.fillMaxWidth(), color = RiffGreen)
        Spacer(Modifier.height(12.dp))
        Text(text, color = RiffMuted)
    }
}

@Composable
private fun Review(s: State.Ready, onPick: (Int) -> Unit, onSave: (String) -> Unit) {
    var name by remember(s.name) { mutableStateOf(s.name) }
    val good = s.matches.count { it.quality == Quality.GOOD }
    val unsure = s.matches.count { it.quality == Quality.UNSURE }
    val missing = s.matches.count { it.quality == Quality.MISSING }
    Text(
        "Matched $good of ${s.matches.size} from ${s.service}" +
            (if (unsure > 0) " · $unsure to check" else "") + (if (missing > 0) " · $missing not found" else ""),
        color = Color.White, fontWeight = FontWeight.Medium,
    )
    Text("Tap a song marked ? or ✗ to choose the right version.", color = RiffMuted, style = MaterialTheme.typography.bodySmall)
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Playlist name") })
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = { onSave(name) }, enabled = good + unsure > 0,
        colors = ButtonDefaults.buttonColors(containerColor = RiffGreen, contentColor = Color.Black),
    ) { Text("Save ${good + unsure} songs") }
    Spacer(Modifier.height(8.dp))
    LazyColumn {
        itemsIndexed(s.matches) { i, m ->
            Row(
                Modifier.fillMaxWidth().clickable { onPick(i) }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val (mark, color) = when (m.quality) {
                    Quality.GOOD -> "✓" to RiffGreen
                    Quality.UNSURE -> "?" to Color(0xFFFFD54F)
                    Quality.MISSING -> "✗" to Color(0xFFFF8A80)
                }
                Text(mark, color = color, fontWeight = FontWeight.Bold, modifier = Modifier.width(24.dp))
                if (m.track != null) Artwork(m.track?.thumbnailUrl, 44.dp) else Spacer(Modifier.size(44.dp).background(RiffSurface, RoundedCornerShape(4.dp)))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(m.source.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        m.track?.let { "${it.title} · ${it.artist}" } ?: m.source.artist.ifBlank { "Not found" },
                        color = RiffMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun CandidatePicker(source: PlaylistImport.Source, onDismiss: () -> Unit, onChoose: (Track) -> Unit) {
    var list by remember { mutableStateOf<List<Track>?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(source) { scope.launch { list = PlaylistImport.candidates(source) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        title = { Text("${source.title} · ${source.artist}", maxLines = 2) },
        text = {
            val l = list
            if (l == null) CircularProgressIndicator(color = RiffGreen)
            else if (l.isEmpty()) Text("Nothing found on YouTube Music.")
            else LazyColumn {
                itemsIndexed(l) { _, t ->
                    Row(Modifier.fillMaxWidth().clickable { onChoose(t) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Artwork(t.thumbnailUrl, 40.dp)
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${t.artist} · ${t.durationSec / 60}:${"%02d".format(t.durationSec % 60)}", style = MaterialTheme.typography.bodySmall, maxLines = 1)
                        }
                    }
                }
            }
        },
    )
}
