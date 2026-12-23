package dev.abhi.riff.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material.icons.filled.Album
import androidx.compose.runtime.LaunchedEffect
import dev.abhi.riff.playback.JioSaavnSync
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.abhi.riff.MainViewModel
import dev.abhi.riff.youtube.CollectionType
import dev.abhi.riff.youtube.MusicCollection

private enum class Tab(val label: String, val icon: ImageVector) {
    Home("Home", Icons.Filled.Home),
    Search("Search", Icons.Filled.Search),
    Library("Your Library", Icons.Filled.LibraryMusic),
    JioSaavn("JioSaavn", Icons.Filled.Album),
}

/** Pages pushed on top of a tab: album/playlist and artist detail. */
private sealed interface Route {
    data class Playlist(val url: String) : Route
    data class Artist(val url: String) : Route
    data class LibraryPlaylist(val id: String) : Route
    data object Settings : Route
    data object Sound : Route
    data class Genre(val id: String) : Route
    data class AiMix(val initial: String?) : Route
    data object AiSettings : Route
    data object Updates : Route
    data object Stats : Route
    data object JioSaavn : Route
    data object Amazon : Route
}

@Composable
fun RiffRoot(vm: MainViewModel) {
    var tab by rememberSaveable { mutableStateOf(Tab.Home) }
    val saavnList by JioSaavnSync.synced.collectAsStateWithLifecycle()
    val saavnStatus by JioSaavnSync.status.collectAsStateWithLifecycle()
    val showSaavn = saavnList.isNotEmpty() || saavnStatus.lastSync > 0
    LaunchedEffect(showSaavn) { if (!showSaavn && tab == Tab.JioSaavn) tab = Tab.Home }
    var playerExpanded by rememberSaveable { mutableStateOf(false) }
    var queueOpen by rememberSaveable { mutableStateOf(false) }
    var lyricsOpen by rememberSaveable { mutableStateOf(false) }
    var sleepSheet by remember { mutableStateOf(false) }
    var infoSheet by remember { mutableStateOf(false) }
    val lyrics by vm.lyrics.collectAsStateWithLifecycle()
    val backStack = remember { mutableStateListOf<Route>() }
    val playerState by vm.player.state.collectAsStateWithLifecycle()
    val toast by vm.toast.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val likedIds by vm.trackActions.likedIds.collectAsStateWithLifecycle()
    val addTarget by vm.addTarget.collectAsStateWithLifecycle()
    val audioFormat by dev.abhi.riff.playback.Sound.nowPlayingFormat.collectAsStateWithLifecycle()

    val openPlayerRequest by vm.openPlayer.collectAsStateWithLifecycle()
    LaunchedEffect(openPlayerRequest, playerState.nowPlaying != null) {
        if (openPlayerRequest && playerState.nowPlaying != null) {
            queueOpen = false
            lyricsOpen = false
            playerExpanded = true
            vm.consumeOpenPlayer()
        }
    }

    LaunchedEffect(toast) {
        toast?.let { snackbar.showSnackbar(it); vm.consumeToast() }
    }

    val open: (MusicCollection) -> Unit = { item ->
        backStack += if (item.type == CollectionType.ARTIST) Route.Artist(item.url) else Route.Playlist(item.url)
    }
    val pop: () -> Unit = { backStack.removeAt(backStack.lastIndex) }
    val openSound: () -> Unit = {
        playerExpanded = false
        lyricsOpen = false
        if (backStack.lastOrNull() != Route.Sound) backStack += Route.Sound
    }

    BackHandler(enabled = queueOpen) { queueOpen = false }
    BackHandler(enabled = lyricsOpen && !queueOpen) { lyricsOpen = false }
    BackHandler(enabled = playerExpanded && !queueOpen && !lyricsOpen) { playerExpanded = false }
    BackHandler(enabled = backStack.isNotEmpty() && !playerExpanded) { pop() }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                Column {
                    if (playerState.nowPlaying != null) {
                        MiniPlayer(
                            state = playerState,
                            onClick = { playerExpanded = true },
                            onTogglePlay = vm.player::togglePlay,
                        )
                    }
                    NavigationBar(containerColor = Color.Black.copy(alpha = 0.92f)) {
                        Tab.entries.filter { it != Tab.JioSaavn || showSaavn }.forEach { t ->
                            NavigationBarItem(
                                selected = tab == t,
                                onClick = { if (tab == t) backStack.clear() else { tab = t; backStack.clear() } },
                                icon = { Icon(t.icon, contentDescription = t.label) },
                                label = { Text(t.label) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = Color.White,
                                    selectedTextColor = Color.White,
                                    unselectedIconColor = RiffMuted,
                                    unselectedTextColor = RiffMuted,
                                    indicatorColor = Color.Transparent,
                                ),
                            )
                        }
                    }
                }
            },
        ) { padding ->
            Box(Modifier.padding(padding)) {
                when (val route = backStack.lastOrNull()) {
                    is Route.Playlist -> PlaylistScreen(route.url, vm, onBack = pop)
                    is Route.Artist -> ArtistScreen(route.url, vm, onBack = pop, onOpen = open)
                    is Route.LibraryPlaylist -> LibraryPlaylistScreen(route.id, vm, onBack = pop)
                    Route.Settings -> LibrarySettingsScreen(
                        onBack = pop, onOpenSound = { backStack += Route.Sound }, onOpenAi = { backStack += Route.AiSettings },
                        onOpenUpdates = { backStack += Route.Updates },
                        onOpenStats = { backStack += Route.Stats },
                        onOpenJioSaavn = { backStack += Route.JioSaavn },
                        onOpenAmazon = { backStack += Route.Amazon },
                    )
                    Route.Sound -> SoundScreen(onBack = pop)
                    is Route.Genre -> GenreScreen(route.id, vm, onBack = pop, onOpen = open, onAi = { backStack += Route.AiMix(it) })
                    is Route.AiMix -> AiMixScreen(vm, route.initial, onBack = pop, onSettings = { backStack += Route.AiSettings })
                    Route.AiSettings -> AiSettingsScreen(onBack = pop)
                    Route.Updates -> AppUpdatesScreen(onBack = pop)
                    Route.Stats -> StatsScreen(vm, onBack = pop)
                    Route.JioSaavn -> JioSaavnScreen(onBack = pop)
                    Route.Amazon -> AmazonMusicScreen(onBack = pop)
                    null -> when (tab) {
                        Tab.Home -> HomeScreen(
                            vm, onSearch = { tab = Tab.Search }, onOpen = open,
                            onOpenLocal = { backStack += Route.LibraryPlaylist(it) },
                            onOpenGenre = { backStack += Route.Genre(it) },
                            onOpenAi = { backStack += Route.AiMix(null) },
                            onOpenStats = { backStack += Route.Stats },
                        )
                        Tab.Search -> SearchScreen(vm, onOpen = open, onOpenGenre = { backStack += Route.Genre(it) })
                        Tab.JioSaavn -> JioSaavnTab(onOpenPlaylist = { backStack += Route.LibraryPlaylist(it) })
                        Tab.Library -> LibraryScreen(
                            vm,
                            onOpenPlaylist = { backStack += Route.LibraryPlaylist(it) },
                            onOpenSettings = { backStack += Route.Settings },
                        )
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = playerExpanded && playerState.nowPlaying != null,
            enter = slideInVertically { it },
            exit = slideOutVertically { it },
        ) {
            NowPlayingScreen(
                state = playerState,
                player = vm.player,
                onCollapse = { playerExpanded = false },
                onOpenQueue = { queueOpen = true },
                onStartRadio = {
                    playerState.queue.getOrNull(playerState.currentIndex)?.let(vm::startRadio)
                },
                isLiked = playerState.nowPlaying?.mediaId in likedIds,
                onToggleLike = {
                    playerState.queue.getOrNull(playerState.currentIndex)
                        ?.takeIf { it.videoId == playerState.nowPlaying?.mediaId }
                        ?.let(vm::toggleLike)
                },
                audioFormat = audioFormat,
                onOpenSound = openSound,
                onOpenInfo = { infoSheet = true },
                bottomContent = {
                    NowPlayingActions(
                        state = playerState,
                        lyrics = lyrics,
                        onLyrics = {
                            if (lyrics is dev.abhi.riff.LyricsUi.Error) vm.retryLyrics()
                            lyricsOpen = true
                        },
                        onSleep = { sleepSheet = true },
                        onInfo = { infoSheet = true },
                    )
                    PlayerPlaylists(vm, playerState, onOpenQueue = { queueOpen = true }, onOpen = { c -> playerExpanded = false; open(c) })
                },
            )
        }

        AnimatedVisibility(
            visible = queueOpen,
            enter = slideInVertically { it },
            exit = slideOutVertically { it },
        ) {
            QueueScreen(playerState, vm.player, onClose = { queueOpen = false })
        }

        AnimatedVisibility(
            visible = lyricsOpen && playerState.nowPlaying != null,
            enter = slideInVertically { it },
            exit = slideOutVertically { it },
        ) {
            LyricsScreen(playerState, lyrics, vm.player, onClose = { lyricsOpen = false }, onRetry = vm::retryLyrics)
        }

        if (sleepSheet) SleepTimerSheet(onDismiss = { sleepSheet = false })
        if (infoSheet) SongInfoSheet(playerState, onDismiss = { infoSheet = false }, onOpenSound = openSound)

        addTarget?.let { AddToPlaylistSheet(it, vm) }

        val importReq by vm.importRequest.collectAsStateWithLifecycle()
        importReq?.let { prefill ->
            ImportPlaylistScreen(vm, prefill, onClose = vm::closeImport, onOpenPlaylist = { id ->
                playerExpanded = false
                backStack += Route.LibraryPlaylist(id)
            })
        }

        MaintenanceDialogs(onOpenUpdates = {
            playerExpanded = false
            if (backStack.lastOrNull() != Route.Updates) backStack += Route.Updates
        })
    }
}
