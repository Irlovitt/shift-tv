//! Shift's own settings and profiles, saved on this PC only (Store.kt and ShiftState.kt on Fire TV),
//! in ~/.config/shifttv: `profiles` (one per line) and `settings` (key=value).

use std::{collections::BTreeMap, fs, path::PathBuf};

use crate::crypto;

/// Avatar colors, in Fire TV's order (AVATAR_COLORS).
pub const AVATAR_COLORS: [u32; 8] = [0x4F8CFF, 0xE5674B, 0x3FB68B, 0xE0A93B, 0xA06CF0, 0xE05C9A, 0x2FB5C9, 0x8A9AAB];

/// Profile pictures (PROFILE_ICONS); blank shows the first letter of the name.
pub const PROFILE_ICONS: [&str; 18] = [
    "", "\u{1F600}", "\u{1F60E}", "\u{1F916}", "\u{1F431}", "\u{1F436}", "\u{1F98A}", "\u{1F43C}", "\u{1F984}", "\u{1F409}", "\u{1F680}", "\u{26BD}", "\u{1F3AE}",
    "\u{1F3B8}", "\u{1F31F}", "\u{1F355}", "\u{1F451}", "\u{1F9B8}",
];

/// A person's profile. `locked` needs the parental PIN to switch to; `kids` needs it for settings and
/// home-screen changes.
#[derive(Clone, PartialEq)]
pub struct Profile {
    pub id: String,
    pub name: String,
    pub color: usize,
    pub icon: String,
    pub locked: bool,
    pub kids: bool,
}

impl Profile {
    /// What the circle shows: the picture, or the first letter.
    pub fn face(&self) -> String {
        if self.icon.is_empty() { self.name.chars().next().map(|c| c.to_uppercase().collect()).unwrap_or_default() } else { self.icon.clone() }
    }
    pub fn rgb(&self) -> u32 {
        AVATAR_COLORS[self.color % AVATAR_COLORS.len()]
    }
}

pub fn dir() -> PathBuf {
    let base = std::env::var("XDG_CONFIG_HOME")
        .map(PathBuf::from)
        .unwrap_or_else(|_| PathBuf::from(std::env::var("HOME").unwrap_or_default()).join(".config"));
    base.join("shifttv")
}

fn clean(s: &str) -> String {
    s.chars().filter(|c| !c.is_control()).collect::<String>().trim().to_string()
}

/// The first profile, named after the person's login like Shift's greeting.
fn default_profile() -> Profile {
    let user = std::env::var("USER").ok().filter(|u| !u.is_empty() && u != "root").unwrap_or_else(|| "Me".into());
    let mut c = user.chars();
    let name = c.next().map(|f| f.to_uppercase().collect::<String>() + c.as_str()).unwrap_or_else(|| "Me".into());
    Profile { id: "default".into(), name, color: 0, icon: String::new(), locked: false, kids: false }
}

pub fn profiles() -> Vec<Profile> {
    let text = fs::read_to_string(dir().join("profiles")).unwrap_or_default();
    let v: Vec<Profile> = text
        .lines()
        .filter_map(|l| {
            let f: Vec<&str> = l.split('\t').collect();
            (f.len() >= 6).then(|| Profile {
                id: f[0].into(),
                name: f[1].into(),
                color: f[2].parse().unwrap_or(0),
                icon: f[3].into(),
                locked: f[4] == "1",
                kids: f[5] == "1",
            })
        })
        .collect();
    if v.is_empty() { vec![default_profile()] } else { v }
}

fn save_profiles(v: &[Profile]) {
    let _ = fs::create_dir_all(dir());
    let text: String = v
        .iter()
        .map(|p| format!("{}\t{}\t{}\t{}\t{}\t{}\n", p.id, clean(&p.name), p.color, clean(&p.icon), p.locked as u8, p.kids as u8))
        .collect();
    let _ = fs::write(dir().join("profiles"), text);
}

