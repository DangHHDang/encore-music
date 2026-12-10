package com.tune10;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.media.MediaMetadataRetriever;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.text.CollationKey;
import java.text.Collator;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Music on the SD card and device storage. Scans on a worker thread; everything public is main-thread only. */
final class Library {
    interface Listener {
        void onLibraryChanged();

        void onScanStatus(String status, boolean scanning);
    }

    static final class Group {
        static final int ALBUM = 0, ARTIST = 1, FOLDER = 2;
        final int kind;
        final String key;
        String title;
        String subtitle;
        final ArrayList<Track> tracks = new ArrayList<>();

        Group(int kind, String key, String title) {
            this.kind = kind;
            this.key = key;
            this.title = title;
        }
    }

    private static final String SD_CARD = "/mnt/sdcard/external_sd";
    private static final String[] ROOT_CANDIDATES = {
            SD_CARD, "/sdcard/external_sd", "/storage/sdcard1", "/storage/extSdCard", "/mnt/extSdCard",
            "/mnt/external_sd", "/storage/external_SD", "/accounts/1000/removable/sdcard", "/accounts/1000/shared",
    };
    private static final String[] AUDIO_EXT = {".mp3", ".m4a", ".m4b", ".aac", ".flac", ".ogg", ".oga", ".wav"};
    private static final HashSet<String> SKIP_TOP = new HashSet<>();

    static {
        Collections.addAll(SKIP_TOP, "android", "lost.dir", "ringtones", "notifications", "alarms",
                "voice notes", "voice", "system volume information");
    }

    private static Library instance;

