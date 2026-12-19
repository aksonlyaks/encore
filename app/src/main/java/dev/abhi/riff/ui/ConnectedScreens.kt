package dev.abhi.riff.ui

import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.abhi.riff.account.AmazonMusicAccount
import dev.abhi.riff.account.JioSaavnAccount
import dev.abhi.riff.playback.JioSaavnSync
import kotlinx.coroutines.launch

fun saavnLabel(category: String) = when (category) {
    "mix" -> "Daily mix"
    "topic" -> "JioSaavn mix"
    "liked" -> "Liked on JioSaavn"
    "recent" -> "Played on JioSaavn"
    else -> "JioSaavn playlist"
}

/** Settings › Connected accounts: count JioSaavn / Amazon plays in stats, mixes and For you. */
@Composable
fun ImportHistoryRow() {
    val on by dev.abhi.riff.playback.ExternalHistory.enabled.collectAsStateWithLifecycle()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val set: (Boolean) -> Unit = { v -> scope.launch { dev.abhi.riff.playback.ExternalHistory.setEnabled(v) } }
    Row(Modifier.fillMaxWidth().clickable { set(!on) }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Import listening history", color = Color.White)
            Text("Songs you play on JioSaavn and Amazon count in your stats, mixes and For you. Turning this off removes them.",
                color = RiffMuted, style = MaterialTheme.typography.bodySmall)
        }
        androidx.compose.material3.Switch(checked = on, onCheckedChange = set,
            colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = RiffGreen))
    }
}

/** Service screen section: how many plays were imported, plus the on/off switch. */
@Composable
fun ImportedHistorySection(source: String) {
    val count by dev.abhi.riff.library.Library.importedCount(source).collectAsStateWithLifecycle(initialValue = 0)
    val on by dev.abhi.riff.playback.ExternalHistory.enabled.collectAsStateWithLifecycle()
    Column {
        SectionHeader("Listening history")
        Text(
            when {
                !on -> "Import is off."
                count > 0 -> "$count plays imported. They show in Library › History with a label, and count in your stats and mixes."
                else -> "Nothing imported yet. Recently played songs are read on each sync."
            },
            color = RiffMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp),
        )
        ImportHistoryRow()
    }
}

/** Bottom-bar tab, shown only once something has synced. */
@Composable
fun JioSaavnTab(onOpenPlaylist: (String) -> Unit) {
    val synced by JioSaavnSync.synced.collectAsStateWithLifecycle()
    val sync by JioSaavnSync.status.collectAsStateWithLifecycle()
    val connected by JioSaavnAccount.connected.collectAsStateWithLifecycle()
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = 140.dp)) {
        item {
            Text("JioSaavn", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp))
        }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                val line = when {
                    sync.running -> sync.step + if (sync.total > 0) " · ${sync.done}/${sync.total}" else ""
                    sync.lastSync > 0 -> "Synced " + DateUtils.getRelativeTimeSpanString(sync.lastSync) + if (connected) "" else " · disconnected"
                    else -> ""
                }
                Text(line, color = RiffMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                if (connected && !sync.running) OutlinedButton(onClick = JioSaavnSync::start) { Text("Sync now") }
            }
            if (sync.running && sync.total > 0) LinearProgressIndicator(progress = { sync.done / sync.total.toFloat() }, color = RiffGreen,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        }
        synced.firstOrNull { it.category == "liked" }?.let { liked ->
            item {
                Row(Modifier.fillMaxWidth().clickable { onOpenPlaylist(liked.playlistId) }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    ShelfCard("Liked songs", "From JioSaavn", liked.image) { onOpenPlaylist(liked.playlistId) }
                }
            }
        }
        for ((cat, title) in listOf("recent" to "Recently played on JioSaavn", "mix" to "Your daily mixes", "topic" to "Mixes for you", "playlist" to "Your playlists")) {
            val row = synced.filter { it.category == cat }
            if (row.isEmpty()) continue
            item(key = "h-$cat") { SectionHeader(title) }
            item(key = "r-$cat") {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(row, key = { it.playlistId }) { j -> ShelfCard(j.name, saavnLabel(j.category), j.image) { onOpenPlaylist(j.playlistId) } }
                }
            }
        }
        sync.error?.let { item { Text(it, color = Color(0xFFFF8A80), modifier = Modifier.padding(16.dp)) } }
    }
}

