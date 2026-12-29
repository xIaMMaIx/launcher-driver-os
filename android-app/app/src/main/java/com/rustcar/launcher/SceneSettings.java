package com.rustcar.launcher;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.SystemClock;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Full-screen settings of the map card: map, slideshow or driving scene. On the left a live preview,
 * or the slide whose visible part is being chosen. */
final class SceneSettings extends FrameLayout {
    interface Host {
        void onSceneChanged();
        void onPickSlides();
        void onSlidesChanged();
        void onPickPhoto();
        void onCloseSettings();
    }

    private static final int CARD = 0xFF222D44, CARD_ON = 0xFF12324F, EDGE = 0xFF46536B, ACCENT = 0xFF35B6FF, DIM = 0xFF9FB0C6;
    private static final long ASK_MS = 4000L;
    private static final int SLIDE_COLUMNS = 4;
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT, WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    /** One thing to choose. */
    private static final class Option {
        final String key, value;
        final View card;
        final TextView label;

        Option(String key, String value, View card, TextView label) {
            this.key = key;
            this.value = value;
            this.card = card;
            this.label = label;
        }
    }

    private final SceneConfig config;
    private final Host host;
    private final float unit; // 1% of the screen height
    private final SceneView preview;
    private final CropView cropView;
    private Uri slide; // the one on the left
    private int slideCount;
    private final LruCache<String, Bitmap> pictures = new LruCache<>(30);
    private final List<Option> options = new ArrayList<>();
    private final List<ImageView> vehiclePictures = new ArrayList<>();
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final LinearLayout driveRows, driveLeft, insteadRow, slideLeft, slideRow, slideGrid, photoTools;
    private final TextView effectsTitle, paintTitle, slideTitle;
    private boolean running;
    private LinearLayout sceneRow, paintRow, glowRow, glowModeRow;
    private String askDelete; // the picture whose cross has been tapped once
    private float lastX, lastY, lastSpan;
    private boolean placed;
    private long placedMs;
    private final Runnable forgetDelete = () -> {
        askDelete = null;
        buildScenes();
        buildSlides();
    };

