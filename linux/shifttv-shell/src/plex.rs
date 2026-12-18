//! Plex (Plex.kt): sign in with a code at plex.tv/link, pick a server, then browse and play. The
//! sign-in is kept in ~/.config/shifttv/servers, readable by this user only.

use crate::{
    media::{self, Item, Section, Server},
    net,
    shiftapp::Json,
};

pub struct Plex;
pub static PLEX: Plex = Plex;

const PRODUCT: &str = "Shift TV";

fn client_id() -> String {
    media::get("plex_client_id").unwrap_or_else(|| {
        let id = crate::crypto::salt();
        media::set("plex_client_id", Some(&id));
        id
    })
}

fn token() -> Option<String> {
    media::get("plex_token")
}
fn base() -> Option<String> {
    media::get("plex_server_uri")
}
fn server_token() -> Option<String> {
    media::get("plex_server_token").or_else(token)
}

fn request(method: &str, url: &str, tok: Option<&str>, timeout: u32) -> Option<String> {
    let id = client_id();
    let version = crate::updates::installed().to_string();
    let mut h: Vec<(&str, &str)> = vec![
        ("Accept", "application/json"),
        ("X-Plex-Product", PRODUCT),
        ("X-Plex-Version", &version),
        ("X-Plex-Client-Identifier", &id),
        ("X-Plex-Platform", "Linux"),
        ("X-Plex-Device", "PC"),
        ("X-Plex-Device-Name", "Shift TV"),
    ];
    if let Some(t) = tok {
        h.push(("X-Plex-Token", t));
    }
    net::request(method, url, &h, timeout, None)
}

/// Starts sign-in: (pin id, the 4-character code for plex.tv/link).
pub fn start_sign_in() -> Option<(u64, String)> {
    let j = Json::parse(&request("POST", "https://plex.tv/api/v2/pins?strong=false", None, 15)?)?;
    Some((j.get("id")?.num()? as u64, j.get("code")?.str()?.to_string()))
}

/// True once the code has been entered at plex.tv/link (the account token is saved).
pub fn check_sign_in(pin: u64) -> bool {
    let Some(j) = request("GET", &format!("https://plex.tv/api/v2/pins/{pin}"), None, 15).and_then(|b| Json::parse(&b)) else { return false };
    match j.get("authToken").and_then(Json::str).filter(|t| !t.is_empty()) {
        Some(t) => {
            media::set("plex_token", Some(t));
            true
        }
        None => false,
    }
}

/// A Plex Media Server on the account, with addresses to try (local first).
#[derive(Clone)]
pub struct PlexServer {
    pub name: String,
    pub token: String,
    pub uris: Vec<String>,
}

pub fn servers() -> Vec<PlexServer> {
    let Some(tok) = token() else { return vec![] };
    let Some(Json::List(list)) = request("GET", "https://plex.tv/api/v2/resources?includeHttps=1&includeRelay=1", Some(&tok), 15).and_then(|b| Json::parse(&b)) else { return vec![] };
    list.iter()
        .filter(|r| r.get("provides").and_then(Json::str).unwrap_or("").contains("server"))
        .map(|r| {
            let mut conns: Vec<(u8, String)> = match r.get("connections") {
                Some(Json::List(c)) => c
                    .iter()
                    .filter_map(|c| {
                        let rank = if c.get("local").and_then(Json::bool) == Some(true) { 0 } else { 2 } + if c.get("relay").and_then(Json::bool) == Some(true) { 1 } else { 0 };
                        Some((rank, c.get("uri")?.str()?.to_string()))
                    })
                    .collect(),
                _ => vec![],
            };
            conns.sort_by_key(|c| c.0);
            PlexServer {
                name: r.get("name").and_then(Json::str).unwrap_or("Plex").to_string(),
                token: r.get("accessToken").and_then(Json::str).filter(|t| !t.is_empty()).map(String::from).unwrap_or_else(|| tok.clone()),
                uris: conns.into_iter().map(|c| c.1).collect(),
            }
        })
        .collect()
}

/// Uses the first address of the server that answers. False if none do.
pub fn choose(s: &PlexServer) -> bool {
    let Some(uri) = s.uris.iter().find(|u| request("GET", &format!("{u}/identity"), Some(&s.token), 5).is_some()) else { return false };
    media::set("plex_server_uri", Some(uri));
    media::set("plex_server_name", Some(&s.name));
    media::set("plex_server_token", Some(&s.token));
    media::refresh();
    true
}

fn get(path: &str) -> Option<Json> {
    let b = request("GET", &format!("{}{path}", base()?), server_token().as_deref(), 15)?;
    let j = Json::parse(&b)?;
    match j {
        Json::Obj(mut m) => m.remove("MediaContainer"),
        _ => None,
    }
}

fn s(m: &Json, k: &str) -> Option<String> {
    m.get(k).and_then(|v| match v {
        Json::Str(s) if !s.is_empty() => Some(s.clone()),
        Json::Num(n) => Some(format!("{}", *n as i64)),
        _ => None,
    })
}

fn n(m: &Json, k: &str) -> u64 {
    m.get(k).and_then(Json::num).unwrap_or(0.0) as u64
}

