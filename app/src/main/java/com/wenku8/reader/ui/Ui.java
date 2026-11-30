package com.wenku8.reader.ui;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.ImageView;
import android.widget.Toast;

public final class Ui {

    private static final int[] PALETTE = {
            0xFF7A4F2B, 0xFF3B665E, 0xFF6B5B95, 0xFFA3543E,
            0xFF4A6B8A, 0xFF7D6B4F, 0xFF5C6B57, 0xFF8A5A6B
    };

    private Ui() {
    }

    public static int dp(Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    public static void tint(ImageView v, int color) {
        if (v != null) v.setColorFilter(color);
    }

    public static int colorFor(String key) {
        if (key == null || key.length() == 0) return PALETTE[0];
        int h = 0;
        for (int i = 0; i < key.length(); i++) h = h * 31 + key.charAt(i);
        return PALETTE[Math.abs(h) % PALETTE.length];
    }

    public static GradientDrawable roundRect(int color, float radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    public static void toast(Context c, String msg) {
        Toast.makeText(c, msg, Toast.LENGTH_SHORT).show();
    }

    public static void hideKeyboard(Activity a) {
        try {
            View v = a.getCurrentFocus();
            if (v == null) return;
            InputMethodManager imm = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
            imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
        } catch (Exception ignored) {
        }
    }

    public static int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }
}
