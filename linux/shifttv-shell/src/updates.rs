//! Shift updates (Updater.kt and QuickPanel's UpdateButton): checks this project's "latest" GitHub
//! release, downloads shifttv-shell and shifttv-display, checks each file's SHA-256 against the digest
//! GitHub publishes for it, and swaps them in. The interface restarts by itself; the display part
//! is used from the next time the PC starts.

use std::{
    fs,
    os::unix::fs::PermissionsExt,
    path::{Path, PathBuf},
    process::{Command, Stdio},
    sync::Mutex,
    time::Duration,
};

use crate::{crypto, shiftapp::Json};

const API: &str = "https://api.github.com/repos/Irlovitt/shift-tv/releases/tags/latest";
const FILES: [&str; 2] = ["shifttv-shell", "shifttv-display"];

#[derive(Clone, PartialEq)]
pub enum State {
    Idle,
    Checking,
    /// A newer build: its number.
    Available(u32),
    /// Downloading, percent.
    Downloading(u32),
    /// Installed; the interface restarts in a moment.
    Done,
    Failed(String),
}

static STATE: Mutex<State> = Mutex::new(State::Idle);

pub fn state() -> State {
    STATE.lock().map(|s| s.clone()).unwrap_or(State::Idle)
}

fn set(s: State) {
    if let Ok(mut g) = STATE.lock() {
        *g = s;
    }
}

/// This build's number (GitHub Actions' run number), or 0 for a build made elsewhere.
pub fn installed() -> u32 {
    option_env!("GITHUB_RUN_NUMBER").and_then(|n| n.parse().ok()).unwrap_or(0)
}

fn curl(args: &[&str]) -> Option<String> {
    let o = Command::new("curl").args(["-fsSL", "--max-time", "20"]).args(args).output().ok()?;
    o.status.success().then(|| String::from_utf8_lossy(&o.stdout).to_string())
}

/// (build number, [(name, url, size, sha256)]) of the latest release.
fn latest() -> Option<(u32, Vec<(String, String, u64, Option<String>)>)> {
    let text = curl(&["-H", "Accept: application/vnd.github+json", API])?;
    let j = Json::parse(&text)?;
    let body = j.get("body").and_then(Json::str).unwrap_or("");
    let build = body.split("versionCode:").nth(1)?.split_whitespace().next()?.parse().ok()?;
    let mut assets = Vec::new();
    if let Some(Json::List(list)) = j.get("assets") {
        for a in list {
            let name = a.get("name").and_then(Json::str).unwrap_or("").to_string();
            if FILES.contains(&name.as_str()) {
                let url = a.get("browser_download_url").and_then(Json::str).unwrap_or("").to_string();
                let size = a.get("size").and_then(Json::num).unwrap_or(0.0) as u64;
                let digest = a.get("digest").and_then(Json::str).and_then(|d| d.strip_prefix("sha256:")).map(String::from);
                assets.push((name, url, size, digest));
            }
        }
    }
    Some((build, assets))
}

/// Checks for a newer build in the background.
pub fn check() {
    set(State::Checking);
    std::thread::spawn(|| match latest() {
        Some((build, _)) if build > installed() => set(State::Available(build)),
        Some(_) => set(State::Idle),
        None => set(State::Failed("Couldn't reach GitHub to check. Check the internet connection and try again.".into())),
    });
}

/// Where Shift's programs are: next to this one.
fn install_dir() -> Option<PathBuf> {
    std::env::current_exe().ok()?.parent().map(Path::to_path_buf)
}

/// Downloads, checks and installs the latest build in the background.
pub fn update() {
    set(State::Downloading(0));
    std::thread::spawn(|| {
        if let Err(why) = install() {
            set(State::Failed(why));
        }
    });
}

