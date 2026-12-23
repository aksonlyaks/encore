package dev.abhi.riff.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material3.FilterChip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.abhi.riff.MainViewModel
import dev.abhi.riff.account.FeedItem
import dev.abhi.riff.youtube.CollectionType
import dev.abhi.riff.youtube.MusicCollection
import dev.abhi.riff.ui.RiffGreen
import java.time.LocalTime

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    vm: MainViewModel,
    onSearch: () -> Unit,
    onOpen: (MusicCollection) -> Unit,
    onOpenGenre: (String) -> Unit = {},
    onOpenAi: () -> Unit = {},
    onOpenStats: () -> Unit = {},
    onOpenLocal: (String) -> Unit = {},
) {
    val saavn by dev.abhi.riff.playback.JioSaavnSync.synced.collectAsStateWithLifecycle()
    val recent by vm.recent.collectAsStateWithLifecycle()
    val home by vm.home.collectAsStateWithLifecycle()
    val languages by vm.languages.collectAsStateWithLifecycle()
    val editorial by vm.editorial.collectAsStateWithLifecycle()
    val player by vm.player.state.collectAsStateWithLifecycle()
    val usuals by vm.usuals.collectAsStateWithLifecycle()
    val stations by vm.stations.collectAsStateWithLifecycle()
    val forYou by vm.forYou.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(recent.firstOrNull()?.videoId) { vm.loadHomeExtras() }
    val current = player.nowPlaying?.mediaId
    var quickShown by rememberSaveable { mutableIntStateOf(10) }
    var chartsShown by rememberSaveable(home.trendingRegion) { mutableIntStateOf(15) }
    val greeting = when (LocalTime.now().hour) {
        in 5..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        else -> "Good evening"
    }

    PullToRefreshBox(isRefreshing = home.loading, onRefresh = vm::refreshHome, modifier = Modifier.fillMaxSize().statusBarsPadding()) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(greeting, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                IconButton(onClick = onOpenStats) { Icon(Icons.Filled.BarChart, "Your stats", tint = RiffMuted) }
                IconButton(onClick = vm::refreshHome) { Icon(Icons.Filled.Refresh, "Refresh", tint = RiffMuted) }
            }
        }

        if (usuals.size >= 2) {
            item(key = "usuals-h") { SectionHeader("Your usuals") }
            item(key = "usuals") { UsualsGrid(usuals, current) { i -> vm.play(usuals, i, from = "Your usuals") } }
        }

        item(key = "ai-card") { AiMixCard(onOpenAi) }

        if (forYou.isNotEmpty()) {
            item(key = "fy-h") { SectionHeader("Made for you") }
            item(key = "fy") {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(forYou, key = { "fy-" + it.id }) { m -> ShelfCard(m.title, m.subtitle, m.thumbnailUrl) { vm.playSmart(m.id) } }
                }
            }
        }

        if (home.momentTracks.isNotEmpty() || home.momentLoading) {
            item(key = "moment-h") {
                Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        SectionHeader("For right now", Modifier.padding(bottom = 0.dp))
                        Text(
                            if (home.moment == dev.abhi.riff.playback.Moment.DRIVE) "Drive mix · you're in the car"
                            else "${home.moment.title} · picked from what you play at this time",
                            color = RiffMuted, style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(start = 16.dp, bottom = 10.dp),
                        )
                    }
                    if (home.momentTracks.isNotEmpty()) {
                        IconButton(onClick = vm::playMoment) {
                            Icon(Icons.Filled.PlayCircle, "Play", tint = RiffGreen, modifier = Modifier.size(44.dp))
                        }
                    }
                }
            }
            item(key = "moment-r") {
                if (home.momentTracks.isEmpty()) {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    }
                } else {
                    val tracks = home.momentTracks
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        itemsIndexed(tracks, key = { _, t -> "m-" + t.videoId }) { index, track ->
                            ShelfCard(track.title, track.artist, track.thumbnailUrl) { vm.play(tracks, index, shuffle = false, from = "For right now") }
                        }
                    }
                }
            }
        }

        val saavnRow = saavn.filter { it.category != "liked" }
        if (saavnRow.isNotEmpty()) {
            item(key = "saavn-h") { SectionHeader("From JioSaavn") }
            item(key = "saavn") {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(saavnRow, key = { it.playlistId }) { j ->
                        ShelfCard(j.name, saavnLabel(j.category), j.image) { onOpenLocal(j.playlistId) }
                    }
                }
            }
        }

        if (recent.isNotEmpty()) {
            item { SectionHeader("Recently played") }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    itemsIndexed(recent, key = { _, t -> t.videoId }) { index, track ->
                        ShelfCard(track.title, track.artist, track.thumbnailUrl) { vm.play(recent, index, from = "Recently played") }
                    }
                }
            }
        }

        if (stations.isNotEmpty()) {
            item(key = "st-h") { SectionHeader("Recommended artist stations") }
            item(key = "st") {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(stations, key = { "st-" + it.artist }) { s ->
                        ShelfCard(s.artist, "Artist station", s.thumbnailUrl, round = true) { vm.startRadio(s.seed) }
                    }
                }
            }
        }

        item(key = "genres-h") { SectionHeader("Browse genres") }
        item(key = "genres") { GenreTiles { onOpenGenre(it.id) } }

        item(key = "lang-h") { SectionHeader("Playlists in your languages") }
        item(key = "lang-chips") {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(dev.abhi.riff.youtube.Editorial.languages, key = { "lang-$it" }) { lang ->
                    androidx.compose.material3.FilterChip(
                        selected = lang in languages,
                        onClick = { vm.toggleLanguage(lang) },
                        label = { Text(lang) },
                        colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(
                            selectedContainerColor = RiffGreen, selectedLabelColor = Color.Black,
                        ),
                    )
                }
            }
        }
        languages.forEach { lang ->
            val lists = editorial[lang].orEmpty()
            if (lists.isNotEmpty()) {
                item(key = "ed-h-$lang") { SectionHeader("Top $lang playlists") }
                item(key = "ed-r-$lang") {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        items(lists, key = { "ed-$lang-" + it.url }) { c ->
                            ShelfCard(c.title, c.subtitle, c.thumbnailUrl) { onOpen(c) }
                        }
                    }
                }
            }
        }

        if (home.newReleases.isNotEmpty()) {
            item(key = "new-h") { SectionHeader("New releases") }
            item(key = "new-r") {
                val tracks = home.newReleases
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    itemsIndexed(tracks, key = { _, t -> "n-" + t.videoId }) { index, track ->
                        ShelfCard(track.title, track.artist, track.thumbnailUrl) { vm.play(tracks, index, shuffle = false) }
                    }
                }
            }
        }

        home.feed.forEachIndexed { shelfIndex, shelf ->
            item(key = "feed-h-$shelfIndex") { SectionHeader(shelf.title) }
            item(key = "feed-r-$shelfIndex") {
                val songs = shelf.items.filterIsInstance<FeedItem.Song>().map { it.track }
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    itemsIndexed(shelf.items, key = { i, it -> "$i-${it.title}" }) { _, item ->
                        ShelfCard(
                            item.title, item.subtitle, item.thumbnailUrl,
                            round = item is FeedItem.Channel,
                        ) {
                            when (item) {
                                is FeedItem.Song -> vm.play(songs, songs.indexOf(item.track).coerceAtLeast(0))
                                is FeedItem.Mix -> vm.playMix(item)
                                is FeedItem.Playlist -> onOpen(
                                    MusicCollection(vm.tvPlaylistUrl(item), item.title, item.subtitle, item.thumbnailUrl, CollectionType.PLAYLIST),
                                )
                                is FeedItem.Channel -> onOpen(
                                    MusicCollection(
                                        "https://www.youtube.com/channel/${item.channelId}", item.title, item.subtitle,
                                        item.thumbnailUrl, CollectionType.ARTIST,
                                    ),
                                )
                            }
                        }
                    }
                    if (shelfIndex !in home.shelfDone) {
                        item(key = "more") {
                            LaunchedEffect(shelf.items.size) { vm.loadMoreShelf(shelfIndex) }
                            Box(Modifier.size(140.dp), contentAlignment = Alignment.Center) {
                                if (shelfIndex in home.shelfLoading) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                            }
                        }
                    }
                }
            }
        }
        if (home.feedNext != null && home.feed.isNotEmpty()) {
            item(key = "feed-more") {
                LaunchedEffect(home.feed.size) { vm.loadMoreFeed() }
                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                }
            }
        }

        if (home.feed.isEmpty() && home.quickPicks.isNotEmpty()) {
            item { SectionHeader("Quick picks") }
            home.quickPicksSeed?.let { seed ->
                item {
                    Text(
                        "Because you played ${seed.title}",
                        color = RiffMuted, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(start = 16.dp, bottom = 4.dp),
                    )
                }
            }
            val picks = home.quickPicks.take(quickShown)
            itemsIndexed(picks, key = { _, t -> "qp-" + t.videoId }) { index, track ->
                TrackRow(track, track.videoId == current, { vm.play(home.quickPicks, index, from = "Quick picks") }, vm.trackActions)
                if (index == picks.lastIndex && quickShown < home.quickPicks.size) {
                    LaunchedEffect(quickShown) { quickShown += 10 }
                }
            }
        }

        if (home.charts.isNotEmpty() || home.chartsLoading) {
            item(key = "trend-h") {
                Row(Modifier.fillMaxWidth().padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    SectionHeader("Trending now", Modifier.weight(1f))
                    listOf("IN" to "India", "US" to "Global").forEach { (code, label) ->
                        FilterChip(
                            selected = home.trendingRegion == code,
                            onClick = { vm.setTrendingRegion(code) },
                            label = { Text(label) },
                            modifier = Modifier.padding(start = 6.dp, top = 10.dp),
                        )
                    }
                }
            }
            if (home.chartsLoading) item(key = "trend-l") {
                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) }
            }
            val charts = home.charts.take(chartsShown)
            itemsIndexed(charts, key = { _, t -> "ch-" + t.videoId }) { index, track ->
                TrackRow(track, track.videoId == current, { vm.play(home.charts, index, from = "Trending") }, vm.trackActions, index = index)
                if (index == charts.lastIndex && chartsShown < home.charts.size) {
                    LaunchedEffect(chartsShown) { chartsShown += 15 }
                }
            }
        }

        when {
            home.feed.isNotEmpty() -> Unit
            home.loading && home.charts.isEmpty() && home.quickPicks.isEmpty() -> item {
                Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            home.charts.isEmpty() && home.quickPicks.isEmpty() -> item {
                Column(
                    Modifier.fillMaxWidth().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        if (recent.isEmpty()) "Play something and your quick picks will show up here."
                        else "Couldn't load your home feed${home.error?.let { ": $it" } ?: "."}",
                        color = RiffMuted,
                    )
                    Button(onClick = onSearch) { Text("Search music") }
                }
            }
        }
    }
}
}

/** Two-column grid of compact tiles (cover + title), JioSaavn/Spotify "usuals" style. Tap plays. */
@Composable
private fun UsualsGrid(tracks: List<dev.abhi.riff.youtube.Track>, current: String?, onPlay: (Int) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        tracks.withIndex().chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { (i, t) ->
                    Row(
                        Modifier.weight(1f).clip(androidx.compose.foundation.shape.RoundedCornerShape(6.dp)).background(RiffSurface)
                            .clickable { onPlay(i) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Artwork(t.thumbnailUrl, 52.dp, corner = 0.dp)
                        Column(Modifier.padding(horizontal = 8.dp)) {
                            Text(t.title, color = if (t.videoId == current) RiffGreen else Color.White, maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(t.artist, color = RiffMuted, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}
