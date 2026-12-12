package dev.abhi.riff.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.abhi.riff.AiEngine
import dev.abhi.riff.AiMix
import dev.abhi.riff.Loadable
import dev.abhi.riff.MainViewModel
import dev.abhi.riff.youtube.Genre
import dev.abhi.riff.youtube.Genres
import dev.abhi.riff.youtube.MusicCollection
import kotlinx.coroutines.launch

private val aiSuggestions = listOf(
    "Chill Punjabi for a night drive",
    "90s Bollywood romance",
    "Lo-fi to focus at work",
    "High energy gym hip-hop",
    "Monsoon evening Arijit vibes",
    "Sufi for a quiet Sunday",
)

/** Home: the "Make me a mix" card and the genre tiles. */
@Composable
fun AiMixCard(onOpen: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF7358FF), Color(0xFFDC148C))))
            .clickable(onClick = onOpen)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.AutoAwesome, null, tint = Color.White, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("Make me a mix", color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            Text("Describe a mood, genre or moment", color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
fun GenreTiles(onOpen: (Genre) -> Unit) {
    // Two staggered rows that scroll together.
    val rows = Genres.all.withIndex().partition { it.index % 2 == 0 }.toList().map { p -> p.map { it.value } }
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(rows[0].indices.toList()) { i ->
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                GenreTile(rows[0][i], onOpen)
                rows[1].getOrNull(i)?.let { GenreTile(it, onOpen) }
            }
        }
    }
}

@Composable
private fun GenreTile(genre: Genre, onOpen: (Genre) -> Unit) {
    val c = Color(genre.color)
    Box(
        Modifier
            .size(width = 150.dp, height = 72.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Brush.linearGradient(listOf(c, c.copy(alpha = 0.55f))))
            .clickable { onOpen(genre) }
            .padding(12.dp),
    ) {
        Text(genre.name, color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
fun GenreScreen(genreId: String, vm: MainViewModel, onBack: () -> Unit, onOpen: (MusicCollection) -> Unit, onAi: (String) -> Unit) {
    val genre = remember(genreId) { Genres.byId(genreId) } ?: return
    val playlists by remember(genreId) { vm.genrePlaylists(genre) }.collectAsStateWithLifecycle()
    val mixLoading by vm.genreMixLoading.collectAsStateWithLifecycle()
    val c = Color(genre.color)

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Column(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(c, RiffBackground)))
                    .statusBarsPadding()
                    .padding(bottom = 8.dp),
            ) {
                IconButton(onClick = onBack, modifier = Modifier.padding(4.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
                }
                Text(
                    genre.name, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 16.dp, top = 24.dp, bottom = 16.dp),
                )
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { vm.playGenreMix(genre) },
                        colors = ButtonDefaults.buttonColors(containerColor = RiffGreen),
                        enabled = mixLoading == null,
                    ) {
                        if (mixLoading == genre.id) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.Black)
                        else Icon(Icons.Filled.Shuffle, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Play ${genre.name} Mix")
                    }
                    OutlinedButton(onClick = { onAi("Best ${genre.name} songs") }) {
                        Icon(Icons.Filled.AutoAwesome, null, tint = Color.White)
                        Spacer(Modifier.width(6.dp))
                        Text("AI mix", color = Color.White)
                    }
                }
            }
        }
        item { SectionHeader("Playlists") }
        when (val p = playlists) {
            Loadable.Loading -> item {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            is Loadable.Failed -> item { Text("Couldn't load playlists: ${p.message}", color = RiffMuted, modifier = Modifier.padding(16.dp)) }
            is Loadable.Ready -> {
                if (p.value.isEmpty()) item { Text("No playlists found.", color = RiffMuted, modifier = Modifier.padding(16.dp)) }
                items(p.value.chunked(2)) { pair ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        pair.forEach { item -> ShelfCard(item.title, item.subtitle, item.thumbnailUrl) { onOpen(item) } }
                        if (pair.size == 1) Spacer(Modifier.width(140.dp))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiMixScreen(vm: MainViewModel, initial: String?, onBack: () -> Unit, onSettings: () -> Unit) {
    val ai by vm.ai.collectAsStateWithLifecycle()
    val settings by AiMix.settings.collectAsStateWithLifecycle()
    val player by vm.player.state.collectAsStateWithLifecycle()
    var prompt by rememberSaveable { mutableStateOf(initial.orEmpty()) }
    val engine = settings.effective

    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.padding(4.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
                }
                Text("Make me a mix", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, "AI settings", tint = RiffMuted) }
            }
        }
        item {
            OutlinedTextField(
                value = prompt, onValueChange = { prompt = it },
                placeholder = { Text("e.g. chill Punjabi for a night drive") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                minLines = 2,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { vm.aiMix(prompt) }),
            )
            Text(
                "Using ${engine.label}" + if (engine == AiEngine.ON_DEVICE) " · add a Gemini or Claude key in settings for smarter picks" else "",
                color = RiffMuted, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).clickable(onClick = onSettings),
            )
        }
        item {
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                aiSuggestions.forEach { s ->
                    Text(
                        s, color = Color.White, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(RiffSurface)
                            .clickable { prompt = s; vm.aiMix(s) }.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
        item {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = { vm.aiMix(prompt) }, enabled = prompt.isNotBlank() && !ai.running,
                    colors = ButtonDefaults.buttonColors(containerColor = RiffGreen),
                ) {
                    Icon(Icons.Filled.AutoAwesome, null); Spacer(Modifier.width(8.dp)); Text("Create and play")
                }
                if (ai.running) {
                    Spacer(Modifier.width(12.dp))
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(ai.status.orEmpty(), color = RiffMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = vm::cancelAi) { Text("Cancel") }
                }
            }
        }
        ai.result?.let { r ->
            item {
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(r.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("${r.tracks.size} songs · by ${r.engine.label}", color = RiffMuted, style = MaterialTheme.typography.bodySmall)
                    }
                    IconButton(onClick = { vm.saveCopy(r.title, r.tracks) }) {
                        Icon(Icons.AutoMirrored.Filled.PlaylistAdd, "Save as playlist", tint = Color.White)
                    }
                    IconButton(onClick = { vm.play(r.tracks, 0) }) { Icon(Icons.Filled.PlayArrow, "Play", tint = Color.White) }
                }
                r.note?.let { Text(it, color = RiffMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp)) }
                Spacer(Modifier.height(8.dp))
            }
            itemsIndexed(r.tracks, key = { _, t -> "ai-" + t.videoId }) { i, t ->
                TrackRow(t, t.videoId == player.nowPlaying?.mediaId, { vm.play(r.tracks, i) }, vm.trackActions)
            }
        }
    }
}

