//! The Shift app standard on Linux (docs/shifttv-apps.md, sections 1 to 3). Only apps that meet it
//! appear in Shift; ordinary desktop apps never do.
//!
//! A Shift app is a Flatpak that carries, inside its package:
//! - `share/shifttv/shifttv.json`: the manifest, with `schema` 1, its own Flatpak ID as `id`, a `name`,
//!   and a `tv` section promising `"remote": true` and `"fullscreen": true`;
//! - `share/shifttv/banner.png`: a 16:9 PNG tile picture, at least 640x360.
//!
//! Apps that don't qualify are left out, and the reason is written to Shift's log once, so developers
//! can see what to fix.

use std::{
    collections::{BTreeMap, HashSet},
    fs,
    path::{Path, PathBuf},
};

/// A Shift app found on this PC.
#[allow(dead_code)]
pub struct ShiftApp {
    pub id: String,
    pub name: String,
    pub exec: String,
    pub banner: PathBuf,
    pub categories: String,
    /// Works with a game controller by itself; otherwise the controller acts as a remote.
    pub controller: bool,
}

/// Every Shift app installed through Flatpak, system-wide and for this user.
pub fn installed() -> Vec<ShiftApp> {
    let home = std::env::var("HOME").unwrap_or_default();
    let roots = [PathBuf::from("/var/lib/flatpak"), PathBuf::from(format!("{home}/.local/share/flatpak"))];
    let mut out: Vec<ShiftApp> = Vec::new();
    for root in roots {
        let Ok(rd) = fs::read_dir(root.join("app")) else { continue };
        for e in rd.flatten() {
            let id = e.file_name().to_string_lossy().to_string();
            if out.iter().any(|a| a.id == id) {
                continue;
            }
            let files = e.path().join("current/active/files");
            let manifest = files.join("share/shifttv/shifttv.json");
            if !manifest.exists() {
                // Not a Shift app at all: nothing to report.
                continue;
            }
            match check(&root, &id, &files, &manifest) {
                Ok(a) => out.push(a),
                Err(why) => note(&format!("{id} is not shown in Shift TV: {why}")),
            }
        }
    }
    out.sort_by(|a, b| a.name.to_lowercase().cmp(&b.name.to_lowercase()));
    out
}

fn check(root: &Path, id: &str, files: &Path, manifest: &Path) -> Result<ShiftApp, String> {
    let text = fs::read_to_string(manifest).map_err(|_| "shifttv.json can't be read".to_string())?;
    let m = Json::parse(&text).ok_or("shifttv.json isn't valid JSON")?;
    if m.get("schema").and_then(Json::num) != Some(1.0) {
        return Err("shifttv.json needs \"schema\": 1".into());
    }
    if m.get("id").and_then(Json::str) != Some(id) {
        return Err(format!("shifttv.json's \"id\" must be the Flatpak ID, {id}"));
    }
    let name = m.get("name").and_then(Json::str).map(str::trim).filter(|n| !n.is_empty()).ok_or("shifttv.json needs a \"name\"")?;
    if let Some(p) = m.get("publisher").and_then(Json::str) {
        let reversed: Vec<&str> = p.split('.').rev().collect();
        if !id.starts_with(&(reversed.join(".") + ".")) {
            return Err(format!("its ID must start with {} because its publisher is {p}", reversed.join(".")));
        }
    }
    let tv = m.get("tv").ok_or("shifttv.json needs a \"tv\" section")?;
    if tv.get("remote").and_then(Json::bool) != Some(true) {
        return Err("shifttv.json must promise \"tv\": {\"remote\": true}, full use with a TV remote".into());
    }
    if tv.get("fullscreen").and_then(Json::bool) != Some(true) {
        return Err("shifttv.json must promise \"tv\": {\"fullscreen\": true}".into());
    }
    let banner = files.join("share/shifttv/banner.png");
    let (w, h) = png_size(&banner).ok_or("share/shifttv/banner.png is missing or isn't a PNG")?;
    if w < 640 || h < 360 || (w as i64 * 9 - h as i64 * 16).abs() > (w as i64 * 9) / 100 {
        return Err(format!("banner.png must be 16:9 and at least 640x360 (it's {w}x{h})"));
    }
    // Start it the way its desktop entry says; otherwise through Flatpak directly.
    let desktop = fs::read_to_string(root.join(format!("exports/share/applications/{id}.desktop"))).unwrap_or_default();
    let field = |k: &str| desktop.lines().find_map(|l| l.strip_prefix(k).and_then(|r| r.strip_prefix('=')).map(|v| v.trim().to_string()));
    Ok(ShiftApp {
        id: id.to_string(),
        name: name.to_string(),
        exec: field("Exec").unwrap_or_else(|| format!("flatpak run {id}")),
        banner,
        categories: field("Categories").unwrap_or_default(),
        controller: tv.get("controller").and_then(Json::bool) == Some(true),
    })
}

