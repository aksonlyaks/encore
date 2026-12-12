# Encore

A Spotify-style YouTube Music player for Android, built on NewPipeExtractor. GPL-3.0.

## Phase 1
- YouTube Music song search (falls back to regular YouTube search if the songs shelf is empty)
- Background playback with a notification, lock-screen and Bluetooth controls (Media3 `MediaLibraryService`)
- Mini-player and full-screen player with an artwork-tinted gradient, seek bar, shuffle and repeat
- A 512 MB audio cache and automatic re-resolution when a stream URL expires (HTTP 403)
- A PoToken provider ported from NewPipe (BotGuard running in a WebView)

## Phase 2
- Home: recently played (kept between launches), Quick picks (a radio seeded by your last song) and Trending music charts
- Search filters for Songs, Albums, Artists and Playlists, each with a detail page
- Album/playlist pages and artist pages (popular songs, albums, artist radio) with Spotify-style Play and Shuffle buttons
- A track menu with Play next, Add to queue and Start radio
- A queue screen: jump to a song, remove it or move it up
- Endless autoplay: when the queue runs out, the service adds songs from a YouTube Music radio (this works from the notification and Bluetooth too)

## Phase 2.5
- Google sign-in the way a smart TV does it (OAuth device flow ported from SmartTube): you approve a code at google.com/device, so Encore never sees your password
- The TV app's OAuth client is pulled from YouTube's TV web app at runtime, not hard-coded
- Multiple accounts and switching between them; refresh tokens are encrypted with an Android Keystore AES-GCM key
- A Liked songs test that tries YouTube Music (WEB_REMIX) and the TV client (VLLM/VLLL), shows what each returned, and plays whichever works
- Module: `core/account`

## Phase 3 (this build)
- Local-first library in Room (`core/library`): liked songs, playlists, play history, downloads. Works offline and signed out.
- Sync through the YouTube TV client (`TvLibrary`): Liked Music (`VLLM`, falls back to Liked videos `VLLL`), all pages, plus your playlists (`FEplaylist_aggregation`).
- Two-way likes: ♡ in Encore calls `like/like` / `like/removelike`; offline changes queue in `pending_actions`.
- YouTube playlists sync one-way; Encore playlists are fully editable ("Save an editable copy" for imported ones).
- Downloads go to a permanent Media3 cache checked before streaming; Wi-Fi only by default.
- Settings → "Export library debug file" shares the raw TV responses for fixing the parser.

## Phase 3.1
- Home shows the YouTube TV Music tab (`FEtopics_music`, as in SmartTube) as shelves: songs play, mixes start a radio, playlists open via the TV client, channels open the artist page. Cached for offline; more shelves load on scroll; pull to refresh. Signed-out users get charts and quick picks (YouTube returns no shelves without sign-in).

## Build
Requires JDK 17+ and an Android SDK with platform `android-37.1`.

    ./gradlew assembleDebug

The APK is written to `app/build/outputs/apk/debug/`.

## Modules
- `core/library`: Room database, sync, settings.
- `core/youtube`: the NewPipeExtractor wrapper (`YouTubeMusic`), the OkHttp downloader and the PoToken code
- `core/playback`: `PlaybackService` and `YouTubeStreamDataSource`, which fetches googlevideo streams the way YouTube's own clients do
- `core/account`: Google sign-in, encrypted accounts and the liked-songs test
- `app`: the Compose UI

## Updating when YouTube breaks
Change `newpipeExtractor` in `gradle/libs.versions.toml` to the newest tag, then rebuild.


## Phase 5a — Sound & quality (v0.5.0)

- Streaming quality: Automatic (High on Wi-Fi, Normal on mobile data), High, Normal, Data saver. Separate download quality (default High).
- Stream cache entries are keyed per quality tier, so switching tiers never mixes bytes.
- Equalizer: 10 bands with presets. Android 9+ uses DynamicsProcessing (EQ + gain + limiter); older phones map the 10 bands onto the platform Equalizer.
- Bass boost and surround (where the phone supports them), loudness boost up to +10 dB.
- Volume levelling from YouTube's per-video `loudnessDb` (read from the player response NewPipeExtractor already fetched).
- Spatial audio flag (Android 13+). The audio session is broadcast so Dolby / Wavelet / OEM effects can attach; Sound screen links to the phone's effect panel.
- Now Playing shows the actual format, e.g. "Opus · 160 kbps · 48 kHz".

## Phase 5b — Lyrics, sleep timer, transitions, song info (v0.5.1)

