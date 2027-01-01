//! Set up TV tuners: HDHomeRun network tuners and USB TV tuners, each scanned for channels.

use std::sync::{Arc, Mutex};

use crate::{
    livetv::{self, Hdhr, ScanState},
    screens::NameInput,
    sheet::{Flow, Item, Screen, Sheet, Style},
};

fn button(label: impl Into<String>, id: &str) -> Item {
    Item::Button(label.into(), id.into())
}

#[derive(Default)]
struct Found {
    hdhr: Option<Vec<Hdhr>>,
    /// Each HDHomeRun's signal sources ("Antenna", "Cable").
    sources: Vec<Vec<String>>,
}

#[derive(Default)]
pub struct TunerSetup {
    found: Arc<Mutex<Found>>,
    started: bool,
    /// The scan running now: which tuner ("hdhr:<i>" or "usb:<adapter>") and how it's going.
    scan: Option<(String, Arc<Mutex<ScanState>>)>,
    message: Option<String>,
}

/// Looks for HDHomeRuns in the background; the screen says so until they're in.
fn look(found: Arc<Mutex<Found>>) {
    if let Ok(mut f) = found.lock() {
        f.hdhr = None;
    }
    std::thread::spawn(move || {
        let list = livetv::hdhr_devices();
        let sources = list.iter().map(|d| livetv::hdhr_status(d).map(|s| s.sources).unwrap_or_else(|| vec!["Antenna".into()])).collect();
        if let Ok(mut f) = found.lock() {
            f.hdhr = Some(list);
            f.sources = sources;
        }
    });
}

fn state() -> Arc<Mutex<ScanState>> {
    Arc::new(Mutex::new(ScanState { scanning: true, progress: 0, found: 0, sources: vec![], message: None }))
}

impl Screen for TunerSetup {
    /// The first tuner's scan, once one is found.
    fn start(&self) -> Option<String> {
        let network = self.found.lock().is_ok_and(|f| f.hdhr.as_ref().is_some_and(|l| !l.is_empty()));
        Some(if network { "hdhr:0:0".into() } else { livetv::usb_tuners().first().map(|a| format!("usb:{a}:0")).unwrap_or("address".into()) })
    }

    fn build(&mut self) -> Sheet {
        if !self.started {
            self.started = true;
            look(self.found.clone());
        }
        let mut v = vec![Item::Quiet("Shift TV scans with your tuner and lists the channels in Live TV. Scans take a few minutes.".into())];

        // A scan in progress, or how the last one ended.
        if let Some((_, st)) = &self.scan {
            if let Ok(s) = st.lock() {
                if s.scanning {
                    v.push(Item::Progress(format!("Scanning\u{2026} {}% \u{00b7} {} channels so far", s.progress, s.found), true, s.progress as f32 / 100.0, "busy".into()));
                } else if let Some(m) = &s.message {
                    v.push(Item::Note(m.clone()));
                }
            }
        }
        if let Some(m) = &self.message {
            v.push(Item::Alert(m.clone()));
        }
        let busy = self.scan.as_ref().is_some_and(|(_, s)| s.lock().map(|s| s.scanning).unwrap_or(false));

        v.push(Item::Section("HDHomeRun".into()));
        let f = self.found.lock().expect("found");
        match &f.hdhr {
            None => v.push(Item::Quiet("Looking on your network\u{2026}".into())),
            Some(list) if list.is_empty() => v.push(Item::Quiet("None found on your network.".into())),
            Some(list) => {
                for (i, d) in list.iter().enumerate() {
                    v.push(Item::Text(format!("{} \u{00b7} {} tuners \u{00b7} {}", d.name, d.tuners, d.base.trim_start_matches("http://"))));
                    if !busy {
                        for (j, src) in f.sources.get(i).cloned().unwrap_or_default().iter().enumerate() {
                            v.push(button(format!("Scan {} channels", src.to_lowercase()), &format!("hdhr:{i}:{j}")));
                        }
                    }
                }
            }
        }
        drop(f);
        v.push(button("Add an HDHomeRun by address", "address"));
        v.push(button("Look again", "again"));

        v.push(Item::Section("USB TV tuners".into()));
        let usb = livetv::usb_tuners();
        let tables = livetv::scan_tables();
        if usb.is_empty() {
            v.push(Item::Quiet("None plugged in. Tuners with a Linux driver (Hauppauge WinTV and most USB TV sticks) appear here once connected.".into()));
        } else if !livetv::have_scanner() || tables.is_empty() {
            v.push(Item::Note("To scan with a USB tuner, install dvb-tools and dtv-scan-tables (sudo apt install dvb-tools dtv-scan-tables), then come back.".into()));
        } else if !busy {
            for a in &usb {
                for (k, (label, _)) in tables.iter().enumerate() {
                    v.push(button(format!("TV tuner {}: scan {label}", a + 1), &format!("usb:{a}:{k}")));
                }
            }
        }
        v.push(button("Done", "done"));
        Sheet { style: Style::Dialog(680.0), title: "Set up TV tuners".into(), items: v }
    }

