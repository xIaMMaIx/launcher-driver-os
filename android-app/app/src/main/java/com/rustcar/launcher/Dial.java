package com.rustcar.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;

/**
 * The round speedometers. Everything that does not move is painted once into pictures: the face, the
 * same dial fully lit, and the needle. A frame only uncovers part of the lit picture, turns the needle
 * and writes the number, which even slow head units manage. Coordinates: the radius is 100.
 */
final class Dial {
    static final String[] TYPES = {"classic", "sport", "pilot", "digi", "led", "thin", "neon", "gold", "aurora", "crystal", "off"};
    static final String[] NAMES = {"คลาสสิก", "สปอร์ต", "นักบิน", "ดิจิทัล 80s", "แท่งไฟ", "มินิมอล", "นีออน", "ทองหรู",
            "ออโรรา EV", "คริสตัล EV", "ไม่แสดง"};

    private static final float START = 135f, SWEEP = 270f, MAX_KMH = 180f, PAD = 1.12f;
    private static final String UNIT = "กม./ชม.";
    private static final int[] CHROME = {0xFFF7F9FB, 0xFF69727E, 0xFFE8ECF0, 0xFF59616C, 0xFFF2F5F8, 0xFF737C88, 0xFFDFE4EA, 0xFF525B67, 0xFFF7F9FB};
    private static final int[] GOLD = {0xFFFFF0C4, 0xFF8A6426, 0xFFF0CF86, 0xFF6F4C17, 0xFFFFE9B0, 0xFF94702F, 0xFFE7C273, 0xFF6A4A18, 0xFFFFF0C4};
    private static final int[] GUNMETAL = {0xFF6A727C, 0xFF23272D, 0xFF59616B, 0xFF1C2025, 0xFF666F79, 0xFF262B31, 0xFF6A727C};
    private static final String[] SEGMENTS = {"abcdef", "bc", "abged", "abgcd", "fgbc", "afgcd", "afgedc", "abc", "abcdefg", "abcdfg"};

    private final String type;
    private final float r;
    private final Typeface regular, bold, light, serif, condensed;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint pic = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint litPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint number = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF oval = new RectF();
    private Canvas c; // the picture being painted
    private Bitmap face, lit, needle, tip;
    private float numberY;
    private int shown = -1;
    private String shownText = "";

    Dial(Context ctx, String type, float radiusPx) {
        this.type = type;
        r = radiusPx;
        regular = Fonts.regular(ctx);
        bold = Fonts.semiBold(ctx);
        light = Typeface.create("sans-serif-light", Typeface.NORMAL);
        serif = Typeface.create("serif", Typeface.BOLD);
        condensed = Typeface.create("sans-serif-condensed", Typeface.BOLD);
        number.setTextAlign(Paint.Align.CENTER);
        if (!type.equals("off")) build();
    }

    // ---------------------------------------------------------------- one frame

