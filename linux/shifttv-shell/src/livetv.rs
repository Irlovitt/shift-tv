//! Live TV on Linux: HDHomeRun network tuners and USB TV tuners, in one channel list.
//!
//! - HDHomeRun: found with SiliconDust's UDP discovery (or an address in settings key `hdhomerun`),
//!   scanned with the tuner's own scan, played from its HTTP stream. Listings come from
//!   SiliconDust's free guide, as in their own app.
//! - USB tuners (Hauppauge and the like, anything with a Linux DVB driver under /dev/dvb):
//!   scanned with `dvbv5-scan` (dvb-tools) against the standard frequency tables
//!   (dtv-scan-tables), played by mpv's built-in DVB support.
//!
//! The tab never waits on the network: rows come from a cache refreshed in the background, and
//! `crate::media::DIRTY` redraws the screen when new ones land.

use crate::shiftapp::Json;
use std::collections::HashMap;
use std::net::UdpSocket;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

#[derive(Clone, Debug)]
pub struct Channel {
    pub source: String,
    pub number: String,
    pub name: String,
    /// An http:// stream, or dvb://<adapter>@<number name> for a USB tuner.
    pub play: String,
    pub now: Option<String>,
}

#[derive(Clone, Debug)]
pub struct Hdhr {
    pub id: String,
    pub name: String,
    pub base: String,
    pub tuners: i64,
    pub auth: Option<String>,
}

pub struct ScanState {
    pub scanning: bool,
    pub progress: u32,
    pub found: u32,
    pub sources: Vec<String>,
    pub message: Option<String>,
}

// ---------------------------------------------------------------- HDHomeRun

fn crc32(data: &[u8]) -> u32 {
    let mut crc = 0xFFFF_FFFFu32;
    for &b in data {
        crc ^= b as u32;
        for _ in 0..8 {
            crc = if crc & 1 != 0 { (crc >> 1) ^ 0xEDB8_8320 } else { crc >> 1 };
        }
    }
    !crc
}

/// The discovery request: type 2, "any device type" and "any device id", CRC32 little-endian.
fn discover_packet() -> Vec<u8> {
    let payload = [0x01u8, 4, 0xFF, 0xFF, 0xFF, 0xFF, 0x02, 4, 0xFF, 0xFF, 0xFF, 0xFF];
    let mut p = vec![0x00, 0x02, 0x00, payload.len() as u8];
    p.extend_from_slice(&payload);
    let crc = crc32(&p);
    p.extend_from_slice(&crc.to_le_bytes());
    p
}

/// The base URL (tag 0x2A) in a discovery reply.
fn reply_base(b: &[u8]) -> Option<String> {
    if b.len() < 8 || u16::from_be_bytes([b[0], b[1]]) != 3 {
        return None;
    }
    let (mut i, end) = (4usize, b.len() - 4);
    while i + 2 <= end {
        let tag = b[i];
        let mut len = b[i + 1] as usize;
        i += 2;
        if len & 0x80 != 0 {
            len = (len & 0x7f) | ((*b.get(i)? as usize) << 7);
            i += 1;
        }
        if i + len > end {
            return None;
        }
        if tag == 0x2A {
            return Some(String::from_utf8_lossy(&b[i..i + len]).trim().trim_end_matches('/').to_string());
        }
        i += len;
    }
    None
}

fn broadcast() -> Vec<String> {
    let Ok(sock) = UdpSocket::bind("0.0.0.0:0") else { return vec![] };
    let _ = sock.set_broadcast(true);
    let _ = sock.set_read_timeout(Some(Duration::from_millis(300)));
    if sock.send_to(&discover_packet(), "255.255.255.255:65001").is_err() {
        return vec![];
    }
    let until = Instant::now() + Duration::from_millis(1200);
    let mut out = vec![];
    let mut buf = [0u8; 2048];
    while Instant::now() < until {
        if let Ok((n, from)) = sock.recv_from(&mut buf) {
            out.push(reply_base(&buf[..n]).unwrap_or_else(|| format!("http://{}", from.ip())));
        }
    }
    out
}

/// Addresses from settings (`hdhomerun=http://a,http://b`), for networks where discovery can't reach.
fn manual() -> Vec<String> {
    crate::settings::get("hdhomerun")
        .unwrap_or_default()
        .split(',')
        .map(|s| s.trim().trim_end_matches('/'))
        .filter(|s| !s.is_empty())
        .map(|s| if s.starts_with("http") { s.to_string() } else { format!("http://{s}") })
        .collect()
}

