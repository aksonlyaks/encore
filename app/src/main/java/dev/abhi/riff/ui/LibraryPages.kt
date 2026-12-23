package dev.abhi.riff.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ScreenLockPortrait
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.abhi.riff.AccountViewModel
import dev.abhi.riff.MainViewModel
import dev.abhi.riff.library.Library
import dev.abhi.riff.library.LikedSource
import dev.abhi.riff.library.PlaylistEntity
import dev.abhi.riff.youtube.Track
import java.io.File
import kotlinx.coroutines.launch

/** A playlist from the library: one made in Riff (editable) or one imported from YouTube. */
@Composable
fun LibraryPlaylistScreen(id: String, vm: MainViewModel, onBack: () -> Unit) {
    val playlist by remember(id) { Library.playlist(id) }.collectAsStateWithLifecycle(initialValue = null)
    val tracks by remember(id) { Library.playlistTracks(id) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val player by vm.player.state.collectAsStateWithLifecycle()
    var renaming by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val p = playlist

    if (renaming && p != null) {
        NamePlaylistDialog("Rename playlist", p.title, onDismiss = { renaming = false }) {
            renaming = false
            vm.renamePlaylist(id, it)
        }
    }
    if (confirmDelete && p != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete “${p.title}”?") },
            text = { Text("This removes the playlist from Encore. Downloaded songs stay downloaded.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; vm.deletePlaylist(id); onBack() }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Column(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(RiffSurface, RiffBackground)))
                    .statusBarsPadding(),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack, modifier = Modifier.padding(4.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
                    }
                    Spacer(Modifier.weight(1f))
                    if (p != null) PlaylistMenu(p, tracks, vm, onRename = { renaming = true }, onDelete = { confirmDelete = true })
                }
                Artwork(
                    p?.thumbnailUrl ?: tracks.firstOrNull()?.thumbnailUrl, 200.dp, corner = 6.dp,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
                Text(
                    p?.title.orEmpty(), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp),
                )
                Text(
                    if (p?.isRemote == true) "Synced from YouTube • updates when you sync" else "Your playlist in Encore",
                    color = RiffMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }
        item { TrackListHeader("${tracks.size} songs", tracks, vm, from = p?.title) }
        if (tracks.isEmpty()) item { EmptyNote("No songs yet. Use “Add to playlist” in any song's menu.") }
        itemsIndexed(tracks, key = { i, t -> "$i-${t.videoId}" }) { index, track ->
            val extra = if (p?.isRemote == false) {
                buildList {
                    if (index > 0) add(MenuAction("Move up", Icons.Filled.ArrowUpward) { vm.moveInPlaylist(id, index, index - 1) })
                    add(MenuAction("Remove from this playlist", Icons.Filled.RemoveCircleOutline) { vm.removeFromPlaylist(id, index) })
                }
            } else {
                emptyList()
            }
            TrackRow(track, player.nowPlaying?.mediaId == track.videoId, { vm.play(tracks, index, from = p?.title) }, vm.trackActions, extraMenu = extra)
        }
    }
}

@Composable
private fun PlaylistMenu(p: PlaylistEntity, tracks: List<Track>, vm: MainViewModel, onRename: () -> Unit, onDelete: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, "Playlist options", tint = Color.White) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (p.isRemote) {
                DropdownMenuItem(
                    text = { Text("Save an editable copy") },
                    leadingIcon = { Icon(Icons.Filled.LibraryAdd, null) },
                    onClick = { open = false; vm.saveCopy(p.title, tracks) },
                )
            } else {
                DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(Icons.Filled.Edit, null) }, onClick = { open = false; onRename() })
                DropdownMenuItem(text = { Text("Delete playlist") }, leadingIcon = { Icon(Icons.Filled.Delete, null) }, onClick = { open = false; onDelete() })
            }
        }
    }
}

