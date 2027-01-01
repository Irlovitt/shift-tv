//! Posters and pictures from servers, saved in ~/.cache/shifttv/art so they load once. Downloads run in
//! the background (four at a time); the tile shows its title until the picture arrives, and the
//! screen redraws when pictures land (DIRTY).

use std::{
    collections::HashSet,
    path::PathBuf,
    sync::{
        atomic::{AtomicBool, AtomicUsize, Ordering},
        Mutex,
    },
};

/// Set when a new picture arrived and the screen should redraw.
pub static DIRTY: AtomicBool = AtomicBool::new(false);
static LOADING: Mutex<Option<HashSet<String>>> = Mutex::new(None);
static RUNNING: AtomicUsize = AtomicUsize::new(0);
static QUEUE: Mutex<Vec<(String, PathBuf)>> = Mutex::new(Vec::new());

fn dir() -> PathBuf {
    let base = std::env::var("XDG_CACHE_HOME").map(PathBuf::from).unwrap_or_else(|_| PathBuf::from(std::env::var("HOME").unwrap_or_default()).join(".cache"));
    base.join("shifttv").join("art")
}

/// The cache file for a picture's address: named by the address's SHA-256 (tokens never in names).
fn file_for(url: &str) -> PathBuf {
    // Plex tokens change per sign-in; the picture doesn't, so they're left out of the name.
    let stable: String = url.split('&').filter(|p| !p.starts_with("X-Plex-Token=") && !p.starts_with("api_key=")).collect::<Vec<_>>().join("&");
    dir().join(format!("{}.img", &crate::crypto::hex(&crate::crypto::sha256(stable.as_bytes()))[..32]))
}

/// The picture's file if it's here; otherwise it's fetched in the background and None for now.
pub fn get(url: &str) -> Option<PathBuf> {
    let f = file_for(url);
    if f.exists() {
        return Some(f);
    }
    {
        let mut g = LOADING.lock().ok()?;
        let set = g.get_or_insert_with(HashSet::new);
        if !set.insert(url.to_string()) {
            return None;
        }
    }
    QUEUE.lock().ok()?.push((url.to_string(), f));
    pump();
    None
}

/// The picture's file, fetched now if need be. Blocks: not for the UI thread.
pub fn fetch(url: &str) -> Option<PathBuf> {
    let f = file_for(url);
    let _ = std::fs::create_dir_all(dir());
    (f.exists() || crate::net::download(url, &f, 10)).then_some(f)
}

fn pump() {
    while RUNNING.load(Ordering::SeqCst) < 4 {
        let Some((url, f)) = QUEUE.lock().ok().and_then(|mut q| q.pop()) else { return };
        RUNNING.fetch_add(1, Ordering::SeqCst);
        std::thread::spawn(move || {
            let _ = std::fs::create_dir_all(dir());
            if crate::net::download(&url, &f, 20) {
                DIRTY.store(true, Ordering::SeqCst);
            }
            RUNNING.fetch_sub(1, Ordering::SeqCst);
            pump();
        });
    }
}

/// Clears saved pictures (Data and storage).
#[allow(dead_code)]
pub fn clear() {
    let _ = std::fs::remove_dir_all(dir());
}
