//! The video player (VideoPlayerActivity.kt): mpv does the playing (hardware decoding, every format,
//! subtitles); Shift starts it with its own controls (player/shifttv.lua) and remote keys
//! (player/input.conf), follows playback through mpv's control socket, and does what Fire TV does:
//! resume where you left off, remember subtitle and audio languages, mark things watched, fall back
//! to the server's converted stream if a file won't play, and report progress to Plex or Jellyfin.

use std::{
    io::{BufRead, BufReader, Write},
    os::unix::net::UnixStream,
    path::PathBuf,
    process::{Command, Stdio},
    sync::Mutex,
    time::{Duration, Instant},
};

use crate::{settings, shiftapp::Json};

/// Something a server wants to hear about playback (MediaServer's reportProgress and markWatched).
pub trait Report: Send + Sync {
    /// Position and length in milliseconds; state "playing", "paused" or "stopped".
    fn progress(&self, pos_ms: u64, dur_ms: u64, state: &str);
    fn watched(&self);
}

pub struct Play {
    /// A file path or a URL.
    pub url: String,
    pub title: String,
    /// Where to start, in milliseconds; None to resume from Shift's own saved position.
    pub start_ms: Option<u64>,
    /// The server's converted stream, tried once if the file won't play.
    pub fallback: Option<String>,
    /// Subtitle files kept by the server.
    pub subtitles: Vec<String>,
    pub report: Option<std::sync::Arc<dyn Report>>,
    /// Keep Shift's own resume point and watched mark (files on this PC; servers keep their own).
    pub remember: bool,
    /// An album from a music server: `url` is its playlist.
    pub album: Option<Album>,
}

#[derive(Clone)]
pub struct Album {
    pub cover: Option<PathBuf>,
    pub server: String,
    /// Each song's id on the server, in playlist order.
    pub tracks: Vec<String>,
}

impl Play {
    pub fn file(path: &str, title: &str) -> Self {
        Play { url: path.into(), title: title.into(), start_ms: None, fallback: None, subtitles: vec![], report: None, remember: true, album: None }
    }
}

/// A message for after playback ("This video couldn't be played"), shown when Shift is back.
pub static NOTE: Mutex<Option<String>> = Mutex::new(None);
/// Whether something is playing now.
pub static PLAYING: Mutex<bool> = Mutex::new(false);

fn runtime_dir() -> PathBuf {
    std::env::var("XDG_RUNTIME_DIR").map(PathBuf::from).unwrap_or_else(|_| std::env::temp_dir())
}

/// The controls and keys, written where mpv can read them (they're built into Shift).
fn player_files(music: bool) -> (PathBuf, PathBuf) {
    let dir = runtime_dir().join("shifttv-player");
    let _ = std::fs::create_dir_all(&dir);
    let (names, texts) = if music {
        (["music.lua", "music.conf"], [include_str!("../player/music.lua"), include_str!("../player/music.conf")])
    } else {
        (["shifttv.lua", "input.conf"], [include_str!("../player/shifttv.lua"), include_str!("../player/input.conf")])
    };
    let (lua, conf) = (dir.join(names[0]), dir.join(names[1]));
    let _ = std::fs::write(&lua, texts[0]);
    let _ = std::fs::write(&conf, texts[1]);
    (lua, conf)
}

// Resume points: one line per video, "milliseconds<tab>file or URL", newest last. Each profile
// has its own; they're Home's Continue row.

fn resume_file() -> PathBuf {
    settings::profile_file("resume")
}

/// Videos partly watched by this profile, newest first.
pub fn in_progress() -> Vec<(String, u64)> {
    let mut v: Vec<(String, u64)> = std::fs::read_to_string(resume_file())
        .unwrap_or_default()
        .lines()
        .filter_map(|l| l.split_once('\t').and_then(|(ms, u)| Some((u.to_string(), ms.parse().ok()?))))
        .filter(|(_, ms)| *ms > 0)
        .collect();
    v.reverse();
    v
}

/// Empties this profile's Continue row.
pub fn clear_resume() {
    let _ = std::fs::remove_file(resume_file());
}

pub fn resume_at(url: &str) -> u64 {
    std::fs::read_to_string(resume_file())
        .unwrap_or_default()
        .lines()
        .find_map(|l| l.split_once('\t').filter(|(_, u)| *u == url).and_then(|(ms, _)| ms.parse().ok()))
        .unwrap_or(0)
}

fn save_resume(url: &str, ms: u64) {
    let mut lines: Vec<String> = std::fs::read_to_string(resume_file())
        .unwrap_or_default()
        .lines()
        .filter(|l| l.split_once('\t').map(|(_, u)| u != url).unwrap_or(false))
        .map(String::from)
        .collect();
    if ms > 0 {
        lines.push(format!("{ms}\t{}", url.replace(['\n', '\t'], " ")));
    }
    // Keep the newest 500.
    let skip = lines.len().saturating_sub(500);
    let _ = std::fs::create_dir_all(settings::dir());
    let _ = std::fs::write(resume_file(), lines[skip..].join("\n") + "\n");
}