    @SuppressLint("ClickableViewAccessibility")
    /** @param cardShape height of the map card divided by its width; the preview has the same shape */
    SceneSettings(Context ctx, int width, int height, float cardShape, Host host) {
        super(ctx);
        this.host = host;
        config = SceneConfig.get(ctx);
        // Narrow screens would otherwise have rows wider than the space next to the preview
        unit = Math.max(3.6f, Math.min(height / 100f, width / 150f));
        setBackgroundColor(0xFF0B1730);
        setClickable(true);

        LinearLayout page = new LinearLayout(ctx);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(px(3), px(1.6f), px(3), px(1));
        addView(page, new LayoutParams(MATCH, MATCH));

        LinearLayout header = new LinearLayout(ctx);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(text("ช่องแผนที่", 3.1f, 0xFFF2F6FB, true), new LinearLayout.LayoutParams(0, WRAP, 1f));
        TextView close = text("ปิด", 2.6f, 0xFFFFFFFF, false);
        close.setGravity(Gravity.CENTER);
        close.setBackground(box(0xFF2A3446, 0xFF5B6679, 3.5f, 0.15f));
        close.setOnClickListener(v -> host.onCloseSettings());
        header.addView(close, new LinearLayout.LayoutParams(px(14), px(7)));
        page.addView(header, new LinearLayout.LayoutParams(MATCH, px(7.6f)));

        LinearLayout body = new LinearLayout(ctx);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(MATCH, 0, 1f);
        bodyLp.topMargin = px(1);
        page.addView(body, bodyLp);

        // Left: the preview and the light
        int leftW = Math.round(Math.min(width * 0.33f, unit * 53f));
        LinearLayout left = new LinearLayout(ctx);
        left.setOrientation(LinearLayout.VERTICAL);
        ScrollView leftScroll = new ScrollView(ctx);
        leftScroll.setVerticalScrollBarEnabled(false);
        leftScroll.addView(left);
        body.addView(leftScroll, new LinearLayout.LayoutParams(leftW, MATCH));

        FrameLayout frame = new FrameLayout(ctx);
        frame.setBackgroundColor(0xFF0A101C);
        round(frame, 2.2f);
        preview = new SceneView(ctx);
        preview.setDemo();
        frame.addView(preview, new LayoutParams(MATCH, MATCH));
        cropView = new CropView(ctx);
        frame.addView(cropView, new LayoutParams(MATCH, MATCH));
        photoTools = new LinearLayout(ctx);
        photoTools.setGravity(Gravity.CENTER_VERTICAL);
        photoTools.setPadding(px(1.4f), px(0.6f), px(0.6f), px(0.6f));
        photoTools.setBackground(box(0xD2080E1C, 0, 1.8f, 0f));
        photoTools.setClickable(true);
        photoTools.addView(text("ลากรูปให้ขอบฟ้าพอดี", 1.9f, 0xFFF2F6FB, false), new LinearLayout.LayoutParams(0, WRAP, 1f));
        photoTools.addView(tool('-', "ย่อรูป", 1f / 1.15f));
        photoTools.addView(tool('+', "ขยายรูป", 1.15f));
        LayoutParams toolsLp = new LayoutParams(MATCH, WRAP, Gravity.BOTTOM);
        toolsLp.setMargins(px(1), px(1), px(1), px(1));
        frame.addView(photoTools, toolsLp);
        frame.setOnTouchListener((v, e) -> dragPicture(e));
        left.addView(frame, new LinearLayout.LayoutParams(leftW, Math.round(leftW * cardShape)));

        slideLeft = column(left);
        title(slideLeft, "ลากเพื่อเลื่อน ถ่างนิ้วหรือกด − + เพื่อซูม");
        LinearLayout zoom = new LinearLayout(ctx);
        slideLeft.addView(zoom);
        addEven(zoom, slideTool('-', "ย่อรูป", 1f / 1.2f), 7.4f, 1f, true);
        addEven(zoom, slideTool('+', "ขยายรูป", 1.2f), 7.4f, 1f, false);
        TextView reset = text("คืนค่าเดิม", 2.2f, 0xFFF2F6FB, false);
        reset.setGravity(Gravity.CENTER);
        reset.setBackground(box(CARD, EDGE, 1.8f, 0.15f));
        reset.setOnClickListener(v -> {
            if (slide == null) return;
            SlideCrop.forget(ctx, slide);
            cropView.crop = new SlideCrop();
            cropView.invalidate();
            host.onSlidesChanged();
        });
        addEven(zoom, reset, 7.4f, 1f, false);

        driveLeft = column(left);
        glowRow = new LinearLayout(ctx);
        title(driveLeft, "ไฟใต้ท้องรถ");
        driveLeft.addView(glowRow);
        for (int i = 0; i < SceneConfig.GLOWS.length; i++) {
            LinearLayout card = card();
            TextView label = null;
            if (i == 0) {
                label = text(SceneConfig.GLOW_NAMES[0], 1.9f, 0xFFF2F6FB, false);
                card.addView(label);
            } else {
                card.addView(swatch(SceneConfig.GLOW_COLORS[i]), new LinearLayout.LayoutParams(px(3.3f), px(3.3f)));
            }
            card.setContentDescription("ไฟใต้ท้องรถ " + SceneConfig.GLOW_NAMES[i]);
            addEven(glowRow, card, 6.4f, 0.8f, i == 0);
            option("glow", SceneConfig.GLOWS[i], card, label);
        }
        glowModeRow = new LinearLayout(ctx);
        title(driveLeft, "รูปแบบไฟ");
        driveLeft.addView(glowModeRow);
        for (int i = 0; i < SceneConfig.GLOW_MODES.length; i++) {
            addEven(glowModeRow, textCard("mode", SceneConfig.GLOW_MODES[i], SceneConfig.GLOW_MODE_NAMES[i], 2f), 6.4f, 1f, i == 0);
        }
        effectsTitle = title(driveLeft, "");
        LinearLayout effects = new LinearLayout(ctx);
        driveLeft.addView(effects);
        addEven(effects, textCard("effects", "1", "เปิด", 2.2f), 6.4f, 1f, true);
        addEven(effects, textCard("effects", "0", "ปิด", 2.2f), 6.4f, 1f, false);
        title(driveLeft, "ตอนจอดนิ่ง");
        LinearLayout parked = new LinearLayout(ctx);
        driveLeft.addView(parked);
        addEven(parked, textCard("garage", "1", "โรงจอดรถ", 2.2f), 6.4f, 1f, true);
        addEven(parked, textCard("garage", "0", "อยู่บนถนน", 2.2f), 6.4f, 1f, false);

        // Right: everything else, in rows that slide sideways
        LinearLayout right = new LinearLayout(ctx);
        right.setOrientation(LinearLayout.VERTICAL);
        ScrollView rightScroll = new ScrollView(ctx);
        rightScroll.setVerticalScrollBarEnabled(false);
        rightScroll.addView(right);
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(0, MATCH, 1f);
        rightLp.leftMargin = px(3);
        body.addView(rightScroll, rightLp);

        LinearLayout modes = new LinearLayout(ctx);
        title(right, "สิ่งที่แสดง").setPadding(0, 0, 0, px(0.4f));
        right.addView(modes);
        addEven(modes, textCard("show", "map", "แผนที่", 2.3f), 6.4f, 1.2f, true);
        addEven(modes, textCard("show", "slides", "สไลด์โชว์รูป", 2.3f), 6.4f, 1.2f, false);
        addEven(modes, textCard("show", "drive", "รถวิ่ง", 2.3f), 6.4f, 1.2f, false);
        insteadRow = column(right);
        title(insteadRow, "เมื่อไม่มีอินเทอร์เน็ต ให้แสดงแทน");
        LinearLayout instead = new LinearLayout(ctx);
        insteadRow.addView(instead);
        addEven(instead, textCard("drive", "0", "สไลด์โชว์รูป", 2.3f), 6.4f, 1.2f, true);
        addEven(instead, textCard("drive", "1", "รถวิ่ง", 2.3f), 6.4f, 1.2f, false);

        slideRow = column(right);
        slideTitle = title(slideRow, "");
        slideGrid = column(slideRow);
        buildSlides();

        driveRows = column(right);
        title(driveRows, "พาหนะ");
        LinearLayout vehicles = new LinearLayout(ctx);
        driveRows.addView(vehicles);
        for (int i = 0; i < SceneConfig.VEHICLES.length; i++) {
            if (!SceneConfig.hasVehicle(ctx, SceneConfig.VEHICLES[i])) continue;
            LinearLayout card = pictureCard("vehicle", SceneConfig.VEHICLES[i], SceneConfig.VEHICLE_NAMES[i], 7.6f, ImageView.ScaleType.FIT_CENTER);
            card.getChildAt(0).setContentDescription(SceneConfig.VEHICLES[i]);
            vehiclePictures.add((ImageView) card.getChildAt(0));
            addEven(vehicles, card, 12.2f, 1.2f, vehicles.getChildCount() == 0);
        }
        paintTitle = title(driveRows, "");
        paintRow = slider(driveRows);
        for (int i = 0; i < SceneConfig.PAINTS.length; i++) {
            LinearLayout card = card();
            card.addView(swatch(SceneConfig.PAINT_COLORS[i]), new LinearLayout.LayoutParams(px(3.5f), px(3.5f)));
            TextView label = text(SceneConfig.PAINT_NAMES[i], 2.2f, 0xFFF2F6FB, false);
            label.setPadding(px(1.1f), 0, 0, 0);
            card.addView(label);
            addFixed(paintRow, card, 16f, 6.6f);
            option("paint", SceneConfig.PAINTS[i], card, label);
        }
        title(driveRows, "เรือนไมล์");
        LinearLayout dials = slider(driveRows);
        for (int i = 0; i < Dial.TYPES.length; i++) {
            LinearLayout card = card();
            card.setOrientation(LinearLayout.VERTICAL);
            card.addView(new DialSample(ctx, Dial.TYPES[i], px(13.5f)), new LinearLayout.LayoutParams(px(13.5f), px(13.5f)));
            TextView label = text(Dial.NAMES[i], 2f, 0xFFF2F6FB, false);
            card.addView(label, new LinearLayout.LayoutParams(WRAP, WRAP));
            addFixed(dials, card, 18f, 17.8f);
            option("dial", Dial.TYPES[i], card, label);
        }
        title(driveRows, "ฉากหลัง");
        sceneRow = slider(driveRows);
        buildScenes();
        refresh();
        post(() -> {
            for (Option o : options) if (isChosen(o)) reveal(o, false);
        });
    }

