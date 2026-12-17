//! Text for Shift's screens: rasterized with fontdue from a font already on the system.

use std::collections::HashMap;

use smithay::backend::{allocator::Fourcc, renderer::element::memory::MemoryRenderBuffer};
use smithay::utils::Transform;

const FONTS: &[&str] = &[
    "/usr/share/fonts/truetype/noto/NotoSans-Regular.ttf",
    "/usr/share/fonts/noto/NotoSans-Regular.ttf",
    "/usr/share/fonts/google-noto/NotoSans-Regular.ttf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
    "/usr/share/fonts/dejavu/DejaVuSans.ttf",
    "/usr/share/fonts/TTF/DejaVuSans.ttf",
    "/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf",
    "/usr/share/fonts/cantarell/Cantarell-VF.otf",
];

pub struct Text {
    font: Option<fontdue::Font>,
    // Kept between frames so unchanged text isn't redrawn.
    cache: HashMap<(String, u32, u32), (MemoryRenderBuffer, (i32, i32))>,
}

impl Text {
    pub fn new() -> Self {
        let font = FONTS.iter().find_map(|p| {
            std::fs::read(p).ok().and_then(|b| fontdue::Font::from_bytes(b, fontdue::FontSettings::default()).ok())
        });
        if font.is_none() {
            eprintln!("Shift TV: no font found; install fonts-dejavu or fonts-noto.");
        }
        Text { font, cache: HashMap::new() }
    }

    /// A buffer holding `s` at `px` pixels in `color` (0xRRGGBB), and its size.
    pub fn render(&mut self, s: &str, px: u32, color: u32) -> Option<(MemoryRenderBuffer, (i32, i32))> {
        let key = (s.to_string(), px, color);
        if let Some(v) = self.cache.get(&key) {
            return Some(v.clone());
        }
        let font = self.font.as_ref()?;
        let size = px as f32;
        let line = font.horizontal_line_metrics(size)?;
        let ascent = line.ascent.ceil() as i32;
        let height = (line.ascent - line.descent).ceil() as i32 + 2;
        let glyphs: Vec<_> = s.chars().map(|c| font.rasterize(c, size)).collect();
        let width: i32 = glyphs.iter().map(|(m, _)| m.advance_width.ceil() as i32).sum::<i32>() + 2;
        if width <= 2 || height <= 0 {
            return None;
        }
        let (r, g, b) = (((color >> 16) & 0xff) as u32, ((color >> 8) & 0xff) as u32, (color & 0xff) as u32);
        let mut buf = vec![0u8; (width * height * 4) as usize];
        let mut x = 0i32;
        for (m, cov) in glyphs {
            let gx = x + m.xmin;
            let gy = ascent - (m.height as i32 + m.ymin);
            for row in 0..m.height as i32 {
                for col in 0..m.width as i32 {
                    let (px_, py_) = (gx + col, gy + row);
                    if px_ < 0 || py_ < 0 || px_ >= width || py_ >= height {
                        continue;
                    }
                    let a = cov[(row * m.width as i32 + col) as usize] as u32;
                    let i = ((py_ * width + px_) * 4) as usize;
                    // Premultiplied ARGB, stored little-endian as B, G, R, A.
                    buf[i] = (b * a / 255) as u8;
                    buf[i + 1] = (g * a / 255) as u8;
                    buf[i + 2] = (r * a / 255) as u8;
                    buf[i + 3] = a as u8;
                }
            }
            x += m.advance_width.ceil() as i32;
        }
        let mb = MemoryRenderBuffer::from_slice(&buf, Fourcc::Argb8888, (width, height), 1, Transform::Normal, None);
        if self.cache.len() > 400 {
            self.cache.clear();
        }
        self.cache.insert(key.clone(), (mb.clone(), (width, height)));
        Some((mb, (width, height)))
    }
}
