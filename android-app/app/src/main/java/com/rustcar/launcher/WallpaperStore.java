package com.rustcar.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.media.ExifInterface;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Reads pictures and saves the part the user framed as the background. Each skin keeps its own
 * background, plus the whole picture and the framing so it can be adjusted again later.
 */
final class WallpaperStore {
    /** Which part of the picture fills the screen, independent of either one's resolution. */
    static final class Framing {
        static final float MAX_ZOOM = 5f;
        float zoom = 1f; // 1 = the smallest size that still covers the screen
        float cx = 0.5f, cy = 0.5f; // point of the picture at the middle of the screen, 0..1

        float scale(int picW, int picH, int w, int h) {
            return Math.max((float) w / picW, (float) h / picH) * zoom;
        }

        /** Keeps the picture covering the whole screen. */
        void clamp(int picW, int picH, int w, int h) {
            zoom = Math.max(1f, Math.min(MAX_ZOOM, zoom));
            float s = scale(picW, picH, w, h);
            float hx = Math.min(0.5f, w / (2f * s * picW)), hy = Math.min(0.5f, h / (2f * s * picH));
            cx = Math.max(hx, Math.min(1f - hx, cx));
            cy = Math.max(hy, Math.min(1f - hy, cy));
        }

        void toMatrix(Matrix out, int picW, int picH, int w, int h) {
            float s = scale(picW, picH, w, h);
            out.setScale(s, s);
            out.postTranslate(w * 0.5f - cx * picW * s, h * 0.5f - cy * picH * s);
        }
    }

    private static final String PREFS = "wallpaper_framing";
    private static final int MAX_SIDE = 4096; // larger textures fail on many head unit GPUs
    private static final long MAX_PIXELS = 8_000_000L;

    private final Context ctx;

    WallpaperStore(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    private File background(boolean pictureSkin) {
        return new File(ctx.getFilesDir(), pictureSkin ? "custom_bg_picture.jpg" : "custom_bg.jpg");
    }

    private File source(boolean pictureSkin) {
        return new File(ctx.getFilesDir(), pictureSkin ? "wallpaper_source_picture.jpg" : "wallpaper_source.jpg");
    }

    /** The picture in use, or null when there is none that can be adjusted. */
    Uri current(boolean pictureSkin) {
        File f = source(pictureSkin);
        // Backgrounds saved before the whole picture was kept; the glass skin's is already darkened
        if (!f.exists() && pictureSkin) f = background(true);
        return f.exists() ? Uri.fromFile(f) : null;
    }

    Framing savedFraming(boolean pictureSkin) {
        Framing f = new Framing();
        if (!source(pictureSkin).exists()) return f;
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String k = pictureSkin ? "picture_" : "glass_";
        f.zoom = p.getFloat(k + "zoom", 1f);
        f.cx = p.getFloat(k + "x", 0.5f);
        f.cy = p.getFloat(k + "y", 0.5f);
        return f;
    }

    private static InputStream open(Context ctx, Uri uri) throws IOException {
        InputStream in = WallpaperPicker.DEFAULT.equals(uri)
                ? ctx.getAssets().open(WallpaperPicker.DEFAULT_ASSET)
                : ctx.getContentResolver().openInputStream(uri);
        if (in == null) throw new IOException("No data for the picture");
        return in;
    }

    /** Decodes a picture the right way up, small enough to draw. Returns null when it cannot be read. */
    Bitmap load(Uri uri) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            try (InputStream in = open(ctx, uri)) {
                BitmapFactory.decodeStream(in, null, opts);
            }
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null;
            int sample = 1;
            while (Math.max(opts.outWidth, opts.outHeight) / sample > MAX_SIDE
                    || (long) (opts.outWidth / sample) * (opts.outHeight / sample) > MAX_PIXELS) {
                sample *= 2;
            }
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = sample;
            Bitmap b;
            try (InputStream in = open(ctx, uri)) {
                b = BitmapFactory.decodeStream(in, null, opts);
            }
            return b == null ? null : upright(ctx, uri, b);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Phone cameras store portrait photos sideways with a note on how to turn them. */
    static Bitmap upright(Context ctx, Uri uri, Bitmap b) {
        int degrees = 0;
        try (InputStream in = open(ctx, uri)) {
            switch (new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0)) {
                case ExifInterface.ORIENTATION_ROTATE_90: degrees = 90; break;
                case ExifInterface.ORIENTATION_ROTATE_180: degrees = 180; break;
                case ExifInterface.ORIENTATION_ROTATE_270: degrees = 270; break;
                default: return b;
            }
        } catch (Throwable t) {
            return b;
        }
        Matrix m = new Matrix();
        m.setRotate(degrees);
        Bitmap turned = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        if (turned != b) b.recycle();
        return turned;
    }

    /**
     * Saves the framed part as the background. Returns its path, or null on failure.
     *
     * @param pictureSkin keep the picture's own brightness; the glass skin darkens it behind its panels
     */
    String save(Uri uri, Bitmap picture, Framing framing, int w, int h, boolean pictureSkin) {
        float shrink = Math.min(1f, Math.min(1920f / w, 1200f / h));
        int tw = Math.round(w * shrink), th = Math.round(h * shrink);
        try {
            framing.clamp(picture.getWidth(), picture.getHeight(), tw, th);
            Matrix m = new Matrix();
            framing.toMatrix(m, picture.getWidth(), picture.getHeight(), tw, th);
            Bitmap out = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            c.drawColor(0xFF000000);
            c.drawBitmap(picture, m, new Paint(Paint.FILTER_BITMAP_FLAG));
            if (!pictureSkin) NativeBridge.nativeRenderBackground(out, 6);

            File source = source(pictureSkin);
            if (!Uri.fromFile(source).equals(uri)) write(picture, source, 92);
            write(out, background(pictureSkin), 90);
            out.recycle();
            String k = pictureSkin ? "picture_" : "glass_";
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putFloat(k + "zoom", framing.zoom).putFloat(k + "x", framing.cx).putFloat(k + "y", framing.cy)
                    .apply();
            return background(pictureSkin).getAbsolutePath();
        } catch (Throwable t) {
            android.util.Log.w("WallpaperStore", "Could not save the background", t);
            return null;
        }
    }

    private static void write(Bitmap b, File file, int quality) throws IOException {
        File tmp = new File(file.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            if (!b.compress(Bitmap.CompressFormat.JPEG, quality, out)) throw new IOException("compress");
        }
        if (!tmp.renameTo(file)) throw new IOException("rename");
    }
}
