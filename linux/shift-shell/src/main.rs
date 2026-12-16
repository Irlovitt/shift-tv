//! shift-shell: Shift's interface on Linux, laid out like Shift on Fire TV. Runs on top of
//! shift-display, which shows it whenever Home is pressed. Apps and players open full screen in front.

mod data;

use std::{cell::RefCell, rc::Rc};

use slint::{ModelRc, SharedString, VecModel};

slint::slint! {
    #[edition = "1.19"]
    export { Shell, Tile, TileRow, PanelItem } from "src/ui.slint";
}

/// Lays out Quick settings (Fire TV spacing: 12dp between items, 8dp inside System's readout) and
/// marks the highlighted button. Returns the items and the highlighted row's position.
fn panel_model(lines: &[data::PanelLine], row: usize, col: usize) -> (Vec<PanelItem>, f32) {
    use data::PanelLine::*;
    let mut y = 28.0 + 32.0 + 12.0;
    let mut sel_y = 0.0;
    let mut button_row = 0;
    let mut out = Vec::new();
    let mut prev_stat = false;
    for l in lines {
        let is_stat = matches!(l, Stat(..) | Meter(..));
        if prev_stat && is_stat {
            y -= 4.0; // 8dp instead of 12dp between System lines
        }
        let (kind, text, value, buttons, sel, fraction, warn, h) = match l {
            Section(t) => (0, t.to_string(), String::new(), vec![], -1, 0.0, false, 28.0),
            Text(t) => (5, t.clone(), String::new(), vec![], -1, 0.0, false, 20.0),
            // The profile circle is selectable: choosing your own opens its settings.
            Profile(name) => {
                let s = if button_row == row { sel_y = y; 0 } else { -1 };
                button_row += 1;
                (4, name.clone(), String::new(), vec![], s, 0.0, false, 80.0)
            }
            Buttons(bs) => {
                let s = if button_row == row { sel_y = y; col as i32 } else { -1 };
                button_row += 1;
                (1, String::new(), String::new(), bs.iter().map(|(b, _)| SharedString::from(b.as_str())).collect(), s, 0.0, false, 40.0)
            }
            Stat(a, b) => (2, a.clone(), b.clone(), vec![], -1, 0.0, false, 36.0),
            Meter(f, w) => (3, String::new(), String::new(), vec![], -1, *f, *w, 6.0),
        };
        out.push(PanelItem { kind, text: text.into(), value: value.into(), buttons: ModelRc::new(VecModel::from(buttons)), sel, fraction, warn, y });
        y += h + 12.0;
        prev_stat = is_stat;
    }
    (out, sel_y)
}

/// The buttons on each Quick settings button row.
fn panel_rows(lines: &[data::PanelLine]) -> Vec<Vec<data::PanelAct>> {
    lines
        .iter()
        .filter_map(|l| match l {
            data::PanelLine::Buttons(b) => Some(b.iter().map(|x| x.1).collect()),
            data::PanelLine::Profile(_) => Some(vec![data::PanelAct::Soon]),
            _ => None,
        })
        .collect()
}

const TABS: [&str; 7] = ["Home", "Movies", "Shows", "Music", "Live TV", "Games", "Apps"];

/// What choosing a tile does.
#[derive(Clone)]
pub enum Act {
    Window(String),
    App(data::AppRef),
    Play(String),
}

pub struct Row {
    pub title: String,
    /// 0 app tiles, 1 posters.
    pub kind: i32,
    /// 0 Home-style title; 1 divider and smaller title, as in Movies, Shows and Games.
    pub divider: bool,
    pub tiles: Vec<(String, String, Act)>,
}

