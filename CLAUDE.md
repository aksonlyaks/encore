# CLAUDE.md — Encore developer notes

Encore (formerly **Riff**) is a personal, GPL-3.0 Spotify-style YouTube Music player for Android with Android Auto, built on NewPipeExtractor. This file holds the project context, build notes and development history. User-facing information lives in `README.md`.

## Project facts
- Package / applicationId: `dev.abhi.riff` (kept after the rename so updates install over old builds; Kotlin packages and class names still say `riff`).
- User-visible name: **Encore**. Use "Encore" in every UI string, notification, widget and Android Auto label.
- Accent green `#2EE68A` (`RiffGreen` in `ui/Theme.kt`); launcher icon background `#0B1F17`.
- Repo: `github.com/aksonlyaks/encore` (public). Releases feed the in-app updater.

## Build
- AGP 9.5.3, built-in Kotlin 2.5.0, Gradle 9.9.4, JDK 17+, compileSdk 37.1, minSdk 26, targetSdk 36, core-library desugaring.
- Compose BOM 2026.12.00, Media3 1.11.1, NewPipeExtractor v0.27.1, Coil 3.7.0, Room 2.8.5 + KSP.
- `./gradlew assembleDebug lintDebug` — APK in `app/build/outputs/apk/debug/`.
- Builds run online (offline Gradle failed in the build sandbox).
- `ksp.incremental=false` in `gradle.properties` works around a KSP snapshot bug.
- Always confirm BUILD SUCCESSFUL, lint 0 errors, and the APK's version with `aapt2 dump badging` (APK size alone is not proof of a new build).

## Signing
- **Release builds** (`./gradlew assembleRelease && scripts/sign-release.sh`) are R8-shrunk and signed with `encore-release.jks` (RSA 4096, alias `encore`, SHA-256 `4E:F1:EA:D3:…:D4:D6`) plus the rotation lineage `encore-signing.lineage` (old key → new key, rotation from Android 9 / API 28).
  - Android 9+ sees the new key and accepts it as an update over builds signed with the old key; Android 8.x still verifies the old key's v2 signature.
  - Passwords live in `keystore.properties`. `*.jks`, `riff.keystore`, `keystore.properties` and `*.lineage` are git-ignored — never commit them.
  - Keep **both** keys and the lineage file backed up: the old key is still needed while minSdk < 28.
- **Debug builds** are still signed with the old key `riff.keystore` (alias `androiddebugkey`, password `android`, SHA-256 `51:DC:7E:75:…:53:3C`). A debug build installs over a release build only on Android 8.x; on 9+ it is treated as a downgrade of signing — use release builds for real installs.
- R8 keep rules are in `app/proguard-rules.pro` (NewPipeExtractor, Rhino, nanojson, jsoup, JS bridge, and all `dev.abhi.riff` classes are kept).

## Modules
- `app` — Compose UI, `MainViewModel`, updater (`Updater.kt`), crash logs (`CrashLogs.kt`), AI mixes (`AiMix.kt`), stats screen.
- `core/youtube` — NewPipeExtractor wrapper (`YouTubeMusic`), OkHttp downloader, PoToken (BotGuard in a WebView), lyrics, genres, trending/new releases (`Browse.kt`).
- `core/playback` — `PlaybackService` (Media3 `MediaLibraryService`), `YouTubeStreamDataSource`, `AutoBrowser` (Android Auto), downloads + `DownloadService`, SponsorBlock, audio effects, widgets, lock screen player, `PlayStats`, `DriveDetector`, `Taste`. Depends on `core/account`.
- `core/account` — TV-style Google sign-in (OAuth device flow), `SecureStore` (Android Keystore AES-GCM), `TvMusicFeed`, `TvLibrary`.
- `core/library` — Room DB (`LibraryDb`, v4: `MIGRATION_1_2` adds `play_events`, `MIGRATION_2_3` adds `play_events.source`, `MIGRATION_3_4` adds `history.source` and backfills imported plays), sync, settings.