- Lyrics from LRCLIB: exact match, then searches with cleaned YouTube titles; a result is accepted only within ±4 s of the song's length. Synced lines highlight and auto-scroll; tap a line to seek. Cached on disk (misses for 3 days).
- Sleep timer: 5–90 minutes or end of song, with a 15 s fade-out.
- Smooth transitions: 0–12 s fade out/in around automatic song changes (single player, no overlap). The next song is preloaded 10 s ahead so streaming transitions stay gapless.
- Song info sheet: source, codec, bitrate, sample rate, channels, YouTube loudness and applied levelling, open/share links.
- `ksp.incremental=false` works around a KSP snapshot bug in this build environment.

## v0.5.2 — Non-music skipping and playback recovery

- SponsorBlock (as in SmartTube): skips `music_offtopic` sections by default, optionally `sponsor`/`selfpromo`. Uses the SHA-256 prefix endpoint; cached 3 days; skipped once per play; ignored if the video length doesn't match; never cuts more than 80% of a song.
- Playback recovery: waits for the network when offline, falls back from Opus to AAC on decoder errors, refreshes URLs and clears corrupt cache with backoff, plays another upload of the same song when one is unavailable, and otherwise announces and skips. A 20 s buffering stall counts as a failure.

## v0.6 — Look & discovery
- Now Playing: edge-to-edge high-res cover (letterbox-trimmed), blurred art backdrop, frosted controls card.
- Home screen widgets: large 4×4 (art on top) and compact 4×2; live progress and controls.
- Lock screen: square high-res art fed to the system media player; optional full-screen Encore player over the lock screen (Settings → Lock screen player; needs "Display over other apps").
- Genres: 21 genre tiles on Home → playlists + shuffled Genre Mix.
- AI mixes: prompt → ~25 songs. On-device by default; Gemini or Claude with your own key (Settings → AI mixes).

## v0.7 — Android Auto
- Tabs: Home (recent, your mixes, quick picks), Library (liked, downloads, playlists), Genres (one-tap mixes), Radio.
- Voice: "Hey Google, play <song/artist> on Encore"; car search button.
- Car/notification buttons: Like, Shuffle, Repeat, Start radio.
- Resume: queue + position saved; restored on car connect, Bluetooth play or the system resume card.
- Car artwork served via a local content provider (Android Auto can't load web URLs).
- Sideloaded: enable Android Auto developer settings → Unknown sources.

## v0.8.0 — Phase 6: background downloads, updater, crash logs
- Downloads run in a foreground service (notification with progress, Pause, Cancel all); pause state survives restarts; queue controls in Settings › Downloads.
- In-app updater: Settings › Updates & crash logs. Source is a GitHub repo (`owner/repo`, latest release with an .apk asset, tag `v0.8.1`) or an HTTPS JSON file `{"versionCode":12,"versionName":"0.8.1","changelog":"…","apkUrl":"https://…"}`. Daily auto-check; installs via Android's package installer.
- Builds are signed with `riff.keystore` (git-ignored) so updates install over each other. Keep it private.
- Crash logs: uncaught crashes plus ANRs/native crashes (Android 11+) saved to the phone with token redaction; prompt to share on next launch; view/share/clear in Settings.
- Widget taps open the full player.

## v0.9.0 — smarter Home, stats & taste profile
- Home rows keep loading when scrolled to the end (YouTube row continuations, else similar songs; up to 100). Quick picks and Trending reveal more as you scroll.
- "For right now": Morning / Afternoon / Evening / Late night, or a Drive mix when Android Auto is connected or the phone joins a Bluetooth device marked as the car (Settings › My car). No location used.
- Trending now (India / Global) and New releases (recent uploads by your favourite artists and genres).
- Listening stats: every listen is recorded on the phone (play_events table, DB v2 migration): top songs/artists/genres, minutes, by hour, streak, "you used to love".
- Taste profile (last 90 days): favourite and skipped artists, genres, artists per time of day/drive. Shapes For right now, AI mixes (only the text summary goes to Gemini/Claude). Reset in Stats.
- Android Auto Home: For right now, more recents/mixes/quick picks, Trending.

## v0.9.2 — Encore
- Renamed the app to **Encore** (package id unchanged, so updates install over earlier builds and keep your data).
- New adaptive launcher icon (replay arrow around a play button, neon green on dark), themed/monochrome icon for Android 13+, and a matching notification icon.
- Accent colour updated to the icon's neon green.
