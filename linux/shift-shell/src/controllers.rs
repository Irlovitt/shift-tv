//! Controllers and remotes (ControllersScreen.kt): pair, check battery, forget. Bluetooth through
//! BlueZ (bluetoothctl). Linux also lists controllers plugged in by USB.

use std::{process::Command, sync::Mutex};

use crate::sheet::{Flow, Item, Screen, Sheet, Style};

/// What the last pair or forget did, shown as a message.
static MESSAGE: Mutex<Option<String>> = Mutex::new(None);
/// Whether a search for devices in pairing mode is running.
static SEARCHING: Mutex<bool> = Mutex::new(false);

fn sh(cmd: &str) -> String {
    Command::new("sh").arg("-c").arg(cmd).output().map(|o| String::from_utf8_lossy(&o.stdout).trim().to_string()).unwrap_or_default()
}

fn say(msg: String) {
    if let Ok(mut m) = MESSAGE.lock() {
        *m = Some(msg);
    }
}

/// A Bluetooth address, checked so it's safe to pass to bluetoothctl.
fn valid(mac: &str) -> bool {
    mac.len() == 17 && mac.chars().enumerate().all(|(i, c)| if i % 3 == 2 { c == ':' } else { c.is_ascii_hexdigit() })
}

struct Device {
    mac: String,
    name: String,
    kind: &'static str,
    connected: bool,
    battery: Option<u32>,
}

fn device(mac: &str, name: &str) -> Device {
    let info = sh(&format!("bluetoothctl info {mac} 2>/dev/null"));
    let field = |k: &str| info.lines().find_map(|l| l.trim().strip_prefix(k).map(|v| v.trim().to_string()));
    let icon = field("Icon:").unwrap_or_default();
    let kind = if name.to_lowercase().contains("remote") {
        "Remote"
    } else if icon == "input-gaming" {
        "Controller"
    } else if icon == "input-keyboard" {
        "Keyboard"
    } else if icon.starts_with("audio") {
        "Audio"
    } else {
        "Device"
    };
    // "Battery Percentage: 0x55 (85)"
    let battery = field("Battery Percentage:").and_then(|v| v.rsplit('(').next().and_then(|x| x.trim_end_matches(')').parse().ok()));
    Device { mac: mac.into(), name: name.into(), kind, connected: field("Connected:").as_deref() == Some("yes"), battery }
}

/// "Device AA:BB:CC:DD:EE:FF Name" lines.
fn list(cmd: &str) -> Vec<(String, String)> {
    sh(cmd)
        .lines()
        .filter_map(|l| {
            let rest = l.strip_prefix("Device ")?;
            let (mac, name) = rest.split_once(' ')?;
            valid(mac).then(|| (mac.to_string(), name.to_string()))
        })
        .collect()
}

fn paired() -> Vec<Device> {
    let mut v = list("bluetoothctl devices Paired 2>/dev/null");
    if v.is_empty() {
        v = list("bluetoothctl paired-devices 2>/dev/null");
    }
    v.iter().map(|(m, n)| device(m, n)).collect()
}

fn powered() -> Option<bool> {
    let show = sh("bluetoothctl show 2>/dev/null");
    if show.is_empty() {
        return None;
    }
    Some(show.contains("Powered: yes"))
}

/// Game controllers plugged in by USB (or any the kernel sees as a joystick).
fn wired() -> Vec<String> {
    std::fs::read_to_string("/proc/bus/input/devices")
        .unwrap_or_default()
        .split("\n\n")
        .filter(|b| b.contains("H: Handlers=") && b.lines().any(|l| l.starts_with("H: Handlers=") && l.split_whitespace().any(|h| h.starts_with("js"))))
        .filter(|b| !b.contains("B: BUS=0005"))
        .filter_map(|b| b.lines().find_map(|l| l.strip_prefix("N: Name=").map(|n| n.trim_matches('"').to_string())))
        .collect()
}

fn line(d: &Device) -> String {
    let mut parts = vec![format!("{}: {}", d.kind, d.name), if d.connected { "connected".into() } else { "not connected".into() }];
    if let Some(b) = d.battery {
        parts.push(format!("battery {b}%"));
    }
    parts.join("  \u{b7}  ")
}

#[derive(Default)]
pub struct ControllersPage;

impl Screen for ControllersPage {
    fn start(&self) -> Option<String> {
        Some("pair".into())
    }

    fn build(&mut self) -> Sheet {
        let power = powered();
        let mut v = vec![Item::Fixed(vec![
            ("+  Pair a controller".into(), "pair".into(), 260.0),
            (match power {
                Some(true) => "Bluetooth: On",
                Some(false) => "Bluetooth: Off",
                None => "Bluetooth: not available",
            }
            .into(), "power".into(), 300.0),
            ("Done".into(), "done".into(), 140.0),
        ])];
        if let Some(m) = MESSAGE.lock().ok().and_then(|m| m.clone()) {
            v.push(Item::Alert(m));
        }
        if power.is_none() {
            v.push(Item::Quiet("Bluetooth needs BlueZ and a Bluetooth adapter. Controllers plugged in by USB work without it.".into()));
        }
        v.push(Item::Section("Paired".into()));
        let devices = paired();
        if devices.is_empty() {
            v.push(Item::Quiet("Nothing paired yet.".into()));
        }
        for d in &devices {
            v.push(Item::Button(line(d), format!("dev:{}", d.mac)));
        }
        let usb = wired();
        if !usb.is_empty() {
            v.push(Item::Section("Plugged in".into()));
            for n in usb {
                v.push(Item::Info("Controller".into(), n.clone(), format!("usb:{n}")));
            }
        }
        v.push(Item::Quiet(
            "For a game controller, put it in pairing mode (Xbox: hold the pair button on top; PlayStation: hold Share + PS; Switch Pro: hold the sync button), then choose Pair a controller. Controllers plugged in by USB work right away.".into(),
        ));
        Sheet { style: Style::Wide(String::new(), None), title: "Controllers and remotes".into(), items: v }
    }

