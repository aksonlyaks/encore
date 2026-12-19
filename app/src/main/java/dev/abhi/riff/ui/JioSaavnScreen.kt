package dev.abhi.riff.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.abhi.riff.account.JioSaavnAccount
import dev.abhi.riff.playback.JioSaavnSync
import androidx.compose.material3.LinearProgressIndicator
import android.text.format.DateUtils
import kotlinx.coroutines.launch

/** Settings row for the JioSaavn beta. */
@Composable
fun JioSaavnRow(onClick: () -> Unit) {
    val connected by JioSaavnAccount.connected.collectAsStateWithLifecycle()
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Link, null, tint = Color.White)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text("JioSaavn (beta)", color = Color.White)
            Text(if (connected) "Connected" else "Not connected", color = if (connected) RiffGreen else RiffMuted,
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Connect / test / disconnect the user's JioSaavn session. */
@Composable
fun JioSaavnScreen(onBack: () -> Unit) {
    val connected by JioSaavnAccount.connected.collectAsStateWithLifecycle()
    val sync by JioSaavnSync.status.collectAsStateWithLifecycle()
    var signingIn by remember { mutableStateOf(false) }
    var link by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    var probes by remember { mutableStateOf<List<JioSaavnAccount.Probe>>(emptyList()) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    if (signingIn) {
        ServiceSignIn(JioSaavnAccount.HOME, onCancel = { signingIn = false }, onDone = { cookie ->
            signingIn = false
            if (cookie.isNullOrBlank()) {
                Toast.makeText(context, "No JioSaavn session found — sign in first", Toast.LENGTH_LONG).show()
            } else {
                JioSaavnAccount.save(cookie)
                probes = emptyList()
                JioSaavnSync.start()
            }
        })
        return
    }

    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.padding(4.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
                }
                Text("JioSaavn (beta)", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
        }
        item {
            Text(
                "Sign in on JioSaavn's own page. Encore keeps only the session cookie, encrypted on this phone, " +
                    "and sends it only to jiosaavn.com. Your mixes, playlists and liked songs are copied into Library › Playlists " +
                    "as \"JioSaavn · …\" and play from YouTube Music. They stay on this phone even after you disconnect.",
                color = RiffMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        item {
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (connected) {
                    OutlinedButton(onClick = { JioSaavnAccount.disconnect(); clearWebCookies(); probes = emptyList() }) {
                        Text("Disconnect")
                    }
                } else {
                    Button(onClick = { signingIn = true }, colors = ButtonDefaults.buttonColors(containerColor = RiffGreen)) {
                        Text("Connect JioSaavn", color = Color.Black)
                    }
                }
            }
        }
        item { ImportedHistorySection("jiosaavn") }
        item { SectionHeader("Sync") }
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                when {
                    sync.running -> {
                        Text(sync.step + if (sync.total > 0) " · ${sync.done}/${sync.total}" else "", color = Color.White)
                        Spacer(Modifier.width(4.dp))
                        if (sync.total > 0) LinearProgressIndicator(progress = { sync.done / sync.total.toFloat() },
                            color = RiffGreen, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                        else LinearProgressIndicator(color = RiffGreen, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                    }
                    sync.lastSync > 0 -> Text(
                        "${sync.summary} · synced " + DateUtils.getRelativeTimeSpanString(sync.lastSync),
                        color = Color.White,
                    )
                    else -> Text("Not synced yet", color = RiffMuted)
                }
                sync.error?.let { Text(it, color = Color(0xFFFF8A80), style = MaterialTheme.typography.bodySmall) }
                if (connected && !sync.running) {
                    OutlinedButton(onClick = { JioSaavnSync.start() }, modifier = Modifier.padding(top = 8.dp)) { Text("Sync now") }
                }
                Text("Mixes refresh once a day while connected.", color = RiffMuted, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp))
            }
        }
        item { SectionHeader("Troubleshooting") }
        item {
            OutlinedTextField(
                value = link, onValueChange = { link = it }, singleLine = false,
                label = { Text("Paste a Daily Mix share (optional)") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
        }
        item {
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    enabled = !testing,
                    onClick = {
                        testing = true
                        scope.launch { probes = JioSaavnAccount.test(link.ifBlank { null }); testing = false }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RiffGreen),
                ) { Text("Test", color = Color.Black) }
                if (testing) CircularProgressIndicator(color = RiffGreen)
                if (probes.isNotEmpty()) {
                    OutlinedButton(onClick = { copyReport(context, probes) }) { Text("Copy report") }
                }
            }
        }
        items(probes) { p ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text((if (p.ok) "✓ " else "✗ ") + p.label, color = if (p.ok) RiffGreen else Color.White)
                Text(p.summary, color = RiffMuted, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (probes.isNotEmpty()) {
            item {
                Text(
                    "The report has only counts and field names — no songs, names or cookie values. Paste it to Claude.",
                    color = RiffMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ServiceSignIn(home: String, onCancel: () -> Unit, onDone: (String?) -> Unit) {
    BackHandler(onBack = onCancel)
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            IconButton(onClick = onCancel, modifier = Modifier.padding(4.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Cancel", tint = Color.White)
            }
            Text("Sign in, then tap Done", Modifier.weight(1f), color = Color.White)
            Button(
                onClick = {
                    val cookie = CookieManager.getInstance().getCookie(home)
                    clearWebCookies(home)
                    onDone(cookie)
                },
                colors = ButtonDefaults.buttonColors(containerColor = RiffGreen),
                modifier = Modifier.padding(end = 8.dp),
            ) { Text("Done", color = Color.Black) }
        }
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    webViewClient = object : WebViewClient() {
                        // Stay on the web: block intent:// and app-store links that try to open the JioSaavn app.
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                            request.url.scheme !in setOf("http", "https")
                    }
                    loadUrl(home)
                }
            },
        )
    }
}

/** Removes JioSaavn cookies from the WebView so the encrypted copy is the only one. */
internal fun clearWebCookies(home: String = JioSaavnAccount.HOME) {
    val cm = CookieManager.getInstance()
    val names = JioSaavnAccount.cookieNames(cm.getCookie(home))
    val domain = "." + android.net.Uri.parse(home).host.orEmpty().split('.').takeLast(2).joinToString(".")
    for (n in names) {
        cm.setCookie(home, "$n=; Max-Age=0; Path=/")
        cm.setCookie(home, "$n=; Max-Age=0; Path=/; Domain=$domain")
    }
    cm.flush()
}

internal fun copyReport(context: Context, probes: List<JioSaavnAccount.Probe>, title: String = "Encore JioSaavn test") {
    val text = "$title\n" + probes.joinToString("\n") { (if (it.ok) "✓ " else "✗ ") + it.label + ": " + it.summary }
    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Encore report", text))
    Toast.makeText(context, "Report copied", Toast.LENGTH_SHORT).show()
}