pub fn add_manual(address: &str) {
    let mut all = manual();
    let a = address.trim().trim_end_matches('/');
    let a = if a.starts_with("http") { a.to_string() } else { format!("http://{a}") };
    if !all.contains(&a) {
        all.push(a);
    }
    crate::settings::set("hdhomerun", Some(&all.join(",")));
}

fn describe(base: &str) -> Option<Hdhr> {
    let j = Json::parse(&crate::net::request("GET", &format!("{base}/discover.json"), &[], 3, None)?)?;
    let s = |k: &str| j.get(k).and_then(Json::str).map(str::to_string);
    let model = s("ModelNumber").unwrap_or_default();
    Some(Hdhr {
        id: s("DeviceID")?,
        name: s("FriendlyName").unwrap_or_else(|| "HDHomeRun".into()) + &if model.is_empty() { String::new() } else { format!(" ({model})") },
        base: s("BaseURL").unwrap_or_else(|| base.into()).trim_end_matches('/').to_string(),
        tuners: j.get("TunerCount").and_then(Json::num).unwrap_or(0.0) as i64,
        auth: s("DeviceAuth"),
    })
}

/// HDHomeRun tuners on the network. Slow (a second or two): call off the UI thread.
pub fn hdhr_devices() -> Vec<Hdhr> {
    let mut bases = broadcast();
    bases.extend(manual());
    bases.dedup();
    let mut out: Vec<Hdhr> = vec![];
    for b in bases {
        if let Some(d) = describe(&b) {
            if !out.iter().any(|x| x.id == d.id) {
                out.push(d);
            }
        }
    }
    out
}

pub fn hdhr_status(d: &Hdhr) -> Option<ScanState> {
    let j = Json::parse(&crate::net::request("GET", &format!("{}/lineup_status.json", d.base), &[], 3, None)?)?;
    let n = |k: &str| j.get(k).and_then(Json::num).unwrap_or(0.0) as u32;
    let sources = match j.get("SourceList") {
        Some(Json::List(l)) => l.iter().filter_map(|x| x.str().map(str::to_string)).collect(),
        _ => vec!["Antenna".to_string()],
    };
    Some(ScanState { scanning: n("ScanInProgress") == 1, progress: n("Progress"), found: n("Found"), sources, message: None })
}

pub fn hdhr_scan(d: &Hdhr, source: &str) -> bool {
    crate::net::request("POST", &format!("{}/lineup.post?scan=start&source={}", d.base, crate::net::enc(source)), &[], 5, Some("")).is_some()
}

/// How many channels a tuner has that Shift TV can play. The tuner stops reporting "Found" once its
/// scan ends, so the final count comes from its channel list.
pub fn hdhr_count(d: &Hdhr) -> usize {
    crate::net::request("GET", &format!("{}/lineup.json", d.base), &[], 5, None)
        .and_then(|t| Json::parse(&t))
        .map(|j| match j {
            Json::List(l) => l.iter().filter(|c| c.get("DRM").and_then(Json::num).unwrap_or(0.0) == 0.0).count(),
            _ => 0,
        })
        .unwrap_or(0)
}

fn hdhr_channels(d: &Hdhr) -> Vec<Channel> {
    let Some(text) = crate::net::request("GET", &format!("{}/lineup.json", d.base), &[], 5, None) else { return vec![] };
    let Some(Json::List(list)) = Json::parse(&text) else { return vec![] };
    let now = d.auth.as_deref().map(hdhr_now).unwrap_or_default();
    list.iter()
        .filter(|c| c.get("DRM").and_then(Json::num).unwrap_or(0.0) == 0.0)
        .filter_map(|c| {
            let number = c.get("GuideNumber")?.str()?.to_string();
            Some(Channel {
                source: d.name.clone(),
                name: c.get("GuideName").and_then(Json::str).unwrap_or(&number).to_string(),
                play: c.get("URL")?.str()?.to_string(),
                now: now.get(&number).cloned(),
                number,
            })
        })
        .collect()
}

