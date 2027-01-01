# shifttv-display

Shift's own display server for Linux, written in Rust on [Smithay](https://github.com/Smithay/smithay).
It *is* the screen: it runs Shift's interface ([shifttv-shell](../shifttv-shell)) and every app full screen, and the
Home key (a remote's Home button, or the Super key) always comes back to Shift. If shifttv-shell isn't
installed, it draws a simple home screen of its own.

Status: early. For development it runs in a window on an existing desktop. On a Shift TV box, cage drives the
screen and this runs inside it (see [install.sh](../install.sh)); driving the screen itself (DRM/KMS) comes next.

Build and try it:

```sh
sudo apt install libinput-dev libudev-dev libseat-dev libgbm-dev libxkbcommon-dev libwayland-dev pkg-config
cargo build --release
./target/release/shifttv-display          # opens a window showing Shift's home screen
./target/release/shifttv-display -c firefox
```

Keys: arrows move, Enter opens, Home or Super returns home, Ctrl+Alt+Backspace quits.
