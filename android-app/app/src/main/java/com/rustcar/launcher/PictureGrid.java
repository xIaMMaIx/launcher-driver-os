package com.rustcar.launcher;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A window with thumbnails of the pictures on the device and on USB drives. Head units often ship
 * without any app that answers Android's picture-picking intents, so the launcher lists them itself.
 */
abstract class PictureGrid {
    static final int REQ_PICTURES = 403;

    /** What a tile shows in its corner. */
    static final int MARK_NONE = 0, MARK_OFF = 1, MARK_ON = 2, MARK_BUSY = 3;

    protected final Activity activity;
    protected final Handler main = new Handler(Looper.getMainLooper());
    protected final List<Uri> pictures = new ArrayList<>();
    protected final int unit; // 1% of the screen height
    private final Dialog dialog;
    private final ExecutorService exec = Executors.newFixedThreadPool(2);
    private final Set<Uri> loading = new HashSet<>();
    private final LruCache<Uri, Bitmap> thumbs = new LruCache<>(60);
    private final LinearLayout header;
    private final TextView note;
    private final TextView allow;
    private final Adapter adapter = new Adapter();
    private final int thumbH;

    PictureGrid(Activity activity, String title) {
        this.activity = activity;
        View decor = activity.getWindow().getDecorView();
        int w = Math.max(640, decor.getWidth());
        int h = Math.max(360, decor.getHeight());
        unit = Math.max(4, h / 100);
        thumbH = unit * 24;

        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(unit * 3, unit * 2, unit * 3, unit * 2);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF1A1B1E);
        bg.setCornerRadius(unit * 3f);
        panel.setBackground(bg);

