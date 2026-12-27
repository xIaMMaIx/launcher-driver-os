package com.rustcar.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Full-screen framing of the background: drag, pinch or +/-, with the real cards faintly on top. */
final class WallpaperEditor extends FrameLayout {
    interface Callback {
        void onDone(WallpaperStore.Framing framing);
        void onCancel();
    }

    private static final float GHOST_ALPHA = 0.45f;
    private static final float ZOOM_STEP = 1.12f;

    private final LauncherView launcher;
    private final Bitmap picture;
    private final WallpaperStore.Framing framing;
    private final Matrix matrix = new Matrix();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final TextView percent;
    private final int unit; // 1% of the screen height
    private float lastX, lastY, lastSpan;

    WallpaperEditor(Context ctx, LauncherView launcher, Bitmap picture, WallpaperStore.Framing framing, Callback callback) {
        super(ctx);
        this.launcher = launcher;
        this.picture = picture;
        this.framing = framing;
        unit = Math.max(4, launcher.getHeight() / 100);
        setWillNotDraw(false);
        setBackgroundColor(0xFF000000);

        View ghost = new View(ctx) {
            @Override
            protected void onDraw(Canvas canvas) {
                launcher.drawHomePreview(canvas);
            }
        };
        ghost.setLayerType(LAYER_TYPE_HARDWARE, null); // drawn once, not on every drag step
        ghost.setAlpha(GHOST_ALPHA);
        addView(ghost, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout bar = new LinearLayout(ctx);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(unit * 3, 0, unit * 3, 0);
        bar.setBackgroundColor(0xF2121316);
        bar.setClickable(true); // touches here must not move the picture
        TextView hint = text("ลากเพื่อขยับ ใช้สองนิ้วเพื่อซูม", 2.5f, 0xFFB4BCC6);
        bar.addView(hint, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        addButton(bar, "−", "ซูมออก", 0xFF36383C, v -> zoomBy(1f / ZOOM_STEP));
        percent = text("", 2.7f, 0xFFFFFFFF);
        percent.setGravity(Gravity.CENTER);
        bar.addView(percent, new LinearLayout.LayoutParams(unit * 12, ViewGroup.LayoutParams.WRAP_CONTENT));
        addButton(bar, "+", "ซูมเข้า", 0xFF36383C, v -> zoomBy(ZOOM_STEP));
        addButton(bar, "จัดกลาง", null, 0xFF36383C, v -> {
            framing.zoom = 1f;
            framing.cx = framing.cy = 0.5f;
            changed();
        });
        addButton(bar, "ยกเลิก", null, 0xFF36383C, v -> callback.onCancel());
        addButton(bar, "ใช้ภาพนี้", null, 0xFF1268B0, v -> callback.onDone(framing));
        addView(bar, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, unit * 11, Gravity.BOTTOM));
    }

    private TextView text(String s, float size, int color) {
        TextView t = new TextView(getContext());
        t.setText(s);
        t.setSingleLine(true);
        t.setTextColor(color);
        t.setTypeface(Fonts.regular(getContext()));
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * unit * Fonts.SCALE);
        return t;
    }

    private void addButton(LinearLayout bar, String label, String description, int color, OnClickListener onClick) {
        TextView t = text(label, description != null ? 4f : 2.7f, 0xFFFFFFFF);
        t.setGravity(Gravity.CENTER);
        t.setIncludeFontPadding(false);
        t.setPadding(unit * 3, 0, unit * 3, 0);
        t.setMinWidth(unit * 9);
        if (description != null) t.setContentDescription(description);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(unit * 4f);
        t.setBackground(bg);
        t.setOnClickListener(onClick);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, unit * 8);
        lp.leftMargin = Math.round(unit * 1.6f);
        bar.addView(t, lp);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        changed();
    }

    private void changed() {
        if (getWidth() <= 0 || getHeight() <= 0) return;
        framing.clamp(picture.getWidth(), picture.getHeight(), getWidth(), getHeight());
        framing.toMatrix(matrix, picture.getWidth(), picture.getHeight(), getWidth(), getHeight());
        percent.setText(Math.round(framing.zoom * 100f) + "%");
        invalidate();
    }

    private void zoomBy(float factor) {
        float x = getWidth() * 0.5f, y = getHeight() * 0.5f;
        transform(x, y, x, y, factor);
    }

    /** Moves the point of the picture under (fromX, fromY) to (toX, toY) while zooming around it. */
    private void transform(float fromX, float fromY, float toX, float toY, float factor) {
        int pw = picture.getWidth(), ph = picture.getHeight();
        float mx = getWidth() * 0.5f, my = getHeight() * 0.5f;
        float s = framing.scale(pw, ph, getWidth(), getHeight());
        float px = framing.cx + (fromX - mx) / (s * pw), py = framing.cy + (fromY - my) / (s * ph);
        framing.zoom = Math.max(1f, Math.min(WallpaperStore.Framing.MAX_ZOOM, framing.zoom * factor));
        s = framing.scale(pw, ph, getWidth(), getHeight());
        framing.cx = px - (toX - mx) / (s * pw);
        framing.cy = py - (toY - my) / (s * ph);
        changed();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        int lifted = action == MotionEvent.ACTION_POINTER_UP ? e.getActionIndex() : -1;
        float x = 0f, y = 0f;
        int n = 0;
        for (int i = 0; i < e.getPointerCount(); i++) {
            if (i == lifted) continue;
            x += e.getX(i);
            y += e.getY(i);
            n++;
        }
        x /= n;
        y /= n;
        float span = 0f;
        for (int i = 0; i < e.getPointerCount(); i++) {
            if (i != lifted) span += (float) Math.hypot(e.getX(i) - x, e.getY(i) - y) / n;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            transform(lastX, lastY, x, y, n > 1 && lastSpan > 1f && span > 1f ? span / lastSpan : 1f);
        }
        lastX = x;
        lastY = y;
        lastSpan = span;
        return true;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawBitmap(picture, matrix, paint);
        launcher.drawPictureShade(canvas);
    }
}
