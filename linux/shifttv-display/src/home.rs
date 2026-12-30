//! Shift's home screen, drawn by the display server itself: running apps and installed apps as
//! tiles, moved through with the arrow keys and chosen with Enter.

use smithay::{
    backend::renderer::{
        element::{
            memory::MemoryRenderBufferRenderElement,
            solid::{SolidColorBuffer, SolidColorRenderElement},
            surface::WaylandSurfaceRenderElement,
            Kind,
        },
        ImportAll, ImportMem, Renderer,
    },
    desktop::Window,
    render_elements,
    utils::{Point, Size},
    wayland::{compositor::with_states, shell::xdg::XdgToplevelSurfaceData},
};

use crate::{apps::App, text::Text};

render_elements! {
    pub ShiftElement<R> where R: ImportAll + ImportMem;
    Surface=WaylandSurfaceRenderElement<R>,
    Solid=SolidColorRenderElement,
    Text=MemoryRenderBufferRenderElement<R>,
}

const BG: [f32; 4] = [0.063, 0.078, 0.094, 1.0];
const PANEL: [f32; 4] = [0.106, 0.133, 0.165, 1.0];
const PANEL_FOCUSED: [f32; 4] = [0.169, 0.227, 0.306, 1.0];
const WHITE: [f32; 4] = [1.0, 1.0, 1.0, 1.0];
const ACCENT: [f32; 4] = [0.31, 0.55, 1.0, 1.0];

const TILE_W: i32 = 300;
const TILE_H: i32 = 168;
const GAP: i32 = 28;
const MARGIN: i32 = 72;

/// What the home screen shows and where the highlight is.
pub struct Home {
    pub apps: Vec<App>,
    pub selected: usize,
    pub text: Text,
}

/// One tile: a running app to switch to, or an installed app to start.
pub enum Entry {
    Running(Window),
    App(usize),
}

impl Home {
    pub fn new() -> Self {
        Home { apps: crate::apps::installed(), selected: 0, text: Text::new() }
    }

    pub fn refresh_apps(&mut self) {
        self.apps = crate::apps::installed();
    }

    pub fn entries(&self, windows: &[Window]) -> Vec<Entry> {
        windows.iter().cloned().map(Entry::Running).chain((0..self.apps.len()).map(Entry::App)).collect()
    }

    fn columns(width: i32) -> usize {
        (((width - 2 * MARGIN + GAP) / (TILE_W + GAP)).max(1)) as usize
    }

    /// Arrow keys: dx/dy of -1, 0 or 1.
    pub fn step(&mut self, dx: i32, dy: i32, count: usize, width: i32) {
        if count == 0 {
            return;
        }
        let cols = Self::columns(width) as i32;
        let mut i = self.selected as i32 + dx + dy * cols;
        i = i.clamp(0, count as i32 - 1);
        self.selected = i as usize;
    }

