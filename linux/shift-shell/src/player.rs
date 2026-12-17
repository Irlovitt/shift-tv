//! The video player (VideoPlayerActivity.kt): mpv does the playing (hardware decoding, every format,
//! subtitles); Shift starts it with its own controls (player/shift.lua) and remote keys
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
pub trait Report: Send {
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
    pub report: Option<Box<dyn Report>>,
}

impl Play {
    pub fn file(path: &str, title: &str) -> Self {
        Play { url: path.into(), title: title.into(), start_ms: None, fallback: None, subtitles: vec![], report: None }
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
fn player_files() -> (PathBuf, PathBuf) {
    let dir = runtime_dir().join("shift-player");
    let _ = std::fs::create_dir_all(&dir);
    let (lua, conf) = (dir.join("shift.lua"), dir.join("input.conf"));
    let _ = std::fs::write(&lua, include_str!("../player/shift.lua"));
    let _ = std::fs::write(&conf, include_str!("../player/input.conf"));
    (lua, conf)
}

// Resume points: one line per video, "milliseconds<tab>file or URL".

fn resume_file() -> PathBuf {
    settings::dir().join("resume")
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
    let result = session(&p);
    if let Ok(mut g) = PLAYING.lock() {
        *g = false;
    }
    if let Err(why) = result {
        if let Ok(mut n) = NOTE.lock() {
            *n = Some(why);
        }
    }
}

fn session(p: &Play) -> Result<(), String> {
    let (lua, conf) = player_files();
    let sock = runtime_dir().join("shift-mpv.sock");
    let _ = std::fs::remove_file(&sock);
    let start = p.start_ms.unwrap_or_else(|| resume_at(&p.url));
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
        "--idle=no",
    ])
    .arg(format!("--input-conf={}", conf.display()))
    .arg(format!("--script={}", lua.display()))
    .arg(format!("--input-ipc-server={}", sock.display()))
    .arg(format!("--force-media-title={}", p.title))
    .arg(format!("--title={}", p.title))
    .arg(format!("--start={:.3}", start as f64 / 1000.0));
    // Remembered languages (Tracks.applyPreferences).
    if let Some(l) = settings::get("pref_audio").filter(|l| !l.is_empty()) {
        cmd.arg(format!("--alang={l}"));
    }
    if let Some(l) = settings::get("pref_sub").filter(|l| !l.is_empty()) {
        cmd.arg(format!("--slang={l}"));
    }
    for s in &p.subtitles {
        cmd.arg(format!("--sub-file={s}"));
    }
    cmd.arg("--").arg(&p.url).stdout(Stdio::null()).stderr(Stdio::null());
    let mut child = cmd.spawn().map_err(|_| "Videos need mpv, which isn't installed on this PC.".to_string())?;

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
        return Err("The player didn't start.".into());
    };
    for (i, prop) in ["time-pos", "duration", "pause"].iter().enumerate() {
        let _ = writeln!(stream, r#"{{"command":["observe_property",{},"{prop}"]}}"#, i + 1);
    }
    let _ = stream.set_read_timeout(Some(Duration::from_secs(1)));
    let mut writer = stream.try_clone().map_err(|_| "The player didn't start.".to_string())?;
    let mut reader = BufReader::new(stream);

    let (mut pos, mut dur, mut paused) = (0f64, 0f64, false);
    let mut started = false;
    let mut tried_fallback = false;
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
                    Some("pause") => paused = j.get("data").and_then(Json::bool).unwrap_or(false),
                    _ => {}
                },
                // A track choice from the controls: remembered for next time.
                Some("client-message") => {
                    if let Some(Json::List(args)) = j.get("args") {
                        let a: Vec<&str> = args.iter().filter_map(Json::str).collect();
                        if a.len() == 3 && a[0] == "shift-track" {
                            let key = if a[1] == "sub" { "pref_sub" } else { "pref_audio" };
                            settings::set(key, (!a[2].is_empty()).then_some(a[2]));
                        }
                    }
                }
                Some("end-file") => {
                    if j.get("reason").and_then(Json::str) == Some("error") {
                        // The PC can't play the file as it is: ask the server to convert it, once.
                        match (&p.fallback, tried_fallback) {
                            (Some(fb), false) => {
                                tried_fallback = true;
                                let at = format!("{:.3}", pos.max(start as f64 / 1000.0));
                                let _ = writeln!(writer, r#"{{"command":["set_property","start","{at}"]}}"#);
                                let _ = writeln!(writer, r#"{{"command":["loadfile",{}]}}"#, json_str(fb));
                                continue;
                            }
                            _ => failed = true,
                        }
                    }
                }
                _ => {}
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

    if failed && !started {
        return Err("This video couldn't be played on this PC.".into());
    }
    // Near the end counts as watched (2 minutes, as on Fire TV).
    let (pos_ms, dur_ms) = ((pos * 1000.0) as u64, (dur * 1000.0) as u64);
    let done = dur_ms > 0 && pos_ms + 120_000 > dur_ms;
    save_resume(&p.url, if done || pos_ms < 10_000 { 0 } else { pos_ms });
    if done {
        crate::data::set_watched(&p.url, true);
    }
    if let Some(r) = &p.report {
        r.progress(pos_ms, dur_ms, "stopped");
        if done {
            r.watched();
        }
    }
    Ok(())
}

/// A string as JSON.
fn json_str(s: &str) -> String {
    let mut out = String::from("\"");
    for c in s.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

#[cfg(test)]
mod tests {
    #[test]
    fn json_strings() {
        assert_eq!(super::json_str("a\"b\\c\n"), "\"a\\\"b\\\\c\\u000a\"");
    }
}
