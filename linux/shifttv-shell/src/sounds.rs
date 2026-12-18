//! Short clicks for moving around, selecting and going back (NavSounds.kt). The sounds are made on
//! the PC the first time (tiny decaying tones), so there are no audio files to license or ship.

use std::{f64::consts::PI, path::PathBuf, process::Command, sync::OnceLock};

#[derive(Clone, Copy)]
pub enum Sound {
    Move,
    Select,
    Back,
}

fn cache() -> PathBuf {
    let base = std::env::var("XDG_CACHE_HOME").map(PathBuf::from).unwrap_or_else(|_| PathBuf::from(std::env::var("HOME").unwrap_or_default()).join(".cache"));
    base.join("shifttv")
}

/// A mono 16-bit WAV of a sine tone with a fast exponential fade, at `volume`.
fn write_tone(path: &PathBuf, freq: f64, millis: u32, decay: f64, volume: f64) {
    let rate = 44_100u32;
    let samples = rate * millis / 1000;
    let mut data = Vec::with_capacity(samples as usize * 2);
    for i in 0..samples {
        let t = i as f64 / rate as f64;
        let v = (2.0 * PI * freq * t).sin() * (-decay * t).exp() * 0.8 * volume;
        data.extend_from_slice(&((v * i16::MAX as f64) as i16).to_le_bytes());
    }
    let mut out = Vec::with_capacity(44 + data.len());
    out.extend_from_slice(b"RIFF");
    out.extend_from_slice(&(36 + data.len() as u32).to_le_bytes());
    out.extend_from_slice(b"WAVEfmt ");
    out.extend_from_slice(&16u32.to_le_bytes());
    out.extend_from_slice(&1u16.to_le_bytes());
    out.extend_from_slice(&1u16.to_le_bytes());
    out.extend_from_slice(&rate.to_le_bytes());
    out.extend_from_slice(&(rate * 2).to_le_bytes());
    out.extend_from_slice(&2u16.to_le_bytes());
    out.extend_from_slice(&16u16.to_le_bytes());
    out.extend_from_slice(b"data");
    out.extend_from_slice(&(data.len() as u32).to_le_bytes());
    out.extend_from_slice(&data);
    let _ = std::fs::write(path, out);
}

/// The sound files and the program that plays them, set up once.
fn setup() -> &'static Option<(String, [PathBuf; 3])> {
    static S: OnceLock<Option<(String, [PathBuf; 3])>> = OnceLock::new();
    S.get_or_init(|| {
        // PipeWire, then PulseAudio, then ALSA.
        let player = ["pw-play", "paplay", "aplay"].into_iter().find(|p| Command::new("sh").arg("-c").arg(format!("command -v {p}")).output().is_ok_and(|o| o.status.success()))?;
        let dir = cache();
        let _ = std::fs::create_dir_all(&dir);
        // Fire TV's tones; the volume is baked in (move 0.35, select and back 0.45).
        let files = [dir.join("nav_move.wav"), dir.join("nav_select.wav"), dir.join("nav_back.wav")];
        let tones = [(1_800.0, 14, 260.0, 0.35), (1_100.0, 28, 140.0, 0.45), (700.0, 26, 150.0, 0.45)];
        for (f, (freq, ms, decay, vol)) in files.iter().zip(tones) {
            if !f.exists() {
                write_tone(f, freq, ms, decay, vol);
            }
        }
        Some((player.to_string(), files))
    })
}

/// Plays a click if navigation sounds are on.
pub fn play(s: Sound) {
    if !crate::settings::flag("nav_sounds", true) {
        return;
    }
    let Some((player, files)) = setup() else { return };
    let file = files[s as usize].clone();
    let mut cmd = Command::new(player);
    if player == "aplay" {
        cmd.arg("-q");
    }
    cmd.arg(file);
    // Played in the background; the thread waits so the finished player doesn't linger.
    std::thread::spawn(move || {
        let _ = cmd.status();
    });
}
