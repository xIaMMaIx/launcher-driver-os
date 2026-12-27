//! Proportional two-page layout. Every size derives from the screen width/height, so 1024x600,
//! 1280x720, 1920x720, 2000x1200 and 2400x1080 keep the same optical ratios.
//!
//! Everything the driver taps (rail, media, map button) sits on the driver's side;
//! read-only cards (clock, weather, speed) sit on the other side. The dock keeps its order.

use crate::config::DOCK_COLS;
use crate::physics::PAGE_COUNT;

#[derive(Debug, Clone, Copy, Default)]
pub struct Rect {
    pub x: f32,
    pub y: f32,
    pub w: f32,
    pub h: f32,
}

impl Rect {
    #[inline]
    pub const fn new(x: f32, y: f32, w: f32, h: f32) -> Self {
        Self { x, y, w, h }
    }

    #[inline]
    pub fn contains(&self, px: f32, py: f32) -> bool {
        px >= self.x && px <= self.x + self.w && py >= self.y && py <= self.y + self.h
    }

    #[inline]
    pub fn right(&self) -> f32 {
        self.x + self.w
    }

    #[inline]
    pub fn bottom(&self) -> f32 {
        self.y + self.h
    }

    #[inline]
    pub fn cx(&self) -> f32 {
        self.x + self.w * 0.5
    }

    #[inline]
    pub fn cy(&self) -> f32 {
        self.y + self.h * 0.5
    }
}

/// Icon-only buttons on the driver-side rail:
/// [0] Volume +, [1] Volume -, [2] Microphone, [3] App Drawer, [4] Screen Off
pub const SIDEBAR_COUNT: usize = 5;

/// Inputs besides the screen size that change where things go.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct LayoutOptions {
    /// Steering wheel on the right (Thailand, UK, Japan): rail and controls go right.
    pub driver_right: bool,
    /// Picture skin: cards along the bottom and one full-width bar instead of the side rail.
    pub wallpaper: bool,
}

impl Default for LayoutOptions {
    fn default() -> Self {
        Self {
            driver_right: true,
            wallpaper: false,
        }
    }
}

/// Volume card with its own buttons (picture skin only).
#[derive(Debug, Clone, Copy, Default)]
pub struct VolumeCard {
    pub card: Rect,
    pub minus: Rect,
    pub plus: Rect,
}

/// Somewhere no touch or drawing reaches, for controls a skin does not have.
const NOWHERE: Rect = Rect::new(-10_000.0, -10_000.0, 1.0, 1.0);
const NO_VOLUME: VolumeCard = VolumeCard { card: NOWHERE, minus: NOWHERE, plus: NOWHERE };

#[derive(Debug, Clone)]
pub struct Layout {
    pub width: f32,
    pub height: f32,
    pub density: f32,

    pub sidebar: Rect,
    pub sidebar_items: [Rect; SIDEBAR_COUNT],
    pub page_viewport: Rect,

    pub bottom_bar: Rect,
    pub page_dots: [Rect; PAGE_COUNT],
    pub done_edit_btn: Rect,
    pub prev_page_btn: Rect,
    pub page_counter_rect: Rect,
    pub next_page_btn: Rect,

    // --- Page 1 (Home) ---
    pub media_card: Rect,
    pub album_art: Rect,
    pub media_progress: Rect,
    pub media_prev_btn: Rect,
    pub media_play_btn: Rect,
    pub media_next_btn: Rect,
    pub media_open_btn: Rect,
    pub info_card: Rect,
    pub speed_card: Rect,
    pub home_dock_bg: Rect,
    pub home_slots: [Rect; DOCK_COLS],
    pub home_slot_delete: [Rect; DOCK_COLS],

    // --- Page 2 (Speed & Map) ---
    pub map_card: Rect,
    pub drive_speed_card: Rect,
    pub drive_info_card: Rect,
    pub heading_card: Rect,
    pub map_launch_btn: Rect,

