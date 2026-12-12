package dev.abhi.riff.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.abhi.riff.CrashLogs
import dev.abhi.riff.Updater
import dev.abhi.riff.playback.Downloads
import java.text.DateFormat
import java.util.Date

/** Settings row that opens the updates & crash logs page. */
@Composable
fun AppUpdatesRow(onClick: () -> Unit) {
    val state by Updater.state.collectAsStateWithLifecycle()
    val crashes by CrashLogs.entries.collectAsStateWithLifecycle()
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.SystemUpdate, null, tint = Color.White)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text("Updates & crash logs", color = Color.White)
            val sub = when (val s = state) {
                is Updater.State.Available -> "Version ${s.release.versionName} is available"
                else -> "Version ${CrashLogs.versionName()}" + if (crashes.isNotEmpty()) " · ${crashes.size} crash log(s)" else ""
            }
            Text(sub, color = if (state is Updater.State.Available) RiffGreen else RiffMuted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Pause / resume / cancel for the download queue, shown in Settings › Downloads. */
@Composable
fun DownloadQueueRow() {
    val st by Downloads.status.collectAsStateWithLifecycle()
    if (!st.active && !st.paused && st.remaining == 0) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        val line = when {
            st.paused -> "Paused · ${st.remaining} waiting"
            st.waitingForWifi -> "Waiting for Wi-Fi · ${st.remaining} waiting"
            st.active -> "Downloading ${st.title ?: ""} · ${st.remaining} left"
            else -> "${st.remaining} waiting"
        }
        Text(line, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (st.active && st.total > 0) {
            LinearProgressIndicator(
                progress = { st.bytes.toFloat() / st.total },
                color = RiffGreen,
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            )
        }
        Row {
            if (st.paused) Button(onClick = Downloads::resume) { Text("Resume") }
            else OutlinedButton(onClick = Downloads::pause) { Text("Pause") }
            Spacer(Modifier.width(12.dp))
            TextButton(onClick = Downloads::cancelAll) { Text("Cancel all") }
        }
    }
}

@Composable
fun AppUpdatesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val state by Updater.state.collectAsStateWithLifecycle()
    val source by Updater.source.collectAsStateWithLifecycle()
    val auto by Updater.autoCheck.collectAsStateWithLifecycle()
    val crashes by CrashLogs.entries.collectAsStateWithLifecycle()
    var draft by remember(source) { mutableStateOf(source) }
    var viewing by remember { mutableStateOf<CrashLogs.Entry?>(null) }
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }

    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.padding(4.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
                }
                Text("Updates & crash logs", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
        }

        item { SectionHeader("App updates") }
        item {
            Text(
                "Encore ${CrashLogs.versionName()} (build ${CrashLogs.versionCode()})",
                color = Color.White, modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        item {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                label = { Text("Update source") },
                placeholder = { Text("owner/repo or https://…/riff.json") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            )
        }
        item {
            Text(
                "A GitHub repo (its latest release with an .apk attached) or a link to a JSON file with " +
                    "versionCode, versionName, changelog and apkUrl. Updates must be signed with the same key as this app.",
                color = RiffMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        item {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                if (draft.trim() != source) {
                    Button(onClick = { Updater.setSource(draft) }) { Text("Save") }
                    Spacer(Modifier.width(12.dp))
                }
                OutlinedButton(
                    onClick = { Updater.check() },
                    enabled = draft.trim() == source && source.isNotBlank() && state !is Updater.State.Checking && state !is Updater.State.Downloading,
                ) { Text("Check for updates") }
            }
        }
        item {
            Row(
                Modifier.fillMaxWidth().clickable { Updater.setAutoCheck(!auto) }.padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Check automatically", color = Color.White)
                    Text("Once a day when you open Encore", color = RiffMuted, style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = auto, onCheckedChange = Updater::setAutoCheck, colors = SwitchDefaults.colors(checkedTrackColor = RiffGreen))
            }
        }
        item { UpdateStatus(state) }

        item { SectionHeader("Crash logs") }
        item {
            Text(
                "Saved on this phone only. They include your phone model, Android version and Encore's recent log, " +
                    "with sign-in tokens removed. Share one to report a problem.",
                color = RiffMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        if (crashes.isEmpty()) {
            item { Text("No crashes recorded.", color = RiffMuted, modifier = Modifier.padding(16.dp)) }
        } else {
            items(crashes, key = { it.file.name }) { e ->
                Row(
                    Modifier.fillMaxWidth().clickable { viewing = e }.padding(start = 16.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.BugReport, null, tint = if (e.kind == "Crash") Color(0xFFFF8A80) else Color(0xFFFFB74D))
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text("${e.kind} · ${fmt.format(Date(e.time))}", color = Color.White)
                        Text(e.summary, color = RiffMuted, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = { CrashLogs.share(context, e) }) { Icon(Icons.Filled.Share, "Share", tint = Color.White) }
                    IconButton(onClick = { CrashLogs.delete(e) }) { Icon(Icons.Filled.Delete, "Delete", tint = RiffMuted) }
                }
            }
            item {
                TextButton(onClick = CrashLogs::clear, modifier = Modifier.padding(horizontal = 8.dp)) { Text("Clear all") }
            }
        }
    }

    viewing?.let { e ->
        AlertDialog(
            onDismissRequest = { viewing = null },
            title = { Text("${e.kind} · ${fmt.format(Date(e.time))}") },
            text = {
                Text(
                    remember(e) { CrashLogs.read(e) },
                    fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 13.sp,
                    modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()),
                )
            },
            confirmButton = { TextButton(onClick = { CrashLogs.share(context, e) }) { Text("Share") } },
            dismissButton = { TextButton(onClick = { viewing = null }) { Text("Close") } },
        )
    }
}

@Composable
private fun UpdateStatus(state: Updater.State) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        when (state) {
            Updater.State.Idle -> Unit
            Updater.State.Checking -> {
                Text("Checking…", color = RiffMuted)
                LinearProgressIndicator(color = RiffGreen, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
            is Updater.State.UpToDate -> Text("You're on the latest version (${state.current}).", color = RiffMuted)
            is Updater.State.Failed -> Text(state.message, color = Color(0xFFFF8A80))
            is Updater.State.Available -> ReleaseCard(state.release) {
                Button(onClick = { Updater.download(state.release) }) {
                    Icon(Icons.Filled.Download, null); Spacer(Modifier.width(8.dp)); Text("Download & install")
                }
            }
            is Updater.State.Downloading -> ReleaseCard(state.release) {
                Column(Modifier.fillMaxWidth()) {
                    LinearProgressIndicator(progress = { state.progress }, color = RiffGreen, modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${(state.progress * 100).toInt()}%", color = RiffMuted, modifier = Modifier.weight(1f))
                        TextButton(onClick = Updater::cancel) { Text("Cancel") }
                    }
                }
            }
            is Updater.State.ReadyToInstall -> ReleaseCard(state.release) {
                Column {
                    if (!Updater.canInstall()) {
                        Text("Allow Encore to install apps, then tap Install.", color = Color(0xFFFFB74D), style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.width(4.dp))
                    }
                    Button(onClick = { Updater.install(state.file, context) }) { Text("Install") }
                }
            }
        }
    }
}

@Composable
private fun ReleaseCard(r: Updater.Release, actions: @Composable () -> Unit) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxWidth().background(RiffSurface, RoundedCornerShape(12.dp)).padding(16.dp),
    ) {
        Text("Encore ${r.versionName}", color = Color.White, fontWeight = FontWeight.Bold)
        if (r.changelog.isNotBlank()) {
            Text(
                r.changelog.take(1500), color = RiffMuted, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(vertical = 8.dp).heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
            )
        }
        r.pageUrl?.let { url ->
            Text(
                "Release page", color = RiffGreen, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(bottom = 8.dp).clickable {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                },
            )
        }
        actions()
    }
}

