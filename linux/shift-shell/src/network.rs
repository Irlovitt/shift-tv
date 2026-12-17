//! Network page (NetworkScreen.kt): connection, speed test, and on Linux the Wi-Fi list, since the
//! PC has no other settings screen. Speed test as Fire TV's SpeedTest.kt: Cloudflare's public speed
//! test, through curl. Wi-Fi through NetworkManager (nmcli).

use std::{
    io::Write,
    process::{Command, Stdio},
    sync::Mutex,
};

use crate::{
    screens::NameInput,
    sheet::{Flow, Item, Screen, Sheet, Style},
};

const BASE: &str = "https://speed.cloudflare.com/__down?bytes=";

/// The speed test: a progress message while it runs, then (download Mbps, latency ms, jitter ms).
static SPEED: Mutex<(Option<String>, Option<(f64, u32, u32)>)> = Mutex::new((None, None));
/// The last Wi-Fi message ("Connected to …" or what went wrong).
static WIFI_NOTE: Mutex<Option<String>> = Mutex::new(None);

fn sh(cmd: &str) -> String {
    Command::new("sh").arg("-c").arg(cmd).output().map(|o| String::from_utf8_lossy(&o.stdout).trim().to_string()).unwrap_or_default()
}

/// What the connection can comfortably stream, using common bitrate needs (SpeedResult).
fn verdict(mbps: f64) -> &'static str {
    if mbps >= 40.0 {
        "Good for 4K HDR"
    } else if mbps >= 25.0 {
        "Good for 4K"
    } else if mbps >= 8.0 {
        "Good for HD; 4K may buffer"
    } else {
        "May buffer even in HD"
    }
}

fn run_speed_test() {
    let set_msg = |msg: &str| {
        if let Ok(mut s) = SPEED.lock() {
            s.0 = Some(msg.into());
        }
    };
    set_msg("Measuring latency\u{2026}");
    // Only answers that really came back count (Fire TV skips failed requests too).
    let mut pings: Vec<u32> = (0..6)
        .filter_map(|_| {
            let out = sh(&format!("curl -s -o /dev/null --max-time 5 -w '%{{http_code}} %{{time_total}}' '{BASE}0'"));
            let (code, t) = out.split_once(' ')?;
            (code == "200").then(|| t.parse::<f64>().ok()).flatten().map(|s| (s * 1000.0) as u32)
        })
        .skip(1)
        .collect();
    if pings.is_empty() {
        if let Ok(mut s) = SPEED.lock() {
            *s = (None, None);
        }
        if let Ok(mut n) = WIFI_NOTE.lock() {
            *n = Some("The speed test couldn't reach its server. Check the internet connection and try again.".into());
        }
        return;
    }
    let jitter = if pings.len() < 2 { 0 } else { pings.windows(2).map(|w| w[0].abs_diff(w[1])).sum::<u32>() / (pings.len() as u32 - 1) };
    pings.sort();
    let latency = pings[pings.len() / 2];
    set_msg("Measuring download speed\u{2026}");
    // Up to 50 MB or 10 seconds, whichever comes first.
    let out = sh(&format!("curl -s -o /dev/null --max-time 10 -w '%{{size_download}} %{{time_total}}' '{BASE}50000000'"));
    let n: Vec<f64> = out.split_whitespace().filter_map(|x| x.parse().ok()).collect();
    let mbps = if n.len() == 2 { n[0] * 8.0 / 1e6 / n[1].max(0.1) } else { 0.0 };
    if let Ok(mut s) = SPEED.lock() {
        *s = (None, Some((mbps, latency, jitter)));
    }
}

