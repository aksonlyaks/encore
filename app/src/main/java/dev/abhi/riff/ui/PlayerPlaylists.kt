package dev.abhi.riff.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.abhi.riff.MainViewModel
import dev.abhi.riff.PlayerUiState
import dev.abhi.riff.youtube.MusicCollection

/**
 * Below the player: "Playing from" (the list this queue came from, tap = queue) and
 * "Recommended for this song" (playlists for its film/album, artist and genre, tap = open).
 */
@Composable
fun PlayerPlaylists(vm: MainViewModel, state: PlayerUiState, onOpenQueue: () -> Unit, onOpen: (MusicCollection) -> Unit) {
    val from by vm.playingFrom.collectAsStateWithLifecycle()
    val rec by vm.recommended.collectAsStateWithLifecycle()
    val current = state.queue.getOrNull(state.currentIndex)
    LaunchedEffect(current?.videoId) { current?.let(vm::recommendFor) }
    val next = state.upNextOrder.mapNotNull { state.queue.getOrNull(it) }

    Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
        Text("Playing from", color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.08f))
                .clickable(onClick = onOpenQueue).padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Stacked covers of the next songs.
            Box(Modifier.size(width = 72.dp, height = 52.dp)) {
                next.take(3).withIndex().reversed().forEach { (i, t) ->
                    Artwork(t.thumbnailUrl, 52.dp, corner = 6.dp, modifier = Modifier.offset(x = (i * 10).dp))
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(from ?: (if (state.radioSeed != null) "Radio" else "Your queue"), color = Color.White,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (next.isEmpty()) "Autoplay continues with similar songs"
                    else "${next.size} up next" + (if (state.shuffle) " · shuffled" else "") + " · " + next.first().title,
                    color = RiffMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Open queue", tint = RiffMuted)
        }

        Spacer(Modifier.height(20.dp))
        Text("Recommended for this song", color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
        Text("Playlists from its film or album, artist and genre", color = RiffMuted, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(10.dp))
        val loaded = rec.first == current?.videoId
        val list = rec.second.takeIf { loaded }.orEmpty()
        if (loaded && list.isEmpty()) {
            Text("No suggestions for this song right now.", color = RiffMuted, style = MaterialTheme.typography.bodySmall)
        } else if (list.isEmpty()) {
            Box(Modifier.fillMaxWidth().height(60.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = RiffMuted)
            }
        } else {
            LazyRow(contentPadding = PaddingValues(end = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(list, key = { it.url }) { c -> ShelfCard(c.title, c.subtitle, c.thumbnailUrl) { onOpen(c) } }
            }
        }
    }
}
