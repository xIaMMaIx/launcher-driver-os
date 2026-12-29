package com.rustcar.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES30;
import android.opengl.GLUtils;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.TextureView;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * The road below the horizon, drawn by the graphics chip on its own thread (assets/scene_ground.glsl).
 * It measures how long a frame takes and lowers its own resolution until the unit keeps up. Without
 * OpenGL ES 3 it stays transparent and the plain ground of {@link SceneView} shows instead.
 */
final class SceneGround extends TextureView implements TextureView.SurfaceTextureListener {
    private static final String TAG = "SceneGround";
    private static final float[] SCALES = {1f, 0.75f, 0.58f, 0.45f};
    private static final double TOO_SLOW_MS = 13.0;
    private static final int MEASURE_FRAMES = 24;

    /** What to draw. Never changed once handed over. */
    static final class Look {
        int shader; // 0 city, 1 sunset, 2 desert, 3 moon; -1 nothing
        Bitmap sky;
        String road, side;
        float[] light = {0.6f, 0.55f, 0.68f}, paving = {2.5f, 1.95f, 1.8f};
        float night = 1f;
        float shiftY; // how far the scene is moved down, see SceneView
    }

    private final Context ctx;
    private HandlerThread thread;
    private Handler gl;
    private volatile boolean busy;
    private volatile Look look;
    private volatile float dist, blur, pan, time;
    private volatile float mapX, mapY, mapScale = 1f; // scene position of the view's corner, scene pixels per view pixel
    private volatile double frameMs;
    private volatile int level;
    private volatile boolean struggling;
    private volatile boolean sharing;

    // GL thread only
    private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
    private EGLContext context = EGL14.EGL_NO_CONTEXT;
    private EGLSurface surface = EGL14.EGL_NO_SURFACE;
    private EGLConfig config;
    private SurfaceTexture target;
    private int viewW, viewH, bufW, bufH;
    private int program, programShader = -1, programTaps;
    private int skyTexture;
    private Bitmap skyLoaded;
    private Look drawn;
    private boolean broken;
    private final Map<String, Integer> textures = new HashMap<>();
    private double sumMs;
    private int counted;

    SceneGround(Context ctx) {
        super(ctx);
        this.ctx = ctx;
        setOpaque(false);
        setSurfaceTextureListener(this);
    }

    void setLook(Look l) {
        look = l;
    }

    void setMapping(float sceneX, float sceneY, float scenePerPixel) {
        mapX = sceneX;
        mapY = sceneY;
        mapScale = scenePerPixel;
    }

    /** Asks for a frame; skipped while the previous one is still being drawn. */
    void frame(double distance, float blur, float pan, long nowMs) {
        Handler h = gl;
        if (h == null || busy) return;
        dist = (float) (distance % 6120.0);
        this.blur = blur;
        this.pan = pan;
        time = (nowMs % 1_000_000L) / 1000f;
        busy = true;
        h.post(() -> {
            try {
                draw();
            } catch (RuntimeException e) {
                Log.w(TAG, "Road switched off", e);
                broken = true;
            } finally {
                busy = false;
            }
        });
    }

    /** While the garage also needs the graphics chip, times say nothing about the road. */
    void setSharing(boolean yes) {
        sharing = yes;
    }

    /** Too slow even at the lowest resolution: draw fewer pictures a second. */
    boolean isStruggling() {
        return struggling;
    }

    /** For the log: milliseconds per frame and the share of the full resolution in use. */
    String stats() {
        return String.format(java.util.Locale.US, "%.1f ms at %.0f%% (%dx%d)", frameMs, SCALES[level] * 100, bufW, bufH);
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
        thread = new HandlerThread("SceneGround", android.os.Process.THREAD_PRIORITY_DISPLAY);
        thread.start();
        gl = new Handler(thread.getLooper());
        busy = false;
        gl.post(() -> {
            target = st;
            viewW = w;
            viewH = h;
            broken = !openGl();
        });
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
        if (gl == null) return;
        gl.post(() -> {
            viewW = w;
            viewH = h;
            if (!broken) broken = !openSurface();
        });
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
        Handler h = gl;
        gl = null;
        if (h == null) return true;
        h.post(() -> {
            closeGl();
            st.release();
        });
        thread.quitSafely();
        return false;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture st) {}