fn items(mc: Option<Json>) -> Vec<Item> {
    let Some(Json::List(list)) = mc.as_ref().and_then(|m| m.get("Metadata")) else { return vec![] };
    list.iter()
        .map(|m| {
            let part = match m.get("Media") {
                Some(Json::List(media)) => match media.first().and_then(|x| x.get("Part")) {
                    Some(Json::List(parts)) => parts.first(),
                    _ => None,
                },
                _ => None,
            };
            let kind = s(m, "type").unwrap_or_default();
            let subtitle = match kind.as_str() {
                "episode" => format!("{} \u{b7} S{} E{}", s(m, "grandparentTitle").unwrap_or_default(), n(m, "parentIndex"), n(m, "index")),
                "season" | "album" => s(m, "parentTitle").unwrap_or_default(),
                "track" => s(m, "grandparentTitle").unwrap_or_default(),
                _ => s(m, "year").unwrap_or_default(),
            };
            let subtitles = match part.and_then(|p| p.get("Stream")) {
                Some(Json::List(st)) => st
                    .iter()
                    .filter(|x| n(x, "streamType") == 3)
                    .filter_map(|x| Some((s(x, "key")?, s(x, "languageCode").or_else(|| s(x, "language")).unwrap_or_else(|| "und".into()), s(x, "codec").unwrap_or_default())))
                    .collect(),
                _ => vec![],
            };
            Item {
                key: s(m, "ratingKey").unwrap_or_default(),
                title: s(m, "title").unwrap_or_default(),
                subtitle,
                summary: s(m, "summary"),
                year: s(m, "year"),
                thumb: if kind == "episode" { s(m, "grandparentThumb").or_else(|| s(m, "thumb")) } else { s(m, "thumb") },
                duration_ms: n(m, "duration"),
                offset_ms: n(m, "viewOffset"),
                watched: n(m, "viewCount") > 0,
                part: part.and_then(|p| s(p, "key")),
                grandparent_title: s(m, "grandparentTitle"),
                subtitles,
                server: "plex".into(),
                kind,
            }
        })
        .collect()
}

impl Server for Plex {
    fn id(&self) -> &'static str {
        "plex"
    }
    fn label(&self) -> &'static str {
        "Plex"
    }
    fn name(&self) -> Option<String> {
        media::get("plex_server_name")
    }
    fn connected(&self) -> bool {
        base().is_some() && server_token().is_some()
    }
    fn disconnect(&self) {
        for k in ["plex_token", "plex_server_uri", "plex_server_name", "plex_server_token"] {
            media::set(k, None);
        }
        media::refresh();
    }
    fn sections(&self) -> Vec<Section> {
        let Some(Json::List(dirs)) = get("/library/sections").and_then(|m| match m {
            Json::Obj(mut o) => o.remove("Directory"),
            _ => None,
        }) else {
            return vec![];
        };
        dirs.iter().filter_map(|d| Some(Section { key: s(d, "key")?, title: s(d, "title").unwrap_or_default(), kind: s(d, "type").unwrap_or_default() })).collect()
    }
    fn on_deck(&self) -> Vec<Item> {
        items(get("/library/onDeck"))
    }
    fn recently_added(&self, section: &str) -> Vec<Item> {
        items(get(&format!("/library/sections/{section}/recentlyAdded?X-Plex-Container-Start=0&X-Plex-Container-Size=30")))
    }
    fn all(&self, section: &str) -> Vec<Item> {
        items(get(&format!("/library/sections/{section}/all")))
    }
    fn children(&self, key: &str) -> Vec<Item> {
        items(get(&format!("/library/metadata/{key}/children")))
    }
    /// A small picture through the server's image resizer, so it loads fast.
    fn image(&self, path: Option<&str>, w: u32, h: u32) -> Option<String> {
        Some(format!("{}/photo/:/transcode?width={w}&height={h}&minSize=1&upscale=1&url={}&X-Plex-Token={}", base()?, net::enc(path?), server_token()?))
    }
    fn direct_url(&self, item: &Item) -> Option<String> {
        Some(format!("{}{}?X-Plex-Token={}", base()?, item.part.as_ref()?, server_token()?))
    }
    /// The server converts the video to a stream the PC can play, for files it can't play directly.
    fn transcode_url(&self, item: &Item) -> Option<String> {
        let id = client_id();
        let q = [
            ("path", format!("/library/metadata/{}", item.key)),
            ("protocol", "hls".into()),
            ("mediaIndex", "0".into()),
            ("partIndex", "0".into()),
            ("directPlay", "0".into()),
            ("directStream", "1".into()),
            ("fastSeek", "1".into()),
            ("offset", (item.offset_ms / 1000).to_string()),
            ("X-Plex-Token", server_token()?),
            ("X-Plex-Client-Identifier", id.clone()),
            ("X-Plex-Product", PRODUCT.into()),
            ("X-Plex-Platform", "Linux".into()),
            ("session", id),
        ]
        .iter()
        .map(|(k, v)| format!("{k}={}", net::enc(v)))
        .collect::<Vec<_>>()
        .join("&");
        Some(format!("{}/video/:/transcode/universal/start.m3u8?{q}", base()?))
    }
    /// Tells Plex where playback is, so resume points match the Plex apps.
    fn report_progress(&self, key: &str, pos_ms: u64, dur_ms: u64, state: &str) {
        if let Some(b) = base() {
            request("GET", &format!("{b}/:/timeline?ratingKey={key}&key=%2Flibrary%2Fmetadata%2F{key}&state={state}&time={pos_ms}&duration={dur_ms}"), server_token().as_deref(), 5);
        }
    }
    fn mark_watched(&self, key: &str) {
        if let Some(b) = base() {
            request("GET", &format!("{b}/:/scrobble?identifier=com.plexapp.plugins.library&key={key}"), server_token().as_deref(), 5);
        }
    }
    fn subtitle_url(&self, key: &str) -> Option<String> {
        Some(format!("{}{key}{}X-Plex-Token={}", base()?, if key.contains('?') { '&' } else { '?' }, server_token()?))
    }
}
