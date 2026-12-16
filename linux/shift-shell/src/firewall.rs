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
        let dir = std::env::temp_dir().join(format!("shift-fw-{}", std::process::id()));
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
