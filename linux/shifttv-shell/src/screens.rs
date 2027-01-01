//! Quick settings and the screens it opens, ported from QuickPanel.kt and Profiles.kt: same order,
//! wording and parental-control rules.

use crate::{
    data,
    keyboard::{Keyboard, Press, Shift},
    settings::{self, Profile, AVATAR_COLORS, PROFILE_ICONS},
    sheet::{guarded, with_pin, Circle, Flow, Item, Screen, Sheet, Style},
};

fn button(label: impl Into<String>, id: &str) -> Item {
    Item::Button(label.into(), id.into())
}

fn on_off(v: bool) -> &'static str {
    if v { "On" } else { "Off" }
}

fn circle(p: &Profile, active: bool, id: String) -> Circle {
    Circle { face: p.face(), color: p.rgb(), label: p.name.clone(), active, id }
}

/// Switching profile: leaving a kids profile, or opening a locked one, needs the PIN (requestSwitch).
/// `done` says what happens on this screen once switched.
fn request_switch(target: &Profile, done: fn() -> Flow) -> Flow {
    let me = settings::active();
    if target.id == me.id {
        return done();
    }
    let id = target.id.clone();
    let switch = move || {
        settings::switch_profile(&id);
        done()
    };
    if me.kids && !target.kids {
        return with_pin("Enter the PIN to leave this kids profile", true, switch);
    }
    with_pin(&format!("Enter the PIN to open {}", target.name), target.locked, switch)
}

/// Quick settings (QuickPanel.kt). Fire TV's "Fire TV settings" and "Open Fire TV home" have no
/// Linux counterpart; a Power section takes their place.
#[derive(Default)]
pub struct QuickSettings {
    /// A message under the button that was just pressed.
    note: Option<(String, String)>,
}

impl QuickSettings {
    fn soon(&mut self, id: &str) -> Flow {
        self.note = Some((id.into(), "This part of Quick settings is coming to Shift TV for Linux next.".into()));
        Flow::Stay
    }
}

impl Screen for QuickSettings {
    fn start(&self) -> Option<String> {
        Some(format!("p:{}", settings::active_id()))
    }

    fn build(&mut self) -> Sheet {
        let profiles = settings::profiles();
        let active = settings::active_id();
        let mut v = vec![
            Item::Section("Profile".into()),
            Item::Circles(profiles.iter().map(|p| circle(p, p.id == active, format!("p:{}", p.id))).collect(), 56.0),
            button("Add profile", "add"),
        ];
        if profiles.len() > 1 {
            v.push(button(format!("\"Who's watching?\" on wake: {}", on_off(settings::flag("picker_on_wake", true))), "picker"));
        }
        v.push(Item::Section("Volume".into()));
        v.push(Item::Row(vec![("\u{2212}".into(), "vol-".into()), ("Mute".into(), "mute".into()), ("+".into(), "vol+".into())]));
        v.push(Item::Section("Sounds".into()));
        v.push(button(format!("Navigation sounds: {}", on_off(settings::flag("nav_sounds", true))), "sounds"));
        v.push(Item::Section("Home screen".into()));
        v.push(button("Edit Home screen", "editor"));
        v.push(Item::Section("Controllers and remotes".into()));
        v.push(button("Pair, check battery or forget devices", "controllers"));
        v.push(Item::Section("Advanced".into()));
        v.push(button("Advanced settings: about, customization, network, data, permissions, testing", "advanced"));
        v.push(Item::Section("System".into()));
        v.extend(data::stats());
        v.push(button("Close apps", "close-apps"));
        v.push(button(format!("Stats on screen: {}", on_off(settings::flag("stats_overlay", false))), "stats"));
        v.push(Item::Section("Shift TV updates".into()));
        {
            use crate::updates::{installed, state, State::*};
            let have = if installed() > 0 { installed().to_string() } else { "dev".into() };
            let st = state();
            v.push(Item::Text(match &st {
                Done => "Installing\u{2026} Shift TV will close and reopen by itself in a few seconds.".into(),
                Downloading(p) => format!("Downloading update\u{2026} {p}%"),
                Available(n) => format!("Build {n} is available (you have {have})."),
                _ => format!("Up to date (build {have})."),
            }));
            // One button throughout, so the highlight never jumps away: while it works it grays out
            // and fills like a progress bar.
            let (label, busy, fraction) = match &st {
                Checking => ("Checking for updates\u{2026}".to_string(), true, 0.0),
                Downloading(p) => (format!("Downloading\u{2026} {p}%"), true, *p as f32 / 100.0),
                Done => ("Installing\u{2026}".to_string(), true, 1.0),
                Available(_) => ("Update now".to_string(), false, 0.0),
                _ => ("Check for updates".to_string(), false, 0.0),
            };
            v.push(Item::Progress(label, busy, fraction, "update".into()));
            if let Failed(why) = st {
                v.push(Item::Alert(why));
            }
        }
        v.push(Item::Section("Power".into()));
        v.push(button("Sleep", "sleep"));
        v.push(button("Restart", "restart"));
        v.push(button("Turn off", "off"));
        v.push(Item::Section("More".into()));
        v.push(button("Close", "close"));
        // The message under the button it's about.
        if let Some((id, text)) = &self.note {
            if let Some(i) = v.iter().position(|it| matches!(it, Item::Button(_, b) | Item::Progress(_, _, _, b) if b == id)) {
                v.insert(i + 1, Item::Alert(text.clone()));
            }
        }
        Sheet { style: Style::Panel, title: "Quick settings".into(), items: v }
    }

