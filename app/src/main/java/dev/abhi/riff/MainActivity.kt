package dev.abhi.riff

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import dev.abhi.riff.ui.RiffRoot
import dev.abhi.riff.ui.RiffTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33) {
            registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
                .launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        handle(intent)
        setContent { RiffTheme { RiffRoot(viewModel) } }
        Updater.maybeAutoCheck()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /** Widget taps carry "open_player" so the full player opens instead of Home. */
    private fun handle(intent: Intent?) {
        // "Share" from JioSaavn, Spotify, Gaana… → Import playlist.
        if (intent?.action == Intent.ACTION_SEND) {
            intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { dev.abhi.riff.playback.PlaylistImport.looksImportable(it) }?.let(viewModel::openImport)
            intent.action = null
        }
        if (intent?.getBooleanExtra("open_player", false) == true) {
            viewModel.requestOpenPlayer()
            intent.removeExtra("open_player")
        }
    }
}
