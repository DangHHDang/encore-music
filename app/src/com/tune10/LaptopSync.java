package com.tune10;

import android.net.Uri;
import android.os.Environment;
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
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URL;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Downloads everything tools/serve.py offers (music and .lrc files) into the phone's music folder.
 * The laptop sits next to the phone on the USB link (169.254.x.y, usually one address away), so it is found
 * by probing the neighbours of the phone's own link-local addresses.
 */
final class LaptopSync {
    interface Listener {
        void onStatus(String text);

        void onFound(String host);

        /** Downloading file number index (from 0) of total; percent of that file so far. */
        void onProgress(int index, int total, String name, int percent);

        /** A file was saved (a song or its .lrc), as soon as it is complete. */
        void onSaved(String path);

        /** error is null on success; notFound means no laptop answered, so the caller can ask for an address. */
        void onDone(int downloaded, int skipped, String error, boolean notFound);
    }

    static final int PORT = 8000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean cancelled;

    void cancel() {
        cancelled = true;
    }

    /**
     * Key for a song already on the phone: the same file name elsewhere is the same song. Size is left out
     * because the laptop may have cleaned the copy it sends (tools/nct_clean.py), changing it.
     */
    static String haveKey(String fileName) {
        return fileName.toLowerCase();
    }

    /**
     * have: haveKey of every song in the library, to that song's path on the phone. One found elsewhere on the
     * phone is not downloaded; one already in the music folder is downloaded again only when its size differs,
     * to pick up the cleaned copy. An .lrc goes next to its song wherever that is, or the app would not find it.
     */
    void start(final String preferredHost, final Map<String, String> have, final Listener l) {
        Thread t = new Thread(() -> run(preferredHost, have, l), "laptop-sync");
        t.setDaemon(true);
        t.start();
    }

    private static String stem(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return (dot > 0 ? fileName.substring(0, dot) : fileName).toLowerCase();
    }

    /** Every way out ends in onDone, or the caller would wait forever and refuse to start another sync. */
    private void run(String preferredHost, Map<String, String> have, Listener l) {
        try {
            sync(preferredHost, have, l);
        } catch (RuntimeException e) {
            // A malformed list line or the like: a plain thread's exception would end the whole app.
            done(l, 0, 0, L.t("Lỗi khi nhận nhạc: ", "Error while receiving music:") + e, false);
        }
    }

    private void sync(String preferredHost, Map<String, String> have, Listener l) {
        HashMap<String, File> songDirs = new HashMap<>(); // stem of a song on the phone -> its folder
        for (String path : have.values()) {
            File f = new File(path);
            if (f.getParentFile() != null) songDirs.put(stem(f.getName()), f.getParentFile());
        }
        status(l, L.t("Đang tìm laptop qua cáp USB…", "Looking for the laptop over USB…"));
        String host = findServer(preferredHost);
        if (cancelled) {
            done(l, 0, 0, L.t("Đã hủy.", "Cancelled."), false);
            return;
        }
        if (host == null) {
            done(l, 0, 0, L.t("Không tìm thấy laptop. Kiểm tra cáp USB và máy chủ trên laptop (start-server.ps1).", "Laptop not found. Check the USB cable and the server on the laptop (start-server.ps1)."),
                    true);
            return;
        }
        final String found = host;
        main.post(() -> l.onFound(found));

        List<String[]> entries;
        try {
            entries = list(host);
        } catch (IOException e) {
            done(l, 0, 0, L.t("Không đọc được danh sách nhạc từ laptop: ", "Cannot read the music list from the laptop:") + e.getMessage(), false);
            return;
        }
        File dir = musicDir();
        int downloaded = 0, skipped = 0;
        for (int i = 0; i < entries.size() && !cancelled; i++) {
            long size = Long.parseLong(entries.get(i)[0]);
            String rel = entries.get(i)[1];
            File dest = new File(dir, rel);
            if (dest.getName().toLowerCase().endsWith(".lrc")) {
                File songDir = songDirs.get(stem(dest.getName()));
                if (songDir != null) dest = new File(songDir, dest.getName());
            }
            boolean upToDate = dest.isFile() && dest.length() == size;
            boolean elsewhere = !dest.exists() && have.containsKey(haveKey(dest.getName()));
            if (upToDate || elsewhere) {
                skipped++;
                continue;
            }
            try {
                download(host, rel, dest, size, i, entries.size(), l);
                downloaded++;
                final String saved = dest.getPath();
                main.post(() -> l.onSaved(saved));
            } catch (IOException e) {
                if (cancelled) break;
                done(l, downloaded, skipped, L.t("Lỗi khi tải ", "Error downloading") + dest.getName() + ": " + e.getMessage(), false);
                return;
            }
        }
        done(l, downloaded, skipped, cancelled ? L.t("Đã hủy.", "Cancelled.") : null, false);
    }

