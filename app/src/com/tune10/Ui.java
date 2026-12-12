package com.tune10;

import android.content.Context;
import android.graphics.Color;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

/** Theme colours, sizes and helpers. Colours are read at draw time, so changing the theme only needs a redraw. */
final class Ui {
    static final int THEME_DARK = 0, THEME_BLACK = 1, THEME_LIGHT = 2;
    static final int[] ACCENTS = {0xFF2BD9A0, 0xFF4C9AFF, 0xFFA78BFA, 0xFFFF6FA5, 0xFFFF9F43, 0xFFF6C945, 0xFFFF5D5D};
    static final int DEFAULT_ACCENT = ACCENTS[0];

    static boolean light;
    static int bg, surface, surfaceFocused, surfacePressed, surface2;
    static int text, textSoft, text2, text3, onAccent;
    static int track, focusFill, pressFill, ring, chipFill, chipStroke, progressTrack;
    /** RGB of the scrim drawn over album art on the now-playing screen. */
    static int scrim;

    /** Accent currently shown, already adjusted for the theme. */
    static int accent = DEFAULT_ACCENT;
    static float textScale = 1f;
    /** 0 compact, 1 normal, 2 comfortable. */
    static int density = 1;

    private static float dp = 2f;

    static {
        setTheme(THEME_DARK);
    }

    private Ui() {}

    static void init(Context c) {
        dp = c.getResources().getDisplayMetrics().density;
    }

    static void setTheme(int theme) {
        light = theme == THEME_LIGHT;
        if (light) {
            bg = 0xFFF6F7F9; surface = 0xFFFFFFFF; surfaceFocused = 0xFFE6E9EE; surfacePressed = 0xFFDDE1E7;
            surface2 = 0xFFE9ECF0;
            // Every text colour reaches WCAG AA (4.5:1) on the background: text2 6.5:1, text3 4.5:1.
            text = 0xFF15181D; textSoft = 0xFF3A404A; text2 = 0xFF525A66; text3 = 0xFF6B7280; onAccent = 0xFFFFFFFF;
            track = 0x1F000000; focusFill = 0x12000000; pressFill = 0x1F000000; ring = 0x99000000;
            chipFill = 0x0D000000; chipStroke = 0x26000000; progressTrack = 0xFFE1E4E9;
            scrim = 0xF6F7F9;
            return;
        }
        boolean black = theme == THEME_BLACK;
        bg = black ? 0xFF000000 : 0xFF0E1014;
        surface = black ? 0xFF0B0C0E : 0xFF161920;
        surfaceFocused = black ? 0xFF17191D : 0xFF232731;
        surfacePressed = black ? 0xFF1A1C20 : 0xFF262A33;
        surface2 = black ? 0xFF16181C : 0xFF1C2028;
        text = 0xFFF2F3F5; textSoft = 0xFFC9CED6; text2 = 0xFF98A0AC; text3 = 0xFF5E6672;
        onAccent = bg;
        track = 0x26FFFFFF; focusFill = 0x1AFFFFFF; pressFill = 0x26FFFFFF; ring = 0xB3FFFFFF;
        chipFill = 0x14FFFFFF; chipStroke = 0x26FFFFFF;
        progressTrack = black ? 0xFF15171B : 0xFF1E222A;
        scrim = bg & 0xFFFFFF;
    }

    /** The contrast the light theme asks of an accent: WCAG AA for normal text (4.5:1), with a little margin. */
    private static final double LIGHT_ACCENT_CONTRAST = 4.6;

    /**
     * Bright accents (the fixed ones and those taken from album art) are darkened on the light theme until they
     * reach WCAG AA against the background, so accent text stays readable; white text on an accent fill then
     * passes as well.
     */
    static int adaptAccent(int c) {
        if (!light) return c;
        float[] hsv = new float[3];
        Color.colorToHSV(c, hsv);
        hsv[1] = Math.max(hsv[1], 0.55f);
        hsv[2] = Math.min(hsv[2], 0.6f);
        int out = Color.HSVToColor(hsv);
        while (contrast(out, bg) < LIGHT_ACCENT_CONTRAST && hsv[2] > 0.2f) {
            hsv[2] -= 0.02f;
            out = Color.HSVToColor(hsv);
        }
        return out;
    }

    /** WCAG relative luminance of an opaque colour. */
    static double luminance(int c) {
        return 0.2126 * channel((c >> 16) & 0xFF) + 0.7152 * channel((c >> 8) & 0xFF) + 0.0722 * channel(c & 0xFF);
    }

    private static double channel(int v) {
        double s = v / 255.0;
        return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }

    /** WCAG contrast ratio between two opaque colours, from 1 to 21. */
    static double contrast(int a, int b) {
        double la = luminance(a), lb = luminance(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    static int rowHeightDp() {
        return density == 0 ? 48 : density == 2 ? 66 : 56;
    }

    static int rowArtDp() {
        return density == 0 ? 36 : density == 2 ? 50 : 42;
    }

    static int dp(float v) {
        return Math.round(v * dp);
    }

    static float dpf(float v) {
        return v * dp;
    }

    static String time(long ms) {
        if (ms < 0) ms = 0;
        long s = ms / 1000;
        long h = s / 3600;
        long m = (s / 60) % 60;
        long sec = s % 60;
        String ss = sec < 10 ? "0" + sec : String.valueOf(sec);
        if (h > 0) return h + ":" + (m < 10 ? "0" + m : String.valueOf(m)) + ":" + ss;
        return m + ":" + ss;
    }

    static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    /** Stable hue for placeholders, derived from a name. */
    static int seedHue(String seed) {
        int h = seed == null ? 0 : seed.hashCode();
        return ((h % 360) + 360) % 360;
    }

    static int hsv(float h, float s, float v) {
        return Color.HSVToColor(new float[] {(h % 360f + 360f) % 360f, s, v});
    }

    static String count(int n, String unit) {
        if (L.ja) {
            return n + (unit.equals("album") ? " アルバム" : " 曲");
        }
        return n + " " + unit;
    }

    /**
     * Colours views by their android:tag role: t1/ts/t2/t3/oa for text, bg/surface for backgrounds.
     * Views tagged with anything else (such as art cache keys) are left alone.
     */
    static void applyTheme(View v) {
        Object tag = v.getTag();
        if (tag instanceof String) {
            switch ((String) tag) {
                case "t1": ((TextView) v).setTextColor(text); break;
                case "ts": ((TextView) v).setTextColor(textSoft); break;
                case "t2": ((TextView) v).setTextColor(text2); break;
                case "t3": ((TextView) v).setTextColor(text3); break;
                case "oa": ((TextView) v).setTextColor(onAccent); break;
                case "bg": v.setBackgroundColor(bg); break;
                case "surface": v.setBackgroundColor(surface); break;
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) applyTheme(g.getChildAt(i));
        }
        v.invalidate();
    }

    /** Scales every TextView from the size it was inflated with, so it can be applied repeatedly. */
    static void applyTextScale(View v) {
        if (v instanceof TextView && v.getTag(R.id.no_text_scale) == null) {
            TextView t = (TextView) v;
            Float base = (Float) t.getTag(R.id.base_text_size);
            if (base == null) {
                base = t.getTextSize();
                t.setTag(R.id.base_text_size, base);
            }
            t.setTextSize(TypedValue.COMPLEX_UNIT_PX, base * textScale);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) applyTextScale(g.getChildAt(i));
        }
    }
}
