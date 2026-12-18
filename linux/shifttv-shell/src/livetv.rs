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
    /// An http:// stream, or dvb://<adapter>@<name> for a USB tuner.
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
    all.push(if a.starts_with("http") { a.to_string() } else { format!("http://{a}") });
    all.dedup();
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
    refresh();
    crate::net::request("POST", &format!("{}/lineup.post?scan=start&source={}", d.base, crate::net::enc(source)), &[], 5, Some("")).is_some()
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
        ("Antenna (US, Canada, Mexico, South Korea)", "atsc/us-ATSC-center-frequencies-8VSB"),
        ("Cable without a box (US)", "atsc/us-Cable-Standard-center-frequencies-QAM256"),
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

/// Channels found by the last USB scan, per adapter, in the zap format mpv reads.
pub fn usb_file(adapter: u32) -> PathBuf {
    crate::settings::dir().join(format!("dvb-channels-{adapter}.conf"))
}

/// Runs `dvbv5-scan` for one adapter, reporting progress into `st`. Blocks: run in a thread.
pub fn usb_scan(adapter: u32, table: &Path, st: Arc<Mutex<ScanState>>) {
    let total = std::fs::read_to_string(table).map(|t| t.matches("[CHANNEL]").count().max(1)).unwrap_or(1) as u32;
    let out = usb_file(adapter).with_extension("new");
    let child = Command::new("dvbv5-scan")
        .args(["-a", &adapter.to_string(), "-O", "ZAP", "-o"])
        .arg(&out)
        .arg(table)
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn();
    let Ok(mut child) = child else {
        if let Ok(mut s) = st.lock() {
            s.scanning = false;
            s.message = Some("The scan couldn't start. Install dvb-tools (and dtv-scan-tables) and try again.".into());
        }
        return;
    };
    // dvbv5-scan reports on stderr: "Scanning frequency #3 ..." and "Service <name>, provider ...".
    if let Some(err) = child.stderr.take() {
        use std::io::BufRead;
        for line in std::io::BufReader::new(err).lines().map_while(Result::ok) {
            if let Ok(mut s) = st.lock() {
                if let Some(n) = line.trim().strip_prefix("Scanning frequency #").and_then(|r| r.split_whitespace().next()?.parse::<u32>().ok()) {
                    s.progress = (n * 100 / total).min(99);
                }
                if line.trim_start().starts_with("Service ") {
                    s.found += 1;
                }
            }
        }
    }
    let ok = child.wait().map(|s| s.success()).unwrap_or(false);
    let found = std::fs::read_to_string(&out).map(|t| t.lines().filter(|l| !l.trim().is_empty()).count()).unwrap_or(0);
    if found > 0 {
        let _ = std::fs::rename(&out, usb_file(adapter));
    } else {
        let _ = std::fs::remove_file(&out);
    }
    refresh();
    if let Ok(mut s) = st.lock() {
        s.scanning = false;
        s.progress = 100;
        s.found = found as u32;
        s.message = Some(match (ok, found) {
            (_, n) if n > 0 => format!("Found {n} channels. They're in Live TV now."),
            (true, _) => "No channels found. Check the antenna or cable is connected to the tuner, then scan again.".into(),
            (false, _) => "The scan stopped with an error. Check the tuner is plugged in, then scan again.".into(),
        });
    }
}

fn usb_channels(adapter: u32) -> Vec<Channel> {
    let Ok(text) = std::fs::read_to_string(usb_file(adapter)) else { return vec![] };
    text.lines()
        .filter_map(|l| l.split(':').next().map(str::trim))
        .filter(|n| !n.is_empty())
        .enumerate()
        .map(|(i, name)| Channel {
            source: format!("TV tuner {}", adapter + 1),
            number: (i + 1).to_string(),
            name: name.to_string(),
            // mpv counts cards from 1.
            play: format!("dvb://{}@{}", adapter + 1, name),
            now: None,
        })
        .collect()
}

// ---------------------------------------------------------------- the list

type Cache = Option<(Instant, Option<Vec<Channel>>)>;
static CACHE: Mutex<Cache> = Mutex::new(None);

/// Every channel, grouped by source, or None while the first load runs.
pub fn channels() -> Option<Vec<Channel>> {
    let mut g = CACHE.lock().ok()?;
    let stale = g.as_ref().is_none_or(|(t, _)| t.elapsed() > Duration::from_secs(120));
    let current = g.as_ref().and_then(|(_, c)| c.clone());
    if stale {
        *g = Some((Instant::now(), current.clone()));
        std::thread::spawn(|| {
            let mut all = vec![];
            for d in hdhr_devices() {
                all.extend(hdhr_channels(&d));
            }
            for a in usb_tuners() {
                all.extend(usb_channels(a));
            }
            if let Ok(mut g) = CACHE.lock() {
                *g = Some((Instant::now(), Some(all)));
            }
            crate::media::DIRTY.store(true, std::sync::atomic::Ordering::SeqCst);
        });
    }
    current
}

pub fn refresh() {
    if let Ok(mut g) = CACHE.lock() {
        *g = None;
    }
}

/// The USB channel list mpv needs for a dvb:// address.
pub fn dvb_file(url: &str) -> Option<PathBuf> {
    let card: u32 = url.strip_prefix("dvb://")?.split('@').next()?.parse().ok()?;
    Some(usb_file(card.checked_sub(1)?))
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
}
