//! shifttv-shell: Shift's interface on Linux, laid out like Shift on Fire TV. Runs on top of
//! shifttv-display, which shows it whenever Home is pressed. Apps and players open full screen in front.

mod advanced;
mod art;
mod controllers;
mod crypto;
mod data;
mod editor;
mod firewall;
mod jellyfin;
mod layout;
mod livetv;
mod media;
mod net;
mod network;
mod player;
mod plex;
mod screens;
mod settings;
mod sheet;
mod sounds;
mod tuners;
mod updates;
mod shiftapp;

use std::{cell::RefCell, rc::Rc};
use media::Server as _;

use slint::{ModelRc, SharedString, VecModel};

slint::slint! {
    #[edition = "1.19"]
    export { Shell, Tile, TileRow, Av, SheetItem, SheetModel } from "src/ui.slint";
}

const TABS: [&str; 7] = ["Home", "Movies", "Shows", "Music", "Live TV", "Games", "Apps"];

/// The tabs shown: Home always, then those not hidden in Advanced → Customization → Tabs.
fn visible_tabs() -> Vec<usize> {
    let hidden = settings::get("hidden_tabs").unwrap_or_default();
    let hidden: Vec<&str> = hidden.split(',').collect();
    (0..TABS.len()).filter(|i| *i == 0 || !hidden.contains(&TABS[*i])).collect()
}

/// A tab's place in the top bar (1 is the first tab, after the profile circle).
fn top_of(tab: usize) -> usize {
    visible_tabs().iter().position(|t| *t == tab).map(|p| p + 1).unwrap_or(1)
}

/// What choosing a tile does.
#[derive(Clone)]
pub enum Act {
    Window(String),
    App(data::AppRef),
    Folder(data::FolderRef),
    Play(String),
    /// A live TV channel: (stream address, title). Never resumed or marked watched.
    Live(String, String),
    /// Something on a media server: a movie, show, season, episode, artist or album.
    Media(media::Item),
}

pub struct Row {
    /// Which Home row this is ("pinned", "apps", "running"), whatever it's called.
    pub key: String,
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
    /// 0 profile, then the shown tabs, then the gear.
    Top(usize),
    Header,
    Rows(usize, usize),
    /// A dialog, panel or page (State's sheets; the top one has the highlight).
    Sheet,
    /// Holding OK on a tile: its options (State's target), with the highlighted one.
    Options(usize),
    /// Add to folder: New folder, each folder, Cancel.
    Pick(usize),
    /// Rename folder: 0 the name, 1 Save, 2 Cancel.
    Rename(usize),
    /// The Apps tab's Hidden apps list.
    Hidden(usize),
    /// Moving the tile at (row, col) with left and right.
    Moving(usize, usize),
    /// A tile inside the open folder.
    Folder(usize),
    /// A button on a movie or episode's details page.
    Details(usize),
}

struct State {
    tab: usize,
    rows: Vec<Row>,
    focus: Focus,
    /// Where the highlight goes back to when the last sheet closes.
    before_sheet: Focus,
    sheets: Vec<sheet::Open>,
    /// The tile whose options are open, and where the highlight goes back to afterwards.
    target: Option<Act>,
    back: Focus,
    /// The open folder (FolderView), and the tile it was opened from.
    folder: Option<data::FolderRef>,
    folder_back: Focus,
    /// The name being typed in Rename folder.
    edit: String,
    /// A movie or episode's details page, and the tile it came from.
    details: Option<(media::Item, Focus)>,
}

thread_local! {
    /// Shows, seasons and artists being browsed (PlexBrowse), each with the tile it came from.
    static BROWSE: RefCell<Vec<(media::Item, Focus)>> = const { RefCell::new(Vec::new()) };
}

fn browsing() -> Option<media::Item> {
    BROWSE.with(|b| b.borrow().last().map(|x| x.0.clone()))
}

fn rows_for(tab: usize) -> (Vec<Row>, &'static str) {
    if let Some(item) = browsing() {
        return (data::server_rows(&format!("children:{}:{}", item.server, item.key)), "Loading\u{2026}");
    }
    match tab {
        0 => (data::home_rows(), "No Shift TV apps yet. Only apps made for the TV and packaged for Shift TV appear here."),
        1 => (data::movie_rows(), "Nothing here yet? Put movies in your Videos folder or on a USB drive."),
        2 => (data::show_rows(), "Shows on USB drives or in your Videos folder appear here automatically when their files are named like \"Show S01E02\"."),
        3 => (data::music_rows(), "No music yet. Put it in your Music folder or on a USB drive."),
        4 => (data::live_rows(), "No TV tuner yet. Choose Set up TV tuners to scan with an HDHomeRun or a USB TV tuner."),
        5 => (data::games_rows(), "Built-in emulation is coming to Shift TV for Linux next. Game apps made for Shift TV appear here."),
        _ => (data::app_rows(apps_columns()), "No Shift TV apps yet. Only apps made for the TV and packaged for Shift TV appear here."),
    }
}

