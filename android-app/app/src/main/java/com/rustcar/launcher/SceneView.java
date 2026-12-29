package com.rustcar.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.util.Log;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewGroup;

import java.io.IOException;
import java.io.InputStream;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A vehicle driving through a scene at the car's own speed, with a speedometer. While the car stands
 * still the vehicle waits in a garage instead ({@link GarageView}). The scene has three layers: the sky,
 * the road ({@link SceneGround}) and everything in front of it. The vehicles are pictures rendered
 * beforehand by one fixed camera, and everything else is projected with that camera, so no 3D model
 * is drawn here. Coordinates are those of the 1200 x 1047 pictures, "scene pixels".
 */
final class SceneView extends ViewGroup implements Choreographer.FrameCallback {
    private static final int W = 1200, H = 1047;
    private static final float TAU = (float) (Math.PI * 2);
    private static final float[] VP = {2.24834f, 0.40943f, 0.7157f, 0.71499f, 0f, 3.68888f, -0.15182f, -0.15166f,
            2.3554f, -0.39082f, -0.68317f, -0.68249f, 0f, -3.50443f, 9.18429f, 9.37501f};
    private static final float[] DEMO_KMH = {0, 45, 82, 110, 64, 30, 96};
    private static final int WHEEL_FRAMES = 8;
    static final int SHEENS = 16;
    private static final float SHEEN_FROM = 13f, SHEEN_SPAN = 26f; // metres ahead of the car the lamp is in the first picture

    // Parked after standing this long; leaves only for a speed that GPS noise does not reach
    private static final float STILL_KMH = 3f, MOVING_KMH = 5f, SURELY_MOVING_KMH = 10f;
    private static final long PARK_AFTER_MS = 6000L, LEAVE_AFTER_MS = 1200L, GARAGE_PREVIEW_MS = 9000L;
    private static final float TURN_PER_SECOND = GarageView.FRAMES / 24f;
    private static final float TURN_PER_WIDTH = GarageView.FRAMES * 0.6f; // for a finger crossing the whole card
    private static final long TURN_AGAIN_MS = 2500L;

    /** Where a vehicle's pictures go, and its shape for the wind to follow. */
    private static final class Shape {
        final int x, y, wheelX, wheelY;
        final float wheelStep; // metres per wheel picture
        final float halfWidth;
        final float[] profile; // z, height, z, height ... from the front

        Shape(int x, int y, int wheelX, int wheelY, float radius, int spokes, float halfWidth, float... profile) {
            this.x = x;
            this.y = y;
            this.wheelX = wheelX;
            this.wheelY = wheelY;
            wheelStep = spokes == 0 ? 0f : TAU / spokes * radius / WHEEL_FRAMES;
            this.halfWidth = halfWidth;
            this.profile = profile;
        }
    }

    private static Shape shapeOf(String vehicle) {
        switch (vehicle) {
            case "gt4": return new Shape(184, 428, 241, 559, 0.345f, 6, 1f,
                    3.2f, .4f, 2.2f, .64f, .8f, .96f, 0f, 1.32f, -.8f, 1.3f, -2f, 1.15f, -4f, .8f);
            case "mirage": return new Shape(221, 336, 225, 567, 0.31f, 8, 0.9f,
                    3.2f, .5f, 2f, .82f, 1f, 1.12f, .1f, 1.58f, -1.5f, 1.58f, -2.1f, 1.35f, -4f, .9f);
            case "compass": return new Shape(207, 351, 232, 552, 0.37f, 5, 1f,
                    3.2f, .55f, 2.3f, .85f, 1.3f, 1.18f, .3f, 1.66f, -1.6f, 1.72f, -2.3f, 1.45f, -4f, 1f);
            case "bike": return new Shape(364, 342, 364, 492, 0.48f, 5, .4f,
                    3.6f, .9f, 2f, 1.25f, .5f, 1.85f, -.6f, 1.7f, -1.2f, 1.3f, -2f, 1.1f, -4f, .9f);
            case "scifi": return new Shape(293, 386, 293, 412, 0.66f, 30, .5f,
                    3f, .7f, 2.1f, 1.25f, 1f, 1.6f, 0f, 1.45f, -1f, 1.35f, -2.1f, 1.3f, -4f, .9f);
            default: return new Shape(151, 450, 158, 544, 0.4f, 5, 1.12f,
                    3.2f, .35f, 2.2f, .62f, 1.2f, .85f, .1f, 1.2f, -1f, 1.18f, -2.2f, .92f, -4f, .7f);
        }
    }

    /** An effect that rests for a random while, then fades in and out, never the same twice. */
    private static final class Burst {
        private static final Random RANDOM = new Random();
        final float minGap, maxGap, minLength, maxLength;
        double at;
        float length = 1f, progress;
        int seed;

        Burst(float minGap, float maxGap, float minLength, float maxLength) {
            this.minGap = minGap;
            this.maxGap = maxGap;
            this.minLength = minLength;
            this.maxLength = maxLength;
        }

        void start(double now) {
            at = now;
            length = between(minLength, maxLength);
            seed = RANDOM.nextInt(900);
        }

        /** 0 while resting, up to 1. */
        float strength(double now) {
            if (now > at + length) {
                start(now);
                at += between(minGap, maxGap);
            }
            progress = (float) ((now - at) / length);
            if (progress <= 0f || progress >= 1f) return 0f;
            float q = Math.min(1f, Math.min(progress / 0.28f, (1f - progress) / 0.38f));
            return q * q * (3f - 2f * q);
        }