@Composable
fun AmazonMusicRow(onClick: () -> Unit) {
    val connected by AmazonMusicAccount.connected.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Link, null, tint = Color.White)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text("Amazon Music (experimental)", color = Color.White)
            Text(if (connected) "Connected" else "Not connected", color = if (connected) RiffGreen else RiffMuted,
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** First step for Prime/Amazon Music: sign in and report what the web player returns. */
@Composable
fun AmazonMusicScreen(onBack: () -> Unit) {
    val connected by AmazonMusicAccount.connected.collectAsStateWithLifecycle()
    val sync by dev.abhi.riff.AmazonSync.status.collectAsStateWithLifecycle()
    var signingIn by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var probes by remember { mutableStateOf<List<JioSaavnAccount.Probe>>(emptyList()) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    if (signingIn) {
        ServiceSignIn(AmazonMusicAccount.HOME, onCancel = { signingIn = false }, onDone = { cookie ->
            signingIn = false
            if (cookie.isNullOrBlank()) Toast.makeText(context, "No Amazon session found — sign in first", Toast.LENGTH_LONG).show()
            else { AmazonMusicAccount.save(cookie); dev.abhi.riff.AmazonSync.start() }
        })
        return
    }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.padding(4.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
                Text("Amazon Music", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
        }
        item {
            Text(
                "Experimental. Sign in on Amazon Music's own page. Encore keeps only the session cookie, encrypted, and uses it only with Amazon Music. " +
                    "Sync opens Amazon's web player in the background, copies your playlists and library songs into Library › Playlists as " +
                    "\"Amazon · …\" (played from YouTube Music) and keeps them after you disconnect. Refreshes daily.",
                color = RiffMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        item {
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (connected) {
                    OutlinedButton(onClick = { AmazonMusicAccount.disconnect(); clearWebCookies(AmazonMusicAccount.HOME); probes = emptyList() }) { Text("Disconnect") }
                    Button(enabled = !testing, onClick = { testing = true; scope.launch { probes = AmazonMusicAccount.test() + dev.abhi.riff.AmazonCapture.test(context); testing = false } },
                        colors = ButtonDefaults.buttonColors(containerColor = RiffGreen)) { Text("Test", color = Color.Black) }
                } else {
                    Button(onClick = { signingIn = true }, colors = ButtonDefaults.buttonColors(containerColor = RiffGreen)) {
                        Text("Connect Amazon Music", color = Color.Black)
                    }
                }
                if (testing) CircularProgressIndicator(color = RiffGreen)
            }
        }
        item { ImportedHistorySection("amazon") }
        item { SectionHeader("Sync") }
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                when {
                    sync.running -> {
                        Text(sync.step + if (sync.total > 0) " · ${sync.done}/${sync.total}" else "", color = Color.White)
                        if (sync.total > 0) LinearProgressIndicator(progress = { sync.done / sync.total.toFloat() }, color = RiffGreen,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                        else LinearProgressIndicator(color = RiffGreen, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                    }
                    sync.lastSync > 0 -> Text("${sync.summary} · synced " + DateUtils.getRelativeTimeSpanString(sync.lastSync), color = Color.White)
                    else -> Text("Not synced yet", color = RiffMuted)
                }
                sync.error?.let { Text(it, color = Color(0xFFFF8A80), style = MaterialTheme.typography.bodySmall) }
                if (connected && !sync.running) {
                    Button(onClick = dev.abhi.riff.AmazonSync::start, colors = ButtonDefaults.buttonColors(containerColor = RiffGreen),
                        modifier = Modifier.padding(top = 8.dp)) { Text("Sync now", color = Color.Black) }
                }
            }
        }
        items(probes) { p ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text((if (p.ok) "✓ " else "✗ ") + p.label, color = if (p.ok) RiffGreen else Color.White)
                Text(p.summary, color = RiffMuted, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (probes.isNotEmpty()) item {
            OutlinedButton(onClick = { copyReport(context, probes, "Encore Amazon Music test") }, modifier = Modifier.padding(16.dp)) { Text("Copy report") }
        }
    }
}