/// How many 200dp tiles fit across the Apps grid (16dp apart, 14dp/40dp row padding).
fn apps_columns() -> usize {
    APPS_COLUMNS.with(|c| c.get())
}

/// How many fit across an open folder (96dp each side).
fn folder_columns() -> usize {
    FOLDER_COLUMNS.with(|c| c.get())
}

thread_local! {
    static APPS_COLUMNS: std::cell::Cell<usize> = const { std::cell::Cell::new(6) };
    static FOLDER_COLUMNS: std::cell::Cell<usize> = const { std::cell::Cell::new(5) };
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

/// A tile for the screen: an app's picture, or a folder's first four apps (FolderArt).
fn tile_model(label: &str, sub: &str, act: &Act) -> Tile {
    let (img, banner) = match act {
        Act::App(app) => (art(&app.art), app.banner),
        Act::Media(i) => {
            let square = matches!(i.kind.as_str(), "artist" | "album" | "track");
            let url = media::of(&i.server).image(i.thumb.as_deref(), if square { 300 } else { 260 }, if square { 300 } else { 390 });
            (url.and_then(|u| art::get(&u)).and_then(|p| art(&Some(p))), false)
        }
        _ => (None, false),
    };
    let previews: Vec<slint::Image> = match act {
        Act::Folder(f) => f.apps.iter().take(4).map(|a| art(&a.art).unwrap_or_default()).collect(),
        _ => vec![],
    };
    Tile {
        label: label.into(),
        sub: sub.into(),
        has_art: img.is_some(),
        art: img.unwrap_or_default(),
        banner,
        folder: matches!(act, Act::Folder(_)),
        // Partly watched: a progress bar along the bottom.
        progress: match act {
            Act::Media(i) if i.offset_ms > 0 && i.duration_ms > 0 => i.offset_ms as f32 / i.duration_ms as f32,
            _ => 0.0,
        },
        previews: ModelRc::new(VecModel::from(previews)),
    }
}

/// The tile under a highlight: one in the rows, or one inside the open folder.
fn tile_at(st: &State, f: Focus) -> Option<Act> {
    match f {
        Focus::Rows(r, c) | Focus::Moving(r, c) => st.rows.get(r).and_then(|row| row.tiles.get(c)).map(|t| t.2.clone()),
        Focus::Folder(i) => st.folder.as_ref().and_then(|f| f.apps.get(i)).map(|a| Act::App(a.clone())),
        _ => None,
    }
}

/// How a tile is named in the saved arrangement.
fn entry_id(a: &Act) -> Option<String> {
    match a {
        Act::App(a) => Some(a.id.clone()),
        Act::Folder(f) => Some(format!("folder:{}", f.id)),
        _ => None,
    }
}

/// Options when OK is held on a tile (AppOptionsDialog / FolderOptionsDialog), in Fire TV's order.
fn options_for(st: &State) -> Vec<&'static str> {
    // Moving works in Your apps and the Apps tab, where your order shows.
    let movable = match st.back {
        Focus::Rows(r, _) => (st.tab == 0 && st.rows.get(r).is_some_and(|row| row.key == "apps")) || st.tab == 6,
        _ => false,
    };
    let pin = |id: &str| if data::is_pinned(id) { "Unpin from Home" } else { "Pin to Home" };
    match &st.target {
        Some(Act::App(a)) => {
            let mut v = vec!["Open", pin(&a.id)];
            if movable {
                v.push("Move");
            }
            if data::folder_of(&a.id).is_some() {
                v.extend(["Move to another folder", "Remove from folder"]);
            } else {
                v.push("Add to folder");
            }
            v.extend(["Hide", "Cancel"]);
            v
        }
        Some(Act::Folder(f)) => {
            let mut v = vec!["Open", pin(&format!("folder:{}", f.id))];
            if movable {
                v.push("Move");
            }
            v.extend(["Rename", "Remove folder (apps go back to Home)", "Cancel"]);
            v
        }
        _ => vec![],
    }
}

/// Add to folder's list: New folder, each folder, Cancel.
fn pick_items() -> Vec<String> {
    let mut v = vec!["New folder".to_string()];
    v.extend(data::folders().into_iter().map(|(_, n)| n));
    v.push("Cancel".into());
    v
}

