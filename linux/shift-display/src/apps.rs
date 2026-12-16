//! Installed apps, read from their .desktop files, and starting them inside Shift.

use std::{fs, path::Path, process::Command};

#[derive(Clone, Debug)]
pub struct App {
    pub id: String,
    pub name: String,
    pub exec: String,
    /// Marked as made for Shift (`X-Shift-App=true`), so it's listed first.
    pub shift: bool,
}

fn dirs() -> Vec<String> {
    let home = std::env::var("HOME").unwrap_or_default();
    let mut v = vec![
        "/usr/share/applications".to_string(),
        "/usr/local/share/applications".to_string(),
        "/var/lib/flatpak/exports/share/applications".to_string(),
        format!("{home}/.local/share/flatpak/exports/share/applications"),
        format!("{home}/.local/share/applications"),
    ];
    if let Ok(x) = std::env::var("XDG_DATA_DIRS") {
        v.extend(x.split(':').filter(|d| !d.is_empty()).map(|d| format!("{d}/applications")));
    }
    v
}

fn parse(path: &Path) -> Option<App> {
    let text = fs::read_to_string(path).ok()?;
    let mut in_main = false;
    let (mut name, mut exec, mut kind) = (None, None, None);
    let (mut hidden, mut shift) = (false, false);
    for line in text.lines() {
        let l = line.trim();
        if l.starts_with('[') {
            in_main = l == "[Desktop Entry]";
            continue;
        }
        if !in_main {
            continue;
        }
        let Some((k, v)) = l.split_once('=') else { continue };
        match k.trim() {
            "Name" if name.is_none() => name = Some(v.trim().to_string()),
            "Exec" if exec.is_none() => exec = Some(v.trim().to_string()),
            "Type" => kind = Some(v.trim().to_string()),
            "NoDisplay" | "Hidden" if v.trim() == "true" => hidden = true,
            "X-Shift-App" if v.trim() == "true" => shift = true,
            _ => {}
        }
    }
    if hidden || kind.as_deref() != Some("Application") {
        return None;
    }
    let id = path.file_stem()?.to_string_lossy().to_string();
    Some(App { id, name: name?, exec: exec?, shift })
}

/// Every app with a menu entry, Shift apps first, then by name.
pub fn installed() -> Vec<App> {
    let mut apps: Vec<App> = Vec::new();
    for d in dirs() {
        let Ok(entries) = fs::read_dir(&d) else { continue };
        for e in entries.flatten() {
            let p = e.path();
            if p.extension().and_then(|x| x.to_str()) != Some("desktop") {
                continue;
            }
            if let Some(a) = parse(&p) {
                if !apps.iter().any(|x| x.id == a.id) {
                    apps.push(a);
                }
            }
        }
    }
    apps.sort_by(|a, b| b.shift.cmp(&a.shift).then(a.name.to_lowercase().cmp(&b.name.to_lowercase())));
    apps
}

/// Starts an app on Shift's display. Toolkits are asked to use Wayland so the app appears here.
pub fn launch(app: &App) {
    // Field codes like %U are for file managers; drop them.
    let mut cmd = app.exec.clone();
    for code in ["%f", "%F", "%u", "%U", "%d", "%D", "%n", "%N", "%i", "%c", "%k", "%v", "%m"] {
        cmd = cmd.replace(code, "");
    }
    let _ = Command::new("sh")
        .arg("-c")
        .arg(cmd.trim())
        .env("GDK_BACKEND", "wayland")
        .env("QT_QPA_PLATFORM", "wayland")
        .env("SDL_VIDEODRIVER", "wayland")
        .env("MOZ_ENABLE_WAYLAND", "1")
        .env("ELECTRON_OZONE_PLATFORM_HINT", "wayland")
        .spawn();
}
