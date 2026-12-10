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
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Downloads everything tools/serve.py offers (music and .lrc files) into the phone's music folder.
 * The laptop sits next to the phone on the USB link (169.254.x.y, usually one address away), so it is found
 * by probing the neighbours of the phone's own link-local addresses.
 */
final class LaptopSync {
    interface Listener {
        void onStatus(String text);

        void onFound(String host);

        /** error is null on success; notFound means no laptop answered, so the caller can ask for an address. */
        void onDone(int downloaded, int skipped, String error, boolean notFound);
    }

    static final int PORT = 8000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean cancelled;

    void cancel() {
        cancelled = true;
    }

    void start(final String preferredHost, final Listener l) {
        Thread t = new Thread(() -> run(preferredHost, l), "laptop-sync");
        t.setDaemon(true);
        t.start();
    }

    private void run(String preferredHost, Listener l) {
        status(l, "Đang tìm laptop qua cáp USB…");
        String host = findServer(preferredHost);
        if (cancelled) return;
        if (host == null) {
            done(l, 0, 0, "Không tìm thấy laptop. Kiểm tra cáp USB và máy chủ trên laptop (start-server.ps1).",
                    true);
            return;
        }
        final String found = host;
        main.post(() -> l.onFound(found));

        List<String[]> entries;
        try {
            entries = list(host);
        } catch (IOException e) {
            done(l, 0, 0, "Không đọc được danh sách nhạc từ laptop: " + e.getMessage(), false);
            return;
        }
        File dir = musicDir();
        int downloaded = 0, skipped = 0;
        for (int i = 0; i < entries.size() && !cancelled; i++) {
            long size = Long.parseLong(entries.get(i)[0]);
            String rel = entries.get(i)[1];
            File dest = new File(dir, rel);
            if (dest.isFile() && dest.length() == size) {
                skipped++;
                continue;
            }
            String label = "Đang tải " + (i + 1) + "/" + entries.size() + "\n" + dest.getName();
            try {
                download(host, rel, dest, size, label, l);
                downloaded++;
            } catch (IOException e) {
                if (cancelled) break;
                done(l, downloaded, skipped, "Lỗi khi tải " + dest.getName() + ": " + e.getMessage(), false);
                return;
            }
        }
        done(l, downloaded, skipped, cancelled ? "Đã hủy." : null, false);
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

    private String findServer(String preferred) {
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

    private void download(String host, String rel, File dest, long size, String label, Listener l)
            throws IOException {
        StringBuilder path = new StringBuilder("/music");
        for (String seg : rel.split("/")) path.append('/').append(Uri.encode(seg));
        HttpURLConnection c = open(host, path.toString(), 10000);
        File part = new File(dest.getPath() + ".part");
        try {
            if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
            File parent = dest.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                throw new IOException("không tạo được thư mục " + parent.getName());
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
                        int pct = size > 0 ? (int) (done * 100 / size) : 0;
                        status(l, label + "  (" + pct + "%)");
                    }
                }
            } finally {
                out.close();
                in.close();
            }
            if (dest.exists() && !dest.delete()) throw new IOException("không ghi đè được file cũ");
            if (!part.renameTo(dest)) throw new IOException("không lưu được file");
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

    private void done(final Listener l, final int downloaded, final int skipped, final String error,
                      final boolean notFound) {
        main.post(() -> l.onDone(downloaded, skipped, error, notFound));
    }
}