/** Bottom sheet listing Riff playlists to add a song to. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistSheet(track: Track, vm: MainViewModel) {
    var playlists by remember { mutableStateOf<List<PlaylistEntity>>(emptyList()) }
    var creating by remember { mutableStateOf(false) }
    LaunchedEffect(track) { playlists = vm.localPlaylists() }

    if (creating) {
        NamePlaylistDialog("New playlist", "", onDismiss = { creating = false }) { name ->
            creating = false
            vm.createPlaylist(name, track)
        }
    }
    ModalBottomSheet(onDismissRequest = vm::closeAddToPlaylist, containerColor = RiffSurface) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(
                "Add “${track.title}” to…", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            Row(
                Modifier.fillMaxWidth().clickable { creating = true }.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(48.dp).background(RiffBackground, RoundedCornerShape(4.dp)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Add, null, tint = Color.White)
                }
                Spacer(Modifier.width(12.dp))
                Text("New playlist", color = Color.White)
            }
            LazyColumn {
                items(playlists, key = { it.id }) { p ->
                    Row(
                        Modifier.fillMaxWidth().clickable { vm.addToPlaylist(p.id, p.title, track) }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Artwork(p.thumbnailUrl, 48.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(p.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (playlists.isEmpty()) {
                Text(
                    "Playlists synced from YouTube are read-only for now; make an Encore playlist to add songs.",
                    color = RiffMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
}

/** Accounts, sync, downloads and debug options. */
@Composable
fun LibrarySettingsScreen(
    onBack: () -> Unit,
    onOpenSound: () -> Unit = {},
    onOpenAi: () -> Unit = {},
    onOpenUpdates: () -> Unit = {},
    onOpenStats: () -> Unit = {},
    onOpenJioSaavn: () -> Unit = {},
    onOpenAmazon: () -> Unit = {},
    avm: AccountViewModel = viewModel(),
) {
    val accounts by avm.accounts.collectAsStateWithLifecycle()
    val wifiOnly by Library.wifiOnlyDownloads.collectAsStateWithLifecycle()
    val likedSource by Library.likedSource.collectAsStateWithLifecycle()
    val pending by Library.pendingCount.collectAsStateWithLifecycle(initialValue = 0)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var dumpStatus by remember { mutableStateOf<String?>(null) }

    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.padding(4.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
                }
                Text("Settings", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
        }

        item { SectionHeader("Accounts") }
        accounts.selected?.let { item { AccountHeader(it) } }
        items(accounts.accounts, key = { it.id }) { account ->
            AccountRow(
                account, selected = account.id == accounts.selectedId,
                onSelect = { avm.select(account.id) }, onRemove = { avm.remove(account.id) },
            )
        }
        item {
            Row(
                Modifier.fillMaxWidth().clickable { avm.startSignIn(); onBack() }.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.PersonAdd, null, tint = Color.White)
                Spacer(Modifier.width(16.dp))
                Text(if (accounts.accounts.isEmpty()) "Sign in with Google" else "Add another account")
            }
        }

        item { SectionHeader("Liked songs source") }
        item {
            Text(
                "Which YouTube list fills “Liked songs” when you sync. Automatic uses Liked Music, " +
                    "falling back to all liked videos if Liked Music can't be read.",
                color = RiffMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        items(LikedSource.entries) { source ->
            Row(
                Modifier.fillMaxWidth()
                    .selectable(selected = likedSource == source, role = Role.RadioButton) { Library.setLikedSource(source) }
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = likedSource == source, onClick = null, modifier = Modifier.padding(8.dp))
                Text(source.label, color = Color.White)
            }
        }
        item {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                val saavnOn by dev.abhi.riff.account.JioSaavnAccount.connected.collectAsStateWithLifecycle()
                Button(onClick = {
                    if (accounts.selected != null) Library.syncNow()
                    if (saavnOn) dev.abhi.riff.playback.JioSaavnSync.start()
                    dev.abhi.riff.AmazonSync.start()
                }, enabled = accounts.selected != null || saavnOn || dev.abhi.riff.account.AmazonMusicAccount.cookie() != null) { Text("Sync now") }
                Spacer(Modifier.width(12.dp))
                if (pending > 0) Text("$pending change(s) waiting to send", color = RiffMuted, style = MaterialTheme.typography.bodySmall)
            }
        }

        item { SectionHeader("Playback") }
        item {
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onOpenSound).padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.GraphicEq, null, tint = Color.White)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text("Sound & quality", color = Color.White)
                    Text("Streaming and download quality, equalizer, Dolby", color = RiffMuted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item {
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onOpenAi).padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.AutoAwesome, null, tint = Color.White)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text("AI mixes", color = Color.White)
                    Text("On-device, or your Gemini / Claude key", color = RiffMuted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item { LockscreenPlayerRow() }
        item { StatsRow(onOpenStats) }
        item { CarDetectionRow() }

        item { SectionHeader("Downloads") }
        item {
            Row(
                Modifier.fillMaxWidth().clickable { Library.setWifiOnly(!wifiOnly) }.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Download on Wi-Fi only", color = Color.White)
                    Text("Turn off to allow mobile data.", color = RiffMuted, style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = wifiOnly, onCheckedChange = Library::setWifiOnly,
                    colors = SwitchDefaults.colors(checkedTrackColor = RiffGreen),
                )
            }
        }

        item { DownloadQueueRow() }

        item { SectionHeader("Connected accounts") }
        item { JioSaavnRow(onOpenJioSaavn) }
        item { AmazonMusicRow(onOpenAmazon) }
        item { ImportHistoryRow() }

        item { SectionHeader("App") }
        item { AppUpdatesRow(onOpenUpdates) }

        item { SectionHeader("Troubleshooting") }
        item {
            Text(
                "Saves what YouTube returned for Liked Music, Liked videos and your playlists, so the parser " +
                    "can be fixed. It contains song titles from your library but no sign-in tokens.",
                color = RiffMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        item {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(
                    enabled = accounts.selected != null && dumpStatus != "Collecting…",
                    onClick = {
                        dumpStatus = "Collecting…"
                        scope.launch {
                            runCatching { Library.writeDebugDump(File(context.cacheDir, "debug")) }
                                .onSuccess { file ->
                                    dumpStatus = "Ready (${file.length() / 1024} KB)"
                                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                                    val send = Intent(Intent.ACTION_SEND)
                                        .setType("application/json")
                                        .putExtra(Intent.EXTRA_STREAM, uri)
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    context.startActivity(Intent.createChooser(send, "Share library debug file"))
                                }
                                .onFailure { dumpStatus = "Failed: ${it.message}" }
                        }
                    },
                ) { Text("Export library debug file") }
                Spacer(Modifier.width(12.dp))
                dumpStatus?.let { Text(it, color = RiffMuted, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

/** Toggle for the full-screen player over the lock screen; asks for "display over other apps". */
@Composable
private fun LockscreenPlayerRow() {
    val context = LocalContext.current
    val enabled by dev.abhi.riff.playback.LockscreenPlayer.enabled.collectAsStateWithLifecycle()
    var permitted by remember { mutableStateOf(dev.abhi.riff.playback.LockscreenPlayer.canShow(context)) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) permitted = dev.abhi.riff.playback.LockscreenPlayer.canShow(context)
        }
        lifecycle.lifecycle.addObserver(obs)
        onDispose { lifecycle.lifecycle.removeObserver(obs) }
    }
    fun askPermission() = runCatching {
        context.startActivity(
            android.content.Intent(
                android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                android.net.Uri.parse("package:" + context.packageName),
            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
    Row(
        Modifier.fillMaxWidth().clickable {
            val on = !enabled
            dev.abhi.riff.playback.LockscreenPlayer.setEnabled(context, on)
            if (on && !permitted) askPermission()
        }.padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.ScreenLockPortrait, null, tint = Color.White)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text("Lock screen player", color = Color.White)
            Text(
                when {
                    enabled && !permitted -> "Needs “Display over other apps”. Tap to allow."
                    else -> "Big artwork and controls when you wake the phone while music plays"
                },
                color = if (enabled && !permitted) Color(0xFFFFB74D) else RiffMuted,
                style = MaterialTheme.typography.bodySmall,
                modifier = if (enabled && !permitted) Modifier.clickable { askPermission() } else Modifier,
            )
        }
        androidx.compose.material3.Switch(
            checked = enabled,
            onCheckedChange = { on ->
                dev.abhi.riff.playback.LockscreenPlayer.setEnabled(context, on)
                if (on && !permitted) askPermission()
            },
        )
    }
}
