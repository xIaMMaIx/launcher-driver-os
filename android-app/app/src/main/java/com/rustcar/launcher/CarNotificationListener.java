package com.rustcar.launcher;

import android.app.Notification;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.media.session.MediaSession;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/**
 * Lightweight NotificationListenerService that powers universal MediaSession discovery
 * plus active media-notification metadata & album-art fallback across ALL Android apps
 * (Spotify, YouTube, YouTube Music, Apple Music, JOOX, Chrome, VLC, Poweramp, BT AVRCP, OEM players).
 */
public class CarNotificationListener extends NotificationListenerService {

    public interface ListenerCallback {
        void onMediaSessionsMaybeChanged();
    }

    public interface NavigationCallback {
        /** @param info the next turn, or null when navigation ended. May run on any thread. */
        void onNavigationChanged(NavigationInfo info);
    }

    /** Next turn as shown in a map app's navigation notification. */
    public static final class NavigationInfo {
        final String key;
        public final String headline; // usually the distance, sometimes with the instruction
        public final String detail;   // instruction or street
        public final String trip;     // time left, distance left, arrival time
        public final Bitmap turnIcon;

        NavigationInfo(String key, String headline, String detail, String trip, Bitmap turnIcon) {
            this.key = key;
            this.headline = headline;
            this.detail = detail;
            this.trip = trip;
            this.turnIcon = turnIcon;
        }
    }

    public static final class MediaNotificationInfo {
        public final String packageName;
        public final String title;
        public final String artist;
        public final String album;
        public final MediaSession.Token sessionToken;
        public final Bitmap artwork;

        public MediaNotificationInfo(
                String packageName,
                String title,
                String artist,
                String album,
                MediaSession.Token sessionToken,
                Bitmap artwork) {
            this.packageName = packageName;
            this.title = title;
            this.artist = artist;
            this.album = album;
            this.sessionToken = sessionToken;
            this.artwork = artwork;
        }
    }

    private static volatile ListenerCallback sCallback;
    private static volatile boolean sConnected = false;
    private static volatile CarNotificationListener sInstance;
    private static volatile NavigationCallback sNavCallback;
    private static volatile NavigationInfo sNavigation;

    public static void setNavigationCallback(NavigationCallback cb) {
        sNavCallback = cb;
        if (cb != null) cb.onNavigationChanged(sNavigation);
    }

    private static void publishNavigation(NavigationInfo info) {
        sNavigation = info;
        NavigationCallback cb = sNavCallback;
        if (cb != null) cb.onNavigationChanged(info);
    }

    private static boolean isMapApp(String pkg) {
        return "com.google.android.apps.maps".equals(pkg)
                || "com.google.android.apps.mapslite".equals(pkg)
                || "com.waze".equals(pkg);
    }

