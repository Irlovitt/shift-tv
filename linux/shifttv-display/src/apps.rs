//! Shift apps (the same rule as shifttv-shell, from its shiftapp.rs), and starting them inside Shift.
//! Ordinary desktop apps aren't listed, even on this fallback Home.

use std::process::Command;

#[path = "../../shifttv-shell/src/shiftapp.rs"]
mod shiftapp;

#[derive(Clone, Debug)]
pub struct App {
    pub id: String,
    pub name: String,
    pub exec: String,
    /// It works with a game controller by itself.
    pub controller: bool,
}

/// Every installed Shift app, by name.
pub fn installed() -> Vec<App> {
    shiftapp::installed().into_iter().map(|a| App { id: a.id, name: a.name, exec: a.exec, controller: a.controller }).collect()
}

/// Starts an app on Shift's display. Toolkits are asked to use Wayland so the app appears here.
pub fn launch(app: &App) {
    // Field codes like %U are for file managers; drop them.
    let mut cmd = app.exec.clone();
    for code in ["%f", "%F", "%u", "%U", "%d", "%D", "%n", "%N", "%i", "%c", "%k", "%v", "%m"] {
        cmd = cmd.replace(code, "");
    }
    let child = Command::new("sh")
        .arg("-c")
        .arg(cmd.trim())
        .env("GDK_BACKEND", "wayland")
        .env("QT_QPA_PLATFORM", "wayland")
        .env("SDL_VIDEODRIVER", "wayland")
        .env("MOZ_ENABLE_WAYLAND", "1")
        .env("ELECTRON_OZONE_PLATFORM_HINT", "wayland")
        .spawn();
    if let Ok(mut c) = child {
        std::thread::spawn(move || {
            let _ = c.wait();
        });
    }
}
