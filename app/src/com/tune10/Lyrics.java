package com.tune10;

import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Lyrics from an .lrc file with the same name as the song, in the same folder. */
final class Lyrics {
    interface Callback {
        /** lyrics is null when the song has no .lrc file or it is empty. */
        void onLyrics(Track t, Lyrics lyrics);
    }

    private static final Pattern TIME = Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?\\]");
    private static final Pattern OFFSET = Pattern.compile("(?i)\\[offset:\\s*([+-]?\\d+)\\s*\\]");
    private static final Pattern META = Pattern.compile("^\\[[a-zA-Z#]+:.*\\]$");
    private static final int MAX_BYTES = 512 * 1024;
    private static final Lyrics NONE = new Lyrics(new long[0], new String[0], false);

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "lyrics");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<String, Lyrics> CACHE = Collections.synchronizedMap(
            new LinkedHashMap<String, Lyrics>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Lyrics> e) {
                    return size() > 24;
                }
            });

    /** Line start times in ms, ascending; empty when the file has no timestamps. */
    final long[] times;
    final String[] lines;
    final boolean synced;

    private Lyrics(long[] times, String[] lines, boolean synced) {
        this.times = times;
        this.lines = lines;
        this.synced = synced;
    }

    static void load(final Track t, final Callback cb) {
        Lyrics cached = CACHE.get(t.path);
        if (cached != null) {
            cb.onLyrics(t, cached == NONE ? null : cached);
            return;
        }
        EXEC.execute(() -> {
            Lyrics l = null;
            try {
                File f = find(t.path);
                if (f != null) l = parse(read(f));
            } catch (IOException | RuntimeException ignored) {
                // Unreadable file: treat as no lyrics.
            }
            final Lyrics result = l == null || l.lines.length == 0 ? NONE : l;
            CACHE.put(t.path, result);
            MAIN.post(() -> cb.onLyrics(t, result == NONE ? null : result));
        });
    }

    /** Forgets every song's lyrics, found or not: called when an .lrc file arrives, so it is read next time. */
    static void forgetAll() {
        CACHE.clear();
    }

    /** Index of the line playing at ms, or -1 before the first line. */
    int lineAt(long ms) {
        int lo = 0, hi = times.length - 1, ans = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (times[mid] <= ms) {
                ans = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return ans;
    }

    private static File find(String audioPath) {
        File audio = new File(audioPath);
        String name = audio.getName();
        int dot = name.lastIndexOf('.');
        String want = (dot > 0 ? name.substring(0, dot) : name) + ".lrc";
        File[] files = audio.getParentFile() == null ? null : audio.getParentFile().listFiles();
        if (files == null) return null;
        for (File f : files) if (f.getName().equalsIgnoreCase(want)) return f;
        return null;
    }

    private static String read(File f) throws IOException {
        int len = (int) Math.min(f.length(), MAX_BYTES);
        byte[] b = new byte[len];
        FileInputStream in = new FileInputStream(f);
        try {
            int off = 0;
            while (off < len) {
                int n = in.read(b, off, len - off);
                if (n < 0) break;
                off += n;
            }
            len = off;
        } finally {
            in.close();
        }
        if (len >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) {
            return new String(b, 3, len - 3, "UTF-8");
        }
        if (len >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) return new String(b, 2, len - 2, "UTF-16LE");
        if (len >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) return new String(b, 2, len - 2, "UTF-16BE");
        try {
            return Charset.forName("UTF-8").newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(b, 0, len)).toString();
        } catch (CharacterCodingException e) {
            // Older Vietnamese files are often Windows-1258.
            String legacy = Charset.isSupported("windows-1258") ? "windows-1258" : "windows-1252";
            return new String(b, 0, len, legacy);
        }
    }

    static Lyrics parse(String text) {
        long offset = 0;
        Matcher om = OFFSET.matcher(text);
        if (om.find()) {
            try {
                offset = Long.parseLong(om.group(1));
            } catch (NumberFormatException ignored) { }
        }
        final ArrayList<long[]> stamps = new ArrayList<>(); // {time, index into texts}
        ArrayList<String> texts = new ArrayList<>();
        ArrayList<String> plain = new ArrayList<>();
        for (String raw : text.split("\r\n|\r|\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            Matcher m = TIME.matcher(line);
            int end = 0;
            ArrayList<Long> lineTimes = new ArrayList<>();
            while (m.find() && m.start() == end) {
                long min = Long.parseLong(m.group(1));
                long sec = Long.parseLong(m.group(2));
                String frac = m.group(3);
                long ms = 0;
                if (frac != null) {
                    ms = Long.parseLong(frac);
                    if (frac.length() == 1) ms *= 100;
                    else if (frac.length() == 2) ms *= 10;
                }
                lineTimes.add(min * 60000 + sec * 1000 + ms);
                end = m.end();
            }
            if (!lineTimes.isEmpty()) {
                String words = line.substring(end).trim();
                texts.add(words.isEmpty() ? "♪" : words);
                for (long tm : lineTimes) stamps.add(new long[] {Math.max(0, tm - offset), texts.size() - 1});
            } else if (!META.matcher(line).matches()) {
                plain.add(line);
            }
        }
        if (!stamps.isEmpty()) {
            Collections.sort(stamps, (a, b) -> a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : 0);
            long[] times = new long[stamps.size()];
            String[] lines = new String[stamps.size()];
            for (int i = 0; i < stamps.size(); i++) {
                times[i] = stamps.get(i)[0];
                lines[i] = texts.get((int) stamps.get(i)[1]);
            }
            return new Lyrics(times, lines, true);
        }
        return new Lyrics(new long[0], plain.toArray(new String[0]), false);
    }
}
