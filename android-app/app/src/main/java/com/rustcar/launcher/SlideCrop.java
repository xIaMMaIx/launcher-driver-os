package com.rustcar.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Matrix;
import android.net.Uri;

import java.util.Locale;

/**
 * Which part of a slide shows, as placed by the driver. Kept as fractions of the picture, so it holds
 * for any size of the card. Main thread only, except {@link #of} and {@link #forget}.
 */
final class SlideCrop {
    static final float MAX_ZOOM = 4f;
    private static final float FOCUS_Y = 0.3f; // tall pictures lose more at the bottom, faces are near the top

    /** The point of the picture in the middle of the card; negative as long as nobody has moved it. */
    private float x = -1f, y = -1f;
    float zoom = 1f; // 1 just covers the card

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("slide_crops", Context.MODE_PRIVATE);
    }

    static SlideCrop of(Context ctx, Uri slide) {
        SlideCrop c = new SlideCrop();
        String[] f = prefs(ctx).getString(String.valueOf(slide.getLastPathSegment()), "").split(" ");
        if (f.length != 3) return c;
        try {
            float x = Float.parseFloat(f[0]), y = Float.parseFloat(f[1]), zoom = Float.parseFloat(f[2]);
            c.x = x;
            c.y = y;
            c.zoom = Math.max(1f, Math.min(MAX_ZOOM, zoom));
        } catch (NumberFormatException ignored) {}
        return c;
    }

    void save(Context ctx, Uri slide) {
        prefs(ctx).edit().putString(slide.getLastPathSegment(), String.format(Locale.US, "%.4f %.4f %.3f", x, y, zoom)).apply();
    }

    static void forget(Context ctx, Uri slide) {
        prefs(ctx).edit().remove(slide.getLastPathSegment()).apply();
    }

    private float scale(int bw, int bh, int w, int h) {
        return Math.max(w / (float) bw, h / (float) bh) * zoom;
    }

    private static float inside(float centre, float half) {
        return half >= 0.5f ? 0.5f : Math.max(half, Math.min(1f - half, centre));
    }

    /** Where a picture of bw x bh goes in a view of w x h. */
    void place(Matrix out, int bw, int bh, int w, int h) {
        float s = scale(bw, bh, w, h), halfX = w / (2f * bw * s), halfY = h / (2f * bh * s);
        float cx = x < 0f ? 0.5f : inside(x, halfX), cy = y < 0f ? halfY + (1f - 2f * halfY) * FOCUS_Y : inside(y, halfY);
        out.setScale(s, s);
        out.postTranslate(w * 0.5f - cx * bw * s, h * 0.5f - cy * bh * s);
    }

    /** Moves by view pixels and zooms around the middle. */
    void move(int bw, int bh, int w, int h, float dx, float dy, float zoomBy) {
        float s = scale(bw, bh, w, h), halfY = h / (2f * bh * s);
        if (x < 0f) x = 0.5f;
        if (y < 0f) y = halfY + (1f - 2f * halfY) * FOCUS_Y;
        x -= dx / (bw * s);
        y -= dy / (bh * s);
        zoom = Math.max(1f, Math.min(MAX_ZOOM, zoom * zoomBy));
        s = scale(bw, bh, w, h);
        x = inside(x, w / (2f * bw * s));
        y = inside(y, h / (2f * bh * s));
    }
}