    static Library get(Context c) {
        if (instance == null) instance = new Library(c.getApplicationContext());
        return instance;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Handler worker;
    private final Db db;
    private final ArrayList<Listener> listeners = new ArrayList<>();
    private final Collator collator = Collator.getInstance(new Locale("vi", "VN"));

    // Main thread state.
    private List<Track> tracks = Collections.emptyList();
    private final HashMap<String, Track> byPath = new HashMap<>();
    private List<Group> albums, artists, folders;
    private List<String> roots = Collections.emptyList();
    private boolean started, scanning, loaded;
    private String status = "";

    // Worker thread state.
    private HashMap<String, Track> known = new HashMap<>();
    private Map<String, String[]> overrides = new HashMap<>();
    private final Context app;
    private final Collator workerCollator = Collator.getInstance(new Locale("vi", "VN"));

    private Library(Context app) {
        this.app = app;
        HandlerThread t = new HandlerThread("library", android.os.Process.THREAD_PRIORITY_BACKGROUND);
        t.start();
        worker = new Handler(t.getLooper());
        db = new Db(app);
        collator.setStrength(Collator.SECONDARY);
        workerCollator.setStrength(Collator.SECONDARY);
    }

    void addListener(Listener l) {
        listeners.add(l);
    }

    void removeListener(Listener l) {
        listeners.remove(l);
    }

    /** Loads the cache, shows it, then rescans the storage once per process. */
    void start() {
        if (started) return;
        started = true;
        scanning = true;
        worker.post(() -> {
            overrides = UserData.get(app).overrides();
            known = db.loadAll();
            publish(known.values(), true);
            doScan();
        });
    }

    /** Re-reads the user's edited song details and shows them without rescanning. */
    void reloadOverrides() {
        worker.post(() -> {
            overrides = UserData.get(app).overrides();
            publish(known.values(), false);
        });
    }

    Track byPath(String path) {
        return byPath.get(path);
    }

    /** Most recently added or changed files first. */
    List<Track> recentlyAdded(int limit) {
        ArrayList<Track> list = new ArrayList<>(tracks);
        Collections.sort(list, (a, b) -> a.mtime > b.mtime ? -1 : a.mtime < b.mtime ? 1 : 0);
        return list.subList(0, Math.min(limit, list.size()));
    }

    void rescan() {
        if (scanning) return;
        scanning = true;
        worker.post(this::doScan);
    }

    List<Track> tracks() {
        return tracks;
    }

    boolean isScanning() {
        return scanning;
    }

    boolean isLoaded() {
        return loaded;
    }

    String status() {
        return status;
    }

    List<String> roots() {
        return roots;
    }

    /** Paths of every track found by the last scan (or loaded from the cache before it). */
    java.util.Set<String> paths() {
        return Collections.unmodifiableSet(byPath.keySet());
    }

    /** The library's current copy of a track (tags may have been read since it was queued). */
    Track resolve(Track t) {
        if (t == null) return null;
        Track r = byPath.get(t.path);
        return r != null ? r : t;
    }

    List<Group> albums() {
        if (albums == null) albums = buildAlbums();
        return albums;
    }

    List<Group> artists() {
        if (artists == null) artists = buildArtists();
        return artists;
    }

    List<Group> folders() {
        if (folders == null) folders = buildFolders();
        return folders;
    }

    Group albumOf(Track t) {
        String key = albumKey(t);
        for (Group g : albums()) if (g.key.equals(key)) return g;
        return null;
    }

    Group artistOf(Track t) {
        String key = Track.fold(t.artistOrUnknown());
        for (Group g : artists()) if (g.key.equals(key)) return g;
        return null;
    }

    List<Track> searchTracks(String query, int limit) {
        String[] tokens = tokens(query);
        ArrayList<Track> out = new ArrayList<>();
        if (tokens.length == 0) return out;
        for (Track t : tracks) {
            if (matches(t.searchKey, tokens)) {
                out.add(t);
                if (out.size() >= limit) break;
            }
        }
        return out;
    }

    static List<Group> searchGroups(List<Group> groups, String query, int limit) {
        String[] tokens = tokens(query);
        ArrayList<Group> out = new ArrayList<>();
        if (tokens.length == 0) return out;
        for (Group g : groups) {
            if (matches(Track.fold(g.title), tokens)) {
                out.add(g);
                if (out.size() >= limit) break;
            }
        }
        return out;
    }

    static String prettyPath(String path) {
        if (path.startsWith(SD_CARD)) return "Thẻ nhớ" + path.substring(SD_CARD.length());
        if (path.startsWith("/accounts/1000/removable/sdcard")) return "Thẻ nhớ" + path.substring(31);
        String internal = Environment.getExternalStorageDirectory().getPath();
        if (path.startsWith(internal)) return "Bộ nhớ máy" + path.substring(internal.length());
        if (path.startsWith("/accounts/1000/shared")) return "Bộ nhớ máy" + path.substring(21);
        return path;
    }

    // ---- grouping (main thread) ----

    private static String albumKey(Track t) {
        return Track.isBlank(t.album) ? "f:" + t.folder() : "a:" + Track.fold(t.album.trim());
    }

    private List<Group> buildAlbums() {
        HashMap<String, Group> map = new HashMap<>();
        for (Track t : tracks) {
            String key = albumKey(t);
            Group g = map.get(key);
            if (g == null) {
                g = new Group(Group.ALBUM, key, t.albumOrFolder());
                map.put(key, g);
            }
            g.tracks.add(t);
        }
        for (Group g : map.values()) {
            Collections.sort(g.tracks, ALBUM_ORDER);
            LinkedHashSet<String> names = new LinkedHashSet<>();
            for (Track t : g.tracks) names.add(t.artistOrUnknown());
            String who = names.size() == 1 ? names.iterator().next() : "Nhiều nghệ sĩ";
            g.subtitle = who + " · " + Ui.count(g.tracks.size(), "bài");
        }
        return sortGroups(map.values());
    }

    private List<Group> buildArtists() {
        HashMap<String, Group> map = new HashMap<>();
        for (Track t : tracks) {
            String name = t.artistOrUnknown();
            String key = Track.fold(name);
            Group g = map.get(key);
            if (g == null) {
                g = new Group(Group.ARTIST, key, name);
                map.put(key, g);
            }
            g.tracks.add(t);
        }
        for (Group g : map.values()) {
            Collections.sort(g.tracks, (a, b) -> {
                int c = collator.compare(a.albumOrFolder(), b.albumOrFolder());
                return c != 0 ? c : ALBUM_ORDER.compare(a, b);
            });
            HashSet<String> albumKeys = new HashSet<>();
            for (Track t : g.tracks) albumKeys.add(albumKey(t));
            g.subtitle = Ui.count(g.tracks.size(), "bài") + " · " + Ui.count(albumKeys.size(), "album");
        }
        return sortGroups(map.values());
    }

    private List<Group> buildFolders() {
        HashMap<String, Group> map = new HashMap<>();
        for (Track t : tracks) {
            String key = t.folder();
            Group g = map.get(key);
            if (g == null) {
                g = new Group(Group.FOLDER, key, new File(key).getName());
                map.put(key, g);
            }
            g.tracks.add(t);
        }
        for (Group g : map.values()) {
            Collections.sort(g.tracks, (a, b) -> collator.compare(a.fileName(), b.fileName()));
            String parent = new File(g.key).getParent();
            g.subtitle = Ui.count(g.tracks.size(), "bài") + " · " + prettyPath(parent == null ? "/" : parent);
        }
        return sortGroups(map.values());
    }

    private List<Group> sortGroups(Collection<Group> groups) {
        ArrayList<Group> list = new ArrayList<>(groups);
        Collections.sort(list, (a, b) -> collator.compare(a.title, b.title));
        return list;
    }

    private static final Comparator<Track> ALBUM_ORDER = (a, b) -> {
        int na = a.trackNo > 0 ? a.trackNo : Integer.MAX_VALUE;
        int nb = b.trackNo > 0 ? b.trackNo : Integer.MAX_VALUE;
        if (na != nb) return na < nb ? -1 : 1;
        return a.fileName().compareToIgnoreCase(b.fileName());
    };

    private static String[] tokens(String q) {
        String f = Track.fold(q).trim();
        return f.isEmpty() ? new String[0] : f.split("\\s+");
    }

    private static boolean matches(String key, String[] tokens) {
        if (key == null) return false;
        for (String tok : tokens) if (!key.contains(tok)) return false;
        return true;
    }

    // ---- scanning (worker thread) ----

    private void doScan() {
        postStatus("Đang tìm nhạc…", true);
        List<File> rootDirs = findRoots();
        final ArrayList<String> rootNames = new ArrayList<>();
        for (File f : rootDirs) rootNames.add(prettyPath(f.getPath()));
        main.post(() -> roots = rootNames);

        HashMap<String, long[]> found = walk(rootDirs);
        HashMap<String, Track> next = new HashMap<>();
        ArrayList<Track> needMeta = new ArrayList<>();
        for (Map.Entry<String, long[]> e : found.entrySet()) {
            String path = e.getKey();
            long mtime = e.getValue()[0], size = e.getValue()[1];
            Track old = known.get(path);
            if (old != null && old.mtime == mtime && old.size == size && old.hasMeta) {
                next.put(path, old);
            } else {
                Track t = new Track(path);
                t.mtime = mtime;
                t.size = size;
                t.fillFromFileName();
                next.put(path, t);
                needMeta.add(t);
            }
        }
        ArrayList<String> removed = new ArrayList<>();
        for (String path : known.keySet()) if (!found.containsKey(path)) removed.add(path);
        db.delete(removed);
        known = next;
        publish(known.values(), true);

        Collections.sort(needMeta, (a, b) -> a.path.compareTo(b.path));
        ArrayList<Track> batch = new ArrayList<>();
        long lastPublish = SystemClock.uptimeMillis();
        for (int i = 0; i < needMeta.size(); i++) {
            Track t = readMeta(needMeta.get(i));
            known.put(t.path, t);
            batch.add(t);
            long now = SystemClock.uptimeMillis();
            if (batch.size() >= 40 || now - lastPublish > 2000) {
                db.write(batch);
                batch.clear();
                publish(known.values(), false);
                postStatus("Đang đọc thông tin bài hát " + (i + 1) + "/" + needMeta.size() + "…", true);
                lastPublish = now;
            }
        }
        db.write(batch);
        publish(known.values(), false);
        postStatus("", false);
    }

    private static List<File> findRoots() {
        LinkedHashSet<String> paths = new LinkedHashSet<>();
        paths.add(Environment.getExternalStorageDirectory().getPath());
        Collections.addAll(paths, ROOT_CANDIDATES);
        File storage = new File("/storage");
        File[] mounted = storage.listFiles();
        if (mounted != null) {
            for (File f : mounted) {
                // emulated/self are views of the internal storage already listed above.
                if (!f.getName().equals("emulated") && !f.getName().equals("self")) paths.add(f.getPath());
            }
        }

        ArrayList<String> canonical = new ArrayList<>();
        for (String p : paths) {
            File f = new File(p);
            if (!f.isDirectory() || !f.canRead()) continue;
            String c = canonical(f);
            if (!canonical.contains(c)) canonical.add(c);
        }
        // A root nested in another (the SD card is mounted inside /mnt/sdcard on BB10) is walked by its parent.
        ArrayList<File> out = new ArrayList<>();
        for (String c : canonical) {
            boolean nested = false;
            for (String other : canonical) {
                if (!other.equals(c) && c.startsWith(other + "/")) nested = true;
            }
            if (!nested) out.add(new File(c));
        }
        return out;
    }

    private static HashMap<String, long[]> walk(List<File> roots) {
        HashMap<String, long[]> found = new HashMap<>();
        HashSet<String> visited = new HashSet<>();
        ArrayDeque<File> dirs = new ArrayDeque<>();
        ArrayDeque<Integer> depths = new ArrayDeque<>();
        for (File r : roots) {
            dirs.push(r);
            depths.push(0);
        }
        while (!dirs.isEmpty()) {
            File dir = dirs.pop();
            int depth = depths.pop();
            if (!visited.add(canonical(dir))) continue;
            File[] list = dir.listFiles();
            if (list == null) continue;
            if (new File(dir, ".nomedia").exists()) continue;
            for (File f : list) {
                String name = f.getName();
                if (name.startsWith(".")) continue;
                if (f.isDirectory()) {
                    if (depth == 0 && SKIP_TOP.contains(name.toLowerCase())) continue;
                    if (depth < 16) {
                        dirs.push(f);
                        depths.push(depth + 1);
                    }
                } else if (isAudio(name)) {
                    found.put(f.getPath(), new long[] {f.lastModified(), f.length()});
                }
            }
        }
        return found;
    }

    private static boolean isAudio(String name) {
        String lower = name.toLowerCase();
        for (String ext : AUDIO_EXT) if (lower.endsWith(ext)) return true;
        return false;
    }

    private static String canonical(File f) {
        try {
            return f.getCanonicalPath();
        } catch (IOException e) {
            return f.getAbsolutePath();
        }
    }

    private static Track readMeta(Track src) {
        Track t = new Track(src.path);
        t.mtime = src.mtime;
        t.size = src.size;
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        FileInputStream in = null;
        try {
            in = new FileInputStream(src.path);
            r.setDataSource(in.getFD());
            t.title = clean(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE));
            t.artist = clean(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST));
            if (t.artist == null) t.artist = clean(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST));
            t.album = clean(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM));
            t.trackNo = parseLeadingInt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER));
            t.duration = parseLeadingInt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
        } catch (Exception | LinkageError ignored) {
            // Unreadable tags: keep the file-name guess.
        } finally {
            try { r.release(); } catch (RuntimeException ignored) { }
            if (in != null) try { in.close(); } catch (IOException ignored) { }
        }
        t.fillFromFileName();
        t.hasMeta = true;
        t.updateSearchKey();
        return t;
    }

    private static String clean(String s) {
        if (s == null) return null;
        s = s.trim();
        return s.isEmpty() ? null : s;
    }

    private static int parseLeadingInt(String s) {
        if (s == null) return 0;
        int n = 0, i = 0;
        s = s.trim();
        while (i < s.length() && Character.isDigit(s.charAt(i)) && i < 10) {
            n = n * 10 + (s.charAt(i) - '0');
            i++;
        }
        return n;
    }

    private void publish(Collection<Track> all, boolean markLoaded) {
        final ArrayList<Track> list = new ArrayList<>(all.size());
        for (Track t : all) {
            String[] o = overrides.get(t.path);
            list.add(o == null ? t : t.withOverride(o));
        }
        final HashMap<Track, CollationKey> keys = new HashMap<>();
        for (Track t : list) keys.put(t, workerCollator.getCollationKey(t.title == null ? "" : t.title));
        Collections.sort(list, (a, b) -> keys.get(a).compareTo(keys.get(b)));
        main.post(() -> {
            tracks = Collections.unmodifiableList(list);
            byPath.clear();
            for (Track t : list) byPath.put(t.path, t);
            albums = artists = folders = null;
            if (markLoaded) loaded = true;
            for (Listener l : new ArrayList<>(listeners)) l.onLibraryChanged();
        });
    }

    private void postStatus(String s, boolean busy) {
        main.post(() -> {
            status = s;
            scanning = busy;
            for (Listener l : new ArrayList<>(listeners)) l.onScanStatus(s, busy);
        });
    }

    private static final class Db extends SQLiteOpenHelper {
        Db(Context c) {
            super(c, "library.db", null, 1);
        }

        @Override
        public void onCreate(SQLiteDatabase d) {
            d.execSQL("CREATE TABLE tracks (path TEXT PRIMARY KEY, mtime INTEGER, size INTEGER, title TEXT,"
                    + " artist TEXT, album TEXT, track_no INTEGER, duration INTEGER)");
        }

        @Override
        public void onUpgrade(SQLiteDatabase d, int oldV, int newV) {
            d.execSQL("DROP TABLE IF EXISTS tracks");
            onCreate(d);
        }

        HashMap<String, Track> loadAll() {
            HashMap<String, Track> map = new HashMap<>();
            Cursor c = null;
            try {
                c = getReadableDatabase().rawQuery(
                        "SELECT path, mtime, size, title, artist, album, track_no, duration FROM tracks", null);
                while (c.moveToNext()) {
                    Track t = new Track(c.getString(0));
                    t.mtime = c.getLong(1);
                    t.size = c.getLong(2);
                    t.title = c.getString(3);
                    t.artist = c.getString(4);
                    t.album = c.getString(5);
                    t.trackNo = c.getInt(6);
                    t.duration = c.getLong(7);
                    t.hasMeta = true;
                    if (Track.isBlank(t.title)) t.fillFromFileName();
                    t.updateSearchKey();
                    map.put(t.path, t);
                }
            } catch (RuntimeException e) {
                map.clear();
            } finally {
                if (c != null) c.close();
            }
            return map;
        }

        void write(List<Track> list) {
            if (list.isEmpty()) return;
            SQLiteDatabase d = getWritableDatabase();
            d.beginTransaction();
            try {
                ContentValues v = new ContentValues();
                for (Track t : list) {
                    v.clear();
                    v.put("path", t.path);
                    v.put("mtime", t.mtime);
                    v.put("size", t.size);
                    v.put("title", t.title);
                    v.put("artist", t.artist);
                    v.put("album", t.album);
                    v.put("track_no", t.trackNo);
                    v.put("duration", t.duration);
                    d.insertWithOnConflict("tracks", null, v, SQLiteDatabase.CONFLICT_REPLACE);
                }
                d.setTransactionSuccessful();
            } finally {
                d.endTransaction();
            }
        }

        void delete(List<String> paths) {
            if (paths.isEmpty()) return;
            SQLiteDatabase d = getWritableDatabase();
            d.beginTransaction();
            try {
                for (String p : paths) d.delete("tracks", "path = ?", new String[] {p});
                d.setTransactionSuccessful();
            } finally {
                d.endTransaction();
            }
        }
    }
}
