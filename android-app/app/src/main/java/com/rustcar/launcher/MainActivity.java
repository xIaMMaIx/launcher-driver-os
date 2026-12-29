package com.rustcar.launcher;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.Toast;


/**
 * Ultra-lightweight Fullscreen Immersive Car Home Launcher Activity.
 * Zero AndroidX/Compose overhead — delegates all UI math, physics, and state to Rust.
 */
public class MainActivity extends Activity implements SystemBridge.UpdateListener {

    private static final int REQ_PICK_WALLPAPER = 401;
    private static final int REQ_PERMISSIONS = 402;
    private PictureGrid pictureGrid; // the wallpaper or slideshow chooser last opened
    private WallpaperEditor wallpaperEditor;
    private SceneSettings sceneSettings;
    private WallpaperStore wallpaperStore;
    private FrameLayout rootLayout;

    private LauncherView launcherView;
    private MapPane mapPane;
    private SystemBridge systemBridge;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean receiversRegistered = false;

    private final Runnable clockTicker = new Runnable() {
        @Override
        public void run() {
            if (launcherView != null) {
                launcherView.invalidate();
            }
            // Align next tick to the exact top of the next minute (0% CPU waste!)
            long now = System.currentTimeMillis();
            long delay = 60000L - (now % 60000L) + 50L;
            handler.postDelayed(this, delay);
        }
    };

