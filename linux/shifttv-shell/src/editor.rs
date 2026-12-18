//! Edit Home screen (HomeEditor.kt): rows, the Pinned row and the banner. Changes save as they're
//! made; Undo steps back through them.

use std::{cell::RefCell, rc::Rc};

use crate::{
    data,
    layout::{self, HomeLayout},
    screens::{Confirm, NameInput},
    sheet::{Flow, Item, Screen, Sheet, Style},
};

/// Earlier versions, newest last: the layout and the pinned order.
type Undo = Rc<RefCell<Vec<(HomeLayout, Vec<String>)>>>;

fn snapshot() -> (HomeLayout, Vec<String>) {
    (layout::load(), data::pinned().into_iter().map(|p| p.0).collect())
}

/// Saves a change to the layout, remembering the old one for Undo.
fn change(undo: &Undo, f: impl FnOnce(&mut HomeLayout)) {
    let before = snapshot();
    let mut l = before.0.clone();
    f(&mut l);
    if l != before.0 {
        undo.borrow_mut().push(before);
        layout::save(&l);
    }
}

fn change_pinned(undo: &Undo, f: impl FnOnce(&mut Vec<String>)) {
    let before = snapshot();
    let mut p = before.1.clone();
    f(&mut p);
    if p != before.1 {
        undo.borrow_mut().push(before);
        data::set_pinned(p);
    }
}

fn button(label: impl Into<String>, id: &str) -> Item {
    Item::Button(label.into(), id.into())
}

#[derive(Default)]
pub struct HomeEditor {
    undo: Undo,
}

impl Screen for HomeEditor {
    fn build(&mut self) -> Sheet {
        let l = layout::load();
        let pinned = data::pinned().len();
        let mut v = vec![
            Item::Quiet("Select a row to move, hide, rename or resize it. Changes save as you go.".into()),
            button(format!("Featured banner: {}", if l.banner_on { "On" } else { "Off" }), "banner"),
        ];
        for (i, r) in l.rows.iter().enumerate() {
            let mut details = vec![if r.visible { "Shown".to_string() } else { "Hidden".to_string() }, r.tiles_label()];
            if r.id == "pinned" {
                details.push(format!("{pinned} pinned"));
            }
            if let Some(a) = layout::about(&r.id) {
                details.push(a.into());
            }
            v.push(Item::Card((i + 1).to_string(), r.display_title(), details.join(" \u{00b7} "), !r.visible, format!("row:{}", r.id)));
        }
        let mut last = Vec::new();
        if !self.undo.borrow().is_empty() {
            last.push(("Undo".to_string(), "undo".to_string()));
        }
        last.push(("Reset Home".into(), "reset".into()));
        last.push(("Done".into(), "done".into()));
        v.push(Item::Row(last));
        Sheet { style: Style::Page, title: "Edit Home screen".into(), items: v }
    }

    fn ok(&mut self, id: &str) -> Flow {
        if let Some(row) = id.strip_prefix("row:") {
            return Flow::Push(Box::new(RowOptions { id: row.into(), undo: self.undo.clone() }));
        }
        match id {
            "banner" => {
                change(&self.undo, |l| l.banner_on = !l.banner_on);
                Flow::Stay
            }
            "undo" => {
                if let Some((l, p)) = self.undo.borrow_mut().pop() {
                    layout::save(&l);
                    data::set_pinned(p);
                }
                Flow::Stay
            }
            "reset" => {
                let undo = self.undo.clone();
                Flow::Push(Box::new(Confirm {
                    title: "Reset Home?".into(),
                    text: "Rows go back to the default order and settings, and pinned items are cleared. Your app order and folders stay.".into(),
                    yes: "Reset".into(),
                    cancel_first: true,
                    then: Some(Box::new(move || {
                        undo.borrow_mut().push(snapshot());
                        layout::save(&HomeLayout::default());
                        data::set_pinned(vec![]);
                        Flow::Stay
                    })),
                }))
            }
            _ => Flow::Close,
        }
    }
}

/// A row's options: move, hide, rename, how many tiles.
struct RowOptions {
    id: String,
    undo: Undo,
}

