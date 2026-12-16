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
    let all = apps();
    let mut rows = vec![row("Your apps", 0, false, app_tiles(&all.iter().collect::<Vec<_>>()))];
    let run = running();
    if !run.is_empty() {
        rows.push(row("Running", 0, false, run.into_iter().map(|(id, t)| (t, String::new(), Act::Window(id))).collect()));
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
        // Fire TV shows "Name (year)" under each poster.
        let label = if year.is_empty() { name } else { format!("{name} ({year})") };
        let tile = (label, String::new(), Act::Play(f.to_string_lossy().to_string()));
        let _ = dir;
        match rows.first_mut() {
            Some(r) => r.tiles.push(tile),
            None => rows.push(row("On USB and this PC", 1, true, vec![tile])),
        }
    }
    for r in &mut rows {
        r.title = format!("{} \u{00b7} {}", r.title, r.tiles.len());
    }
    rows
}

/// Shows: one poster per show, as on Fire TV; choosing one plays its first episode for now.
pub fn show_rows() -> Vec<Row> {
    let mut shows: Vec<(String, Vec<(u32, u32, PathBuf)>)> = Vec::new();
    for f in media_files("Videos", VIDEO) {
        let Some((show, s, e, _)) = episode(&stem(&f)) else { continue };
        let key = show.to_lowercase();
        match shows.iter_mut().find(|(n, _)| n.to_lowercase() == key) {
            Some((_, v)) => v.push((s, e, f)),
            None => shows.push((show, vec![(s, e, f)])),
        }
    }
    if shows.is_empty() {
        return vec![];
    }
    shows.sort_by(|a, b| a.0.to_lowercase().cmp(&b.0.to_lowercase()));
    let n = shows.len();
    let tiles = shows
        .into_iter()
        .map(|(name, mut eps)| {
            eps.sort_by_key(|(s, e, _)| (*s, *e));
            let seasons = { let mut v: Vec<u32> = eps.iter().map(|e| e.0).collect(); v.dedup(); v.len() };
            let sub = format!("{} season{} \u{00b7} {} episodes", seasons, if seasons == 1 { "" } else { "s" }, eps.len());
            (name, sub, Act::Play(eps[0].2.to_string_lossy().to_string()))
        })
        .collect();
    vec![row(format!("On USB and this PC \u{00b7} {n} shows"), 1, true, tiles)]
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
    if games.is_empty() { vec![] } else { vec![row("Games and launchers", 0, true, app_tiles(&games))] }
}

