//! Jellyfin and Emby (Jellyfin.kt; they share most of their API). Sign in with Quick Connect
//! (Jellyfin) or a username and password. Only the access token is kept (in
//! ~/.config/shifttv/servers, readable by this user only); the password never is.

use std::net::UdpSocket;
use std::time::Duration;

use crate::{
    media::{self, Item, Section, Server},
    net,
    shiftapp::Json,
};

pub struct Jellyfin {
    pub id: &'static str,
    pub label: &'static str,
}

pub static JELLYFIN: Jellyfin = Jellyfin { id: "jellyfin", label: "Jellyfin" };
pub static EMBY: Jellyfin = Jellyfin { id: "emby", label: "Emby" };

/// A server found on the home network: (name, address).
pub type Found = (String, String);

fn s(m: &Json, k: &str) -> Option<String> {
    m.get(k).and_then(|v| match v {
        Json::Str(s) if !s.is_empty() => Some(s.clone()),
        Json::Num(n) => Some(format!("{}", *n as i64)),
        _ => None,
    })
}

fn n(m: &Json, k: &str) -> u64 {
    m.get(k).and_then(Json::num).unwrap_or(0.0).max(0.0) as u64
}

impl Jellyfin {
    fn key(&self, k: &str) -> String {
        format!("{}_{k}", self.id)
    }
    fn base(&self) -> Option<String> {
        media::get(&self.key("url"))
    }
    fn token(&self) -> Option<String> {
        media::get(&self.key("token"))
    }
    fn user(&self) -> Option<String> {
        media::get(&self.key("user"))
    }

    fn auth(&self, tok: Option<&str>) -> String {
        let device = media::get("plex_client_id").unwrap_or_else(|| {
            let id = crate::crypto::salt();
            media::set("plex_client_id", Some(&id));
            id
        });
        let mut a = format!("MediaBrowser Client=\"Shift TV\", Device=\"Linux PC\", DeviceId=\"{device}\", Version=\"{}\"", crate::updates::installed());
        if let Some(t) = tok {
            a += &format!(", Token=\"{t}\"");
        }
        a
    }

    fn call(&self, base: &str, path: &str, method: &str, body: Option<&str>, tok: Option<&str>, timeout: u32) -> Option<String> {
        let auth = self.auth(tok);
        let mut h: Vec<(&str, &str)> = vec![("Accept", "application/json"), ("Authorization", &auth), ("X-Emby-Authorization", &auth)];
        if let Some(t) = tok {
            h.push(("X-Emby-Token", t));
        }
        if body.is_some() {
            h.push(("Content-Type", "application/json"));
        }
        net::request(method, &format!("{}{path}", base.trim_end_matches('/')), &h, timeout, body)
    }

    fn get(&self, path: &str) -> Option<Json> {
        Json::parse(&self.call(&self.base()?, path, "GET", None, self.token().as_deref(), 15)?)
    }

    /// Asks the home network which servers of this kind are there (they answer on port 7359).
    pub fn discover(&self) -> Vec<Found> {
        let Ok(sock) = UdpSocket::bind("0.0.0.0:0") else { return vec![] };
        let _ = sock.set_broadcast(true);
        let _ = sock.set_read_timeout(Some(Duration::from_millis(1500)));
        let msg = if self.id == "emby" { "who is EmbyServer?" } else { "who is JellyfinServer?" };
        if sock.send_to(msg.as_bytes(), "255.255.255.255:7359").is_err() {
            return vec![];
        }
        let mut out: Vec<Found> = Vec::new();
        let mut buf = [0u8; 4096];
        for _ in 0..8 {
            let Ok((len, _)) = sock.recv_from(&mut buf) else { break };
            if let Some(j) = Json::parse(&String::from_utf8_lossy(&buf[..len])) {
                if let Some(addr) = s(&j, "Address") {
                    if !out.iter().any(|f| f.1 == addr) {
                        out.push((s(&j, "Name").unwrap_or_else(|| self.label.into()), addr));
                    }
                }
            }
        }
        out
    }