    fn ok(&mut self, id: &str) -> Flow {
        self.note = None;
        if let Some(pid) = id.strip_prefix("p:") {
            let Some(target) = settings::profiles().into_iter().find(|p| p.id == pid) else { return Flow::Stay };
            // Your own circle opens its settings; another switches to it.
            if target.id == settings::active_id() {
                return guarded("Enter the PIN to edit profiles", move || Flow::Push(Box::new(ProfileEditor { id: target.id })));
            }
            return request_switch(&target, || Flow::Stay);
        }
        let run = |cmd: &str| {
            data::detach(std::process::Command::new("sh").arg("-c").arg(cmd));
            Flow::Stay
        };
        match id {
            "add" => guarded("Enter the PIN to add a profile", || {
                Flow::Push(Box::new(NameInput::new("New profile", "", Box::new(|name: String| {
                    settings::add_profile(&name);
                    Flow::Stay
                }))))
            }),
            "picker" => {
                settings::set_flag("picker_on_wake", !settings::flag("picker_on_wake", true));
                Flow::Stay
            }
            "vol-" => run("wpctl set-volume @DEFAULT_AUDIO_SINK@ 5%- || amixer -q set Master 5%-"),
            "mute" => run("wpctl set-mute @DEFAULT_AUDIO_SINK@ toggle || amixer -q set Master toggle"),
            "vol+" => run("wpctl set-volume -l 1.0 @DEFAULT_AUDIO_SINK@ 5%+ || amixer -q set Master 5%+"),
            "sounds" => {
                settings::set_flag("nav_sounds", !settings::flag("nav_sounds", true));
                Flow::Stay
            }
            "stats" => {
                settings::set_flag("stats_overlay", !settings::flag("stats_overlay", false));
                Flow::Stay
            }
            "close-apps" => guarded("Enter the PIN to close apps", || {
                data::close_apps();
                Flow::Stay
            }),
            "sleep" => run("systemctl suspend"),
            "restart" => guarded("Enter the PIN to restart", || {
                data::detach(std::process::Command::new("systemctl").arg("reboot"));
                Flow::Stay
            }),
            "off" => guarded("Enter the PIN to turn off", || {
                data::detach(std::process::Command::new("systemctl").arg("poweroff"));
                Flow::Stay
            }),
            "advanced" => guarded("Enter the PIN to open Advanced settings", || Flow::Push(Box::new(crate::advanced::Advanced::default()))),
            "controllers" => Flow::Push(Box::new(crate::controllers::ControllersPage)),
            "editor" => guarded("Enter the PIN to edit the home screen", || Flow::Replace(Box::new(crate::editor::HomeEditor::default()))),
            "update" => {
                use crate::updates::{check, state, update, State::*};
                match state() {
                    Available(_) => update(),
                    Idle | Failed(_) => check(),
                    _ => {}
                }
                Flow::Stay
            }
            "close" => Flow::Close,
            other => self.soon(other),
        }
    }
}

/// Edit a profile: name, picture, color, PIN lock and kids mode (ProfileEditor).
pub struct ProfileEditor {
    pub id: String,
}

impl Screen for ProfileEditor {
    fn build(&mut self) -> Sheet {
        let Some(p) = settings::profiles().into_iter().find(|p| p.id == self.id) else {
            return Sheet { style: Style::Dialog(720.0), title: String::new(), items: vec![] };
        };
        let has_pin = settings::has_pin();
        let mut v = vec![
            // The profile's circle beside Rename.
            Item::FaceButton(Circle { face: p.face(), color: p.rgb(), label: String::new(), active: true, id: String::new() }, 72.0, "Rename".into(), "rename".into()),
            Item::Section("Picture".into()),
            Item::Circles(
                PROFILE_ICONS
                    .iter()
                    .enumerate()
                    .map(|(i, icon)| {
                        let q = Profile { icon: icon.to_string(), ..p.clone() };
                        Circle { face: q.face(), color: q.rgb(), label: String::new(), active: false, id: format!("icon:{i}") }
                    })
                    .collect(),
                48.0,
            ),
            Item::Section("Color".into()),
            Item::Circles(
                AVATAR_COLORS.iter().enumerate().map(|(i, c)| Circle { face: String::new(), color: *c, label: String::new(), active: false, id: format!("color:{i}") }).collect(),
                40.0,
            ),
            Item::Section("Parental controls".into()),
            button(if has_pin { "Change parental PIN" } else { "Set a parental PIN" }, "pin"),
            button(format!("Lock this profile with the PIN: {}", on_off(p.locked)), "lock"),
            button(format!("Kids profile: {}", on_off(p.kids)), "kids"),
            Item::Note("A kids profile needs the PIN to open settings, edit the home screen, close apps or change profiles; hidden apps stay hidden. A locked profile needs the PIN to switch to it.".into()),
        ];
        if has_pin {
            v.push(button("Remove the parental PIN", "remove-pin"));
        }
        if settings::profiles().len() > 1 {
            v.push(button("Remove this profile", "remove"));
        }
        v.push(button("Done", "done"));
        Sheet { style: Style::Dialog(720.0), title: format!("Edit {}", p.name), items: v }
    }

