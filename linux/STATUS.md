# Shift TV for Linux: status and handoff

Read this first if you're picking up the Linux version. Last updated 2026-12-30.

## Scope of this work

- **Only the Linux version:** `linux/`, plus the `display` job in `.github/workflows/build.yml`.
- **The Fire TV app** (`app/`, Kotlin) is worked on in a separate chat. Don't change it from Linux work.
  Some features are deliberately different on each platform. For example, HDHomeRun is Linux-only, and Fire TV
  imports Fire TV's own channel list instead of scanning.
- **The goal:** an old PC boots straight into Shift TV, which replaces a desktop. Match the Fire TV app's look
  and behavior unless something here says otherwise. The project's philosophy: Shift TV is the all-in-one
  interface; if something isn't installed, Shift TV installs and configures it for you.

## Keeping in sync with the Fire TV version

The Fire TV app is the reference for how Shift TV looks and behaves. When building a Linux feature, read
the matching Fire TV file first and mirror its screens, wording and behavior. `docs/feature-parity.md` maps
every feature to its Fire TV and Linux files and says where each version stands.

- **Before starting a feature:** check its row in `docs/feature-parity.md`, then read the Fire TV files it names.
- **After finishing:** update the row (Linux column and notes) in the same commit.
- **Pull first:** run `git pull` before starting. The Fire TV chat commits to the same repo and updates the same table.
- **Platform differences are deliberate where the table says "Fire TV only" or "Linux only".** Don't port those.

## Layout

| Path | What it is |
|---|---|
| `linux/shifttv-display/` | Smithay Wayland display server (Rust). Runs apps full screen, owns the Home button, reaps child processes. `--version` for update checks. Shares `shifttv-shell/src/shiftapp.rs` through `#[path]`. |
| `linux/shifttv-shell/` | The interface (Rust + Slint 1.19, software renderer, `SLINT_BACKEND=winit-software`). |
| `linux/install.sh`, `linux/session/shifttv-session` | Turns a PC into a Shift TV box: packages, graphics and sound drivers by maker, the two programs in `/opt/shifttv/app` (owned by the user, so self-update works), and greetd starting `cage -- shifttv-display` at boot. `--undo` puts the old login screen back. `SHIFTTV_FILES=<folder>` installs local builds. |
| `linux/dev/xvfb-test.sh` | Helpers for testing in a virtual screen (see Testing). |
| `desktop/` | The old Compose desktop build (`shifttv.deb`). Superseded by the Rust shell; not developed further. |
| `docs/shifttv-apps.md` | The Shift TV app standard (what makes an app show up in Shift TV). |

### shifttv-shell/src

- `main.rs`: state, focus model (Top, Header, Rows, Sheet, Options, Pick, Hidden, Moving, Folder, Details), tabs, key handling, `rows_for(tab)`, `header_for(tab)`, the `Act` enum (Window, App, Folder, Play, Live, Media).
- `sheet.rs`: every dialog, panel and page is a `Screen` producing a `Sheet { style, title, items }`.
  - Styles: Panel, Dialog(w), Page, Picker, Wide.
  - Items: Section, Text, Quiet, Note, Alert, Button, Row, Fixed, Stat, Meter, Circles, FaceButton, Card, Entry, Info, Heading, Group, Field, Dots, Progress, Big, Code, Tabs, Detail, Keys.
  - Flows: Stay, Close, Pop(n), Then, CloseAll, Push, Replace.
  - Hooks: `start`, `focus_after`, `frame`, `arrow`, `typing`, `key`, `hold`, `jump`, `back`.
  - Sheets rebuild every frame, so background threads update an `Arc<Mutex<..>>`, and `build()` reads it (see `JellyfinConnect`, `tuners.rs`).
- `ui.slint`: all drawing; `SheetView` maps item kinds to visuals.
- `data.rs`: rows for each tab, Home arrangement (folders), Shift TV apps only, watched marks, `launch(act)`.
- `settings.rs`:
  - Profiles, parental PIN (PBKDF2, `crypto.rs`) and `key=value` settings, all in `~/.config/shifttv`.
  - Per-profile files: `profile_file(base)`. The "default" profile keeps the plain name.
- `layout.rs` + `editor.rs`: per-profile Home layout. Rows: pinned, apps, running, continue, servers. Each profile can move, hide, rename, set tile counts and clear Continue.
- `screens.rs`: Quick settings, profiles, NameInput (typing, with the on-screen keyboard from `keyboard.rs`), PinPad, Confirm, Picker, Movies and Music setup, Plex/Jellyfin/Subsonic connect.
- `advanced.rs`: About, About this PC, Customization, Network, Data, Permissions, Testing.
- `network.rs` + `firewall.rs`:
  - Wi-Fi via `nmcli` (password on stdin) and a speed test.
  - Firewall for Flatpak apps (`shared=!network` overrides).
  - Firewall for system services (`systemctl set-property IPAddressDeny`) through an administrator-password dialog. The password goes to `sudo -S -k` on stdin and is never saved.