    /** Returns null for notifications that are not turn-by-turn guidance (offline maps, reviews, ...). */
    static NavigationInfo parseNavigation(Context ctx, String key, Notification n) {
        if (n == null || n.extras == null) return null;
        boolean ongoing = (n.flags & Notification.FLAG_ONGOING_EVENT) != 0;
        boolean guidance = Notification.CATEGORY_NAVIGATION.equals(n.category)
                || (ongoing && n.category == null && n.getLargeIcon() != null);
        if (!guidance) return null;
        String title = charSeqToString(n.extras.getCharSequence(Notification.EXTRA_TITLE));
        String text = charSeqToString(n.extras.getCharSequence(Notification.EXTRA_TEXT));
        String trip = charSeqToString(n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT));
        if (title.isEmpty()) {
            title = text;
            text = "";
        }
        if (title.isEmpty()) return null;
        return new NavigationInfo(key, title, text, trip, extractArtworkFromNotification(ctx, n));
    }

    public static void setCallback(ListenerCallback cb) {
        sCallback = cb;
    }

    public static boolean isConnected() {
        return sConnected;
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        sConnected = true;
        sInstance = this;
        ListenerCallback cb = sCallback;
        if (cb != null) {
            cb.onMediaSessionsMaybeChanged();
        }
        try {
            StatusBarNotification[] active = getActiveNotifications();
            if (active != null) {
                for (StatusBarNotification sbn : active) updateNavigation(sbn);
            }
        } catch (Throwable ignored) {}
    }

    private void updateNavigation(StatusBarNotification sbn) {
        if (sbn == null || !isMapApp(sbn.getPackageName())) return;
        NavigationInfo info = parseNavigation(this, sbn.getKey(), sbn.getNotification());
        NavigationInfo current = sNavigation;
        if (info != null) publishNavigation(info);
        else if (current != null && current.key.equals(sbn.getKey())) publishNavigation(null);
    }

    @Override
    public void onListenerDisconnected() {
        super.onListenerDisconnected();
        publishNavigation(null);
        sConnected = false;
        if (sInstance == this) {
            sInstance = null;
        }
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        updateNavigation(sbn);
        ListenerCallback cb = sCallback;
        if (cb != null) {
            cb.onMediaSessionsMaybeChanged();
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        NavigationInfo current = sNavigation;
        if (sbn != null && current != null && current.key.equals(sbn.getKey())) publishNavigation(null);
        ListenerCallback cb = sCallback;
        if (cb != null) {
            cb.onMediaSessionsMaybeChanged();
        }
    }

    /**
     * Extracts album artwork from an active notification posted by targetPkg.
     * Used as fallback when MediaMetadata omits raw Bitmap/URI artwork (common in Chrome, YouTube, JOOX, etc.).
     */
    public static Bitmap findNotificationArtwork(Context ctx, String targetPkg) {
        CarNotificationListener inst = sInstance;
        if (inst == null || !sConnected || targetPkg == null || targetPkg.isEmpty()) {
            return null;
        }
        try {
            StatusBarNotification[] list = inst.getActiveNotifications();
            if (list == null) return null;
            Bitmap fallback = null;
            for (StatusBarNotification sbn : list) {
                if (sbn == null || !targetPkg.equals(sbn.getPackageName())) continue;
                Notification n = sbn.getNotification();
                if (n == null) continue;
                Bitmap art = extractArtworkFromNotification(ctx, n);
                if (art == null) continue;
                if (isMediaNotification(n)) {
                    return art;
                }
                if (fallback == null) {
                    fallback = art;
                }
            }
            return fallback;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Scans active notifications for a media player notification (MediaStyle / CATEGORY_TRANSPORT / EXTRA_MEDIA_SESSION).
     */
    @SuppressWarnings("deprecation")
    public static MediaNotificationInfo findActiveMediaNotification(Context ctx) {
        CarNotificationListener inst = sInstance;
        if (inst == null || !sConnected) return null;
        try {
            StatusBarNotification[] list = inst.getActiveNotifications();
            if (list == null) return null;
            MediaNotificationInfo best = null;
            int bestScore = 0;
            for (StatusBarNotification sbn : list) {
                if (sbn == null) continue;
                Notification n = sbn.getNotification();
                if (n == null || !isMediaNotification(n)) continue;
                Bundle ex = n.extras;
                if (ex == null) continue;

                String title = charSeqToString(ex.getCharSequence(Notification.EXTRA_TITLE));
                String artist = charSeqToString(ex.getCharSequence(Notification.EXTRA_TEXT));
                String album = charSeqToString(ex.getCharSequence(Notification.EXTRA_SUB_TEXT));
                MediaSession.Token token = null;
                try {
                    token = ex.getParcelable(Notification.EXTRA_MEDIA_SESSION);
                } catch (Throwable ignored) {}

                int score = 10;
                if (token != null) score += 50;
                if (sbn.isOngoing()) score += 30;
                if (!title.isEmpty()) score += 20;
                if (Notification.CATEGORY_TRANSPORT.equals(n.category)) score += 15;

                if (score > bestScore && (!title.isEmpty() || token != null)) {
                    Bitmap art = extractArtworkFromNotification(ctx, n);
                    bestScore = score;
                    best = new MediaNotificationInfo(
                            sbn.getPackageName(),
                            title,
                            artist,
                            album,
                            token,
                            art);
                }
            }
            return best;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private static boolean isMediaNotification(Notification n) {
        if (n == null) return false;
        if (Notification.CATEGORY_TRANSPORT.equals(n.category)) return true;
        Bundle ex = n.extras;
        if (ex == null) return false;
        if (ex.containsKey(Notification.EXTRA_MEDIA_SESSION)) return true;
        String tpl = ex.getString(Notification.EXTRA_TEMPLATE);
        return tpl != null && tpl.contains("MediaStyle");
    }

    @SuppressWarnings("deprecation")
    private static Bitmap extractArtworkFromNotification(Context ctx, Notification n) {
        if (n == null) return null;
        Bundle ex = n.extras;
        if (ex != null) {
            try {
                Object pic = ex.get(Notification.EXTRA_PICTURE);
                if (pic instanceof Bitmap && !((Bitmap) pic).isRecycled()) {
                    return (Bitmap) pic;
                }
            } catch (Throwable ignored) {}
            try {
                Object big = ex.get(Notification.EXTRA_LARGE_ICON_BIG);
                if (big instanceof Bitmap && !((Bitmap) big).isRecycled()) {
                    return (Bitmap) big;
                } else if (big instanceof Icon && ctx != null) {
                    Bitmap b = iconToBitmap(ctx, (Icon) big);
                    if (b != null) return b;
                }
            } catch (Throwable ignored) {}
            try {
                Object lg = ex.get(Notification.EXTRA_LARGE_ICON);
                if (lg instanceof Bitmap && !((Bitmap) lg).isRecycled()) {
                    return (Bitmap) lg;
                } else if (lg instanceof Icon && ctx != null) {
                    Bitmap b = iconToBitmap(ctx, (Icon) lg);
                    if (b != null) return b;
                }
            } catch (Throwable ignored) {}
        }
        try {
            Icon icon = n.getLargeIcon();
            if (icon != null && ctx != null) {
                return iconToBitmap(ctx, icon);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Bitmap iconToBitmap(Context ctx, Icon icon) {
        try {
            Drawable d = icon.loadDrawable(ctx);
            if (d == null) return null;
            if (d instanceof BitmapDrawable) {
                Bitmap b = ((BitmapDrawable) d).getBitmap();
                if (b != null && !b.isRecycled()) return b;
            }
            int w = Math.max(1, Math.min(d.getIntrinsicWidth() > 0 ? d.getIntrinsicWidth() : 256, 384));
            int h = Math.max(1, Math.min(d.getIntrinsicHeight() > 0 ? d.getIntrinsicHeight() : 256, 384));
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            d.setBounds(0, 0, w, h);
            d.draw(c);
            return out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String charSeqToString(CharSequence cs) {
        return cs == null ? "" : cs.toString().trim();
    }
}