/// What a Quick settings button does.
#[derive(Clone, Copy)]
pub enum PanelAct {
    Run(&'static str),
    CloseApps,
    Close,
    /// Ported from Fire TV but not built on Linux yet.
    Soon,
}

/// One line of Quick settings, top to bottom.
pub enum PanelLine {
    Section(&'static str),
    Profile(String),
    Buttons(Vec<(String, PanelAct)>),
    Stat(String, String),
    Meter(f32, bool),
    Text(String),
}

fn one(label: impl Into<String>, act: PanelAct) -> PanelLine {
    PanelLine::Buttons(vec![(label.into(), act)])
}

/// Quick settings, ported from QuickPanel.kt: same sections, order and wording. Fire TV's "Fire TV
/// settings" and "Open Fire TV home" have no Linux counterpart; a Power section takes their place.
pub fn panel(user: &str) -> Vec<PanelLine> {
    use PanelAct::*;
    use PanelLine::*;
    let mut v = vec![
        Section("Profile"),
        Profile(user.to_string()),
        one(format!("Edit {user}: name, picture, PIN lock"), Soon),
        one("Add profile", Soon),
        Section("Volume"),
        Buttons(vec![
            ("\u{2212}".into(), Run("wpctl set-volume @DEFAULT_AUDIO_SINK@ 5%-")),
            ("Mute".into(), Run("wpctl set-mute @DEFAULT_AUDIO_SINK@ toggle")),
            ("+".into(), Run("wpctl set-volume -l 1.0 @DEFAULT_AUDIO_SINK@ 5%+")),
        ]),
        Section("Sounds"),
        one("Navigation sounds: Off", Soon),
        Section("Home screen"),
        one("Edit Home screen", Soon),
        Section("Controllers and remotes"),
        one("Pair, check battery or forget devices", Soon),
        Section("Network"),
        one("Network and app data use", Soon),
        Section("Advanced"),
        one("Advanced settings: about, customization, data, permissions, testing", Soon),
        Section("System"),
    ];
    v.extend(stats());
    v.push(one("Close apps", CloseApps));
    v.push(one("Stats on screen: Off", Soon));
    v.push(Section("Shift updates"));
    v.push(Text(format!("Up to date (build {}).", option_env!("GITHUB_RUN_NUMBER").unwrap_or("dev"))));
    v.push(one("Check for updates", Soon));
    v.push(Section("Power"));
    v.push(one("Sleep", Run("systemctl suspend")));
    v.push(one("Restart", Run("systemctl reboot")));
    v.push(one("Turn off", Run("systemctl poweroff")));
    v.push(Section("More"));
    v.push(one("Close", Close));
    v
}

fn read(p: &str) -> String {
    fs::read_to_string(p).unwrap_or_default()
}

static NET: std::sync::Mutex<Option<(std::time::Instant, u64, u64)>> = std::sync::Mutex::new(None);

fn kbps(v: f64) -> String {
    if v >= 1000.0 { format!("{:.1} Mbps", v / 1000.0) } else { format!("{} kbps", v as u64) }
}

/// The same System readout as Fire TV: memory, CPU clock, cores, network, storage, up time.
fn stats() -> Vec<PanelLine> {
    use PanelLine::*;
    let mut v = Vec::new();
    let mem = read("/proc/meminfo");
    let field = |k: &str| mem.lines().find(|l| l.starts_with(k)).and_then(|l| l.split_whitespace().nth(1)).and_then(|x| x.parse::<u64>().ok()).unwrap_or(0);
    let (total, avail) = (field("MemTotal:") / 1024, field("MemAvailable:") / 1024);
    if total > 0 {
        let used = total - avail;
        let pct = used * 100 / total;
        v.push(Stat("Memory".into(), format!("{used} of {total} MB used ({pct}%)")));
        v.push(Meter(pct as f32 / 100.0, pct >= 85));
    }
    let mut cores: Vec<u64> = Vec::new();
    let mut max = 0u64;
    for i in 0..256 {
        let base = format!("/sys/devices/system/cpu/cpu{i}/cpufreq");
        if !Path::new(&base).exists() {
            if i > 0 { break; } else { continue; }
        }
        cores.push(read(&format!("{base}/scaling_cur_freq")).trim().parse::<u64>().unwrap_or(0) / 1000);
        max = max.max(read(&format!("{base}/cpuinfo_max_freq")).trim().parse::<u64>().unwrap_or(0) / 1000);
    }
    if !cores.is_empty() && max > 0 {
        let avg = cores.iter().sum::<u64>() / cores.len() as u64;
        let pct = avg * 100 / max;
        v.push(Stat("CPU clock speed (not usage)".into(), format!("{pct}% of max ({max} MHz)")));
        v.push(Meter(pct as f32 / 100.0, pct >= 90));
        v.push(Stat("Cores".into(), cores.iter().map(|c| if *c == 0 { "idle".to_string() } else { c.to_string() }).collect::<Vec<_>>().join("  ") + " MHz"));
    } else {
        // No frequency scaling info (some PCs and virtual machines): the speeds the processor reports.
        let mhz: Vec<u64> = read("/proc/cpuinfo").lines().filter(|l| l.starts_with("cpu MHz")).filter_map(|l| l.split(':').nth(1)?.trim().parse::<f64>().ok()).map(|f| f as u64).collect();
        if mhz.is_empty() {
            v.push(Stat("CPU".into(), "Not readable on this PC".into()));
        } else {
            v.push(Stat("Cores".into(), mhz.iter().map(|c| c.to_string()).collect::<Vec<_>>().join("  ") + " MHz"));
        }
    }
    let (mut rx, mut tx) = (0u64, 0u64);
    for l in read("/proc/net/dev").lines().skip(2) {
        let Some((name, rest)) = l.split_once(':') else { continue };
        if name.trim() == "lo" { continue; }
        let f: Vec<u64> = rest.split_whitespace().filter_map(|x| x.parse().ok()).collect();
        if f.len() > 8 { rx += f[0]; tx += f[8]; }
    }
    let now = std::time::Instant::now();
    let mut g = NET.lock().unwrap();
    let (down, up) = match *g {
        Some((t, r, x)) => {
            let secs = now.duration_since(t).as_secs_f64().max(0.5);
            ((rx.saturating_sub(r)) as f64 * 8.0 / 1000.0 / secs, (tx.saturating_sub(x)) as f64 * 8.0 / 1000.0 / secs)
        }
        None => (0.0, 0.0),
    };
    *g = Some((now, rx, tx));
    v.push(Stat("Network".into(), format!("\u{2193} {}   \u{2191} {}", kbps(down), kbps(up))));
    if let Ok(o) = Command::new("df").args(["-B1", "--output=avail,size", "/"]).output() {
        let t = String::from_utf8_lossy(&o.stdout);
        let n: Vec<f64> = t.lines().nth(1).unwrap_or("").split_whitespace().filter_map(|x| x.parse().ok()).collect();
        if n.len() == 2 {
            v.push(Stat("Storage".into(), format!("{:.1} GB free of {:.1} GB", n[0] / 1e9, n[1] / 1e9)));
        }
    }
    let up = read("/proc/uptime").split_whitespace().next().and_then(|x| x.parse::<f64>().ok()).unwrap_or(0.0) as u64 / 60;
    let uptime = if up < 60 { format!("{up}m") } else if up < 1440 { format!("{}h {}m", up / 60, up % 60) } else { format!("{}d {}h", up / 1440, up % 1440 / 60) };
    v.push(Stat("Up time".into(), uptime));
    v
}

/// Asks shift-display to close every running app.
pub fn close_apps() {
    for (id, _) in running() {
        tell_display(&format!("close {id}"));
    }
}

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
