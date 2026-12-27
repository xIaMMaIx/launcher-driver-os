package com.rustcar.launcher;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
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

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Picture chooser for the background. Head units often ship without any app that answers Android's
 * picture-picking intents, so the launcher lists the pictures itself: its own default first, then
 * the ones on the device and on USB drives.
 */
final class WallpaperPicker {

    /** Stands for the bundled default picture in the list and in the callback. */
    static final Uri DEFAULT = Uri.parse("asset:///default_wallpaper.jpg");
    static final String DEFAULT_ASSET = "default_wallpaper.jpg";

    interface Callback {
        void onPicked(Uri uri);
        void onPermissionNeeded(String permission);
        void onOtherApp();
        void onAdjustCurrent();
    }

    private static final int MAX_PICTURES = 600;
    private static final int MIN_WIDTH = 600; // leaves out icons and thumbnails other apps keep

    private final Activity activity;
    private final Callback callback;
    private final Dialog dialog;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService exec = Executors.newFixedThreadPool(2);
    private final List<Uri> pictures = new ArrayList<>();
    private final Set<Uri> loading = new HashSet<>();
    private final LruCache<Uri, Bitmap> thumbs = new LruCache<>(60);
    private final TextView note;
    private final TextView allow;
    private final Adapter adapter = new Adapter();
    private final int unit; // 1% of the screen height
    private final int thumbH;

    WallpaperPicker(Activity activity, boolean canAdjust, Callback callback) {
        this.activity = activity;
        this.callback = callback;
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

        LinearLayout header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("เลือกรูปพื้นหลัง", 3.4f, 0xFFFFFFFF);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
                .resolveActivity(activity.getPackageManager()) != null) {
            TextView other = button("เลือกจากแอปอื่น");
            other.setOnClickListener(v -> {
                close();
                callback.onOtherApp();
            });
            header.addView(other);
        }
        if (canAdjust) {
            TextView adjust = button("ปรับรูปที่ใช้อยู่");
            adjust.setOnClickListener(v -> {
                close();
                callback.onAdjustCurrent();
            });
            LinearLayout.LayoutParams adjustLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            adjustLp.leftMargin = unit * 2;
            header.addView(adjust, adjustLp);
        }
        TextView close = button("ปิด");
        close.setOnClickListener(v -> close());
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        closeLp.leftMargin = unit * 2;
        header.addView(close, closeLp);
        panel.addView(header);

        note = text("", 2.5f, 0xFFB4BCC6);
        note.setPadding(0, unit, 0, unit);
        panel.addView(note);
        allow = button("อนุญาตให้อ่านรูปในเครื่อง");
        allow.setOnClickListener(v -> callback.onPermissionNeeded(permission()));
        LinearLayout.LayoutParams allowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        allowLp.bottomMargin = unit * 2;
        panel.addView(allow, allowLp);

