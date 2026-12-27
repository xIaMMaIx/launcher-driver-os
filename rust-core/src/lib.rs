//! Native Rust Core Library (`libcarlauncher.so`) for Android 7.1+ Car Launcher.
//! Exposes a zero-allocation JNI interface to `com.rustcar.launcher.NativeBridge`.

pub mod bg_render;
pub mod config;
pub mod dsp_matcher;
pub mod jni_sys;
pub mod layout;
pub mod physics;
pub mod state;

use std::sync::{Mutex, OnceLock};

#[cfg(target_os = "android")]
use crate::config::BgMode;
use crate::config::MAX_HOME_SLOTS;
use crate::dsp_matcher::InstalledApp;
use crate::jni_sys::*;
use crate::layout::Rect;
use crate::state::{LauncherEngine, Overlay, PickerTarget};

static ENGINE: OnceLock<Mutex<LauncherEngine>> = OnceLock::new();

fn with_engine<F, R>(f: F) -> R
where
    F: FnOnce(&mut LauncherEngine) -> R,
{
    let mutex = ENGINE.get_or_init(|| Mutex::new(LauncherEngine::new(String::new())));
    let mut guard = mutex.lock().unwrap_or_else(|e| e.into_inner());
    f(&mut guard)
}

#[inline]
fn push_rect(out: &mut Vec<f32>, r: Rect) {
    out.push(r.x);
    out.push(r.y);
    out.push(r.w);
    out.push(r.h);
}

// ===========================================================================
// JNI Exports for `com.rustcar.launcher.NativeBridge`
// ===========================================================================

