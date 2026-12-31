package com.boxdebug.layout;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** GameGuardian 风格的黑 / 灰 / 白配色和基础控件工厂。 */
public final class Ui {

    public static final int BG = 0xFF0A0A0A;
    public static final int BAR = 0xFF121212;
    public static final int SURFACE = 0xFF1B1B1B;
    public static final int SURFACE_2 = 0xFF252525;
    public static final int STROKE = 0xFF363636;
    public static final int TEXT = 0xFFF2F2F2;
    public static final int TEXT_DIM = 0xFF9B9B9B;
    public static final int TEXT_FAINT = 0xFF6C6C6C;

    private Ui() {
    }

    public static int dp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                context.getResources().getDisplayMetrics()));
    }

    public static int sp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value,
                context.getResources().getDisplayMetrics()));
    }

    public static GradientDrawable background(int color, float radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radiusDp);
        return drawable;
    }

    public static GradientDrawable background(int fill, int stroke, float radiusDp) {
        GradientDrawable drawable = background(fill, radiusDp);
        drawable.setStroke(1, stroke);
        return drawable;
    }

    public static StateListDrawable selectable(int normal, int pressed, int stroke,
                                               float radiusDp) {
        StateListDrawable drawable = new StateListDrawable();
        drawable.addState(new int[]{android.R.attr.state_pressed},
                background(pressed, stroke, radiusDp));
        drawable.addState(new int[]{}, background(normal, stroke, radiusDp));
        return drawable;
    }

    public static TextView text(Context context, String value, float sizeSp, int color) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        return view;
    }

    public static TextView mono(Context context, String value, float sizeSp, int color) {
        TextView view = text(context, value, sizeSp, color);
        view.setTypeface(Typeface.MONOSPACE);
        return view;
    }

    public static TextView button(Context context, String label) {
        TextView view = text(context, label, 13, TEXT);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(context, 38));
        view.setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8));
        view.setBackground(selectable(SURFACE, SURFACE_2, STROKE, dp(context, 5)));
        view.setClickable(true);
        view.setFocusable(true);
        return view;
    }

    public static TextView primaryButton(Context context, String label) {
        TextView view = text(context, label, 13, 0xFF080808);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(context, 38));
        view.setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8));
        view.setBackground(selectable(TEXT, 0xFFD0D0D0, TEXT, dp(context, 5)));
        view.setClickable(true);
        view.setFocusable(true);
        return view;
    }

    public static TextView smallButton(Context context, String label) {
        TextView view = text(context, label, 11, TEXT);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(context, 30));
        view.setPadding(dp(context, 9), dp(context, 5), dp(context, 9), dp(context, 5));
        view.setBackground(selectable(SURFACE_2, 0xFF303030, STROKE, dp(context, 4)));
        view.setClickable(true);
        view.setFocusable(true);
        return view;
    }

    public static View divider(Context context) {
        View view = new View(context);
        view.setBackgroundColor(0xFF2A2A2A);
        view.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                Math.max(1, dp(context, 0.7f))));
        return view;
    }

    public static int statusBarHeight(Context context) {
        int id = context.getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? context.getResources().getDimensionPixelSize(id) : dp(context, 24);
    }

    public static int navigationBarHeight(Context context) {
        int id = context.getResources().getIdentifier("navigation_bar_height", "dimen", "android");
        return id > 0 ? context.getResources().getDimensionPixelSize(id) : 0;
    }

    public static int colorWithAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    public static LinearLayout.LayoutParams lp(int width, int height) {
        return new LinearLayout.LayoutParams(width, height);
    }
}