        GridView grid = new GridView(activity);
        grid.setNumColumns(4);
        grid.setHorizontalSpacing(unit * 2);
        grid.setVerticalSpacing(unit * 2);
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, position, id) -> {
            Uri picked = pictures.get(position);
            close();
            callback.onPicked(picked);
        });
        panel.addView(grid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        dialog = new Dialog(activity, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        dialog.setContentView(panel);
        dialog.setOnDismissListener(d -> exec.shutdownNow());
        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawableResource(android.R.color.transparent);
            win.setLayout(Math.min(Math.round(w * 0.92f), Math.round(h * 1.9f)), Math.round(h * 0.90f));
            // Keep the head unit's system bars hidden while the picker is up
            win.setFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
            win.getDecorView().setSystemUiVisibility(decor.getSystemUiVisibility());
        }
    }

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
        boolean allowed = activity.checkSelfPermission(permission()) == PackageManager.PERMISSION_GRANTED;
        allow.setVisibility(allowed ? View.GONE : View.VISIBLE);
        note.setText(allowed ? "กำลังหารูป…" : "ต้องอนุญาตก่อนจึงจะเห็นรูปในเครื่องและใน USB");
        pictures.clear();
        pictures.add(DEFAULT);
        adapter.notifyDataSetChanged();
        if (!allowed) return;
        exec.execute(() -> {
            List<Uri> found = findPictures();
            main.post(() -> {
                pictures.addAll(found);
                adapter.notifyDataSetChanged();
                note.setText(found.isEmpty()
                        ? "ยังไม่มีรูปในเครื่อง เสียบ USB ที่มีรูป หรือคัดลอกรูปลงเครื่อง แล้วเปิดหน้านี้ใหม่"
                        : "รูปในเครื่องและใน USB " + found.size() + " รูป");
            });
        });
    }

    private static String permission() {
        return Build.VERSION.SDK_INT >= 33 ? "android.permission.READ_MEDIA_IMAGES" : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    private List<Uri> findPictures() {
        List<Uri> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Uri table = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        String[] cols = {MediaStore.Images.Media._ID, MediaStore.Images.Media.DATA};
        try (Cursor c = activity.getContentResolver().query(
                table, cols, null, null, MediaStore.Images.Media.DATE_MODIFIED + " DESC")) {
            while (c != null && c.moveToNext() && out.size() < MAX_PICTURES && !Thread.currentThread().isInterrupted()) {
                if (c.getString(1) != null) seen.add(c.getString(1));
                Uri uri = ContentUris.withAppendedId(table, c.getLong(0));
                if (isLargeEnough(uri)) out.add(uri);
            }
        } catch (Throwable ignored) {}
        // Android does not always index USB drives, so look there directly
        File[] volumes = new File("/storage").listFiles();
        if (volumes != null) {
            for (File v : volumes) {
                if (!"emulated".equals(v.getName()) && !"self".equals(v.getName())) scan(v, 4, seen, out);
            }
        }
        return out;
    }

    private boolean isLargeEnough(Uri uri) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        try (InputStream in = open(uri)) {
            BitmapFactory.decodeStream(in, null, opts);
        } catch (Throwable t) {
            return false;
        }
        return opts.outWidth >= MIN_WIDTH;
    }

    private void scan(File dir, int depth, Set<String> seen, List<Uri> out) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (out.size() >= MAX_PICTURES || Thread.currentThread().isInterrupted()) return;
            String name = f.getName().toLowerCase(Locale.ROOT);
            if (name.startsWith(".")) continue;
            if (f.isDirectory()) {
                if (depth > 0) scan(f, depth - 1, seen, out);
            } else if ((name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png") || name.endsWith(".webp"))
                    && seen.add(f.getPath()) && isLargeEnough(Uri.fromFile(f))) {
                out.add(Uri.fromFile(f));
            }
        }
    }

    private Bitmap loadThumb(Uri uri) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            try (InputStream in = open(uri)) {
                BitmapFactory.decodeStream(in, null, opts);
            }
            int sample = 1;
            while (opts.outHeight / (sample * 2) >= thumbH) sample *= 2;
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap b;
            try (InputStream in = open(uri)) {
                b = BitmapFactory.decodeStream(in, null, opts);
            }
            return b == null ? null : WallpaperStore.upright(activity, uri, b);
        } catch (Throwable t) {
            return null;
        }
    }

    private InputStream open(Uri uri) throws java.io.IOException {
        return DEFAULT.equals(uri)
                ? activity.getAssets().open(DEFAULT_ASSET)
                : activity.getContentResolver().openInputStream(uri);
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
            ImageView v = reuse instanceof ImageView ? (ImageView) reuse : new ImageView(activity);
            if (reuse == null) {
                v.setLayoutParams(new GridView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, thumbH));
                v.setScaleType(ImageView.ScaleType.CENTER_CROP);
                v.setBackgroundColor(0xFF2A2C30);
            }
            Uri uri = pictures.get(i);
            Bitmap thumb = thumbs.get(uri);
            v.setImageBitmap(thumb);
            v.setContentDescription(DEFAULT.equals(uri) ? "รูปเริ่มต้น" : "รูปที่ " + i);
            if (thumb == null && !exec.isShutdown() && loading.add(uri)) {
                exec.execute(() -> {
                    Bitmap b = loadThumb(uri);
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
}