    // ---------------------------------------------------------------- life

    void setRunning(boolean run) {
        running = run;
        preview.setRunning(run && config.drive);
    }

    void close() {
        removeCallbacks(forgetDelete);
        preview.release();
        exec.shutdownNow();
    }

    void onPhotoAdded(ScenePhoto photo) {
        config.photos.add(photo);
        config.scene = photo.id;
        buildScenes();
        changed("scene");
    }

    // ---------------------------------------------------------------- choosing

    private boolean isChosen(Option o) {
        switch (o.key) {
            case "show": return o.value.equals(config.map ? "map" : config.drive ? "drive" : "slides");
            case "drive": return config.drive == o.value.equals("1");
            case "effects": return config.effects == o.value.equals("1");
            case "garage": return config.garage == o.value.equals("1");
            case "vehicle": return config.vehicle.equals(o.value);
            case "paint": return config.paint.equals(o.value);
            case "dial": return config.dial.equals(o.value);
            case "scene": return config.scene.equals(o.value);
            case "glow": return config.glow.equals(o.value);
            default: return config.glowMode.equals(o.value);
        }
    }

    private void choose(Option o) {
        switch (o.key) {
            case "show":
                config.map = o.value.equals("map");
                if (!config.map) config.drive = o.value.equals("drive");
                break;
            case "drive": config.drive = o.value.equals("1"); break;
            case "effects": config.effects = o.value.equals("1"); break;
            case "garage": config.garage = o.value.equals("1"); break;
            case "vehicle": config.vehicle = o.value; break;
            case "paint": config.paint = o.value; break;
            case "dial": config.dial = o.value; break;
            case "scene": config.scene = o.value; break;
            case "glow": config.glow = o.value; break;
            default: config.glowMode = o.value; break;
        }
        changed(o.key);
    }