/// Where the highlight is.
#[derive(Clone, Copy, PartialEq)]
enum Focus {
    /// 0 profile, 1..=TABS tabs, TABS+1 gear.
    Top(usize),
    Header,
    Rows(usize, usize),
    /// Button row and button within it.
    Panel(usize, usize),
    /// Holding OK on a tile at (row, col): its options, with the highlighted one.
    Options(usize, usize, usize),
    /// The Apps tab's Hidden apps list.
    Hidden(usize),
    /// Moving the tile at (row, col) with left and right.
    Moving(usize, usize),
}

struct State {
    tab: usize,
    rows: Vec<Row>,
    focus: Focus,
    before_panel: Focus,
}

fn rows_for(tab: usize) -> (Vec<Row>, &'static str) {
    match tab {
        0 => (data::home_rows(), ""),
        1 => (data::movie_rows(), "Nothing here yet? Put movies in your Videos folder or on a USB drive."),
        2 => (data::show_rows(), "Shows on USB drives or in your Videos folder appear here automatically when their files are named like \"Show S01E02\"."),
        3 => (data::music_rows(), "No music yet. Put it in your Music folder or on a USB drive."),
        4 => (vec![], "Live TV (free channels, antenna tuners and HDHomeRun) is coming to Shift for Linux next."),
        5 => (data::games_rows(), "Built-in emulation is coming to Shift for Linux next. Game apps like Steam and RetroArch appear here."),
        _ => (data::app_rows(apps_columns()), "No apps found."),
    }
}

/// How many 200dp tiles fit across the Apps grid (16dp apart, 14dp/40dp row padding).
fn apps_columns() -> usize {
    APPS_COLUMNS.with(|c| c.get())
}

thread_local! {
    static APPS_COLUMNS: std::cell::Cell<usize> = const { std::cell::Cell::new(6) };
    static ART: std::cell::RefCell<std::collections::HashMap<std::path::PathBuf, slint::Image>> = Default::default();
}

/// App pictures, loaded once.
fn art(path: &Option<std::path::PathBuf>) -> Option<slint::Image> {
    let p = path.as_ref()?;
    ART.with(|c| {
        let mut c = c.borrow_mut();
        if let Some(i) = c.get(p) {
            return Some(i.clone());
        }
        let img = slint::Image::load_from_path(p).ok()?;
        c.insert(p.clone(), img.clone());
        Some(img)
    })
}

/// Options when OK is held on a tile (AppOptionsDialog): what's listed, in Fire TV's order.
fn options_for(st: &State, r: usize, c: usize) -> Vec<&'static str> {
    let Some((_, _, Act::App(a))) = st.rows.get(r).and_then(|row| row.tiles.get(c)) else { return vec![] };
    let mut v = vec!["Open", if data::is_pinned(&a.id) { "Unpin from Home" } else { "Pin to Home" }];
    // Moving works in Your apps and the Apps tab, where your order shows.
    if (st.tab == 0 && st.rows[r].title == "Your apps") || st.tab == 6 {
        v.push("Move");
    }
    v.extend(["Add to folder", "Hide", "Cancel"]);
    v
}

/// The button above a tab's rows, and the note beside it, as on Fire TV.
fn header_for(tab: usize) -> (String, &'static str) {
    match tab {
        1 => ("Set up Movies".into(), "Movies from Plex, Jellyfin, Emby, USB, this PC and your network shares."),
        // AppsSection: a Hidden apps button when any are hidden.
        6 => {
            let n = data::hidden_apps().len();
            (if n > 0 { format!("Hidden apps ({n})") } else { String::new() }, "")
        }
        _ => (String::new(), ""),
    }
}

/// Row heights, matching the Fire TV layout (title, 14dp padding, tile and label, 14dp, 8dp gap).
fn row_height(r: &Row) -> f32 {
    let tile = if r.kind == 1 { 233.0 } else { 140.5 };
    if r.title.is_empty() {
        // A grid row (Apps tab): 16dp between rows.
        return tile + 16.0;
    }
    if r.divider { 11.0 + 10.0 + 24.0 + 10.0 + 14.0 + tile + 14.0 + 16.0 } else { 28.0 + 14.0 + tile + 14.0 + 8.0 }
}