/// What's on now, by channel number, from SiliconDust's free guide.
fn hdhr_now(auth: &str) -> HashMap<String, String> {
    let mut out = HashMap::new();
    let Some(text) = crate::net::request("GET", &format!("https://api.hdhomerun.com/api/guide.php?DeviceAuth={}", crate::net::enc(auth)), &[], 10, None) else { return out };
    let Some(Json::List(chs)) = Json::parse(&text) else { return out };
    let t = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs() as f64).unwrap_or(0.0);
    for ch in &chs {
        let (Some(num), Some(Json::List(g))) = (ch.get("GuideNumber").and_then(Json::str), ch.get("Guide")) else { continue };
        if let Some(p) = g.iter().find(|p| p.get("StartTime").and_then(Json::num).unwrap_or(f64::MAX) <= t && p.get("EndTime").and_then(Json::num).unwrap_or(0.0) > t) {
            if let Some(title) = p.get("Title").and_then(Json::str) {
                out.insert(num.to_string(), title.to_string());
            }
        }
    }
    out
}

// ---------------------------------------------------------------- USB tuners

/// USB/PCIe tuners with a Linux DVB driver: their adapter numbers.
pub fn usb_tuners() -> Vec<u32> {
    let mut v: Vec<u32> = std::fs::read_dir("/dev/dvb")
        .map(|d| d.flatten().filter_map(|e| e.file_name().to_str()?.strip_prefix("adapter")?.parse().ok()).collect())
        .unwrap_or_default();
    v.retain(|a| Path::new(&format!("/dev/dvb/adapter{a}/frontend0")).exists());
    v.sort();
    v
}

/// Frequency tables to scan with, as (label, file), from the dtv-scan-tables package.
pub fn scan_tables() -> Vec<(String, PathBuf)> {
    let roots = ["/usr/share/dvb", "/usr/share/dvbv5"];
    let mut out = vec![];
    for (label, rel) in [
        ("antenna (US, Canada, Mexico, South Korea)", "atsc/us-ATSC-center-frequencies-8VSB"),
        ("cable without a box (US)", "atsc/us-Cable-Standard-center-frequencies-QAM256"),
    ] {
        if let Some(p) = roots.iter().map(|r| Path::new(r).join(rel)).find(|p| p.exists()) {
            out.push((label.to_string(), p));
        }
    }
    out
}

pub fn have_scanner() -> bool {
    which("dvbv5-scan")
}

fn which(cmd: &str) -> bool {
    std::env::var("PATH").unwrap_or_default().split(':').any(|d| Path::new(d).join(cmd).exists())
}

/// Channels found by the last USB scan, per adapter, one per line in the format mpv reads:
/// "7.1 WABC-HD:177028615:8VSB:49:52+53" (number and name, frequency, modulation, video, audio).
pub fn usb_file(adapter: u32) -> PathBuf {
    crate::settings::dir().join(format!("dvb-channels-{adapter}.conf"))
}

/// Turns dvbv5-scan's own output into the lines above. Its ZAP output would leave out channel
/// numbers and every audio track but the first. Only US antenna and cable signals are written.
fn mpv_channels(scan: &str) -> Vec<String> {
    let mut out: Vec<String> = vec![];
    let mut names = std::collections::HashSet::new();
    let mut name = String::new();
    let mut f: HashMap<&str, &str> = HashMap::new();
    let mut finish = |name: &str, f: &HashMap<&str, &str>| {
        let pids = |k: &str| f.get(k).map(|v| v.split_whitespace().collect::<Vec<_>>().join("+")).filter(|v| !v.is_empty());
        let (video, audio) = (pids("VIDEO_PID"), pids("AUDIO_PID"));
        let modulation = match f.get("MODULATION").copied() {
            Some("VSB/8") => "8VSB",
            Some("VSB/16") => "16VSB",
            Some("QAM/64") => "QAM_64",
            Some("QAM/256") => "QAM_256",
            _ => return,
        };
        let Some(freq) = f.get("FREQUENCY") else { return };
        if video.is_none() && audio.is_none() {
            return;
        }
        // mpv ends a name at ':' or ';'.
        let name = name.replace([':', ';'], " ");
        let name = [f.get("VCHANNEL").copied().unwrap_or(""), name.trim()].join(" ").trim().to_string();
        // mpv finds a channel by its name, so each needs its own.
        let mut unique = name.clone();
        let mut n = 2;
        while !names.insert(unique.clone()) {
            unique = format!("{name} ({n})");
            n += 1;
        }
        out.push(format!("{unique}:{freq}:{modulation}:{}:{}", video.unwrap_or("0".into()), audio.unwrap_or("0".into())));
    };
    for l in scan.lines().map(str::trim) {
        if let Some(n) = l.strip_prefix('[').and_then(|l| l.strip_suffix(']')) {
            finish(&name, &f);
            f.clear();
            name = n.to_string();
        } else if let Some((k, v)) = l.split_once('=') {
            f.insert(k.trim(), v.trim());
        }
    }
    finish(&name, &f);
    out
}