    private void changed(String key) {
        config.save();
        preview.applyConfig();
        if (key.equals("scene") || key.equals("vehicle") || key.equals("effects")) preview.showEffects();
        if (key.equals("garage") && config.garage) preview.previewGarage();
        refresh();
        for (Option o : options) if (o.key.equals(key) && isChosen(o)) post(() -> reveal(o, true));
        host.onSceneChanged();
    }

    /** Marks what is chosen and hides what does not apply. */
    private void refresh() {
        for (Option o : options) {
            boolean on = isChosen(o);
            o.card.setBackground(box(on ? CARD_ON : CARD, on ? ACCENT : EDGE, 1.8f, on ? 0.32f : 0.15f));
            o.card.setSelected(on);
            if (o.label != null) o.label.setTypeface(on ? Fonts.semiBold(getContext()) : Fonts.regular(getContext()));
        }
        insteadRow.setVisibility(config.map ? VISIBLE : GONE);
        driveRows.setVisibility(config.drive ? VISIBLE : GONE);
        driveLeft.setVisibility(config.drive ? VISIBLE : GONE);
        slideRow.setVisibility(config.drive ? GONE : VISIBLE);
        photoTools.setVisibility(config.drive && config.photo(config.scene) != null ? VISIBLE : GONE);
        preview.setVisibility(config.drive ? VISIBLE : INVISIBLE);
        cropView.setVisibility(config.drive ? INVISIBLE : VISIBLE);
        slideLeft.setVisibility(config.drive || slide == null ? GONE : VISIBLE);
        setRunning(running);
        boolean paint = SceneConfig.hasPaint(config.vehicle);
        paintTitle.setText(paint ? "สีตัวถัง" : "สีตัวถัง (คันนี้มีสีเดียว)");
        usable(paintRow, paint);
        usable(glowModeRow, !config.glow.equals("off"));
        effectsTitle.setText(SceneConfig.isStarry(config.scene) ? "ดาวพุ่งเป็นช่วงๆ" : "สายลมเป็นช่วงๆ");
        for (ImageView picture : vehiclePictures) {
            load(picture, SceneConfig.bodyAsset(String.valueOf(picture.getContentDescription()), config.paint), 4);
        }
    }

    private void usable(LinearLayout row, boolean yes) {
        row.setAlpha(yes ? 1f : 0.38f);
        for (int i = 0; i < row.getChildCount(); i++) row.getChildAt(i).setEnabled(yes);
    }

