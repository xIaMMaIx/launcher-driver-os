package com.rustcar.launcher;

import android.graphics.Bitmap;

/**
 * Direct JNI bridge to the compiled Rust core engine (libcarlauncher.so).
 * All layout math, physics, gesture handling, config persistence, DSP matching,
 * and procedural background pixel generation run natively in Rust.
 */
public final class NativeBridge {
    static {
        System.loadLibrary("carlauncher");
    }

    // Action kinds emitted by Rust
    public static final int ACTION_NONE = 0;
    public static final int ACTION_LAUNCH_PACKAGE = 1;
    public static final int ACTION_LAUNCH_DSP = 2;
    public static final int ACTION_LAUNCH_MAP = 3;
    public static final int ACTION_LAUNCH_PHONE = 5;
    public static final int ACTION_VOLUME_UP = 6;
    public static final int ACTION_VOLUME_DOWN = 7;
    public static final int ACTION_MEDIA_PREV = 8;
    public static final int ACTION_MEDIA_PLAY_PAUSE = 9;
    public static final int ACTION_MEDIA_NEXT = 10;
    public static final int ACTION_OPEN_MEDIA_APP = 11;
    public static final int ACTION_OPEN_BLUETOOTH = 12;
    public static final int ACTION_REFRESH_WEATHER = 13;
    public static final int ACTION_PICK_GALLERY_IMAGE = 14;
    public static final int ACTION_OPEN_HOME_SETTINGS = 15;
    public static final int ACTION_OPEN_NOTIFICATION_ACCESS = 16;
    public static final int ACTION_REQUEST_PERMISSIONS = 17;
    public static final int ACTION_REBUILD_BG = 19;
    public static final int ACTION_OPEN_SYSTEM_SETTINGS = 20;
    public static final int ACTION_SET_SCREEN_OFF = 21;
    public static final int ACTION_MEDIA_SEEK = 22;
    public static final int ACTION_OPEN_RECENTS = 23;
    public static final int ACTION_OPEN_WIFI = 24;
    public static final int ACTION_REBOOT = 25;
    public static final int ACTION_OPEN_PLAYER = 26;
    public static final int ACTION_OPEN_ANDROID_AUTO = 27;
    public static final int ACTION_USE_BUILTIN_WALLPAPER = 28;
    public static final int ACTION_TOGGLE_VOLUME_LOCK = 29;

    public static final String INTERNAL_RADIO_PKG = "internal://radio";
    public static final String INTERNAL_USB_MUSIC_PKG = "internal://usb_music";
    public static final String INTERNAL_MAP_PKG = "internal://map";
    public static final String INTERNAL_SOUND_PKG = "internal://sound";
    public static final String INTERNAL_SETTINGS_PKG = "internal://settings";

    private NativeBridge() {}

    public static native void nativeInit(String configDir);

    public static native void nativeResize(float width, float height, float density);

    public static native void nativeSetInstalledApps(String serializedTabLines);

    public static native void nativeOnTouch(int action, float x, float y, long nowMs);

    public static native boolean nativeTick(float dtSec, long nowMs);

    public static native void nativeOnHomePressed();

    public static native boolean nativeOnBackPressed();

    public static native void nativeWakeScreen();

    public static native void nativeSetCustomBgImage(String filePath);

    public static native void nativeUpdateMedia(
            String title,
            String artist,
            String album,
            String pkg,
            boolean isPlaying,
            float progress,
            long positionMs,
            long durationMs);

    public static native void nativeUpdateWeather(
            int tempC,
            int feelsLikeC,
            int wmoCode,
            boolean isDay,
            int windKmh,
            int gustKmh,
            int humidityPct,
            String location,
            boolean hasData);

    public static native void nativeUpdateBluetooth(
            boolean enabled,
            boolean connected,
            String deviceName,
            int batteryPct,
            int signalBars);

    public static native void nativeUpdateWifi(
            boolean enabled,
            boolean connected,
            int level);

    public static native void nativeUpdateGps(
            float speedKmh,
            float bearingDeg,
            boolean hasFix,
            String coords);

    public static native void nativeUpdateVolume(int volumePct);

    public static native String nativePollAction();

    public static native int nativeGetLayoutRects(float[] outRects);

    public static native void nativeGetFrameState(float[] outFloats, int[] outInts);

    public static native int nativeGetSettingsItems(float[] outItems);

    public static native String nativeGetStringsSnapshot();

    /**
     * Renders the active background theme directly into an Android Bitmap's native pixel buffer
     * via libjnigraphics (zero Java heap copy, zero GC). Pass modeOverride = -1 for active mode.
     */
    public static native boolean nativeRenderBackground(Bitmap bitmap, int modeOverride);
}
