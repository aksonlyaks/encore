package dev.abhi.riff.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.media3.common.Player
import androidx.palette.graphics.Palette
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import dev.abhi.riff.PlayerConnection
import dev.abhi.riff.PlayerUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Dominant artwork colour, darkened so white text stays readable (the Spotify look). */
@Composable
fun rememberArtworkColor(url: String?, vivid: Boolean = false): Color {
    val context = LocalContext.current
    var color by remember { mutableStateOf(RiffSurface) }
    LaunchedEffect(url) {
        if (url == null) return@LaunchedEffect
        val request = ImageRequest.Builder(context).data(url).allowHardware(false).build()
        val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult
            ?: return@LaunchedEffect
        val argb = withContext(Dispatchers.Default) {
            val palette = Palette.from(result.image.toBitmap()).generate()
            if (vivid) palette.getVibrantColor(palette.getMutedColor(palette.getDominantColor(RiffSurface.toArgb())))
            else palette.getDarkVibrantColor(palette.getDominantColor(RiffSurface.toArgb()))
        }
        val hsl = FloatArray(3).also { ColorUtils.colorToHSL(argb, it) }
        hsl[2] = if (vivid) hsl[2].coerceIn(0.22f, 0.40f) else hsl[2].coerceAtMost(0.32f)
        color = Color(ColorUtils.HSLToColor(hsl))
    }
    return animateColorAsState(color, tween(600), label = "artwork").value
}

@Composable
fun MiniPlayer(state: PlayerUiState, onClick: () -> Unit, onTogglePlay: () -> Unit) {
    val np = state.nowPlaying ?: return
    val tint = rememberArtworkColor(np.artworkUrl)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(tint)
            .clickable(onClick = onClick),
    ) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Artwork(np.artworkUrl, 42.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(np.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(np.artist, color = RiffMuted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall)
            }
            PlayPauseIcon(state, onTogglePlay, small = true)
        }
        LinearProgressIndicator(
            progress = { if (state.durationMs > 0) state.positionMs.toFloat() / state.durationMs else 0f },
            color = Color.White,
            trackColor = Color.White.copy(alpha = 0.2f),
            drawStopIndicator = {},
            modifier = Modifier.fillMaxWidth().height(2.dp).padding(horizontal = 8.dp),
        )
    }
}

@Composable
private fun PlayPauseIcon(state: PlayerUiState, onClick: () -> Unit, small: Boolean) {
    if (state.isBuffering) {
        Box(Modifier.size(if (small) 48.dp else 64.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(24.dp), color = Color.White, strokeWidth = 2.dp)
        }
        return
    }
    val icon = if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow
    if (small) {
        IconButton(onClick = onClick) { Icon(icon, "Play/Pause", tint = Color.White) }
    } else {
        Box(
            Modifier.size(64.dp).clip(CircleShape).background(Color.White).clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, "Play/Pause", tint = Color.Black, modifier = Modifier.size(34.dp)) }
    }
}