    /** Slides the row so that the chosen card is in the middle. */
    private void reveal(Option o, boolean smooth) {
        View cell = o.card;
        while (cell.getParent() instanceof View) {
            View parent = (View) cell.getParent();
            if (parent.getParent() instanceof HorizontalScrollView) {
                HorizontalScrollView scroll = (HorizontalScrollView) parent.getParent();
                int x = cell.getLeft() - (scroll.getWidth() - cell.getWidth()) / 2;
                if (smooth) scroll.smoothScrollTo(x, 0);
                else scroll.scrollTo(x, 0);
                return;
            }
            cell = parent;
        }
    }

    private void buildScenes() {
        for (int i = options.size() - 1; i >= 0; i--) if (options.get(i).key.equals("scene")) options.remove(i);
        sceneRow.removeAllViews();
        addFixed(sceneRow, addCard(host::onPickPhoto), 18f, 12.6f);
        for (int i = 0; i < SceneConfig.SCENES.length; i++) {
            LinearLayout card = pictureCard("scene", SceneConfig.SCENES[i], SceneConfig.SCENE_NAMES[i], 8.4f, ImageView.ScaleType.CENTER_CROP);
            load((ImageView) card.getChildAt(0), SceneConfig.skyAsset(getContext(), SceneConfig.SCENES[i]), 4);
            addFixed(sceneRow, card, 18f, 12.6f);
        }
        int n = 0;
        for (ScenePhoto photo : config.photos) {
            String name = "รูปของฉัน " + ++n;
            LinearLayout card = pictureCard("scene", photo.id, name, 8.4f, ImageView.ScaleType.CENTER_CROP);
            load((ImageView) card.getChildAt(0), photo.file.getPath(), 4);
            FrameLayout cell = new FrameLayout(getContext());
            cell.addView(card, new LayoutParams(MATCH, MATCH));
            addCross(cell, photo.id, name, () -> delete(photo));
            addFixed(sceneRow, cell, 18f, 12.6f);
        }
        if (effectsTitle != null) refresh();
    }

    /** The cross of a picture. The first tap asks, the second one runs {@code delete}. */
    private void addCross(FrameLayout cell, String id, String name, Runnable delete) {
        boolean ask = id.equals(askDelete);
        View x = new Sign(getContext(), 'x', unit);
        if (ask) {
            TextView question = text("แตะเพื่อลบ", 2.2f, 0xFFFFFFFF, true);
            question.setGravity(Gravity.CENTER);
            x = question;
        }
        x.setContentDescription((ask ? "ยืนยันลบ " : "ลบ ") + name);
        x.setBackground(ask ? box(0xFFC8281E, 0xFFFF8D84, 1.5f, 0.15f) : box(0xD90A0E1A, 0x8CFFFFFF, 2.8f, 0.15f));
        x.setOnClickListener(v -> {
            removeCallbacks(forgetDelete);
            if (id.equals(askDelete)) {
                askDelete = null;
                delete.run();
                return;
            }
            askDelete = id;
            buildScenes();
            buildSlides();
            postDelayed(forgetDelete, ASK_MS);
        });
        LayoutParams lp = ask ? new LayoutParams(MATCH, px(7.4f), Gravity.TOP) : new LayoutParams(px(5.6f), px(5.6f), Gravity.TOP | Gravity.RIGHT);
        lp.setMargins(px(0.5f), px(0.5f), px(0.5f), 0);
        cell.addView(x, lp);
    }

    /** The choice of slides changed. */
    void showSlides() {
        buildSlides();
        refresh();
    }

