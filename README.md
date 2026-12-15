# Shift

A lightweight, server-first, ad-free home screen for Fire TV. Shift runs on top of Fire OS and replaces Amazon's home screen with a Google TV-style layout fed by your own Plex, Jellyfin and Emby servers, plus Live TV, games and easy sideloading.

**Status:** early skeleton. Today Shift shows its tabs and a working Apps tab that lists and opens your installed apps. Everything else is placeholder.

## Planned

- Home, Movies and Shows rows from Plex, Jellyfin and Emby, with a merged Continue Watching row
- Live TV guide merging free streaming channels and antenna channels, with dynamic groups and ratings
- Games: RetroArch library from USB, native Android games, cloud gaming tiles
- Sideloading from USB, your phone or a link, with update and signature checks
- Privacy: Alexa removed, Amazon telemetry disabled, a privacy check page
- No analytics, ads or tracking

## Get the APK

Every push to `main` builds an APK with GitHub Actions. Open the latest run under **Actions**, download the `shift-apk` artifact, unzip it and sideload the APK. Tagged versions (`v0.1.0` and so on) attach the APK to a GitHub release.

## Install on a Fire TV

1. Settings → Device & Software → About: click the TV's name 7 times to unlock Developer Options.
2. Developer Options: turn on ADB Debugging and allow apps from unknown sources.
3. Install with `adb connect <tv-ip>` then `adb install -r shift-N.apk`, or with the Downloader app.

## Signing

Builds are signed with a development key kept in `keystore/` so each build installs over the last one. It will move to a GitHub Actions secret before Shift is shared more widely.

## Building locally

Requires JDK 17, the Android SDK and Gradle 8.14: `gradle assembleDebug`.