/// Runs `dvbv5-scan` for one adapter, reporting progress into `st`. Blocks: run in a thread.
pub fn usb_scan(adapter: u32, table: &Path, st: Arc<Mutex<ScanState>>) {
    let total = std::fs::read_to_string(table).map(|t| t.matches("[CHANNEL]").count().max(1)).unwrap_or(1) as u32;
    let _ = std::fs::create_dir_all(crate::settings::dir());
    let out = usb_file(adapter).with_extension("new");
    let _ = std::fs::remove_file(&out);
    // Into a pipe its progress would arrive in 4 KB lumps; stdbuf (coreutils) sends each line at once.
    let mut cmd = if which("stdbuf") {
        let mut c = Command::new("stdbuf");
        c.args(["-oL", "dvbv5-scan"]);
        c
    } else {
        Command::new("dvbv5-scan")
    };
    // -v: with a US tuner, channels are only announced in verbose mode.
    cmd.args(["-v", "-a", &adapter.to_string(), "-O", "DVBV5", "-o"]).arg(&out).arg(table).stdin(Stdio::null());
    // Progress is on stdout and errors on stderr; read both so neither pipe fills up and stops it.
    let child = std::io::pipe().and_then(|(reader, writer)| {
        let child = cmd.stderr(writer.try_clone()?).stdout(writer).spawn()?;
        Ok((reader, child))
    });
    // Closes this side's copy of the pipe, so reading ends when the scan does.
    drop(cmd);
    let Ok((reader, mut child)) = child else {
        if let Ok(mut s) = st.lock() {
            s.scanning = false;
            s.message = Some("The scan couldn't start. Install dvb-tools (and dtv-scan-tables) and try again.".into());
        }
        return;
    };
    let mut reader = std::io::BufReader::new(reader);
    let mut line = vec![];
    // Bytes, not lines(): channel names may not be valid UTF-8, and that mustn't end the reading.
    while std::io::BufRead::read_until(&mut reader, b'\n', &mut line).is_ok_and(|n| n > 0) {
        let text = String::from_utf8_lossy(&line);
        let text = text.trim();
        if let Ok(mut s) = st.lock() {
            if let Some(n) = text.strip_prefix("Scanning frequency #").and_then(|r| r.split_whitespace().next()?.parse::<u32>().ok()) {
                // The count is of the frequency now being tried, so what's done is one less.
                s.progress = (n.saturating_sub(1) * 100 / total).min(99);
            } else if text.starts_with("Virtual channel ") || text.starts_with("Storing as channel ") {
                s.found += 1;
            }
        }
        line.clear();
    }
    let ok = child.wait().map(|s| s.success()).unwrap_or(false);
    let channels = mpv_channels(&String::from_utf8_lossy(&std::fs::read(&out).unwrap_or_default()));
    let _ = std::fs::remove_file(&out);
    let mut found = channels.len();
    // A scan that found nothing keeps the last list.
    if found > 0 {
        let part = usb_file(adapter).with_extension("part");
        if std::fs::write(&part, channels.join("\n") + "\n").and_then(|_| std::fs::rename(&part, usb_file(adapter))).is_err() {
            found = 0;
        }
    }
    refresh();
    if let Ok(mut s) = st.lock() {
        s.scanning = false;
        s.progress = 100;
        s.found = found as u32;
        s.message = Some(match (ok, found, channels.len()) {
            (_, 1.., _) => format!("Found {found} channels. They're in Live TV now."),
            (_, 0, 1..) => "The channels couldn't be saved. Check this PC has free space, then scan again.".into(),
            (true, ..) => "No channels found. Check the antenna or cable is connected to the tuner, then scan again.".into(),
            (false, ..) => "The scan stopped with an error. Check the tuner is plugged in, then scan again.".into(),
        });
    }
}