    /** The chosen slides, after a tile that adds more. */
    private void buildSlides() {
        List<Uri> slides = SlideStore.list(getContext());
        slideTitle.setText(slides.isEmpty() ? "ยังไม่ได้เลือกรูป · ตอนนี้ใช้ทุกรูปในเครื่อง"
                : "รูปที่เลือกไว้ " + slides.size() + " รูป · แตะรูปเพื่อจัดตำแหน่ง");
        boolean added = slideCount > 0 && slides.size() > slideCount;
        slideCount = slides.size();
        if (slides.isEmpty()) openSlide(null);
        else if (added) openSlide(slides.get(slides.size() - 1));
        else if (!slides.contains(slide)) openSlide(slides.get(0));
        slideGrid.removeAllViews();
        LinearLayout row = null;
        int cells = (slides.size() / SLIDE_COLUMNS + 1) * SLIDE_COLUMNS; // whole rows, the last ones empty
        for (int i = 0; i < cells; i++) {
            if (i % SLIDE_COLUMNS == 0) {
                row = new LinearLayout(getContext());
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, WRAP);
                if (i > 0) lp.topMargin = px(1.2f);
                slideGrid.addView(row, lp);
            }
            FrameLayout cell = new FrameLayout(getContext());
            if (i == 0) {
                cell.addView(addCard(host::onPickSlides), new LayoutParams(MATCH, MATCH));
            } else if (i <= slides.size()) {
                Uri item = slides.get(i - 1);
                ImageView picture = new ImageView(getContext());
                picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
                picture.setBackgroundColor(CARD);
                round(picture, 1.8f);
                load(picture, item.getPath(), 4);
                boolean open = item.equals(slide);
                if (open) picture.setForeground(box(0, ACCENT, 1.8f, 0.4f));
                picture.setSelected(open);
                picture.setContentDescription("จัดตำแหน่งรูปที่ " + i);
                picture.setOnClickListener(v -> {
                    openSlide(item);
                    buildSlides();
                });
                cell.addView(picture, new LayoutParams(MATCH, MATCH));
                addCross(cell, item.toString(), "รูปที่ " + i, () -> {
                    SlideStore.remove(getContext(), item); // the launcher's own copy, never the original
                    showSlides();
                    host.onSlidesChanged();
                });
            }
            addEven(row, cell, 14.5f, 1.2f, i % SLIDE_COLUMNS == 0);
        }
    }

    /** Puts a slide on the left, where its visible part is chosen. */
    private void openSlide(Uri uri) {
        slide = uri;
        cropView.picture = null;
        cropView.crop = uri == null ? new SlideCrop() : SlideCrop.of(getContext(), uri);
        cropView.invalidate();
        if (uri == null || exec.isShutdown()) return;
        exec.execute(() -> {
            Bitmap b = BitmapFactory.decodeFile(uri.getPath());
            post(() -> {
                if (!uri.equals(slide)) return;
                cropView.picture = b;
                cropView.invalidate();
            });
        });
    }

    private void moveSlide(float dx, float dy, float zoomBy) {
        Bitmap b = cropView.picture;
        if (b == null) return;
        cropView.crop.move(b.getWidth(), b.getHeight(), cropView.getWidth(), cropView.getHeight(), dx, dy, zoomBy);
        cropView.invalidate();
    }

    private void slidePlaced() {
        if (slide == null || cropView.picture == null) return;
        cropView.crop.save(getContext(), slide);
        host.onSlidesChanged();
    }

    private LinearLayout slideTool(char sign, String description, float zoomBy) {
        LinearLayout card = card();
        card.addView(new Sign(getContext(), sign, unit), new LinearLayout.LayoutParams(MATCH, MATCH));
        card.setBackground(box(CARD, EDGE, 1.8f, 0.15f));
        card.setContentDescription(description);
        card.setOnClickListener(v -> {
            moveSlide(0f, 0f, zoomBy);
            slidePlaced();
        });
        return card;
    }

    private LinearLayout addCard(Runnable onTap) {
        LinearLayout add = card();
        add.setOrientation(LinearLayout.VERTICAL);
        add.addView(text("+", 4.4f, ACCENT, false), new LinearLayout.LayoutParams(WRAP, WRAP));
        add.addView(text("เพิ่มรูป", 2f, 0xFFF2F6FB, false), new LinearLayout.LayoutParams(WRAP, WRAP));
        add.setBackground(box(CARD, EDGE, 1.8f, 0.15f));
        add.setOnClickListener(v -> onTap.run());
        return add;
    }

    private void delete(ScenePhoto photo) {
        config.photos.remove(photo);
        photo.file.delete(); // the launcher's own copy, never the original
        boolean shown = config.scene.equals(photo.id);
        if (shown) config.scene = "city";
        buildScenes();
        changed(shown ? "scene" : "");
    }

    // ---------------------------------------------------------------- placing the driver's picture

    private boolean dragPicture(MotionEvent e) {
        ScenePhoto photo = config.photo(config.scene);
        Bitmap picture = preview.ownPicture();
        if (config.drive ? photo == null || picture == null : cropView.picture == null) return false;
        getParent().requestDisallowInterceptTouchEvent(true);
        preview.getParent().getParent().requestDisallowInterceptTouchEvent(true);
        int action = e.getActionMasked(), lifted = action == MotionEvent.ACTION_POINTER_UP ? e.getActionIndex() : -1, n = 0;
        float x = 0f, y = 0f, span = 0f;
        for (int i = 0; i < e.getPointerCount(); i++) {
            if (i == lifted) continue;
            x += e.getX(i);
            y += e.getY(i);
            n++;
        }
        x /= n;
        y /= n;
        for (int i = 0; i < e.getPointerCount(); i++) if (i != lifted) span += (float) Math.hypot(e.getX(i) - x, e.getY(i) - y) / n;
        if (action == MotionEvent.ACTION_MOVE) {
            float zoomBy = n > 1 && lastSpan > 1f && span > 1f ? span / lastSpan : 1f, k = preview.scenePixelsPerPixel();
            if (config.drive) photo.move(picture, (x - lastX) * k, (y - lastY) * k, zoomBy);
            else moveSlide(x - lastX, y - lastY, zoomBy);
            placed = true;
            // Composing takes a few milliseconds; no more often than the eye needs
            if (config.drive && SystemClock.uptimeMillis() - placedMs > 30L) {
                preview.placeOwnPicture();
                placedMs = SystemClock.uptimeMillis();
            }
        } else if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) && placed) {
            placed = false;
            if (config.drive) picturePlaced();
            else slidePlaced();
        }
        lastX = x;
        lastY = y;
        lastSpan = span;
        return true;
    }

    private void picturePlaced() {
        preview.placeOwnPicture();
        config.save();
        host.onSceneChanged();
    }

    private View tool(char sign, String description, float zoom) {
        View t = new Sign(getContext(), sign, unit);
        t.setContentDescription(description);
        t.setBackground(box(0xFF2A3A5A, 0, 1.4f, 0f));
        t.setOnClickListener(v -> {
            ScenePhoto photo = config.photo(config.scene);
            Bitmap picture = preview.ownPicture();
            if (photo == null || picture == null) return;
            photo.move(picture, 0f, 0f, zoom);
            picturePlaced();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(6.4f), px(5.8f));
        lp.leftMargin = px(0.7f);
        t.setLayoutParams(lp);
        return t;
    }

    // ---------------------------------------------------------------- building blocks

    private int px(float units) {
        return Math.round(units * unit);
    }

    private TextView text(String s, float size, int color, boolean bold) {
        TextView t = new TextView(getContext());
        t.setText(s);
        t.setSingleLine(true);
        t.setTextColor(color);
        t.setTypeface(bold ? Fonts.semiBold(getContext()) : Fonts.regular(getContext()));
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * unit);
        return t;
    }

    private TextView title(LinearLayout column, String s) {
        TextView t = text(s, 2f, DIM, false);
        t.setIncludeFontPadding(false);
        t.setPadding(0, px(0.9f), 0, px(0.5f));
        column.addView(t);
        return t;
    }

    private LinearLayout column(LinearLayout parent) {
        LinearLayout l = new LinearLayout(getContext());
        l.setOrientation(LinearLayout.VERTICAL);
        parent.addView(l, new LinearLayout.LayoutParams(MATCH, WRAP));
        return l;
    }

    private LinearLayout slider(LinearLayout column) {
        HorizontalScrollView scroll = new HorizontalScrollView(getContext());
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setHorizontalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(px(5));
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        LinearLayout row = new LinearLayout(getContext());
        scroll.addView(row);
        column.addView(scroll, new LinearLayout.LayoutParams(MATCH, WRAP));
        return row;
    }

    private GradientDrawable box(int color, int edge, float corner, float border) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(corner * unit);
        if (border > 0f) g.setStroke(Math.max(1, px(border)), edge);
        return g;
    }

    private void round(View v, float corner) {
        v.setClipToOutline(true);
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), corner * unit);
            }
        });
    }

    private LinearLayout card() {
        LinearLayout l = new LinearLayout(getContext());
        l.setGravity(Gravity.CENTER);
        return l;
    }

    private void option(String key, String value, View card, TextView label) {
        Option o = new Option(key, value, card, label);
        options.add(o);
        card.setOnClickListener(v -> {
            if (!isChosen(o)) choose(o);
        });
    }

    private LinearLayout textCard(String key, String value, String name, float size) {
        LinearLayout card = card();
        TextView label = text(name, size, 0xFFF2F6FB, false);
        card.addView(label);
        option(key, value, card, label);
        return card;
    }

    private LinearLayout pictureCard(String key, String value, String name, float pictureHeight, ImageView.ScaleType fit) {
        LinearLayout card = card();
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(px(0.4f), px(0.4f), px(0.4f), 0);
        ImageView picture = new ImageView(getContext());
        picture.setScaleType(fit);
        if (fit == ImageView.ScaleType.CENTER_CROP) round(picture, 1.4f);
        card.addView(picture, new LinearLayout.LayoutParams(MATCH, px(pictureHeight)));
        TextView label = text(name, 2f, 0xFFF2F6FB, false);
        label.setIncludeFontPadding(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP, 0, 1f);
        label.setGravity(Gravity.CENTER);
        card.addView(label, lp);
        option(key, value, card, label);
        return card;
    }

    private void addEven(LinearLayout row, View card, float height, float gap, boolean first) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, px(height), 1f);
        if (!first) lp.leftMargin = px(gap);
        row.addView(card, lp);
    }

    private void addFixed(LinearLayout row, View card, float width, float height) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(width), px(height));
        if (row.getChildCount() > 0) lp.leftMargin = px(1.2f);
        row.addView(card, lp);
    }

    private View swatch(int color) {
        View v = new View(getContext());
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        g.setStroke(Math.max(1, px(0.18f)), 0xFFAAB6C8);
        v.setBackground(g);
        return v;
    }

    /** Fills in a small picture; {@code name} is an asset, or a path of a file. */
    private void load(ImageView into, String name, int sample) {
        if (name.equals(into.getTag()) || exec.isShutdown()) return;
        into.setTag(name);
        Bitmap known = pictures.get(name);
        if (known != null) {
            into.setImageBitmap(known);
            return;
        }
        exec.execute(() -> {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            Bitmap b = null;
            if (name.startsWith("/")) {
                b = BitmapFactory.decodeFile(name, o);
            } else {
                try (InputStream in = getContext().getAssets().open(name)) {
                    b = BitmapFactory.decodeStream(in, null, o);
                } catch (IOException ignored) {}
            }
            Bitmap done = b;
            post(() -> {
                if (done != null) pictures.put(name, done);
                if (name.equals(into.getTag())) into.setImageBitmap(done);
            });
        });
    }

    /** A slide the way the card will show it. */
    private static final class CropView extends View {
        Bitmap picture;
        SlideCrop crop = new SlideCrop();
        private final Matrix matrix = new Matrix();
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);

        CropView(Context ctx) {
            super(ctx);
        }

        @Override
        protected void onDraw(Canvas c) {
            if (picture == null) return;
            crop.place(matrix, picture.getWidth(), picture.getHeight(), getWidth(), getHeight());
            c.drawBitmap(picture, matrix, paint);
        }
    }

    /** A plus, minus or cross right in the middle, where a font would not put it. */
    private static final class Sign extends View {
        private final char sign;
        private final float arm;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Sign(Context ctx, char sign, float unit) {
            super(ctx);
            this.sign = sign;
            arm = unit * (sign == 'x' ? 0.95f : 1.25f);
            paint.setColor(0xFFFFFFFF);
            paint.setStrokeWidth(unit * 0.42f);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        protected void onDraw(Canvas c) {
            float x = getWidth() * 0.5f, y = getHeight() * 0.5f;
            if (sign == 'x') {
                c.drawLine(x - arm, y - arm, x + arm, y + arm, paint);
                c.drawLine(x - arm, y + arm, x + arm, y - arm, paint);
                return;
            }
            c.drawLine(x - arm, y, x + arm, y, paint);
            if (sign == '+') c.drawLine(x, y - arm, x, y + arm, paint);
        }
    }

    /** A speedometer on its card. */
    private static final class DialSample extends View {
        private final Dial dial;
        private final boolean off;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        DialSample(Context ctx, String type, int size) {
            super(ctx);
            off = type.equals("off");
            dial = new Dial(ctx, type, size * 0.45f);
        }

        @Override
        protected void onDraw(Canvas c) {
            float x = getWidth() * 0.5f, y = getHeight() * 0.5f, r = getWidth() * 0.27f;
            if (!off) {
                dial.draw(c, x, y, 95f, 700L);
                return;
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(r * 0.12f);
            paint.setColor(0xFF8BA0BF);
            c.drawCircle(x, y, r, paint);
            c.drawLine(x - r * 0.7f, y + r * 0.7f, x + r * 0.7f, y - r * 0.7f, paint);
        }
    }
}