    void draw(Canvas canvas, float cx, float cy, float kmh, long nowMs) {
        if (type.equals("off")) return;
        float q = Math.max(0f, Math.min(1f, kmh / MAX_KMH));
        float full = type.equals("thin") ? 360f : SWEEP, from = type.equals("thin") ? -90f : START;
        float sweep = full * q;
        if (type.equals("led")) sweep = steps(q, 40);
        if (type.equals("digi")) sweep = steps(q, 36);
        if (type.equals("crystal")) sweep = steps(q, 60);
        canvas.save();
        canvas.translate(cx, cy);
        canvas.scale(r / 100f, r / 100f);
        drawPicture(canvas, face, 0f);
        if (lit != null && q > 0f) {
            oval.set(-108f, -108f, 108f, 108f);
            // Half a step early, so round line ends and whole segments show
            float lead = sweep >= 360f ? 0f : 2.2f;
            canvas.drawArc(oval, from - lead, Math.min(360f, sweep + lead), true, litPaint);
        }
        if (type.equals("aurora") && q > 0f) {
            float p = (nowMs % 2250L) / 1500f;
            if (p < 1f) {
                float at = sweep * p, len = Math.min(12f, at);
                stroke(canvas, 88f, START + at - len, len, 0x66FFFFFF, 6f, true);
            }
        }
        if (type.equals("crystal")) {
            pic.setAlpha(Math.round(255 * (0.55f + 0.45f * (float) Math.sin((nowMs % 6912L) / 1100.0))));
            drawPicture(canvas, needle, 0f); // the breathing halo, not a needle
            pic.setAlpha(255);
        } else if (needle != null) {
            drawPicture(canvas, needle, START + SWEEP * q);
        }
        if (tip != null && q > 0f) {
            double a = Math.toRadians(START + SWEEP * q);
            float d = type.equals("aurora") ? 88f : 84f, x = (float) Math.cos(a) * d, y = (float) Math.sin(a) * d;
            oval.set(x - 19f, y - 19f, x + 19f, y + 19f);
            canvas.drawBitmap(tip, null, oval, pic);
        }
        int n = Math.round(Math.max(0f, kmh));
        if (n != shown) {
            shown = n;
            shownText = String.valueOf(n);
        }
        if (type.equals("digi")) {
            for (int glow = 1; glow >= 0; glow--) {
                paint.setColor(glow == 1 ? 0x305AFFA0 : 0xFF6DFFAE);
                paint.setStrokeWidth(glow == 1 ? 10f : 4.1f);
                for (int i = 0; i < shownText.length() && i < 3; i++) {
                    segments(canvas, shownText.charAt(i) - '0', -46f + (3 - Math.min(3, shownText.length()) + i) * 33f);
                }
            }
        } else {
            canvas.drawText(shownText, 0f, numberY, number);
        }
        if (type.equals("classic")) { // the hub lies over the needle
            dot(canvas, 9f, 0xFFC9D0D8);
            dot(canvas, 6.5f, 0xFF8C96A2);
            dot(canvas, 3f, 0xFF3A3F46);
        } else if (type.equals("sport")) {
            dot(canvas, 12f, 0xFFFF2A22);
            dot(canvas, 10.4f, 0xFF0B0C0F);
        } else if (type.equals("pilot")) {
            dot(canvas, 7f, 0xFF2A2E33);
            dot(canvas, 2.5f, 0xFF9AA3AD);
        }
        canvas.restore();
    }

    private static float steps(float q, int n) {
        return q <= 0f ? 0f : ((float) Math.floor(q * (n - 1)) + 0.5f) * SWEEP / (n - 1);
    }

    private void drawPicture(Canvas canvas, Bitmap b, float degrees) {
        float e = 100f * PAD;
        oval.set(-e, -e, e, e);
        if (degrees == 0f) {
            canvas.drawBitmap(b, null, oval, pic);
            return;
        }
        canvas.save();
        canvas.rotate(degrees);
        canvas.drawBitmap(b, null, oval, pic);
        canvas.restore();
    }

