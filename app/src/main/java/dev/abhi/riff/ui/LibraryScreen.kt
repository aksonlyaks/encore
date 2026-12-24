package dev.abhi.riff.ui

import android.content.ClipData
import android.text.format.DateUtils
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import dev.abhi.riff.library.DownloadState
import dev.abhi.riff.library.DownloadWithTrack
import dev.abhi.riff.library.Library
import dev.abhi.riff.library.SyncState
import dev.abhi.riff.playback.Downloads
import dev.abhi.riff.youtube.Track
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import dev.abhi.riff.AccountViewModel
import dev.abhi.riff.MainViewModel
import dev.abhi.riff.account.Account
import dev.abhi.riff.account.SignInStep
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class LibraryTab(val label: String) { Playlists("Playlists"), History("History"), ForYou("For you"), Liked("Liked songs"), Downloads("Downloads") }

@Composable
fun LibraryScreen(
    vm: MainViewModel,
    onOpenPlaylist: (String) -> Unit,
    onOpenSettings: () -> Unit,
    avm: AccountViewModel = viewModel(),
) {
    val accounts by avm.accounts.collectAsStateWithLifecycle()
    val signIn by avm.signIn.collectAsStateWithLifecycle()
    val player by vm.player.state.collectAsStateWithLifecycle()
    val sync by Library.syncState.collectAsStateWithLifecycle()
    val likedFrom by Library.likedFrom.collectAsStateWithLifecycle()
    val liked by vm.liked.collectAsStateWithLifecycle()
    val playlists by vm.playlists.collectAsStateWithLifecycle()
    val downloads by vm.downloads.collectAsStateWithLifecycle()
    val history by vm.history.collectAsStateWithLifecycle()
    val waitingForWifi by Downloads.waitingForWifi.collectAsStateWithLifecycle()
    // Kept in the view model so returning from a playlist (or reopening the app) shows the same section.
    val section by vm.librarySection.collectAsStateWithLifecycle()
    val tab = LibraryTab.entries.firstOrNull { it.name == section } ?: LibraryTab.Playlists
    val forYou by vm.forYou.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.loadForYou() }
    var creating by remember { mutableStateOf(false) }

    val step = signIn
    if (step != null && step !is SignInStep.Done) {
        SignInFlow(step, onRetry = avm::startSignIn, onCancel = avm::cancelSignIn)
        return
    }
    if (creating) {
        NamePlaylistDialog(title = "New playlist", initial = "", onDismiss = { creating = false }) {
            creating = false
            vm.createPlaylist(it)
        }
    }

    val selected = accounts.selected
    val nowId = player.nowPlaying?.mediaId
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(36.dp).clip(CircleShape).clickable(onClick = onOpenSettings)) {
                    if (selected?.photoUrl != null) Artwork(selected.photoUrl, 36.dp, shape = CircleShape)
                    else Icon(Icons.Filled.AccountCircle, "Account and settings", tint = RiffMuted, modifier = Modifier.fillMaxSize())
                }
                Spacer(Modifier.width(12.dp))
                Text("Your Library", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (selected != null) {
                    if (sync is SyncState.Running) {
                        CircularProgressIndicator(Modifier.padding(12.dp).size(22.dp), strokeWidth = 2.dp)
                    } else {
                        IconButton(onClick = Library::syncNow) { Icon(Icons.Filled.Sync, "Sync with YouTube", tint = Color.White) }
                    }
                }
                IconButton(onClick = { creating = true }) { Icon(Icons.Filled.Add, "New playlist", tint = Color.White) }
                IconButton(onClick = onOpenSettings) { Icon(Icons.Filled.Settings, "Settings", tint = Color.White) }
            }
        }
        item {
            if (selected == null) {
                SignInBanner(onSignIn = avm::startSignIn)
            } else {
                SyncStatusLine(sync)
            }
        }
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(LibraryTab.entries) { t ->
                    FilterChip(
                        selected = tab == t,
                        onClick = { vm.setLibrarySection(t.name) },
                        label = { Text(t.label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = RiffGreen, selectedLabelColor = Color.Black,
                        ),
                    )
                }
            }
        }
        when (tab) {
            LibraryTab.ForYou -> {
                if (forYou.isEmpty()) item { EmptyNote("Play some music and your mixes appear here: Daily Mixes, On repeat, Most played and Forgotten favourites.") }
                items(forYou, key = { "fy-" + it.id }) { m ->
                    Row(
                        Modifier.fillMaxWidth().clickable { vm.playSmart(m.id) }.padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Artwork(m.thumbnailUrl, 56.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(m.title, color = Color.White, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(m.subtitle, color = RiffMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            LibraryTab.Liked -> {
                item {
                    TrackListHeader(
                        subtitle = buildString {
                            append("${liked.size} songs")
                            if (selected != null && likedFrom != null) append(" • from YouTube $likedFrom")
                        },
                        tracks = liked, vm = vm, from = "Liked songs",
                    )
                }
                if (liked.isEmpty()) item { EmptyNote("Songs you like (tap ♡ on the player or in a song's menu) appear here.") }
                itemsIndexed(liked, key = { _, t -> "l-${t.videoId}" }) { i, t ->
                    TrackRow(t, nowId == t.videoId, { vm.play(liked, i, from = "Liked songs") }, vm.trackActions)
                }
            }
            LibraryTab.Playlists -> {
                item {
                    Row(
                        Modifier.fillMaxWidth().clickable { creating = true }.padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(56.dp).background(RiffSurface, RoundedCornerShape(4.dp)), contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.Add, null, tint = Color.White)
                        }
                        Spacer(Modifier.width(12.dp))
                        Text("Create playlist", color = Color.White, fontWeight = FontWeight.Medium)
                    }
                }
                item {
                    Row(
                        Modifier.fillMaxWidth().clickable { vm.openImport() }.padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(56.dp).background(RiffSurface, RoundedCornerShape(4.dp)), contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.Sync, null, tint = Color.White)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text("Import playlist", color = Color.White, fontWeight = FontWeight.Medium)
                            Text("From JioSaavn, Spotify, Gaana, Apple Music or a song list", color = RiffMuted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                items(playlists, key = { it.id }) { p ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpenPlaylist(p.id) }.padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Artwork(p.thumbnailUrl ?: p.firstThumb, 56.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.title, color = Color.White, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "Playlist • ${p.trackCount} songs • " + if (p.remoteId != null) "YouTube" else "Encore",
                                color = RiffMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                            )
                        }
                    }
                }
                if (playlists.isEmpty()) {
                    item {
                        EmptyNote(
                            if (selected == null) "Create a playlist, or sign in to bring in your YouTube playlists."
                            else "No playlists yet. Tap sync to import your YouTube playlists.",
                        )
                    }
                }
            }
            LibraryTab.Downloads -> {
                val done = downloads.filter { it.state == DownloadState.DONE }.map { it.toTrack() }
                item {
                    TrackListHeader(
                        subtitle = "${done.size} downloaded" + if (downloads.size > done.size) " • ${downloads.size - done.size} in progress" else "",
                        tracks = done, vm = vm, showDownloadAll = false, from = "Downloads",
                    )
                }
                if (waitingForWifi) item { EmptyNote("Waiting for Wi-Fi. You can allow mobile data in Settings.") }
                if (downloads.isEmpty()) item { EmptyNote("Downloaded songs play without internet. Use “Download” in a song's menu or on a playlist.") }
                items(downloads, key = { "d-${it.videoId}" }) { d ->
                    DownloadRow(
                        d, isCurrent = nowId == d.videoId,
                        onPlay = { done.indexOfFirst { it.videoId == d.videoId }.takeIf { it >= 0 }?.let { vm.play(done, it) } },
                        onRetry = { vm.retryDownload(d.videoId) },
                        onRemove = { vm.removeDownload(d.toTrack()) },
                    )
                }
            }
            LibraryTab.History -> {
                if (history.isEmpty()) {
                    item { EmptyNote("Songs you play show up here.") }
                } else {
                    item {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("${history.size} plays", color = RiffMuted, modifier = Modifier.weight(1f))
                            TextButton(onClick = { vm.clearHistory() }) { Text("Clear history", color = RiffMuted) }
                        }
                    }
                }
                val tracks = history.map { it.toTrack() }
                itemsIndexed(history, key = { i, h -> "h-$i-${h.videoId}-${h.playedAt}" }) { i, h ->
                    Column {
                        TrackRow(tracks[i], nowId == h.videoId, { vm.play(tracks, i, from = "History") }, vm.trackActions, source = h.source)
                        Text(
                            DateUtils.getRelativeTimeSpanString(h.playedAt).toString() + when (h.source) {
                                "jiosaavn" -> " · on JioSaavn (approximate time)"
                                "amazon" -> " · on Amazon Music (approximate time)"
                                else -> ""
                            },
                            color = RiffMuted, style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(start = 80.dp, bottom = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncStatusLine(sync: SyncState) {
    val text = when (sync) {
        SyncState.Idle -> "Not synced yet. Tap ⟳ to bring in your YouTube likes and playlists."
        is SyncState.Running -> "Syncing • ${sync.step}…"
        is SyncState.Done -> "Synced ${DateUtils.getRelativeTimeSpanString(sync.atMs)}" + if (sync.summary.isNotBlank()) " • ${sync.summary}" else ""
        is SyncState.Failed -> "Sync failed: ${sync.message}"
    }
    Text(
        text, color = if (sync is SyncState.Failed) Color(0xFFFF8A80) else RiffMuted,
        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

@Composable
private fun SignInBanner(onSignIn: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
            .background(RiffSurface, RoundedCornerShape(12.dp)).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Bring in your YouTube library", color = Color.White, fontWeight = FontWeight.SemiBold)
            Text("Likes and playlists sync both ways once you sign in.", color = RiffMuted, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.width(8.dp))
        Button(onClick = onSignIn, colors = ButtonDefaults.buttonColors(containerColor = RiffGreen, contentColor = Color.Black)) {
            Text("Sign in")
        }
    }
}

/** "N songs" line with shuffle, download-all and the big green play button. */
@Composable
internal fun TrackListHeader(subtitle: String, tracks: List<Track>, vm: MainViewModel, showDownloadAll: Boolean = true, from: String? = null) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(subtitle, color = RiffMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        if (showDownloadAll && tracks.isNotEmpty()) {
            IconButton(onClick = { vm.downloadAll(tracks) }) { Icon(Icons.Filled.Download, "Download all", tint = Color.White) }
        }
        IconButton(onClick = { if (tracks.isNotEmpty()) vm.play(tracks, tracks.indices.random(), shuffle = true, from = from) }) {
            Icon(Icons.Filled.Shuffle, "Shuffle play", tint = Color.White)
        }
        FilledIconButton(
            onClick = { if (tracks.isNotEmpty()) vm.play(tracks, 0, from = from) },
            modifier = Modifier.size(48.dp),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = RiffGreen, contentColor = Color.Black),
        ) { Icon(Icons.Filled.PlayArrow, "Play", modifier = Modifier.size(28.dp)) }
    }
}

@Composable
private fun DownloadRow(d: DownloadWithTrack, isCurrent: Boolean, onPlay: () -> Unit, onRetry: () -> Unit, onRemove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = d.state == DownloadState.DONE, onClick = onPlay)
            .padding(start = 16.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(d.thumbnailUrl, 52.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                d.title, color = if (isCurrent) RiffGreen else Color.White, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            when (d.state) {
                DownloadState.DONE -> Text("${d.artist} • ${formatBytes(d.totalBytes)}", color = RiffMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                DownloadState.QUEUED -> Text("Waiting…", color = RiffMuted, style = MaterialTheme.typography.bodySmall)
                DownloadState.DOWNLOADING -> {
                    val fraction = if (d.totalBytes > 0) d.bytes.toFloat() / d.totalBytes else null
                    if (fraction != null) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp, end = 8.dp), color = RiffGreen)
                    else LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 6.dp, end = 8.dp), color = RiffGreen)
                    Text(formatBytes(d.bytes), color = RiffMuted, style = MaterialTheme.typography.labelSmall)
                }
                DownloadState.FAILED -> Text("Failed: ${d.error ?: "unknown error"}", color = Color(0xFFFF8A80), style = MaterialTheme.typography.bodySmall, maxLines = 2)
            }
        }
        if (d.state == DownloadState.FAILED) IconButton(onClick = onRetry) { Icon(Icons.Filled.Refresh, "Retry", tint = Color.White) }
        IconButton(onClick = onRemove) { Icon(Icons.Filled.Close, "Remove download", tint = RiffMuted) }
    }
}

@Composable
internal fun EmptyNote(text: String) {
    Text(text, color = RiffMuted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 20.dp))
}

private fun formatBytes(bytes: Long): String = when {
    bytes <= 0 -> "—"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    else -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
}

/** Text-entry dialog for creating or renaming a playlist. */
@Composable
fun NamePlaylistDialog(title: String, initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, placeholder = { Text("My playlist") })
        },
        confirmButton = { TextButton(onClick = { onConfirm(name) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}


@Composable
internal fun AccountHeader(account: Account) {
    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Artwork(account.photoUrl, 56.dp, shape = CircleShape)
        Spacer(Modifier.width(14.dp))
        Column {
            Text(account.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            account.handle?.let { Text(it, color = RiffMuted, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
internal fun AccountRow(account: Account, selected: Boolean, onSelect: () -> Unit, onRemove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onSelect).padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(account.photoUrl, 40.dp, shape = CircleShape)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(account.name, color = Color.White)
            account.handle?.let { Text(it, color = RiffMuted, style = MaterialTheme.typography.bodySmall) }
        }
        if (selected) Icon(Icons.Filled.CheckCircle, "Selected", tint = RiffGreen)
        IconButton(onClick = onRemove) { Icon(Icons.Filled.Close, "Sign out of this account", tint = RiffMuted) }
    }
}

@Composable
private fun SignInFlow(step: SignInStep, onRetry: () -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    Column(
        Modifier.fillMaxSize().statusBarsPadding().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Sign in", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            IconButton(onClick = onCancel) { Icon(Icons.Filled.Close, "Cancel", tint = Color.White) }
        }
        when (step) {
            SignInStep.Preparing -> {
                CircularProgressIndicator()
                Text("Getting a sign-in code…", color = RiffMuted)
            }
            is SignInStep.ShowCode -> {
                var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
                LaunchedEffect(step) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
                val left = ((step.expiresAtMs - now) / 1000).coerceAtLeast(0)

                Text("1. Open this page on any device:", color = RiffMuted)
                Text(step.verificationUrl.removePrefix("https://"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                QrCode(step.verificationUrl, Modifier.size(180.dp))
                Text("2. Enter this code:", color = RiffMuted)
                Text(
                    step.userCode, fontSize = 34.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                    color = RiffGreen,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = {
                        scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("code", step.userCode))) }
                    }) { Text("Copy code") }
                    Button(
                        onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(step.verificationUrl))) },
                        colors = ButtonDefaults.buttonColors(containerColor = RiffGreen, contentColor = Color.Black),
                    ) { Text("Open on this phone") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Waiting for approval • %d:%02d left".format(left / 60, left % 60), color = RiffMuted)
                }
            }
            is SignInStep.Error -> {
                Text("Sign-in failed: ${step.message}", color = Color(0xFFFF8A80))
                Button(onClick = onRetry) { Text("Try again") }
            }
            is SignInStep.Done -> Unit
        }
    }
}

/** Renders a QR code with ZXing, drawn straight onto a Compose canvas. */
@Composable
private fun QrCode(content: String, modifier: Modifier) {
    val matrix = remember(content) { QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0) }
    Canvas(modifier.background(Color.White, RoundedCornerShape(8.dp)).padding(10.dp)) {
        val cell = size.minDimension / matrix.width
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            if (matrix[x, y]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell, cell))
        }
    }
}
