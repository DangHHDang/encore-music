package com.tune10;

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

/** Album art: the picture embedded in the file, else cover.jpg/folder.jpg next to it. */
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
    private final Map<String, String> dirCover = Collections.synchronizedMap(new HashMap<String, String>());
    private final ExecutorService thumbs = Executors.newFixedThreadPool(2, lowPriority("art"));
    private final ExecutorService now = Executors.newSingleThreadExecutor(lowPriority("art-now"));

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

    /** Shows the art in a list row; keeps the placeholder when there is none. */
    void load(final ImageView iv, final Track t, final int sizePx, final int shape, final float radiusPx,
              Drawable placeholder) {
        final String key = t.path + '|' + sizePx + '|' + shape;
        Bitmap cached = mem.get(key);
        iv.setTag(key);
        if (cached != null) {
            iv.setImageBitmap(cached);
            return;
        }
        iv.setImageDrawable(placeholder);
        if (noArt.contains(t.path)) return;
        thumbs.execute(() -> {
            if (!key.equals(iv.getTag())) return; // row was recycled while queued
            Bitmap raw = decodeSquare(t.path, sizePx);
            if (raw == null) {
                noArt.add(t.path);
                return;
            }
            final Bitmap shaped = shape(raw, shape == CIRCLE, radiusPx);
            mem.put(key, shaped);
            main.post(() -> {
                if (key.equals(iv.getTag())) iv.setImageBitmap(shaped);
            });
        });
    }

    /** Large art for the now-playing screen, plus a blurred copy and an accent colour taken from it. */
    void loadNow(final Track t, final int sizePx, final float radiusPx, final NowCallback cb) {
        now.execute(() -> {
            Bitmap raw = noArt.contains(t.path) ? null : decodeSquare(t.path, sizePx);
            Bitmap art = null, blurred = null;
            int accent = Ui.DEFAULT_ACCENT;
            if (raw != null) {
                art = shape(raw, false, radiusPx);
                blurred = blur(raw);
                accent = accentOf(raw);
            } else {
                noArt.add(t.path);
            }
            final Bitmap a = art, b = blurred;
            final int ac = accent;
            main.post(() -> cb.onNowArt(t, a, b, ac));
        });
    }

    // ---- worker threads ----

    private Bitmap decodeSquare(String path, int size) {
        try {
            byte[] data = embedded(path);
            Bitmap b = null;
            if (data != null) b = decodeBytes(data, size);
            if (b == null) {
                String cover = coverFor(new File(path).getParent());
                if (cover != null) b = decodeFile(cover, size);
            }
            return b == null ? null : cropScale(b, size);
        } catch (OutOfMemoryError e) {
            mem.evictAll();
            return null;
        }
    }

    private static byte[] embedded(String path) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        FileInputStream in = null;
        try {
            in = new FileInputStream(path);
            r.setDataSource(in.getFD());
            return r.getEmbeddedPicture();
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