/// Plays a video and waits for it in the background.
pub fn play(p: Play) {
    std::thread::spawn(move || run(p));
}

fn run(p: Play) {
    if let Ok(mut g) = PLAYING.lock() {
        if *g {
            return;
        }
        *g = true;
    }
    // A file the PC can't play: once, the server's converted stream instead, from the same point.
    let result = match session(&p) {
        Err(Failed::Unplayable(at)) if p.fallback.is_some() => session(&Play {
            url: p.fallback.clone().unwrap_or_default(),
            title: p.title.clone(),
            start_ms: Some(at),
            fallback: None,
            subtitles: p.subtitles.clone(),
            report: p.report.clone(),
            remember: p.remember,
            album: None,
        }),
        r => r,
    }
    .map_err(|f| match f {
        Failed::Unplayable(_) if p.album.is_some() => "This album couldn't be played. Check the music server is on.".to_string(),
        Failed::Unplayable(_) => "This video couldn't be played on this PC.".to_string(),
        Failed::Other(m) => m,
    });
    if let Ok(mut g) = PLAYING.lock() {
        *g = false;
    }
    if let Err(why) = result {
        if let Ok(mut n) = NOTE.lock() {
            *n = Some(why);
        }
    }
}

enum Failed {
    /// mpv couldn't play it; how far it had got, in ms.
    Unplayable(u64),
    Other(String),
}

