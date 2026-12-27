package com.rustcar.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.SystemClock;
import android.provider.Settings;

/**
 * Starts every drive at the volume the driver locked.
 *
 * NWD units come up at the lower of their own default (17 on the K2401) and the last level, and may
 * set it some time after Android has started. So the locked level is requested several times during
 * the first minute, until the driver turns the knob or presses a volume button.
 */
final class VolumeLock {
    interface Amplifier {
        /** Current level, or -1 when unknown. */
        int level();

        void setLevel(int level);
    }

    private static final String PREFS = "volume_lock", KEY_LEVEL = "level", KEY_BOOT = "boot";
    private static final long[] CHECK_AT_MS = {1500L, 5000L, 10_000L, 20_000L, 35_000L, 50_000L};
    private static final int FORCED_CHECKS = 2; // the stored level can be stale right after a start
    private static final long PARKED_MS = 60_000L;
    private static final int KNOB_STEP = 2;

    private final Context ctx;
    private final Handler handler;
    private final Amplifier amp;
    private final SharedPreferences prefs;
    private int locked;
    private int check = -1; // next entry of CHECK_AT_MS, -1 when not restoring
    private long startedAtMs;
    private int lastSeen = -1;
    private long offAtMs = -1L;

    private final Runnable checkTask = this::runCheck;

    VolumeLock(Context ctx, Handler handler, Amplifier amp) {
        this.ctx = ctx;
        this.handler = handler;
        this.amp = amp;
        prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        locked = prefs.getInt(KEY_LEVEL, -1);
    }

    /** The locked level, or -1 when off. */
    int lockedLevel() {
        return locked;
    }

    /** Locks the current level, or removes the lock. Returns the locked level, or -1. */
    int toggle() {
        stop();
        locked = locked >= 0 ? -1 : amp.level();
        prefs.edit().putInt(KEY_LEVEL, locked).putInt(KEY_BOOT, bootCount()).apply();
        return locked;
    }

    /** Called whenever the launcher starts; only the first start after a boot restores the level. */
    void onLauncherStart() {
        int boot = bootCount();
        if (locked < 0 || prefs.getInt(KEY_BOOT, -1) == boot) return;
        prefs.edit().putInt(KEY_BOOT, boot).apply();
        restore();
    }

    void onPowerOff() {
        stop();
        if (offAtMs < 0L) offAtMs = SystemClock.elapsedRealtime();
    }

    void onPowerOn() {
        long off = offAtMs;
        offAtMs = -1L;
        if (locked >= 0 && off >= 0L && SystemClock.elapsedRealtime() - off >= PARKED_MS) restore();
    }

    void onLevelChanged(int level) {
        int before = lastSeen;
        lastSeen = level;
        if (check < 0 || level < 0 || level == locked) return;
        // From the locked level a knob moves in small steps; the unit's own reset jumps
        if (before == locked && Math.abs(level - before) <= KNOB_STEP) {
            stop();
        } else if (check >= FORCED_CHECKS) {
            amp.setLevel(locked);
        }
    }

    /** The driver changed the volume, so leave it alone. */
    void stop() {
        check = -1;
        handler.removeCallbacks(checkTask);
    }

    private void restore() {
        stop();
        check = 0;
        startedAtMs = SystemClock.uptimeMillis();
        lastSeen = amp.level();
        handler.postAtTime(checkTask, startedAtMs + CHECK_AT_MS[0]);
    }

    private void runCheck() {
        if (check < 0) return;
        if (check < FORCED_CHECKS || amp.level() != locked) amp.setLevel(locked);
        check++;
        if (check < CHECK_AT_MS.length) {
            handler.postAtTime(checkTask, startedAtMs + CHECK_AT_MS[check]);
        } else {
            stop();
        }
    }

    private int bootCount() {
        return Settings.Global.getInt(ctx.getContentResolver(), Settings.Global.BOOT_COUNT, 0);
    }
}