/// The connection, from the kernel and NetworkManager: (label, value) lines.
fn connection() -> Vec<(String, String)> {
    let mut v = Vec::new();
    // The interface the default route uses.
    let route = sh("ip route show default 2>/dev/null | head -1");
    let words: Vec<&str> = route.split_whitespace().collect();
    let dev = words.iter().position(|w| *w == "dev").and_then(|i| words.get(i + 1)).map(|s| s.to_string());
    let gateway = words.iter().position(|w| *w == "via").and_then(|i| words.get(i + 1)).map(|s| s.to_string());
    let Some(dev) = dev else {
        v.push(("Connected by".into(), "Not connected".into()));
        return v;
    };
    let wifi = std::path::Path::new(&format!("/sys/class/net/{dev}/wireless")).exists();
    let online = !sh("nmcli -t -f CONNECTIVITY general 2>/dev/null").contains("none") && !sh("nmcli -t -f CONNECTIVITY general 2>/dev/null").contains("limited");
    v.push(("Connected by".into(), format!("{}{}", if wifi { "Wi-Fi" } else { "Ethernet" }, if online { "" } else { " (no internet)" })));
    let addrs: Vec<String> = sh(&format!("ip -o addr show dev {dev} 2>/dev/null"))
        .lines()
        .filter_map(|l| {
            let f: Vec<&str> = l.split_whitespace().collect();
            let i = f.iter().position(|w| *w == "inet" || *w == "inet6")?;
            let a = f.get(i + 1)?.split('/').next()?.to_string();
            (!a.starts_with("fe80")).then_some(a)
        })
        .collect();
    if !addrs.is_empty() {
        v.push(("IP address".into(), addrs.join("\n")));
    }
    if let Some(g) = gateway {
        v.push(("Router (gateway)".into(), g));
    }
    let dns: Vec<String> = std::fs::read_to_string("/etc/resolv.conf")
        .unwrap_or_default()
        .lines()
        .filter_map(|l| l.strip_prefix("nameserver ").map(|s| s.trim().to_string()))
        .collect();
    let dns = if dns == ["127.0.0.53"] {
        // systemd-resolved: ask it for the real servers.
        let r = sh("resolvectl dns 2>/dev/null | grep -v '^Global' | cut -d: -f2- | tr -s ' ' '\\n' | grep -v '^$' | sort -u | tr '\\n' ' '");
        if r.is_empty() { dns } else { r.split_whitespace().map(String::from).collect() }
    } else {
        dns
    };
    if !dns.is_empty() {
        v.push(("DNS servers".into(), dns.join(", ")));
    }
    if wifi {
        let active = sh("nmcli -t -f ACTIVE,SSID,SIGNAL dev wifi 2>/dev/null | grep '^yes' | head -1");
        let f: Vec<&str> = active.splitn(3, ':').collect();
        v.push(("Wi-Fi network".into(), f.get(1).filter(|s| !s.is_empty()).map(|s| s.to_string()).unwrap_or_else(|| "Hidden".into())));
        if let Some(signal) = f.get(2).and_then(|s| s.parse::<u32>().ok()) {
            let bars = (signal / 25).min(4) as usize;
            v.push(("Signal".into(), format!("{}{}  {signal}%", &"\u{2582}\u{2584}\u{2586}\u{2588}".chars().take(bars).collect::<String>(), "\u{b7}".repeat(4 - bars))));
        }
    } else if let Ok(speed) = std::fs::read_to_string(format!("/sys/class/net/{dev}/speed")) {
        if let Ok(s) = speed.trim().parse::<i32>() {
            if s > 0 {
                v.push(("Link speed".into(), format!("{s} Mbps")));
            }
        }
    }
    v
}

#[derive(Default)]
pub struct Network;

impl Screen for Network {
    fn start(&self) -> Option<String> {
        Some("speed".into())
    }

