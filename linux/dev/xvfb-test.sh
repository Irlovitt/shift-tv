# Test Shift TV for Linux without a TV: runs shifttv-display nested in a virtual X screen.
# Needs: Xvfb, xdotool, x11-apps (xwd), imagemagick (convert), mpv.
#   source linux/dev/xvfb-test.sh
#   restart                 # (re)start the display server and shell on :9
#   key Down Down Return    # press keys
#   hold                    # long-press Enter (options menu)
#   shot home 60%           # screenshot to /tmp/home.png
# Put fake commands (sudo, systemctl, nmcli, dvbv5-scan...) in /tmp/fakebin to test flows that need them.
export DISPLAY=:9
REPO=${REPO:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}
restart() {
    pgrep Xvfb >/dev/null || { Xvfb :9 -screen 0 1920x1080x24 >/dev/null 2>&1 & sleep 1; }
    pkill -f shifttv-display; sleep 1
    mkdir -p /tmp/xdg /tmp/fakebin
    cp "$REPO/linux/shifttv-shell/target/release/shifttv-shell" "$REPO/linux/shifttv-display/target/release/"
    (cd "$REPO/linux/shifttv-display" && PATH=/tmp/fakebin:$PATH XDG_RUNTIME_DIR=/tmp/xdg ./target/release/shifttv-display >/tmp/disp.log 2>&1 &)
    sleep 5
    W=$(xdotool search --name . | head -1); xdotool windowactivate "$W" 2>/dev/null; xdotool windowfocus "$W"; sleep 0.5
}
key() { xdotool key --delay 180 "$@"; sleep 0.5; }
hold() { xdotool keydown Return; sleep 1.2; xdotool keyup Return; sleep 0.6; }
shot() { xwd -root -silent | convert xwd:- -crop 1280x800+0+0 -resize "${2:-75%}" "/tmp/$1.png"; }