fn usb_channels(adapter: u32) -> Vec<Channel> {
    let Ok(text) = std::fs::read_to_string(usb_file(adapter)) else { return vec![] };
    text.lines()
        .filter_map(|l| l.split(':').next().map(str::trim))
        .filter(|n| !n.is_empty())
        .enumerate()
        .map(|(i, full)| {
            // "7.1 WABC-HD", or just a name when the station sends no number.
            let (number, name) = match full.split_once(' ') {
                Some((n, rest)) if n.contains('.') && n.chars().all(|c| c.is_ascii_digit() || c == '.') => (n.to_string(), rest),
                _ => ((i + 1).to_string(), full),
            };
            Channel {
                source: format!("TV tuner {}", adapter + 1),
                number,
                name: name.to_string(),
                // mpv counts tuners from 0, like /dev/dvb.
                play: format!("dvb://{adapter}@{full}"),
                now: None,
            }
        })
        .collect()
}

// ---------------------------------------------------------------- the list

struct Cache {
    list: Option<Vec<Channel>>,
    /// When the last load started; None to load again at the next look.
    loaded: Option<Instant>,
    /// Goes up with every refresh, so a load from before a scan can't replace the scan's channels.
    turn: u64,
}
static CACHE: Mutex<Cache> = Mutex::new(Cache { list: None, loaded: None, turn: 0 });

/// Every channel, grouped by source, or None while the first load runs.
pub fn channels() -> Option<Vec<Channel>> {
    let mut g = CACHE.lock().ok()?;
    if g.loaded.is_none_or(|t| t.elapsed() > Duration::from_secs(120)) {
        g.loaded = Some(Instant::now());
        let turn = g.turn;
        std::thread::spawn(move || {
            let mut all = vec![];
            for d in hdhr_devices() {
                all.extend(hdhr_channels(&d));
            }
            for a in usb_tuners() {
                all.extend(usb_channels(a));
            }
            if let Ok(mut g) = CACHE.lock() {
                if g.turn == turn {
                    g.list = Some(all);
                }
            }
            crate::media::DIRTY.store(true, std::sync::atomic::Ordering::SeqCst);
        });
    }
    g.list.clone()
}

/// Loads the channels again (after a scan or a new address), keeping the old list until then.
pub fn refresh() {
    if let Ok(mut g) = CACHE.lock() {
        g.loaded = None;
        g.turn += 1;
    }
    crate::media::DIRTY.store(true, std::sync::atomic::Ordering::SeqCst);
}

/// The USB channel list mpv needs for a dvb:// address.
pub fn dvb_file(url: &str) -> Option<PathBuf> {
    Some(usb_file(url.strip_prefix("dvb://")?.split('@').next()?.parse().ok()?))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn discovery_packet() {
        let p = discover_packet();
        // From libhdhomerun: the CRC of this exact request.
        assert_eq!(&p[..4], &[0, 2, 0, 12]);
        assert_eq!(p.len(), 20);
        assert_eq!(crc32(b"123456789"), 0xCBF4_3926);
        let mut reply = vec![0, 3, 0, 0, 0x2A, 22];
        reply.extend_from_slice(b"http://192.168.1.50:80");
        reply.extend_from_slice(&[0, 0, 0, 0]);
        assert_eq!(reply_base(&reply).as_deref(), Some("http://192.168.1.50:80"));
    }

    #[test]
    fn scan_output_to_mpv() {
        // From dvbv5-scan -O DVBV5: antenna, cable, a repeated name, a name mpv would cut, data only.
        let scan = "[WABC-HD]\n\tVCHANNEL = 7.1\n\tSERVICE_ID = 3\n\tVIDEO_PID = 49\n\tAUDIO_PID = 52 53\n\tFREQUENCY = 177028615\n\tMODULATION = VSB/8\n\n\
                    [News: 24]\n\tVIDEO_PID = 33\n\tAUDIO_PID = 34\n\tFREQUENCY = 57000000\n\tMODULATION = QAM/256\n\n\
                    [Same]\n\tAUDIO_PID = 60\n\tFREQUENCY = 57000000\n\tMODULATION = QAM/256\n\n\
                    [Same]\n\tAUDIO_PID = 61\n\tFREQUENCY = 57000000\n\tMODULATION = QAM/256\n\n\
                    [Data]\n\tFREQUENCY = 57000000\n\tMODULATION = QAM/256\n";
        assert_eq!(mpv_channels(scan), [
            "7.1 WABC-HD:177028615:8VSB:49:52+53",
            "News  24:57000000:QAM_256:33:34",
            "Same:57000000:QAM_256:0:60",
            "Same (2):57000000:QAM_256:0:61",
        ]);
        // mpv's tuner numbers are /dev/dvb's.
        assert_eq!(dvb_file("dvb://0@7.1 WABC-HD"), Some(usb_file(0)));
        assert_eq!(dvb_file("http://x"), None);
    }
}