/// The button above a tab's rows, and the note beside it, as on Fire TV.
fn header_for(tab: usize) -> (String, &'static str) {
    if browsing().is_some() {
        return ("Back".into(), "");
    }
    match tab {
        2 if !plex::PLEX.connected() => ("Connect Plex".into(), "Shows from your Plex server appear here once it's connected."),
        1 => ("Set up Movies".into(), "Movies from Plex, Jellyfin, Emby, USB, this PC and your network shares."),
        4 => ("Set up TV tuners".into(), "Channels from HDHomeRun network tuners and USB TV tuners."),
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
    let tile = match r.kind {
        1 => 233.0,
        2 => 188.0,
        _ => 140.5,
    };
    if r.title.is_empty() {
        // A grid row (Apps tab): 16dp between rows.
        return tile + 16.0;
    }
    if r.divider { 11.0 + 10.0 + 24.0 + 10.0 + 14.0 + tile + 14.0 + 16.0 } else { 28.0 + 14.0 + tile + 14.0 + 8.0 }
}

/// Where the rows start: below Home's banner, or below a tab's setup button.
fn rows_top(st: &State, message_shown: bool) -> f32 {
    let mut y = 0.0;
    if st.tab == 0 && layout::load().banner_on {
        y += 200.0 + 20.0;
    }
    if browsing().is_some() {
        y += 104.0 + 16.0;
    } else if !header_for(st.tab).0.is_empty() {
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
        FOLDER_COLUMNS.with(|c| c.set((((w - 192.0 + 16.0) / 216.0).floor() as usize).max(1)));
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
                tiles: ModelRc::new(VecModel::from(r.tiles.iter().map(|(l, s, a)| tile_model(l, s, a)).collect::<Vec<_>>())),
            };
            y += row_height(r);
            row
        })
        .collect();
    ui.set_rows(ModelRc::new(VecModel::from(model)));
    ui.set_message(if st.rows.is_empty() { message.into() } else { SharedString::default() });
    let shown = visible_tabs();
    ui.set_tabs(ModelRc::new(VecModel::from(shown.iter().map(|t| SharedString::from(TABS[*t])).collect::<Vec<_>>())));
    ui.set_tab(shown.iter().position(|t| *t == st.tab).unwrap_or(0) as i32);
    sheet::SCREEN_W.with(|c| c.set(if w > 0.0 { w } else { 1280.0 }));
    // Screen fit: space kept free at the sides for TVs that crop the picture.
    ui.set_margin(settings::get("screen_margin").and_then(|v| v.parse::<f32>().ok()).unwrap_or(48.0));
    let (hb, hn) = header_for(st.tab);
    ui.set_header_button(hb.as_str().into());
    ui.set_header_note(hn.into());
    let b = browsing();
    ui.set_browse_title(b.as_ref().map(|i| i.title.clone()).unwrap_or_default().into());
    ui.set_browse_summary(b.and_then(|i| i.summary).unwrap_or_default().into());
    ui.set_banner(st.tab == 0 && layout::load().banner_on);
    set_stats(ui);
    update_focus(ui, st);
}

fn set_dialog(ui: &Shell, title: &str, items: Vec<SharedString>, index: i32) {
    ui.set_dialog_title(title.into());
    ui.set_dialog_items(ModelRc::new(VecModel::from(items)));
    ui.set_dialog_index(index);
    ui.set_dialog_has_field(false);
    ui.set_dialog_open(true);
}

