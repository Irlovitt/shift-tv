//! What Shift shows: running apps (asked from shift-display), installed apps, media files,
//! and settings actions.

use std::{
    fs,
    io::{BufRead, BufReader, Write},
    os::unix::net::UnixStream,
    path::{Path, PathBuf},
    process::Command,
    time::Duration,
};

use crate::{Act, Row};

pub const VIDEO: &[&str] = &["mkv", "mp4", "avi", "mov", "m4v", "webm", "ts", "wmv"];
pub const AUDIO: &[&str] = &["mp3", "flac", "ogg", "opus", "m4a", "aac", "wav"];

struct App {
    name: String,
    exec: String,
    shift: bool,
    categories: String,
}

fn home() -> String {
    std::env::var("HOME").unwrap_or_default()
}

fn apps() -> Vec<App> {
    let h = home();
    let mut dirs = vec![
        "/usr/share/applications".to_string(),
        "/usr/local/share/applications".to_string(),
        "/var/lib/flatpak/exports/share/applications".to_string(),
        format!("{h}/.local/share/flatpak/exports/share/applications"),
        format!("{h}/.local/share/applications"),
    ];
    if let Ok(x) = std::env::var("XDG_DATA_DIRS") {
        dirs.extend(x.split(':').filter(|d| !d.is_empty()).map(|d| format!("{d}/applications")));
    }
    let mut out: Vec<(String, App)> = Vec::new();
    for d in dirs {
        let Ok(rd) = fs::read_dir(&d) else { continue };
        for e in rd.flatten() {
            let p = e.path();
            if p.extension().and_then(|x| x.to_str()) != Some("desktop") {
                continue;
            }
            let id = p.file_stem().unwrap_or_default().to_string_lossy().to_string();
            if id.starts_with("shift") || out.iter().any(|(i, _)| *i == id) {
                continue;
            }
            if let Some(a) = parse_desktop(&p) {
                out.push((id, a));
            }
        }
    }
    let mut v: Vec<App> = out.into_iter().map(|(_, a)| a).collect();
    v.sort_by(|a, b| b.shift.cmp(&a.shift).then(a.name.to_lowercase().cmp(&b.name.to_lowercase())));
    v
}

fn parse_desktop(p: &Path) -> Option<App> {
    let text = fs::read_to_string(p).ok()?;
    let mut main = false;
    let (mut name, mut exec, mut kind, mut cats) = (None, None, None, String::new());
    let (mut hidden, mut shift) = (false, false);
    for line in text.lines() {
        let l = line.trim();
        if l.starts_with('[') {
            main = l == "[Desktop Entry]";
            continue;
        }
        let Some((k, v)) = l.split_once('=').filter(|_| main) else { continue };
        let v = v.trim();
        match k.trim() {
            "Name" if name.is_none() => name = Some(v.to_string()),
            "Exec" if exec.is_none() => exec = Some(v.to_string()),
            "Type" => kind = Some(v.to_string()),
            "Categories" => cats = v.to_string(),
            "NoDisplay" | "Hidden" if v == "true" => hidden = true,
            "X-Shift-App" if v == "true" => shift = true,
            _ => {}
        }
    }
    if hidden || kind.as_deref() != Some("Application") {
        return None;
    }
    Some(App { name: name?, exec: exec?, shift, categories: cats })
}

fn app_tiles(list: &[&App]) -> Vec<(String, String, Act)> {
    list.iter().map(|a| (a.name.clone(), if a.shift { "Shift app".into() } else { String::new() }, Act::Launch(a.exec.clone()))).collect()
}

/// Running apps, from shift-display: (id, title).
fn running() -> Vec<(String, String)> {
    let Ok(dir) = std::env::var("XDG_RUNTIME_DIR") else { return vec![] };
    let Ok(mut s) = UnixStream::connect(format!("{dir}/shift-display.sock")) else { return vec![] };
    let _ = s.set_read_timeout(Some(Duration::from_millis(500)));
    if s.write_all(b"windows\n").is_err() {
        return vec![];
    }
    BufReader::new(s)
        .lines()
        .map_while(Result::ok)
        .take_while(|l| !l.is_empty())
        .filter_map(|l| l.split_once('\t').map(|(a, b)| (a.to_string(), b.to_string())))
        .collect()
}

fn tell_display(cmd: &str) {
    if let Ok(dir) = std::env::var("XDG_RUNTIME_DIR") {
        if let Ok(mut s) = UnixStream::connect(format!("{dir}/shift-display.sock")) {
            let _ = s.write_all(format!("{cmd}\n").as_bytes());
        }
    }
}

pub fn home_rows() -> Vec<Row> {
    let mut rows = Vec::new();
    let run = running();
    if !run.is_empty() {
        rows.push(Row {
            title: "Running".into(),
            tiles: run.into_iter().map(|(id, t)| (t, "Press OK to go back to it".into(), Act::Window(id))).collect(),
        });
    }
    let all = apps();
    let pick = |f: &dyn Fn(&App) -> bool| all.iter().filter(|a| f(a)).collect::<Vec<_>>();
    for (title, list) in [
        ("Shift apps", pick(&|a| a.shift)),
        ("Watch", pick(&|a| ["AudioVideo", "Video", "Player", "TV"].iter().any(|c| a.categories.contains(c)))),
        ("Play", pick(&|a| a.categories.contains("Game"))),
    ] {
        if !list.is_empty() {
            rows.push(Row { title: title.into(), tiles: app_tiles(&list) });
        }
    }
    if rows.is_empty() {
        rows.push(Row { title: "Apps".into(), tiles: app_tiles(&all.iter().collect::<Vec<_>>()) });
    }
    rows
}