    private final BroadcastReceiver packageReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String act = intent.getAction();
            if (Intent.ACTION_USER_UNLOCKED.equals(act) || Intent.ACTION_BOOT_COMPLETED.equals(act)) {
                // The home app starts some seconds earlier, when Android still hides most apps
                if (systemBridge != null) systemBridge.onAppsChanged(null);
            } else if (act.startsWith("android.intent.action.PACKAGE_")) {
                if (systemBridge != null && intent.getData() != null) {
                    systemBridge.onAppsChanged(intent.getData().getSchemeSpecificPart());
                }
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Initialize Rust core with app's private files directory for atomic config persistence
        NativeBridge.nativeInit(getFilesDir().getAbsolutePath());

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyImmersiveMode();

        systemBridge = new SystemBridge(this, this);
        launcherView = new LauncherView(this, systemBridge, this::dispatchRustAction);
        mapPane = new MapPane(this, systemBridge::getLastGpsFix,
                () -> systemBridge.launchMapApp(launcherView.getMapPackage()));
        LauncherView.FloatingLayer floating = new LauncherView.FloatingLayer(launcherView);
        launcherView.attachLayers(mapPane, floating);
        CarNotificationListener.setNavigationCallback(
                info -> handler.post(() -> mapPane.setNavigation(info)));
        wallpaperStore = new WallpaperStore(this);
        FrameLayout root = new FrameLayout(this);
        rootLayout = root;
        root.addView(launcherView);
        root.addView(mapPane);
        root.addView(floating);
        setContentView(root);

        registerSystemReceivers();
        systemBridge.start();
        requestLocationPermission();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        closeWallpaperEditor();
        if (pictureGrid != null) pictureGrid.close();
        closeSceneSettings();
        // Pressing hardware Home button returns smoothly to Page 1!
        NativeBridge.nativeOnHomePressed();
        if (launcherView != null) {
            launcherView.syncFromRust();
            launcherView.kickAnimation();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (systemBridge != null) systemBridge.onLauncherVisible();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (systemBridge != null) systemBridge.onLauncherHidden();
    }

    @Override
    protected void onResume() {
        super.onResume();
        NativeBridge.nativeWakeScreen();
        applyDisplayBlackout(false);
        if (systemBridge != null) {
            systemBridge.resume();
        }
        if (mapPane != null) mapPane.onActivityResumed(true);
        if (sceneSettings != null) sceneSettings.setRunning(true);
        handler.removeCallbacks(clockTicker);
        handler.post(clockTicker);
        if (launcherView != null) {
            launcherView.drainRustActions();
            launcherView.syncFromRust();
            launcherView.invalidate();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (mapPane != null) mapPane.onActivityResumed(false);
        if (sceneSettings != null) sceneSettings.setRunning(false);
        handler.removeCallbacks(clockTicker);
        if (systemBridge != null) {
            systemBridge.pause();
        }
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (mapPane != null) mapPane.onTrimMemory(level);
    }

    @Override
    protected void onDestroy() {
        CarNotificationListener.setNavigationCallback(null);
        handler.removeCallbacksAndMessages(null);
        if (pictureGrid != null) pictureGrid.close();
        closeSceneSettings();
        if (mapPane != null) mapPane.destroy();
        unregisterSystemReceivers();
        if (systemBridge != null) {
            systemBridge.destroy();
        }
        if (launcherView != null) {
            launcherView.releaseBitmaps();
        }
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applyImmersiveMode();
        }
    }

    @Override
    public void onBackPressed() {
        if (closeWallpaperEditor() || closeSceneSettings()) return;
        // Handled by Rust: closes overlays / edit mode / returns to Page 1
        NativeBridge.nativeOnBackPressed();
        if (launcherView != null) {
            launcherView.syncFromRust();
            launcherView.kickAnimation();
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP && systemBridge != null) {
            systemBridge.adjustVolume(true);
            return true;
        } else if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && systemBridge != null) {
            systemBridge.adjustVolume(false);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void applyImmersiveMode() {
        View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    private void registerSystemReceivers() {
        if (receiversRegistered) return;
        try {
            IntentFilter pkgFilter = new IntentFilter();
            pkgFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
            pkgFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
            pkgFilter.addAction(Intent.ACTION_PACKAGE_REPLACED);
            pkgFilter.addAction(Intent.ACTION_PACKAGE_CHANGED); // switched on or off, like ZLink by the unit
            pkgFilter.addDataScheme("package");
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(packageReceiver, pkgFilter, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(packageReceiver, pkgFilter);
            }

            IntentFilter startFilter = new IntentFilter();
            startFilter.addAction(Intent.ACTION_USER_UNLOCKED);
            startFilter.addAction(Intent.ACTION_BOOT_COMPLETED);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(packageReceiver, startFilter, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(packageReceiver, startFilter);
            }
            receiversRegistered = true;
        } catch (Throwable ignored) {}
    }

    private void unregisterSystemReceivers() {
        if (!receiversRegistered) return;
        try {
            unregisterReceiver(packageReceiver);
        } catch (Throwable ignored) {}
        receiversRegistered = false;
    }

    private void requestLocationPermission() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) return;
        try {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, REQ_PERMISSIONS);
        } catch (Throwable ignored) {}
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PictureGrid.REQ_PICTURES && pictureGrid != null) {
            pictureGrid.refresh();
        }
        if (requestCode == REQ_PERMISSIONS && systemBridge != null) {
            systemBridge.startLocationUpdates();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_WALLPAPER && resultCode == RESULT_OK && data != null) {
            editWallpaper(data.getData(), false);
        }
    }

    /** Opens the framing screen for a picture; nothing changes until the user accepts it. */
    private void editWallpaper(Uri uri, boolean current) {
        if (uri == null || launcherView == null) return;
        final boolean pictureSkin = launcherView.isWallpaperSkin();
        new Thread(() -> {
            Bitmap picture = wallpaperStore.load(uri);
            handler.post(() -> {
                if (picture == null) {
                    Toast.makeText(this, "เปิดรูปนี้ไม่ได้ ลองรูปอื่น", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (launcherView.isWallpaperSkin() != pictureSkin) return;
                closeWallpaperEditor();
                wallpaperEditor = new WallpaperEditor(this, launcherView, picture,
                        current ? wallpaperStore.savedFraming(pictureSkin) : new WallpaperStore.Framing(),
                        new WallpaperEditor.Callback() {
                            @Override
                            public void onDone(WallpaperStore.Framing framing) {
                                closeWallpaperEditor();
                                saveWallpaper(uri, picture, framing, pictureSkin);
                            }

                            @Override
                            public void onCancel() {
                                closeWallpaperEditor();
                            }
                        });
                rootLayout.addView(wallpaperEditor);
            });
        }).start();
    }

    private boolean closeWallpaperEditor() {
        if (wallpaperEditor == null) return false;
        rootLayout.removeView(wallpaperEditor);
        wallpaperEditor = null;
        return true;
    }

    /** @param loaded the decoded picture, or null to read it first */
    private void saveWallpaper(Uri uri, Bitmap loaded, WallpaperStore.Framing framing, boolean pictureSkin) {
        android.graphics.Point screen = new android.graphics.Point();
        getWindowManager().getDefaultDisplay().getRealSize(screen);
        final int w = Math.max(screen.x, screen.y);
        final int h = Math.min(screen.x, screen.y);
        new Thread(() -> {
            Bitmap picture = loaded != null ? loaded : wallpaperStore.load(uri);
            String savedPath = picture == null ? null : wallpaperStore.save(uri, picture, framing, w, h, pictureSkin);
            handler.post(() -> {
                if (savedPath == null) {
                    Toast.makeText(this, "บันทึกรูปนี้ไม่ได้ ลองรูปอื่น", Toast.LENGTH_SHORT).show();
                    return;
                }
                // The skin may have been switched while the picture was being saved
                if (launcherView.isWallpaperSkin() != pictureSkin) return;
                NativeBridge.nativeSetCustomBgImage(savedPath);
                launcherView.drainRustActions();
                launcherView.syncFromRust();
                launcherView.invalidate();
            });
        }).start();
    }

    /** What the map card shows without internet. */
    private void openSceneSettings() {
        closeSceneSettings();
        sceneSettings = new SceneSettings(this, rootLayout.getWidth(), rootLayout.getHeight(), mapPane.cardShape(), new SceneSettings.Host() {
            @Override
            public void onSceneChanged() {
                mapPane.refreshScene();
                launcherView.invalidate(); // the settings row names the choice
            }

            @Override
            public void onPickSlides() {
                openSlideshowPicker();
            }

            @Override
            public void onSlidesChanged() {
                refreshSlides();
            }

            @Override
            public void onPickPhoto() {
                if (pictureGrid != null) pictureGrid.close();
                pictureGrid = new ScenePhotoPicker(MainActivity.this, photo -> {
                    if (sceneSettings != null) sceneSettings.onPhotoAdded(photo);
                });
                pictureGrid.show();
            }

            @Override
            public void onCloseSettings() {
                closeSceneSettings();
            }
        });
        rootLayout.addView(sceneSettings);
        sceneSettings.setRunning(true);
    }

    private boolean closeSceneSettings() {
        if (sceneSettings == null) return false;
        sceneSettings.close();
        rootLayout.removeView(sceneSettings);
        sceneSettings = null;
        return true;
    }

    private void openSlideshowPicker() {
        if (pictureGrid != null) pictureGrid.close();
        pictureGrid = new SlideshowPicker(this, () -> {
            refreshSlides();
            if (sceneSettings != null) sceneSettings.showSlides();
        });
        pictureGrid.show();
    }

    private void refreshSlides() {
        mapPane.refreshSlides();
        launcherView.invalidate(); // the settings show how many there are
    }

    private void openWallpaperPicker() {
        if (pictureGrid != null) pictureGrid.close();
        launcherView.syncFromRust(); // the skin may have changed in the touch that brought us here
        final Uri current = wallpaperStore.current(launcherView.isWallpaperSkin());
        pictureGrid = new WallpaperPicker(this, current != null, new WallpaperPicker.Callback() {
            @Override
            public void onPicked(Uri uri) {
                editWallpaper(uri, false);
            }

            @Override
            public void onAdjustCurrent() {
                editWallpaper(current, true);
            }

            @Override
            public void onOtherApp() {
                openSystemPicturePicker();
            }
        });
        pictureGrid.show();
    }

    private void openSystemPicturePicker() {
        systemBridge.onDriverOpenedApp();
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("image/*");
            startActivityForResult(intent, REQ_PICK_WALLPAPER);
        } catch (Throwable e) {
            try {
                Intent fallback = new Intent(Intent.ACTION_GET_CONTENT);
                fallback.setType("image/*");
                startActivityForResult(fallback, REQ_PICK_WALLPAPER);
            } catch (Throwable ignored) {}
        }
    }

    private void dispatchRustAction(int kind, String arg) {
        if (systemBridge == null) return;
        switch (kind) {
            case NativeBridge.ACTION_LAUNCH_PACKAGE:
                systemBridge.launchPackage(arg);
                break;
            case NativeBridge.ACTION_LAUNCH_DSP:
                systemBridge.launchDspApp(arg);
                break;
            case NativeBridge.ACTION_LAUNCH_MAP:
                systemBridge.launchMapApp(arg);
                break;
            case NativeBridge.ACTION_VOLUME_UP:
                systemBridge.adjustVolume(true);
                break;
            case NativeBridge.ACTION_VOLUME_DOWN:
                systemBridge.adjustVolume(false);
                break;
            case NativeBridge.ACTION_MEDIA_PREV:
            case NativeBridge.ACTION_MEDIA_PLAY_PAUSE:
            case NativeBridge.ACTION_MEDIA_NEXT:
                systemBridge.mediaControl(kind);
                break;
            case NativeBridge.ACTION_OPEN_MEDIA_APP:
                systemBridge.openMediaApp(arg);
                break;
            case NativeBridge.ACTION_REFRESH_WEATHER:
                systemBridge.refreshWeatherAsync(true);
                break;
            case NativeBridge.ACTION_PICK_GALLERY_IMAGE:
                openWallpaperPicker();
                break;
            case NativeBridge.ACTION_OPEN_HOME_SETTINGS:
                systemBridge.openHomeSettings();
                break;
            case NativeBridge.ACTION_OPEN_NOTIFICATION_ACCESS:
                systemBridge.openNotificationAccessSettings();
                break;
            case NativeBridge.ACTION_REBUILD_BG:
                if (launcherView != null) {
                    launcherView.rebuildBackgroundBitmap();
                }
                break;
            case NativeBridge.ACTION_OPEN_SYSTEM_SETTINGS:
                systemBridge.openSystemSettings();
                break;
            case NativeBridge.ACTION_SET_SCREEN_OFF:
                applyDisplayBlackout("1".equals(arg));
                break;
            case NativeBridge.ACTION_MEDIA_SEEK:
                try {
                    systemBridge.mediaSeekTo(Long.parseLong(arg));
                } catch (Throwable ignored) {}
                break;
            case NativeBridge.ACTION_OPEN_PLAYER:
                systemBridge.openPlayer(arg);
                break;
            case NativeBridge.ACTION_OPEN_ANDROID_AUTO:
                if (!systemBridge.openAndroidAuto()) {
                    Toast.makeText(this, "จอนี้ไม่มี ZLink จึงเปิด Android Auto ไม่ได้", Toast.LENGTH_SHORT).show();
                }
                break;
            case NativeBridge.ACTION_USE_BUILTIN_WALLPAPER:
                launcherView.syncFromRust(); // the skin may have changed in the touch that brought us here
                saveWallpaper(WallpaperPicker.DEFAULT, null, new WallpaperStore.Framing(), launcherView.isWallpaperSkin());
                break;
            case NativeBridge.ACTION_REBOOT:
                if (systemBridge.canReboot()) {
                    new android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle("รีบูตจอรถ?")
                            .setMessage("เพลงและ Android Auto จะหยุดจนกว่าจอจะเปิดใหม่")
                            .setPositiveButton("รีบูต", (d, w) -> systemBridge.reboot())
                            .setNegativeButton("ยกเลิก", null)
                            .show();
                }
                break;
            case NativeBridge.ACTION_EDIT_VOLUME_LOCK:
                VolumeLockDialog.show(this, systemBridge.getLockedVolume(), systemBridge.getVolumeLevel(),
                        systemBridge.getMaxVolume(), systemBridge::setVolumeLock);
                break;
            case NativeBridge.ACTION_EDIT_SLIDESHOW:
                openSceneSettings();
                break;
            case NativeBridge.ACTION_OPEN_WIFI:
                systemBridge.openWifiSettings();
                break;
            default:
                break;
        }
    }

    private void applyDisplayBlackout(boolean off) {
        try {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            if (off) {
                lp.screenBrightness = 0.005f;
                getWindow().setAttributes(lp);
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            } else {
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
                getWindow().setAttributes(lp);
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
            applyImmersiveMode();
        } catch (Throwable ignored) {}
        if (systemBridge != null) {
            systemBridge.onDisplayBlackoutChanged(off);
        }
        if (launcherView != null) {
            launcherView.syncFromRust();
            launcherView.invalidate();
        }
    }

    // -------------------------------------------------------------------------
    // SystemBridge.UpdateListener
    // -------------------------------------------------------------------------

    @Override
    public void onSystemStateUpdated() {
        if (launcherView != null) {
            launcherView.syncFromRust();
            launcherView.invalidate();
        }
    }

    @Override
    public void onAlbumArtUpdated(Bitmap art) {
        if (launcherView != null) {
            launcherView.setAlbumArt(art);
        }
    }

    @Override
    public void onAppsLoaded() {
        if (launcherView != null) {
            launcherView.syncFromRust();
            launcherView.drainRustActions();
            launcherView.invalidate();
        }
    }
}