        private static float between(float a, float b) {
            return a + RANDOM.nextFloat() * (b - a);
        }
    }

    private final SceneConfig config;
    private final SceneGround ground;
    private final Layer back, front, gauge;
    private final GarageView garage;
    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private final Burst wind = new Burst(5, 14, 2.6f, 4.6f), warp = new Burst(5, 13, 2.4f, 4.2f),
            lights = new Burst(4, 12, 1.4f, 2.8f), meteor = new Burst(4, 13, .9f, .9f);

    // The current look; the strings say what has been asked for, the pictures follow from the loader
    private String scene = "", vehicle = "", paintName = "", dialType = "";
    private String shownScene = "", shownVehicle = "";
    private Shape shape = shapeOf("concept");
    private Bitmap sky, body, wheels, sheen;
    private float night = 1f;
    private Dial dial;
    private float dialRadius;
    private Bitmap ownPicture; // the driver's picture, kept while it is being placed
    private String ownPictureId = "";
    private String ownPlace = ""; // where ScenePhoto had it when it was drawn last

    private boolean running, demo, released;
    private float targetKmh, kmh;
    private boolean parked = true;
    private long unsettledSince, garagePreviewUntil;
    private float garageFade; // 0 on the road, 1 in the garage
    private float turn, turnSpeed; // in pictures of the clip
    private boolean turning; // by a finger
    private float touchX;
    private long touchedMs;
    private VelocityTracker velocity;
    private double dist;
    private float wheelFrame;
    private long now, lastFrameNs, drawnNs, loggedMs;
    private int frames;
    private float shiftY = 180f;
    private float viewScale = 1f, offsetX, offsetY; // scene pixels -> view pixels

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint add = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Path path = new Path();
    private final Matrix matrix = new Matrix();
    private final Rect src = new Rect();
    private final RectF dst = new RectF();
    private final float[] p = new float[3], p2 = new float[3], p3 = new float[3], p4 = new float[3];
    private Bitmap softDot, poolGlow, poolShadow, star, lampGlow, streak, windBlue, windWarm;

    private static final int BACK = 0, FRONT = 1, GAUGE = 2;

    private final class Layer extends View {
        private final int kind;

        Layer(Context ctx, int kind) {
            super(ctx);
            this.kind = kind;
        }

        @Override
        protected void onDraw(Canvas c) {
            if (kind == GAUGE) {
                float at = dialRadius * 1.19f;
                if (dial != null && (sky != null || garageFade > 0f)) dial.draw(c, at, at, kmh, now);
                return;
            }
            if (sky == null) return;
            c.save();
            c.translate(offsetX, offsetY);
            c.scale(viewScale, viewScale);
            if (kind == FRONT) drawFront(c);
            else drawBack(c);
            c.restore();
        }
    }

    private static final float HIDDEN = 0.004f; // rounds to nothing, but the view still gets its surface

