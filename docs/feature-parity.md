# Shift TV feature parity: Fire TV and Linux

One table, shared by both versions, so features stay in sync. Whoever adds or changes a feature on either
version updates its row here in the same commit. Fire TV code is in `app/src/main/java/com/irlovitt/shifttv/`;
Linux code is in `linux/shifttv-shell/src/` (see `linux/STATUS.md`).

Status words:
- **Done:** built.
- **Partial:** some of it is built.
- **Not yet:** planned, not built.
- **Fire TV only / Linux only:** deliberately on one version.

| Feature | Fire TV (files) | Linux (files) | Notes |
|---|---|---|---|
| Tabs: Home, Movies, Shows, Music, Live TV, Games, Apps | Done (`ShiftApp.kt`) | Done (`main.rs`, `ui.slint`) | Tabs can be hidden in Customization on both |
| Home rows, folders, pinning | Done (`HomeRows.kt`, `HomeLayout.kt`, `Arranging.kt`) | Done (`data.rs`, `layout.rs`) | |
| Per-profile Home: Continue, Recently added, server rows as movable rows | Done (`HomeLayout.kt`, `HomeEditor.kt`, `ProfileData.kt`) | Partial (`layout.rs`, `editor.rs`) | Linux has Continue + server rows; no Recently added yet |
| Per-profile Continue, resume points, watched marks | Done (`ProfileData.kt`, `History.kt`) | Done (`settings::profile_file`) | Original profile keeps legacy keys/files on both |
| Profiles, kids/locked, parental PIN | Done (`Profiles.kt`, `Store.kt`) | Done (`settings.rs`, `crypto.rs`) | |
| Remotes and game controllers: pair, battery, forget, use as a remote | Done (`Controllers.kt`, `ControllersScreen.kt`) | Done (`controllers.rs`, `pairing.rs`, display's `gamepad.rs`, `input.rs`) | Linux shows pairing codes itself. Not yet tried with real devices |
| Quick settings (Close quick settings) | Done (`QuickPanel.kt`) | Done (`screens.rs`) | |
| Exit Shift TV button | Fire TV only (`QuickPanel.kt`) | n/a | Linux *is* the session |
| Replacing the Amazon home screen | Fire TV only (`HomeTakeover.kt`): accessibility helper; on Fire OS 14 (helper refused) Shift TV as real home via ADB, else a usage-access watcher service | n/a | Fire OS 14 routes untested |
| One-press setup (ADB to itself) | Fire TV only (`SelfSetup.kt`) | n/a | |
| Installer that boots the PC into Shift TV | n/a | Linux only (`linux/install.sh`) | Intel, AMD and Nvidia graphics. Not yet run on a real PC |
| Advanced settings: About, Customization, Network, Data, Permissions, Testing | Done (`ShiftApp.kt`, `DataPage.kt`) | Done (`advanced.rs`) | |
| Network page, speed test, Wi-Fi | Done (`NetworkScreen.kt`, `SpeedTest.kt`, `NetInfo.kt`) | Done (`network.rs`) | |
| Firewall: apps (Right) and services (Left), with descriptions | Done (`Firewall.kt`) | Done (`firewall.rs`, `network.rs`) | Linux services need the admin password |
| Per-app data use | Done (`DataUsage.kt`) | Not yet | |
| Self-update | Done (`Updater.kt`, `AppDownloads.kt`): cancel, 2-min timeout | Done (`updates.rs`) | |
| Shift TV app standard | Partial | Done (`shiftapp.rs`) | `docs/shifttv-apps.md` |
| Video player (resume, tracks, languages) | Done (`VideoPlayerActivity.kt`, `Tracks.kt`) | Done (`player.rs`, mpv) | |
| Plex | Done (`Plex.kt`, `PlexUi.kt`) | Done (`plex.rs`) | One sign-in shared by all profiles on both; per-profile server accounts not yet |
| Jellyfin / Emby | Done (`Jellyfin.kt`) | Done (`jellyfin.rs`) | |
| Local movies and shows (USB, folders) | Done (`Movies.kt`, `Shows.kt`) | Partial (`data.rs`) | Linux lacks posters/details for local files |
| Network shares | Done | Not yet | |
| Music: files, Navidrome/Subsonic, radio | Done (`MusicTab.kt`, `Subsonic.kt`, `Radio.kt`) | Partial (`subsonic.rs`, `player/music.lua`): files and servers, no radio yet | Linux tested with gonic, not Navidrome itself |
| Live TV: free channels (Pluto, Samsung TV Plus, playlists) | Done (`FreeTv.kt`, `LiveTvTab.kt`) | Not yet | |
| Live TV: guide grid | Done (`LiveTvTab.kt`) | Not yet (rows with "on now") | On now is HDHomeRun only so far |
| Live TV: TV's own antenna channels | Fire TV only: Fire OS keeps its channel database private, so `FireGuide.kt` reads Fire TV's guide over ADB (uiautomator) for channels and listings, and changes channel through Fire TV's guide. No scanning in Shift TV | n/a | Untested on the TV yet |
| Live TV: HDHomeRun | Linux only (removed from Fire TV on purpose) | Done (`livetv.rs`, `tuners.rs`) | Tested with a fake tuner (`linux/dev/fake-hdhomerun.py`), not a real one |
| Live TV: USB tuners | n/a | Done (`livetv.rs`, `tuners.rs`) | `dvb-tools`, `dtv-scan-tables`. US antenna and cable only. Scan tested with a fake `dvbv5-scan`; watching needs a real tuner |
| Games: emulation, controllers | Done (`GamesTab.kt`, `GameActivity.kt`, `Cores.kt`, `Controllers.kt`) | Partial (controllers only) | |
| Streaming from a PC (Moonlight) | Done (`PcStream.kt`, `StreamActivity.kt`) | Not yet | |
| Screensaver | Done (`Screensaver.kt`) | Not yet | |
| On-screen keyboard for the remote | Uses Fire TV's keyboard | Done (`keyboard.rs`, `screens.rs` NameInput) | US letters and symbols; a real keyboard also works |
| Close apps, stats overlay | Done (`CloseApps.kt`, `StatsViews.kt`) | Done (stats overlay) | |
