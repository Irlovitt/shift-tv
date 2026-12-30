#!/bin/sh
# Turns this PC into a Shift TV box: installs what Shift TV needs and makes the PC start straight
# into it. For 64-bit Intel and AMD PCs running Debian, Ubuntu (or their relatives), Fedora or Arch.
#
#   sudo sh linux/install.sh [user]     install, or update; user is who Shift TV runs as (default: you)
#   sudo sh linux/install.sh --undo     go back to how the PC started before
#
# Run it again any time: it's safe to repeat.
set -eu

HERE=$(cd "$(dirname "$0")" && pwd)
APP=/opt/shifttv/app
SAVED=/var/lib/shifttv/before-install
DM=/etc/systemd/system/display-manager.service # which login screen the PC starts
RELEASE=https://api.github.com/repos/Irlovitt/shift-tv/releases/tags/latest

say() { printf '%s\n' "$*"; }
die() { printf '%s\n' "$*" >&2; exit 1; }
have() { command -v "$1" >/dev/null 2>&1; }

[ "$(id -u)" = 0 ] || die "Run this with sudo:  sudo sh $0"
have systemctl || die "Shift TV's installer needs a Linux that uses systemd."

undo() {
    [ -d "$SAVED" ] || die "Shift TV's installer hasn't changed how this PC starts, so there's nothing to undo."
    systemctl disable greetd >/dev/null 2>&1 || true
    if [ -f "$SAVED/greetd.toml" ]; then cp "$SAVED/greetd.toml" /etc/greetd/config.toml; fi
    if [ -s "$SAVED/login-screen" ]; then ln -sfn "$(cat "$SAVED/login-screen")" "$DM"; fi
    if [ -s "$SAVED/target" ]; then systemctl set-default "$(cat "$SAVED/target")"; fi
    systemctl daemon-reload || true
    rm -rf "$SAVED"
    say "Done. Restart the PC and it will start the way it did before. Shift TV's files are still in $APP."
}
if [ "${1:-}" = --undo ]; then undo; exit 0; fi

USER_NAME="${1:-${SUDO_USER:-}}"
if [ -z "$USER_NAME" ] || [ "$USER_NAME" = root ]; then die "Say which user Shift TV runs as:  sudo sh $0 <user>"; fi
id "$USER_NAME" >/dev/null 2>&1 || die "There's no user called $USER_NAME on this PC."
[ "$(uname -m)" = x86_64 ] || die "Shift TV is built for 64-bit Intel and AMD PCs. This one is $(uname -m)."

# ---------------------------------------------------------------- what Shift TV needs

