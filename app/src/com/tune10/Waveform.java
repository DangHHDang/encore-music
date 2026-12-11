package com.tune10;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A song's loudness at BARS evenly spaced points, for the waveform seek bar, and its overall loudness in LUFS,
 * for evening out the volume between songs. Rather than decoding the whole file, it seeks to each point and
 * decodes a few frames there, which takes a second or two on the phone. Results are kept in memory and in the
 * cache folder, keyed by path, size and modification time.
 */
final class Waveform {
    interface Callback {
        /** levels: 0..1 per bar, or null when the file could not be read. */
        void onWaveform(String path, float[] levels);
    }

    interface LoudnessCallback {
        /** lufs: the song's integrated loudness (ITU BS.1770), or NaN when it could not be measured. */
        void onLoudness(String path, float lufs);
    }

    /** What one analysis yields. levels is null for a silent song, lufs NaN when unmeasured. */
    private static final class Result {
        final float[] levels;
        final float lufs;
        /** For a file that could not be read: when (uptime ms), so it is retried later; 0 otherwise. */
        final long failedAt;

        Result(float[] levels, float lufs) {
            this(levels, lufs, 0);
        }

        private Result(float[] levels, float lufs, long failedAt) {
            this.levels = levels;
            this.lufs = lufs;
            this.failedAt = failedAt;
        }

        static Result failed() {
            return new Result(null, Float.NaN, SystemClock.uptimeMillis());
        }

        /**
         * Whether to use this rather than analyse again. A failure is kept a minute, so the screen and the
         * player asking at once decode a bad file once, yet a decoder that was only busy gets another try.
         */
        static boolean usable(Result r) {
            return r != null && (r.failedAt == 0 || SystemClock.uptimeMillis() - r.failedAt < 60_000);
        }
    }

    private interface ResultCallback {
        void done(Result r);
    }

    static final int BARS = 120;
    /**
     * Short snippets spread through each bar's stretch of the song. Many short ones follow the song far
     * better than one long one, which may land on a beat or between beats: checked against fully decoded
     * songs on a laptop, 6 x 4096 samples matched at 0.92-0.95 where 0.6.8's 1 x 8192 matched at 0.44-0.69.
     */
    private static final int SNIPPETS_PER_BAR = 6;
    /** 16-bit samples measured per snippet: about 0.05 s of stereo at 44.1 kHz. */
    private static final int SAMPLES_PER_POINT = 4096;
    /**
     * Decoded buffers thrown away after each seek. An MP3 decoder needs a frame or two to warm up after a
     * jump and gives silence meanwhile; measuring that made most of the bar read as silent (0.6.7).
     */
    private static final int WARMUP_BUFFERS = 2;
    private static final long TIMEOUT_US = 10_000;
    /**
     * Frames at the start of each snippet that only settle the loudness filters, which start from rest: the
     * 38 Hz high-pass would otherwise turn the snippet's first sample into a burst of false energy.
     */
    private static final int FILTER_WARMUP_FRAMES = 512;
    /** Bump when the analysis changes, so results cached by an older version are not reused. */
    private static final String CACHE_VERSION = "v4_";
    /** Cache file: BARS level bytes, then the loudness in hundredths of a LU as a big-endian short. */
    private static final int CACHE_BYTES = BARS + 2;
    private static final short NO_LOUDNESS = Short.MIN_VALUE;

    private static Waveform instance;

    static Waveform get(Context c) {
        if (instance == null) instance = new Waveform(c.getApplicationContext());
        return instance;
    }

    private final File dir;
    private final Handler main = new Handler(Looper.getMainLooper());
    /** The song being played: its waveform is wanted now. */
    private final ExecutorService worker = thread("waveform", android.os.Process.THREAD_PRIORITY_BACKGROUND);
    /** Songs just received from the laptop, measured ahead of time on their own thread so they never delay the above. */
    private final ExecutorService ahead = thread("waveform-ahead", android.os.Process.THREAD_PRIORITY_LOWEST);

