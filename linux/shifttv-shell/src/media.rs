//! Media servers Shift browses and plays from (MediaServer.kt): Plex, Jellyfin and Emby, with
//! Navidrome for music. Server rows load in the background and are kept for a minute, so the screen
//! never waits on the network; DIRTY tells it to redraw when they arrive.

use std::{
    collections::HashMap,
    fs,
    io::Write,
    os::unix::fs::{OpenOptionsExt, PermissionsExt},
    path::PathBuf,
    sync::{
        atomic::{AtomicBool, Ordering},
        Mutex,
    },
    time::{Duration, Instant},
};

use crate::settings;

/// Something in a library: a movie, show, season, episode, artist, album or track (PlexItem).
#[derive(Clone, Default)]
pub struct Item {
    pub key: String,
    pub kind: String,
    pub title: String,
    pub subtitle: String,
    pub summary: Option<String>,
    pub year: Option<String>,
    pub thumb: Option<String>,
    pub duration_ms: u64,
    pub offset_ms: u64,
    pub watched: bool,
    pub part: Option<String>,
    pub grandparent_title: Option<String>,
    /// Subtitle files the server keeps: (address, language, format).
    pub subtitles: Vec<(String, String, String)>,
    /// "plex", "jellyfin", "emby" or "subsonic".
    pub server: String,
}

#[derive(Clone)]
pub struct Section {
    pub key: String,
    pub title: String,
    /// "movie", "show" or "artist".
    pub kind: String,
}

pub trait Server: Send + Sync {
    fn id(&self) -> &'static str;
    fn label(&self) -> &'static str;
    fn name(&self) -> Option<String>;
    fn connected(&self) -> bool;
    fn disconnect(&self);
    fn sections(&self) -> Vec<Section>;
    fn on_deck(&self) -> Vec<Item>;
    fn recently_added(&self, section: &str) -> Vec<Item>;
    fn all(&self, section: &str) -> Vec<Item>;
    fn children(&self, key: &str) -> Vec<Item>;
    fn image(&self, path: Option<&str>, w: u32, h: u32) -> Option<String>;
    fn direct_url(&self, item: &Item) -> Option<String>;
    fn transcode_url(&self, item: &Item) -> Option<String>;
    fn report_progress(&self, key: &str, pos_ms: u64, dur_ms: u64, state: &str);
    fn mark_watched(&self, key: &str);
    fn subtitle_url(&self, key: &str) -> Option<String>;
}

pub fn all() -> Vec<&'static dyn Server> {
    vec![&crate::plex::PLEX, &crate::jellyfin::JELLYFIN, &crate::jellyfin::EMBY, &crate::subsonic::SUBSONIC]
}

pub fn of(id: &str) -> &'static dyn Server {
    all().into_iter().find(|s| s.id() == id).unwrap_or(&crate::plex::PLEX)
}

pub fn connected() -> Vec<&'static dyn Server> {
    all().into_iter().filter(|s| s.connected()).collect()
}

// Sign-ins: ~/.config/shifttv/servers, readable by this user only.

fn store() -> PathBuf {
    settings::dir().join("servers")
}

pub fn get(key: &str) -> Option<String> {
    fs::read_to_string(store()).ok()?.lines().find_map(|l| l.split_once('=').filter(|(k, _)| *k == key).map(|(_, v)| v.to_string()))
}

pub fn set(key: &str, value: Option<&str>) {
    let mut lines: Vec<String> = fs::read_to_string(store()).unwrap_or_default().lines().filter(|l| !l.starts_with(&format!("{key}="))).map(String::from).collect();
    if let Some(v) = value {
        lines.push(format!("{key}={}", v.replace(['\n', '\r'], "")));
    }
    let _ = fs::create_dir_all(settings::dir());
    let _ = fs::write(store(), lines.join("\n") + "\n");
    let _ = fs::set_permissions(store(), fs::Permissions::from_mode(0o600));
}

/// A row of server items.
#[derive(Clone)]
pub struct RowData {
    pub title: String,
    pub items: Vec<Item>,
}

/// Set when server rows arrived and the screen should redraw.
pub static DIRTY: AtomicBool = AtomicBool::new(false);
type Cache = HashMap<String, (Instant, Option<Vec<RowData>>)>;
static CACHE: Mutex<Option<Cache>> = Mutex::new(None);

/// Rows for "home", "movie", "show", "artist" or "children:<server>:<key>": what's loaded so far
/// (None while the first load runs). Older than a minute, they reload in the background.
pub fn rows(what: &str) -> Option<Vec<RowData>> {
    let mut g = CACHE.lock().ok()?;
    let cache = g.get_or_insert_with(HashMap::new);
    let stale = cache.get(what).is_none_or(|(t, _)| t.elapsed() > Duration::from_secs(60));
    let current = cache.get(what).and_then(|(_, r)| r.clone());
    if stale {
        // Marked as fresh now, so only one load runs.
        cache.insert(what.to_string(), (Instant::now(), current.clone()));
        let what = what.to_string();
        std::thread::spawn(move || {
            let r = load(&what);
            if let Ok(mut g) = CACHE.lock() {
                g.get_or_insert_with(HashMap::new).insert(what, (Instant::now(), Some(r)));
            }
            DIRTY.store(true, Ordering::SeqCst);
        });
    }
    current
}