fn session(p: &Play) -> Result<(), Failed> {
    let (lua, conf) = player_files(p.album.is_some());
    let sock = runtime_dir().join("shifttv-mpv.sock");
    let _ = std::fs::remove_file(&sock);
    let start = p.start_ms.unwrap_or_else(|| if p.remember { resume_at(&p.url) } else { 0 });
    let mut cmd = Command::new("mpv");
    cmd.args([
        "--fs",
        "--force-window=immediate",
        "--keep-open=no",
        "--hwdec=auto-safe",
        "--no-osc",
        "--osd-bar=no",
        "--no-input-default-bindings",
        "--input-builtin-bindings=no",
        "--sub-auto=fuzzy",
        "--no-terminal",
        // Starts empty and quits after the video: the address arrives over the control socket, so a
        // server's sign-in token in it never shows in the PC's process list.
        "--idle=once",
    ])
    .arg(format!("--input-conf={}", conf.display()))
    .arg(format!("--script={}", lua.display()))
    .arg(format!("--input-ipc-server={}", sock.display()))
    .arg(format!("--title={}", p.title))
    .arg(format!("--start={:.3}", start as f64 / 1000.0));
    if let Some(a) = &p.album {
        // The cover is shown as a picture beside the text, and stays while songs change.
        cmd.args(["--audio-display=external-first", "--image-display-duration=inf", "--prefetch-playlist=yes"]);
        // With no speakers connected the album still moves on (and the player says there's no sound).
        cmd.arg("--audio-fallback-to-null=yes");
        if let Some(c) = &a.cover {
            cmd.arg(format!("--cover-art-files={}", c.display()));
        }
    } else {
        cmd.arg(format!("--force-media-title={}", p.title));
    }
    // Remembered languages (Tracks.applyPreferences).
    if let Some(l) = settings::get("pref_audio").filter(|l| !l.is_empty()) {
        cmd.arg(format!("--alang={l}"));
    }
    if let Some(l) = settings::get("pref_sub").filter(|l| !l.is_empty()) {
        cmd.arg(format!("--slang={l}"));
    }
    cmd.stdout(Stdio::null()).stderr(Stdio::null());
    let mut child = cmd.spawn().map_err(|_| Failed::Other("Videos need mpv, which isn't installed on this PC.".into()))?;

    // mpv's control socket appears a moment after it starts.
    let deadline = Instant::now() + Duration::from_secs(10);
    let stream = loop {
        if let Ok(s) = UnixStream::connect(&sock) {
            break Some(s);
        }
        if Instant::now() > deadline || child.try_wait().ok().flatten().is_some() {
            break None;
        }
        std::thread::sleep(Duration::from_millis(100));
    };
    let Some(mut stream) = stream else {
        let _ = child.wait();
        return Err(Failed::Other("The player didn't start.".into()));
    };
    for (i, prop) in ["time-pos", "duration", "pause", "playlist-pos"].iter().enumerate() {
        let _ = writeln!(stream, r#"{{"command":["observe_property",{},"{prop}"]}}"#, i + 1);
    }
    // A USB tuner channel: mpv needs that tuner's channel list first.
    if let Some(f) = crate::livetv::dvb_file(&p.url) {
        let _ = writeln!(stream, r#"{{"command":["set_property","dvbin-file",{}]}}"#, crate::net::json_str(&f.to_string_lossy()));
    }
    let _ = writeln!(stream, r#"{{"command":["loadfile",{}]}}"#, crate::net::json_str(&p.url));
    let _ = stream.set_read_timeout(Some(Duration::from_secs(1)));
    let mut writer = stream.try_clone().map_err(|_| Failed::Other("The player didn't start.".into()))?;
    let mut reader = BufReader::new(stream);

    let (mut pos, mut dur, mut paused) = (0f64, 0f64, false);
    let mut started = false;
    // Which song of an album is playing, and which have been counted as played.
    let mut song = 0usize;
    let mut counted = std::collections::HashSet::new();
    let mut failed = false;
    let mut last_report = Instant::now();
    let mut line = String::new();
    loop {
        line.clear();
        match reader.read_line(&mut line) {
            Ok(0) => break,
            Ok(_) => {}
            Err(e) if matches!(e.kind(), std::io::ErrorKind::WouldBlock | std::io::ErrorKind::TimedOut) => {}
            Err(_) => break,
        }
        if let Some(j) = Json::parse(line.trim()) {
            match j.get("event").and_then(Json::str) {
                Some("property-change") => match j.get("name").and_then(Json::str) {
                    Some("time-pos") => {
                        if let Some(t) = j.get("data").and_then(Json::num) {
                            pos = t;
                            started = true;
                        }
                    }
                    Some("duration") => dur = j.get("data").and_then(Json::num).unwrap_or(dur),
                    Some("playlist-pos") => {
                        if let Some(n) = j.get("data").and_then(Json::num).filter(|n| *n >= 0.0) {
                            song = n as usize;
                            (pos, dur) = (0.0, 0.0);
                        }
                    }
                    Some("pause") => paused = j.get("data").and_then(Json::bool).unwrap_or(false),
                    _ => {}
                },
                // A track choice from the controls: remembered for next time.
                Some("client-message") => {
                    if let Some(Json::List(args)) = j.get("args") {
                        let a: Vec<&str> = args.iter().filter_map(Json::str).collect();
                        if a.len() == 3 && a[0] == "shifttv-track" {
                            let key = if a[1] == "sub" { "pref_sub" } else { "pref_audio" };
                            settings::set(key, (!a[2].is_empty()).then_some(a[2]));
                        }
                    }
                }
                // The server's subtitle files, once the video is open.
                Some("file-loaded") => {
                    for s in &p.subtitles {
                        let _ = writeln!(writer, r#"{{"command":["sub-add",{},"auto"]}}"#, crate::net::json_str(s));
                    }
                }
                Some("end-file") => {
                    if j.get("reason").and_then(Json::str) == Some("error") {
                        // The PC can't play the file as it is (the server's conversion is tried next).
                        failed = true;
                    }
                }
                _ => {}
            }
        }
        // A song counts as played after half of it, or four minutes: the usual rule for music servers.
        if let Some((a, key)) = p.album.as_ref().and_then(|a| Some((a, a.tracks.get(song)?))) {
            if dur > 0.0 && pos > (dur / 2.0).min(240.0) && counted.insert(song) {
                let (server, key) = (a.server.clone(), key.clone());
                std::thread::spawn(move || crate::media::of(&server).mark_watched(&key));
            }
        }
        if let Some(r) = &p.report {
            if started && last_report.elapsed() >= Duration::from_secs(10) {
                r.progress((pos * 1000.0) as u64, (dur * 1000.0) as u64, if paused { "paused" } else { "playing" });
                last_report = Instant::now();
            }
        }
        if child.try_wait().ok().flatten().is_some() {
            break;
        }
    }
    let _ = child.wait();
    let _ = std::fs::remove_file(&sock);

    if p.album.is_some() {
        // The playlist holds the sign-in; it isn't needed any more.
        let _ = std::fs::remove_file(&p.url);
        // One bad song is skipped; it's only a failure if nothing played.
        return if failed && !started { Err(Failed::Unplayable(0)) } else { Ok(()) };
    }
    if failed && pos < 5.0 {
        return Err(Failed::Unplayable(((pos * 1000.0) as u64).max(start)));
    }
    // Near the end counts as watched (2 minutes, as on Fire TV).
    let (pos_ms, dur_ms) = ((pos * 1000.0) as u64, (dur * 1000.0) as u64);
    let done = dur_ms > 0 && pos_ms + 120_000 > dur_ms;
    if p.remember {
        save_resume(&p.url, if done || pos_ms < 10_000 { 0 } else { pos_ms });
        if done {
            crate::data::set_watched(&p.url, true);
        }
    }
    if let Some(r) = &p.report {
        r.progress(pos_ms, dur_ms, "stopped");
        if done {
            r.watched();
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    #[test]
    fn json_strings() {
        assert_eq!(crate::net::json_str("a\"b\\c\n"), "\"a\\\"b\\\\c\\u000a\"");
    }
}