- `player.rs` + `player/shifttv.lua` + `player/input.conf` (video), `player/music.lua` + `player/music.conf` (albums):
  - mpv with `--idle=once`; the address is sent over the IPC socket, never argv.
  - On-screen controls, resume (per profile), remembered audio and subtitle languages, watched marks.
  - Fallback to the server's converted stream.
  - USB-tuner channels set `dvbin-file` first.
- `media.rs`, `plex.rs`, `jellyfin.rs` (also Emby), `subsonic.rs` (Navidrome, gonic and others), `art.rs`, `net.rs`:
  - Media servers, behind a `Server` trait.
  - Rows load in the background into a cache (60 s), and `media::DIRTY` redraws.
  - `net.rs` runs `curl -K -` with the config on stdin, so tokens never appear in argv.
  - Sign-ins live in `~/.config/shifttv/servers` (mode 0600), and only tokens are kept.
- `livetv.rs` + `tuners.rs`: Live TV (new, see below).
- `updates.rs`: self-update.
  - Downloads from the GitHub "latest" release.
  - Checks SHA-256 against GitHub's asset digest.
  - Test-runs `--version` before swapping, then renames atomically and exits to restart.
- `controllers.rs` + `pairing.rs`: Bluetooth list, pairing (one `bluetoothctl` kept open, read by `read_step`) and forgetting.
- `sounds.rs`, `shiftapp.rs` (app standard + tiny JSON parser), `crypto.rs` (own SHA-256 + PBKDF2).

## Done (built, CI green, tested in Xvfb unless noted)

- **Home:**
  - Folders, Shift TV apps only (Flatpak + `share/shifttv/shifttv.json` + 16:9 banner).
  - Per-profile layout, and per-profile Continue built from per-profile resume points.
- **Profiles and controls:** profiles, kids and locked profiles, parental PIN.
- **Quick settings, Advanced settings, controllers, self-update.**
- **Network page and firewall:**
  - Apps and system services.
  - Admin-password prompt, tested with fake `sudo` and `systemctl` in `/tmp/fakebin`.
- **Media:**
  - Player with controls.
  - Plex (PIN sign-in), and Jellyfin/Emby (discovery, Quick Connect, password), tested against fake servers.
  - Browsing and details pages.
- **Music servers** (`subsonic.rs`), tested against a real gonic server, not Navidrome itself:
  - Sign-in with address, name and password. Only a salted token is kept, never the password.
  - Albums on the Music tab. An album plays in order with its cover, Previous, Pause, Next and Stop.
  - The playlist holds tokens, so it's a 0600 file in the runtime folder, deleted when playback ends.
  - A song counts as played on the server after half of it, or 4 minutes.
- **Graphics memory sharing** (linux-dmabuf in `shifttv-display/src/winit.rs`), so mpv and apps can use the graphics chip.
  Without a usable chip, apps draw through ordinary memory as before. Only that fallback has been tested.
- **Remotes and game controllers:**
  - `shifttv-display/src/input.rs` turns a remote's Back, OK and Menu keys into Esc, Enter and Menu for everything it shows.
  - `shifttv-display/src/gamepad.rs` reads controllers from `/dev/input/event*` (systemd lets the person at the screen read them)
    and sends remote keys to Shift TV, the player, and Shift TV apps without `"controller": true`. Other apps read the
    controller themselves; only its Home button is Shift TV's.
  - Pairing codes: shown to type, compared, or typed here.
  - Tested with a pretend Xbox controller (a pipe at `/dev/input/event99`), and with the real `bluetoothctl` against
    `linux/dev/fake-bluez.py`. The remote's keys only have a unit test. No real device yet.
- **Installer and session**, tested in an Ubuntu 24.04 container with a fake `systemctl` and cage's headless
  mode: install, repeat install, `--undo`, booting to the shell, and the retry with software drawing. The Fedora
  and Arch parts have never been run.
- **On-screen keyboard** (`keyboard.rs`, inside `NameInput`): letters, digits, all ASCII symbols, Shift and
  caps lock, Show password. Holding OK on Delete empties the box. Typing on a real keyboard moves the highlight to the
  box, where Enter saves. Tested with arrows and OK only: tuner address, profile
  name, Wi-Fi password (fake `nmcli`); with a real keyboard: folder name. The admin password and media server sign-ins use
  the same dialog but weren't re-run.