        header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(text(title, 3.4f, 0xFFFFFFFF),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        addButton("ปิด").setOnClickListener(v -> close());
        panel.addView(header);

        note = text("", 2.5f, 0xFFB4BCC6);
        note.setPadding(0, unit, 0, unit);
        panel.addView(note);
        allow = button("อนุญาตให้อ่านรูปในเครื่อง");
        allow.setOnClickListener(v -> activity.requestPermissions(new String[]{Pictures.permission()}, REQ_PICTURES));
        LinearLayout.LayoutParams allowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        allowLp.bottomMargin = unit * 2;
        panel.addView(allow, allowLp);

        GridView grid = new GridView(activity);
        grid.setNumColumns(4);
        grid.setHorizontalSpacing(unit * 2);
        grid.setVerticalSpacing(unit * 2);
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, position, id) -> onTap(pictures.get(position)));
        panel.addView(grid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        dialog = new Dialog(activity, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        dialog.setContentView(panel);
        dialog.setOnDismissListener(d -> {
            exec.shutdownNow();
            onClosed();
        });
        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawableResource(android.R.color.transparent);
            win.setLayout(Math.min(Math.round(w * 0.92f), Math.round(h * 1.9f)), Math.round(h * 0.90f));
            // Keep the head unit's system bars hidden while the window is up
            win.setFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
            win.getDecorView().setSystemUiVisibility(decor.getSystemUiVisibility());
        }
    }

    /** Pictures listed before the ones found on the device, whether or not those may be read. */
    abstract List<Uri> ownPictures();

    abstract void onTap(Uri uri);

    /** The line under the title. {@code found} is negative while still looking. */
    abstract String describe(int found);

    Pictures.Where where() {
        return Pictures.Where.ANYWHERE;
    }

    /** Loader thread: last chance to leave out some of the pictures found. */
    void filter(List<Uri> found) {}

    int markOf(Uri uri) {
        return MARK_NONE;
    }

    void onClosed() {}

    void show() {
        dialog.show();
        Window win = dialog.getWindow();
        if (win != null) win.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        refresh();
    }

    void close() {
        if (dialog.isShowing()) dialog.dismiss();
    }

    /** Lists the pictures again, for example after the permission was granted. */
    void refresh() {
        if (!dialog.isShowing()) return;
        boolean allowed = activity.checkSelfPermission(Pictures.permission()) == PackageManager.PERMISSION_GRANTED;
        allow.setVisibility(allowed ? View.GONE : View.VISIBLE);
        note.setText(allowed ? describe(-1) : "ต้องอนุญาตก่อนจึงจะเห็นรูปในเครื่องและใน USB");
        pictures.clear();
        pictures.addAll(ownPictures());
        adapter.notifyDataSetChanged();
        if (!allowed) return;
        exec.execute(() -> {
            List<Uri> found = Pictures.find(activity, where());
            filter(found);
            main.post(() -> {
                pictures.addAll(found);
                adapter.notifyDataSetChanged();
                note.setText(describe(found.size()));
            });
        });
    }

    /** Redraws the marks after a change; {@code line} replaces the text under the title. */
    void marksChanged(String line) {
        note.setText(line);
        adapter.notifyDataSetChanged();
    }

    /** Adds a button to the left of the ones already in the header. */
    TextView addButton(String label) {
        TextView b = button(label);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = unit * 2;
        header.addView(b, 1, lp);
        return b;
    }

    private TextView text(String s, float size, int color) {
        TextView t = new TextView(activity);
        t.setText(s);
        t.setTextColor(color);
        t.setTypeface(Fonts.regular(activity));
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size * unit * Fonts.SCALE);
        return t;
    }

    private TextView button(String s) {
        TextView t = text(s, 2.7f, 0xFFFFFFFF);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(unit * 8);
        t.setPadding(unit * 3, 0, unit * 3, 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF36383C);
        bg.setCornerRadius(unit * 4f);
        t.setBackground(bg);
        return t;
    }

    private final class Adapter extends BaseAdapter {
        @Override public int getCount() { return pictures.size(); }
        @Override public Object getItem(int i) { return pictures.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View reuse, ViewGroup parent) {
            Tile v = reuse instanceof Tile ? (Tile) reuse : new Tile(activity, unit);
            if (reuse == null) {
                v.setLayoutParams(new GridView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, thumbH));
                v.setScaleType(ImageView.ScaleType.CENTER_CROP);
                v.setBackgroundColor(0xFF2A2C30);
            }
            Uri uri = pictures.get(i);
            Bitmap thumb = thumbs.get(uri);
            v.setImageBitmap(thumb);
            v.setMark(markOf(uri));
            v.setContentDescription(WallpaperPicker.DEFAULT.equals(uri) ? "รูปเริ่มต้น"
                    : "รูปที่ " + (i + 1) + (markOf(uri) == MARK_ON ? " เลือกอยู่" : ""));
            if (thumb == null && !exec.isShutdown() && loading.add(uri)) {
                exec.execute(() -> {
                    Bitmap b = Pictures.load(activity, uri, 1, thumbH, Bitmap.Config.RGB_565);
                    main.post(() -> {
                        if (b == null) return; // stays in `loading`, so a broken file is tried once
                        loading.remove(uri);
                        thumbs.put(uri, b);
                        notifyDataSetChanged();
                    });
                });
            }
            return v;
        }
    }

    /** Thumbnail with a tick, an empty ring or "busy" dots in the corner. */
    private static final class Tile extends ImageView {
        private static final int GREEN = 0xFF34A853;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path tick = new Path();
        private final float unit;
        private int mark;

        Tile(Context context, float unit) {
            super(context);
            this.unit = unit;
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        void setMark(int mark) {
            this.mark = mark;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (mark == MARK_NONE) return;
            float r = unit * 2.4f, cx = getWidth() - r - unit, cy = r + unit;
            boolean on = mark == MARK_ON;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(on ? GREEN : 0x99000000);
            canvas.drawCircle(cx, cy, r, paint);
            if (mark == MARK_BUSY) {
                paint.setColor(0xFFFFFFFF);
                for (int i = -1; i <= 1; i++) canvas.drawCircle(cx + i * r * 0.5f, cy, r * 0.15f, paint);
                return;
            }
            paint.setStyle(Paint.Style.STROKE);
            if (on) {
                paint.setStrokeWidth(unit * 0.8f);
                canvas.drawRect(unit * 0.4f, unit * 0.4f, getWidth() - unit * 0.4f, getHeight() - unit * 0.4f, paint);
                paint.setColor(0xFFFFFFFF);
                paint.setStrokeWidth(r * 0.24f);
                tick.reset();
                tick.moveTo(cx - r * 0.45f, cy);
                tick.lineTo(cx - r * 0.1f, cy + r * 0.35f);
                tick.lineTo(cx + r * 0.5f, cy - r * 0.35f);
                canvas.drawPath(tick, paint);
            } else {
                paint.setColor(0xFFFFFFFF);
                paint.setStrokeWidth(r * 0.12f);
                canvas.drawCircle(cx, cy, r * 0.85f, paint);
            }
        }
    }
}
