//! Shift's dialogs, panels and pages, built the way Fire TV's are (ShiftDialog, QuickPanel, the
//! full-screen settings pages): a column of sections, text and buttons. A screen describes what it
//! shows; this module lays it out with Fire TV's spacing, moves the highlight, and hands OK to the
//! screen. Screens stack: a dialog opens over Quick settings, a PIN pad over the dialog.

use slint::{Color, ModelRc, SharedString, VecModel};

use crate::{settings, Av, SheetItem, SheetModel};

/// One line of a sheet.
pub enum Item {
    /// Quiet section label (labelLarge, 8dp above).
    Section(String),
    /// White body text (bodyMedium).
    Text(String),
    /// Quiet body text (bodyMedium in QuietText).
    Quiet(String),
    /// A settings card (RowCard): number, title, details, dimmed title, id.
    Card(String, String, String, bool, String),
    /// Small quiet note (labelMedium).
    Note(String),
    /// Large heading (headlineMedium), like "plex.tv/link".
    Big(String),
    /// A code to type elsewhere (displayMedium in the accent color).
    Code(String),
    /// Accent text, for errors and confirmations.
    Alert(String),
    /// One full-width button: (label, id).
    Button(String, String),
    /// Buttons side by side, centered labels.
    Row(Vec<(String, String)>),
    /// Label over value, like System's readout.
    Stat(String, String),
    /// A thin bar (fraction, warn color).
    Meter(f32, bool),
    /// Circles (profiles, pictures, colors). Wraps onto more lines as needed.
    Circles(Vec<Circle>, f32),
    /// A profile circle (not selectable) beside a button filling the rest of the line.
    FaceButton(Circle, f32, String, String),
    /// A settings menu entry (MenuEntry): title, detail, then a chevron.
    Entry(String, String, String),
    /// A label and value (InfoLine), selectable so long pages scroll: label, value, id.
    Info(String, String, String),
    /// An accent heading (titleMedium), like "Built with".
    Heading(String),
    /// A card of label/value lines (Network's Card): title, lines.
    Group(String, Vec<(String, String)>),
    /// Buttons side by side at set widths (a page's action row): (label, id, width).
    Fixed(Vec<(String, String, f32)>),
    /// Pills showing which list is open, as the top bar's tabs: (label, chosen).
    Tabs(Vec<(String, bool)>),
    /// A button with a smaller second line: label, detail, id.
    Detail(String, String, String),
    /// A text box being typed into.
    Field(String, String),
    /// A line of the on-screen keyboard: (label, id, width in keys).
    Keys(Vec<(String, String, f32)>),
    /// PIN dots: how many filled of 4.
    Dots(usize),
    /// A button that grays out and fills while it works (UpdateButton): label, busy, fraction, id.
    Progress(String, bool, f32, String),
}

#[derive(Clone)]
pub struct Circle {
    pub face: String,
    pub color: u32,
    pub label: String,
    /// White label (the active profile) instead of quiet.
    pub active: bool,
    pub id: String,
}

pub enum Style {
    /// Quick settings: 420dp on the right, 28dp padding, 12dp spacing.
    Panel,
    /// ShiftDialog: centered, this wide, 24dp padding, 10dp spacing.
    Dialog(f32),
    /// A full-screen settings page.
    Page,
    /// Full screen, everything centered ("Who's watching?").
    Picker,
    /// A full-width settings page (Advanced, Network, Controllers): 64dp/32dp padding. Breadcrumb
    /// above the title, and an optional button at the top right (label, id).
    Wide(String, Option<(String, String)>),
}

pub struct Sheet {
    pub style: Style,
    pub title: String,
    pub items: Vec<Item>,
}

/// What happens after OK or Back.
pub enum Flow {
    Stay,
    Close,
    /// Close this many sheets.
    Pop(usize),
    /// One flow, then the next (on whatever screen is then on top).
    Then(Box<Flow>, Box<Flow>),
    /// Close every sheet (back to the tabs).
    CloseAll,
    Push(Box<dyn Screen>),
    Replace(Box<dyn Screen>),
}