/** Pop-ups shown over the app: a new version is out, or Riff crashed last time. */
@Composable
fun MaintenanceDialogs(onOpenUpdates: () -> Unit) {
    val context = LocalContext.current
    val release by Updater.prompt.collectAsStateWithLifecycle()
    val crash by CrashLogs.unseen.collectAsStateWithLifecycle()

    release?.let { r ->
        AlertDialog(
            onDismissRequest = { Updater.dismissPrompt(false) },
            icon = { Icon(Icons.Filled.SystemUpdate, null) },
            title = { Text("Encore ${r.versionName} is available") },
            text = {
                Text(
                    r.changelog.ifBlank { "A new version is ready to install." }.take(800),
                    modifier = Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = { TextButton(onClick = { Updater.download(r); onOpenUpdates() }) { Text("Update") } },
            dismissButton = {
                Row {
                    TextButton(onClick = { Updater.dismissPrompt(true) }) { Text("Skip version") }
                    TextButton(onClick = { Updater.dismissPrompt(false) }) { Text("Later") }
                }
            },
        )
        return
    }

    crash?.let { e ->
        AlertDialog(
            onDismissRequest = CrashLogs::markSeen,
            icon = { Icon(Icons.Filled.BugReport, null) },
            title = { Text(if (e.kind == "ANR") "Encore froze last time" else "Encore crashed last time") },
            text = { Text("A crash log was saved on your phone. Share it so the problem can be fixed?\n\n${e.summary}") },
            confirmButton = { TextButton(onClick = { CrashLogs.share(context, e); CrashLogs.markSeen() }) { Text("Share log") } },
            dismissButton = { TextButton(onClick = CrashLogs::markSeen) { Text("Not now") } },
        )
    }
}
