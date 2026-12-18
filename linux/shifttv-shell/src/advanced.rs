//! Advanced settings (AdvancedScreen in ShiftApp.kt): About Shift, About this PC, Customization
//! (Home button, tabs, screensaver, screen fit), Data and storage, Permissions and Testing.
//! Back goes up one level and lands on the entry that opened it.

use std::{fs, process::Command, sync::Mutex};

use crate::{
    settings,
    sheet::{Flow, Item, Screen, Sheet, Style},
};

/// The last key Shift received, for the remote button test.
pub static LAST_KEY: Mutex<String> = Mutex::new(String::new());

const TABS: [&str; 6] = ["Movies", "Shows", "Music", "Live TV", "Games", "Apps"];

fn read(p: &str) -> String {
    fs::read_to_string(p).unwrap_or_default().trim().to_string()
}

fn sh(cmd: &str) -> String {
    Command::new("sh").arg("-c").arg(cmd).output().map(|o| String::from_utf8_lossy(&o.stdout).trim().to_string()).unwrap_or_default()
}

fn has(program: &str) -> bool {
    !sh(&format!("command -v {program}")).is_empty()
}

fn bytes(n: f64) -> String {
    if n >= 1e9 { format!("{:.1} GB", n / 1e9) } else if n >= 1e6 { format!("{:.0} MB", n / 1e6) } else { format!("{:.0} KB", n / 1e3) }
}

fn info(label: &str, value: impl Into<String>) -> Item {
    Item::Info(label.into(), value.into(), format!("info:{label}"))
}

fn hidden_tabs() -> Vec<String> {
    settings::get("hidden_tabs").unwrap_or_default().split(',').filter(|s| !s.is_empty()).map(String::from).collect()
}

/// Graphics chips, from the kernel's display devices: "Intel (i915)".
fn graphics() -> String {
    let mut out: Vec<String> = Vec::new();
    for i in 0..8 {
        let base = format!("/sys/class/drm/card{i}/device");
        let vendor = read(&format!("{base}/vendor"));
        if vendor.is_empty() {
            continue;
        }
        let name = match vendor.as_str() {
            "0x8086" => "Intel",
            "0x1002" => "AMD",
            "0x10de" => "Nvidia",
            "0x1af4" | "0x1234" | "0x15ad" => "Virtual",
            _ => "Other",
        };
        let driver = fs::read_link(format!("{base}/driver")).ok().and_then(|p| p.file_name().map(|f| f.to_string_lossy().to_string())).unwrap_or_else(|| "no driver".into());
        let line = format!("{name} ({driver})");
        if !out.contains(&line) {
            out.push(line);
        }
    }
    if out.is_empty() { "Not reported".into() } else { out.join(", ") }
}

pub struct Advanced {
    page: &'static str,
    /// The menu entry last opened, so Back lands on it.
    entry: String,
}

impl Default for Advanced {
    fn default() -> Self {
        Advanced { page: "menu", entry: "shift".into() }
    }
}

impl Advanced {
    fn go(&mut self, page: &'static str) -> Flow {
        self.page = page;
        Flow::Stay
    }
}

impl Screen for Advanced {
    fn start(&self) -> Option<String> {
        Some("shift".into())
    }

    fn frame(&self) -> bool {
        self.page == "fit"
    }