## Conventions and gotchas
- In `MainViewModel`, declare every property used by `init` **above** the `init` block. Coroutines on `Main.immediate` run synchronously, so a later declaration is still null (this caused the v0.9.0 launch crash).
- Avoid APIs above minSdk without checks (lint `NewApi`), e.g. `SortedSet.reversed()` (API 35) → use `.distinct().sortedDescending()`.
- Use the platform `registerReceiver` (not `ContextCompat`), and don't call `NotificationCompat.setSilent` (old androidx.core).
- Starting `DownloadService` from the background can be refused — always wrap in `runCatching`; `onTimeout` handles Android 15's 6-hour dataSync cap.
- Never log or export tokens; crash logs and the debug dump redact them.
- AI providers only ever receive the user's prompt and the taste-profile text summary — never raw history.
- Suggestion lists go through `ContentFilter` (`core/youtube`): use `.musicOnly()` on radio/mix/chart/feed results, never on search results.
- Song genres come from `GenreResolver` (`core/playback`): song/artist cache → iTunes Search → MusicBrainz artist tags → radio-neighbour vote; throttled (Apple ≥4 s apart, paused 2 min after a 403), network failures are not cached as "unknown".
- Android Auto lyrics: the session player is `CarLyricsPlayer` (a `ForwardingSimpleBasePlayer` over ExoPlayer) that swaps the artist for the current synced lyric line while a car is connected and `CarLyrics` is on. Listeners that need real metadata (history, stats, widgets) must attach to the raw ExoPlayer (`activePlayer`), not `session.player`.
- Suggestions pipeline (`Browse.polish`): `musicOnly()` → `Versions.clean` (original over covers/live/slowed edits, one upload per song) → `Signals.rerank` (skips/likes from `play_events`). `Browse.personalRadio` (signed-in TV `next`, via `TvPersonal`) is tried first when the user enabled it.
- `TvPersonal` (core/account): opt-in; reports plays to YouTube history through the TV `player` response's `videostatsPlaybackUrl` (+ `ver=2&cpn=…`), and reads personal radio from TV `next` (only tiles whose watchEndpoint playlistId starts with `RD`). Untested against a live account from the build sandbox — Settings shows the last report result.
- `PlaylistImport` (core/playback): JioSaavn `api.php?__call=webapi.get&token=…`, Spotify embed page `__NEXT_DATA__` `trackList`, schema.org `ld+json` (Gaana, Apple Music), YouTube via `Browse.playlist`; matched on YouTube Music by title words + artist + length (±4 s). Share intent `ACTION_SEND text/plain` opens it.
- `JioSaavnAccount` (core/account, beta): WebView sign-in on jiosaavn.com → cookie in `SecureStore("jiosaavn")`, WebView copies expired; sent only to jiosaavn.com (also by `PlaylistImport`). `test()` probes `webapi.get` for a pasted link plus candidate calls and reports only HTTP codes, key names, list sizes and cookie names.
- `JioSaavnSync` (core/playback): `webapi.getLaunchData` mixes/topic_mixes → `mix.getDetails listid`; `library.getAll` (song ids → `song.getDetails pids`, playlist ids → `playlist.getDetails listid`); matched via `PlaylistImport.match` with a disk cache (`jiosaavn_matches.json`); written as local playlists "JioSaavn · …" (replaced each sync, map in prefs `jiosaavn_sync`). Daily on app start while connected. Disconnect removes only the cookie — synced playlists stay.
- JioSaavn UI: `JioSaavnSync.synced` (category mix/topic/playlist/liked + cover) drives the Home "From JioSaavn" row, the JioSaavn bottom tab (only when non-empty) and Android Auto (Home "Your JioSaavn mixes" grid, Library › JioSaavn folder; synced playlists hidden from the generic Playlists list). Rotated mixes are deleted on sync. Settings › Library Sync now also syncs JioSaavn.
- `AmazonMusicAccount` (experimental): WebView sign-in on music.amazon.in, encrypted cookie, `test()` reports `config.json` field presence only. No sync yet. `AmazonCapture` (app) loads the web player hidden with the session, hooks fetch/XHR to record the player's own API JSON; test reports shapes/interface names only. `AmazonSync` (app): `my/playlists` → playlist tiles (`primaryLink` deeplink with playlists/…), `my/songs` + each playlist page → `*RowItemElement` rows (primaryText title, secondaryText* artist/duration) → matched → local "Amazon · …" playlists; daily, Sync now (also Settings Sync now).
- `ExternalHistory` (core/playback): imported plays are `play_events` rows with `source` = jiosaavn/amazon (null = played in Encore). Services give only a recent list, mostly without times, so each sync imports only songs above last sync's top two (`head_<source>` in prefs `external_history`), timed evenly since the last sync (first sync: across 3 days). Imported plays also get `history` rows with `source` (Library › History shows a `SourceBadge`); Home recents (`dao.recent`) and the 30 s repeat check ignore them. Switch off → `clearImportedPlays()` (play_events + history). JioSaavn history: launch-data sections named hist/recent, else candidate calls (`webapi.getHistory`, `user.getHistory`, …) — unconfirmed, see the Test report. Amazon: sections headed "Recently played" on `my/recently-played` or Home (rows or tiles linking a track).
- Queue order: `PlayerUiState.upNextOrder` walks `currentTimeline.getNextWindowIndex(…, REPEAT_MODE_OFF, shuffleModeEnabled)`; `QueueScreen` lists that, not raw indices. Move-up is hidden while shuffled.
- Search home (`SearchHome.kt`): shown while the query is blank — `SearchHistory` (prefs `search_history`, recorded on song play / collection open / IME submit / voice), Trending = `home.charts`, Browse all = `Genres.all` tiles with `ArtworkProvider.genre` art. Mic = `RecognizerIntent`.
- Player: `vm.play(…, from = "…")` sets `playingFrom`; `PlayerPlaylists` shows it plus `vm.recommendFor(track)` (film from `(From "X")` / `- X` in the title, main artist "hits", genre query → playlist search, interleaved, cached per song; `recommended.first` is `…id` while loading).
- Search jobs: `runSearch` rethrows `CancellationException` and drops results when the query/filter changed (`isStale`) — typing and the IME Search key cancel the previous job, and R8 turns its message into gibberish like "pn3 was cancelled".
- Library sections order: Playlists, History, For you, Liked, Downloads; the open section lives in `vm.librarySection` (prefs `home` › `library_section`), not `rememberSaveable`, because `LibraryScreen` is disposed when a playlist route is pushed.
- Home extras: `vm.loadHomeExtras()` → `usuals` (top tracks 30 d with ≥2 plays, then recents), `stations` (top artists 90 d + a seed song → `startRadio`), `forYou` row.
- Android Auto Home must stay short: while driving the head unit shows only the first few items of a list, so `AutoBrowser.home()` returns one play tile plus section folders (`home:moment`, `home:saavn`, `recent`, `home:mixes`, `picks`, `trending`), never flat song lists.
- When YouTube breaks: bump `newpipeExtractor` in `gradle/libs.versions.toml` to the newest tag and rebuild.

