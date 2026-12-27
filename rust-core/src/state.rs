//! Complete Launcher State Machine, Gesture Routing, Settings Layout, and Action Queue.
//! Runs entirely in native Rust for deterministic low-latency response on Android 7.1+.

use std::collections::VecDeque;

use crate::config::{
    AppSlot, BgMode, LauncherConfig, DOCK_COLS, DOCK_VERSION, INTERNAL_MAP_PKG, INTERNAL_RADIO_PKG,
    INTERNAL_SETTINGS_PKG, INTERNAL_SOUND_PKG, INTERNAL_USB_MUSIC_PKG, MAX_CARD_CLEAR,
};
use crate::dsp_matcher::{
    build_default_main_row, detect_best_dsp_app, detect_best_map_app, InstalledApp, BUILT_IN_BUTTONS,
};
use crate::layout::{Layout, LayoutOptions, Rect, VolumeCard};
use crate::physics::{ListScroller, PagerPhysics, PAGE_COUNT};

pub const SOLID_COLOR_SWATCHES: [u32; 6] = [
    0xFF000000, // Pure Black
    0xFF061224, // Deep Midnight Navy
    0xFF14161A, // Dark Gunmetal
    0xFF1E080E, // Dark Burgundy
    0xFF061B17, // Deep Forest Teal
    0xFF120B24, // Deep Royal Indigo
];

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PickerTarget {
    HomeSlot(usize),
    DspApp,
    MapApp,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Overlay {
    None,
    Settings,
    AppDrawer,
    AppPicker(PickerTarget),
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Action {
    pub kind: i32,
    pub arg: String,
}

pub mod action_kind {
    pub const LAUNCH_PACKAGE: i32 = 1;
    pub const LAUNCH_DSP: i32 = 2;
    pub const LAUNCH_MAP: i32 = 3;
    pub const VOLUME_UP: i32 = 6;
    pub const VOLUME_DOWN: i32 = 7;
    pub const MEDIA_PREV: i32 = 8;
    pub const MEDIA_PLAY_PAUSE: i32 = 9;
    pub const MEDIA_NEXT: i32 = 10;
    pub const OPEN_MEDIA_APP: i32 = 11;
    pub const REFRESH_WEATHER: i32 = 13;
    pub const PICK_GALLERY_IMAGE: i32 = 14;
    pub const OPEN_HOME_SETTINGS: i32 = 15;
    pub const OPEN_NOTIFICATION_ACCESS: i32 = 16;
    pub const REBUILD_BG: i32 = 19;
    pub const OPEN_SYSTEM_SETTINGS: i32 = 20;
    pub const SET_SCREEN_OFF: i32 = 21;
    pub const MEDIA_SEEK: i32 = 22;
    pub const OPEN_WIFI: i32 = 24;
    pub const REBOOT: i32 = 25;
    pub const OPEN_PLAYER: i32 = 26;
    pub const OPEN_ANDROID_AUTO: i32 = 27;
    pub const USE_BUILTIN_WALLPAPER: i32 = 28;
    pub const EDIT_VOLUME_LOCK: i32 = 29;
    pub const EDIT_SLIDESHOW: i32 = 30;
}

#[derive(Debug, Clone)]
pub struct MediaState {
    pub title: String,
    pub artist: String,
    pub package_name: String,
    pub is_playing: bool,
    pub progress: f32,    // 0.0 ..= 1.0
    pub position_ms: i64, // current elapsed position in ms
    pub duration_ms: i64, // total track duration in ms (0 if unknown/live)
}

impl Default for MediaState {
    fn default() -> Self {
        Self {
            title: "ยังไม่มีเพลงเล่น".to_string(),
            artist: "แตะรูปปกเพื่อเปิดแอปเพลง".to_string(),
            package_name: String::new(),
            is_playing: false,
            progress: 0.0,
            position_ms: 0,
            duration_ms: 0,
        }
    }
}

pub mod weather_cond {
    pub const CLEAR_DAY: i32 = 0;
    pub const CLEAR_NIGHT: i32 = 1;
    pub const PARTLY_CLOUDY: i32 = 2;
    pub const OVERCAST: i32 = 3;
    pub const FOG: i32 = 4;
    pub const DRIZZLE: i32 = 5;
    pub const RAIN: i32 = 6;
    pub const THUNDERSTORM: i32 = 7;
    pub const SNOW: i32 = 8;
    pub const HOT: i32 = 9;
    pub const COLD: i32 = 10;
    pub const WINDY: i32 = 11;
}

#[derive(Debug, Clone)]
pub struct WeatherState {
    pub temp_c: i32,
    pub wmo_code: i32,
    pub is_day: bool,
    pub wind_kmh: i32,
    pub has_data: bool,
    pub condition_code: i32, // weather_cond::0..=11
    pub location: String,
}

impl Default for WeatherState {
    fn default() -> Self {
        Self {
            temp_c: 28,
            wmo_code: 0,
            is_day: true,
            wind_kmh: 0,
            has_data: false,
            condition_code: weather_cond::CLEAR_DAY,
            location: "".to_string(),
        }
    }
}

impl WeatherState {
    pub fn classify_condition(
        temp_c: i32,
        feels_like_c: i32,
        wmo_code: i32,
        is_day: bool,
        wind_kmh: i32,
        gust_kmh: i32,
    ) -> i32 {
        match wmo_code {
            // Thunderstorms & Lightning (highest priority)
            95 | 96 | 99 => weather_cond::THUNDERSTORM,
            // Snow, Ice Grains & Snow Showers
            71 | 73 | 75 | 77 | 85 | 86 => weather_cond::SNOW,
            // Rain, Freezing Rain & Rain Showers
            61 | 63 | 65 | 66 | 67 | 80 | 81 | 82 => weather_cond::RAIN,
            // Drizzle & Freezing Drizzle
            51 | 53 | 55 | 56 | 57 => weather_cond::DRIZZLE,
            // Fog & Depositing Rime Fog
            45 | 48 => weather_cond::FOG,
            // Dry sky conditions: check Strong Wind, Hot, Cold, then sky cover
            _ => {
                if wind_kmh >= 28 || gust_kmh >= 42 {
                    weather_cond::WINDY
                } else if temp_c >= 34 || feels_like_c >= 37 {
                    weather_cond::HOT
                } else if temp_c <= 18 || feels_like_c <= 17 {
                    weather_cond::COLD
                } else if wmo_code >= 3 {
                    weather_cond::OVERCAST
                } else if wmo_code == 1 || wmo_code == 2 {
                    weather_cond::PARTLY_CLOUDY
                } else if is_day {
                    weather_cond::CLEAR_DAY
                } else {
                    weather_cond::CLEAR_NIGHT
                }
            }
        }
    }
}

#[derive(Debug, Clone)]
pub struct GpsState {
    pub speed_kmh: f32,
    pub bearing_deg: f32,
    pub has_fix: bool,
    pub coords_str: String,
}

impl Default for GpsState {
    fn default() -> Self {
        Self {
            speed_kmh: 0.0,
            bearing_deg: 0.0,
            has_fix: false,
            coords_str: "รอสัญญาณ GPS".to_string(),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum DragMode {
    None,
    Pending,
    HorizontalPage,
    DockRow,
    VerticalOverlay,
    MediaSeek,
}

#[derive(Debug, Clone)]
pub struct SettingsHitItem {
    pub id: i32,
    pub rect: Rect,
}

pub mod settings_id {
    pub const BG_BLACK: i32 = 100;
    pub const BG_MIDNIGHT: i32 = 101;
    pub const BG_CARBON: i32 = 102;
    pub const BG_CRIMSON: i32 = 103;
    pub const BG_EMERALD: i32 = 104;
    pub const BG_GALLERY: i32 = 106;
    pub const SWATCH_BASE: i32 = 120; // 120..125
    pub const CARD_CLEAR_BASE: i32 = 130; // 130..135, see CARD_CLEAR_LEVELS

    pub const PICK_DSP_APP: i32 = 201;
    pub const PICK_MAP_APP: i32 = 203;
    pub const DRIVER_SIDE: i32 = 204;
    pub const SKIN: i32 = 205;
    pub const WIFI_SETTINGS: i32 = 206;
    pub const VOLUME_LOCK: i32 = 207;
    pub const SLIDESHOW: i32 = 208;

    pub const EDIT_HOME_GRID: i32 = 300;
    pub const REFRESH_WEATHER: i32 = 301;
    pub const TOGGLE_24H: i32 = 302;
    pub const TOGGLE_CELSIUS: i32 = 303;
    pub const SET_DEFAULT_LAUNCHER: i32 = 304;
    pub const MEDIA_ACCESS: i32 = 305;
    pub const SYSTEM_SETTINGS: i32 = 306;
    pub const RESET_GRIDS: i32 = 307;

    pub const TAB_LOOK: i32 = 310;
    pub const TAB_SYSTEM: i32 = 311;
}

/// Choices for how see-through the cards are, in percent.
pub const CARD_CLEAR_LEVELS: [i32; 6] = [0, 15, 30, 45, 60, MAX_CARD_CLEAR];

pub struct LauncherEngine {
    pub config_dir: String,
    pub config: LauncherConfig,
    pub layout: Layout,
    /// Increases whenever `layout` changes, so Java knows to fetch the rects again.
    pub layout_rev: i32,
    pub pager: PagerPhysics,
    /// Dock row: 0 = app shortcuts (default), 1 = main buttons.
    pub dock_pager: PagerPhysics,
    pub overlay_scroll: ListScroller,
    pub overlay: Overlay,
    /// Settings page: 0 = looks, 1 = apps and system.
    pub settings_tab: i32,
    pub edit_mode: bool,
    pub screen_off: bool,
    swallow_wake_gesture: bool,

    pub installed_apps: Vec<InstalledApp>,
    pub media: MediaState,
    pub weather: WeatherState,
    /// -1 = off, 0 = on but not connected, 1..=4 = signal strength
    pub wifi_level: i32,
    pub gps: GpsState,

    pub volume_pct: i32,
    pub volume_osd_timer: f32,
    pub toast_msg: String,
    pub toast_timer: f32,

    // Touch gesture tracking
    drag_mode: DragMode,
    down_x: f32,
    down_y: f32,
    last_x: f32,
    last_y: f32,
    down_time_ms: i64,
    last_time_ms: i64,
    long_press_fired: bool,
    pub pressed_sidebar: i32,

    pub actions: VecDeque<Action>,
}

impl LauncherEngine {
    pub fn new(config_dir: String) -> Self {
        let config = LauncherConfig::load_from_dir(&config_dir);
        let mut engine = Self {
            config_dir,
            config,
            layout: Layout::default(),
            layout_rev: 0,
            pager: PagerPhysics::default(),
            dock_pager: PagerPhysics::default(),
            overlay_scroll: ListScroller::default(),
            overlay: Overlay::None,
            settings_tab: 0,
            edit_mode: false,
            screen_off: false,
            swallow_wake_gesture: false,
            installed_apps: Vec::new(),
            media: MediaState::default(),
            weather: WeatherState::default(),
            wifi_level: -1,
            gps: GpsState::default(),
            volume_pct: 50,
            volume_osd_timer: 0.0,
            toast_msg: String::new(),
            toast_timer: 0.0,
            drag_mode: DragMode::None,
            down_x: 0.0,
            down_y: 0.0,
            last_x: 0.0,
            last_y: 0.0,
            down_time_ms: 0,
            last_time_ms: 0,
            long_press_fired: false,
            pressed_sidebar: -1,
            actions: VecDeque::with_capacity(8),
        };
        // Trigger initial background build (Pure Black #000000 on first launch!)
        engine.push_action(action_kind::REBUILD_BG, String::new());
        engine.ensure_picture();
        engine
    }

    pub fn resize(&mut self, width: f32, height: f32, density: f32) {
        self.layout.width = width;
        self.layout.height = height;
        self.layout.density = density;
        self.relayout();
    }

    /// Recompute every rect for the current screen size, and driver side.
    fn relayout(&mut self) {
        let opts = LayoutOptions {
            driver_right: self.config.driver_right,
            wallpaper: self.config.wallpaper_skin,
        };
        self.layout = Layout::compute(self.layout.width, self.layout.height, self.layout.density, opts);
        self.layout_rev = self.layout_rev.wrapping_add(1);
        self.update_overlay_max_scroll();
    }

    pub fn set_installed_apps(&mut self, apps: Vec<InstalledApp>) {
        self.installed_apps = apps;

        // Auto-detect DSP/EQ app if not configured yet
        if self.config.dsp_package.is_empty() {
            if let Some(dsp) = detect_best_dsp_app(&self.installed_apps) {
                self.config.dsp_package = dsp.package_name.clone();
                self.config.dsp_label = dsp.label.clone();
            }
        }
        // Auto-detect Map/Navigation app if not configured yet
        if self.config.map_package.is_empty() {
            if let Some(map) = detect_best_map_app(&self.installed_apps) {
                self.config.map_package = map.package_name.clone();
                self.config.map_label = map.label.clone();
            }
        }

        // First launch, or a config saved with the old 7-slot dock: install the default dock
        if !self.config.initialized || self.config.dock_version < DOCK_VERSION {
            self.config.home_slots = Default::default();
            self.config.set_main_row(build_default_main_row(&self.installed_apps));
            self.config.dock_version = DOCK_VERSION;
            self.config.initialized = true;
            self.save_config();
        }
        self.update_overlay_max_scroll();
    }

    pub fn save_config(&self) {
        let _ = self.config.save_to_dir(&self.config_dir);
    }

    pub fn push_action(&mut self, kind: i32, arg: String) {
        self.actions.push_back(Action { kind, arg });
    }

    pub fn pop_action(&mut self) -> Option<Action> {
        self.actions.pop_front()
    }

    pub fn show_toast(&mut self, msg: impl Into<String>) {
        self.toast_msg = msg.into();
        self.toast_timer = 2.6;
    }

    pub fn set_custom_bg_image(&mut self, path: String) {
        if !path.is_empty() {
            self.config.bg_image_path = path;
            self.set_background(BgMode::CustomImage, "เปลี่ยนภาพพื้นหลังแล้ว");
        }
    }

    /// The picture skin always has a picture: asks Java for the built-in one until the user picks another.
    fn ensure_picture(&mut self) {
        let c = &self.config;
        if c.wallpaper_skin && c.bg_mode == BgMode::CustomImage && c.bg_image_path.is_empty() {
            self.push_action(action_kind::USE_BUILTIN_WALLPAPER, String::new());
        }
    }

    pub fn set_screen_off(&mut self, off: bool) {
        if self.screen_off != off {
            self.screen_off = off;
            self.pressed_sidebar = -1;
            self.drag_mode = DragMode::None;
            self.push_action(
                action_kind::SET_SCREEN_OFF,
                if off { "1".to_string() } else { "0".to_string() },
            );
        }
    }

    pub fn on_home_pressed(&mut self) {
        if self.screen_off {
            self.set_screen_off(false);
        }
        self.overlay = Overlay::None;
        self.edit_mode = false;
        self.pager.snap_to(0);
        self.dock_pager.snap_to(0);
    }

    pub fn on_back_pressed(&mut self) -> bool {
        if self.screen_off {
            self.set_screen_off(false);
            return true;
        }
        if self.overlay != Overlay::None {
            self.overlay = Overlay::None;
            return true;
        }
        if self.edit_mode {
            self.edit_mode = false;
            return true;
        }
        if self.pager.target_page != 0 {
            self.pager.snap_to(0);
            return true;
        }
        // Launcher consumes back on home page (standard Android launcher behavior)
        true
    }

    /// Advance animation & timers by `dt` seconds. Returns `true` if another frame should be rendered.
    /// Returns `false` when completely idle (0% CPU!).
    pub fn tick(&mut self, dt: f32, now_ms: i64) -> bool {
        if self.screen_off {
            return false;
        }
        let mut active = false;

        if self.pager.tick(dt) {
            active = true;
        }
        if self.dock_pager.tick(dt) {
            active = true;
        }
        if self.overlay_scroll.tick(dt) {
            active = true;
        }

        if self.toast_timer > 0.0 {
            self.toast_timer = (self.toast_timer - dt).max(0.0);
            active = true;
        }
        if self.volume_osd_timer > 0.0 {
            self.volume_osd_timer = (self.volume_osd_timer - dt).max(0.0);
            active = true;
        }

        // Check long-press while finger is still down & stationary
        if self.drag_mode == DragMode::Pending && !self.long_press_fired {
            if now_ms - self.down_time_ms >= 520 {
                self.long_press_fired = true;
                self.handle_long_press(self.down_x, self.down_y);
                active = true;
            } else {
                // Keep ticking softly while touch is held pending long-press
                active = true;
            }
        }

        active
    }

    pub fn is_media_seeking(&self) -> bool {
        self.drag_mode == DragMode::MediaSeek
    }

    pub fn can_seek_media(&self) -> bool {
        // Idle and live media have no duration. Music from a phone has no package, also when paused.
        self.media.duration_ms > 0
    }

    pub fn cancel_media_seek(&mut self) {
        if self.drag_mode == DragMode::MediaSeek {
            self.drag_mode = DragMode::None;
        }
        self.media.progress = 0.0;
        self.media.position_ms = 0;
    }

    fn media_seek_hit_rect(&self) -> Rect {
        let bar = self.layout.media_progress;
        let pad_x = (14.0 * self.layout.density).max(14.0);
        let half_h = (self.layout.media_card.h * 0.068).max(22.0);
        let top = (bar.cy() - half_h).max(self.layout.media_card.y);
        let max_bot = (self.layout.media_play_btn.y - 4.0).max(bar.bottom() + 8.0);
        let bot = (bar.cy() + half_h).min(max_bot);
        Rect::new(bar.x - pad_x, top, bar.w + pad_x * 2.0, (bot - top).max(20.0))
    }

    fn update_media_seek_from_x(&mut self, x: f32) {
        let bar = self.layout.media_progress;
        let ratio = ((x - bar.x) / bar.w.max(1.0)).clamp(0.0, 1.0);
        self.media.progress = ratio;
        if self.media.duration_ms > 0 {
            self.media.position_ms = (ratio * self.media.duration_ms as f32).round() as i64;
        }
    }

    /// Touch event entry point: action 0=DOWN, 1=MOVE, 2=UP, 3=CANCEL.
    pub fn on_touch(&mut self, action: i32, x: f32, y: f32, now_ms: i64) {
        // Any touch while Display Blackout is active wakes the screen cleanly
        // and swallows the entire gesture so underlying buttons are never triggered accidentally.
        if self.screen_off {
            if action == 0 {
                self.swallow_wake_gesture = true;
                self.set_screen_off(false);
            }
            return;
        }
        if self.swallow_wake_gesture {
            if action == 2 || action == 3 {
                self.swallow_wake_gesture = false;
            }
            return;
        }

        let slop = (12.0 * self.layout.density).max(12.0);
        match action {
            0 => {
                // DOWN
                self.down_x = x;
                self.down_y = y;
                self.last_x = x;
                self.last_y = y;
                self.down_time_ms = now_ms;
                self.last_time_ms = now_ms;
                self.long_press_fired = false;
                self.drag_mode = DragMode::Pending;
                self.pressed_sidebar = self.hit_sidebar(x, y);

                // Immediate Media Progress Bar scrub/tap capture on Page 1 (only when active seekable media exists)
                if self.overlay == Overlay::None
                    && self.pager.is_settled()
                    && self.pager.target_page == 0
                    && self.can_seek_media()
                    && self.media_seek_hit_rect().contains(x, y)
                {
                    self.drag_mode = DragMode::MediaSeek;
                    self.pressed_sidebar = -1;
                    self.update_media_seek_from_x(x);
                    return;
                }
            }
            1 => {
                // MOVE
                let dt = ((now_ms - self.last_time_ms).max(1) as f32) / 1000.0;
                let dx = x - self.last_x;
                let dy = y - self.last_y;
                let total_dx = x - self.down_x;
                let total_dy = y - self.down_y;

                match self.drag_mode {
                    DragMode::Pending => {
                        if self.overlay != Overlay::None {
                            if total_dy.abs() > slop && self.layout.modal_content.contains(self.down_x, self.down_y) {
                                self.drag_mode = DragMode::VerticalOverlay;
                                self.pressed_sidebar = -1;
                                self.overlay_scroll.drag(dy, dt);
                            } else if self.overlay == Overlay::Settings
                                && total_dx.abs() > slop * 2.0
                                && self.layout.modal_content.contains(self.down_x, self.down_y)
                            {
                                // One page per swipe
                                self.drag_mode = DragMode::None;
                                self.show_settings_tab(if total_dx < 0.0 { 1 } else { 0 });
                            }
                        } else if !self.layout.sidebar.contains(self.down_x, self.down_y) {
                            if total_dx.abs() > slop && total_dx.abs() > total_dy.abs() * 1.15 {
                                self.pressed_sidebar = -1;
                                // Sideways on the dock turns the dock; anywhere else it turns the page
                                if self.down_on_dock() {
                                    self.drag_mode = DragMode::DockRow;
                                    self.dock_pager.drag_delta(-dx / self.layout.home_dock_bg.w.max(1.0), dt);
                                } else {
                                    self.drag_mode = DragMode::HorizontalPage;
                                    let page_w = self.layout.page_viewport.w.max(1.0);
                                    self.pager.drag_delta(-dx / page_w, dt);
                                }
                            }
                        }
                    }
                    DragMode::HorizontalPage => {
                        let page_w = self.layout.page_viewport.w.max(1.0);
                        self.pager.drag_delta(-dx / page_w, dt);
                    }
                    DragMode::DockRow => {
                        self.dock_pager.drag_delta(-dx / self.layout.home_dock_bg.w.max(1.0), dt);
                    }
                    DragMode::VerticalOverlay => {
                        self.overlay_scroll.drag(dy, dt);
                    }
                    DragMode::MediaSeek => {
                        self.update_media_seek_from_x(x);
                    }
                    DragMode::None => {}
                }

                self.last_x = x;
                self.last_y = y;
                self.last_time_ms = now_ms;
            }
            2 => {
                // UP
                self.pressed_sidebar = -1;
                match self.drag_mode {
                    DragMode::Pending => {
                        // Sliding up or down off a dock button is not a press
                        let slid = self.overlay == Overlay::None
                            && self.down_on_dock()
                            && (y - self.down_y).abs() > slop * 2.0;
                        if !self.long_press_fired && !slid {
                            self.handle_tap(x, y);
                        }
                    }
                    DragMode::HorizontalPage => {
                        self.pager.release_drag();
                    }
                    DragMode::DockRow => {
                        self.dock_pager.release_drag();
                    }
                    DragMode::VerticalOverlay => {
                        self.overlay_scroll.release();
                    }
                    DragMode::MediaSeek => {
                        if self.can_seek_media() {
                            self.update_media_seek_from_x(x);
                            let target_ms = self.media.position_ms.clamp(0, self.media.duration_ms);
                            self.push_action(action_kind::MEDIA_SEEK, target_ms.to_string());
                        }
                    }
                    DragMode::None => {}
                }
                self.drag_mode = DragMode::None;
            }
            _ => {
                // CANCEL
                self.pressed_sidebar = -1;
                if self.drag_mode == DragMode::HorizontalPage {
                    self.pager.release_drag();
                } else if self.drag_mode == DragMode::DockRow {
                    self.dock_pager.release_drag();
                } else if self.drag_mode == DragMode::VerticalOverlay {
                    self.overlay_scroll.release();
                }
                self.drag_mode = DragMode::None;
            }
        }
    }

    /// The picture skin keeps the dock in its bar on both pages.
    fn dock_is_showing(&self) -> bool {
        self.config.wallpaper_skin || self.pager.target_page == 0
    }

    fn down_on_dock(&self) -> bool {
        self.dock_is_showing() && self.layout.home_dock_bg.contains(self.down_x, self.down_y)
    }

    fn hit_sidebar(&self, x: f32, y: f32) -> i32 {
        if !self.layout.sidebar.contains(x, y) {
            return -1;
        }
        for i in 0..self.layout.sidebar_items.len() {
            if self.layout.sidebar_items[i].contains(x, y) {
                return i as i32;
            }
        }
        -1
    }

    fn handle_long_press(&mut self, x: f32, y: f32) {
        // Long press inside App Drawer pins app to the Home dock
        if self.overlay == Overlay::AppDrawer {
            if let Some(app_idx) = self.hit_app_grid_item(x, y) {
                if let Some(app) = self.installed_apps.get(app_idx).cloned() {
                    let slot = AppSlot::new(app.package_name, app.label.clone());
                    let res = self.config.add_to_first_empty_home_slot(slot);
                    match res {
                        Ok(idx) => {
                            self.save_config();
                            self.show_toast(format!("ปักหมุด {} ที่ปุ่ม {}", app.label, idx % DOCK_COLS + 1));
                        }
                        Err(msg) => {
                            self.show_toast(msg);
                        }
                    }
                }
            }
            return;
        }

        if self.overlay != Overlay::None {
            return;
        }

        // Long press on the dock edits it
        if !self.dock_is_showing() {
            return;
        }
        if self.layout.home_dock_bg.contains(x, y) {
            self.edit_mode = !self.edit_mode;
            self.show_toast(if self.edit_mode {
                "แก้ไขแถบปุ่ม: แตะ X เพื่อลบ แตะปุ่มเพื่อเปลี่ยนแอป"
            } else {
                "แก้ไขเสร็จแล้ว"
            });
        }
    }

    fn handle_tap(&mut self, x: f32, y: f32) {
        // 1. Always allow rail taps even when an overlay is open!
        let sb = self.hit_sidebar(x, y);
        if sb >= 0 {
            self.handle_sidebar_tap(sb as usize);
            return;
        }

        // 2. If an overlay is open, route tap exclusively to the overlay
        if self.overlay != Overlay::None {
            self.handle_overlay_tap(x, y);
            return;
        }

        // 3. Bottom Navigation Bar controls
        if self.edit_mode && self.layout.done_edit_btn.contains(x, y) {
            self.edit_mode = false;
            self.show_toast("บันทึกแถบปุ่มแล้ว");
            return;
        }
        for i in 0..PAGE_COUNT {
            if self.layout.page_dots[i].contains(x, y) {
                self.pager.snap_to(i);
                return;
            }
        }
        if self.layout.prev_page_btn.contains(x, y) {
            if self.pager.target_page > 0 {
                self.pager.snap_to(self.pager.target_page - 1);
            }
            return;
        }
        if self.layout.next_page_btn.contains(x, y) {
            if self.pager.target_page + 1 < PAGE_COUNT {
                self.pager.snap_to(self.pager.target_page + 1);
            }
            return;
        }

        // 4. Dock, then the active page's content
        if self.dock_is_showing() && self.handle_dock_tap(x, y) {
            return;
        }
        match self.pager.target_page {
            0 => self.handle_page1_tap(x, y),
            1 => self.handle_page2_tap(x, y),
            _ => {}
        }
    }

    fn handle_sidebar_tap(&mut self, index: usize) {
        match index {
            0 => {
                // Volume +
                self.push_action(action_kind::VOLUME_UP, String::new());
            }
            1 => {
                // Volume -
                self.push_action(action_kind::VOLUME_DOWN, String::new());
            }
            2 => {
                // App Drawer (Pioneer asymmetric grid icon)
                if self.overlay == Overlay::AppDrawer {
                    self.overlay = Overlay::None;
                } else {
                    self.open_overlay(Overlay::AppDrawer);
                }
            }
            3 => {
                // Screen Off / Display Blackout button (tap anywhere to wake)
                self.overlay = Overlay::None;
                self.edit_mode = false;
                self.set_screen_off(true);
            }
            _ => {}
        }
    }

    fn launch_dock_slot(&mut self, pkg: &str, label: &str, target: PickerTarget) {
        match pkg {
            INTERNAL_SETTINGS_PKG => {
                self.settings_tab = 0;
                self.open_overlay(Overlay::Settings);
            }
            INTERNAL_MAP_PKG => {
                self.push_action(action_kind::LAUNCH_MAP, self.config.map_package.clone());
            }
            INTERNAL_SOUND_PKG => {
                self.push_action(action_kind::LAUNCH_DSP, self.config.dsp_package.clone());
            }
            INTERNAL_RADIO_PKG | INTERNAL_USB_MUSIC_PKG => {
                self.open_overlay(Overlay::AppPicker(target));
                self.show_toast(format!("เลือกแอปสำหรับปุ่ม {}", label));
            }
            _ => {
                self.push_action(action_kind::LAUNCH_PACKAGE, pkg.to_string());
            }
        }
    }

    fn handle_page1_tap(&mut self, x: f32, y: f32) {
        // Media controls
        if self.layout.media_prev_btn.contains(x, y) {
            self.push_action(action_kind::MEDIA_PREV, String::new());
            return;
        }
        if self.layout.media_play_btn.contains(x, y) {
            self.push_action(action_kind::MEDIA_PLAY_PAUSE, String::new());
            return;
        }
        if self.layout.media_next_btn.contains(x, y) {
            self.push_action(action_kind::MEDIA_NEXT, String::new());
            return;
        }
        // The whole header corner opens the player, so the small button is easy to hit
        let (card, open) = (self.layout.media_card, self.layout.media_open_btn);
        let on_open = card.contains(x, y) && x >= open.x - open.h * 0.3 && y <= open.bottom() + open.h * 0.2;
        if on_open {
            // Java opens Android Auto instead while a phone is connected
            self.push_action(action_kind::OPEN_PLAYER, self.media.package_name.clone());
            return;
        }
        if self.layout.album_art.contains(x, y) {
            self.push_action(action_kind::OPEN_MEDIA_APP, self.media.package_name.clone());
            return;
        }

        if self.layout.info_card.contains(x, y) {
            self.refresh_weather();
        } else if self.layout.shortcut_auto.contains(x, y) {
            self.push_action(action_kind::OPEN_ANDROID_AUTO, String::new());
        } else if self.layout.shortcut_map.contains(x, y) {
            self.push_action(action_kind::LAUNCH_MAP, self.config.map_package.clone());
        } else {
            self.handle_volume_tap(self.layout.volume, x, y);
        }
    }

    fn handle_volume_tap(&mut self, volume: VolumeCard, x: f32, y: f32) {
        if volume.plus.contains(x, y) {
            self.push_action(action_kind::VOLUME_UP, String::new());
        } else if volume.minus.contains(x, y) {
            self.push_action(action_kind::VOLUME_DOWN, String::new());
        }
    }

    /// The same rects serve whichever dock row is showing. Returns true when the tap was used.
    fn handle_dock_tap(&mut self, x: f32, y: f32) -> bool {
        for col in 0..DOCK_COLS {
            let i = self.dock_pager.target_page * DOCK_COLS + col;
            if self.edit_mode
                && self.config.home_slots[i].is_some()
                && self.layout.home_slot_delete[col].contains(x, y)
            {
                self.config.home_slots[i] = None;
                self.save_config();
                self.show_toast(format!("ลบปุ่ม {} แล้ว", col + 1));
                return true;
            }
            if self.layout.home_slots[col].contains(x, y) {
                if self.edit_mode {
                    self.open_overlay(Overlay::AppPicker(PickerTarget::HomeSlot(i)));
                    return true;
                }
                match self.config.home_slots[i].clone() {
                    Some(slot) => {
                        self.launch_dock_slot(
                            &slot.package_name,
                            &slot.label,
                            PickerTarget::HomeSlot(i),
                        );
                    }
                    None => {
                        // Empty slot -> let user add an app into this exact grid slot!
                        self.open_overlay(Overlay::AppPicker(PickerTarget::HomeSlot(i)));
                    }
                }
                return true;
            }
        }
        false
    }

    fn handle_page2_tap(&mut self, x: f32, y: f32) {
        if self.layout.map_launch_btn.contains(x, y) {
            self.push_action(action_kind::LAUNCH_MAP, self.config.map_package.clone());
        } else if self.layout.drive_info_card.contains(x, y) {
            self.refresh_weather();
        } else {
            self.handle_volume_tap(self.layout.drive_volume, x, y);
        }
    }

    fn refresh_weather(&mut self) {
        self.show_toast("กำลังอัปเดตอากาศ");
        self.push_action(action_kind::REFRESH_WEATHER, String::new());
    }

    pub fn open_overlay(&mut self, ov: Overlay) {
        self.overlay = ov;
        self.overlay_scroll.reset();
        self.update_overlay_max_scroll();
    }

    pub fn app_grid_cell_height(&self) -> f32 {
        // Fit ~3.15 comfortable automotive rows vertically on ANY resolution (600p to 2K/Ultrawide)
        // so icons stay consistent (~12% of screen height) and row 4 peeks cleanly to hint scrolling.
        (self.layout.modal_content.h / 3.15).max(88.0)
    }

    pub fn app_grid_cols(&self) -> usize {
        // Keep every tile balanced near-square (width/height ~1.12..1.32) across 16:9, 16:10, and 21:9 screens
        let cell_h = self.app_grid_cell_height();
        let ideal_cell_w = cell_h * 1.18;
        ((self.layout.modal_content.w / ideal_cell_w).round() as usize).clamp(4, 7)
    }

    /// Total picker entries = installed apps + (for a dock button: Clear Slot + the built-in buttons)
    pub fn picker_extra_count(&self) -> usize {
        match self.overlay {
            Overlay::AppPicker(PickerTarget::HomeSlot(_)) => 1 + BUILT_IN_BUTTONS, // [0]=Clear Slot, then the built-ins
            _ => 0,
        }
    }

    pub fn update_overlay_max_scroll(&mut self) {
        let content_h = match self.overlay {
            Overlay::None => 0.0,
            Overlay::Settings => self.compute_settings_layout().1,
            Overlay::AppDrawer => {
                let cols = self.app_grid_cols();
                let cell_h = self.app_grid_cell_height();
                let rows = (self.installed_apps.len() + cols - 1) / cols.max(1);
                rows as f32 * cell_h + cell_h * 0.14
            }
            Overlay::AppPicker(_) => {
                let total = self.installed_apps.len() + self.picker_extra_count();
                let cols = self.app_grid_cols();
                let cell_h = self.app_grid_cell_height();
                let rows = (total + cols - 1) / cols.max(1);
                rows as f32 * cell_h + cell_h * 0.14
            }
        };
        self.overlay_scroll.max_scroll = (content_h - self.layout.modal_content.h).max(0.0);
        self.overlay_scroll.scroll_y = self
            .overlay_scroll
            .scroll_y
            .clamp(0.0, self.overlay_scroll.max_scroll);
    }

    /// Touch rectangles for the controls of the settings page being shown, in unscrolled
    /// modal_content coordinates and proportional to it. Returns (items, total_content_height).
    pub fn compute_settings_layout(&self) -> (Vec<SettingsHitItem>, f32) {
        fn add_row(items: &mut Vec<SettingsHitItem>, c: Rect, gap: f32, y: f32, h: f32, ids: &[i32]) {
            let n = ids.len() as f32;
            let w = (c.w - gap * (n - 1.0)) / n;
            for (col, &id) in ids.iter().enumerate() {
                items.push(SettingsHitItem { id, rect: Rect::new(c.x + col as f32 * (w + gap), y, w, h) });
            }
        }
        use settings_id as s;
        let c = self.layout.modal_content;
        let h = c.h.max(320.0);
        let gap_x = (c.w * 0.011).max(8.0);
        let gap_y = (h * 0.020).max(6.0);
        let header_h = (h * 0.060).max(20.0);
        let section_gap = (h * 0.032).max(10.0) + header_h;

        let mut items = Vec::with_capacity(24);
        let tab_h = h * 0.105;
        add_row(&mut items, c, gap_x, c.y, tab_h, &[s::TAB_LOOK, s::TAB_SYSTEM]);
        let mut y = c.y + tab_h + gap_y + header_h;

        if self.settings_tab == 0 {
            let row_h = h * 0.105;
            add_row(&mut items, c, gap_x, y, row_h, &[s::SKIN, s::DRIVER_SIDE]);
            y += row_h + section_gap;
            let tile_h = h * 0.19;
            let backgrounds =
                [s::BG_BLACK, s::BG_MIDNIGHT, s::BG_CARBON, s::BG_CRIMSON, s::BG_EMERALD, s::BG_GALLERY];
            add_row(&mut items, c, gap_x, y, tile_h, &backgrounds);
            y += tile_h + section_gap;
            let swatches: [i32; 6] = std::array::from_fn(|i| s::SWATCH_BASE + i as i32);
            add_row(&mut items, c, gap_x, y, row_h, &swatches);
            y += row_h + gap_y;
            if self.config.wallpaper_skin {
                y += section_gap - gap_y;
                // The glass skin's cards are always see-through
                let levels: [i32; CARD_CLEAR_LEVELS.len()] = std::array::from_fn(|i| s::CARD_CLEAR_BASE + i as i32);
                add_row(&mut items, c, gap_x, y, row_h, &levels);
                y += row_h + gap_y;
            }
        } else {
            let row_h = h * 0.140;
            let rows: [(&[i32], f32); 4] = [
                (&[s::PICK_MAP_APP, s::PICK_DSP_APP], gap_y),
                (&[s::VOLUME_LOCK, s::WIFI_SETTINGS, s::SLIDESHOW], section_gap),
                (&[s::EDIT_HOME_GRID, s::RESET_GRIDS, s::TOGGLE_24H, s::TOGGLE_CELSIUS], section_gap),
                (&[s::REFRESH_WEATHER, s::SET_DEFAULT_LAUNCHER, s::MEDIA_ACCESS, s::SYSTEM_SETTINGS], gap_y),
            ];
            for (ids, below) in rows {
                add_row(&mut items, c, gap_x, y, row_h, ids);
                y += row_h + below;
            }
        }
        (items, y - c.y)
    }

    fn show_settings_tab(&mut self, tab: i32) {
        self.settings_tab = tab;
        self.overlay_scroll.reset();
        self.update_overlay_max_scroll();
    }

    fn hit_app_grid_item(&self, x: f32, y: f32) -> Option<usize> {
        let c = self.layout.modal_content;
        if !c.contains(x, y) {
            return None;
        }
        let cols = self.app_grid_cols();
        let cell_w = c.w / cols as f32;
        let cell_h = self.app_grid_cell_height();
        let rel_x = x - c.x;
        let rel_y = (y - c.y) + self.overlay_scroll.scroll_y;
        if rel_x < 0.0 || rel_y < 0.0 {
            return None;
        }
        let col = (rel_x / cell_w) as usize;
        let row = (rel_y / cell_h) as usize;
        if col >= cols {
            return None;
        }
        let idx = row * cols + col;
        let total = self.installed_apps.len() + self.picker_extra_count();
        if idx < total {
            Some(idx)
        } else {
            None
        }
    }

    fn handle_overlay_tap(&mut self, x: f32, y: f32) {
        // Close button or tap outside modal closes overlay
        if self.layout.modal_close_btn.contains(x, y) || !self.layout.modal_panel.contains(x, y) {
            self.overlay = Overlay::None;
            return;
        }

        match self.overlay {
            Overlay::Settings => {
                let sy = y + self.overlay_scroll.scroll_y;
                let (items, _) = self.compute_settings_layout();
                for item in items {
                    if item.rect.contains(x, sy) {
                        self.handle_settings_item(item.id);
                        return;
                    }
                }
            }
            Overlay::AppDrawer => {
                if self.layout.app_reboot_btn.contains(x, y) {
                    // Java asks for confirmation, and ignores this where it cannot reboot
                    self.push_action(action_kind::REBOOT, String::new());
                    return;
                }
                if let Some(idx) = self.hit_app_grid_item(x, y) {
                    if let Some(app) = self.installed_apps.get(idx).cloned() {
                        self.overlay = Overlay::None;
                        self.push_action(action_kind::LAUNCH_PACKAGE, app.package_name);
                    }
                }
            }
            Overlay::AppPicker(target) => {
                if let Some(idx) = self.hit_app_grid_item(x, y) {
                    self.handle_picker_selection(target, idx);
                }
            }
            Overlay::None => {}
        }
    }

    fn handle_picker_selection(&mut self, target: PickerTarget, grid_idx: usize) {
        let extra = self.picker_extra_count();
        match target {
            PickerTarget::HomeSlot(slot_idx) => {
                if grid_idx == 0 {
                    let _ = self.config.set_home_slot(slot_idx, None);
                    self.save_config();
                    self.show_toast(format!("ล้างปุ่ม {} แล้ว", slot_idx % DOCK_COLS + 1));
                } else if grid_idx < extra {
                    // A deleted built-in button comes back bound the same way as on first start
                    if let Some(button) = build_default_main_row(&self.installed_apps)[grid_idx - 1].clone() {
                        let label = button.label.clone();
                        let _ = self.config.set_home_slot(slot_idx, Some(button));
                        self.save_config();
                        self.show_toast(format!("ใส่{}ที่ปุ่ม {} แล้ว", label, slot_idx % DOCK_COLS + 1));
                    }
                } else if let Some(app) = self.installed_apps.get(grid_idx - extra).cloned() {
                    let _ = self.config.set_home_slot(
                        slot_idx,
                        Some(AppSlot::new(app.package_name, app.label.clone())),
                    );
                    self.save_config();
                    self.show_toast(format!("ใส่ {} ที่ปุ่ม {} แล้ว", app.label, slot_idx % DOCK_COLS + 1));
                }
                self.overlay = Overlay::None;
            }
            PickerTarget::DspApp => {
                if let Some(app) = self.installed_apps.get(grid_idx).cloned() {
                    self.config.dsp_package = app.package_name;
                    self.config.dsp_label = app.label.clone();
                    self.save_config();
                    self.show_toast(format!("ปุ่มเสียงของจอจะเปิด {}", app.label));
                }
                self.overlay = Overlay::None;
            }
            PickerTarget::MapApp => {
                if let Some(app) = self.installed_apps.get(grid_idx).cloned() {
                    self.config.map_package = app.package_name;
                    self.config.map_label = app.label.clone();
                    self.save_config();
                    self.show_toast(format!("ปุ่มแผนที่จะเปิด {}", app.label));
                }
                self.overlay = Overlay::None;
            }
        }
    }

    fn set_background(&mut self, mode: BgMode, toast: &str) {
        self.config.bg_mode = mode;
        self.save_config();
        self.push_action(action_kind::REBUILD_BG, String::new());
        self.show_toast(toast);
    }

    fn handle_settings_item(&mut self, id: i32) {
        match id {
            settings_id::BG_BLACK => self.set_background(BgMode::PureBlack, "พื้นหลัง: ดำสนิท"),
            settings_id::BG_MIDNIGHT => self.set_background(BgMode::MidnightBlue, "พื้นหลัง: น้ำเงินเข้ม"),
            settings_id::BG_CARBON => self.set_background(BgMode::CarbonFiber, "พื้นหลัง: คาร์บอน"),
            settings_id::BG_CRIMSON => self.set_background(BgMode::CrimsonSport, "พื้นหลัง: แดงสปอร์ต"),
            settings_id::BG_EMERALD => self.set_background(BgMode::EmeraldNight, "พื้นหลัง: เขียวมรกต"),
            settings_id::BG_GALLERY => {
                self.push_action(action_kind::PICK_GALLERY_IMAGE, String::new());
            }
            id if (settings_id::SWATCH_BASE..settings_id::SWATCH_BASE + 6).contains(&id) => {
                let idx = (id - settings_id::SWATCH_BASE) as usize;
                let color = SOLID_COLOR_SWATCHES[idx];
                if self.config.wallpaper_skin {
                    // The picture stays; the swatch colours what lies on top of it
                    self.config.card_color = color;
                    self.save_config();
                    self.show_toast("เปลี่ยนสีการ์ดและแถบแล้ว");
                    return;
                }
                self.config.bg_solid_color = color;
                let mode = if color == 0xFF000000 { BgMode::PureBlack } else { BgMode::SolidColor };
                self.set_background(mode, "เปลี่ยนสีพื้นหลังแล้ว");
            }
            settings_id::TAB_LOOK => self.show_settings_tab(0),
            settings_id::TAB_SYSTEM => self.show_settings_tab(1),
            id if (settings_id::CARD_CLEAR_BASE..settings_id::CARD_CLEAR_BASE + CARD_CLEAR_LEVELS.len() as i32).contains(&id) => {
                self.config.card_clear = CARD_CLEAR_LEVELS[(id - settings_id::CARD_CLEAR_BASE) as usize];
                self.save_config();
            }
            settings_id::DRIVER_SIDE => {
                self.config.driver_right = !self.config.driver_right;
                self.save_config();
                self.relayout();
                self.show_toast(if self.config.driver_right {
                    "ย้ายปุ่มไปฝั่งขวาแล้ว"
                } else {
                    "ย้ายปุ่มไปฝั่งซ้ายแล้ว"
                });
            }
            settings_id::SKIN => {
                self.config.toggle_skin();
                self.save_config();
                self.relayout();
                self.push_action(action_kind::REBUILD_BG, String::new());
                self.ensure_picture();
                self.update_overlay_max_scroll(); // the skins do not have the same rows
                self.show_toast(if self.config.wallpaper_skin {
                    "ใช้หน้าตาแบบรูปพื้นหลังแล้ว"
                } else {
                    "กลับไปใช้หน้าตาแบบกระจกแล้ว"
                });
            }
            settings_id::VOLUME_LOCK => {
                // The level lives on the Java side; it shows its own toast
                self.push_action(action_kind::EDIT_VOLUME_LOCK, String::new());
            }
            settings_id::SLIDESHOW => self.push_action(action_kind::EDIT_SLIDESHOW, String::new()),
            settings_id::WIFI_SETTINGS => {
                self.overlay = Overlay::None;
                self.push_action(action_kind::OPEN_WIFI, String::new());
            }
            settings_id::PICK_DSP_APP => {
                self.open_overlay(Overlay::AppPicker(PickerTarget::DspApp));
            }
            settings_id::PICK_MAP_APP => {
                self.open_overlay(Overlay::AppPicker(PickerTarget::MapApp));
            }
            settings_id::EDIT_HOME_GRID => {
                self.overlay = Overlay::None;
                self.pager.snap_to(0);
                self.edit_mode = true;
                self.show_toast("แก้ไขแถบปุ่ม: แตะ X เพื่อลบ แตะปุ่มเพื่อเปลี่ยนแอป");
            }
            settings_id::REFRESH_WEATHER => {
                self.overlay = Overlay::None;
                self.refresh_weather();
            }
            settings_id::TOGGLE_24H => {
                self.config.use_24h = !self.config.use_24h;
                self.save_config();
            }
            settings_id::TOGGLE_CELSIUS => {
                self.config.use_celsius = !self.config.use_celsius;
                self.save_config();
            }
            settings_id::SET_DEFAULT_LAUNCHER => {
                self.overlay = Overlay::None;
                self.push_action(action_kind::OPEN_HOME_SETTINGS, String::new());
            }
            settings_id::MEDIA_ACCESS => {
                self.overlay = Overlay::None;
                self.push_action(action_kind::OPEN_NOTIFICATION_ACCESS, String::new());
            }
            settings_id::SYSTEM_SETTINGS => {
                self.overlay = Overlay::None;
                self.push_action(action_kind::OPEN_SYSTEM_SETTINGS, String::new());
            }
            settings_id::RESET_GRIDS => {
                self.config.set_main_row(build_default_main_row(&self.installed_apps));
                self.save_config();
                self.show_toast("คืนปุ่มหลักเริ่มต้นแล้ว แอปที่เลือกเองยังอยู่");
            }
            _ => {}
        }
    }

    pub fn update_wifi(&mut self, enabled: bool, connected: bool, level: i32) {
        self.wifi_level = match (enabled, connected) {
            (false, _) => -1,
            (true, false) => 0,
            (true, true) => level.clamp(1, 4),
        };
    }

    pub fn update_weather(
        &mut self,
        temp_c: i32,
        feels_like_c: i32,
        wmo_code: i32,
        is_day: bool,
        wind_kmh: i32,
        gust_kmh: i32,
        location: String,
        has_data: bool,
    ) {
        self.weather.temp_c = temp_c.clamp(-60, 65);
        self.weather.wmo_code = wmo_code.clamp(0, 99);
        self.weather.is_day = is_day;
        self.weather.wind_kmh = wind_kmh.clamp(0, 250);
        self.weather.condition_code = WeatherState::classify_condition(
            self.weather.temp_c,
            feels_like_c,
            self.weather.wmo_code,
            self.weather.is_day,
            self.weather.wind_kmh,
            gust_kmh,
        );
        if !location.is_empty() {
            self.weather.location = location;
        }
        self.weather.has_data = has_data;
    }

    pub fn display_temp(&self) -> i32 {
        if self.config.use_celsius {
            self.weather.temp_c
        } else {
            ((self.weather.temp_c as f32 * 9.0 / 5.0) + 32.0).round() as i32
        }
    }
}
