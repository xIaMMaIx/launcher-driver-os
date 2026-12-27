package com.rustcar.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Next-turn banner across the top of the map card. */
final class TurnBanner extends LinearLayout {

    private final GradientDrawable background = new GradientDrawable();
    private final ImageView icon;
    private final LinearLayout lines;
    private final TextView headline;
    private final TextView detail;
    private final TextView trip;

    TurnBanner(Context context) {
        super(context);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        background.setColor(0xF50B4A3A);
        setBackground(background);

        icon = new ImageView(context);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        addView(icon);

        lines = new LinearLayout(context);
        lines.setOrientation(VERTICAL);
        headline = line(context, Color.WHITE, 1);
        headline.setTypeface(Fonts.semiBold(context));
        detail = line(context, 0xFFEAF6F1, 2);
        trip = line(context, 0xFFA9D8C6, 1);
        addView(lines, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        setVisibility(GONE);
    }

    private TextView line(Context context, int color, int maxLines) {
        TextView t = new TextView(context);
        t.setTextColor(color);
        t.setTypeface(Fonts.regular(context));
        t.setMaxLines(maxLines);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setIncludeFontPadding(false);
        lines.addView(t);
        return t;
    }

    void setCardSize(int cardW, int cardH, float cornerRadius) {
        int margin = Math.round(cardH * 0.02f);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                cardW - margin * 2, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.LEFT);
        lp.setMargins(margin, margin, margin, 0);
        setLayoutParams(lp);
        background.setCornerRadius(Math.max(0f, cornerRadius - margin * 0.5f));
        int pad = Math.round(cardH * 0.025f);
        setPadding(pad, pad, pad, pad);

        int iconSize = Math.round(cardH * 0.14f);
        LayoutParams iconLp = new LayoutParams(iconSize, iconSize);
        iconLp.rightMargin = pad;
        icon.setLayoutParams(iconLp);

        headline.setTextSize(TypedValue.COMPLEX_UNIT_PX, cardH * 0.064f * Fonts.SCALE);
        detail.setTextSize(TypedValue.COMPLEX_UNIT_PX, cardH * 0.044f * Fonts.SCALE);
        trip.setTextSize(TypedValue.COMPLEX_UNIT_PX, cardH * 0.034f * Fonts.SCALE);
        detail.setPadding(0, pad / 4, 0, 0);
        trip.setPadding(0, pad / 4, 0, 0);
    }

    void show(CarNotificationListener.NavigationInfo info) {
        if (info == null) {
            setVisibility(GONE);
            icon.setImageDrawable(null);
            return;
        }
        setLine(headline, info.headline);
        setLine(detail, info.detail);
        setLine(trip, info.trip);
        icon.setVisibility(info.turnIcon != null ? View.VISIBLE : View.GONE);
        if (info.turnIcon != null) {
            icon.setImageBitmap(info.turnIcon);
            // Some versions send a dark arrow meant for a light notification shade
            if (isDarkGlyph(info.turnIcon)) icon.setColorFilter(Color.WHITE);
            else icon.clearColorFilter();
        }
        setVisibility(VISIBLE);
    }

    private static void setLine(TextView view, String text) {
        view.setText(text);
        view.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    /** True for a dark symbol on a transparent background. */
    private static boolean isDarkGlyph(Bitmap source) {
        try {
            Bitmap small = Bitmap.createScaledBitmap(source, 16, 16, true);
            if (small.getConfig() != Bitmap.Config.ARGB_8888) small = small.copy(Bitmap.Config.ARGB_8888, false);
            int[] px = new int[256];
            small.getPixels(px, 0, 16, 0, 0, 16, 16);
            int solid = 0;
            long luma = 0;
            for (int c : px) {
                if (Color.alpha(c) < 128) continue;
                solid++;
                luma += (Color.red(c) * 3 + Color.green(c) * 6 + Color.blue(c)) / 10;
            }
            return solid > 0 && solid < 190 && luma / solid < 90;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