/// Forgets loaded rows (after connecting, disconnecting or watching something).
pub fn refresh() {
    if let Ok(mut g) = CACHE.lock() {
        *g = None;
    }
}

fn load(what: &str) -> Vec<RowData> {
    if let Some(rest) = what.strip_prefix("children:") {
        let (server, key) = rest.split_once(':').unwrap_or(("plex", rest));
        let srv = of(server);
        let kids = srv.children(key);
        // A show: each season's episodes as a row (PlexBrowse).
        if kids.iter().any(|k| k.kind == "season") {
            return kids.iter().filter(|k| k.kind == "season").map(|s| RowData { title: s.title.clone(), items: srv.children(&s.key) }).collect();
        }
        let title = if kids.iter().any(|k| k.kind == "album") { "Albums" } else { "Episodes" };
        return vec![RowData { title: title.into(), items: kids }];
    }
    let mut out = Vec::new();
    for srv in connected() {
        if what == "home" {
            let deck = srv.on_deck();
            if !deck.is_empty() {
                out.push(RowData { title: format!("Continue watching on {}", srv.label()), items: deck });
            }
            continue;
        }
        // PlexRows: On deck, then Recently added and everything for each matching library.
        let sections: Vec<Section> = srv.sections().into_iter().filter(|s| s.kind == what).collect();
        if what != "artist" {
            let deck: Vec<Item> = srv.on_deck().into_iter().filter(|i| (what == "movie" && i.kind == "movie") || (what == "show" && i.kind == "episode")).collect();
            if !deck.is_empty() {
                out.push(RowData { title: format!("Continue watching on {}", srv.label()), items: deck });
            }
        }
        for s in sections {
            let recent = srv.recently_added(&s.key);
            if !recent.is_empty() {
                out.push(RowData { title: format!("Recently added \u{b7} {}", s.title), items: recent });
            }
            let everything = srv.all(&s.key);
            if !everything.is_empty() {
                out.push(RowData { title: format!("{} \u{b7} {}", s.title, everything.len()), items: everything });
            }
        }
    }
    out
}

/// Progress and watched reports for the player.
pub struct Reporter {
    pub server: String,
    pub key: String,
}

impl crate::player::Report for Reporter {
    fn progress(&self, pos_ms: u64, dur_ms: u64, state: &str) {
        of(&self.server).report_progress(&self.key, pos_ms, dur_ms, state);
        if state == "stopped" {
            refresh();
        }
    }
    fn watched(&self) {
        of(&self.server).mark_watched(&self.key);
    }
}

/// Plays a movie or episode: the file directly, with the server's conversion as backup, resuming
/// where the server says unless `from_start` (VideoPlayerActivity.startPlex).
pub fn play(item: &Item, from_start: bool) -> bool {
    let srv = of(&item.server);
    let Some(url) = srv.direct_url(item) else { return false };
    crate::player::play(crate::player::Play {
        url,
        title: item.title.clone(),
        start_ms: Some(if from_start { 0 } else { item.offset_ms }),
        fallback: srv.transcode_url(&Item { offset_ms: if from_start { 0 } else { item.offset_ms }, ..item.clone() }),
        subtitles: item.subtitles.iter().filter_map(|(k, _, _)| srv.subtitle_url(k)).collect(),
        report: Some(std::sync::Arc::new(Reporter { server: item.server.clone(), key: item.key.clone() })),
        remember: false,
        album: None,
    });
    true
}

/// Plays an album's tracks in order (PlexOpen's album case), in the album player.
pub fn play_album(album: &Item) {
    let album = album.clone();
    std::thread::spawn(move || {
        let srv = of(&album.server);
        let mut list = String::from("#EXTM3U\n");
        let mut tracks = vec![];
        for t in srv.children(&album.key) {
            let Some(url) = srv.direct_url(&t) else { continue };
            // The player shows both; a unit separator can't be in either.
            let clean = |s: &str| s.replace(|c: char| c.is_control(), " ");
            let artist = if t.subtitle.is_empty() { &album.subtitle } else { &t.subtitle };
            list += &format!("#EXTINF:{},{}\u{1f}{}\n{url}\n", t.duration_ms / 1000, clean(&t.title), clean(artist));
            tracks.push(t.key);
        }
        if tracks.is_empty() {
            if let Ok(mut n) = crate::player::NOTE.lock() {
                *n = Some(format!("{} has no songs to play, or {} isn't answering.", album.title, srv.name().unwrap_or_else(|| srv.label().into())));
            }
            return;
        }
        // A playlist file only this user can read (the addresses carry the sign-in).
        let dir = std::env::var("XDG_RUNTIME_DIR").map(PathBuf::from).unwrap_or_else(|_| std::env::temp_dir());
        let file = dir.join("shifttv-album.m3u8");
        let _ = fs::remove_file(&file);
        let written = fs::OpenOptions::new().write(true).create_new(true).mode(0o600).open(&file).and_then(|mut f| f.write_all(list.as_bytes()));
        if written.is_err() {
            return;
        }
        let cover = srv.image(album.thumb.as_deref(), 600, 600).and_then(|u| crate::art::fetch(&u));
        crate::player::play(crate::player::Play {
            url: file.to_string_lossy().to_string(),
            title: album.title.clone(),
            start_ms: Some(0),
            fallback: None,
            subtitles: vec![],
            report: None,
            remember: false,
            album: Some(crate::player::Album { cover, server: album.server.clone(), tracks }),
        });
    });
}