    // --- Modal / Overlay Panel ---
    pub modal_panel: Rect,
    pub modal_close_btn: Rect,
    pub app_reboot_btn: Rect,
    pub modal_content: Rect,

    // --- Picture skin only ---
    pub clock_area: Rect,
    pub shortcut_card: Rect,
    pub shortcut_auto: Rect,
    pub shortcut_map: Rect,
    pub volume: VolumeCard,
    pub drive_volume: VolumeCard,
}

impl Default for Layout {
    fn default() -> Self {
        Self::compute(1280.0, 720.0, 1.5, LayoutOptions::default())
    }
}

/// Splits `area` into (driver-side, far-side) columns with `gap` between them.
fn split_columns(area: Rect, near_ratio: f32, gap: f32, driver_right: bool) -> (Rect, Rect) {
    let near_w = (area.w - gap) * near_ratio;
    let far_w = area.w - gap - near_w;
    if driver_right {
        (
            Rect::new(area.x + far_w + gap, area.y, near_w, area.h),
            Rect::new(area.x, area.y, far_w, area.h),
        )
    } else {
        (
            Rect::new(area.x, area.y, near_w, area.h),
            Rect::new(area.x + near_w + gap, area.y, far_w, area.h),
        )
    }
}

impl Layout {
    pub fn compute(width: f32, height: f32, density: f32, opts: LayoutOptions) -> Self {
        let w = width.max(640.0);
        let h = height.max(360.0);
        let d = density.clamp(0.75, 4.5);
        let right = opts.driver_right;
        if opts.wallpaper {
            return Self::compute_wallpaper(w, h, d, right);
        }

        // Rail on the driver's side
        let sb_w = (w * 0.074).clamp(h * 0.116, h * 0.145);
        let sidebar = Rect::new(if right { w - sb_w } else { 0.0 }, 0.0, sb_w, h);
        let rail_h = h * 0.165;
        let mut sidebar_items = [Rect::default(); SIDEBAR_COUNT];
        for (i, item) in sidebar_items.iter_mut().enumerate() {
            let cy = h * (0.14 + 0.18 * i as f32);
            *item = Rect::new(sidebar.x, cy - rail_h * 0.5, sb_w, rail_h);
        }

        let pad_outer = (w * 0.0193).clamp(h * 0.024, h * 0.042);
        let pad_rail = (w * 0.0115).clamp(h * 0.010, h * 0.020);
        let main_x = if right { 0.0 } else { sb_w };
        let main_w = w - sb_w;
        let content_x = main_x + if right { pad_outer } else { pad_rail };
        let content_w = (main_w - pad_outer - pad_rail).max(320.0);

        // Page viewport fills everything above the slim pagination bar
        let top_pad = h * 0.032;
        let bot_h = h * 0.076;
        let bottom_bar = Rect::new(content_x, h - bot_h, content_w, bot_h);
        let page_viewport = Rect::new(content_x, top_pad, content_w, bottom_bar.y - top_pad);

        // Pagination: arrows next to the driver, dots on the far side
        let dot_step = h * 0.050;
        let dots_x = if right {
            bottom_bar.x
        } else {
            bottom_bar.right() - dot_step * PAGE_COUNT as f32
        };
        let mut page_dots = [Rect::default(); PAGE_COUNT];
        for (i, dot) in page_dots.iter_mut().enumerate() {
            *dot = Rect::new(dots_x + i as f32 * dot_step, bottom_bar.y, dot_step, bot_h);
        }
        let arrow_w = h * 0.110;
        let counter_w = h * 0.120;
        let nav_x = if right {
            bottom_bar.right() - arrow_w * 2.0 - counter_w
        } else {
            bottom_bar.x
        };
        let prev_page_btn = Rect::new(nav_x, bottom_bar.y, arrow_w, bot_h);
        let page_counter_rect = Rect::new(prev_page_btn.right(), bottom_bar.y, counter_w, bot_h);
        let next_page_btn = Rect::new(page_counter_rect.right(), bottom_bar.y, arrow_w, bot_h);

        let done_w = (bottom_bar.w * 0.22).max(bot_h * 2.8);
        let done_h = bot_h * 0.80;
        let done_edit_btn = Rect::new(
            bottom_bar.cx() - done_w * 0.5,
            bottom_bar.cy() - done_h * 0.5,
            done_w,
            done_h,
        );

        let gap = h * 0.024;

        // ============================================================
        // PAGE 1 (HOME)
        // ============================================================
        let dock_h = page_viewport.h * 0.180;
        let upper = Rect::new(
            page_viewport.x,
            page_viewport.y,
            page_viewport.w,
            page_viewport.h - dock_h - gap,
        );
        let (near, far) = split_columns(upper, 0.655, gap, right);

        let media_card = near;

        let mh = media_card.h;
        // Header (player, open button), then artwork beside title/time/bar, then full-width controls
        let pad = (mh * 0.065).min(media_card.w * 0.05);
        let open_h = mh * 0.135;
        let open_w = (mh * 0.36).min(media_card.w * 0.32);
        let media_open_btn = Rect::new(
            media_card.right() - pad - open_w,
            media_card.y + mh * 0.115 - open_h * 0.5,
            open_w,
            open_h,
        );
        let body_y = media_card.y + mh * 0.225;
        let body_h = mh * 0.46;
        let art_sz = body_h.min(media_card.w * 0.34);
        let album_art = Rect::new(media_card.x + pad, body_y + (body_h - art_sz) * 0.5, art_sz, art_sz);
        let text_x = album_art.right() + pad;
        let text_w = media_card.right() - pad * 1.3 - text_x;
        let prog_h = (mh * 0.012).max(3.0);
        let media_progress = Rect::new(text_x, body_y + mh * 0.405 - prog_h * 0.5, text_w, prog_h);

        let ctrl_sz = (mh * 0.225).min(media_card.w * 0.20);
        let ctrl_cy = media_card.y + mh * 0.845;
        let control = |fx: f32| {
            Rect::new(media_card.x + media_card.w * fx - ctrl_sz * 0.5, ctrl_cy - ctrl_sz * 0.5, ctrl_sz, ctrl_sz)
        };
        let media_prev_btn = control(0.20);
        let media_play_btn = control(0.50);
        let media_next_btn = control(0.80);

        let info_h = (far.h - gap) * 0.60;
        let info_card = Rect::new(far.x, far.y, far.w, info_h);
        let speed_card = Rect::new(far.x, info_card.bottom() + gap, far.w, far.h - gap - info_h);

        let home_dock_bg = Rect::new(upper.x, upper.bottom() + gap, upper.w, dock_h);
        let (home_slots, home_slot_delete) = compute_dock_slots(home_dock_bg);

        // ============================================================
        // PAGE 2 (MAP) - live map on the far side; everything to read or tap next to the driver
        // ============================================================
        let (near2, map_card) = split_columns(page_viewport, 0.36, gap, right);
        let stack_h = near2.h - gap * 3.0;
        let drive_info_card = Rect::new(near2.x, near2.y, near2.w, stack_h * 0.38);
        let drive_speed_card = Rect::new(near2.x, drive_info_card.bottom() + gap, near2.w, stack_h * 0.25);
        let heading_card = Rect::new(near2.x, drive_speed_card.bottom() + gap, near2.w, stack_h * 0.17);
        let map_y = heading_card.bottom() + gap;
        let map_launch_btn = Rect::new(near2.x, map_y, near2.w, near2.bottom() - map_y);

        // ============================================================
        // MODAL / OVERLAY PANEL
        // ============================================================
        let m_pad_x = main_w * 0.04;
        let m_pad_y = h * 0.05;
        let modal_panel = Rect::new(
            main_x + m_pad_x,
            m_pad_y,
            main_w - m_pad_x * 2.0,
            h - m_pad_y * 2.0,
        );
        let (modal_close_btn, app_reboot_btn, modal_content) = modal_parts(modal_panel, h);

        Self {
            width: w,
            height: h,
            density: d,
            sidebar,
            sidebar_items,
            page_viewport,
            bottom_bar,
            page_dots,
            done_edit_btn,
            prev_page_btn,
            page_counter_rect,
            next_page_btn,
            media_card,
            album_art,
            media_progress,
            media_prev_btn,
            media_play_btn,
            media_next_btn,
            media_open_btn,
            info_card,
            speed_card,
            home_dock_bg,
            home_slots,
            home_slot_delete,
            map_card,
            drive_speed_card,
            drive_info_card,
            heading_card,
            map_launch_btn,
            modal_panel,
            modal_close_btn,
            app_reboot_btn,
            modal_content,
            clock_area: NOWHERE,
            shortcut_card: NOWHERE,
            shortcut_auto: NOWHERE,
            shortcut_map: NOWHERE,
            volume: NO_VOLUME,
            drive_volume: NO_VOLUME,
        }
    }