    fn start(&self) -> Option<String> {
        Some("rename".into())
    }

    fn ok(&mut self, id: &str) -> Flow {
        let Some(p) = settings::profiles().into_iter().find(|p| p.id == self.id) else { return Flow::Close };
        let new_pin = || Flow::Push(Box::new(PinPad::new_pin(Box::new(|pin| {
            settings::set_pin(Some(&pin));
            Flow::Stay
        }))));
        if let Some(i) = id.strip_prefix("icon:").and_then(|i| i.parse::<usize>().ok()) {
            settings::update_profile(&Profile { icon: PROFILE_ICONS[i].to_string(), ..p });
            return Flow::Stay;
        }
        if let Some(c) = id.strip_prefix("color:").and_then(|i| i.parse::<usize>().ok()) {
            settings::update_profile(&Profile { color: c, ..p });
            return Flow::Stay;
        }
        match id {
            "rename" => {
                let p2 = p.clone();
                Flow::Push(Box::new(NameInput::new("Rename profile", &p.name, Box::new(move |n: String| {
                    if !n.trim().is_empty() {
                        settings::update_profile(&Profile { name: n.trim().to_string(), ..p2 });
                    }
                    Flow::Stay
                }))))
            }
            "pin" => with_pin("Enter the current PIN", true, new_pin),
            "lock" | "kids" => {
                if !settings::has_pin() {
                    return new_pin();
                }
                let id = id.to_string();
                with_pin("Enter the PIN to change this", true, move || {
                    let q = if id == "lock" { Profile { locked: !p.locked, ..p } } else { Profile { kids: !p.kids, ..p } };
                    settings::update_profile(&q);
                    Flow::Stay
                })
            }
            "remove-pin" => with_pin("Enter the PIN to remove it", true, || {
                settings::set_pin(None);
                for q in settings::profiles() {
                    settings::update_profile(&Profile { locked: false, kids: false, ..q });
                }
                Flow::Stay
            }),
            "remove" => {
                let (pid, needed) = (p.id.clone(), p.locked || p.kids);
                Flow::Push(Box::new(Confirm {
                    title: format!("Remove {}?", p.name),
                    text: "Its home screen layout goes with it. Apps and media stay.".into(),
                    yes: "Remove".into(),
                    cancel_first: false,
                    // Flows here are for the editor: once removed, it closes.
                    then: Some(Box::new(move || {
                        with_pin("Enter the PIN to remove a profile", needed, move || {
                            settings::remove_profile(&pid);
                            Flow::Close
                        })
                    })),
                }))
            }
            _ => Flow::Close,
        }
    }
}

/// Type a name, an address or a password (NameDialog): the box, the on-screen keyboard, then Save
/// and Cancel. A real keyboard types into the box too.
pub struct NameInput {
    title: String,
    text: String,
    /// Shows dots instead of the text (passwords), unless Show is chosen.
    secret: bool,
    shown: bool,
    /// The longest it can be.
    max: usize,
    /// The first button's label, if not Save.
    action: Option<&'static str>,
    keys: Keyboard,
    /// Just typed on a real keyboard: the highlight goes to the box, where Enter saves.
    to_box: bool,
    done: Option<Box<dyn FnOnce(String) -> Flow>>,
}

impl NameInput {
    /// A name: starts with a capital.
    pub fn new(title: &str, initial: &str, done: Box<dyn FnOnce(String) -> Flow>) -> Self {
        let shift = if initial.is_empty() { Shift::Once } else { Shift::Off };
        NameInput { title: title.into(), text: initial.into(), secret: false, shown: false, max: 30, action: None, keys: Keyboard::new(shift), to_box: false, done: Some(done) }
    }
    /// A password: dots, up to 200 characters (Wi-Fi's 63 fit).
    pub fn secret(title: &str, done: Box<dyn FnOnce(String) -> Flow>) -> Self {
        NameInput { secret: true, action: Some("Sign in"), ..NameInput::new(title, "", done).long(200) }
    }
    pub fn action(mut self, label: &'static str) -> Self {
        self.action = Some(label);
        self
    }
    /// An address or a username: longer, and no capital to start with.
    pub fn long(mut self, max: usize) -> Self {
        self.max = max;
        self.keys.shift = Shift::Off;
        self
    }
    fn add(&mut self, t: &str) {
        if self.text.chars().count() + t.chars().count() <= self.max {
            self.text.push_str(t);
        }
    }
}

