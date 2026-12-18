# Encore

A Spotify-style YouTube Music player for Android, with Android Auto support. Built on [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor). Free and open source under GPL-3.0.

> Encore is an independent personal project. It is not affiliated with, endorsed by or connected to YouTube or Google.

<p align="center"><img src="docs/screenshots/demo.gif" width="300" alt="Encore demo: Home, Now Playing, lyrics and stats"></p>

<p align="center"><a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22dev.abhi.riff%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Faksonlyaks%2Fencore%22%2C%22author%22%3A%22aksonlyaks%22%2C%22name%22%3A%22Encore%22%7D"><img src="docs/badges/obtainium.png" height="48" alt="Get it on Obtainium"></a></p>

<p align="center"><a href="https://github.com/aksonlyaks/encore/releases/latest"><b>Download the latest APK</b></a> · Android 8.0+ · Android Auto · No ads, no tracking</p>

## Screenshots

![Encore: Home, Now Playing, Lyrics and Stats](docs/screenshots/overview.png)

<sub>Rendered from the app's own screens with sample songs and generated cover art (no real artists or YouTube content). Android Auto screenshots coming soon.</sub>

## Features

**Listening**
- Search songs, albums, artists and playlists from YouTube Music
- Background playback with notification, lock-screen, Bluetooth and headset controls
- Endless autoplay radio, queue editing, shuffle and repeat
- Synced lyrics (tap a line to jump), sleep timer with fade-out, smooth transitions between songs
- Skips non-music parts of songs (intros, talking) using SponsorBlock — can be turned off

**Discovery**
- Home feed from your YouTube Music account, with rows that keep loading as you scroll
- "For right now" mixes for morning, afternoon, evening, late night and driving
- Trending (India / Global), New releases, Quick picks and 21 genre mixes
- Playlists in your languages (Hindi, Punjabi, Tamil, Telugu and more) on Home
- Radio picks the original version of each song (not covers, live or "slowed + reverb" edits) and learns from the songs you skip
- Optional: let YouTube learn from what you play in Encore, so its suggestions and radio become personal
- AI mixes from a text prompt — on-device by default, or Gemini / Claude with your own key

**Your library**
- Sign in with Google the way a smart TV does (approve a code at google.com/device — Encore never sees your password)
- Liked songs and playlists synced from YouTube; likes sync both ways
- Your own editable playlists; works offline and signed out
- Import playlists from JioSaavn, Spotify, Gaana, Apple Music or a pasted song list (share the link to Encore)
- For you: Daily Mixes, On repeat, Most played and Forgotten favourites
- Downloads for offline listening, with pause / resume and Wi-Fi-only option
- Listening stats: top songs, artists and genres, listening by hour, streaks and "you used to love"

**Sound**
- Quality settings for streaming and downloads (Opus / AAC)
- 10-band equalizer with presets, bass boost, surround, loudness boost and volume levelling
- Works with Dolby, Wavelet and phone sound effects

**Everywhere**
- Android Auto: Home, Library, Genres and Radio tabs, grouped search, voice search ("Hey Google, play … on Encore"), resume where you left off, optional lyric line on the Now Playing screen
- Home-screen widgets (large and compact) and an optional full-screen lock-screen player
- In-app updates from GitHub releases and on-device crash logs

## Install
1. Download the latest `Encore-vX.Y.Z.apk` from [Releases](https://github.com/aksonlyaks/encore/releases).
2. Open it on your phone and allow "Install unknown apps".
3. Or add it to [Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22dev.abhi.riff%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Faksonlyaks%2Fencore%22%2C%22author%22%3A%22aksonlyaks%22%2C%22name%22%3A%22Encore%22%7D) to get updates automatically.
4. Optional: Settings › Updates → enter `aksonlyaks/encore` to get update prompts in the app.

Requires Android 8.0 or newer. For Android Auto with a sideloaded app, enable Android Auto's developer settings and turn on "Unknown sources".

## Contributing
Bug reports, ideas and pull requests are welcome — see [CONTRIBUTING.md](CONTRIBUTING.md).

## Build from source
Requires JDK 17+ and an Android SDK with platform `android-37.1`.

    ./gradlew assembleDebug

The APK is written to `app/build/outputs/apk/debug/`. Developer notes are in [CLAUDE.md](CLAUDE.md).

## Data privacy

Encore has **no account of its own, no analytics, no ads and no tracking**. Everything it knows about you stays on your phone unless you choose to share it.

**Stored only on your phone**
- Library, playlists, likes, play history, listening stats and taste profile
- Downloads and audio cache
- Settings, crash logs, and Bluetooth devices you mark as your car
- Google sign-in tokens and AI keys, encrypted with the Android Keystore

**What leaves your phone, and to whom**

| Service | When | What is sent |
|---|---|---|
| YouTube / Google | Searching, browsing, playing, syncing | The requests a YouTube client normally makes; if signed in, your Google account token |
| YouTube history (your Google account) | Only if "Use my YouTube account for recommendations" is on and you are signed in | Each song you play for 10 seconds or more is added to your YouTube watch history; radio asks your account for its personal mix |
| JioSaavn, Spotify, Gaana, Apple Music | Only when you import a playlist from their link | A request for that public playlist page — no account, nothing about you |
| SponsorBlock (sponsor.ajay.app) | When a song starts, if skipping is on | The first characters of a hash of the video ID — not the ID itself |
| Apple iTunes Search (itunes.apple.com) and MusicBrainz (musicbrainz.org) | Finding a song's genre, if "Look up song genres" is on | Song title and artist |
| LRCLIB (lrclib.net) | When you open lyrics | Song title, artist and length |
| GitHub (api.github.com) | Update checks, if you set a repo | A request for the release list |
| Google Gemini or Anthropic Claude | Only if you add your own key and make an AI mix | Your prompt and a short text summary of your taste (top artists and genres) — never your full history |

**Permissions**
- *Notifications* — playback and download controls
- *Bluetooth* (optional) — only to detect when the phone connects to the car you picked; no other device data is used
- *Display over other apps* (optional) — only for the lock-screen player
- *Install apps* — only to install updates you approve
- No location, contacts, microphone or storage permissions

**Your control**
- Reset listening stats and taste profile in Stats; clear crash logs in Settings
- Sign out or remove accounts at any time; uninstalling removes all data
- Crash logs are never sent automatically — you choose whether to share one, and tokens are removed from them

## Credits
- [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) and [NewPipe](https://github.com/TeamNewPipe/NewPipe) (GPL-3.0) — YouTube extraction and the PoToken approach
- [SmartTube](https://github.com/yuliskov/SmartTube) by yuliskov (MIT) — TV-style sign-in, TV music feed and SponsorBlock ideas
- [SponsorBlock](https://sponsor.ajay.app) — community skip segments (data CC BY-NC-SA 4.0)
- [LRCLIB](https://lrclib.net) — synced lyrics
- [AndroidX Media3](https://developer.android.com/media/media3), Jetpack Compose, Room, [Coil](https://coil-kt.github.io/coil/), OkHttp
- Built with the help of Claude by Anthropic

## License
GPL-3.0 — see [LICENSE](LICENSE).