- **Live TV, tested with a fake HDHomeRun and a fake `dvbv5-scan`, not with real tuners:**
  - Live TV tab with one row per tuner; the header button "Set up TV tuners" opens `tuners::TunerSetup`.
  - HDHomeRun:
    - UDP discovery on 65001 (CRC32 packet, unit-tested), or addresses in settings key `hdhomerun`.
    - Device info from `discover.json`, the channel list from `lineup.json` (DRM channels skipped).
    - The tuner's own scan via `lineup.post?scan=start&source=...`, with progress from `lineup_status.json`.
    - What's on now from `api.hdhomerun.com/api/guide.php?DeviceAuth=`.
    - Plays the HTTP stream in mpv.
  - USB tuners:
    - Found from `/dev/dvb/adapterN/frontend0`.
    - Scanned with `dvbv5-scan -v -O DVBV5` against the dtv-scan-tables ATSC and US-cable tables. Progress is on its stdout, and `-v` is needed for it to announce US channels.
    - Shift TV converts the result to mpv's format itself (`mpv_channels`), keeping channel numbers and every audio track, in `~/.config/shifttv/dvb-channels-N.conf`.
    - Played as `dvb://<N>@<number name>` with mpv's `dvbin-file`. mpv counts tuners from 0, like `/dev/dvb`.
    - If `dvb-tools` or `dtv-scan-tables` is missing, the screen says to install them.

## Not tested on real hardware

Nearly everything has only run in Xvfb, never on a real PC. The display server has never run on DRM/KMS
(real screen, no X). At boot, cage drives the screen and shifttv-display runs inside it.

**The owner's PC is an Intel N100**, but Shift TV should run on any 64-bit Intel or AMD PC, with Intel, AMD or Nvidia graphics.

## Next, roughly in order

1. **Live TV:**
   - Watching a channel on a real USB tuner, and everything on a real HDHomeRun.
   - What's on now (shown under each HDHomeRun channel) needs a real tuner's `DeviceAuth`, so it hasn't been seen working.
   - Possibly add a guide grid like Fire TV's, and free internet channels (Pluto, Samsung TV Plus playlists; see `app/.../FreeTv.kt` for sources).
   - DVB-T (Europe) scanning needs a country table choice.
2. **Media:**
   - Internet radio, and artists and playlists from music servers.
   - Network shares, and details pages and posters for local movies.
3. **Platform:**
   - First boot on the N100: picture, sound over HDMI, 4K video using the graphics chip (`Apps can use the graphics chip` in `~/.local/state/shifttv/session.log`).
   - shifttv-display driving the screen itself (DRM/KMS), so cage isn't needed.
   - HDMI-CEC.
   - Real remotes and game controllers over Bluetooth: pairing, reconnecting after a restart, Back, OK and Home.
   - Older DirectInput controllers (no `BTN_SOUTH`) are ignored; their buttons have no fixed meaning.
4. **Other:**
   - Games (libretro), screensaver, per-app data use.
   - Shift TV app install flow, plus an example Shift TV app.

## Rules that matter

- **Privacy:** no analytics.
- **Secrets:**
  - Passwords and tokens never go on command lines; use stdin.
  - Passwords are never saved.
  - Token files are mode 0600.
- **Names:** "Shift TV" in anything a user sees. Internal names are `shifttv` (binaries, `~/.config/shifttv`,
  `~/.cache/shifttv`, `share/shifttv/shifttv.json`, `X-ShiftTV-App`). Don't rename these again; the updater and
  apps depend on them.
- **Honesty:** remote or streaming-stick apps are never presented as running on the PC. Say plainly when
  something failed rather than showing a fake result.
- **CI:**
  - The `display` job builds both binaries in a `debian:bookworm` container (glibc 2.36), so they run on older distros.
  - Use `--locked`, and commit `Cargo.lock` changes.
  - Everything on `main` publishes to the rolling `latest` release (`shifttv-display`, `shifttv-shell`).
- **Working with the user:** the owner tests from photos of the screen. Keep reports short, say what was
  and wasn't tested, and ask before anything hard to undo.

## Testing

```sh
cd linux/shifttv-shell && cargo build --release && cargo test --release
cd ../shifttv-display && cargo build --release
source linux/dev/xvfb-test.sh && restart && shot home 60%
```

Keys: arrows, Return (OK), Escape (Back); `hold` long-presses OK for options. Use fake commands in
`/tmp/fakebin` (it's first on PATH for the display server) to test flows that need sudo, nmcli, systemctl,
dvbv5-scan and so on.

Pretend tuners (each file says how to use it): `linux/dev/fake-hdhomerun.py` and `linux/dev/fake-dvbv5-scan.c`. Pretend Bluetooth: `linux/dev/fake-bluez.py`.

Button and key labels must be words or plain characters. Shift TV's font has no symbols like a delete arrow, and a
minimal install may have no other font (check with `FONTCONFIG_FILE` pointing at a config with no fonts).