/// Where the rows start: below Home's banner, or below a tab's setup button.
fn rows_top(st: &State, message_shown: bool) -> f32 {
    let mut y = 0.0;
    if st.tab == 0 {
        y += 200.0 + 20.0;
    }
    if !header_for(st.tab).0.is_empty() {
        y += 40.0 + 16.0;
    }
    if message_shown {
        y += 40.0;
    }
    if matches!(st.focus, Focus::Moving(..)) {
        y += 28.0;
    }
    y
}

fn render(ui: &Shell, st: &State, message: &str) {
    let w = ui.window().size().width as f32 / ui.window().scale_factor();
    if w > 0.0 {
        APPS_COLUMNS.with(|c| c.set((((w - 96.0 - 54.0 + 16.0) / 216.0).floor() as usize).max(1)));
    }
    let mut y = rows_top(st, st.rows.is_empty());
    let model: Vec<TileRow> = st
        .rows
        .iter()
        .map(|r| {
            let row = TileRow {
                title: SharedString::from(r.title.as_str()),
                kind: r.kind,
                style: if r.divider { 1 } else { 0 },
                y: y,
                tiles: ModelRc::new(VecModel::from(
                    r.tiles
                        .iter()
                        .map(|(l, s, a)| {
                            let (img, banner) = match a {
                                Act::App(app) => (art(&app.art), app.banner),
                                _ => (None, false),
                            };
                            Tile { label: l.into(), sub: s.into(), has_art: img.is_some(), art: img.unwrap_or_default(), banner }
                        })
                        .collect::<Vec<_>>(),
                )),
            };
            y += row_height(r);
            row
        })
        .collect();
    ui.set_rows(ModelRc::new(VecModel::from(model)));
    ui.set_message(if st.rows.is_empty() { message.into() } else { SharedString::default() });
    ui.set_tab(st.tab as i32);
    let (hb, hn) = header_for(st.tab);
    ui.set_header_button(hb.as_str().into());
    ui.set_header_note(hn.into());
    ui.set_banner(st.tab == 0);
    update_focus(ui, st);
}

