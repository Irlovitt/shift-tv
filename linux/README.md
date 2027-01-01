# Shift TV for Linux (preview)

Turns a PC into a TV media center that starts straight into Shift TV.

**What you need:** a 64-bit Intel or AMD PC (an Intel N100 mini PC is the one it's being built for) with Intel, AMD
or Nvidia graphics. It hasn't been tried on real hardware yet, so use a PC you don't mind setting up again.

1. Install Debian 12 or later, or Ubuntu 24.04 or later, without a desktop. Fedora and Arch should work too, but the installer hasn't been tried there.
2. On that PC, run:

   ```sh
   sudo apt install git
   git clone https://github.com/Irlovitt/shift-tv
   sudo sh shift-tv/linux/install.sh
   ```
3. Restart.

The installer adds the graphics, video and sound drivers your PC needs, downloads the latest Shift TV and makes it start
with the PC. After that Shift TV updates itself. On a PC that had a desktop, `sudo sh shift-tv/linux/install.sh --undo` brings the
old login screen back.

**Remotes and controllers:** a keyboard, a USB or Bluetooth remote, or an Xbox, PlayStation or Switch controller. Pair Bluetooth ones
under the gear, then Controllers and remotes. You need something plugged in by USB to get there the first time.
On a controller: D-pad or left stick to move, A (or Cross) for OK, B (or Circle) for Back, and the Xbox, PS or Home button for Home.

**If something goes wrong:** the log is `~/.local/state/shifttv/session.log`. If Shift TV can't start, you get a text login.

**Nvidia:** Linux's own driver is used. If the picture is slow or stays black, install Nvidia's driver, version 555 or later.