## README screenshots
- `app/src/test/java/dev/abhi/riff/Showcase.kt` renders the real Compose screens (Home, Now Playing, Lyrics, Stats) on the JVM with Robolectric, sample songs and generated cover art — no network, no emulator.
- Run `./gradlew :app:testDebugUnitTest --tests '*Showcase*'` → raw PNGs in `app/build/showcase/`; then frame them into `docs/screenshots/` (rounded frames + `overview.png` strip).
- The view model's own loads are cancelled so only sample data shows; the playback service is made unbindable in tests.
- Android Auto can't be rendered this way — capture it with the Desktop Head Unit or in the car.

## Store metadata
- Fastlane tree in `fastlane/metadata/android/en-US/` (title, short/full description, 512 px icon, phone screenshots, `changelogs/<versionCode>.txt`) for IzzyOnDroid / F-Droid. Add a changelog file with every release.
- `dependenciesInfo` is disabled so the APK has no Google dependency blob (IzzyOnDroid/F-Droid requirement).
- Obtainium badge link lives in the README (`docs/badges/obtainium.png`).

## Release process
1. Bump `versionCode` / `versionName` in `app/build.gradle.kts`; add a history entry below and `fastlane/.../changelogs/<versionCode>.txt`.
2. `./gradlew assembleRelease lintRelease && scripts/sign-release.sh` → `app/build/outputs/apk/release/Encore-vX.Y.Z.apk`; verify badging and `apksigner verify --print-certs`.
3. Push to `main`, then create a GitHub release tagged `vX.Y.Z` with the signed release APK attached (first non-draft release with an `.apk` asset is what the updater picks).

## Development history