fn update_focus(ui: &Shell, st: &State) {
    let (top, row, col) = match st.focus {
        Focus::Top(i) => (i as i32, -1, 0),
        Focus::Header => (-1, -1, 0),
        Focus::Rows(r, c) => (-1, r as i32, c as i32),
        Focus::Panel(..) | Focus::Hidden(_) => (-1, -1, 0),
        Focus::Options(r, c, _) | Focus::Moving(r, c) => (-1, r as i32, c as i32),
    };
    ui.set_moving(matches!(st.focus, Focus::Moving(..)));
    // Hold-OK options, or the Hidden apps list.
    match st.focus {
        Focus::Options(r, c, i) => {
            let title = st.rows.get(r).and_then(|row| row.tiles.get(c)).map(|t| t.0.clone()).unwrap_or_default();
            ui.set_dialog_title(title.into());
            ui.set_dialog_items(ModelRc::new(VecModel::from(options_for(st, r, c).into_iter().map(SharedString::from).collect::<Vec<_>>())));
            ui.set_dialog_index(i as i32);
            ui.set_dialog_open(true);
        }
        Focus::Hidden(i) => {
            ui.set_dialog_title("Hidden apps".into());
            let mut items: Vec<SharedString> = data::hidden_apps().into_iter().map(|a| SharedString::from(format!("Show {}", a.name))).collect();
            items.push("Close".into());
            ui.set_dialog_items(ModelRc::new(VecModel::from(items)));
            ui.set_dialog_index(i as i32);
            ui.set_dialog_open(true);
        }
        _ => ui.set_dialog_open(false),
    }
    ui.set_header_selected(st.focus == Focus::Header);
    // Home's banner describes the highlighted app, like on Fire TV.
    let user = user_name();
    match st.focus {
        Focus::Rows(r, c) if st.tab == 0 => {
            let tile = st.rows.get(r).and_then(|row| row.tiles.get(c));
            let name = tile.map(|t| t.0.clone()).unwrap_or_default();
            ui.set_banner_title(name.into());
            ui.set_banner_sub("Press OK to open \u{00b7} hold OK for options".into());
            let (img, banner) = match tile.map(|t| &t.2) {
                Some(Act::App(a)) => (art(&a.art), a.banner),
                _ => (None, false),
            };
            ui.set_banner_has_art(img.is_some());
            ui.set_banner_is_banner(banner);
            ui.set_banner_art(img.unwrap_or_default());
        }
        _ => {
            let mut n = user.chars();
            let first = n.next().map(|c| c.to_uppercase().collect::<String>() + n.as_str()).unwrap_or_default();
            ui.set_banner_has_art(false);
            ui.set_banner_title(format!("Hi, {first}").into());
            ui.set_banner_sub("Pick an app below".into());
        }
    }
    ui.set_top_index(top);
    ui.set_sel_row(row);
    ui.set_sel_col(col);
    // The chosen row moves to the top, like the Games tab on Fire TV.
    let scroll: f32 = if row > 0 { rows_top(st, false) + st.rows[..row as usize].iter().map(row_height).sum::<f32>() } else { 0.0 };
    ui.set_scroll(scroll);
    ui.set_panel_open(matches!(st.focus, Focus::Panel(..)));
    if let Focus::Panel(r, c) = st.focus {
        let lines = data::panel(&user_name());
        let (items, sel_y) = panel_model(&lines, r, c);
        ui.set_panel_items(ModelRc::new(VecModel::from(items)));
        ui.set_panel_sel_y(sel_y);
    }
}

