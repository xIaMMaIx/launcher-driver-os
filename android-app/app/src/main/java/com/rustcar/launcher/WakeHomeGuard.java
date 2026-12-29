package com.rustcar.launcher;

/**
 * Brings the launcher back when the unit opens its own Bluetooth music screen after the ignition is
 * switched on.
 *
 * NWD units resume their last sound source on every start and put its screen on top. For a short
 * time after a start this returns to the launcher, but it leaves alone ZLink (Android Auto and
 * CarPlay) and whatever the driver opened from the launcher.
 *
 * Main thread only. Holds no Android types, so the timing can be tested off the unit.
 */
final class WakeHomeGuard {
    interface Host {
        /** Milliseconds that keep counting while the unit sleeps. */
        long now();

        /** Runs {@link #check()} after a delay, replacing an earlier request. */
        void scheduleCheck(long delayMs);

        void cancelCheck();

        boolean isZlinkActive();

        /** @param homeKey send the unit's HOME key, because opening the launcher directly did not work */
        void goHome(boolean homeKey);
    }

    /** The unit's own number for its Bluetooth music app. */
    static final int APP_BT_MUSIC = 15;

    private static final long WINDOW_MS = 16_000L;
    private static final long LATE_MEDIA_MS = 45_000L, LATE_MEDIA_WINDOW_MS = 8_000L;
    private static final long SCREEN_ONLY_OFF_MS = 60_000L; // shorter: the driver just rested the screen
    private static final long BT_DELAY_MS = 300L, UNKNOWN_DELAY_MS = 1500L, RETRY_MS = 900L;
    private static final int BT_RETURNS = 4, UNKNOWN_RETURNS = 1;

    private final Host host;
    private boolean visible;
    private boolean front = true; // false once another app covered the launcher while the screen was on
    private boolean frontAtOff = true;
    private long offAtMs = -1L;
    private boolean ignitionOff;
    private long wokeAtMs = -1L; // -1 when not guarding
    private long untilMs;
    private int returns;
    private int tries;
    private boolean btMusicSeen;

    WakeHomeGuard(Host host) {
        this.host = host;
    }

    void onColdStart() {
        arm(true);
    }

    /** @param ignition true for a signal of the ignition itself, false when only the screen went off */
    void onOff(boolean ignition) {
        if (offAtMs < 0L) {
            offAtMs = host.now();
            frontAtOff = front;
        }
        ignitionOff |= ignition;
        disarm();
    }

    void onWake() {
        if (offAtMs < 0L) return;
        boolean started = ignitionOff || host.now() - offAtMs >= SCREEN_ONLY_OFF_MS;
        offAtMs = -1L;
        ignitionOff = false;
        if (started) arm(frontAtOff);
    }

    void onVisible() {
        visible = true;
        front = true;
        tries = 0;
        btMusicSeen = false;
        host.cancelCheck();
    }

    /** @param screenOn false when the launcher was hidden only because the screen went off */
    void onHidden(boolean screenOn) {
        visible = false;
        if (screenOn) front = false;
        if (isGuarding()) scheduleCheck();
    }

    /** The unit reports one of its own apps coming to or leaving the front. */
    void onUnitApp(int appId) {
        if (appId != APP_BT_MUSIC || !isGuarding() || visible) return;
        btMusicSeen = true;
        scheduleCheck();
    }

    /** The unit resumes its last sound source, which can happen late. */
    void onUnitMediaResumed() {
        if (wokeAtMs < 0L) return;
        long now = host.now();
        if (now - wokeAtMs >= LATE_MEDIA_MS) return;
        untilMs = Math.max(untilMs, now + LATE_MEDIA_WINDOW_MS);
        if (!visible) scheduleCheck();
    }

    /** The driver chose something, so nothing may be taken away any more. */
    void disarm() {
        wokeAtMs = -1L;
        host.cancelCheck();
    }

    void check() {
        if (!isGuarding() || visible) return;
        if (host.isZlinkActive()) {
            disarm();
            return;
        }
        if (tries == 0) {
            // Without a report from the unit it may be any app: return once, and only if the
            // launcher was what the driver left on the screen
            if (!btMusicSeen && !frontAtOff) return;
            if (returns >= (btMusicSeen ? BT_RETURNS : UNKNOWN_RETURNS)) return;
            returns++;
        } else if (tries > 1) {
            return;
        }
        boolean homeKey = tries == 1;
        tries++;
        host.scheduleCheck(RETRY_MS);
        host.goHome(homeKey); // last, as it may end the guard
    }

    private void arm(boolean launcherWasFront) {
        frontAtOff = launcherWasFront;
        wokeAtMs = host.now();
        untilMs = wokeAtMs + WINDOW_MS;
        returns = 0;
        tries = 0;
        btMusicSeen = false;
        if (!visible) scheduleCheck();
    }

    private void scheduleCheck() {
        if (tries == 0) host.scheduleCheck(btMusicSeen ? BT_DELAY_MS : UNKNOWN_DELAY_MS);
    }

    private boolean isGuarding() {
        return wokeAtMs >= 0L && host.now() < untilMs;
    }
}
