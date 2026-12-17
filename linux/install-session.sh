#!/bin/sh
# Turns this PC into a Shift TV box: installs what Shift TV needs and boots straight into it.
# Run as root on Debian or Ubuntu after installing shift.deb:  sudo sh install-session.sh <user>
set -e
USER_NAME="${1:?Usage: sudo sh install-session.sh <user that Shift TV runs as>}"
apt-get update
apt-get install -y cage xwayland greetd mpv pipewire wireplumber network-manager
install -m 755 "$(dirname "$0")/session/shift-session" /usr/local/bin/shift-session
install -D -m 644 "$(dirname "$0")/session/shift.desktop" /usr/share/wayland-sessions/shift.desktop
# Log in automatically and start Shift TV.
cat > /etc/greetd/config.toml <<CONF
[terminal]
vt = 1

[default_session]
command = "agreety --cmd /bin/sh"

[initial_session]
command = "/usr/local/bin/shift-session"
user = "$USER_NAME"
CONF
systemctl enable greetd
echo "Done. Restart the PC and it will start in Shift TV."