fn update_focus(ui: &Shell, st: &State) {
    // While a dialog is open, the tile it's about keeps its highlight underneath.
    let shown = match st.focus {
        Focus::Options(_) | Focus::Pick(_) | Focus::Rename(_) => st.back,
        f => f,
    };
    let (top, row, col) = match shown {
        Focus::Top(i) => (i as i32, -1, 0),
        Focus::Rows(r, c) | Focus::Moving(r, c) => (-1, r as i32, c as i32),
        _ => (-1, -1, 0),
    };
    ui.set_moving(matches!(st.focus, Focus::Moving(..)));
    let title_of = |a: &Option<Act>| match a {
        Some(Act::App(a)) => a.name.clone(),
        Some(Act::Folder(f)) => f.name.clone(),
        _ => String::new(),
    };
    match st.focus {
        Focus::Options(i) => {
            let items = options_for(st).into_iter().map(SharedString::from).collect();
            set_dialog(ui, &title_of(&st.target), items, i as i32);
        }
        Focus::Pick(i) => set_dialog(ui, "Add to folder", pick_items().into_iter().map(SharedString::from).collect(), i as i32),
        Focus::Rename(i) => {
            // NameDialog: the name in a box, then Save and Cancel.
            set_dialog(ui, "Rename folder", vec!["Save".into(), "Cancel".into()], i as i32 - 1);
            ui.set_dialog_has_field(true);
            ui.set_dialog_field(st.edit.as_str().into());
        }
        Focus::Hidden(i) => {
            let mut items: Vec<SharedString> = data::hidden_apps().into_iter().map(|a| SharedString::from(format!("Show {}", a.name))).collect();
            items.push("Close".into());
            set_dialog(ui, "Hidden apps", items, i as i32);
        }
        _ => ui.set_dialog_open(false),
    }
    // FolderView: the folder's name and its apps over everything else.
    match &st.folder {
        Some(f) => {
            ui.set_folder_open(true);
            ui.set_folder_title(f.name.as_str().into());
            ui.set_folder_columns(folder_columns() as i32);
            let tiles: Vec<Tile> = f.apps.iter().map(|a| tile_model(&a.name, "", &Act::App(a.clone()))).collect();
            ui.set_folder_tiles(ModelRc::new(VecModel::from(tiles)));
            ui.set_folder_sel(match shown {
                Focus::Folder(i) => i as i32,
                _ => -1,
            });
        }
        None => ui.set_folder_open(false),
    }
    ui.set_header_selected(st.focus == Focus::Header);
    // PlexDetails.
    match (&st.details, st.focus) {
        (Some((item, _)), Focus::Details(sel)) => {
            ui.set_details_open(true);
            ui.set_details_parent(item.grandparent_title.clone().unwrap_or_default().into());
            ui.set_details_title(item.title.as_str().into());
            let mut meta: Vec<String> = Vec::new();
            if item.kind == "episode" {
                meta.push(item.subtitle.clone());
            }
            meta.extend(item.year.clone());
            if item.duration_ms > 0 {
                meta.push(format!("{} min", item.duration_ms / 60_000));
            }
            if item.watched {
                meta.push("Watched".into());
            }
            ui.set_details_meta(meta.join("  \u{b7}  ").into());
            ui.set_details_summary(item.summary.clone().unwrap_or_default().into());
            let srv = media::of(&item.server);
            ui.set_details_from(format!("From {}", srv.name().unwrap_or_else(|| srv.label().into())).into());
            let img = srv.image(item.thumb.as_deref(), 400, 600).and_then(|u| art::get(&u)).and_then(|p| art(&Some(p)));
            ui.set_details_has_art(img.is_some());
            ui.set_details_art(img.unwrap_or_default());
            let buttons = details_buttons(item);
            ui.set_details_widths(ModelRc::new(VecModel::from(buttons.iter().map(|b| b.1).collect::<Vec<_>>())));
            ui.set_details_buttons(ModelRc::new(VecModel::from(buttons.into_iter().map(|b| SharedString::from(b.0)).collect::<Vec<_>>())));
            ui.set_details_sel(sel as i32);
        }
        _ => ui.set_details_open(false),
    }
    // Home's banner describes the highlighted tile, like on Fire TV.
    match (shown, tile_at(st, shown)) {
        (Focus::Rows(..) | Focus::Moving(..), Some(Act::App(a))) if st.tab == 0 => {
            ui.set_banner_title(a.name.as_str().into());
            ui.set_banner_sub("Press OK to open \u{00b7} hold OK for options".into());
            let img = art(&a.art);
            ui.set_banner_has_art(img.is_some());
            ui.set_banner_is_banner(a.banner);
            ui.set_banner_art(img.unwrap_or_default());
        }
        (Focus::Rows(..) | Focus::Moving(..), Some(Act::Folder(f))) if st.tab == 0 => {
            ui.set_banner_title(f.name.as_str().into());
            ui.set_banner_sub(format!("{} apps", f.apps.len()).into());
            ui.set_banner_has_art(false);
        }
        (Focus::Rows(..), Some(Act::Media(i))) if st.tab == 0 => {
            ui.set_banner_title(i.title.as_str().into());
            ui.set_banner_sub(i.subtitle.as_str().into());
            ui.set_banner_has_art(false);
        }
        (Focus::Rows(..) | Focus::Moving(..), Some(Act::Window(_))) if st.tab == 0 => {
            let name = st.rows.get(row as usize).and_then(|r| r.tiles.get(col as usize)).map(|t| t.0.clone()).unwrap_or_default();
            ui.set_banner_title(name.into());
            ui.set_banner_sub("Press OK to open \u{00b7} hold OK for options".into());
            ui.set_banner_has_art(false);
        }
        _ => {
            ui.set_banner_has_art(false);
            ui.set_banner_title(format!("Hi, {}", settings::active().name).into());
            ui.set_banner_sub("Pick an app below".into());
        }
    }
    ui.set_top_index(top);
    ui.set_sel_row(row);
    ui.set_sel_col(col);
    // The chosen row moves to the top, like the Games tab on Fire TV.
    // Behind an open folder, the page stays where it was.
    let scroll_row = match (shown, st.folder_back) {
        (Focus::Folder(_), Focus::Rows(r, _)) => r as i32,
        _ => row,
    };
    let scroll: f32 = if scroll_row > 0 { rows_top(st, false) + st.rows[..scroll_row as usize].iter().map(row_height).sum::<f32>() } else { 0.0 };
    ui.set_scroll(scroll);
    // Sheets, bottom to top; and the profile circle in the top bar.
    let mut models: Vec<SheetModel> = st.sheets.iter().enumerate().map(|(i, o)| o.model(i + 1 == st.sheets.len())).collect();
    // A full-screen page hides what's under it (Fire TV closes Quick settings while one is open).
    if let Some(p) = models.iter().rposition(|m| m.style >= 2) {
        models.drain(..p);
    }
    ui.set_sheets(ModelRc::new(VecModel::from(models)));
    ui.set_fit_frame(st.sheets.last().is_some_and(|o| o.screen.frame()));
    ui.set_typing(matches!(st.focus, Focus::Rename(_)) || (st.focus == Focus::Sheet && st.sheets.last().is_some_and(|o| o.screen.typing())));
    let me = settings::active();
    ui.set_avatar(me.face().into());
    ui.set_avatar_icon(sheet::picture(&me.face()));
    let c = me.rgb();
    ui.set_avatar_color(slint::Color::from_rgb_u8((c >> 16) as u8, (c >> 8) as u8, c as u8));
}

