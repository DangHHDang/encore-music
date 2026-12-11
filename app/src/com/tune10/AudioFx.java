package com.tune10;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Software equalizer (5 peaking bands) and bass boost (low shelf), applied to decoded PCM by DspBackend.
 * BB10's Android runtime accepts android.media.audiofx effects but never applies them, so the app filters
 * the audio itself. Settings are changed on the main thread; process() runs on the audio thread.
 */
final class AudioFx {
    static final int CUSTOM = -1;

    // Assigned in the constructor, not as constants: reading a constant field through an instance makes
    // javac emit java.util.Objects.requireNonNull, which Android 4.3 lacks.
    final int bands;
    final short minLevel, maxLevel; // millibels, ±12 dB
    final int[] centerHz = {60, 230, 910, 3600, 14000};
    String[] presetNames() {
        return new String[] {L.t("Phẳng", "Flat"), "Pop", "Rock", "Jazz", L.t("Cổ điển", "Classic"), "Dance", "Hip Hop", "Metal",
            L.t("Dân gian", "Folk"), L.t("Giọng hát", "Vocal")};
    }
    private static final short[][] PRESETS = {
            {0, 0, 0, 0, 0},
            {-100, 200, 500, 100, -200},
            {500, 300, -100, 300, 500},
            {400, 200, -200, 200, 500},
            {500, 300, -200, 400, 400},
            {600, 0, 200, 400, 100},
            {500, 300, 0, 100, 300},
            {400, 100, 900, 300, 0},
            {300, 0, 0, 200, -100},
            {-200, 0, 400, 300, 0},
    };
    private static final float BAND_Q = 1.0f;
    private static final float BASS_HZ = 90f, BASS_MAX_DB = 12f;

    private final SharedPreferences prefs;
    private boolean enabled;
    private int preset;
    private final short[] levels;
    private short bassStrength;
    /** Bumped on every change so audio threads rebuild their filters. */
    private volatile int version;

    AudioFx(Context c) {
        bands = centerHz.length;
        minLevel = -1200;
        maxLevel = 1200;
        levels = new short[bands];
        prefs = c.getSharedPreferences("fx", Context.MODE_PRIVATE);
        enabled = prefs.getBoolean("enabled", false);
        preset = prefs.getInt("preset", CUSTOM);
        if (preset >= PRESETS.length) preset = CUSTOM;
        String saved = prefs.getString("levels", "");
        String[] parts = saved.isEmpty() ? new String[0] : saved.split(",");
        for (int i = 0; i < bands && i < parts.length; i++) {
            try {
                levels[i] = clamp(Short.parseShort(parts[i]));
            } catch (NumberFormatException ignored) { }
        }
        if (preset >= 0) System.arraycopy(PRESETS[preset], 0, levels, 0, bands);
        bassStrength = (short) Math.max(0, Math.min(1000, prefs.getInt("bass", 0)));
    }

    // ---- settings (main thread) ----

    synchronized boolean isEnabled() {
        return enabled;
    }

    synchronized int preset() {
        return preset;
    }

    synchronized short level(int band) {
        return levels[band];
    }

    synchronized short bassStrength() {
        return bassStrength;
    }

    synchronized void setEnabled(boolean on) {
        enabled = on;
        changed();
    }

    synchronized void setBand(int band, short level) {
        levels[band] = clamp(level);
        preset = CUSTOM;
        enabled = true;
        changed();
    }

    synchronized void usePreset(int p) {
        if (p < 0 || p >= PRESETS.length) return;
        preset = p;
        System.arraycopy(PRESETS[p], 0, levels, 0, bands);
        enabled = true;
        changed();
    }

    synchronized void setBass(short strength) {
        bassStrength = (short) Math.max(0, Math.min(1000, strength));
        if (bassStrength > 0) enabled = true;
        changed();
    }