    fn build(&mut self) -> Sheet {
        let sub = matches!(self.page, "tabs" | "home" | "fit" | "saver");
        let crumb = match self.page {
            "menu" => String::new(),
            _ if sub => "Advanced settings  \u{203A}  Customization".into(),
            _ => "Advanced settings".into(),
        };
        let title = match self.page {
            "custom" => "Customization",
            "tabs" => "Tabs",
            "home" => "Home button",
            "fit" => "Screen fit",
            "saver" => "Screensaver",
            "pc" => "About this PC",
            "shift" => "About Shift TV",
            "data" => "Data and storage",
            "perms" => "Permissions",
            "testing" => "Testing",
            _ => "Advanced settings",
        };
        let corner = Some((if self.page == "menu" { "Done" } else { "Back" }.to_string(), "back".to_string()));
        let mut v: Vec<Item> = Vec::new();
        match self.page {
            "menu" => {
                v.push(Item::Entry("About Shift TV".into(), "Version, license, and the projects and services Shift TV uses".into(), "shift".into()));
                v.push(Item::Entry("About this PC".into(), "Model, software versions, graphics, memory and storage".into(), "pc".into()));
                v.push(Item::Entry("Customization".into(), "Home button, and which tabs show".into(), "custom".into()));
                v.push(Item::Entry("Network".into(), "Connection, speed test, Wi-Fi and firewall".into(), "network".into()));
                v.push(Item::Entry("Data and storage".into(), "Saved data Shift TV keeps on this PC; clear it".into(), "data".into()));
                v.push(Item::Entry("Permissions".into(), "What Shift TV and Shift TV apps can reach on this PC".into(), "perms".into()));
                v.push(Item::Entry("Testing".into(), "Remote button test".into(), "testing".into()));
            }
            "custom" => {
                let hidden = hidden_tabs().len();
                v.push(Item::Entry("Home button".into(), "Opens Shift TV".into(), "home".into()));
                v.push(Item::Entry("Tabs".into(), format!("{} of {} shown", TABS.len() - hidden, TABS.len()), "tabs".into()));
                v.push(Item::Entry("Screensaver".into(), "Coming to Shift TV for Linux next".into(), "saver".into()));
                v.push(Item::Entry("Screen fit".into(), "Edges cut off? Move Shift TV in from the sides".into(), "fit".into()));
            }
            "tabs" => {
                v.push(Item::Quiet("Hide what you don't use. Hidden tabs keep their settings and come back as they were. Home always shows.".into()));
                let hidden = hidden_tabs();
                for t in TABS {
                    let h = hidden.iter().any(|x| x == t);
                    v.push(Item::Button(format!("{t}: {}", if h { "Hidden" } else { "Shown" }), format!("tab:{t}")));
                }
            }
            "home" => {
                v.push(Item::Quiet("On Linux, Shift TV is the whole screen: the PC starts straight into it, and the Home key (or the Windows key on a keyboard) always brings Shift TV back in front of any app.".into()));
                v.push(info("Home button opens", "Shift TV"));
            }
            "saver" => {
                v.push(Item::Quiet("Shift TV's screensaver (artwork from your Plex server or movies, the time, and what's playing) is coming to Shift TV for Linux next.".into()));
            }
            "fit" => {
                let m = settings::get("screen_margin").and_then(|v| v.parse::<i32>().ok()).unwrap_or(48);
                v.push(Item::Quiet("Some TVs crop the picture's edges. Move Shift TV in until the white frame below sits fully on screen.".into()));
                v.push(info("Side margin", m.to_string()));
                v.push(Item::Fixed(vec![("Move in".into(), "in".into(), 180.0), ("Move out".into(), "out".into(), 180.0), ("Reset".into(), "reset".into(), 140.0)]));
            }
            "data" => {
                let cache = settings::dir().parent().map(|p| p.parent().unwrap_or(p).join(".cache/shifttv")).unwrap_or_default();
                let size = sh(&format!("du -sb '{}' 2>/dev/null | cut -f1", cache.display())).parse::<f64>().unwrap_or(0.0);
                let config = sh(&format!("du -sb '{}' 2>/dev/null | cut -f1", settings::dir().display())).parse::<f64>().unwrap_or(0.0);
                v.push(Item::Quiet("Shift TV keeps a little on this PC: its settings, and saved data it can make again (sounds now; pictures and guides as more of Shift TV comes to Linux). Nothing is sent anywhere.".into()));
                v.push(info("Saved data", bytes(size)));
                v.push(info("Settings, profiles and layouts", bytes(config)));
                v.push(Item::Button("Clear saved data".into(), "clear".into()));
            }
            "perms" => {
                v.push(Item::Quiet("Shift TV runs as your user account. Shift TV apps run inside Flatpak's sandbox, with only the permissions they list (shown before installing).".into()));
                let yes = |b: bool, y: &str, n: &str| if b { y.to_string() } else { n.to_string() };
                v.push(info("Shift TV apps (Flatpak)", yes(has("flatpak"), "Ready", "Flatpak isn't installed")));
                v.push(info("USB drives", yes(has("udisksctl"), "Opened automatically", "Mounted by the system only")));
                v.push(info("Wi-Fi and network", yes(has("nmcli"), "Managed by NetworkManager", "NetworkManager isn't installed")));
                v.push(info("Bluetooth", yes(has("bluetoothctl"), "Ready", "BlueZ isn't installed")));
                v.push(info("Sound", yes(has("pw-play") || has("paplay") || has("aplay"), "Ready", "No audio player found")));
                v.push(info("Sleep, restart, turn off", yes(has("systemctl"), "Allowed", "Not available")));
            }
            "testing" => {
                v.push(Item::Heading("Remote button test".into()));
                v.push(Item::Quiet("Press any button on the remote, a keyboard or a controller. If it reaches Shift TV, it shows here. Back still goes back.".into()));
                let k = LAST_KEY.lock().map(|k| k.clone()).unwrap_or_default();
                v.push(Item::Info(String::new(), if k.is_empty() { "Waiting for a button\u{2026}".into() } else { format!("Last button: {k}") }, "waiting".into()));
            }
            "pc" => {
                let model = format!("{} {}", read("/sys/class/dmi/id/sys_vendor"), read("/sys/class/dmi/id/product_name")).trim().to_string();
                let os = read("/etc/os-release").lines().find_map(|l| l.strip_prefix("PRETTY_NAME=")).map(|s| s.trim_matches('"').to_string()).unwrap_or_else(|| "Linux".into());
                let cpu = read("/proc/cpuinfo").lines().find_map(|l| l.strip_prefix("model name").and_then(|r| r.split(':').nth(1))).map(|s| s.trim().to_string()).unwrap_or_else(|| "Not reported".into());
                let cores = read("/proc/cpuinfo").lines().filter(|l| l.starts_with("processor")).count();
                let mem = read("/proc/meminfo");
                let field = |k: &str| mem.lines().find(|l| l.starts_with(k)).and_then(|l| l.split_whitespace().nth(1)).and_then(|x| x.parse::<f64>().ok()).unwrap_or(0.0) * 1024.0;
                let df: Vec<f64> = sh("df -B1 --output=avail,size / | tail -1").split_whitespace().filter_map(|x| x.parse().ok()).collect();
                v.push(info("Model", if model.is_empty() { "Not reported".into() } else { model }));
                v.push(info("System", os));
                v.push(info("Linux kernel", read("/proc/sys/kernel/osrelease")));
                v.push(info("Processor", cpu));
                v.push(info("Processor cores", cores.to_string()));
                v.push(info("Graphics", graphics()));
                v.push(info("Memory", format!("{} free of {}", bytes(field("MemAvailable:")), bytes(field("MemTotal:")))));
                if df.len() == 2 {
                    v.push(info("Storage", format!("{} free of {}", bytes(df[0]), bytes(df[1]))));
                }
            }
            _ => {
                // About Shift.
                v.push(info("Version", format!("Build {}", option_env!("GITHUB_RUN_NUMBER").unwrap_or("dev"))));
                v.push(info("Published by", "Irlovitt \u{b7} github.com/Irlovitt/shift-tv"));
                v.push(info("License", "GNU GPL v3 (free and open source)"));
                v.push(info("Privacy", "No ads, no analytics, no accounts; settings stay on this PC"));
                v.push(Item::Heading("Built with".into()));
                for (what, by) in [
                    ("The interface", "Slint (GPLv3)"),
                    ("The display server", "Smithay (MIT)"),
                    ("Video and music playback", "mpv (GPLv2+)"),
                    ("Text", "Roboto (Apache 2.0)"),
                    ("Profile pictures", "Noto Color Emoji (OFL 1.1)"),
                ] {
                    v.push(info(what, by));
                }
                v.push(Item::Heading("Information from".into()));
                v.push(info("Updates", "GitHub releases of this project"));
            }
        }
        Sheet { style: Style::Wide(crumb, corner), title: title.into(), items: v }
    }

