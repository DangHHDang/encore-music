package com.tune10;

import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.media.MediaMetadataRetriever;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Album art: the picture embedded in the file, else cover.jpg/folder.jpg next to it. Songs and albums with
 * neither get the default cover (loadTrack, loadNow); artist tiles keep their placeholder (load).
 */
final class ArtCache {
    interface NowCallback {
        void onNowArt(Track t, Bitmap art, Bitmap blurred, int accent);
    }

    static final int ROUNDED = 0, CIRCLE = 1;
    private static final String[] COVER_NAMES = {"cover", "folder", "front", "albumart", "album"};

    private static ArtCache instance;

    static ArtCache get() {
        if (instance == null) instance = new ArtCache();
        return instance;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> mem;
    private final Set<String> noArt = Collections.synchronizedSet(new HashSet<String>());
    /**
     * Row key (path|size|shape) to the key of its shaped art in mem. Songs sharing a picture (an album's
     * embedded cover, or one cover.jpg) share one bitmap instead of each decoding and caching their own.
     */
    private final Map<String, String> artKeyOf = Collections.synchronizedMap(
            new java.util.LinkedHashMap<String, String>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> e) {
                    return size() > 3000;
                }
            });
    private final Map<String, String> dirCover = Collections.synchronizedMap(new HashMap<String, String>());
    private final ExecutorService thumbs = Executors.newFixedThreadPool(2, lowPriority("art"));
    private final ExecutorService now = Executors.newSingleThreadExecutor(lowPriority("art-now"));
    private volatile Resources res;
    private Bitmap defaultSource;

    private ArtCache() {
        int bytes = (int) Math.min(Runtime.getRuntime().maxMemory() / 8, 24L * 1024 * 1024);
        mem = new LruCache<String, Bitmap>(bytes) {
            @Override
            protected int sizeOf(String key, Bitmap b) {
                return b.getRowBytes() * b.getHeight();
            }
        };
    }

    private static ThreadFactory lowPriority(final String name) {
        return r -> {
            Thread t = new Thread(() -> {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                r.run();
            }, name);
            t.setDaemon(true);
            return t;
        };
    }

    /** Needed once before any load, for the default cover. */
    void init(Resources res) {
        this.res = res;
    }

    /** Shows the art in a list row; keeps the placeholder when there is none. For artists. */
    void load(ImageView iv, Track t, int sizePx, int shape, float radiusPx, Drawable placeholder) {
        load(iv, t, sizePx, shape, radiusPx, placeholder, false);
    }

    /**
     * A song's art, or the default cover (res/drawable-nodpi/default_cover.jpg) when it has none. Also for
     * albums, given the album's first song.
     */
    void loadTrack(ImageView iv, Track t, int sizePx, float radiusPx, Drawable placeholder) {
        load(iv, t, sizePx, ROUNDED, radiusPx, placeholder, true);
    }

    private void load(final ImageView iv, final Track t, final int sizePx, final int shape, final float radiusPx,
                      Drawable placeholder, final boolean useDefault) {
        final String key = t.path + '|' + sizePx + '|' + shape;
        // One shaped copy of the default cover per size, shared by every song without art.
        final String defaultKey = "\0default|" + sizePx + '|' + shape + '|' + radiusPx;
        String artKey = artKeyOf.get(key);
        Bitmap cached = artKey == null ? null : mem.get(artKey);
        if (cached == null && useDefault && noArt.contains(t.path)) cached = mem.get(defaultKey);
        iv.setTag(key);
        if (cached != null) {
            iv.setImageBitmap(cached);
            return;
        }
        iv.setImageDrawable(placeholder);
        if (noArt.contains(t.path) && !useDefault) return;
        thumbs.execute(() -> {
            if (!key.equals(iv.getTag())) return; // row was recycled while queued
            Bitmap shaped = null;
            if (!noArt.contains(t.path)) {
                try {
                    shaped = sharedArt(key, t.path, sizePx, shape, radiusPx);
                } catch (OutOfMemoryError e) {
                    // Not "no art": keep the placeholder and try again when the row is shown next.
                    mem.evictAll();
                    return;
                }
                if (shaped == null) noArt.add(t.path);
            }
            if (shaped == null) {
                if (!useDefault) return;
                shaped = mem.get(defaultKey);
                if (shaped == null) {
                    Bitmap d = defaultSquare(sizePx);
                    if (d == null) return;
                    shaped = shape(d, shape == CIRCLE, radiusPx);
                    mem.put(defaultKey, shaped);
                }
            }
            final Bitmap result = shaped;
            main.post(() -> {
                if (key.equals(iv.getTag())) iv.setImageBitmap(result);
            });
        });
    }

    /** Where a picture that is not in a music file comes from (read on a worker thread). */
    interface Source {
        byte[] read() throws java.io.IOException;
    }

    private final ExecutorService net = Executors.newFixedThreadPool(2, lowPriority("art-net"));

    /**
     * A picture from elsewhere, such as a YouTube result's thumbnail through the laptop: cropped to its centre
     * square and rounded like song art. Its own threads, so a slow laptop never holds up the library's art. A
     * read that fails (the cable pulled) is tried again when the row is shown next; a picture that cannot be
     * decoded is not.
     */
    void loadFrom(final ImageView iv, String id, final Source source, final int sizePx, final float radiusPx,
                  Drawable placeholder) {
        final String key = "\0from|" + id + '|' + sizePx;
        Bitmap cached = mem.get(key);
        iv.setTag(key);
        if (cached != null) {
            iv.setImageBitmap(cached);
            return;
        }
        iv.setImageDrawable(placeholder);
        if (noArt.contains(key)) return;
        net.execute(() -> {
            if (!key.equals(iv.getTag())) return; // row was recycled while queued
            Bitmap shaped = null;
            try {
                byte[] data = source.read();
                Bitmap raw = data == null ? null : decodeBytes(data, sizePx);
                if (raw != null) shaped = shape(cropScale(raw, sizePx), false, radiusPx);
            } catch (java.io.IOException e) {
                return;
            } catch (OutOfMemoryError e) {
                mem.evictAll();
                return;
            }
            if (shaped == null) {
                noArt.add(key);
                return;
            }
            mem.put(key, shaped);
            final Bitmap result = shaped;
            main.post(() -> {
                if (key.equals(iv.getTag())) iv.setImageBitmap(result);
            });
        });
    }

    /** Large art for the now-playing screen, plus a blurred copy and an accent colour taken from it. */
    void loadNow(final Track t, final int sizePx, final float radiusPx, final NowCallback cb) {
        now.execute(() -> {
            Bitmap raw = null;
            if (!noArt.contains(t.path)) {
                try {
                    raw = decodeSquare(t.path, sizePx);
                    if (raw == null) noArt.add(t.path);
                } catch (OutOfMemoryError e) {
                    mem.evictAll(); // this time only: the default cover stands in, the song keeps its art
                }
            }
            if (raw == null) raw = defaultSquare(sizePx);
            Bitmap art = null, blurred = null;
            int accent = Ui.DEFAULT_ACCENT;
            if (raw != null) {
                try {
                    // Square corners (the full-art style) need no second full-size copy.
                    art = radiusPx > 0 ? shape(raw, false, radiusPx) : raw;
                    blurred = blur(raw);
                    accent = accentOf(raw);
                } catch (OutOfMemoryError e) {
                    // Without this the error would kill the worker and the callback never come: show no art.
                    mem.evictAll();
                    art = blurred = null;
                    accent = Ui.DEFAULT_ACCENT;
                }
            } else {
                noArt.add(t.path);
            }
            final Bitmap a = art, b = blurred;
            final int ac = accent;
            main.post(() -> cb.onNowArt(t, a, b, ac));
        });
    }

    // ---- worker threads ----

    /** Square art at size, for the now-playing screen; null when the song has none. May throw OOM. */
    private Bitmap decodeSquare(String path, int size) {
        String[] sha = new String[1];
        byte[] data = embedded(path, sha);
        Bitmap b = null;
        if (data != null) b = decodeBytes(data, size);
        if (b == null) {
            String cover = coverFor(new File(path).getParent());
            if (cover != null) b = decodeFile(cover, size);
        }
        return b == null ? null : cropScale(b, size);
    }

    /**
     * A row's art, shaped, from the cache when another song has the same picture (same embedded bytes or
     * same cover file); null when the song has none. Records rowKey's art key for the next lookup.
     */
    private Bitmap sharedArt(String rowKey, String path, int size, int shape, float radius) {
        String suffix = "|" + size + '|' + shape + '|' + radius;
        String[] sha = new String[1];
        byte[] data = embedded(path, sha);
        if (data != null) {
            Bitmap s = shapedFrom("e:" + sha[0] + suffix, rowKey, data, null, size, shape, radius);
            if (s != null) return s;
        }
        String cover = coverFor(new File(path).getParent());
        return cover == null ? null : shapedFrom("c:" + cover + suffix, rowKey, null, cover, size, shape, radius);
    }

    private Bitmap shapedFrom(String artKey, String rowKey, byte[] data, String file, int size, int shape,
                              float radius) {
        Bitmap hit = mem.get(artKey);
        if (hit == null) {
            Bitmap b = data != null ? decodeBytes(data, size) : decodeFile(file, size);
            if (b == null) return null;
            hit = shape(cropScale(b, size), shape == CIRCLE, radius);
            mem.put(artKey, hit);
        }
        artKeyOf.put(rowKey, artKey);
        return hit;
    }

    /** SHA-1 of NhacCuaTui's stock cover (white headphones on blue), shown instead of no art: not real art. */
    private static final String NCT_LOGO_SHA1 = "46fd7e6456898dd9a2844ee42bf186d01406360d";

    private static String sha1Hex(byte[] data) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-1").digest(data);
            char[] hex = new char[40];
            for (int i = 0; i < d.length; i++) {
                hex[2 * i] = Character.forDigit((d[i] >> 4) & 0xF, 16);
                hex[2 * i + 1] = Character.forDigit(d[i] & 0xF, 16);
            }
            return new String(hex);
        } catch (java.security.NoSuchAlgorithmException e) {
            return Integer.toHexString(java.util.Arrays.hashCode(data)) + "_" + data.length;
        }
    }

    /** The default cover scaled to size, or null if it cannot be decoded. */
    private Bitmap defaultSquare(int size) {
        Bitmap src;
        synchronized (this) {
            if (defaultSource == null && res != null) {
                try {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inScaled = false;
                    o.inPreferredConfig = Bitmap.Config.RGB_565; // a photo with no transparency: half the memory
                    defaultSource = BitmapFactory.decodeResource(res, R.drawable.default_cover, o);
                } catch (OutOfMemoryError e) {
                    mem.evictAll();
                }
            }
            src = defaultSource;
        }
        if (src == null) return null;
        try {
            return cropScale(src, size);
        } catch (OutOfMemoryError e) {
            mem.evictAll();
            return null;
        }
    }

    /** The embedded picture, unless missing or NhacCuaTui's logo; its SHA-1 goes to sha[0]. */
    private static byte[] embedded(String path, String[] sha) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        FileInputStream in = null;
        try {
            in = new FileInputStream(path);
            r.setDataSource(in.getFD());
            byte[] data = r.getEmbeddedPicture();
            if (data == null) return null;
            sha[0] = sha1Hex(data);
            return sha[0].equals(NCT_LOGO_SHA1) ? null : data;
        } catch (Exception e) {
            return null;
        } finally {
            try { r.release(); } catch (RuntimeException ignored) { }
            if (in != null) try { in.close(); } catch (IOException ignored) { }
        }
    }

    private String coverFor(String dir) {
        if (dir == null) return null;
        String hit = dirCover.get(dir);
        if (hit != null) return hit.isEmpty() ? null : hit;
        String best = "";
        int bestRank = Integer.MAX_VALUE;
        File[] files = new File(dir).listFiles();
        if (files != null) {
            for (File f : files) {
                String n = f.getName().toLowerCase();
                if (!(n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png"))) continue;
                for (int i = 0; i < COVER_NAMES.length; i++) {
                    if (n.startsWith(COVER_NAMES[i]) && !n.contains("small")) {
                        if (i < bestRank) {
                            bestRank = i;
                            best = f.getPath();
                        }
                        break;
                    }
                }
            }
        }
        dirCover.put(dir, best);
        return best.isEmpty() ? null : best;
    }

    private static Bitmap decodeBytes(byte[] data, int size) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        o.inSampleSize = sampleSize(o.outWidth, o.outHeight, size);
        o.inJustDecodeBounds = false;
        return BitmapFactory.decodeByteArray(data, 0, data.length, o);
    }

    private static Bitmap decodeFile(String path, int size) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        o.inSampleSize = sampleSize(o.outWidth, o.outHeight, size);
        o.inJustDecodeBounds = false;
        return BitmapFactory.decodeFile(path, o);
    }

    private static int sampleSize(int w, int h, int target) {
        int s = 1;
        while (Math.min(w, h) / (s * 2) >= target) s *= 2;
        return s;
    }

    private static Bitmap cropScale(Bitmap b, int size) {
        int side = Math.min(b.getWidth(), b.getHeight());
        int x = (b.getWidth() - side) / 2, y = (b.getHeight() - side) / 2;
        Matrix m = new Matrix();
        float s = size / (float) side;
        m.setScale(s, s);
        return Bitmap.createBitmap(b, x, y, side, side, m, true);
    }

    private static Bitmap shape(Bitmap src, boolean circle, float radius) {
        Bitmap out = Bitmap.createBitmap(src.getWidth(), src.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        p.setShader(new BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        RectF r = new RectF(0, 0, src.getWidth(), src.getHeight());
        if (circle) c.drawOval(r, p);
        else c.drawRoundRect(r, radius, radius, p);
        return out;
    }

    private static Bitmap blur(Bitmap src) {
        final int n = 36;
        Bitmap small = Bitmap.createScaledBitmap(src, n, n, true);
        int[] px = new int[n * n];
        int[] tmp = new int[n * n];
        small.getPixels(px, 0, n, 0, 0, n, n);
        for (int pass = 0; pass < 3; pass++) boxBlur(px, tmp, n, n, 3);
        return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888);
    }

    private static void boxBlur(int[] px, int[] tmp, int w, int h, int r) {
        int div = 2 * r + 1;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int rs = 0, gs = 0, bs = 0;
                for (int k = -r; k <= r; k++) {
                    int c = px[y * w + Math.max(0, Math.min(w - 1, x + k))];
                    rs += (c >> 16) & 0xFF;
                    gs += (c >> 8) & 0xFF;
                    bs += c & 0xFF;
                }
                tmp[y * w + x] = 0xFF000000 | ((rs / div) << 16) | ((gs / div) << 8) | (bs / div);
            }
        }
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int rs = 0, gs = 0, bs = 0;
                for (int k = -r; k <= r; k++) {
                    int c = tmp[Math.max(0, Math.min(h - 1, y + k)) * w + x];
                    rs += (c >> 16) & 0xFF;
                    gs += (c >> 8) & 0xFF;
                    bs += c & 0xFF;
                }
                px[y * w + x] = 0xFF000000 | ((rs / div) << 16) | ((gs / div) << 8) | (bs / div);
            }
        }
    }

    /** The dominant vivid hue of the art, made bright enough to read on the dark background. */
    private static int accentOf(Bitmap src) {
        final int n = 24;
        Bitmap small = Bitmap.createScaledBitmap(src, n, n, true);
        int[] px = new int[n * n];
        small.getPixels(px, 0, n, 0, 0, n, n);
        float[] weight = new float[36], hueSum = new float[36], satSum = new float[36];
        float[] hsv = new float[3];
        for (int c : px) {
            Color.colorToHSV(c, hsv);
            float s = hsv[1], v = hsv[2];
            if (v < 0.22f || s < 0.2f) continue;
            float w = s * v;
            int bin = Math.min(35, (int) (hsv[0] / 10f));
            weight[bin] += w;
            hueSum[bin] += hsv[0] * w;
            satSum[bin] += s * w;
        }
        int best = 0;
        for (int i = 1; i < 36; i++) if (weight[i] > weight[best]) best = i;
        if (weight[best] < 4f) return Ui.DEFAULT_ACCENT;
        float hue = hueSum[best] / weight[best];
        float sat = Math.max(0.45f, Math.min(0.72f, satSum[best] / weight[best]));
        if (hue > 200 && hue < 290) sat = Math.min(sat, 0.5f); // deep blues/purples read poorly on near-black
        return Ui.hsv(hue, sat, 0.96f);
    }
}