    fn ok(&mut self, id: &str) -> Flow {
        if let Some(mac) = id.strip_prefix("dev:") {
            return Flow::Push(Box::new(DeviceOptions { mac: mac.into() }));
        }
        match id {
            "pair" => match powered() {
                None => {
                    say("Bluetooth isn't available on this PC.".into());
                    Flow::Stay
                }
                Some(false) => {
                    say("Bluetooth is off. Turn it on first.".into());
                    Flow::Stay
                }
                Some(true) => {
                    start_search();
                    Flow::Push(Box::new(PairDialog))
                }
            },
            "power" => {
                if let Some(on) = powered() {
                    let _ = Command::new("bluetoothctl").args(["power", if on { "off" } else { "on" }]).output();
                }
                Flow::Stay
            }
            _ => Flow::Close,
        }
    }
}

fn start_search() {
    if let Ok(mut s) = SEARCHING.lock() {
        if *s {
            return;
        }
        *s = true;
    }
    std::thread::spawn(|| {
        let _ = Command::new("bluetoothctl").args(["--timeout", "15", "scan", "on"]).output();
        if let Ok(mut s) = SEARCHING.lock() {
            *s = false;
        }
    });
}

/// Devices in pairing mode, listed as they're found.
struct PairDialog;

impl Screen for PairDialog {
    fn build(&mut self) -> Sheet {
        let searching = SEARCHING.lock().map(|s| *s).unwrap_or(false);
        let paired: Vec<String> = paired().into_iter().map(|d| d.mac).collect();
        // Named devices only; nameless ones show their address as their name.
        let found: Vec<Device> = list("bluetoothctl devices 2>/dev/null")
            .into_iter()
            .filter(|(m, n)| !paired.contains(m) && n.replace('-', ":") != *m)
            .map(|(m, n)| device(&m, &n))
            .collect();
        let mut v = vec![Item::Quiet(
            if searching {
                "Searching\u{2026} Put your controller in pairing mode."
            } else if found.is_empty() {
                "Nothing found. Check pairing mode and search again."
            } else {
                "Choose your device."
            }
            .into(),
        )];
        for d in &found {
            v.push(Item::Button(format!("{}: {}", d.kind, d.name), format!("pair:{}:{}", d.mac, d.name)));
        }
        if !searching {
            v.push(Item::Button("Search again".into(), "again".into()));
        }
        v.push(Item::Button("Cancel".into(), "cancel".into()));
        Sheet { style: Style::Dialog(520.0), title: "Pair a controller".into(), items: v }
    }

    fn ok(&mut self, id: &str) -> Flow {
        if let Some(rest) = id.strip_prefix("pair:").filter(|r| r.len() >= 17 && r.is_char_boundary(17)) {
            let (mac, name) = (rest[..17].to_string(), rest.get(18..).unwrap_or("").to_string());
            if !valid(&mac) {
                return Flow::Stay;
            }
            say(format!("Pairing with {name}. Accept any code it shows."));
            std::thread::spawn(move || {
                let ok = Command::new("bluetoothctl").args(["pair", &mac]).output().is_ok_and(|o| String::from_utf8_lossy(&o.stdout).contains("successful"));
                let _ = Command::new("bluetoothctl").args(["trust", &mac]).output();
                let _ = Command::new("bluetoothctl").args(["connect", &mac]).output();
                say(if ok { format!("{name} is paired.") } else { format!("Couldn't pair with {name}. Try again.") });
            });
            return Flow::Close;
        }
        match id {
            "again" => {
                start_search();
                Flow::Stay
            }
            _ => Flow::Close,
        }
    }
}

/// A paired device: its details, and Forget.
struct DeviceOptions {
    mac: String,
}

impl Screen for DeviceOptions {
    fn build(&mut self) -> Sheet {
        let d = paired().into_iter().find(|d| d.mac == self.mac);
        let Some(d) = d else { return Sheet { style: Style::Dialog(420.0), title: "Device".into(), items: vec![Item::Button("Close".into(), "close".into())] } };
        let mut details = vec![d.kind.to_string(), if d.connected { "Connected".into() } else { "Not connected".into() }];
        if let Some(b) = d.battery {
            details.push(format!("Battery {b}%"));
        }
        Sheet {
            style: Style::Dialog(420.0),
            title: d.name.clone(),
            items: vec![
                Item::Quiet(details.join(" \u{b7} ")),
                Item::Button(if d.kind == "Remote" { "Forget (you'll need to re-pair it)".into() } else { "Forget this device".into() }, "forget".into()),
                Item::Button("Close".into(), "close".into()),
            ],
        }
    }

    fn ok(&mut self, id: &str) -> Flow {
        if id == "forget" && valid(&self.mac) {
            let name = paired().into_iter().find(|d| d.mac == self.mac).map(|d| d.name).unwrap_or_default();
            let ok = Command::new("bluetoothctl").args(["remove", &self.mac]).output().is_ok_and(|o| o.status.success());
            say(if ok { format!("{name} was removed.") } else { format!("Couldn't remove {name}.") });
        }
        Flow::Close
    }
}
