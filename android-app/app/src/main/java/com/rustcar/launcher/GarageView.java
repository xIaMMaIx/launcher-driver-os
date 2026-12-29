package com.rustcar.launcher;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLUtils;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;
import android.view.TextureView;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * The parked vehicle on a turntable in a garage. The turn is a clip of {@link #FRAMES} pictures,
 * rendered beforehand, and this view can show any of them, so the vehicle follows a finger both ways.
 * Each picture holds three parts, one above the other: the vehicle with black paint, what white
 * paint adds to it, and how much of the garage still shows. Together they give every body colour.
 */
final class GarageView extends TextureView implements TextureView.SurfaceTextureListener {
    static final int FRAMES = 480;
    /** Size of the garage picture, and the rows of it that the clip covers. */
    private static final int W = 880, H = 768, TOP = 224, ROWS = 544;
    private static final int KEY_EVERY = 8; // each 8th picture can be decoded on its own
    private static final int MAX_AHEAD = 6;
    private static final long STUCK_MS = 120L;
    private static final String TAG = "GarageView";

    private static final String VERTEX = "attribute vec2 a;varying vec2 v;void main(){v=vec2(a.x,1.-a.y);gl_Position=vec4(a*2.-1.,0.,1.);}";
    private static final String FRAGMENT = "#extension GL_OES_EGL_image_external : require\n"
            + "#ifdef GL_FRAGMENT_PRECISION_HIGH\nprecision highp float;\n#else\nprecision mediump float;\n#endif\n"
            + "varying vec2 v;uniform samplerExternalOES clip;uniform sampler2D room;uniform mat4 m;uniform vec4 map;uniform vec3 tint;"
            // Rows of the clip are counted from the top
            + "vec3 part(float x,float row){return texture2D(clip,(m*vec4(x,1.-row/" + (ROWS * 2.5f) + ",0.,1.)).xy).rgb;}"
            + "vec3 light(vec3 c){return pow(c,vec3(2.2))*4.;}"
            + "void main(){vec2 s=map.xy+v*map.zw;float x=clamp(s.x," + (0.5f / W) + "," + (1f - 0.5f / W) + "),y=s.y*" + H + ".-" + TOP + ".;"
            + "vec3 c=light(texture2D(room,s).rgb);"
            + "if(y>0.){float r=clamp(y,.5," + (ROWS - 0.5f) + ");"
            + "c=c*part(min(x*.5," + (0.5f - 0.5f / W) + ")," + (ROWS * 2) + ".+clamp(y*.5,.5," + (ROWS * 0.5f - 0.5f) + ")).r"
            + "+light(part(x,r))+light(part(x,r+" + ROWS + ".))*tint;}"
            + "c*=1.25;c=clamp(c*(2.51*c+.03)/(c*(2.43*c+.59)+.14),0.,1.);gl_FragColor=vec4(pow(c,vec3(1./2.2)),1.);}";

    private final Context ctx;
    private HandlerThread thread;
    private volatile Handler gl;
    private volatile boolean active;
    private volatile int wanted;
    private volatile String readyClip = "";
    private volatile String failedClip = "";
    private volatile float[] tint = {1f, 1f, 1f};
    private volatile float mapX, mapY, mapW = 1f, mapH = 1f;
    private String clip = "";

    // GL thread only
    private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
    private EGLContext context = EGL14.EGL_NO_CONTEXT;
    private EGLSurface surface = EGL14.EGL_NO_SURFACE;
    private EGLConfig config;
    private SurfaceTexture target, pictures;
    private Surface decoded;
    private int viewW, viewH, program;
    private final int[] textures = new int[2];
    private final float[] matrix = new float[16];
    private boolean hasPicture, broken;

    private MediaCodec codec;
    private String openClip = "";
    private List<byte[]> samples;
    private final ArrayDeque<int[]> fed = new ArrayDeque<>(); // picture number, 1 if it is to be shown
    private final ArrayDeque<Integer> path = new ArrayDeque<>(); // pictures to feed next
    private int lastFed = -1, aim = -1;
    private long serial, progressMs;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    private final Runnable pump = this::pump;

    GarageView(Context ctx) {
        super(ctx);
        this.ctx = ctx;
        setOpaque(false);
        setSurfaceTextureListener(this);
    }

    // ---------------------------------------------------------------- main thread

    /** The clip of a vehicle (asset name) and the colour of its paint. */
    void setVehicle(String asset, int color) {
        tint = new float[]{linear(Color.red(color)), linear(Color.green(color)), linear(Color.blue(color))};
        clip = asset;
        Handler h = gl;
        if (h != null) h.post(this::draw);
        restart();
    }

    private static float linear(int c) {
        float v = c / 255f;
        return v <= 0.04045f ? v / 12.92f : (float) Math.pow((v + 0.055f) / 1.055f, 2.4);
    }

    /** The decoder is only held while it is needed; head units have few of them. */
    void setActive(boolean on) {
        if (on == active) return;
        active = on;
        restart();
    }

    private void restart() {
        Handler h = gl;
        String name = clip;
        if (h != null) h.post(() -> {
            if (active && !name.isEmpty()) open(name);
            else closeClip();
        });
    }

    /** Part of the garage picture this view shows, as shares of its width and height. */
    void setMapping(float x, float y, float w, float h) {
        mapX = x;
        mapY = y;
        mapW = w;
        mapH = h;
    }

    void show(int frame) {
        int f = ((frame % FRAMES) + FRAMES) % FRAMES;
        if (f == wanted) return;
        wanted = f;
        Handler h = gl;
        if (h == null) return;
        h.removeCallbacks(pump);
        h.post(pump);
    }

    /** The chosen vehicle has been drawn at least once. */
    boolean isReady() {
        return !clip.isEmpty() && clip.equals(readyClip);
    }

    boolean hasFailed() {
        return clip.equals(failedClip);
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
        thread = new HandlerThread("Garage", android.os.Process.THREAD_PRIORITY_DISPLAY);
        thread.start();
        Handler handler = new Handler(thread.getLooper());
        gl = handler;
        handler.post(() -> {
            target = st;
            viewW = w;
            viewH = h;
            try {
                openGl();
            } catch (RuntimeException e) {
                Log.w(TAG, "No garage on this unit", e);
                broken = true;
            }
        });
        restart();
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
        Handler handler = gl;
        if (handler != null) handler.post(() -> {
            viewW = w;
            viewH = h;
            draw();
        });
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
        Handler h = gl;
        gl = null;
        readyClip = "";
        if (h == null) return true;
        h.post(() -> {
            closeClip();
            closeGl();
            st.release();
        });
        thread.quitSafely();
        return false;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture st) {}

    // ---------------------------------------------------------------- decoding, GL thread

    private void open(String name) {
        if (broken) {
            failedClip = name;
            return;
        }
        if (codec != null && name.equals(openClip)) return;
        closeClip();
        MediaExtractor in = new MediaExtractor();
        try (AssetFileDescriptor file = ctx.getAssets().openFd(name)) {
            in.setDataSource(file.getFileDescriptor(), file.getStartOffset(), file.getLength());
            MediaFormat format = in.getTrackFormat(0);
            in.selectTrack(0);
            samples = new ArrayList<>(FRAMES);
            ByteBuffer buf = ByteBuffer.allocateDirect(1 << 20);
            for (int n; (n = in.readSampleData(buf, 0)) >= 0; in.advance()) {
                byte[] sample = new byte[n];
                buf.position(0);
                buf.get(sample);
                buf.clear();
                samples.add(sample);
            }
            if (samples.size() != FRAMES) throw new IOException(samples.size() + " pictures");
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
            codec.configure(format, decoded, null, 0);
            codec.start();
            openClip = name;
            lastFed = aim = -1;
            progressMs = SystemClock.uptimeMillis();
            pump();
        } catch (IOException | RuntimeException e) {
            fail(name, e);
        } finally {
            in.release();
        }
    }

    private void fail(String name, Exception e) {
        Log.w(TAG, "Cannot show " + name, e);
        failedClip = name;
        closeClip();
    }

    private void closeClip() {
        Handler h = gl;
        if (h != null) h.removeCallbacks(pump);
        fed.clear();
        path.clear();
        samples = null;
        openClip = "";
        if (codec == null) return;
        try {
            codec.stop();
        } catch (IllegalStateException ignored) { // it had already failed
        }
        codec.release();
        codec = null;
    }

    /**
     * Feeds the decoder what leads to the wanted picture and shows it when it comes out. The pictures
     * are handed over in any order, always beginning at one that stands on its own, so the decoder
     * never has to be flushed.
     */
    private void pump() {
        if (codec == null) return;
        try {
            long now = SystemClock.uptimeMillis();
            for (int out; (out = codec.dequeueOutputBuffer(info, 0)) != MediaCodec.INFO_TRY_AGAIN_LATER; ) {
                if (out < 0) continue; // the format, which is known
                int[] f = fed.poll();
                progressMs = now;
                codec.releaseOutputBuffer(out, f != null && f[1] == 1);
            }
            if (path.isEmpty() && wanted != aim) plan(wanted);
            else if (path.isEmpty() && !fed.isEmpty() && fed.size() < MAX_AHEAD && now - progressMs > STUCK_MS) {
                // Some decoders hold pictures back until more arrive
                progressMs = now;
                path.add((lastFed + 1) % FRAMES);
            }
            while (!path.isEmpty() && fed.size() < KEY_EVERY + MAX_AHEAD) {
                int in = codec.dequeueInputBuffer(0);
                if (in < 0) break;
                int f = path.poll();
                byte[] sample = samples.get(f);
                ByteBuffer buf = codec.getInputBuffer(in);
                buf.clear();
                buf.put(sample);
                codec.queueInputBuffer(in, 0, sample.length, serial++ * 50_000L, 0);
                if (fed.isEmpty()) progressMs = now;
                fed.add(new int[]{f, f == aim ? 1 : 0});
                lastFed = f;
            }
        } catch (RuntimeException e) {
            fail(openClip, e);
            return;
        }
        Handler h = gl;
        if (h != null && (!fed.isEmpty() || !path.isEmpty() || wanted != aim)) {
            h.removeCallbacks(pump);
            h.postDelayed(pump, 4L);
        }
    }

    private void plan(int to) {
        aim = to;
        int from = to - to % KEY_EVERY;
        // Going on from the last one is shorter if it is between the key picture and this one
        if (lastFed >= from && lastFed < to) from = lastFed + 1;
        for (int f = from; f <= to; f++) path.add(f);
    }

    // ---------------------------------------------------------------- drawing, GL thread

    private void openGl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] n = new int[2];
        check(EGL14.eglInitialize(display, n, 0, n, 1), "display");
        EGLConfig[] found = new EGLConfig[1];
        check(EGL14.eglChooseConfig(display, new int[]{EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE}, 0, found, 0, 1, n, 0) && n[0] > 0, "config");
        config = found[0];
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        check(context != null && context != EGL14.EGL_NO_CONTEXT, "context");
        surface = EGL14.eglCreateWindowSurface(display, config, target, new int[]{EGL14.EGL_NONE}, 0);
        check(surface != null && surface != EGL14.EGL_NO_SURFACE, "surface");
        check(EGL14.eglMakeCurrent(display, surface, surface, context), "current");

        program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, compile(GLES20.GL_VERTEX_SHADER, VERTEX));
        GLES20.glAttachShader(program, compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT));
        GLES20.glBindAttribLocation(program, 0, "a");
        GLES20.glLinkProgram(program);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, ok, 0);
        check(ok[0] != 0, GLES20.glGetProgramInfoLog(program));
        GLES20.glUseProgram(program);
        ByteBuffer corners = ByteBuffer.allocateDirect(8);
        corners.put(new byte[]{0, 0, 1, 0, 0, 1, 1, 1}).position(0);
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_BYTE, false, 0, corners);
        GLES20.glEnableVertexAttribArray(0);
        this.corners = corners;

        GLES20.glGenTextures(2, textures, 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
        texture(GLES20.GL_TEXTURE_2D, textures[1]);
        try (InputStream in = ctx.getAssets().open("scene_garage.webp")) {
            Bitmap room = BitmapFactory.decodeStream(in);
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, room, 0);
            room.recycle();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        texture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textures[0]);
        GLES20.glUniform1i(at("clip"), 0);
        GLES20.glUniform1i(at("room"), 1);
        pictures = new SurfaceTexture(textures[0]);
        pictures.setOnFrameAvailableListener(st -> {
            if (st != pictures || surface == EGL14.EGL_NO_SURFACE) return;
            st.updateTexImage();
            st.getTransformMatrix(matrix);
            hasPicture = true;
            draw();
            if (codec != null) readyClip = openClip;
        }, gl);
        decoded = new Surface(pictures);
    }

    private ByteBuffer corners; // the driver reads it with every drawing

    private static void texture(int kind, int id) {
        GLES20.glBindTexture(kind, id);
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
    }

    private int at(String name) {
        return GLES20.glGetUniformLocation(program, name);
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new IllegalStateException(what);
    }

    private static int compile(int type, String code) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, code);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        check(ok[0] != 0, GLES20.glGetShaderInfoLog(s));
        return s;
    }

    private void draw() {
        if (!hasPicture || broken || surface == EGL14.EGL_NO_SURFACE) return;
        GLES20.glViewport(0, 0, viewW, viewH);
        GLES20.glUniformMatrix4fv(at("m"), 1, false, matrix, 0);
        GLES20.glUniform4f(at("map"), mapX, mapY, mapW, mapH);
        GLES20.glUniform3fv(at("tint"), 1, tint, 0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        EGL14.eglSwapBuffers(display, surface);
    }

    private void closeGl() {
        if (decoded != null) decoded.release();
        if (pictures != null) pictures.release();
        decoded = null;
        pictures = null;
        hasPicture = false;
        if (display == EGL14.EGL_NO_DISPLAY) return;
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
        if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface);
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context);
        surface = EGL14.EGL_NO_SURFACE;
        context = EGL14.EGL_NO_CONTEXT;
        display = EGL14.EGL_NO_DISPLAY; // shared with the rest of the app, so not terminated
    }
}