# Each graphics maker in this PC (some have two), from the PCI ids the kernel lists.
GPUS=""
for d in "${SHIFTTV_PCI:-/sys/bus/pci/devices}"/*; do
    [ -r "$d/class" ] || continue
    case "$(cat "$d/class")" in 0x03*) ;; *) continue ;; esac
    case "$(cat "$d/vendor")" in
        0x8086) GPUS="$GPUS intel" ;;
        0x1002) GPUS="$GPUS amd" ;;
        0x10de) GPUS="$GPUS nvidia" ;;
    esac
done
say "Graphics:${GPUS:- not recognized (Shift TV will use whatever Linux provides)}"

# How the PC starts now, for --undo. Kept from the first run, and noted before anything is installed,
# because installing greetd can already take over from the PC's login screen.
if [ ! -d "$SAVED" ]; then
    mkdir -p "$SAVED"
    if [ -L "$DM" ]; then readlink -f "$DM" >"$SAVED/login-screen"; fi
    systemctl get-default >"$SAVED/target" 2>/dev/null || true
fi

# Wanted packages that this version of Linux may not have; the rest are required.
extra=""
if have apt-get; then
    export DEBIAN_FRONTEND=noninteractive
    apt-get update
    need="cage greetd mpv curl ca-certificates pipewire pipewire-pulse pipewire-alsa wireplumber network-manager
          bluez dbus-user-session libpam-systemd libegl1 libgl1-mesa-dri libgles2 libwayland-egl1 libxkbcommon0 libfontconfig1"
    # sof: sound on recent Intel chips such as the N100. dvb: USB TV tuners.
    extra="polkitd flatpak mesa-va-drivers mesa-vulkan-drivers firmware-sof-signed dvb-tools dtv-scan-tables libspa-0.2-bluetooth"
    for g in $GPUS; do
        case $g in
            # Recent Intel (2014 on) and older Intel use different video drivers; both can be installed.
            intel) extra="$extra intel-media-va-driver i965-va-driver firmware-misc-nonfree firmware-intel-graphics" ;;
            amd) extra="$extra firmware-amd-graphics" ;;
            nvidia) extra="$extra firmware-misc-nonfree firmware-nvidia-graphics" ;;
        esac
    done
    # shellcheck disable=SC2086
    apt-get install -y $need
    for p in $extra; do
        apt-cache policy "$p" 2>/dev/null | grep -q 'Candidate: [^(]' || { say "Not available here, skipped: $p"; continue; }
        apt-get install -y "$p" || say "Didn't install, skipped: $p"
    done
elif have dnf; then
    dnf install -y cage greetd mpv curl pipewire pipewire-pulseaudio pipewire-alsa wireplumber NetworkManager NetworkManager-wifi \
        bluez polkit mesa-dri-drivers mesa-libEGL mesa-libGLES libwayland-egl libxkbcommon fontconfig
    extra="flatpak linux-firmware alsa-sof-firmware v4l-utils mesa-va-drivers"
    for g in $GPUS; do [ "$g" != intel ] || extra="$extra intel-media-driver libva-intel-media-driver intel-gpu-firmware"; done
    for p in $extra; do dnf install -y "$p" || say "Not available here, skipped: $p"; done
elif have pacman; then
    pacman -Syu --needed --noconfirm cage greetd mpv curl pipewire pipewire-pulse pipewire-alsa wireplumber networkmanager \
        bluez polkit mesa wayland libxkbcommon fontconfig
    extra="flatpak linux-firmware sof-firmware v4l-utils"
    for g in $GPUS; do [ "$g" != intel ] || extra="$extra intel-media-driver libva-intel-driver"; done
    for p in $extra; do pacman -S --needed --noconfirm "$p" || say "Not available here, skipped: $p"; done
else
    die "This installer knows Debian, Ubuntu, Fedora and Arch. On another Linux, install cage, greetd, mpv, PipeWire and NetworkManager first."
fi

# ---------------------------------------------------------------- Shift TV itself

NEW=$(mktemp -d)
trap 'rm -rf "$NEW"' EXIT
if [ -n "${SHIFTTV_FILES:-}" ]; then
    # Programs built on this PC, instead of the release.
    cp "$SHIFTTV_FILES/shifttv-display" "$SHIFTTV_FILES/shifttv-shell" "$NEW/"
else
    say "Downloading Shift TV"
    curl -fsSL -H "Accept: application/vnd.github+json" -o "$NEW/release" "$RELEASE" || die "Couldn't reach GitHub. Check the internet connection and run this again."
    for f in shifttv-display shifttv-shell; do
        curl -fsSL -o "$NEW/$f" "https://github.com/Irlovitt/shift-tv/releases/download/latest/$f" || die "Couldn't download $f. Run this again in a few minutes."
        # The file must match the SHA-256 GitHub lists for it.
        want=$(tr ',{}' '\n\n\n' <"$NEW/release" | awk -F'"' -v f="$f" '$2 == "name" { n = $4 } $2 == "digest" && n == f { sub("sha256:", "", $4); print $4 }')
        got=$(sha256sum "$NEW/$f" | cut -d' ' -f1)
        if [ -z "$want" ] || [ "$want" != "$got" ]; then die "$f doesn't match GitHub's checksum, so nothing was installed. A new version may be publishing right now: run this again in a few minutes."; fi
    done
fi
chmod 755 "$NEW/shifttv-display" "$NEW/shifttv-shell"
for f in shifttv-display shifttv-shell; do "$NEW/$f" --version || die "$f doesn't run on this PC. Nothing was changed. It needs a Linux from 2022 or later (Debian 12, Ubuntu 24.04)."; done
# Owned by the user, so Shift TV can update itself.
install -d -o "$USER_NAME" "$APP"
for f in shifttv-display shifttv-shell; do
    install -o "$USER_NAME" -m 755 "$NEW/$f" "$APP/$f.new"
    mv -f "$APP/$f.new" "$APP/$f"
done
install -m 755 "$HERE/session/shifttv-session" /usr/local/bin/shifttv-session

# Screen, sound, TV tuners and Wi-Fi settings, where these groups exist.
for g in video render audio netdev; do
    if getent group "$g" >/dev/null; then usermod -aG "$g" "$USER_NAME"; fi
done

# ---------------------------------------------------------------- start in Shift TV

if [ ! -f "$SAVED/greetd.toml" ] && [ -f /etc/greetd/config.toml ]; then cp /etc/greetd/config.toml "$SAVED/greetd.toml"; fi

# The login program's own user and screen number differ between Linux versions.
GREETER=root
for u in _greetd greeter greetd; do if id "$u" >/dev/null 2>&1; then GREETER=$u; break; fi; done
VT=$(sed -n 's/^vt *= *\([0-9][0-9]*\).*/\1/p' "$SAVED/greetd.toml" 2>/dev/null | head -1)
AGREETY=$(command -v agreety || echo agreety)
mkdir -p /etc/greetd
cat >/etc/greetd/config.toml <<CONF
# Written by Shift TV's installer. To go back: sudo sh linux/install.sh --undo
[terminal]
vt = ${VT:-1}

# When the PC turns on: straight into Shift TV.
[initial_session]
command = "/usr/local/bin/shifttv-session"
user = "$USER_NAME"

# If Shift TV can't start: a text login.
[default_session]
command = "$AGREETY --cmd /bin/sh"
user = "$GREETER"
CONF

if [ -s "$SAVED/login-screen" ] && ! grep -q /greetd.service "$SAVED/login-screen"; then
    say "Replacing this PC's login screen ($(basename "$(cat "$SAVED/login-screen")" .service)). To get it back: sudo sh $0 --undo"
fi
systemctl enable --force greetd
systemctl set-default graphical.target
systemctl enable NetworkManager bluetooth || true

say ""
say "Done. Restart the PC and it will start in Shift TV."
case "$GPUS" in *nvidia*) say "Nvidia: Shift TV uses Linux's own driver. If the picture is slow, or the screen stays black, install Nvidia's driver (version 555 or later) from your Linux's software list." ;; esac