impl Screen for NameInput {
    fn start(&self) -> Option<String> {
        Some("key:1:0".into())
    }
    fn build(&mut self) -> Sheet {
        let shown = if self.secret && !self.shown { "\u{2022}".repeat(self.text.chars().count()) } else { self.text.clone() };
        // A long address: its end, where the typing is.
        let n = shown.chars().count();
        let shown = if n > 48 { format!("\u{2026}{}", shown.chars().skip(n - 47).collect::<String>()) } else { shown };
        let mut items = vec![Item::Field(shown, "field".into())];
        items.extend(self.keys.items());
        let mut last = vec![(self.action.unwrap_or("Save").to_string(), "save".to_string()), ("Cancel".into(), "cancel".into())];
        if self.secret {
            last.insert(1, (if self.shown { "Hide password" } else { "Show password" }.into(), "show".into()));
        }
        items.push(Item::Row(last));
        Sheet { style: Style::Dialog(620.0), title: self.title.clone(), items }
    }
    fn typing(&self) -> bool {
        true
    }
    fn jump(&mut self) -> Option<String> {
        std::mem::take(&mut self.to_box).then(|| "field".into())
    }
    fn key(&mut self, k: &str) -> Option<Flow> {
        if k == "erase" {
            self.text.pop();
            self.to_box = true;
        } else if let Some(t) = k.strip_prefix("char:") {
            self.add(t);
            self.to_box = true;
        }
        Some(Flow::Stay)
    }
    /// Holding OK on Delete empties the box; on any other key it's a press.
    fn hold(&mut self, id: &str) -> Flow {
        if id == "key:delete" {
            self.text.clear();
            return Flow::Stay;
        }
        self.ok(id)
    }
    fn ok(&mut self, id: &str) -> Flow {
        if let Some(p) = self.keys.press(id) {
            match p {
                Press::Type(c) => self.add(&c.to_string()),
                Press::Delete => {
                    self.text.pop();
                }
                Press::Changed => {}
            }
            return Flow::Stay;
        }
        match id {
            "cancel" => return Flow::Close,
            "show" => {
                self.shown = !self.shown;
                return Flow::Stay;
            }
            // Nothing typed yet: the box alone doesn't save (the button can, for an empty password).
            "field" if self.text.is_empty() => return Flow::Stay,
            _ => {}
        }
        match self.done.take() {
            Some(f) => after(f(self.text.clone())),
            None => Flow::Close,
        }
    }
}

/// A flow meant for the screen below this one: close this, then do it there.
fn after(f: Flow) -> Flow {
    match f {
        Flow::Stay => Flow::Close,
        Flow::Push(x) => Flow::Replace(x),
        Flow::Pop(n) => Flow::Pop(n + 1),
        Flow::CloseAll => Flow::CloseAll,
        f => Flow::Then(Box::new(Flow::Close), Box::new(f)),
    }
}

/// The 4-digit PIN pad (PinPad): works with the arrows, and number keys if the remote has them.
pub struct PinPad {
    title: String,
    message: Option<String>,
    digits: String,
    mode: PinMode,
}

enum PinMode {
    /// Ask for the PIN, then run the waiting action (PinPrompt).
    Check(Option<Box<dyn FnOnce() -> Flow>>),
    /// Choose a PIN: enter it twice (NewPinDialog).
    New(Option<String>, Option<Box<dyn FnOnce(String) -> Flow>>),
}

pub type PinCheck = PinPad;

impl PinPad {
    pub fn new(reason: &str, then: Box<dyn FnOnce() -> Flow>) -> Self {
        PinPad { title: reason.into(), message: None, digits: String::new(), mode: PinMode::Check(Some(then)) }
    }
    pub fn new_pin(done: Box<dyn FnOnce(String) -> Flow>) -> Self {
        PinPad { title: "Choose a 4-digit parental PIN".into(), message: None, digits: String::new(), mode: PinMode::New(None, Some(done)) }
    }

    fn press(&mut self, d: &str) -> Flow {
        if self.digits.len() >= 4 {
            return Flow::Stay;
        }
        self.digits.push_str(d);
        if self.digits.len() < 4 {
            return Flow::Stay;
        }
        let pin = std::mem::take(&mut self.digits);
        match &mut self.mode {
            PinMode::Check(then) => {
                if settings::check_pin(&pin) {
                    then.take().map(|f| after(f())).unwrap_or(Flow::Close)
                } else {
                    self.message = Some("That's not the PIN. Try again.".into());
                    Flow::Stay
                }
            }
            PinMode::New(first, done) => match first.take() {
                None => {
                    *first = Some(pin);
                    self.title = "Enter it again".into();
                    self.message = None;
                    Flow::Stay
                }
                Some(f) if f == pin => done.take().map(|d| after(d(pin))).unwrap_or(Flow::Close),
                Some(_) => {
                    self.title = "Choose a 4-digit parental PIN".into();
                    self.message = Some("Those didn't match. Start again.".into());
                    Flow::Stay
                }
            },
        }
    }
}