pub trait Screen {
    fn build(&mut self) -> Sheet;
    fn ok(&mut self, id: &str) -> Flow;
    fn back(&mut self) -> Flow {
        Flow::Close
    }
    /// OK held down on this item.
    fn hold(&mut self, _id: &str) -> Flow {
        Flow::Stay
    }
    /// Somewhere the highlight should jump to now, once (typing on a real keyboard goes to the box).
    fn jump(&mut self) -> Option<String> {
        None
    }
    /// Keys other than arrows, OK and Back: "char:x", "erase", digits. Returns None if not used.
    fn key(&mut self, _k: &str) -> Option<Flow> {
        None
    }
    /// Left and right before the highlight moves; true if the screen used it (switching lists).
    fn arrow(&mut self, _k: &str) -> bool {
        false
    }
    /// Whether typed keys go to this screen.
    fn typing(&self) -> bool {
        false
    }
    /// Where the highlight starts.
    fn start(&self) -> Option<String> {
        None
    }
    /// Where the highlight lands when the screen shows a different page.
    fn focus_after(&self) -> Option<String> {
        None
    }
    /// Whether Screen fit's white frame shows.
    fn frame(&self) -> bool {
        false
    }
}

/// Runs `then` right away, or after the parental PIN when `needed` and a PIN is set (withPin).
pub fn with_pin(reason: &str, needed: bool, then: impl FnOnce() -> Flow + 'static) -> Flow {
    if !needed || !settings::has_pin() {
        then()
    } else {
        Flow::Push(Box::new(crate::screens::PinCheck::new(reason, Box::new(then))))
    }
}

/// Settings and home changes: kids profiles need the PIN (guarded).
pub fn guarded(reason: &str, then: impl FnOnce() -> Flow + 'static) -> Flow {
    with_pin(reason, settings::active().kids, then)
}

thread_local! {
    /// The screen's width in dp, for wrapping text on wide pages.
    pub static SCREEN_W: std::cell::Cell<f32> = const { std::cell::Cell::new(1280.0) };
}

/// An open sheet and its highlight, remembered by id so it stays put when labels change.
pub struct Open {
    pub screen: Box<dyn Screen>,
    pub sel: Option<String>,
    pub sheet: Option<Sheet>,
    /// Whether the highlight has been moved; until then it follows the screen's start.
    touched: bool,
}

/// A focusable line after layout: the ids along it.
struct Line {
    ids: Vec<String>,
    /// Keyboard lines: the middle of each key, so up and down go to the key above or below.
    mids: Vec<f32>,
}

impl Line {
    fn new(ids: Vec<String>) -> Self {
        Line { ids, mids: vec![] }
    }
}

/// Space between keyboard keys.
const KEY_GAP: f32 = 8.0;

/// Each key's left edge and width on a line this wide.
fn key_places(keys: &[(String, String, f32)], w: f32) -> Vec<(f32, f32)> {
    let units: f32 = keys.iter().map(|k| k.2).sum();
    // One key's width plus its gap; wider keys also cover the gaps they span.
    let step = (w + KEY_GAP) / units.max(1.0);
    let mut x = 0.0;
    keys.iter()
        .map(|k| {
            let place = (x, k.2 * step - KEY_GAP);
            x += k.2 * step;
            place
        })
        .collect()
}

/// A profile picture's number (1-17), or 0 for a letter or a plain color.
pub fn picture(face: &str) -> i32 {
    settings::PROFILE_ICONS.iter().position(|x| !x.is_empty() && *x == face).map(|i| i as i32).unwrap_or(0)
}

fn rgb(c: u32) -> Color {
    Color::from_rgb_u8((c >> 16) as u8, (c >> 8) as u8, c as u8)
}

fn lines_of(text: &str, width: f32, char_w: f32) -> f32 {
    let per = (width / char_w).max(8.0) as usize;
    let mut n = 0;
    for para in text.split('\n') {
        let mut len = 0;
        let mut lines = 1;
        for w in para.split(' ') {
            let wl = w.chars().count();
            if len > 0 && len + 1 + wl > per {
                lines += 1;
                len = wl;
            } else {
                len += if len > 0 { 1 + wl } else { wl };
            }
        }
        n += lines;
    }
    n as f32
}

impl Open {
    pub fn new(screen: Box<dyn Screen>) -> Self {
        let sel = screen.start();
        Open { screen, sel, sheet: None, touched: false }
    }

    pub fn rebuild(&mut self) {
        let before = self.sheet.as_ref().map(|s| s.title.clone());
        self.sheet = Some(self.screen.build());
        // A new page: the highlight goes where the screen says.
        if before.is_some() && before != self.sheet.as_ref().map(|s| s.title.clone()) {
            if let Some(f) = self.screen.focus_after() {
                self.sel = Some(f);
            }
        }
        // Until moved, the highlight follows where the screen wants it (lists that fill in later).
        if !self.touched {
            if let Some(s) = self.screen.start() {
                self.sel = Some(s);
            }
        }
        if let Some(j) = self.screen.jump() {
            self.sel = Some(j);
            self.touched = true;
        }
        // Keep the highlight on something that exists.
        let lines = self.lines();
        let ok = self.sel.as_ref().is_some_and(|s| lines.iter().any(|l| l.ids.contains(s)));
        if !ok {
            self.sel = lines.first().and_then(|l| l.ids.first().cloned());
        }
    }