    /// Normalizes what was typed ("192.168.1.5" → "http://192.168.1.5:8096") and checks it answers:
    /// (address, server name).
    pub fn check(&self, typed: &str) -> Option<(String, String)> {
        let t = typed.trim().trim_end_matches('/');
        let with_scheme = if t.contains("://") { t.to_string() } else { format!("http://{t}") };
        let host = with_scheme.split("://").nth(1).unwrap_or("");
        let has_port = host.rsplit_once(':').is_some_and(|(_, p)| !p.is_empty() && p.chars().all(|c| c.is_ascii_digit()));
        let candidates = if has_port { vec![with_scheme.clone()] } else { vec![format!("{with_scheme}:8096"), with_scheme.clone()] };
        for base in candidates {
            for prefix in ["", "/emby", "/jellyfin"] {
                let b = format!("{base}{prefix}");
                if let Some(j) = self.call(&b, "/System/Info/Public", "GET", None, None, 5).and_then(|x| Json::parse(&x)) {
                    return Some((b, s(&j, "ServerName").unwrap_or_else(|| self.label.into())));
                }
            }
        }
        None
    }

    fn save(&self, base: &str, name: &str, auth: Option<String>) -> bool {
        let Some(j) = auth.and_then(|a| Json::parse(&a)) else { return false };
        let (Some(tok), Some(uid)) = (s(&j, "AccessToken"), j.get("User").and_then(|u| s(u, "Id"))) else { return false };
        media::set(&self.key("url"), Some(base));
        media::set(&self.key("name"), Some(name));
        media::set(&self.key("user"), Some(&uid));
        media::set(&self.key("token"), Some(&tok));
        media::refresh();
        true
    }

    pub fn sign_in(&self, base: &str, name: &str, username: &str, password: &str) -> bool {
        let body = format!("{{\"Username\":{},\"Pw\":{}}}", net::json_str(username), net::json_str(password));
        self.save(base, name, self.call(base, "/Users/AuthenticateByName", "POST", Some(&body), None, 15))
    }

    /// Starts Quick Connect: (secret, the code to approve in Jellyfin), or None if it's off.
    pub fn quick_connect_start(&self, base: &str) -> Option<(String, String)> {
        let r = self.call(base, "/QuickConnect/Initiate", "POST", None, None, 15).or_else(|| self.call(base, "/QuickConnect/Initiate", "GET", None, None, 15))?;
        let j = Json::parse(&r)?;
        Some((s(&j, "Secret")?, s(&j, "Code")?))
    }

    /// True once the code has been approved and sign-in finished.
    pub fn quick_connect_check(&self, base: &str, name: &str, secret: &str) -> bool {
        let Some(j) = self.call(base, &format!("/QuickConnect/Connect?secret={}", net::enc(secret)), "GET", None, None, 15).and_then(|r| Json::parse(&r)) else { return false };
        if j.get("Authenticated").and_then(Json::bool) != Some(true) {
            return false;
        }
        let body = format!("{{\"Secret\":{}}}", net::json_str(secret));
        self.save(base, name, self.call(base, "/Users/AuthenticateWithQuickConnect", "POST", Some(&body), None, 15))
    }

