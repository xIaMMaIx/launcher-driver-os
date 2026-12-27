package com.rustcar.launcher;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;

import java.util.Collections;
import java.util.List;

/** Chooser for the background picture: the bundled default first, then the pictures on the device. */
final class WallpaperPicker extends PictureGrid {

    /** Stands for the bundled default picture in the list and in the callback. */
    static final Uri DEFAULT = Uri.parse("asset:///default_wallpaper.jpg");
    static final String DEFAULT_ASSET = "default_wallpaper.jpg";

    interface Callback {
        void onPicked(Uri uri);
        void onOtherApp();
        void onAdjustCurrent();
    }

    private final Callback callback;

    WallpaperPicker(Activity activity, boolean canAdjust, Callback callback) {
        super(activity, "เลือกรูปพื้นหลัง");
        this.callback = callback;
        if (canAdjust) {
            addButton("ปรับรูปที่ใช้อยู่").setOnClickListener(v -> {
                close();
                callback.onAdjustCurrent();
            });
        }
        if (new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
                .resolveActivity(activity.getPackageManager()) != null) {
            addButton("เลือกจากแอปอื่น").setOnClickListener(v -> {
                close();
                callback.onOtherApp();
            });
        }
    }

    @Override
    List<Uri> ownPictures() {
        return Collections.singletonList(DEFAULT);
    }

    @Override
    Pictures.Where where() {
        return Pictures.Where.OUTSIDE_SLIDESHOW;
    }

    @Override
    void onTap(Uri uri) {
        close();
        callback.onPicked(uri);
    }

    @Override
    String describe(int found) {
        if (found < 0) return "กำลังหารูป…";
        return found == 0
                ? "ยังไม่มีรูปในเครื่อง เสียบ USB ที่มีรูป หรือคัดลอกรูปลงเครื่อง แล้วเปิดหน้านี้ใหม่"
                : "รูปในเครื่องและใน USB " + found + " รูป";
    }
}