### Phase 1
- YouTube Music song search (falls back to regular YouTube search if the songs shelf is empty)
- Background playback with notification, lock-screen and Bluetooth controls (Media3 `MediaLibraryService`)
- Mini-player and full-screen player with artwork-tinted gradient, seek bar, shuffle and repeat
- 512 MB audio cache; automatic re-resolution when a stream URL expires (HTTP 403)
- PoToken provider ported from NewPipe (BotGuard in a WebView)

### Phase 2
- Home: recently played, Quick picks (radio seeded by last song), Trending music charts
- Search filters for Songs, Albums, Artists, Playlists with detail pages; Play/Shuffle buttons
- Track menu (Play next, Add to queue, Start radio); queue screen
- Endless autoplay from a YouTube Music radio (works from notification and Bluetooth)

### Phase 2.5
- TV-style Google sign-in (OAuth device flow ported from SmartTube); TV OAuth client pulled from YouTube's TV web app at runtime
- Multiple accounts; refresh tokens encrypted with an Android Keystore AES-GCM key
- Liked-songs probe across WEB_REMIX and TV clients (VLLM/VLLL)

### Phase 3
- Local-first Room library: liked songs, playlists, history, downloads; works offline and signed out
- Sync via YouTube TV client: Liked Music (`VLLM`, fallback `VLLL`) and playlists (`FEplaylist_aggregation`)
- Two-way likes (`like/like`, `like/removelike`), offline changes queued in `pending_actions`
- YouTube playlists sync one-way; local playlists fully editable
- Downloads into a permanent Media3 cache (Wi-Fi only by default); "Export library debug file"

### Phase 3.1
- Home shows the YouTube TV Music tab (`FEtopics_music`) as shelves, cached offline, more on scroll, pull to refresh

### Phase 5a — Sound & quality (v0.5.0)
- Streaming/download quality tiers; cache keyed per tier
- 10-band EQ (DynamicsProcessing on Android 9+), bass boost, surround, loudness boost
- Volume levelling from YouTube `loudnessDb`; spatial audio flag; audio session broadcast for Dolby/Wavelet
- Now Playing shows actual format

### Phase 5b — Lyrics, sleep timer, transitions, song info (v0.5.1)
- LRCLIB lyrics (±4 s length match), synced highlighting, tap to seek, disk cache
- Sleep timer with fade-out; 0–12 s smooth transitions with 10 s preload
- Song info sheet

### v0.5.2 — Non-music skipping and playback recovery
- SponsorBlock `music_offtopic` skip (optional sponsor/selfpromo), hash-prefix API, max 80% cut
- Recovery: network wait, Opus→AAC fallback, URL refresh, alternate uploads, 20 s stall = failure

### v0.6 — Look & discovery
- Edge-to-edge Now Playing art, widgets (4×4, 4×2), lock screen player, 21 genres, AI mixes

### v0.7 — Android Auto
- Home/Library/Genres/Radio tabs, voice search, Like/Shuffle/Repeat/Radio buttons, resume, artwork via content provider

### v0.8.0 — Phase 6
- Foreground download service with pause/resume/cancel; in-app updater (GitHub releases or JSON); fixed signing key; crash/ANR logs with redaction; widget taps open the player

### v0.9.0 — Smarter Home, stats & taste profile
- Rows that keep loading; "For right now" (time of day / drive via Android Auto or car Bluetooth); Trending (India/Global); New releases
- Listening stats (`play_events`, DB v2) and 90-day taste profile feeding mixes and AI prompts

### v0.9.1
- Fix crash on launch (`homePrefs` declared after `init` in `MainViewModel`)

### v0.9.2 — Encore
- Renamed to Encore; adaptive + monochrome launcher icon and notification icon; neon-green accent
- Published to GitHub (`aksonlyaks/encore`) with release v0.9.2

### v0.9.3 — Release build
- New release key (RSA 4096) with signing-key rotation from the old key, so it installs over earlier builds and keeps data
- R8 shrinking and resource shrinking (APK ~4 MB instead of ~27 MB)
- Fix: a refused MediaController connection no longer crashes the UI

### v0.9.4 — Smarter next song, music-only suggestions
- A song picked in search plays, then continues with its YouTube Music radio (`playFromSearch` → `PlayerConnection.appendRadio`)
- `ContentFilter`: hides non-music (podcasts, interviews, reactions, >12 min, <50 s, compilations) and kids content from Home feed, recents, radio/autoplay, genre and moment mixes, Trending, New releases, Android Auto; search untouched; Settings › Sound switch (on by default)