    fn map(&self, j: &Json) -> Item {
        let kind = match s(j, "Type").as_deref() {
            Some("Movie") => "movie".to_string(),
            Some("Series") => "show".into(),
            Some("Season") => "season".into(),
            Some("Episode") => "episode".into(),
            Some("MusicArtist") => "artist".into(),
            Some("MusicAlbum") => "album".into(),
            Some("Audio") => "track".into(),
            other => other.unwrap_or("").to_lowercase(),
        };
        let id = s(j, "Id").unwrap_or_default();
        let ud = j.get("UserData");
        let source = match j.get("MediaSources") {
            Some(Json::List(l)) => l.first().and_then(|x| s(x, "Id")),
            _ => None,
        }
        .unwrap_or_else(|| id.clone());
        let subtitles = match j.get("MediaStreams") {
            Some(Json::List(st)) => st
                .iter()
                .filter(|x| s(x, "Type").as_deref() == Some("Subtitle") && x.get("IsExternal").and_then(Json::bool) == Some(true))
                .map(|x| {
                    let codec = s(x, "Codec").map(|c| if c == "subrip" { "srt".to_string() } else { c }).unwrap_or_else(|| "srt".into());
                    (format!("/Videos/{id}/{source}/Subtitles/{}/Stream.{codec}", n(x, "Index")), s(x, "Language").unwrap_or_else(|| "und".into()), codec)
                })
                .collect(),
            _ => vec![],
        };
        let year = s(j, "ProductionYear").filter(|y| y != "0");
        Item {
            subtitle: match kind.as_str() {
                "episode" => format!("{} \u{b7} S{} E{}", s(j, "SeriesName").unwrap_or_default(), n(j, "ParentIndexNumber"), n(j, "IndexNumber")),
                "album" => s(j, "AlbumArtist").unwrap_or_default(),
                _ => year.clone().unwrap_or_default(),
            },
            title: s(j, "Name").unwrap_or_default(),
            summary: s(j, "Overview"),
            year,
            thumb: Some(if kind == "episode" { s(j, "SeriesId").unwrap_or_else(|| id.clone()) } else { id.clone() }),
            duration_ms: n(j, "RunTimeTicks") / 10_000,
            offset_ms: ud.map(|u| n(u, "PlaybackPositionTicks")).unwrap_or(0) / 10_000,
            watched: ud.and_then(|u| u.get("Played")).and_then(Json::bool) == Some(true),
            part: Some(id.clone()),
            grandparent_title: s(j, "SeriesName"),
            subtitles,
            server: self.id.into(),
            key: id,
            kind,
        }
    }

    fn list(&self, j: Option<Json>) -> Vec<Item> {
        match j {
            Some(Json::List(l)) => l.iter().map(|x| self.map(x)).collect(),
            Some(o) => match o.get("Items") {
                Some(Json::List(l)) => l.iter().map(|x| self.map(x)).collect(),
                _ => vec![],
            },
            None => vec![],
        }
    }
}

const FIELDS: &str = "Fields=Overview,ProductionYear,MediaStreams,MediaSources&EnableImageTypes=Primary,Backdrop";