    fn ok(&mut self, id: &str) -> Flow {
        self.message = None;
        match id {
            "done" | "busy" => return if id == "done" { Flow::Close } else { Flow::Stay },
            "again" => {
                look(self.found.clone());
                return Flow::Stay;
            }
            "address" => {
                let found = self.found.clone();
                return Flow::Push(Box::new(
                    NameInput::new("HDHomeRun address (for example 192.168.1.50)", "", Box::new(move |a: String| {
                        if !a.trim().is_empty() {
                            livetv::add_manual(&a);
                            look(found);
                            livetv::refresh();
                        }
                        Flow::Stay
                    }))
                    .long(80),
                ));
            }
            _ => {}
        }
        let parts: Vec<&str> = id.split(':').collect();
        match parts.as_slice() {
            ["hdhr", i, j] => {
                let (Ok(i), Ok(j)) = (i.parse::<usize>(), j.parse::<usize>()) else { return Flow::Stay };
                let f = self.found.lock().expect("found");
                let (Some(d), Some(src)) = (f.hdhr.as_ref().and_then(|l| l.get(i)).cloned(), f.sources.get(i).and_then(|s| s.get(j)).cloned()) else { return Flow::Stay };
                drop(f);
                let st = state();
                self.scan = Some((id.into(), st.clone()));
                std::thread::spawn(move || {
                    if !livetv::hdhr_scan(&d, &src) {
                        if let Ok(mut s) = st.lock() {
                            s.scanning = false;
                            s.message = Some(format!("{} didn't start the scan. Check it's on and try again.", d.name));
                        }
                        return;
                    }
                    // The tuner scans by itself; ask how it's going every two seconds.
                    std::thread::sleep(std::time::Duration::from_millis(1500));
                    let mut unanswered = 0;
                    loop {
                        let now = livetv::hdhr_status(&d);
                        unanswered = if now.is_some() { 0 } else { unanswered + 1 };
                        if unanswered >= 5 {
                            if let Ok(mut s) = st.lock() {
                                s.scanning = false;
                                s.message = Some(format!("{} stopped answering. Check it's on, then scan again.", d.name));
                            }
                            break;
                        }
                        let done = now.as_ref().is_some_and(|n| !n.scanning);
                        let total = if done { livetv::hdhr_count(&d) } else { 0 };
                        if let (Some(n), Ok(mut s)) = (now, st.lock()) {
                            if done {
                                s.scanning = false;
                                s.message = Some(if total > 0 {
                                    format!("Found {total} channels. They're in Live TV now.")
                                } else {
                                    "No channels found. Check the antenna or cable is connected to the tuner, then scan again.".into()
                                });
                            } else {
                                s.progress = n.progress;
                                s.found = n.found;
                            }
                        }
                        if done {
                            livetv::refresh();
                            break;
                        }
                        std::thread::sleep(std::time::Duration::from_secs(2));
                    }
                });
            }
            ["usb", a, k] => {
                let (Ok(a), Ok(k)) = (a.parse::<u32>(), k.parse::<usize>()) else { return Flow::Stay };
                let Some((_, table)) = livetv::scan_tables().get(k).cloned() else { return Flow::Stay };
                let st = state();
                self.scan = Some((id.into(), st.clone()));
                std::thread::spawn(move || livetv::usb_scan(a, &table, st));
            }
            _ => {}
        }
        Flow::Stay
    }
}