pub fn app_rows() -> Vec<Row> {
    let all = apps();
    let refs: Vec<&App> = all.iter().collect();
    refs.chunks(12).enumerate().map(|(i, c)| Row { title: if i == 0 { "All apps".into() } else { String::new() }, tiles: app_tiles(c) }).collect()
}

/// "The.Matrix.1999.1080p.BluRay" → "The Matrix (1999)".
fn tidy(name: &str) -> String {
    let words: Vec<&str> = name.split(|c: char| c == '.' || c == '_' || c == ' ').filter(|w| !w.is_empty()).collect();
    let mut out: Vec<&str> = Vec::new();
    let mut year = None;
    for w in &words {
        let lw = w.trim_matches(|c| c == '(' || c == ')' || c == '[' || c == ']');
        if lw.len() == 4 && (lw.starts_with("19") || lw.starts_with("20")) && lw.chars().all(|c| c.is_ascii_digit()) && !out.is_empty() {
            year = Some(lw.to_string());
            break;
        }
        let l = lw.to_lowercase();
        if ["2160p", "1080p", "720p", "480p", "bluray", "webrip", "web-dl", "hdtv", "x264", "x265", "hevc", "dvdrip"].contains(&l.as_str()) {
            break;
        }
        out.push(w);
    }
    let base = if out.is_empty() { name.to_string() } else { out.join(" ") };
    match year {
        Some(y) => format!("{base} ({y})"),
        None => base,
    }
}

pub fn media_rows(folder: &str, ext: &[&str]) -> Vec<Row> {
    let user = std::env::var("USER").unwrap_or_default();
    let mut roots = vec![PathBuf::from(home()).join(folder)];
    for m in [format!("/media/{user}"), format!("/run/media/{user}"), "/mnt".to_string()] {
        if let Ok(rd) = fs::read_dir(m) {
            roots.extend(rd.flatten().map(|e| e.path()));
        }
    }
    let mut files: Vec<PathBuf> = Vec::new();
    fn walk(d: &Path, depth: u32, ext: &[&str], out: &mut Vec<PathBuf>) {
        if depth > 6 || out.len() > 5000 {
            return;
        }
        let Ok(rd) = fs::read_dir(d) else { return };
        let mut items: Vec<PathBuf> = rd.flatten().map(|e| e.path()).collect();
        items.sort();
        for p in items {
            let name = p.file_name().unwrap_or_default().to_string_lossy().to_string();
            if name.starts_with('.') {
                continue;
            }
            if p.is_dir() {
                walk(&p, depth + 1, ext, out);
            } else if p.extension().and_then(|x| x.to_str()).map(|x| ext.contains(&x.to_lowercase().as_str())).unwrap_or(false) {
                out.push(p);
            }
        }
    }
    for r in roots {
        walk(&r, 0, ext, &mut files);
    }
    if files.is_empty() {
        return vec![Row {
            title: format!("Nothing here yet. Put files in your {folder} folder or on a USB drive."),
            tiles: vec![],
        }];
    }
    let mut rows: Vec<Row> = Vec::new();
    for f in files {
        let dir = f.parent().and_then(|p| p.file_name()).map(|s| s.to_string_lossy().to_string()).unwrap_or_default();
        let stem = f.file_stem().unwrap_or_default().to_string_lossy().to_string();
        let tile = (tidy(&stem), String::new(), Act::Play(f.to_string_lossy().to_string()));
        match rows.iter_mut().find(|r| r.title == dir) {
            Some(r) => r.tiles.push(tile),
            None => rows.push(Row { title: dir, tiles: vec![tile] }),
        }
    }
    rows
}

pub fn settings_rows() -> Vec<Row> {
    vec![
        Row {
            title: "Sound".into(),
            tiles: vec![
                ("Volume down".into(), String::new(), Act::Run("wpctl set-volume @DEFAULT_AUDIO_SINK@ 5%-")),
                ("Mute".into(), String::new(), Act::Run("wpctl set-mute @DEFAULT_AUDIO_SINK@ toggle")),
                ("Volume up".into(), String::new(), Act::Run("wpctl set-volume -l 1.0 @DEFAULT_AUDIO_SINK@ 5%+")),
            ],
        },
        Row {
            title: "Power".into(),
            tiles: vec![
                ("Sleep".into(), String::new(), Act::Run("systemctl suspend")),
                ("Restart".into(), String::new(), Act::Run("systemctl reboot")),
                ("Turn off".into(), String::new(), Act::Run("systemctl poweroff")),
            ],
        },
    ]
}

/// Does what a tile says. Apps and players open full screen in front of Shift.
pub fn act(a: &Act) {
    match a {
        Act::Window(id) => tell_display(&format!("show {id}")),
        Act::Launch(exec) => {
            let mut cmd = exec.clone();
            for code in ["%f", "%F", "%u", "%U", "%d", "%D", "%n", "%N", "%i", "%c", "%k", "%v", "%m"] {
                cmd = cmd.replace(code, "");
            }
            let _ = Command::new("sh").arg("-c").arg(cmd.trim()).spawn();
        }
        Act::Play(path) => {
            let _ = Command::new("mpv").args(["--fs", "--save-position-on-quit", "--hwdec=auto-safe", "--force-window=yes"]).arg(path).spawn();
        }
        Act::Run(cmd) => {
            let _ = Command::new("sh").arg("-c").arg(cmd).spawn();
        }
    }
}
