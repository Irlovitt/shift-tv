//! Pairing one Bluetooth device, through one bluetoothctl kept open for as long as it takes. Some devices
//! want a code: a keyboard types the one on screen, others show their own to compare or type here.

use std::{
    io::{Read, Write},
    process::{Command, Stdio},
    sync::{
        atomic::{AtomicU64, Ordering},
        mpsc, Mutex,
    },
    time::{Duration, Instant},
};

use crate::{
    screens::NameInput,
    sheet::{Flow, Item, Screen, Sheet, Style},
};

#[derive(Clone, Debug, PartialEq)]
enum Step {
    Working,
    /// Type this on the device.
    Show(String),
    /// Check the device shows the same.
    Compare(String),
    /// Type what the device shows.
    Enter,
    Done,
    Failed(&'static str),
}

struct Session {
    step: Step,
    /// Lines for bluetoothctl.
    input: mpsc::Sender<String>,
    id: u64,
}

static SESSION: Mutex<Option<Session>> = Mutex::new(None);
static COUNT: AtomicU64 = AtomicU64::new(0);

/// How long a person gets to type a code.
const TIME: Duration = Duration::from_secs(90);

/// bluetoothctl's output without its colors and cursor movements.
fn plain(out: &str) -> String {
    let mut s = String::with_capacity(out.len());
    let mut chars = out.chars();
    while let Some(c) = chars.next() {
        match c {
            '\u{1b}' => {
                if chars.next() == Some('[') {
                    chars.by_ref().find(|c| c.is_ascii_alphabetic());
                }
            }
            '\u{1}' | '\u{2}' | '\r' => {}
            c => s.push(c),
        }
    }
    s
}

/// What bluetoothctl last asked for or reported, from everything it has printed since `pair`.
fn read_step(out: &str) -> Step {
    let digits = |s: &str| s.trim_start().chars().take_while(|c| c.is_ascii_alphanumeric()).collect::<String>();
    let mut last: (usize, Step) = (0, Step::Working);
    let mut see = |mark: &str, step: &dyn Fn(&str) -> Step| {
        if let Some(i) = out.rfind(mark) {
            if i >= last.0 {
                last = (i, step(&out[i + mark.len()..]));
            }
        }
    };
    see("] PIN code: ", &|r| Step::Show(digits(r)));
    see("] Passkey: ", &|r| Step::Show(digits(r)));
    see("Confirm passkey ", &|r| Step::Compare(digits(r)));
    see("Enter PIN code:", &|_| Step::Enter);
    see("Enter passkey (number in 0-999999):", &|_| Step::Enter);
    see("Pairing successful", &|_| Step::Done);
    see("not available", &|_| Step::Failed("It isn't in pairing mode any more. Put it in pairing mode and try again."));
    see("Failed to pair", &|r| {
        Step::Failed(if r.contains("Authentication") {
            "The code didn't match, or it took too long. Try again."
        } else if r.contains("AlreadyExists") {
            "It's already paired. Forget it first, then pair it again."
        } else {
            "It didn't answer. Put it in pairing mode and try again."
        })
    });
    last.1
}

fn set(id: u64, step: Step) {
    if let Some(s) = SESSION.lock().ok().as_mut().and_then(|g| g.as_mut()).filter(|s| s.id == id) {
        s.step = step;
    }
}

/// Answers the device's question.
fn send(line: &str) {
    if let Some(s) = SESSION.lock().ok().as_mut().and_then(|g| g.as_mut()) {
        s.step = Step::Working;
        let _ = s.input.send(line.into());
    }
}

/// Starts pairing with `mac`, which must be a checked address.
pub fn start(mac: &str, name: &str) -> Pairing {
    let (tx, rx) = mpsc::channel::<String>();
    let id = COUNT.fetch_add(1, Ordering::SeqCst);
    if let Ok(mut s) = SESSION.lock() {
        *s = Some(Session { step: Step::Working, input: tx, id });
    }
    let m = mac.to_string();
    std::thread::spawn(move || {
        let step = run(id, &m, rx);
        set(id, step);
    });
    Pairing { name: name.into() }
}

fn run(id: u64, mac: &str, lines: mpsc::Receiver<String>) -> Step {
    const NO: Step = Step::Failed("Bluetooth isn't answering on this PC.");
    let Ok(mut child) = Command::new("bluetoothctl").stdin(Stdio::piped()).stdout(Stdio::piped()).stderr(Stdio::null()).spawn() else { return NO };
    let (Some(mut stdin), Some(mut stdout)) = (child.stdin.take(), child.stdout.take()) else { return NO };
    let (tx, output) = mpsc::channel::<Vec<u8>>();
    std::thread::spawn(move || {
        let mut buf = [0u8; 4096];
        while let Ok(n) = stdout.read(&mut buf) {
            if n == 0 || tx.send(buf[..n].to_vec()).is_err() {
                break;
            }
        }
    });
    let mut write = |l: &str| stdin.write_all(format!("{l}\n").as_bytes()).and_then(|_| stdin.flush()).is_ok();
    let mut raw: Vec<u8> = Vec::new();
    let mut paired_at: Option<usize> = None; // where in the output `pair` was sent
    let mut allowed = 0;
    let begun = Instant::now();
    let mut step = Step::Working;
    let end = loop {
        match output.recv_timeout(Duration::from_millis(100)) {
            Ok(b) => {
                raw.extend(b);
                continue; // read everything there is before deciding
            }
            Err(mpsc::RecvTimeoutError::Disconnected) => break if paired_at.is_some() { Step::Failed("Bluetooth stopped. Try again.") } else { NO },
            Err(mpsc::RecvTimeoutError::Timeout) => {}
        }
        let text = plain(&String::from_utf8_lossy(&raw));
        let Some(from) = paired_at else {
            // Ready once it can answer the device's questions.
            if text.contains("Agent registered") {
                paired_at = Some(text.len());
                write(&format!("pair {mac}"));
            } else if begun.elapsed() > Duration::from_secs(8) {
                break NO;
            }
            continue;
        };
        let new = text.get(from..).unwrap_or("");
        // Choosing the device already said yes to these.
        let asks = new.matches("Accept pairing (yes/no):").count() + new.matches("Authorize service").count();
        if asks > allowed {
            allowed = asks;
            write("yes");
        }
        while let Ok(l) = lines.try_recv() {
            write(&l);
        }
        let now = read_step(new);
        if matches!(now, Step::Done | Step::Failed(_)) {
            break now;
        }
        if now != step {
            step = now.clone();
            set(id, now);
            }
        // Another device was chosen, or this one was cancelled.
        let mine = SESSION.lock().ok().is_some_and(|g| g.as_ref().is_some_and(|s| s.id == id));
        if !mine || begun.elapsed() > TIME {
            // Closing bluetoothctl (below) makes BlueZ cancel. A command typed here could be taken as
            // the answer to a question it's asking.
            break Step::Failed("It took too long. Put it in pairing mode and try again.");
        }
    };
    if end == Step::Done {
        // Trusted devices reconnect by themselves.
        write(&format!("trust {mac}"));
        write(&format!("connect {mac}"));
        let until = Instant::now() + Duration::from_secs(8);
        let from = raw.len();
        while Instant::now() < until {
            if let Ok(b) = output.recv_timeout(Duration::from_millis(200)) {
                raw.extend(b);
            }
            let t = String::from_utf8_lossy(&raw[from..]);
            if t.contains("Connection successful") || t.contains("Failed to connect") {
                break;
            }
        }
    }
    let _ = child.kill();
    let _ = child.wait();
    end
}

/// The dialog that follows along.
pub struct Pairing {
    name: String,
}

impl Screen for Pairing {
    fn build(&mut self) -> Sheet {
        let step = SESSION.lock().ok().and_then(|g| g.as_ref().map(|s| s.step.clone())).unwrap_or(Step::Working);
        let button = |t: &str, id: &str| Item::Button(t.into(), id.into());
        let n = &self.name;
        // Cancel's id differs between steps, so the highlight moves to each new question's first button.
        let items = match step {
            Step::Working => vec![Item::Quiet("Pairing\u{2026}".into()), button("Cancel", "stop")],
            Step::Show(code) => vec![
                Item::Quiet(format!("On {n}, type this code and press Enter:")),
                Item::Code(code),
                button("Cancel", "cancel"),
            ],
            Step::Compare(code) => vec![
                Item::Quiet(format!("Does {n} show this code?")),
                Item::Code(code),
                button("Yes, pair", "yes"),
                button("No, cancel", "no"),
            ],
            Step::Enter => vec![Item::Quiet(format!("{n} needs a code. It's on its screen or in its manual, often 0000.")), button("Type the code", "type"), button("Cancel", "cancel")],
            Step::Done => vec![Item::Text(format!("{n} is paired. It reconnects by itself from now on.")), button("OK", "close")],
            Step::Failed(why) => vec![Item::Alert(why.into()), button("OK", "close")],
        };
        Sheet { style: Style::Dialog(560.0), title: format!("Pair {n}"), items }
    }

