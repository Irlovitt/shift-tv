//! Firewall: blocks chosen apps' internet access (FirewallVpnService on Fire TV).
//!
//! Every app Shift shows is a Flatpak, so a blocked app is started by Flatpak with no network at
//! all: Shift adds "!network" to the app's `shared=` setting in the user's Flatpak overrides
//! (~/.local/share/flatpak/overrides/<app id>), and takes it out again to allow it. Other settings
//! in that file are left as they are. The block lasts through restarts and needs no root, VPN or
//! firewall rules; nothing is sent anywhere.

use std::{fs, path::PathBuf, process::Command};

fn overrides(id: &str) -> PathBuf {
    let home = std::env::var("HOME").unwrap_or_default();
    PathBuf::from(format!("{home}/.local/share/flatpak/overrides/{id}"))
}

/// An app ID, checked so it's safe as a file name and a program argument.
fn valid(id: &str) -> bool {
    !id.is_empty() && id.len() <= 255 && id.contains('.') && !id.starts_with('.') && !id.contains("..") && id.chars().all(|c| c.is_ascii_alphanumeric() || c == '.' || c == '_' || c == '-')
}

/// The `shared=` items in the [Context] section.
fn shared(text: &str) -> Vec<String> {
    let mut in_context = false;
    for line in text.lines() {
        let l = line.trim();
        if l.starts_with('[') {
            in_context = l == "[Context]";
        } else if in_context {
            if let Some(v) = l.strip_prefix("shared=") {
                return v.split(';').filter(|x| !x.is_empty()).map(String::from).collect();
            }
        }
    }
    Vec::new()
}

pub fn is_blocked(id: &str) -> bool {
    valid(id) && shared(&fs::read_to_string(overrides(id)).unwrap_or_default()).iter().any(|x| x == "!network")
}

/// Blocks or allows an app. A blocked app that's running is closed, so the block takes effect now.
pub fn set_blocked(id: &str, block: bool) -> bool {
    if !valid(id) {
        return false;
    }
    let path = overrides(id);
    let text = fs::read_to_string(&path).unwrap_or_default();
    let mut items = shared(&text);
    items.retain(|x| x != "!network" && x != "network");
    if block {
        items.push("!network".into());
    }
    let value = if items.is_empty() { None } else { Some(format!("shared={};", items.join(";"))) };
    // Rewrite only the shared= line of [Context], adding the section if it isn't there.
    let mut out: Vec<String> = Vec::new();
    let (mut in_context, mut had_context, mut written) = (false, false, false);
    for line in text.lines() {
        let l = line.trim();
        if l.starts_with('[') {
            if in_context && !written {
                out.extend(value.clone());
                written = true;
            }
            in_context = l == "[Context]";
            had_context |= in_context;
            out.push(line.to_string());
            continue;
        }
        if in_context && l.starts_with("shared=") {
            if !written {
                out.extend(value.clone());
                written = true;
            }
            continue;
        }
        out.push(line.to_string());
    }
    if in_context && !written {
        out.extend(value.clone());
        written = true;
    }
    if !had_context && !written {
        if let Some(v) = value {
            if !out.is_empty() {
                out.push(String::new());
            }
            out.push("[Context]".into());
            out.push(v);
        }
    }
    let _ = fs::create_dir_all(path.parent().unwrap());
    let ok = fs::write(&path, out.join("\n") + "\n").is_ok();
    if ok && block {
        // Closed so it starts again without network next time.
        let _ = Command::new("flatpak").args(["kill", id]).output();
    }
    ok
}

/// How many Shift apps are blocked.
pub fn blocked_count(ids: &[String]) -> usize {
    ids.iter().filter(|i| is_blocked(i)).count()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keeps_other_settings() {
        let dir = std::env::temp_dir().join(format!("shifttv-fw-{}", std::process::id()));
        std::env::set_var("HOME", &dir);
        let id = "org.example.TubeTV";
        let p = overrides(id);
        fs::create_dir_all(p.parent().unwrap()).unwrap();
        fs::write(&p, "[Context]\nfilesystems=xdg-videos;\nshared=ipc;\n\n[Environment]\nFOO=1\n").unwrap();
        assert!(!is_blocked(id));
        set_blocked(id, true);
        let t = fs::read_to_string(&p).unwrap();
        assert!(t.contains("shared=ipc;!network;") && t.contains("filesystems=xdg-videos;") && t.contains("FOO=1"));
        assert!(is_blocked(id));
        set_blocked(id, false);
        let t = fs::read_to_string(&p).unwrap();
        assert!(t.contains("shared=ipc;") && !t.contains("network"));
        // A new file.
        let id2 = "org.example.Quiz";
        set_blocked(id2, true);
        assert_eq!(fs::read_to_string(overrides(id2)).unwrap(), "[Context]\nshared=!network;\n");
        assert!(!set_blocked("../etc/passwd", true));
        assert!(!set_blocked("..", true));
        let _ = fs::remove_dir_all(dir);
    }
}

// System services (systemd), the Linux counterpart of Fire TV's background services. Blocking one
// needs administrator rights: Shift TV asks for the password in its own dialog and hands it to sudo
// on its input. The password is never saved or put on a command line. The block is systemd's own
// network control (IPAddressDeny), which applies to the running service at once and lasts through
// restarts; the service can still talk to this PC itself (localhost).

/// A running system service: unit name, its own description, whether it's blocked, and why it
/// can't be, if so.
#[derive(Clone)]
pub struct SystemService {
    pub unit: String,
    pub description: String,
    pub blocked: bool,
    pub essential: Option<&'static str>,
}

