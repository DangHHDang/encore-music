package com.tune10;

import android.content.Context;
import android.content.SharedPreferences;

final class Settings {
    static final int NP_CLASSIC = 0, NP_FULL_ART = 1, NP_VINYL = 2;
    static final int ACCENT_FROM_ART = -1;

    /** 0 Vietnamese, 1 English. */
    int language;
    int theme = Ui.THEME_DARK;
    /** ACCENT_FROM_ART, or an index into Ui.ACCENTS. */
    int accent = ACCENT_FROM_ART;
    int npStyle = NP_CLASSIC;
    /** 0 small, 1 normal, 2 large. */
    int textSize = 1;
    /** 0 compact, 1 normal, 2 comfortable. */
    int density = 1;
    boolean lyrics;
    /** Index into CROSSFADE_SECONDS. */
    int crossfade;
    static final int[] CROSSFADE_SECONDS = {0, 3, 6, 10};
    /** Every song brought to the same loudness (PlayerService.gainFor). */
    boolean evenVolume = true;

    /** Read by the player service, which has no Settings instance of its own. */
    static long crossfadeMs(Context c) {
        int i = clamp(prefs(c).getInt("crossfade", 0), 0, CROSSFADE_SECONDS.length - 1);
        return CROSSFADE_SECONDS[i] * 1000L;
    }

    static boolean evenVolume(Context c) {
        return prefs(c).getBoolean("evenVolume", true);
    }

    static void applyLanguage(Context c) {
        L.en = prefs(c).getInt("language", 0) == 1;
    }

    static Settings load(Context c) {
        SharedPreferences p = prefs(c);
        Settings s = new Settings();
        s.language = clamp(p.getInt("language", 0), 0, 1);
        s.theme = clamp(p.getInt("theme", s.theme), 0, 2);
        s.accent = clamp(p.getInt("accent", s.accent), ACCENT_FROM_ART, Ui.ACCENTS.length - 1);
        s.npStyle = clamp(p.getInt("npStyle", s.npStyle), 0, 2);
        s.textSize = clamp(p.getInt("textSize", s.textSize), 0, 2);
        s.density = clamp(p.getInt("density", s.density), 0, 2);
        s.lyrics = p.getBoolean("lyrics", false);
        s.crossfade = clamp(p.getInt("crossfade", 0), 0, CROSSFADE_SECONDS.length - 1);
        s.evenVolume = p.getBoolean("evenVolume", true);
        return s;
    }

    void save(Context c) {
        prefs(c).edit()
                .putInt("language", language)
                .putInt("theme", theme)
                .putInt("accent", accent)
                .putInt("npStyle", npStyle)
                .putInt("textSize", textSize)
                .putInt("density", density)
                .putBoolean("lyrics", lyrics)
                .putInt("crossfade", crossfade)
                .putBoolean("evenVolume", evenVolume)
                .apply();
    }

    float textScale() {
        return textSize == 0 ? 0.9f : textSize == 2 ? 1.15f : 1f;
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("ui", Context.MODE_PRIVATE);
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