    fn back(&mut self) -> Flow {
        if let Ok(mut s) = SESSION.lock() {
            *s = None;
        }
        Flow::Close
    }

    fn ok(&mut self, id: &str) -> Flow {
        match id {
            "yes" => {
                send("yes");
                Flow::Stay
            }
            "type" => Flow::Push(Box::new(
                NameInput::new(
                    "Type the code",
                    "",
                    Box::new(|code| {
                        // One word, so it can only ever be an answer.
                        if !code.is_empty() && code.chars().all(|c| c.is_ascii_alphanumeric()) {
                            send(&code);
                        }
                        Flow::Stay
                    }),
                )
                .long(16)
                .action("Pair"),
            )),
            _ => self.back(),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_bluetoothctl() {
        let of = |s: &str| read_step(&plain(s));
        assert_eq!(of("Attempting to pair with AA:BB:CC:DD:EE:FF\r\n"), Step::Working);
        assert_eq!(of("[\u{1b}[0;94magent\u{1b}[0m] PIN code: 481920\r\n"), Step::Show("481920".into()));
        assert_eq!(of("[\u{1b}[0;91magent\u{1b}[0m] Passkey: \u{1b}[1;90m04\u{1b}[0m1234\r\n"), Step::Show("041234".into()));
        assert_eq!(of("[agent] Confirm passkey 001234 (yes/no): "), Step::Compare("001234".into()));
        assert_eq!(of("[agent] Enter PIN code: "), Step::Enter);
        assert_eq!(of("[agent] PIN code: 1234\nPairing successful\n"), Step::Done);
        assert!(matches!(of("Failed to pair: org.bluez.Error.AuthenticationFailed\n"), Step::Failed(w) if w.contains("code")));
    }
}
