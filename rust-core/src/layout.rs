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
/// [0] Screen Off, [1] Recent Apps, [2] App Drawer, [3] Volume +, [4] Volume -
pub const SIDEBAR_COUNT: usize = 5;

/// Inputs besides the screen size that change where things go.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct LayoutOptions {
    /// Steering wheel on the right (Thailand, UK, Japan): rail and controls go right.
    pub driver_right: bool,
}

impl Default for LayoutOptions {
    fn default() -> Self {
        Self {
            driver_right: true,
        }
    }
}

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
        let dock_h = page_viewport.h * 0.215;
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
        let close_sz = h * 0.075;
        let modal_close_btn = Rect::new(
            modal_panel.right() - close_sz - h * 0.022,
            modal_panel.y + h * 0.018,
            close_sz,
            close_sz,
        );
        // Reboot pill in the app drawer header, left of the close button
        let reboot_h = close_sz * 0.78;
        let reboot_w = reboot_h * 2.9;
        let app_reboot_btn = Rect::new(
            modal_close_btn.x - reboot_w - h * 0.03,
            modal_close_btn.cy() - reboot_h * 0.5,
            reboot_w,
            reboot_h,
        );
        let hdr_h = close_sz + h * 0.036;
        let modal_content = Rect::new(
            modal_panel.x + h * 0.03,
            modal_panel.y + hdr_h,
            modal_panel.w - h * 0.06,
            (modal_panel.h - hdr_h - h * 0.025).max(100.0),
        );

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
        }
    }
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
