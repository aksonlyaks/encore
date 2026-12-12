package dev.abhi.riff

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import coil3.compose.AsyncImage
import dev.abhi.riff.ui.Artwork
import dev.abhi.riff.ui.RiffBackground
import dev.abhi.riff.ui.RiffTheme
import dev.abhi.riff.ui.formatDuration
import dev.abhi.riff.ui.rememberArtworkColor
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Full-screen player shown over the lock screen (opt-in in Settings). Swipe up or press back to dismiss. */
class LockscreenActivity : ComponentActivity() {
    private lateinit var connection: PlayerConnection

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true)
        else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        enableEdgeToEdge()
        connection = PlayerConnection(applicationContext, lifecycleScope).also { it.connect() }
        setContent {
            RiffTheme {
                val state by connection.state.collectAsStateWithLifecycle()
                LockscreenPlayer(state, connection, onDismiss = ::finish)
            }
        }
    }

    override fun onDestroy() {
        connection.release()
        super.onDestroy()
    }
}

@Composable
private fun LockscreenPlayer(state: PlayerUiState, player: PlayerConnection, onDismiss: () -> Unit) {
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) { while (true) { now = LocalDateTime.now(); delay(1000) } }
    val np = state.nowPlaying
    val tint = rememberArtworkColor(np?.artworkUrl, vivid = true)

    BoxWithConstraints(
        Modifier.fillMaxSize().background(RiffBackground).pointerInput(Unit) {
            var total = 0f
            detectVerticalDragGestures(onDragStart = { total = 0f }, onDragEnd = { if (total < -150f) onDismiss() }) { _, dy -> total += dy }
        },
    ) {
        val artSize = minOf(maxWidth - 40.dp, maxHeight - 420.dp).coerceAtLeast(180.dp)
        if (np != null && Build.VERSION.SDK_INT >= 31) {
            AsyncImage(
                np.artworkUrl, null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().blur(80.dp).alpha(0.6f),
            )
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(tint.copy(alpha = 0.75f), tint.copy(alpha = 0.45f), Color.Black.copy(alpha = 0.7f)))))

        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(24.dp))
            Text(now.format(DateTimeFormatter.ofPattern("EEE d MMMM")), color = Color.White.copy(alpha = 0.9f), style = MaterialTheme.typography.titleMedium)
            Text(
                now.format(DateTimeFormatter.ofPattern("HH:mm")),
                color = Color.White, fontSize = 88.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif, lineHeight = 92.sp,
            )
            Spacer(Modifier.weight(1f))
            if (np != null) {
                Artwork(np.artworkUrl, artSize, corner = 20.dp, hiRes = true, modifier = Modifier.shadow(24.dp, RoundedCornerShape(20.dp)))
                Spacer(Modifier.height(20.dp))
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Color.Black.copy(alpha = 0.28f))
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(np.title, color = Color.White, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(np.artist, color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(formatDuration(state.positionMs), color = Color.White.copy(alpha = 0.6f), style = MaterialTheme.typography.labelSmall)
                        LinearProgressIndicator(
                            progress = { if (state.durationMs > 0) state.positionMs.toFloat() / state.durationMs else 0f },
                            color = Color.White, trackColor = Color.White.copy(alpha = 0.25f), drawStopIndicator = {},
                            modifier = Modifier.weight(1f).padding(horizontal = 10.dp).height(4.dp).clip(CircleShape),
                        )
                        Text("-" + formatDuration((state.durationMs - state.positionMs).coerceAtLeast(0)),
                            color = Color.White.copy(alpha = 0.6f), style = MaterialTheme.typography.labelSmall)
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { player.previous() }) {
                            Icon(Icons.Filled.SkipPrevious, "Previous", tint = Color.White, modifier = Modifier.size(40.dp))
                        }
                        Box(
                            Modifier.size(64.dp).clip(CircleShape).background(Color.White).clickable { player.togglePlay() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, "Play or pause",
                                tint = Color.Black, modifier = Modifier.size(34.dp))
                        }
                        IconButton(onClick = { player.next() }) {
                            Icon(Icons.Filled.SkipNext, "Next", tint = Color.White, modifier = Modifier.size(40.dp))
                        }
                    }
                }
            }
            Spacer(Modifier.weight(0.6f))
            Row(Modifier.clickable(onClick = onDismiss).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.KeyboardArrowUp, null, tint = Color.White.copy(alpha = 0.7f))
                Spacer(Modifier.width(4.dp))
                Text("Swipe up to close", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}
