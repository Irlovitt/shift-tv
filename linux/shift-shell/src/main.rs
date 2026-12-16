//! shift-shell: Shift's interface on Linux, laid out like Shift on Fire TV. Runs on top of
//! shift-display, which shows it whenever Home is pressed. Apps and players open full screen in front.

mod data;

use std::{cell::RefCell, rc::Rc};

use slint::{ModelRc, SharedString, VecModel};

slint::slint! {
    #[edition = "1.19"]
    export { Shell, Tile, TileRow, PanelItem } from "src/ui.slint";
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
    pub divider: bool,
    pub tiles: Vec<(String, String, Act)>,
}

/// Where the highlight is.
#[derive(Clone, Copy, PartialEq)]
enum Focus {
    /// 0 profile, 1..=TABS tabs, TABS+1 gear.
    Top(usize),
    Rows(usize, usize),
    Panel(usize),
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
        1 => (data::movie_rows(), "No movies yet. Put them in your Videos folder or on a USB drive."),
        2 => (data::show_rows(), "No shows yet. Files named like \"Show S01E02\" in your Videos folder or on a USB drive appear here."),
        3 => (data::music_rows(), "No music yet. Put it in your Music folder or on a USB drive."),
        4 => (vec![], "Live TV (free channels, antenna tuners and HDHomeRun) is coming to Shift for Linux next."),
        5 => (data::games_rows(), "Built-in emulation is coming to Shift for Linux next. Game apps like Steam and RetroArch appear here."),
        _ => (data::app_rows(), "No apps found."),
    }
}

/// Row heights, matching the Fire TV layout (title, 14dp padding, tile and label, 14dp, 8dp gap).
fn row_height(r: &Row) -> f32 {
    let base = if r.kind == 1 { 30.0 + 14.0 + 235.0 + 14.0 + 8.0 } else { 30.0 + 14.0 + 140.5 + 14.0 + 8.0 };
    base + if r.divider { 11.0 } else { 0.0 }
}

fn render(ui: &Shell, st: &State, message: &str) {
    let mut y = 0.0;
    let model: Vec<TileRow> = st
        .rows
        .iter()
        .map(|r| {
            let row = TileRow {
                title: SharedString::from(r.title.as_str()),
                kind: r.kind,
                divider: r.divider,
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
    update_focus(ui, st);
}

fn update_focus(ui: &Shell, st: &State) {
    let (top, row, col) = match st.focus {
        Focus::Top(i) => (i as i32, -1, 0),
        Focus::Rows(r, c) => (-1, r as i32, c as i32),
        Focus::Panel(_) => (-1, -1, 0),
    };
    ui.set_top_index(top);
    ui.set_sel_row(row);
    ui.set_sel_col(col);
    // The chosen row moves to the top, like the Games tab on Fire TV.
    let scroll: f32 = if row > 0 { st.rows[..row as usize].iter().map(row_height).sum() } else { 0.0 };
    ui.set_scroll(scroll);
    ui.set_panel_open(matches!(st.focus, Focus::Panel(_)));
    if let Focus::Panel(i) = st.focus {
        ui.set_panel_index(i as i32);
    }
}

fn main() -> Result<(), slint::PlatformError> {
    let ui = Shell::new()?;
    ui.window().set_fullscreen(true);
    ui.set_tabs(ModelRc::new(VecModel::from(TABS.iter().map(|t| SharedString::from(*t)).collect::<Vec<_>>())));
    ui.set_panel_items(ModelRc::new(VecModel::from(
        data::PANEL.iter().map(|(s, l, _)| PanelItem { section: (*s).into(), label: (*l).into() }).collect::<Vec<_>>(),
    )));
    let user = std::env::var("USER").unwrap_or_else(|_| "S".into());
    ui.set_avatar(user.chars().next().unwrap_or('S').to_uppercase().to_string().into());

    let (rows, msg) = rows_for(0);
    let st = Rc::new(RefCell::new(State { tab: 0, rows, focus: Focus::Top(1), before_panel: Focus::Top(1) }));
    render(&ui, &st.borrow(), msg);

    let ui_w = ui.as_weak();
    let st2 = st.clone();
    ui.on_key(move |k| {
        let ui = ui_w.unwrap();
        let mut st = st2.borrow_mut();
        let gear = TABS.len() + 1;
        let mut reload = false;
        let focus = st.focus;
        st.focus = match (focus, k.as_str()) {
            // Top bar: tabs open as soon as they're highlighted, like on Fire TV.
            (Focus::Top(i), "left") => Focus::Top(i.saturating_sub(1)),
            (Focus::Top(i), "right") => Focus::Top((i + 1).min(gear)),
            (Focus::Top(i), "down") if !st.rows.is_empty() && i > 0 && i < gear => Focus::Rows(0, 0),
            (Focus::Top(i), "ok") if i == gear => {
                st.before_panel = focus;
                Focus::Panel(0)
            }
            (Focus::Top(i), "ok") if i > 0 && i < gear && !st.rows.is_empty() => Focus::Rows(0, 0),
            (Focus::Top(_), _) => focus,
            (Focus::Rows(r, c), "left") => Focus::Rows(r, c.saturating_sub(1)),
            (Focus::Rows(r, c), "right") => Focus::Rows(r, (c + 1).min(st.rows[r].tiles.len().saturating_sub(1))),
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
            (Focus::Panel(i), "up") => Focus::Panel(i.saturating_sub(1)),
            (Focus::Panel(i), "down") => Focus::Panel((i + 1).min(data::PANEL.len() - 1)),
            (Focus::Panel(_), "back") | (Focus::Panel(_), "left") => st.before_panel,
            (Focus::Panel(i), "ok") => {
                let cmd = data::PANEL[i].2;
                if cmd.is_empty() {
                    st.before_panel
                } else {
                    let _ = std::process::Command::new("sh").arg("-c").arg(cmd).spawn();
                    focus
                }
            }
            (Focus::Panel(_), _) => focus,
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
            if st.tab == 0 && matches!(st.focus, Focus::Top(_)) {
                let (rows, msg) = rows_for(0);
                st.rows = rows;
                render(&ui, &st, msg);
            }
        };
        tick();
        timer.start(slint::TimerMode::Repeated, std::time::Duration::from_secs(5), tick);
    }
    ui.run()
}
