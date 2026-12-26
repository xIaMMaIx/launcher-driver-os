//! Intelligent Android Car Head-Unit App Matcher in Rust.
//! Auto-detects factory DSP / Equalizer APKs (FYT/SYU, Topway TS7/TS10/TS18,
//! Microntek/HCT/PX5/PX6, Allwinner T3/T5, MTK AC8227L, XYAuto, NWD, Jancar,
//! AOSP MusicFX, Dolby, Viper4Android, Wavelet, JamesDSP), Navigation/Map apps,
//! CarPlay/Android Auto bridge apps, Radio/DAB, Bluetooth Music, and Phone apps.

use crate::config::{
    AppSlot, INTERNAL_MAP_PKG, INTERNAL_RADIO_PKG, INTERNAL_SETTINGS_PKG, INTERNAL_SOUND_PKG,
    INTERNAL_USB_MUSIC_PKG, MAX_HOME_SLOTS,
};

#[derive(Debug, Clone)]
pub struct InstalledApp {
    pub package_name: String,
    pub label: String,
    pub is_system: bool,
}

/// Score an installed app for how likely it is to be the head unit's DSP / Equalizer app.
pub fn score_dsp_app(app: &InstalledApp) -> i32 {
    let pkg = app.package_name.to_ascii_lowercase();
    let lbl = app.label.to_ascii_lowercase();
    let mut score = 0;

    // Known Chinese/OEM Android Car Head Unit factory DSP & EQ packages
    const EXACT_KNOWN_DSP: &[&str] = &[
        "com.syu.eq",
        "com.tw.eq",
        "com.microntek.eq",
        "com.hct.eq",
        "com.xyauto.eq",
        "com.nwd.eq",
        "com.jancar.eq",
        "com.qf.eq",
        "com.autochips.eq",
        "com.ts.eq",
        "com.car.eq",
        "com.fyt.eq",
        "com.wt.eq",
        "com.zx.eq",
        "com.android.musicfx",
        "com.sec.android.app.soundalive",
        "com.motorola.dolby.dolbyui",
        "com.dolby.daxappui",
        "com.pittvandewitt.viperfx",
        "com.pittvandewitt.wavelet",
        "me.timschneeberger.rootlessjamesdsp",
        "com.maxmpz.equalizer",
        "com.jazibkhan.equalizer",
        "com.goodev.volume.booster",
    ];
    for &known in EXACT_KNOWN_DSP {
        if pkg == known {
            score += 120;
        }
    }

    // Substring heuristics on package name
    if pkg.contains(".dsp") || pkg.ends_with("dsp") || pkg.contains("dsp.") {
        score += 95;
    }
    if pkg.contains(".eq") || pkg.ends_with("eq") || pkg.contains("equalizer") {
        score += 90;
    }
    if pkg.contains("soundeffect") || pkg.contains("audiofx") || pkg.contains("musicfx") {
        score += 85;
    }
    if pkg.contains("amplifier") || pkg.contains("soundfield") || pkg.contains("dolby") {
        score += 75;
    }

    // Label heuristics (English + Thai!)
    if lbl == "dsp" || lbl == "eq" || lbl == "equalizer" || lbl == "อีควอไลเซอร์" {
        score += 110;
    } else if lbl.contains("dsp") || lbl.contains("equalizer") || lbl.contains("eq ") || lbl.ends_with(" eq") {
        score += 85;
    } else if lbl.contains("sound") || lbl.contains("audio") || lbl.contains("เสียง") || lbl.contains("ปรับเสียง") {
        score += 40;
    }

    // Factory head unit DSP apps are usually system apps
    if score > 0 && app.is_system {
        score += 15;
    }

    // Avoid matching unrelated apps (e.g. Android System Settings or Launcher itself)
    if pkg.contains("rustcar.launcher") || pkg == "com.android.settings" {
        return 0;
    }

    score
}

/// Find the best DSP/EQ app from the installed app list.
pub fn detect_best_dsp_app(apps: &[InstalledApp]) -> Option<&InstalledApp> {
    apps.iter()
        .map(|a| (score_dsp_app(a), a))
        .filter(|(s, _)| *s >= 40)
        .max_by_key(|(s, _)| *s)
        .map(|(_, a)| a)
}

/// Score an installed app for Navigation / Map suitability (Page 2 and the dock map button).
pub fn score_map_app(app: &InstalledApp) -> i32 {
    let pkg = app.package_name.to_ascii_lowercase();
    let lbl = app.label.to_ascii_lowercase();
    let mut score = 0;

    if pkg == "com.google.android.apps.maps" {
        score += 120;
    } else if pkg == "com.waze" {
        score += 115;
    } else if pkg.contains("sygic") || pkg.contains("here.app.maps") || pkg.contains("tomtom") {
        score += 100;
    } else if pkg.contains("osmand") || pkg.contains("mapsme") || pkg.contains("mapswithme") || pkg.contains("igo") || pkg.contains("navitel") {
        score += 95;
    } else if pkg.contains("navi") || pkg.contains(".maps") || pkg.ends_with("maps") {
        score += 70;
    }

    if lbl == "maps" || lbl == "waze" || lbl == "google maps" || lbl == "แผนที่" || lbl.contains("นำทาง") {
        score += 80;
    } else if lbl.contains("map") || lbl.contains("navi") || lbl.contains("gps") {
        score += 45;
    }

    if pkg.contains("rustcar.launcher") {
        return 0;
    }
    score
}

