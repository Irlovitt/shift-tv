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

fn row(title: impl Into<String>, kind: i32, divider: bool, tiles: Vec<(String, String, Act)>) -> Row {
    Row { title: title.into(), kind, divider, tiles }
}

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
        rows.push(row("Running", 0, false, run.into_iter().map(|(id, t)| (t, String::new(), Act::Window(id))).collect()));
    }
    let all = apps();
    let pick = |f: &dyn Fn(&App) -> bool| all.iter().filter(|a| f(a)).collect::<Vec<_>>();
    for (title, list) in [
        ("Shift apps", pick(&|a| a.shift)),
        ("Watch", pick(&|a| ["AudioVideo", "Video", "Player", "TV"].iter().any(|c| a.categories.contains(c)))),
        ("Play", pick(&|a| a.categories.contains("Game"))),
    ] {
        if !list.is_empty() {
            rows.push(row(title, 0, false, app_tiles(&list)));
        }
    }
    if rows.is_empty() {
        rows.push(row("Your apps", 0, false, app_tiles(&all.iter().collect::<Vec<_>>())));
    }
    rows
}

pub fn app_rows() -> Vec<Row> {
    let all = apps();
    let refs: Vec<&App> = all.iter().collect();
    refs.chunks(8).enumerate().map(|(i, c)| row(if i == 0 { "All apps" } else { "" }, 0, false, app_tiles(c))).collect()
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

/// "The.Matrix.1999.1080p.BluRay" → ("The Matrix", "1999").
fn movie_name(stem: &str) -> (String, String) {
    let t = tidy(stem);
    match t.rsplit_once(" (") {
        Some((n, y)) if y.ends_with(')') => (n.to_string(), y.trim_end_matches(')').to_string()),
        _ => (t, String::new()),
    }
}

/// "The.Office.S02E05.Halloween" → ("The Office", 2, 5, "Halloween").
fn episode(stem: &str) -> Option<(String, u32, u32, String)> {
    let lower = stem.to_lowercase();
    let b = lower.as_bytes();
    for i in 0..b.len() {
        if b[i] != b's' || (i > 0 && b[i - 1].is_ascii_alphanumeric()) {
            continue;
        }
        let mut j = i + 1;
        let s0 = j;
        while j < b.len() && b[j].is_ascii_digit() { j += 1; }
        if j == s0 || j - s0 > 2 || j >= b.len() || b[j] != b'e' { continue; }
        let season: u32 = lower[s0..j].parse().ok()?;
        let e0 = j + 1;
        let mut k = e0;
        while k < b.len() && b[k].is_ascii_digit() { k += 1; }
        if k == e0 { continue; }
        let ep: u32 = lower[e0..k].parse().ok()?;
        let show = tidy(stem[..i].trim_end_matches(|c: char| c == '.' || c == '_' || c == '-' || c == ' '));
        let title = tidy(stem[k..].trim_start_matches(|c: char| c == '.' || c == '_' || c == '-' || c == ' '));
        return Some((show, season, ep, title));
    }
    None
}

fn media_files(folder: &str, ext: &[&str]) -> Vec<PathBuf> {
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
    files.dedup();
    files
}

fn stem(p: &Path) -> String {
    p.file_stem().unwrap_or_default().to_string_lossy().to_string()
}

/// Movies: video files that aren't TV episodes, as posters by folder.
pub fn movie_rows() -> Vec<Row> {
    let mut rows: Vec<Row> = Vec::new();
    for f in media_files("Videos", VIDEO).into_iter().filter(|f| episode(&stem(f)).is_none()) {
        let dir = f.parent().and_then(|p| p.file_name()).map(|s| s.to_string_lossy().to_string()).unwrap_or_default();
        let (name, year) = movie_name(&stem(&f));
        let tile = (name, year, Act::Play(f.to_string_lossy().to_string()));
        match rows.iter_mut().find(|r| r.title == dir) {
            Some(r) => r.tiles.push(tile),
            None => rows.push(row(dir, 1, true, vec![tile])),
        }
    }
    for r in &mut rows {
        r.title = format!("{} \u{00b7} {}", r.title, r.tiles.len());
    }
    rows
}

/// Shows: episode files grouped by show, in season and episode order.
pub fn show_rows() -> Vec<Row> {
    let mut shows: Vec<(String, Vec<(u32, u32, String, PathBuf)>)> = Vec::new();
    for f in media_files("Videos", VIDEO) {
        let Some((show, s, e, title)) = episode(&stem(&f)) else { continue };
        let key = show.to_lowercase();
        match shows.iter_mut().find(|(n, _)| n.to_lowercase() == key) {
            Some((_, v)) => v.push((s, e, title, f)),
            None => shows.push((show, vec![(s, e, title, f)])),
        }
    }
    shows.sort_by(|a, b| a.0.to_lowercase().cmp(&b.0.to_lowercase()));
    shows
        .into_iter()
        .map(|(name, mut eps)| {
            eps.sort_by_key(|(s, e, _, _)| (*s, *e));
            let n = eps.len();
            let tiles = eps
                .into_iter()
                .map(|(s, e, t, f)| (format!("S{s} E{e}"), t, Act::Play(f.to_string_lossy().to_string())))
                .collect();
            row(format!("{name} \u{00b7} {n} episodes"), 1, true, tiles)
        })
        .collect()
}

/// Music: songs by folder (album).
pub fn music_rows() -> Vec<Row> {
    let mut rows: Vec<Row> = Vec::new();
    for f in media_files("Music", AUDIO) {
        let dir = f.parent().and_then(|p| p.file_name()).map(|s| s.to_string_lossy().to_string()).unwrap_or_default();
        let tile = (stem(&f), String::new(), Act::Play(f.to_string_lossy().to_string()));
        match rows.iter_mut().find(|r| r.title == dir) {
            Some(r) => r.tiles.push(tile),
            None => rows.push(row(dir, 0, true, vec![tile])),
        }
    }
    rows
}

pub fn games_rows() -> Vec<Row> {
    let all = apps();
    let games: Vec<&App> = all.iter().filter(|a| a.categories.contains("Game")).collect();
    if games.is_empty() { vec![] } else { vec![row("Games and launchers", 0, false, app_tiles(&games))] }
}

/// Quick settings, as (section, label, command).
pub const PANEL: &[(&str, &str, &str)] = &[
    ("Volume", "Volume up", "wpctl set-volume -l 1.0 @DEFAULT_AUDIO_SINK@ 5%+"),
    ("", "Volume down", "wpctl set-volume @DEFAULT_AUDIO_SINK@ 5%-"),
    ("", "Mute", "wpctl set-mute @DEFAULT_AUDIO_SINK@ toggle"),
    ("Power", "Sleep", "systemctl suspend"),
    ("", "Restart", "systemctl reboot"),
    ("", "Turn off", "systemctl poweroff"),
    ("", "Close", ""),
];

/// The time, like "9:41 PM".
pub fn clock() -> String {
    let out = Command::new("date").arg("+%-I:%M %p").output().ok();
    out.map(|o| String::from_utf8_lossy(&o.stdout).trim().to_string()).unwrap_or_default()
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
    }
}
