package com.rustcar.launcher;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** What the map card shows, as chosen in {@link SceneSettings}. Main thread only. */
final class SceneConfig {
    static final String[] VEHICLES = {"gt4", "mirage", "compass", "concept", "bike", "scifi"};
    static final String[] VEHICLE_NAMES = {"GT4 RS", "Mirage", "SUV", "คอนเซปต์", "มอเตอร์ไซค์", "ไบค์ไซไฟ"};
    static final String[] PAINTS = {"white", "blue", "red", "silver", "graphite", "black", "orange", "yellow", "green", "purple"};
    static final String[] PAINT_NAMES = {"ขาว", "น้ำเงิน", "แดง", "เงิน", "เทาดำ", "ดำ", "ส้ม", "เหลือง", "เขียว", "ม่วง"};
    static final int[] PAINT_COLORS = {0xFFE9EEF4, 0xFF0A3FAE, 0xFFB00D18, 0xFFA3ACB5, 0xFF343A42, 0xFF08090B,
            0xFFE04A06, 0xFFF0B400, 0xFF0D5A3C, 0xFF43148A};
    static final String[] SCENES = {"city", "milky", "sunset", "orbit", "nebula"};
    static final String[] SCENE_NAMES = {"กรุงเทพฯ", "ทางช้างเผือก", "ฟ้าเพลิง", "วงโคจรโลก", "ดวงจันทร์"};
    static final String[] GLOWS = {"off", "blue", "mint", "violet", "pink", "red", "gold"};
    static final String[] GLOW_NAMES = {"ปิด", "ฟ้า", "เขียวมิ้นต์", "ม่วง", "ชมพู", "แดง", "ทอง"};
    static final int[] GLOW_COLORS = {0, 0xFF1E6EFF, 0xFF00EB96, 0xFF963CFF, 0xFFFF2896, 0xFFFF201C, 0xFFFFA019};
    static final String[] GLOW_MODES = {"still", "breath", "cycle", "speed"};
    static final String[] GLOW_MODE_NAMES = {"นิ่ง", "หายใจ", "ไล่สี", "ความเร็ว"};

    private static SceneConfig instance;

    boolean map;        // the map, with one of the other two in its place while there is no internet
    boolean drive;      // the moving vehicle; otherwise the slideshow
    String vehicle, paint, dial, scene, glow, glowMode;
    boolean effects;
    boolean garage;     // the vehicle waits in a garage while the car stands still
    final List<ScenePhoto> photos = new ArrayList<>();
    private final SharedPreferences prefs;

    static SceneConfig get(Context ctx) {
        if (instance == null) instance = new SceneConfig(ctx.getApplicationContext());
        return instance;
    }

    private SceneConfig(Context ctx) {
        prefs = ctx.getSharedPreferences("scene", Context.MODE_PRIVATE);
        map = prefs.getBoolean("map", true);
        drive = prefs.getBoolean("drive", true);
        effects = prefs.getBoolean("effects", true);
        garage = prefs.getBoolean("garage", true);
        vehicle = read("vehicle", VEHICLES, "concept");
        if (!hasVehicle(ctx, vehicle)) vehicle = "concept";
        paint = read("paint", PAINTS, "silver");
        dial = read("dial", Dial.TYPES, "aurora");
        glow = read("glow", GLOWS, "blue");
        glowMode = read("glow_mode", GLOW_MODES, "still");
        for (String line : prefs.getString("photos", "").split("\n")) {
            ScenePhoto p = ScenePhoto.parse(ctx, line);
            if (p != null) photos.add(p);
        }
        scene = prefs.getString("scene", "city");
        if (!Arrays.asList(SCENES).contains(scene) && photo(scene) == null) scene = "city";
    }

    private String read(String key, String[] allowed, String fallback) {
        String v = prefs.getString(key, fallback);
        return Arrays.asList(allowed).contains(v) ? v : fallback;
    }

    void save() {
        StringBuilder sb = new StringBuilder();
        for (ScenePhoto p : photos) sb.append(p.serialize()).append('\n');
        prefs.edit().putBoolean("map", map).putBoolean("drive", drive).putBoolean("effects", effects).putBoolean("garage", garage).putString("vehicle", vehicle)
                .putString("paint", paint).putString("dial", dial).putString("glow", glow).putString("glow_mode", glowMode)
                .putString("scene", scene).putString("photos", sb.toString()).apply();
    }

    /** The driver's own picture with this id, or null for a built-in scene. */
    ScenePhoto photo(String id) {
        for (ScenePhoto p : photos) if (p.id.equals(id)) return p;
        return null;
    }

    static boolean hasPaint(String vehicle) {
        return !vehicle.equals("scifi");
    }

    /**
     * The GT4 RS, the Mirage, the SUV and the photo of the Giant Swing are not in the public repository because of
     * unclear rights or a car maker's badges. With the files (scene_own_...) in the assets the app uses
     * them, without them it leaves those vehicles out and shows the Grand Palace.
     */
    static boolean isAvailable(Context ctx, String asset) {
        try (java.io.InputStream in = ctx.getAssets().open(asset)) {
            return true;
        } catch (java.io.IOException e) {
            return false;
        }
    }

    static boolean hasVehicle(Context ctx, String vehicle) {
        return isAvailable(ctx, bodyAsset(vehicle, PAINTS[0]));
    }

    static String skyAsset(Context ctx, String scene) {
        String own = "scene_own_sky-" + scene + ".jpg";
        return isAvailable(ctx, own) ? own : "scene_sky-" + scene + ".jpg";
    }

    static String wheelsAsset(String vehicle) {
        return prefix(vehicle) + vehicle + "-wheels.webp";
    }

    /** Light of the street lamps gliding over the vehicle: {@link SceneView#SHEENS} pictures, one below the other. */
    static String sheenAsset(String vehicle) {
        return prefix(vehicle) + vehicle + "-sheen.webp";
    }

    /** The clip of the vehicle turning in the garage. */
    static String garageAsset(String vehicle) {
        return prefix(vehicle) + "garage-" + vehicle + ".mp4";
    }

    /** Colour of the chosen paint. */
    int paintColor() {
        return PAINT_COLORS[Arrays.asList(PAINTS).indexOf(paint)];
    }

    private static String prefix(String vehicle) {
        return Arrays.asList("gt4", "mirage", "compass").contains(vehicle) ? "scene_own_" : "scene_";
    }

    /** Asset with the vehicle in the chosen colour. */
    static String bodyAsset(String vehicle, String paint) {
        return prefix(vehicle) + vehicle + "-" + (hasPaint(vehicle) ? paint : "own") + ".webp";
    }

    /** Scenes without wind, where stars rush past instead. */
    static boolean isStarry(String scene) {
        return scene.equals("orbit") || scene.equals("nebula");
    }
}