fn install() -> Result<(), String> {
    let dir = install_dir().ok_or("Couldn't find where Shift TV is installed.")?;
    let probe = dir.join(".shifttv-write-test");
    if fs::write(&probe, b"").is_err() {
        return Err(format!("Shift TV is installed in {}, which it can't change by itself. Run Shift TV's installer again to update.", dir.display()));
    }
    let _ = fs::remove_file(&probe);
    let (_, assets) = latest().ok_or("Couldn't reach GitHub. Check the internet connection and try again.")?;
    if assets.len() < FILES.len() {
        return Err("The latest release doesn't have Shift TV for Linux in it yet. Try again later.".into());
    }
    let total: u64 = assets.iter().map(|a| a.2).sum::<u64>().max(1);
    let mut done = 0u64;
    let mut staged = Vec::new();
    for (name, url, size, digest) in &assets {
        let tmp = dir.join(format!(".{name}.new"));
        let mut child = Command::new("curl").args(["-fsSL", "--max-time", "600", "-o"]).arg(&tmp).arg(url).stdout(Stdio::null()).stderr(Stdio::null()).spawn().map_err(|_| "curl isn't installed on this PC.".to_string())?;
        // Progress: how much of the file has arrived.
        let ok = loop {
            if let Ok(Some(status)) = child.try_wait() {
                break status.success();
            }
            let got = fs::metadata(&tmp).map(|m| m.len()).unwrap_or(0);
            set(State::Downloading((((done + got) * 100) / total).min(99) as u32));
            std::thread::sleep(Duration::from_millis(200));
        };
        if !ok {
            let _ = fs::remove_file(&tmp);
            return Err("The update didn't download. Check the internet connection and try again.".into());
        }
        // The file must match the SHA-256 GitHub published for it.
        let bytes = fs::read(&tmp).map_err(|_| "Couldn't read the download.".to_string())?;
        match digest {
            Some(d) if crypto::hex(&crypto::sha256(&bytes)) == d.to_lowercase() => {}
            Some(_) => {
                let _ = fs::remove_file(&tmp);
                return Err(format!("The downloaded {name} didn't match GitHub's checksum, so it wasn't installed."));
            }
            None => {
                let _ = fs::remove_file(&tmp);
                return Err("GitHub didn't give a checksum for the update, so it wasn't installed.".into());
            }
        }
        let _ = fs::set_permissions(&tmp, fs::Permissions::from_mode(0o755));
        // It has to run on this PC (the right libraries, the right processor) before it replaces
        // anything; otherwise Shift would be left unable to start.
        let runs = Command::new(&tmp).arg("--version").stdout(Stdio::null()).stderr(Stdio::null()).status().is_ok_and(|s| s.success());
        if !runs {
            let _ = fs::remove_file(&tmp);
            return Err(format!("The new {name} doesn't run on this PC, so nothing was changed. Shift TV will try again with the next build."));
        }
        done += size;
        staged.push((tmp, dir.join(name)));
    }
    // Swap them in only once both are good.
    for (tmp, dest) in staged {
        fs::rename(&tmp, &dest).map_err(|_| "Couldn't replace Shift TV's files.".to_string())?;
    }
    set(State::Done);
    // shifttv-display starts the new interface a moment after this one closes.
    std::thread::sleep(Duration::from_secs(3));
    std::process::exit(0);
}

#[cfg(test)]
mod tests {
    #[test]
    fn reads_a_real_release() {
        let Ok(text) = std::fs::read_to_string("/tmp/rel.json") else { return };
        let j = crate::shiftapp::Json::parse(&text).expect("parses");
        let body = j.get("body").and_then(crate::shiftapp::Json::str).unwrap();
        let build: u32 = body.split("versionCode:").nth(1).unwrap().split_whitespace().next().unwrap().parse().unwrap();
        assert!(build > 100);
        let Some(crate::shiftapp::Json::List(assets)) = j.get("assets") else { panic!("assets") };
        assert!(assets.iter().any(|a| a.get("digest").and_then(crate::shiftapp::Json::str).is_some_and(|d| d.starts_with("sha256:"))));
    }
}
