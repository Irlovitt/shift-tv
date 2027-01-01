//! What Shift shows: running apps (asked from shifttv-display), installed apps, media files,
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
    Row { key: String::new(), title: title.into(), kind, divider, tiles }
}

pub const VIDEO: &[&str] = &["mkv", "mp4", "avi", "mov", "m4v", "webm", "ts", "wmv"];
pub const AUDIO: &[&str] = &["mp3", "flac", "ogg", "opus", "m4a", "aac", "wav"];

struct App {
    id: String,
    name: String,
    exec: String,
    banner: PathBuf,
    categories: String,
}

fn home() -> String {
    std::env::var("HOME").unwrap_or_default()
}

/// Apps Shift shows: only Shift apps (crate::shiftapp). Ordinary desktop apps never appear.
fn apps() -> Vec<App> {
    crate::shiftapp::installed()
        .into_iter()
        .map(|a| App { id: a.id, name: a.name, exec: a.exec, banner: a.banner, categories: a.categories })
        .collect()
}

/// An app on a tile: what to start, and its 16:9 banner, which fills the tile.
#[derive(Clone)]
pub struct AppRef {
    pub id: String,
    pub name: String,
    pub exec: String,
    pub art: Option<PathBuf>,
    pub banner: bool,
}

fn app_ref(a: &App) -> AppRef {
    AppRef { id: a.id.clone(), name: a.name.clone(), exec: a.exec.clone(), banner: true, art: Some(a.banner.clone()) }
}

fn app_tiles(list: &[&App]) -> Vec<(String, String, Act)> {
    list.iter().map(|a| (a.name.clone(), String::new(), Act::App(app_ref(a)))).collect()
}

/// A folder of apps on Home or in the Apps grid (Store.kt's Folder).
#[derive(Clone)]
pub struct Folder {
    pub id: String,
    pub name: String,
    pub apps: Vec<String>,
}

/// A folder as a tile shows it: its name and the apps inside (hidden ones left out).
#[derive(Clone)]
pub struct FolderRef {
    pub id: String,
    pub name: String,
    pub apps: Vec<AppRef>,
}

/// A profile's Home arrangement (Store.kt's Arrangement and HomeLayout's pinned): tile order, hidden
/// apps, folders and pinned tiles, saved in ~/.config/shifttv/home. Tiles are named by app id, or
/// "folder:<id>" for a folder.
#[derive(Default, Clone)]
pub struct Arrangement {
    pub order: Vec<String>,
    pub hidden: Vec<String>,
    pub pinned: Vec<String>,
    pub folders: Vec<Folder>,
}

fn arrangement_file() -> PathBuf {
    // Each profile has its own Home.
    crate::settings::home_file(&crate::settings::active_id())
}

fn split_list(v: &str) -> Vec<String> {
    v.split(',').filter(|x| !x.is_empty()).map(String::from).collect()
}

impl Arrangement {
    pub fn load() -> Self {
        let mut a = Arrangement::default();
        for line in read(&arrangement_file().to_string_lossy()).lines() {
            let Some((k, v)) = line.split_once('=') else { continue };
            match k {
                "order" => a.order = split_list(v),
                "hidden" => a.hidden = split_list(v),
                "pinned" => a.pinned = split_list(v),
                // folder=<id><tab><name><tab><app,app,...>
                "folder" => {
                    let mut parts = v.splitn(3, '\t');
                    if let (Some(id), Some(name), Some(apps)) = (parts.next(), parts.next(), parts.next()) {
                        a.folders.push(Folder { id: id.into(), name: name.into(), apps: split_list(apps) });
                    }
                }
                _ => {}
            }
        }
        a
    }

    pub fn save(&self) {
        let f = arrangement_file();
        let _ = fs::create_dir_all(f.parent().unwrap());
        let mut out = format!("order={}\nhidden={}\npinned={}\n", self.order.join(","), self.hidden.join(","), self.pinned.join(","));
        for fo in &self.folders {
            out += &format!("folder={}\t{}\t{}\n", fo.id, fo.name, fo.apps.join(","));
        }
        let _ = fs::write(f, out);
    }

