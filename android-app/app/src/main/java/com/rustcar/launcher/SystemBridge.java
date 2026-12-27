package com.rustcar.launcher;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.text.TextUtils;
import android.util.Log;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.audiofx.AudioEffect;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.NetworkRequest;
import android.net.Uri;
import android.net.wifi.SupplicantState;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.LruCache;
import android.view.KeyEvent;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Android 7.1 (API 25) – Android 16 (API 36) Hardware & OS Bridge.
 * Zero external libraries; uses a single background executor and strict LRU bitmap caching
 * to keep RAM usage minimal on older 1GB RAM car head units.
 */
public final class SystemBridge {

    public static final class AppEntry {
        public final String packageName;
        public final String label;
        public final boolean isSystem;

        public AppEntry(String packageName, String label, boolean isSystem) {
            this.packageName = packageName;
            this.label = label;
            this.isSystem = isSystem;
        }
    }

    public interface UpdateListener {
        void onSystemStateUpdated();
        void onAlbumArtUpdated(Bitmap art);
        void onAppsLoaded();
    }

    private final Context appCtx;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    /** Callbacks can still arrive after destroy(); their work is dropped instead of crashing the app. */
    private static ExecutorService newExecutor(int threads) {
        return new ThreadPoolExecutor(threads, threads, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(), new ThreadPoolExecutor.DiscardPolicy());
    }

    private final ExecutorService bgExec = newExecutor(1);
    private final ExecutorService iconExec = newExecutor(2);
    private final UpdateListener listener;

    private final AudioManager audioManager;
    private volatile List<AppEntry> installedApps = new ArrayList<>();
    private final HashMap<String, AppEntry> appMap = new HashMap<>();