    // ---------------------------------------------------------------- GL thread

    private boolean openGl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] v = new int[2];
        if (!EGL14.eglInitialize(display, v, 0, v, 1)) return false;
        int[] want = {EGL14.EGL_RENDERABLE_TYPE, 0x40 /* EGL_OPENGL_ES3_BIT */, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE};
        EGLConfig[] found = new EGLConfig[1];
        int[] n = new int[1];
        if (!EGL14.eglChooseConfig(display, want, 0, found, 0, 1, n, 0) || n[0] == 0) return false;
        config = found[0];
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE}, 0);
        if (context == null || context == EGL14.EGL_NO_CONTEXT) {
            Log.w(TAG, "No OpenGL ES 3 on this unit");
            return false;
        }
        return openSurface();
    }

    private boolean openSurface() {
        if (surface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            EGL14.eglDestroySurface(display, surface);
            surface = EGL14.EGL_NO_SURFACE;
        }
        bufW = Math.max(1, Math.round(viewW * SCALES[level]));
        bufH = Math.max(1, Math.round(viewH * SCALES[level]));
        target.setDefaultBufferSize(bufW, bufH);
        surface = EGL14.eglCreateWindowSurface(display, config, target, new int[]{EGL14.EGL_NONE}, 0);
        if (surface == null || surface == EGL14.EGL_NO_SURFACE) {
            surface = EGL14.EGL_NO_SURFACE;
            return false;
        }
        sumMs = 0;
        counted = -4; // the first frames also load things
        return EGL14.eglMakeCurrent(display, surface, surface, context);
    }

    private void closeGl() {
        if (display == EGL14.EGL_NO_DISPLAY) return;
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
        if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface);
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context);
        surface = EGL14.EGL_NO_SURFACE;
        context = EGL14.EGL_NO_CONTEXT;
        display = EGL14.EGL_NO_DISPLAY; // shared with the rest of the app, so not terminated
    }

    private void draw() {
        Look l = look;
        if (broken || surface == EGL14.EGL_NO_SURFACE || l == null) return;
        if (l.shader < 0) {
            if (drawn != l) {
                GLES30.glClearColor(0f, 0f, 0f, 0f);
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT);
                EGL14.eglSwapBuffers(display, surface);
                drawn = l;
            }
            return;
        }
        int taps = level < 2 ? 4 : 3;
        if (programShader != l.shader || programTaps != taps) {
            build(l.shader, taps);
            counted = -4;
        }
        if (skyLoaded != l.sky) {
            if (skyTexture != 0) GLES30.glDeleteTextures(1, new int[]{skyTexture}, 0);
            skyTexture = upload(l.sky, true);
            skyLoaded = l.sky;
        }
        long start = System.nanoTime();
        int[] tex = {skyTexture, texture(l.road), texture(l.road + "-n"), texture(l.side), texture(l.side + "-n")};
        GLES30.glUseProgram(program);
        for (int i = 0; i < tex.length; i++) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + i);
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[i]);
        }
        GLES30.glViewport(0, 0, bufW, bufH);
        float kx = mapScale * viewW / bufW, ky = mapScale * viewH / bufH;
        GLES30.glUniform4f(at("map"), mapX, mapY + viewH * mapScale, kx, ky);
        GLES30.glUniform1f(at("D"), dist);
        GLES30.glUniform1f(at("blur"), blur);
        GLES30.glUniform1f(at("pan"), pan);
        GLES30.glUniform1f(at("OY"), l.shiftY);
        GLES30.glUniform1f(at("T"), time);
        GLES30.glUniform3fv(at("AM"), 1, l.light, 0);
        GLES30.glUniform3fv(at("PV"), 1, l.paving, 0);
        GLES30.glUniform1f(at("NT"), l.night);
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3);
        GLES30.glFinish(); // so that the measured time includes the drawing itself
        double ms = (System.nanoTime() - start) / 1e6;
        EGL14.eglSwapBuffers(display, surface);
        drawn = l;
        measure(ms);
    }

    private void measure(double ms) {
        if (sharing) {
            sumMs = 0;
            counted = -4;
            return;
        }
        if (++counted <= 0) return;
        sumMs += ms;
        if (counted < MEASURE_FRAMES) return;
        frameMs = sumMs / counted;
        sumMs = 0;
        counted = 0;
        if (frameMs > TOO_SLOW_MS && level == SCALES.length - 1) struggling = true;
        if (frameMs > TOO_SLOW_MS && level < SCALES.length - 1) {
            // Never back up: jumping between two sharpnesses looks worse than the lower one
            level++;
            Log.i(TAG, String.format(java.util.Locale.US, "%.1f ms per frame, going down to %.0f%%", frameMs, SCALES[level] * 100));
            if (!openSurface()) broken = true;
        }
    }

    private int at(String name) {
        return GLES30.glGetUniformLocation(program, name);
    }

    private void build(int shader, int taps) {
        if (program != 0) GLES30.glDeleteProgram(program);
        int vs = compile(GLES30.GL_VERTEX_SHADER, "#version 300 es\nvoid main(){vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2);"
                + "gl_Position=vec4(p*2.-1.,0,1);}");
        int fs = compile(GLES30.GL_FRAGMENT_SHADER, "#version 300 es\n#define S " + shader + "\n#define TAPS " + taps + "\n" + source());
        program = GLES30.glCreateProgram();
        GLES30.glAttachShader(program, vs);
        GLES30.glAttachShader(program, fs);
        GLES30.glLinkProgram(program);
        GLES30.glDeleteShader(vs);
        GLES30.glDeleteShader(fs);
        int[] ok = new int[1];
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new IllegalStateException(GLES30.glGetProgramInfoLog(program));
        GLES30.glUseProgram(program);
        String[] samplers = {"sky", "A", "An", "B", "Bn"};
        for (int i = 0; i < samplers.length; i++) GLES30.glUniform1i(at(samplers[i]), i);
        // The camera the vehicles were rendered with, looking along (6.6, -1.4, -6.3)
        float[] f = unit(6.6f, -1.4f, -6.3f), r = unit(-f[2], 0f, f[0]);
        float[] u = {r[1] * f[2] - r[2] * f[1], r[2] * f[0] - r[0] * f[2], r[0] * f[1] - r[1] * f[0]};
        GLES30.glUniform3fv(at("F"), 1, f, 0);
        GLES30.glUniform3fv(at("R"), 1, r, 0);
        GLES30.glUniform3fv(at("U"), 1, u, 0);
        programShader = shader;
        programTaps = taps;
    }

    private static float[] unit(float x, float y, float z) {
        float l = (float) Math.sqrt(x * x + y * y + z * z);
        return new float[]{x / l, y / l, z / l};
    }

    private static int compile(int type, String code) {
        int s = GLES30.glCreateShader(type);
        GLES30.glShaderSource(s, code);
        GLES30.glCompileShader(s);
        int[] ok = new int[1];
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) throw new IllegalStateException(GLES30.glGetShaderInfoLog(s));
        return s;
    }

    private String source() {
        try (InputStream in = ctx.getAssets().open("scene_ground.glsl")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private int texture(String name) {
        Integer t = textures.get(name);
        if (t != null) return t;
        try (InputStream in = ctx.getAssets().open("scene_g-" + name + ".jpg")) {
            Bitmap b = BitmapFactory.decodeStream(in);
            int id = upload(b, false);
            b.recycle();
            textures.put(name, id);
            return id;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int upload(Bitmap b, boolean sky) {
        int[] id = new int[1];
        GLES30.glGenTextures(1, id, 0);
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0);
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id[0]);
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, b, 0);
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR);
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR);
        if (sky) {
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_MIRRORED_REPEAT);
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE);
        } else if (String.valueOf(GLES30.glGetString(GLES30.GL_EXTENSIONS)).contains("texture_filter_anisotropic")) {
            GLES30.glTexParameterf(GLES30.GL_TEXTURE_2D, 0x84FE /* TEXTURE_MAX_ANISOTROPY_EXT */, 4f);
        }
        return id[0];
    }
}
