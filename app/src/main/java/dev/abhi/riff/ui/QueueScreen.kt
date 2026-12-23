package dev.abhi.riff.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.abhi.riff.PlayerConnection
import dev.abhi.riff.PlayerUiState
import dev.abhi.riff.youtube.Track

@Composable
fun QueueScreen(state: PlayerUiState, player: PlayerConnection, onClose: () -> Unit) {
    val current = state.currentIndex
    // Play order, so a shuffled queue is shown as it will actually play.
    val upNext = state.upNextOrder.mapNotNull { i -> state.queue.getOrNull(i)?.let { IndexedValue(i, it) } }

    Column(
        Modifier.fillMaxSize().background(RiffBackground).clickable(enabled = false) {}
            .statusBarsPadding().navigationBarsPadding(),
    ) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Filled.KeyboardArrowDown, "Close", tint = Color.White) }
            Text("Queue", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            state.queue.getOrNull(current)?.let { now ->
                item { SectionHeader("Now playing") }
                item { QueueRow(now, isCurrent = true, onClick = {}, onRemove = null, onMoveUp = null) }
            }
            item {
                SectionHeader((if (state.radioSeed != null) "Next from radio" else "Next up") + if (state.shuffle) " · shuffled" else "")
            }
            if (upNext.isEmpty()) {
                item {
                    Text(
                        "Autoplay will add similar songs when the queue ends.",
                        color = RiffMuted, modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
            }
            items(upNext, key = { "${it.index}-${it.value.videoId}" }) { (index, track) ->
                QueueRow(
                    track,
                    isCurrent = false,
                    onClick = { player.skipTo(index) },
                    onRemove = { player.removeAt(index) },
                    // Reordering applies to the list order; with shuffle on it wouldn't match what's shown.
                    onMoveUp = if (!state.shuffle && index > current + 1) ({ player.move(index, index - 1) }) else null,
                )
            }
        }
    }
}

@Composable
private fun QueueRow(
    track: Track,
    isCurrent: Boolean,
    onClick: () -> Unit,
    onRemove: (() -> Unit)?,
    onMoveUp: (() -> Unit)?,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(track.thumbnailUrl, 48.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(track.title, color = if (isCurrent) RiffGreen else Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(track.artist, color = RiffMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1)
        }
        if (onMoveUp != null) {
            IconButton(onClick = onMoveUp) { Icon(Icons.Filled.KeyboardArrowUp, "Move up", tint = RiffMuted) }
        }
        if (onRemove != null) {
            IconButton(onClick = onRemove) { Icon(Icons.Filled.Close, "Remove", tint = RiffMuted) }
        }
    }
}