    private static ExecutorService thread(final String name, final int priority) {
        return Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(() -> {
                android.os.Process.setThreadPriority(priority);
                r.run();
            }, name);
            t.setDaemon(true);
            return t;
        });
    }
    /** Key of the song last asked for through fetch(): older requests still queued are skipped. */
    private volatile String latest;
    private final Map<String, Result> mem =new LinkedHashMap<String, Result>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Result> e) {
            return size() > 40;
        }
    };

    private Waveform(Context app) {
        dir = new File(app.getCacheDir(), "waves");
        ahead.execute(this::removeOldVersions);
    }

    /** Deletes levels cached by an older analysis (0.6.7 had no prefix, 0.6.8 "v2_"): they are never read. */
    private void removeOldVersions() {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (!f.getName().startsWith(CACHE_VERSION)) f.delete();
        }
    }

    /** Calls back on the main thread, at once if the levels are known. */
    void load(final String path, final Callback cb) {
        fetch(path, r -> cb.onWaveform(path, r == null ? null : r.levels));
    }

    /** The song's loudness; calls back on the main thread, at once if it is known. */
    void loudness(final String path, final LoudnessCallback cb) {
        fetch(path, r -> cb.onLoudness(path, r == null ? Float.NaN : r.lufs));
    }

    private void fetch(final String path, final ResultCallback cb) {
        final String key = key(path);
        Result hit;
        synchronized (mem) {
            hit = mem.get(key);
        }
        if (Result.usable(hit)) {
            cb.done(hit);
            return;
        }
        latest = key;
        // One thread, so a second request for the same song (the screen and the player both ask) finds the
        // first one's result in memory instead of analysing again.
        worker.execute(() -> {
            Result r;
            synchronized (mem) {
                r = mem.get(key);
            }
            if (!Result.usable(r)) r = readCache(key);
            if (r == null) {
                // Skipping quickly through songs queues a request per song; only the newest is still wanted,
                // and both callers ignore results for a song that is no longer playing.
                if (!key.equals(latest)) return;
                r = analyse(path);
                if (r != null) writeCache(key, r);
                else r = Result.failed();
            }
            synchronized (mem) {
                mem.put(key, r);
            }
            final Result result = r;
            main.post(() -> cb.done(result));
        });
    }

    /**
     * Measures and caches these songs in the background, so their waveform shows and their volume is right
     * from the first second when they are played.
     */
    void prepare(final java.util.List<String> paths) {
        for (final String path : paths) {
            ahead.execute(() -> {
                String key = key(path);
                synchronized (mem) {
                    if (Result.usable(mem.get(key))) return;
                }
                if (readCache(key) != null) return;
                Result r = analyse(path);
                if (r != null) {
                    writeCache(key, r);
                } else {
                    synchronized (mem) {
                        mem.put(key, Result.failed());
                    }
                }
            });
        }
    }

    /**
     * Cache key from the canonical path, size and date: BB10 shows the same file under more than one path, and
     * the copy laptop sync wrote must match the library's path for the same file.
     */
    private static String key(String path) {
        File f = new File(path);
        String id;
        try {
            id = f.getCanonicalPath();
        } catch (IOException e) {
            id = path;
        }
        return CACHE_VERSION + Integer.toHexString(id.hashCode()) + "_" + f.length() + "_" + f.lastModified();
    }

    private Result readCache(String key) {
        File f = new File(dir, key);
        if (f.length() != CACHE_BYTES) return null;
        byte[] b = new byte[CACHE_BYTES];
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            if (in.read(b) != CACHE_BYTES) return null;
        } catch (IOException e) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) { }
        }
        float[] levels = new float[BARS];
        boolean any = false;
        for (int i = 0; i < BARS; i++) {
            levels[i] = (b[i] & 0xFF) / 255f;
            any |= b[i] != 0;
        }
        short lu = (short) (((b[BARS] & 0xFF) << 8) | (b[BARS + 1] & 0xFF));
        return new Result(any ? levels : null, lu == NO_LOUDNESS ? Float.NaN : lu / 100f);
    }

    private void writeCache(String key, Result r) {
        if (!dir.isDirectory() && !dir.mkdirs()) return;
        byte[] b = new byte[CACHE_BYTES];
        if (r.levels != null) {
            for (int i = 0; i < BARS; i++) b[i] = (byte) Math.round(r.levels[i] * 255);
        }
        short lu = Float.isNaN(r.lufs) ? NO_LOUDNESS
                : (short) Math.max(-32000, Math.min(32000, Math.round(r.lufs * 100)));
        b[BARS] = (byte) (lu >> 8);
        b[BARS + 1] = (byte) lu;
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(new File(dir, key));
            out.write(b);
        } catch (IOException ignored) {
            // Only a cache: it is analysed again next time.
        } finally {
            if (out != null) try { out.close(); } catch (IOException ignored) { }
        }
    }

    // ---- worker thread ----

    private static Result analyse(String path) {
        MediaExtractor ex = null;
        MediaCodec codec = null;
        try {
            ex = new MediaExtractor();
            ex.setDataSource(path);
            MediaFormat format = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    ex.selectTrack(i);
                    format = f;
                    break;
                }
            }
            if (format == null || !format.containsKey(MediaFormat.KEY_DURATION)) return null;
            long durationUs = format.getLong(MediaFormat.KEY_DURATION);
            if (durationUs <= 0) return null;
            String mime = format.getString(MediaFormat.KEY_MIME);
            boolean raw = "audio/raw".equals(mime); // FLAC and WAV come out of the extractor already decoded
            if (!raw) {
                codec = MediaCodec.createDecoderByType(mime);
                codec.configure(format, null, null, 0);
                codec.start();
            }
            // {sample rate, channels}; the decoder may report different ones once it starts.
            int[] fmt = {format.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                    ? format.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100,
                    format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                            ? format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2};
            short[] snippet = new short[SAMPLES_PER_POINT];
            // One read buffer for all 720 snippets of a FLAC/WAV, not 64 KB of garbage each.
            ByteBuffer rawBuf = raw ? ByteBuffer.allocate(64 * 1024) : null;
            float[] rms = new float[BARS];
            double[] power = new double[BARS]; // K-weighted, summed over channels
            KWeighting kw = null;
            long points = (long) BARS * SNIPPETS_PER_BAR;
            for (int i = 0; i < BARS; i++) {
                double meanSquare = 0, weighted = 0;
                for (int j = 0; j < SNIPPETS_PER_BAR; j++) {
                    long at = durationUs * (2L * (i * SNIPPETS_PER_BAR + j) + 1) / (2L * points);
                    int n = raw ? rawSnippet(ex, at, snippet, rawBuf) : decodedSnippet(ex, codec, at, snippet, fmt);
                    meanSquare += meanSquare(snippet, n);
                    if (kw == null || kw.rate != fmt[0]) kw = new KWeighting(fmt[0]);
                    weighted += kw.power(snippet, n, Math.max(1, fmt[1]));
                }
                rms[i] = (float) Math.sqrt(meanSquare / SNIPPETS_PER_BAR);
                power[i] = weighted / SNIPPETS_PER_BAR;
            }
            return new Result(shape(rms), integratedLoudness(power));
        } catch (Throwable t) {
            // Includes a runtime without MediaCodec or without a decoder for this type: no waveform.
            return null;
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (RuntimeException ignored) { }
                codec.release();
            }
            if (ex != null) ex.release();
        }
    }

    /** Decodes up to out.length interleaved 16-bit samples at atUs into out; returns how many. */
    private static int decodedSnippet(MediaExtractor ex, MediaCodec codec, long atUs, short[] out, int[] fmt) {
        ex.seekTo(atUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        codec.flush();
        ByteBuffer[] inputs = codec.getInputBuffers();
        ByteBuffer[] outputs = codec.getOutputBuffers();
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        int count = 0, skipped = 0;
        boolean inputDone = false;
        for (int tries = 0; tries < 400 && count < out.length; tries++) {
            if (!inputDone) {
                int in = codec.dequeueInputBuffer(TIMEOUT_US);
                if (in >= 0) {
                    ByteBuffer b = inputs[in];
                    b.clear();
                    int n = ex.readSampleData(b, 0);
                    if (n < 0) {
                        codec.queueInputBuffer(in, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        inputDone = true;
                    } else {
                        codec.queueInputBuffer(in, 0, n, ex.getSampleTime(), 0);
                        ex.advance();
                    }
                }
            }
            int o = codec.dequeueOutputBuffer(info, TIMEOUT_US);
            if (o >= 0) {
                if (info.size > 0 && skipped < WARMUP_BUFFERS) {
                    skipped++;
                } else if (info.size > 0) {
                    ByteBuffer b = outputs[o];
                    b.position(info.offset);
                    b.limit(info.offset + info.size);
                    count += copy(b, out, count);
                }
                codec.releaseOutputBuffer(o, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
            } else if (o == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) {
                outputs = codec.getOutputBuffers();
            } else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat f = codec.getOutputFormat();
                if (f.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt[0] = f.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                if (f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt[1] = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            }
        }
        return count;
    }

    private static int rawSnippet(MediaExtractor ex, long atUs, short[] out, ByteBuffer buf) {
        ex.seekTo(atUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
        buf.clear();
        int n = ex.readSampleData(buf, 0);
        if (n <= 0) return 0;
        buf.position(0);
        buf.limit(n);
        return copy(buf, out, 0);
    }

    /** Copies 16-bit samples from b into out from offset on, as many as fit; returns how many. */
    private static int copy(ByteBuffer b, short[] out, int offset) {
        java.nio.ShortBuffer s = b.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
        int n = Math.min(s.remaining(), out.length - offset);
        s.get(out, offset, n);
        return n;
    }

    /** Mean of the squared samples, scaled to -1..1: what the waveform bars are drawn from. */
    private static double meanSquare(short[] s, int n) {
        if (n == 0) return 0;
        double sum = 0;
        for (int i = 0; i < n; i++) {
            double v = s[i] / 32768.0;
            sum += v * v;
        }
        return sum / n;
    }

    /**
     * ITU BS.1770 integrated loudness from per-bar K-weighted power: bars below -70 LUFS are dropped, then
     * those more than 10 LU below the rest. Each bar holds six snippets spread over 1/120 of the song; checked
     * on a laptop against the full measurement (400 ms blocks over the whole song), it agreed within 0.1 LU.
     */
    private static float integratedLoudness(double[] power) {
        double sum = 0;
        int n = 0;
        for (double p : power) {
            if (lufs(p) > -70) {
                sum += p;
                n++;
            }
        }
        if (n == 0) return Float.NaN;
        double relative = lufs(sum / n) - 10;
        sum = 0;
        n = 0;
        for (double p : power) {
            if (lufs(p) > -70 && lufs(p) > relative) {
                sum += p;
                n++;
            }
        }
        return n == 0 ? Float.NaN : (float) lufs(sum / n);
    }

    private static double lufs(double power) {
        return power <= 0 ? -200 : -0.691 + 10 * Math.log10(power);
    }

    /**
     * BS.1770's K-weighting (a high shelf near 1.7 kHz, then a 38 Hz high-pass), with coefficients for any
     * sample rate as libebur128 derives them. Bass-heavy remixes measure as loud as they sound, not louder.
     */
    private static final class KWeighting {
        final int rate;
        private final double[] shelf, highPass; // b0, b1, b2, a1, a2

        KWeighting(int rate) {
            this.rate = rate;
            double f0 = 1681.974450955533, g = 3.999843853973347, q = 0.7071752369554196;
            double k = Math.tan(Math.PI * f0 / rate);
            double vh = Math.pow(10, g / 20), vb = Math.pow(vh, 0.4996667741545416);
            double a0 = 1 + k / q + k * k;
            shelf = new double[] {(vh + vb * k / q + k * k) / a0, 2 * (k * k - vh) / a0,
                    (vh - vb * k / q + k * k) / a0, 2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0};
            f0 = 38.13547087602444;
            q = 0.5003270373238773;
            k = Math.tan(Math.PI * f0 / rate);
            a0 = 1 + k / q + k * k;
            highPass = new double[] {1, -2, 1, 2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0};
        }

        /**
         * Mean K-weighted power of an interleaved snippet, summed over its channels. A mono song counts twice,
         * since the phone plays it on both speakers.
         */
        double power(short[] s, int n, int channels) {
            int frames = n / channels;
            int used = frames - FILTER_WARMUP_FRAMES;
            if (used <= 0) return 0;
            int measured = Math.min(channels, 2);
            double total = 0;
            for (int ch = 0; ch < measured; ch++) {
                double x1 = 0, x2 = 0, y1 = 0, y2 = 0, z1 = 0, z2 = 0, sum = 0;
                for (int f = 0; f < frames; f++) {
                    double x = s[f * channels + ch] / 32768.0;
                    double y = shelf[0] * x + shelf[1] * x1 + shelf[2] * x2 - shelf[3] * y1 - shelf[4] * y2;
                    x2 = x1;
                    x1 = x;
                    double z = y - 2 * y1 + y2 - highPass[3] * z1 - highPass[4] * z2;
                    y2 = y1;
                    y1 = y;
                    z2 = z1;
                    z1 = z;
                    if (f >= FILTER_WARMUP_FRAMES) sum += z * z;
                }
                total += sum / used;
            }
            return channels == 1 ? total * 2 : total;
        }
    }

    /**
     * Scales to the loudest point, then stretches the range from just under the quietest tenth up to the top.
     * A remix mastered loud nearly throughout would otherwise draw as an even wall of tall bars; stretched,
     * its intro and breaks still show. Near-silence stays a dot.
     */
    private static float[] shape(float[] rms) {
        float max = 0;
        for (float v : rms) max = Math.max(max, v);
        if (max <= 0) return null;
        float[] rel = new float[rms.length];
        for (int i = 0; i < rms.length; i++) rel[i] = rms[i] / max;
        float[] sorted = rel.clone();
        java.util.Arrays.sort(sorted);
        float floor = 0.85f * sorted[sorted.length / 10];
        float[] out = new float[rms.length];
        for (int i = 0; i < rms.length; i++) {
            if (rel[i] < 0.02f) continue; // silence: a dot
            float s = Math.max(0f, (rel[i] - floor) / (1f - floor));
            out[i] = 0.12f + 0.88f * (float) Math.pow(s, 0.8);
        }
        return out;
    }
}
