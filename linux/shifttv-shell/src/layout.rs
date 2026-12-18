//! A profile's Home screen: row order and settings, and the featured banner (HomeLayout.kt).
//! Saved per profile in ~/.config/shifttv/layout-<profile>. Pinned items live in the profile's
//! arrangement (data.rs), in the order shown.

use std::fs;

use crate::settings;

/// Rows Shift TV knows about. Linux adds Running (apps open on this PC). Each profile orders,
/// hides, renames and sizes them for itself.
pub const ROW_TITLES: [(&str, &str); 5] = [
    ("pinned", "Pinned"),
    ("apps", "Your apps"),
    ("running", "Running"),
    ("continue", "Continue"),
    ("servers", "Continue watching on your servers"),
];

/// What a row holds, for the Home editor.
pub fn about(id: &str) -> Option<&'static str> {
    match id {
        "continue" => Some("What this profile was watching"),
        "servers" => Some("One row per connected Plex, Jellyfin or Emby server"),
        _ => None,
    }
}

const TILE_STEPS: [usize; 4] = [0, 6, 12, 20];

/// One row on Home. `max_tiles` of 0 shows every tile.
#[derive(Clone, PartialEq)]
pub struct RowConfig {
    pub id: String,
    pub visible: bool,
    pub title: Option<String>,
    pub max_tiles: usize,
}

#[derive(Clone, PartialEq)]
pub struct HomeLayout {
    pub rows: Vec<RowConfig>,
    pub banner_on: bool,
}

impl Default for HomeLayout {
    fn default() -> Self {
        HomeLayout { rows: ROW_TITLES.iter().map(|(id, _)| RowConfig { id: id.to_string(), visible: true, title: None, max_tiles: 0 }).collect(), banner_on: true }
    }
}

impl RowConfig {
    pub fn display_title(&self) -> String {
        self.title.clone().unwrap_or_else(|| ROW_TITLES.iter().find(|r| r.0 == self.id).map(|r| r.1.to_string()).unwrap_or_else(|| self.id.clone()))
    }
    pub fn tiles_label(&self) -> String {
        if self.max_tiles == 0 { "all tiles".into() } else { format!("{} tiles", self.max_tiles) }
    }
}

fn file() -> std::path::PathBuf {
    settings::dir().join(format!("layout-{}", settings::active_id()))
}

/// The active profile's layout, with rows Shift learned about since it was saved added at the end.
pub fn load() -> HomeLayout {
    let mut l = HomeLayout { rows: Vec::new(), banner_on: true };
    for line in fs::read_to_string(file()).unwrap_or_default().lines() {
        if let Some(v) = line.strip_prefix("banner=") {
            l.banner_on = v == "1";
        } else if let Some(v) = line.strip_prefix("row=") {
            let f: Vec<&str> = v.split('\t').collect();
            if f.len() >= 3 && ROW_TITLES.iter().any(|r| r.0 == f[0]) && !l.rows.iter().any(|r| r.id == f[0]) {
                let title = f.get(3).map(|t| t.to_string()).filter(|t| !t.is_empty());
                l.rows.push(RowConfig { id: f[0].into(), visible: f[1] == "1", max_tiles: f[2].parse().unwrap_or(0), title });
            }
        }
    }
    for (id, _) in ROW_TITLES {
        if !l.rows.iter().any(|r| r.id == id) {
            l.rows.push(RowConfig { id: id.into(), visible: true, title: None, max_tiles: 0 });
        }
    }
    l
}

pub fn save(l: &HomeLayout) {
    let _ = fs::create_dir_all(settings::dir());
    let mut out = format!("banner={}\n", l.banner_on as u8);
    for r in &l.rows {
        let title: String = r.title.clone().unwrap_or_default().chars().filter(|c| !c.is_control()).collect();
        out += &format!("row={}\t{}\t{}\t{}\n", r.id, r.visible as u8, r.max_tiles, title);
    }
    let _ = fs::write(file(), out);
}

impl HomeLayout {
    fn row(&mut self, id: &str) -> Option<&mut RowConfig> {
        self.rows.iter_mut().find(|r| r.id == id)
    }
    pub fn move_row(&mut self, id: &str, delta: i32) {
        if let Some(from) = self.rows.iter().position(|r| r.id == id) {
            let to = (from as i32 + delta).clamp(0, self.rows.len() as i32 - 1) as usize;
            let r = self.rows.remove(from);
            self.rows.insert(to, r);
        }
    }
    pub fn toggle_row(&mut self, id: &str) {
        if let Some(r) = self.row(id) {
            r.visible = !r.visible;
        }
    }
    pub fn rename_row(&mut self, id: &str, name: &str) {
        if let Some(r) = self.row(id) {
            let n = name.trim();
            r.title = (!n.is_empty()).then(|| n.to_string());
        }
    }
    pub fn cycle_tiles(&mut self, id: &str) {
        if let Some(r) = self.row(id) {
            let i = TILE_STEPS.iter().position(|s| *s == r.max_tiles).unwrap_or(0);
            r.max_tiles = TILE_STEPS[(i + 1) % TILE_STEPS.len()];
        }
    }
}
