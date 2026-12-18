# Shift TV for Linux (preview)

Turns an old PC into a TV media center that boots straight into Shift TV.

1. Install a minimal Debian or Ubuntu (no desktop needed).
2. Download `shifttv.deb` from the [latest build](https://github.com/Irlovitt/shift-tv/releases/tag/latest) and install it: `sudo apt install ./shifttv.deb`
3. Run `sudo sh linux/install-session.sh <your user>` and restart.

Shift TV runs full screen under [cage](https://github.com/cage-kiosk/cage) for now; Shift TV's own display server
(Home button everywhere, switching between apps) comes next. Arrows, Enter and Esc work from a keyboard,
most remotes and game controllers.

To try it on a normal desktop instead, just run `/opt/shifttv/bin/shifttv`.