/// "Stats on screen": the corner readout, when it's on.
/// Server rows or posters arrived: draw them. True if it redrew.
fn fresh(ui: &Shell, st: &mut State) -> bool {
    let new = media::DIRTY.swap(false, std::sync::atomic::Ordering::SeqCst) | art::DIRTY.swap(false, std::sync::atomic::Ordering::SeqCst);
    if !new || matches!(st.focus, Focus::Moving(..) | Focus::Folder(_)) {
        return false;
    }
    let (rows, msg) = rows_for(st.tab);
    st.rows = rows;
    if let Focus::Rows(r, c) = st.focus {
        st.focus = if st.rows.is_empty() {
            Focus::Top(top_of(st.tab))
        } else {
            let r = r.min(st.rows.len() - 1);
            Focus::Rows(r, c.min(st.rows[r].tiles.len().saturating_sub(1)))
        };
    }
    render(ui, st, msg);
    true
}

fn set_stats(ui: &Shell) {
    let lines: Vec<SharedString> = if settings::flag("stats_overlay", false) { data::overlay_lines().into_iter().map(SharedString::from).collect() } else { vec![] };
    ui.set_stats(ModelRc::new(VecModel::from(lines)));
}

fn open(st: &mut State, screen: Box<dyn sheet::Screen>) {
    let mut o = sheet::Open::new(screen);
    o.rebuild();
    st.sheets.push(o);
}

/// Carries out what a sheet asked for.
fn apply(st: &mut State, flow: sheet::Flow) {
    use sheet::Flow::*;
    match flow {
        Stay => {}
        Close => {
            st.sheets.pop();
        }
        Pop(n) => {
            for _ in 0..n {
                st.sheets.pop();
            }
        }
        CloseAll => st.sheets.clear(),
        Push(s) => open(st, s),
        Replace(s) => {
            st.sheets.pop();
            open(st, s);
        }
        Then(a, b) => {
            apply(st, *a);
            apply(st, *b);
        }
    }
}

/// A details page's buttons and widths: Resume and Start over, or Play; then Back.
fn details_buttons(item: &media::Item) -> Vec<(String, f32)> {
    let mut v = if item.offset_ms > 0 {
        vec![(format!("Resume ({} min in)", item.offset_ms / 60_000), 260.0), ("Start over".to_string(), 180.0)]
    } else {
        vec![("Play".to_string(), 200.0)]
    };
    v.push(("Back".into(), 140.0));
    // They share the space beside the poster (64dp margins, 280dp poster, 36dp gap), shrinking to fit.
    let room = sheet::SCREEN_W.with(|w| w.get()) - 64.0 * 2.0 - 280.0 - 36.0 - 12.0 * (v.len() as f32 - 1.0);
    let total: f32 = v.iter().map(|b| b.1).sum();
    if total > room && room > 0.0 {
        for b in &mut v {
            b.1 *= room / total;
        }
    }
    v
}

/// Opens a server item the right way (PlexOpen): shows, seasons and artists browse, movies and
/// episodes get a details page, albums play.
fn open_media(st: &mut State, item: media::Item, from: Focus) -> Focus {
    match item.kind.as_str() {
        "show" | "season" | "artist" => {
            BROWSE.with(|b| b.borrow_mut().push((item, from)));
            Focus::Header
        }
        "album" => {
            media::play_album(&item);
            from
        }
        _ => {
            st.details = Some((item, from));
            Focus::Details(0)
        }
    }
}

/// Typed text Shift accepts in a name: no control keys or the keyboard's special keys.
fn typed(s: &str) -> Option<&str> {
    (!s.is_empty() && s.chars().all(|c| !c.is_control() && !('\u{e000}'..='\u{f8ff}').contains(&c))).then_some(s)
}