    /// Takes an app out of every folder; folders left empty go away (Arranging.kt's withoutInFolders).
    fn without_in_folders(&mut self, app: &str) {
        for f in &mut self.folders {
            f.apps.retain(|x| x != app);
        }
        let emptied: Vec<String> = self.folders.iter().filter(|f| f.apps.is_empty()).map(|f| format!("folder:{}", f.id)).collect();
        self.folders.retain(|f| !f.apps.is_empty());
        self.order.retain(|x| !emptied.contains(x));
        self.pinned.retain(|x| !emptied.contains(x));
    }
}

/// A tile on Home or in the Apps grid: an app or a folder.
enum Entry<'a> {
    App(&'a App),
    Folder(FolderRef),
}

impl Entry<'_> {
    fn id(&self) -> String {
        match self {
            Entry::App(a) => a.id.clone(),
            Entry::Folder(f) => format!("folder:{}", f.id),
        }
    }

    fn tile(&self) -> (String, String, Act) {
        match self {
            Entry::App(a) => (a.name.clone(), String::new(), Act::App(app_ref(a))),
            Entry::Folder(f) => (f.name.clone(), String::new(), Act::Folder(f.clone())),
        }
    }
}

fn folder_ref(all: &[App], arr: &Arrangement, f: &Folder) -> FolderRef {
    let apps = f.apps.iter().filter(|id| !arr.hidden.contains(id)).filter_map(|id| all.iter().find(|a| &a.id == id)).map(app_ref).collect();
    FolderRef { id: f.id.clone(), name: f.name.clone(), apps }
}

/// Applies the arrangement to the installed apps (Arranging.kt's arrange): your order first, new
/// apps at the end, hidden apps and apps inside folders left out.
fn entries<'a>(all: &'a [App], arr: &Arrangement) -> Vec<Entry<'a>> {
    let in_folders: Vec<&String> = arr.folders.iter().flat_map(|f| f.apps.iter()).collect();
    let mut available: Vec<Entry> = Vec::new();
    for a in all {
        if !arr.hidden.contains(&a.id) && !in_folders.contains(&&a.id) {
            available.push(Entry::App(a));
        }
    }
    for f in &arr.folders {
        available.push(Entry::Folder(folder_ref(all, arr, f)));
    }
    let mut out = Vec::new();
    for id in &arr.order {
        if let Some(i) = available.iter().position(|e| &e.id() == id) {
            out.push(available.remove(i));
        }
    }
    out.extend(available);
    out
}

/// Moves a tile one place left or right among your tiles, saving the new order.
pub fn move_entry(id: &str, delta: i32) {
    let all = apps();
    let mut arr = Arrangement::load();
    let mut ids: Vec<String> = entries(&all, &arr).iter().map(Entry::id).collect();
    if let Some(from) = ids.iter().position(|x| x == id) {
        let to = (from as i32 + delta).clamp(0, ids.len() as i32 - 1) as usize;
        let x = ids.remove(from);
        ids.insert(to, x);
        // Keep hidden apps in the saved order too, after the visible ones.
        ids.extend(arr.hidden.iter().cloned());
        arr.order = ids;
        arr.save();
    }
}

/// Every Shift app on this PC: (id, name), hidden ones too.
pub fn all_apps() -> Vec<(String, String)> {
    apps().into_iter().map(|a| (a.id, a.name)).collect()
}

pub fn hidden_apps() -> Vec<AppRef> {
    let all = apps();
    let arr = Arrangement::load();
    all.iter().filter(|a| arr.hidden.contains(&a.id)).map(app_ref).collect()
}

/// Folders, for "Add to folder": (id, name).
pub fn folders() -> Vec<(String, String)> {
    Arrangement::load().folders.into_iter().map(|f| (f.id, f.name)).collect()
}

/// An open folder's current contents, or None if it's gone.
pub fn folder(id: &str) -> Option<FolderRef> {
    let all = apps();
    let arr = Arrangement::load();
    arr.folders.iter().find(|f| f.id == id).map(|f| folder_ref(&all, &arr, f))
}

/// The folder an app is in, if any.
pub fn folder_of(app: &str) -> Option<String> {
    Arrangement::load().folders.into_iter().find(|f| f.apps.iter().any(|x| x == app)).map(|f| f.id)
}

