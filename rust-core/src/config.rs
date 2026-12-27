//! Ultra-lightweight persistent configuration for the Rust Car Launcher.
//! Defaults to a Pure Black (#000000) background and a right-hand-drive layout.

use std::fs;
use std::path::Path;

/// Number of large buttons in one dock row.
pub const DOCK_COLS: usize = 6;

/// Dock buttons in total: slots 0..6 are the user's app shortcuts (the row shown first),
/// slots 6..12 are the main buttons, reached by swiping the dock sideways.
pub const MAX_HOME_SLOTS: usize = DOCK_COLS * 2;

/// Saved dock format. 1: seven slots, replaced by the default dock. 2: one row of main buttons,
/// moved to the second row on load. 3: shortcut row plus main row,
/// five buttons each. 4: six buttons each.
pub const DOCK_VERSION: i32 = 4;

/// Internal identifiers for dock buttons that are not tied to one installed app.
pub const INTERNAL_RADIO_PKG: &str = "internal://radio";
pub const INTERNAL_USB_MUSIC_PKG: &str = "internal://usb_music";
pub const INTERNAL_MAP_PKG: &str = "internal://map";
pub const INTERNAL_SOUND_PKG: &str = "internal://sound";
pub const INTERNAL_SETTINGS_PKG: &str = "internal://settings";

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub enum BgMode {
    /// First-launch default: pure pitch black (#000000) — minimum GPU/RAM/power.
    PureBlack = 0,
    /// Reference photo style: midnight sapphire diagonal light beams.
    MidnightBlue = 1,
    /// Automotive dark carbon fiber weave.
    CarbonFiber = 2,
    /// Deep sport crimson ambient lighting.
    CrimsonSport = 3,
    /// Deep emerald-teal night ambient lighting.
    EmeraldNight = 4,
    /// User-selected custom solid color.
    SolidColor = 5,
    /// User-selected image from device storage (downsampled to screen size).
    CustomImage = 6,
}

impl BgMode {
    pub fn from_i32(v: i32) -> Self {
        match v {
            0 => BgMode::PureBlack,
            1 => BgMode::MidnightBlue,
            2 => BgMode::CarbonFiber,
            3 => BgMode::CrimsonSport,
            4 => BgMode::EmeraldNight,
            5 => BgMode::SolidColor,
            6 => BgMode::CustomImage,
            _ => BgMode::PureBlack,
        }
    }

    pub fn label(&self) -> &'static str {
        match self {
            BgMode::PureBlack => "Pure Black",
            BgMode::MidnightBlue => "Midnight Blue",
            BgMode::CarbonFiber => "Carbon Fiber",
            BgMode::CrimsonSport => "Crimson Sport",
            BgMode::EmeraldNight => "Emerald Night",
            BgMode::SolidColor => "Custom Color",
            BgMode::CustomImage => "Gallery Image",
        }
    }
}

/// Background of the skin that is not showing, so each skin keeps its own.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Background {
    pub mode: BgMode,
    pub solid_color: u32,
    pub image_path: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AppSlot {
    pub package_name: String,
    pub label: String,
}

impl AppSlot {
    pub fn new(package_name: impl Into<String>, label: impl Into<String>) -> Self {
        Self {
            package_name: package_name.into(),
            label: label.into(),
        }
    }
}

#[derive(Debug, Clone)]
pub struct LauncherConfig {
    pub initialized: bool,
    pub dock_version: i32,
    /// Steering wheel on the right: controls go to the right side of the screen.
    pub driver_right: bool,
    /// Full-screen picture with a row of flat cards, instead of the smoked-glass panels.
    pub wallpaper_skin: bool,
    pub bg_mode: BgMode,
    pub bg_solid_color: u32,
    pub bg_image_path: String,
    pub other_bg: Background,
    /// Swatch that tints the picture skin's cards and bar; the glass skin shows its background.
    pub card_color: u32,
    pub home_slots: [Option<AppSlot>; MAX_HOME_SLOTS],
    pub dsp_package: String,
    pub dsp_label: String,
    pub map_package: String,
    pub map_label: String,
    pub phone_package: String,
    pub voice_package: String,
    pub use_24h: bool,
    pub use_celsius: bool,
}