fn main() -> Result<(), slint::PlatformError> {
    let ui = Shell::new()?;
    ui.window().set_fullscreen(true);
    ui.set_tabs(ModelRc::new(VecModel::from(TABS.iter().map(|t| SharedString::from(*t)).collect::<Vec<_>>())));
    let user = user_name();
    ui.set_avatar(user.chars().next().unwrap_or('S').to_uppercase().to_string().into());

    let (rows, msg) = rows_for(0);
    let st = Rc::new(RefCell::new(State { tab: 0, rows, focus: Focus::Top(1), before_panel: Focus::Top(1) }));
    render(&ui, &st.borrow(), msg);

    let ui_w = ui.as_weak();
    let st2 = st.clone();
    ui.on_key(move |k| {
        let ui = ui_w.unwrap();
        ui.set_panel_note(SharedString::default());
        let mut st = st2.borrow_mut();
        let gear = TABS.len() + 1;
        let mut reload = false;
        let focus = st.focus;
        st.focus = match (focus, k.as_str()) {
            // Top bar: tabs open as soon as they're highlighted, like on Fire TV.
            (Focus::Top(i), "left") => Focus::Top(i.saturating_sub(1)),
            (Focus::Top(i), "right") => Focus::Top((i + 1).min(gear)),
            (Focus::Top(i), "down") if i > 0 && i < gear && !header_for(st.tab).0.is_empty() => Focus::Header,
            (Focus::Top(i), "down") if !st.rows.is_empty() && i > 0 && i < gear => Focus::Rows(0, 0),
            (Focus::Top(i), "ok") if i == gear => {
                st.before_panel = focus;
                Focus::Panel(0, 0)
            }
            (Focus::Top(i), "ok") if i > 0 && i < gear && !st.rows.is_empty() => Focus::Rows(0, 0),
            (Focus::Top(_), _) => focus,
            (Focus::Header, "up") | (Focus::Header, "back") => Focus::Top(st.tab + 1),
            (Focus::Header, "down") if !st.rows.is_empty() => Focus::Rows(0, 0),
            (Focus::Header, "ok") if st.tab == 6 => Focus::Hidden(0),
            (Focus::Header, _) => focus,
            // Hidden apps: choosing one shows it again.
            (Focus::Hidden(i), "up") => Focus::Hidden(i.saturating_sub(1)),
            (Focus::Hidden(i), "down") => Focus::Hidden((i + 1).min(data::hidden_apps().len())),
            (Focus::Hidden(_), "back") => Focus::Header,
            (Focus::Hidden(i), "ok") => {
                let hidden = data::hidden_apps();
                match hidden.get(i) {
                    Some(a) => {
                        data::set_hidden(&a.id, false);
                        reload = true;
                        if hidden.len() > 1 { Focus::Hidden(i.min(hidden.len() - 2)) } else { Focus::Top(st.tab + 1) }
                    }
                    None => Focus::Header,
                }
            }
            (Focus::Hidden(_), _) => focus,
            // Hold OK: the tile's options.
            (Focus::Rows(r, c), "hold") if !options_for(&st, r, c).is_empty() => Focus::Options(r, c, 0),
            (Focus::Options(r, c, i), "up") => Focus::Options(r, c, i.saturating_sub(1)),
            (Focus::Options(r, c, i), "down") => Focus::Options(r, c, (i + 1).min(options_for(&st, r, c).len() - 1)),
            (Focus::Options(r, c, _), "back") => Focus::Rows(r, c),
            (Focus::Options(r, c, i), "ok") => {
                let choice = options_for(&st, r, c).get(i).copied().unwrap_or("Cancel");
                let app = match st.rows.get(r).and_then(|row| row.tiles.get(c)) {
                    Some((_, _, Act::App(a))) => Some(a.clone()),
                    _ => None,
                };
                match (choice, app) {
                    ("Open", Some(a)) => {
                        data::act(&Act::App(a));
                        Focus::Rows(r, c)
                    }
                    ("Pin to Home" | "Unpin from Home", Some(a)) => {
                        data::toggle_pin(&a.id);
                        reload = true;
                        Focus::Rows(r, c)
                    }
                    ("Move", Some(_)) => Focus::Moving(r, c),
                    ("Hide", Some(a)) => {
                        data::set_hidden(&a.id, true);
                        reload = true;
                        Focus::Rows(r, c)
                    }
                    ("Add to folder", _) => {
                        ui.set_dialog_title("Folders are coming to Shift for Linux next".into());
                        return;
                    }
                    _ => Focus::Rows(r, c),
                }
            }
            (Focus::Options(..), _) => focus,
            // Moving a tile: left and right move it, OK or Back drops it (saved as you go).
            (Focus::Moving(r, c), "left" | "right") => {
                let delta = if k.as_str() == "left" { -1 } else { 1 };
                if let Some((_, _, Act::App(a))) = st.rows.get(r).and_then(|row| row.tiles.get(c)) {
                    let id = a.id.clone();
                    data::move_app(&id, delta);
                    reload = true;
                }
                let n = st.rows[r].tiles.len() as i32;
                Focus::Moving(r, (c as i32 + delta).clamp(0, (n - 1).max(0)) as usize)
            }
            (Focus::Moving(r, c), "ok" | "back") => Focus::Rows(r, c),
            (Focus::Moving(..), _) => focus,
            (Focus::Rows(r, c), "left") => Focus::Rows(r, c.saturating_sub(1)),
            (Focus::Rows(r, c), "right") => Focus::Rows(r, (c + 1).min(st.rows[r].tiles.len().saturating_sub(1))),
            (Focus::Rows(0, _), "up") if !header_for(st.tab).0.is_empty() => Focus::Header,
            (Focus::Rows(0, _), "up") => Focus::Top(st.tab + 1),
            (Focus::Rows(r, c), "up") => Focus::Rows(r - 1, c.min(st.rows[r - 1].tiles.len().saturating_sub(1))),
            (Focus::Rows(r, c), "down") if r + 1 < st.rows.len() => Focus::Rows(r + 1, c.min(st.rows[r + 1].tiles.len().saturating_sub(1))),
            (Focus::Rows(_, _), "back") => Focus::Top(st.tab + 1),
            (Focus::Rows(r, c), "ok") => {
                if let Some((_, _, a)) = st.rows.get(r).and_then(|row| row.tiles.get(c)) {
                    data::act(a);
                }
                focus
            }
            (Focus::Rows(_, _), _) => focus,
            (Focus::Panel(r, c), k) => {
                let rows = panel_rows(&data::panel(&user_name()));
                match k {
                    "up" if r > 0 => Focus::Panel(r - 1, c.min(rows[r - 1].len() - 1)),
                    "down" if r + 1 < rows.len() => Focus::Panel(r + 1, c.min(rows[r + 1].len() - 1)),
                    "left" if c > 0 => Focus::Panel(r, c - 1),
                    "right" if c + 1 < rows[r].len() => Focus::Panel(r, c + 1),
                    "back" => st.before_panel,
                    "ok" => match rows[r][c] {
                        data::PanelAct::Close => st.before_panel,
                        data::PanelAct::Soon => {
                            ui.set_panel_note("This part of Quick settings is coming to Shift for Linux next.".into());
                            focus
                        }
                        data::PanelAct::CloseApps => {
                            data::close_apps();
                            focus
                        }
                        data::PanelAct::Run(cmd) => {
                            let _ = std::process::Command::new("sh").arg("-c").arg(cmd).spawn();
                            focus
                        }
                    },
                    _ => focus,
                }
            }
        };
        if let Focus::Top(i) = st.focus {
            if i >= 1 && i <= TABS.len() && i - 1 != st.tab {
                st.tab = i - 1;
                reload = true;
            }
        }
        if reload {
            let (rows, msg) = rows_for(st.tab);
            st.rows = rows;
            // Keep the highlight on something that still exists.
            let clamp = |r: usize, c: usize, rows: &Vec<Row>| {
                if rows.is_empty() { return None; }
                let r = r.min(rows.len() - 1);
                Some((r, c.min(rows[r].tiles.len().saturating_sub(1))))
            };
            st.focus = match st.focus {
                Focus::Rows(r, c) => clamp(r, c, &st.rows).map(|(r, c)| Focus::Rows(r, c)).unwrap_or(Focus::Top(st.tab + 1)),
                Focus::Moving(r, c) => clamp(r, c, &st.rows).map(|(r, c)| Focus::Moving(r, c)).unwrap_or(Focus::Top(st.tab + 1)),
                f => f,
            };
            render(&ui, &st, msg);
        } else {
            update_focus(&ui, &st);
        }
    });

    // Clock, and the Running row on Home, kept current.
    let timer = slint::Timer::default();
    {
        let ui_w = ui.as_weak();
        let st = st.clone();
        let tick = move || {
            let ui = ui_w.unwrap();
            ui.set_clock(data::clock().into());
            let mut st = st.borrow_mut();
            if matches!(st.focus, Focus::Panel(..)) {
                update_focus(&ui, &st);
            }
            if st.tab == 0 && matches!(st.focus, Focus::Top(_)) {
                let (rows, msg) = rows_for(0);
                st.rows = rows;
                render(&ui, &st, msg);
            }
        };
        tick();
        timer.start(slint::TimerMode::Repeated, std::time::Duration::from_secs(2), tick);
    }
    ui.run()
}

/// The person's name for the greeting and profile circle: the login name, or the home folder's name.
fn user_name() -> String {
    std::env::var("USER")
        .ok()
        .or_else(|| std::env::var("LOGNAME").ok())
        .or_else(|| std::env::var("HOME").ok().and_then(|h| std::path::Path::new(&h).file_name().map(|n| n.to_string_lossy().to_string())))
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "there".into())
}
