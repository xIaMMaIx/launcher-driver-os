package com.rustcar.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.net.Uri;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

/**
 * A picture of the driver's own behind the road. It is placed so that its horizon meets the road's,
 * and the road takes its light from the picture. The original file is never touched.
 */
final class ScenePhoto {
    static final int W = 1200, H = 524, HORIZON = 404; // the sky picture of the city scene
    static final float MAX_ZOOM = 3f;
    private static final int COPY_SIZE = 1800;

    /** A picture ready to be the city scene's sky. */
    static final class Sky {
        Bitmap bitmap;
        final float[] light = new float[3], paving = new float[3];
        float night; // 1 = street lamps on, wet road; 0 = daylight
    }

    final String id;
    final File file;
    float horizon;         // height of the horizon in the picture, 0 top to 1 bottom
    float x = W * 0.5f;    // where the middle of the picture goes
    float zoom = 1f;

    private ScenePhoto(File file, String id) {
        this.file = file;
        this.id = id;
    }

    private static File dir(Context ctx) {
        return new File(ctx.getFilesDir(), "scenes");
    }

    static ScenePhoto parse(Context ctx, String line) {
        String[] f = line.split(" ");
        if (f.length != 4) return null;
        ScenePhoto p = new ScenePhoto(new File(dir(ctx), f[0] + ".jpg"), f[0]);
        if (!p.file.exists()) return null;
        try {
            p.horizon = Float.parseFloat(f[1]);
            p.x = Float.parseFloat(f[2]);
            p.zoom = Float.parseFloat(f[3]);
        } catch (NumberFormatException e) {
            return null;
        }
        return p;
    }

    String serialize() {
        return String.format(Locale.US, "%s %.4f %.1f %.3f", id, horizon, x, zoom);
    }

    /** Slow. Copies the picture into the app and guesses its horizon. Null when it cannot be read. */
    static ScenePhoto add(Context ctx, Uri uri) {
        Bitmap b = Pictures.load(ctx, uri, COPY_SIZE / 2, COPY_SIZE / 2, Bitmap.Config.ARGB_8888);
        if (b == null) return null;
        try {
            float k = Math.min(1f, COPY_SIZE / (float) Math.max(b.getWidth(), b.getHeight()));
            if (k < 1f) {
                b = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * k)),
                        Math.max(1, Math.round(b.getHeight() * k)), true);
            }
            if (!(dir(ctx).isDirectory() || dir(ctx).mkdirs())) return null;
            String id = "p" + System.currentTimeMillis();
            ScenePhoto p = new ScenePhoto(new File(dir(ctx), id + ".jpg"), id);
            WallpaperStore.write(b, p.file, 90);
            p.horizon = guessHorizon(b);
            return p;
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            android.util.Log.w("ScenePhoto", "Could not copy the picture", e);
            return null;
        }
    }

    Bitmap read() {
        return BitmapFactory.decodeFile(file.getPath());
    }

    /** The split into an upper and a lower part whose colours differ most. */
    private static float guessHorizon(Bitmap b) {
        final int cols = 16, rows = 64;
        int[] px = new int[cols * rows];
        Bitmap.createScaledBitmap(b, cols, rows, true).getPixels(px, 0, cols, 0, 0, cols, rows);
        float[][] row = new float[rows][3];
        float[] total = new float[3];
        for (int i = 0; i < px.length; i++) {
            for (int e = 0; e < 3; e++) {
                float v = (px[i] >> (16 - 8 * e) & 255) / (float) cols;
                row[i / cols][e] += v;
                total[e] += v;
            }
        }
        float[] above = new float[3];
        float best = 0f, at = 0.65f;
        for (int y = 0; y < 56; y++) {
            if (y >= 24) {
                float d = 0f;
                for (int e = 0; e < 3; e++) {
                    float diff = above[e] / y - (total[e] - above[e]) / (rows - y);
                    d += diff * diff;
                }
                d *= y * (rows - y);
                if (d > best) {
                    best = d;
                    at = y / (float) rows;
                }
            }
            for (int e = 0; e < 3; e++) above[e] += row[y][e];
        }
        return at;
    }

    private float scale(Bitmap b) {
        return Math.max(W / (float) b.getWidth(), HORIZON / (horizon * b.getHeight())) * zoom;
    }

    /** Moves the picture by scene pixels and zooms it, within what still fills the frame. */
    void move(Bitmap b, float dx, float dy, float zoomBy) {
        horizon -= dy / (b.getHeight() * scale(b));
        x += dx;
        zoom = Math.max(1f, Math.min(MAX_ZOOM, zoom * zoomBy));
        clamp(b);
    }

    private void clamp(Bitmap b) {
        horizon = Math.max(0.2f, Math.min(1f, horizon));
        float spare = Math.max(0f, (b.getWidth() * scale(b) - W) * 0.5f);
        x = Math.max(W * 0.5f - spare, Math.min(W * 0.5f + spare, x));
    }

    Sky compose(Bitmap b) {
        clamp(b);
        Sky out = new Sky();
        out.bitmap = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out.bitmap);
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        float k = scale(b), h = b.getHeight() * k, top = HORIZON - horizon * h, bottom = top + h;
        Matrix m = new Matrix();
        m.setScale(k, k);
        m.postTranslate(x - b.getWidth() * k * 0.5f, top);
        c.drawBitmap(b, m, paint);
        if (bottom < H) { // not enough ground in the picture: mirror it
            m.postScale(1f, -1f, 0f, bottom);
            c.drawBitmap(b, m, paint);
        }
        Bitmap small = Bitmap.createScaledBitmap(
                Bitmap.createBitmap(out.bitmap, 0, 120, W, HORIZON - 120), 24, 8, true);
        int[] px = new int[24 * 8];
        small.getPixels(px, 0, 24, 0, 0, 24, 8);
        float[] mean = new float[3];
        for (int p : px) for (int e = 0; e < 3; e++) mean[e] += (p >> (16 - 8 * e) & 255) / 255f / px.length;
        float light = mean[0] * 0.3f + mean[1] * 0.59f + mean[2] * 0.11f + 0.001f;
        for (int e = 0; e < 3; e++) {
            float tint = Math.max(0.55f, Math.min(1.6f, mean[e] / light)) * 0.6f + 0.4f;
            out.light[e] = tint * (0.42f + light * 1.05f);
            out.paving[e] = tint * 2.1f;
        }
        out.night = 1f - Math.max(0f, Math.min(1f, (light - 0.38f) / 0.17f));
        return out;
    }
}