### v0.9.5 — Song genres
- `GenreResolver`: genre per song mapped onto Encore's 21 genres; backfills `play_events.genre` (genre-mix tags kept)
- Radio after a search drops songs known to be in a different genre (keeps ≥10); Song info shows Genre; Settings › Sound switch; README privacy table lists Apple and MusicBrainz


### v0.9.6 — Android Auto polish and lyrics
- "Lyrics in car" (off by default): current synced line replaces the artist on Now Playing (`CarLyricsPlayer`); car-only Lyrics button; Settings › Sound switch
- Home tiles (For right now, Recently played, Your mixes); search grouped Songs/Artists/Albums with browsable album/artist folders; download badges; button order Like, Radio, Shuffle, Repeat; "Go to artist" subtitle link

### v0.9.7 — Closing the gap with Spotify / JioSaavn
- Opt-in YouTube history reporting and signed-in personal radio (`TvPersonal`); Settings › Sound switch with last-report status
- `Versions` (original-version preference, de-duplication; unit-tested) and `Signals` (skip/like re-ranking) on every radio page
- Library › For you (`ForYou`): Daily Mixes per top artist, On repeat, Most played, Forgotten favourites
- Home language chips + "Top <language> playlists" rows (`Editorial`)
- Import playlist (`PlaylistImport`, `ImportScreen`): JioSaavn, Spotify, Gaana, Apple Music, YouTube, pasted lists; share-to-Encore; review ✓/?/✗ and pick versions

### v0.9.8
- JioSaavn `/s/mix/` links read with `type=mix`; personal Daily Mixes return an empty list anonymously, so the importer explains the playlist workaround; link extraction unit-tested (`ImportLinkTest`)

### v0.9.9-beta
- Connect JioSaavn (beta) in Settings › Connected accounts: WebView sign-in, encrypted cookie, Test report (counts/key names only), Disconnect; JioSaavn imports use the session

### v0.9.9 — JioSaavn sync
- Connected accounts › JioSaavn: sign in, then Daily/topic mixes, your playlists and liked songs are copied into local "JioSaavn · …" playlists (matched on YouTube Music, cached); daily refresh, Sync now, progress; kept after Disconnect

### v0.10.0
- JioSaavn tab (shown once synced), Home "From JioSaavn" row, Android Auto JioSaavn mixes grid + Library folder; Settings Sync now covers JioSaavn; rotated mixes cleaned up
- Amazon Music (experimental): connect + test report

### v0.10.1
- Fix: JioSaavn tab/Home row missing after a v0.9.9 sync (old id-only map entries migrated to category/name/cover); tab also shows once any sync has completed

### v0.10.2-beta
- Amazon Music test: hidden web player capture (`AmazonCapture`) reporting response shapes, toward one-button sync

### v0.10.2 — Amazon Music sync
- One-button Amazon sync via the hidden web player: playlists + library songs → "Amazon · …" local playlists, daily refresh, kept after Disconnect

### v0.10.3 — Listening history import
- JioSaavn and Amazon recently played → Encore stats/taste/mixes (`ExternalHistory`, DB v3 `play_events.source`), "Recently played" synced lists (JioSaavn tab, Android Auto), Settings › Import listening history switch, history probes in both Test reports

### v0.10.4 — Imported history, labelled
- Imported plays appear in Library › History with a JioSaavn/Amazon badge (DB v4 `history.source`, backfilled); Stats shows imported counts; service screens show the count + switch; Home recents stay Encore-only

### v0.10.5 — Android Auto Home
- Home tab is a grid of section folders instead of one long grouped list (the car only showed "For right now" while driving); folders reload their data if the cache is cold

### v0.10.6
- Queue shows the shuffled play order when shuffle is on (`upNextOrder`); move-up hidden while shuffled

### v0.11.0 — Search, Home and player recommendations
- Search home: voice search, recent searches, Trending, Browse all grid
- Home: Your usuals grid, Made for you row, Recommended artist stations
- Player: Playing from card (queue source + next covers) and Recommended for this song (film/album, artist, genre playlists)

### v0.11.1
- Library: Playlists first, History second; last open section remembered across navigation and restarts

### v0.11.2
- Fix: "Search failed: … was cancelled" (cancelled/stale search jobs no longer write errors or results)