pub fn detect_best_map_app(apps: &[InstalledApp]) -> Option<&InstalledApp> {
    apps.iter()
        .map(|a| (score_map_app(a), a))
        .filter(|(s, _)| *s >= 45)
        .max_by_key(|(s, _)| *s)
        .map(|(_, a)| a)
}

fn find_best_matching<'a>(apps: &'a [InstalledApp], patterns: &[&str], label_patterns: &[&str]) -> Option<&'a InstalledApp> {
    let mut best: Option<(i32, &'a InstalledApp)> = None;
    for app in apps {
        let pkg = app.package_name.to_ascii_lowercase();
        let lbl = app.label.to_ascii_lowercase();
        if pkg.contains("rustcar.launcher") {
            continue;
        }
        let mut score = 0;
        for (idx, pat) in patterns.iter().enumerate() {
            if pkg.contains(pat) {
                score += 100 - (idx as i32 * 5).min(60);
            }
        }
        for pat in label_patterns {
            if lbl == *pat {
                score += 70;
            } else if lbl.contains(pat) {
                score += 40;
            }
        }
        if score > 0 {
            if best.map_or(true, |(bs, _)| score > bs) {
                best = Some((score, app));
            }
        }
    }
    best.map(|(_, a)| a)
}

/// Find the app that receives Android Auto from the phone (ZLink, TLink, Headunit Reloaded, ...).
/// Google's own `projection.gearhead` is the phone-side app: opening it on a head unit only shows
/// phone settings, so it is never chosen automatically.
pub fn detect_best_aa_app(apps: &[InstalledApp]) -> Option<&InstalledApp> {
    let receivers: Vec<InstalledApp> = apps
        .iter()
        .filter(|a| !a.package_name.contains("projection.gearhead"))
        .cloned()
        .collect();
    let found = find_best_matching(
        &receivers,
        &[
            "androidauto", "gb.xxy.hr", "headunit", "zlink", "tlink", "autokit", "carlink",
            "speedplay", "phonelink", "carplay",
        ],
        &["android auto", "androidauto", "headunit", "zlink", "tlink", "autokit", "carlink"],
    )?;
    apps.iter().find(|a| a.package_name == found.package_name)
}

/// Default 5-button dock: Radio, USB music, Map, head-unit sound, Settings.
/// Radio and USB music bind to the factory app when one is found; otherwise tapping them asks.
pub fn build_default_home_slots(apps: &[InstalledApp]) -> [Option<AppSlot>; MAX_HOME_SLOTS] {
    // Streaming apps also match "music", but they are not the USB player
    let local: Vec<InstalledApp> = apps
        .iter()
        .filter(|a| {
            let p = a.package_name.to_ascii_lowercase();
            !["spotify", "youtube", "google", "tidal", "deezer", "joox"].iter().any(|s| p.contains(s))
        })
        .cloned()
        .collect();
    let bind = |found: Option<&InstalledApp>, fallback: &str, label: &str| {
        let pkg = found.map_or(fallback, |a| a.package_name.as_str());
        Some(AppSlot::new(pkg, label))
    };
    let radio = find_best_matching(
        &local,
        &["syu.radio", "tw.radio", "microntek.radio", "ts.radio", "xyauto.radio", "fmradio", ".radio"],
        &["radio", "fm radio", "วิทยุ"],
    );
    let usb = find_best_matching(
        &local,
        &["syu.music", "tw.music", "microntek.music", "ts.music", "xyauto.music", "usbmusic", ".music"],
        &["usb music", "music", "เพลง"],
    );
    [
        bind(radio, INTERNAL_RADIO_PKG, "วิทยุ"),
        bind(usb, INTERNAL_USB_MUSIC_PKG, "เพลง USB"),
        bind(None, INTERNAL_MAP_PKG, "แผนที่"),
        bind(None, INTERNAL_SOUND_PKG, "เสียงของจอ"),
        bind(None, INTERNAL_SETTINGS_PKG, "ตั้งค่า"),
    ]
}

pub fn detect_best_phone_app(apps: &[InstalledApp]) -> Option<&InstalledApp> {
    find_best_matching(
        apps,
        &["btphone", "syu.bt", "tw.bt", "microntek.bt", "dialer", "android.phone", "telecom"],
        &["bt phone", "bluetooth", "phone", "dialer", "โทรศัพท์"],
    )
}

pub fn detect_best_voice_app(apps: &[InstalledApp]) -> Option<&InstalledApp> {
    find_best_matching(
        apps,
        &["googlequicksearchbox", "assistant", "voicecommand", "speech"],
        &["assistant", "voice", "google"],
    )
}
