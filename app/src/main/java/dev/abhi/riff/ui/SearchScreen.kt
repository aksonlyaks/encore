package dev.abhi.riff.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.abhi.riff.MainViewModel
import dev.abhi.riff.SearchFilter
import dev.abhi.riff.youtube.MusicCollection
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults

@Composable
fun SearchScreen(vm: MainViewModel, onOpen: (MusicCollection) -> Unit, onOpenGenre: (String) -> Unit) {
    val state by vm.search.collectAsStateWithLifecycle()
    val player by vm.player.state.collectAsStateWithLifecycle()
    val keyboard = LocalSoftwareKeyboardController.current

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Text(
            "Search",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 12.dp),
        )
        TextField(
            value = state.query,
            onValueChange = vm::onQueryChange,
            placeholder = { Text("Songs, artists, albums, playlists", color = Color.DarkGray) },
            leadingIcon = { Icon(Icons.Filled.Search, null, tint = Color.Black) },
            trailingIcon = {
                if (state.query.isNotEmpty()) {
                    IconButton(onClick = { vm.onQueryChange("") }) {
                        Icon(Icons.Filled.Close, "Clear", tint = Color.Black)
                    }
                } else VoiceSearchButton(Color.Black) { q -> vm.onQueryChange(q); vm.submit(); dev.abhi.riff.SearchHistory.add(q) }
            },
            singleLine = true,
            shape = RoundedCornerShape(8.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { vm.submit(); dev.abhi.riff.SearchHistory.add(state.query); keyboard?.hide() }),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.White,
                unfocusedContainerColor = Color.White,
                focusedTextColor = Color.Black,
                unfocusedTextColor = Color.Black,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                cursorColor = Color.Black,
            ),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(SearchFilter.entries) { f ->
                FilterChip(
                    selected = state.filter == f,
                    onClick = { vm.onFilterChange(f) },
                    label = { Text(f.label) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = RiffGreen,
                        selectedLabelColor = Color.Black,
                        labelColor = Color.White,
                    ),
                )
            }
        }
        val empty = state.tracks.isEmpty() && state.collections.isEmpty()
        Box(Modifier.fillMaxSize()) {
            when {
                state.query.isBlank() -> SearchHome(vm, onSearch = { q -> keyboard?.hide(); vm.onQueryChange(q); vm.submit() }, onOpenGenre = onOpenGenre)

                state.loading && empty ->
                    CircularProgressIndicator(Modifier.align(Alignment.Center))

                state.error != null ->
                    Text(
                        "Search failed: ${state.error}",
                        color = RiffMuted,
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    )

                empty && state.query.isNotBlank() && !state.loading ->
                    Text("No ${state.filter.label.lowercase()} found", color = RiffMuted, modifier = Modifier.align(Alignment.Center))

                else -> LazyColumn(contentPadding = PaddingValues(bottom = 12.dp)) {
                    itemsIndexed(state.tracks, key = { _, t -> t.videoId }) { index, track ->
                        TrackRow(
                            track = track,
                            isCurrent = player.nowPlaying?.mediaId == track.videoId,
                            onClick = { keyboard?.hide(); vm.playFromSearch(track) },
                            actions = vm.trackActions,
                        )
                    }
                    items(state.collections, key = { it.url }) { item ->
                        CollectionRow(item) {
                            keyboard?.hide()
                            dev.abhi.riff.SearchHistory.add(state.query, item.title, "${state.filter.label.removeSuffix("s")} · ${item.subtitle}", item.thumbnailUrl)
                            onOpen(item)
                        }
                    }
                }
            }
        }
    }
}
