//! shift-shell: Shift's interface on Linux. Runs on top of shift-display, which shows it whenever
//! the Home button is pressed. Apps and media players it starts open full screen in front of it.

mod data;

use std::{cell::RefCell, rc::Rc};

use slint::{ModelRc, SharedString, VecModel};

slint::slint! {
    #[edition = "1.19"]
    export { Shell, Tile, TileRow } from "src/ui.slint";
}

const TABS: [&str; 5] = ["Home", "Movies", "Music", "Apps", "Settings"];

/// One tile on screen and what choosing it does.
#[derive(Clone)]
pub enum Act {
    Window(String),
    Launch(String),
    Play(String),
    Run(&'static str),
}

pub struct Row {
    pub title: String,
    pub tiles: Vec<(String, String, Act)>,
}

struct State {
    rows: Vec<Row>,
}

fn rows_for(tab: usize) -> Vec<Row> {
    match tab {
        0 => data::home_rows(),
        1 => data::media_rows("Videos", data::VIDEO),
        2 => data::media_rows("Music", data::AUDIO),
        3 => data::app_rows(),
        _ => data::settings_rows(),
    }
}

fn to_model(rows: &[Row]) -> ModelRc<TileRow> {
    let v: Vec<TileRow> = rows
        .iter()
        .map(|r| TileRow {
            title: SharedString::from(r.title.as_str()),
            tiles: ModelRc::new(VecModel::from(
                r.tiles.iter().map(|(l, s, _)| Tile { label: l.into(), sub: s.into() }).collect::<Vec<_>>(),
            )),
        })
        .collect();
    ModelRc::new(VecModel::from(v))
}

fn main() -> Result<(), slint::PlatformError> {
    let ui = Shell::new()?;
    ui.window().set_fullscreen(true);
    ui.set_tabs(ModelRc::new(VecModel::from(TABS.iter().map(|t| SharedString::from(*t)).collect::<Vec<_>>())));
    let state = Rc::new(RefCell::new(State { rows: rows_for(0) }));
    ui.set_rows(to_model(&state.borrow().rows));
    ui.set_status("Arrows to move · Enter to open · Home to come back here".into());

    let reload = {
        let ui = ui.as_weak();
        let state = state.clone();
        move || {
            let ui = ui.unwrap();
            let rows = rows_for(ui.get_tab() as usize);
            ui.set_rows(to_model(&rows));
            state.borrow_mut().rows = rows;
        }
    };

    {
        let ui_w = ui.as_weak();
        let state = state.clone();
        let reload = reload.clone();
        ui.on_moved(move |dx, dy| {
            let ui = ui_w.unwrap();
            let (mut row, mut col) = (ui.get_sel_row(), ui.get_sel_col());
            // Read row sizes first, so the rows can be reloaded below without a borrow conflict.
            let lens: Vec<i32> = state.borrow().rows.iter().map(|r| r.tiles.len() as i32).collect();
            if row == -1 {
                // Tab bar: left/right switch tabs, down goes into the content.
                if dx != 0 {
                    let t = (ui.get_tab() + dx).clamp(0, TABS.len() as i32 - 1);
                    if t != ui.get_tab() {
                        ui.set_tab(t);
                        reload();
                        return;
                    }
                }
                if dy > 0 && !lens.is_empty() {
                    row = 0;
                    col = 0;
                }
            } else {
                if dy < 0 && row == 0 {
                    row = -1;
                } else if dy != 0 {
                    row = (row + dy).clamp(0, lens.len() as i32 - 1);
                }
                if row >= 0 {
                    let n = lens[row as usize];
                    col = (col + dx).clamp(0, (n - 1).max(0));
                }
            }
            ui.set_sel_row(row);
            ui.set_sel_col(col);
        });
    }
    {
        let ui_w = ui.as_weak();
        let state = state.clone();
        let reload = reload.clone();
        ui.on_chosen(move || {
            let ui = ui_w.unwrap();
            let (row, col) = (ui.get_sel_row(), ui.get_sel_col());
            if row < 0 {
                ui.set_sel_row(0);
                ui.set_sel_col(0);
                return;
            }
            let act = state.borrow().rows.get(row as usize).and_then(|r| r.tiles.get(col as usize)).map(|t| t.2.clone());
            if let Some(a) = act {
                data::act(&a);
                if matches!(a, Act::Window(_)) {
                    reload();
                }
            }
        });
    }
    {
        let ui_w = ui.as_weak();
        ui.on_back(move || {
            let ui = ui_w.unwrap();
            ui.set_sel_row(-1);
            ui.set_sel_col(0);
        });
    }

    // Keep the Running row and libraries current while Shift is showing.
    let timer = slint::Timer::default();
    {
        let reload = reload.clone();
        let ui_w = ui.as_weak();
        timer.start(slint::TimerMode::Repeated, std::time::Duration::from_secs(3), move || {
            if ui_w.unwrap().get_tab() == 0 {
                reload();
            }
        });
    }
    ui.run()
}
