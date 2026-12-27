package com.rustcar.launcher;

import android.app.Activity;
import android.net.Uri;
import android.widget.Toast;

import java.util.Collections;
import java.util.List;

/** Chooses one picture to stand behind the road; the launcher keeps its own copy. */
final class ScenePhotoPicker extends PictureGrid {
    interface Callback {
        void onAdded(ScenePhoto photo);
    }

    private final Callback callback;
    private Uri copying;

    ScenePhotoPicker(Activity activity, Callback callback) {
        super(activity, "เลือกรูปฉากหลัง");
        this.callback = callback;
    }

    @Override
    List<Uri> ownPictures() {
        return Collections.emptyList();
    }

    @Override
    int markOf(Uri uri) {
        return uri.equals(copying) ? MARK_BUSY : MARK_NONE;
    }

    @Override
    void onTap(Uri uri) {
        if (copying != null) return;
        copying = uri;
        marksChanged("กำลังเตรียมรูป…");
        new Thread(() -> {
            ScenePhoto photo = ScenePhoto.add(activity, uri);
            main.post(() -> {
                copying = null;
                if (photo == null) {
                    marksChanged(describe(1));
                    Toast.makeText(activity, "เปิดรูปนี้ไม่ได้ ลองรูปอื่น", Toast.LENGTH_SHORT).show();
                    return;
                }
                callback.onAdded(photo);
                close();
            });
        }).start();
    }

    @Override
    String describe(int found) {
        if (found < 0) return "กำลังหารูป…";
        return found == 0 ? "ไม่พบรูปในเครื่องหรือใน USB" : "รูปที่เห็นขอบฟ้าหรือพื้นชัดจะเข้ากับถนนได้ดีที่สุด";
    }
}