impl Screen for RowOptions {
    fn build(&mut self) -> Sheet {
        let l = layout::load();
        let Some(r) = l.rows.iter().find(|r| r.id == self.id) else { return Sheet { style: Style::Dialog(420.0), title: String::new(), items: vec![] } };
        let mut v = vec![
            button("Move up", "up"),
            button("Move down", "down"),
            button(if r.visible { "Hide row" } else { "Show row" }, "toggle"),
            button("Rename", "rename"),
            button(format!("Tiles: {}", r.tiles_label()), "tiles"),
        ];
        if self.id == "pinned" {
            v.push(button("Arrange pinned items", "pinned"));
        }
        if self.id == "continue" {
            v.push(button("Clear Continue", "clear"));
        }
        v.push(button("Done", "done"));
        Sheet { style: Style::Dialog(420.0), title: r.display_title(), items: v }
    }

    fn ok(&mut self, action: &str) -> Flow {
        let id = self.id.clone();
        match action {
            "up" => change(&self.undo, |l| l.move_row(&id, -1)),
            "down" => change(&self.undo, |l| l.move_row(&id, 1)),
            "toggle" => change(&self.undo, |l| l.toggle_row(&id)),
            "tiles" => change(&self.undo, |l| l.cycle_tiles(&id)),
            "rename" => {
                let current = layout::load().rows.iter().find(|r| r.id == id).map(|r| r.display_title()).unwrap_or_default();
                let undo = self.undo.clone();
                // Rename replaces these options, as on Fire TV.
                return Flow::Replace(Box::new(NameInput::new("Rename row", &current, Box::new(move |name: String| {
                    change(&undo, |l| l.rename_row(&id, &name));
                    Flow::Stay
                }))));
            }
            "pinned" => return Flow::Replace(Box::new(PinnedItems { undo: self.undo.clone() })),
            "clear" => {
                let name = crate::settings::active().name;
                return Flow::Replace(Box::new(Confirm {
                    title: "Clear Continue?".into(),
                    text: format!("Empties {name}'s Continue row. Other profiles keep theirs."),
                    yes: "Clear".into(),
                    cancel_first: true,
                    then: Some(Box::new(|| {
                        crate::player::clear_resume();
                        Flow::Stay
                    })),
                }));
            }
            _ => return Flow::Close,
        }
        Flow::Stay
    }
}

/// Pinned items in order; choosing one moves or unpins it.
struct PinnedItems {
    undo: Undo,
}

impl Screen for PinnedItems {
    fn build(&mut self) -> Sheet {
        let p = data::pinned();
        let mut v = Vec::new();
        if p.is_empty() {
            v.push(Item::Quiet("Nothing pinned yet. Hold OK on any app or folder and choose Pin to Home.".into()));
        }
        for (i, (id, name)) in p.iter().enumerate() {
            v.push(Item::Button(format!("{}. {name}", i + 1), format!("item:{id}")));
        }
        v.push(button("Done", "done"));
        Sheet { style: Style::Dialog(420.0), title: "Pinned items".into(), items: v }
    }

    fn ok(&mut self, id: &str) -> Flow {
        match id.strip_prefix("item:") {
            Some(item) => Flow::Push(Box::new(PinnedItem { id: item.into(), undo: self.undo.clone() })),
            None => Flow::Close,
        }
    }
}

struct PinnedItem {
    id: String,
    undo: Undo,
}

impl Screen for PinnedItem {
    fn build(&mut self) -> Sheet {
        let name = data::pinned().into_iter().find(|p| p.0 == self.id).map(|p| p.1).unwrap_or_default();
        Sheet {
            style: Style::Dialog(420.0),
            title: name,
            items: vec![button("Move earlier", "earlier"), button("Move later", "later"), button("Unpin", "unpin"), button("Done", "done")],
        }
    }

    fn ok(&mut self, action: &str) -> Flow {
        let id = self.id.clone();
        let shift = |p: &mut Vec<String>, delta: i32| {
            if let Some(from) = p.iter().position(|x| *x == id) {
                let to = (from as i32 + delta).clamp(0, p.len() as i32 - 1) as usize;
                let x = p.remove(from);
                p.insert(to, x);
            }
        };
        match action {
            "earlier" => change_pinned(&self.undo, |p| shift(p, -1)),
            "later" => change_pinned(&self.undo, |p| shift(p, 1)),
            "unpin" => {
                change_pinned(&self.undo, |p| p.retain(|x| *x != id));
                return Flow::Close;
            }
            _ => return Flow::Close,
        }
        Flow::Stay
    }
}