    private void changed() {
        version++;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < bands; i++) {
            if (i > 0) sb.append(',');
            sb.append(levels[i]);
        }
        prefs.edit()
                .putBoolean("enabled", enabled)
                .putInt("preset", preset)
                .putString("levels", sb.toString())
                .putInt("bass", bassStrength)
                .apply();
    }

    private short clamp(short v) {
        return (short) Math.max(minLevel, Math.min(maxLevel, v));
    }

    static String presetLabel(String name) {
        return name;
    }

    // ---- processing (audio threads) ----

    /** Filter state for one playback; during a crossfade two run at once, each with its own. */
    Processor newProcessor() {
        return new Processor();
    }

    final class Processor {
        private int builtVersion = -1, builtRate = -1;
        private float[][] coeffs = new float[0][]; // b0, b1, b2, a1, a2 per active filter
        private float preamp = 1f;
        private float[][] history = new float[2][0]; // x1, x2, y1, y2 per filter, per channel

        /** Clears filter memory, e.g. after a seek, so old samples don't leak into new ones. */
        void reset() {
            for (float[] h : history) java.util.Arrays.fill(h, 0f);
        }

        /** Filters interleaved 16-bit PCM in place. Does nothing while the equalizer is off. */
        void process(short[] pcm, int samples, int channels, int rate) {
            if (version != builtVersion || rate != builtRate) rebuild(rate, channels);
            int filters = coeffs.length;
            if (filters == 0) return;
            if (history.length != channels || history[0].length != filters * 4) {
                history = new float[channels][filters * 4];
            }
            float gain = preamp;
            for (int ch = 0; ch < channels; ch++) {
                float[] h = history[ch];
                for (int i = ch; i < samples; i += channels) {
                    float x = pcm[i] * gain;
                    for (int f = 0; f < filters; f++) {
                        float[] c = coeffs[f];
                        int o = f * 4;
                        float y = c[0] * x + c[1] * h[o] + c[2] * h[o + 1] - c[3] * h[o + 2] - c[4] * h[o + 3];
                        h[o + 1] = h[o];
                        h[o] = x;
                        h[o + 3] = h[o + 2];
                        h[o + 2] = y;
                        x = y;
                    }
                    pcm[i] = (short) (x > 32767f ? 32767 : x < -32768f ? -32768 : x);
                }
            }
        }

        private void rebuild(int rate, int channels) {
            boolean on;
            short[] lv = new short[bands];
            short bass;
            int v;
            synchronized (AudioFx.this) {
                on = enabled;
                System.arraycopy(levels, 0, lv, 0, bands);
                bass = bassStrength;
                v = version;
            }
            java.util.ArrayList<float[]> list = new java.util.ArrayList<>();
            float maxBoostDb = 0;
            if (on) {
                for (int b = 0; b < bands; b++) {
                    float db = lv[b] / 100f;
                    if (Math.abs(db) < 0.05f || centerHz[b] >= rate * 0.45f) continue;
                    list.add(peaking(rate, centerHz[b], BAND_Q, db));
                    maxBoostDb = Math.max(maxBoostDb, db);
                }
                float bassDb = bass / 1000f * BASS_MAX_DB;
                if (bassDb > 0.05f) {
                    list.add(lowShelf(rate, BASS_HZ, bassDb));
                    maxBoostDb = Math.max(maxBoostDb, bassDb);
                }
            }
            coeffs = list.toArray(new float[0][]);
            // Lower the level by most of the largest boost so boosted bands don't clip.
            preamp = (float) Math.pow(10, -maxBoostDb * 0.75 / 20);
            history = new float[Math.max(1, channels)][coeffs.length * 4];
            builtVersion = v;
            builtRate = rate;
        }
    }

    /** RBJ audio-EQ-cookbook peaking filter, normalised by a0. */
    private static float[] peaking(int rate, float f0, float q, float db) {
        double a = Math.pow(10, db / 40);
        double w0 = 2 * Math.PI * f0 / rate;
        double alpha = Math.sin(w0) / (2 * q);
        double cos = Math.cos(w0);
        double a0 = 1 + alpha / a;
        return new float[] {
                (float) ((1 + alpha * a) / a0), (float) (-2 * cos / a0), (float) ((1 - alpha * a) / a0),
                (float) (-2 * cos / a0), (float) ((1 - alpha / a) / a0)};
    }

    /** RBJ low shelf with slope 1. */
    private static float[] lowShelf(int rate, float f0, float db) {
        double a = Math.pow(10, db / 40);
        double w0 = 2 * Math.PI * f0 / rate;
        double cos = Math.cos(w0);
        double alpha = Math.sin(w0) / 2 * Math.sqrt(2);
        double sq = 2 * Math.sqrt(a) * alpha;
        double a0 = (a + 1) + (a - 1) * cos + sq;
        return new float[] {
                (float) (a * ((a + 1) - (a - 1) * cos + sq) / a0),
                (float) (2 * a * ((a - 1) - (a + 1) * cos) / a0),
                (float) (a * ((a + 1) - (a - 1) * cos - sq) / a0),
                (float) (-2 * ((a - 1) + (a + 1) * cos) / a0),
                (float) (((a + 1) + (a - 1) * cos - sq) / a0)};
    }
}
