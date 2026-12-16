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
    Launch(String),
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
        _ => (data::app_rows(), "No apps found."),
    }
}

/// The button above a tab's rows, and the note beside it, as on Fire TV.
fn header_for(tab: usize) -> (&'static str, &'static str) {
    match tab {
        1 => ("Set up Movies", "Movies from Plex, Jellyfin, Emby, USB, this PC and your network shares."),
        _ => ("", ""),
    }
}

/// Row heights, matching the Fire TV layout (title, 14dp padding, tile and label, 14dp, 8dp gap).
fn row_height(r: &Row) -> f32 {
    let tile = if r.kind == 1 { 233.0 } else { 140.5 };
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
    y
}

fn render(ui: &Shell, st: &State, message: &str) {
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
                tiles: ModelRc::new(VecModel::from(r.tiles.iter().map(|(l, s, _)| Tile { label: l.into(), sub: s.into() }).collect::<Vec<_>>())),
            };
            y += row_height(r);
            row
        })
        .collect();
    ui.set_rows(ModelRc::new(VecModel::from(model)));
    ui.set_message(if st.rows.is_empty() { message.into() } else { SharedString::default() });
    ui.set_tab(st.tab as i32);
    let (hb, hn) = header_for(st.tab);
    ui.set_header_button(hb.into());
    ui.set_header_note(hn.into());
    ui.set_banner(st.tab == 0);
    update_focus(ui, st);
}

fn update_focus(ui: &Shell, st: &State) {
    let (top, row, col) = match st.focus {
        Focus::Top(i) => (i as i32, -1, 0),
        Focus::Header => (-1, -1, 0),
        Focus::Rows(r, c) => (-1, r as i32, c as i32),
        Focus::Panel(..) => (-1, -1, 0),
    };
    ui.set_header_selected(st.focus == Focus::Header);
    // Home's banner describes the highlighted app, like on Fire TV.
    let user = user_name();
    match st.focus {
        Focus::Rows(r, c) if st.tab == 0 => {
            let name = st.rows.get(r).and_then(|row| row.tiles.get(c)).map(|t| t.0.clone()).unwrap_or_default();
            ui.set_banner_title(name.into());
            ui.set_banner_sub("Press OK to open".into());
        }
        _ => {
            let mut n = user.chars();
            let first = n.next().map(|c| c.to_uppercase().collect::<String>() + n.as_str()).unwrap_or_default();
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
            (Focus::Header, _) => focus,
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