/// Adds an app to a folder, or to a new folder that takes the app's place when `folder` is None
/// (Arranging.kt's addToFolder).
pub fn add_to_folder(app: &str, folder: Option<&str>) {
    let all = apps();
    let mut arr = Arrangement::load();
    let current: Vec<String> = entries(&all, &arr).iter().map(Entry::id).collect();
    arr.without_in_folders(app);
    match folder {
        Some(id) => {
            if let Some(f) = arr.folders.iter_mut().find(|f| f.id == id) {
                f.apps.push(app.to_string());
            }
        }
        None => {
            let id = format!("{:x}", std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis()).unwrap_or(0));
            let name = format!("Folder {}", arr.folders.len() + 1);
            let key = format!("folder:{id}");
            let mut order: Vec<String> = current.iter().map(|x| if x == app { key.clone() } else { x.clone() }).collect();
            if !order.contains(&key) {
                order.push(key);
            }
            order.extend(arr.hidden.iter().cloned());
            arr.order = order;
            arr.folders.push(Folder { id, name, apps: vec![app.to_string()] });
        }
    }
    arr.save();
}

/// Takes an app out of its folder; it goes back among your apps.
pub fn remove_from_folder(app: &str) {
    let mut arr = Arrangement::load();
    arr.without_in_folders(app);
    arr.save();
}

pub fn rename_folder(id: &str, name: &str) {
    let name: String = name.chars().filter(|c| !c.is_control()).collect();
    let name = name.trim();
    if name.is_empty() {
        return;
    }
    let mut arr = Arrangement::load();
    if let Some(f) = arr.folders.iter_mut().find(|f| f.id == id) {
        f.name = name.to_string();
    }
    arr.save();
}

/// Removes a folder; its apps go back to Home.
pub fn delete_folder(id: &str) {
    let mut arr = Arrangement::load();
    let key = format!("folder:{id}");
    arr.folders.retain(|f| f.id != id);
    arr.order.retain(|x| *x != key);
    arr.pinned.retain(|x| *x != key);
    arr.save();
}

/// Running apps, from shifttv-display: (id, title).
fn running() -> Vec<(String, String)> {
    let Ok(dir) = std::env::var("XDG_RUNTIME_DIR") else { return vec![] };
    let Ok(mut s) = UnixStream::connect(format!("{dir}/shifttv-display.sock")) else { return vec![] };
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
        if let Ok(mut s) = UnixStream::connect(format!("{dir}/shifttv-display.sock")) {
            let _ = s.write_all(format!("{cmd}\n").as_bytes());
        }
    }
}

/// Home's rows, as HomeSection builds them, in the profile's layout: its order, shown rows only, its
/// names and tile limits.
pub fn home_rows() -> Vec<Row> {
    let all = apps();
    let arr = Arrangement::load();
    let mut rows = Vec::new();
    for cfg in crate::layout::load().rows.iter().filter(|r| r.visible) {
        let mut tiles: Vec<(String, String, Act)> = match cfg.id.as_str() {
            // Pinned tiles: apps (even ones inside folders) and folders.
            "pinned" => arr
                .pinned
                .iter()
                .filter_map(|id| match id.strip_prefix("folder:") {
                    Some(fid) => arr.folders.iter().find(|f| f.id == fid).map(|f| Entry::Folder(folder_ref(&all, &arr, f)).tile()),
                    None => all.iter().find(|a| &a.id == id && !arr.hidden.contains(&a.id)).map(|a| Entry::App(a).tile()),
                })
                .collect(),
            "apps" => entries(&all, &arr).iter().map(Entry::tile).collect(),
            "running" => running().into_iter().map(|(id, t)| (t, String::new(), Act::Window(id))).collect(),
            // Media rows: each profile's own, in the place this profile put them.
            "continue" => {
                let mut r = continue_row(cfg);
                if !r.tiles.is_empty() {
                    r.key = cfg.id.clone();
                    rows.push(r);
                }
                continue;
            }
            "servers" => {
                for mut r in server_rows("home") {
                    if let Some(t) = &cfg.title {
                        // A renamed row keeps the server's name after it.
                        r.title = match r.title.strip_prefix("Continue watching on ") { Some(s) => format!("{t} \u{b7} {s}"), None => t.clone() };
                    }
                    if cfg.max_tiles > 0 {
                        r.tiles.truncate(cfg.max_tiles);
                    }
                    rows.push(r);
                }
                continue;
            }
            _ => vec![],
        };
        if cfg.max_tiles > 0 {
            tiles.truncate(cfg.max_tiles);
        }
        if !tiles.is_empty() {
            rows.push(Row { key: cfg.id.clone(), ..row(cfg.display_title(), 0, false, tiles) });
        }
    }
    rows
}

