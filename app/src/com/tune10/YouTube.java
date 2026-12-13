package com.tune10;

import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * Songs from YouTube, through the laptop: tools/serve.py searches and downloads with yt-dlp, which Android 4.3
 * cannot run, and sends the audio as a tagged .m4a over the USB link. A song is saved in Music/YouTube as
 * "Title [id].m4a", so it joins the library and plays offline afterwards; the id in the name finds it again.
 */
final class YouTube {
    static final class Item {
        String id, title, channel;
        int seconds;
    }

    interface Done<T> {
        /** value is null when error is set; host is the laptop that answered, or null if none did. */
        void done(T value, String host, String error);
    }

    interface Progress {
        /** percent of the download to the phone, or -1 while the laptop is still getting the song. */
        void progress(int percent);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private volatile boolean cancelled;
    private volatile HttpURLConnection open;

    boolean cancelled() {
        return cancelled;
    }

    void cancel() {
        cancelled = true;
        HttpURLConnection c = open;
        if (c != null) c.disconnect();
    }

    static File dir() {
        return new File(LaptopSync.musicDir(), "YouTube");
    }

    /** The song already on the phone for a video, or null. */
    static File saved(String id) {
        File[] files = dir().listFiles();
        if (files == null) return null;
        String tag = "[" + id + "].m4a";
        for (File f : files) if (f.getName().endsWith(tag) && f.length() > 0) return f;
        return null;
    }

    /** Ids of the songs already on the phone, read with one listing for a whole page of results. */
    static java.util.Set<String> savedIds() {
        java.util.HashSet<String> ids = new java.util.HashSet<>();
        File[] files = dir().listFiles();
        if (files == null) return ids;
        for (File f : files) {
            String n = f.getName();
            if (n.endsWith("].m4a") && n.length() > 17 && n.charAt(n.length() - 17) == '[' && f.length() > 0) {
                ids.add(n.substring(n.length() - 16, n.length() - 5));
            }
        }
        return ids;
    }

    /** The path the library knows a saved file by: it walks the storage from its canonical root. */
    static String libraryPath(File f) {
        File parent = f.getParentFile();
        try {
            return parent == null ? f.getPath() : new File(parent.getCanonicalPath(), f.getName()).getPath();
        } catch (IOException e) {
            return f.getPath();
        }
    }

    static File fileFor(Item it) {
        String name = it.title.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]+", " ").replaceAll("\\s+", " ").trim();
        if (name.length() > 80) name = name.substring(0, 80).trim();
        if (name.isEmpty() || name.startsWith(".")) name = "YouTube";
        return new File(dir(), name + " [" + it.id + "].m4a");
    }

    void search(final String preferredHost, final String query, final Done<List<Item>> done) {
        start(() -> {
            String host = find(preferredHost);
            if (host == null) {
                post(done, null, null, notFound());
                return;
            }
            try {
                String body = text(get(host, "/api/yt/search?q=" + Uri.encode(query), 90_000));
                ArrayList<Item> items = new ArrayList<>();
                for (String line : body.split("\n")) {
                    String[] f = line.split("\t", -1);
                    if (f.length < 4 || !f[0].matches("[A-Za-z0-9_-]{11}") || !f[1].matches("\\d{1,7}")) continue;
                    Item it = new Item();
                    it.id = f[0];
                    it.seconds = Integer.parseInt(f[1]);
                    it.title = f[2].isEmpty() ? f[0] : f[2];
                    it.channel = f[3];
                    items.add(it);
                }
                post(done, items, host, null);
            } catch (IOException e) {
                post(done, null, host, failure(e));
            }
        });
    }

