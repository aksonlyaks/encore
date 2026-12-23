package dev.abhi.riff.ui

import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.abhi.riff.MainViewModel
import dev.abhi.riff.SearchHistory
import dev.abhi.riff.playback.ArtworkProvider
import dev.abhi.riff.youtube.Genre
import dev.abhi.riff.youtube.Genres

/** Mic button for the search bar: Android's speech recogniser fills in the query. */
@Composable
fun VoiceSearchButton(tint: Color, onResult: (String) -> Unit) {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let(onResult)
    }
    IconButton(onClick = {
        runCatching {
            launcher.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PROMPT, "Say a song, artist or album"))
        }
    }) { Icon(Icons.Filled.Mic, "Voice search", tint = tint) }
}

/** What Search shows before anything is typed: recent searches, trending, and a Browse all grid. */
@Composable
fun SearchHome(vm: MainViewModel, onSearch: (String) -> Unit, onOpenGenre: (String) -> Unit) {
    val recent by SearchHistory.entries.collectAsStateWithLifecycle()
    val home by vm.home.collectAsStateWithLifecycle()
    val player by vm.player.state.collectAsStateWithLifecycle()
    var showAll by remember { mutableStateOf(false) }
    val trending = home.charts.take(5)

    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        if (recent.isNotEmpty()) {
            item {
                HeaderRow("Recent searches", if (recent.size > 3) (if (showAll) "Show less" else "See all") else null) { showAll = !showAll }
            }
            items(if (showAll) recent else recent.take(3), key = { "r-" + it.query + it.label }) { e ->
                Row(
                    Modifier.fillMaxWidth().clickable { onSearch(e.query) }.padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (e.thumb != null) Artwork(e.thumb, 48.dp)
                    else Box(Modifier.width(48.dp).aspectRatio(1f).clip(RoundedCornerShape(4.dp)).background(RiffSurface), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Search, null, tint = RiffMuted)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(e.label, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                        Text(e.subtitle, color = RiffMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                    }
                    IconButton(onClick = { SearchHistory.remove(e) }) { Icon(Icons.Filled.Close, "Remove", tint = RiffMuted) }
                }
            }
            if (showAll) item {
                TextButton(onClick = { SearchHistory.clear(); showAll = false }, modifier = Modifier.padding(start = 8.dp)) {
                    Text("Clear recent searches", color = RiffMuted)
                }
            }
        }
        if (trending.isNotEmpty()) {
            item { HeaderRow("Trending", null) {} }
            items(trending.withIndex().toList(), key = { "t-" + it.value.videoId }) { (i, t) ->
                Row(
                    Modifier.fillMaxWidth().clickable { vm.playFromSearch(t) }.padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("${i + 1}", color = RiffMuted, fontWeight = FontWeight.Bold, modifier = Modifier.width(24.dp))
                    Artwork(t.thumbnailUrl, 48.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(t.title, color = if (player.nowPlaying?.mediaId == t.videoId) RiffGreen else Color.White,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                        Text("Song · ${t.artist}", color = RiffMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = RiffMuted)
                }
            }
        }
        item { HeaderRow("Browse all", null) {} }
        items(Genres.all.chunked(2), key = { "g-" + it.first().id }) { pair ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                pair.forEach { g -> BrowseTile(g, Modifier.weight(1f)) { onOpenGenre(g.id) } }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun HeaderRow(title: String, action: String?, onAction: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        if (action != null) TextButton(onClick = onAction) { Text(action, color = RiffGreen) }
    }
}

/** Coloured tile with the name at the top and the genre's cover tilted into the bottom corner. */
@Composable
private fun BrowseTile(genre: Genre, modifier: Modifier, onClick: () -> Unit) {
    val context = LocalContext.current
    val c = Color(genre.color)
    val art = remember(genre.id) { ArtworkProvider.genre(context, genre.id).toString() }
    Box(
        modifier.aspectRatio(1.7f).clip(RoundedCornerShape(8.dp))
            .background(Brush.linearGradient(listOf(c, c.copy(alpha = 0.7f))))
            .clickable(onClick = onClick),
    ) {
        Artwork(art, 64.dp, corner = 6.dp,
            modifier = Modifier.align(Alignment.BottomEnd).offset(x = 12.dp, y = 8.dp).rotate(20f))
        Text(
            genre.name, color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium,
            maxLines = 2, textAlign = TextAlign.Start, modifier = Modifier.padding(12.dp).fillMaxWidth(0.7f),
        )
    }
}
