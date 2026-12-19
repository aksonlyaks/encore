package dev.abhi.riff.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.transformations
import dev.abhi.riff.library.DownloadState
import dev.abhi.riff.TrackActions
import dev.abhi.riff.youtube.CollectionType
import dev.abhi.riff.youtube.MusicCollection
import dev.abhi.riff.youtube.Track

/** Crops letterboxed / 16:9 video thumbnails to a clean square, like an album cover. */
object SquareArt : coil3.transform.Transformation() {
    override val cacheKey = "riff-square"
    override suspend fun transform(input: android.graphics.Bitmap, size: coil3.size.Size) =
        dev.abhi.riff.playback.ArtworkBitmaps.squareCrop(input)
}

@Composable
fun Artwork(
    url: String?,
    size: Dp?,
    corner: Dp = 4.dp,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(corner),
    hiRes: Boolean = false,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val candidates = remember(url, hiRes) {
        if (hiRes) dev.abhi.riff.youtube.ArtworkUrls.candidates(url) else listOf(url)
    }
    var index by remember(candidates) { mutableStateOf(0) }
    val request = remember(candidates, index) {
        coil3.request.ImageRequest.Builder(context)
            .data(candidates.getOrNull(index))
            .apply { if (url?.contains("ytimg.com") == true) transformations(SquareArt) }
            .build()
    }
    AsyncImage(
        model = request,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        onError = { if (index < candidates.lastIndex) index++ },
        modifier = modifier
            .then(if (size != null) Modifier.size(size) else Modifier)
            .clip(shape)
            .background(RiffSurface),
    )
}

@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier) {
    Text(
        title,
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Bold,
        modifier = modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 10.dp),
    )
}

@Composable
fun TrackRow(
    track: Track,
    isCurrent: Boolean,
    onClick: () -> Unit,
    actions: TrackActions? = null,
    index: Int? = null,
    extraMenu: List<MenuAction> = emptyList(),
    source: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (index != null) {
            Text(
                "${index + 1}",
                color = if (isCurrent) RiffGreen else RiffMuted,
                modifier = Modifier.width(28.dp),
            )
        } else {
            Artwork(track.thumbnailUrl, 52.dp)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
            Text(
                track.title,
                color = if (isCurrent) RiffGreen else Color.White,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (source != null) { SourceBadge(source); Spacer(Modifier.width(6.dp)) }
                Text(
                    track.artist + if (track.durationSec > 0) " • ${formatDuration(track.durationSec * 1000)}" else "",
                    color = RiffMuted,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (actions != null) {
            val downloads by actions.downloadStates.collectAsStateWithLifecycle()
            if (downloads[track.videoId] == DownloadState.DONE) {
                Icon(Icons.Filled.DownloadDone, "Downloaded", tint = RiffGreen, modifier = Modifier.size(16.dp))
            }
            TrackMenu(track, actions, extraMenu)
        }
    }
}

/** Small label for a play imported from another service (null / unknown = nothing). */
@Composable
fun SourceBadge(source: String) {
    val (label, color) = when (source) {
        "jiosaavn" -> "JioSaavn" to Color(0xFF2BC5B4)
        "amazon" -> "Amazon" to Color(0xFF4FC3F7)
        else -> return
    }
    Text(
        label, color = color, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, maxLines = 1,
        modifier = Modifier.border(1.dp, color.copy(alpha = 0.6f), androidx.compose.foundation.shape.RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    )
}

/** Extra overflow-menu entry for a specific screen (e.g. "Remove from this playlist"). */
class MenuAction(val label: String, val icon: ImageVector, val onClick: () -> Unit)

@Composable
fun TrackMenu(track: Track, actions: TrackActions, extra: List<MenuAction> = emptyList()) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Filled.MoreVert, "More", tint = RiffMuted)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("Play next") },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, null) },
                onClick = { open = false; actions.playNext(track) },
            )
            DropdownMenuItem(
                text = { Text("Add to queue") },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null) },
                onClick = { open = false; actions.addToQueue(track) },
            )
            DropdownMenuItem(
                text = { Text("Start radio") },
                leadingIcon = { Icon(Icons.Filled.Radio, null) },
                onClick = { open = false; actions.startRadio(track) },
            )
            HorizontalDivider()
            val liked by actions.likedIds.collectAsStateWithLifecycle()
            val isLiked = track.videoId in liked
            DropdownMenuItem(
                text = { Text(if (isLiked) "Remove from Liked songs" else "Add to Liked songs") },
                leadingIcon = {
                    Icon(if (isLiked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, null, tint = if (isLiked) RiffGreen else Color.Unspecified)
                },
                onClick = { open = false; actions.toggleLike(track) },
            )
            DropdownMenuItem(
                text = { Text("Add to playlist") },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null) },
                onClick = { open = false; actions.addToPlaylist(track) },
            )
            val downloads by actions.downloadStates.collectAsStateWithLifecycle()
            val state = downloads[track.videoId]
            DropdownMenuItem(
                text = {
                    Text(
                        when (state) {
                            null, DownloadState.FAILED -> "Download"
                            DownloadState.DONE -> "Remove download"
                            else -> "Cancel download"
                        },
                    )
                },
                leadingIcon = { Icon(if (state == null || state == DownloadState.FAILED) Icons.Filled.Download else Icons.Filled.DownloadDone, null) },
                onClick = {
                    open = false
                    if (state == null || state == DownloadState.FAILED) actions.download(track) else actions.removeDownload(track)
                },
            )
            if (extra.isNotEmpty()) HorizontalDivider()
            extra.forEach { a ->
                DropdownMenuItem(
                    text = { Text(a.label) },
                    leadingIcon = { Icon(a.icon, null) },
                    onClick = { open = false; a.onClick() },
                )
            }
        }
    }
}

/** Search-result row for albums, playlists and artists (artists get a round image). */
@Composable
fun CollectionRow(item: MusicCollection, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(
            item.thumbnailUrl, 56.dp,
            shape = if (item.type == CollectionType.ARTIST) CircleShape else RoundedCornerShape(4.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(item.title, color = Color.White, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(item.subtitle, color = RiffMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Square card used in horizontal shelves (albums, recently played). */
@Composable
fun ShelfCard(title: String, subtitle: String, imageUrl: String?, round: Boolean = false, onClick: () -> Unit) {
    Column(Modifier.width(140.dp).clickable(onClick = onClick)) {
        Artwork(imageUrl, 140.dp, shape = if (round) CircleShape else RoundedCornerShape(6.dp))
        Text(
            title, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp),
        )
        Text(subtitle, color = RiffMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
    }
}

fun formatDuration(ms: Long): String {
    val total = ms / 1000
    return "%d:%02d".format(total / 60, total % 60)
}