impl Screen for PinPad {
    fn build(&mut self) -> Sheet {
        let mut v = Vec::new();
        if let Some(m) = &self.message {
            v.push(Item::Alert(m.clone()));
        }
        v.push(Item::Dots(self.digits.len()));
        // Words, not symbols: a PC may have no font with a delete arrow.
        for row in [["1", "2", "3"], ["4", "5", "6"], ["7", "8", "9"], ["Delete", "0", "Cancel"]] {
            v.push(Item::Row(row.iter().map(|d| (d.to_string(), d.to_string())).collect()));
        }
        Sheet { style: Style::Dialog(460.0), title: self.title.clone(), items: v }
    }
    fn typing(&self) -> bool {
        true
    }
    fn key(&mut self, k: &str) -> Option<Flow> {
        match k {
            "erase" => {
                self.digits.pop();
                Some(Flow::Stay)
            }
            _ => {
                let d = k.strip_prefix("char:").filter(|d| d.len() == 1 && d.chars().all(|c| c.is_ascii_digit()))?;
                Some(self.press(d))
            }
        }
    }
    fn ok(&mut self, id: &str) -> Flow {
        match id {
            "Delete" => {
                self.digits.pop();
                Flow::Stay
            }
            "Cancel" => Flow::Close,
            d => self.press(d),
        }
    }
}

/// A question with a yes button and Cancel, highlight on the yes button.
pub struct Confirm {
    pub title: String,
    pub text: String,
    pub yes: String,
    /// Cancel first and highlighted, for things that can't be undone easily (Reset Home).
    pub cancel_first: bool,
    pub then: Option<Box<dyn FnOnce() -> Flow>>,
}

impl Screen for Confirm {
    fn build(&mut self) -> Sheet {
        let (yes, cancel) = (button(self.yes.clone(), "yes"), button("Cancel", "cancel"));
        let items = if self.cancel_first { vec![Item::Quiet(self.text.clone()), cancel, yes] } else { vec![Item::Quiet(self.text.clone()), yes, cancel] };
        Sheet { style: Style::Dialog(420.0), title: self.title.clone(), items }
    }
    fn ok(&mut self, id: &str) -> Flow {
        match (id, self.then.take()) {
            ("yes", Some(f)) => after(f()),
            _ => Flow::Close,
        }
    }
}

/// Full-screen "Who's watching?" (ProfilePicker).
pub struct Picker;

impl Screen for Picker {
    fn start(&self) -> Option<String> {
        Some(format!("p:{}", settings::active_id()))
    }
    fn build(&mut self) -> Sheet {
        let mut cs: Vec<Circle> = settings::profiles().iter().map(|p| circle(p, true, format!("p:{}", p.id))).collect();
        cs.push(Circle { face: "+".into(), color: 0x1B222A, label: "Add profile".into(), active: false, id: "add".into() });
        Sheet { style: Style::Picker, title: "Who's watching?".into(), items: vec![Item::Circles(cs, 120.0)] }
    }
    fn ok(&mut self, id: &str) -> Flow {
        if id == "add" {
            return Flow::Push(Box::new(NameInput::new("New profile", "", Box::new(|name: String| {
                settings::add_profile(&name);
                Flow::Pop(1)
            }))));
        }
        let Some(target) = id.strip_prefix("p:").and_then(|pid| settings::profiles().into_iter().find(|p| p.id == pid)) else { return Flow::Stay };
        // The picker closes once the switch happens.
        request_switch(&target, || Flow::Close)
    }
}

/// A message with an OK button.
pub struct Message {
    pub title: String,
    pub text: String,
}

impl Screen for Message {
    fn build(&mut self) -> Sheet {
        Sheet { style: Style::Dialog(420.0), title: self.title.clone(), items: vec![Item::Quiet(self.text.clone()), button("OK", "ok")] }
    }
    fn ok(&mut self, _id: &str) -> Flow {
        Flow::Close
    }
}

/// Plex sign-in (PlexConnectDialog): a code for plex.tv/link, then the server to use.
#[derive(Default)]
pub struct PlexConnect {
    started: bool,
}

#[derive(Clone)]
enum PlexStep {
    Starting,
    Code(String),
    Servers(Vec<crate::plex::PlexServer>),
    Connecting(String),
    Done(String),
    Message(String),
}

static PLEX_STEP: std::sync::Mutex<Option<PlexStep>> = std::sync::Mutex::new(None);
/// Bumped on every new sign-in, so an abandoned one stops waiting.
static PLEX_GEN: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);

fn plex_step(s: PlexStep) {
    if let Ok(mut g) = PLEX_STEP.lock() {
        *g = Some(s);
    }
}