#[no_mangle]
pub unsafe extern "C" fn Java_com_rustcar_launcher_NativeBridge_nativeInit(
    env: *mut JNIEnv,
    _class: jclass,
    config_dir: jstring,
) {
    let dir = jstring_to_string(env, config_dir);
    let mutex = ENGINE.get_or_init(|| Mutex::new(LauncherEngine::new(dir.clone())));
    if let Ok(mut guard) = mutex.lock() {
        if guard.config_dir != dir {
            *guard = LauncherEngine::new(dir);
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_rustcar_launcher_NativeBridge_nativeResize(
    _env: *mut JNIEnv,
    _class: jclass,
    width: jfloat,
    height: jfloat,
    density: jfloat,
) {
    with_engine(|e| e.resize(width, height, density));
}

/// Pass all installed apps as a newline-separated list: "pkg\tlabel\tis_system(0|1)"
#[no_mangle]
pub unsafe extern "C" fn Java_com_rustcar_launcher_NativeBridge_nativeSetInstalledApps(
    env: *mut JNIEnv,
    _class: jclass,
    serialized: jstring,
) {
    let text = jstring_to_string(env, serialized);
    let mut apps = Vec::new();
    for line in text.lines() {
        let mut parts = line.splitn(3, '\t');
        let pkg = parts.next().unwrap_or("").trim();
        let label = parts.next().unwrap_or("").trim();
        let sys = parts.next().unwrap_or("0") == "1";
        if !pkg.is_empty() {
            apps.push(InstalledApp {
                package_name: pkg.to_string(),
                label: if label.is_empty() { pkg.to_string() } else { label.to_string() },
                is_system: sys,
            });
        }
    }
    with_engine(|e| e.set_installed_apps(apps));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_rustcar_launcher_NativeBridge_nativeOnTouch(
    _env: *mut JNIEnv,
    _class: jclass,
    action: jint,
    x: jfloat,
    y: jfloat,
    now_ms: jlong,
) {
    with_engine(|e| e.on_touch(action, x, y, now_ms));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_rustcar_launcher_NativeBridge_nativeTick(
    _env: *mut JNIEnv,
    _class: jclass,
    dt_sec: jfloat,
    now_ms: jlong,
) -> jboolean {
    let active = with_engine(|e| e.tick(dt_sec, now_ms));
    if active { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_rustcar_launcher_NativeBridge_nativeOnHomePressed(
    _env: *mut JNIEnv,
    _class: jclass,
) {
    with_engine(|e| e.on_home_pressed());
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_rustcar_launcher_NativeBridge_nativeOnBackPressed(
    _env: *mut JNIEnv,
    _class: jclass,
) -> jboolean {
    if with_engine(|e| e.on_back_pressed()) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_rustcar_launcher_NativeBridge_nativeWakeScreen(
    _env: *mut JNIEnv,
    _class: jclass,
) {
    with_engine(|e| e.set_screen_off(false));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_rustcar_launcher_NativeBridge_nativeSetCustomBgImage(
    env: *mut JNIEnv,
    _class: jclass,
    path: jstring,
) {
    let p = jstring_to_string(env, path);
    with_engine(|e| e.set_custom_bg_image(p));
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_rustcar_launcher_NativeBridge_nativeUpdateMedia(
    env: *mut JNIEnv,
    _class: jclass,
    title: jstring,
    artist: jstring,
    album: jstring,
    pkg: jstring,
    is_playing: jboolean,
    progress: jfloat,
    position_ms: jlong,
    duration_ms: jlong,
) {
    let t = jstring_to_string(env, title);
    let a = jstring_to_string(env, artist);
    let al = jstring_to_string(env, album);
    let p = jstring_to_string(env, pkg);
    with_engine(|e| {
        e.media.title = if t.is_empty() { "ยังไม่มีเพลงเล่น".to_string() } else { t };
        e.media.artist = if a.is_empty() { al.clone() } else { a };
        e.media.album = al;
        e.media.package_name = p;
        e.media.is_playing = is_playing != JNI_FALSE;
        let dur = duration_ms.max(0);
        e.media.duration_ms = dur;
        // Hide/cancel seek when no active seekable track exists; otherwise preserve live scrub thumb
        if !e.can_seek_media() {
            e.cancel_media_seek();
        } else if !e.is_media_seeking() {
            e.media.progress = progress.clamp(0.0, 1.0);
            e.media.position_ms = position_ms.clamp(0, dur);
        }
    });
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_rustcar_launcher_NativeBridge_nativeUpdateWeather(
    env: *mut JNIEnv,
    _class: jclass,
    temp_c: jint,
    feels_like_c: jint,
    wmo_code: jint,
    is_day: jboolean,
    wind_kmh: jint,
    gust_kmh: jint,
    humidity_pct: jint,
    location: jstring,
    has_data: jboolean,
) {
    let loc = jstring_to_string(env, location);
    with_engine(|e| {
        e.update_weather(
            temp_c,
            feels_like_c,
            wmo_code,
            is_day != JNI_FALSE,
            wind_kmh,
            gust_kmh,
            humidity_pct,
            loc,
            has_data != JNI_FALSE,
        );
    });
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_rustcar_launcher_NativeBridge_nativeUpdateBluetooth(
    env: *mut JNIEnv,
    _class: jclass,
    enabled: jboolean,
    connected: jboolean,
    device_name: jstring,
    battery_pct: jint,
    signal_bars: jint,
) {
    let name = jstring_to_string(env, device_name);
    with_engine(|e| {
        e.update_bluetooth(
            enabled != JNI_FALSE,
            connected != JNI_FALSE,
            name,
            battery_pct,
            signal_bars,
        );
    });
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_rustcar_launcher_NativeBridge_nativeUpdateWifi(
    _env: *mut JNIEnv,
    _class: jclass,
    enabled: jboolean,
    connected: jboolean,
    level: jint,
) {
    with_engine(|e| {
        e.update_wifi(enabled != JNI_FALSE, connected != JNI_FALSE, level);
    });
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_rustcar_launcher_NativeBridge_nativeUpdateGps(
    env: *mut JNIEnv,
    _class: jclass,
    speed_kmh: jfloat,
    bearing_deg: jfloat,
    has_fix: jboolean,
    coords: jstring,
) {
    let c = jstring_to_string(env, coords);
    with_engine(|e| {
        e.gps.speed_kmh = speed_kmh.max(0.0);
        e.gps.bearing_deg = bearing_deg;
        e.gps.has_fix = has_fix != JNI_FALSE;
        if !c.is_empty() {
            e.gps.coords_str = c;
        }
    });
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_rustcar_launcher_NativeBridge_nativeUpdateVolume(
    _env: *mut JNIEnv,
    _class: jclass,
    volume_pct: jint,
) {
    with_engine(|e| {
        e.volume_pct = volume_pct.clamp(0, 100);
        e.volume_osd_timer = 1.8;
    });
}

/// Poll next pending OS action: returns "kind|arg" or empty string if queue is empty.
#[no_mangle]
pub unsafe extern "C" fn Java_com_rustcar_launcher_NativeBridge_nativePollAction(
    env: *mut JNIEnv,
    _class: jclass,
) -> jstring {
    let next = with_engine(|e| e.pop_action());
    match next {
        Some(a) => string_to_jstring(env, &format!("{}|{}", a.kind, a.arg)),
        None => string_to_jstring(env, ""),
    }
}

/// Fill pre-allocated Java float[] with all current layout rects (0 GC allocations per frame!).
/// Layout packing order (4 floats per rect: x, y, w, h):
/// [0..4]    sidebar
/// [4..36]   sidebar_items[0..8]
/// [36..40]  top_bar
/// [40..44]  brand_rect
/// [44..48]  clock_rect
/// [48..52]  top_menu_btn
/// [52..56]  page_viewport
/// [56..60]  bottom_bar
/// [60..72]  page_dots[0..3]
/// [72..76]  done_edit_btn
/// [76..80]  prev_page_btn
/// [80..84]  page_counter_rect
/// [84..88]  next_page_btn
/// [88..92]  media_card
/// [92..96]  album_art
/// [96..100] media_progress
/// [100..104] media_prev_btn
/// [104..108] media_play_btn
/// [108..112] media_next_btn
/// [112..116] info_date_card
/// [116..120] info_weather_card
/// [120..124] info_bt_card
/// [124..128] info_call_card
/// [128..132] info_call_btn
/// [132..136] home_dock_bg
/// [136..164] home_slots[0..7]
/// [164..192] home_slot_delete[0..7]
/// [192..196] eq_header_card
/// [196..200] eq_launch_btn
/// [200..204] eq_auto_toggle
/// [204..208] eq_pick_btn
/// [208..212] eq_panel_card
/// [212..236] eq_presets[0..6]
/// [236..256] eq_sliders[0..5]
/// [256..260] eq_bass_slider
/// [260..264] eq_virt_slider
/// [264..268] map_hero_card
/// [268..272] map_speedo_area
/// [272..276] map_launch_btn
/// [276..280] map_pick_btn
/// [280..284] map_auto_toggle
/// [284..288] page3_dock_bg
/// [288..316] page3_slots[0..7]
/// [316..344] page3_slot_delete[0..7]
/// [344..348] modal_panel
/// [348..352] modal_close_btn
/// [352..356] modal_content
#[no_mangle]
pub unsafe extern "C" fn Java_com_rustcar_launcher_NativeBridge_nativeGetLayoutRects(
    env: *mut JNIEnv,
    _class: jclass,
    out_arr: jfloatArray,
) -> jint {
    let buf = with_engine(|e| {
        let l = &e.layout;
        // Order is mirrored by the R_* constants in LauncherView.java
        let mut v = Vec::with_capacity(220);
        push_rect(&mut v, l.sidebar); // 0
        l.sidebar_items.iter().for_each(|r| push_rect(&mut v, *r)); // 4..20
        push_rect(&mut v, l.page_viewport); // 20
        push_rect(&mut v, l.bottom_bar); // 24
        l.page_dots.iter().for_each(|r| push_rect(&mut v, *r)); // 28..36
        push_rect(&mut v, l.done_edit_btn); // 36
        push_rect(&mut v, l.prev_page_btn); // 40
        push_rect(&mut v, l.page_counter_rect); // 44
        push_rect(&mut v, l.next_page_btn); // 48
        push_rect(&mut v, l.drive_speed_card); // 52
        push_rect(&mut v, l.media_card); // 56
        push_rect(&mut v, l.album_art); // 60
        push_rect(&mut v, l.media_progress); // 64
        push_rect(&mut v, l.media_prev_btn); // 68
        push_rect(&mut v, l.media_play_btn); // 72
        push_rect(&mut v, l.media_next_btn); // 76
        push_rect(&mut v, l.info_card); // 80
        push_rect(&mut v, l.speed_card); // 84
        push_rect(&mut v, l.home_dock_bg); // 88
        l.home_slots.iter().for_each(|r| push_rect(&mut v, *r)); // 92..116
        l.home_slot_delete.iter().for_each(|r| push_rect(&mut v, *r)); // 116..140
        push_rect(&mut v, l.map_card); // 140
        push_rect(&mut v, l.drive_info_card); // 144
        push_rect(&mut v, l.heading_card); // 148
        push_rect(&mut v, l.map_launch_btn); // 152
        push_rect(&mut v, l.modal_panel); // 156
        push_rect(&mut v, l.modal_close_btn); // 160
        push_rect(&mut v, l.modal_content); // 164..168
        push_rect(&mut v, l.media_open_btn); // 168..172
        push_rect(&mut v, l.app_reboot_btn); // 172..176
        push_rect(&mut v, l.clock_area); // 176
        push_rect(&mut v, l.shortcut_card); // 180
        push_rect(&mut v, l.shortcut_auto); // 184
        push_rect(&mut v, l.shortcut_map); // 188
        for vol in [l.volume, l.drive_volume] { // 192..204, 204..216
            push_rect(&mut v, vol.card);
            push_rect(&mut v, vol.minus);
            push_rect(&mut v, vol.plus);
        }
        v
    });
    write_float_array(env, out_arr, &buf)
}

/// Fill pre-allocated Java float[] and int[] with frame snapshot (zero allocations per frame!).
/// out_floats (16):
///   [0] scroll_x (0.0..1.0)
///   [1] overlay_scroll_y
///   [2] media_progress (0.0..1.0)
///   [3] gps_speed_kmh
///   [4] gps_bearing_deg
///   [5] toast_timer
///   [6] volume_osd_timer
///   [7] app_grid_cell_height
///   [8] dock row scroll (0.0 = shortcuts, 1.0 = main buttons)
/// out_ints (36):
///   [0] target_page (0..1)
///   [1] overlay_code (0=None, 1=Settings, 2=AppDrawer, 3=PickerHome, 4=unused, 5=PickerDsp, 6=PickerMap)
///   [2] picker_slot_index (-1 if N/A)
///   [3] edit_mode (0/1)
///   [4] pressed_sidebar (-1..3)
///   [5] bg_mode (0..6)
///   [6] bg_solid_color (ARGB)
///   [7] media_is_playing (0/1)
///   [8] display_temp
///   [9] weather_cond_code
///   [10] bt_enabled (0/1)
///   [11] bt_connected (0/1)
///   [12] bt_battery_pct (-1..100)
///   [13] card_color (ARGB swatch, picture skin only)
///   [14] gps_has_fix (0/1)
///   [15] driver_right (0/1)
///   [16] wallpaper_skin (0/1)
///   [17] use_24h (0/1)
///   [18] use_celsius (0/1)
///   [19] volume_pct (0..100)
///   [20] layout_rev (changes when nativeGetLayoutRects must be read again)
///   [21] weather is_day, [22] wind_kmh, [23] humidity_pct, [24] feels_like, [25] wmo_code, [26] has_data
///   [27] wifi_level (-1..4)
///   [28] app_grid_cols
///   [29] picker_extra_count
///   [30] home_slot_count (0..12)
///   [31] bt_signal_bars (-1..4)
///   [32] screen_off, [33] media_seeking, [34] media position (s), [35] media duration (s)
#[no_mangle]
pub unsafe extern "C" fn Java_com_rustcar_launcher_NativeBridge_nativeGetFrameState(
    env: *mut JNIEnv,
    _class: jclass,
    out_floats: jfloatArray,
    out_ints: jintArray,
) {
    let (floats, ints) = with_engine(|e| {
        let f = [
            e.pager.scroll_x,
            e.overlay_scroll.scroll_y,
            e.media.progress,
            e.gps.speed_kmh,
            e.gps.bearing_deg,
            e.toast_timer,
            e.volume_osd_timer,
            e.app_grid_cell_height(),
            e.dock_pager.scroll_x,
        ];
        let (ov_code, picker_slot) = match e.overlay {
            Overlay::None => (0, -1),
            Overlay::Settings => (1, -1),
            Overlay::AppDrawer => (2, -1),
            Overlay::AppPicker(PickerTarget::HomeSlot(s)) => (3, s as i32),
            Overlay::AppPicker(PickerTarget::DspApp) => (5, -1),
            Overlay::AppPicker(PickerTarget::MapApp) => (6, -1),
        };
        let (pos_sec, dur_sec) = if e.can_seek_media() {
            (
                (e.media.position_ms / 1000).clamp(0, i32::MAX as i64) as i32,
                (e.media.duration_ms / 1000).clamp(1, i32::MAX as i64) as i32,
            )
        } else {
            (0, 0)
        };
        let i = [
            e.pager.target_page as i32,
            ov_code,
            picker_slot,
            if e.edit_mode { 1 } else { 0 },
            e.pressed_sidebar,
            e.config.bg_mode as i32,
            e.config.bg_solid_color as i32,
            if e.media.is_playing { 1 } else { 0 },
            e.display_temp(),
            e.weather.condition_code,
            if e.bluetooth.enabled { 1 } else { 0 },
            if e.bluetooth.connected { 1 } else { 0 },
            e.bluetooth.battery_pct,
            e.config.card_color as i32,
            if e.gps.has_fix { 1 } else { 0 },
            if e.config.driver_right { 1 } else { 0 },
            if e.config.wallpaper_skin { 1 } else { 0 },
            if e.config.use_24h { 1 } else { 0 },
            if e.config.use_celsius { 1 } else { 0 },
            e.volume_pct,
            e.layout_rev,
            if e.weather.is_day { 1 } else { 0 },
            e.weather.wind_kmh,
            e.weather.humidity_pct,
            e.display_feels_like(),
            e.weather.wmo_code,
            if e.weather.has_data { 1 } else { 0 },
            e.wifi.level,
            e.app_grid_cols() as i32,
            e.picker_extra_count() as i32,
            e.config.home_slot_count() as i32,
            e.bluetooth.signal_bars,
            if e.screen_off { 1 } else { 0 },
            if e.is_media_seeking() { 1 } else { 0 },
            pos_sec,
            dur_sec,
        ];
        (f, i)
    });
    write_float_array(env, out_floats, &floats);
    write_int_array(env, out_ints, &ints);
}

/// Pack Settings item layout rects (id, x, y, w, h) = 5 floats per item.
#[no_mangle]
pub unsafe extern "C" fn Java_com_rustcar_launcher_NativeBridge_nativeGetSettingsItems(
    env: *mut JNIEnv,
    _class: jclass,
    out_arr: jfloatArray,
) -> jint {
    let data = with_engine(|e| {
        let (items, _) = e.compute_settings_layout();
        let mut v = Vec::with_capacity(items.len() * 5);
        for it in items {
            v.push(it.id as f32);
            v.push(it.rect.x);
            v.push(it.rect.y);
            v.push(it.rect.w);
            v.push(it.rect.h);
        }
        v
    });
    write_float_array(env, out_arr, &data)
}

/// Returns dynamic text snapshot separated by '\n' so Java never makes 20 separate JNI string calls.
/// Lines:
///   0: media_package
///   1: media_title
///   2: media_artist
///   3: media_album
///   4: weather_location
///   5: bt_device_name
///   6: unused
///   7: bg_image_path
///   8: dsp_package
///   9: dsp_label
///  10: map_package
///  11: map_label
///  12: gps_coords
///  13: toast_msg
///  14..24: home_slots[0..10], shortcut row then main row ("pkg\tlabel" or "")
#[no_mangle]
pub unsafe extern "C" fn Java_com_rustcar_launcher_NativeBridge_nativeGetStringsSnapshot(
    env: *mut JNIEnv,
    _class: jclass,
) -> jstring {
    let s = with_engine(|e| {
        let clean = |v: &str| v.replace('\n', " ").replace('\r', "");
        let mut out = String::with_capacity(1024);
        let push = |out: &mut String, val: &str| {
            out.push_str(&clean(val));
            out.push('\n');
        };
        push(&mut out, &e.media.package_name);
        push(&mut out, &e.media.title);
        push(&mut out, &e.media.artist);
        push(&mut out, &e.media.album);
        push(&mut out, &e.weather.location);
        push(&mut out, &e.bluetooth.device_name);
        push(&mut out, "");
        push(&mut out, &e.config.bg_image_path);
        push(&mut out, &e.config.dsp_package);
        push(
            &mut out,
            if e.config.dsp_label.is_empty() {
                "ของระบบ"
            } else {
                &e.config.dsp_label
            },
        );
        push(&mut out, &e.config.map_package);
        push(
            &mut out,
            if e.config.map_label.is_empty() {
                "ยังไม่ได้เลือก"
            } else {
                &e.config.map_label
            },
        );
        push(&mut out, &e.gps.coords_str);
        push(&mut out, &e.toast_msg);

        for i in 0..MAX_HOME_SLOTS {
            if let Some(slot) = &e.config.home_slots[i] {
                out.push_str(&clean(&slot.package_name));
                out.push('\t');
                out.push_str(&clean(&slot.label));
            }
            out.push('\n');
        }
        out
    });
    string_to_jstring(env, &s)
}

/// Directly render the active background theme into an Android Bitmap's native pixel buffer
/// using `libjnigraphics` (zero Java array copies, zero GC allocations!).
#[cfg(target_os = "android")]
#[no_mangle]
pub unsafe extern "C" fn Java_com_rustcar_launcher_NativeBridge_nativeRenderBackground(
    env: *mut JNIEnv,
    _class: jclass,
    bitmap: jobject,
    mode_override: jint,
) -> jboolean {
    if env.is_null() || bitmap.is_null() {
        return JNI_FALSE;
    }
    let mut info = AndroidBitmapInfo::default();
    if AndroidBitmap_getInfo(env, bitmap, &mut info) != ANDROID_BITMAP_RESULT_SUCCESS {
        return JNI_FALSE;
    }
    let mut pixels: *mut std::os::raw::c_void = std::ptr::null_mut();
    if AndroidBitmap_lockPixels(env, bitmap, &mut pixels) != ANDROID_BITMAP_RESULT_SUCCESS
        || pixels.is_null()
    {
        return JNI_FALSE;
    }

    let (mode, solid) = with_engine(|e| {
        let m = if mode_override >= 0 {
            BgMode::from_i32(mode_override)
        } else {
            e.config.bg_mode
        };
        (m, e.config.bg_solid_color)
    });

    let total_bytes = (info.stride as usize) * (info.height as usize);
    let slice = std::slice::from_raw_parts_mut(pixels as *mut u8, total_bytes);

    if info.format == ANDROID_BITMAP_FORMAT_RGB_565 {
        bg_render::render_bg_rgb565(slice, info.width, info.height, info.stride, mode, solid);
    } else if info.format == ANDROID_BITMAP_FORMAT_RGBA_8888 {
        bg_render::render_bg_rgba8888(slice, info.width, info.height, info.stride, mode, solid);
    }

    AndroidBitmap_unlockPixels(env, bitmap);
    JNI_TRUE
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::config::{AppSlot, BgMode, LauncherConfig, DOCK_COLS, MAX_HOME_SLOTS};
    use crate::dsp_matcher::{detect_best_dsp_app, detect_best_map_app, InstalledApp};

    const SCREENS: [(f32, f32, f32); 7] = [
        (1024.0, 600.0, 1.0),
        (1280.0, 720.0, 1.5),
        (1575.0, 836.0, 2.0),
        (1920.0, 720.0, 1.5),
        (1920.0, 1080.0, 2.0),
        (2000.0, 1200.0, 2.0),
        (2400.0, 1080.0, 2.5),
    ];

    fn tap(engine: &mut LauncherEngine, r: Rect) {
        engine.on_touch(0, r.cx(), r.cy(), 10_000);
        engine.on_touch(2, r.cx(), r.cy(), 10_040);
    }

    fn tap_setting(engine: &mut LauncherEngine, id: i32) {
        let (items, _) = engine.compute_settings_layout();
        let mut r = items.iter().find(|i| i.id == id).expect("setting not in layout").rect;
        r.y -= engine.overlay_scroll.scroll_y;
        tap(engine, r);
    }

    fn app(pkg: &str, label: &str) -> InstalledApp {
        InstalledApp {
            package_name: pkg.into(),
            label: label.into(),
            is_system: false,
        }
    }

    #[test]
    fn test_controls_sit_on_driver_side_and_never_overlap() {
        for (w, h, d) in SCREENS {
            for driver_right in [true, false] {
                let l = layout::Layout::compute(
                    w,
                    h,
                    d,
                    layout::LayoutOptions { driver_right, wallpaper: false },
                );
                let ctx = format!("{w}x{h} right={driver_right}");
                let page1 = [l.media_card, l.info_card, l.speed_card, l.home_dock_bg];
                let page2 = [l.map_card, l.drive_info_card, l.drive_speed_card, l.heading_card, l.map_launch_btn];
                let media = [
                    l.album_art, l.media_progress, l.media_prev_btn, l.media_play_btn, l.media_next_btn, l.media_open_btn,
                ];
                for group in [&page1[..], &page2[..], &media[..]] {
                    for (i, a) in group.iter().enumerate() {
                        assert!(a.w > 0.0 && a.h > 0.0, "{ctx}: empty rect {i}");
                        for b in &group[i + 1..] {
                            let apart = a.right() <= b.x + 0.5
                                || b.right() <= a.x + 0.5
                                || a.bottom() <= b.y + 0.5
                                || b.bottom() <= a.y + 0.5;
                            assert!(apart, "{ctx}: {a:?} overlaps {b:?}");
                        }
                    }
                }
                for r in page1.iter().chain(&page2) {
                    let v = l.page_viewport;
                    assert!(r.x >= v.x - 0.5 && r.right() <= v.right() + 0.5, "{ctx}: {r:?}");
                    assert!(r.y >= v.y - 0.5 && r.bottom() <= v.bottom() + 0.5, "{ctx}: {r:?}");
                }
                for r in media {
                    let c = l.media_card;
                    assert!(r.x >= c.x && r.right() <= c.right(), "{ctx}: {r:?} outside media card");
                    assert!(r.y >= c.y && r.bottom() <= c.bottom(), "{ctx}: {r:?} outside media card");
                }
                // Controls are nearer to the driver than the read-only cards
                let nearer = |a: Rect, b: Rect| if driver_right { a.x > b.x } else { a.x < b.x };
                assert!(nearer(l.sidebar, l.page_viewport), "{ctx}: rail");
                assert!(nearer(l.media_card, l.speed_card), "{ctx}: media");
                assert!(nearer(l.map_launch_btn, l.map_card), "{ctx}: map button");
                assert!(nearer(l.next_page_btn, l.page_dots[0]), "{ctx}: page arrows");
                // The dock never mirrors
                assert!(l.home_slots[0].x < l.home_slots[4].x, "{ctx}: dock order");
            }
        }
    }

    #[test]
    fn test_wallpaper_skin_layout() {
        for (w, h, d) in SCREENS {
            for driver_right in [true, false] {
                let l = layout::Layout::compute(w, h, d, layout::LayoutOptions { driver_right, wallpaper: true });
                let ctx = format!("{w}x{h} right={driver_right}");
                let page1 = [l.clock_area, l.info_card, l.shortcut_card, l.speed_card, l.media_card, l.volume.card];
                let page2 = [
                    l.map_card, l.drive_info_card, l.drive_speed_card, l.heading_card, l.drive_volume.card, l.map_launch_btn,
                ];
                let bar = [l.page_dots[0], l.page_dots[1], l.home_dock_bg, l.sidebar];
                let editing_bar = [l.done_edit_btn, l.home_dock_bg, l.sidebar];
                let media = [
                    l.album_art, l.media_progress, l.media_prev_btn, l.media_play_btn, l.media_next_btn, l.media_open_btn,
                ];
                let shortcuts = [l.shortcut_auto, l.shortcut_map];
                let volume = [l.volume.minus, l.volume.plus];
                let volume2 = [l.drive_volume.minus, l.drive_volume.plus];
                let groups: [(&[Rect], Rect); 8] = [
                    (&page1, l.page_viewport),
                    (&page2, l.page_viewport),
                    (&bar, l.bottom_bar),
                    (&editing_bar, l.bottom_bar),
                    (&media, l.media_card),
                    (&shortcuts, l.shortcut_card),
                    (&volume, l.volume.card),
                    (&volume2, l.drive_volume.card),
                ];
                for (group, outer) in groups {
                    for (i, a) in group.iter().enumerate() {
                        assert!(a.w > 0.0 && a.h > 0.0, "{ctx}: empty rect {i}");
                        assert!(
                            a.x >= outer.x - 0.5
                                && a.right() <= outer.right() + 0.5
                                && a.y >= outer.y - 0.5
                                && a.bottom() <= outer.bottom() + 0.5,
                            "{ctx}: {a:?} outside {outer:?}"
                        );
                        for b in &group[i + 1..] {
                            let apart = a.right() <= b.x + 0.5
                                || b.right() <= a.x + 0.5
                                || a.bottom() <= b.y + 0.5
                                || b.bottom() <= a.y + 0.5;
                            assert!(apart, "{ctx}: {a:?} overlaps {b:?}");
                        }
                    }
                }
                let nearer = |a: Rect, b: Rect| if driver_right { a.x > b.x } else { a.x < b.x };
                assert!(nearer(l.volume.card, l.media_card) && nearer(l.media_card, l.speed_card), "{ctx}: cards");
                assert!(nearer(l.sidebar, l.home_dock_bg), "{ctx}: system buttons");
                assert!(l.home_slots[0].x < l.home_slots[4].x, "{ctx}: dock order");
                assert!(l.modal_panel.bottom() <= l.bottom_bar.y, "{ctx}: panel covers the bar");
            }
        }
    }

    #[test]
    fn test_wallpaper_skin_switch_and_taps() {
        use state::action_kind as k;
        let mut engine = LauncherEngine::new(String::new());
        engine.resize(1280.0, 800.0, 1.0);
        engine.config.bg_mode = BgMode::CarbonFiber;
        while engine.pop_action().is_some() {}

        engine.open_overlay(Overlay::Settings);
        tap_setting(&mut engine, state::settings_id::VOLUME_LOCK);
        assert_eq!(engine.pop_action().unwrap().kind, k::EDIT_VOLUME_LOCK);
        assert_eq!(engine.overlay, Overlay::Settings, "the settings stay open to show the new value");
        tap_setting(&mut engine, state::settings_id::SKIN);
        assert!(engine.config.wallpaper_skin);
        assert_eq!(engine.pop_action().unwrap().kind, k::REBUILD_BG);
        assert_eq!(engine.pop_action().unwrap().kind, k::USE_BUILTIN_WALLPAPER, "no picture chosen yet");
        engine.set_custom_bg_image("/p.jpg".into());
        engine.open_overlay(Overlay::Settings);
        tap_setting(&mut engine, state::settings_id::SWATCH_BASE + 1);
        while engine.pop_action().is_some() {}
        assert_eq!(engine.config.bg_mode, BgMode::CustomImage, "a swatch keeps the picture");
        let saved = LauncherConfig::deserialize(&engine.config.serialize());
        assert!(saved.wallpaper_skin);
        assert_eq!(saved.bg_image_path, "/p.jpg");
        assert_eq!(saved.card_color, state::SOLID_COLOR_SWATCHES[1]);
        assert_eq!(saved.other_bg.mode, BgMode::CarbonFiber);
        engine.overlay = Overlay::None;

        let l = engine.layout.clone();
        for (r, kind) in [
            (l.volume.plus, k::VOLUME_UP),
            (l.volume.minus, k::VOLUME_DOWN),
            (l.shortcut_auto, k::OPEN_ANDROID_AUTO),
            (l.shortcut_map, k::LAUNCH_MAP),
            (l.media_play_btn, k::MEDIA_PLAY_PAUSE),
            (l.info_card, k::REFRESH_WEATHER),
        ] {
            tap(&mut engine, r);
            assert_eq!(engine.pop_action().map(|a| a.kind), Some(kind));
            assert!(engine.pop_action().is_none());
        }

        // The dock works and swipes on page 2 as well
        engine.config.home_slots[DOCK_COLS] = Some(AppSlot::new("com.syu.radio", "Radio"));
        engine.pager.jump_immediate(1);
        let (x, y) = (l.home_slots[0].cx(), l.home_slots[0].cy());
        engine.on_touch(0, x, y, 100);
        engine.on_touch(1, x - 40.0, y, 140);
        engine.on_touch(1, x - 140.0, y, 180);
        engine.on_touch(2, x - 140.0, y, 200);
        assert_eq!(engine.dock_pager.target_page, 1);
        tap(&mut engine, l.home_slots[0]);
        assert_eq!(engine.pop_action().unwrap().arg, "com.syu.radio");
        tap(&mut engine, l.drive_volume.plus);
        assert_eq!(engine.pop_action().unwrap().kind, k::VOLUME_UP);
        tap(&mut engine, l.page_dots[0]);
        assert_eq!(engine.pager.target_page, 0);

        // The bar's app button still toggles the drawer while it is open
        for expected in [Overlay::AppDrawer, Overlay::None] {
            tap(&mut engine, l.sidebar_items[2]);
            assert_eq!(engine.overlay, expected);
        }

        // Switching back restores the old background and layout
        engine.open_overlay(Overlay::Settings);
        tap_setting(&mut engine, state::settings_id::SKIN);
        assert_eq!(engine.config.bg_mode, BgMode::CarbonFiber);
        assert!(!engine.layout.volume.card.contains(640.0, 400.0));
        assert_eq!(engine.pop_action().unwrap().kind, k::REBUILD_BG);
        tap_setting(&mut engine, state::settings_id::SWATCH_BASE + 3);
        assert_eq!(engine.config.bg_mode, BgMode::SolidColor, "the glass skin still colours its background");
        assert_eq!(engine.config.card_color, state::SOLID_COLOR_SWATCHES[1]);
    }

    #[test]
    fn test_dock_buttons_and_page2_map() {
        let mut engine = LauncherEngine::new(String::new());
        engine.resize(1280.0, 720.0, 1.5);
        engine.set_installed_apps(vec![
            app("com.syu.radio", "Radio"),
            app("com.spotify.music", "Spotify"),
            app("com.syu.eq", "EQ"),
            app("com.waze", "Waze"),
        ]);
        while engine.pop_action().is_some() {}
        let labels: Vec<&str> =
            engine.config.home_slots[DOCK_COLS..].iter().flatten().map(|s| s.label.as_str()).collect();
        assert_eq!(labels, ["วิทยุ", "เพลง USB", "แผนที่", "เสียงของจอ", "ตั้งค่า"]);

        let slots = engine.layout.home_slots;
        engine.dock_pager.jump_immediate(1);
        tap(&mut engine, slots[0]);
        assert_eq!(engine.pop_action().unwrap().arg, "com.syu.radio");
        // Spotify is not the USB player, so the button asks which app to use
        tap(&mut engine, slots[1]);
        assert_eq!(engine.overlay, Overlay::AppPicker(PickerTarget::HomeSlot(DOCK_COLS + 1)));
        engine.overlay = Overlay::None;
        tap(&mut engine, slots[2]);
        let act = engine.pop_action().unwrap();
        assert_eq!((act.kind, act.arg.as_str()), (state::action_kind::LAUNCH_MAP, "com.waze"));
        tap(&mut engine, slots[3]);
        let act = engine.pop_action().unwrap();
        assert_eq!((act.kind, act.arg.as_str()), (state::action_kind::LAUNCH_DSP, "com.syu.eq"));
        tap(&mut engine, slots[4]);
        assert_eq!(engine.overlay, Overlay::Settings);
        engine.overlay = Overlay::None;

        // Page 2 is the last page and never opens anything by itself
        engine.pager.snap_to(2);
        assert_eq!(engine.pager.target_page, 1);
        for _ in 0..100 {
            engine.tick(0.02, 1000);
        }
        assert!(engine.pager.is_settled());
        assert!(engine.pop_action().is_none());
        let btn = engine.layout.map_launch_btn;
        tap(&mut engine, btn);
        assert_eq!(engine.pop_action().unwrap().kind, state::action_kind::LAUNCH_MAP);
    }

    #[test]
    fn test_driver_side_setting_moves_controls_and_persists() {
        let mut engine = LauncherEngine::new(String::new());
        engine.resize(1280.0, 720.0, 1.5);
        assert!(engine.layout.sidebar.x > 1000.0);
        engine.open_overlay(Overlay::Settings);
        tap_setting(&mut engine, state::settings_id::DRIVER_SIDE);
        assert_eq!(engine.layout.sidebar.x, 0.0);
        assert_eq!(engine.overlay, Overlay::Settings, "Settings stays open so the change is visible");
        assert!(!LauncherConfig::deserialize(&engine.config.serialize()).driver_right);
        tap_setting(&mut engine, state::settings_id::DRIVER_SIDE);
        assert!(engine.layout.sidebar.x > 1000.0);
        assert!(LauncherConfig::deserialize(&engine.config.serialize()).driver_right);
    }

    #[test]
    fn test_old_7_slot_config_migrates_once() {
        let old = "initialized=1\nbg_mode=1\nuse_24h=0\neq_bands=1,2,3\nauto_launch_dsp=1\n\
                   home_0=internal://carplay||Apple CarPlay\nhome_6=internal://settings||Settings\n";
        let mut engine = LauncherEngine::new(String::new());
        engine.config = LauncherConfig::deserialize(old);
        assert!(engine.config.driver_right);
        engine.set_installed_apps(vec![]);
        assert_eq!(engine.config.home_slots[DOCK_COLS + 4].as_ref().unwrap().label, "ตั้งค่า");
        assert_eq!(engine.config.bg_mode, BgMode::MidnightBlue, "other settings survive");
        assert!(!engine.config.use_24h);

        // The user's own dock is left alone from then on
        engine.config.home_slots[0] = Some(AppSlot::new("com.my.app", "Mine"));
        engine.config = LauncherConfig::deserialize(&engine.config.serialize());
        engine.set_installed_apps(vec![]);
        assert_eq!(engine.config.home_slots[0].as_ref().unwrap().package_name, "com.my.app");
    }

    fn swipe(engine: &mut LauncherEngine, from: (f32, f32), to: (f32, f32)) {
        engine.on_touch(0, from.0, from.1, 20_000);
        for i in 1..=5 {
            let f = i as f32 / 5.0;
            let (x, y) = (from.0 + (to.0 - from.0) * f, from.1 + (to.1 - from.1) * f);
            engine.on_touch(1, x, y, 20_000 + i * 16);
        }
        engine.on_touch(2, to.0, to.1, 20_090);
        for i in 0..100 {
            engine.tick(0.02, 20_100 + i * 20);
        }
    }

    #[test]
    fn test_dock_swipes_between_shortcuts_and_main_row() {
        for &(w, h, d) in &SCREENS {
            let mut engine = LauncherEngine::new(String::new());
            engine.resize(w, h, d);
            engine.set_installed_apps(vec![app("com.waze", "Waze")]);
            while engine.pop_action().is_some() {}
            let dock = engine.layout.home_dock_bg;
            let first = engine.layout.home_slots[0];
            let last = engine.layout.home_slots[4];

            // Shortcut row comes first; an empty button asks for an app and then opens it
            tap(&mut engine, first);
            assert_eq!(engine.overlay, Overlay::AppPicker(PickerTarget::HomeSlot(0)));
            engine.overlay = Overlay::None;
            engine.config.home_slots[0] = Some(AppSlot::new("com.waze", "Waze"));
            tap(&mut engine, first);
            assert_eq!(engine.pop_action().unwrap().arg, "com.waze");

            // Swiping left shows the main row without pressing anything, and stops there
            let left = ((dock.cx() + dock.w * 0.2, dock.cy()), (dock.cx() - dock.w * 0.2, dock.cy()));
            for _ in 0..2 {
                swipe(&mut engine, left.0, left.1);
                assert_eq!((engine.dock_pager.target_page, engine.pager.target_page), (1, 0));
                assert!(engine.dock_pager.is_settled());
                assert!(engine.pop_action().is_none());
            }
            tap(&mut engine, last);
            assert_eq!(engine.overlay, Overlay::Settings);
            engine.overlay = Overlay::None;

            // Up or down does nothing, not even press the button under the finger
            swipe(&mut engine, (last.cx(), dock.bottom() - 4.0), (last.cx(), dock.y + 4.0));
            assert_eq!((engine.dock_pager.target_page, engine.overlay), (1, Overlay::None));
            assert!(engine.pop_action().is_none());

            swipe(&mut engine, left.1, left.0);
            assert_eq!((engine.dock_pager.target_page, engine.pager.target_page), (0, 0));

            // Sideways above the dock changes page, and Home returns to the shortcut row
            engine.dock_pager.jump_immediate(1);
            let above = dock.y - h * 0.2;
            swipe(&mut engine, (w * 0.6, above), (w * 0.3, above));
            assert_eq!((engine.pager.target_page, engine.dock_pager.target_page), (1, 1));
            engine.on_home_pressed();
            assert_eq!((engine.pager.target_page, engine.dock_pager.target_page), (0, 0));
        }
    }

    #[test]
    fn test_one_row_dock_moves_to_main_row_and_reset_keeps_shortcuts() {
        let old = "initialized=1\ndock_version=2\nhome_0=com.my.radio||วิทยุ\nhome_4=internal://settings||ตั้งค่า\n";
        let mut cfg = LauncherConfig::deserialize(old);
        for _ in 0..2 {
            assert!(cfg.home_slots[..DOCK_COLS].iter().all(|s| s.is_none()));
            assert_eq!(cfg.home_slots[DOCK_COLS].as_ref().unwrap().package_name, "com.my.radio");
            assert_eq!(cfg.home_slots[DOCK_COLS + 4].as_ref().unwrap().label, "ตั้งค่า");
            cfg = LauncherConfig::deserialize(&cfg.serialize());
        }

        let mut engine = LauncherEngine::new(String::new());
        engine.resize(1024.0, 600.0, 1.0);
        engine.config = cfg;
        engine.set_installed_apps(vec![]);
        engine.config.home_slots[2] = Some(AppSlot::new("com.my.app", "Mine"));
        engine.config.home_slots[DOCK_COLS + 5] = Some(AppSlot::new("com.my.sixth", "Sixth"));
        engine.open_overlay(Overlay::Settings);
        tap_setting(&mut engine, state::settings_id::RESET_GRIDS);
        assert_eq!(engine.config.home_slots[DOCK_COLS + 5].as_ref().unwrap().package_name, "com.my.sixth");
        assert_eq!(engine.config.home_slots[2].as_ref().unwrap().package_name, "com.my.app");
        assert_eq!(engine.config.home_slots[DOCK_COLS].as_ref().unwrap().package_name, "internal://radio");
    }

    #[test]
    fn test_deleted_built_in_buttons_can_be_picked_again() {
        let mut engine = LauncherEngine::new(String::new());
        engine.resize(1280.0, 800.0, 1.0);
        engine.set_installed_apps(vec![app("com.nwd.radio", "Radio")]);
        let want = ["com.nwd.radio", "internal://usb_music", "internal://map", "internal://sound", "internal://settings"];
        for (i, pkg) in want.iter().enumerate() {
            let slot = DOCK_COLS + i;
            engine.config.home_slots[slot] = None;
            engine.open_overlay(Overlay::AppPicker(PickerTarget::HomeSlot(slot)));
            let (c, cols) = (engine.layout.modal_content, engine.app_grid_cols());
            let (cw, ch, idx) = (c.w / cols as f32, engine.app_grid_cell_height(), i + 1);
            tap(&mut engine, Rect::new(c.x + cw * (idx % cols) as f32, c.y + ch * (idx / cols) as f32, cw, ch));
            assert_eq!(engine.config.home_slots[slot].as_ref().unwrap().package_name, *pkg);
            assert_eq!(engine.overlay, Overlay::None);
        }
    }

    #[test]
    fn test_five_button_rows_become_six() {
        let old = "initialized=1\ndock_version=3\nhome_0=a||A\nhome_4=e||E\nhome_5=com.my.radio||วิทยุ\nhome_9=internal://settings||ตั้งค่า\n";
        let mut cfg = LauncherConfig::deserialize(old);
        for _ in 0..2 {
            let filled: Vec<(usize, &str)> =
                cfg.home_slots.iter().enumerate().filter_map(|(i, s)| Some((i, s.as_ref()?.package_name.as_str()))).collect();
            assert_eq!(filled, [(0, "a"), (4, "e"), (6, "com.my.radio"), (10, "internal://settings")]);
            cfg = LauncherConfig::deserialize(&cfg.serialize());
        }
    }

    #[test]
    fn test_first_launch_default_is_pure_black() {
        let cfg = LauncherConfig::default();
        assert_eq!(cfg.bg_mode, BgMode::PureBlack);
        assert_eq!(cfg.bg_solid_color, 0xFF000000);
        assert!(cfg.driver_right, "Thailand drives on the left, wheel on the right");
    }

    #[test]
    fn test_dock_slot_limit() {
        let mut cfg = LauncherConfig::default();
        for i in 0..MAX_HOME_SLOTS {
            let res = cfg.add_to_first_empty_home_slot(AppSlot::new(
                format!("com.test.app{}", i),
                format!("App {}", i),
            ));
            assert_eq!(res, Ok(i));
        }
        assert_eq!(cfg.home_slot_count(), MAX_HOME_SLOTS);
        // One app too many MUST be rejected!
        let overflow = cfg.add_to_first_empty_home_slot(AppSlot::new("com.test.overflow", "Overflow"));
        assert!(overflow.is_err());

        // Removing slot 2 opens exactly 1 slot and allows adding 1 app back into slot 2
        cfg.set_home_slot(2, None).unwrap();
        assert_eq!(cfg.home_slot_count(), MAX_HOME_SLOTS - 1);
        let added = cfg.add_to_first_empty_home_slot(AppSlot::new("com.test.new", "New App"));
        assert_eq!(added, Ok(2));
        assert_eq!(cfg.home_slot_count(), MAX_HOME_SLOTS);
    }

    #[test]
    fn test_config_roundtrip_with_thai_utf8() {
        let mut cfg = LauncherConfig::default();
        cfg.bg_mode = BgMode::MidnightBlue;
        cfg.dsp_package = "com.syu.eq".to_string();
        cfg.dsp_label = "ปรับเสียง DSP".to_string();
        cfg.home_slots[0] = Some(AppSlot::new("com.google.android.apps.maps", "แผนที่ Google"));
        let raw = cfg.serialize();
        let parsed = LauncherConfig::deserialize(&raw);
        assert_eq!(parsed.bg_mode, BgMode::MidnightBlue);
        assert_eq!(parsed.dsp_package, "com.syu.eq");
        assert_eq!(parsed.dsp_label, "ปรับเสียง DSP");
        assert_eq!(
            parsed.home_slots[0].as_ref().unwrap().label,
            "แผนที่ Google"
        );
    }

    #[test]
    fn test_dsp_and_map_auto_detection() {
        let apps = vec![
            InstalledApp {
                package_name: "com.android.settings".into(),
                label: "Settings".into(),
                is_system: true,
            },
            InstalledApp {
                package_name: "com.syu.eq".into(),
                label: "Equalizer".into(),
                is_system: true,
            },
            InstalledApp {
                package_name: "com.google.android.apps.maps".into(),
                label: "Maps".into(),
                is_system: false,
            },
            InstalledApp {
                package_name: "com.spotify.music".into(),
                label: "Spotify".into(),
                is_system: false,
            },
        ];
        assert_eq!(detect_best_dsp_app(&apps).unwrap().package_name, "com.syu.eq");
        assert_eq!(
            detect_best_map_app(&apps).unwrap().package_name,
            "com.google.android.apps.maps"
        );
    }

    #[test]
    fn test_bg_renderer_pure_black_and_beams() {
        let mut rgba = vec![42u8; 64 * 32 * 4];
        bg_render::render_bg_rgba8888(&mut rgba, 64, 32, 64 * 4, BgMode::PureBlack, 0xFF000000);
        assert_eq!(rgba[0], 0);
        assert_eq!(rgba[1], 0);
        assert_eq!(rgba[2], 0);
        assert_eq!(rgba[3], 255);

        bg_render::render_bg_rgba8888(&mut rgba, 64, 32, 64 * 4, BgMode::MidnightBlue, 0);
        // Should have visible blue channel luminosity
        let max_b = rgba.chunks_exact(4).map(|p| p[2]).max().unwrap_or(0);
        assert!(max_b > 80);
    }

    #[test]
    fn test_rail_button_actions() {
        let mut engine = LauncherEngine::new(String::new());
        engine.resize(1575.0, 836.0, 2.0);
        while engine.pop_action().is_some() {}

        // Tap rail[3] (Screen Off) -> activates blackout mode & emits SET_SCREEN_OFF("1")
        let r0 = engine.layout.sidebar_items[3];
        engine.on_touch(0, r0.cx(), r0.cy(), 100);
        engine.on_touch(2, r0.cx(), r0.cy(), 150);
        assert!(engine.screen_off, "Expected screen_off to be active");
        let off_act = engine.pop_action().expect("Expected SET_SCREEN_OFF action");
        assert_eq!(off_act.kind, state::action_kind::SET_SCREEN_OFF);
        assert_eq!(off_act.arg, "1");

        // Touching directly over Home slot 0 while screen is off MUST wake cleanly
        // WITHOUT launching the slot or opening any overlay!
        let s0 = engine.layout.home_slots[0];
        engine.on_touch(0, s0.cx(), s0.cy(), 200);
        engine.on_touch(2, s0.cx(), s0.cy(), 250);
        assert!(!engine.screen_off, "Expected tap to wake screen");
        assert_eq!(engine.overlay, Overlay::None);
        let wake_act = engine.pop_action().expect("Expected wake SET_SCREEN_OFF action");
        assert_eq!(wake_act.kind, state::action_kind::SET_SCREEN_OFF);
        assert_eq!(wake_act.arg, "0");
        assert!(engine.pop_action().is_none(), "Wake tap must not trigger underlying dock slot");

        // Tap rail[2] (App Drawer) -> opens AppDrawer overlay
        let r2 = engine.layout.sidebar_items[2];
        engine.on_touch(0, r2.cx(), r2.cy(), 300);
        engine.on_touch(2, r2.cx(), r2.cy(), 350);
        assert_eq!(engine.overlay, Overlay::AppDrawer);

        // Reboot sits clear of the close button and only asks Java, keeping the drawer open
        let rb = engine.layout.app_reboot_btn;
        assert!(rb.right() < engine.layout.modal_close_btn.x);
        assert!(rb.bottom() <= engine.layout.modal_content.y);
        engine.on_touch(0, rb.cx(), rb.cy(), 360);
        engine.on_touch(2, rb.cx(), rb.cy(), 380);
        assert_eq!(engine.pop_action().expect("Expected REBOOT action").kind, state::action_kind::REBOOT);
        assert_eq!(engine.overlay, Overlay::AppDrawer);

        // A second tap closes it again
        tap(&mut engine, r2);
        assert_eq!(engine.overlay, Overlay::None);

        // Volume + and - are the two top buttons
        for (i, kind) in [(0, state::action_kind::VOLUME_UP), (1, state::action_kind::VOLUME_DOWN)] {
            let r = engine.layout.sidebar_items[i];
            tap(&mut engine, r);
            assert_eq!(engine.pop_action().unwrap().kind, kind);
        }

    }

    #[test]
    fn test_media_progress_scrub_and_replay_seek() {
        let mut engine = LauncherEngine::new(String::new());
        engine.resize(1575.0, 836.0, 2.0);
        engine.media.duration_ms = 200_000;
        engine.media.position_ms = 100_000;
        engine.media.progress = 0.5;
        engine.media.is_playing = true;
        while engine.pop_action().is_some() {}

        let bar = engine.layout.media_progress;
        // 1. Tap at 75% of the scrub bar -> jumps to ~150s without opening media app or swiping page
        let x75 = bar.x + bar.w * 0.75;
        engine.on_touch(0, x75, bar.cy(), 100);
        assert!(engine.is_media_seeking());
        assert!((engine.media.progress - 0.75).abs() < 0.02);
        engine.on_touch(2, x75, bar.cy(), 140);
        assert!(!engine.is_media_seeking());
        let act = engine.pop_action().expect("Expected MEDIA_SEEK action");
        assert_eq!(act.kind, state::action_kind::MEDIA_SEEK);
        let seek_ms: i64 = act.arg.parse().expect("seek arg should be integer ms");
        assert!((seek_ms - 150_000).abs() < 2_000, "got seek_ms={}", seek_ms);
        assert!(engine.pop_action().is_none(), "Scrub tap must not also emit OPEN_MEDIA_APP");
        assert_eq!(engine.pager.scroll_x, 0.0);

        // 2. Drag back to the left edge (replay from 0:00) without swiping pages
        engine.on_touch(0, x75, bar.cy(), 200);
        engine.on_touch(1, bar.x, bar.cy(), 240);
        assert_eq!(engine.media.position_ms, 0);
        assert_eq!(engine.pager.scroll_x, 0.0, "Dragging seek bar must not drag pager");
        engine.on_touch(2, bar.x, bar.cy(), 280);
        let replay = engine.pop_action().expect("Expected replay MEDIA_SEEK action");
        assert_eq!(replay.kind, state::action_kind::MEDIA_SEEK);
        assert_eq!(replay.arg, "0");
    }

    #[test]
    fn test_app_grid_proportional_across_automotive_screens() {
        for &(w, h, d) in &[
            (1024.0_f32, 600.0_f32, 1.0_f32),
            (1280.0, 720.0, 1.5),
            (1575.0, 836.0, 2.0),
            (1920.0, 1080.0, 2.0),
            (2000.0, 1200.0, 2.0),
            (2400.0, 1080.0, 2.5),
            (1920.0, 720.0, 1.5),
        ] {
            let mut engine = LauncherEngine::new(String::new());
            engine.resize(w, h, d);
            let cols = engine.app_grid_cols();
            let cell_h = engine.app_grid_cell_height();
            let cell_w = engine.layout.modal_content.w / cols as f32;
            let visible_rows = engine.layout.modal_content.h / cell_h;
            let cell_aspect = cell_w / cell_h;

            assert!((4..=7).contains(&cols), "{}x{}: cols={}", w, h, cols);
            assert!(
                (2.9..=3.4).contains(&visible_rows),
                "{}x{}: visible_rows={} should stay near 3.15 (cell_h={}, modal_h={})",
                w,
                h,
                visible_rows,
                cell_h,
                engine.layout.modal_content.h
            );
            assert!(
                (1.00..=1.40).contains(&cell_aspect),
                "{}x{}: cell_aspect={} should stay balanced near square (cell_w={}, cell_h={})",
                w,
                h,
                cell_aspect,
                cell_w,
                cell_h
            );
        }
    }

    #[test]
    fn test_media_open_app_only_on_art_or_open_button() {
        for &(w, h, d) in &[
            (1024.0_f32, 600.0_f32, 1.0_f32),
            (1575.0, 836.0, 2.0),
            (2400.0, 1080.0, 2.5),
        ] {
            let mut engine = LauncherEngine::new(String::new());
            engine.resize(w, h, d);
            engine.media.package_name = "com.spotify.music".to_string();
            engine.media.title = "Test Song".to_string();
            engine.media.duration_ms = 180_000;
            engine.media.is_playing = true;
            while engine.pop_action().is_some() {}

            let card = engine.layout.media_card;
            let art = engine.layout.album_art;
            let prog = engine.layout.media_progress;
            let prev = engine.layout.media_prev_btn;
            let play = engine.layout.media_play_btn;
            let next = engine.layout.media_next_btn;

            // 1. Tapping album art opens the active music app
            engine.on_touch(0, art.cx(), art.cy(), 100);
            engine.on_touch(2, art.cx(), art.cy(), 140);
            let act = engine.pop_action().expect("Expected OPEN_MEDIA_APP on album art tap");
            assert_eq!(act.kind, state::action_kind::OPEN_MEDIA_APP);
            assert_eq!(act.arg, "com.spotify.music");
            assert!(engine.pop_action().is_none());

            // The open button has its own action, including just outside it in the card corner
            let open = engine.layout.media_open_btn;
            for (x, y) in [(open.cx(), open.cy()), (open.right() + 2.0, open.y - 2.0)] {
                engine.on_touch(0, x, y, 160);
                engine.on_touch(2, x, y, 180);
                assert_eq!(engine.pop_action().unwrap().kind, state::action_kind::OPEN_PLAYER);
            }

            // 2. Tapping song title / metadata region inside media_card must NOT open music app
            let title_x = prog.cx();
            let title_y = card.y + card.h * 0.30;
            assert!(card.contains(title_x, title_y) && !art.contains(title_x, title_y));
            engine.on_touch(0, title_x, title_y, 200);
            engine.on_touch(2, title_x, title_y, 240);
            assert!(
                engine.pop_action().is_none(),
                "{}x{}: tapping title/metadata inside media_card must not emit OPEN_MEDIA_APP",
                w,
                h
            );

            // 3. Tapping empty space below album art inside media_card must NOT open music app
            let below_art_x = art.cx();
            let below_art_y = (art.bottom() + prev.y) * 0.5;
            assert!(card.contains(below_art_x, below_art_y) && !art.contains(below_art_x, below_art_y));
            engine.on_touch(0, below_art_x, below_art_y, 300);
            engine.on_touch(2, below_art_x, below_art_y, 340);
            assert!(
                engine.pop_action().is_none(),
                "{}x{}: tapping space below album art must not emit OPEN_MEDIA_APP",
                w,
                h
            );

            // 4. Tapping gap between Prev and Play buttons must NOT open music app
            let gap_x = (prev.right() + play.x) * 0.5;
            let gap_y = play.cy();
            assert!(card.contains(gap_x, gap_y) && !prev.contains(gap_x, gap_y) && !play.contains(gap_x, gap_y));
            engine.on_touch(0, gap_x, gap_y, 400);
            engine.on_touch(2, gap_x, gap_y, 440);
            assert!(
                engine.pop_action().is_none(),
                "{}x{}: tapping empty gap between transport buttons must not emit OPEN_MEDIA_APP",
                w,
                h
            );

            // 5. Transport buttons still work normally
            engine.on_touch(0, prev.cx(), prev.cy(), 500);
            engine.on_touch(2, prev.cx(), prev.cy(), 540);
            assert_eq!(engine.pop_action().unwrap().kind, state::action_kind::MEDIA_PREV);

            engine.on_touch(0, play.cx(), play.cy(), 600);
            engine.on_touch(2, play.cx(), play.cy(), 640);
            assert_eq!(engine.pop_action().unwrap().kind, state::action_kind::MEDIA_PLAY_PAUSE);

            engine.on_touch(0, next.cx(), next.cy(), 700);
            engine.on_touch(2, next.cx(), next.cy(), 740);
            assert_eq!(engine.pop_action().unwrap().kind, state::action_kind::MEDIA_NEXT);
        }
    }

    #[test]
    fn test_media_seek_disabled_when_no_media_playing() {
        let mut engine = LauncherEngine::new(String::new());
        engine.resize(1575.0, 836.0, 2.0);
        while engine.pop_action().is_some() {}

        let bar = engine.layout.media_progress;
        let x75 = bar.x + bar.w * 0.75;

        // 1. Idle state (No Media Playing, duration_ms == 0): touching seek bar must do nothing
        engine.on_touch(0, x75, bar.cy(), 100);
        assert!(
            !engine.is_media_seeking(),
            "Idle media card must not capture MediaSeek touch"
        );
        assert_eq!(
            engine.media.progress, 0.0,
            "Idle media progress must remain 0.0 when seek area is tapped"
        );
        engine.on_touch(2, x75, bar.cy(), 140);
        assert!(engine.pop_action().is_none());

        // 2. Swiping horizontally across the hidden idle seek bar must swipe pages normally
        engine.on_touch(0, x75, bar.cy(), 200);
        engine.on_touch(1, x75 - 120.0, bar.cy(), 240);
        assert!(
            engine.pager.scroll_x > 0.0,
            "Horizontal swipe across idle media bar should drag pager, got scroll_x={}",
            engine.pager.scroll_x
        );
        engine.on_touch(3, x75 - 120.0, bar.cy(), 260);
        engine.pager.snap_to(0);
        for _ in 0..40 {
            engine.tick(0.016, 400);
        }

        // 3. Live / unknown-duration audio (is_playing = true, duration_ms = 0): cannot seek
        engine.media.is_playing = true;
        engine.media.duration_ms = 0;
        engine.media.progress = 0.0;
        engine.on_touch(0, x75, bar.cy(), 500);
        assert!(!engine.is_media_seeking(), "Unknown-duration media must not capture MediaSeek");
        assert_eq!(engine.media.progress, 0.0);
        engine.on_touch(2, x75, bar.cy(), 540);
        assert!(engine.pop_action().is_none());

        // A paused phone track (Bluetooth, no package) keeps its time and bar
        engine.media.is_playing = false;
        engine.media.package_name = String::new();
        engine.media.duration_ms = 197_000;
        assert!(engine.can_seek_media(), "Paused phone track should keep its time");

        // 4. Active paused track with real duration (e.g. Spotify paused at 1:24 / 3:45) CAN still seek/replay
        engine.media.is_playing = false;
        engine.media.package_name = "com.spotify.music".to_string();
        engine.media.duration_ms = 225_000;
        engine.media.position_ms = 84_000;
        engine.media.progress = 84.0 / 225.0;
        engine.on_touch(0, bar.x, bar.cy(), 600);
        assert!(engine.is_media_seeking(), "Paused track with duration should allow replay seek");
        engine.on_touch(2, bar.x, bar.cy(), 640);
        let replay = engine.pop_action().expect("Expected MEDIA_SEEK replay action");
        assert_eq!(replay.kind, state::action_kind::MEDIA_SEEK);
        assert_eq!(replay.arg, "0");
    }

    #[test]
    fn test_settings_layout_proportional_and_non_overlapping() {
        for &(w, h, d) in &[
            (1024.0_f32, 600.0_f32, 1.0_f32),
            (1280.0, 720.0, 1.5),
            (1575.0, 836.0, 2.0),
            (1920.0, 1080.0, 2.0),
            (2000.0, 1200.0, 2.0),
            (2400.0, 1080.0, 2.5),
        ] {
            let mut engine = LauncherEngine::new(String::new());
            engine.resize(w, h, d);
            let c = engine.layout.modal_content;
            let (items, total_h) = engine.compute_settings_layout();
            assert_eq!(items.len(), 26, "{}x{}: expected 26 settings controls", w, h);

            // Must fill modal_content cleanly (~88%-100% of modal height) with zero giant bottom dead void!
            let fill_ratio = total_h / c.h;
            assert!(
                (0.88..=1.02).contains(&fill_ratio),
                "{}x{}: settings fill_ratio={} should fill modal cleanly (total_h={}, c.h={})",
                w,
                h,
                fill_ratio,
                total_h,
                c.h
            );

            // Generous clearance above Section 1, Section 2, and Section 3 for section headers (zero overlap!)
            let bg0 = items.iter().find(|i| i.id == state::settings_id::BG_BLACK).unwrap().rect;
            let sw0 = items.iter().find(|i| i.id == state::settings_id::SWATCH_BASE).unwrap().rect;
            let side = items.iter().find(|i| i.id == state::settings_id::DRIVER_SIDE).unwrap().rect;
            let wifi = items.iter().find(|i| i.id == state::settings_id::WIFI_SETTINGS).unwrap().rect;
            let edit_home = items.iter().find(|i| i.id == state::settings_id::EDIT_HOME_GRID).unwrap().rect;

            assert!(bg0.y - c.y >= c.h * 0.05, "{}x{}: section 1 header gap too tight", w, h);
            assert!(side.y - sw0.bottom() >= c.h * 0.075, "{}x{}: section 2 header gap too tight", w, h);
            assert!(edit_home.y - wifi.bottom() >= c.h * 0.075, "{}x{}: section 3 header gap too tight", w, h);
            assert!(bg0.h >= c.h * 0.16, "{}x{}: theme card height {} crushed on high-res", w, h, bg0.h);
            assert!(side.h >= c.h * 0.085, "{}x{}: action row height {} crushed on high-res", w, h, side.h);

            // Pairwise zero-overlap check across all controls
            for i in 0..items.len() {
                let a = items[i].rect;
                assert!(a.x >= c.x - 0.5 && a.right() <= c.right() + 0.5);
                for j in (i + 1)..items.len() {
                    let b = items[j].rect;
                    let overlap = a.x < b.right() - 0.5
                        && a.right() > b.x + 0.5
                        && a.y < b.bottom() - 0.5
                        && a.bottom() > b.y + 0.5;
                    assert!(!overlap, "{}x{}: settings items {} and {} overlap", w, h, items[i].id, items[j].id);
                }
            }
        }
    }

    #[test]
    fn test_bluetooth_telemetry_real_battery_and_signal_state() {
        let mut engine = LauncherEngine::new(String::new());
        // Default disconnected -> unknown (-1) for both battery and signal
        assert!(!engine.bluetooth.connected);
        assert_eq!(engine.bluetooth.battery_pct, -1);
        assert_eq!(engine.bluetooth.signal_bars, -1);

        // Connected device reporting 85% battery and 3/4 signal bars
        engine.update_bluetooth(true, true, "Tronsmart Bang".to_string(), 85, 3);
        assert!(engine.bluetooth.connected);
        assert_eq!(engine.bluetooth.device_name, "Tronsmart Bang");
        assert_eq!(engine.bluetooth.battery_pct, 85);
        assert_eq!(engine.bluetooth.signal_bars, 3);

        // Out-of-range positive values clamp cleanly to [0..100] and [0..4]
        engine.update_bluetooth(true, true, "Pixel Phone".to_string(), 140, 9);
        assert_eq!(engine.bluetooth.battery_pct, 100);
        assert_eq!(engine.bluetooth.signal_bars, 4);

        // Unknown telemetry (-1) stays -1 (never faked!)
        engine.update_bluetooth(true, true, "Classic BT".to_string(), -1, -1);
        assert_eq!(engine.bluetooth.battery_pct, -1);
        assert_eq!(engine.bluetooth.signal_bars, -1);

        // Disconnecting clears stale battery & signal back to -1
        engine.update_bluetooth(true, false, String::new(), 85, 4);
        assert!(!engine.bluetooth.connected);
        assert_eq!(engine.bluetooth.device_name, "Not Connected");
        assert_eq!(engine.bluetooth.battery_pct, -1);
        assert_eq!(engine.bluetooth.signal_bars, -1);

        // Bluetooth disabled clears connected + telemetry
        engine.update_bluetooth(false, true, String::new(), 90, 4);
        assert!(!engine.bluetooth.connected);
        assert_eq!(engine.bluetooth.device_name, "Bluetooth Off");
        assert_eq!(engine.bluetooth.battery_pct, -1);
        assert_eq!(engine.bluetooth.signal_bars, -1);
    }

    #[test]
    fn test_wifi_status_indicator_and_tap_action() {
        let mut engine = LauncherEngine::new(String::new());
        engine.resize(1575.0, 836.0, 2.0);
        while engine.pop_action().is_some() {}

        // Wi-Fi state transitions: OFF (-1), ON/Disconnected (0), Connected (1..=4 clamped)
        engine.update_wifi(false, true, 4);
        assert!(!engine.wifi.enabled);
        assert!(!engine.wifi.connected);
        assert_eq!(engine.wifi.level, -1);

        engine.update_wifi(true, false, 3);
        assert!(engine.wifi.enabled);
        assert!(!engine.wifi.connected);
        assert_eq!(engine.wifi.level, 0);

        engine.update_wifi(true, true, 3);
        assert!(engine.wifi.enabled);
        assert!(engine.wifi.connected);
        assert_eq!(engine.wifi.level, 3);

        engine.update_wifi(true, true, 9);
        assert_eq!(engine.wifi.level, 4);

        // The Wi-Fi rail icon is gone: Settings opens Android's Wi-Fi page
        engine.open_overlay(Overlay::Settings);
        tap_setting(&mut engine, state::settings_id::WIFI_SETTINGS);
        assert_eq!(engine.pop_action().unwrap().kind, state::action_kind::OPEN_WIFI);
        assert_eq!(engine.overlay, Overlay::None);
    }

    #[test]
    fn test_weather_rich_condition_classification_and_telemetry() {
        let mut engine = LauncherEngine::new(String::new());

        // Clear daytime mild -> CLEAR_DAY (0)
        engine.update_weather(27, 28, 0, true, 10, 15, 55, "Bangkok".to_string(), true);
        assert_eq!(engine.weather.condition_code, state::weather_cond::CLEAR_DAY);
        assert!(engine.weather.is_day);
        assert_eq!(engine.weather.wind_kmh, 10);
        assert_eq!(engine.weather.humidity_pct, 55);
        assert_eq!(engine.display_feels_like(), 28);

        // Clear night mild (like 20C at 21:36) -> CLEAR_NIGHT (1)
        engine.update_weather(20, 20, 0, false, 6, 10, 68, "Tambon Han Huai Sai".to_string(), true);
        assert_eq!(engine.weather.condition_code, state::weather_cond::CLEAR_NIGHT);
        assert!(!engine.weather.is_day);

        // Hot / heatwave (36C sunny or feels like 38C) -> HOT (9)
        engine.update_weather(36, 40, 0, true, 12, 18, 60, "Bangkok".to_string(), true);
        assert_eq!(engine.weather.condition_code, state::weather_cond::HOT);

        // Cold / chilly (14C clear) -> COLD (10)
        engine.update_weather(14, 13, 0, true, 8, 12, 50, "Chiang Mai".to_string(), true);
        assert_eq!(engine.weather.condition_code, state::weather_cond::COLD);

        // Strong wind / gale (34 km/h or gusts 48 km/h) -> WINDY (11)
        engine.update_weather(29, 29, 2, true, 34, 48, 62, "Phuket".to_string(), true);
        assert_eq!(engine.weather.condition_code, state::weather_cond::WINDY);

        // Fog / Mist (WMO 45) -> FOG (4)
        engine.update_weather(22, 22, 45, true, 5, 8, 92, "Mae Hong Son".to_string(), true);
        assert_eq!(engine.weather.condition_code, state::weather_cond::FOG);

        // Drizzle (WMO 53) -> DRIZZLE (5)
        engine.update_weather(25, 25, 53, true, 14, 20, 86, "Pattaya".to_string(), true);
        assert_eq!(engine.weather.condition_code, state::weather_cond::DRIZZLE);

        // Rain / heavy showers (WMO 65) -> RAIN (6), preserving wind speed for slanting drops
        engine.update_weather(26, 27, 65, true, 26, 38, 90, "Bangkok".to_string(), true);
        assert_eq!(engine.weather.condition_code, state::weather_cond::RAIN);
        assert_eq!(engine.weather.wind_kmh, 26);

        // Thunderstorm / lightning (WMO 95, 99) always takes highest priority -> THUNDERSTORM (7)
        engine.update_weather(35, 39, 95, false, 45, 70, 95, "Bangkok".to_string(), true);
        assert_eq!(engine.weather.condition_code, state::weather_cond::THUNDERSTORM);

        // Snow / ice (WMO 73) -> SNOW (8)
        engine.update_weather(-2, -6, 73, true, 16, 22, 80, "Sapporo".to_string(), true);
        assert_eq!(engine.weather.condition_code, state::weather_cond::SNOW);

        // Partly Cloudy (WMO 2) and Overcast (WMO 3)
        engine.update_weather(25, 25, 2, true, 10, 14, 60, "Bangkok".to_string(), true);
        assert_eq!(engine.weather.condition_code, state::weather_cond::PARTLY_CLOUDY);
        engine.update_weather(25, 25, 3, true, 10, 14, 65, "Bangkok".to_string(), true);
        assert_eq!(engine.weather.condition_code, state::weather_cond::OVERCAST);

        // Fahrenheit unit conversion applies to both temp and feels_like
        engine.config.use_celsius = false;
        engine.update_weather(30, 35, 0, true, 8, 12, 50, "Bangkok".to_string(), true);
        assert_eq!(engine.display_temp(), 86);
        assert_eq!(engine.display_feels_like(), 95);
    }

}
