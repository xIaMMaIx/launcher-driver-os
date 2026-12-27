package com.rustcar.launcher;

import android.Manifest;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Finds and reads the pictures on the device and on USB drives. Not for the main thread. */
final class Pictures {
    private static final int MAX_PICTURES = 600;
    private static final int MIN_WIDTH = 600; // leaves out icons and thumbnails other apps keep

    /** Which pictures to look for, by whether they lie in a folder called "Slideshow". */
    enum Where {
        ANYWHERE, IN_SLIDESHOW, OUTSIDE_SLIDESHOW;

        boolean accepts(String path) {
            if (this == ANYWHERE) return true;
            boolean inside = path != null && path.toLowerCase(Locale.ROOT).contains("/slideshow/");
            return inside == (this == IN_SLIDESHOW);
        }
    }

    private Pictures() {}

    static String permission() {
        return Build.VERSION.SDK_INT >= 33 ? "android.permission.READ_MEDIA_IMAGES" : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    /** The chosen ones; without any, those inside a folder called "Slideshow"; otherwise all pictures. */
    static List<Uri> findForSlideshow(Context ctx) {
        List<Uri> chosen = SlideStore.list(ctx);
        if (chosen.isEmpty()) chosen = find(ctx, Where.IN_SLIDESHOW);
        return chosen.isEmpty() ? find(ctx, Where.ANYWHERE) : chosen;
    }

    /** Slow: reads the size of every picture. Stops early when the thread is interrupted. */
    static List<Uri> find(Context ctx, Where where) {
        List<Uri> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Uri table = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        String[] cols = {MediaStore.Images.Media._ID, MediaStore.Images.Media.DATA};
        try (Cursor c = ctx.getContentResolver().query(
                table, cols, null, null, MediaStore.Images.Media.DATE_MODIFIED + " DESC")) {
            while (c != null && c.moveToNext() && out.size() < MAX_PICTURES && !Thread.currentThread().isInterrupted()) {
                if (c.getString(1) != null) seen.add(c.getString(1));
                if (!where.accepts(c.getString(1))) continue;
                Uri uri = ContentUris.withAppendedId(table, c.getLong(0));
                if (isLargeEnough(ctx, uri)) out.add(uri);
            }
        } catch (Throwable ignored) {}
        // Android does not always index USB drives, so look there directly
        File[] volumes = new File("/storage").listFiles();
        if (volumes != null) {
            for (File v : volumes) {
                if (!"emulated".equals(v.getName()) && !"self".equals(v.getName())) scan(ctx, v, 4, where, seen, out);
            }
        }
        return out;
    }

    private static boolean isLargeEnough(Context ctx, Uri uri) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        try (InputStream in = WallpaperStore.open(ctx, uri)) {
            BitmapFactory.decodeStream(in, null, opts);
        } catch (Throwable t) {
            return false;
        }
        return opts.outWidth >= MIN_WIDTH;
    }

    private static void scan(Context ctx, File dir, int depth, Where where, Set<String> seen, List<Uri> out) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (out.size() >= MAX_PICTURES || Thread.currentThread().isInterrupted()) return;
            String name = f.getName().toLowerCase(Locale.ROOT);
            if (name.startsWith(".")) continue;
            if (f.isDirectory()) {
                if (depth > 0) scan(ctx, f, depth - 1, where, seen, out);
            } else if ((name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png") || name.endsWith(".webp"))
                    && where.accepts(f.getPath()) && seen.add(f.getPath()) && isLargeEnough(ctx, Uri.fromFile(f))) {
                out.add(Uri.fromFile(f));
            }
        }
    }

    /** Decodes a picture the right way up, just large enough to cover w x h. Null when unreadable. */
    static Bitmap load(Context ctx, Uri uri, int w, int h, Bitmap.Config config) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            try (InputStream in = WallpaperStore.open(ctx, uri)) {
                BitmapFactory.decodeStream(in, null, opts);
            }
            int sample = 1;
            while (opts.outWidth / (sample * 2) >= w && opts.outHeight / (sample * 2) >= h) sample *= 2;
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = sample;
            opts.inPreferredConfig = config;
            Bitmap b;
            try (InputStream in = WallpaperStore.open(ctx, uri)) {
                b = BitmapFactory.decodeStream(in, null, opts);
            }
            return b == null ? null : WallpaperStore.upright(ctx, uri, b);
        } catch (Throwable t) {
            return null;
        }
    }
}
