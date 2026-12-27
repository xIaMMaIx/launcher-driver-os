package com.rustcar.launcher;

import android.content.Context;
import android.graphics.Typeface;

/** Prompt (SIL Open Font License, see assets/Prompt-OFL.txt), so Thai looks the same on every head unit. */
final class Fonts {

    /** Prompt is wider and heavier than the system font, so text is drawn a little smaller. */
    static final float SCALE = 0.86f;

    private static Typeface regular;
    private static Typeface semiBold;

    // Kept beside the other assets: aapt2 on Windows writes subfolders with a backslash, which Android cannot open
    private Fonts() {}

    static synchronized Typeface regular(Context c) {
        if (regular == null) regular = load(c, "Prompt-Regular.ttf", Typeface.DEFAULT);
        return regular;
    }

    static synchronized Typeface semiBold(Context c) {
        if (semiBold == null) semiBold = load(c, "Prompt-SemiBold.ttf", Typeface.DEFAULT_BOLD);
        return semiBold;
    }

    private static Typeface load(Context c, String asset, Typeface fallback) {
        try {
            return Typeface.createFromAsset(c.getAssets(), asset);
        } catch (RuntimeException e) {
            return fallback;
        }
    }
}
