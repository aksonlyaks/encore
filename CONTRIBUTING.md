# Contributing to Encore

Thanks for helping! Encore is a small personal project, so please keep changes focused.

## Reporting bugs and ideas
- Use the issue templates. Include your Encore version, phone and Android version.
- Attach the crash log Encore offers after a crash (Settings › Updates & crash logs). Never post Google tokens, cookies or API keys.
- Playback suddenly failing everywhere usually means YouTube changed something — check whether an issue is already open.

## Pull requests
1. Open an issue first for anything bigger than a small fix, so we can agree on the approach.
2. Fork, create a branch, and keep one change per pull request.
3. Build and lint before opening the PR:

       ./gradlew assembleDebug lintDebug

4. Describe what you changed and how you tested it (device, Android version, Android Auto if relevant).

Developer notes — modules, conventions and known pitfalls — are in [CLAUDE.md](CLAUDE.md).

## Ground rules
- **Privacy first:** no analytics, trackers or ads. Data stays on the phone unless the user chooses otherwise. Never log tokens.
- **Name and branding:** the app is "Encore" in every user-visible string. Don't use YouTube or Google logos.
- **Out of scope:** video downloading, bypassing paid features or DRM, and anything that breaks YouTube's paid offerings.
- Match the existing Kotlin/Compose style; keep minSdk 26 compatibility.

## License
By contributing you agree that your contributions are licensed under GPL-3.0, the same as the project.