    /// Picture skin: clock and weather over the picture, one row of cards, and a bar with the
    /// page dots (far side), the dock (centre) and the system buttons (driver's side).
    fn compute_wallpaper(w: f32, h: f32, d: f32, right: bool) -> Self {
        let pad = (w * 0.0155).clamp(h * 0.018, h * 0.034);
        let gap = h * 0.021;
        let bar_h = h * 0.100;
        let bar = Rect::new(0.0, h - bar_h, w, bar_h);
        let page_viewport = Rect::new(0.0, 0.0, w, bar.y - gap);

        // --- Bar ---
        let cell = (h * 0.128).min(w * 0.075); // wider than tall: easy to hit in a slim bar
        let sys_w = cell * 3.0;
        let edge = pad * 0.5;
        let sidebar = Rect::new(if right { w - edge - sys_w } else { edge }, bar.y, sys_w, bar_h);
        let mut sidebar_items = [NOWHERE; SIDEBAR_COUNT];
        // Microphone, app drawer, screen off; screen off stays at the screen edge
        for k in 0..3 {
            let col = if right { k } else { 2 - k };
            sidebar_items[2 + k] = Rect::new(sidebar.x + col as f32 * cell, bar.y, cell, bar_h);
        }
        let dock_pad = h * 0.034;
        let dock_w = cell * DOCK_COLS as f32 + dock_pad * 2.0;
        let home_dock_bg = Rect::new((w - dock_w) * 0.5, bar.y, dock_w, bar_h);
        let mut home_slots = [Rect::default(); DOCK_COLS];
        let mut home_slot_delete = [Rect::default(); DOCK_COLS];
        let badge = h * 0.045;
        for i in 0..DOCK_COLS {
            let slot = Rect::new(home_dock_bg.x + dock_pad + i as f32 * cell, bar.y, cell, bar_h);
            home_slots[i] = slot;
            home_slot_delete[i] = Rect::new(slot.right() - badge, slot.y, badge, badge);
        }
        let dot_w = cell * 0.62;
        let dots_x = if right { edge } else { w - edge - dot_w * PAGE_COUNT as f32 };
        let mut page_dots = [Rect::default(); PAGE_COUNT];
        for (i, dot) in page_dots.iter_mut().enumerate() {
            *dot = Rect::new(dots_x + i as f32 * dot_w, bar.y, dot_w, bar_h);
        }
        // "Done" takes the place of the dots while editing, clear of the live map on page 2
        let done_w = (home_dock_bg.x - pad * 2.0).min(h * 0.31);
        let done_h = bar_h * 0.62;
        let done_x = if right { pad } else { w - pad - done_w };
        let done_edit_btn = Rect::new(done_x, bar.cy() - done_h * 0.5, done_w, done_h);

        // --- Page 1 ---
        let clock_area = Rect::new(pad * 1.6, h * 0.035, w * 0.48, h * 0.20);
        let chip_h = h * 0.105;
        let chip_w = chip_h * 3.1;
        let info_card = Rect::new(w - pad - chip_w, h * 0.035, chip_w, chip_h);

        let card_h = h * 0.41;
        let card_y = page_viewport.bottom() - card_h;
        let row_w = w - pad * 2.0 - gap * 3.0;
        // From the driver outwards: volume, music, speed, shortcuts
        let shares = [0.205, 0.390, 0.170, 0.235];
        let mut cards = [Rect::default(); 4];
        let mut used = 0.0;
        for (card, share) in cards.iter_mut().zip(shares) {
            let cw = row_w * share;
            let x = if right { w - pad - used - cw } else { pad + used };
            *card = Rect::new(x, card_y, cw, card_h);
            used += cw + gap;
        }
        let [volume_card, media_card, speed_card, shortcut_card] = cards;
        let volume = volume_card_buttons(volume_card, card_h * 0.27, card_h * 0.055);

        let mh = card_h;
        let mp = (mh * 0.065).min(media_card.w * 0.05);
        let open_h = mh * 0.155;
        let open_w = (mh * 0.46).min(media_card.w * 0.36);
        let media_open_btn =
            Rect::new(media_card.right() - mp - open_w, media_card.y + mh * 0.115 - open_h * 0.5, open_w, open_h);
        let art = (mh * 0.40).min(media_card.w * 0.32);
        let album_art = Rect::new(media_card.x + mp, media_card.y + mh * 0.235 + (mh * 0.40 - art) * 0.5, art, art);
        let text_x = album_art.right() + mp;
        let media_progress =
            Rect::new(text_x, media_card.y + mh * 0.605, media_card.right() - mp * 1.3 - text_x, (mh * 0.014).max(3.0));
        let ctrl_h = mh * 0.24;
        let ctrl_y = media_card.bottom() - mp - ctrl_h;
        let ctrl_unit = (media_card.w - mp * 2.0 - gap) / 3.6;
        let media_prev_btn = Rect::new(media_card.x + mp, ctrl_y, ctrl_unit, ctrl_h);
        let media_play_btn = Rect::new(media_prev_btn.right() + gap * 0.5, ctrl_y, ctrl_unit * 1.6, ctrl_h);
        let media_next_btn = Rect::new(media_play_btn.right() + gap * 0.5, ctrl_y, ctrl_unit, ctrl_h);

        let sp = card_h * 0.055;
        let row_h = (card_h * 0.79 - sp * 2.0) * 0.5;
        let shortcut_auto = Rect::new(shortcut_card.x + sp, shortcut_card.y + card_h * 0.21, shortcut_card.w - sp * 2.0, row_h);
        let shortcut_map = Rect::new(shortcut_auto.x, shortcut_auto.bottom() + sp, shortcut_auto.w, row_h);

        // --- Page 2 ---
        let area = Rect::new(pad, pad, w - pad * 2.0, page_viewport.bottom() - pad);
        let (near, map_card) = split_columns(area, 0.36, gap, right);
        let stack = near.h - gap * 4.0;
        let mut y = near.y;
        let mut next = |share: f32| {
            let r = Rect::new(near.x, y, near.w, stack * share);
            y = r.bottom() + gap;
            r
        };
        let drive_info_card = next(0.34);
        let drive_speed_card = next(0.21);
        let heading_card = next(0.13);
        let drive_volume_card = next(0.15);
        let map_launch_btn = next(0.17);
        let vp = drive_volume_card.h * 0.12;
        let drive_volume = volume_card_buttons(drive_volume_card, drive_volume_card.h - vp * 2.0, vp);

        // --- Panel over the page; the bar stays reachable below it ---
        let panel_w = (w - pad * 4.0).min(h * 1.9);
        let panel_y = h * 0.03;
        let modal_panel = Rect::new((w - panel_w) * 0.5, panel_y, panel_w, bar.y - panel_y * 2.0);
        let (modal_close_btn, app_reboot_btn, modal_content) = modal_parts(modal_panel, h);

        Self {
            width: w,
            height: h,
            density: d,
            sidebar,
            sidebar_items,
            page_viewport,
            bottom_bar: bar,
            page_dots,
            done_edit_btn,
            prev_page_btn: NOWHERE,
            page_counter_rect: NOWHERE,
            next_page_btn: NOWHERE,
            media_card,
            album_art,
            media_progress,
            media_prev_btn,
            media_play_btn,
            media_next_btn,
            media_open_btn,
            info_card,
            speed_card,
            home_dock_bg,
            home_slots,
            home_slot_delete,
            map_card,
            drive_speed_card,
            drive_info_card,
            heading_card,
            map_launch_btn,
            modal_panel,
            modal_close_btn,
            app_reboot_btn,
            modal_content,
            clock_area,
            shortcut_card,
            shortcut_auto,
            shortcut_map,
            volume,
            drive_volume,
        }
    }
}