    fn build(&mut self) -> Sheet {
        let (progress, result) = SPEED.lock().map(|s| s.clone()).unwrap_or_default();
        let running = progress.is_some();
        let mut v = vec![Item::Fixed(vec![
            (if running { "Testing\u{2026}" } else { "Run speed test" }.into(), "speed".into(), 220.0),
            ("Wi-Fi networks".into(), "wifi".into(), 280.0),
            ("Back".into(), "done".into(), 140.0),
        ])];
        if let Some(n) = WIFI_NOTE.lock().ok().and_then(|n| n.clone()) {
            v.push(Item::Alert(n));
        }
        v.push(Item::Group("Connection".into(), connection()));
        let speed = match (progress, result) {
            (Some(p), _) => vec![(p, String::new())],
            (None, None) => vec![("Not run yet. Uses about 50 MB of data.".into(), String::new())],
            (None, Some((mbps, lat, jit))) => vec![
                ("Download".into(), format!("{mbps:.1} Mbps")),
                ("Latency".into(), format!("{lat} ms \u{b7} jitter {jit} ms")),
                ("Streaming".into(), verdict(mbps).into()),
            ],
        };
        v.push(Item::Group("Speed test".into(), speed));
        let ids: Vec<String> = crate::data::all_apps().into_iter().map(|a| a.0).collect();
        let blocked = crate::firewall::blocked_count(&ids);
        v.push(Item::Group(
            "Firewall".into(),
            vec![(
                if blocked == 0 {
                    "Off. Choose apps to block their internet access.".into()
                } else {
                    format!(
                        "Blocking internet for {blocked} app{}. Blocked apps run with no network at all, through Flatpak's sandbox on this PC; nothing is sent anywhere. Stays on when the PC restarts.",
                        if blocked == 1 { "" } else { "s" }
                    )
                },
                String::new(),
            )],
        ));
        v.push(Item::Fixed(vec![("Choose apps to block".into(), "firewall".into(), 280.0)]));
        v.push(Item::Heading("App network use".into()));
        v.push(Item::Quiet("Each app's data use is coming to Shift TV for Linux next.".into()));
        Sheet { style: Style::Wide(String::new(), None), title: "Network".into(), items: v }
    }

    fn ok(&mut self, id: &str) -> Flow {
        match id {
            "speed" => {
                let running = SPEED.lock().map(|s| s.0.is_some()).unwrap_or(true);
                if !running {
                    if let Ok(mut s) = SPEED.lock() {
                        s.0 = Some("Starting\u{2026}".into());
                    }
                    if let Ok(mut n) = WIFI_NOTE.lock() {
                        *n = None;
                    }
                    std::thread::spawn(run_speed_test);
                }
                Flow::Stay
            }
            "wifi" => Flow::Push(Box::new(WifiList::default())),
            "firewall" => Flow::Push(Box::new(BlockList)),
            _ => Flow::Close,
        }
    }
}

/// Nearby Wi-Fi networks; choosing one joins it, asking for the password if it has one.
#[derive(Default)]
pub struct WifiList {
    scanned: bool,
}

impl Screen for WifiList {
    fn build(&mut self) -> Sheet {
        if !self.scanned {
            // A fresh scan, in the background; the list fills in as results arrive.
            std::thread::spawn(|| {
                let _ = Command::new("nmcli").args(["dev", "wifi", "rescan"]).status();
            });
            self.scanned = true;
        }
        let list = sh("nmcli -t -f IN-USE,SSID,SIGNAL,SECURITY dev wifi list 2>/dev/null");
        let mut seen: Vec<String> = Vec::new();
        let mut v = Vec::new();
        for l in list.lines() {
            // Fields are separated by ':'; an escaped '\:' is part of a name.
            let f: Vec<String> = l.replace("\\:", "\u{1}").split(':').map(|x| x.replace('\u{1}', ":")).collect();
            if f.len() < 4 || f[1].is_empty() || seen.contains(&f[1]) {
                continue;
            }
            seen.push(f[1].clone());
            let lock = if f[3].is_empty() || f[3] == "--" { "" } else { "  \u{1F512}" };
            let mark = if f[0] == "*" { "Connected \u{b7} " } else { "" };
            v.push(Item::Button(format!("{}  ({mark}{}%){lock}", f[1], f[2]), format!("net:{}", f[1])));
        }
        if v.is_empty() {
            v.push(Item::Quiet(if Command::new("sh").arg("-c").arg("command -v nmcli").output().is_ok_and(|o| o.status.success()) {
                "Looking for networks\u{2026}".into()
            } else {
                "Wi-Fi needs NetworkManager, which isn't installed on this PC.".into()
            }));
        }
        v.push(Item::Button("Close".into(), "close".into()));
        Sheet { style: Style::Dialog(560.0), title: "Wi-Fi networks".into(), items: v }
    }