    SceneView(Context ctx) {
        super(ctx);
        config = SceneConfig.get(ctx);
        back = new Layer(ctx, BACK);
        ground = new SceneGround(ctx);
        front = new Layer(ctx, FRONT);
        garage = new GarageView(ctx);
        garage.setAlpha(HIDDEN);
        gauge = new Layer(ctx, GAUGE);
        addView(back);
        addView(ground);
        addView(front);
        addView(garage);
        addView(gauge);
        add.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.ADD));
        double t = SystemClock.uptimeMillis() / 1000.0;
        for (Burst b : new Burst[]{wind, warp, lights, meteor}) {
            b.start(t);
            b.at += 0.5 + Math.random() * 3;
        }
        makeSprites();
        applyConfig();
    }

    // ---------------------------------------------------------------- control

    void setRunning(boolean run) {
        if (run == running || released) return;
        running = run;
        lastFrameNs = 0L;
        Choreographer.getInstance().removeFrameCallback(this);
        if (run) Choreographer.getInstance().postFrameCallback(this);
        else garage.setActive(false);
    }

    /**
     * Development builds only: "adb shell setprop log.tag.SceneTest DEBUG" before the app starts makes
     * it behave as if it were offline and driving. Lasts until the device restarts.
     */
    static boolean isTest(Context ctx) {
        return (ctx.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
                && Log.isLoggable("SceneTest", Log.DEBUG);
    }

    void setSpeed(float kmh) {
        targetKmh = Math.max(0f, kmh);
    }

    /** Drives by itself, for the preview in the settings. */
    void setDemo() {
        demo = true;
        kmh = 60f;
    }

    /** Shows the garage for a moment although the preview is driving. */
    void previewGarage() {
        garagePreviewUntil = now + GARAGE_PREVIEW_MS;
    }

    /** Shows the effects of the scene right away, so a choice can be seen. */
    void showEffects() {
        garagePreviewUntil = 0L;
        if (demo) kmh = Math.max(kmh, 45f);
        double t = now / 1000.0;
        wind.start(t);
        warp.start(t);
    }

    void release() {
        setRunning(false);
        released = true;
        loader.shutdownNow();
    }

    /** Takes over what changed in {@link SceneConfig}. */
    void applyConfig() {
        if (released) return;
        if (!config.vehicle.equals(vehicle) || !config.paint.equals(paintName)) {
            vehicle = config.vehicle;
            paintName = config.paint;
            String v = vehicle, asset = SceneConfig.bodyAsset(v, paintName);
            garage.setVehicle(SceneConfig.garageAsset(v), config.paintColor());
            loader.execute(() -> {
                Bitmap b = asset(asset), w = asset(SceneConfig.wheelsAsset(v)), light = asset(SceneConfig.sheenAsset(v));
                post(() -> {
                    if (released || !asset.equals(SceneConfig.bodyAsset(vehicle, paintName))) return;
                    body = b;
                    wheels = w;
                    sheen = light;
                    shape = shapeOf(v);
                    shownVehicle = v;
                });
            });
        }
        if (!config.scene.equals(scene)) {
            scene = config.scene;
            String s = scene;
            ScenePhoto own = config.photo(s);
            loader.execute(() -> {
                Bitmap picture = own != null ? own.read() : null;
                Bitmap b = own == null ? asset(SceneConfig.skyAsset(getContext(), s)) : null;
                post(() -> {
                    if (released || !s.equals(scene)) return;
                    ownPicture = picture;
                    ownPictureId = picture != null ? s : "";
                    if (picture != null) placeOwnPicture();
                    else if (b != null) showSky(s, b, null);
                });
            });
        } else if (ownPicture() != null && !config.photo(scene).serialize().equals(ownPlace)) {
            placeOwnPicture(); // moved in the settings
        }
        if (!config.dial.equals(dialType)) {
            dialType = config.dial;
            makeDial();
        }
        invalidateLayers();
    }

    /** The driver's picture on show, or null. */
    Bitmap ownPicture() {
        return ownPictureId.equals(config.scene) ? ownPicture : null;
    }

    float scenePixelsPerPixel() {
        return 1f / viewScale;
    }

    /** Shows the driver's picture where {@link ScenePhoto} says. */
    void placeOwnPicture() {
        ScenePhoto own = config.photo(ownPictureId);
        if (own == null || ownPicture == null) return;
        ScenePhoto.Sky s = own.compose(ownPicture);
        ownPlace = own.serialize(); // after composing, which may correct it
        showSky(own.id, s.bitmap, s);
    }

    private void showSky(String id, Bitmap b, ScenePhoto.Sky own) {
        sky = b;
        shownScene = id;
        SceneGround.Look look = new SceneGround.Look();
        look.sky = b;
        look.road = "road";
        look.side = "sand";
        switch (id) {
            case "sunset": look.shader = 1; break;
            case "milky": look.shader = 2; break;
            case "nebula":
                look.shader = 3;
                look.road = look.side = "moon";
                break;
            case "orbit": look.shader = -1; break;
            default: look.side = "road"; break;
        }
        if (look.shader == 0 && own == null && !SceneConfig.skyAsset(getContext(), id).contains("_own_")) {
            look.light = new float[]{0.5f, 0.45f, 0.42f}; // the night photo is darker than the sunset one
            look.paving = new float[]{2.3f, 1.95f, 1.7f};
        }
        if (own != null) {
            look.light = own.light;
            look.paving = own.paving;
            look.night = own.night;
        }
        night = look.night;
        float shift = id.equals("orbit") ? 70f : look.shader == 0 ? 180f : 130f;
        look.shiftY = shift;
        ground.setLook(look);
        if (shift != shiftY) {
            shiftY = shift;
            place();
        }
        invalidateLayers();
    }

    private boolean isCity() {
        return !shownScene.equals("milky") && !shownScene.equals("sunset") && !shownScene.equals("orbit") && !shownScene.equals("nebula");
    }

    private void invalidateLayers() {
        if (garageFade < 1f) {
            back.invalidate();
            front.invalidate();
        }
        gauge.invalidate();
    }

    private Bitmap asset(String name) {
        try (InputStream in = getContext().getAssets().open(name)) {
            return BitmapFactory.decodeStream(in);
        } catch (IOException e) {
            Log.w("SceneView", "Missing " + name, e);
            return null;
        }
    }

    // ---------------------------------------------------------------- layout and time

    @Override
    protected void onMeasure(int ws, int hs) {
        setMeasuredDimension(MeasureSpec.getSize(ws), MeasureSpec.getSize(hs));
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        place();
    }

    private void place() {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        viewScale = Math.max(w / (float) W, h / (float) H);
        offsetX = (w - W * viewScale) * 0.5f;
        // A wide card loses sky rather than the front of the car
        offsetY = (h - H * viewScale) * 0.85f;
        layoutChild(back, 0, w, h);
        layoutChild(front, 0, w, h);
        layoutChild(garage, 0, w, h);
        layoutChild(gauge, 0, w, h);
        garage.setMapping(-offsetX / (W * viewScale), -offsetY / (H * viewScale), w / (W * viewScale), h / (H * viewScale));
        int top = Math.max(0, Math.min(h - 1, (int) Math.floor(offsetY + (shiftY + 222f) * viewScale)));
        layoutChild(ground, top, w, h);
        ground.setMapping(-offsetX / viewScale, (top - offsetY) / viewScale, 1f / viewScale);
        float radius = Math.min(w / (float) W, h / (float) H) * 158f;
        if (Math.abs(radius - dialRadius) > 0.5f) {
            dialRadius = radius;
            makeDial();
        }
    }

    private static void layoutChild(View v, int top, int w, int bottom) {
        v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(bottom - top, MeasureSpec.EXACTLY));
        v.layout(0, top, w, bottom);
    }

    private void makeDial() {
        dial = dialRadius > 1f ? new Dial(getContext(), dialType, dialRadius) : null;
    }

    @Override
    public void doFrame(long ns) {
        if (!running) return;
        Choreographer.getInstance().postFrameCallback(this);
        // Standing still, only lights and water move; and nobody needs more than 60 pictures a second
        long pause = ground.isStruggling() || kmh < 0.5f && targetKmh < 0.5f && !demo && !turning && garageFade % 1f == 0f && turnSpeed <= TURN_PER_SECOND ? 32_000_000L : 15_000_000L;
        if (ns - drawnNs < pause) return;
        drawnNs = ns;
        now = ns / 1_000_000L;
        float dt = lastFrameNs == 0L ? 0f : Math.min(0.1f, (ns - lastFrameNs) / 1e9f);
        lastFrameNs = ns;
        if (demo) {
            float target = DEMO_KMH[(int) (now / 7000L % DEMO_KMH.length)];
            kmh += Math.max(-26f * dt, Math.min(17f * dt, target - kmh));
        } else {
            // GPS reports once a second; glide between the reports
            kmh += (targetKmh - kmh) * Math.min(1f, dt * 2.5f);
            if (Math.abs(targetKmh - kmh) < 0.05f) kmh = targetKmh;
        }
        dist += kmh / 3.6 * dt;
        if (shape.wheelStep > 0f) {
            wheelFrame = (wheelFrame + Math.min(kmh / 3.6f * dt / shape.wheelStep, 2.6f)) % WHEEL_FRAMES;
        }
        garage(dt);
        if (garageFade < 1f) ground.frame(dist, Math.min(0.8f, kmh / 216f * (shownScene.equals("nebula") ? 0.22f : 0.42f)), pan(), now);
        invalidateLayers();
        frames++;
        if (now - loggedMs >= 10_000L) {
            if (loggedMs != 0L && Log.isLoggable("SceneView", Log.DEBUG)) {
                Log.d("SceneView", String.format(java.util.Locale.US, "%.1f fps, road %s",
                        frames * 1000f / (now - loggedMs), ground.stats()));
            }
            loggedMs = now;
            frames = 0;
        }
    }

    // ---------------------------------------------------------------- the garage

    /** Decides between garage and road, and turns the vehicle. */
    private void garage(float dt) {
        float speed = demo ? kmh : targetKmh;
        boolean unsettled = parked ? speed >= MOVING_KMH : speed < STILL_KMH;
        if (!unsettled) unsettledSince = 0L;
        else if (unsettledSince == 0L) unsettledSince = now;
        long wait = !parked ? demo ? 500L : PARK_AFTER_MS : speed >= SURELY_MOVING_KMH ? 0L : LEAVE_AFTER_MS;
        if (unsettled && now - unsettledSince >= wait) {
            parked = !parked;
            unsettledSince = 0L;
        }
        boolean held = demo && (turning || now < garagePreviewUntil || now - touchedMs < TURN_AGAIN_MS * 2 && garageFade > 0f);
        boolean want = config.garage && (parked || held) && !garage.hasFailed();
        garage.setActive(want || garageFade > 0f);
        ground.setSharing(want || garageFade > 0f);
        // Even unseen it would cost the graphics chip time with every picture of the road
        int inUse = want || garageFade > 0f ? VISIBLE : INVISIBLE;
        if (garage.getVisibility() != inUse) garage.setVisibility(inUse);
        float before = garageFade;
        if (want && garage.isReady()) garageFade = Math.min(1f, garageFade + dt / 0.9f);
        else if (!want) garageFade = Math.max(0f, garageFade - dt / 0.7f);
        if (garageFade != before) {
            garage.setAlpha(Math.max(HIDDEN, garageFade * garageFade * (3f - 2f * garageFade)));
            // Nothing of the road can be seen any more
            int road = garageFade < 1f ? VISIBLE : INVISIBLE;
            back.setVisibility(road);
            ground.setVisibility(road);
            front.setVisibility(road);
        }
        if (garageFade <= 0f && !want) return;
        if (garageFade <= 0f) { // comes in as it stood on the road
            turn = turnSpeed = 0f;
            touchedMs = 0L;
        } else if (!turning) {
            // Runs out after a swipe, then goes on by itself
            boolean rest = touchedMs != 0L && now - touchedMs < TURN_AGAIN_MS;
            turnSpeed += ((rest ? 0f : TURN_PER_SECOND) - turnSpeed) * Math.min(1f, dt * (rest ? 2.2f : 1.2f));
            turn = mod(turn + turnSpeed * dt, GarageView.FRAMES);
        }
        garage.show((int) turn);
    }

    /** A finger on the turntable turns the vehicle; the wall above it is left for turning the page. */
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (garageFade < 0.5f || (e.getY() - offsetY) / viewScale < H * 0.33f) return false;
            turning = true;
            velocity = VelocityTracker.obtain();
            turnSpeed = 0f;
            getParent().requestDisallowInterceptTouchEvent(true);
        } else if (!turning) {
            return false;
        }
        velocity.addMovement(e);
        float perPixel = TURN_PER_WIDTH / getWidth();
        if (action == MotionEvent.ACTION_MOVE) {
            turn = mod(turn + (e.getX() - touchX) * perPixel, GarageView.FRAMES);
        }
        touchX = e.getX();
        touchedMs = SystemClock.uptimeMillis();
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            velocity.computeCurrentVelocity(1000);
            float most = GarageView.FRAMES;
            turnSpeed = action == MotionEvent.ACTION_UP ? Math.max(-most, Math.min(most, velocity.getXVelocity() * perPixel)) : 0f;
            velocity.recycle();
            velocity = null;
            turning = false;
        }
        return true;
    }

    // ---------------------------------------------------------------- projection and small helpers

    /** Puts scene position and depth of a point (metres; z ahead, y up) into {@code out}. */
    private boolean project(float x, float y, float z, float[] out) {
        float w = VP[3] * x + VP[7] * y + VP[11] * z + VP[15];
        if (w < 0.6f) return false;
        out[0] = ((VP[0] * x + VP[4] * y + VP[8] * z + VP[12]) / w + 1f) * W * 0.5f;
        out[1] = (1f - (VP[1] * x + VP[5] * y + VP[9] * z + VP[13]) / w) * H * 0.5f + shiftY;
        out[2] = w;
        return true;
    }

    private static float rnd(int n) {
        double x = Math.sin(n * 127.1) * 43758.5453;
        return (float) (x - Math.floor(x));
    }

    private static float mod(double a, double n) {
        return (float) (((a % n) + n) % n);
    }

    private float pan() {
        return sky == null ? 0f : (sky.getWidth() - W) * 0.5f * (1f - (float) Math.cos(dist * 0.0012));
    }

    private void sprite(Canvas c, Bitmap b, float cx, float cy, float rx, float ry, Paint with) {
        dst.set(cx - rx, cy - ry, cx + rx, cy + ry);
        c.drawBitmap(b, null, dst, with);
    }

    /** A round light or shadow lying flat on the road. */
    private void pool(Canvas c, Bitmap b, float z, float rx, float rz, int color, Paint with) {
        if (!project(0f, 0f, z, p) || !project(0.5f, 0f, z, p2) || !project(0f, 0f, z + 0.5f, p3)) return;
        float half = b.getWidth() * 0.5f, ax = (p2[0] - p[0]) * 2f * rx / half, ay = (p2[1] - p[1]) * 2f * rx / half;
        float bx = (p3[0] - p[0]) * 2f * rz / half, by = (p3[1] - p[1]) * 2f * rz / half;
        matrix.setValues(new float[]{ax, bx, p[0] - (ax + bx) * half, ay, by, p[1] - (ay + by) * half, 0f, 0f, 1f});
        with.setColor(color);
        c.drawBitmap(b, matrix, with);
        with.setColor(0xFFFFFFFF);
    }

    /** A streak of light along the road, bright at the front. */
    private void streak(Canvas c, float x, float y, float z, float length, int color, float width) {
        if (!project(x, y, z, p) || !project(x, y, z - length, p2)) return;
        float dx = p2[0] - p[0], dy = p2[1] - p[1], len = (float) Math.hypot(dx, dy);
        if (len < 0.5f) return;
        beam(c, p[0], p[1], dx, dy, len, width * 18f / p[2], color);
    }

    private void beam(Canvas c, float x, float y, float dx, float dy, float len, float width, int color) {
        matrix.setScale(len / streak.getWidth(), width / (streak.getHeight() * 0.5f));
        matrix.postTranslate(0f, -width);
        matrix.postRotate((float) Math.toDegrees(Math.atan2(dy, dx)));
        matrix.postTranslate(x, y);
        paint.setColor(color);
        c.drawBitmap(streak, matrix, paint);
        paint.setColor(0xFFFFFFFF);
    }

    // ---------------------------------------------------------------- the layer behind the road

    private void drawBack(Canvas c) {
        boolean orbit = shownScene.equals("orbit"), starry = orbit || shownScene.equals("nebula"), milky = shownScene.equals("milky");
        c.drawBitmap(sky, -pan(), 0f, paint);
        if (!orbit) { // only seen until the road is ready, or on units that cannot draw it
            float top = isCity() ? ScenePhoto.H : shiftY + 224f;
            paint.setColor(0xFF0C1018);
            c.drawRect(0f, top, W, H, paint);
            paint.setColor(0xFFFFFFFF);
        }
        if (!starry && !milky) return;
        for (int i = 0; i < (orbit ? 22 : 14); i++) {
            float a = 0.9f * (0.35f + 0.65f * (float) Math.abs(Math.sin(now % 6_000_000L / 900.0 * (0.5 + rnd(i)) + i)));
            float r = 7f + rnd(i + 51) * (orbit ? 17f : 9f);
            paint.setAlpha(Math.round(255 * a));
            sprite(c, star, rnd(i + 11) * W, rnd(i + 31) * (orbit ? H * 0.62f : milky ? 270f : 170f), r, r, paint);
        }
        paint.setAlpha(255);
        float a = meteor.strength(now / 1000.0);
        if (a > 0f) {
            float x = 250f + rnd(meteor.seed) * 900f - 420f * meteor.progress;
            float y = 20f + rnd(meteor.seed + 7) * (orbit ? 270f : 135f) + 170f * meteor.progress;
            beam(c, x, y, 190f, -77f, 205f, 5f, Math.round(255 * a) << 24 | 0xFFFFFF);
        }
    }

    // ---------------------------------------------------------------- the layer in front

    private void drawFront(Canvas c) {
        double t = now / 1000.0;
        boolean orbit = shownScene.equals("orbit"), starry = orbit || shownScene.equals("nebula");
        float fast = Math.min(1f, kmh / 110f);
        if (isCity()) lamps(c);
        if (orbit) lightRoad(c);
        if (starry && config.effects) {
            float a = warp.strength(t);
            if (a > 0f) {
                for (int i = 0; i < 150; i++) {
                    int s = warp.seed + i;
                    float x = (i % 2 == 0 ? -1 : 1) * (3.6f + rnd(s) * 26f), y = (orbit ? -7f : 1f) + rnd(s + 300) * (orbit ? 19f : 13f);
                    float z = mod(rnd(s + 600) * 90 - dist * (1.2 + rnd(i) * 1.4) - now % 1_440_000L / 160.0, 90) - 55f;
                    streak(c, x, y, z, 0.4f + (2f + fast * 7f) * a, Math.round(242 * a) << 24 | (i % 4 == 0 ? 0x78C3FF : 0xE1ECFF), 1.5f + rnd(i + 9) * 2.3f);
                }
            }
        }
        if (isCity() && night > 0.3f && config.effects && kmh > 12f) {
            float a = lights.strength(t) * Math.min(1f, kmh / 60f);
            for (int i = 0; i < 9 && a > 0f; i++) {
                int s = lights.seed + i;
                float x = i % 3 == 0 ? -3.2f - rnd(s) * 0.6f : 3.1f + rnd(s) * 0.9f;
                float z = mod(rnd(s + 40) * 60 - dist * 1.1 - now % 1_680_000L / 28.0, 60) - 34f;
                streak(c, x, 0.55f + rnd(s + 80) * 0.35f, z, 7f + fast * 9f, Math.round(216 * a) << 24 | (i % 2 == 0 ? 0xFFECC8 : 0xFF3C32), 2.4f);
            }
        }
        float gust = 0f;
        if (config.effects && !starry && kmh >= 4f) gust = wind.strength(t) * Math.min(1f, kmh / 45f);
        if (gust > 0f) wind(c, gust, false);
        vehicle(c);
        if (gust > 0f) wind(c, gust, true);
    }

    private void lamps(Canvas c) {
        for (int i = 4; i > -4; i--) {
            float z = i * 24f - mod(dist, 24);
            if (!project(6.75f, 0.17f, z, p) || !project(6.75f, 4.15f, z, p2) || !project(5.6f, 4.3f, z, p3) || p[2] < 4f) continue;
            float m = 1f / p[2];
            paint.setColor(0xFF23242B);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(105f * m);
            c.drawLine(p[0], p[1], p2[0], p2[1], paint);
            paint.setStrokeWidth(70f * m);
            path.reset();
            path.moveTo(p2[0], p2[1]);
            path.quadTo(p2[0], p3[1], p3[0], p3[1]);
            c.drawPath(path, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFFFFFFFF);
            if (night < 0.3f) continue;
            float r = 1250f * m;
            paint.setAlpha(Math.round(255 * night));
            sprite(c, lampGlow, p3[0], p3[1], r, r, paint);
            paint.setAlpha(255);
        }
    }

    private boolean addQuad(float x, float half, float z0, float z1) {
        if (!project(x - half, 0f, z0, p) || !project(x + half, 0f, z0, p2) || !project(x + half, 0f, z1, p3) || !project(x - half, 0f, z1, p4)) return false;
        path.moveTo(p[0], p[1]);
        path.lineTo(p2[0], p2[1]);
        path.lineTo(p3[0], p3[1]);
        path.lineTo(p4[0], p4[1]);
        path.close();
        return true;
    }

    /** The glowing lane that vehicles with wheels drive on in orbit. */
    private void lightRoad(Canvas c) {
        final float near = 7.5f;
        path.reset();
        addQuad(0f, 2.7f, -60f, near);
        paint.setColor(0x6B143278);
        c.drawPath(path, paint);
        path.reset();
        for (int i = -14; i < 3; i++) {
            float z = i * 4f - mod(dist, 4);
            addQuad(0f, 2.7f, z, z + 0.12f);
        }
        add.setColor(0x4D50AAFF);
        c.drawPath(path, add);
        float[] widths = {0.34f, 0.16f, 0.05f};
        int[] alphas = {41, 89, 255};
        for (int i = 0; i < 3; i++) {
            path.reset();
            addQuad(-2.7f, widths[i], -60f, near);
            addQuad(2.7f, widths[i], -60f, near);
            add.setColor(alphas[i] << 24 | 0x5ABEFF);
            c.drawPath(path, add);
        }
        add.setColor(0xFFFFFFFF);
        paint.setColor(0xFFFFFFFF);
    }

    /** Colour of the light under the car right now, or 0. */
    private int glowColor() {
        int color = 0;
        for (int i = 0; i < SceneConfig.GLOWS.length; i++) if (SceneConfig.GLOWS[i].equals(config.glow)) color = SceneConfig.GLOW_COLORS[i];
        if (color == 0) return 0;
        float light = 1f;
        switch (config.glowMode) {
            case "breath":
                light = 0.35f + 0.65f * (0.5f + 0.5f * (float) Math.sin(now % 5655L / 900.0));
                break;
            case "cycle":
                color = Dial.hsl(now % 16_200L / 45f, 1f, 0.55f, 255);
                break;
            case "speed": {
                float q = Math.min(1f, kmh / 130f);
                color = Dial.hsl(215f - q * 215f, 1f, 0.55f, 255);
                light = 0.75f + 0.25f * q;
                break;
            }
            default: break;
        }
        return Math.round(255 * light) << 24 | color & 0xFFFFFF;
    }

    private static int fade(int color, float k) {
        return Math.round(Color.alpha(color) * k) << 24 | color & 0xFFFFFF;
    }

    private void vehicle(Canvas c) {
        if (body == null) return;
        float bob = (float) Math.sin(dist * 1.9) * Math.min(1.6f, kmh / 45f);
        float len = shownVehicle.equals("bike") ? 1.9f : shownVehicle.equals("mirage") ? 2.45f : 2.7f, wide = shownVehicle.equals("bike") || shownVehicle.equals("scifi") ? 0.85f : 1.5f;
        int glow = glowColor();
        if (glow != 0) {
            pool(c, poolGlow, 0f, wide * 2.2f, len * 1.55f, glow, paint);
            pool(c, poolGlow, 0f, wide * 1.6f, len * 1.25f, fade(glow, 0.55f), add);
        }
        pool(c, poolShadow, 0f, wide, len, 0xF2000000, paint);
        pool(c, softDot, len + 2.3f, 1.9f, 2.9f, 0x6BEBF3FF, paint);
        c.save();
        c.translate(0f, shiftY);
        c.drawBitmap(body, shape.x, shape.y + bob, paint);
        if (wheels != null && kmh > 0f) {
            int f = (int) wheelFrame % WHEEL_FRAMES;
            wheel(c, f, bob);
            if (kmh > 25f) { // two pictures at once look like a blur
                paint.setAlpha(128);
                wheel(c, (f + 2) % WHEEL_FRAMES, bob);
                paint.setAlpha(255);
            }
        }
        if (isCity() && night > 0.3f) sheen(c, bob);
        c.restore();
    }

    /** The street lamps mirrored in the paint, in step with the lamps that {@link #lamps} draws. */
    private void sheen(Canvas c, float bob) {
        if (sheen == null) return;
        float z = 12f - mod(dist, 24), at = (SHEEN_FROM - z) / SHEEN_SPAN * SHEENS - 0.5f;
        int first = (int) Math.floor(at), h = sheen.getHeight() / SHEENS;
        for (int i = first; i <= first + 1; i++) {
            if (i < 0 || i >= SHEENS) continue;
            src.set(0, i * h, sheen.getWidth(), (i + 1) * h);
            dst.set(shape.x, shape.y + bob, shape.x + body.getWidth(), shape.y + bob + body.getHeight());
            add.setAlpha(Math.round(255 * night * (1f - Math.abs(at - i))));
            c.drawBitmap(sheen, src, dst, add);
        }
        add.setAlpha(255);
    }

    private void wheel(Canvas c, int frame, float bob) {
        int w = wheels.getWidth(), h = wheels.getHeight() / WHEEL_FRAMES;
        src.set(0, frame * h, w, (frame + 1) * h);
        dst.set(shape.wheelX, shape.wheelY + bob, shape.wheelX + w, shape.wheelY + bob + h);
        c.drawBitmap(wheels, src, dst, paint);
    }

    private float roof(float z) {
        float[] f = shape.profile;
        if (z >= f[0]) return f[1];
        for (int i = 2; i < f.length; i += 2) {
            if (z < f[i]) continue;
            float u = (f[i - 2] - z) / (f[i - 2] - f[i]);
            u = u * u * (3f - 2f * u);
            return f[i - 1] + (f[i + 1] - f[i - 1]) * u;
        }
        return f[f.length - 1];
    }

    private static final int WIND_POINTS = 26;
    private final float[] line = new float[WIND_POINTS * 3];
    private final float[] mesh = new float[WIND_POINTS * 4];

    /** Lines of air over the roof and along the sides, curling behind the car. */
    private void wind(Canvas c, float gust, boolean nearSide) {
        float length = 4.5f + Math.min(1f, kmh / 120f) * 4.5f, hw = shape.halfWidth;
        Bitmap look = shownScene.equals("sunset") ? windWarm : windBlue;
        add.setAlpha(Math.round(255 * gust));
        for (int i = 0; i < 26; i++) {
            int kind = i % 13 < 6 ? 0 : i % 13 < 10 ? 1 : 2; // roof, near side, far side
            if ((kind == 2) == nearSide || rnd(i + wind.seed * 3) < 0.25f) continue;
            float u = rnd(i + 3 + wind.seed), v = rnd(i + 23 + wind.seed);
            float head = 8f - mod(rnd(i + 43 + wind.seed) * 21 + dist * (0.62 + 0.2 * u) + now % 18_900_000L / 900.0, 21);
            int n = 0;
            for (int j = 0; j < WIND_POINTS; j++) {
                float z = head - length * j / (WIND_POINTS - 1), behind = Math.max(0f, -2.2f - z);
                float wave = (float) Math.sin(z * 0.95 + i * 1.7 + now % 5_277_000L / 420.0) * Math.min(0.3f, behind * behind * 0.03f);
                float x, y;
                if (kind == 0) {
                    x = (u * 2f - 1f) * hw * 0.72f;
                    y = roof(z) + 0.07f + v * 0.2f + wave;
                } else {
                    float near = Math.max(0f, Math.min(1f, (3.4f - Math.abs(z)) / 1.4f));
                    near = near * near * (3f - 2f * near);
                    x = (kind == 1 ? -1 : 1) * (hw * (0.55f + 0.45f * near) + 0.1f + u * 0.28f + Math.abs(wave));
                    y = 0.35f + v * 0.85f + wave * 0.7f;
                }
                if (!project(x, Math.max(0.05f, y), z, p)) continue;
                line[n * 3] = p[0];
                line[n * 3 + 1] = p[1];
                line[n * 3 + 2] = p[2];
                n++;
            }
            if (n < 4) continue;
            float half = 20f / line[(n / 2) * 3 + 2] * (0.6f + v * 0.8f) * 3.5f;
            for (int j = 0; j < n; j++) {
                int a = Math.max(0, j - 1) * 3, b = Math.min(n - 1, j + 1) * 3;
                float dx = line[b] - line[a], dy = line[b + 1] - line[a + 1], l = Math.max(0.001f, (float) Math.hypot(dx, dy));
                float ox = -dy / l * half, oy = dx / l * half;
                mesh[j * 2] = line[j * 3] + ox;
                mesh[j * 2 + 1] = line[j * 3 + 1] + oy;
                mesh[(n + j) * 2] = line[j * 3] - ox;
                mesh[(n + j) * 2 + 1] = line[j * 3 + 1] - oy;
            }
            c.drawBitmapMesh(look, n - 1, 1, mesh, 0, null, 0, add);
        }
        add.setAlpha(255);
    }

    // ---------------------------------------------------------------- pictures of light, painted once

    private static Bitmap round(int size, Bitmap.Config config, int[] colors, float[] stops) {
        Bitmap b = Bitmap.createBitmap(size, size, config);
        Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
        float r = size * 0.5f;
        q.setShader(new RadialGradient(r, r, r, colors, stops, Shader.TileMode.CLAMP));
        new Canvas(b).drawCircle(r, r, r, q);
        return b;
    }

    private void makeSprites() {
        softDot = round(128, Bitmap.Config.ALPHA_8, new int[]{0xFF000000, 0}, null);
        poolGlow = round(256, Bitmap.Config.ALPHA_8, new int[]{0xF2000000, 0xB0000000, 0x40000000, 0}, new float[]{0f, 0.42f, 0.7f, 1f});
        poolShadow = round(128, Bitmap.Config.ALPHA_8, new int[]{0xFF000000, 0xD7000000, 0}, new float[]{0f, 0.7f, 1f});
        lampGlow = round(128, Bitmap.Config.ARGB_8888, new int[]{0xFFFFECC8, 0x99FFBE64, 0x21FF963C, 0x00FF963C}, new float[]{0f, 0.1f, 0.4f, 1f});
        star = round(48, Bitmap.Config.ARGB_8888, new int[]{0xFFFFFFFF, 0x8CBEDCFF, 0x00BEDCFF}, new float[]{0f, 0.18f, 1f});
        Canvas s = new Canvas(star);
        Paint q = new Paint();
        q.setColor(0xCCEBF4FF);
        s.drawRect(0f, 23.3f, 48f, 24.7f, q);
        s.drawRect(23.3f, 0f, 24.7f, 48f, q);
        streak = Bitmap.createBitmap(64, 8, Bitmap.Config.ALPHA_8);
        int[] px = new int[64 * 8];
        for (int i = 0; i < px.length; i++) {
            float across = Math.abs((i / 64 - 3.5f) / 3.5f);
            px[i] = Math.round(255 * (1f - i % 64 / 63f) * Math.max(0f, 1f - across * across)) << 24;
        }
        Bitmap tmp = Bitmap.createBitmap(px, 64, 8, Bitmap.Config.ARGB_8888);
        new Canvas(streak).drawBitmap(tmp, 0f, 0f, null);
        windBlue = windPicture(0x5AB4FF, 0x8CCDFF, 0xE8F5FF);
        windWarm = windPicture(0xFFBE8C, 0xFFD7B4, 0xFFF6EA);
    }

    /** Lengthwise fading in and out; across it a bright core in two softer ones. */
    private static Bitmap windPicture(int outer, int middle, int core) {
        final int w = 64, h = 28;
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++) {
            float d = Math.abs(y - (h - 1) * 0.5f) / (h * 0.5f) * 7f; // in core widths
            float a = 0.6f * step(1.35f, 0.65f, d), b = 0.13f * step(3.6f, 1.6f, d), o = 0.07f * step(7f, 3.5f, d);
            float sum = Math.max(0.0001f, a + b + o);
            for (int x = 0; x < w; x++) {
                float u = x / (w - 1f), along = u < 0.22f ? u / 0.22f : (1f - u) / 0.78f;
                int color = 0;
                for (int s = 0; s <= 16; s += 8) {
                    color |= Math.round(((core >> s & 255) * a + (middle >> s & 255) * b + (outer >> s & 255) * o) / sum) << s;
                }
                px[y * w + x] = Math.round(255 * Math.min(1f, sum) * along) << 24 | color;
            }
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888);
    }

    private static float step(float zero, float one, float d) {
        float t = Math.max(0f, Math.min(1f, (d - zero) / (one - zero)));
        return t * t * (3f - 2f * t);
    }
}
