package com.rustcar.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.StaticLayout;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.HashMap;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Smoked-glass renderer driven by the Rust core engine.
 * - Proportional sizing from viewport height (looks identical on 600p head units AND 1080p+ high-DPI displays)
 * - Neutral crystal-clear smoked glass with crisp 1px white translucent borders
 * - Two pages; rail and controls follow the driver side chosen in Settings
 * - Zero ViewGroup overhead, zero per-frame heap allocations, 0% CPU when idle
 * - First launch defaults to Pure Black (#000000) with 0 bytes background bitmap RAM
 */
public final class LauncherView extends View {

    public interface ActionDispatcher {
        void dispatch(int kind, String arg);
    }

    // Offsets into rects[], in the order packed by nativeGetLayoutRects (4 floats per rect)
    private static final int R_RAIL = 0, R_RAIL_ITEMS = 4, R_VIEWPORT = 20, R_BOTTOM_BAR = 24, R_PAGE_DOTS = 28;
    private static final int R_DONE_EDIT = 36, R_PREV_PAGE = 40, R_PAGE_COUNTER = 44, R_NEXT_PAGE = 48;
    private static final int R_DRIVE_SPEED_CARD = 52, R_MEDIA_CARD = 56, R_ALBUM_ART = 60, R_MEDIA_PROGRESS = 64;
    private static final int R_MEDIA_PREV = 68, R_MEDIA_PLAY = 72, R_MEDIA_NEXT = 76, R_MEDIA_OPEN = 168;
    private static final int R_INFO_CARD = 80, R_SPEED_CARD = 84;
    private static final int R_DOCK = 88, R_DOCK_SLOTS = 92, R_DOCK_DELETE = 116;
    private static final int R_MAP_CARD = 140, R_DRIVE_INFO_CARD = 144, R_HEADING_CARD = 148, R_MAP_BTN = 152;
    private static final int R_MODAL = 156, R_MODAL_CLOSE = 160, R_MODAL_CONTENT = 164, R_APP_REBOOT = 172;
    // Picture skin only
    private static final int R_CLOCK = 176, R_SHORTCUTS = 180, R_SHORTCUT_AUTO = 184, R_SHORTCUT_MAP = 188;
    private static final int R_VOLUME = 192, R_DRIVE_VOLUME = 204; // card, minus, plus
    private static final int RECT_FLOATS = 216;

    // Indexes into fState[], iState[] and strSnap[], in the order written by the functions in lib.rs
    private static final int F_PAGE_SCROLL = 0, F_OVERLAY_SCROLL = 1, F_MEDIA_PROGRESS = 2, F_SPEED = 3, F_BEARING = 4;
    private static final int F_TOAST = 5, F_VOLUME_BAR = 6, F_GRID_CELL_H = 7, F_DOCK_SCROLL = 8;
    private static final int I_PAGE = 0, I_OVERLAY = 1, I_PICKER_SLOT = 2, I_EDITING = 3, I_PRESSED_RAIL = 4, I_BG_MODE = 5;
    private static final int I_BG_COLOR = 6, I_PLAYING = 7, I_TEMP = 8, I_WEATHER = 9, I_CARD_COLOR = 10, I_GPS_FIX = 11;
    private static final int I_DRIVER_RIGHT = 12, I_PICTURE_SKIN = 13, I_CLOCK_24H = 14, I_CELSIUS = 15, I_VOLUME_PCT = 16, I_LAYOUT_REV = 17;
    private static final int I_IS_DAY = 18, I_WIND = 19, I_WMO_CODE = 20, I_HAS_WEATHER = 21, I_WIFI = 22, I_GRID_COLS = 23;
    private static final int I_PICKER_EXTRA = 24, I_DOCK_COUNT = 25, I_SCREEN_OFF = 26, I_SEEKING = 27, I_MEDIA_POS = 28, I_MEDIA_LENGTH = 29;
    private static final int I_CARD_CLEAR = 30, I_SETTINGS_TAB = 31;
    private static final int S_MEDIA_APP = 0, S_TITLE = 1, S_ARTIST = 2, S_PLACE = 3, S_BG_PATH = 4, S_SOUND_APP = 5;
    private static final int S_MAP_APP = 6, S_MAP_NAME = 7, S_COORDS = 8, S_TOAST = 9, S_DOCK = 10;

    private static final int TEXT_DIM = 0xFFB0B6BE;
    private static final int ACCENT = 0xFFD3ECF9, ON_ACCENT = 0xFF0B3A55, MUTED = 0xFFFF9A8F;

    private static final int PAGE_COUNT = 2;
    private static final int DOCK_COLS = 6;
    private static final int DOCK_SLOTS = DOCK_COLS * 2; // shortcut row, then main row

    private static final int[] SOLID_SWATCHES = {
            0xFF000000, 0xFF061224, 0xFF14161A, 0xFF1E080E, 0xFF061B17, 0xFF120B24
    };
    /** Picture skin colours per swatch, lighter than the swatch: card, button on a card, bar, dialog. */
    private static final int[][] CARD_TINTS = {
            {0xEB060607, 0xFF222428, 0xF2000000, 0xFA0A0A0C},
            {0xF2102140, 0xFF21395F, 0xF20A162C, 0xFA0D1A33},
            {0xF21E1F21, 0xFF303236, 0xF2131416, 0xFA1A1B1E},
            {0xF233131C, 0xFF542634, 0xF2220B12, 0xFA280F17},
            {0xF20F3029, 0xFF1F4F45, 0xF209201B, 0xFA0C2721},
            {0xF2261A42, 0xFF3D2D62, 0xF218102C, 0xFA1E1535},
    };
    private static final int TINT_CARD = 0, TINT_INNER = 1, TINT_BAR = 2, TINT_DIALOG = 3;

    private static final String[] SOLID_SWATCH_LABELS = {
            "ดำสนิท", "น้ำเงิน", "เทาเข้ม", "แดงเข้ม", "เขียวเข้ม", "คราม"
    };
    private static final String[] COMPASS_DIRS = {
            "เหนือ", "ตะวันออกเฉียงเหนือ", "ตะวันออก", "ตะวันออกเฉียงใต้",
            "ใต้", "ตะวันตกเฉียงใต้", "ตะวันตก", "ตะวันตกเฉียงเหนือ"};

    private final SystemBridge bridge;
    private final ActionDispatcher dispatcher;
    private final float density;

    // Pre-allocated JNI transfer buffers (0 allocations per frame)
    private final float[] rects = new float[RECT_FLOATS];
    private final float[] fState = new float[F_DOCK_SCROLL + 1];
    private final int[] iState = new int[I_SETTINGS_TAB + 1];
    private final float[] settingsItems = new float[160];
    private int settingsItemCount = 0;
    private int layoutRev = -1;
    private final TextPaint titlePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private StaticLayout titleLayout;
    private String titleLayoutText = "";

    // Cached strings snapshot
    private String rawStrings = "";
    private final String[] strSnap = new String[S_DOCK + DOCK_SLOTS];
    private final String[] homePkgs = new String[DOCK_SLOTS];
    private final String[] homeLabels = new String[DOCK_SLOTS];

    // Pre-allocated drawing tools (100% zero GC churn per frame)
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG) {
        @Override
        public void setTextSize(float size) {
            // Text that is small already keeps its size, to stay readable from the driver's seat
            super.setTextSize(Math.max(size * Fonts.SCALE, Math.min(size, 14f * sc)));
        }
    };
    private final Typeface tfRegular;
    private final Typeface tfBold;
    private final RectF rTmp = new RectF();
    private final RectF rTmp2 = new RectF();
    private final RectF rTmp3 = new RectF();
    private final Path pathTmp = new Path();
    private final StringBuilder timeSb = new StringBuilder(10);
    private final Paint.FontMetrics fmTmp = new Paint.FontMetrics();
    private final Date dateTmp = new Date();
    private final SimpleDateFormat fmtTime24 = new SimpleDateFormat("HH:mm", Locale.getDefault());
    private final SimpleDateFormat fmtTime12 = new SimpleDateFormat("h:mm", Locale.getDefault());
    private static final Locale THAI = new Locale("th");
    private final SimpleDateFormat fmtDay = new SimpleDateFormat("EEEE", THAI);
    private final SimpleDateFormat fmtDateLong = new SimpleDateFormat("EEEE d MMMM", THAI);
    private final SimpleDateFormat fmtDate = new SimpleDateFormat("d MMM", THAI);

    // Cached neutral smoked-glass gradients (rebuilt only on resize)
    private Bitmap bgBitmap;
    private final android.graphics.Rect srcTmp = new android.graphics.Rect();
    private Bitmap albumArtBitmap;
    private LinearGradient railGrad;
    private LinearGradient topShade; // keeps the clock readable over bright pictures
    private LinearGradient mediaGlassGrad;
    private LinearGradient pageGlassGrad;
    private LinearGradient dockGlassGrad;
    private LinearGradient slotDividerGrad;
    // Pre-baked 2010-2018 dimensional glossy weather icon shaders (rebuilt only on resize, 0 allocs per frame)
    private RadialGradient sunGlossGrad;
    private RadialGradient hotSunGlossGrad;
    private RadialGradient partlySunGlossGrad;
    private LinearGradient moonGlossGrad;
    private LinearGradient cloudLightGrad;
    private LinearGradient cloudRainGrad;
    private LinearGradient cloudStormGrad;
    private LinearGradient boltGlossGrad;
    private LinearGradient frostGlossGrad;

    private static final float WX_R = 100f;

    // Viewport-proportional scale unit (h / 720f) so strokes/radii/text scale identically at any resolution
    private float sc = 1f;

    private long lastTickMs = 0L;
    private boolean animScheduled = false;
    private MapPane mapPane;
    private FloatingLayer floatingLayer;
    private boolean floatingShown = false;

    private final Runnable frameRunnable = new Runnable() {
        @Override
        public void run() {
            animScheduled = false;
            long now = SystemClock.uptimeMillis();
            float dt = lastTickMs > 0 ? Math.min(0.05f, Math.max(0.001f, (now - lastTickMs) / 1000f)) : 0.016f;
            lastTickMs = now;

            boolean keepGoing = NativeBridge.nativeTick(dt, now);
            drainRustActions();
            float toastBefore = fState[F_TOAST];
            NativeBridge.nativeGetFrameState(fState, iState);
            if (fState[F_TOAST] > toastBefore) syncFromRust(); // a long press shows a new message
            else syncLayers();
            invalidate();

            if (keepGoing) {
                scheduleNextFrame();
            } else {
                lastTickMs = 0L;
            }
        }
    };

    public LauncherView(Context context, SystemBridge bridge, ActionDispatcher dispatcher) {
        super(context);
        this.bridge = bridge;
        this.dispatcher = dispatcher;
        this.density = context.getResources().getDisplayMetrics().density;

        tfRegular = Fonts.regular(context);
        tfBold = Fonts.semiBold(context);

        strokePaint.setStyle(Paint.Style.STROKE);
        dashPaint.setStyle(Paint.Style.STROKE);
        textPaint.setTypeface(tfRegular);

        for (int i = 0; i < strSnap.length; i++) strSnap[i] = "";
        for (int i = 0; i < DOCK_SLOTS; i++) {
            homePkgs[i] = ""; homeLabels[i] = "";
        }

        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;
        sc = Math.max(0.55f, h / 720f);
        dashPaint.setPathEffect(new DashPathEffect(new float[]{6f * sc, 5f * sc}, 0f));

        NativeBridge.nativeResize(w, h, density);
        layoutRev = -1; // forces syncFromRust to read the new rects and rebuild shaders
        syncFromRust();
        rebuildBackgroundBitmap();
    }

    private void buildCachedShaders() {
        // Subtle glossy reflection along the rail, brightest at the screen edge
        boolean railRight = iState[I_DRIVER_RIGHT] == 1;
        float railEdge = railRight ? rects[R_RAIL] + rects[R_RAIL + 2] : 0f;
        float railInner = railRight ? rects[R_RAIL] : Math.max(1f, rects[R_RAIL + 2]);
        railGrad = new LinearGradient(
                railEdge, 0, railInner, 0,
                new int[]{0x48383C44, 0x22161A22, 0x00080A0E},
                new float[]{0f, 0.55f, 1f},
                Shader.TileMode.CLAMP);

        topShade = new LinearGradient(0, 0, 0, Math.max(1f, getHeight() * 0.42f), 0x80000000, 0, Shader.TileMode.CLAMP);
        mediaGlassGrad = verticalGrad(R_MEDIA_CARD, 0x22FFFFFF, 0x16070B12);
        pageGlassGrad = verticalGrad(R_VIEWPORT, 0x22FFFFFF, 0x16070B12);
        dockGlassGrad = verticalGrad(R_DOCK, 0x1EFFFFFF, 0x24070B12);

        // Crisp vertical etched glass divider between each dock slot
        slotDividerGrad = new LinearGradient(
                0, rects[R_DOCK + 1] + 4f * sc, 0, rects[R_DOCK + 1] + rects[R_DOCK + 3] - 4f * sc,
                new int[]{0x04FFFFFF, 0x22FFFFFF, 0x22FFFFFF, 0x04FFFFFF},
                new float[]{0f, 0.14f, 0.86f, 1f},
                Shader.TileMode.CLAMP);

        // Weather icon shaders are built once around (0,0) at radius WX_R; drawWeatherAt scales them into place
        final float wCx = 0f, wCy = 0f, wR = WX_R;
        float[] triStops = {0f, 0.52f, 1f};

        sunGlossGrad = new RadialGradient(
                wCx - wR * 0.18f, wCy - wR * 0.20f, wR * 0.80f,
                new int[]{0xFFFFF8B0, 0xFFFFCC00, 0xFFE07B00}, triStops, Shader.TileMode.CLAMP);
        hotSunGlossGrad = new RadialGradient(
                wCx - wR * 0.18f, wCy - wR * 0.20f, wR * 0.82f,
                new int[]{0xFFFFF3A8, 0xFFFF8F00, 0xFFD83C0E}, triStops, Shader.TileMode.CLAMP);
        partlySunGlossGrad = new RadialGradient(
                wCx - wR * 0.36f, wCy - wR * 0.36f, wR * 0.58f,
                new int[]{0xFFFFF8B0, 0xFFFFCC00, 0xFFE07B00}, triStops, Shader.TileMode.CLAMP);
        moonGlossGrad = new LinearGradient(
                wCx - wR * 0.65f, wCy - wR * 0.82f, wCx + wR * 0.65f, wCy + wR * 0.82f,
                new int[]{0xFFFFFFFF, 0xFFD8E4F2, 0xFF839AB8}, triStops, Shader.TileMode.CLAMP);
        cloudLightGrad = new LinearGradient(
                0f, wCy - wR * 0.88f, 0f, wCy + wR * 0.66f,
                new int[]{0xFFFFFFFF, 0xFFE4ECF4, 0xFF99ABC0}, triStops, Shader.TileMode.CLAMP);
        cloudRainGrad = new LinearGradient(
                0f, wCy - wR * 0.90f, 0f, wCy + wR * 0.45f,
                new int[]{0xFFCFDCE8, 0xFF8FA4BA, 0xFF596D82}, triStops, Shader.TileMode.CLAMP);
        cloudStormGrad = new LinearGradient(
                0f, wCy - wR * 0.92f, 0f, wCy + wR * 0.42f,
                new int[]{0xFF9EB0C4, 0xFF5D7086, 0xFF334152}, triStops, Shader.TileMode.CLAMP);
        boltGlossGrad = new LinearGradient(
                0f, wCy + wR * 0.08f, 0f, wCy + wR * 1.04f,
                new int[]{0xFFFFFDE0, 0xFFFFD400, 0xFFE68400}, triStops, Shader.TileMode.CLAMP);
        frostGlossGrad = new LinearGradient(
                wCx - wR * 0.70f, wCy - wR * 0.80f, wCx + wR * 0.70f, wCy + wR * 0.80f,
                new int[]{0xFFFFFFFF, 0xFFA2E6FF, 0xFF289CE0}, triStops, Shader.TileMode.CLAMP);
    }

    private LinearGradient verticalGrad(int rectIdx, int topColor, int bottomColor) {
        float top = rects[rectIdx + 1];
        return new LinearGradient(
                0, top, 0, Math.max(top + 1f, top + rects[rectIdx + 3]), topColor, bottomColor, Shader.TileMode.CLAMP);
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(frameRunnable);
        animScheduled = false;
        super.onDetachedFromWindow();
    }

    public void setAlbumArt(Bitmap bmp) {
        this.albumArtBitmap = bmp;
        invalidate();
    }

    public void syncFromRust() {
        NativeBridge.nativeGetFrameState(fState, iState);
        String raw = NativeBridge.nativeGetStringsSnapshot();
        if (raw != null && !raw.equals(rawStrings)) {
            rawStrings = raw;
            String[] lines = raw.split("\n", -1);
            int n = Math.min(lines.length, strSnap.length);
            for (int i = 0; i < n; i++) strSnap[i] = lines[i];
            for (int i = 0; i < DOCK_SLOTS; i++) {
                parseSlotLine(S_DOCK + i < lines.length ? lines[S_DOCK + i] : "", homePkgs, homeLabels, i);
            }
        }
        bridge.prewarmIcons(homePkgs);
        // Driver side or phone connection changed the layout: refresh everything derived from it
        boolean layoutChanged = iState[I_LAYOUT_REV] != layoutRev;
        if (layoutChanged) {
            layoutRev = iState[I_LAYOUT_REV];
            NativeBridge.nativeGetLayoutRects(rects);
            buildCachedShaders();
            if (mapPane != null) {
                mapPane.setGeometry(
                        rects[R_VIEWPORT], rects[R_VIEWPORT + 1], rects[R_VIEWPORT + 2], rects[R_VIEWPORT + 3],
                        rects[R_MAP_CARD], rects[R_MAP_CARD + 1], rects[R_MAP_CARD + 2], rects[R_MAP_CARD + 3],
                        cardRadius());
            }
        }
        if (layoutChanged || iState[I_OVERLAY] == 1) {
            settingsItemCount = NativeBridge.nativeGetSettingsItems(settingsItems) / 5;
        }
        syncLayers();
    }

    private static void parseSlotLine(String line, String[] pkgs, String[] labels, int idx) {
        if (line == null || line.isEmpty()) {
            pkgs[idx] = "";
            labels[idx] = "";
            return;
        }
        int tab = line.indexOf('\t');
        if (tab >= 0) {
            pkgs[idx] = line.substring(0, tab);
            labels[idx] = line.substring(tab + 1);
        } else {
            pkgs[idx] = line;
            labels[idx] = line;
        }
    }

    public void drainRustActions() {
        while (true) {
            String act = NativeBridge.nativePollAction();
            if (act == null || act.isEmpty()) break;
            int bar = act.indexOf('|');
            if (bar <= 0) continue;
            try {
                int kind = Integer.parseInt(act.substring(0, bar));
                String arg = act.substring(bar + 1);
                dispatcher.dispatch(kind, arg);
            } catch (Throwable ignored) {}
        }
    }

    public void kickAnimation() {
        if (!animScheduled) {
            lastTickMs = SystemClock.uptimeMillis();
            scheduleNextFrame();
        }
    }

    private void scheduleNextFrame() {
        if (!animScheduled) {
            animScheduled = true;
            postOnAnimation(frameRunnable);
        }
    }

    public void rebuildBackgroundBitmap() {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        syncFromRust();
        int bgMode = iState[I_BG_MODE];
        String bgPath = strSnap[S_BG_PATH];

        if (bgBitmap != null) {
            bgBitmap.recycle();
            bgBitmap = null;
        }
        if (bgMode == 6) {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            // 565 shows bands in skies, which the glass skin hides behind its panels
            opts.inPreferredConfig = isWallpaperSkin() ? Bitmap.Config.ARGB_8888 : Bitmap.Config.RGB_565;
            bgBitmap = BitmapFactory.decodeFile(bgPath, opts); // null when the file is gone: stays black
        } else if (bgMode != 0 && bgMode != 5) { // plain colours need no bitmap
            int bw = (bgMode == 2) ? Math.min(w, 1280) : Math.max(320, Math.min(w / 2, 640));
            int bh = (bgMode == 2) ? Math.min(h, 720) : Math.max(180, Math.min(h / 2, 360));
            bgBitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.RGB_565);
            NativeBridge.nativeRenderBackground(bgBitmap, bgMode);
        }
        invalidate();
    }

    public void releaseBitmaps() {
        if (bgBitmap != null) {
            bgBitmap.recycle();
            bgBitmap = null;
        }
        albumArtBitmap = null;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int act;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: act = 0; break;
            case MotionEvent.ACTION_MOVE: act = 1; break;
            case MotionEvent.ACTION_UP: act = 2; break;
            default: act = 3; break;
        }
        long now = SystemClock.uptimeMillis();
        NativeBridge.nativeOnTouch(act, event.getX(), event.getY(), now);
        if (act == 1) { // a drag only moves things, and the next frame reads where they are
            kickAnimation();
            return true;
        }
        drainRustActions();
        syncFromRust();
        kickAnimation();
        invalidate();
        return true;
    }

    // =========================================================================
    // Main Hardware-Accelerated Render Pass
    // =========================================================================

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        // Display Blackout / Screen Off mode: pure #000000 with zero UI overdraw (tap anywhere to wake)
        if (iState[I_SCREEN_OFF] == 1) {
            canvas.drawColor(Color.BLACK);
            return;
        }

        // 1. Background Layer (Pure Black #000000 by default on first launch)
        int bgMode = iState[I_BG_MODE];
        if (bgMode == 0) {
            canvas.drawColor(Color.BLACK);
        } else if (bgMode == 5) {
            canvas.drawColor(iState[I_BG_COLOR] | 0xFF000000);
        } else if (bgBitmap != null && !bgBitmap.isRecycled()) {
            rTmp.set(0, 0, w, h);
            canvas.drawBitmap(bgBitmap, null, rTmp, bmpPaint);
        } else {
            canvas.drawColor(Color.BLACK);
        }

        boolean pictureSkin = isWallpaperSkin();
        if (bgMode != 0) drawPictureShade(canvas);

        // 2. Icon-only rail on the driver side
        if (!pictureSkin) drawRail(canvas);

        // 3. Swipable 2-Page Viewport
        float pvX = rects[R_VIEWPORT], pvY = rects[R_VIEWPORT + 1];
        float pvW = rects[R_VIEWPORT + 2], pvH = rects[R_VIEWPORT + 3];
        float scrollX = fState[F_PAGE_SCROLL];

        canvas.save();
        canvas.clipRect(pvX - 4f, pvY - 4f, pvX + pvW + 4f, pvY + pvH + 4f);
        for (int page = 0; page < PAGE_COUNT; page++) {
            float offset = (page - scrollX) * (pvW + 24f * sc);
            if (Math.abs(offset) > pvW + 40f * sc) continue;
            canvas.save();
            canvas.translate(offset, 0f);
            if (page == 0 && pictureSkin) drawPictureHome(canvas);
            else if (page == 0) drawPage1Home(canvas);
            else drawPage2Drive(canvas);
            canvas.restore();
        }
        canvas.restore();

        // 4. Bottom pagination bar
        if (pictureSkin) drawPictureBar(canvas);
        else drawBottomBar(canvas);

        // 5. Active Modal Overlay (Settings / All Apps / App Picker)
        int overlay = iState[I_OVERLAY];
        if (overlay != 0) {
            drawOverlay(canvas, overlay);
            if (pictureSkin) drawRail(canvas); // still usable, so not dimmed
        }
    }

    /** Darkens the top of the picture so the clock stays readable. */
    void drawPictureShade(Canvas canvas) {
        if (!isWallpaperSkin()) return;
        fillPaint.setColor(0xFF000000);
        fillPaint.setShader(topShade);
        canvas.drawRect(0, 0, getWidth(), getHeight() * 0.42f, fillPaint);
        fillPaint.setShader(null);
    }

    /** The first page without its background, for {@link WallpaperEditor}. */
    void drawHomePreview(Canvas canvas) {
        if (isWallpaperSkin()) {
            drawPictureHome(canvas);
            drawPictureBar(canvas);
        } else {
            drawRail(canvas);
            drawPage1Home(canvas);
            drawBottomBar(canvas);
        }
    }

    /** Volume OSD and toast, drawn by {@link FloatingLayer} so they also appear above the live map. */
    private void drawFloating(Canvas canvas) {
        if (iState[I_SCREEN_OFF] == 1) return;
        if (fState[F_VOLUME_BAR] > 0f) {
            drawVolumeOsd(canvas);
        }
        if (fState[F_TOAST] > 0f && strSnap[S_TOAST] != null && !strSnap[S_TOAST].isEmpty()) {
            drawToast(canvas, strSnap[S_TOAST], Math.min(1f, fState[F_TOAST] * 2.5f));
        }
    }

    // -------------------------------------------------------------------------
    // Driver-side rail (Vol+, Vol-, App Grid, Screen Off)
    // -------------------------------------------------------------------------

    private void drawRail(Canvas canvas) {
        boolean pictureSkin = isWallpaperSkin();
        setRect(rTmp, 0);
        if (railGrad != null && !pictureSkin) {
            fillPaint.setShader(railGrad);
            canvas.drawRect(rTmp, fillPaint);
            fillPaint.setShader(null);
        }

        int overlay = iState[I_OVERLAY];
        int pressed = iState[I_PRESSED_RAIL];
        float screenH = Math.max(360f, getHeight());

        for (int i = pictureSkin ? 2 : 0; i < 4; i++) { // the picture skin has a volume card instead
            setRect(rTmp, R_RAIL_ITEMS + i * 4);
            boolean isPressed = (pressed == i);
            boolean active = (overlay == 2 && i == 2);

            if (isPressed || active) {
                fillPaint.setShader(null);
                fillPaint.setColor(isPressed ? 0x28FFFFFF : 0x1AFFFFFF);
                float padX = rTmp.width() * 0.14f;
                float padY = rTmp.height() * 0.10f;
                canvas.drawRoundRect(
                        rTmp.left + padX, rTmp.top + padY,
                        rTmp.right - padX, rTmp.bottom - padY,
                        10f * sc, 10f * sc, fillPaint);
            }

            float cx = rTmp.centerX();
            float cy = rTmp.centerY();
            int fg = (isPressed || active) ? 0xFFFFFFFF : 0xF0FFFFFF;
            drawRailGlyph(canvas, i, cx, cy, screenH, fg);
        }
    }

    private void drawRailGlyph(Canvas c, int idx, float cx, float cy, float screenH, int color) {
        fillPaint.setShader(null);
        fillPaint.setColor(color);
        strokePaint.setShader(null);
        strokePaint.setColor(color);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);

        switch (idx) {
            case 3: { // Screen Off / Display Blackout (Automotive Power icon)
                float pr = screenH * 0.0215f;
                float sw = Math.max(2.2f, screenH * 0.0044f);
                strokePaint.setStrokeWidth(sw);
                strokePaint.setStrokeCap(Paint.Cap.ROUND);
                float arcCy = cy + pr * 0.08f;
                rTmp3.set(cx - pr, arcCy - pr, cx + pr, arcCy + pr);
                c.drawArc(rTmp3, -52f, 284f, false, strokePaint);
                c.drawLine(cx, cy - pr * 1.12f, cx, cy - pr * 0.08f, strokePaint);
                break;
            }
            case 2: { // Pioneer Asymmetric App Drawer Grid
                float gs = screenH * 0.041f;
                float colW = gs * 0.275f;
                float gap = gs * 0.0875f;
                float x0 = cx - gs * 0.5f;
                float y0 = cy - gs * 0.5f;
                float cr = gs * 0.045f;
                // Top row: 3 equal squares
                for (int col = 0; col < 3; col++) {
                    float lx = x0 + col * (colW + gap);
                    c.drawRoundRect(lx, y0, lx + colW, y0 + colW, cr, cr, fillPaint);
                }
                // Bottom section: col 0 & col 2 tall vertical bars; col 1 two stacked squares
                float by = y0 + colW + gap;
                float tallH = gs - (colW + gap);
                c.drawRoundRect(x0, by, x0 + colW, by + tallH, cr, cr, fillPaint);
                float midX = x0 + colW + gap;
                c.drawRoundRect(midX, by, midX + colW, by + colW, cr, cr, fillPaint);
                float midY2 = by + colW + gap;
                c.drawRoundRect(midX, midY2, midX + colW, by + tallH, cr, cr, fillPaint);
                float rightX = x0 + 2f * (colW + gap);
                c.drawRoundRect(rightX, by, rightX + colW, by + tallH, cr, cr, fillPaint);
                break;
            }
            case 0: { // Volume +
                float ps = screenH * 0.0175f;
                strokePaint.setStrokeWidth(Math.max(2.2f, screenH * 0.0052f));
                strokePaint.setStrokeCap(Paint.Cap.BUTT);
                c.drawLine(cx - ps, cy, cx + ps, cy, strokePaint);
                c.drawLine(cx, cy - ps, cx, cy + ps, strokePaint);
                strokePaint.setStrokeCap(Paint.Cap.ROUND);
                break;
            }
            case 1: { // Volume -
                float ms = screenH * 0.0170f;
                strokePaint.setStrokeWidth(Math.max(2.2f, screenH * 0.0052f));
                strokePaint.setStrokeCap(Paint.Cap.BUTT);
                c.drawLine(cx - ms, cy, cx + ms, cy, strokePaint);
                strokePaint.setStrokeCap(Paint.Cap.ROUND);
                break;
            }
        }
    }

    // -------------------------------------------------------------------------
    // Shared Crystal Neutral Pioneer Smoked-Glass Panel
    // -------------------------------------------------------------------------

    private void drawSmokedGlass(Canvas c, RectF r, float rad, Shader grad, int borderColor) {
        if (isWallpaperSkin()) { // plain flat cards
            fillPaint.setShader(null);
            fillPaint.setColor(tint(TINT_CARD));
            c.drawRoundRect(r, rad, rad, fillPaint);
            return;
        }
        fillPaint.setShader(grad);
        c.drawRoundRect(r, rad, rad, fillPaint);
        fillPaint.setShader(null);

        strokePaint.setColor(borderColor);
        strokePaint.setStrokeWidth(Math.max(1.2f, 1.3f * sc));
        c.drawRoundRect(r, rad, rad, strokePaint);
    }

    // -------------------------------------------------------------------------
    // PAGE 1: HOME
    // -------------------------------------------------------------------------

    private void drawPage1Home(Canvas canvas) {
        drawMediaCard(canvas);
        drawInfoCard(canvas, R_INFO_CARD);
        drawSpeedCard(canvas, R_SPEED_CARD);
        drawDock(canvas);
    }

    private int tint(int part) {
        int color = cardTints()[part];
        return part == TINT_CARD ? seeThrough(color, iState[I_CARD_CLEAR]) : color;
    }

    private int[] cardTints() {
        for (int i = 0; i < SOLID_SWATCHES.length; i++) {
            if (SOLID_SWATCHES[i] == iState[I_CARD_COLOR]) return CARD_TINTS[i];
        }
        return CARD_TINTS[2];
    }

    private static int seeThrough(int color, int percent) {
        return (color >>> 24) * (100 - percent) / 100 << 24 | (color & 0xFFFFFF);
    }

    boolean isWallpaperSkin() {
        return iState[I_PICTURE_SKIN] == 1;
    }

    // -------------------------------------------------------------------------
    // Picture skin: clock and weather over the picture, a row of flat cards, one bottom bar
    // -------------------------------------------------------------------------

    private void drawPictureHome(Canvas canvas) {
        drawPictureClock(canvas);
        drawWeatherChip(canvas);
        drawMediaCard(canvas);
        drawVolumeCard(canvas, R_VOLUME, true);

        // Speed and heading
        setRect(rTmp, R_SPEED_CARD);
        drawSmokedGlass(canvas, rTmp, cardRadius(), null, 0);
        drawCardLabel(canvas, "ความเร็ว");
        boolean hasFix = iState[I_GPS_FIX] == 1;
        float h = rTmp.height();
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setColor(hasFix ? 0xFFFFFFFF : 0x80FFFFFF);
        textPaint.setTextSize(Math.min(h * 0.32f, rTmp.width() * 0.42f));
        canvasDrawCenteredText(canvas, hasFix ? String.valueOf(Math.round(fState[F_SPEED])) : "--", rTmp.centerX(), rTmp.top + h * 0.43f);
        textPaint.setColor(TEXT_DIM);
        float maxW = rTmp.width() * 0.88f;
        drawAutoFitCenteredLine(canvas, "กม./ชม.", rTmp.centerX(), rTmp.top + h * 0.645f, maxW, h * 0.066f, h * 0.05f);
        if (hasFix) textPaint.setColor(0xFFFFFFFF);
        float deg = ((fState[F_BEARING] % 360f) + 360f) % 360f;
        String foot = hasFix ? COMPASS_DIRS[Math.round(deg / 45f) % 8] : "รอสัญญาณ GPS";
        drawAutoFitCenteredLine(canvas, foot, rTmp.centerX(), rTmp.top + h * 0.85f, maxW, h * 0.068f, h * 0.046f);

        // Shortcuts
        setRect(rTmp, R_SHORTCUTS);
        drawSmokedGlass(canvas, rTmp, cardRadius(), null, 0);
        drawCardLabel(canvas, "ทางลัด");
        boolean auto = bridge.isAndroidAutoConnected();
        drawShortcut(canvas, R_SHORTCUT_AUTO, bridge.androidAutoComponent(), "Android Auto", auto ? "ต่ออยู่" : "ยังไม่ได้ต่อ", auto);
        drawShortcut(canvas, R_SHORTCUT_MAP, strSnap[S_MAP_APP], "แผนที่", strSnap[S_MAP_NAME], false);
    }

    /** Small heading at the top left of the card in rTmp. */
    private void drawCardLabel(Canvas canvas, String label) {
        float h = rects[R_MEDIA_CARD + 3];
        float pad = h * 0.065f;
        textPaint.setTypeface(tfRegular);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xFFE2E6EB);
        drawAutoFitCenteredLine(canvas, label, rTmp.left + pad, rTmp.top + h * 0.115f, rTmp.width() - pad * 2f, h * 0.068f, h * 0.05f);
    }

    private void drawPictureClock(Canvas canvas) {
        setRect(rTmp, R_CLOCK);
        float h = rTmp.height();
        dateTmp.setTime(System.currentTimeMillis());
        textPaint.setTypeface(tfRegular);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xFFFFFFFF);
        textPaint.setTextSize(h * 0.62f);
        canvasDrawCenteredText(canvas, (iState[I_CLOCK_24H] == 1 ? fmtTime24 : fmtTime12).format(dateTmp), rTmp.left, rTmp.top + h * 0.34f);
        drawAutoFitCenteredLine(canvas, fmtDateLong.format(dateTmp), rTmp.left, rTmp.top + h * 0.82f, rTmp.width(), h * 0.20f, h * 0.14f);
    }

    /** Weather in one pill. Old data shows when it was fetched instead of the condition. */
    private void drawWeatherChip(Canvas canvas) {
        setRect(rTmp, R_INFO_CARD);
        float h = rTmp.height();
        float pad = h * 0.36f;
        float glyphR = h * 0.27f;
        float tempDx = pad + glyphR * 2.65f; // clear of the sun's rays, which reach past glyphR
        boolean hasWeather = iState[I_HAS_WEATHER] == 1;
        String temp = "", label = "";
        float tempW = 0f;
        textPaint.setTypeface(tfRegular);
        if (hasWeather) {
            temp = iState[I_TEMP] + (iState[I_CELSIUS] == 1 ? "°C" : "°F");
            boolean old = System.currentTimeMillis() - bridge.getWeatherUpdatedMs() > 3 * 3600_000L;
            label = old ? weatherAgeLabel() : weatherConditionLabel(iState[I_WEATHER], iState[I_WMO_CODE]);
            textPaint.setTextSize(h * 0.36f);
            tempW = textPaint.measureText(temp);
            // Long labels ("มีเมฆบางส่วน") grow the pill to the left instead of being cut off
            textPaint.setTextSize(h * 0.22f);
            float need = tempDx + tempW + h * 0.2f + textPaint.measureText(label) + pad;
            rTmp.left = Math.min(rTmp.left, rTmp.right - need);
        }
        fillPaint.setShader(null);
        fillPaint.setColor(tint(TINT_CARD));
        canvas.drawRoundRect(rTmp, h * 0.5f, h * 0.5f, fillPaint);
        if (!hasWeather) {
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(TEXT_DIM);
            drawAutoFitCenteredLine(canvas, "ยังไม่มีข้อมูลอากาศ", rTmp.centerX(), rTmp.centerY(), rTmp.width() - pad * 2f, h * 0.27f, h * 0.2f);
            return;
        }
        canvas.save();
        canvas.translate(rTmp.left + pad + glyphR * 0.7f, rTmp.centerY());
        canvas.scale(glyphR / WX_R, glyphR / WX_R);
        drawWeatherGlyph(canvas, 0f, 0f, WX_R, Math.max(0, Math.min(11, iState[I_WEATHER])), iState[I_IS_DAY] == 1, iState[I_WIND]);
        canvas.restore();
        float x = rTmp.left + tempDx;
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xFFFFFFFF);
        textPaint.setTextSize(h * 0.36f);
        canvasDrawCenteredText(canvas, temp, x, rTmp.centerY());
        x += tempW + h * 0.14f;
        textPaint.setTextAlign(Paint.Align.RIGHT);
        textPaint.setColor(TEXT_DIM);
        drawAutoFitCenteredLine(canvas, label, rTmp.right - pad, rTmp.centerY(), rTmp.right - pad - x, h * 0.24f, h * 0.17f);
    }

    /** The picture skin rounds every icon alike, since some fill their whole square with white. */
    private void drawAppIcon(Canvas canvas, Bitmap icon, RectF box) {
        if (!isWallpaperSkin()) {
            canvas.drawBitmap(icon, null, box, bmpPaint);
            return;
        }
        canvas.save();
        pathTmp.reset();
        pathTmp.addRoundRect(box, box.width() * 0.26f, box.width() * 0.26f, Path.Direction.CW);
        canvas.clipPath(pathTmp);
        canvas.drawBitmap(icon, null, box, bmpPaint);
        canvas.restore();
    }

    private void drawShortcut(Canvas canvas, int rectIdx, String iconPkg, String title, String sub, boolean active) {
        setRect(rTmp2, rectIdx);
        float h = rTmp2.height();
        float r = Math.min(h * 0.5f, 26f * sc);
        fillPaint.setShader(null);
        fillPaint.setColor(active ? ACCENT : tint(TINT_INNER));
        canvas.drawRoundRect(rTmp2, r, r, fillPaint);
        float size = Math.min(h * 0.50f, rTmp2.width() * 0.22f);
        float left = rTmp2.left + h * 0.17f;
        rTmp3.set(left, rTmp2.centerY() - size * 0.5f, left + size, rTmp2.centerY() + size * 0.5f);
        Bitmap icon = bridge.getAppIcon(iconPkg);
        if (icon != null && !icon.isRecycled()) drawAppIcon(canvas, icon, rTmp3);
        else drawNavArrow(canvas, rTmp3.centerX(), rTmp3.centerY(), size * 0.42f, 0xFF3DDC84);
        float x = rTmp3.right + h * 0.14f;
        float maxW = rTmp2.right - h * 0.12f - x;
        textPaint.setTypeface(tfRegular);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(active ? ON_ACCENT : 0xFFFFFFFF);
        drawAutoFitCenteredLine(canvas, title, x, rTmp2.top + h * 0.36f, maxW, h * 0.20f, h * 0.14f);
        textPaint.setColor(active ? ON_ACCENT : TEXT_DIM);
        drawAutoFitCenteredLine(canvas, sub, x, rTmp2.top + h * 0.67f, maxW, h * 0.165f, h * 0.12f);
    }

    /** @param tall number above the buttons (page 1), otherwise beside them (page 2) */
    private void drawVolumeCard(Canvas canvas, int rectIdx, boolean tall) {
        setRect(rTmp, rectIdx);
        drawSmokedGlass(canvas, rTmp, cardRadius(), null, 0);
        float h = rTmp.height();
        int level = bridge.getVolumeLevel();
        String value = level < 0 ? "--" : String.valueOf(level);
        textPaint.setTypeface(tfRegular);
        if (tall) {
            drawCardLabel(canvas, bridge.getLockedVolume() < 0 ? "เสียง" : "เสียง · ล็อก " + bridge.getLockedVolume());
            textPaint.setTextAlign(Paint.Align.CENTER);
            if (bridge.isMuted()) {
                drawMutedSpeaker(canvas, rTmp.centerX(), rTmp.top + h * 0.355f, h * 0.10f);
                textPaint.setColor(MUTED);
                drawAutoFitCenteredLine(canvas, "ปิดเสียงอยู่", rTmp.centerX(), rTmp.top + h * 0.555f, rTmp.width() * 0.86f, h * 0.085f, h * 0.06f);
            } else {
                textPaint.setColor(0xFFFFFFFF);
                textPaint.setTextSize(Math.min(h * 0.30f, rTmp.width() * 0.42f));
                canvasDrawCenteredText(canvas, value, rTmp.centerX(), rTmp.top + h * 0.43f);
            }
        } else {
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(bridge.isMuted() ? MUTED : 0xFFFFFFFF);
            drawAutoFitCenteredLine(canvas, bridge.isMuted() ? "ปิดเสียง" : "เสียง " + value, rTmp.left + rTmp.width() * 0.055f, rTmp.centerY(),
                    rTmp.width() * 0.33f, h * 0.29f, h * 0.18f);
        }
        drawVolumeButton(canvas, rectIdx + 4, 0xFF2F4568, 0xFFB9D6FF, false);
        drawVolumeButton(canvas, rectIdx + 8, 0xFF7A4A10, 0xFFFFD9A3, true);
    }

    /** Speaker with a cross; {@code s} is half its height. */
    private void drawMutedSpeaker(Canvas canvas, float cx, float cy, float s) {
        float x = cx - s * 0.45f;
        pathTmp.reset();
        pathTmp.moveTo(x - s * 0.95f, cy - s * 0.38f);
        pathTmp.lineTo(x - s * 0.40f, cy - s * 0.38f);
        pathTmp.lineTo(x + s * 0.30f, cy - s);
        pathTmp.lineTo(x + s * 0.30f, cy + s);
        pathTmp.lineTo(x - s * 0.40f, cy + s * 0.38f);
        pathTmp.lineTo(x - s * 0.95f, cy + s * 0.38f);
        pathTmp.close();
        fillPaint.setShader(null);
        fillPaint.setColor(MUTED);
        canvas.drawPath(pathTmp, fillPaint);
        strokePaint.setShader(null);
        strokePaint.setColor(MUTED);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeWidth(s * 0.20f);
        float l = x + s * 0.80f, r = x + s * 1.60f, d = s * 0.40f;
        canvas.drawLine(l, cy - d, r, cy + d, strokePaint);
        canvas.drawLine(l, cy + d, r, cy - d, strokePaint);
    }

    private void drawVolumeButton(Canvas canvas, int rectIdx, int bg, int fg, boolean plus) {
        setRect(rTmp2, rectIdx);
        float r = rTmp2.height() * 0.5f;
        fillPaint.setShader(null);
        fillPaint.setColor(bg);
        canvas.drawRoundRect(rTmp2, r, r, fillPaint);
        float s = rTmp2.height() * 0.17f;
        strokePaint.setShader(null);
        strokePaint.setColor(fg);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeWidth(Math.max(2.5f, s * 0.34f));
        canvas.drawLine(rTmp2.centerX() - s, rTmp2.centerY(), rTmp2.centerX() + s, rTmp2.centerY(), strokePaint);
        if (plus) canvas.drawLine(rTmp2.centerX(), rTmp2.centerY() - s, rTmp2.centerX(), rTmp2.centerY() + s, strokePaint);
    }

    /** Page dots on the far side, dock in the middle, system buttons next to the driver. */
    private void drawPictureBar(Canvas canvas) {
        setRect(rTmp, R_BOTTOM_BAR);
        fillPaint.setShader(null);
        fillPaint.setColor(tint(TINT_BAR));
        canvas.drawRect(rTmp, fillPaint);
        if (iState[I_EDITING] == 1) {
            setRect(rTmp, R_DONE_EDIT);
            drawGlassButton(canvas, rTmp, "เสร็จแล้ว");
        } else {
            for (int i = 0; i < PAGE_COUNT; i++) {
                setRect(rTmp, R_PAGE_DOTS + i * 4);
                boolean active = i == iState[I_PAGE];
                fillPaint.setColor(active ? 0xFFFFFFFF : 0x66FFFFFF);
                canvas.drawCircle(rTmp.centerX(), rTmp.centerY(), rTmp.height() * (active ? 0.100f : 0.078f), fillPaint);
            }
        }
        drawDock(canvas);
        drawRail(canvas);
    }

    private float cardRadius() {
        return (isWallpaperSkin() ? 22f : 16f) * sc;
    }

    /** One line when the title fits at a readable size, otherwise two smaller lines. */
    private void drawMediaTitle(Canvas canvas, String title, float x, float centerY, float maxW, float cardH) {
        float oneLineMin = cardH * 0.074f;
        textPaint.setTextSize(oneLineMin);
        if (title.isEmpty() || textPaint.measureText(title) <= maxW * 0.97f) {
            drawAutoFitCenteredLine(canvas, title, x, centerY, maxW, cardH * 0.088f, oneLineMin);
            return;
        }
        int width = Math.max(1, Math.round(maxW));
        float size = cardH * 0.064f * Fonts.SCALE;
        if (titleLayout == null || !title.equals(titleLayoutText)
                || titleLayout.getWidth() != width || titlePaint.getTextSize() != size) {
            titlePaint.setTypeface(tfRegular);
            titlePaint.setColor(0xFFFFFFFF);
            titlePaint.setTextSize(size);
            titleLayoutText = title;
            titleLayout = StaticLayout.Builder.obtain(title, 0, title.length(), titlePaint, width)
                    .setMaxLines(2)
                    .setEllipsize(TextUtils.TruncateAt.END)
                    .setIncludePad(false)
                    .build();
        }
        canvas.save();
        canvas.translate(x, centerY - titleLayout.getHeight() * 0.5f);
        titleLayout.draw(canvas);
        canvas.restore();
    }

    /** Player name row on top, artwork beside title/time/bar, controls across the bottom. */
    private void drawMediaCard(Canvas canvas) {
        setRect(rTmp, R_MEDIA_CARD);
        float cardH = rTmp.height();
        boolean playing = iState[I_PLAYING] == 1;
        drawSmokedGlass(canvas, rTmp, cardRadius(), mediaGlassGrad, 0x34FFFFFF);
        drawMediaHeader(canvas, cardH, playing);

        setRect(rTmp2, R_ALBUM_ART);
        boolean pictureSkin = isWallpaperSkin();
        if (pictureSkin) {
            canvas.save();
            pathTmp.reset();
            pathTmp.addRoundRect(rTmp2, 12f * sc, 12f * sc, Path.Direction.CW);
            canvas.clipPath(pathTmp);
        }
        if (albumArtBitmap != null && !albumArtBitmap.isRecycled()) {
            canvas.drawBitmap(albumArtBitmap, null, rTmp2, bmpPaint);
        } else {
            drawMinimalAlbumPlaceholder(canvas, rTmp2);
        }
        if (pictureSkin) {
            canvas.restore();
        } else {
            strokePaint.setShader(null);
            strokePaint.setColor(0x2CFFFFFF);
            strokePaint.setStrokeWidth(Math.max(1f, 1.1f * sc));
            canvas.drawRect(rTmp2, strokePaint);
        }

        float bodyTop = rTmp.top + cardH * 0.225f;
        float tx = rects[R_MEDIA_PROGRESS];
        float maxW = rects[R_MEDIA_PROGRESS + 2];
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setTypeface(tfRegular);
        textPaint.setColor(0xFFFFFFFF);
        drawMediaTitle(canvas, strSnap[S_TITLE], tx, bodyTop + cardH * 0.080f, maxW, cardH);
        textPaint.setColor(0xD0D2DCE6);
        drawAutoFitCenteredLine(canvas, strSnap[S_ARTIST], tx, bodyTop + cardH * 0.212f, maxW, cardH * 0.062f, cardH * 0.056f);

        // Time and bar are hidden when the track has no known length
        int durSec = Math.max(0, iState[I_MEDIA_LENGTH]);
        if (durSec > 0) {
            boolean isSeeking = iState[I_SEEKING] == 1;
            formatTimeSeconds(iState[I_MEDIA_POS]);
            String time = timeSb.toString();
            formatTimeSeconds(durSec);
            time = time + " / " + timeSb;
            textPaint.setColor(isSeeking ? 0xFF52C6F0 : 0xDCDCE6F0);
            drawAutoFitCenteredLine(canvas, time, tx, bodyTop + cardH * 0.308f, maxW, cardH * 0.056f, cardH * 0.050f);

            setRect(rTmp2, R_MEDIA_PROGRESS);
            float barCy = rTmp2.centerY();
            float halfH = Math.max(1.5f, rTmp2.height() * 0.5f);
            float tipX = rTmp2.left + rTmp2.width() * Math.max(0f, Math.min(1f, fState[F_MEDIA_PROGRESS]));
            fillPaint.setShader(null);
            fillPaint.setColor(0x58FFFFFF);
            canvas.drawRoundRect(rTmp2.left, barCy - halfH, rTmp2.right, barCy + halfH, halfH, halfH, fillPaint);
            fillPaint.setColor(0xFFFFFFFF);
            canvas.drawRoundRect(rTmp2.left, barCy - halfH, tipX, barCy + halfH, halfH, halfH, fillPaint);
            canvas.drawCircle(tipX, barCy, cardH * (isSeeking ? 0.026f : 0.018f), fillPaint);
        }

        setRect(rTmp2, R_MEDIA_PREV);
        if (pictureSkin) {
            float pill = rTmp2.height() * 0.5f;
            fillPaint.setShader(null);
            fillPaint.setColor(tint(TINT_INNER));
            canvas.drawRoundRect(rTmp2, pill, pill, fillPaint);
            setRect(rTmp3, R_MEDIA_NEXT);
            canvas.drawRoundRect(rTmp3, pill, pill, fillPaint);
        }
        float skipW = Math.min(rTmp2.width(), rTmp2.height()) * 0.20f;
        float skipH = skipW * 0.90f;
        drawPrevIcon(canvas, rTmp2.centerX(), rTmp2.centerY(), skipW, skipH);
        setRect(rTmp2, R_MEDIA_NEXT);
        drawNextIcon(canvas, rTmp2.centerX(), rTmp2.centerY(), skipW, skipH);

        setRect(rTmp2, R_MEDIA_PLAY);
        float corner = pictureSkin ? rTmp2.height() * 0.5f : rTmp2.width() * 0.26f;
        fillPaint.setShader(null);
        fillPaint.setColor(0xFFD3ECF9);
        canvas.drawRoundRect(rTmp2, corner, corner, fillPaint);
        drawPlayPauseIcon(canvas, rTmp2.centerX(), rTmp2.centerY(), Math.min(rTmp2.width(), rTmp2.height()) * 0.20f, playing, 0xFF0B3A55);
    }

    private void drawMediaHeader(Canvas canvas, float cardH, boolean playing) {
        String pkg = strSnap[S_MEDIA_APP] == null ? "" : strSnap[S_MEDIA_APP];
        setRect(rTmp2, R_MEDIA_OPEN);
        float cy = rTmp2.centerY();
        float openLeft = rTmp2.left;
        float r = rTmp2.height() * 0.5f;
        boolean auto = bridge.isAndroidAutoConnected();
        if (auto) {
            fillPaint.setShader(null);
            fillPaint.setColor(0xFFD3ECF9);
            canvas.drawRoundRect(rTmp2, r, r, fillPaint);
        } else {
            strokePaint.setShader(null);
            strokePaint.setColor(0x90FFFFFF);
            strokePaint.setStrokeWidth(Math.max(1.2f, 1.3f * sc));
            canvas.drawRoundRect(rTmp2, r, r, strokePaint);
        }
        textPaint.setTypeface(tfRegular);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setColor(auto ? 0xFF0B3A55 : 0xFFFFFFFF);
        drawAutoFitCenteredLine(canvas, auto ? "Android Auto" : "เปิดแอป", rTmp2.centerX(), cy, rTmp2.width() - r, cardH * 0.060f, cardH * 0.046f);

        float x = rects[R_ALBUM_ART];
        Bitmap icon = pkg.isEmpty() ? null : bridge.getAppIcon(pkg);
        if (icon != null && !icon.isRecycled()) {
            float size = cardH * 0.115f;
            rTmp2.set(x, cy - size * 0.5f, x + size, cy + size * 0.5f);
            canvas.drawBitmap(icon, null, rTmp2, bmpPaint);
            x += size + cardH * 0.035f;
        }
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xFFF0F4F8);
        String label = playing ? "กำลังเล่น" : pkg.isEmpty() ? "เพลง" : "หยุดอยู่";
        drawAutoFitCenteredLine(canvas, label, x, cy, openLeft - x - cardH * 0.03f, cardH * 0.072f, cardH * 0.054f);
    }

    private void drawMusicNoteGlyph(Canvas c, float cx, float cy, float r, int color) {
        fillPaint.setShader(null);
        fillPaint.setColor(color);
        // Tilted filled oval notehead
        c.save();
        c.translate(cx - r * 0.22f, cy + r * 0.62f);
        c.rotate(-22f);
        c.drawOval(-r * 0.42f, -r * 0.30f, r * 0.42f, r * 0.30f, fillPaint);
        c.restore();
        // Crisp thick vertical stem + bold sweeping tapered flag
        float stemX = cx + r * 0.06f;
        float stemW = Math.max(2.2f, r * 0.18f);
        c.drawRect(stemX, cy - r * 0.92f, stemX + stemW, cy + r * 0.54f, fillPaint);
        pathTmp.reset();
        pathTmp.moveTo(stemX + stemW * 0.5f, cy - r * 0.92f);
        pathTmp.cubicTo(stemX + r * 0.30f, cy - r * 0.62f, stemX + r * 0.88f, cy - r * 0.34f, stemX + r * 0.56f, cy + r * 0.14f);
        pathTmp.cubicTo(stemX + r * 0.64f, cy - r * 0.22f, stemX + r * 0.32f, cy - r * 0.42f, stemX + stemW * 0.5f, cy - r * 0.54f);
        pathTmp.close();
        c.drawPath(pathTmp, fillPaint);
    }

    private void drawMinimalAlbumPlaceholder(Canvas c, RectF box) {
        fillPaint.setShader(null);
        fillPaint.setColor(0x4C12161E);
        c.drawRect(box, fillPaint);

        float cx = box.centerX(), cy = box.centerY(), rad = box.width() * 0.32f;
        strokePaint.setColor(0x24FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.2f, box.width() * 0.008f));
        c.drawCircle(cx, cy, rad, strokePaint);
        c.drawCircle(cx, cy, rad * 0.66f, strokePaint);
        drawMusicNoteGlyph(c, cx, cy, box.width() * 0.15f, 0x55FFFFFF);
    }

    private void drawPrevIcon(Canvas c, float cx, float cy, float hw, float hh) {
        fillPaint.setShader(null);
        fillPaint.setColor(0xF8FFFFFF);
        float barW = hw * 0.28f;
        c.drawRoundRect(cx - hw, cy - hh, cx - hw + barW, cy + hh, barW * 0.20f, barW * 0.20f, fillPaint);
        pathTmp.reset();
        pathTmp.moveTo(cx - hw + barW * 1.15f, cy);
        pathTmp.lineTo(cx + hw, cy - hh);
        pathTmp.lineTo(cx + hw, cy + hh);
        pathTmp.close();
        c.drawPath(pathTmp, fillPaint);
    }

    private void drawNextIcon(Canvas c, float cx, float cy, float hw, float hh) {
        fillPaint.setShader(null);
        fillPaint.setColor(0xF8FFFFFF);
        float barW = hw * 0.28f;
        c.drawRoundRect(cx + hw - barW, cy - hh, cx + hw, cy + hh, barW * 0.20f, barW * 0.20f, fillPaint);
        pathTmp.reset();
        pathTmp.moveTo(cx + hw - barW * 1.15f, cy);
        pathTmp.lineTo(cx - hw, cy - hh);
        pathTmp.lineTo(cx - hw, cy + hh);
        pathTmp.close();
        c.drawPath(pathTmp, fillPaint);
    }

    private void drawPlayPauseIcon(Canvas c, float cx, float cy, float s, boolean isPlaying, int color) {
        fillPaint.setShader(null);
        fillPaint.setColor(color);
        if (isPlaying) {
            float bw = s * 0.31f;
            float gap = s * 0.26f;
            float cr = bw * 0.28f;
            c.drawRoundRect(cx - gap - bw, cy - s, cx - gap, cy + s, cr, cr, fillPaint);
            c.drawRoundRect(cx + gap, cy - s, cx + gap + bw, cy + s, cr, cr, fillPaint);
        } else {
            pathTmp.reset();
            pathTmp.moveTo(cx - s * 0.50f, cy - s);
            pathTmp.lineTo(cx + s * 0.94f, cy);
            pathTmp.lineTo(cx - s * 0.50f, cy + s);
            pathTmp.close();
            c.drawPath(pathTmp, fillPaint);
        }
    }

    private static String weatherConditionLabel(int cond, int wmo) {
        switch (cond) {
            case 0: case 1: return "แจ่มใส";
            case 2: return "มีเมฆบางส่วน";
            case 3: return "เมฆมาก";
            case 4: return "หมอก";
            case 5: return "ฝนปรอย";
            case 6: return (wmo == 65 || wmo == 67 || wmo == 82) ? "ฝนตกหนัก" : "ฝนตก";
            case 7: return "ฝนฟ้าคะนอง";
            case 8: return "หิมะ";
            case 9: return "อากาศร้อน";
            case 10: return "อากาศเย็น";
            case 11: return "ลมแรง";
            default: return "";
        }
    }

    /** Clock and date on top, weather with its age below. Shown on both pages. */
    private void drawInfoCard(Canvas canvas, int rectIdx) {
        setRect(rTmp, rectIdx);
        drawSmokedGlass(canvas, rTmp, cardRadius(), pageGlassGrad, 0x32FFFFFF);
        float h = rTmp.height();
        float pad = rTmp.width() * 0.065f;
        float left = rTmp.left + pad;
        float right = rTmp.right - pad;
        float sepY = rTmp.top + h * 0.47f;

        // Clock, with weekday and date beside it
        dateTmp.setTime(System.currentTimeMillis());
        String time = (iState[I_CLOCK_24H] == 1 ? fmtTime24 : fmtTime12).format(dateTmp);
        float clockCy = (rTmp.top + sepY) * 0.5f;
        float timeSz = Math.min(h * 0.35f, rTmp.width() * 0.245f);
        textPaint.setTypeface(tfRegular);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xFFFFFFFF);
        textPaint.setTextSize(timeSz);
        canvasDrawCenteredText(canvas, time, left, clockCy);
        float dateMaxW = right - left - textPaint.measureText(time) - pad * 0.6f;
        textPaint.setTextAlign(Paint.Align.RIGHT);
        textPaint.setColor(0xDCE4ECF4);
        float dateSz = timeSz * 0.36f;
        drawAutoFitCenteredLine(canvas, fmtDay.format(dateTmp), right, clockCy - dateSz * 0.72f, dateMaxW, dateSz, dateSz * 0.6f);
        drawAutoFitCenteredLine(canvas, fmtDate.format(dateTmp), right, clockCy + dateSz * 0.72f, dateMaxW, dateSz, dateSz * 0.6f);

        strokePaint.setShader(null);
        strokePaint.setColor(0x24FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1f, 1.0f * sc));
        canvas.drawLine(left, sepY, right, sepY, strokePaint);

        float wh = rTmp.bottom - sepY;
        textPaint.setTextAlign(Paint.Align.LEFT);
        if (iState[I_HAS_WEATHER] != 1) {
            // Never show a made-up temperature
            textPaint.setColor(0xB8D2DCE6);
            drawAutoFitCenteredLine(canvas, "ยังไม่มีข้อมูลอากาศ", left, sepY + wh * 0.38f, right - left, wh * 0.19f, wh * 0.12f);
            textPaint.setColor(0x90C4CED8);
            drawAutoFitCenteredLine(canvas, "แตะเพื่อลองใหม่", left, sepY + wh * 0.66f, right - left, wh * 0.15f, wh * 0.10f);
            return;
        }

        float glyphR = Math.min(wh * 0.27f, rTmp.width() * 0.10f);
        float rowCy = sepY + wh * 0.37f;
        canvas.save();
        canvas.translate(left + glyphR * 1.05f, rowCy);
        canvas.scale(glyphR / WX_R, glyphR / WX_R);
        drawWeatherGlyph(canvas, 0f, 0f, WX_R, Math.max(0, Math.min(11, iState[I_WEATHER])), iState[I_IS_DAY] == 1, iState[I_WIND]);
        canvas.restore();

        timeSb.setLength(0);
        timeSb.append(iState[I_TEMP]).append(iState[I_CELSIUS] == 1 ? "°C" : "°F");
        String temp = timeSb.toString();
        float tempX = left + glyphR * 2.8f;
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xFFFFFFFF);
        textPaint.setTextSize(Math.min(wh * 0.33f, rTmp.width() * 0.12f));
        canvasDrawCenteredText(canvas, temp, tempX, rowCy);
        float condX = tempX + textPaint.measureText(temp) + pad * 0.6f;
        textPaint.setTextAlign(Paint.Align.RIGHT);
        textPaint.setColor(0xE0C4DDF0);
        drawAutoFitCenteredLine(canvas, weatherConditionLabel(iState[I_WEATHER], iState[I_WMO_CODE]), right, rowCy, right - condX, wh * 0.19f, wh * 0.12f);

        // Place on the left, age of the data on the right
        float footCy = sepY + wh * 0.80f;
        float footSz = wh * 0.155f;
        String age = weatherAgeLabel();
        textPaint.setColor(0xB8C4CED8);
        textPaint.setTextSize(footSz);
        float ageW = Math.min((right - left) * 0.6f, textPaint.measureText(age));
        drawAutoFitCenteredLine(canvas, age, right, footCy, ageW + 1f, footSz, footSz * 0.7f);
        textPaint.setTextAlign(Paint.Align.LEFT);
        drawAutoFitCenteredLine(canvas, strSnap[S_PLACE], left, footCy, right - left - ageW - pad * 0.6f, footSz, footSz * 0.75f);
    }

    /** When the weather was fetched: "18:10", "เมื่อวาน 18:10" or "25 ธ.ค. 18:10". */
    private String weatherAgeLabel() {
        long at = bridge.getWeatherUpdatedMs();
        if (at <= 0) return "";
        java.util.Calendar day = java.util.Calendar.getInstance();
        int today = day.get(java.util.Calendar.YEAR) * 1000 + day.get(java.util.Calendar.DAY_OF_YEAR);
        day.add(java.util.Calendar.DAY_OF_YEAR, -1);
        int yesterday = day.get(java.util.Calendar.YEAR) * 1000 + day.get(java.util.Calendar.DAY_OF_YEAR);
        day.setTimeInMillis(at);
        int fetched = day.get(java.util.Calendar.YEAR) * 1000 + day.get(java.util.Calendar.DAY_OF_YEAR);
        dateTmp.setTime(at);
        String time = (iState[I_CLOCK_24H] == 1 ? fmtTime24 : fmtTime12).format(dateTmp);
        if (fetched == today) return time;
        return (fetched == yesterday ? "เมื่อวาน" : fmtDate.format(dateTmp)) + " " + time;
    }

    private void drawSpeedCard(Canvas canvas, int rectIdx) {
        setRect(rTmp, rectIdx);
        drawSmokedGlass(canvas, rTmp, cardRadius(), pageGlassGrad, 0x32FFFFFF);
        boolean hasFix = iState[I_GPS_FIX] == 1;
        float h = rTmp.height();
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(tfRegular);
        textPaint.setColor(hasFix ? 0xFFFFFFFF : 0x80FFFFFF);
        textPaint.setTextSize(Math.min(h * 0.56f, rTmp.width() * 0.36f));
        canvasDrawCenteredText(canvas, hasFix ? String.valueOf(Math.round(fState[F_SPEED])) : "--", rTmp.centerX(), rTmp.top + h * 0.42f);
        textPaint.setColor(0xB8D2DCE6);
        drawAutoFitCenteredLine(canvas, hasFix ? "กม./ชม." : "รอสัญญาณ GPS", rTmp.centerX(), rTmp.top + h * 0.82f,
                rTmp.width() * 0.88f, h * 0.145f, h * 0.09f);
    }

    private void drawAutoFitCenteredLine(Canvas c, String text, float x, float centerY, float maxW, float maxSz, float minSz) {
        if (text == null || text.isEmpty()) return;
        textPaint.setTextSize(maxSz);
        float w = textPaint.measureText(text);
        if (w > maxW && w > 1f) {
            float fitted = Math.max(minSz, maxSz * (maxW / w) * 0.98f); // text width does not scale exactly
            textPaint.setTextSize(fitted);
        }
        textPaint.getFontMetrics(fmTmp);
        float baseY = centerY - (fmTmp.ascent + fmTmp.descent) * 0.5f;
        if (textPaint.measureText(text) <= maxW) {
            c.drawText(text, x, baseY, textPaint);
        } else {
            CharSequence ell = TextUtils.ellipsize(text, textPaint, maxW, TextUtils.TruncateAt.END);
            c.drawText(ell, 0, ell.length(), x, baseY, textPaint);
        }
    }

    private void drawPuffyCloud3D(Canvas c, float cx, float cy, float r, Shader fillShader, int fallbackColor, int rimHighlight) {
        // Classic 2010-2018 plump cumulus cloud with soft drop shadow, vertical 3D gradient & sunlit upper puff rim
        float shY = Math.max(1.8f, r * 0.075f);
        pathTmp.reset();
        pathTmp.moveTo(cx - r * 0.74f, cy + r * 0.44f);
        pathTmp.cubicTo(cx - r * 1.16f, cy + r * 0.44f, cx - r * 1.18f, cy - r * 0.18f, cx - r * 0.62f, cy - r * 0.20f);
        pathTmp.cubicTo(cx - r * 0.50f, cy - r * 0.92f, cx + r * 0.34f, cy - r * 0.94f, cx + r * 0.48f, cy - r * 0.22f);
        pathTmp.cubicTo(cx + r * 0.98f, cy - r * 0.24f, cx + r * 1.16f, cy + r * 0.44f, cx + r * 0.68f, cy + r * 0.44f);
        pathTmp.close();

        // Soft 2010-2018 depth shadow underneath
        c.save();
        c.translate(0f, shY);
        fillPaint.setShader(null);
        fillPaint.setColor(0x44000000);
        c.drawPath(pathTmp, fillPaint);
        c.restore();

        // Main 3D glossy cloud volume
        if (fillShader != null) {
            fillPaint.setShader(fillShader);
            fillPaint.setColor(0xFFFFFFFF);
        } else {
            fillPaint.setShader(null);
            fillPaint.setColor(fallbackColor);
        }
        c.drawPath(pathTmp, fillPaint);
        fillPaint.setShader(null);

        // Crisp subtle sunlit upper rim sheen (classic HTC Sense / Sony / Pioneer tactile highlight)
        if ((rimHighlight >>> 24) != 0) {
            strokePaint.setShader(null);
            strokePaint.setColor(rimHighlight);
            strokePaint.setStrokeWidth(Math.max(1.0f, r * 0.048f));
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            pathTmp.reset();
            pathTmp.moveTo(cx - r * 0.56f, cy - r * 0.22f);
            pathTmp.cubicTo(cx - r * 0.42f, cy - r * 0.80f, cx + r * 0.26f, cy - r * 0.82f, cx + r * 0.40f, cy - r * 0.24f);
            c.drawPath(pathTmp, strokePaint);
        }
    }

    private void drawGlossyTeardrop(Canvas c, float cx, float topY, float len, float slant, int bodyColor, int highlightAlpha) {
        // Classic 2010-2018 pointed glossy water droplet with specular pinpoint
        float tipX = cx;
        float tipY = topY;
        float botX = cx - len * slant;
        float botY = topY + len;
        float w = len * 0.28f;
        float midX = (tipX + botX) * 0.5f;
        float midY = topY + len * 0.62f;

        pathTmp.reset();
        pathTmp.moveTo(tipX, tipY);
        pathTmp.cubicTo(midX + w * 1.15f, midY, botX + w * 1.05f, botY, botX, botY);
        pathTmp.cubicTo(botX - w * 1.05f, botY, midX - w * 1.15f, midY, tipX, tipY);
        pathTmp.close();

        fillPaint.setShader(null);
        fillPaint.setColor(bodyColor);
        c.drawPath(pathTmp, fillPaint);

        // Tiny bright glossy water reflection dot
        if (highlightAlpha > 0) {
            fillPaint.setColor((highlightAlpha << 24) | 0xFFFFFF);
            c.drawCircle(botX - w * 0.24f, botY - len * 0.26f, Math.max(1.0f, w * 0.30f), fillPaint);
        }
    }

    private void drawMiniThermometer(Canvas c, float cx, float cy, float h) {
        // Classic 2010-2018 glass & red-mercury heat indicator bulb
        float tubeW = h * 0.22f;
        float bulbR = h * 0.26f;
        float topY = cy - h * 0.48f;
        float bulbY = cy + h * 0.30f;

        // Soft drop shadow
        fillPaint.setShader(null);
        fillPaint.setColor(0x55000000);
        c.drawRoundRect(cx - tubeW * 0.62f + 1.2f, topY + 1.5f, cx + tubeW * 0.62f + 1.2f, bulbY + 1.5f, tubeW * 0.5f, tubeW * 0.5f, fillPaint);
        c.drawCircle(cx + 1.2f, bulbY + 1.5f, bulbR * 1.08f, fillPaint);

        // Glossy metallic glass casing
        fillPaint.setColor(0xF2E6EEF6);
        c.drawRoundRect(cx - tubeW * 0.62f, topY, cx + tubeW * 0.62f, bulbY, tubeW * 0.5f, tubeW * 0.5f, fillPaint);
        c.drawCircle(cx, bulbY, bulbR * 1.08f, fillPaint);

        // Red-orange mercury column & bulb
        fillPaint.setColor(0xFFFF3B2F);
        c.drawRoundRect(cx - tubeW * 0.32f, topY + h * 0.16f, cx + tubeW * 0.32f, bulbY, tubeW * 0.3f, tubeW * 0.3f, fillPaint);
        c.drawCircle(cx, bulbY, bulbR * 0.76f, fillPaint);

        // Crisp 2010-2018 specular white shine dot on bulb
        fillPaint.setColor(0xD8FFFFFF);
        c.drawCircle(cx - bulbR * 0.26f, bulbY - bulbR * 0.26f, Math.max(1.1f, bulbR * 0.24f), fillPaint);
    }

    private void drawCrescentMoon(Canvas c, float cx, float cy, float r, Shader shader, int fallbackColor) {
        pathTmp.reset();
        pathTmp.moveTo(cx + r * 0.28f, cy - r * 0.86f);
        pathTmp.cubicTo(cx - r * 0.78f, cy - r * 0.78f, cx - r * 0.94f, cy + r * 0.44f, cx + r * 0.08f, cy + r * 0.84f);
        pathTmp.cubicTo(cx + r * 0.46f, cy + r * 0.96f, cx + r * 0.78f, cy + r * 0.66f, cx + r * 0.86f, cy + r * 0.34f);
        pathTmp.cubicTo(cx + r * 0.36f, cy + r * 0.54f, cx - r * 0.20f, cy + r * 0.12f, cx - r * 0.08f, cy - r * 0.40f);
        pathTmp.cubicTo(cx - r * 0.02f, cy - r * 0.62f, cx + r * 0.12f, cy - r * 0.78f, cx + r * 0.28f, cy - r * 0.86f);
        pathTmp.close();

        // Soft drop shadow
        c.save();
        c.translate(1.2f, Math.max(1.6f, r * 0.07f));
        fillPaint.setShader(null);
        fillPaint.setColor(0x40000000);
        c.drawPath(pathTmp, fillPaint);
        c.restore();

        if (shader != null) {
            fillPaint.setShader(shader);
            fillPaint.setColor(0xFFFFFFFF);
        } else {
            fillPaint.setShader(null);
            fillPaint.setColor(fallbackColor);
        }
        c.drawPath(pathTmp, fillPaint);
        fillPaint.setShader(null);
    }

    private void drawSnowflake(Canvas c, float cx, float cy, float r, float rotRad, int color, float sw) {
        strokePaint.setShader(null);
        strokePaint.setColor(color);
        strokePaint.setStrokeWidth(sw);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < 3; i++) {
            double ang = rotRad + i * Math.PI / 3.0;
            float dx = (float) Math.cos(ang) * r;
            float dy = (float) Math.sin(ang) * r;
            c.drawLine(cx - dx, cy - dy, cx + dx, cy + dy, strokePaint);
        }
    }

    private void drawMiniStar(Canvas c, float cx, float cy, float r, int color) {
        fillPaint.setShader(null);
        fillPaint.setColor(color);
        float ir = r * 0.26f;
        pathTmp.reset();
        pathTmp.moveTo(cx, cy - r);
        pathTmp.lineTo(cx + ir, cy - ir);
        pathTmp.lineTo(cx + r, cy);
        pathTmp.lineTo(cx + ir, cy + ir);
        pathTmp.lineTo(cx, cy + r);
        pathTmp.lineTo(cx - ir, cy + ir);
        pathTmp.lineTo(cx - r, cy);
        pathTmp.lineTo(cx - ir, cy - ir);
        pathTmp.close();
        c.drawPath(pathTmp, fillPaint);
    }

    private void drawWindRibbon(Canvas c, float x0, float y0, float len, float amp, float curlR, int color, float sw) {
        strokePaint.setShader(null);
        strokePaint.setColor(color);
        strokePaint.setStrokeWidth(sw);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        pathTmp.reset();
        pathTmp.moveTo(x0, y0);
        pathTmp.cubicTo(x0 + len * 0.35f, y0 - amp, x0 + len * 0.65f, y0 + amp, x0 + len, y0);
        c.drawPath(pathTmp, strokePaint);

        if (Math.abs(curlR) > 1.2f) {
            float absR = Math.abs(curlR);
            float cy = (curlR > 0f) ? (y0 - absR) : (y0 + absR);
            rTmp3.set(x0 + len - absR, cy - absR, x0 + len + absR, cy + absR);
            c.drawArc(rTmp3, curlR > 0f ? 90f : 270f, curlR > 0f ? -240f : 240f, false, strokePaint);
        }
    }

    private void drawSolidLightningBolt(Canvas c, float cx, float topY, float h, Shader shader, int fallbackColor) {
        float w = h * 0.58f;
        pathTmp.reset();
        pathTmp.moveTo(cx + w * 0.14f, topY);
        pathTmp.lineTo(cx - w * 0.36f, topY + h * 0.54f);
        pathTmp.lineTo(cx + w * 0.02f, topY + h * 0.54f);
        pathTmp.lineTo(cx - w * 0.18f, topY + h);
        pathTmp.lineTo(cx + w * 0.44f, topY + h * 0.40f);
        pathTmp.lineTo(cx + w * 0.04f, topY + h * 0.40f);
        pathTmp.close();

        // 2010-2018 dimensional drop shadow
        c.save();
        c.translate(1.2f, 1.8f);
        fillPaint.setShader(null);
        fillPaint.setColor(0x58000000);
        c.drawPath(pathTmp, fillPaint);
        c.restore();

        if (shader != null) {
            fillPaint.setShader(shader);
            fillPaint.setColor(0xFFFFFFFF);
        } else {
            fillPaint.setShader(null);
            fillPaint.setColor(fallbackColor);
        }
        c.drawPath(pathTmp, fillPaint);
        fillPaint.setShader(null);
    }

    private void drawWeatherGlyph(Canvas c, float cx, float cy, float r, int cond, boolean isDay, int windKmh) {
        fillPaint.setShader(null);
        strokePaint.setShader(null);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);

        switch (cond) {
            case 0: { // Clear Day: static 2010-2018 3D glossy golden sun orb + 8 symmetrical rays
                strokePaint.setStrokeWidth(Math.max(2.0f, r * 0.145f));
                for (int k = 0; k < 8; k++) {
                    double ang = k * Math.PI / 4.0;
                    float x1 = cx + (float) Math.cos(ang) * r * 0.78f;
                    float y1 = cy + (float) Math.sin(ang) * r * 0.78f;
                    float x2 = cx + (float) Math.cos(ang) * r * 1.06f;
                    float y2 = cy + (float) Math.sin(ang) * r * 1.06f;
                    strokePaint.setColor(0x40000000);
                    c.drawLine(x1, y1 + 1.4f, x2, y2 + 1.4f, strokePaint);
                    strokePaint.setColor(0xFFFFBD00);
                    c.drawLine(x1, y1, x2, y2, strokePaint);
                }
                fillPaint.setColor(0x44000000);
                c.drawCircle(cx, cy + Math.max(1.5f, r * 0.06f), r * 0.60f, fillPaint);
                if (sunGlossGrad != null) {
                    fillPaint.setShader(sunGlossGrad);
                    fillPaint.setColor(0xFFFFFFFF);
                } else {
                    fillPaint.setColor(0xFFFFCC00);
                }
                c.drawCircle(cx, cy, r * 0.60f, fillPaint);
                fillPaint.setShader(null);
                fillPaint.setColor(0x70FFFFFF);
                rTmp3.set(cx - r * 0.38f, cy - r * 0.44f, cx + r * 0.14f, cy - r * 0.06f);
                c.drawOval(rTmp3, fillPaint);
                break;
            }
            case 1: { // Clear Night: static 2010-2018 satin-silver crescent moon + 2 crisp stars
                drawCrescentMoon(c, cx - r * 0.06f, cy, r * 0.80f, moonGlossGrad, 0xFFE2ECF8);
                drawMiniStar(c, cx + r * 0.62f, cy - r * 0.48f, r * 0.22f, 0xECFFF2B8);
                drawMiniStar(c, cx + r * 0.36f, cy - r * 0.80f, r * 0.14f, 0xD4DCEAFF);
                break;
            }
            case 2: { // Partly Cloudy: static 3D glossy sun (day) or satin crescent (night) behind puffy 3D cloud
                if (isDay) {
                    float sx = cx - r * 0.26f, sy = cy - r * 0.26f;
                    strokePaint.setColor(0xFFFFBD00);
                    strokePaint.setStrokeWidth(Math.max(1.5f, r * 0.105f));
                    for (int k = 0; k < 8; k++) {
                        double ang = k * Math.PI / 4.0;
                        c.drawLine(
                                sx + (float) Math.cos(ang) * r * 0.56f,
                                sy + (float) Math.sin(ang) * r * 0.56f,
                                sx + (float) Math.cos(ang) * r * 0.74f,
                                sy + (float) Math.sin(ang) * r * 0.74f,
                                strokePaint);
                    }
                    if (partlySunGlossGrad != null) {
                        fillPaint.setShader(partlySunGlossGrad);
                        fillPaint.setColor(0xFFFFFFFF);
                    } else {
                        fillPaint.setColor(0xFFFFCC00);
                    }
                    c.drawCircle(sx, sy, r * 0.44f, fillPaint);
                    fillPaint.setShader(null);
                } else {
                    drawCrescentMoon(c, cx - r * 0.24f, cy - r * 0.24f, r * 0.54f, moonGlossGrad, 0xFFDCE7F5);
                }
                drawPuffyCloud3D(c, cx + r * 0.10f, cy + r * 0.20f, r * 0.78f, cloudLightGrad, 0xF2EEF3F8, 0x90FFFFFF);
                break;
            }
            case 3: { // Overcast: static dual-layer 2010-2018 3D puffy shaded clouds
                drawPuffyCloud3D(c, cx - r * 0.18f, cy - r * 0.16f, r * 0.66f, cloudRainGrad, 0xFF8A9FB5, 0x44FFFFFF);
                drawPuffyCloud3D(c, cx + r * 0.14f, cy + r * 0.16f, r * 0.80f, cloudLightGrad, 0xFFE6EEF6, 0x8CFFFFFF);
                break;
            }
            case 4: { // Fog / Haze: static 3D puffy cloud over 3 shaded silver mist bars
                drawPuffyCloud3D(c, cx, cy - r * 0.22f, r * 0.76f, cloudLightGrad, 0xFFE2EAF2, 0x80FFFFFF);
                strokePaint.setStrokeWidth(Math.max(2.0f, r * 0.12f));
                for (int i = 0; i < 3; i++) {
                    float my = cy + r * (0.40f + i * 0.26f);
                    float hw = r * (0.74f - i * 0.12f);
                    strokePaint.setColor(0x40000000);
                    c.drawLine(cx - hw, my + 1.4f, cx + hw, my + 1.4f, strokePaint);
                    strokePaint.setColor(i == 0 ? 0xDCE0EAF4 : 0xB8A8BACD);
                    c.drawLine(cx - hw, my, cx + hw, my, strokePaint);
                }
                break;
            }
            case 5: // Drizzle
            case 6: { // Rain: static 3D cloud + classic glossy 2010-2018 cyan teardrop water drops
                boolean isRain = (cond == 6);
                drawPuffyCloud3D(
                        c, cx, cy - r * 0.24f, r * 0.82f,
                        isRain ? cloudRainGrad : cloudLightGrad,
                        isRain ? 0xFF93A8BE : 0xFFDCE6F0,
                        isRain ? 0x62FFFFFF : 0x88FFFFFF);
                float slant = 0.20f + Math.min(0.36f, windKmh * 0.009f);
                int drops = isRain ? 4 : 3;
                int bodyCol = isRain ? 0xF01FB2FF : 0xE666D6FF;
                float dl = r * (isRain ? 0.38f : 0.28f);
                for (int i = 0; i < drops; i++) {
                    float dx = cx + (i - (drops - 1) * 0.5f) * r * 0.44f;
                    float dy = cy + r * ((i % 2 == 0) ? 0.34f : 0.48f);
                    drawGlossyTeardrop(c, dx, dy, dl, slant, bodyCol, 215);
                }
                break;
            }
            case 7: { // Thunderstorm: static dark 3D storm cloud + glossy 3D gold lightning bolt + glossy raindrops
                drawPuffyCloud3D(c, cx, cy - r * 0.24f, r * 0.84f, cloudStormGrad, 0xFF5D7086, 0x58FFFFFF);
                drawSolidLightningBolt(c, cx, cy + r * 0.10f, r * 0.94f, boltGlossGrad, 0xFFFFD400);
                drawGlossyTeardrop(c, cx - r * 0.50f, cy + r * 0.36f, r * 0.30f, 0.24f, 0xE81FB2FF, 200);
                drawGlossyTeardrop(c, cx + r * 0.52f, cy + r * 0.44f, r * 0.30f, 0.24f, 0xE81FB2FF, 200);
                break;
            }
            case 8: { // Snow: static 3D frosty cloud + 3 crisp white-ice snow crystals
                drawPuffyCloud3D(c, cx, cy - r * 0.24f, r * 0.82f, cloudLightGrad, 0xFFE6F0FA, 0x94FFFFFF);
                for (int i = 0; i < 3; i++) {
                    float sx = cx + (i - 1) * r * 0.48f;
                    float sy = cy + r * ((i == 1) ? 0.62f : 0.48f);
                    drawSnowflake(c, sx, sy + 1.2f, r * 0.18f, 0f, 0x50000000, Math.max(1.4f, r * 0.085f));
                    drawSnowflake(c, sx, sy, r * 0.18f, 0f, 0xF0E8F6FF, Math.max(1.3f, r * 0.080f));
                }
                break;
            }
            case 9: { // Hot / Extreme Heat: static fiery glossy 3D sun + classic red-mercury glass thermometer
                strokePaint.setStrokeWidth(Math.max(1.9f, r * 0.135f));
                for (int k = 0; k < 8; k++) {
                    double ang = k * Math.PI / 4.0;
                    float x1 = cx - r * 0.08f + (float) Math.cos(ang) * r * 0.72f;
                    float y1 = cy + (float) Math.sin(ang) * r * 0.72f;
                    float x2 = cx - r * 0.08f + (float) Math.cos(ang) * r * 1.02f;
                    float y2 = cy + (float) Math.sin(ang) * r * 1.02f;
                    strokePaint.setColor(0xFFFF7A00);
                    c.drawLine(x1, y1, x2, y2, strokePaint);
                }
                fillPaint.setColor(0x44000000);
                c.drawCircle(cx - r * 0.08f, cy + Math.max(1.5f, r * 0.06f), r * 0.56f, fillPaint);
                if (hotSunGlossGrad != null) {
                    fillPaint.setShader(hotSunGlossGrad);
                    fillPaint.setColor(0xFFFFFFFF);
                } else {
                    fillPaint.setColor(0xFFFF8F00);
                }
                c.drawCircle(cx - r * 0.08f, cy, r * 0.56f, fillPaint);
                fillPaint.setShader(null);
                fillPaint.setColor(0x68FFFFFF);
                rTmp3.set(cx - r * 0.42f, cy - r * 0.40f, cx + r * 0.04f, cy - r * 0.06f);
                c.drawOval(rTmp3, fillPaint);

                drawMiniThermometer(c, cx + r * 0.62f, cy + r * 0.24f, r * 1.06f);
                break;
            }
            case 10: { // Cold / Chilly: static 2010-2018 3D beveled metallic frosted-ice snowflake crystal
                float swMain = Math.max(2.2f, r * 0.125f);
                float swBarb = Math.max(1.5f, r * 0.088f);
                drawSnowflake(c, cx + 1.0f, cy + 1.8f, r * 0.88f, 0f, 0x900369A1, swMain);
                strokePaint.setShader(frostGlossGrad);
                strokePaint.setColor(0xFFFFFFFF);
                strokePaint.setStrokeWidth(swMain);
                for (int i = 0; i < 3; i++) {
                    double ang = i * Math.PI / 3.0;
                    float dx = (float) Math.cos(ang) * r * 0.88f;
                    float dy = (float) Math.sin(ang) * r * 0.88f;
                    c.drawLine(cx - dx, cy - dy, cx + dx, cy + dy, strokePaint);
                }
                strokePaint.setStrokeWidth(swBarb);
                for (int i = 0; i < 6; i++) {
                    double ang = i * Math.PI / 3.0;
                    float bx = cx + (float) Math.cos(ang) * r * 0.54f;
                    float by = cy + (float) Math.sin(ang) * r * 0.54f;
                    c.drawLine(bx, by, bx + (float) Math.cos(ang + 0.72) * r * 0.26f, by + (float) Math.sin(ang + 0.72) * r * 0.26f, strokePaint);
                    c.drawLine(bx, by, bx + (float) Math.cos(ang - 0.72) * r * 0.26f, by + (float) Math.sin(ang - 0.72) * r * 0.26f, strokePaint);
                }
                strokePaint.setShader(null);
                fillPaint.setColor(0xFFFFFFFF);
                c.drawCircle(cx, cy, r * 0.14f, fillPaint);
                break;
            }
            case 11: { // Strong Wind: static 2010-2018 3D puffy cloud + glossy shaded curling wind gusts
                drawPuffyCloud3D(c, cx - r * 0.22f, cy - r * 0.24f, r * 0.62f, cloudLightGrad, 0xFFE4ECF4, 0x86FFFFFF);
                float sw = Math.max(2.0f, r * 0.125f);
                drawWindRibbon(c, cx - r * 0.52f, cy + r * 0.14f + 1.5f, r * 1.18f, r * 0.06f, r * 0.24f, 0x40000000, sw);
                drawWindRibbon(c, cx - r * 0.52f, cy + r * 0.14f, r * 1.18f, r * 0.06f, r * 0.24f, 0xF5E8F2FC, sw);
                drawWindRibbon(c, cx - r * 0.76f, cy + r * 0.44f + 1.5f, r * 1.40f, r * 0.07f, -r * 0.22f, 0x40000000, sw * 0.96f);
                drawWindRibbon(c, cx - r * 0.76f, cy + r * 0.44f, r * 1.40f, r * 0.07f, -r * 0.22f, 0xEB6BD8FF, sw * 0.96f);
                drawWindRibbon(c, cx - r * 0.28f, cy - r * 0.12f, r * 0.96f, r * 0.05f, r * 0.20f, 0xD8D4E6F6, sw * 0.86f);
                break;
            }
            default:
                drawPuffyCloud3D(c, cx, cy, r * 0.80f, cloudLightGrad, 0xFFE6EEF6, 0x88FFFFFF);
                break;
        }
    }

    // -------------------------------------------------------------------------
    // Glass dock with large buttons
    // -------------------------------------------------------------------------

    private void drawDock(Canvas canvas) {
        boolean editMode = iState[I_EDITING] == 1;
        setRect(rTmp, R_DOCK);
        float dockH = rTmp.height();
        float rad = dockH * 0.155f;
        float dockTop = rTmp.top;
        float dockBot = rTmp.bottom;

        if (!isWallpaperSkin()) {
            drawSmokedGlass(canvas, rTmp, rad, dockGlassGrad, editMode ? 0xD8EF5350 : 0x34FFFFFF);

            // Vertical dividers between slots
            strokePaint.setShader(slotDividerGrad);
            strokePaint.setStrokeWidth(Math.max(1f, 1.2f * sc));
            for (int i = 1; i < DOCK_COLS; i++) {
                float divX = rects[R_DOCK_SLOTS + i * 4];
                canvas.drawLine(divX, dockTop + dockH * 0.04f, divX, dockBot - dockH * 0.04f, strokePaint);
            }
            strokePaint.setShader(null);
        }

        float rowScroll = fState[F_DOCK_SCROLL];
        drawDockRowDots(canvas, rowScroll);
        float dockLeft = rects[R_DOCK];
        for (int row = 0; row < DOCK_SLOTS / DOCK_COLS; row++) {
            float offset = (row - rowScroll) * rects[R_DOCK + 2];
            if (Math.abs(offset) >= rects[R_DOCK + 2]) continue;
            canvas.save();
            canvas.clipRect(dockLeft, dockTop, dockLeft + rects[R_DOCK + 2], dockBot);
            canvas.translate(offset, 0f);
            drawDockRow(canvas, row, editMode);
            canvas.restore();
        }
    }

    /** Two dots under the buttons: which row is showing, and that the dock swipes sideways. */
    private void drawDockRowDots(Canvas canvas, float rowScroll) {
        setRect(rTmp, R_DOCK);
        float y = rTmp.bottom - (isWallpaperSkin() ? 7f : 6f) * sc;
        float gap = 7f * sc;
        int active = Math.round(Math.max(0f, Math.min(1f, rowScroll)));
        fillPaint.setShader(null);
        for (int row = 0; row < DOCK_SLOTS / DOCK_COLS; row++) {
            fillPaint.setColor(row == active ? (isWallpaperSkin() ? 0xFFFFFFFF : 0xFF1AB2FF) : 0x70FFFFFF);
            canvas.drawCircle(rTmp.centerX() + (row - 0.5f) * 2f * gap, y, (row == active ? 3.6f : 2.8f) * sc, fillPaint);
        }
    }

    private void drawDockRow(Canvas canvas, int row, boolean editMode) {
        for (int col = 0; col < DOCK_COLS; col++) {
            int i = row * DOCK_COLS + col;
            setRect(rTmp, R_DOCK_SLOTS + col * 4);
            float slotH = rTmp.height();
            boolean iconOnly = isWallpaperSkin();
            float iconSz = iconOnly ? Math.min(slotH * 0.66f, rTmp.width() * 0.66f) : Math.min(slotH * 0.49f, rTmp.width() * 0.54f);
            float ix = rTmp.centerX() - iconSz * 0.5f;
            float iy = iconOnly ? rTmp.top + slotH * 0.125f : rTmp.top + slotH * 0.135f;
            rTmp2.set(ix, iy, ix + iconSz, iy + iconSz);

            String pkg = homePkgs[i];
            String lbl = homeLabels[i];
            boolean filled = pkg != null && !pkg.isEmpty();

            if (filled) {
                boolean ownGlyph = isDockVectorIcon(i, pkg);
                Bitmap icon = ownGlyph ? null : bridge.getAppIcon(pkg);
                RoundIcon round = icon == null || icon.isRecycled() ? null : roundIcon(pkg, icon);
                if (round == null || !round.fillsCircle) {
                    fillPaint.setShader(null);
                    fillPaint.setColor(iconOnly ? tint(TINT_INNER) : 0x2EFFFFFF);
                    canvas.drawCircle(rTmp2.centerX(), rTmp2.centerY(), iconSz * 0.5f, fillPaint);
                }
                if (round != null) {
                    canvas.drawBitmap(round.bitmap, null, rTmp2, bmpPaint);
                    if (round.fillsCircle) { // keeps the circle visible when a dark icon sits on a dark bar
                        strokePaint.setShader(null);
                        strokePaint.setColor(0x48FFFFFF);
                        strokePaint.setStrokeWidth(Math.max(1.2f, 1.3f * sc));
                        canvas.drawCircle(rTmp2.centerX(), rTmp2.centerY(), iconSz * 0.5f - 0.7f * sc, strokePaint);
                    }
                } else if (ownGlyph) {
                    rTmp2.inset(iconSz * 0.2f, iconSz * 0.2f);
                    drawBuiltInIcon(canvas, rTmp2, pkg, lbl);
                } else {
                    String letter = lbl == null || lbl.isEmpty() ? "?" : lbl.substring(0, 1);
                    textPaint.setTypeface(tfRegular);
                    textPaint.setTextAlign(Paint.Align.CENTER);
                    textPaint.setColor(0xFFFFFFFF);
                    textPaint.setTextSize(iconSz * 0.42f);
                    canvas.drawText(letter, rTmp2.centerX(), rTmp2.centerY() + iconSz * 0.15f, textPaint);
                }

                // Single-line or 2-line centered label
                if (!iconOnly) {
                    textPaint.setTypeface(tfRegular);
                    textPaint.setTextAlign(Paint.Align.CENTER);
                    textPaint.setColor(0xF2F2F6FA);
                    textPaint.setTextSize(slotH * 0.165f);
                    float maxLblW = rTmp.width() - 14f * sc;
                    if (textPaint.measureText(lbl) > maxLblW && lbl.indexOf(' ') > 0) {
                        int sp = lbl.indexOf(' ');
                        CharSequence l1 = TextUtils.ellipsize(lbl.substring(0, sp), textPaint, maxLblW, TextUtils.TruncateAt.END);
                        CharSequence l2 = TextUtils.ellipsize(lbl.substring(sp + 1), textPaint, maxLblW, TextUtils.TruncateAt.END);
                        canvas.drawText(l1, 0, l1.length(), rTmp.centerX(), rTmp.top + slotH * 0.75f, textPaint);
                        canvas.drawText(l2, 0, l2.length(), rTmp.centerX(), rTmp.top + slotH * 0.88f, textPaint);
                    } else {
                        CharSequence ell = TextUtils.ellipsize(lbl, textPaint, maxLblW, TextUtils.TruncateAt.END);
                        canvas.drawText(ell, 0, ell.length(), rTmp.centerX(), rTmp.top + slotH * 0.84f, textPaint);
                    }
                }

                if (editMode) {
                    setRect(rTmp2, R_DOCK_DELETE + col * 4);
                    fillPaint.setShader(null);
                    fillPaint.setColor(0xECD9383A);
                    canvas.drawCircle(rTmp2.centerX(), rTmp2.centerY(), rTmp2.width() * 0.46f, fillPaint);
                    strokePaint.setColor(0xFFFFFFFF);
                    strokePaint.setStrokeWidth(Math.max(1.8f, rTmp2.width() * 0.09f));
                    float xOff = rTmp2.width() * 0.19f;
                    canvas.drawLine(rTmp2.centerX() - xOff, rTmp2.centerY() - xOff,
                            rTmp2.centerX() + xOff, rTmp2.centerY() + xOff, strokePaint);
                    canvas.drawLine(rTmp2.centerX() + xOff, rTmp2.centerY() - xOff,
                            rTmp2.centerX() - xOff, rTmp2.centerY() + xOff, strokePaint);
                }
            } else {
                float cr = iconSz * 0.5f;
                fillPaint.setShader(null);
                fillPaint.setColor(0x14FFFFFF);
                canvas.drawRoundRect(rTmp2, cr, cr, fillPaint);
                dashPaint.setColor(editMode ? 0xC8FFFFFF : 0x45FFFFFF);
                dashPaint.setStrokeWidth(Math.max(1.2f, 1.4f * sc));
                canvas.drawRoundRect(rTmp2, cr, cr, dashPaint);

                strokePaint.setColor(editMode ? 0xFFFFFFFF : 0x8CFFFFFF);
                strokePaint.setStrokeWidth(Math.max(1.8f, iconSz * 0.036f));
                float pr = iconSz * 0.19f;
                canvas.drawLine(rTmp2.centerX() - pr, rTmp2.centerY(), rTmp2.centerX() + pr, rTmp2.centerY(), strokePaint);
                canvas.drawLine(rTmp2.centerX(), rTmp2.centerY() - pr, rTmp2.centerX(), rTmp2.centerY() + pr, strokePaint);

                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(0x88DCE2EA);
                textPaint.setTextSize(slotH * 0.165f);
                if (!iconOnly) canvas.drawText("เพิ่มแอป", rTmp.centerX(), rTmp.top + slotH * 0.84f, textPaint);
            }
        }
    }

    private static final class RoundIcon {
        Bitmap source, bitmap;
        boolean fillsCircle;
    }

    private final HashMap<String, RoundIcon> roundIcons = new HashMap<>();

    /**
     * An app icon cut to a circle for the dock. Icons with a solid background fill the circle;
     * free-standing logos are shrunk to fit inside it, and the caller paints the round base.
     */
    private RoundIcon roundIcon(String pkg, Bitmap src) {
        RoundIcon known = roundIcons.get(pkg);
        if (known != null && known.source == src) return known;

        int w = src.getWidth(), h = src.getHeight();
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);
        int l = w, t = h, r = -1, b = -1;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if ((px[y * w + x] >>> 24) < 200) continue; // skips soft shadows
                l = Math.min(l, x);
                r = Math.max(r, x);
                t = Math.min(t, y);
                b = Math.max(b, y);
            }
        }
        if (r < 0) {
            l = t = 0;
            r = w - 1;
            b = h - 1;
        }
        float bw = r - l + 1, bh = b - t + 1;
        boolean solid = Math.abs(bw - bh) <= Math.max(bw, bh) * 0.06f;
        for (int i = 0; solid && i < 24; i++) { // is it opaque all the way round?
            double a = Math.PI * 2 * i / 24;
            int x = Math.round(l + bw * (0.5f + 0.46f * (float) Math.cos(a)) - 0.5f);
            int y = Math.round(t + bh * (0.5f + 0.46f * (float) Math.sin(a)) - 0.5f);
            solid = (px[Math.min(h - 1, y) * w + Math.min(w - 1, x)] >>> 24) >= 200;
        }

        int size = 160;
        float side = Math.max(bw, bh);
        // A logo's square corners must stay inside the circle; a solid icon loses its edge pixels
        float scale = size * (solid ? 1.03f : 0.66f) / side;
        Matrix m = new Matrix();
        m.setScale(scale, scale);
        m.postTranslate(size * 0.5f - (l + bw * 0.5f) * scale, size * 0.5f - (t + bh * 0.5f) * scale);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        if (solid) {
            BitmapShader shader = new BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            shader.setLocalMatrix(m);
            p.setShader(shader);
            c.drawCircle(size * 0.5f, size * 0.5f, size * 0.5f, p);
        } else {
            c.drawBitmap(src, m, p);
        }

        RoundIcon made = new RoundIcon();
        made.source = src;
        made.bitmap = out;
        made.fillsCircle = solid;
        roundIcons.put(pkg, made);
        return made;
    }

    private boolean isDockVectorIcon(int slot, String pkg) {
        return pkg.startsWith("internal://") || "วิทยุ".equals(homeLabels[slot]) || "เพลง USB".equals(homeLabels[slot]);
    }

    /** The built-in buttons as the picker offers them; same order as build_default_main_row in Rust. */
    private static final String[][] BUILT_IN_BUTTONS = {
            {NativeBridge.INTERNAL_RADIO_PKG, "วิทยุ"},
            {NativeBridge.INTERNAL_USB_MUSIC_PKG, "เพลง USB"},
            {NativeBridge.INTERNAL_MAP_PKG, "แผนที่"},
            {NativeBridge.INTERNAL_SOUND_PKG, "เสียงของจอ"},
            {NativeBridge.INTERNAL_SETTINGS_PKG, "ตั้งค่า"},
    };

    private void drawBuiltInIcon(Canvas c, RectF box, String pkg, String lbl) {
        if (NativeBridge.INTERNAL_RADIO_PKG.equals(pkg) || "วิทยุ".equals(lbl)) {
            drawRadioIcon(c, box);
        } else if (NativeBridge.INTERNAL_USB_MUSIC_PKG.equals(pkg) || "เพลง USB".equals(lbl)) {
            drawMusicNoteGlyph(c, box.centerX(), box.centerY(), box.width() * 0.50f, 0xFFFFB020);
        } else if (NativeBridge.INTERNAL_MAP_PKG.equals(pkg)) {
            drawNavArrow(c, box.centerX(), box.centerY(), box.width() * 0.44f, 0xFF3DDC84);
        } else if (NativeBridge.INTERNAL_SOUND_PKG.equals(pkg)) {
            drawSoundIcon(c, box);
        } else if (NativeBridge.INTERNAL_SETTINGS_PKG.equals(pkg)) {
            drawSettingsGearIcon(c, box);
        }
    }

    private void drawNavArrow(Canvas c, float cx, float cy, float r, int color) {
        fillPaint.setShader(null);
        fillPaint.setColor(color);
        pathTmp.reset();
        pathTmp.moveTo(cx, cy - r);
        pathTmp.lineTo(cx + r * 0.78f, cy + r * 0.88f);
        pathTmp.lineTo(cx, cy + r * 0.46f);
        pathTmp.lineTo(cx - r * 0.78f, cy + r * 0.88f);
        pathTmp.close();
        c.drawPath(pathTmp, fillPaint);
    }

    private void drawSoundIcon(Canvas c, RectF box) {
        float w = box.width();
        float half = w * 0.40f;
        strokePaint.setShader(null);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeWidth(Math.max(2.4f, w * 0.07f));
        fillPaint.setShader(null);
        for (int i = 0; i < 3; i++) {
            float x = box.centerX() + (i - 1) * w * 0.30f;
            float knobY = box.centerY() + (i == 1 ? 0.16f : -0.14f) * w;
            strokePaint.setColor(0x809FD3FF);
            c.drawLine(x, box.centerY() - half, x, box.centerY() + half, strokePaint);
            fillPaint.setColor(0xFF4DB2FF);
            c.drawCircle(x, knobY, w * 0.115f, fillPaint);
        }
    }

    private void drawRadioIcon(Canvas c, RectF box) {
        float cx = box.centerX(), cy = box.centerY();
        float w = box.width();
        fillPaint.setShader(null);
        fillPaint.setColor(0xFFFF233A);
        c.drawCircle(cx, cy, w * 0.125f, fillPaint);

        strokePaint.setShader(null);
        strokePaint.setColor(0xFFFF233A);
        strokePaint.setStrokeWidth(Math.max(2.4f, w * 0.072f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);

        float r1 = w * 0.275f;
        rTmp3.set(cx - r1, cy - r1, cx + r1, cy + r1);
        c.drawArc(rTmp3, -48f, 96f, false, strokePaint);
        c.drawArc(rTmp3, 132f, 96f, false, strokePaint);

        float r2 = w * 0.440f;
        rTmp3.set(cx - r2, cy - r2, cx + r2, cy + r2);
        c.drawArc(rTmp3, -48f, 96f, false, strokePaint);
        c.drawArc(rTmp3, 132f, 96f, false, strokePaint);
    }

    private void drawSettingsGearIcon(Canvas c, RectF box) {
        // Precision matte-silver 8-tooth gear with genuine transparent EVEN_ODD center hole
        float cx = box.centerX(), cy = box.centerY();
        float rOuter = box.width() * 0.485f;
        float rRoot = box.width() * 0.365f;
        float rHole = box.width() * 0.215f;

        pathTmp.reset();
        pathTmp.setFillType(Path.FillType.EVEN_ODD);
        int teeth = 8;
        double step = (2.0 * Math.PI) / teeth;
        for (int k = 0; k < teeth; k++) {
            double base = k * step - Math.PI * 0.5;
            double a0 = base - step * 0.31;
            double a1 = base - step * 0.20;
            double a2 = base + step * 0.20;
            double a3 = base + step * 0.31;
            float x0 = cx + (float) Math.cos(a0) * rRoot;
            float y0 = cy + (float) Math.sin(a0) * rRoot;
            float x1 = cx + (float) Math.cos(a1) * rOuter;
            float y1 = cy + (float) Math.sin(a1) * rOuter;
            float x2 = cx + (float) Math.cos(a2) * rOuter;
            float y2 = cy + (float) Math.sin(a2) * rOuter;
            float x3 = cx + (float) Math.cos(a3) * rRoot;
            float y3 = cy + (float) Math.sin(a3) * rRoot;
            if (k == 0) pathTmp.moveTo(x0, y0);
            else pathTmp.lineTo(x0, y0);
            pathTmp.lineTo(x1, y1);
            pathTmp.lineTo(x2, y2);
            pathTmp.lineTo(x3, y3);
        }
        pathTmp.close();
        pathTmp.addCircle(cx, cy, rHole, Path.Direction.CCW);

        fillPaint.setShader(null);
        fillPaint.setColor(0xFFB4BDC7);
        c.drawPath(pathTmp, fillPaint);
        fillPaint.setShader(null);
        pathTmp.setFillType(Path.FillType.WINDING);
    }

    private void drawFallbackAppIcon(Canvas c, RectF box, String label) {
        float r = box.width() * 0.22f;
        fillPaint.setShader(null);
        fillPaint.setColor(0x28FFFFFF);
        c.drawRoundRect(box, r, r, fillPaint);
        strokePaint.setColor(0x38FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1f, 1.1f * sc));
        c.drawRoundRect(box, r, r, strokePaint);
        textPaint.setColor(0xFFFFFFFF);
        textPaint.setTypeface(tfRegular);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(box.width() * 0.42f);
        String ch = (label != null && !label.isEmpty()) ? label.substring(0, 1).toUpperCase(Locale.getDefault()) : "?";
        canvasDrawCenteredText(c, ch, box.centerX(), box.centerY());
        textPaint.setTypeface(tfRegular);
    }

    // -------------------------------------------------------------------------
    // PAGE 2: LIVE MAP, SPEED, HEADING & MAP BUTTON
    // -------------------------------------------------------------------------

    private void drawPage2Drive(Canvas canvas) {
        boolean hasFix = iState[I_GPS_FIX] == 1;

        // Empty card behind the live map (MapPane covers it while the page is showing)
        setRect(rTmp, R_MAP_CARD);
        drawSmokedGlass(canvas, rTmp, cardRadius(), pageGlassGrad, 0x34FFFFFF);

        drawInfoCard(canvas, R_DRIVE_INFO_CARD);
        drawSpeedCard(canvas, R_DRIVE_SPEED_CARD);

        // Heading and coordinates
        setRect(rTmp, R_HEADING_CARD);
        drawSmokedGlass(canvas, rTmp, cardRadius(), pageGlassGrad, 0x32FFFFFF);
        float h = rTmp.height();
        float pad = rTmp.width() * 0.055f;
        float maxW = rTmp.width() - pad * 2f;
        float deg = ((fState[F_BEARING] % 360f) + 360f) % 360f;
        String heading = hasFix ? COMPASS_DIRS[Math.round(deg / 45f) % 8] + "  " + Math.round(deg) + "°" : "ทิศทาง: รอสัญญาณ GPS";
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(hasFix ? 0xFFFFFFFF : 0xB8D2DCE6);
        drawAutoFitCenteredLine(canvas, heading, rTmp.left + pad, rTmp.top + h * (hasFix ? 0.34f : 0.5f), maxW, h * 0.27f, h * 0.17f);
        if (hasFix) {
            textPaint.setColor(0xA8C4CED8);
            drawAutoFitCenteredLine(canvas, strSnap[S_COORDS], rTmp.left + pad, rTmp.top + h * 0.72f, maxW, h * 0.19f, h * 0.12f);
        }

        // Map button
        setRect(rTmp, R_MAP_BTN);
        h = rTmp.height();
        float rad = cardRadius();
        if (isWallpaperSkin()) {
            drawVolumeCard(canvas, R_DRIVE_VOLUME, false);
            setRect(rTmp, R_MAP_BTN);
            drawSmokedGlass(canvas, rTmp, rad, null, 0);
        } else {
            fillPaint.setShader(null);
            fillPaint.setColor(0x3CFFFFFF);
            canvas.drawRoundRect(rTmp, rad, rad, fillPaint);
            strokePaint.setColor(0xA0FFFFFF);
            strokePaint.setStrokeWidth(Math.max(1.2f, 1.3f * sc));
            canvas.drawRoundRect(rTmp, rad, rad, strokePaint);
        }
        textPaint.setTextAlign(Paint.Align.LEFT);
        float iconSz = h * 0.50f;
        rTmp2.set(rTmp.left + pad, rTmp.centerY() - iconSz * 0.5f, rTmp.left + pad + iconSz, rTmp.centerY() + iconSz * 0.5f);
        Bitmap mapIcon = bridge.getAppIcon(strSnap[S_MAP_APP]);
        if (mapIcon != null && !mapIcon.isRecycled()) {
            drawAppIcon(canvas, mapIcon, rTmp2);
        } else {
            drawNavArrow(canvas, rTmp2.centerX(), rTmp2.centerY(), iconSz * 0.42f, 0xFF3DDC84);
        }
        float tx = rTmp2.right + pad;
        maxW = rTmp.right - pad - tx;
        textPaint.setColor(0xFFFFFFFF);
        drawAutoFitCenteredLine(canvas, "เปิดแผนที่", tx, rTmp.top + h * 0.37f, maxW, h * 0.25f, h * 0.15f);
        textPaint.setColor(0xB8D2DCE6);
        drawAutoFitCenteredLine(canvas, strSnap[S_MAP_NAME], tx, rTmp.top + h * 0.69f, maxW, h * 0.17f, h * 0.11f);
    }

    // -------------------------------------------------------------------------
    // Bottom pagination bar: dots on the far side, arrows next to the driver
    // -------------------------------------------------------------------------

    private void drawBottomBar(Canvas canvas) {
        int page = iState[I_PAGE];
        float botH = rects[R_BOTTOM_BAR + 3];

        // Page dots (active #00BDFF with soft glow, inactive #767E8A)
        float dotR = botH * 0.125f;
        for (int i = 0; i < PAGE_COUNT; i++) {
            setRect(rTmp, R_PAGE_DOTS + i * 4);
            boolean active = (i == page);
            fillPaint.setShader(null);
            if (active) {
                fillPaint.setColor(0x3800BDFF);
                canvas.drawCircle(rTmp.centerX(), rTmp.centerY(), dotR * 1.70f, fillPaint);
                fillPaint.setColor(0xFF00BDFF);
            } else {
                fillPaint.setColor(0xFF767E8A);
            }
            canvas.drawCircle(rTmp.centerX(), rTmp.centerY(), dotR, fillPaint);
        }

        if (iState[I_EDITING] == 1) {
            setRect(rTmp, R_DONE_EDIT);
            drawGlassButton(canvas, rTmp, "เสร็จแล้ว");
        }

        // Thin crisp white chevrons < and > around the page counter
        float chH = botH * 0.24f;
        float chW = chH * 0.56f;
        strokePaint.setShader(null);
        strokePaint.setStrokeWidth(Math.max(1.9f, botH * 0.044f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);

        setRect(rTmp, R_PREV_PAGE);
        strokePaint.setColor(page > 0 ? 0xF5FFFFFF : 0x50FFFFFF);
        pathTmp.reset();
        pathTmp.moveTo(rTmp.centerX() + chW * 0.5f, rTmp.centerY() - chH);
        pathTmp.lineTo(rTmp.centerX() - chW * 0.5f, rTmp.centerY());
        pathTmp.lineTo(rTmp.centerX() + chW * 0.5f, rTmp.centerY() + chH);
        canvas.drawPath(pathTmp, strokePaint);

        setRect(rTmp, R_PAGE_COUNTER);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(tfRegular);
        textPaint.setColor(0xFF1A97EA);
        textPaint.setTextSize(botH * 0.44f);
        canvasDrawCenteredText(canvas, (page + 1) + " / " + PAGE_COUNT, rTmp.centerX(), rTmp.centerY());

        setRect(rTmp, R_NEXT_PAGE);
        strokePaint.setColor(page < PAGE_COUNT - 1 ? 0xF5FFFFFF : 0x50FFFFFF);
        pathTmp.reset();
        pathTmp.moveTo(rTmp.centerX() - chW * 0.5f, rTmp.centerY() - chH);
        pathTmp.lineTo(rTmp.centerX() + chW * 0.5f, rTmp.centerY());
        pathTmp.lineTo(rTmp.centerX() - chW * 0.5f, rTmp.centerY() + chH);
        canvas.drawPath(pathTmp, strokePaint);
    }

    // -------------------------------------------------------------------------
    // Overlays: Settings, All Apps Drawer, App Picker
    // -------------------------------------------------------------------------

    private void drawOverlay(Canvas canvas, int overlayCode) {
        fillPaint.setShader(null);
        fillPaint.setColor(0xBC000000);
        float mainL = mainLeft();
        canvas.drawRect(mainL, 0, mainL + mainWidth(), getHeight(), fillPaint);

        setRect(rTmp, R_MODAL);
        float panelRad = Math.max(14f * sc, rTmp.height() * 0.028f);
        fillPaint.setColor(isWallpaperSkin() ? tint(TINT_DIALOG) : 0xF2090C11);
        canvas.drawRoundRect(rTmp, panelRad, panelRad, fillPaint);
        strokePaint.setShader(null);
        strokePaint.setColor(0x3CFFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.2f, 1.3f * sc));
        canvas.drawRoundRect(rTmp, panelRad, panelRad, strokePaint);

        String title;
        if (overlayCode == 1) title = "ตั้งค่า";
        else if (overlayCode == 2) title = "แอปทั้งหมด (กดค้างเพื่อปักที่แถบปุ่ม)";
        else if (overlayCode == 3) title = "เลือกแอปสำหรับปุ่มที่ " + (iState[I_PICKER_SLOT] % DOCK_COLS + 1);
        else if (overlayCode == 5) title = "เลือกแอปปรับเสียงของจอ";
        else title = "เลือกแอปแผนที่";

        setRect(rTmp2, R_MODAL_CLOSE);
        fillPaint.setShader(null);
        fillPaint.setColor(0x1EFFFFFF);
        canvas.drawCircle(rTmp2.centerX(), rTmp2.centerY(), rTmp2.width() * 0.43f, fillPaint);
        strokePaint.setShader(null);
        strokePaint.setColor(0x36FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.1f, 1.2f * sc));
        canvas.drawCircle(rTmp2.centerX(), rTmp2.centerY(), rTmp2.width() * 0.43f, strokePaint);
        strokePaint.setColor(0xF0FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.8f, rTmp2.width() * 0.042f));
        float xr = rTmp2.width() * 0.16f;
        canvas.drawLine(rTmp2.centerX() - xr, rTmp2.centerY() - xr, rTmp2.centerX() + xr, rTmp2.centerY() + xr, strokePaint);
        canvas.drawLine(rTmp2.centerX() + xr, rTmp2.centerY() - xr, rTmp2.centerX() - xr, rTmp2.centerY() + xr, strokePaint);

        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setTypeface(tfBold);
        textPaint.setColor(0xFFFFFFFF);
        float titleSz = Math.min(rTmp2.height() * 0.46f, 32f * sc);
        textPaint.setTextSize(titleSz);
        canvasDrawCenteredText(canvas, title, rects[R_MODAL_CONTENT], rTmp2.centerY());
        textPaint.setTypeface(tfRegular);

        if (overlayCode == 2 && bridge.canReboot()) {
            setRect(rTmp3, R_APP_REBOOT);
            float r = rTmp3.height() * 0.5f;
            fillPaint.setColor(0x26FF6B5E);
            canvas.drawRoundRect(rTmp3, r, r, fillPaint);
            strokePaint.setColor(0x88FF6B5E);
            strokePaint.setStrokeWidth(Math.max(1f, 1.2f * sc));
            canvas.drawRoundRect(rTmp3, r, r, strokePaint);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(0xFFFFB4AC);
            textPaint.setTextSize(rTmp3.height() * 0.48f);
            canvasDrawCenteredText(canvas, "รีบูตจอ", rTmp3.centerX(), rTmp3.centerY());
        }

        if (overlayCode == 1) {
            float titleW = textPaint.measureText(title);
            float bx = rects[R_MODAL_CONTENT] + titleW + 18f * sc;
            float bh = rTmp2.height() * 0.48f;
            float bw = bh * 3.85f;
            rTmp3.set(bx, rTmp2.centerY() - bh * 0.5f, bx + bw, rTmp2.centerY() + bh * 0.5f);
            fillPaint.setColor(0x2638B6FF);
            canvas.drawRoundRect(rTmp3, bh * 0.5f, bh * 0.5f, fillPaint);
            strokePaint.setColor(0x8838B6FF);
            strokePaint.setStrokeWidth(Math.max(1f, 1.1f * sc));
            canvas.drawRoundRect(rTmp3, bh * 0.5f, bh * 0.5f, strokePaint);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(0xFF72D2FF);
            textPaint.setTextSize(bh * 0.50f);
            canvasDrawCenteredText(canvas, "Driver-os v1.2", rTmp3.centerX(), rTmp3.centerY());
        }

        strokePaint.setColor(0x22FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1f, 1.1f * sc));
        canvas.drawLine(rTmp.left + 18f * sc, rects[R_MODAL_CONTENT + 1] - 6f * sc, rTmp.right - 18f * sc, rects[R_MODAL_CONTENT + 1] - 6f * sc, strokePaint);

        setRect(rTmp, R_MODAL_CONTENT);
        canvas.save();
        canvas.clipRect(rTmp);
        canvas.translate(0f, -fState[F_OVERLAY_SCROLL]);
        if (overlayCode == 1) drawSettingsContent(canvas, rTmp);
        else drawAppGridContent(canvas, rTmp);
        canvas.restore();
    }

    private void drawSettingsContent(Canvas canvas, RectF content) {
        int bgMode = iState[I_BG_MODE];
        int solidColor = iState[I_BG_COLOR];
        float ch = Math.max(320f, content.height());
        float secFontSz = Math.max(12f * sc, ch * 0.027f);
        float secBaseOff = ch * 0.019f;
        float secDivOff = ch * 0.068f;

        for (int i = 0; i < settingsItemCount; i++) {
            int id = Math.round(settingsItems[i * 5]);
            rTmp2.set(
                    settingsItems[i * 5 + 1],
                    settingsItems[i * 5 + 2],
                    settingsItems[i * 5 + 1] + settingsItems[i * 5 + 3],
                    settingsItems[i * 5 + 2] + settingsItems[i * 5 + 4]);

            String heading = id == 120 ? (isWallpaperSkin() ? "สีการ์ดและแถบล่าง" : "สีพื้นหลังแบบเรียบ") : settingsHeading(id);
            if (heading != null) {
                if (id != 205 && id != 203) { // not the first section of its page
                    strokePaint.setShader(null);
                    strokePaint.setColor(0x1CFFFFFF);
                    strokePaint.setStrokeWidth(Math.max(1f, 1.0f * sc));
                    canvas.drawLine(content.left, rTmp2.top - secDivOff, content.right, rTmp2.top - secDivOff, strokePaint);
                }
                textPaint.setTypeface(tfBold);
                textPaint.setTextAlign(Paint.Align.LEFT);
                textPaint.setColor(0xB89AB4CC);
                textPaint.setTextSize(secFontSz);
                canvas.drawText(heading, content.left, rTmp2.top - secBaseOff, textPaint);
                textPaint.setTypeface(tfRegular);
            }
            if (id == 100 && !isWallpaperSkin()) {
                textPaint.setTextAlign(Paint.Align.RIGHT);
                textPaint.setColor(0x88B4C2D0);
                textPaint.setTextSize(secFontSz * 0.90f);
                canvas.drawText("ค่าเริ่มต้น: ดำสนิท", content.right, rTmp2.top - secBaseOff, textPaint);
            }

            if (id >= 100 && id <= 106) {
                drawBgThemeTile(canvas, rTmp2, id, bgMode);
            } else if (id >= 120 && id < 126) {
                drawTintSwatchChip(canvas, rTmp2, id - 120, bgMode, solidColor);
            } else if (id >= 130 && id < 136) {
                drawCardClearChip(canvas, rTmp2, (id - 130) * 15);
            } else if (id == 310 || id == 311) {
                drawSettingsTab(canvas, rTmp2, id == 310 ? "หน้าตา" : "แอปและระบบ", iState[I_SETTINGS_TAB] == id - 310);
            } else {
                drawSettingsActionButton(canvas, rTmp2, id);
            }
        }
    }

    /** Heading above the first control of a section, or null for any other control. */
    private static String settingsHeading(int id) {
        switch (id) {
            case 100: return "พื้นหลัง";
            case 130: return "ความโปร่งใสของการ์ด";
            case 205: return "รูปแบบ";
            case 203: return "แอป เสียง และ Wi-Fi";
            case 300: return "แถบปุ่มและการแสดงผล";
            case 301: return "ระบบ";
            default: return null;
        }
    }

    private void drawSettingsTab(Canvas c, RectF r, String label, boolean active) {
        float rad = r.height() * 0.5f;
        fillPaint.setShader(null);
        fillPaint.setColor(active ? ACCENT : 0x18FFFFFF);
        c.drawRoundRect(r, rad, rad, fillPaint);
        textPaint.setTypeface(active ? tfBold : tfRegular);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setColor(active ? ON_ACCENT : 0xDCE6EEF6);
        textPaint.setTextSize(r.height() * 0.40f);
        canvasDrawCenteredText(c, label, r.centerX(), r.centerY());
        textPaint.setTypeface(tfRegular);
    }

    /** A piece of the wallpaper with the card colour on top, as see-through as the choice makes it. */
    private void drawCardClearChip(Canvas c, RectF r, int percent) {
        boolean selected = iState[I_CARD_CLEAR] == percent;
        float rad = r.height() * 0.24f;
        c.save();
        pathTmp.reset();
        pathTmp.addRoundRect(r, rad, rad, Path.Direction.CW);
        c.clipPath(pathTmp);
        if (bgBitmap != null && !bgBitmap.isRecycled()) {
            // Same place in the picture for every chip, so only the card differs
            int w = bgBitmap.getWidth(), h = bgBitmap.getHeight();
            int pw = w / 3, ph = Math.min(h / 2, Math.round(pw * r.height() / r.width()));
            srcTmp.set(pw, h - ph - h / 4, pw * 2, h - h / 4);
            c.drawBitmap(bgBitmap, srcTmp, r, bmpPaint);
        } else {
            c.drawColor(iState[I_BG_COLOR] | 0xFF000000);
        }
        c.restore();
        fillPaint.setShader(null);
        fillPaint.setColor(seeThrough(cardTints()[TINT_CARD], percent));
        c.drawRoundRect(r, rad, rad, fillPaint);
        strokePaint.setShader(null);
        strokePaint.setColor(selected ? 0xFF38B6FF : 0x40FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.1f, (selected ? 2.6f : 1.1f) * sc));
        c.drawRoundRect(r, rad, rad, strokePaint);
        textPaint.setTypeface(selected ? tfBold : tfRegular);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setColor(0xFFFFFFFF);
        textPaint.setTextSize(r.height() * 0.34f);
        canvasDrawCenteredText(c, percent == 0 ? "ทึบ" : percent + "%", r.centerX(), r.centerY());
        textPaint.setTypeface(tfRegular);
    }

    private void drawBgThemeTile(Canvas c, RectF r, int id, int activeMode) {
        int mode, cTop, cBot, accent;
        String label;
        switch (id) {
            case 100: mode = 0; cTop = 0xFF000000; cBot = 0xFF080A0D; accent = 0xFF607080; label = "ดำสนิท"; break;
            case 101: mode = 1; cTop = 0xFF07162E; cBot = 0xFF103566; accent = 0xFF38B6FF; label = "น้ำเงินเข้ม"; break;
            case 102: mode = 2; cTop = 0xFF14171D; cBot = 0xFF232832; accent = 0xFF7A8899; label = "คาร์บอน"; break;
            case 103: mode = 3; cTop = 0xFF210810; cBot = 0xFF4A1020; accent = 0xFFE53954; label = "แดงสปอร์ต"; break;
            case 104: mode = 4; cTop = 0xFF061E1B; cBot = 0xFF0D443C; accent = 0xFF1CC6AA; label = "เขียวมรกต"; break;
            default:  mode = 6; cTop = 0xFF131926; cBot = 0xFF222C3E; accent = 0xFF8CA4C4; label = "เลือกรูป"; break;
        }
        boolean selected = (activeMode == mode);
        float rad = r.height() * 0.14f;

        // Smoked-glass outer tile frame
        fillPaint.setShader(null);
        fillPaint.setColor(selected ? 0x2638B6FF : 0x16FFFFFF);
        c.drawRoundRect(r, rad, rad, fillPaint);

        // Upper visual theme preview window inside tile
        float pad = r.height() * 0.085f;
        float prevBot = r.top + r.height() * 0.62f;
        rTmp3.set(r.left + pad, r.top + pad, r.right - pad, prevBot);
        float pRad = rad * 0.65f;
        fillPaint.setColor(cTop);
        c.drawRoundRect(rTmp3, pRad, pRad, fillPaint);

        // Diagonal accent beam or gallery mountain mark inside preview pane
        c.save();
        pathTmp.reset();
        pathTmp.addRoundRect(rTmp3, pRad, pRad, Path.Direction.CW);
        c.clipPath(pathTmp);
        if (id == 106) {
            // Subtle image mountain + sun preview for Gallery picker
            fillPaint.setColor(0x558CA4C4);
            pathTmp.reset();
            pathTmp.moveTo(rTmp3.left + rTmp3.width() * 0.14f, rTmp3.bottom);
            pathTmp.lineTo(rTmp3.left + rTmp3.width() * 0.42f, rTmp3.top + rTmp3.height() * 0.34f);
            pathTmp.lineTo(rTmp3.left + rTmp3.width() * 0.66f, rTmp3.bottom);
            pathTmp.close();
            c.drawPath(pathTmp, fillPaint);
            fillPaint.setColor(0x88B8D0EC);
            c.drawCircle(rTmp3.right - rTmp3.width() * 0.24f, rTmp3.top + rTmp3.height() * 0.34f, rTmp3.height() * 0.14f, fillPaint);
        } else if (id != 100) {
            fillPaint.setColor(cBot);
            pathTmp.reset();
            pathTmp.moveTo(rTmp3.left + rTmp3.width() * 0.38f, rTmp3.top);
            pathTmp.lineTo(rTmp3.right, rTmp3.top);
            pathTmp.lineTo(rTmp3.right, rTmp3.bottom);
            pathTmp.lineTo(rTmp3.left + rTmp3.width() * 0.08f, rTmp3.bottom);
            pathTmp.close();
            c.drawPath(pathTmp, fillPaint);
            fillPaint.setColor(accent);
            c.drawRect(rTmp3.left, rTmp3.bottom - Math.max(2.5f, r.height() * 0.038f), rTmp3.right, rTmp3.bottom, fillPaint);
        }
        c.restore();

        strokePaint.setShader(null);
        strokePaint.setColor(0x22FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1f, 1.0f * sc));
        c.drawRoundRect(rTmp3, pRad, pRad, strokePaint);

        // Selected luminous cyan border + active indicator dot
        strokePaint.setColor(selected ? 0xFF38B6FF : 0x30FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.1f, (selected ? 2.2f : 1.1f) * sc));
        c.drawRoundRect(r, rad, rad, strokePaint);
        if (selected) {
            float dotR = Math.max(3.5f, r.height() * 0.052f);
            fillPaint.setColor(0xFF38B6FF);
            c.drawCircle(rTmp3.right - dotR * 2.0f, rTmp3.top + dotR * 2.0f, dotR, fillPaint);
        }

        // Crisp label centered in lower footer band
        textPaint.setTypeface(selected ? tfBold : tfRegular);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setColor(selected ? 0xFFFFFFFF : 0xDCE6EEF6);
        float maxSz = Math.min(r.height() * 0.185f, r.width() * 0.135f);
        textPaint.setTextSize(maxSz);
        CharSequence ell = TextUtils.ellipsize(label, textPaint, Math.max(24f, r.width() - pad * 2f), TextUtils.TruncateAt.END);
        canvasDrawCenteredText(c, ell.toString(), r.centerX(), (prevBot + r.bottom) * 0.5f);
        textPaint.setTypeface(tfRegular);
    }

    private void drawTintSwatchChip(Canvas c, RectF r, int swIdx, int bgMode, int solidColor) {
        int cVal = SOLID_SWATCHES[swIdx];
        boolean pictureSkin = isWallpaperSkin();
        boolean sel = pictureSkin ? iState[I_CARD_COLOR] == cVal : (bgMode == 5 && solidColor == cVal) || (bgMode == 0 && swIdx == 0);
        float rad = r.height() * 0.24f;

        fillPaint.setShader(null);
        fillPaint.setColor(sel ? 0x2838B6FF : 0x16FFFFFF);
        c.drawRoundRect(r, rad, rad, fillPaint);

        strokePaint.setShader(null);
        strokePaint.setColor(sel ? 0xFF38B6FF : 0x2EFFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.1f, (sel ? 2.0f : 1.1f) * sc));
        c.drawRoundRect(r, rad, rad, strokePaint);

        // Crisp circular color swatch dot on left
        float dotR = r.height() * 0.27f;
        float dotCx = r.left + r.height() * 0.50f;
        float dotCy = r.centerY();
        fillPaint.setColor(pictureSkin ? CARD_TINTS[swIdx][TINT_INNER] : cVal);
        c.drawCircle(dotCx, dotCy, dotR, fillPaint);
        strokePaint.setColor(sel ? 0xFFFFFFFF : 0x66FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.2f, 1.3f * sc));
        c.drawCircle(dotCx, dotCy, dotR, strokePaint);

        // High-contrast label right of color dot
        float txtLeft = dotCx + dotR + r.height() * 0.22f;
        float availW = Math.max(20f, r.right - txtLeft - r.height() * 0.20f);
        textPaint.setTypeface(sel ? tfBold : tfRegular);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(sel ? 0xFFFFFFFF : 0xDCE6EEF6);
        float maxSz = Math.min(r.height() * 0.34f, availW * 0.165f);
        textPaint.setTextSize(Math.max(11f * sc, maxSz));
        CharSequence ell = TextUtils.ellipsize(SOLID_SWATCH_LABELS[swIdx], textPaint, availW, TextUtils.TruncateAt.END);
        canvasDrawCenteredText(c, ell.toString(), txtLeft, dotCy);
        textPaint.setTypeface(tfRegular);
    }

    private void drawSettingsActionButton(Canvas c, RectF r, int id) {
        float rad = r.height() * 0.22f;
        float padX = r.height() * 0.32f;
        float txtSz = Math.min(r.height() * 0.32f, 22f * sc);

        // 1. Key-value rows: driver side, app pickers, Wi-Fi
        if (id == 201 || (id >= 203 && id <= 208)) {
            String key;
            String val;
            switch (id) {
                case 201: key = "แอปปรับเสียง"; val = strSnap[S_SOUND_APP]; break;
                case 203: key = "แอปแผนที่"; val = strSnap[S_MAP_NAME]; break;
                case 207: key = "ล็อกเสียง"; val = bridge.getLockedVolume() < 0 ? "ปิด" : String.valueOf(bridge.getLockedVolume()); break;
                case 208: {
                    int n = SlideStore.count(getContext());
                    SceneConfig show = SceneConfig.get(getContext());
                    key = "ช่องแผนที่";
                    val = show.map ? "แผนที่" : show.drive ? "รถวิ่ง" : n > 0 ? "สไลด์ " + n + " รูป" : "สไลด์โชว์";
                    break;
                }
                case 205: key = "แบบหน้าจอ"; val = isWallpaperSkin() ? "รูปพื้นหลัง" : "กระจก"; break;
                case 204: key = "ฝั่งคนขับ"; val = iState[I_DRIVER_RIGHT] == 1 ? "ขวา" : "ซ้าย"; break;
                default: key = "Wi-Fi"; val = iState[I_WIFI] < 0 ? "ปิดอยู่" : (iState[I_WIFI] == 0 ? "ไม่ได้ต่อ" : "ต่อแล้ว"); break;
            }

            fillPaint.setShader(null);
            fillPaint.setColor(0x18FFFFFF);
            c.drawRoundRect(r, rad, rad, fillPaint);
            strokePaint.setShader(null);
            strokePaint.setColor(0x32FFFFFF);
            strokePaint.setStrokeWidth(Math.max(1.1f, 1.2f * sc));
            c.drawRoundRect(r, rad, rad, strokePaint);

            // Right chevron >
            float chH = r.height() * 0.16f;
            float chW = chH * 0.58f;
            float chCx = r.right - padX * 0.85f;
            strokePaint.setColor(0xA8DCE6F0);
            strokePaint.setStrokeWidth(Math.max(1.6f, 1.8f * sc));
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setStrokeJoin(Paint.Join.ROUND);
            pathTmp.reset();
            pathTmp.moveTo(chCx - chW, r.centerY() - chH);
            pathTmp.lineTo(chCx + chW * 0.4f, r.centerY());
            pathTmp.lineTo(chCx - chW, r.centerY() + chH);
            c.drawPath(pathTmp, strokePaint);

            textPaint.setTypeface(tfRegular);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xB8C8D4E2);
            textPaint.setTextSize(txtSz * 0.92f);
            float keyW = textPaint.measureText(key);
            canvasDrawCenteredText(c, key, r.left + padX, r.centerY());

            float valRight = chCx - chW - padX * 0.65f;
            float valAvail = Math.max(40f, valRight - (r.left + padX + keyW + padX * 0.7f));
            textPaint.setTextAlign(Paint.Align.RIGHT);
            textPaint.setColor(0xFF72D2FF);
            textPaint.setTextSize(txtSz);
            CharSequence ellVal = TextUtils.ellipsize(val, textPaint, valAvail, TextUtils.TruncateAt.END);
            canvasDrawCenteredText(c, ellVal.toString(), valRight, r.centerY());
            return;
        }

        // 3. Display & System Grid Tiles (300..307) with status pill badges
        String label;
        String badge = null;
        boolean accent = false;
        boolean danger = false;
        switch (id) {
            case 300:
                label = "แก้ไขแถบปุ่ม";
                timeSb.setLength(0);
                timeSb.append(iState[I_DOCK_COUNT]).append('/').append(DOCK_SLOTS);
                badge = timeSb.toString();
                break;
            case 301: label = "อัปเดตอากาศ"; break;
            case 302: label = "นาฬิกา"; accent = (iState[I_CLOCK_24H] == 1); badge = accent ? "24 ชม." : "12 ชม."; break;
            case 303: label = "อุณหภูมิ"; accent = (iState[I_CELSIUS] == 1); badge = accent ? "°C" : "°F"; break;
            case 304: label = "ตั้งเป็นหน้า Home หลัก"; break;
            case 305: label = "สิทธิ์อ่านเพลง/นำทาง"; break;
            case 306: label = "ตั้งค่า Android"; break;
            case 307: label = "คืนปุ่มหลักเริ่มต้น"; danger = true; break;
            default:  label = ""; break;
        }

        fillPaint.setShader(null);
        if (danger) {
            fillPaint.setColor(0x1EE53935);
        } else {
            fillPaint.setColor(accent ? 0x2038B6FF : 0x18FFFFFF);
        }
        c.drawRoundRect(r, rad, rad, fillPaint);

        strokePaint.setShader(null);
        strokePaint.setColor(danger ? 0x68EF5350 : (accent ? 0x8C38B6FF : 0x32FFFFFF));
        strokePaint.setStrokeWidth(Math.max(1.1f, 1.2f * sc));
        c.drawRoundRect(r, rad, rad, strokePaint);

        if (badge != null) {
            float bh = r.height() * 0.50f;
            textPaint.setTypeface(tfBold);
            textPaint.setTextSize(bh * 0.56f);
            float bw = Math.max(bh * 1.45f, textPaint.measureText(badge) + bh * 0.65f);
            float bRight = r.right - padX * 0.75f;
            float bLeft = bRight - bw;
            rTmp3.set(bLeft, r.centerY() - bh * 0.5f, bRight, r.centerY() + bh * 0.5f);
            fillPaint.setColor(accent ? 0x3838B6FF : 0x26FFFFFF);
            c.drawRoundRect(rTmp3, bh * 0.5f, bh * 0.5f, fillPaint);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(accent ? 0xFF72D2FF : 0xE8F0F6FC);
            canvasDrawCenteredText(c, badge, rTmp3.centerX(), rTmp3.centerY());

            textPaint.setTypeface(tfRegular);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFFFFFFF);
            float avail = Math.max(30f, bLeft - (r.left + padX * 0.85f) - 8f * sc);
            float maxTileSz = Math.min(txtSz * 0.96f, avail * 0.175f);
            textPaint.setTextSize(Math.max(11.5f * sc, maxTileSz));
            CharSequence ell = TextUtils.ellipsize(label, textPaint, avail, TextUtils.TruncateAt.END);
            canvasDrawCenteredText(c, ell.toString(), r.left + padX * 0.85f, r.centerY());
        } else {
            textPaint.setTypeface(tfRegular);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(danger ? 0xFFFFB4B2 : 0xFFFFFFFF);
            float avail = Math.max(30f, r.width() - padX * 1.4f);
            float maxTileSz = Math.min(txtSz * 0.96f, avail * 0.135f);
            textPaint.setTextSize(Math.max(11.5f * sc, maxTileSz));
            CharSequence ell = TextUtils.ellipsize(label, textPaint, avail, TextUtils.TruncateAt.END);
            canvasDrawCenteredText(c, ell.toString(), r.centerX(), r.centerY());
        }
    }

    private void drawAppGridContent(Canvas canvas, RectF content) {
        List<SystemBridge.AppEntry> apps = bridge.getInstalledApps();
        int cols = Math.max(1, iState[I_GRID_COLS]);
        int extra = iState[I_PICKER_EXTRA];
        float cellW = content.width() / cols;
        // Use Rust's exact cell height so touch hit-testing and visuals stay 100% aligned across all screens
        float cellH = Math.max(40f, fState[F_GRID_CELL_H]);
        float scrollY = fState[F_OVERLAY_SCROLL];
        int total = apps.size() + extra;

        int firstRow = Math.max(0, (int) (scrollY / cellH) - 1);
        int lastRow = Math.min((total + cols - 1) / cols, (int) ((scrollY + content.height()) / cellH) + 2);

        float padX = cellW * 0.055f;
        float padY = cellH * 0.052f;
        float tileW = cellW - padX * 2f;
        float tileH = cellH - padY * 2f;
        float tileRad = tileH * 0.13f;
        float iconSz = Math.min(tileW * 0.50f, tileH * 0.54f);
        float lblSz = Math.min(tileH * 0.145f, tileW * 0.135f);

        for (int row = firstRow; row < lastRow; row++) {
            for (int col = 0; col < cols; col++) {
                int idx = row * cols + col;
                if (idx >= total) break;
                float cx = content.left + col * cellW;
                float cy = content.top + row * cellH;
                float tx0 = cx + padX;
                float ty0 = cy + padY;
                float tx1 = tx0 + tileW;
                float ty1 = ty0 + tileH;

                // Subtle automotive smoked-glass touch card per app slot
                rTmp3.set(tx0, ty0, tx1, ty1);
                fillPaint.setShader(null);
                fillPaint.setColor((extra > 0 && idx == 0) ? 0x1EE53935 : 0x12FFFFFF);
                canvas.drawRoundRect(rTmp3, tileRad, tileRad, fillPaint);
                strokePaint.setShader(null);
                strokePaint.setColor((extra > 0 && idx == 0) ? 0x55EF5350 : 0x20FFFFFF);
                strokePaint.setStrokeWidth(Math.max(1f, 1.1f * sc));
                canvas.drawRoundRect(rTmp3, tileRad, tileRad, strokePaint);

                float iconTop = ty0 + tileH * 0.13f;
                rTmp2.set(
                        tx0 + (tileW - iconSz) * 0.5f,
                        iconTop,
                        tx0 + (tileW + iconSz) * 0.5f,
                        iconTop + iconSz);

                String lbl;
                if (extra > 0 && idx == 0) {
                    fillPaint.setColor(0x36E53935);
                    canvas.drawRoundRect(rTmp2, iconSz * 0.22f, iconSz * 0.22f, fillPaint);
                    strokePaint.setColor(0xDCEF5350);
                    strokePaint.setStrokeWidth(Math.max(2.0f, iconSz * 0.045f));
                    float xr = iconSz * 0.21f;
                    canvas.drawLine(rTmp2.centerX() - xr, rTmp2.centerY() - xr, rTmp2.centerX() + xr, rTmp2.centerY() + xr, strokePaint);
                    canvas.drawLine(rTmp2.centerX() + xr, rTmp2.centerY() - xr, rTmp2.centerX() - xr, rTmp2.centerY() + xr, strokePaint);
                    lbl = "ลบปุ่มนี้";
                } else if (idx < extra) {
                    String[] button = BUILT_IN_BUTTONS[Math.min(idx, BUILT_IN_BUTTONS.length) - 1];
                    drawBuiltInIcon(canvas, rTmp2, button[0], button[1]);
                    lbl = button[1];
                } else {
                    SystemBridge.AppEntry app = apps.get(idx - extra);
                    lbl = app.label;
                    Bitmap icon = bridge.getAppIcon(app.packageName);
                    if (icon != null && !icon.isRecycled()) {
                        canvas.drawBitmap(icon, null, rTmp2, bmpPaint);
                    } else {
                        drawFallbackAppIcon(canvas, rTmp2, app.label);
                    }
                }

                textPaint.setTypeface(tfRegular);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(0xF2F2F6FA);
                textPaint.setTextSize(lblSz);
                CharSequence ell = TextUtils.ellipsize(lbl, textPaint, Math.max(24f, tileW - 14f * sc), TextUtils.TruncateAt.END);
                canvas.drawText(ell, 0, ell.length(), cx + cellW * 0.5f, ty1 - tileH * 0.11f, textPaint);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Minimalist Volume OSD, Toast, and Neutral Smoked-Glass Buttons
    // -------------------------------------------------------------------------

    /** Transparent, touch-through view above everything else. */
    static final class FloatingLayer extends View {
        private final LauncherView owner;

        FloatingLayer(LauncherView owner) {
            super(owner.getContext());
            this.owner = owner;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            owner.drawFloating(canvas);
        }
    }

    String getMapPackage() {
        return strSnap[S_MAP_APP];
    }

    void attachLayers(MapPane map, FloatingLayer floating) {
        this.mapPane = map;
        this.floatingLayer = floating;
    }

    /** Keeps the map view and the floating layer in step with the frame state just read from Rust. */
    private void syncLayers() {
        if (mapPane == null) return;
        float away = 1f - fState[F_PAGE_SCROLL]; // 0 while Page 2 is fully showing
        boolean visible = iState[I_OVERLAY] == 0 && iState[I_SCREEN_OFF] == 0 && Math.abs(away) < 0.98f;
        mapPane.update(visible, away * (rects[R_VIEWPORT + 2] + 24f * sc), Math.abs(away) < 0.005f, fState[F_BEARING], iState[I_GPS_FIX] == 1 ? fState[F_SPEED] : 0f);
        boolean floatingNow = fState[F_TOAST] > 0f || fState[F_VOLUME_BAR] > 0f;
        if (floatingNow || floatingShown) floatingLayer.invalidate();
        floatingShown = floatingNow;
    }

    private void drawVolumeOsd(Canvas c) {
        float w = 260f * sc;
        float h = 48f * sc;
        float x = mainLeft() + (mainWidth() - w) * 0.5f;
        float y = 20f * sc;
        rTmp.set(x, y, x + w, y + h);
        fillPaint.setColor(0xDC0A0D12);
        c.drawRoundRect(rTmp, 12f * sc, 12f * sc, fillPaint);
        strokePaint.setColor(0x48FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1f, 1.2f * sc));
        c.drawRoundRect(rTmp, 12f * sc, 12f * sc, strokePaint);

        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xFFFFFFFF);
        textPaint.setTextSize(16f * sc);
        canvasDrawCenteredText(c, "เสียง " + iState[I_VOLUME_PCT], x + 18f * sc, rTmp.centerY());

        float bx = x + 92f * sc;
        float bw = w - 112f * sc;
        float barH = 2.0f * sc;
        fillPaint.setColor(0x36FFFFFF);
        c.drawRect(bx, rTmp.centerY() - barH, bx + bw, rTmp.centerY() + barH, fillPaint);
        fillPaint.setColor(0xFF38B6FF);
        c.drawRect(bx, rTmp.centerY() - barH, bx + bw * (iState[I_VOLUME_PCT] / 100f), rTmp.centerY() + barH, fillPaint);
    }

    private void drawToast(Canvas c, String msg, float alpha) {
        textPaint.setTextSize(17f * sc);
        textPaint.setTextAlign(Paint.Align.CENTER);
        float tw = textPaint.measureText(msg) + 46f * sc;
        float th = 42f * sc;
        float cx = mainLeft() + mainWidth() * 0.5f;
        float by = isWallpaperSkin() ? rects[R_MEDIA_CARD + 1] - 40f * sc : getHeight() - 88f * sc;
        rTmp.set(cx - tw * 0.5f, by - th * 0.5f, cx + tw * 0.5f, by + th * 0.5f);

        int a = Math.round(alpha * 228f);
        fillPaint.setColor((a << 24) | 0x0A0D12);
        c.drawRoundRect(rTmp, 10f * sc, 10f * sc, fillPaint);
        strokePaint.setColor((Math.round(alpha * 120f) << 24) | 0xFFFFFF);
        strokePaint.setStrokeWidth(Math.max(1f, 1.2f * sc));
        c.drawRoundRect(rTmp, 10f * sc, 10f * sc, strokePaint);

        textPaint.setColor((a << 24) | 0xFFFFFF);
        canvasDrawCenteredText(c, msg, cx, by);
    }

    private void drawGlassButton(Canvas c, RectF r, String label) {
        float rad = r.height() * 0.20f;
        fillPaint.setShader(null);
        fillPaint.setColor(0x3CFFFFFF);
        c.drawRoundRect(r, rad, rad, fillPaint);

        strokePaint.setColor(0xC8FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.1f, 1.2f * sc));
        c.drawRoundRect(r, rad, rad, strokePaint);

        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setColor(0xFFFFFFFF);
        float maxTextSz = Math.min(r.height() * 0.32f, 30f * sc);
        textPaint.setTextSize(maxTextSz);
        float availW = Math.max(20f, r.width() - 24f * sc);
        float measured = textPaint.measureText(label);
        if (measured > availW && measured > 1f) {
            textPaint.setTextSize(Math.max(12f * sc, maxTextSz * (availW / measured)));
        }
        CharSequence ell = TextUtils.ellipsize(label, textPaint, availW, TextUtils.TruncateAt.END);
        canvasDrawCenteredText(c, ell.toString(), r.centerX(), r.centerY());
    }

    private void formatTimeSeconds(int totalSec) {
        timeSb.setLength(0);
        int s = Math.max(0, totalSec);
        int hrs = s / 3600;
        int mins = (s % 3600) / 60;
        int secs = s % 60;
        if (hrs > 0) {
            timeSb.append(hrs).append(':');
            if (mins < 10) timeSb.append('0');
        }
        timeSb.append(mins).append(':');
        if (secs < 10) timeSb.append('0');
        timeSb.append(secs);
    }

    private void canvasDrawCenteredText(Canvas c, String text, float cx, float cy) {
        textPaint.getFontMetrics(fmTmp);
        float baseline = cy - (fmTmp.ascent + fmTmp.descent) * 0.5f;
        c.drawText(text, cx, baseline, textPaint);
    }

    /** Left edge of the area beside the rail. */
    private float mainLeft() {
        return isWallpaperSkin() || iState[I_DRIVER_RIGHT] == 1 ? 0f : rects[R_RAIL + 2];
    }

    private float mainWidth() {
        return isWallpaperSkin() ? getWidth() : getWidth() - rects[R_RAIL + 2];
    }

    private void setRect(RectF dst, int idx) {
        dst.set(rects[idx], rects[idx + 1], rects[idx] + rects[idx + 2], rects[idx + 1] + rects[idx + 3]);
    }
}
