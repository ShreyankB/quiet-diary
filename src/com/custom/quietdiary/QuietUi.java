package com.custom.quietdiary;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * Shared AMOLED design tokens, variable-weight Outfit font loader, and polished UI helpers for Quiet.
 */
public class QuietUi {
    public static final int COL_BG = Color.rgb(0, 0, 0);
    public static final int COL_CARD = Color.rgb(14, 14, 18);
    public static final int COL_ELEV = Color.rgb(21, 21, 27);
    public static final int COL_SHEET = Color.rgb(17, 17, 22);
    public static final int COL_BORDER = Color.rgb(34, 34, 43);
    public static final int COL_BORDER_STRONG = Color.rgb(50, 50, 62);
    public static final int COL_TEXT = Color.rgb(245, 245, 247);
    public static final int COL_TEXT_SEC = Color.rgb(150, 150, 164);
    public static final int COL_TEXT_DIM = Color.rgb(98, 98, 112);
    public static final int COL_ACCENT = Color.rgb(167, 139, 250); // Calm Lavender
    public static final int COL_TEAL = Color.rgb(34, 211, 238);
    public static final int COL_MINT = Color.rgb(74, 222, 128);
    public static final int COL_DANGER = Color.rgb(248, 113, 113);
    public static final int COL_RIPPLE = Color.argb(38, 255, 255, 255);

    public static Typeface reg;
    public static Typeface med;
    public static Typeface semi;
    public static Typeface bold;
    private static boolean fontsReady = false;

    public static void ensureFonts(Context ctx) {
        if (fontsReady) return;
        File cached = null;
        try {
            File out = new File(ctx.getCacheDir(), "outfit_var.ttf");
            if (!out.exists() || out.length() < 10000) {
                try (InputStream in = ctx.getResources().openRawResource(R.font.outfit);
                     FileOutputStream fos = new FileOutputStream(out)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                }
            }
            cached = out;
        } catch (Throwable ignored) {}
        reg = loadWeight(ctx, cached, 400, Typeface.NORMAL);
        med = loadWeight(ctx, cached, 500, Typeface.NORMAL);
        semi = loadWeight(ctx, cached, 600, Typeface.BOLD);
        bold = loadWeight(ctx, cached, 700, Typeface.BOLD);
        fontsReady = true;
    }

    private static Typeface loadWeight(Context ctx, File f, int wght, int fallback) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && f != null && f.exists()) {
                Typeface tf = new Typeface.Builder(f)
                    .setFontVariationSettings("'wght' " + wght)
                    .build();
                if (tf != null) return tf;
            }
        } catch (Throwable ignored) {}
        try {
            return ctx.getResources().getFont(R.font.outfit);
        } catch (Throwable ignored) {}
        return Typeface.create("sans-serif", fallback);
    }

    public static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    public static GradientDrawable roundRect(int fill, int radiusPx, int strokePx, int strokeCol) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(radiusPx);
        if (strokePx > 0) gd.setStroke(strokePx, strokeCol);
        return gd;
    }

    public static GradientDrawable roundRectTop(int fill, int radiusPx, int strokePx, int strokeCol) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadii(new float[] { radiusPx, radiusPx, radiusPx, radiusPx, 0, 0, 0, 0 });
        if (strokePx > 0) gd.setStroke(strokePx, strokeCol);
        return gd;
    }

    public static RippleDrawable rippleRect(int fill, int radiusPx, int strokePx, int strokeCol) {
        return new RippleDrawable(
            ColorStateList.valueOf(COL_RIPPLE),
            roundRect(fill, radiusPx, strokePx, strokeCol),
            null
        );
    }

    public static RippleDrawable rippleCircle(int fill, int strokePx, int strokeCol) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.OVAL);
        gd.setColor(fill);
        if (strokePx > 0) gd.setStroke(strokePx, strokeCol);
        return new RippleDrawable(ColorStateList.valueOf(COL_RIPPLE), gd, null);
    }

    public static TextView text(Context ctx, String s, float sp, int color, Typeface tf, float spacing) {
        TextView tv = new TextView(ctx);
        tv.setText(s);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        tv.setTypeface(tf);
        if (spacing != 0f) tv.setLetterSpacing(spacing);
        return tv;
    }

    public static TextView pill(Context ctx, String label, int color, boolean active) {
        TextView tv = text(ctx, label, 12, active ? color : COL_TEXT_SEC, active ? semi : med, 0.01f);
        tv.setPadding(dp(ctx, 12), dp(ctx, 7), dp(ctx, 12), dp(ctx, 7));
        tv.setBackground(roundRect(
            active ? Color.argb(36, Color.red(color), Color.green(color), Color.blue(color)) : COL_ELEV,
            dp(ctx, 14),
            dp(ctx, 1),
            active ? Color.argb(170, Color.red(color), Color.green(color), Color.blue(color)) : COL_BORDER
        ));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(ctx, 7);
        tv.setLayoutParams(lp);
        return tv;
    }

    public static ImageView iconBtn(Context ctx, int resId, int tint, String desc) {
        ImageView iv = new ImageView(ctx);
        iv.setImageResource(resId);
        iv.setColorFilter(tint);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int p = dp(ctx, 10);
        iv.setPadding(p, p, p, p);
        iv.setBackground(rippleRect(COL_CARD, dp(ctx, 13), dp(ctx, 1), COL_BORDER));
        iv.setClickable(true);
        iv.setFocusable(true);
        iv.setContentDescription(desc);
        return iv;
    }

    public static Dialog bottomSheet(Context ctx) {
        Dialog dlg = new Dialog(ctx);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setGravity(Gravity.BOTTOM);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            w.setDimAmount(0.72f);
        }
        return dlg;
    }

    /** Wraps the sheet in a floating inset container with proper system-bar/IME padding & full width. */
    public static void showBottomSheet(Context ctx, Dialog dlg, LinearLayout sheet) {
        android.widget.FrameLayout wrapper = new android.widget.FrameLayout(ctx);
        int side = dp(ctx, 12);
        int botBase = dp(ctx, 12);
        wrapper.setPadding(side, 0, side, botBase);
        wrapper.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets sys = insets.getInsets(
                android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout()
            );
            android.graphics.Insets ime = insets.getInsets(android.view.WindowInsets.Type.ime());
            int bot = Math.max(sys.bottom, ime.bottom);
            v.setPadding(side + sys.left, 0, side + sys.right, botBase + bot);
            return insets;
        });
        wrapper.setOnClickListener(v -> dlg.dismiss());
        sheet.setClickable(true);
        android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        wrapper.addView(sheet, lp);

        dlg.setContentView(wrapper);
        dlg.show();
        Window w = dlg.getWindow();
        if (w != null) {
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
        }
    }

    public static LinearLayout sheetRoot(Context ctx) {
        LinearLayout s = new LinearLayout(ctx);
        s.setOrientation(LinearLayout.VERTICAL);
        s.setBackground(roundRect(Color.rgb(20, 20, 26), dp(ctx, 26), dp(ctx, 1), Color.rgb(46, 46, 58)));
        s.setPadding(dp(ctx, 22), dp(ctx, 12), dp(ctx, 22), dp(ctx, 22));
        return s;
    }

    public static View dragHandle(Context ctx) {
        View h = new View(ctx);
        h.setBackground(roundRect(Color.rgb(72, 72, 88), dp(ctx, 3), 0, 0));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(ctx, 36), dp(ctx, 4));
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.bottomMargin = dp(ctx, 18);
        h.setLayoutParams(lp);
        return h;
    }
}