    fn back(&mut self) -> Flow {
        match self.page {
            "menu" => Flow::Close,
            "tabs" | "home" | "fit" | "saver" => {
                self.entry = self.page.into();
                self.page = "custom";
                Flow::Stay
            }
            _ => {
                self.page = "menu";
                Flow::Stay
            }
        }
    }

    fn ok(&mut self, id: &str) -> Flow {
        if id == "back" {
            return self.back();
        }
        if let Some(t) = id.strip_prefix("tab:") {
            let mut h = hidden_tabs();
            if h.iter().any(|x| x == t) {
                h.retain(|x| x != t);
            } else {
                h.push(t.to_string());
            }
            settings::set("hidden_tabs", Some(&h.join(",")));
            return Flow::Stay;
        }
        let margin = settings::get("screen_margin").and_then(|v| v.parse::<i32>().ok()).unwrap_or(48);
        let set_margin = |m: i32| settings::set("screen_margin", Some(&m.clamp(0, 160).to_string()));
        match id {
            "shift" | "pc" | "custom" | "data" | "perms" | "testing" => {
                self.entry = id.into();
                let page = match id {
                    "shift" => "shift",
                    "pc" => "pc",
                    "custom" => "custom",
                    "data" => "data",
                    "perms" => "perms",
                    _ => "testing",
                };
                self.go(page)
            }
            // Its own page; Back returns here, on the Network entry.
            "network" => {
                self.entry = "network".into();
                Flow::Push(Box::new(crate::network::Network))
            }
            "home" => self.go("home"),
            "tabs" => self.go("tabs"),
            "saver" => self.go("saver"),
            "fit" => self.go("fit"),
            "in" => {
                set_margin(margin + 8);
                Flow::Stay
            }
            "out" => {
                set_margin(margin - 8);
                Flow::Stay
            }
            "reset" => {
                set_margin(48);
                Flow::Stay
            }
            "clear" => {
                if let Some(home) = std::env::var("HOME").ok() {
                    let _ = fs::remove_dir_all(format!("{home}/.cache/shifttv"));
                }
                Flow::Stay
            }
            _ => Flow::Stay,
        }
    }

    /// Where the highlight lands after a page change.
    fn focus_after(&self) -> Option<String> {
        Some(match self.page {
            "menu" => self.entry.clone(),
            "custom" => {
                if matches!(self.entry.as_str(), "home" | "tabs" | "saver" | "fit") {
                    self.entry.clone()
                } else {
                    "home".into()
                }
            }
            "tabs" => "tab:Movies".into(),
            "fit" => "in".into(),
            "data" => "info:Saved data".into(),
            "testing" => "waiting".into(),
            "pc" => "info:Model".into(),
            "perms" => "info:Shift TV apps (Flatpak)".into(),
            "home" => "info:Home button opens".into(),
            "saver" => "back".into(),
            _ => "info:Version".into(),
        })
    }
}
