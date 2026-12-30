//! Navidrome, gonic, Airsonic and other Subsonic-compatible music servers (Subsonic.kt).
//!
//! Subsonic signs requests with md5(password + salt), where the app picks the salt. Shift TV makes one
//! salt when you sign in and keeps only the result, so the password itself is never saved. (Fire TV
//! keeps the password, encrypted, and makes a new salt for every request.)

use crate::{
    crypto,
    media::{self, Item, Section, Server},
    net,
    shiftapp::Json,
};

pub struct Subsonic;
pub static SUBSONIC: Subsonic = Subsonic;

/// The error codes that matter here (subsonic.org/pages/api.jsp, and OpenSubsonic's additions).
const WRONG_PASSWORD: i64 = 40;
const NO_TOKENS: [i64; 2] = [41, 42];

fn s(m: &Json, k: &str) -> Option<String> {
    m.get(k).and_then(|v| match v {
        Json::Str(s) if !s.is_empty() => Some(s.clone()),
        Json::Num(n) => Some(format!("{}", *n as i64)),
        _ => None,
    })
}

fn list<'a>(m: &'a Json, k: &str) -> &'a [Json] {
    match m.get(k) {
        Some(Json::List(l)) => l,
        _ => &[],
    }
}

fn auth(user: &str, salt: &str, token: &str) -> String {
    format!("u={}&t={token}&s={salt}&v=1.16.1&c=ShiftTV&f=json", net::enc(user))
}

/// The reply inside "subsonic-response", or the server's error code. None if it isn't a Subsonic reply.
fn reply(text: &str) -> Option<Result<Json, i64>> {
    let Json::Obj(mut o) = Json::parse(text)? else { return None };
    let r = o.remove("subsonic-response")?;
    if r.get("status").and_then(Json::str) == Some("ok") {
        return Some(Ok(r));
    }
    Some(Err(r.get("error").and_then(|e| e.get("code")).and_then(Json::num).unwrap_or(0.0) as i64))
}

/// Where a typed address may lead: Navidrome's own port first, then a secure site, then a plain one.
fn candidates(typed: &str) -> Vec<String> {
    let t = typed.trim().trim_end_matches('/');
    let (scheme, rest) = t.split_once("://").map(|(a, b)| (Some(a), b)).unwrap_or((None, t));
    let host = rest.split('/').next().unwrap_or("");
    let port = host.rsplit_once(':').is_some_and(|(_, p)| !p.is_empty() && p.chars().all(|c| c.is_ascii_digit()));
    match scheme {
        Some(_) => vec![t.to_string()],
        None if port => vec![format!("http://{rest}"), format!("https://{rest}")],
        None if rest.contains('/') => vec![format!("https://{rest}"), format!("http://{rest}")],
        None => vec![format!("http://{rest}:4533"), format!("https://{rest}"), format!("http://{rest}")],
    }
}

impl Subsonic {
    fn base(&self) -> Option<String> {
        media::get("subsonic_url")
    }

    fn auth(&self) -> Option<String> {
        Some(auth(&media::get("subsonic_user")?, &media::get("subsonic_salt")?, &media::get("subsonic_token")?))
    }

    fn address(&self, method: &str, params: &str) -> Option<String> {
        Some(format!("{}/rest/{method}?{}{params}", self.base()?, self.auth()?))
    }

    fn call(&self, method: &str, params: &str) -> Option<Json> {
        reply(&net::request("GET", &self.address(method, params)?, &[], 20, None)?)?.ok()
    }

    /// Checks the address and sign-in, and saves them. Err says what went wrong. Call off the UI thread.
    pub fn sign_in(&self, typed: &str, user: &str, password: &str) -> Result<(), String> {
        let salt = crypto::salt();
        let token = crypto::hex(&crypto::md5(format!("{password}{salt}").as_bytes()));
        for base in candidates(typed) {
            let url = format!("{base}/rest/ping?{}", auth(user, &salt, &token));
            let Some(r) = net::request("GET", &url, &[], 8, None).and_then(|t| reply(&t)) else { continue };
            return match r {
                Ok(j) => {
                    let name = s(&j, "type").unwrap_or_else(|| "Music server".into());
                    let mut c = name.chars();
                    let name = c.next().map(|f| f.to_uppercase().to_string()).unwrap_or_default() + c.as_str();
                    for (k, v) in [("url", base.as_str()), ("name", &name), ("user", user), ("salt", &salt), ("token", &token)] {
                        media::set(&format!("subsonic_{k}"), Some(v));
                    }
                    media::refresh();
                    Ok(())
                }
                Err(WRONG_PASSWORD) => Err("That username and password didn't work.".into()),
                Err(c) if NO_TOKENS.contains(&c) => Err("This server doesn't accept Subsonic's secure sign-in for that account, so Shift TV can't connect to it.".into()),
                Err(c) => Err(format!("The server refused the sign-in (error {c}).")),
            };
        }
        Err(format!("Couldn't find a music server at {}. Check the address and that the server is on.", typed.trim()))
    }

