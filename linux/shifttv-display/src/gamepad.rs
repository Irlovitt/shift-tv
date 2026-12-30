//! Game controllers as remotes: the D-pad or left stick moves, the bottom button is OK, the right one is
//! Back, and the Xbox, PS or Home button goes Home. Read straight from the kernel (`/dev/input`), which
//! lets whoever is using the screen read controllers. Remotes and keyboards don't come through here.

use std::{
    collections::HashMap,
    fs::File,
    io::Read,
    os::{fd::AsRawFd, unix::fs::OpenOptionsExt},
    path::PathBuf,
    time::{Duration, Instant},
};

use smithay::reexports::calloop::channel::Sender;

/// What a controller button means in Shift TV.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Pad {
    Up,
    Down,
    Left,
    Right,
    Ok,
    Back,
    /// Start or Options: play and pause.
    Play,
    /// The top or left button: the player's options.
    Options,
    Home,
}

/// `struct input_event` on 64-bit Linux.
const EVENT: usize = 24;
const EV_KEY: u16 = 1;
const EV_ABS: u16 = 3;
const BTN_SOUTH: u16 = 0x130;
const NINTENDO: &str = "057e";

/// Where a direction comes from; a controller can have all three.
#[derive(Clone, Copy)]
enum From {
    Stick = 0,
    Hat = 1,
    Buttons = 2,
}

/// One controller's buttons and directions, turned into presses and releases.
struct Reader {
    nintendo: bool,
    /// Lowest and highest value of the left stick, across and down.
    range: [(i32, i32); 2],
    stick: [f32; 2],
    hat: [i32; 2],
    dpad: [bool; 4],
    from: [Option<Pad>; 3],
    moving: Option<Pad>,
    held: Vec<Pad>,
}

impl Reader {
    fn new(nintendo: bool, range: [(i32, i32); 2]) -> Self {
        Reader { nintendo, range, stick: [0.0; 2], hat: [0; 2], dpad: [false; 4], from: [None; 3], moving: None, held: Vec::new() }
    }

    fn event(&mut self, kind: u16, code: u16, value: i32, out: &mut Vec<(Pad, bool)>) {
        match (kind, code) {
            (EV_KEY, 0x220..=0x223) => {
                self.dpad[(code - 0x220) as usize] = value != 0;
                let i = self.dpad.iter().position(|d| *d);
                self.go(From::Buttons, i.map(|i| [Pad::Up, Pad::Down, Pad::Left, Pad::Right][i]), out);
            }
            (EV_KEY, _) => {
                // Nintendo's OK (A) is on the right and Back (B) at the bottom.
                let pad = match code {
                    BTN_SOUTH => if self.nintendo { Pad::Back } else { Pad::Ok },
                    0x131 => if self.nintendo { Pad::Ok } else { Pad::Back },
                    0x133 | 0x134 => Pad::Options,
                    0x13b => Pad::Play,
                    0x13c => Pad::Home,
                    _ => return,
                };
                match value {
                    0 => self.release(pad, out),
                    1 if !self.held.contains(&pad) => {
                        self.held.push(pad);
                        out.push((pad, true));
                    }
                    _ => {}
                }
            }
            (EV_ABS, 0 | 1) => {
                let i = code as usize;
                let (lo, hi) = self.range[i];
                self.stick[i] = ((value - lo) as f32 / (hi - lo).max(1) as f32) * 2.0 - 1.0;
                let [x, y] = self.stick;
                // Pushed well over to start; let most of the way back to stop. The stronger direction wins.
                let edge = if self.from[From::Stick as usize].is_some() { 0.4 } else { 0.6 };
                let dir = if x.abs().max(y.abs()) < edge {
                    None
                } else if x.abs() > y.abs() {
                    Some(if x < 0.0 { Pad::Left } else { Pad::Right })
                } else {
                    Some(if y < 0.0 { Pad::Up } else { Pad::Down })
                };
                self.go(From::Stick, dir, out);
            }
            (EV_ABS, 16 | 17) => {
                self.hat[(code - 16) as usize] = value;
                let dir = match self.hat {
                    [x, _] if x < 0 => Some(Pad::Left),
                    [x, _] if x > 0 => Some(Pad::Right),
                    [_, y] if y < 0 => Some(Pad::Up),
                    [_, y] if y > 0 => Some(Pad::Down),
                    _ => None,
                };
                self.go(From::Hat, dir, out);
            }
            _ => {}
        }
    }

    fn release(&mut self, pad: Pad, out: &mut Vec<(Pad, bool)>) {
        if let Some(i) = self.held.iter().position(|p| *p == pad) {
            self.held.remove(i);
            out.push((pad, false));
        }
    }

    /// One direction at a time, whichever part of the controller it comes from.
    fn go(&mut self, from: From, dir: Option<Pad>, out: &mut Vec<(Pad, bool)>) {
        self.from[from as usize] = dir;
        let now = self.from[1].or(self.from[2]).or(self.from[0]);
        if now == self.moving {
            return;
        }
        if let Some(d) = self.moving.take() {
            out.push((d, false));
        }
        if let Some(d) = now {
            out.push((d, true));
        }
        self.moving = now;
    }

    /// Lets go of everything: the controller was switched off or unplugged.
    fn gone(&mut self, out: &mut Vec<(Pad, bool)>) {
        out.extend(self.moving.take().into_iter().chain(self.held.drain(..)).map(|p| (p, false)));
    }
}

/// Whether the kernel lists a gamepad's main button for a device ("7fdb000000000000 0 0 0 0": 64 keys a
/// word, highest first).
fn is_gamepad(keys: &str) -> bool {
    let bit = BTN_SOUTH as usize;
    let word = keys.split_whitespace().rev().nth(bit / 64).and_then(|w| u64::from_str_radix(w, 16).ok()).unwrap_or(0);
    word >> (bit % 64) & 1 == 1
}