    // Strictly bounded LRU icon cache (~1.8 MB max RAM even with 100+ apps installed!)
    private final LruCache<String, Bitmap> iconCache = new LruCache<String, Bitmap>(48) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return 1;
        }
    };
    private final Set<String> iconLoading = Collections.synchronizedSet(new HashSet<String>());

    // Universal MediaSession observer (tracks ALL active app sessions simultaneously!)
    private MediaSessionManager mediaSessionManager;
    private boolean sessionsListenerRegistered = false;
    private boolean mediaBroadcastRegistered = false;
    private boolean isResumed = false;
    private MediaController activeMediaController;
    private final List<MediaController> trackedControllers = new ArrayList<>();
    private final HashMap<MediaController, MediaController.Callback> controllerCallbacks = new HashMap<>();

    // Bounded cover-art LRU cache (8 recent songs max, ~3MB ceiling, zero flicker)
    private final LruCache<String, Bitmap> albumArtCache = new LruCache<String, Bitmap>(8) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return 1;
        }
    };
    private volatile String currentArtKey = "";
    private volatile long currentArtRequestId = 0L;

    // Fallback metadata from legacy/OEM music broadcasts (works even before Notification Access)
    private String bcTitle = "";
    private String bcArtist = "";
    private String bcAlbum = "";
    private String bcPackage = "";
    private boolean bcPlaying = false;
    private long bcDurationMs = 0L;
    private long bcPositionMs = 0L;
    private long bcUpdateElapsedMs = 0L;

    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsChangedListener =
            new MediaSessionManager.OnActiveSessionsChangedListener() {
                @Override
                public void onActiveSessionsChanged(List<MediaController> controllers) {
                    applyActiveSessions(controllers);
                }
            };

    // Track playing on the phone. NWD's Bluetooth service announces it (title and artist only, no
    // artwork), also while ZLink runs Android Auto, which publishes no media session of its own.
    private static final String ACTION_NWD_PHONE_TRACK = "com.bt.ACTION_AVRCP_MUSIC_ID3";
    private static final String ACTION_NWD_BT_CONNECTION = "com.bt.ACTION_BT_CONNECTION_CHANGE";
    private static final String ZLINK_AUTO = "com.zjinnova.zlink/com.zjinnova.android.zlink.features.launcher.AutoActivity";
    private String phoneTitle = "";
    private String phoneArtist = "";
    private long phoneTrackMs = 0L;
    // Plain Bluetooth only: play state, time and controls come from the unit's Bluetooth service
    private PhoneMusicClient phoneMusic;
    private long phonePositionMs = 0L;
    private long phonePositionAtMs = 0L;
    private long phoneDurationMs = 0L;

    // Android Auto through ZLink (main thread only)
    private static final String ACTION_ZLINK = "com.zjinnova.zlink";
    private static final long PLAY_TOGGLE_HOLD_MS = 6000L; // ZLink reports a pause up to 4 s late
    private ZlinkMediaClient zlinkMedia;
    private volatile boolean aaConnected = false;
    private boolean aaPlaying = false;
    private boolean aaHasPlaybackStatus = false;
    private String aaTitle = "";
    private String aaArtist = "";
    private String aaAlbum = "";
    private Bitmap aaArt;
    private int aaArtSeq = 0;
    private long aaDurationMs = 0L;
    private long aaPositionMs = 0L;
    private long aaPositionAtMs = 0L;
    private Boolean toggledPlaying; // what the driver just asked for, until the phone confirms it
    private long toggledUntilMs = 0L;

    public boolean isAndroidAutoConnected() {
        return aaConnected;
    }

    /** The media card's header button: straight into Android Auto while a phone is connected. */
    public void openPlayer(String pkg) {
        if (aaConnected && launchPackage(ZLINK_AUTO)) return;
        openMediaApp(pkg);
    }

    public String androidAutoComponent() {
        return ZLINK_AUTO;
    }

    public boolean openAndroidAuto() {
        return launchPackage(ZLINK_AUTO);
    }

    private void startZlinkMedia() {
        if (zlinkMedia != null) return;
        try {
            appCtx.getPackageManager().getApplicationInfo(ACTION_ZLINK, 0);
        } catch (PackageManager.NameNotFoundException e) {
            return;
        }
        zlinkMedia = new ZlinkMediaClient(new ZlinkMediaClient.Listener() {
            @Override
            public void onPlayback(boolean playing, int positionSec) {
                boolean changed = !aaConnected || playing != aaPlaying || !aaHasPlaybackStatus;
                if (!aaConnected) {
                    aaConnected = true;
                    updatePhoneMusicPolling();
                }
                aaHasPlaybackStatus = true;
                aaPositionMs = positionSec * 1000L;
                aaPositionAtMs = SystemClock.elapsedRealtime();
                if (changed) setAaPlaying(playing);
            }

            @Override
            public void onTrack(String title, String artist, String album, int durationSec, Bitmap art) {
                boolean sameTrack = title.equals(aaTitle) && artist.equals(aaArtist);
                aaConnected = true;
                aaTitle = title;
                aaArtist = artist;
                aaAlbum = album;
                aaDurationMs = durationSec * 1000L;
                if (!sameTrack) {
                    aaPositionMs = 0L;
                    aaPositionAtMs = SystemClock.elapsedRealtime();
                }
                if (art != null || !sameTrack) {
                    aaArt = art != null ? cropSquareBitmap(art, 320) : null;
                    aaArtSeq++;
                }
                phoneTrackMs = SystemClock.elapsedRealtime();
                pushCurrentMediaState();
            }

            @Override
            public void onClosed() {
                resetAndroidAuto();
            }
        });
    }

    private void onZlinkBroadcast(Intent intent) {
        String status = safeStr(intent.getStringExtra("status"));
        switch (status) {
            case "CONNECTED":
                if (!safeStr(intent.getStringExtra("phoneMode")).startsWith("auto")) return;
                aaConnected = true;
                updatePhoneMusicPolling();
                phoneTrackMs = SystemClock.elapsedRealtime();
                pushCurrentMediaState();
                break;
            case "DISCONNECT":
                resetAndroidAuto();
                break;
            case "MAIN_AUDIO_START":
            case "MAIN_AUDIO_STOP":
                // Later than the playback messages, so only used while there are none
                if (aaConnected && !aaHasPlaybackStatus) setAaPlaying(status.endsWith("START"));
                break;
            default:
                break;
        }
    }

    private void setAaPlaying(boolean playing) {
        aaPlaying = playing;
        if (playing) phoneTrackMs = SystemClock.elapsedRealtime();
        if (toggledPlaying != null && toggledPlaying == playing) toggledPlaying = null;
        pushCurrentMediaState();
    }

    private void resetAndroidAuto() {
        aaConnected = false;
        updatePhoneMusicPolling();
        aaPlaying = false;
        aaHasPlaybackStatus = false;
        aaTitle = "";
        aaArtist = "";
        aaAlbum = "";
        aaArt = null;
        aaDurationMs = 0L;
        toggledPlaying = null;
        pushCurrentMediaState();
    }

    private void startPhoneMusic() {
        if (phoneMusic != null) return;
        phoneMusic = new PhoneMusicClient(appCtx, new PhoneMusicClient.Listener() {
            @Override
            public void onPhoneMusicState(boolean connected, boolean playing) {
                long now = SystemClock.elapsedRealtime();
                if (!playing) phonePositionMs = livePhonePositionMs();
                phonePositionAtMs = playing ? now : 0L;
                if (!connected) {
                    phoneTitle = "";
                    phoneArtist = "";
                    clearPhoneProgress();
                }
                if (aaConnected) return;
                if (playing) phoneTrackMs = now;
                if (toggledPlaying != null && toggledPlaying == playing) toggledPlaying = null;
                pushCurrentMediaState();
            }

            @Override
            public void onPhoneMusicProgress(int positionSec, int durationSec) {
                long position = positionSec * 1000L;
                long duration = durationSec * 1000L;
                // The card counts by itself: redraw only for a new length or a jump
                boolean jumped = duration != phoneDurationMs || Math.abs(position - livePhonePositionMs()) > 2000L;
                phonePositionMs = position;
                phoneDurationMs = duration;
                phonePositionAtMs = phoneMusic != null && phoneMusic.isPlaying() ? SystemClock.elapsedRealtime() : 0L;
                if (jumped && !aaConnected) pushCurrentMediaState();
            }
        });
        updatePhoneMusicPolling();
    }

    private void updatePhoneMusicPolling() {
        if (phoneMusic != null) phoneMusic.setPolling(isResumed && !aaConnected);
    }

    private long livePhonePositionMs() {
        long pos = phonePositionMs;
        if (phonePositionAtMs > 0L) pos += SystemClock.elapsedRealtime() - phonePositionAtMs;
        return phoneDurationMs > 0L ? Math.min(pos, phoneDurationMs) : pos;
    }

    private void clearPhoneProgress() {
        phonePositionMs = 0L;
        phoneDurationMs = 0L;
        if (phonePositionAtMs > 0L) phonePositionAtMs = SystemClock.elapsedRealtime();
    }

    private boolean isPhoneMusicConnected() {
        return !aaConnected && phoneMusic != null && phoneMusic.isConnected();
    }

    private boolean isPhonePlaying() {
        if (toggledPlaying != null && SystemClock.elapsedRealtime() < toggledUntilMs) return toggledPlaying;
        toggledPlaying = null;
        if (isPhoneMusicConnected()) return phoneMusic.isPlaying();
        return aaConnected ? aaPlaying : audioManager != null && audioManager.isMusicActive();
    }

    private void pushPhoneTrack() {
        boolean playing = isPhonePlaying();
        if (!aaConnected) {
            // Plain Bluetooth: no artwork
            long at = phoneDurationMs > 0L ? livePhonePositionMs() : 0L;
            float part = phoneDurationMs > 0L ? (float) at / (float) phoneDurationMs : 0f;
            NativeBridge.nativeUpdateMedia(phoneTitle, phoneArtist, "", "", playing, part, at, phoneDurationMs);
            resolveAlbumArtAsync("", phoneTitle, null, null);
            listener.onSystemStateUpdated();
            if (isResumed && playing && phoneDurationMs > 0L) {
                mainHandler.postDelayed(mediaProgressTicker, 1000L);
            }
            return;
        }
        long pos = aaPositionMs;
        if (playing && aaPositionAtMs > 0L) pos += SystemClock.elapsedRealtime() - aaPositionAtMs;
        if (aaDurationMs > 0L) pos = Math.min(pos, aaDurationMs);
        float progress = aaDurationMs > 0L ? (float) pos / (float) aaDurationMs : 0f;
        NativeBridge.nativeUpdateMedia(aaTitle.isEmpty() ? "Android Auto" : aaTitle, aaArtist, aaAlbum,
                ZLINK_AUTO, playing, progress, pos, aaDurationMs);
        String artKey = "aa|" + (aaArt != null ? aaArtSeq : 0);
        if (!artKey.equals(currentArtKey)) {
            currentArtKey = artKey;
            currentArtRequestId++;
            listener.onAlbumArtUpdated(aaArt);
        }
        listener.onSystemStateUpdated();
        if (isResumed && playing && aaDurationMs > 0L) {
            mainHandler.postDelayed(mediaProgressTicker, 1000L);
        }
    }
    private long localPlayingMs = 0L;

    /** The phone's track is shown unless an app on this unit is playing, or played more recently. */
    private boolean isPhoneTrackCurrent() {
        MediaController mc = activeMediaController;
        if (mc != null && isStatePlaying(mc.getPlaybackState())) {
            localPlayingMs = SystemClock.elapsedRealtime();
            return false;
        }
        return (aaConnected || !phoneTitle.isEmpty()) && phoneTrackMs > localPlayingMs;
    }

    private void onPhoneBroadcast(Intent intent) {
        if (ACTION_NWD_PHONE_TRACK.equals(intent.getAction())) {
            String title = safeStr(intent.getStringExtra("extra_avrcp_id3_title"));
            if (!title.equals(phoneTitle)) clearPhoneProgress();
            phoneTitle = title;
            phoneArtist = safeStr(intent.getStringExtra("extra_avrcp_id3_artist"));
            phoneTrackMs = SystemClock.elapsedRealtime();
        } else if (!ACTION_NWD_BT_CONNECTION.equals(intent.getAction())) {
            if (phoneMusic != null) phoneMusic.refresh();
            return;
        } else {
            if (phoneMusic != null) phoneMusic.refresh();
            android.os.Bundle extras = intent.getExtras();
            Object event = extras != null ? extras.get("extra_bt_connection_event") : null;
            if (!(event instanceof Number) || ((Number) event).intValue() != 0) return;
            phoneTitle = "";
            phoneArtist = "";
        }
        pushCurrentMediaState();
    }

    private final BroadcastReceiver mediaBroadcastReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            if (ACTION_ZLINK.equals(intent.getAction())) {
                onZlinkBroadcast(intent);
                return;
            }
            if (intent.getAction().startsWith("com.bt.")) {
                onPhoneBroadcast(intent);
                return;
            }
            String track = safeStr(intent.getStringExtra("track"));
            if (track.isEmpty()) track = safeStr(intent.getStringExtra("title"));
            String artist = safeStr(intent.getStringExtra("artist"));
            String album = safeStr(intent.getStringExtra("album"));
            if (!track.isEmpty()) bcTitle = track;
            if (!artist.isEmpty()) bcArtist = artist;
            if (!album.isEmpty()) bcAlbum = album;
            if (intent.hasExtra("playing")) {
                bcPlaying = intent.getBooleanExtra("playing", bcPlaying);
            } else if (intent.getAction().endsWith("playbackcomplete")) {
                bcPlaying = false;
            }
            long dur = intent.getLongExtra("duration", 0L);
            if (dur <= 0L) dur = intent.getIntExtra("duration", 0);
            if (dur > 0L) bcDurationMs = dur;
            long pos = intent.getLongExtra("position", -1L);
            if (pos >= 0L) {
                bcPositionMs = pos;
                bcUpdateElapsedMs = SystemClock.elapsedRealtime();
            }
            if (intent.getAction().startsWith("com.spotify.")) {
                bcPackage = "com.spotify.music";
            }
            if (activeMediaController == null) {
                pushCurrentMediaState();
            }
        }
    };

    // Lightweight 1-second progress ticker active ONLY while a track is playing on foreground screen
    private final Runnable mediaProgressTicker = new Runnable() {
        @Override
        public void run() {
            if (!isResumed) return;
            if (pushProgressOnlyIfPlaying()) {
                mainHandler.postDelayed(this, 1000L);
            }
        }
    };

    // GPS & Automotive Power-Aware Weather Sync
    // Syncs on startup / ACC ON / Screen ON + every 50 minutes (within 45-60 min target),
    // retries failures with backoff (and as soon as a network appears),
    // and STOPS immediately on ACC OFF / Screen OFF / Shutdown / Display Blackout.
    private final WeatherSyncPolicy weatherPolicy = new WeatherSyncPolicy(); // main thread only
    private static final String PREFS_WEATHER = "last_weather";
    private volatile long weatherUpdatedMs = 0L;
    private LocationManager locationManager;
    private double lastLat = 13.7563; // Default Bangkok fallback if GPS unavailable
    private double lastLon = 100.5018;
    private boolean hasGpsCoords = false;
    // Where the car last was, kept on this unit only, so the weather is right before the first fix
    private static final String PREFS_POSITION = "last_position";
    private boolean hasSavedCoords = false;
    private double savedLat = Double.NaN;
    private double savedLon = Double.NaN;
    private volatile boolean weatherSyncAllowed = true;
    private volatile boolean displayBlackout = false;
    private volatile boolean powerReceiverRegistered = false;
    private volatile HttpURLConnection activeWeatherConn;

    private final Runnable weatherSyncRunnable = new Runnable() {
        @Override
        public void run() {
            if (!weatherSyncAllowed || displayBlackout || !isDeviceScreenInteractive()) {
                stopWeatherSync();
                return;
            }
            refreshWeatherAsync(false);
            scheduleNextWeatherSync();
        }
    };

    private final BroadcastReceiver powerAndAccReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String act = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(act)
                    || Intent.ACTION_SHUTDOWN.equals(act)
                    || act.endsWith("QUICKBOOT_POWEROFF")
                    || act.toLowerCase(Locale.US).contains("acc_off")
                    || act.toLowerCase(Locale.US).contains("acc.off")) {
                volumeLock.onPowerOff();
                onPowerOrScreenOff();
            } else if (Intent.ACTION_SCREEN_ON.equals(act)
                    || act.toLowerCase(Locale.US).contains("acc_on")
                    || act.toLowerCase(Locale.US).contains("acc.on")) {
                volumeLock.onPowerOn();
                onPowerOrScreenOn();
            }
        }
    };

    private final LocationListener locationListener = new LocationListener() {
        @Override
        public void onLocationChanged(Location loc) {
            if (loc == null) return;
            lastLat = loc.getLatitude();
            lastLon = loc.getLongitude();
            hasGpsCoords = true;
            savePositionIfMoved();
            float speedKmh = loc.hasSpeed() ? (loc.getSpeed() * 3.6f) : 0f;
            if (speedKmh < 1.2f) speedKmh = 0f; // Filter GPS drift when parked
            float bearing = loc.hasBearing() ? loc.getBearing() : 0f;
            String coords = String.format(Locale.US, "%.4f, %.4f", lastLat, lastLon);
            NativeBridge.nativeUpdateGps(speedKmh, bearing, true, coords);
            listener.onSystemStateUpdated();
            if (weatherSyncAllowed && !displayBlackout && isDeviceScreenInteractive()) {
                if (weatherPolicy.isDueForGpsFix(SystemClock.elapsedRealtime())) {
                    refreshWeatherAsync(true);
                }
            }
        }

        @Override public void onStatusChanged(String provider, int status, Bundle extras) {}
        @Override public void onProviderEnabled(String provider) {}
        @Override public void onProviderDisabled(String provider) {}
    };

    // Real Bluetooth Connected Device Telemetry (Battery % + HFP Cellular / BLE RSSI Signal)
    private static final String ACTION_BT_BATTERY_CHANGED = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED";
    private static final String EXTRA_BT_BATTERY_LEVEL = "android.bluetooth.device.extra.BATTERY_LEVEL";
    private static final String ACTION_HFP_CLIENT_AG_EVENT = "android.bluetooth.headsetclient.profile.action.AG_EVENT";
    private static final String ACTION_HFP_CLIENT_CONN_CHANGED = "android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED";
    private static final String EXTRA_HFP_CLIENT_BATTERY = "android.bluetooth.headsetclient.extra.BATTERY_LEVEL";
    private static final String EXTRA_HFP_CLIENT_SIGNAL = "android.bluetooth.headsetclient.extra.NETWORK_SIGNAL_STRENGTH";
    private static final String EXTRA_HFP_CLIENT_NET_STATUS = "android.bluetooth.headsetclient.extra.NETWORK_STATUS";

    private final ConcurrentHashMap<String, Integer> btBatteryByAddr = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Integer> btHfpSignalByAddr = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Integer> btRssiSignalByAddr = new ConcurrentHashMap<>();
    private volatile boolean btTelemetryReceiverRegistered = false;
    private volatile BluetoothProfile btHeadsetProxy;
    private volatile BluetoothProfile btA2dpProxy;

    private final BluetoothProfile.ServiceListener btProfileListener = new BluetoothProfile.ServiceListener() {
        @Override
        public void onServiceConnected(int profile, BluetoothProfile proxy) {
            if (profile == BluetoothProfile.HEADSET) {
                btHeadsetProxy = proxy;
            } else if (profile == BluetoothProfile.A2DP) {
                btA2dpProxy = proxy;
            }
            if (bgExec.isShutdown()) { // connected after destroy(): do not leak the proxy
                closeBluetoothProfiles();
                return;
            }
            refreshBluetoothAsync();
        }

        @Override
        public void onServiceDisconnected(int profile) {
            if (profile == BluetoothProfile.HEADSET) {
                btHeadsetProxy = null;
            } else if (profile == BluetoothProfile.A2DP) {
                btA2dpProxy = null;
            }
        }
    };

    private final Runnable btRecheckRunnable = this::refreshBluetoothAsync;

    /** The connected flag can lag behind the connect/disconnect broadcast, so read it once more. */
    private void recheckBluetoothSoon() {
        mainHandler.removeCallbacks(btRecheckRunnable);
        mainHandler.postDelayed(btRecheckRunnable, 1500L);
    }

    private final BroadcastReceiver btTelemetryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String act = intent.getAction();
            BluetoothDevice dev = null;
            try {
                dev = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            } catch (Throwable ignored) {}
            String addr = (dev != null && dev.getAddress() != null) ? dev.getAddress() : "";

            if (ACTION_BT_BATTERY_CHANGED.equals(act)) {
                int lvl = intent.getIntExtra(EXTRA_BT_BATTERY_LEVEL, -1);
                if (!addr.isEmpty()) {
                    if (lvl >= 0 && lvl <= 100) btBatteryByAddr.put(addr, lvl);
                    else btBatteryByAddr.remove(addr);
                }
                refreshBluetoothAsync();
            } else if (BluetoothHeadset.ACTION_VENDOR_SPECIFIC_HEADSET_EVENT.equals(act)) {
                int parsedBat = parseVendorHeadsetBattery(intent);
                if (parsedBat >= 0 && !addr.isEmpty()) {
                    btBatteryByAddr.put(addr, parsedBat);
                    refreshBluetoothAsync();
                }
            } else if (ACTION_HFP_CLIENT_AG_EVENT.equals(act)) {
                boolean updated = false;
                if (intent.hasExtra(EXTRA_HFP_CLIENT_BATTERY)) {
                    int bLvl = intent.getIntExtra(EXTRA_HFP_CLIENT_BATTERY, -1);
                    if (bLvl >= 0 && bLvl <= 5 && !addr.isEmpty()) {
                        btBatteryByAddr.put(addr, bLvl * 20);
                        updated = true;
                    }
                }
                if (intent.hasExtra(EXTRA_HFP_CLIENT_NET_STATUS)) {
                    int netSt = intent.getIntExtra(EXTRA_HFP_CLIENT_NET_STATUS, -1);
                    if (netSt == 0 && !addr.isEmpty()) {
                        btHfpSignalByAddr.put(addr, 0);
                        updated = true;
                    }
                }
                if (intent.hasExtra(EXTRA_HFP_CLIENT_SIGNAL)) {
                    int sLvl = intent.getIntExtra(EXTRA_HFP_CLIENT_SIGNAL, -1);
                    if (sLvl >= 0 && !addr.isEmpty()) {
                        btHfpSignalByAddr.put(addr, mapHfpSignalToBars(sLvl));
                        updated = true;
                    }
                }
                if (updated) {
                    refreshBluetoothAsync();
                }
            } else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(act)) {
                if (!addr.isEmpty()) {
                    btBatteryByAddr.remove(addr);
                    btHfpSignalByAddr.remove(addr);
                    btRssiSignalByAddr.remove(addr);
                }
                refreshBluetoothAsync();
                recheckBluetoothSoon();
            } else if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(act)
                    || ACTION_HFP_CLIENT_CONN_CHANGED.equals(act)) {
                if (intent.hasExtra(BluetoothDevice.EXTRA_RSSI) && !addr.isEmpty()) {
                    short rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE);
                    if (rssi > Short.MIN_VALUE && rssi < 0) {
                        btRssiSignalByAddr.put(addr, mapRssiToBars(rssi));
                    }
                }
                refreshBluetoothAsync();
                recheckBluetoothSoon();
            }
        }
    };

    // Real head-unit Wi-Fi signal tracker (Android 7.1 API 25 -> Android 16 API 36)
    private final WifiManager wifiManager;
    private final ConnectivityManager connectivityManager;
    private volatile boolean wifiReceiverRegistered = false;
    private volatile boolean wifiCallbackRegistered = false;
    private volatile boolean wifiCallbackConnected = false;
    private volatile int wifiCallbackRssi = Integer.MIN_VALUE;

    private final BroadcastReceiver wifiStateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String act = intent.getAction();
            if (WifiManager.RSSI_CHANGED_ACTION.equals(act)) {
                int newRssi = intent.getIntExtra(WifiManager.EXTRA_NEW_RSSI, Integer.MIN_VALUE);
                if (newRssi > -127 && newRssi < 0) {
                    wifiCallbackRssi = newRssi;
                }
            } else if (ConnectivityManager.CONNECTIVITY_ACTION.equals(act)
                    && !intent.getBooleanExtra(ConnectivityManager.EXTRA_NO_CONNECTIVITY, false)) {
                onNetworkAvailableForWeather();
            }
            refreshWifiAsync();
        }
    };

    private final ConnectivityManager.NetworkCallback wifiNetworkCallback =
            new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    wifiCallbackConnected = true;
                    refreshWifiAsync();
                }

                @Override
                public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                    wifiCallbackConnected = true;
                    if (caps != null && Build.VERSION.SDK_INT >= 29) {
                        int sig = caps.getSignalStrength();
                        if (sig > -127 && sig < 0) {
                            wifiCallbackRssi = sig;
                        } else {
                            Object ti = caps.getTransportInfo();
                            if (ti instanceof WifiInfo) {
                                int rssi = ((WifiInfo) ti).getRssi();
                                if (rssi > -127 && rssi < 0) {
                                    wifiCallbackRssi = rssi;
                                }
                            }
                        }
                    }
                    refreshWifiAsync();
                }

                @Override
                public void onLost(Network network) {
                    wifiCallbackConnected = false;
                    wifiCallbackRssi = Integer.MIN_VALUE;
                    refreshWifiAsync();
                }
            };

    public SystemBridge(Context context, UpdateListener listener) {
        this.appCtx = context.getApplicationContext();
        this.listener = listener;
        this.audioManager = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
        this.locationManager = (LocationManager) appCtx.getSystemService(Context.LOCATION_SERVICE);
        this.wifiManager = (WifiManager) appCtx.getSystemService(Context.WIFI_SERVICE);
        this.connectivityManager = (ConnectivityManager) appCtx.getSystemService(Context.CONNECTIVITY_SERVICE);
        this.volumeLock = new VolumeLock(appCtx, mainHandler, new VolumeLock.Amplifier() {
            @Override
            public int level() {
                readVolumeLevel();
                return volumeLevel;
            }

            @Override
            public void setLevel(int level) {
                setVolumeLevel(level);
            }
        });

        CarNotificationListener.setCallback(() -> mainHandler.post(this::refreshMediaController));
    }

    public List<AppEntry> getInstalledApps() {
        return installedApps;
    }

    public void start() {
        isResumed = true;
        displayBlackout = false;
        loadInstalledAppsAsync();
        registerPowerAndAccReceiver();
        registerMediaBroadcastReceiver();
        registerBluetoothTelemetryReceiver();
        registerWifiTrackers();
        initBluetoothProfiles();
        ensureSessionsListenerRegistered();
        refreshMediaController();
        refreshBluetoothAsync();
        refreshWifiAsync();
        restorePosition();
        startLocationUpdates();
        restoreLastWeather();
        startWeatherSync(true);
        syncVolumeToRust(false);
        readVolumeLevel();
        // Knob, steering wheel and other apps change the volume too; every change lands in this table
        appCtx.getContentResolver().registerContentObserver(Settings.System.CONTENT_URI, true, volumeObserver);
        volumeLock.onLauncherStart();
    }

    public void resume() {
        isResumed = true;
        updatePhoneMusicPolling();
        displayBlackout = false;
        mainHandler.removeCallbacks(appReload);
        mainHandler.postDelayed(appReload, 700L);
        ensureSessionsListenerRegistered();
        refreshMediaController();
        refreshBluetoothAsync();
        refreshWifiAsync();
        if (isDeviceScreenInteractive()) {
            weatherSyncAllowed = true;
            startLocationUpdates();
            scheduleNextWeatherSync();
            refreshWeatherAsync(false);
        }
    }

    public void pause() {
        isResumed = false;
        updatePhoneMusicPolling();
        mainHandler.removeCallbacks(mediaProgressTicker);
        if (!isDeviceScreenInteractive()) {
            onPowerOrScreenOff();
        }
    }

    public void onDisplayBlackoutChanged(boolean blackout) {
        displayBlackout = blackout;
        if (blackout) {
            mainHandler.removeCallbacks(mediaProgressTicker);
            stopWeatherSync();
            pauseLocationUpdates();
        } else if (isDeviceScreenInteractive()) {
            weatherSyncAllowed = true;
            startLocationUpdates();
            scheduleNextWeatherSync();
            refreshWeatherAsync(false);
            pushCurrentMediaState();
            refreshBluetoothAsync();
            refreshWifiAsync();
        }
    }

    public void destroy() {
        isResumed = false;
        mainHandler.removeCallbacks(mediaProgressTicker);
        mainHandler.removeCallbacks(appReload);
        stopWeatherSync();
        pauseLocationUpdates();
        appCtx.getContentResolver().unregisterContentObserver(volumeObserver);
        volumeLock.stop();
        unregisterPowerAndAccReceiver();
        unregisterMediaBroadcastReceiver();
        if (zlinkMedia != null) {
            zlinkMedia.close();
            zlinkMedia = null;
        }
        if (phoneMusic != null) {
            phoneMusic.close();
            phoneMusic = null;
        }
        unregisterBluetoothTelemetryReceiver();
        unregisterWifiTrackers();
        closeBluetoothProfiles();
        unregisterSessionsListener();
        detachAllMediaControllers();
        bgExec.shutdownNow();
        iconExec.shutdownNow();
    }

    // -------------------------------------------------------------------------
    // App Discovery & Bounded LRU Icon Cache
    // -------------------------------------------------------------------------

    private final Runnable appReload = this::loadInstalledAppsAsync;

    /** An app was installed, removed, switched on or off; null when any of them may have changed. */
    public void onAppsChanged(String pkg) {
        for (String id : iconCache.snapshot().keySet()) {
            if (pkg == null || id.equals(pkg) || id.startsWith(pkg + "/")) iconCache.remove(id);
        }
        // They come in bursts, above all after a start
        mainHandler.removeCallbacks(appReload);
        mainHandler.postDelayed(appReload, 700L);
    }

    public void loadInstalledAppsAsync() {
        bgExec.execute(() -> {
            PackageManager pm = appCtx.getPackageManager();
            String selfPkg = appCtx.getPackageName();
            HashMap<String, AppEntry> found = new HashMap<>();

            // 1. Standard launchable apps
            Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
            mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> list = pm.queryIntentActivities(mainIntent, 0);
            HashMap<String, Intent> mainIntents = new HashMap<>();
            if (list != null) {
                for (ResolveInfo ri : list) {
                    if (ri.activityInfo == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    if (pkg == null || pkg.equals(selfPkg)) continue;
                    CharSequence lblCs = ri.loadLabel(pm);
                    String lbl = lblCs != null ? lblCs.toString().trim() : pkg;
                    boolean isSys = (ri.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                    // Apps such as ZLink have several icons (CarPlay, Android Auto, mirroring). The one
                    // Android opens by default keeps the plain package id, the others add their activity.
                    Intent main = mainIntents.get(pkg);
                    if (main == null) {
                        main = pm.getLaunchIntentForPackage(pkg);
                        if (main == null) main = mainIntent;
                        mainIntents.put(pkg, main);
                    }
                    ComponentName cn = new ComponentName(pkg, ri.activityInfo.name);
                    if (REBOOT_ACTIVITY.equals(ri.activityInfo.name)) rebootComponent = cn;
                    boolean isMain = main.getComponent() == null || cn.equals(main.getComponent());
                    String id = isMain ? pkg : cn.flattenToString();
                    if (!found.containsKey(id)) found.put(id, new AppEntry(id, lbl, isSys));
                }
            }

            // 2. Also discover hidden OEM DSP / Equalizer Control Panels!
            try {
                Intent eqIntent = new Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL);
                List<ResolveInfo> eqList = pm.queryIntentActivities(eqIntent, 0);
                if (eqList != null) {
                    for (ResolveInfo ri : eqList) {
                        if (ri.activityInfo == null) continue;
                        String pkg = ri.activityInfo.packageName;
                        if (pkg == null || pkg.equals(selfPkg) || found.containsKey(pkg)) continue;
                        CharSequence lblCs = ri.loadLabel(pm);
                        String lbl = lblCs != null ? lblCs.toString().trim() : "EQ ของระบบ";
                        found.put(pkg, new AppEntry(pkg, lbl, true));
                    }
                }
            } catch (Throwable ignored) {}

            List<AppEntry> sorted = new ArrayList<>(found.values());
            Collections.sort(sorted, new Comparator<AppEntry>() {
                @Override
                public int compare(AppEntry a, AppEntry b) {
                    return a.label.compareToIgnoreCase(b.label);
                }
            });

            StringBuilder sb = new StringBuilder(sorted.size() * 40);
            for (AppEntry e : sorted) {
                sb.append(e.packageName.replace('\t', ' ').replace('\n', ' '))
                  .append('\t')
                  .append(e.label.replace('\t', ' ').replace('\n', ' '))
                  .append('\t')
                  .append(e.isSystem ? '1' : '0')
                  .append('\n');
            }

            synchronized (appMap) {
                appMap.clear();
                for (AppEntry e : sorted) appMap.put(e.packageName, e);
            }
            installedApps = sorted;
            NativeBridge.nativeSetInstalledApps(sb.toString());

            mainHandler.post(listener::onAppsLoaded);
        });
    }

    /**
     * Non-blocking icon getter: returns cached downsampled Bitmap immediately if present,
     * or schedules background decode and triggers a redraw once ready.
     */
    public void prewarmIcons(String[] pkgs) {
        if (pkgs == null) return;
        for (String pkg : pkgs) {
            if (pkg != null && !pkg.isEmpty() && !pkg.startsWith("internal://")) {
                getAppIcon(pkg);
            }
        }
    }

    /** NWD head units ship a restart tool; ordinary apps may not reboot Android themselves. */
    private static final String REBOOT_ACTIVITY = "com.nwd.tools.reboot.RebootActivity";
    private volatile ComponentName rebootComponent;

    public boolean canReboot() {
        return rebootComponent != null;
    }

    public void reboot() {
        try {
            appCtx.startActivity(new Intent(Intent.ACTION_MAIN)
                    .setComponent(rebootComponent)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable t) {
            Log.w("SystemBridge", "Cannot open the restart tool", t);
        }
    }

    /** Launch intent for an app id: a package name, or "package/activity" for an extra icon. */
    private static Intent launchIntentFor(PackageManager pm, String id) {
        ComponentName cn = ComponentName.unflattenFromString(id);
        if (cn == null) return pm.getLaunchIntentForPackage(id);
        return new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(cn);
    }

    public Bitmap getAppIcon(final String pkg) {
        if (pkg == null || pkg.isEmpty() || pkg.startsWith("internal://")) {
            return null;
        }
        Bitmap cached = iconCache.get(pkg);
        if (cached != null) return cached;

        if (iconLoading.add(pkg)) {
            iconExec.execute(() -> {
                try {
                    PackageManager pm = appCtx.getPackageManager();
                    Drawable d = null;
                    try {
                        Intent li = launchIntentFor(pm, pkg);
                        if (li != null && li.getComponent() != null) {
                            // ZLink disables its extra icons for moments at a time: still show the right one
                            d = pm.getActivityInfo(li.getComponent(), PackageManager.MATCH_DISABLED_COMPONENTS).loadIcon(pm);
                        }
                    } catch (Throwable ignored) {}
                    if (d == null) {
                        d = pm.getApplicationIcon(pkg.split("/")[0]);
                    }
                    Bitmap bmp = drawableToSmallBitmap(d, 192);
                    if (bmp != null) {
                        iconCache.put(pkg, bmp);
                        mainHandler.post(listener::onSystemStateUpdated);
                    }
                } catch (Throwable ignored) {
                } finally {
                    iconLoading.remove(pkg);
                }
            });
        }
        return null;
    }

    private static Bitmap drawableToSmallBitmap(Drawable d, int sizePx) {
        if (d == null) return null;
        if (d instanceof BitmapDrawable) {
            Bitmap src = ((BitmapDrawable) d).getBitmap();
            if (src != null && !src.isRecycled()) {
                if (src.getWidth() <= sizePx && src.getHeight() <= sizePx) {
                    return src;
                }
                return Bitmap.createScaledBitmap(src, sizePx, sizePx, true);
            }
        }
        Bitmap bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        d.setBounds(0, 0, sizePx, sizePx);
        d.draw(c);
        return bmp;
    }

    // -------------------------------------------------------------------------
    // App / DSP / Map / Phone Launching
    // -------------------------------------------------------------------------

    public boolean launchPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        try {
            PackageManager pm = appCtx.getPackageManager();
            Intent i = launchIntentFor(pm, pkg);
            if (i != null) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                appCtx.startActivity(i);
                return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /**
     * Launches the Android Head Unit's native DSP / Equalizer app!
     * Tries: (1) Configured/auto-detected package launcher intent,
     *        (2) Configured package via DISPLAY_AUDIO_EFFECT_CONTROL_PANEL,
     *        (3) Generic Android DISPLAY_AUDIO_EFFECT_CONTROL_PANEL,
     *        (4) Android Sound Settings fallback.
     */
    public boolean launchDspApp(String dspPkg) {
        if (dspPkg != null && !dspPkg.isEmpty()) {
            if (launchPackage(dspPkg)) {
                return true;
            }
            try {
                Intent eq = new Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL);
                eq.setPackage(dspPkg);
                eq.putExtra(AudioEffect.EXTRA_PACKAGE_NAME, appCtx.getPackageName());
                eq.putExtra(AudioEffect.EXTRA_AUDIO_SESSION, 0);
                eq.putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC);
                eq.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                appCtx.startActivity(eq);
                return true;
            } catch (Throwable ignored) {}
        }

        // Generic Android DSP/EQ Control Panel intent (opens MusicFX / SoundAlive / Dolby / OEM EQ)
        try {
            Intent eq = new Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL);
            eq.putExtra(AudioEffect.EXTRA_PACKAGE_NAME, appCtx.getPackageName());
            eq.putExtra(AudioEffect.EXTRA_AUDIO_SESSION, 0);
            eq.putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC);
            eq.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(eq);
            return true;
        } catch (Throwable ignored) {}

        try {
            Intent sound = new Intent(Settings.ACTION_SOUND_SETTINGS);
            sound.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(sound);
            return true;
        } catch (Throwable ignored) {}
        return false;
    }

    public boolean launchMapApp(String mapPkg) {
        if (mapPkg != null && !mapPkg.isEmpty() && launchPackage(mapPkg)) {
            return true;
        }
        try {
            Intent geo = new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q="));
            geo.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(geo);
            return true;
        } catch (Throwable ignored) {}
        return false;
    }

    public void launchPhone(String phonePkg) {
        if (phonePkg != null && !phonePkg.isEmpty() && launchPackage(phonePkg)) {
            return;
        }
        try {
            Intent i = new Intent(Intent.ACTION_DIAL);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(i);
        } catch (Throwable ignored) {}
    }

    public void openBluetoothSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_BLUETOOTH_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(i);
        } catch (Throwable ignored) {}
    }

    public void openWifiSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_WIFI_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(i);
        } catch (Throwable ignored) {
            openSystemSettings();
        }
    }

    public void openHomeSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_HOME_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(i);
        } catch (Throwable ignored) {
            openSystemSettings();
        }
    }

    public void openNotificationAccessSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(i);
        } catch (Throwable ignored) {
            openSystemSettings();
        }
    }

    public void openSystemSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(i);
        } catch (Throwable ignored) {}
    }

    public void openAccessibilitySettings() {
        try {
            Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(i);
        } catch (Throwable ignored) {
            openSystemSettings();
        }
    }

    public void openRecentApps() {
        if (CarAccessibilityService.openRecents()) {
            return;
        }
        mainHandler.post(() -> {
            try {
                Toast.makeText(
                        appCtx,
                        "เปิด 'DriveOS Recent Apps' ในหน้าการช่วยเหลือพิเศษก่อน",
                        Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) {}
        });
        openAccessibilitySettings();
    }

    // -------------------------------------------------------------------------
    // Volume
    // -------------------------------------------------------------------------

    private int volumeLevel = -1;
    private final VolumeLock volumeLock;
    private final android.database.ContentObserver volumeObserver = new android.database.ContentObserver(mainHandler) {
        @Override
        public void onChange(boolean selfChange) {
            readVolumeLevel();
        }
    };

    /** Level as the unit itself counts it (NWD: 0 to 40), or -1 when unknown. */
    public int getVolumeLevel() {
        return volumeLevel;
    }

    private void readVolumeLevel() {
        int level = -1;
        try {
            ContentResolver cr = appCtx.getContentResolver();
            if (Settings.System.getInt(cr, "mcu_max_volume", 0) > 0) {
                level = Settings.System.getInt(cr, "mcu_system_volume", -1);
            }
            if (level < 0 && audioManager != null) level = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
        } catch (Throwable ignored) {}
        if (level == volumeLevel) return;
        volumeLevel = level;
        volumeLock.onLevelChanged(level);
        listener.onSystemStateUpdated();
    }

    private int nwdVolumeTarget;
    private long nwdVolumeTargetAtMs;

    /**
     * NWD head units (K2401, ...) disable adjustStreamVolume: the amplifier is driven by the MCU, and
     * their setting service takes an absolute level by broadcast. It also shows its own volume bar.
     *
     * @return false when this is not such a unit
     */
    private boolean adjustNwdVolume(boolean up) {
        ContentResolver cr = appCtx.getContentResolver();
        int max = Settings.System.getInt(cr, "mcu_max_volume", 0);
        int current = Settings.System.getInt(cr, "mcu_system_volume", -1);
        if (max <= 0 || current < 0) return false;

        // The stored level lags a moment behind, so quick taps continue from the last request
        long now = SystemClock.elapsedRealtime();
        if (nwdVolumeTargetAtMs != 0L && now - nwdVolumeTargetAtMs < 700L) current = nwdVolumeTarget;
        nwdVolumeTarget = Math.max(0, Math.min(max, current + (up ? 1 : -1)));
        nwdVolumeTargetAtMs = now;
        requestNwdVolume(nwdVolumeTarget);
        return true;
    }

    private void requestNwdVolume(int level) {
        appCtx.sendBroadcast(new Intent("com.nwd.action.ACTION_REQUEST_SET_SYSTEM_VOLUME")
                .putExtra("extra_volume", level));
    }

    private void setVolumeLevel(int level) {
        try {
            int max = Settings.System.getInt(appCtx.getContentResolver(), "mcu_max_volume", 0);
            if (max > 0) {
                requestNwdVolume(Math.min(level, max));
            } else if (audioManager != null) {
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0);
                readVolumeLevel();
            }
        } catch (Throwable t) {
            Log.w("SystemBridge", "Could not restore the locked volume", t);
        }
    }

    public int getLockedVolume() {
        return volumeLock.lockedLevel();
    }

    public int getMaxVolume() {
        int max = Settings.System.getInt(appCtx.getContentResolver(), "mcu_max_volume", 0);
        if (max > 0) return max;
        return audioManager != null ? audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) : 0;
    }

    /** Locks a level for every start of the car, or removes the lock with -1. */
    public void setVolumeLock(int level) {
        volumeLock.lock(level);
        Toast.makeText(appCtx, level >= 0
                ? "ล็อกเสียงไว้ที่ " + level + " ทุกครั้งที่เปิดเครื่อง"
                : "เลิกล็อกเสียงแล้ว", Toast.LENGTH_SHORT).show();
        listener.onSystemStateUpdated();
    }

    public void adjustVolume(boolean up) {
        volumeLock.stop();
        try {
            if (adjustNwdVolume(up)) return;
        } catch (Throwable t) {
            Log.w("SystemBridge", "NWD volume request failed", t);
        }
        if (audioManager == null) return;
        try {
            audioManager.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    up ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,
                    0);
            syncVolumeToRust(true);
            readVolumeLevel();
        } catch (Throwable ignored) {}
    }

    private void syncVolumeToRust(boolean notify) {
        if (audioManager == null) return;
        try {
            int cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            int max = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            int pct = Math.round((cur * 100f) / max);
            if (notify) {
                NativeBridge.nativeUpdateVolume(pct);
                listener.onSystemStateUpdated();
            }
        } catch (Throwable ignored) {}
    }

    // -------------------------------------------------------------------------
    // Universal Media Now Playing (ALL Apps: MediaSession + Notification + Broadcast)
    // -------------------------------------------------------------------------

    public boolean isNotificationAccessEnabled() {
        if (CarNotificationListener.isConnected()) return true;
        try {
            String flat = Settings.Secure.getString(appCtx.getContentResolver(), "enabled_notification_listeners");
            return flat != null && flat.contains(appCtx.getPackageName());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void registerMediaBroadcastReceiver() {
        if (mediaBroadcastRegistered) return;
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(ACTION_ZLINK);
            f.addAction(ACTION_NWD_PHONE_TRACK);
            f.addAction(ACTION_NWD_BT_CONNECTION);
            f.addAction("com.bt.ACTION_BT_MUSIC_PLAY");
            f.addAction("com.bt.ACTION_BT_MUSIC_PAUSE");
            f.addAction("com.bt.ACTION_A2DP_ESTABLISHED");
            f.addAction("com.bt.ACTION_A2DP_RELEASE");
            f.addAction("com.android.music.metachanged");
            f.addAction("com.android.music.playstatechanged");
            f.addAction("com.android.music.playbackcomplete");
            f.addAction("com.spotify.music.metadatachanged");
            f.addAction("com.spotify.music.playbackstatechanged");
            f.addAction("com.htc.music.metachanged");
            f.addAction("com.miui.player.metachanged");
            f.addAction("com.sec.android.app.music.metachanged");
            f.addAction("com.amazon.mp3.metachanged");
            f.addAction("com.andrew.apollo.metachanged");
            f.addAction("fm.last.android.metachanged");
            if (Build.VERSION.SDK_INT >= 33) {
                appCtx.registerReceiver(mediaBroadcastReceiver, f, Context.RECEIVER_EXPORTED);
            } else {
                appCtx.registerReceiver(mediaBroadcastReceiver, f);
            }
            mediaBroadcastRegistered = true;
            startZlinkMedia();
            startPhoneMusic();
        } catch (Throwable ignored) {}
    }

    private void unregisterMediaBroadcastReceiver() {
        if (!mediaBroadcastRegistered) return;
        try {
            appCtx.unregisterReceiver(mediaBroadcastReceiver);
        } catch (Throwable ignored) {}
        mediaBroadcastRegistered = false;
    }

    private void ensureSessionsListenerRegistered() {
        if (sessionsListenerRegistered) return;
        try {
            if (mediaSessionManager == null) {
                mediaSessionManager = (MediaSessionManager) appCtx.getSystemService(Context.MEDIA_SESSION_SERVICE);
            }
            if (mediaSessionManager == null) return;
            ComponentName cn = new ComponentName(appCtx, CarNotificationListener.class);
            mediaSessionManager.addOnActiveSessionsChangedListener(sessionsChangedListener, cn, mainHandler);
            sessionsListenerRegistered = true;
        } catch (SecurityException ignored) {
            // Notification access not yet granted
        } catch (Throwable ignored) {}
    }

    private void unregisterSessionsListener() {
        if (!sessionsListenerRegistered || mediaSessionManager == null) return;
        try {
            mediaSessionManager.removeOnActiveSessionsChangedListener(sessionsChangedListener);
        } catch (Throwable ignored) {}
        sessionsListenerRegistered = false;
    }

    public void refreshMediaController() {
        ensureSessionsListenerRegistered();
        try {
            if (mediaSessionManager == null) {
                mediaSessionManager = (MediaSessionManager) appCtx.getSystemService(Context.MEDIA_SESSION_SERVICE);
            }
            if (mediaSessionManager != null) {
                ComponentName cn = new ComponentName(appCtx, CarNotificationListener.class);
                List<MediaController> list = mediaSessionManager.getActiveSessions(cn);
                applyActiveSessions(list);
                return;
            }
        } catch (SecurityException ignored) {
            // Notification access not yet granted; fall through to broadcast / access prompt
        } catch (Throwable ignored) {}
        pushCurrentMediaState();
    }

    private void applyActiveSessions(List<MediaController> list) {
        detachAllMediaControllers();
        if (list != null) {
            for (final MediaController mc : list) {
                if (mc == null) continue;
                MediaController.Callback cb = new MediaController.Callback() {
                    @Override
                    public void onMetadataChanged(MediaMetadata metadata) {
                        reselectBestControllerAndPush();
                    }

                    @Override
                    public void onPlaybackStateChanged(PlaybackState state) {
                        reselectBestControllerAndPush();
                    }

                    @Override
                    public void onSessionDestroyed() {
                        mainHandler.post(SystemBridge.this::refreshMediaController);
                    }
                };
                try {
                    mc.registerCallback(cb, mainHandler);
                    trackedControllers.add(mc);
                    controllerCallbacks.put(mc, cb);
                } catch (Throwable ignored) {}
            }
        }
        reselectBestControllerAndPush();
    }

    private void detachAllMediaControllers() {
        for (MediaController mc : trackedControllers) {
            MediaController.Callback cb = controllerCallbacks.get(mc);
            if (cb != null) {
                try {
                    mc.unregisterCallback(cb);
                } catch (Throwable ignored) {}
            }
        }
        trackedControllers.clear();
        controllerCallbacks.clear();
        activeMediaController = null;
    }

    private void reselectBestControllerAndPush() {
        activeMediaController = pickBestController(trackedControllers);
        pushCurrentMediaState();
    }

    private MediaController pickBestController(List<MediaController> list) {
        if (list == null || list.isEmpty()) return null;
        MediaController best = null;
        int bestScore = Integer.MIN_VALUE;
        for (int i = 0; i < list.size(); i++) {
            MediaController mc = list.get(i);
            if (mc == null) continue;
            PlaybackState ps = mc.getPlaybackState();
            MediaMetadata meta = mc.getMetadata();
            int state = ps != null ? ps.getState() : PlaybackState.STATE_NONE;

            int score = 0;
            if (state == PlaybackState.STATE_PLAYING) score += 1000;
            else if (state == PlaybackState.STATE_BUFFERING
                    || state == PlaybackState.STATE_CONNECTING
                    || state == PlaybackState.STATE_FAST_FORWARDING
                    || state == PlaybackState.STATE_REWINDING) score += 700;
            else if (state == PlaybackState.STATE_PAUSED) score += 300;
            else if (state == PlaybackState.STATE_STOPPED) score += 50;

            boolean hasTitle = meta != null && !extractMetaTitle(meta).isEmpty();
            boolean hasArt = meta != null && hasAnyArtwork(meta);
            if (hasTitle) score += 150;
            if (hasArt) score += 60;
            if (i == 0) score += 10; // slight preference for Android's top-ranked active session

            if (score > bestScore && (score >= 150 || state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_PAUSED)) {
                bestScore = score;
                best = mc;
            }
        }
        return best;
    }

    private void pushCurrentMediaState() {
        mainHandler.removeCallbacks(mediaProgressTicker);

        if (isPhoneTrackCurrent()) {
            pushPhoneTrack();
            return;
        }

        MediaController mc = activeMediaController;

        // Tier 2 check: if no MediaSession controller is active, inspect active media notifications
        CarNotificationListener.MediaNotificationInfo notifInfo = null;
        if (mc == null) {
            notifInfo = CarNotificationListener.findActiveMediaNotification(appCtx);
            if (notifInfo != null && notifInfo.sessionToken != null) {
                try {
                    mc = new MediaController(appCtx, notifInfo.sessionToken);
                    activeMediaController = mc;
                } catch (Throwable ignored) {}
            }
        }

        if (mc != null) {
            MediaMetadata meta = mc.getMetadata();
            PlaybackState ps = mc.getPlaybackState();
            String pkg = safeStr(mc.getPackageName());
            String appLbl = getAppLabel(pkg);

            String title = meta != null ? extractMetaTitle(meta) : "";
            String artist = meta != null ? extractMetaArtist(meta) : "";
            String album = meta != null ? extractMetaAlbum(meta) : "";
            long duration = meta != null ? Math.max(0L, meta.getLong(MediaMetadata.METADATA_KEY_DURATION)) : 0L;

            // Fill any missing text fields from active notification if available
            if (title.isEmpty() || artist.isEmpty()) {
                CarNotificationListener.MediaNotificationInfo ni = notifInfo != null
                        ? notifInfo
                        : CarNotificationListener.findActiveMediaNotification(appCtx);
                if (ni != null && (pkg.isEmpty() || pkg.equals(ni.packageName))) {
                    if (title.isEmpty()) title = ni.title;
                    if (artist.isEmpty()) artist = ni.artist;
                    if (album.isEmpty()) album = ni.album;
                }
            }
            if (title.isEmpty()) title = appLbl.isEmpty() ? "กำลังเล่นเพลง" : appLbl;
            if (album.isEmpty() && !appLbl.isEmpty() && !appLbl.equalsIgnoreCase(title) && !appLbl.equalsIgnoreCase(artist)) {
                album = appLbl;
            }

            boolean playing = isStatePlaying(ps);
            long livePosMs = computeLivePositionMs(ps, duration);
            float progress = duration > 0L
                    ? Math.max(0f, Math.min(1f, (float) livePosMs / (float) duration))
                    : 0f;

            NativeBridge.nativeUpdateMedia(title, artist, album, pkg, playing, progress, livePosMs, duration);
            resolveAlbumArtAsync(pkg, title, meta, notifInfo != null ? notifInfo.artwork : null);
            listener.onSystemStateUpdated();

            if (isResumed && playing && duration > 0L) {
                mainHandler.postDelayed(mediaProgressTicker, 1000L);
            }
            return;
        }

        // Pure Notification fallback (for players with MediaStyle notification but no token)
        if (notifInfo != null && !notifInfo.title.isEmpty()) {
            boolean musicActive = audioManager != null && audioManager.isMusicActive();
            String appLbl = getAppLabel(notifInfo.packageName);
            String album = !notifInfo.album.isEmpty() ? notifInfo.album : appLbl;
            NativeBridge.nativeUpdateMedia(
                    notifInfo.title,
                    notifInfo.artist,
                    album,
                    safeStr(notifInfo.packageName),
                    musicActive,
                    0f,
                    0L,
                    0L);
            resolveAlbumArtAsync(notifInfo.packageName, notifInfo.title, null, notifInfo.artwork);
            listener.onSystemStateUpdated();
            return;
        }

        // Tier 3: Legacy/OEM Broadcast metadata fallback (works even before Notification Access!)
        if (!bcTitle.isEmpty()) {
            boolean playing = bcPlaying || (audioManager != null && audioManager.isMusicActive());
            long pos = Math.max(0L, bcPositionMs);
            if (playing && bcUpdateElapsedMs > 0L) {
                pos += (SystemClock.elapsedRealtime() - bcUpdateElapsedMs);
            }
            if (bcDurationMs > 0L) pos = Math.min(pos, bcDurationMs);
            float progress = bcDurationMs > 0L
                    ? Math.max(0f, Math.min(1f, (float) pos / (float) bcDurationMs))
                    : 0f;
            NativeBridge.nativeUpdateMedia(bcTitle, bcArtist, bcAlbum, bcPackage, playing, progress, pos, bcDurationMs);
            resolveAlbumArtAsync(bcPackage, bcTitle, null, null);
            listener.onSystemStateUpdated();
            return;
        }

        // Idle / Permission guidance state
        boolean musicActive = audioManager != null && audioManager.isMusicActive();
        boolean hasAccess = isNotificationAccessEnabled();
        currentArtKey = "";
        currentArtRequestId++;
        listener.onAlbumArtUpdated(null);

        if (!hasAccess) {
            NativeBridge.nativeUpdateMedia(
                    musicActive ? "กำลังเล่นเสียง" : "ยังอ่านชื่อเพลงไม่ได้",
                    "แตะรูปปกเพื่อเปิดสิทธิ์",
                    "",
                    "",
                    musicActive,
                    0f,
                    0L,
                    0L);
        } else {
            NativeBridge.nativeUpdateMedia(
                    musicActive ? "กำลังเล่นเสียง" : "ยังไม่มีเพลงเล่น",
                    musicActive ? "" : "แตะรูปปกเพื่อเปิดแอปเพลง",
                    "",
                    "",
                    musicActive,
                    0f,
                    0L,
                    0L);
        }
        listener.onSystemStateUpdated();
    }

    private boolean pushProgressOnlyIfPlaying() {
        if (isPhoneTrackCurrent()) {
            pushPhoneTrack(); // schedules the next tick itself
            return false;
        }
        MediaController mc = activeMediaController;
        if (mc == null) return false;
        PlaybackState ps = mc.getPlaybackState();
        MediaMetadata meta = mc.getMetadata();
        if (!isStatePlaying(ps) || meta == null) return false;
        long duration = Math.max(0L, meta.getLong(MediaMetadata.METADATA_KEY_DURATION));
        if (duration <= 0L) return false;

        String pkg = safeStr(mc.getPackageName());
        String appLbl = getAppLabel(pkg);
        String title = extractMetaTitle(meta);
        String artist = extractMetaArtist(meta);
        String album = extractMetaAlbum(meta);
        if (title.isEmpty()) title = appLbl.isEmpty() ? "กำลังเล่นเพลง" : appLbl;
        if (album.isEmpty() && !appLbl.isEmpty() && !appLbl.equalsIgnoreCase(title) && !appLbl.equalsIgnoreCase(artist)) {
            album = appLbl;
        }
        long livePosMs = computeLivePositionMs(ps, duration);
        float progress = Math.max(0f, Math.min(1f, (float) livePosMs / (float) duration));
        NativeBridge.nativeUpdateMedia(title, artist, album, pkg, true, progress, livePosMs, duration);
        listener.onSystemStateUpdated();
        return true;
    }

    private void resolveAlbumArtAsync(final String pkg, final String title, MediaMetadata meta, final Bitmap notifArt) {
        Bitmap directBmp = null;
        String artUri = "";
        if (meta != null) {
            directBmp = meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (directBmp == null) directBmp = meta.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (directBmp == null) directBmp = meta.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
            artUri = firstNonEmpty(
                    meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI),
                    meta.getString(MediaMetadata.METADATA_KEY_ART_URI),
                    meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI));
        }

        final String key = safeStr(pkg) + "|" + safeStr(title) + "|" + artUri;
        if (directBmp != null && !directBmp.isRecycled()) {
            Bitmap sq = cropSquareBitmap(directBmp, 320);
            if (sq != null) {
                currentArtKey = key;
                albumArtCache.put(key, sq);
                listener.onAlbumArtUpdated(sq);
                return;
            }
        }

        Bitmap cached = albumArtCache.get(key);
        if (cached != null && !cached.isRecycled()) {
            currentArtKey = key;
            listener.onAlbumArtUpdated(cached);
            return;
        }

        if (notifArt != null && !notifArt.isRecycled() && artUri.isEmpty()) {
            Bitmap sq = cropSquareBitmap(notifArt, 320);
            if (sq != null) {
                currentArtKey = key;
                albumArtCache.put(key, sq);
                listener.onAlbumArtUpdated(sq);
                return;
            }
        }

        if (key.equals(currentArtKey)) {
            return;
        }
        currentArtKey = key;
        final long reqId = ++currentArtRequestId;
        final String finalArtUri = artUri;

        bgExec.execute(() -> {
            Bitmap loaded = null;
            if (!finalArtUri.isEmpty()) {
                loaded = loadArtworkFromUri(finalArtUri, 320);
            }
            if (loaded == null && notifArt != null && !notifArt.isRecycled()) {
                loaded = cropSquareBitmap(notifArt, 320);
            }
            if (loaded == null && pkg != null && !pkg.isEmpty()) {
                Bitmap nArt = CarNotificationListener.findNotificationArtwork(appCtx, pkg);
                if (nArt != null && !nArt.isRecycled()) {
                    loaded = cropSquareBitmap(nArt, 320);
                }
            }
            final Bitmap finalBmp = loaded;
            mainHandler.post(() -> {
                if (reqId != currentArtRequestId) return;
                if (finalBmp != null && !finalBmp.isRecycled()) {
                    albumArtCache.put(key, finalBmp);
                    listener.onAlbumArtUpdated(finalBmp);
                } else {
                    listener.onAlbumArtUpdated(null);
                }
            });
        });
    }

    private Bitmap loadArtworkFromUri(String uriStr, int targetSize) {
        if (uriStr == null || uriStr.isEmpty()) return null;
        try {
            if (uriStr.startsWith("http://") || uriStr.startsWith("https://")) {
                HttpURLConnection conn = null;
                try {
                    conn = (HttpURLConnection) new URL(uriStr).openConnection();
                    conn.setConnectTimeout(4500);
                    conn.setReadTimeout(4500);
                    conn.setInstanceFollowRedirects(true);
                    if (conn.getResponseCode() == 200) {
                        try (InputStream is = conn.getInputStream()) {
                            Bitmap raw = BitmapFactory.decodeStream(is);
                            return cropSquareBitmap(raw, targetSize);
                        }
                    }
                } finally {
                    if (conn != null) conn.disconnect();
                }
            } else {
                Uri uri = Uri.parse(uriStr);
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                try (InputStream is = appCtx.getContentResolver().openInputStream(uri)) {
                    if (is == null) return null;
                    BitmapFactory.decodeStream(is, null, bounds);
                }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
                int sample = 1;
                while ((bounds.outWidth / (sample * 2)) >= targetSize && (bounds.outHeight / (sample * 2)) >= targetSize) {
                    sample *= 2;
                }
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = sample;
                try (InputStream is = appCtx.getContentResolver().openInputStream(uri)) {
                    if (is == null) return null;
                    Bitmap raw = BitmapFactory.decodeStream(is, null, opts);
                    return cropSquareBitmap(raw, targetSize);
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Bitmap cropSquareBitmap(Bitmap src, int sizePx) {
        if (src == null || src.isRecycled()) return null;
        int w = src.getWidth();
        int h = src.getHeight();
        if (w <= 0 || h <= 0) return null;
        int side = Math.min(w, h);
        int x0 = (w - side) / 2;
        int y0 = (h - side) / 2;
        Bitmap cropped = (w == h) ? src : Bitmap.createBitmap(src, x0, y0, side, side);
        if (side <= sizePx) {
            return cropped == src ? src.copy(Bitmap.Config.ARGB_8888, false) : cropped;
        }
        Bitmap scaled = Bitmap.createScaledBitmap(cropped, sizePx, sizePx, true);
        if (cropped != src && cropped != scaled) {
            cropped.recycle();
        }
        return scaled;
    }

    private static boolean isStatePlaying(PlaybackState ps) {
        if (ps == null) return false;
        int st = ps.getState();
        return st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING;
    }

    private static long computeLivePositionMs(PlaybackState ps, long duration) {
        if (ps == null) return 0L;
        long pos = Math.max(0L, ps.getPosition());
        if (ps.getState() == PlaybackState.STATE_PLAYING && ps.getLastPositionUpdateTime() > 0L) {
            long elapsed = Math.max(0L, SystemClock.elapsedRealtime() - ps.getLastPositionUpdateTime());
            float speed = ps.getPlaybackSpeed();
            if (speed <= 0f) speed = 1f;
            pos += Math.round(elapsed * speed);
        }
        if (duration > 0L) {
            pos = Math.min(pos, duration);
        }
        return pos;
    }

    private static String extractMetaTitle(MediaMetadata meta) {
        return firstNonEmpty(
                meta.getString(MediaMetadata.METADATA_KEY_TITLE),
                meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE));
    }

    private static String extractMetaArtist(MediaMetadata meta) {
        return firstNonEmpty(
                meta.getString(MediaMetadata.METADATA_KEY_ARTIST),
                meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
                meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE),
                meta.getString(MediaMetadata.METADATA_KEY_AUTHOR),
                meta.getString(MediaMetadata.METADATA_KEY_WRITER));
    }

    private static String extractMetaAlbum(MediaMetadata meta) {
        return firstNonEmpty(
                meta.getString(MediaMetadata.METADATA_KEY_ALBUM),
                meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION));
    }

    private static boolean hasAnyArtwork(MediaMetadata meta) {
        if (meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) != null) return true;
        if (meta.getBitmap(MediaMetadata.METADATA_KEY_ART) != null) return true;
        if (meta.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON) != null) return true;
        return !firstNonEmpty(
                meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI),
                meta.getString(MediaMetadata.METADATA_KEY_ART_URI),
                meta.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)).isEmpty();
    }

    private static String firstNonEmpty(String... vals) {
        if (vals == null) return "";
        for (String v : vals) {
            if (v != null) {
                String t = v.trim();
                if (!t.isEmpty()) return t;
            }
        }
        return "";
    }

    private String getAppLabel(String pkg) {
        if (pkg == null || pkg.isEmpty()) return "";
        synchronized (appMap) {
            AppEntry e = appMap.get(pkg);
            if (e != null && e.label != null && !e.label.isEmpty()) return e.label;
        }
        try {
            PackageManager pm = appCtx.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence cs = pm.getApplicationLabel(ai);
            if (cs != null) return cs.toString().trim();
        } catch (Throwable ignored) {}
        return "";
    }

    public void mediaSeekTo(long positionMs) {
        if (isPhoneTrackCurrent()) {
            pushCurrentMediaState(); // the phone cannot be told to seek: put the bar back
            return;
        }
        long target = Math.max(0L, positionMs);
        if (activeMediaController != null) {
            try {
                MediaController.TransportControls tc = activeMediaController.getTransportControls();
                tc.seekTo(target);
                PlaybackState ps = activeMediaController.getPlaybackState();
                // If track had ended/stopped and user seeks back to replay, resume playback automatically
                if (ps != null && (ps.getState() == PlaybackState.STATE_STOPPED
                        || ps.getState() == PlaybackState.STATE_NONE)) {
                    tc.play();
                }
                mainHandler.postDelayed(this::pushCurrentMediaState, 220);
                return;
            } catch (Throwable ignored) {}
        }
        // Fallback when only broadcast metadata exists
        bcPositionMs = target;
        bcUpdateElapsedMs = SystemClock.elapsedRealtime();
        pushCurrentMediaState();
    }

    public void mediaControl(int action) {
        if (activeMediaController != null && !isPhoneTrackCurrent()) {
            try {
                MediaController.TransportControls tc = activeMediaController.getTransportControls();
                if (action == NativeBridge.ACTION_MEDIA_PREV) {
                    tc.skipToPrevious();
                    return;
                } else if (action == NativeBridge.ACTION_MEDIA_NEXT) {
                    tc.skipToNext();
                    return;
                } else if (action == NativeBridge.ACTION_MEDIA_PLAY_PAUSE) {
                    PlaybackState ps = activeMediaController.getPlaybackState();
                    if (isStatePlaying(ps)) {
                        tc.pause();
                    } else {
                        tc.play();
                    }
                    return;
                }
            } catch (Throwable ignored) {}
        }

        if (action == NativeBridge.ACTION_MEDIA_PLAY_PAUSE && isPhoneTrackCurrent()) {
            // Show the driver's choice at once; the phone's own report corrects it if it did not happen
            toggledPlaying = !isPhonePlaying();
            toggledUntilMs = SystemClock.elapsedRealtime() + PLAY_TOGGLE_HOLD_MS;
            pushCurrentMediaState();
            mainHandler.postDelayed(this::pushCurrentMediaState, PLAY_TOGGLE_HOLD_MS + 50L);
        }

        if (isPhoneMusicConnected()) {
            boolean play = isPhoneTrackCurrent() ? isPhonePlaying() : !phoneMusic.isPlaying();
            if (action == NativeBridge.ACTION_MEDIA_PREV) phoneMusic.control(PhoneMusicClient.PREVIOUS);
            else if (action == NativeBridge.ACTION_MEDIA_NEXT) phoneMusic.control(PhoneMusicClient.NEXT);
            else phoneMusic.control(play ? PhoneMusicClient.PLAY : PhoneMusicClient.PAUSE);
            return;
        }

        // Universal Android 7.1+ fallback via AudioManager media key dispatch
        if (audioManager == null) return;
        int keyCode = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
        if (action == NativeBridge.ACTION_MEDIA_PREV) keyCode = KeyEvent.KEYCODE_MEDIA_PREVIOUS;
        else if (action == NativeBridge.ACTION_MEDIA_NEXT) keyCode = KeyEvent.KEYCODE_MEDIA_NEXT;

        long now = SystemClock.uptimeMillis();
        audioManager.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
        audioManager.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));

        // Re-check music active state shortly after toggle
        mainHandler.postDelayed(this::refreshMediaController, 300);
    }

    public void openMediaApp(String pkg) {
        if ((pkg == null || pkg.isEmpty()) && !isNotificationAccessEnabled()) {
            openNotificationAccessSettings();
            return;
        }
        if (pkg != null && !pkg.isEmpty() && launchPackage(pkg)) return;
        if (activeMediaController != null) {
            String activePkg = safeStr(activeMediaController.getPackageName());
            if (!activePkg.isEmpty() && launchPackage(activePkg)) return;
        }
        try {
            Intent i = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MUSIC);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(i);
        } catch (Throwable ignored) {}
    }

    // -------------------------------------------------------------------------
    // Bluetooth Connected Device Telemetry & Recent Call (Android 7.1 – 16 safe)
    // -------------------------------------------------------------------------

    private boolean hasBluetoothConnectPermission() {
        return Build.VERSION.SDK_INT < 31
                || appCtx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void registerBluetoothTelemetryReceiver() {
        if (btTelemetryReceiverRegistered) return;
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(ACTION_BT_BATTERY_CHANGED);
            f.addAction(BluetoothHeadset.ACTION_VENDOR_SPECIFIC_HEADSET_EVENT);
            f.addAction(ACTION_HFP_CLIENT_AG_EVENT);
            f.addAction(ACTION_HFP_CLIENT_CONN_CHANGED);
            f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
            f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
            if (Build.VERSION.SDK_INT >= 33) {
                appCtx.registerReceiver(btTelemetryReceiver, f, Context.RECEIVER_EXPORTED);
            } else {
                appCtx.registerReceiver(btTelemetryReceiver, f);
            }
            btTelemetryReceiverRegistered = true;
        } catch (Throwable ignored) {}
    }

    private void unregisterBluetoothTelemetryReceiver() {
        if (!btTelemetryReceiverRegistered) return;
        try {
            appCtx.unregisterReceiver(btTelemetryReceiver);
        } catch (Throwable ignored) {}
        btTelemetryReceiverRegistered = false;
    }

    @SuppressLint("MissingPermission")
    private void initBluetoothProfiles() {
        if (!hasBluetoothConnectPermission()) return;
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) return;
            if (btHeadsetProxy == null) {
                adapter.getProfileProxy(appCtx, btProfileListener, BluetoothProfile.HEADSET);
            }
            if (btA2dpProxy == null) {
                adapter.getProfileProxy(appCtx, btProfileListener, BluetoothProfile.A2DP);
            }
        } catch (Throwable ignored) {}
    }

    private void closeBluetoothProfiles() {
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter != null) {
                if (btHeadsetProxy != null) {
                    adapter.closeProfileProxy(BluetoothProfile.HEADSET, btHeadsetProxy);
                    btHeadsetProxy = null;
                }
                if (btA2dpProxy != null) {
                    adapter.closeProfileProxy(BluetoothProfile.A2DP, btA2dpProxy);
                    btA2dpProxy = null;
                }
            }
        } catch (Throwable ignored) {}
    }

    private static int parseVendorHeadsetBattery(Intent intent) {
        try {
            String cmd = safeStr(intent.getStringExtra(BluetoothHeadset.EXTRA_VENDOR_SPECIFIC_HEADSET_EVENT_CMD));
            Object[] args = (Object[]) intent.getSerializableExtra(BluetoothHeadset.EXTRA_VENDOR_SPECIFIC_HEADSET_EVENT_ARGS);
            if (args == null || args.length < 2) return -1;
            if ("+IPHONEACCEV".equalsIgnoreCase(cmd)) {
                // Format: [count, key1, val1, key2, val2, ...] where key=1 is battery level 0..9
                for (int i = 1; i + 1 < args.length; i += 2) {
                    int key = toIntArg(args[i], -1);
                    int val = toIntArg(args[i + 1], -1);
                    if (key == 1 && val >= 0 && val <= 9) {
                        return (val + 1) * 10;
                    }
                }
            } else if ("+BIEV".equalsIgnoreCase(cmd)) {
                int id = toIntArg(args[0], -1);
                int val = toIntArg(args[1], -1);
                if (id == 2 && val >= 0 && val <= 100) {
                    return val;
                }
            } else if ("+XEVENT".equalsIgnoreCase(cmd) && args.length >= 3) {
                String tag = String.valueOf(args[0]);
                if ("BATTERY".equalsIgnoreCase(tag)) {
                    int level = toIntArg(args[1], -1);
                    int max = toIntArg(args[2], 10);
                    if (level >= 0 && max > 0) {
                        return Math.max(0, Math.min(100, Math.round((level * 100f) / max)));
                    }
                }
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    private static int toIntArg(Object o, int fallback) {
        if (o instanceof Number) return ((Number) o).intValue();
        try {
            return Integer.parseInt(String.valueOf(o).trim());
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static int mapHfpSignalToBars(int level0to5) {
        if (level0to5 <= 0) return 0;
        if (level0to5 == 1) return 1;
        if (level0to5 == 2) return 2;
        if (level0to5 == 3) return 3;
        return 4;
    }

    private static int mapRssiToBars(int rssiDbm) {
        if (rssiDbm >= -60) return 4;
        if (rssiDbm >= -72) return 3;
        if (rssiDbm >= -84) return 2;
        if (rssiDbm >= -96) return 1;
        return 0;
    }

    @SuppressLint("MissingPermission")
    public void refreshBluetoothAsync() {
        bgExec.execute(() -> {
            try {
                if (!hasBluetoothConnectPermission()) {
                    NativeBridge.nativeUpdateBluetooth(true, false, "", -1, -1);
                    mainHandler.post(listener::onSystemStateUpdated);
                    return;
                }
                initBluetoothProfiles();
                BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
                if (adapter == null) {
                    NativeBridge.nativeUpdateBluetooth(false, false, "", -1, -1);
                    mainHandler.post(listener::onSystemStateUpdated);
                    return;
                }
                boolean enabled = adapter.isEnabled();
                boolean connected = false;
                String devName = "";
                BluetoothDevice connectedDev = null;

                if (enabled) {
                    // 1. Official SDK profile proxy connected devices (Headset preferred over A2DP)
                    if (btHeadsetProxy != null) {
                        try {
                            List<BluetoothDevice> devs = btHeadsetProxy.getConnectedDevices();
                            if (devs != null && !devs.isEmpty()) {
                                connectedDev = devs.get(0);
                                connected = true;
                            }
                        } catch (Throwable ignored) {}
                    }
                    if (connectedDev == null && btA2dpProxy != null) {
                        try {
                            List<BluetoothDevice> devs = btA2dpProxy.getConnectedDevices();
                            if (devs != null && !devs.isEmpty()) {
                                connectedDev = devs.get(0);
                                connected = true;
                            }
                        } catch (Throwable ignored) {}
                    }

                    // 2. Profile state + bonded devices fallback while proxies bind
                    int hs = adapter.getProfileConnectionState(BluetoothProfile.HEADSET);
                    int a2dp = adapter.getProfileConnectionState(BluetoothProfile.A2DP);
                    if (hs == BluetoothProfile.STATE_CONNECTED || a2dp == BluetoothProfile.STATE_CONNECTED) {
                        connected = true;
                    }
                    if (connectedDev == null) {
                        Set<BluetoothDevice> bonded = adapter.getBondedDevices();
                        if (bonded != null) {
                            for (BluetoothDevice d : bonded) {
                                if (isDeviceConnected(d)) {
                                    connectedDev = d;
                                    connected = true;
                                    break;
                                }
                            }
                        }
                    }

                    if (connectedDev != null) {
                        devName = safeStr(connectedDev.getName());
                        if (devName.isEmpty()) devName = safeStr(connectedDev.getAddress());
                    }
                }

                int batPct = -1;
                int sigBars = -1;
                if (enabled && connected && connectedDev != null) {
                    String addr = safeStr(connectedDev.getAddress());
                    Integer cachedBat = btBatteryByAddr.get(addr);
                    if (cachedBat != null) {
                        batPct = cachedBat;
                    }
                    Integer hfpSig = btHfpSignalByAddr.get(addr);
                    Integer rssiSig = btRssiSignalByAddr.get(addr);
                    if (hfpSig != null) {
                        sigBars = hfpSig;
                    } else if (rssiSig != null) {
                        sigBars = rssiSig;
                    }
                }

                NativeBridge.nativeUpdateBluetooth(
                        enabled, connected, devName, batPct, sigBars);
                mainHandler.post(listener::onSystemStateUpdated);
            } catch (Throwable ignored) {}
        });
    }

    private static boolean isDeviceConnected(BluetoothDevice device) {
        try {
            Method m = device.getClass().getMethod("isConnected");
            Object res = m.invoke(device);
            return res instanceof Boolean && (Boolean) res;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // -------------------------------------------------------------------------
    // Live Head-Unit Wi-Fi Signal Tracker (Android 7.1 API 25 – Android 16 API 36)
    // -------------------------------------------------------------------------

    @SuppressWarnings("deprecation")
    private void registerWifiTrackers() {
        if (!wifiReceiverRegistered) {
            try {
                IntentFilter f = new IntentFilter();
                f.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
                f.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
                f.addAction(WifiManager.RSSI_CHANGED_ACTION);
                f.addAction(ConnectivityManager.CONNECTIVITY_ACTION);
                if (Build.VERSION.SDK_INT >= 33) {
                    appCtx.registerReceiver(wifiStateReceiver, f, Context.RECEIVER_EXPORTED);
                } else {
                    appCtx.registerReceiver(wifiStateReceiver, f);
                }
                wifiReceiverRegistered = true;
            } catch (Throwable ignored) {}
        }
        if (!wifiCallbackRegistered && connectivityManager != null) {
            try {
                NetworkRequest req = new NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                        .build();
                connectivityManager.registerNetworkCallback(req, wifiNetworkCallback);
                wifiCallbackRegistered = true;
            } catch (Throwable ignored) {}
        }
    }

    private void unregisterWifiTrackers() {
        if (wifiReceiverRegistered) {
            try {
                appCtx.unregisterReceiver(wifiStateReceiver);
            } catch (Throwable ignored) {}
            wifiReceiverRegistered = false;
        }
        if (wifiCallbackRegistered && connectivityManager != null) {
            try {
                connectivityManager.unregisterNetworkCallback(wifiNetworkCallback);
            } catch (Throwable ignored) {}
            wifiCallbackRegistered = false;
        }
        wifiCallbackConnected = false;
        wifiCallbackRssi = Integer.MIN_VALUE;
    }

    @SuppressWarnings("deprecation")
    public void refreshWifiAsync() {
        bgExec.execute(() -> {
            boolean enabled = false;
            boolean connected = false;
            int rssi = Integer.MIN_VALUE;

            try {
                if (wifiManager != null) {
                    enabled = wifiManager.isWifiEnabled();
                }
            } catch (Throwable ignored) {}

            if (!enabled) {
                NativeBridge.nativeUpdateWifi(false, false, -1);
                mainHandler.post(listener::onSystemStateUpdated);
                return;
            }

            if (wifiCallbackConnected) {
                connected = true;
                if (wifiCallbackRssi > -127 && wifiCallbackRssi < 0) {
                    rssi = wifiCallbackRssi;
                }
            }

            if (connectivityManager != null) {
                try {
                    Network activeNet = connectivityManager.getActiveNetwork();
                    if (activeNet != null) {
                        NetworkCapabilities caps = connectivityManager.getNetworkCapabilities(activeNet);
                        if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                            connected = true;
                            if (Build.VERSION.SDK_INT >= 29) {
                                int sig = caps.getSignalStrength();
                                if (sig > -127 && sig < 0) {
                                    rssi = sig;
                                } else {
                                    Object ti = caps.getTransportInfo();
                                    if (ti instanceof WifiInfo) {
                                        int infoRssi = ((WifiInfo) ti).getRssi();
                                        if (infoRssi > -127 && infoRssi < 0) {
                                            rssi = infoRssi;
                                        }
                                    }
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {}

                if (!connected) {
                    try {
                        NetworkInfo ni = connectivityManager.getNetworkInfo(ConnectivityManager.TYPE_WIFI);
                        if (ni != null && ni.isConnected()) {
                            connected = true;
                        }
                    } catch (Throwable ignored) {}
                }
            }

            if (wifiManager != null) {
                try {
                    WifiInfo info = wifiManager.getConnectionInfo();
                    if (info != null) {
                        int infoRssi = info.getRssi();
                        boolean validRssi = infoRssi > -127 && infoRssi < 0;
                        if (!connected && validRssi
                                && (info.getSupplicantState() == SupplicantState.COMPLETED
                                || info.getNetworkId() != -1
                                || info.getLinkSpeed() > 0)) {
                            connected = true;
                        }
                        if (connected && (rssi <= -127 || rssi >= 0) && validRssi) {
                            rssi = infoRssi;
                        }
                    }
                } catch (Throwable ignored) {}
            }

            int level;
            if (!connected) {
                level = 0;
            } else if (rssi > -127 && rssi < 0) {
                level = mapWifiRssiToLevel(rssi);
            } else {
                level = 3;
            }

            NativeBridge.nativeUpdateWifi(true, connected, level);
            mainHandler.post(listener::onSystemStateUpdated);
        });
    }

    private static int mapWifiRssiToLevel(int rssiDbm) {
        if (rssiDbm >= -55) return 4;
        if (rssiDbm >= -67) return 3;
        if (rssiDbm >= -78) return 2;
        return 1;
    }

    // -------------------------------------------------------------------------
    // GPS & Automotive Power-Aware Weather Sync (Open-Meteo, 50-min interval, ACC/Screen aware)
    // -------------------------------------------------------------------------

    private void registerPowerAndAccReceiver() {
        if (powerReceiverRegistered) return;
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_SCREEN_OFF);
            f.addAction(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_SHUTDOWN);
            f.addAction("android.intent.action.QUICKBOOT_POWEROFF");
            // Common OEM Android Car Head Unit ACC ON / ACC OFF broadcasts
            f.addAction("android.intent.action.ACC_OFF");
            f.addAction("android.intent.action.ACC_ON");
            f.addAction("com.syu.ms.acc_off");
            f.addAction("com.syu.ms.acc_on");
            f.addAction("com.car.acc.off");
            f.addAction("com.car.acc.on");
            f.addAction("com.tw.acc.off");
            f.addAction("com.tw.acc.on");
            f.addAction("com.hct.acc.off");
            f.addAction("com.hct.acc.on");
            f.addAction("com.xyauto.acc.off");
            f.addAction("com.xyauto.acc.on");
            f.addAction("com.android.ecar.recv.action.ACC_OFF");
            f.addAction("com.android.ecar.recv.action.ACC_ON");
            if (Build.VERSION.SDK_INT >= 33) {
                appCtx.registerReceiver(powerAndAccReceiver, f, Context.RECEIVER_EXPORTED);
            } else {
                appCtx.registerReceiver(powerAndAccReceiver, f);
            }
            powerReceiverRegistered = true;
        } catch (Throwable ignored) {}
    }

    private void unregisterPowerAndAccReceiver() {
        if (!powerReceiverRegistered) return;
        try {
            appCtx.unregisterReceiver(powerAndAccReceiver);
        } catch (Throwable ignored) {}
        powerReceiverRegistered = false;
    }

    private boolean isDeviceScreenInteractive() {
        try {
            PowerManager pm = (PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Throwable ignored) {
            return true;
        }
    }

    private void onPowerOrScreenOff() {
        mainHandler.removeCallbacks(mediaProgressTicker);
        stopWeatherSync();
        pauseLocationUpdates();
    }

    private void onPowerOrScreenOn() {
        displayBlackout = false;
        weatherSyncAllowed = true;
        startLocationUpdates();
        // Sync weather on ignition/screen wake (with 60s anti-bounce guard) + schedule every 50 min
        if (weatherPolicy.isDueOnWake(SystemClock.elapsedRealtime())) {
            refreshWeatherAsync(true);
        }
        scheduleNextWeatherSync();
        if (isResumed) {
            refreshMediaController();
            refreshWifiAsync();
        }
    }

    private void startWeatherSync(boolean syncNow) {
        if (!isDeviceScreenInteractive() || displayBlackout) {
            stopWeatherSync();
            return;
        }
        weatherSyncAllowed = true;
        if (syncNow) {
            refreshWeatherAsync(false);
        }
        scheduleNextWeatherSync();
    }

    private void scheduleNextWeatherSync() {
        mainHandler.removeCallbacks(weatherSyncRunnable);
        if (weatherSyncAllowed && !displayBlackout && isDeviceScreenInteractive()) {
            long delay = weatherPolicy.nextDelayMs(SystemClock.elapsedRealtime());
            if (delay >= 0L) {
                mainHandler.postDelayed(weatherSyncRunnable, delay);
            }
        }
    }

    /** Main thread. Retries a failed weather sync right away once connectivity returns. */
    private void onNetworkAvailableForWeather() {
        if (!weatherSyncAllowed || displayBlackout) return;
        if (weatherPolicy.onNetworkAvailable(SystemClock.elapsedRealtime())) {
            refreshWeatherAsync(false);
        }
    }

    /** Main thread. Records the outcome of a weather request and schedules the next one. */
    private void onWeatherRequestFinished(boolean success, boolean usedGps) {
        long now = SystemClock.elapsedRealtime();
        if (success) {
            weatherPolicy.onSuccess(now, usedGps);
        } else if (weatherSyncAllowed && !displayBlackout) {
            weatherPolicy.onFailure(now);
        } else {
            weatherPolicy.onCancelled();
        }
        if (!weatherSyncAllowed || displayBlackout) return;
        // A first GPS fix that arrived mid-request replaces the fallback-location result now
        if (success && hasGpsCoords && weatherPolicy.isDueForGpsFix(now)) {
            refreshWeatherAsync(true);
        }
        scheduleNextWeatherSync();
    }

    private void stopWeatherSync() {
        weatherSyncAllowed = false;
        mainHandler.removeCallbacks(weatherSyncRunnable);
        final HttpURLConnection conn = activeWeatherConn;
        if (conn != null) {
            // Disconnect off main thread to avoid NetworkOnMainThreadException on Android
            new Thread(() -> {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {}
            }).start();
        }
    }

    private void pauseLocationUpdates() {
        try {
            if (locationManager != null) {
                locationManager.removeUpdates(locationListener);
            }
        } catch (Throwable ignored) {}
    }

    @SuppressLint("MissingPermission")
    public void startLocationUpdates() {
        if (locationManager == null || !weatherSyncAllowed || displayBlackout) return;
        boolean fine = appCtx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        boolean coarse = appCtx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        if (!fine && !coarse) return;

        try {
            if (fine && locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1200L, 2f, locationListener, Looper.getMainLooper());
                Location last = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER);
                if (last != null) locationListener.onLocationChanged(last);
            }
            if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 30000L, 200f, locationListener, Looper.getMainLooper());
                if (!hasGpsCoords) {
                    Location last = locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
                    if (last != null) locationListener.onLocationChanged(last);
                }
            }
        } catch (Throwable ignored) {}
    }

    public void refreshWeatherAsync(final boolean force) {
        if (!force && (!weatherSyncAllowed || displayBlackout || !isDeviceScreenInteractive())) {
            return;
        }
        if (!force && !weatherPolicy.isDue(SystemClock.elapsedRealtime())) {
            return;
        }
        // Never queue more than one request: bgExec is shared with app loading, BT and Wi-Fi
        if (!weatherPolicy.tryBegin()) {
            return;
        }
        final boolean fetchedWithGps = hasGpsCoords;
        final double lat = lastLat;
        final double lon = lastLon;
        bgExec.execute(() -> {
            HttpURLConnection conn = null;
            boolean success = false;
            try {
                if (!force && (!weatherSyncAllowed || displayBlackout || !isDeviceScreenInteractive())) {
                    return;
                }
                String urlStr = String.format(
                        Locale.US,
                        "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m,apparent_temperature,weather_code,is_day,wind_speed_10m,wind_gusts_10m,relative_humidity_2m&timezone=auto",
                        lat, lon);
                conn = (HttpURLConnection) new URL(urlStr).openConnection();
                activeWeatherConn = conn;
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(5000);
                conn.setRequestMethod("GET");
                if (conn.getResponseCode() == 200) {
                    BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                    br.close();
                    if (!force && (!weatherSyncAllowed || displayBlackout)) {
                        return;
                    }
                    String json = sb.toString();

                    int currentIdx = json.indexOf("\"current\":");
                    if (currentIdx < 0) currentIdx = json.indexOf("\"current\"");
                    String sub = currentIdx >= 0 ? json.substring(currentIdx) : json;
                    double temp = extractJsonNumber(sub, "\"temperature_2m\":", 28.0);
                    double feels = extractJsonNumber(sub, "\"apparent_temperature\":", temp);
                    int wmo = (int) Math.round(extractJsonNumber(sub, "\"weather_code\":", 0.0));
                    int localHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
                    double defaultIsDay = (localHour >= 6 && localHour < 18) ? 1.0 : 0.0;
                    boolean isDay = extractJsonNumber(sub, "\"is_day\":", defaultIsDay) >= 0.5;
                    int windKmh = (int) Math.round(extractJsonNumber(sub, "\"wind_speed_10m\":", 0.0));
                    int gustKmh = (int) Math.round(extractJsonNumber(sub, "\"wind_gusts_10m\":", windKmh));
                    int humidity = (int) Math.round(extractJsonNumber(sub, "\"relative_humidity_2m\":", -1.0));

                    String city = resolveCityName(lat, lon);
                    saveLastWeather((int) Math.round(temp), (int) Math.round(feels), wmo, isDay,
                            windKmh, gustKmh, humidity, city);
                    restoreLastWeather();
                    success = true;
                    mainHandler.post(listener::onSystemStateUpdated);
                }
            } catch (Throwable ignored) {
                // Offline head unit or aborted on ACC OFF / Screen OFF: retried by weatherPolicy
            } finally {
                if (activeWeatherConn == conn) {
                    activeWeatherConn = null;
                }
                if (conn != null) conn.disconnect();
                final boolean ok = success;
                mainHandler.post(() -> onWeatherRequestFinished(ok, fetchedWithGps));
            }
        });
    }

    private void saveLastWeather(int temp, int feels, int wmo, boolean isDay, int wind, int gust, int humidity, String city) {
        appCtx.getSharedPreferences(PREFS_WEATHER, Context.MODE_PRIVATE).edit()
                .putInt("temp", temp).putInt("feels", feels).putInt("wmo", wmo).putBoolean("isDay", isDay)
                .putInt("wind", wind).putInt("gust", gust).putInt("humidity", humidity)
                .putString("city", city).putLong("at", System.currentTimeMillis())
                .apply();
    }

    /** Shows the last weather that was fetched, so a start without internet still has it (with its age). */
    private void restoreLastWeather() {
        SharedPreferences p = appCtx.getSharedPreferences(PREFS_WEATHER, Context.MODE_PRIVATE);
        long at = p.getLong("at", 0L);
        if (at <= 0L) return;
        weatherUpdatedMs = at;
        NativeBridge.nativeUpdateWeather(
                p.getInt("temp", 0), p.getInt("feels", 0), p.getInt("wmo", 0), p.getBoolean("isDay", true),
                p.getInt("wind", 0), p.getInt("gust", 0), p.getInt("humidity", -1), p.getString("city", ""), true);
    }

    private void savePositionIfMoved() {
        // About 1 km: all the weather needs, and few writes while driving
        double lat = Math.round(lastLat * 100.0) / 100.0;
        double lon = Math.round(lastLon * 100.0) / 100.0;
        if (lat == savedLat && lon == savedLon) return;
        savedLat = lat;
        savedLon = lon;
        appCtx.getSharedPreferences(PREFS_POSITION, Context.MODE_PRIVATE).edit()
                .putFloat("lat", (float) lat).putFloat("lon", (float) lon).apply();
    }

    private void restorePosition() {
        SharedPreferences p = appCtx.getSharedPreferences(PREFS_POSITION, Context.MODE_PRIVATE);
        if (hasGpsCoords || !p.contains("lat") || !p.contains("lon")) return;
        lastLat = p.getFloat("lat", 0f);
        lastLon = p.getFloat("lon", 0f);
        hasSavedCoords = true;
    }

    /** Wall-clock time the displayed weather was fetched, or 0 when there is none. */
    public long getWeatherUpdatedMs() {
        return weatherUpdatedMs;
    }

    /** Last GPS position as {latitude, longitude}, or null before the first fix. */
    public double[] getLastGpsFix() {
        return hasGpsCoords ? new double[]{lastLat, lastLon} : null;
    }

    private String resolveCityName(double lat, double lon) {
        try {
            if (Geocoder.isPresent()) {
                Geocoder gc = new Geocoder(appCtx, Locale.getDefault());
                List<Address> list = gc.getFromLocation(lat, lon, 1);
                if (list != null && !list.isEmpty()) {
                    Address a = list.get(0);
                    if (a.getLocality() != null && !a.getLocality().isEmpty()) return a.getLocality();
                    if (a.getSubAdminArea() != null && !a.getSubAdminArea().isEmpty()) return a.getSubAdminArea();
                    if (a.getAdminArea() != null && !a.getAdminArea().isEmpty()) return a.getAdminArea();
                }
            }
        } catch (Throwable ignored) {}
        if (hasGpsCoords) return "ตำแหน่งปัจจุบัน";
        return hasSavedCoords ? "ตำแหน่งล่าสุด" : "กรุงเทพฯ";
    }

    private static double extractJsonNumber(String json, String key, double fallback) {
        int i = json.indexOf(key);
        if (i < 0) return fallback;
        int start = i + key.length();
        while (start < json.length() && (json.charAt(start) == ' ')) start++;
        int end = start;
        while (end < json.length()) {
            char ch = json.charAt(end);
            if ((ch >= '0' && ch <= '9') || ch == '.' || ch == '-') end++;
            else break;
        }
        try {
            return Double.parseDouble(json.substring(start, end));
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static String safeStr(String s) {
        return s == null ? "" : s;
    }
}
