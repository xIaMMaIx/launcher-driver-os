package com.rustcar.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.net.Uri;
import android.os.SystemClock;
import android.view.View;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The pictures from {@link Pictures#findForSlideshow}, one after the other, each arriving in another way. Without any picture it
 * shows the wallpaper.
 */
final class SlideshowView extends View {
    private static final long SHOW_MS = 12_000L, CHANGE_MS = 900L, RESCAN_MS = 300_000L;

    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Matrix matrix = new Matrix();
    private final Runnable next = this::loadNext;
    private ExecutorService exec;
    private Bitmap shown, before;
    private SlideCrop shownCrop, beforeCrop;
    private Uri shownUri;
    private long shownAtMs;
    private int change; // how the picture on show arrived: 0 fades in, 1 pushes, 2 zooms, 3 is uncovered
    private boolean running;
    private volatile boolean rescan = true;
    // Used on the loader thread only
    private final List<Uri> queue = new ArrayList<>();
    private List<Uri> pictures = Collections.emptyList();
    private long scannedAtMs;

    SlideshowView(Context context) {
        super(context);
    }

    void setRunning(boolean run) {
        if (run == running) return;
        running = run;
        removeCallbacks(next);
        if (run) post(next);
    }

    /** The choice of pictures changed, or the part of one that shows. */
    void refresh() {
        rescan = true;
        shownUri = null; // load it again even if it is the only one
        removeCallbacks(next);
        if (running) post(next);
    }

    /** Frees the pictures; the slideshow starts again with the next {@link #setRunning}. */
    void release() {
        setRunning(false);
        if (exec != null) exec.shutdownNow();
        exec = null;
        shown = before = null;
        shownUri = null;
    }

    private void loadNext() {
        int w = getWidth(), h = getHeight();
        if (!running) return;
        if (w == 0 || h == 0) {
            postDelayed(next, 200L);
            return;
        }
        if (exec == null) exec = Executors.newSingleThreadExecutor();
        ExecutorService mine = exec;
        Uri current = shownUri;
        mine.execute(() -> {
            Uri uri = pick(current);
            SlideCrop crop = SlideCrop.of(getContext(), uri);
            Bitmap b = uri.equals(current) ? null : Pictures.load(getContext(), uri,
                    Math.round(w * crop.zoom), Math.round(h * crop.zoom), Bitmap.Config.ARGB_8888);
            post(() -> {
                if (exec != mine) return; // released meanwhile
                if (b != null) show(uri, b, crop);
                removeCallbacks(next);
                if (running) postDelayed(next, b == null && !uri.equals(current) ? 1000L : SHOW_MS);
            });
        });
    }

    private void show(Uri uri, Bitmap b, SlideCrop crop) {
        before = shown;
        beforeCrop = shownCrop;
        shown = b;
        shownCrop = crop;
        shownUri = uri;
        change = (change + 1) % 4;
        shownAtMs = SystemClock.uptimeMillis();
        invalidate();
    }

    private Uri pick(Uri current) {
        long now = SystemClock.elapsedRealtime();
        if (rescan || now - scannedAtMs >= RESCAN_MS) {
            rescan = false;
            scannedAtMs = now;
            List<Uri> found = Pictures.findForSlideshow(getContext());
            if (!found.equals(pictures)) {
                pictures = found;
                queue.clear();
            }
        }
        if (pictures.isEmpty()) {
            Uri wallpaper = new WallpaperStore(getContext()).current(true);
            return wallpaper != null ? wallpaper : WallpaperPicker.DEFAULT;
        }
        if (queue.isEmpty()) {
            queue.addAll(pictures);
            Collections.shuffle(queue);
            // Not the same picture twice in a row
            if (queue.size() > 1 && queue.get(queue.size() - 1).equals(current)) Collections.swap(queue, 0, queue.size() - 1);
        }
        return queue.remove(queue.size() - 1);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (shown == null) return;
        float t = Math.min(1f, (SystemClock.uptimeMillis() - shownAtMs) / (float) CHANGE_MS);
        if (t >= 1f) before = null;
        float left = 1f - t, eased = 1f - left * left * left;
        int w = getWidth(), h = getHeight();
        if (before == null) {
            drawCover(canvas, shown, shownCrop, Math.round(255 * t), 0f, 1f);
        } else if (change == 1) {
            drawCover(canvas, before, beforeCrop, 255, -w * eased, 1f);
            drawCover(canvas, shown, shownCrop, 255, w * (1f - eased), 1f);
        } else if (change == 3) {
            drawCover(canvas, before, beforeCrop, 255, 0f, 1f);
            canvas.save();
            canvas.clipRect(w * (1f - eased), 0f, w, h);
            drawCover(canvas, shown, shownCrop, 255, 0f, 1f);
            canvas.restore();
        } else {
            boolean zoom = change == 2;
            drawCover(canvas, before, beforeCrop, 255, 0f, zoom ? 1f + 0.12f * eased : 1f);
            drawCover(canvas, shown, shownCrop, Math.round(255 * t), 0f, zoom ? 1.12f - 0.12f * eased : 1f);
        }
        if (t < 1f) postInvalidateOnAnimation();
    }

    private void drawCover(Canvas canvas, Bitmap b, SlideCrop crop, int alpha, float dx, float zoom) {
        crop.place(matrix, b.getWidth(), b.getHeight(), getWidth(), getHeight());
        matrix.postScale(zoom, zoom, getWidth() * 0.5f, getHeight() * 0.5f);
        matrix.postTranslate(dx, 0f);
        if (dx != 0f) { // pictures wider than the card must not reach into each other
            canvas.save();
            canvas.clipRect(dx, 0f, dx + getWidth(), getHeight());
        }
        paint.setAlpha(alpha);
        canvas.drawBitmap(b, matrix, paint);
        if (dx != 0f) canvas.restore();
    }
}