@Composable
fun NowPlayingScreen(
    state: PlayerUiState,
    player: PlayerConnection,
    onCollapse: () -> Unit,
    onOpenQueue: () -> Unit,
    onStartRadio: () -> Unit,
    isLiked: Boolean = false,
    onToggleLike: () -> Unit = {},
    audioFormat: String? = null,
    onOpenSound: () -> Unit = {},
    onOpenInfo: () -> Unit = {},
    bottomContent: @Composable () -> Unit = {},
) {
    val np = state.nowPlaying ?: return
    val tint = rememberArtworkColor(np.artworkUrl, vivid = true)

    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize().background(RiffBackground).clickable(enabled = false) {}) {
        val viewportH = maxHeight
        // Edge-to-edge (16dp margins) like Spotify / the iOS lock screen, shrinking only on short screens.
        val artSize = minOf(maxWidth - 32.dp, viewportH - 380.dp).coerceAtLeast(200.dp)

        // Backdrop: the cover itself, heavily blurred (Android 12+), under a tint gradient.
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            coil3.compose.AsyncImage(
                model = np.artworkUrl, contentDescription = null,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().height(viewportH * 0.75f)
                    .blur(70.dp).alpha(0.55f),
            )
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to tint.copy(alpha = 0.85f), 0.55f to tint.copy(alpha = 0.35f), 1f to RiffBackground,
                ),
            ),
        )

        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onCollapse) {
                    Icon(Icons.Filled.KeyboardArrowDown, "Collapse", tint = Color.White)
                }
                Text(
                    if (state.radioSeed != null) "Playing from radio" else "Now playing",
                    color = Color.White, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                )
                IconButton(onClick = onOpenSound) { Icon(Icons.Filled.GraphicEq, "Sound and equalizer", tint = Color.White) }
                IconButton(onClick = onStartRadio) { Icon(Icons.Filled.Radio, "Start radio", tint = Color.White) }
                IconButton(onClick = onOpenQueue) {
                    Icon(Icons.AutoMirrored.Filled.QueueMusic, "Queue", tint = Color.White)
                }
            }
            Spacer(Modifier.height(12.dp))
            Artwork(
                np.artworkUrl, size = artSize, corner = 18.dp, hiRes = true,
                modifier = Modifier.shadow(24.dp, RoundedCornerShape(18.dp)),
            )
            Spacer(Modifier.height(20.dp))
            NowPlayingControlsCard(state, player, isLiked, onToggleLike, audioFormat, onOpenInfo)
            Spacer(Modifier.height(12.dp))
            Box(Modifier.padding(horizontal = 16.dp)) { Column { bottomContent() } }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** Frosted card holding title, seek bar and transport controls (the iOS lock screen look). */
@Composable
private fun NowPlayingControlsCard(
    state: PlayerUiState,
    player: PlayerConnection,
    isLiked: Boolean,
    onToggleLike: () -> Unit,
    audioFormat: String?,
    onOpenInfo: () -> Unit,
) {
    val np = state.nowPlaying ?: return
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(26.dp))
            .background(Color.White.copy(alpha = 0.10f))
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(np.title, color = Color.White, style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(np.artist, color = Color.White.copy(alpha = 0.72f), style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = onToggleLike) {
                Icon(
                    if (isLiked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    if (isLiked) "Remove from Liked songs" else "Add to Liked songs",
                    tint = if (isLiked) RiffGreen else Color.White,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
        val duration = state.durationMs.coerceAtLeast(1)
        Slider(
            value = if (dragging) dragValue else state.positionMs.toFloat() / duration,
            onValueChange = { dragging = true; dragValue = it },
            onValueChangeFinished = { player.seekTo((dragValue * duration).toLong()); dragging = false },
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = Color.White,
                inactiveTrackColor = Color.White.copy(alpha = 0.25f),
            ),
            modifier = Modifier.padding(top = 6.dp),
        )
        val shown = if (dragging) (dragValue * duration).toLong() else state.positionMs
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(formatDuration(shown), color = RiffMuted, style = MaterialTheme.typography.bodySmall)
            Text("-" + formatDuration((state.durationMs - shown).coerceAtLeast(0)), color = RiffMuted, style = MaterialTheme.typography.bodySmall)
        }
        audioFormat?.let {
            Text(
                it, color = RiffMuted, style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenInfo).padding(top = 2.dp),
                textAlign = TextAlign.Center,
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { player.toggleShuffle() }) {
                Icon(Icons.Filled.Shuffle, "Shuffle", tint = if (state.shuffle) RiffGreen else Color.White)
            }
            IconButton(onClick = { player.previous() }, enabled = state.hasPrevious) {
                Icon(Icons.Filled.SkipPrevious, "Previous", tint = Color.White, modifier = Modifier.size(40.dp))
            }
            PlayPauseIcon(state, { player.togglePlay() }, small = false)
            IconButton(onClick = { player.next() }, enabled = state.hasNext) {
                Icon(Icons.Filled.SkipNext, "Next", tint = Color.White, modifier = Modifier.size(40.dp))
            }
            IconButton(onClick = { player.cycleRepeat() }) {
                Icon(
                    if (state.repeatMode == Player.REPEAT_MODE_ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                    "Repeat",
                    tint = if (state.repeatMode == Player.REPEAT_MODE_OFF) Color.White else RiffGreen,
                )
            }
        }
        state.error?.let {
            Text("Playback error: $it", color = Color(0xFFFF8A80), style = MaterialTheme.typography.bodySmall)
        }
    }
}