/// Live TV: one row per tuner, channels in order, with what's on now when the guide knows.
pub fn live_rows() -> Vec<Row> {
    let Some(chs) = crate::livetv::channels() else { return vec![] };
    let mut rows: Vec<Row> = vec![];
    for ch in chs {
        let tile = (format!("{}  {}", ch.number, ch.name), ch.now.clone().unwrap_or_default(), Act::Live(ch.play.clone(), ch.name.clone()));
        match rows.iter_mut().find(|r| r.title == ch.source) {
            Some(r) => r.tiles.push(tile),
            None => rows.push(row(ch.source.clone(), 0, !rows.is_empty(), vec![tile])),
        }
    }
    rows
}

/// Continue: videos on this PC this profile left partway, newest first (History.continueItems).
fn continue_row(cfg: &crate::layout::RowConfig) -> Row {
    let limit = if cfg.max_tiles > 0 { cfg.max_tiles } else { 15 };
    let tiles = crate::player::in_progress()
        .into_iter()
        .filter(|(u, _)| !u.starts_with('/') || Path::new(u).exists())
        .take(limit)
        .map(|(u, ms)| {
            let name = Path::new(&u).file_stem().map(|s| clean_name(&s.to_string_lossy())).unwrap_or_else(|| u.clone());
            (name, format!("{} min in", ms / 60_000), Act::Play(u))
        })
        .collect();
    row(cfg.display_title(), 1, false, tiles)
}

/// Pinned items in order, with their names (for "Arrange pinned items").
pub fn pinned() -> Vec<(String, String)> {
    let all = apps();
    let arr = Arrangement::load();
    arr.pinned
        .iter()
        .map(|id| {
            let name = match id.strip_prefix("folder:") {
                Some(fid) => arr.folders.iter().find(|f| f.id == fid).map(|f| f.name.clone()).unwrap_or_else(|| "Removed folder".into()),
                None => all.iter().find(|a| &a.id == id).map(|a| a.name.clone()).unwrap_or_else(|| "Uninstalled app".into()),
            };
            (id.clone(), name)
        })
        .collect()
}

pub fn set_pinned(ids: Vec<String>) {
    let mut arr = Arrangement::load();
    arr.pinned = ids;
    arr.save();
}