fn stick_range(file: &File, axis: u8) -> (i32, i32) {
    // EVIOCGABS: value, minimum, maximum, fuzz, flat, resolution.
    let mut info = [0i32; 6];
    let request = 0x8018_4540u64 + axis as u64;
    // SAFETY: the kernel writes exactly the 24 bytes `info` holds.
    let ok = unsafe { libc::ioctl(file.as_raw_fd(), request as _, info.as_mut_ptr()) } >= 0;
    if ok && info[2] > info[1] { (info[1], info[2]) } else { (-32768, 32767) }
}

fn open(name: &str) -> Option<(File, Reader)> {
    let about = PathBuf::from("/sys/class/input").join(name).join("device");
    let read = |f: &str| std::fs::read_to_string(about.join(f)).unwrap_or_default();
    if !is_gamepad(&read("capabilities/key")) {
        return None;
    }
    let file = File::options().read(true).custom_flags(libc::O_NONBLOCK | libc::O_CLOEXEC).open(format!("/dev/input/{name}")).ok()?;
    let range = [stick_range(&file, 0), stick_range(&file, 1)];
    Some((file, Reader::new(read("id/vendor").trim() == NINTENDO, range)))
}

/// Watches for controllers and sends what's pressed, for as long as Shift TV runs.
pub fn watch(tx: Sender<(Pad, bool)>) {
    std::thread::spawn(move || {
        let mut pads: HashMap<String, (File, Reader)> = HashMap::new();
        let mut looked: Option<Instant> = None;
        loop {
            // New controllers are noticed within two seconds.
            if looked.is_none_or(|t| t.elapsed() >= Duration::from_secs(2)) {
                looked = Some(Instant::now());
                for e in std::fs::read_dir("/dev/input").into_iter().flatten().flatten() {
                    let name = e.file_name().to_string_lossy().into_owned();
                    if name.starts_with("event") && !pads.contains_key(&name) {
                        if let Some(p) = open(&name) {
                            pads.insert(name, p);
                        }
                    }
                }
            }
            let mut fds: Vec<libc::pollfd> = pads.values().map(|(f, _)| libc::pollfd { fd: f.as_raw_fd(), events: libc::POLLIN, revents: 0 }).collect();
            // SAFETY: `fds` holds `fds.len()` entries, and their files stay open in `pads`.
            unsafe { libc::poll(fds.as_mut_ptr(), fds.len() as _, 2000) };
            let mut out = Vec::new();
            pads.retain(|_, (file, reader)| {
                let mut buf = [0u8; EVENT * 32];
                loop {
                    match file.read(&mut buf) {
                        Ok(n) if n > 0 => {
                            for e in buf[..n].chunks_exact(EVENT) {
                                let (kind, code) = (u16::from_ne_bytes([e[16], e[17]]), u16::from_ne_bytes([e[18], e[19]]));
                                reader.event(kind, code, i32::from_ne_bytes([e[20], e[21], e[22], e[23]]), &mut out);
                            }
                        }
                        Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => return true,
                        Err(e) if e.kind() == std::io::ErrorKind::Interrupted => {}
                        _ => {
                            reader.gone(&mut out);
                            return false;
                        }
                    }
                }
            });
            for o in out {
                if tx.send(o).is_err() {
                    return;
                }
            }
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    fn play(r: &mut Reader, events: &[(u16, u16, i32)]) -> Vec<(Pad, bool)> {
        let mut out = Vec::new();
        for (k, c, v) in events {
            r.event(*k, *c, *v, &mut out);
        }
        out
    }

    #[test]
    fn finds_gamepads() {
        // An Xbox controller, a keyboard, and nothing.
        assert!(is_gamepad("7cdb000000000000 0 0 0 0"));
        assert!(!is_gamepad("1000000000007 ff9f207ac14057ff febeffdfffefffff fffffffffffffffe"));
        assert!(!is_gamepad(""));
    }

    #[test]
    fn buttons() {
        let mut xbox = Reader::new(false, [(-32768, 32767); 2]);
        assert_eq!(play(&mut xbox, &[(1, 0x130, 1), (1, 0x130, 0), (1, 0x131, 1), (1, 0x13c, 1)]), [(Pad::Ok, true), (Pad::Ok, false), (Pad::Back, true), (Pad::Home, true)]);
        let mut out = Vec::new();
        xbox.gone(&mut out);
        assert_eq!(out, [(Pad::Back, false), (Pad::Home, false)]);
        let mut switch = Reader::new(true, [(-32768, 32767); 2]);
        assert_eq!(play(&mut switch, &[(1, 0x131, 1), (1, 0x130, 1)]), [(Pad::Ok, true), (Pad::Back, true)]);
    }

    #[test]
    fn directions() {
        // PlayStation: the stick goes from 0 to 255, resting near 128.
        let mut ps = Reader::new(false, [(0, 255); 2]);
        assert_eq!(play(&mut ps, &[(3, 0, 131), (3, 1, 125), (3, 0, 180)]), []);
        assert_eq!(play(&mut ps, &[(3, 0, 255), (3, 0, 190)]), [(Pad::Right, true)]);
        assert_eq!(play(&mut ps, &[(3, 1, 0), (3, 0, 128), (3, 1, 128)]), [(Pad::Right, false), (Pad::Up, true), (Pad::Up, false)]);
        assert_eq!(play(&mut ps, &[(3, 17, 1), (3, 17, 0)]), [(Pad::Down, true), (Pad::Down, false)]);
        assert_eq!(play(&mut ps, &[(1, 0x222, 1), (1, 0x222, 0)]), [(Pad::Left, true), (Pad::Left, false)]);
    }
}
