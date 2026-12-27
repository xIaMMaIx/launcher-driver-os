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
 * The pictures from {@link Pictures#findForSlideshow}, one after the other. Without any picture it
 * shows the wallpaper.
 */
final class SlideshowView extends View {
    private static final long SHOW_MS = 12_000L, FADE_MS = 900L, RESCAN_MS = 300_000L;
    private static final float FOCUS_Y = 0.3f; // tall pictures lose more at the bottom, faces are near the top

    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Matrix matrix = new Matrix();
    private final Runnable next = this::loadNext;
    private ExecutorService exec;
    private Bitmap shown, before;
    private Uri shownUri;
    private long shownAtMs;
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

    /** The choice of pictures changed. */
    void refresh() {
        rescan = true;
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
            Bitmap b = uri.equals(current) ? null : Pictures.load(getContext(), uri, w, h, Bitmap.Config.ARGB_8888);
            post(() -> {
                if (exec != mine) return; // released meanwhile
                if (b != null) show(uri, b);
                removeCallbacks(next);
                if (running) postDelayed(next, b == null && !uri.equals(current) ? 1000L : SHOW_MS);
            });
        });
    }

    private void show(Uri uri, Bitmap b) {
        before = shown;
        shown = b;
        shownUri = uri;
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
        float t = Math.min(1f, (SystemClock.uptimeMillis() - shownAtMs) / (float) FADE_MS);
        if (t >= 1f) before = null;
        if (before != null) drawCover(canvas, before, 255);
        drawCover(canvas, shown, Math.round(255 * t));
        if (t < 1f) postInvalidateOnAnimation();
    }

    private void drawCover(Canvas canvas, Bitmap b, int alpha) {
        float s = Math.max((float) getWidth() / b.getWidth(), (float) getHeight() / b.getHeight());
        matrix.setScale(s, s);
        matrix.postTranslate((getWidth() - b.getWidth() * s) * 0.5f, (getHeight() - b.getHeight() * s) * FOCUS_Y);
        paint.setAlpha(alpha);
        canvas.drawBitmap(b, matrix, paint);
    }
}