fn main() -> Result<(), slint::PlatformError> {
    // The updater runs this to check a new build works on this PC before installing it.
    if std::env::args().any(|a| a == "--version") {
        println!("shifttv-shell build {}", option_env!("GITHUB_RUN_NUMBER").unwrap_or("dev"));
        return Ok(());
    }
    let ui = Shell::new()?;
    ui.window().set_fullscreen(true);

    let (rows, msg) = rows_for(0);
    let st = Rc::new(RefCell::new(State {
        tab: 0,
        rows,
        focus: Focus::Top(1),
        before_sheet: Focus::Top(1),
        sheets: Vec::new(),
        target: None,
        back: Focus::Top(1),
        folder: None,
        folder_back: Focus::Top(1),
        edit: String::new(),
        details: None,
    }));
    // Look for a newer Shift once at startup, as Fire TV does (only GitHub is contacted).
    updates::check();
    // "Who's watching?" when Shift starts, if there's more than one profile (pickerOnWake).
    if settings::profiles().len() > 1 && settings::flag("picker_on_wake", true) {
        let mut s = st.borrow_mut();
        open(&mut s, Box::new(screens::Picker));
        s.focus = Focus::Sheet;
    }
    render(&ui, &st.borrow(), msg);

    let ui_w = ui.as_weak();
    let st2 = st.clone();
    ui.on_key(move |k| {
        let ui = ui_w.unwrap();
        let mut st = st2.borrow_mut();
        let st = &mut *st;
        let shown = visible_tabs();
        let gear = shown.len() + 1;
        let mut reload = false;
        let focus = st.focus;
        // Backspace erases while typing a name; everywhere else it's Back.
        let k = match (k.as_str(), focus) {
            ("erase", Focus::Rename(_) | Focus::Sheet) => "erase",
            ("erase", _) => "back",
            (k, _) => k,
        };
        if let Ok(mut last) = advanced::LAST_KEY.lock() {
            *last = match k {
                "ok" => "OK".into(),
                "hold" => "OK (held)".into(),
                "back" | "erase" => "Back".into(),
                other => other.strip_prefix("char:").map(|c| c.to_string()).unwrap_or_else(|| other[..1].to_uppercase() + &other[1..]),
            };
        }
        match k {
            "up" | "down" | "left" | "right" => sounds::play(sounds::Sound::Move),
            "ok" | "hold" => sounds::play(sounds::Sound::Select),
            "back" => sounds::play(sounds::Sound::Back),
            _ => {}
        }
        let cols = folder_columns();
        let folder_len = st.folder.as_ref().map(|f| f.apps.len()).unwrap_or(0);
        st.focus = match (focus, k) {
            // Top bar: tabs open as soon as they're highlighted, like on Fire TV.
            (Focus::Top(i), "left") => Focus::Top(i.saturating_sub(1)),
            (Focus::Top(i), "right") => Focus::Top((i + 1).min(gear)),
            (Focus::Top(i), "down") if i > 0 && i < gear && !header_for(st.tab).0.is_empty() => Focus::Header,
            (Focus::Top(i), "down") if !st.rows.is_empty() && i > 0 && i < gear => Focus::Rows(0, 0),
            (Focus::Top(i), "ok") if i == gear => {
                st.before_sheet = focus;
                open(st, Box::new(screens::QuickSettings::default()));
                Focus::Sheet
            }
            // The profile circle opens "Who's watching?".
            (Focus::Top(0), "ok") => {
                st.before_sheet = focus;
                open(st, Box::new(screens::Picker));
                Focus::Sheet
            }
            (Focus::Top(i), "ok") if i > 0 && i < gear && !st.rows.is_empty() => Focus::Rows(0, 0),
            (Focus::Top(_), _) => focus,
            // Browsing: Back (the button or the key) goes back a level, to the tile it came from.
            (Focus::Header | Focus::Rows(..), "back") | (Focus::Header, "ok") if browsing().is_some() => {
                reload = true;
                BROWSE.with(|b| b.borrow_mut().pop()).map(|x| x.1).unwrap_or(Focus::Top(top_of(st.tab)))
            }
            (Focus::Header, "up") if browsing().is_some() => focus,
            (Focus::Header, "ok") if st.tab == 4 => {
                st.before_sheet = focus;
                open(st, Box::new(tuners::TunerSetup::default()));
                Focus::Sheet
            }
            (Focus::Header, "ok") if st.tab == 1 => {
                st.before_sheet = focus;
                open(st, Box::new(screens::MoviesSetup::default()));
                Focus::Sheet
            }
            (Focus::Header, "ok") if st.tab == 2 && !plex::PLEX.connected() => {
                st.before_sheet = focus;
                open(st, Box::new(screens::PlexConnect::default()));
                Focus::Sheet
            }
            (Focus::Header, "up") | (Focus::Header, "back") => Focus::Top(top_of(st.tab)),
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
                        if hidden.len() > 1 { Focus::Hidden(i.min(hidden.len() - 2)) } else { Focus::Top(top_of(st.tab)) }
                    }
                    None => Focus::Header,
                }
            }
            (Focus::Hidden(_), _) => focus,
            // Hold OK on a tile (in the rows or inside a folder): its options.
            (Focus::Rows(..) | Focus::Folder(_), "hold") => match tile_at(st, focus) {
                Some(a @ (Act::App(_) | Act::Folder(_))) => {
                    st.target = Some(a);
                    st.back = focus;
                    Focus::Options(0)
                }
                _ => focus,
            },
            (Focus::Options(i), "up") => Focus::Options(i.saturating_sub(1)),
            (Focus::Options(i), "down") => Focus::Options((i + 1).min(options_for(st).len().saturating_sub(1))),
            (Focus::Options(_), "back") => st.back,
            (Focus::Options(i), "ok") => {
                let choice = options_for(st).get(i).copied().unwrap_or("Cancel");
                let target = st.target.clone();
                let id = target.as_ref().and_then(entry_id).unwrap_or_default();
                match (choice, target) {
                    ("Open", Some(Act::Folder(f))) => {
                        st.folder = Some(f);
                        st.folder_back = st.back;
                        Focus::Folder(0)
                    }
                    ("Open", Some(a)) => {
                        data::act(&a);
                        st.back
                    }
                    ("Pin to Home" | "Unpin from Home", _) => {
                        data::toggle_pin(&id);
                        reload = true;
                        st.back
                    }
                    ("Move", _) => match st.back {
                        Focus::Rows(r, c) => Focus::Moving(r, c),
                        b => b,
                    },
                    ("Add to folder" | "Move to another folder", _) => Focus::Pick(0),
                    ("Remove from folder", Some(Act::App(a))) => {
                        data::remove_from_folder(&a.id);
                        reload = true;
                        st.back
                    }
                    ("Hide", Some(Act::App(a))) => {
                        data::set_hidden(&a.id, true);
                        reload = true;
                        st.back
                    }
                    ("Rename", Some(Act::Folder(f))) => {
                        st.edit = f.name.clone();
                        Focus::Rename(0)
                    }
                    ("Remove folder (apps go back to Home)", Some(Act::Folder(f))) => {
                        data::delete_folder(&f.id);
                        reload = true;
                        st.back
                    }
                    _ => st.back,
                }
            }
            (Focus::Options(_), _) => focus,
            // Add to folder: a new folder takes the app's place; or one you already have.
            (Focus::Pick(i), "up") => Focus::Pick(i.saturating_sub(1)),
            (Focus::Pick(i), "down") => Focus::Pick((i + 1).min(pick_items().len() - 1)),
            (Focus::Pick(_), "back") => st.back,
            (Focus::Pick(i), "ok") => {
                let folders = data::folders();
                if let Some(Act::App(a)) = &st.target {
                    if i == 0 {
                        data::add_to_folder(&a.id, None);
                        reload = true;
                    } else if let Some((fid, _)) = folders.get(i - 1) {
                        data::add_to_folder(&a.id, Some(fid));
                        reload = true;
                    }
                }
                st.back
            }
            (Focus::Pick(_), _) => focus,
            // Rename folder: type the name; Save or Cancel.
            (Focus::Rename(i), "up") => Focus::Rename(i.saturating_sub(1)),
            (Focus::Rename(i), "down") => Focus::Rename((i + 1).min(2)),
            (Focus::Rename(_), "back") => st.back,
            (Focus::Rename(_), "erase") => {
                st.edit.pop();
                focus
            }
            (Focus::Rename(i), "ok") => {
                if i < 2 {
                    if let Some(Act::Folder(f)) = &st.target {
                        data::rename_folder(&f.id, &st.edit);
                        reload = true;
                    }
                }
                st.back
            }
            (Focus::Rename(_), k) => {
                if let Some(t) = k.strip_prefix("char:").and_then(typed) {
                    if st.edit.chars().count() + t.chars().count() <= 30 {
                        st.edit.push_str(t);
                    }
                }
                focus
            }
            // Inside a folder: a grid of its apps; Back closes it.
            (Focus::Folder(i), "left") => Focus::Folder(i.saturating_sub(1)),
            (Focus::Folder(i), "right") => Focus::Folder((i + 1).min(folder_len.saturating_sub(1))),
            (Focus::Folder(i), "up") if i >= cols => Focus::Folder(i - cols),
            (Focus::Folder(i), "down") if i + cols < folder_len => Focus::Folder(i + cols),
            (Focus::Folder(i), "down") if i / cols < folder_len.saturating_sub(1) / cols => Focus::Folder(folder_len - 1),
            (Focus::Folder(_), "back") => {
                st.folder = None;
                st.folder_back
            }
            (Focus::Folder(_), "ok") => {
                if let Some(a) = tile_at(st, focus) {
                    data::act(&a);
                }
                focus
            }
            (Focus::Folder(_), _) => focus,
            // Moving a tile: left and right move it, OK or Back drops it (saved as you go).
            (Focus::Moving(r, c), "left" | "right") => {
                let delta = if k == "left" { -1 } else { 1 };
                if let Some(id) = tile_at(st, focus).as_ref().and_then(entry_id) {
                    data::move_entry(&id, delta);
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
            (Focus::Rows(0, _), "up") => Focus::Top(top_of(st.tab)),
            (Focus::Rows(r, c), "up") => Focus::Rows(r - 1, c.min(st.rows[r - 1].tiles.len().saturating_sub(1))),
            (Focus::Rows(r, c), "down") if r + 1 < st.rows.len() => Focus::Rows(r + 1, c.min(st.rows[r + 1].tiles.len().saturating_sub(1))),
            (Focus::Rows(_, _), "back") => Focus::Top(top_of(st.tab)),
            // The details page: Resume / Start over / Play, and Back.
            (Focus::Details(i), "left") => Focus::Details(i.saturating_sub(1)),
            (Focus::Details(i), "right") => Focus::Details((i + 1).min(st.details.as_ref().map(|d| details_buttons(&d.0).len() - 1).unwrap_or(0))),
            (Focus::Details(_), "back") => st.details.take().map(|d| d.1).unwrap_or(Focus::Top(top_of(st.tab))),
            (Focus::Details(i), "ok") => {
                let (item, from) = st.details.take().expect("open");
                let n = details_buttons(&item).len();
                if i + 1 < n {
                    // With a resume point: Resume, then Start over.
                    media::play(&item, item.offset_ms > 0 && i == 1);
                }
                from
            }
            (Focus::Details(_), _) => focus,
            (Focus::Rows(_, _), "ok") if matches!(tile_at(st, focus), Some(Act::Media(_))) => {
                let Some(Act::Media(item)) = tile_at(st, focus) else { unreachable!() };
                reload = true;
                open_media(st, item, focus)
            }
            (Focus::Rows(_, _), "ok") => match tile_at(st, focus) {
                Some(Act::Folder(f)) => {
                    st.folder = Some(f);
                    st.folder_back = focus;
                    Focus::Folder(0)
                }
                Some(a) => {
                    data::act(&a);
                    focus
                }
                None => focus,
            },
            (Focus::Rows(_, _), _) => focus,
            (Focus::Sheet, k) => {
                let flow = match st.sheets.last_mut() {
                    None => sheet::Flow::CloseAll,
                    Some(top) => match k {
                        "up" | "down" | "left" | "right" => {
                            // A screen can take Left and Right itself (the firewall's two lists).
                            if !top.screen.arrow(k) {
                                top.arrow(k);
                            }
                            sheet::Flow::Stay
                        }
                        "ok" => match top.selected() {
                            Some(id) => top.screen.ok(&id),
                            None => sheet::Flow::Stay,
                        },
                        "back" => top.screen.back(),
                        other => match other.strip_prefix("char:") {
                            Some(t) if typed(t).is_none() => sheet::Flow::Stay,
                            _ => top.screen.key(other).unwrap_or(sheet::Flow::Stay),
                        },
                    },
                };
                apply(st, flow);
                // Settings and profiles may have changed what Home shows.
                reload = true;
                if st.sheets.is_empty() { st.before_sheet } else { Focus::Sheet }
            }
        };
        if let Focus::Top(i) = st.focus {
            if i >= 1 && i < gear && shown[i - 1] != st.tab {
                st.tab = shown[i - 1];
                reload = true;
            }
        }
        if reload {
            // A hidden tab can't stay open.
            if !visible_tabs().contains(&st.tab) {
                st.tab = 0;
            }
            let (rows, msg) = rows_for(st.tab);
            st.rows = rows;
            // Keep the highlight on something that still exists.
            let clamp = |r: usize, c: usize, rows: &Vec<Row>| {
                if rows.is_empty() {
                    return None;
                }
                let r = r.min(rows.len() - 1);
                Some((r, c.min(rows[r].tiles.len().saturating_sub(1))))
            };
            let fix = |f: Focus, rows: &Vec<Row>, tab: usize| match f {
                Focus::Rows(r, c) => clamp(r, c, rows).map(|(r, c)| Focus::Rows(r, c)).unwrap_or(Focus::Top(top_of(tab))),
                Focus::Moving(r, c) => clamp(r, c, rows).map(|(r, c)| Focus::Moving(r, c)).unwrap_or(Focus::Top(top_of(tab))),
                f => f,
            };
            // An open folder shows its new contents; once it's empty or gone, it closes.
            if let Some(f) = &st.folder {
                st.folder = data::folder(&f.id).filter(|f| !f.apps.is_empty());
            }
            st.folder_back = fix(st.folder_back, &st.rows, st.tab);
            st.focus = match (st.focus, &st.folder) {
                (Focus::Folder(i), Some(f)) => Focus::Folder(i.min(f.apps.len() - 1)),
                (Focus::Folder(_), None) => st.folder_back,
                (f, _) => fix(f, &st.rows, st.tab),
            };
            for o in &mut st.sheets {
                o.rebuild();
            }
            render(&ui, st, msg);
        } else {
            update_focus(&ui, st);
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
            // A playback problem, shown once Shift is back in front.
            if let Some(note) = player::NOTE.lock().ok().and_then(|mut n| n.take()) {
                let mut s = st.borrow_mut();
                if s.sheets.is_empty() {
                    s.before_sheet = s.focus;
                }
                open(&mut s, Box::new(screens::Message { title: "Couldn't play".into(), text: note }));
                s.focus = Focus::Sheet;
                drop(s);
                update_focus(&ui, &st.borrow());
            }
            set_stats(&ui);
            let mut st = st.borrow_mut();
            if !st.sheets.is_empty() {
                for o in &mut st.sheets {
                    o.rebuild();
                }
                update_focus(&ui, &st);
            }
            if fresh(&ui, &mut st) {
            } else if st.tab == 0 && matches!(st.focus, Focus::Top(_)) {
                let (rows, msg) = rows_for(0);
                st.rows = rows;
                render(&ui, &st, msg);
            }
        };
        tick();
        timer.start(slint::TimerMode::Repeated, std::time::Duration::from_secs(2), tick);
    }
    // Posters and server rows show as soon as they arrive.
    let quick = slint::Timer::default();
    {
        let ui_w = ui.as_weak();
        let st = st.clone();
        quick.start(slint::TimerMode::Repeated, std::time::Duration::from_millis(300), move || {
            let ui = ui_w.unwrap();
            if let Ok(mut s) = st.try_borrow_mut() {
                fresh(&ui, &mut s);
            }
        });
    }
    ui.run()
}