    /** The music folder BB10 shows in its own Music app; created if missing. */
    static File musicDir() {
        File base = Environment.getExternalStorageDirectory();
        File lower = new File(base, "music");
        if (lower.isDirectory()) return lower;
        File upper = new File(base, "Music");
        upper.mkdirs();
        return upper;
    }

    /** The laptop's address: preferred if it answers, else a neighbour on the USB link; null when none does. */
    String findServer(String preferred) {
        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        if (preferred != null && !preferred.trim().isEmpty()) candidates.add(preferred.trim());
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                Enumeration<InetAddress> addrs = ifaces.nextElement().getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!(a instanceof Inet4Address)) continue;
                    byte[] b = a.getAddress();
                    if ((b[0] & 0xFF) != 169 || (b[1] & 0xFF) != 254) continue;
                    int last = b[3] & 0xFF;
                    for (int d : new int[] {1, -1, 2, -2}) {
                        int n = last + d;
                        if (n > 0 && n < 255) candidates.add("169.254." + (b[2] & 0xFF) + "." + n);
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // No interface list: only the preferred host is tried.
        }
        for (String c : candidates) {
            if (cancelled) return null;
            if (answers(c)) return c;
        }
        return null;
    }

    private static boolean answers(String host) {
        HttpURLConnection c = null;
        try {
            c = open(host, "/api/list", 1500);
            return c.getResponseCode() == 200;
        } catch (IOException e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static List<String[]> list(String host) throws IOException {
        HttpURLConnection c = open(host, "/api/list", 5000);
        ArrayList<String[]> out = new ArrayList<>();
        try {
            if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                int tab = line.indexOf('\t');
                if (tab <= 0) continue;
                if (!line.substring(0, tab).matches("\\d{1,15}")) continue; // not a size: not a file line
                String rel = line.substring(tab + 1);
                // Never write outside the music folder, whatever the server sends.
                if (rel.startsWith("/") || java.util.Arrays.asList(rel.split("/")).contains("..")) continue;
                out.add(new String[] {line.substring(0, tab), rel});
            }
        } finally {
            c.disconnect();
        }
        return out;
    }

    private void download(String host, String rel, File dest, long size, int index, int total, Listener l)
            throws IOException {
        progress(l, index, total, dest.getName(), 0);
        StringBuilder path = new StringBuilder("/music");
        for (String seg : rel.split("/")) path.append('/').append(Uri.encode(seg));
        HttpURLConnection c = open(host, path.toString(), 10000);
        File part = new File(dest.getPath() + ".part");
        try {
            if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
            File parent = dest.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                throw new IOException(L.t("không tạo được thư mục ", "cannot create the folder") + parent.getName());
            }
            InputStream in = c.getInputStream();
            OutputStream out = new FileOutputStream(part);
            try {
                byte[] buf = new byte[64 * 1024];
                long done = 0, lastReport = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancelled) throw new IOException("cancelled");
                    out.write(buf, 0, n);
                    done += n;
                    long now = android.os.SystemClock.uptimeMillis();
                    if (now - lastReport > 300) {
                        lastReport = now;
                        progress(l, index, total, dest.getName(), size > 0 ? (int) (done * 100 / size) : 0);
                    }
                }
            } finally {
                out.close();
                in.close();
            }
            if (dest.exists() && !dest.delete()) throw new IOException(L.t("không ghi đè được file cũ", "cannot replace the old file"));
            if (!part.renameTo(dest)) throw new IOException(L.t("không lưu được file", "cannot save the file"));
        } finally {
            c.disconnect();
            if (part.exists()) part.delete();
        }
    }

    private static HttpURLConnection open(String host, String path, int timeoutMs) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("http://" + host + ":" + PORT + path).openConnection();
        c.setConnectTimeout(timeoutMs);
        c.setReadTimeout(timeoutMs);
        c.setUseCaches(false);
        return c;
    }

    private void status(final Listener l, final String text) {
        main.post(() -> {
            if (!cancelled) l.onStatus(text);
        });
    }

    private void progress(final Listener l, final int index, final int total, final String name, final int pct) {
        main.post(() -> {
            if (!cancelled) l.onProgress(index, total, name, pct);
        });
    }

    private void done(final Listener l, final int downloaded, final int skipped, final String error,
                      final boolean notFound) {
        main.post(() -> l.onDone(downloaded, skipped, error, notFound));
    }
}
