package dev.abhi.riff

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.asImage
import coil3.intercept.Interceptor
import coil3.request.ImageResult
import coil3.request.SuccessResult
import coil3.decode.DataSource
import dev.abhi.riff.account.FeedItem
import dev.abhi.riff.account.FeedShelf
import dev.abhi.riff.library.Library
import dev.abhi.riff.library.PlayEventEntity
import dev.abhi.riff.library.toEntity
import dev.abhi.riff.playback.Moment
import dev.abhi.riff.ui.HomeScreen
import dev.abhi.riff.ui.LyricsScreen
import dev.abhi.riff.ui.NowPlayingActions
import dev.abhi.riff.ui.NowPlayingScreen
import dev.abhi.riff.ui.RiffTheme
import dev.abhi.riff.ui.StatsScreen
import dev.abhi.riff.youtube.LyricLine
import dev.abhi.riff.youtube.Lyrics
import dev.abhi.riff.youtube.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.cancelChildren
import androidx.lifecycle.viewModelScope
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Calendar
import kotlin.random.Random

/**
 * Renders the real Compose screens with invented sample songs and generated cover art, for the
 * README. Nothing here talks to YouTube. Output: PNGs in app/build/showcase
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w393dp-h852dp-xhdpi")
class Showcase {

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val out = File("build/showcase").apply { mkdirs() }

    private fun t(id: String, title: String, artist: String, sec: Long = 214) = Track(id, title, artist, sec, "art://$id")

    private val songs = listOf(
        t("s01", "Neon Monsoon", "Kavya Rao"), t("s02", "Paper Lanterns", "The Hollow Pines"),
        t("s03", "Midnight Chai", "Arjun Mehta"), t("s04", "Glass Horizon", "Luma Tide"),
        t("s05", "Slow Burn", "Ira & The Static"), t("s06", "Coastline Drive", "Northbound"),
        t("s07", "Saffron Sky", "Meera Sen"), t("s08", "Echo Garden", "Velvet Atlas"),
        t("s09", "Static Hearts", "Nova Lane"), t("s10", "City of Rain", "Rohan Dev"),
        t("s11", "Golden Hour", "Sunday Bloom"), t("s12", "Afterglow", "Kavya Rao"),
    )

    private fun installImages() {
        rule.mainClock.autoAdvance = false
        // No playback service in these renders: make binding to it fail cleanly.
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        org.robolectric.Shadows.shadowOf(app).declareComponentUnbindable(
            android.content.ComponentName(app, dev.abhi.riff.playback.PlaybackService::class.java),
        )
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val loader = ImageLoader.Builder(ctx)
            .coroutineContext(Dispatchers.Unconfined)
            .components { add(ArtInterceptor()) }
            .build()
        SingletonImageLoader.setUnsafe(loader)
    }

    private fun save(name: String) {
        // Screens have endless tickers (live position, animations); step the clock by hand.
        repeat(20) { rule.mainClock.advanceTimeBy(100); Thread.sleep(50) }
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun nowPlayingState(): PlayerUiState {
        val s = songs[0]
        return PlayerUiState(
            nowPlaying = NowPlaying(s.videoId, s.title, s.artist, s.thumbnailUrl),
            isPlaying = true, positionMs = 47_000, durationMs = 214_000,
            hasNext = true, hasPrevious = true, queue = songs, currentIndex = 0,
        )
    }

    private val lyrics = LyricsUi.Ready(
        "s01",
        Lyrics(
            synced = listOf(
                0L to "♪", 9_000L to "Streetlights hum a quiet tune", 14_000L to "Clouds roll in like they always do",
                19_000L to "I count the drops along the glass", 24_000L to "Wishing that the night would last",
                30_000L to "Oh, neon monsoon", 35_000L to "Paint the city blue", 40_000L to "Every colour falling down",
                45_000L to "Brings me back to you", 51_000L to "Oh, neon monsoon", 56_000L to "Wash the world brand new",
                62_000L to "Dancing in the silver rain", 67_000L to "Only me and you",
            ).map { LyricLine(it.first, it.second) },
            plain = null,
        ),
    )

    @Test fun nowPlaying() {
        installImages()
        val player = PlayerConnection(ApplicationProvider.getApplicationContext(), kotlinx.coroutines.MainScope())
        rule.setContent {
            RiffTheme {
                NowPlayingScreen(
                    state = nowPlayingState(), player = player, onCollapse = {}, onOpenQueue = {}, onStartRadio = {},
                    isLiked = true, audioFormat = "Opus · 160 kbps · 48 kHz",
                    bottomContent = { NowPlayingActions(nowPlayingState(), lyrics, {}, {}, {}) },
                )
            }
        }
        save("now_playing")
    }

    @Test fun lyrics() {
        installImages()
        val player = PlayerConnection(ApplicationProvider.getApplicationContext(), kotlinx.coroutines.MainScope())
        rule.setContent { RiffTheme { LyricsScreen(nowPlayingState(), lyrics, player, {}, {}) } }
        save("lyrics")
    }

    @Test fun home() {
        installImages()
        runBlocking {
            Library.dao.upsertTracks(songs.map { it.toEntity() })
            songs.take(8).forEachIndexed { i, s -> Library.dao.insertHistory(dev.abhi.riff.library.HistoryEntity(videoId = s.videoId, playedAt = System.currentTimeMillis() - i * 600_000L)) }
        }
        val vm = MainViewModel(ApplicationProvider.getApplicationContext())
        val mix = { id: String, title: String, sub: String -> FeedItem.Mix("s$id", "RD$id", title, sub, "art://mix$id") }
        val state = HomeUiState(
            loading = false,
            quickPicks = songs.shuffled(Random(3)), charts = songs.reversed(),
            moment = Moment.now(false), momentTracks = songs.shuffled(Random(7)),
            newReleases = songs.shuffled(Random(11)),
            feed = listOf(
                FeedShelf("Mixed for you", listOf(mix("01", "My Supermix", "Kavya Rao, Luma Tide, Northbound"), mix("02", "Chill Mix", "Velvet Atlas, Sunday Bloom"), mix("03", "Discover Mix", "New music for you"), mix("04", "Bollywood Mix", "Arjun Mehta, Meera Sen"))),
                FeedShelf("Listen again", songs.drop(4).map { FeedItem.Song(it) }),
            ),
        )
        // Keep the screen on sample data only: stop the view model's own network loads.
        val until = System.currentTimeMillis() + 10_000
        while (vm.recent.value.isEmpty() && System.currentTimeMillis() < until) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(50)
        }
        vm.viewModelScope.coroutineContext.cancelChildren()
        @Suppress("UNCHECKED_CAST")
        val f = MainViewModel::class.java.getDeclaredField("_home").apply { isAccessible = true }.get(vm) as MutableStateFlow<HomeUiState>
        f.value = state
        rule.setContent { RiffTheme { androidx.compose.material3.Surface(color = dev.abhi.riff.ui.RiffBackground) { HomeScreen(vm, onSearch = {}, onOpen = {}) } } }
        repeat(10) { rule.mainClock.advanceTimeBy(100); Thread.sleep(50) }
        f.value = state // cancelled loads may have cleared parts of it
        save("home")
    }

    @Test fun stats() {
        installImages()
        val rnd = Random(42)
        val now = System.currentTimeMillis()
        runBlocking {
            Library.dao.upsertTracks(songs.map { it.toEntity() })
            val weights = listOf(9, 7, 6, 5, 4, 4, 3, 3, 2, 2, 1, 1)
            repeat(260) {
                val idx = run { var r = rnd.nextInt(weights.sum()); weights.indexOfFirst { w -> r -= w; r < 0 } }
                val at = now - rnd.nextLong(0, 28L * 86_400_000)
                val hour = listOf(8, 9, 13, 18, 19, 20, 21, 22, 23)[rnd.nextInt(9)]
                val cal = Calendar.getInstance().apply { timeInMillis = at; set(Calendar.HOUR_OF_DAY, hour) }
                val skipped = rnd.nextInt(10) == 0
                Library.dao.insertPlayEvent(
                    PlayEventEntity(
                        videoId = songs[idx].videoId, playedAt = cal.timeInMillis,
                        listenedMs = if (skipped) 12_000 else 200_000, durationMs = 214_000,
                        skipped = skipped, completed = !skipped, hour = hour, driving = hour in 8..9,
                        genre = listOf("indie", "lofi", "bollywood", null)[rnd.nextInt(4)],
                    ),
                )
            }
        }
        val vm = MainViewModel(ApplicationProvider.getApplicationContext())
        rule.setContent { RiffTheme { androidx.compose.material3.Surface(color = dev.abhi.riff.ui.RiffBackground) { StatsScreen(vm, onBack = {}) } } }
        repeat(30) { rule.mainClock.advanceTimeBy(100); Thread.sleep(100) }
        save("stats")
    }
}

/** Generates abstract cover art for `art://<id>` so screenshots need no network. */
private class ArtInterceptor : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val key = chain.request.data.toString()
        val rnd = Random(key.hashCode())
        val size = 512
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val palettes = listOf(
            0xFF2EE68A to 0xFF0B3D5C, 0xFFFF5C8A to 0xFF2A1046, 0xFFFFC24B to 0xFFB2361F,
            0xFF6C4BFF to 0xFF0E1A2B, 0xFF00C2D1 to 0xFF113A2E, 0xFFFF8A3D to 0xFF5B1A6B,
        )
        val (a, b) = palettes[rnd.nextInt(palettes.size)]
        c.drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, size.toFloat(), size.toFloat(), a.toInt(), b.toInt(), Shader.TileMode.CLAMP) })
        repeat(3 + rnd.nextInt(3)) {
            val x = rnd.nextFloat() * size; val y = rnd.nextFloat() * size; val r = 60f + rnd.nextFloat() * 220f
            c.drawCircle(x, y, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(x, y, r, 0x66FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
            })
        }
        val wave = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF; strokeWidth = 6f; style = Paint.Style.STROKE }
        repeat(4) { i ->
            val path = android.graphics.Path(); val base = size * (0.55f + i * 0.09f)
            path.moveTo(0f, base)
            for (x in 0..size step 16) path.lineTo(x.toFloat(), base + kotlin.math.sin((x + i * 40) / 40.0).toFloat() * 18f)
            c.drawPath(path, wave)
        }
        return SuccessResult(image = bmp.asImage(), request = chain.request, dataSource = DataSource.MEMORY)
    }
}