    fn content_width(&self) -> f32 {
        match self.sheet.as_ref().map(|s| &s.style) {
            Some(Style::Panel) => 364.0,
            Some(Style::Dialog(w)) => w - 48.0,
            Some(Style::Wide(..)) => SCREEN_W.with(|w| w.get()) - 128.0,
            _ => 640.0,
        }
    }

    /// Circles split into lines that fit.
    fn circle_lines(&self, cs: &[Circle], size: f32) -> Vec<Vec<Circle>> {
        let w = self.content_width();
        let gap = if size >= 56.0 { 16.0 } else { 10.0 };
        let per = (((w + gap) / (size + gap)).floor() as usize).max(1);
        cs.chunks(per).map(|c| c.to_vec()).collect()
    }

    fn lines(&self) -> Vec<Line> {
        let Some(sheet) = &self.sheet else { return vec![] };
        let mut out = Vec::new();
        if let Style::Wide(_, Some((_, id))) = &sheet.style {
            out.push(Line::new(vec![id.clone()]));
        }
        for it in &sheet.items {
            match it {
                Item::Button(_, id) | Item::Field(_, id) | Item::Progress(_, _, _, id) | Item::FaceButton(_, _, _, id) | Item::Card(_, _, _, _, id) | Item::Entry(_, _, id) | Item::Info(_, _, id) | Item::Detail(_, _, id) => out.push(Line::new(vec![id.clone()])),
                Item::Row(bs) => out.push(Line::new(bs.iter().map(|b| b.1.clone()).collect())),
                Item::Fixed(bs) => out.push(Line::new(bs.iter().map(|b| b.1.clone()).collect())),
                Item::Keys(ks) => out.push(Line {
                    ids: ks.iter().map(|k| k.1.clone()).collect(),
                    mids: key_places(ks, self.content_width()).iter().map(|(x, w)| x + w / 2.0).collect(),
                }),
                Item::Circles(cs, size) => {
                    for l in self.circle_lines(cs, *size) {
                        out.push(Line::new(l.iter().map(|c| c.id.clone()).collect()));
                    }
                }
                _ => {}
            }
        }
        out
    }

    fn pos(&self) -> (usize, usize) {
        let lines = self.lines();
        for (r, l) in lines.iter().enumerate() {
            if let Some(c) = l.ids.iter().position(|i| Some(i) == self.sel.as_ref()) {
                return (r, c);
            }
        }
        (0, 0)
    }

    /// Arrow keys. Up and down keep roughly the same place across a line, as Compose's focus search does.
    pub fn arrow(&mut self, k: &str) {
        let lines = self.lines();
        if lines.is_empty() {
            return;
        }
        self.touched = true;
        let (r, c) = self.pos();
        let across = |to: usize| match (lines[r].mids.get(c), &lines[to].mids) {
            (Some(x), mids) if !mids.is_empty() => (0..mids.len()).min_by(|a, b| (mids[*a] - x).abs().total_cmp(&(mids[*b] - x).abs())).unwrap_or(0),
            _ => c.min(lines[to].ids.len() - 1),
        };
        let (r, c) = match k {
            "up" if r > 0 => (r - 1, across(r - 1)),
            "down" if r + 1 < lines.len() => (r + 1, across(r + 1)),
            "left" if c > 0 => (r, c - 1),
            "right" if c + 1 < lines[r].ids.len() => (r, c + 1),
            _ => (r, c),
        };
        self.sel = Some(lines[r].ids[c].clone());
    }

    pub fn selected(&self) -> Option<String> {
        self.sel.clone()
    }

