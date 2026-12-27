package com.rustcar.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

/** Chooses the volume every drive starts at. The volume playing now is left alone. */
final class VolumeLockDialog {
    interface Listener {
        /** The level to lock, or -1 to remove the lock. */
        void onChosen(int level);
    }

    private final Activity activity;
    private final int max;
    private int level;
    private TextView number;
    private SeekBar bar;

    private VolumeLockDialog(Activity activity, int max, int level) {
        this.activity = activity;
        this.max = max;
        this.level = Math.max(0, Math.min(max, level));
    }

    static void show(Activity activity, int locked, int current, int max, Listener listener) {
        new VolumeLockDialog(activity, max, locked >= 0 ? locked : current).open(locked, current, listener);
    }

    private void open(int locked, int current, Listener listener) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER);
        number = text("", 52);
        row.addView(button("−", 34, v -> setLevel(level - 1)), new LinearLayout.LayoutParams(dp(92), dp(76)));
        row.addView(number, new LinearLayout.LayoutParams(dp(150), LinearLayout.LayoutParams.WRAP_CONTENT));
        row.addView(button("+", 34, v -> setLevel(level + 1)), new LinearLayout.LayoutParams(dp(92), dp(76)));

        bar = new SeekBar(activity);
        bar.setMax(max);
        bar.setProgressTintList(ColorStateList.valueOf(0xFFD2EBFA));
        bar.setThumbTintList(ColorStateList.valueOf(0xFFFFFFFF));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) setLevel(progress);
            }

            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        body.setPadding(dp(24), dp(16), dp(24), dp(8));
        body.addView(row);
        LinearLayout.LayoutParams barSize = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52));
        barSize.topMargin = dp(8);
        body.addView(bar, barSize);
        if (current >= 0) {
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(52));
            size.topMargin = dp(8);
            View now = button("ใช้ระดับตอนนี้ (" + current + ")", 18, v -> setLevel(current));
            now.setPadding(dp(24), 0, dp(24), 0);
            body.addView(now, size);
        }
        setLevel(level);

        AlertDialog.Builder dialog = new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("เสียงตอนเปิดเครื่อง")
                .setView(body)
                .setPositiveButton("ล็อก", (d, w) -> listener.onChosen(level))
                .setNegativeButton("ยกเลิก", null);
        if (locked >= 0) dialog.setNeutralButton("เลิกล็อก", (d, w) -> listener.onChosen(-1));
        dialog.show();
    }

    private void setLevel(int value) {
        level = Math.max(0, Math.min(max, value));
        number.setText(String.valueOf(level));
        bar.setProgress(level);
    }

    private TextView text(String label, int sp) {
        TextView view = new TextView(activity);
        view.setText(label);
        view.setTextSize(sp);
        view.setTextColor(0xFFFFFFFF);
        view.setTypeface(Fonts.regular(activity));
        view.setGravity(Gravity.CENTER);
        return view;
    }

    private View button(String label, int sp, View.OnClickListener action) {
        TextView view = text(label, sp);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(0x33FFFFFF);
        shape.setCornerRadius(dp(26));
        view.setBackground(shape);
        view.setOnClickListener(action);
        return view;
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