impl Default for LauncherConfig {
    fn default() -> Self {
        Self {
            initialized: false,
            dock_version: DOCK_VERSION,
            driver_right: true,
            // Explicitly pure black (#000000) on first launch!
            bg_mode: BgMode::PureBlack,
            bg_solid_color: 0xFF000000,
            bg_image_path: String::new(),
            wallpaper_skin: false,
            // A picture skin without a picture yet: the first switch asks Java for a built-in one
            other_bg: Background {
                mode: BgMode::CustomImage,
                solid_color: 0xFF000000,
                image_path: String::new(),
            },
            card_color: 0xFF14161A,
            home_slots: Default::default(),
            dsp_package: String::new(),
            dsp_label: String::new(),
            map_package: String::new(),
            map_label: String::new(),
            phone_package: String::new(),
            voice_package: String::new(),
            use_24h: true,
            use_celsius: true,
        }
    }
}

impl LauncherConfig {
    pub fn toggle_skin(&mut self) {
        self.wallpaper_skin = !self.wallpaper_skin;
        std::mem::swap(&mut self.bg_mode, &mut self.other_bg.mode);
        std::mem::swap(&mut self.bg_solid_color, &mut self.other_bg.solid_color);
        std::mem::swap(&mut self.bg_image_path, &mut self.other_bg.image_path);
    }

    /// Returns number of occupied slots in the Page 1 Home Dock.
    pub fn home_slot_count(&self) -> usize {
        self.home_slots.iter().filter(|s| s.is_some()).count()
    }

    /// Puts the given buttons back in the main row. The shortcut row, and any main-row button
    /// `row` leaves empty, keep what the user chose.
    pub fn set_main_row(&mut self, row: [Option<AppSlot>; DOCK_COLS]) {
        for (slot, new) in self.home_slots[DOCK_COLS..].iter_mut().zip(row) {
            if new.is_some() {
                *slot = new;
            }
        }
    }