@Composable
fun AiSettingsScreen(onBack: () -> Unit) {
    val settings by AiMix.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var keyInput by remember(settings.engine) { mutableStateOf("") }
    var modelInput by remember(settings.engine) { mutableStateOf(settings.models[settings.engine].orEmpty()) }
    var testResult by remember(settings.engine) { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.padding(4.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
            }
            Text("AI mixes", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
        AiEngine.entries.forEach { e ->
            Row(
                Modifier.fillMaxWidth().selectable(settings.engine == e, role = Role.RadioButton) { AiMix.setEngine(e) }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = settings.engine == e, onClick = null, modifier = Modifier.padding(8.dp))
                Column {
                    Text(e.label + if (e in settings.keyed) " · key saved" else "", color = Color.White)
                    Text(e.detail, color = RiffMuted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        val e = settings.engine
        if (e != AiEngine.ON_DEVICE) {
            SectionHeader("${e.label} key")
            Text(
                if (e == AiEngine.GEMINI) "Get a key at aistudio.google.com → Get API key." else "Get a key at console.anthropic.com → API keys.",
                color = RiffMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp),
            )
            OutlinedTextField(
                value = keyInput, onValueChange = { keyInput = it },
                placeholder = { Text(if (e in settings.keyed) "Saved · paste to replace" else "Paste API key") },
                visualTransformation = PasswordVisualTransformation(), singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            )
            OutlinedTextField(
                value = modelInput, onValueChange = { modelInput = it },
                label = { Text("Model") }, placeholder = { Text(e.defaultModel) }, singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = {
                    if (keyInput.isNotBlank()) AiMix.setKey(e, keyInput)
                    AiMix.setModel(e, modelInput)
                    keyInput = ""
                    testResult = "Saved"
                }) { Text("Save") }
                OutlinedButton(onClick = { scope.launch { testResult = "Testing…"; testResult = AiMix.test(e) } }, enabled = e in settings.keyed) {
                    Text("Test", color = Color.White)
                }
                if (e in settings.keyed) TextButton(onClick = { AiMix.setKey(e, null); testResult = "Key removed" }) { Text("Remove key") }
            }
            testResult?.let { Text(it, color = RiffMuted, modifier = Modifier.padding(horizontal = 16.dp)) }
            Text(
                "Keys are encrypted with the Android Keystore. Only your prompt and up to 15 artists you play most are sent.",
                color = RiffMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(16.dp),
            )
        }
    }
}
