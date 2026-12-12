package com.tune10;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * The sound studio, applied to decoded PCM by DspBackend: a 10-band equalizer, bass and treble shelves, stereo
 * width and balance, reverb, a night-mode compressor, and playback speed. BB10's Android runtime accepts
 * android.media.audiofx effects but never applies them, so the app does it all itself. Settings change on the
 * main thread; Processor.process() runs on the audio thread and rebuilds its state when {@link #version} moves.
 */
final class AudioFx {
    static final int CUSTOM = -1;

    // Assigned in the constructor, not as constants: reading a constant field through an instance makes
    // javac emit java.util.Objects.requireNonNull, which Android 4.3 lacks.
    final int bands;
    final short minLevel, maxLevel; // millibels, ±12 dB
    final int[] centerHz = {31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};

    String[] presetNames() {
        return new String[] {L.t("Phẳng", "Flat"), "Pop", "Rock", "Jazz", L.t("Cổ điển", "Classic"), "Dance",
                "Hip Hop", "Metal", L.t("Dân gian", "Folk"), L.t("Giọng hát", "Vocal"), L.t("Bass mạnh", "Bass heavy")};
    }

    private static final short[][] PRESETS = {
            {0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
            {-100, -50, 0, 150, 350, 400, 250, 0, -100, -150},
            {450, 350, 200, -50, -250, -100, 150, 300, 400, 450},
            {350, 250, 100, 200, -150, -150, 0, 150, 300, 350},
            {450, 350, 250, 200, -150, -150, 0, 200, 300, 400},
            {550, 500, 300, 0, 0, -100, -150, -100, 250, 300},
            {500, 450, 150, 250, -100, -100, 100, -50, 200, 300},
            {350, 300, 100, 300, 600, 700, 400, 200, 100, 0},
            {250, 200, 100, 0, 0, 0, 100, 200, 100, -100},
            {-200, -200, -100, 100, 350, 450, 400, 250, 0, -100},
            {700, 600, 450, 200, 0, 0, 0, 0, 0, 0},
    };
    /** Where the 5-band equalizer of 0.6.32 and before had its bands, to carry saved levels over. */
    private static final int[] OLD_CENTERS = {60, 230, 910, 3600, 14000};
    private static final float BAND_Q = 1.41f; // one octave
    private static final float BASS_HZ = 90f, TREBLE_HZ = 6000f, SHELF_MAX_DB = 12f;

    /** One-tap styles: speed %, reverb %, stereo width %, night mode. They leave the equalizer alone. */
    static final class Style {
        final String vi, en;
        final int speed, reverb, width;
        final boolean night;

        Style(String vi, String en, int speed, int reverb, int width, boolean night) {
            this.vi = vi;
            this.en = en;
            this.speed = speed;
            this.reverb = reverb;
            this.width = width;
            this.night = night;
        }

        String name() {
            return L.t(vi, en);
        }
    }

    static final Style[] STYLES = {
            new Style("Gốc", "Original", 100, 0, 100, false),
            new Style("Slowed + Reverb", "Slowed + Reverb", 85, 45, 120, false),
            new Style("Nightcore", "Nightcore", 125, 10, 110, false),
            new Style("Hội trường", "Concert hall", 100, 55, 130, false),
            new Style("Đêm khuya", "Late night", 100, 0, 100, true),
    };

    /** An equalizer the user saved under a name. */
    static final class UserPreset {
        final String name;
        final short[] levels;
        final short bass, treble;

        UserPreset(String name, short[] levels, short bass, short treble) {
            this.name = name;
            this.levels = levels;
            this.bass = bass;
            this.treble = treble;
        }
    }

    private final SharedPreferences prefs;
    private static final long SAVE_DELAY_MS = 600;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable save = new Runnable() {
        @Override
        public void run() {
            persist();
        }
    };
    private boolean enabled;
    private int preset;
    /** The saved preset last applied, while the bands still match it; null otherwise. */
    private String userPreset;
    private final short[] levels;
    private short bass, treble;
    private int width = 100, balance, reverb, speed = 100;
    private boolean night;
    private final List<UserPreset> userPresets = new ArrayList<>();
    /** Bumped on every change so audio threads rebuild their filters. */
    private volatile int version;

    AudioFx(Context c) {
        bands = centerHz.length;
        minLevel = -1200;
        maxLevel = 1200;
        levels = new short[bands];
        prefs = c.getSharedPreferences("fx", Context.MODE_PRIVATE);
        enabled = prefs.getBoolean("enabled", false);
        preset = prefs.getInt("preset10", prefs.contains("levels10") ? CUSTOM : prefs.getInt("preset", CUSTOM));
        if (preset >= PRESETS.length) preset = CUSTOM;
        if (prefs.contains("levels10")) {
            readLevels(prefs.getString("levels10", ""), levels);
        } else {
            short[] old = new short[OLD_CENTERS.length];
            readLevels(prefs.getString("levels", ""), old);
            migrate(old);
        }
        if (preset >= 0) System.arraycopy(PRESETS[preset], 0, levels, 0, bands);
        userPreset = prefs.getString("user_preset", null);
        bass = (short) clampInt(prefs.getInt("bass", 0), 0, 1000);
        treble = (short) clampInt(prefs.getInt("treble", 0), 0, 1000);
        width = clampInt(prefs.getInt("width", 100), 0, 200);
        balance = clampInt(prefs.getInt("balance", 0), -100, 100);
        reverb = clampInt(prefs.getInt("reverb", 0), 0, 100);
        speed = clampInt(prefs.getInt("speed", 100), 50, 150);
        night = prefs.getBoolean("night", false);
        loadUserPresets();
    }

    private void readLevels(String saved, short[] into) {
        String[] parts = saved.isEmpty() ? new String[0] : saved.split(",");
        for (int i = 0; i < into.length && i < parts.length; i++) {
            try {
                into[i] = clamp(Short.parseShort(parts[i]));
            } catch (NumberFormatException ignored) { }
        }
    }

    /** Spreads the old five levels over the ten bands, interpolating on a log-frequency scale. */
    private void migrate(short[] old) {
        for (int b = 0; b < bands; b++) {
            double f = Math.log(centerHz[b]);
            if (f <= Math.log(OLD_CENTERS[0])) {
                levels[b] = old[0];
                continue;
            }
            int last = OLD_CENTERS.length - 1;
            if (f >= Math.log(OLD_CENTERS[last])) {
                levels[b] = old[last];
                continue;
            }
            for (int i = 0; i < last; i++) {
                double f0 = Math.log(OLD_CENTERS[i]), f1 = Math.log(OLD_CENTERS[i + 1]);
                if (f >= f0 && f <= f1) {
                    double t = (f - f0) / (f1 - f0);
                    levels[b] = clamp((short) Math.round(old[i] + (old[i + 1] - old[i]) * t));
                    break;
                }
            }
        }
    }

    private void loadUserPresets() {
        userPresets.clear();
        try {
            JSONArray a = new JSONArray(prefs.getString("user_presets", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                short[] lv = new short[bands];
                JSONArray l = o.getJSONArray("levels");
                for (int b = 0; b < bands && b < l.length(); b++) lv[b] = clamp((short) l.getInt(b));
                userPresets.add(new UserPreset(o.getString("name"), lv,
                        (short) clampInt(o.optInt("bass"), 0, 1000), (short) clampInt(o.optInt("treble"), 0, 1000)));
            }
        } catch (JSONException ignored) {
            // a damaged list: start empty rather than fail
        }
    }

    // ---- settings (main thread) ----

    synchronized boolean isEnabled() {
        return enabled;
    }

    synchronized int preset() {
        return preset;
    }

    synchronized String userPreset() {
        return userPreset;
    }

    synchronized short level(int band) {
        return levels[band];
    }

    synchronized short bassStrength() {
        return bass;
    }

    synchronized short trebleStrength() {
        return treble;
    }

    synchronized int width() {
        return width;
    }

    synchronized int balance() {
        return balance;
    }

    synchronized int reverb() {
        return reverb;
    }

    synchronized int speed() {
        return speed;
    }

    synchronized boolean night() {
        return night;
    }

    synchronized List<UserPreset> userPresets() {
        return new ArrayList<>(userPresets);
    }

    /** Playback speed as a factor, 1 while the studio is off. */
    synchronized float speedFactor() {
        return enabled ? speed / 100f : 1f;
    }

    /** The style whose values are all in use now, or -1. */
    synchronized int style() {
        for (int i = 0; i < STYLES.length; i++) {
            Style s = STYLES[i];
            if (s.speed == speed && s.reverb == reverb && s.width == width && s.night == night) return i;
        }
        return -1;
    }

    synchronized void setEnabled(boolean on) {
        enabled = on;
        changed();
    }

    synchronized void setBand(int band, short level) {
        levels[band] = clamp(level);
        preset = CUSTOM;
        userPreset = null;
        enabled = true;
        changed();
    }

    synchronized void usePreset(int p) {
        if (p < 0 || p >= PRESETS.length) return;
        preset = p;
        userPreset = null;
        System.arraycopy(PRESETS[p], 0, levels, 0, bands);
        enabled = true;
        changed();
    }

    synchronized void useUserPreset(UserPreset p) {
        System.arraycopy(p.levels, 0, levels, 0, bands);
        bass = p.bass;
        treble = p.treble;
        preset = CUSTOM;
        userPreset = p.name;
        enabled = true;
        changed();
    }

    /** Saves the current bands, bass and treble under a name, replacing a saved preset of the same name. */
    synchronized void saveUserPreset(String name) {
        for (int i = userPresets.size() - 1; i >= 0; i--) {
            if (userPresets.get(i).name.equals(name)) userPresets.remove(i);
        }
        userPresets.add(new UserPreset(name, levels.clone(), bass, treble));
        preset = CUSTOM;
        userPreset = name;
        storeUserPresets();
        changed();
    }

    synchronized void deleteUserPreset(String name) {
        for (int i = userPresets.size() - 1; i >= 0; i--) {
            if (userPresets.get(i).name.equals(name)) userPresets.remove(i);
        }
        if (name.equals(userPreset)) userPreset = null;
        storeUserPresets();
        changed();
    }

    synchronized void setBass(short strength) {
        bass = (short) clampInt(strength, 0, 1000);
        userPreset = null;
        if (bass > 0) enabled = true;
        changed();
    }

    synchronized void setTreble(short strength) {
        treble = (short) clampInt(strength, 0, 1000);
        userPreset = null;
        if (treble > 0) enabled = true;
        changed();
    }

    synchronized void setWidth(int percent) {
        width = clampInt(percent, 0, 200);
        enabled = true;
        changed();
    }

    synchronized void setBalance(int value) {
        balance = clampInt(value, -100, 100);
        enabled = true;
        changed();
    }

    synchronized void setReverb(int percent) {
        reverb = clampInt(percent, 0, 100);
        if (reverb > 0) enabled = true;
        changed();
    }

    synchronized void setSpeed(int percent) {
        speed = clampInt(percent, 50, 150);
        enabled = true;
        changed();
    }

    synchronized void setNight(boolean on) {
        night = on;
        if (on) enabled = true;
        changed();
    }

    synchronized void useStyle(int i) {
        if (i < 0 || i >= STYLES.length) return;
        Style s = STYLES[i];
        speed = s.speed;
        reverb = s.reverb;
        width = s.width;
        night = s.night;
        enabled = true;
        changed();
    }

    /** Puts every effect back to neutral; the equalizer bands stay as they are. */
    synchronized void resetEffects() {
        bass = 0;
        treble = 0;
        width = 100;
        balance = 0;
        reverb = 0;
        speed = 100;
        night = false;
        changed();
    }

    private void storeUserPresets() {
        JSONArray a = new JSONArray();
        try {
            for (UserPreset p : userPresets) {
                JSONArray l = new JSONArray();
                for (short v : p.levels) l.put(v);
                a.put(new JSONObject().put("name", p.name).put("levels", l).put("bass", p.bass).put("treble", p.treble));
            }
        } catch (JSONException ignored) {
            return;
        }
        prefs.edit().putString("user_presets", a.toString()).apply();
    }

    /**
     * The audio threads see a change at once (version); the settings file is written once the user stops moving
     * a slider, instead of on every step of a drag.
     */
    private void changed() {
        version++;
        main.removeCallbacks(save);
        main.postDelayed(save, SAVE_DELAY_MS);
    }

    /** Writes a change still waiting to be saved, e.g. when the player service stops. */
    void flush() {
        main.removeCallbacks(save);
        persist();
    }

    private synchronized void persist() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < bands; i++) {
            if (i > 0) sb.append(',');
            sb.append(levels[i]);
        }
        prefs.edit()
                .putBoolean("enabled", enabled)
                .putInt("preset10", preset)
                .putString("levels10", sb.toString())
                .putString("user_preset", userPreset)
                .putInt("bass", bass)
                .putInt("treble", treble)
                .putInt("width", width)
                .putInt("balance", balance)
                .putInt("reverb", reverb)
                .putInt("speed", speed)
                .putBoolean("night", night)
                .apply();
    }

    private short clamp(short v) {
        return (short) Math.max(minLevel, Math.min(maxLevel, v));
    }

    private static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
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
        private int builtVersion = -1, builtRate = -1, builtChannels = -1;
        private float[][] coeffs = new float[0][]; // b0, b1, b2, a1, a2 per active filter
        private float preamp = 1f;
        private float[][] history = new float[2][0]; // x1, x2, y1, y2 per filter, per channel
        // Stereo and dynamics stage.
        private float sideGain = 1f, gainL = 1f, gainR = 1f, wet, dry = 1f;
        private boolean stereoStage, nightOn;
        private Reverb room;
        private float env, compGain = 1f, attack, release;
        private int compCount;

        /** Clears filter memory, e.g. after a seek, so old samples don't leak into new ones. */
        void reset() {
            for (float[] h : history) java.util.Arrays.fill(h, 0f);
            if (room != null) room.clear();
            env = 0;
            compGain = 1f;
        }

        /** The speed the track should play at. */
        float speed() {
            return speedFactor();
        }

        /** Processes interleaved 16-bit PCM in place. Does nothing while the studio is off. */
        void process(short[] pcm, int samples, int channels, int rate) {
            if (version != builtVersion || rate != builtRate || channels != builtChannels) rebuild(rate, channels);
            int filters = coeffs.length;
            if (filters > 0) {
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
            if (stereoStage || room != null || nightOn) effects(pcm, samples, channels);
        }

        /** Width, balance, reverb and the night-mode compressor, one frame at a time. */
        private void effects(short[] pcm, int samples, int channels) {
            boolean stereo = channels == 2;
            for (int i = 0; i + channels <= samples; i += channels) {
                float l = pcm[i], r = stereo ? pcm[i + 1] : l;
                if (stereo && stereoStage) {
                    float m = (l + r) * 0.5f, s = (l - r) * 0.5f * sideGain;
                    l = (m + s) * gainL;
                    r = (m - s) * gainR;
                }
                if (room != null) {
                    room.process(l, r);
                    l = l * dry + room.outL * wet;
                    r = r * dry + room.outR * wet;
                }
                if (nightOn) {
                    float peak = Math.max(Math.abs(l), Math.abs(r));
                    env += (peak - env) * (peak > env ? attack : release);
                    if (compCount-- <= 0) {
                        compCount = 16;
                        compGain = nightGain(env);
                    }
                    l *= compGain;
                    r *= compGain;
                }
                pcm[i] = (short) (l > 32767f ? 32767 : l < -32768f ? -32768 : l);
                if (stereo) pcm[i + 1] = (short) (r > 32767f ? 32767 : r < -32768f ? -32768 : r);
            }
        }

        private void rebuild(int rate, int channels) {
            boolean on, nt;
            short[] lv = new short[bands];
            short bs, tr;
            int wd, bal, rv, v;
            synchronized (AudioFx.this) {
                on = enabled;
                System.arraycopy(levels, 0, lv, 0, bands);
                bs = bass;
                tr = treble;
                wd = width;
                bal = balance;
                rv = reverb;
                nt = night;
                v = version;
            }
            ArrayList<float[]> list = new ArrayList<>();
            float maxBoostDb = 0;
            if (on) {
                for (int b = 0; b < bands; b++) {
                    float db = lv[b] / 100f;
                    if (Math.abs(db) < 0.05f || centerHz[b] >= rate * 0.45f) continue;
                    list.add(peaking(rate, centerHz[b], BAND_Q, db));
                    maxBoostDb = Math.max(maxBoostDb, db);
                }
                float bassDb = bs / 1000f * SHELF_MAX_DB;
                if (bassDb > 0.05f) {
                    list.add(lowShelf(rate, BASS_HZ, bassDb));
                    maxBoostDb = Math.max(maxBoostDb, bassDb);
                }
                float trebleDb = tr / 1000f * SHELF_MAX_DB;
                if (trebleDb > 0.05f && TREBLE_HZ < rate * 0.45f) {
                    list.add(highShelf(rate, TREBLE_HZ, trebleDb));
                    maxBoostDb = Math.max(maxBoostDb, trebleDb);
                }
            }
            coeffs = list.toArray(new float[0][]);
            // Lower the level by most of the largest boost so boosted bands don't clip.
            preamp = (float) Math.pow(10, -maxBoostDb * 0.75 / 20);
            // Keep the filter memory while a slider moves: clearing it on every step made clicks. Only a change in
            // the number of filters or channels needs fresh memory.
            int ch = Math.max(1, channels);
            if (history.length != ch || history[0].length != coeffs.length * 4) {
                history = new float[ch][coeffs.length * 4];
            }

            stereoStage = on && channels == 2 && (wd != 100 || bal != 0);
            sideGain = wd / 100f;
            gainL = bal > 0 ? 1f - bal / 100f : 1f;
            gainR = bal < 0 ? 1f + bal / 100f : 1f;
            if (on && rv > 0) {
                if (room == null || room.rate != rate) room = new Reverb(rate);
                float amount = rv / 100f;
                wet = 1.5f * amount;
                dry = 1f - 0.4f * amount;
            } else {
                room = null;
            }
            nightOn = on && nt;
            attack = (float) (1 - Math.exp(-1.0 / (0.005 * rate)));
            release = (float) (1 - Math.exp(-1.0 / (0.25 * rate)));
            builtVersion = v;
            builtRate = rate;
            builtChannels = channels;
        }
    }

    /**
     * Night mode: a gentle compressor that lifts quiet passages and holds loud ones down, for listening at low
     * volume. Above -30 dBFS the level rises at a quarter of the rate; everything gets 10 dB of make-up gain.
     */
    private static float nightGain(float env) {
        double db = 20 * Math.log10(env / 32768.0 + 1e-9);
        double threshold = -30, ratio = 4, makeup = 10;
        double reduction = db > threshold ? (threshold + (db - threshold) / ratio) - db : 0;
        return (float) Math.pow(10, (reduction + makeup) / 20);
    }

    /** A small Freeverb-style room: parallel damped combs into series all-passes, a set per side. */
    private static final class Reverb {
        private static final int[] COMBS = {1116, 1188, 1277, 1356, 1422, 1491};
        private static final int[] PASSES = {556, 441, 341};
        private static final int SPREAD = 23;
        private static final float FEEDBACK = 0.84f, DAMP = 0.2f, INPUT = 0.015f;

        final int rate;
        private final float[][] comb = new float[COMBS.length * 2][];
        private final int[] combAt = new int[COMBS.length * 2];
        private final float[] combStore = new float[COMBS.length * 2];
        private final float[][] pass = new float[PASSES.length * 2][];
        private final int[] passAt = new int[PASSES.length * 2];
        float outL, outR;

        Reverb(int rate) {
            this.rate = rate;
            float scale = rate / 44100f;
            for (int side = 0; side < 2; side++) {
                for (int i = 0; i < COMBS.length; i++) {
                    comb[side * COMBS.length + i] = new float[Math.max(1, (int) ((COMBS[i] + side * SPREAD) * scale))];
                }
                for (int i = 0; i < PASSES.length; i++) {
                    pass[side * PASSES.length + i] = new float[Math.max(1, (int) ((PASSES[i] + side * SPREAD) * scale))];
                }
            }
        }

        void clear() {
            for (float[] b : comb) java.util.Arrays.fill(b, 0f);
            for (float[] b : pass) java.util.Arrays.fill(b, 0f);
            java.util.Arrays.fill(combStore, 0f);
        }

        void process(float l, float r) {
            float in = (l + r) * INPUT;
            outL = side(0, in);
            outR = side(1, in);
        }

        private float side(int side, float in) {
            float out = 0;
            for (int i = side * COMBS.length, end = i + COMBS.length; i < end; i++) {
                float[] buf = comb[i];
                int at = combAt[i];
                float y = buf[at];
                combStore[i] = y * (1 - DAMP) + combStore[i] * DAMP;
                buf[at] = in + combStore[i] * FEEDBACK;
                combAt[i] = at + 1 == buf.length ? 0 : at + 1;
                out += y;
            }
            for (int i = side * PASSES.length, end = i + PASSES.length; i < end; i++) {
                float[] buf = pass[i];
                int at = passAt[i];
                float b = buf[at];
                buf[at] = out + b * 0.5f;
                out = b - out;
                passAt[i] = at + 1 == buf.length ? 0 : at + 1;
            }
            return out;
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

    /** RBJ high shelf with slope 1. */
    private static float[] highShelf(int rate, float f0, float db) {
        double a = Math.pow(10, db / 40);
        double w0 = 2 * Math.PI * f0 / rate;
        double cos = Math.cos(w0);
        double alpha = Math.sin(w0) / 2 * Math.sqrt(2);
        double sq = 2 * Math.sqrt(a) * alpha;
        double a0 = (a + 1) - (a - 1) * cos + sq;
        return new float[] {
                (float) (a * ((a + 1) + (a - 1) * cos + sq) / a0),
                (float) (-2 * a * ((a - 1) + (a + 1) * cos) / a0),
                (float) (a * ((a + 1) + (a - 1) * cos - sq) / a0),
                (float) (2 * ((a - 1) - (a + 1) * cos) / a0),
                (float) (((a + 1) - (a - 1) * cos - sq) / a0)};
    }
}