    /// Lays the sheet out for the screen, Fire TV sizes in dp.
    /// `focused`: only the top sheet shows its highlight.
    pub fn model(&self, focused: bool) -> SheetModel {
        let sheet = self.sheet.as_ref().expect("built");
        let (style, width, pad, gap, title_h) = match sheet.style {
            Style::Panel => (0, 420.0, 28.0, 12.0, 32.0),
            Style::Dialog(w) => (1, w, 24.0, 10.0, 28.0),
            Style::Page => (2, 640.0, 40.0, 12.0, 44.0),
            Style::Picker => (3, 1000.0, 0.0, 40.0, 44.0),
            Style::Wide(ref crumb, _) => (4, SCREEN_W.with(|w| w.get()) - 128.0, 32.0, 12.0, if crumb.is_empty() { 44.0 } else { 64.0 }),
        };
        let w = self.content_width();
        let mut y = pad + if sheet.title.is_empty() { 0.0 } else { title_h + gap };
        let (mut sel_y, mut sel_h) = (0.0, 0.0);
        let mut items = Vec::new();
        let sel = if focused { self.sel.clone().unwrap_or_default() } else { "\u{0}".to_string() };
        let mut push = |kind: i32, h: f32, f: &mut dyn FnMut(&mut SheetItem), y: &mut f32| {
            let mut it = SheetItem { kind, y: *y, h, sel: -1, ..Default::default() };
            f(&mut it);
            if it.sel >= 0 {
                sel_y = *y;
                sel_h = h;
            }
            items.push(it);
            *y += h + gap;
        };
        for it in &sheet.items {
            match it {
                Item::Section(t) => push(0, 28.0, &mut |i| i.text = t.into(), &mut y),
                Item::Text(t) => push(5, 20.0 * lines_of(t, w, 7.0), &mut |i| i.text = t.into(), &mut y),
                Item::Quiet(t) => push(13, 20.0 * lines_of(t, w, 7.0), &mut |i| i.text = t.into(), &mut y),
                Item::Card(n, t, d, dim, id) => push(12, 72.0, &mut |i| {
                    i.value = n.into();
                    i.text = t.into();
                    i.buttons = ModelRc::new(VecModel::from(vec![SharedString::from(d.as_str())]));
                    i.warn = *dim;
                    i.sel = if *id == sel { 0 } else { -1 };
                }, &mut y),
                Item::Entry(t, d, id) => push(14, 66.0, &mut |i| {
                    i.text = t.into();
                    i.value = d.into();
                    i.sel = if *id == sel { 0 } else { -1 };
                }, &mut y),
                Item::Info(l, v, id) => {
                    let lines = lines_of(v, w - 280.0, 8.0).max(1.0);
                    push(15, 8.0 + 24.0 * lines, &mut |i| {
                        i.text = l.into();
                        i.value = v.into();
                        i.sel = if *id == sel { 0 } else { -1 };
                    }, &mut y)
                }
                Item::Heading(t) => push(16, 36.0, &mut |i| i.text = t.into(), &mut y),
                Item::Group(t, lines) => {
                    let n: f32 = lines.iter().map(|(_, v)| lines_of(v, w - 280.0, 8.0).max(1.0)).sum();
                    push(17, 20.0 + 24.0 + 8.0 + n * 24.0 + 8.0 * (lines.len().saturating_sub(1)) as f32 + 20.0, &mut |i| {
                        i.text = t.into();
                        i.buttons = ModelRc::new(VecModel::from(lines.iter().map(|l| SharedString::from(l.0.as_str())).collect::<Vec<_>>()));
                        i.avatars = ModelRc::new(VecModel::from(lines.iter().map(|l| Av { label: l.1.as_str().into(), ..Default::default() }).collect::<Vec<_>>()));
                    }, &mut y)
                }
                Item::Fixed(bs) => push(1, 40.0, &mut |i| {
                    i.buttons = ModelRc::new(VecModel::from(bs.iter().map(|b| SharedString::from(b.0.as_str())).collect::<Vec<_>>()));
                    i.widths = ModelRc::new(VecModel::from(bs.iter().map(|b| b.2).collect::<Vec<_>>()));
                    i.sel = bs.iter().position(|b| b.1 == sel).map(|p| p as i32).unwrap_or(-1);
                    i.centered = true;
                }, &mut y),
                Item::Big(t) => push(20, 36.0, &mut |i| i.text = t.into(), &mut y),
                Item::Code(t) => push(21, 52.0, &mut |i| i.text = t.into(), &mut y),
                Item::Tabs(tabs) => push(22, 36.0, &mut |i| {
                    i.buttons = ModelRc::new(VecModel::from(tabs.iter().map(|t| SharedString::from(t.0.as_str())).collect::<Vec<_>>()));
                    i.sel = tabs.iter().position(|t| t.1).map(|p| p as i32).unwrap_or(-1);
                }, &mut y),
                Item::Detail(t, d, id) => push(23, 56.0, &mut |i| {
                    i.text = t.into();
                    i.value = d.into();
                    i.sel = if *id == sel { 0 } else { -1 };
                }, &mut y),
                Item::Note(t) => push(6, 16.0 * lines_of(t, w, 6.2), &mut |i| i.text = t.into(), &mut y),
                Item::Alert(t) => push(7, 20.0 * lines_of(t, w, 7.0), &mut |i| i.text = t.into(), &mut y),
                Item::Button(t, id) => push(1, 40.0, &mut |i| {
                    i.buttons = ModelRc::new(VecModel::from(vec![SharedString::from(t.as_str())]));
                    i.sel = if *id == sel { 0 } else { -1 };
                }, &mut y),
                Item::Row(bs) => push(1, 40.0, &mut |i| {
                    i.buttons = ModelRc::new(VecModel::from(bs.iter().map(|b| SharedString::from(b.0.as_str())).collect::<Vec<_>>()));
                    i.sel = bs.iter().position(|b| b.1 == sel).map(|p| p as i32).unwrap_or(-1);
                    i.centered = true;
                }, &mut y),
                Item::Stat(a, b) => push(2, 36.0, &mut |i| {
                    i.text = a.into();
                    i.value = b.into();
                }, &mut y),
                Item::Meter(f, warn) => push(3, 6.0, &mut |i| {
                    i.fraction = *f;
                    i.warn = *warn;
                }, &mut y),
                Item::Circles(cs, size) => {
                    let labelled = cs.iter().any(|c| !c.label.is_empty());
                    for line in self.circle_lines(cs, *size) {
                        let h = size + if labelled { 6.0 + 16.0 } else { 0.0 };
                        push(4, h, &mut |i| {
                            i.size = *size;
                            i.sel = line.iter().position(|c| c.id == sel).map(|p| p as i32).unwrap_or(-1);
                            i.avatars = ModelRc::new(VecModel::from(
                                line.iter().map(|c| Av { face: c.face.as_str().into(), color: rgb(c.color), label: c.label.as_str().into(), active: c.active, icon: picture(&c.face) }).collect::<Vec<_>>(),
                            ));
                        }, &mut y);
                    }
                }
                Item::FaceButton(c, size, t, id) => push(11, *size, &mut |i| {
                    i.size = *size;
                    i.text = t.into();
                    i.sel = if *id == sel { 0 } else { -1 };
                    i.avatars = ModelRc::new(VecModel::from(vec![Av { face: c.face.as_str().into(), color: rgb(c.color), label: SharedString::default(), active: true, icon: picture(&c.face) }]));
                }, &mut y),
                Item::Field(t, id) => push(8, 50.0, &mut |i| {
                    i.text = t.into();
                    i.sel = if *id == sel { 0 } else { -1 };
                }, &mut y),
                Item::Keys(ks) => push(24, 40.0, &mut |i| {
                    let places = key_places(ks, w);
                    i.buttons = ModelRc::new(VecModel::from(ks.iter().map(|k| SharedString::from(k.0.as_str())).collect::<Vec<_>>()));
                    i.xs = ModelRc::new(VecModel::from(places.iter().map(|p| p.0).collect::<Vec<_>>()));
                    i.widths = ModelRc::new(VecModel::from(places.iter().map(|p| p.1).collect::<Vec<_>>()));
                    i.sel = ks.iter().position(|k| k.1 == sel).map(|p| p as i32).unwrap_or(-1);
                }, &mut y),
                Item::Dots(n) => push(9, 22.0, &mut |i| i.fraction = *n as f32, &mut y),
                Item::Progress(t, busy, f, id) => push(10, 44.0, &mut |i| {
                    i.text = t.into();
                    i.busy = *busy;
                    i.fraction = *f;
                    i.sel = if *id == sel { 0 } else { -1 };
                }, &mut y),
            }
        }
        if let Style::Wide(crumb, Some((label, id))) = &sheet.style {
            let it = SheetItem {
                kind: 19,
                y: pad + (title_h - 40.0) / 2.0,
                h: 40.0,
                buttons: ModelRc::new(VecModel::from(vec![SharedString::from(label.as_str())])),
                sel: if *id == sel { 0 } else { -1 },
                text: crumb.as_str().into(),
                ..Default::default()
            };
            if it.sel == 0 {
                sel_y = 0.0;
                sel_h = 40.0;
            }
            items.push(it);
        }
        let crumb = match &sheet.style {
            Style::Wide(c, _) => c.clone(),
            _ => String::new(),
        };
        let height = y - gap + pad;
        SheetModel {
            style,
            width,
            height,
            title: sheet.title.as_str().into(),
            items: ModelRc::new(VecModel::from(items)),
            sel_y,
            sel_h,
            crumb: crumb.into(),
        }
    }
}
