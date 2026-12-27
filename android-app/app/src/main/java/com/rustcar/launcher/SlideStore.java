package com.rustcar.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The launcher's own copies of the pictures chosen for the slideshow, so they keep showing after
 * the USB drive is gone. Only copies are ever deleted here, never the originals.
 */
final class SlideStore {
    private static final int COPY_W = 1600, COPY_H = 1000; // plenty for a card on any head unit
    private static volatile int count = -1;

    private SlideStore() {}

    private static File dir(Context ctx) {
        return new File(ctx.getFilesDir(), "slideshow");
    }

    /** The copies, oldest first. */
    static List<Uri> list(Context ctx) {
        File[] files = dir(ctx).listFiles((d, name) -> name.endsWith(".jpg"));
        List<Uri> out = new ArrayList<>();
        if (files != null) {
            Arrays.sort(files, (a, b) -> {
                int byAge = Long.compare(a.lastModified(), b.lastModified());
                return byAge != 0 ? byAge : a.getName().compareTo(b.getName());
            });
            for (File f : files) out.add(Uri.fromFile(f));
        }
        count = out.size();
        return out;
    }

    /** Cheap enough to call while drawing. */
    static int count(Context ctx) {
        if (count < 0) list(ctx);
        return count;
    }

    /** Where the copy of this picture is or would be. The same picture always gives the same file. */
    static File fileFor(Context ctx, Uri uri) throws IOException {
        try (InputStream in = WallpaperStore.open(ctx, uri)) {
            MessageDigest sha = MessageDigest.getInstance("SHA-1");
            byte[] buf = new byte[16384];
            for (int n; (n = in.read(buf)) > 0; ) sha.update(buf, 0, n);
            StringBuilder name = new StringBuilder();
            for (byte b : sha.digest()) name.append(String.format("%02x", b));
            return new File(dir(ctx), name + ".jpg");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    /** Slow. Returns the copy, or null when the picture cannot be read or there is no room for it. */
    static Uri add(Context ctx, Uri uri) {
        try {
            File file = fileFor(ctx, uri);
            if (!file.exists()) {
                Bitmap b = Pictures.load(ctx, uri, COPY_W, COPY_H, Bitmap.Config.ARGB_8888);
                if (b == null || !(dir(ctx).isDirectory() || dir(ctx).mkdirs())) return null;
                try {
                    WallpaperStore.write(b, file, 90);
                } finally {
                    b.recycle();
                }
            }
            return Uri.fromFile(file);
        } catch (Throwable t) {
            android.util.Log.w("SlideStore", "Could not copy the picture", t);
            return null;
        } finally {
            count = -1;
        }
    }

    static void remove(Context ctx, Uri copy) {
        File f = new File(String.valueOf(copy.getPath()));
        if (dir(ctx).equals(f.getParentFile())) f.delete();
        SlideCrop.forget(ctx, copy);
        count = -1;
    }
}