    /** Saves the song into Music/YouTube; done hears the saved file. */
    void fetch(final String preferredHost, final Item it, final Progress progress, final Done<File> done) {
        start(() -> {
            String host = find(preferredHost);
            if (host == null) {
                post(done, null, null, notFound());
                return;
            }
            File dest = fileFor(it);
            File part = new File(dest.getPath() + ".part");
            try {
                MAIN.post(() -> progress.progress(-1));
                // The laptop answers only once yt-dlp is done, which for a long video can take minutes.
                HttpURLConnection c = get(host, "/api/yt/get?id=" + it.id, 600_000);
                long size = c.getContentLength();
                File parent = dest.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                    throw new Shown(L.t("không tạo được thư mục ", "cannot create the folder") + parent.getName());
                }
                InputStream in = c.getInputStream();
                OutputStream out = new FileOutputStream(part);
                try {
                    byte[] buf = new byte[64 * 1024];
                    long got = 0, lastReport = 0;
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (cancelled) throw new IOException("cancelled");
                        out.write(buf, 0, n);
                        got += n;
                        long now = android.os.SystemClock.uptimeMillis();
                        if (size > 0 && now - lastReport > 250) {
                            lastReport = now;
                            final int pct = (int) (got * 100 / size);
                            MAIN.post(() -> progress.progress(pct));
                        }
                    }
                } finally {
                    out.close();
                    in.close();
                    c.disconnect();
                }
                if (size > 0 && part.length() != size) throw new Shown(L.t("file nhận về bị thiếu", "the file arrived incomplete"));
                if (dest.exists() && !dest.delete()) throw new Shown(L.t("không ghi đè được file cũ", "cannot replace the old file"));
                if (!part.renameTo(dest)) throw new Shown(L.t("không lưu được file", "cannot save the file"));
                post(done, dest, host, null);
            } catch (IOException e) {
                post(done, null, host, failure(e));
            } finally {
                if (part.exists()) part.delete();
            }
        });
    }

    /** A result's thumbnail JPEG from the laptop at host. Blocks: for a worker thread. */
    static byte[] thumb(String host, String id) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("http://" + host + ":" + LaptopSync.PORT
                + "/api/yt/thumb?id=" + id).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(20_000);
        try {
            if (c.getResponseCode() != 200) return null; // the laptop could not get it: no picture
            InputStream in = c.getInputStream();
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 2 * 1024 * 1024) return null;
            }
            return out.toByteArray();
        } finally {
            c.disconnect();
        }
    }

    private void start(Runnable work) {
        Thread t = new Thread(() -> {
            try {
                work.run();
            } catch (RuntimeException e) {
                // A plain thread's exception would end the whole app.
                android.util.Log.w("Encore", "YouTube", e);
            }
        }, "youtube");
        t.setDaemon(true);
        t.start();
    }

    private String find(String preferredHost) {
        return cancelled ? null : new LaptopSync().findServer(preferredHost);
    }

    /**
     * A failure written for the user (the laptop's message, or a file that could not be saved). Any other
     * IOException is the link itself (a timeout, the cable pulled), whose system text would show the laptop's
     * address: the user sees a plain "connection lost" instead, since to them this is YouTube, not a laptop.
     */
    private static final class Shown extends IOException {
        Shown(String message) {
            super(message);
        }
    }

    private static String notFound() {
        return L.t("Không kết nối được YouTube. Kiểm tra kết nối rồi thử lại.",
                "Cannot connect to YouTube. Check the connection and try again.");
    }

    private String failure(IOException e) {
        if (cancelled) return L.t("Đã hủy.", "Cancelled.");
        if (e instanceof Shown) return e.getMessage();
        android.util.Log.w("Encore", "YouTube link", e);
        return L.t("Mất kết nối với YouTube, thử lại.", "Lost the connection to YouTube; try again.");
    }

    /** The connection once it answered 200; otherwise the laptop's message (its body) as the exception. */
    private HttpURLConnection get(String host, String path, int readTimeoutMs) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("http://" + host + ":" + LaptopSync.PORT + path).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(readTimeoutMs);
        c.setUseCaches(false);
        open = c;
        if (cancelled) throw new IOException("cancelled");
        int code = c.getResponseCode();
        if (code == 200) return c;
        String message;
        try {
            InputStream err = c.getErrorStream();
            message = err == null ? "" : read(err).trim();
        } finally {
            c.disconnect();
        }
        if (code == 404) message = L.t("Cần cập nhật để dùng YouTube.", "An update is needed to use YouTube.");
        throw new Shown(message.isEmpty() ? L.t("YouTube báo lỗi ", "YouTube error ") + code : message);
    }

    private static String text(HttpURLConnection c) throws IOException {
        try {
            return read(c.getInputStream());
        } finally {
            c.disconnect();
        }
    }

    private static String read(InputStream in) throws IOException {
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        StringBuilder s = new StringBuilder();
        char[] buf = new char[4096];
        int n;
        while ((n = r.read(buf)) > 0) s.append(buf, 0, n);
        return s.toString();
    }

    private <T> void post(final Done<T> done, final T value, final String host, final String error) {
        MAIN.post(() -> done.done(value, host, error));
    }
}