impl Screen for PlexConnect {
    fn build(&mut self) -> Sheet {
        use std::sync::atomic::Ordering;
        if !self.started {
            self.started = true;
            plex_step(PlexStep::Starting);
            let generation = PLEX_GEN.fetch_add(1, Ordering::SeqCst) + 1;
            std::thread::spawn(move || {
                let Some((pin, code)) = crate::plex::start_sign_in() else {
                    plex_step(PlexStep::Message("Couldn't reach plex.tv. Check the internet connection.".into()));
                    return;
                };
                plex_step(PlexStep::Code(code));
                // Codes last about 15 minutes.
                for _ in 0..450 {
                    std::thread::sleep(std::time::Duration::from_secs(2));
                    if PLEX_GEN.load(Ordering::SeqCst) != generation {
                        return;
                    }
                    if crate::plex::check_sign_in(pin) {
                        plex_step(PlexStep::Servers(crate::plex::servers()));
                        return;
                    }
                }
                plex_step(PlexStep::Message("The code expired. Close this and try again.".into()));
            });
        }
        let step = PLEX_STEP.lock().ok().and_then(|g| g.clone()).unwrap_or(PlexStep::Starting);
        let items = match step {
            PlexStep::Starting => vec![Item::Quiet("Getting a code from plex.tv\u{2026}".into()), button("Cancel", "cancel")],
            PlexStep::Code(code) => vec![
                Item::Quiet("On your phone or computer, go to".into()),
                Item::Big("plex.tv/link".into()),
                Item::Quiet("and enter this code:".into()),
                Item::Code(code),
                Item::Quiet("This screen continues by itself once you've entered it.".into()),
                button("Cancel", "cancel"),
            ],
            PlexStep::Servers(list) => {
                let mut v = vec![Item::Text(if list.is_empty() { "Signed in, but no Plex servers were found on this account.".into() } else { "Signed in. Choose your server:".into() })];
                for (i, s) in list.iter().enumerate() {
                    v.push(Item::Button(s.name.clone(), format!("srv:{i}")));
                }
                if list.is_empty() {
                    v.push(button("OK", "cancel"));
                }
                v
            }
            PlexStep::Connecting(name) => vec![Item::Quiet(format!("Connecting to {name}\u{2026}"))],
            PlexStep::Done(name) => vec![Item::Text(format!("Connected to {name}. Its movies and shows appear in Movies, Shows and Home.")), button("OK", "cancel")],
            PlexStep::Message(m) => vec![Item::Text(m), button("OK", "cancel")],
        };
        Sheet { style: Style::Dialog(620.0), title: "Connect Plex".into(), items }
    }

    fn back(&mut self) -> Flow {
        PLEX_GEN.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
        Flow::Close
    }

    fn ok(&mut self, id: &str) -> Flow {
        if let Some(i) = id.strip_prefix("srv:").and_then(|i| i.parse::<usize>().ok()) {
            let Some(PlexStep::Servers(list)) = PLEX_STEP.lock().ok().and_then(|g| g.clone()) else { return Flow::Stay };
            let Some(s) = list.get(i).cloned() else { return Flow::Stay };
            plex_step(PlexStep::Connecting(s.name.clone()));
            std::thread::spawn(move || {
                plex_step(if crate::plex::choose(&s) {
                    PlexStep::Done(s.name.clone())
                } else {
                    PlexStep::Message(format!("Couldn't reach {}. Make sure it's on and Plex Media Server is running.", s.name))
                });
            });
            return Flow::Stay;
        }
        self.back()
    }
}

/// Set up Movies and Set up Music (MoviesSetup, MusicSetup): where they come from.
pub struct MediaSetup {
    pub music: bool,
}

impl Screen for MediaSetup {
    fn build(&mut self) -> Sheet {
        use crate::media::Server;
        let mut v = if self.music {
            vec![
                Item::Quiet("Choose what the Music tab shows. Change it any time with Set up Music.".into()),
                Item::Heading("Your music".into()),
                button(format!("Music on USB and this PC (FLAC, MP3 and more): {}", on_off(settings::flag("music_local", true))), "local"),
                Item::Heading("Music servers".into()),
            ]
        } else {
            vec![
                Item::Quiet("Choose where your movies come from. Change it any time with Set up Movies.".into()),
                Item::Heading("Your movies".into()),
                button(format!("Movies on USB and this PC (MKV, MP4 and more): {}", on_off(settings::flag("movies_local", true))), "local"),
                Item::Heading("Media servers".into()),
            ]
        };
        let plex = &crate::plex::PLEX;
        if plex.connected() {
            v.push(button(format!("Plex: connected to {} \u{2014} disconnect", plex.name().unwrap_or_else(|| "your server".into())), "plex-off"));
        } else {
            v.push(button("Plex: connect", "plex"));
        }
        for s in [&crate::jellyfin::JELLYFIN, &crate::jellyfin::EMBY] {
            if s.connected() {
                v.push(Item::Button(format!("{}: connected to {} \u{2014} disconnect", s.label, s.name().unwrap_or_default()), format!("{}-off", s.id)));
            } else {
                v.push(Item::Button(format!("{}: connect", s.label), s.id.to_string()));
            }
        }
        if self.music {
            let s = &crate::subsonic::SUBSONIC;
            if s.connected() {
                v.push(button(format!("{}: connected to {} \u{2014} disconnect", s.label(), s.name().unwrap_or_default()), "subsonic-off"));
            } else {
                v.push(button(format!("{}: connect", s.label()), "subsonic"));
            }
        }
        v.push(Item::Note("Network shares are coming to Shift TV for Linux next.".into()));
        v.push(button("Done  \u{2192}", "done"));
        Sheet { style: Style::Dialog(720.0), title: if self.music { "Set up Music" } else { "Set up Movies" }.into(), items: v }
    }

