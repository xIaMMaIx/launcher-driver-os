package com.rustcar.launcher;

/**
 * Decides when a weather request may start: one at a time, every {@link #SYNC_INTERVAL_MS}
 * after a success, and with exponential backoff after a failure.
 *
 * Pure Java (no Android types). All times are SystemClock.elapsedRealtime() values, because the
 * wall clock on head units jumps when GPS/NTP time arrives after boot. Main thread only.
 */
final class WeatherSyncPolicy {

    static final long SYNC_INTERVAL_MS = 50L * 60L * 1000L;
    static final long WAKE_DEBOUNCE_MS = 60L * 1000L;
    static final long RETRY_MIN_MS = 30L * 1000L;
    static final long RETRY_MAX_MS = 5L * 60L * 1000L;

    private boolean inFlight = false;
    private boolean hasSuccess = false;
    private boolean successUsedGps = false;
    private long lastSuccessMs = 0L;
    private int failures = 0;
    private long nextRetryMs = 0L;

    /** Scheduled/automatic sync: respects both the sync interval and the retry backoff. */
    boolean isDue(long now) {
        if (inFlight) return false;
        if (failures > 0) return now >= nextRetryMs;
        return !hasSuccess || now - lastSuccessMs >= SYNC_INTERVAL_MS;
    }

    /** A GPS fix may replace fallback-location weather early, but never skips the backoff. */
    boolean isDueForGpsFix(long now) {
        if (inFlight) return false;
        if (failures > 0) return now >= nextRetryMs;
        return !successUsedGps || isDue(now);
    }

    /** Ignition/screen wake: refresh at once unless the data is under a minute old. */
    boolean isDueOnWake(long now) {
        return !inFlight && (!hasSuccess || now - lastSuccessMs >= WAKE_DEBOUNCE_MS);
    }

    /** Claims the single request slot. Returns false if a request is already queued or running. */
    boolean tryBegin() {
        if (inFlight) return false;
        inFlight = true;
        return true;
    }

    void onSuccess(long now, boolean usedGps) {
        inFlight = false;
        hasSuccess = true;
        successUsedGps |= usedGps;
        lastSuccessMs = now;
        failures = 0;
    }

    void onFailure(long now) {
        inFlight = false;
        long delay = Math.min(RETRY_MAX_MS, RETRY_MIN_MS << Math.min(failures, 4));
        failures++;
        nextRetryMs = now + delay;
    }

    /** Request aborted by ACC OFF / screen off: not a network failure, so no backoff. */
    void onCancelled() {
        inFlight = false;
    }

    /** Makes a pending retry due immediately. Returns false if nothing is waiting to be retried. */
    boolean onNetworkAvailable(long now) {
        if (inFlight || failures == 0) return false;
        nextRetryMs = now;
        return true;
    }

    /** Delay until the next automatic sync, or -1 while a request runs (its result reschedules). */
    long nextDelayMs(long now) {
        if (inFlight) return -1L;
        long due = failures > 0 ? nextRetryMs
                : hasSuccess ? lastSuccessMs + SYNC_INTERVAL_MS
                : now;
        return Math.max(1000L, due - now);
    }
}