    private void dot(Canvas canvas, float radius, int color) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        canvas.drawCircle(0f, 0f, radius, paint);
    }

    // ---------------------------------------------------------------- the pictures

    private Bitmap begin() {
        int size = Math.max(2, Math.round(r * 2f * PAD));
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        c = new Canvas(b);
        c.translate(size * 0.5f, size * 0.5f);
        c.scale(r / 100f, r / 100f);
        return b;
    }

    private void build() {
        face = begin();
        switch (type) {
            case "classic": classic(); break;
            case "sport": sport(); break;
            case "pilot": pilot(); break;
            case "digi": digi(); break;
            case "led": led(); break;
            case "thin": thin(); break;
            case "neon": neon(); break;
            case "gold": gold(); break;
            case "aurora": aurora(); break;
            default: crystal(); break;
        }
        if (lit != null) {
            BitmapShader shader = new BitmapShader(lit, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix m = new Matrix();
            float k = 200f * PAD / lit.getWidth();
            m.setScale(k, k);
            m.postTranslate(-100f * PAD, -100f * PAD);
            shader.setLocalMatrix(m);
            litPaint.setShader(shader);
        }
        c = null;
        clearPaint();
    }

    private void classic() {
        backShadow();
        ringFill(100f, sweepOf(CHROME, null, -126f));
        disc(89f, 0xFF2A231A);
        disc(86.5f, radial(-14f, -20f, 100f, new int[]{0xFFFFFAF0, 0xFFF3E8CB, 0xFFCDB988}, new float[]{0f, 0.65f, 1f}));
        for (int v = 0; v <= 180; v += 5) tick(v, v % 20 == 0 ? 70f : v % 10 == 0 ? 75f : 79f, 83f, v % 20 == 0 ? 2.6f : 1.1f, 0xFF2B2118);
        stroke(c, 83f, START, SWEEP, 0xFF2B2118, 1f, false);
        for (int v = 0; v <= 180; v += 20) numeral(v, 57f, 14.5f, 0xFF2B2118, serif);
        text("km/h", -24f, 10f, 0xFF6A5637, Typeface.create("serif", Typeface.ITALIC));
        fill(0xFF1A1510);
        c.drawRoundRect(-21f, 32f, 21f, 57f, 4f, 4f, paint);
        line(0xFFA08A5C, 1.6f);
        c.drawRoundRect(-21f, 32f, 21f, 57f, 4f, 4f, paint);
        text(UNIT, 68f, 9f, 0xFF4A3B26, regular);
        needle = begin();
        taper(76f, 20f, 3.4f, 0xFFB3201A, 0x99000000, 5f);
        numeralStyle(19f, 0xFFF7E9C6, serif, 44.5f);
    }

    private void sport() {
        backShadow();
        ringFill(100f, sweepOf(GUNMETAL, null, -126f));
        disc(93f, radial(0f, 0f, 95f, new int[]{0xFF23262C, 0xFF101216, 0xFF050608}, new float[]{0f, 0.6f, 1f}));
        stroke(c, 87f, degrees(140), degrees(180) - degrees(140), 0xFFFF2A22, 6f, false);
        for (int v = 0; v <= 180; v += 10) tick(v, v % 20 == 0 ? 73f : 80f, 90f, v % 20 == 0 ? 3.6f : 1.8f, v >= 140 ? 0xFFFFD9D6 : 0xFFFFFFFF);
        paint.setTextSkewX(-0.2f);
        for (int v = 0; v <= 180; v += 20) numeral(v, 59f, 14f, 0xFFFFFFFF, bold);
        paint.setTextSkewX(0f);
        stroke(c, 97f, 0f, 360f, 0x8CFF2A22, 1.2f, false);
        text(UNIT, 72f, 10f, 0xFFAEB6C2, regular);
        needle = begin();
        taper(84f, 16f, 4f, 0xFFFF2A22, 0xF2FF281E, 6f);
        numeralStyle(31f, 0xFFFFFFFF, bold, 47f);
        number.setTextSkewX(-0.2f);
    }

    private void pilot() {
        backShadow();
        ringFill(100f, sweepOf(GUNMETAL, null, -126f));
        for (int i = 0; i < 4; i++) {
            c.save();
            c.rotate(45f + 90f * i);
            c.translate(93f, 0f);
            c.rotate(40f + 57f * i);
            fill(0xFF0E1013);
            c.drawCircle(0f, 0f, 4f, paint);
            line(0xFF8C959F, 1.2f);
            c.drawLine(-3f, 0f, 3f, 0f, paint);
            c.restore();
        }
        disc(86f, radial(0f, 0f, 88f, new int[]{0xFF1B1D1C, 0xFF0A0B0B}, null));
        for (int v = 0; v <= 180; v += 5) tick(v, v % 20 == 0 ? 66f : v % 10 == 0 ? 74f : 78f, 82f, v % 20 == 0 ? 5f : 1.3f, v % 20 == 0 ? 0xFFD8F5B8 : 0xFF9FB08F);
        for (int v = 0; v <= 180; v += 40) numeral(v, 48f, 18f, 0xFFD8F5B8, condensed);
        line(0xFF5D6A55, 1.2f);
        c.drawRect(-23f, 43f, 23f, 67f, paint);
        text(UNIT, 75.5f, 8.5f, 0xFF9FB08F, regular);
        needle = begin();
        fill(0xFFF4F4EE);
        paint.setShadowLayer(5f, 0f, 0f, 0x99000000);
        shape(-18, -2, 12, -2, 20, -5.5f, 66, -3.5f, 80, 0, 66, 3.5f, 20, 5.5f, 12, 2, -18, 2);
        paint.clearShadowLayer();
        paint.setColor(0xFFFF8A1F);
        shape(24, -3, 65, -1.8f, 72, 0, 65, 1.8f, 24, 3);
        numeralStyle(20f, 0xFFFFAB40, condensed, 55f);
    }

    private void digi() {
        backShadow();
        disc(100f, 0xFF2B2F33);
        disc(95f, radial(0f, 0f, 96f, new int[]{0xFF0D1511, 0xFF030605}, null));
        for (int i = 0; i < 36; i++) bar(i, 36, 74f, 89f, 4.6f, 0x175AFFA0);
        line(0x125AFFA0, 4.1f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < 3; i++) segments(c, 8, -46f + i * 33f);
        text("KM/H", 48f, 11f, 0xFF4FD98D, Typeface.create("monospace", Typeface.BOLD));
        lit = begin();
        for (int i = 0; i < 36; i++) {
            int color = i > 27 ? 0xFF463C : i > 19 ? 0xFFBE3C : 0x5AFFA0;
            bar(i, 36, 72f, 91f, 8f, 0x33000000 | color);
            bar(i, 36, 74f, 89f, 4.6f, 0xFF000000 | color);
        }
    }

    private void led() {
        glass();
        for (int i = 0; i < 40; i++) bar(i, 40, 74f, 95f, 4.2f, 0x3396B4DC);
        text(UNIT, 36f, 12f, 0xFFB9C8DD, regular);
        lit = begin();
        for (int i = 0; i < 40; i++) {
            float hue = 195f - Math.max(0, i - 12) / 27f * 195f;
            bar(i, 40, 71f, 98f, 9f, hsl(hue, 1f, 0.6f, 43));
            bar(i, 40, 74f, 95f, 4.2f, hsl(hue, 1f, 0.62f, 255));
        }
        numeralStyle(56f, 0xFFFFFFFF, bold, -3f);
    }

    private void thin() {
        glass();
        stroke(c, 93f, 0f, 360f, 0x52C8D8F0, 1.8f, false);
        text(UNIT, 38f, 12f, 0xFFC3D0E4, regular);
        lit = begin();
        stroke(c, 93f, 0f, 360f, 0xFFFFFFFF, 4.5f, false);
        numeralStyle(66f, 0xFFFFFFFF, light, -5f);
    }

    private void neon() {
        glass();
        stroke(c, 91f, START, SWEEP, 0x29FF3CBE, 5f, true);
        stroke(c, 76f, START, SWEEP, 0x2428E6FF, 5f, true);
        text(UNIT, 34f, 12f, 0xFF7EEEFF, regular);
        lit = begin();
        bloom(91f, 0xFFFF3CBE, null, 5f);
        stroke(c, 91f, START, SWEEP, 0xFFFFD3F1, 1.7f, true);
        bloom(76f, 0xFF28E6FF, null, 5f);
        stroke(c, 76f, START, SWEEP, 0xFFDCFBFF, 1.7f, true);
        numeralStyle(54f, 0xFFFFFFFF, bold, -3f);
        number.setShadowLayer(12f, 0f, 0f, 0xFFFF3CBE);
    }

    private void gold() {
        backShadow();
        ringFill(100f, sweepOf(GOLD, null, -126f));
        disc(90f, 0xFF1A1206);
        disc(88f, radial(0f, 0f, 90f, new int[]{0xFF2C1A30, 0xFF150D1A, 0xFF070409}, new float[]{0f, 0.55f, 1f}));
        c.save();
        path.reset();
        path.addCircle(0f, 0f, 60f, Path.Direction.CW);
        c.clipPath(path);
        line(0x2BF0CD82, 0.6f);
        for (int i = 0; i < 48; i++) {
            double a = i * Math.PI / 24;
            c.drawCircle((float) Math.cos(a) * 30f, (float) Math.sin(a) * 30f, 30f, paint);
        }
        c.restore();
        stroke(c, 60f, 0f, 360f, 0xFFA67F3A, 0.9f, false);
        for (int v = 0; v <= 180; v += 10) tick(v, v % 20 == 0 ? 72f : 80f, 85f, v % 20 == 0 ? 3.2f : 1f, v % 20 == 0 ? 0xFFF6D891 : 0xFFB8914A);
        text(UNIT, 33f, 10f, 0xFFD9B870, regular);
        lit = begin();
        bloom(88f, 0xFFFFBE55, null, 2.6f);
        needle = begin();
        fill(0xFFFFE6AE);
        paint.setShadowLayer(8f, 0f, 0f, 0xFFFFB84A);
        shape(58, -2.6f, 86, -0.5f, 86, 0.5f, 58, 2.6f);
        paint.clearShadowLayer();
        numeralStyle(48f, 0xFFFFFFFF, Typeface.create("serif", Typeface.NORMAL), -2f);
        number.setShader(new LinearGradient(0f, -24f, 0f, 18f, new int[]{0xFFFFF3D0, 0xFFEEC574, 0xFFB17F32}, null, Shader.TileMode.CLAMP));
    }

    private void aurora() {
        glass();
        stroke(c, 88f, START, SWEEP, 0x2496AFE6, 9f, true);
        for (int v = 0; v <= 180; v += 10) tick(v, v % 20 == 0 ? 73f : 75f, 78f, v % 20 == 0 ? 1.6f : 0.8f, 0x80CDDEFF);
        for (int v = 0; v <= 180; v += 60) numeral(v, 62f, 9.5f, 0xA6CDDEFF, regular);
        text(UNIT, 33f, 11f, 0xFFA9BCE0, regular);
        fill(0xFFFFFFFF);
        paint.setShader(new LinearGradient(-26f, 0f, 26f, 0f, new int[]{0, 0xFF6F9BFF, 0}, null, Shader.TileMode.CLAMP));
        c.drawRect(-26f, 46f, 26f, 47.6f, paint);
        lit = begin();
        disc(84f, radial(0f, 0f, 86f, new int[]{0, 0, 0x335A78FF}, new float[]{0f, 0.67f, 1f}));
        Shader sweep = sweepOf(new int[]{0xFF19E3FF, 0xFF2F86FF, 0xFF8A4DFF, 0xFFFF4FB8, 0xFFFF4FB8, 0xFF19E3FF, 0xFF19E3FF},
                new float[]{0f, 0.25f, 0.5f, 0.75f, 0.87f, 0.88f, 1f}, START);
        bloom(88f, 0xFFFFFFFF, sweep, 9f);
        stroke(c, 90.5f, START, SWEEP, 0x8CFFFFFF, 1.3f, true);
        tip = flare(0xFFFFFFFF);
        numeralStyle(64f, 0xFFFFFFFF, light, -3f);
        number.setShader(new LinearGradient(0f, -28f, 0f, 22f, 0xFFFFFFFF, 0xFFB9CCFF, Shader.TileMode.CLAMP));
    }

    private void crystal() {
        glass();
        stroke(c, 98f, 0f, 360f, 0x47C8E6FF, 0.8f, false);
        stroke(c, 63f, 0f, 360f, 0x2EC8E6FF, 0.8f, false);
        for (int i = 0; i < 60; i++) prism(i, 0x21AAC8F0, 0x33DCEBFF, 1f);
        text(UNIT, 33f, 11f, 0xFFB4CDEA, regular);
        lit = begin();
        for (int i = 0; i < 60; i++) {
            float hue = 188f + i / 59f * 70f;
            bar(i, 60, 66f, 97f, 9f, hsl(hue, 1f, 0.65f, 30));
            prism(i, hsl(hue, 0.95f, 0.66f, 242), hsl(hue, 1f, 0.9f, 215), 1.15f);
        }
        needle = begin(); // the halo behind the number
        disc(62f, radial(0f, 0f, 62f, new int[]{0, 0, 0x4250BEFF}, new float[]{0f, 0.48f, 1f}));
        tip = flare(0xFFD2F0FF);
        numeralStyle(60f, 0xFFFFFFFF, light, -3f);
        number.setShader(new LinearGradient(0f, -26f, 0f, 20f, new int[]{0xFFFFFFFF, 0xFFD8F1FF, 0xFF9ED8FF, 0xFFF1FBFF},
                new float[]{0f, 0.5f, 0.52f, 1f}, Shader.TileMode.CLAMP));
    }

    // ---------------------------------------------------------------- brushes

    private static float degrees(float kmh) {
        return START + SWEEP * kmh / MAX_KMH;
    }

    private void clearPaint() {
        paint.setShader(null);
        paint.setAlpha(255);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
    }

    private void fill(int color) {
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
    }

    private void line(int color, float width) {
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.BUTT);
        paint.setStrokeWidth(width);
        paint.setColor(color);
    }

    private void disc(float radius, int color) {
        fill(color);
        c.drawCircle(0f, 0f, radius, paint);
    }

    private void disc(float radius, Shader shader) {
        fill(0xFFFFFFFF);
        paint.setShader(shader);
        c.drawCircle(0f, 0f, radius, paint);
        paint.setShader(null);
    }

    private void ringFill(float radius, Shader shader) {
        disc(radius, shader);
    }

    private void glass() {
        disc(104f, radial(0f, 0f, 104f, new int[]{0xD6050914, 0xB3050914, 0x00050914}, new float[]{0.2f, 0.82f, 1f}));
    }

    private void backShadow() {
        disc(111f, radial(0f, 3f, 108f, new int[]{0x99000000, 0x99000000, 0}, new float[]{0f, 0.88f, 1f}));
    }

    private static Shader radial(float x, float y, float radius, int[] colors, float[] stops) {
        return new RadialGradient(x, y, radius, colors, stops, Shader.TileMode.CLAMP);
    }

    private static Shader sweepOf(int[] colors, float[] stops, float startDegrees) {
        SweepGradient g = new SweepGradient(0f, 0f, colors, stops);
        Matrix m = new Matrix();
        m.setRotate(startDegrees);
        g.setLocalMatrix(m);
        return g;
    }

    private void stroke(Canvas canvas, float radius, float from, float sweep, int color, float width, boolean round) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(round ? Paint.Cap.ROUND : Paint.Cap.BUTT);
        paint.setStrokeWidth(width);
        paint.setColor(color);
        oval.set(-radius, -radius, radius, radius);
        canvas.drawArc(oval, from, sweep, false, paint);
    }

    /** A glowing arc: wide faint strokes under a bright one. */
    private void bloom(float radius, int color, Shader shader, float width) {
        float[] widths = {4.2f, 2.7f, 1.7f, 1f};
        int[] alphas = {23, 41, 82, 255};
        paint.setShader(shader);
        for (int i = 0; i < 4; i++) stroke(c, radius, START, SWEEP, color & 0xFFFFFF | alphas[i] << 24, width * widths[i], true);
        paint.setShader(null);
    }

    private void tick(float kmh, float from, float to, float width, int color) {
        radialLine(degrees(kmh), from, to, width, color);
    }

    private void bar(int i, int count, float from, float to, float width, int color) {
        radialLine(START + SWEEP * i / (count - 1), from, to, width, color);
    }

    private void radialLine(float degrees, float from, float to, float width, int color) {
        line(color, width);
        double a = Math.toRadians(degrees);
        float x = (float) Math.cos(a), y = (float) Math.sin(a);
        c.drawLine(x * from, y * from, x * to, y * to, paint);
    }

    private void prism(int i, int color, int shine, float k) {
        c.save();
        c.rotate(START + SWEEP * i / 59f);
        fill(color);
        shape(68, 0, 84, -3.1f * k, 94, 0, 84, 3.1f * k);
        paint.setColor(shine);
        shape(68, 0, 84, -3.1f * k, 94, 0);
        c.restore();
    }

    private void shape(float... xy) {
        path.reset();
        path.moveTo(xy[0], xy[1]);
        for (int i = 2; i < xy.length; i += 2) path.lineTo(xy[i], xy[i + 1]);
        path.close();
        c.drawPath(path, paint);
    }

    private void taper(float length, float tail, float w, int color, int shadow, float blur) {
        fill(color);
        paint.setShadowLayer(blur, 0f, 0f, shadow);
        shape(-tail, -w * 0.7f, 0, -w, length, -w * 0.16f, length, w * 0.16f, 0, w, -tail, w * 0.7f);
        paint.clearShadowLayer();
    }

    private void numeral(int v, float radius, float size, int color, Typeface tf) {
        double a = Math.toRadians(degrees(v));
        write(String.valueOf(v), (float) Math.cos(a) * radius, (float) Math.sin(a) * radius + size * 0.35f, size, color, tf);
    }

    private void text(String s, float y, float size, int color, Typeface tf) {
        write(s, 0f, y + size * 0.3f, size, color, tf);
    }

    private void write(String s, float x, float baseline, float size, int color, Typeface tf) {
        fill(color);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(tf);
        paint.setTextSize(size);
        c.drawText(s, x, baseline, paint);
    }

    private void numeralStyle(float size, int color, Typeface tf, float middle) {
        number.setTextSize(size);
        number.setColor(color);
        number.setTypeface(tf);
        numberY = middle + size * 0.355f;
    }

    private void segments(Canvas canvas, int digit, float x) {
        final float w = 23f, h = 46f, t = 3.9f, top = -24f;
        path.reset();
        for (char k : SEGMENTS[digit].toCharArray()) {
            float x0 = k == 'b' || k == 'c' ? w : 0f, y0 = k == 'a' ? 0f : k == 'd' ? h : k == 'e' || k == 'c' || k == 'g' ? h / 2 : 0f;
            boolean flat = k == 'a' || k == 'd' || k == 'g';
            float x1 = flat ? w - t * 1.2f : x0, y1 = flat ? y0 : y0 + h / 2 - t;
            if (flat) x0 = t * 1.2f;
            else y0 += t;
            // Slanted like the real displays
            path.moveTo(x + x0 + (h * 0.5f - y0) * 0.1f, top + y0);
            path.lineTo(x + x1 + (h * 0.5f - y1) * 0.1f, top + y1);
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        canvas.drawPath(path, paint);
    }

    private static Bitmap flare(int color) {
        Bitmap b = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new RadialGradient(32f, 32f, 32f,
                new int[]{0xFFFFFFFF, color & 0xFFFFFF | 0xD9000000, color & 0xFFFFFF}, new float[]{0f, 0.25f, 1f}, Shader.TileMode.CLAMP));
        new Canvas(b).drawCircle(32f, 32f, 32f, p);
        return b;
    }

    static int hsl(float hue, float s, float l, int alpha) {
        float v = l + s * Math.min(l, 1f - l);
        return Color.HSVToColor(alpha, new float[]{(hue % 360f + 360f) % 360f, v == 0f ? 0f : 2f * (1f - l / v), v});
    }
}