    fn ok(&mut self, id: &str) -> Flow {
        use crate::media::Server;
        match id {
            "local" => {
                let key = if self.music { "music_local" } else { "movies_local" };
                settings::set_flag(key, !settings::flag(key, true));
                Flow::Stay
            }
            "plex" => Flow::Push(Box::new(PlexConnect::default())),
            "plex-off" => {
                crate::plex::PLEX.disconnect();
                Flow::Stay
            }
            "jellyfin" => Flow::Push(Box::new(JellyfinConnect::new(&crate::jellyfin::JELLYFIN))),
            "emby" => Flow::Push(Box::new(JellyfinConnect::new(&crate::jellyfin::EMBY))),
            "subsonic" => Flow::Push(subsonic_address("")),
            "subsonic-off" => {
                crate::subsonic::SUBSONIC.disconnect();
                Flow::Stay
            }
            "jellyfin-off" => {
                crate::jellyfin::JELLYFIN.disconnect();
                Flow::Stay
            }
            "emby-off" => {
                crate::jellyfin::EMBY.disconnect();
                Flow::Stay
            }
            _ => Flow::Close,
        }
    }
}

/// Connect Navidrome or another Subsonic server (SubsonicConnectDialog): address, username, password,
/// then this screen while it signs in.
pub struct SubsonicConnect {
    address: String,
    result: std::sync::Arc<std::sync::Mutex<Option<Result<(), String>>>>,
}

fn subsonic_address(initial: &str) -> Box<dyn Screen> {
    Box::new(
        NameInput::new("Navidrome / Subsonic address (like 192.168.1.20:4533)", initial, Box::new(|address: String| {
            if address.trim().is_empty() {
                return Flow::Stay;
            }
            Flow::Push(Box::new(
                NameInput::new("Username", "", Box::new(move |user: String| {
                    Flow::Push(Box::new(NameInput::secret("Password", Box::new(move |pw: String| Flow::Push(Box::new(SubsonicConnect::start(address, user, pw)))))))
                }))
                .long(100)
                .action("Next"),
            ))
        }))
        .long(200)
        .action("Next"),
    )
}

impl SubsonicConnect {
    fn start(address: String, user: String, pw: String) -> Self {
        let result = std::sync::Arc::new(std::sync::Mutex::new(None));
        let (r, a) = (result.clone(), address.clone());
        std::thread::spawn(move || {
            let done = crate::subsonic::SUBSONIC.sign_in(&a, user.trim(), &pw);
            if let Ok(mut r) = r.lock() {
                *r = Some(done);
            }
        });
        SubsonicConnect { address, result }
    }
}

impl Screen for SubsonicConnect {
    fn build(&mut self) -> Sheet {
        use crate::media::Server;
        let items = match self.result.lock().ok().and_then(|r| r.clone()) {
            None => vec![Item::Quiet("Signing in\u{2026}".into()), button("Cancel", "cancel")],
            Some(Ok(())) => vec![Item::Text(format!("Connected to {}. Its albums appear in Music.", crate::subsonic::SUBSONIC.name().unwrap_or_default())), button("OK", "cancel")],
            Some(Err(why)) => vec![Item::Alert(why), button("Try again", "again"), button("Cancel", "cancel")],
        };
        Sheet { style: Style::Dialog(620.0), title: "Navidrome / Subsonic".into(), items }
    }
    fn start(&self) -> Option<String> {
        self.result.lock().ok().and_then(|r| r.as_ref().map(|r| if r.is_err() { "again" } else { "cancel" }.into()))
    }
    fn ok(&mut self, id: &str) -> Flow {
        if id == "again" { Flow::Replace(subsonic_address(&self.address)) } else { Flow::Close }
    }
}

/// Connect Jellyfin or Emby (JellyfinConnectDialog): servers found on the network or a typed
/// address, then Quick Connect (Jellyfin: a code, no password typed on the TV) or a username and
/// password.
pub struct JellyfinConnect {
    server: &'static crate::jellyfin::Jellyfin,
    st: std::sync::Arc<std::sync::Mutex<JfState>>,
    started: bool,
}

#[derive(Default)]
struct JfState {
    found: Option<Vec<crate::jellyfin::Found>>,
    base: Option<(String, String)>,
    code: Option<String>,
    message: Option<String>,
    working: bool,
    done: bool,
    username: String,
    /// Set when this screen closes, so its Quick Connect stops waiting.
    closed: bool,
}

type JfShared = std::sync::Arc<std::sync::Mutex<JfState>>;

impl JellyfinConnect {
    pub fn new(server: &'static crate::jellyfin::Jellyfin) -> Self {
        JellyfinConnect { server, st: Default::default(), started: false }
    }
}

/// Checks an address; on success, starts Quick Connect on Jellyfin.
fn jf_pick(server: &'static crate::jellyfin::Jellyfin, st: JfShared, address: String) {
    if let Ok(mut s) = st.lock() {
        s.working = true;
        s.message = None;
    }
    std::thread::spawn(move || {
        let found = server.check(&address);
        let Ok(mut s) = st.lock() else { return };
        s.working = false;
        let Some(base) = found else {
            s.message = Some(format!("Couldn't reach a {} server at {address}.", server.label));
            return;
        };
        s.base = Some(base.clone());
        drop(s);
        if server.id != "jellyfin" {
            return;
        }
        let Some((secret, code)) = server.quick_connect_start(&base.0) else { return };
        if let Ok(mut s) = st.lock() {
            s.code = Some(code);
        }
        for _ in 0..300 {
            std::thread::sleep(std::time::Duration::from_secs(2));
            if st.lock().map(|s| s.closed || s.done).unwrap_or(true) {
                return;
            }
            if server.quick_connect_check(&base.0, &base.1, &secret) {
                if let Ok(mut s) = st.lock() {
                    s.done = true;
                }
                return;
            }
        }
    });
}