    /// Everything on the home screen, front to back, for an output `size` pixels big.
    pub fn elements<R>(&mut self, renderer: &mut R, size: Size<i32, smithay::utils::Physical>, windows: &[Window]) -> Vec<ShiftElement<R>>
    where
        R: Renderer + ImportAll + ImportMem,
        R::TextureId: Send + Clone + 'static,
    {
        let mut front: Vec<ShiftElement<R>> = Vec::new();
        let mut back: Vec<ShiftElement<R>> = Vec::new();
        let entries = self.entries(windows);
        if self.selected >= entries.len() {
            self.selected = entries.len().saturating_sub(1);
        }
        let cols = Self::columns(size.w);

        let mut text = |front: &mut Vec<ShiftElement<R>>, renderer: &mut R, s: &str, px: u32, color: u32, x: i32, y: i32, max_w: i32| {
            if let Some((buf, (w, _h))) = self.text.render(s, px, color) {
                let src_w = w.min(max_w);
                if let Ok(el) = MemoryRenderBufferRenderElement::from_buffer(
                    renderer,
                    Point::from((x as f64, y as f64)),
                    &buf,
                    None,
                    Some(smithay::utils::Rectangle::new((0.0, 0.0).into(), (src_w as f64, _h as f64).into())),
                    Some((src_w, _h).into()),
                    Kind::Unspecified,
                ) {
                    front.push(ShiftElement::Text(el));
                }
            }
        };

        text(&mut front, renderer, "Shift TV", 46, 0xFFFFFF, MARGIN, 36, 400);

        // Scroll so the highlighted row is on screen.
        let top = 150;
        let row_h = TILE_H + GAP + 30;
        let sel_row = (self.selected / cols) as i32;
        let visible_rows = ((size.h - top - 80) / row_h).max(1);
        let first_row = (sel_row - visible_rows + 1).max(0);

        for (i, e) in entries.iter().enumerate() {
            let row = (i / cols) as i32 - first_row;
            if row < 0 || row >= visible_rows {
                continue;
            }
            let col = (i % cols) as i32;
            let x = MARGIN + col * (TILE_W + GAP);
            let y = top + row * row_h;
            let focused = i == self.selected;
            let (label, sub) = match e {
                Entry::Running(w) => (window_title(w), "Running \u{00b7} press OK to return"),
                Entry::App(k) => (self.apps[*k].name.clone(), "Shift TV app"),
            };
            text(&mut front, renderer, &label, 26, 0xFFFFFF, x + 20, y + TILE_H - 64, TILE_W - 40);
            if !sub.is_empty() {
                text(&mut front, renderer, sub, 18, if matches!(e, Entry::Running(_)) { 0x8FB4FF } else { 0x9AA6B2 }, x + 20, y + TILE_H - 30, TILE_W - 40);
            }
            let tile = SolidColorBuffer::new((TILE_W, TILE_H), if focused { PANEL_FOCUSED } else { PANEL });
            back.push(ShiftElement::Solid(SolidColorRenderElement::from_buffer(&tile, (x, y), 1.0, 1.0, Kind::Unspecified)));
            if focused {
                // The highlight: a white ring with a blue glow around it.
                let ring = SolidColorBuffer::new((TILE_W + 8, TILE_H + 8), WHITE);
                back.push(ShiftElement::Solid(SolidColorRenderElement::from_buffer(&ring, (x - 4, y - 4), 1.0, 1.0, Kind::Unspecified)));
                let glow = SolidColorBuffer::new((TILE_W + 24, TILE_H + 24), [ACCENT[0] * 0.35, ACCENT[1] * 0.35, ACCENT[2] * 0.35, 0.35]);
                back.push(ShiftElement::Solid(SolidColorRenderElement::from_buffer(&glow, (x - 12, y - 12), 1.0, 1.0, Kind::Unspecified)));
            }
        }
        if entries.is_empty() {
            text(&mut front, renderer, "No Shift TV apps yet. Only apps made for the TV and packaged for Shift TV appear here.", 24, 0x9AA6B2, MARGIN, top, size.w - 2 * MARGIN);
        }
        text(&mut front, renderer, "Arrows to move \u{00b7} Enter to open \u{00b7} Home or the Super key to come back here", 20, 0x9AA6B2, MARGIN, size.h - 60, size.w - 2 * MARGIN);

        let bg = SolidColorBuffer::new(size.to_logical(1), BG);
        back.push(ShiftElement::Solid(SolidColorRenderElement::from_buffer(&bg, (0, 0), 1.0, 1.0, Kind::Unspecified)));
        front.extend(back);
        front
    }
}

/// A running app's title, or its app ID.
pub fn window_title(w: &Window) -> String {
    let Some(t) = w.toplevel() else { return "App".into() };
    with_states(t.wl_surface(), |states| {
        states.data_map.get::<XdgToplevelSurfaceData>().and_then(|d| {
            let d = d.lock().ok()?;
            d.title.clone().filter(|s| !s.is_empty()).or_else(|| d.app_id.clone())
        })
    })
    .unwrap_or_else(|| "App".into())
}

/// A running app's ID: its Flatpak ID, for Shift TV apps.
pub fn app_id(w: &Window) -> Option<String> {
    with_states(w.toplevel()?.wl_surface(), |states| states.data_map.get::<XdgToplevelSurfaceData>()?.lock().ok()?.app_id.clone())
}
