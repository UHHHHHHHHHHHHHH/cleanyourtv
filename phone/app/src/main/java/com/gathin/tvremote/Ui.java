package com.gathin.tvremote;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

final class Ui {
    static final int BG = 0xFF0B0E13;
    static final int CARD = 0xFF151A22;
    static final int LINE = 0xFF232A35;
    static final int TEXT = 0xFFF2F5F8;
    static final int MUTED = 0xFF9AA6B2;
    static final int ACCENT = 0xFF6EC1FF;
    static final int ACCENT2 = 0xFFB9E7C7;
    static final int DANGER = 0xFFFF6B6B;

    private final Context context;
    private final float density;

    Ui(Context context) {
        this.context = context;
        density = context.getResources().getDisplayMetrics().density;
    }

    int dp(float v) {
        return Math.round(v * density);
    }

    GradientDrawable shape(int color, int stroke, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        if (stroke != 0) d.setStroke(dp(1), stroke);
        return d;
    }

    TextView button(String text, View.OnClickListener click) {
        TextView b = new TextView(context);
        b.setText(text);
        b.setTextColor(TEXT);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(50));
        b.setPadding(dp(12), dp(8), dp(12), dp(8));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x336EC1FF), shape(CARD, LINE, 14), null));
        b.setClickable(true);
        b.setFocusable(true);
        if (click != null) b.setOnClickListener(click);
        return b;
    }

    TextView primary(String text, View.OnClickListener click) {
        TextView b = button(text, click);
        b.setTextColor(0xFF04121F);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x55FFFFFF), shape(ACCENT, 0, 14), null));
        return b;
    }

    TextView text(String s, float sp, int color) {
        TextView t = new TextView(context);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    TextView heading(String s) {
        TextView t = text(s, 15, ACCENT2);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(20), 0, dp(8));
        return t;
    }

    EditText input(String hint, boolean caps) {
        EditText e = new EditText(context);
        e.setHint(hint);
        e.setHintTextColor(MUTED);
        e.setTextColor(TEXT);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | (caps ? InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS : 0));
        e.setBackground(shape(CARD, LINE, 14));
        e.setPadding(dp(14), dp(10), dp(14), dp(10));
        e.setMinHeight(dp(50));
        return e;
    }

    LinearLayout column(int gapDp) {
        LinearLayout l = new LinearLayout(context);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE);
        l.setDividerDrawable(gap(gapDp));
        return l;
    }

    LinearLayout row(int gapDp) {
        LinearLayout l = new LinearLayout(context);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE);
        l.setDividerDrawable(gap(gapDp));
        return l;
    }

    LinearLayout card() {
        LinearLayout c = column(10);
        c.setBackground(shape(CARD, LINE, 16));
        c.setPadding(dp(14), dp(14), dp(14), dp(14));
        return c;
    }

    LinearLayout even(View... children) {
        LinearLayout r = row(8);
        for (View v : children) r.addView(v, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        return r;
    }

    private GradientDrawable gap(int dp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.TRANSPARENT);
        g.setSize(dp(dp), dp(dp));
        return g;
    }
}