fn settings() -> BTreeMap<String, String> {
    fs::read_to_string(dir().join("settings"))
        .unwrap_or_default()
        .lines()
        .filter_map(|l| l.split_once('=').map(|(k, v)| (k.to_string(), v.to_string())))
        .collect()
}

pub fn get(key: &str) -> Option<String> {
    settings().remove(key)
}

pub fn set(key: &str, value: Option<&str>) {
    let mut s = settings();
    match value {
        Some(v) => {
            s.insert(key.into(), clean(v));
        }
        None => {
            s.remove(key);
        }
    }
    let _ = fs::create_dir_all(dir());
    let text: String = s.iter().map(|(k, v)| format!("{k}={v}\n")).collect();
    let _ = fs::write(dir().join("settings"), text);
}

pub fn flag(key: &str, default: bool) -> bool {
    get(key).map(|v| v == "1").unwrap_or(default)
}

pub fn set_flag(key: &str, v: bool) {
    set(key, Some(if v { "1" } else { "0" }));
}

pub fn active_id() -> String {
    let all = profiles();
    let saved = get("active_profile");
    all.iter().find(|p| Some(&p.id) == saved.as_ref()).unwrap_or(&all[0]).id.clone()
}

pub fn active() -> Profile {
    let id = active_id();
    profiles().into_iter().find(|p| p.id == id).unwrap_or_else(default_profile)
}

pub fn update_profile(p: &Profile) {
    let mut all = profiles();
    for x in &mut all {
        if x.id == p.id {
            *x = p.clone();
        }
    }
    save_profiles(&all);
}

pub fn switch_profile(id: &str) {
    set("active_profile", Some(id));
}

pub fn add_profile(name: &str) {
    let mut all = profiles();
    let name = clean(name);
    let name = if name.is_empty() { format!("Profile {}", all.len() + 1) } else { name };
    let id = crypto::salt()[..8].to_string();
    all.push(Profile { id: id.clone(), name, color: all.len() % AVATAR_COLORS.len(), icon: String::new(), locked: false, kids: false });
    save_profiles(&all);
    switch_profile(&id);
}

/// Removes a profile, its home screen and what it was watching; Shift switches to the first one left.
pub fn remove_profile(id: &str) {
    let mut all = profiles();
    if all.len() <= 1 {
        return;
    }
    all.retain(|p| p.id != id);
    save_profiles(&all);
    let _ = fs::remove_file(home_file(id));
    let _ = fs::remove_file(dir().join(format!("layout-{id}")));
    // Its Continue (resume points) and watched marks go with it.
    for base in ["resume", "watched"] {
        let _ = fs::remove_file(if id == "default" { dir().join(base) } else { dir().join(format!("{base}-{id}")) });
    }
    switch_profile(&all[0].id);
}

/// A file the active profile keeps to itself (resume points, watched marks). The original profile
/// keeps the file name Shift TV used before, so nothing is lost on update.
pub fn profile_file(base: &str) -> PathBuf {
    let id = active_id();
    if id == "default" { dir().join(base) } else { dir().join(format!("{base}-{id}")) }
}

/// Where a profile's Home arrangement is saved. The first profile keeps the original file name.
pub fn home_file(id: &str) -> PathBuf {
    if id == "default" { dir().join("home") } else { dir().join(format!("home-{id}")) }
}

// Parental controls: one household PIN, stored only as a salted, slow hash.

pub fn has_pin() -> bool {
    get("parent_pin").is_some()
}

pub fn set_pin(pin: Option<&str>) {
    match pin {
        Some(p) => set("parent_pin", Some(&crypto::hash_pin(p))),
        None => set("parent_pin", None),
    }
}

pub fn check_pin(pin: &str) -> bool {
    match get("parent_pin") {
        Some(saved) => crypto::check_pin(pin, &saved),
        None => true,
    }
}
