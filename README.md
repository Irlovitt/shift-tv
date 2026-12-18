# Shift TV

A lightweight, server-first, ad-free home screen for Fire TV. Shift TV runs on top of Fire OS and replaces Amazon's home screen with a Google TV-style layout fed by your own Plex, Jellyfin and Emby servers, plus Live TV, games and easy sideloading.

**Status:** early. Working today:


**Design principle:** Shift TV is the all-in-one interface. When you ask for something that needs another app, Shift TV installs it and sets it up as far as Android allows (direct download where the app is open source, otherwise straight to its Appstore page), then brings you back to Shift TV. Android still asks you to confirm each install.

- Tabs, clock, and an Apps tab and Home row that list and open your installed apps
- Arranging apps: hold OK on a tile to move it, put it in a folder, hide it, see app info or uninstall
- Profiles with their own app layouts, a "Who's watching?" picker when the TV wakes, and a switcher in the quick panel
- Quick panel (gear icon, or the remote's Settings or Menu button where Fire OS passes it on): profiles, volume, Fire TV settings
- A large banner at the top of Home for the focused tile, ready for server and USB content
- Home screen editor (quick panel, or hold Menu): reorder, hide, rename and resize rows, turn the banner off, arrange and unpin pinned items, undo, reset
- Pin to Home: hold OK on an app or folder and choose Pin to Home to add it to the Pinned row
- Updates: Shift TV checks GitHub on start and every 6 hours; "Update ready" appears at the top and Quick panel → Shift TV updates installs it (Android asks to confirm). Allow installs once: `adb shell appops set com.irlovitt.shifttv REQUEST_INSTALL_PACKAGES allow`
- Close apps in the quick panel: tick one or more apps and close them to free memory. To list only recently used apps, grant usage access once: `adb shell appops set com.irlovitt.shifttv GET_USAGE_STATS allow`
- Network page (quick panel → Network): wired or Wi-Fi, IP, router, DNS, private DNS, Wi-Fi signal and band, Ethernet link, a speed test with a streaming verdict, per-app data use (downloaded, uploaded, Wi-Fi vs wired, background share) and a per-app internet blocker. The blocker uses Android's VPN feature locally; nothing leaves the TV. To show the Wi-Fi network's name, grant location once: `adb shell pm grant com.irlovitt.shifttv android.permission.ACCESS_FINE_LOCATION`
- Controllers and remotes (quick panel): paired controllers, remotes, keyboards and Bluetooth audio with connection and battery, pair a new controller from inside Shift TV, forget a device. Android asks once for the Nearby devices permission
- Add buttons on empty tabs: Shift TV downloads and installs RetroArch itself from the official libretro build server; Appstore apps open straight to their install page
- Games tab with a built-in emulator: games from a USB stick (one folder per console: nes, snes, n64, gb, gbc, gba, genesis, sms, gamegear, ps1, arcade) appear by console with box art and play inside Shift TV. Each console's emulator core downloads itself on first play. Back, a controller's Home button or Select + Start opens the pause menu (save and load progress, restart, quit); in-game saves are kept automatically. The Fire TV remote works as player 1 for simple games. PSP still uses RetroArch for now. USB access, once: `adb shell appops set com.irlovitt.shifttv MANAGE_EXTERNAL_STORAGE allow`
- System viewer in the quick panel: memory, CPU speed per core, chip temperature, network speed, storage and up time, with an optional corner readout

Movies, Shows, Music, Live TV and Games are placeholders.

## Planned

- Home, Movies and Shows rows from Plex, Jellyfin and Emby, with a merged Continue Watching row
- Live TV guide merging free streaming channels and antenna channels, with dynamic groups and ratings
- Games: RetroArch library from USB, native Android games, cloud gaming tiles
- Sideloading from USB, your phone or a link, with update and signature checks
- Privacy: Alexa removed, Amazon telemetry disabled, a privacy check page
- No analytics, ads or tracking

## Get the APK

Every push to `main` builds an APK with GitHub Actions. Open the latest run under **Actions**, download the `shifttv-apk` artifact, unzip it and sideload the APK. Tagged versions (`v0.1.0` and so on) attach the APK to a GitHub release.

## Install on a Fire TV

1. Settings → Device & Software → About: click the TV's name 7 times to unlock Developer Options.
2. Developer Options: turn on ADB Debugging and allow apps from unknown sources.
3. Install with `adb connect <tv-ip>` then `adb install -r shifttv-N.apk`, or with the Downloader app.

## Signing

Published builds are signed with Shift TV's private key, kept as GitHub Actions secrets (`SHIFTTV_KEYSTORE`, `SHIFTTV_KEYSTORE_PASSWORD`) and never in the repo, so only builds from this project can update an installed copy. Builds made elsewhere use Android's debug key.

## Building locally

Requires JDK 17, the Android SDK and Gradle 8.14: `gradle assembleDebug`.

## License

Shift TV is free software under the GNU General Public License v3 (see LICENSE). It uses [LibretroDroid](https://github.com/Swordfish90/LibretroDroid) (GPLv3) as its game engine and downloads emulator cores built by the [Lemuroid](https://github.com/Swordfish90/Lemuroid) project; each core keeps its own license.