    /// Strictly adds an app to the first empty slot in Page 1 Home Grid.
    /// Returns Ok(slot_index) if placed, or Err(message) if full.
    pub fn add_to_first_empty_home_slot(&mut self, slot: AppSlot) -> Result<usize, &'static str> {
        for i in 0..MAX_HOME_SLOTS {
            if self.home_slots[i].is_none() {
                self.home_slots[i] = Some(slot);
                return Ok(i);
            }
        }
        Err("แถบปุ่มเต็มแล้ว ลบออกก่อนหนึ่งปุ่ม")
    }

    /// Strictly sets a specific slot in Page 1 Home Grid.
    pub fn set_home_slot(&mut self, index: usize, slot: Option<AppSlot>) -> Result<(), &'static str> {
        if index >= MAX_HOME_SLOTS {
            return Err("Slot index out of bounds");
        }
        self.home_slots[index] = slot;
        Ok(())
    }

    /// Serialize config into a compact, UTF-8 safe key=value format (zero external deps).
    pub fn serialize(&self) -> String {
        let mut out = String::with_capacity(1024);
        out.push_str(&format!("initialized={}\n", if self.initialized { 1 } else { 0 }));
        out.push_str(&format!("dock_version={}\n", self.dock_version));
        out.push_str(&format!("driver_side={}\n", if self.driver_right { "right" } else { "left" }));
        out.push_str(&format!("bg_mode={}\n", self.bg_mode as i32));
        out.push_str(&format!("bg_solid_color={:08X}\n", self.bg_solid_color));
        out.push_str(&format!("bg_image_path={}\n", escape(&self.bg_image_path)));
        out.push_str(&format!("skin={}\n", if self.wallpaper_skin { "wallpaper" } else { "glass" }));
        out.push_str(&format!("card_color={:08X}\n", self.card_color));
        out.push_str(&format!("other_bg_mode={}\n", self.other_bg.mode as i32));
        out.push_str(&format!("other_bg_solid_color={:08X}\n", self.other_bg.solid_color));
        out.push_str(&format!("other_bg_image_path={}\n", escape(&self.other_bg.image_path)));
        out.push_str(&format!("dsp_package={}\n", escape(&self.dsp_package)));
        out.push_str(&format!("dsp_label={}\n", escape(&self.dsp_label)));
        out.push_str(&format!("map_package={}\n", escape(&self.map_package)));
        out.push_str(&format!("map_label={}\n", escape(&self.map_label)));
        out.push_str(&format!("phone_package={}\n", escape(&self.phone_package)));
        out.push_str(&format!("voice_package={}\n", escape(&self.voice_package)));
        out.push_str(&format!("use_24h={}\n", if self.use_24h { 1 } else { 0 }));
        out.push_str(&format!("use_celsius={}\n", if self.use_celsius { 1 } else { 0 }));
        for (i, slot) in self.home_slots.iter().enumerate() {
            if let Some(s) = slot {
                out.push_str(&format!(
                    "home_{}={}||{}\n",
                    i,
                    escape(&s.package_name),
                    escape(&s.label)
                ));
            } else {
                out.push_str(&format!("home_{}=\n", i));
            }
        }
        out
    }

    pub fn deserialize(input: &str) -> Self {
        let mut cfg = LauncherConfig {
            dock_version: 1, // configs saved before the 5-button dock have no version line
            ..LauncherConfig::default()
        };
        for line in input.lines() {
            let Some((k, v)) = line.split_once('=') else {
                continue;
            };
            match k {
                "initialized" => cfg.initialized = v == "1",
                "dock_version" => cfg.dock_version = v.parse().unwrap_or(1),
                "driver_side" => cfg.driver_right = v != "left",
                "bg_mode" => {
                    if let Ok(n) = v.parse::<i32>() {
                        cfg.bg_mode = BgMode::from_i32(n);
                    }
                }
                "bg_solid_color" => {
                    if let Ok(c) = u32::from_str_radix(v, 16) {
                        cfg.bg_solid_color = c;
                    }
                }
                "bg_image_path" => cfg.bg_image_path = unescape(v),
                "skin" => cfg.wallpaper_skin = v == "wallpaper",
                "card_color" => {
                    if let Ok(c) = u32::from_str_radix(v, 16) {
                        cfg.card_color = c;
                    }
                }
                "other_bg_mode" => {
                    if let Ok(n) = v.parse::<i32>() {
                        cfg.other_bg.mode = BgMode::from_i32(n);
                    }
                }
                "other_bg_solid_color" => {
                    if let Ok(c) = u32::from_str_radix(v, 16) {
                        cfg.other_bg.solid_color = c;
                    }
                }
                "other_bg_image_path" => cfg.other_bg.image_path = unescape(v),
                "dsp_package" => cfg.dsp_package = unescape(v),
                "dsp_label" => cfg.dsp_label = unescape(v),
                "map_package" => cfg.map_package = unescape(v),
                "map_label" => cfg.map_label = unescape(v),
                "phone_package" => cfg.phone_package = unescape(v),
                "voice_package" => cfg.voice_package = unescape(v),
                "use_24h" => cfg.use_24h = v == "1",
                "use_celsius" => cfg.use_celsius = v == "1",
                _ => {
                    if let Some(idx_str) = k.strip_prefix("home_") {
                        if let Ok(idx) = idx_str.parse::<usize>() {
                            if idx < MAX_HOME_SLOTS {
                                cfg.home_slots[idx] = parse_slot(v);
                            }
                        }
                    }
                }
            }
        }
        if cfg.dock_version == 2 {
            cfg.home_slots.rotate_right(DOCK_COLS);
            cfg.dock_version = DOCK_VERSION;
        } else if cfg.dock_version == 3 {
            // The main row started at slot 5; the new sixth button of each row starts empty
            cfg.home_slots[5..].rotate_right(1);
            cfg.dock_version = DOCK_VERSION;
        }
        cfg
    }

    pub fn load_from_dir(dir: &str) -> Self {
        let path = Path::new(dir).join("car_launcher.cfg");
        match fs::read_to_string(&path) {
            Ok(content) => Self::deserialize(&content),
            Err(_) => Self::default(),
        }
    }

    /// Atomic write (write temp file then rename) to prevent corruption when car ignition cuts off!
    pub fn save_to_dir(&self, dir: &str) -> Result<(), std::io::Error> {
        if dir.is_empty() {
            return Ok(());
        }
        let dir_path = Path::new(dir);
        let _ = fs::create_dir_all(dir_path);
        let tmp_path = dir_path.join("car_launcher.cfg.tmp");
        let final_path = dir_path.join("car_launcher.cfg");
        fs::write(&tmp_path, self.serialize())?;
        fs::rename(&tmp_path, &final_path)?;
        Ok(())
    }
}

fn parse_slot(v: &str) -> Option<AppSlot> {
    if v.is_empty() {
        return None;
    }
    let (pkg, label) = v.split_once("||")?;
    let pkg = unescape(pkg);
    if pkg.is_empty() {
        return None;
    }
    Some(AppSlot::new(pkg, unescape(label)))
}

fn escape(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for c in s.chars() {
        match c {
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '|' => out.push_str("\\p"),
            _ => out.push(c),
        }
    }
    out
}

fn unescape(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut chars = s.chars();
    while let Some(c) = chars.next() {
        if c == '\\' {
            match chars.next() {
                Some('\\') => out.push('\\'),
                Some('n') => out.push('\n'),
                Some('r') => out.push('\r'),
                Some('p') => out.push('|'),
                Some(other) => {
                    out.push('\\');
                    out.push(other);
                }
                None => out.push('\\'),
            }
        } else {
            out.push(c);
        }
    }
    out
}