/// What this PC needs to keep working: never blocked.
const ESSENTIAL: [(&str, &str); 14] = [
    ("NetworkManager", "the network"),
    ("systemd-networkd", "the network"),
    ("systemd-resolved", "looking up web addresses"),
    ("wpa_supplicant", "Wi-Fi"),
    ("iwd", "Wi-Fi"),
    ("bluetooth", "Bluetooth"),
    ("dbus", "programs talking to each other"),
    ("polkit", "administrator permissions"),
    ("udisks2", "USB drives"),
    ("greetd", "starting Shift TV at boot"),
    ("gdm", "the login screen"),
    ("lightdm", "the login screen"),
    ("systemd-", "Linux itself"),
    ("getty", "the login screen"),
];

pub fn essential(unit: &str) -> Option<&'static str> {
    let name = unit.trim_end_matches(".service");
    ESSENTIAL.iter().find(|(n, _)| if n.ends_with('-') { name.starts_with(n) } else { name == *n || name.starts_with(&format!("{n}@")) }).map(|e| e.1)
}

/// A unit name, checked so it's safe to pass to systemctl.
fn valid_unit(u: &str) -> bool {
    u.ends_with(".service") && u.len() < 200 && !u.starts_with('-') && u.chars().all(|c| c.is_ascii_alphanumeric() || "-_.@:\\".contains(c))
}

/// `systemctl show` output: blocks of Key=Value lines, one block per unit.
fn parse_show(text: &str) -> Vec<SystemService> {
    text.split("\n\n")
        .filter_map(|block| {
            let field = |k: &str| block.lines().find_map(|l| l.strip_prefix(&format!("{k}="))).unwrap_or("").to_string();
            let unit = field("Id");
            if !valid_unit(&unit) {
                return None;
            }
            Some(SystemService {
                description: field("Description"),
                blocked: field("IPAddressDeny").contains("::/0") || field("IPAddressDeny").contains("0.0.0.0/0") || field("IPAddressDeny") == "any",
                essential: essential(&unit),
                unit,
            })
        })
        .collect()
}

/// The system services running now, by description.
pub fn system_services() -> Vec<SystemService> {
    let list = Command::new("systemctl").args(["list-units", "--type=service", "--state=running", "--no-legend", "--plain"]).output();
    let units: Vec<String> = list
        .map(|o| String::from_utf8_lossy(&o.stdout).lines().filter_map(|l| l.split_whitespace().next().map(String::from)).filter(|u| valid_unit(u)).collect())
        .unwrap_or_default();
    if units.is_empty() {
        return vec![];
    }
    let show = Command::new("systemctl").arg("show").args(["-p", "Id", "-p", "Description", "-p", "IPAddressDeny"]).args(&units).output();
    let mut v = show.map(|o| parse_show(&String::from_utf8_lossy(&o.stdout))).unwrap_or_default();
    v.sort_by(|a, b| a.description.to_lowercase().cmp(&b.description.to_lowercase()));
    v
}

/// Blocks or allows services, as administrator. Err says what went wrong.
pub fn apply_system(changes: &[(String, bool)], password: &str) -> Result<(), String> {
    use std::io::Write;
    if Command::new("sh").arg("-c").arg("command -v sudo").output().map(|o| !o.status.success()).unwrap_or(true) {
        return Err("Changing system services needs sudo, which isn't installed on this PC.".into());
    }
    for (unit, block) in changes {
        if !valid_unit(unit) || essential(unit).is_some() {
            continue;
        }
        let mut args = vec!["-S", "-k", "-p", "", "--", "systemctl", "set-property", unit.as_str()];
        // Blocked: no network except this PC itself. Allowed: both settings cleared.
        if *block {
            args.extend(["IPAddressDeny=any", "IPAddressAllow=localhost"]);
        } else {
            args.extend(["IPAddressDeny=", "IPAddressAllow="]);
        }
        let mut child = Command::new("sudo")
            .args(&args)
            .stdin(std::process::Stdio::piped())
            .stdout(std::process::Stdio::null())
            .stderr(std::process::Stdio::piped())
            .spawn()
            .map_err(|_| "Couldn't start sudo.".to_string())?;
        if let Some(mut stdin) = child.stdin.take() {
            let _ = writeln!(stdin, "{password}");
        }
        let out = child.wait_with_output().map_err(|_| "Couldn't start sudo.".to_string())?;
        if !out.status.success() {
            let err = String::from_utf8_lossy(&out.stderr).to_lowercase();
            return Err(if err.contains("incorrect password") || err.contains("sorry, try again") || err.contains("authentication failure") {
                "That password didn't work.".into()
            } else if err.contains("not in the sudoers") || err.contains("not allowed") {
                "This account can't make administrator changes.".into()
            } else {
                format!("Couldn't change {unit}.")
            });
        }
    }
    Ok(())
}

#[cfg(test)]
mod system_tests {
    use super::*;

    #[test]
    fn reads_systemctl_show() {
        let text = "Id=cups.service\nDescription=CUPS Scheduler\nIPAddressDeny=::/0 0.0.0.0/0\n\nId=NetworkManager.service\nDescription=Network Manager\nIPAddressDeny=\n\nId=bad;rm.service\nDescription=x\n";
        let v = parse_show(text);
        assert_eq!(v.len(), 2);
        assert!(v[0].blocked && v[0].essential.is_none() && v[0].description == "CUPS Scheduler");
        assert!(!v[1].blocked && v[1].essential == Some("the network"));
        assert_eq!(essential("systemd-journald.service"), Some("Linux itself"));
        assert_eq!(essential("getty@tty1.service"), Some("the login screen"));
        assert_eq!(essential("cups.service"), None);
    }
}