/// The Apps tab: your apps and folders in your order, as a grid (rows without titles).
pub fn app_rows(columns: usize) -> Vec<Row> {
    let all = apps();
    let arr = Arrangement::load();
    let tiles: Vec<(String, String, Act)> = entries(&all, &arr).iter().map(Entry::tile).collect();
    tiles.chunks(columns.max(1)).map(|c| row("", 0, false, c.to_vec())).collect()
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
    // "Movies on USB and this PC" can be turned off in Set up Movies.
    let local = if crate::settings::flag("movies_local", true) { media_files("Videos", VIDEO) } else { vec![] };
    for f in local.into_iter().filter(|f| episode(&stem(f)).is_none()) {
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
    rows.extend(server_rows("movie"));
    rows
}

/// Rows from connected media servers (PlexRows), as poster rows; empty while they load.
pub fn server_rows(what: &str) -> Vec<Row> {
    crate::media::rows(what)
        .unwrap_or_default()
        .into_iter()
        .map(|r| {
            let square = r.items.iter().any(|i| matches!(i.kind.as_str(), "artist" | "album" | "track"));
            let tiles = r.items.into_iter().map(|i| (i.title.clone(), i.subtitle.clone(), Act::Media(i))).collect();
            row(r.title, if square { 2 } else { 1 }, true, tiles)
        })
        .collect()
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
        return server_rows("show");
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
    let mut rows = vec![row(format!("On USB and this PC \u{00b7} {n} shows"), 1, true, tiles)];
    rows.extend(server_rows("show"));
    rows
}

/// Music: songs by folder (album).
pub fn music_rows() -> Vec<Row> {
    let mut rows: Vec<Row> = Vec::new();
    // "Music on USB and this PC" can be turned off in Set up Music.
    let local = if crate::settings::flag("music_local", true) { media_files("Music", AUDIO) } else { vec![] };
    for f in local {
        let dir = f.parent().and_then(|p| p.file_name()).map(|s| s.to_string_lossy().to_string()).unwrap_or_default();
        let tile = (stem(&f), String::new(), Act::Play(f.to_string_lossy().to_string()));
        match rows.iter_mut().find(|r| r.title == dir) {
            Some(r) => r.tiles.push(tile),
            None => rows.push(row(dir, 0, true, vec![tile])),
        }
    }
    // Servers first, then this PC, as on Fire TV.
    let mut all = server_rows("artist");
    all.extend(rows);
    all
}

pub fn games_rows() -> Vec<Row> {
    let all = apps();
    let games: Vec<&App> = all.iter().filter(|a| a.categories.contains("Game")).collect();
    if games.is_empty() { vec![] } else { vec![row("Games and launchers", 0, true, app_tiles(&games))] }
}

fn read(p: &str) -> String {
    fs::read_to_string(p).unwrap_or_default()
}

static NET: std::sync::Mutex<Option<(std::time::Instant, u64, u64)>> = std::sync::Mutex::new(None);

fn kbps(v: f64) -> String {
    if v >= 1000.0 { format!("{:.1} Mbps", v / 1000.0) } else { format!("{} kbps", v as u64) }
}

/// Memory used and total, in MB.
fn memory() -> (u64, u64) {
    let mem = read("/proc/meminfo");
    let field = |k: &str| mem.lines().find(|l| l.starts_with(k)).and_then(|l| l.split_whitespace().nth(1)).and_then(|x| x.parse::<u64>().ok()).unwrap_or(0);
    let (total, avail) = (field("MemTotal:") / 1024, field("MemAvailable:") / 1024);
    (total.saturating_sub(avail), total)
}

/// Each core's clock in MHz and the highest the processor allows, from frequency scaling.
fn cpu_clocks() -> (Vec<u64>, u64) {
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
    (cores, max)
}

/// Download and upload speed in kbps since the last reading.
fn network() -> (f64, f64) {
    let (mut rx, mut tx) = (0u64, 0u64);
    for l in read("/proc/net/dev").lines().skip(2) {
        let Some((name, rest)) = l.split_once(':') else { continue };
        if name.trim() == "lo" { continue; }
        let f: Vec<u64> = rest.split_whitespace().filter_map(|x| x.parse().ok()).collect();
        if f.len() > 8 { rx += f[0]; tx += f[8]; }
    }
    let now = std::time::Instant::now();
    let mut g = NET.lock().unwrap();
    let speeds = match *g {
        Some((t, r, x)) => {
            let secs = now.duration_since(t).as_secs_f64().max(0.5);
            ((rx.saturating_sub(r)) as f64 * 8.0 / 1000.0 / secs, (tx.saturating_sub(x)) as f64 * 8.0 / 1000.0 / secs)
        }
        None => (0.0, 0.0),
    };
    *g = Some((now, rx, tx));
    speeds
}

/// The processor's temperature, if the PC reports one.
fn temperature() -> Option<f64> {
    let mut best: Option<f64> = None;
    for i in 0..16 {
        let base = format!("/sys/class/thermal/thermal_zone{i}");
        if !Path::new(&base).exists() { break; }
        let kind = read(&format!("{base}/type")).to_lowercase();
        let Ok(t) = read(&format!("{base}/temp")).trim().parse::<f64>() else { continue };
        if kind.contains("cpu") || kind.contains("x86_pkg") || kind.contains("soc") || best.is_none() {
            best = Some(t / 1000.0);
        }
    }
    best.filter(|t| *t > 0.0 && *t < 150.0)
}

/// The same System readout as Fire TV: memory, CPU clock, cores, network, storage, up time.
pub fn stats() -> Vec<crate::sheet::Item> {
    use crate::sheet::Item::*;
    let mut v = Vec::new();
    let (used, total) = memory();
    if total > 0 {
        let pct = used * 100 / total;
        v.push(Stat("Memory".into(), format!("{used} of {total} MB used ({pct}%)")));
        v.push(Meter(pct as f32 / 100.0, pct >= 85));
    }
    let (cores, max) = cpu_clocks();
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
    if let Some(t) = temperature() {
        v.push(Stat("Temperature".into(), format!("{t:.0} \u{b0}C")));
    }
    let (down, up) = network();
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

/// "Stats on screen" (StatsOverlay): RAM, CPU clock, temperature, network.
pub fn overlay_lines() -> Vec<String> {
    let mut v = Vec::new();
    let (used, total) = memory();
    if total > 0 {
        v.push(format!("RAM {}%  {used}/{total} MB", used * 100 / total));
    }
    let (cores, max) = cpu_clocks();
    v.push(if !cores.is_empty() && max > 0 { format!("CPU clock {}%", cores.iter().sum::<u64>() / cores.len() as u64 * 100 / max) } else { "CPU n/a".into() });
    if let Some(t) = temperature() {
        v.push(format!("{t:.0} \u{b0}C"));
    }
    let (down, up) = network();
    v.push(format!("\u{2193} {}  \u{2191} {}", kbps(down), kbps(up)));
    v
}

/// Asks shifttv-display to close every running app.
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

/// Watched videos (Shows.setWatched), one file or URL per line; each profile has its own.
fn watched_file() -> PathBuf {
    crate::settings::profile_file("watched")
}

pub fn is_watched(url: &str) -> bool {
    read(&watched_file().to_string_lossy()).lines().any(|l| l == url)
}

pub fn set_watched(url: &str, watched: bool) {
    let mut lines: Vec<String> = read(&watched_file().to_string_lossy()).lines().filter(|l| *l != url).map(String::from).collect();
    if watched {
        lines.push(url.replace('\n', " "));
    }
    let _ = fs::create_dir_all(crate::settings::dir());
    let _ = fs::write(watched_file(), lines.join("\n") + "\n");
}

/// A file name made readable: dots and underscores to spaces, release tags dropped.
pub fn clean_name(stem: &str) -> String {
    let (name, year) = movie_name(stem);
    if year.is_empty() { name } else { format!("{name} ({year})") }
}

/// Starts a program and collects it when it exits, so it doesn't linger as a zombie process.
pub fn detach(cmd: &mut Command) {
    if let Ok(mut c) = cmd.spawn() {
        std::thread::spawn(move || {
            let _ = c.wait();
        });
    }
}

/// Does what a tile says. Apps and players open full screen in front of Shift.
pub fn act(a: &Act) {
    match a {
        Act::Window(id) => tell_display(&format!("show {id}")),
        Act::App(a) => {
            let mut cmd = a.exec.clone();
            for code in ["%f", "%F", "%u", "%U", "%d", "%D", "%n", "%N", "%i", "%c", "%k", "%v", "%m"] {
                cmd = cmd.replace(code, "");
            }
            detach(Command::new("sh").arg("-c").arg(cmd.trim()));
        }
        Act::Folder(_) | Act::Media(_) => {}
        Act::Live(url, title) => {
            crate::player::play(crate::player::Play { url: url.clone(), title: title.clone(), start_ms: Some(0), fallback: None, subtitles: vec![], report: None, remember: false, album: None });
        }
        Act::Play(path) => {
            let title = Path::new(path).file_stem().map(|s| crate::data::clean_name(&s.to_string_lossy())).unwrap_or_default();
            crate::player::play(crate::player::Play::file(path, &title));
        }
    }
}

/// Pins or unpins a tile (an app id, or "folder:<id>") on Home.
pub fn toggle_pin(id: &str) {
    let mut arr = Arrangement::load();
    if let Some(i) = arr.pinned.iter().position(|x| x == id) {
        arr.pinned.remove(i);
    } else {
        arr.pinned.push(id.to_string());
    }
    arr.save();
}

pub fn is_pinned(id: &str) -> bool {
    Arrangement::load().pinned.iter().any(|x| x == id)
}

pub fn set_hidden(id: &str, hidden: bool) {
    let mut arr = Arrangement::load();
    arr.hidden.retain(|x| x != id);
    if hidden {
        arr.hidden.push(id.to_string());
        arr.pinned.retain(|x| x != id);
        arr.without_in_folders(id);
    }
    arr.save();
}
