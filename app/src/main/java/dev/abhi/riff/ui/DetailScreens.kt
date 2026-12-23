package dev.abhi.riff.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.abhi.riff.Loadable
import dev.abhi.riff.MainViewModel
import dev.abhi.riff.youtube.Browse
import dev.abhi.riff.youtube.MusicCollection
import dev.abhi.riff.youtube.Track

@Composable
private fun <T> LoadableContent(state: Loadable<T>, onBack: () -> Unit, content: @Composable (T) -> Unit) {
    when (state) {
        Loadable.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        is Loadable.Failed -> Column(Modifier.fillMaxSize().statusBarsPadding()) {
            BackButton(onBack)
            Text("Couldn't load this page: ${state.message}", color = RiffMuted, modifier = Modifier.padding(24.dp))
        }
        is Loadable.Ready -> content(state.value)
    }
}

@Composable
private fun BackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack, modifier = Modifier.padding(4.dp)) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
    }
}

/** Big green play button + shuffle, as on Spotify album pages. */
@Composable
private fun PlayControls(tracks: List<Track>, vm: MainViewModel, from: String? = null, extra: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        extra()
        Spacer(Modifier.weight(1f))
        IconButton(onClick = { if (tracks.isNotEmpty()) vm.play(tracks, tracks.indices.random(), shuffle = true, from = from) }) {
            Icon(Icons.Filled.Shuffle, "Shuffle play", tint = Color.White)
        }
        FilledIconButton(
            onClick = { if (tracks.isNotEmpty()) vm.play(tracks, 0, from = from) },
            modifier = Modifier.size(56.dp),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = RiffGreen, contentColor = Color.Black),
        ) { Icon(Icons.Filled.PlayArrow, "Play", modifier = Modifier.size(32.dp)) }
    }
}

@Composable
fun PlaylistScreen(url: String, vm: MainViewModel, onBack: () -> Unit) {
    val flow = remember(url) { vm.loadPlaylist(url) }
    val state by flow.collectAsStateWithLifecycle()
    val player by vm.player.state.collectAsStateWithLifecycle()

    LoadableContent(state, onBack) { detail ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Column(
                    Modifier.fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(RiffSurface, RiffBackground)))
                        .statusBarsPadding(),
                ) {
                    BackButton(onBack)
                    Artwork(
                        detail.thumbnailUrl, 220.dp, corner = 6.dp,
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    )
                    Text(
                        detail.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp),
                    )
                    Text(detail.subtitle, color = RiffMuted, modifier = Modifier.padding(horizontal = 16.dp))
                }
            }
            item {
                PlayControls(detail.tracks, vm, from = detail.title) {
                    IconButton(onClick = { vm.saveCopy(detail.title, detail.tracks) }) {
                        Icon(Icons.Filled.LibraryAdd, "Save to Your Library", tint = Color.White)
                    }
                    IconButton(onClick = { if (detail.tracks.isNotEmpty()) vm.downloadAll(detail.tracks) }) {
                        Icon(Icons.Filled.Download, "Download all", tint = Color.White)
                    }
                }
            }
            itemsIndexed(detail.tracks, key = { i, t -> "$i-${t.videoId}" }) { index, track ->
                TrackRow(track, player.nowPlaying?.mediaId == track.videoId, { vm.play(detail.tracks, index, from = detail.title) }, vm.trackActions)
            }
        }
    }
}

@Composable
fun ArtistScreen(url: String, vm: MainViewModel, onBack: () -> Unit, onOpen: (MusicCollection) -> Unit) {
    val flow = remember(url) { vm.loadArtist(url) }
    val state by flow.collectAsStateWithLifecycle()
    val player by vm.player.state.collectAsStateWithLifecycle()

    LoadableContent(state, onBack) { artist ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Box(Modifier.fillMaxWidth().aspectRatio(1.4f)) {
                    Artwork(artist.bannerUrl ?: artist.avatarUrl, size = null, corner = 0.dp, modifier = Modifier.fillMaxSize())
                    Box(
                        Modifier.fillMaxSize().background(
                            Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.3f), Color.Transparent, RiffBackground)),
                        ),
                    )
                    Box(Modifier.statusBarsPadding()) { BackButton(onBack) }
                    Text(
                        artist.name, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.align(Alignment.BottomStart).padding(16.dp),
                    )
                }
            }
            item {
                PlayControls(artist.songs, vm, from = artist.name) {
                    if (artist.subscribers > 0) {
                        Text("${Browse.compact(artist.subscribers)} subscribers", color = RiffMuted)
                    }
                    artist.songs.firstOrNull()?.let { first ->
                        IconButton(onClick = { vm.startRadio(first) }) {
                            Icon(Icons.Filled.Radio, "Artist radio", tint = Color.White)
                        }
                    }
                }
            }
            if (artist.songs.isNotEmpty()) {
                item { SectionHeader("Popular") }
                val top = artist.songs.take(10)
                itemsIndexed(top, key = { i, t -> "s$i-${t.videoId}" }) { index, track ->
                    TrackRow(track, player.nowPlaying?.mediaId == track.videoId, { vm.play(artist.songs, index, from = artist.name) }, vm.trackActions, index = index)
                }
            }
            if (artist.albums.isNotEmpty()) {
                item { SectionHeader("Albums & releases") }
                item {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        items(artist.albums, key = { it.url }) { album ->
                            ShelfCard(album.title, album.subtitle, album.thumbnailUrl) { onOpen(album) }
                        }
                    }
                }
            }
            if (artist.songs.isEmpty() && artist.albums.isEmpty()) {
                item { Text("No songs found for this artist.", color = RiffMuted, modifier = Modifier.padding(24.dp)) }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}