    fn albums(&self, params: &str) -> Vec<Item> {
        self.call("getAlbumList2", params).and_then(|r| r.get("albumList2").map(|l| list(l, "album").iter().filter_map(album).collect())).unwrap_or_default()
    }
}

fn album(a: &Json) -> Option<Item> {
    Some(Item {
        key: s(a, "id")?,
        kind: "album".into(),
        title: s(a, "name").or_else(|| s(a, "title")).unwrap_or_default(),
        subtitle: s(a, "artist").unwrap_or_default(),
        year: s(a, "year"),
        thumb: s(a, "coverArt"),
        duration_ms: a.get("duration").and_then(Json::num).unwrap_or(0.0).max(0.0) as u64 * 1000,
        server: "subsonic".into(),
        ..Item::default()
    })
}

fn song(t: &Json) -> Option<Item> {
    Some(Item { kind: "track".into(), title: s(t, "title").unwrap_or_default(), grandparent_title: s(t, "album"), ..album(t)? })
}

impl Server for Subsonic {
    fn id(&self) -> &'static str {
        "subsonic"
    }
    fn label(&self) -> &'static str {
        "Navidrome / Subsonic"
    }
    fn name(&self) -> Option<String> {
        media::get("subsonic_name")
    }
    fn connected(&self) -> bool {
        self.base().is_some() && self.auth().is_some()
    }
    fn disconnect(&self) {
        for k in ["url", "name", "user", "salt", "token"] {
            media::set(&format!("subsonic_{k}"), None);
        }
        media::refresh();
    }
    fn sections(&self) -> Vec<Section> {
        vec![Section { key: "library".into(), title: "Music".into(), kind: "artist".into() }]
    }
    fn on_deck(&self) -> Vec<Item> {
        vec![]
    }
    fn recently_added(&self, _section: &str) -> Vec<Item> {
        self.albums("&type=newest&size=30")
    }
    fn all(&self, _section: &str) -> Vec<Item> {
        self.albums("&type=alphabeticalByName&size=500")
    }
    fn children(&self, key: &str) -> Vec<Item> {
        self.call("getAlbum", &format!("&id={}", net::enc(key))).and_then(|r| r.get("album").map(|a| list(a, "song").iter().filter_map(song).collect())).unwrap_or_default()
    }
    fn image(&self, path: Option<&str>, w: u32, h: u32) -> Option<String> {
        self.address("getCoverArt", &format!("&id={}&size={}", net::enc(path?), w.max(h)))
    }
    fn direct_url(&self, item: &Item) -> Option<String> {
        self.address("stream", &format!("&id={}", net::enc(&item.key)))
    }
    fn transcode_url(&self, _item: &Item) -> Option<String> {
        None
    }
    fn report_progress(&self, _key: &str, _pos_ms: u64, _dur_ms: u64, _state: &str) {}
    /// Counts a play (a "scrobble").
    fn mark_watched(&self, key: &str) {
        self.call("scrobble", &format!("&id={}", net::enc(key)));
    }
    fn subtitle_url(&self, _key: &str) -> Option<String> {
        None
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn addresses() {
        assert_eq!(candidates("192.168.1.20"), ["http://192.168.1.20:4533", "https://192.168.1.20", "http://192.168.1.20"]);
        assert_eq!(candidates(" nas:4747/ "), ["http://nas:4747", "https://nas:4747"]);
        assert_eq!(candidates("https://music.example.com/navidrome/"), ["https://music.example.com/navidrome"]);
        assert_eq!(candidates("example.com/music")[0], "https://example.com/music");
    }

    #[test]
    fn replies() {
        let r = reply(r#"{"subsonic-response":{"status":"ok","version":"1.16.1","albumList2":{"album":[{"id":"al-1","name":"Blue","artist":"Joni","year":1971,"coverArt":"al-1","duration":61}]}}}"#).unwrap().ok().unwrap();
        let a = album(&list(r.get("albumList2").unwrap(), "album")[0]).unwrap();
        assert_eq!((a.key.as_str(), a.title.as_str(), a.subtitle.as_str(), a.year.as_deref(), a.duration_ms), ("al-1", "Blue", "Joni", Some("1971"), 61_000));
        assert_eq!(reply(r#"{"subsonic-response":{"status":"failed","error":{"code":40,"message":"x"}}}"#).unwrap().err(), Some(40));
        assert!(reply("<html>").is_none());
        // The example in Subsonic's own documentation.
        assert_eq!(crypto::hex(&crypto::md5(b"sesamec19b2d")), "26719a1196d2a940705a59634eb18eab");
    }
}