/// Minus and plus fill the bottom of a tall card, or the driver-independent right part of a flat one.
fn volume_card_buttons(card: Rect, btn_h: f32, pad: f32) -> VolumeCard {
    let y = card.bottom() - pad - btn_h;
    let tall = card.h > card.w * 0.6;
    let left = if tall { card.x + pad } else { card.x + card.w * 0.42 };
    let btn_w = (card.right() - pad * 2.0 - left) * 0.5;
    VolumeCard {
        card,
        minus: Rect::new(left, y, btn_w, btn_h),
        plus: Rect::new(left + btn_w + pad, y, btn_w, btn_h),
    }
}

/// Close button, reboot pill (app drawer only) and content area inside an overlay panel.
fn modal_parts(panel: Rect, h: f32) -> (Rect, Rect, Rect) {
    let close_sz = h * 0.075;
    let close = Rect::new(panel.right() - close_sz - h * 0.022, panel.y + h * 0.018, close_sz, close_sz);
    let reboot_h = close_sz * 0.78;
    let reboot_w = reboot_h * 2.9;
    let reboot = Rect::new(close.x - reboot_w - h * 0.03, close.cy() - reboot_h * 0.5, reboot_w, reboot_h);
    let hdr_h = close_sz + h * 0.036;
    let content = Rect::new(
        panel.x + h * 0.03,
        panel.y + hdr_h,
        panel.w - h * 0.06,
        (panel.h - hdr_h - h * 0.025).max(100.0),
    );
    (close, reboot, content)
}

/// Equal edge-to-edge dock cells, so divider lines sit on every slot boundary.
fn compute_dock_slots(dock: Rect) -> ([Rect; DOCK_COLS], [Rect; DOCK_COLS]) {
    let mut slots = [Rect::default(); DOCK_COLS];
    let mut del_btns = [Rect::default(); DOCK_COLS];
    let slot_w = dock.w / DOCK_COLS as f32;
    let badge_sz = (dock.h * 0.30).clamp(28.0, 56.0);

    for i in 0..DOCK_COLS {
        let sx = dock.x + i as f32 * slot_w;
        slots[i] = Rect::new(sx, dock.y, slot_w, dock.h);

        let icon_sz = (dock.h * 0.49).min(slot_w * 0.56);
        let icon_right = sx + slot_w * 0.5 + icon_sz * 0.5;
        let icon_top = dock.y + dock.h * 0.135;
        del_btns[i] = Rect::new(
            (icon_right - badge_sz * 0.45).min(sx + slot_w - badge_sz - 4.0),
            (icon_top - badge_sz * 0.25).max(dock.y + 4.0),
            badge_sz,
            badge_sz,
        );
    }
    (slots, del_btns)
}