/// Width and height from a PNG's header.
fn png_size(p: &Path) -> Option<(u32, u32)> {
    use std::io::Read;
    let mut b = [0u8; 24];
    fs::File::open(p).ok()?.read_exact(&mut b).ok()?;
    if &b[..8] != b"\x89PNG\r\n\x1a\n" || &b[12..16] != b"IHDR" {
        return None;
    }
    Some((u32::from_be_bytes(b[16..20].try_into().ok()?), u32::from_be_bytes(b[20..24].try_into().ok()?)))
}

thread_local! {
    static NOTED: std::cell::RefCell<HashSet<String>> = Default::default();
}

/// Writes a message to the log the first time it comes up.
fn note(msg: &str) {
    NOTED.with(|n| {
        if n.borrow_mut().insert(msg.to_string()) {
            eprintln!("shifttv: {msg}");
        }
    });
}

/// Just enough JSON for manifests.
#[allow(dead_code)]
pub enum Json {
    Null,
    Bool(bool),
    Num(f64),
    Str(String),
    List(Vec<Json>),
    Obj(BTreeMap<String, Json>),
}

impl Json {
    pub fn parse(s: &str) -> Option<Json> {
        let mut p = Parser { s: s.as_bytes(), i: 0 };
        let v = p.value()?;
        p.ws();
        (p.i == p.s.len()).then_some(v)
    }
    pub fn get(&self, k: &str) -> Option<&Json> {
        match self {
            Json::Obj(m) => m.get(k),
            _ => None,
        }
    }
    pub fn str(&self) -> Option<&str> {
        match self {
            Json::Str(s) => Some(s),
            _ => None,
        }
    }
    pub fn num(&self) -> Option<f64> {
        match self {
            Json::Num(n) => Some(*n),
            _ => None,
        }
    }
    pub fn bool(&self) -> Option<bool> {
        match self {
            Json::Bool(b) => Some(*b),
            _ => None,
        }
    }
}

struct Parser<'a> {
    s: &'a [u8],
    i: usize,
}

impl Parser<'_> {
    fn ws(&mut self) {
        while self.i < self.s.len() && self.s[self.i].is_ascii_whitespace() {
            self.i += 1;
        }
    }
    fn eat(&mut self, lit: &str) -> bool {
        let ok = self.s[self.i..].starts_with(lit.as_bytes());
        if ok {
            self.i += lit.len();
        }
        ok
    }
    fn value(&mut self) -> Option<Json> {
        self.ws();
        match *self.s.get(self.i)? {
            b'{' => {
                self.i += 1;
                let mut m = BTreeMap::new();
                self.ws();
                if self.eat("}") {
                    return Some(Json::Obj(m));
                }
                loop {
                    self.ws();
                    let k = self.string()?;
                    self.ws();
                    if !self.eat(":") {
                        return None;
                    }
                    let v = self.value()?;
                    m.insert(k, v);
                    self.ws();
                    if self.eat("}") {
                        return Some(Json::Obj(m));
                    }
                    if !self.eat(",") {
                        return None;
                    }
                }
            }
            b'[' => {
                self.i += 1;
                let mut l = Vec::new();
                self.ws();
                if self.eat("]") {
                    return Some(Json::List(l));
                }
                loop {
                    l.push(self.value()?);
                    self.ws();
                    if self.eat("]") {
                        return Some(Json::List(l));
                    }
                    if !self.eat(",") {
                        return None;
                    }
                }
            }
            b'"' => self.string().map(Json::Str),
            b't' => self.eat("true").then_some(Json::Bool(true)),
            b'f' => self.eat("false").then_some(Json::Bool(false)),
            b'n' => self.eat("null").then_some(Json::Null),
            _ => {
                let start = self.i;
                while self.i < self.s.len() && matches!(self.s[self.i], b'-' | b'+' | b'.' | b'e' | b'E' | b'0'..=b'9') {
                    self.i += 1;
                }
                std::str::from_utf8(&self.s[start..self.i]).ok()?.parse().ok().map(Json::Num)
            }
        }
    }
    fn string(&mut self) -> Option<String> {
        if !self.eat("\"") {
            return None;
        }
        let mut out = String::new();
        loop {
            let c = *self.s.get(self.i)?;
            self.i += 1;
            match c {
                b'"' => return Some(out),
                b'\\' => {
                    let e = *self.s.get(self.i)?;
                    self.i += 1;
                    match e {
                        b'n' => out.push('\n'),
                        b't' => out.push('\t'),
                        b'r' => out.push('\r'),
                        b'b' | b'f' => {}
                        b'u' => {
                            let hex = std::str::from_utf8(self.s.get(self.i..self.i + 4)?).ok()?;
                            self.i += 4;
                            out.push(char::from_u32(u32::from_str_radix(hex, 16).ok()?).unwrap_or('\u{fffd}'));
                        }
                        other => out.push(other as char),
                    }
                }
                _ => {
                    // Copy the rest of a UTF-8 character as is.
                    let start = self.i - 1;
                    let len = match c {
                        0xf0..=0xff => 4,
                        0xe0..=0xef => 3,
                        0xc0..=0xdf => 2,
                        _ => 1,
                    };
                    self.i = start + len;
                    out.push_str(std::str::from_utf8(self.s.get(start..start + len)?).ok()?);
                }
            }
        }
    }
}