    fn ok(&mut self, id: &str) -> Flow {
        let Some(ssid) = id.strip_prefix("net:").map(String::from) else { return Flow::Close };
        let secured = sh("nmcli -t -f SSID,SECURITY dev wifi list 2>/dev/null").lines().any(|l| l.starts_with(&format!("{ssid}:")) && !l.ends_with(':') && !l.ends_with("--"));
        let known = sh("nmcli -t -f NAME connection show 2>/dev/null").lines().any(|l| l == ssid);
        if known || !secured {
            join(&ssid, None);
            return Flow::Close;
        }
        Flow::Replace(Box::new(
            NameInput::secret(&format!("Password for {ssid}"), Box::new(move |pw: String| {
                join(&ssid, Some(pw));
                Flow::Stay
            }))
            .action("Connect"),
        ))
    }
}

/// Joins a network in the background. The password goes to nmcli on its input, not its command
/// line, so other programs can't see it.
fn join(ssid: &str, password: Option<String>) {
    let ssid = ssid.to_string();
    if let Ok(mut n) = WIFI_NOTE.lock() {
        *n = Some(format!("Connecting to {ssid}\u{2026}"));
    }
    std::thread::spawn(move || {
        let known = sh("nmcli -t -f NAME connection show 2>/dev/null").lines().any(|l| l == ssid);
        let ok = if known && password.is_none() {
            Command::new("nmcli").args(["connection", "up", "id", &ssid]).stdout(Stdio::null()).stderr(Stdio::null()).status().is_ok_and(|s| s.success())
        } else {
            let mut child = match Command::new("nmcli").args(["--ask", "dev", "wifi", "connect", &ssid]).stdin(Stdio::piped()).stdout(Stdio::null()).stderr(Stdio::null()).spawn() {
                Ok(c) => c,
                Err(_) => return,
            };
            if let (Some(pw), Some(mut stdin)) = (&password, child.stdin.take()) {
                let _ = writeln!(stdin, "{pw}");
            }
            child.wait().is_ok_and(|s| s.success())
        };
        if let Ok(mut n) = WIFI_NOTE.lock() {
            *n = Some(if ok { format!("Connected to {ssid}.") } else { format!("Couldn't connect to {ssid}. Check the password and try again.") });
        }
    });
}

/// Shift apps, each Allowed or Blocked; choosing one switches it.
struct BlockList;

impl Screen for BlockList {
    fn build(&mut self) -> Sheet {
        let mut v = vec![Item::Quiet("Blocked apps can't reach the internet; everything else works as usual. A blocked app that's open is closed, so the block starts right away.".into())];
        let apps = crate::data::all_apps();
        if apps.is_empty() {
            v.push(Item::Quiet("No Shift TV apps installed yet.".into()));
        }
        for (id, name) in apps {
            let b = crate::firewall::is_blocked(&id);
            v.push(Item::Button(format!("{name}: {}", if b { "Blocked" } else { "Allowed" }), format!("app:{id}")));
        }
        v.push(Item::Button("Done".into(), "done".into()));
        Sheet { style: Style::Dialog(560.0), title: "Block internet for apps".into(), items: v }
    }

    fn ok(&mut self, id: &str) -> Flow {
        match id.strip_prefix("app:") {
            Some(app) => {
                crate::firewall::set_blocked(app, !crate::firewall::is_blocked(app));
                Flow::Stay
            }
            None => Flow::Close,
        }
    }
}