/// Signs in with a username and password in the background.
fn jf_sign_in(server: &'static crate::jellyfin::Jellyfin, st: JfShared, pw: String) {
    let Some((url, name)) = st.lock().ok().and_then(|s| s.base.clone()) else { return };
    let user = st.lock().map(|s| s.username.clone()).unwrap_or_default();
    if let Ok(mut s) = st.lock() {
        s.working = true;
    }
    std::thread::spawn(move || {
        let ok = server.sign_in(&url, &name, &user, &pw);
        if let Ok(mut s) = st.lock() {
            s.working = false;
            if ok {
                s.done = true;
            } else {
                s.message = Some("That username and password didn't work.".into());
            }
        }
    });
}

impl Screen for JellyfinConnect {
    /// The first server found, once there is one.
    fn start(&self) -> Option<String> {
        let s = self.st.lock().ok()?;
        if s.done {
            return Some("cancel".into());
        }
        if s.base.is_some() {
            return Some("user".into());
        }
        Some(if s.found.as_ref().is_some_and(|f| !f.is_empty()) { "found:0".into() } else { "type".into() })
    }

    fn build(&mut self) -> Sheet {
        use crate::media::Server;
        let label = self.server.label();
        if !self.started {
            self.started = true;
            let (server, st) = (self.server, self.st.clone());
            std::thread::spawn(move || {
                let found = server.discover();
                if let Ok(mut s) = st.lock() {
                    s.found = Some(found);
                }
            });
        }
        let s = self.st.lock().expect("state");
        let mut v = Vec::new();
        if s.done {
            let name = s.base.as_ref().map(|b| b.1.clone()).unwrap_or_else(|| label.to_string());
            v.push(Item::Text(format!("Connected to {name}. Its movies and shows appear in Movies, Shows and Home.")));
            v.push(button("OK", "cancel"));
        } else if let Some((_, name)) = &s.base {
            v.push(Item::Text(format!("Connected to {name}.")));
            if let Some(code) = &s.code {
                v.push(Item::Quiet(format!("In {label} on your phone or computer, open your profile \u{2192} Quick Connect and enter:")));
                v.push(Item::Code(code.clone()));
                v.push(Item::Quiet("This screen continues by itself. Or:".into()));
            }
            v.push(button("Sign in with username and password", "user"));
        } else {
            v.push(Item::Quiet(match &s.found {
                None => format!("Looking for {label} on your network\u{2026}"),
                Some(f) if f.is_empty() => format!("No {label} server answered on your network. Type its address instead."),
                Some(_) => "Servers on your network:".into(),
            }));
            for (i, (name, addr)) in s.found.clone().unwrap_or_default().iter().enumerate() {
                v.push(Item::Button(format!("{name}  ({addr})"), format!("found:{i}")));
            }
            v.push(button("Type an address", "type"));
            if s.working {
                v.push(Item::Quiet("Checking\u{2026}".into()));
            }
        }
        if let Some(m) = &s.message {
            v.push(Item::Alert(m.clone()));
        }
        if !s.done {
            v.push(button("Cancel", "cancel"));
        }
        Sheet { style: Style::Dialog(620.0), title: format!("Connect {label}"), items: v }
    }

    fn back(&mut self) -> Flow {
        if let Ok(mut s) = self.st.lock() {
            s.closed = true;
        }
        Flow::Close
    }

    fn ok(&mut self, id: &str) -> Flow {
        use crate::media::Server;
        let (server, st) = (self.server, self.st.clone());
        if let Some(i) = id.strip_prefix("found:").and_then(|i| i.parse::<usize>().ok()) {
            let addr = st.lock().ok().and_then(|s| s.found.as_ref().and_then(|f| f.get(i).map(|x| x.1.clone())));
            if let Some(a) = addr {
                jf_pick(server, st, a);
            }
            return Flow::Stay;
        }
        match id {
            "type" => Flow::Push(Box::new(
                NameInput::new(&format!("{} address (like 192.168.1.20:8096)", server.label()), "", Box::new(move |t: String| {
                    if !t.trim().is_empty() {
                        jf_pick(server, st, t.trim().to_string());
                    }
                    Flow::Stay
                }))
                .long(200),
            )),
            "user" => {
                let initial = st.lock().map(|s| s.username.clone()).unwrap_or_default();
                Flow::Push(Box::new(
                    NameInput::new("Username", &initial, Box::new(move |user: String| {
                        if let Ok(mut s) = st.lock() {
                            s.username = user.trim().to_string();
                        }
                        Flow::Push(Box::new(NameInput::secret("Password", Box::new(move |pw: String| {
                            jf_sign_in(server, st, pw);
                            Flow::Stay
                        }))))
                    }))
                    .long(100),
                ))
            }
            _ => self.back(),
        }
    }
}
