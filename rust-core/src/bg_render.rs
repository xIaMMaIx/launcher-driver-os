//! Procedural backgrounds, drawn straight into the pixels of an Android RGB_565 bitmap.
//! Plain colours and pictures never get here: Java draws those itself.

use crate::config::BgMode;

/// Draws the theme for `mode` (row stride in bytes). Modes without a theme come out black.
pub fn render_bg_rgb565(buf: &mut [u8], width: u32, height: u32, stride: u32, mode: BgMode) {
    let w = width as usize;
    let h = height as usize;
    let row_bytes = stride as usize;
    if w == 0 || h == 0 || row_bytes < w * 2 || buf.len() < row_bytes * h {
        return;
    }

    // One RGB row at a time keeps the extra memory to a few KB
    let mut rgb = vec![0u8; w * 3];
    for (y, line) in buf.chunks_exact_mut(row_bytes).take(h).enumerate() {
        let ny = y as f32 / h as f32;
        match mode {
            BgMode::MidnightBlue => fill_beam_row(&mut rgb, ny, (4.0, 5.0, 8.0), (26.0, 42.0, 68.0), (42.0, 148.0, 232.0)),
            BgMode::CrimsonSport => fill_beam_row(&mut rgb, ny, (8.0, 3.0, 5.0), (140.0, 22.0, 40.0), (220.0, 72.0, 62.0)),
            BgMode::EmeraldNight => fill_beam_row(&mut rgb, ny, (3.0, 9.0, 9.0), (14.0, 118.0, 102.0), (54.0, 200.0, 178.0)),
            BgMode::CarbonFiber => fill_carbon_row(&mut rgb, y, ny),
            BgMode::PureBlack | BgMode::SolidColor | BgMode::CustomImage => {}
        }
        for (dst, px) in line.chunks_exact_mut(2).zip(rgb.chunks_exact(3)) {
            dst.copy_from_slice(&pack_rgb565(px[0], px[1], px[2]).to_le_bytes());
        }
    }
}

#[inline]
fn pack_rgb565(r: u8, g: u8, b: u8) -> u16 {
    (((r as u16) & 0xF8) << 8) | (((g as u16) & 0xFC) << 3) | ((b as u16) >> 3)
}

/// Fast analytical diagonal smoked-glass & sapphire light-beam shader matching the Pioneer DMH photo.
fn fill_beam_row(
    row: &mut [u8],
    ny: f32,
    base: (f32, f32, f32),
    primary: (f32, f32, f32),
    highlight: (f32, f32, f32),
) {
    let inv_w = 3.0 / row.len() as f32;
    let bottom_glow = ((ny - 0.76).max(0.0) / 0.24).powi(2);

    for (x, px) in row.chunks_exact_mut(3).enumerate() {
        let nx = x as f32 * inv_w;

        // Top-left glossy architectural glass plane (crisp diagonal cut sweeping down-left)
        let cut = nx * 0.84 + ny * 0.41;
        let glass_plane = if cut < 0.44 {
            let edge = 1.0 - (0.44 - cut).min(0.44) / 0.44;
            let left_lift = (1.0 - (nx / 0.14).min(1.0)).powi(2) * 0.35;
            (0.18 + edge * 0.42 + left_lift) * (1.0 - ny * 0.45)
        } else {
            0.0
        };

        // Two subtle diagonal smoked-silver glass beams sweeping across center and right
        let d1 = (nx * 0.72 + ny * 0.56 - 0.84).abs();
        let b1 = (1.0 - (d1 * 4.4).min(1.0)).powi(3) * 0.58;
        let d2 = (nx * 0.68 + ny * 0.62 - 1.12).abs();
        let b2 = (1.0 - (d2 * 5.2).min(1.0)).powi(2) * 0.36;

        // Soft sapphire ambient bloom along bottom-right edge (centered around x ~ 0.68)
        let dx_bot = (nx - 0.68).abs();
        let bot = bottom_glow * (1.0 - (dx_bot * 2.2).min(1.0)).max(0.0).powi(2);
        // Secondary faint blue shimmer near bottom-left under Media Card
        let dx_bl = (nx - 0.26).abs();
        let bl = ((ny - 0.55).max(0.0) / 0.45) * (1.0 - (dx_bl * 3.0).min(1.0)).max(0.0).powi(2) * 0.22;

        let p_amt = (b1 + b2 + glass_plane * 0.62).clamp(0.0, 1.0);
        let h_amt = (bot * 0.95 + bl).clamp(0.0, 1.0);

        let r = (base.0 + primary.0 * p_amt + highlight.0 * h_amt + glass_plane * 24.0).clamp(0.0, 255.0) as u8;
        let g = (base.1 + primary.1 * p_amt + highlight.1 * h_amt + glass_plane * 26.0).clamp(0.0, 255.0) as u8;
        let b = (base.2 + primary.2 * p_amt + highlight.2 * h_amt + glass_plane * 30.0).clamp(0.0, 255.0) as u8;

        px.copy_from_slice(&[r, g, b]);
    }
}

fn fill_carbon_row(row: &mut [u8], y: usize, ny: f32) {
    let inv_w = 3.0 / row.len() as f32;
    let cy = y % 8;
    for (x, px) in row.chunks_exact_mut(3).enumerate() {
        let nx = x as f32 * inv_w;
        let cx = x % 8;
        // 2x2 diagonal twill carbon weave
        let phase = (cx + cy) % 8;
        let shade: f32 = if phase < 3 {
            16.0
        } else if phase == 3 {
            28.0
        } else if phase < 6 {
            10.0
        } else {
            21.0
        };
        // Subtle cyan sheen near bottom edge
        let sheen = ((ny - 0.7).max(0.0) * 3.3).powi(2) * (1.0 - (nx - 0.5).abs() * 1.6).max(0.0);
        let r = (shade + sheen * 8.0).clamp(0.0, 255.0) as u8;
        let g = (shade + 1.0 + sheen * 28.0).clamp(0.0, 255.0) as u8;
        let b = (shade + 4.0 + sheen * 55.0).clamp(0.0, 255.0) as u8;

        px.copy_from_slice(&[r, g, b]);
    }
}