impl Server for Jellyfin {
    fn id(&self) -> &'static str {
        self.id
    }
    fn label(&self) -> &'static str {
        self.label
    }
    fn name(&self) -> Option<String> {
        media::get(&self.key("name"))
    }
    fn connected(&self) -> bool {
        self.base().is_some() && self.user().is_some() && self.token().is_some()
    }
    fn disconnect(&self) {
        for k in ["url", "name", "user", "token"] {
            media::set(&self.key(k), None);
        }
        media::refresh();
    }
    fn sections(&self) -> Vec<Section> {
        let Some(Json::List(items)) = self.get(&format!("/Users/{}/Views", self.user().unwrap_or_default())).and_then(|j| match j {
            Json::Obj(mut o) => o.remove("Items"),
            _ => None,
        }) else {
            return vec![];
        };
        items
            .iter()
            .filter_map(|v| {
                let kind = match s(v, "CollectionType")?.as_str() {
                    "movies" => "movie",
                    "tvshows" => "show",
                    "music" => "artist",
                    _ => return None,
                };
                Some(Section { key: s(v, "Id")?, title: s(v, "Name").unwrap_or_default(), kind: kind.into() })
            })
            .collect()
    }
    fn on_deck(&self) -> Vec<Item> {
        let u = self.user().unwrap_or_default();
        let mut out = self.list(self.get(&format!("/Users/{u}/Items/Resume?Limit=20&MediaTypes=Video&{FIELDS}")));
        for i in self.list(self.get(&format!("/Shows/NextUp?UserId={u}&Limit=20&{FIELDS}"))) {
            if !out.iter().any(|x| x.key == i.key) {
                out.push(i);
            }
        }
        out
    }
    fn recently_added(&self, section: &str) -> Vec<Item> {
        self.list(self.get(&format!("/Users/{}/Items/Latest?ParentId={section}&Limit=30&{FIELDS}", self.user().unwrap_or_default())))
    }
    fn all(&self, section: &str) -> Vec<Item> {
        self.list(self.get(&format!(
            "/Users/{}/Items?ParentId={section}&Recursive=true&IncludeItemTypes=Movie,Series,MusicAlbum&SortBy=SortName&Limit=500&{FIELDS}",
            self.user().unwrap_or_default()
        )))
    }
    fn children(&self, key: &str) -> Vec<Item> {
        let u = self.user().unwrap_or_default();
        let parent = self.get(&format!("/Users/{u}/Items/{key}")).map(|j| self.map(&j));
        let path = match parent.map(|p| p.kind).as_deref() {
            Some("show") => format!("/Shows/{key}/Seasons?UserId={u}&{FIELDS}"),
            Some("season") => format!("/Users/{u}/Items?ParentId={key}&SortBy=IndexNumber&{FIELDS}"),
            Some("artist") => format!("/Users/{u}/Items?ArtistIds={key}&IncludeItemTypes=MusicAlbum&Recursive=true&SortBy=ProductionYear,SortName&{FIELDS}"),
            _ => format!("/Users/{u}/Items?ParentId={key}&SortBy=ParentIndexNumber,IndexNumber,SortName&{FIELDS}"),
        };
        self.list(self.get(&path))
    }
    fn image(&self, path: Option<&str>, w: u32, h: u32) -> Option<String> {
        let p = path?;
        let (item, kind) = p.split_once('|').unwrap_or((p, "Primary"));
        Some(format!("{}/Items/{item}/Images/{kind}?maxWidth={w}&maxHeight={h}&quality=90", self.base()?))
    }
    fn direct_url(&self, item: &Item) -> Option<String> {
        let kind = if item.kind == "track" { "Audio" } else { "Videos" };
        Some(format!("{}/{kind}/{}/stream?static=true&api_key={}", self.base()?, item.key, self.token()?))
    }
    fn transcode_url(&self, item: &Item) -> Option<String> {
        let device = media::get("plex_client_id").unwrap_or_default();
        Some(format!(
            "{}/Videos/{}/master.m3u8?MediaSourceId={}&DeviceId={}&VideoCodec=h264,hevc&AudioCodec=aac,ac3,eac3&MaxStreamingBitrate=40000000&api_key={}",
            self.base()?,
            item.key,
            item.key,
            net::enc(&device),
            self.token()?
        ))
    }
    fn report_progress(&self, key: &str, pos_ms: u64, _dur_ms: u64, state: &str) {
        let Some(base) = self.base() else { return };
        let body = format!("{{\"ItemId\":{},\"PositionTicks\":{},\"IsPaused\":{}}}", net::json_str(key), pos_ms * 10_000, state == "paused");
        let path = if state == "stopped" { "/Sessions/Playing/Stopped" } else { "/Sessions/Playing/Progress" };
        self.call(&base, path, "POST", Some(&body), self.token().as_deref(), 5);
    }
    fn mark_watched(&self, key: &str) {
        if let Some(base) = self.base() {
            self.call(&base, &format!("/Users/{}/PlayedItems/{key}", self.user().unwrap_or_default()), "POST", None, self.token().as_deref(), 5);
        }
    }
    fn subtitle_url(&self, key: &str) -> Option<String> {
        Some(format!("{}{key}?api_key={}", self.base()?, self.token()?))
    }
}
