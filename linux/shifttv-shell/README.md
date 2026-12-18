# shifttv-shell

Shift's interface on Linux, drawn with [Slint](https://slint.dev): the tabs, rows and tiles you move
through with a remote. shifttv-display starts it, shows it whenever Home is pressed, and restarts it if
it ever crashes (your apps keep running). It talks to shifttv-display over a private socket in your
runtime folder to list running apps and switch to them.

```sh
cargo build --release
# Put shifttv-shell next to shifttv-display; shifttv-display starts it automatically.
```
