//! Web requests through curl (standard on Linux), so Shift needs no HTTP library. The address,
//! headers and any token go to curl on its input, never its command line, where other programs on
//! the PC could read them.

use std::{
    io::Write,
    path::Path,
    process::{Command, Stdio},
};

/// A value quoted for curl's config format.
fn quote(s: &str) -> String {
    let mut out = String::from("\"");
    for c in s.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' | '\r' => {}
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

fn config(method: &str, url: &str, headers: &[(&str, &str)], timeout: u32, body: Option<&str>, output: Option<&Path>) -> String {
    let mut c = format!("url = {}\nsilent\nshow-error\nfail\nlocation\nmax-time = {timeout}\nconnect-timeout = {}\n", quote(url), timeout.min(8));
    if method != "GET" {
        c += &format!("request = {}\n", quote(method));
    }
    for (k, v) in headers {
        c += &format!("header = {}\n", quote(&format!("{k}: {v}")));
    }
    if let Some(b) = body {
        c += &format!("data-binary = {}\n", quote(b));
    } else if method == "POST" {
        c += "data = \"\"\n";
    }
    if let Some(o) = output {
        c += &format!("output = {}\n", quote(&o.to_string_lossy()));
    }
    c
}

fn run(cfg: String) -> Option<Vec<u8>> {
    let mut child = Command::new("curl").args(["-K", "-"]).stdin(Stdio::piped()).stdout(Stdio::piped()).stderr(Stdio::null()).spawn().ok()?;
    child.stdin.take()?.write_all(cfg.as_bytes()).ok()?;
    let out = child.wait_with_output().ok()?;
    out.status.success().then_some(out.stdout)
}

/// The body of a successful request, or None.
pub fn request(method: &str, url: &str, headers: &[(&str, &str)], timeout: u32, body: Option<&str>) -> Option<String> {
    run(config(method, url, headers, timeout, body, None)).map(|b| String::from_utf8_lossy(&b).to_string())
}

pub fn get(url: &str, headers: &[(&str, &str)]) -> Option<String> {
    request("GET", url, headers, 15, None)
}

/// Saves a download to `to` (via a temporary file, so a half download never shows).
pub fn download(url: &str, to: &Path, timeout: u32) -> bool {
    let part = to.with_extension("part");
    let ok = run(config("GET", url, &[], timeout, None, Some(&part))).is_some() && std::fs::rename(&part, to).is_ok();
    if !ok {
        let _ = std::fs::remove_file(&part);
    }
    ok
}

/// A string as JSON.
pub fn json_str(s: &str) -> String {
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

/// Percent-encodes a value for a web address.
pub fn enc(s: &str) -> String {
    s.bytes()
        .map(|b| match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => (b as char).to_string(),
            _ => format!("%{b:02X}"),
        })
        .collect()
}

#[cfg(test)]
mod tests {
    #[test]
    fn config_keeps_secrets_quoted() {
        let c = super::config("GET", "https://x/a?t=\"1\"", &[("X-Plex-Token", "abc")], 5, None, None);
        assert!(c.contains("url = \"https://x/a?t=\\\"1\\\"\"") && c.contains("header = \"X-Plex-Token: abc\""));
        assert_eq!(super::enc("/library/a b"), "%2Flibrary%2Fa%20b");
    }
}
