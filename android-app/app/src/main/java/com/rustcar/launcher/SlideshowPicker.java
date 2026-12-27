package com.rustcar.launcher;

import android.app.Activity;
import android.net.Uri;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Chooses the pictures of the slideshow. A tap copies a picture into the launcher, another tap takes
 * it out again. Copies are deleted only when the window closes, so a wrong tap can be undone.
 */
final class SlideshowPicker extends PictureGrid {
    private final Runnable onChanged;
    private final ExecutorService copier = Executors.newSingleThreadExecutor();
    private final Set<Uri> copies = new HashSet<>();      // tiles that are themselves copies
    private final Map<Uri, Uri> copyOf = new HashMap<>(); // picture on the device -> its new copy
    private final Set<Uri> copying = new HashSet<>();
    private final Set<Uri> removed = new HashSet<>();     // copies to delete on closing
    private final TextView removeAll;
    private boolean changed;

    SlideshowPicker(Activity activity, Runnable onChanged) {
        super(activity, "รูปสไลด์โชว์");
        this.onChanged = onChanged;
        removeAll = addButton("เอาออกทั้งหมด");
        removeAll.setOnClickListener(v -> {
            removed.addAll(copies);
            removed.addAll(copyOf.values());
            update();
        });
    }

    @Override
    List<Uri> ownPictures() {
        copies.clear();
        copies.addAll(SlideStore.list(activity));
        // Pictures copied since the window opened are listed as copies from now on
        copyOf.clear();
        updateButton();
        return SlideStore.list(activity);
    }

    /** Pictures that already have a copy would otherwise be listed twice. */
    @Override
    void filter(List<Uri> found) {
        Set<Uri> have = new HashSet<>(SlideStore.list(activity));
        if (have.isEmpty()) return;
        List<Uri> rest = new ArrayList<>();
        for (Uri uri : found) {
            if (Thread.currentThread().isInterrupted()) return;
            try {
                if (have.contains(Uri.fromFile(SlideStore.fileFor(activity, uri)))) continue;
            } catch (java.io.IOException ignored) {}
            rest.add(uri);
        }
        found.clear();
        found.addAll(rest);
    }

    private Uri copyFor(Uri tile) {
        return copies.contains(tile) ? tile : copyOf.get(tile);
    }

    @Override
    int markOf(Uri tile) {
        if (copying.contains(tile)) return MARK_BUSY;
        Uri copy = copyFor(tile);
        return copy != null && !removed.contains(copy) ? MARK_ON : MARK_OFF;
    }

    @Override
    void onTap(Uri tile) {
        if (copying.contains(tile)) return;
        Uri copy = copyFor(tile);
        if (copy != null) {
            if (!removed.remove(copy)) removed.add(copy);
            update();
            return;
        }
        copying.add(tile);
        update();
        copier.execute(() -> {
            Uri made = SlideStore.add(activity, tile);
            main.post(() -> {
                copying.remove(tile);
                if (made != null) {
                    changed = true;
                    copyOf.put(tile, made);
                    removed.remove(made);
                } else {
                    Toast.makeText(activity, "คัดลอกรูปนี้ไม่ได้", Toast.LENGTH_SHORT).show();
                }
                update();
            });
        });
    }

    private int chosen() {
        Set<Uri> all = new HashSet<>(copies);
        all.addAll(copyOf.values());
        all.removeAll(removed);
        return all.size();
    }

    private void updateButton() {
        removeAll.setVisibility(chosen() > 0 ? android.view.View.VISIBLE : android.view.View.GONE);
    }

    private void update() {
        updateButton();
        marksChanged(describe(0));
    }

    @Override
    String describe(int found) {
        int n = chosen();
        String s = n > 0
                ? "ใช้ " + n + " รูป · แตะเพื่อเพิ่มหรือเอาออก รูปต้นฉบับไม่ถูกลบ"
                : "แตะรูปเพื่อคัดลอกเข้าสไลด์โชว์ ถ้าไม่เลือกเลยจะใช้ทุกรูปในเครื่อง";
        if (found < 0) return "กำลังหารูป… " + s;
        return removed.isEmpty() ? s : s + " · แตะรูปที่เอาออกเพื่อเอากลับ";
    }

    @Override
    void onClosed() {
        List<Uri> drop = new ArrayList<>(removed);
        boolean dirty = changed || !drop.isEmpty() || !copying.isEmpty();
        // After the copies still on their way
        copier.execute(() -> {
            for (Uri copy : drop) SlideStore.remove(activity, copy);
            if (dirty) main.post(onChanged);
        });
        copier.shutdown();
    }
}
