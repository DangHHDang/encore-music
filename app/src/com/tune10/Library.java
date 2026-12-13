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
        /** The title folded for search (Track.fold), set when the group is built. */
        String folded;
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

    // Main thread state.
    private List<Track> tracks = Collections.emptyList();
    private final HashMap<String, Track> byPath = new HashMap<>();
    // Built on the worker with each published track list, so the main thread only swaps them in.
    private List<Group> albums = Collections.emptyList(), artists = albums, folders = albums;
    private List<Track> recent = Collections.emptyList();
    private static final int RECENT_KEPT = 50;
    private List<String> roots = Collections.emptyList();
    private boolean started, scanning, loaded, rescanPending;
    private String status = "";
    /** When the last scan ended (elapsedRealtime), so coming back to the app does not walk the storage each time. */
    private long scanEnded;
    private static final long REFRESH_GAP_MS = 30_000;

    // Worker thread state.
    private HashMap<String, Track> known = new HashMap<>();
    /** Written on the main thread (reloadOverrides) or the worker (start), read by publish on the worker. */
    private volatile Map<String, String[]> overrides = new HashMap<>();
    private final Context app;
    private final Collator workerCollator = Collator.getInstance(new Locale("vi", "VN"));

    private Library(Context app) {
        this.app = app;
        HandlerThread t = new HandlerThread("library", android.os.Process.THREAD_PRIORITY_BACKGROUND);
        t.start();
        worker = new Handler(t.getLooper());
        db = new Db(app);
        workerCollator.setStrength(Collator.SECONDARY);
    }

    void addListener(Listener l) {
        listeners.add(l);
    }

    void removeListener(Listener l) {
        listeners.remove(l);
    }

    /** Loads the cache, shows it, then scans the storage; later changes are picked up by refresh. */
    void start() {
        if (started) return;
        started = true;
        scanning = true;
        worker.post(() -> {
            overrides = UserData.get(app).overrides();
            known = db.loadAll();
            publish(known.values(), true);
            doScan(false);
        });
    }

    /**
     * Looks for songs added or removed while the app was in the background (BB10 keeps it running, so start
     * alone would miss them). Silent unless there are new songs to read.
     */
    void refresh() {
        if (!started || scanning || SystemClock.elapsedRealtime() - scanEnded < REFRESH_GAP_MS) return;
        scanning = true;
        worker.post(() -> doScan(true));
    }

    /**
     * Re-reads the user's edited song details and shows them without rescanning. Read here rather than on the
     * worker, so a scan in progress shows them at its next publish instead of only once it ends.
     */
    void reloadOverrides() {
        overrides = UserData.get(app).overrides();
        worker.post(() -> publish(known.values(), false));
    }

    Track byPath(String path) {
        return byPath.get(path);
    }

    /** Most recently added or changed files first (up to RECENT_KEPT, sorted on the worker). */
    List<Track> recentlyAdded(int limit) {
        return recent.subList(0, Math.min(limit, recent.size()));
    }

    /** Scans again; asked during a scan, it runs once that one ends (a deletion or new songs may be missed). */
    void rescan() {
        if (scanning) {
            rescanPending = true;
            return;
        }
        scanning = true;
        worker.post(() -> doScan(false));
    }

    /** Drops one file the app deleted, without walking the whole storage again. */
    void remove(final String path) {
        worker.post(() -> {
            if (known.remove(path) == null) return;
            db.delete(Collections.singletonList(path));
            publish(known.values(), false);
        });
    }

    /**
     * Adds one file the app has just saved (a song from YouTube), tags read, without walking the whole storage.
     * path must be spelt as a scan would find it (under the canonical root). done runs on the main thread once
     * the song is in the lists, so byPath finds it; after a scan in progress, if there is one, as the worker
     * runs one job at a time.
     */
    void add(final String path, final Runnable done) {
        worker.post(() -> {
            File f = new File(path);
            if (f.isFile()) {
                Track t = new Track(path);
                t.mtime = f.lastModified();
                t.size = f.length();
                t.fillFromFileName();
                t = readMeta(t);
                known.put(path, t);
                db.write(Collections.singletonList(t));
                publish(known.values(), false);
            }
            main.post(done); // after publish's own post, so the new lists are in place
        });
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
        return albums;
    }

    List<Group> artists() {
        return artists;
    }

    List<Group> folders() {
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
            if (matches(g.folded != null ? g.folded : Track.fold(g.title), tokens)) {
                out.add(g);
                if (out.size() >= limit) break;
            }
        }
        return out;
    }

    static String prettyPath(String path) {
        if (path.startsWith(SD_CARD)) return L.t("Thẻ nhớ", "SD card") + path.substring(SD_CARD.length());
        if (path.startsWith("/accounts/1000/removable/sdcard")) return L.t("Thẻ nhớ", "SD card") + path.substring(31);
        String internal = Environment.getExternalStorageDirectory().getPath();
        if (path.startsWith(internal)) return L.t("Bộ nhớ máy", "Phone storage") + path.substring(internal.length());
        if (path.startsWith("/accounts/1000/shared")) return L.t("Bộ nhớ máy", "Phone storage") + path.substring(21);
        return path;
    }

    // ---- grouping (worker thread, for each publish) ----

    private static String albumKey(Track t) {
        return Track.isBlank(t.album) ? "f:" + t.folder() : "a:" + Track.fold(t.album.trim());
    }

    /**
     * Vietnamese collation keys, made once per distinct string while grouping: comparing keys is far cheaper
     * than Collator.compare, which re-analyses both strings on every comparison of a sort.
     */
    private final class Keys {
        private final HashMap<String, CollationKey> map = new HashMap<>();

        CollationKey of(String s) {
            if (s == null) s = "";
            CollationKey k = map.get(s);
            if (k == null) {
                k = workerCollator.getCollationKey(s);
                map.put(s, k);
            }
            return k;
        }
    }

    private List<Group> buildAlbums(List<Track> tracks, Keys keys) {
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
            String who = names.size() == 1 ? names.iterator().next() : L.t("Nhiều nghệ sĩ", "Various artists");
            g.subtitle = who + " · " + Ui.count(g.tracks.size(), "bài");
        }
        return sortGroups(map.values(), keys);
    }

    private List<Group> buildArtists(List<Track> tracks, Keys keys) {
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
            final HashMap<Track, CollationKey> album = new HashMap<>();
            for (Track t : g.tracks) album.put(t, keys.of(t.albumOrFolder()));
            Collections.sort(g.tracks, (a, b) -> {
                int c = album.get(a).compareTo(album.get(b));
                return c != 0 ? c : ALBUM_ORDER.compare(a, b);
            });
            HashSet<String> albumKeys = new HashSet<>();
            for (Track t : g.tracks) albumKeys.add(albumKey(t));
            g.subtitle = Ui.count(g.tracks.size(), "bài") + " · " + Ui.count(albumKeys.size(), "album");
        }
        return sortGroups(map.values(), keys);
    }

    private List<Group> buildFolders(List<Track> tracks, Keys keys) {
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
            Collections.sort(g.tracks, (a, b) -> keys.of(a.fileName()).compareTo(keys.of(b.fileName())));
            String parent = new File(g.key).getParent();
            g.subtitle = Ui.count(g.tracks.size(), "bài") + " · " + prettyPath(parent == null ? "/" : parent);
        }
        return sortGroups(map.values(), keys);
    }

    private static List<Group> sortGroups(Collection<Group> groups, Keys keys) {
        ArrayList<Group> list = new ArrayList<>(groups);
        for (Group g : list) g.folded = Track.fold(g.title);
        Collections.sort(list, (a, b) -> keys.of(a.title).compareTo(keys.of(b.title)));
        return Collections.unmodifiableList(list);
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

    private void doScan(boolean quiet) {
        postStatus(quiet ? "" : L.t("Đang tìm nhạc…", "Looking for music…"), true);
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
        // Nothing changed: leave the lists on screen as they are.
        if (needMeta.isEmpty() && removed.isEmpty()) {
            postStatus("", false);
            return;
        }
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
                postStatus(L.t("Đang đọc thông tin bài hát ", "Reading song info") + (i + 1) + "/" + needMeta.size() + "…", true);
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

    /**
     * BB10 shows the same storage under two roots (/mnt/sdcard and /accounts/1000/shared) through mounts that
     * getCanonicalPath cannot see through, so the same file turns up twice. Such twins share name, size and
     * modification time; only the first is kept, and roots are walked in order so that is the copy under the
     * storage directory Android reports (where laptop sync writes).
     */
    private static HashMap<String, long[]> walk(List<File> roots) {
        HashMap<String, long[]> found = new HashMap<>();
        HashSet<String> visited = new HashSet<>();
        HashSet<String> seenFiles = new HashSet<>();
        for (File r : roots) walkRoot(r, found, visited, seenFiles);
        return found;
    }

    private static void walkRoot(File root, HashMap<String, long[]> found, HashSet<String> visited,
                                 HashSet<String> seenFiles) {
        ArrayDeque<File> dirs = new ArrayDeque<>();
        ArrayDeque<Integer> depths = new ArrayDeque<>();
        dirs.push(root);
        depths.push(0);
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
                    long mtime = f.lastModified(), size = f.length();
                    if (!seenFiles.add(name + "\n" + size + "\n" + mtime)) continue;
                    found.put(f.getPath(), new long[] {mtime, size});
                }
            }
        }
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

    /** Trimmed tag text, or null when empty or only site branding (NhacCuaTui puts its name in the album). */
    private static String clean(String s) {
        if (s == null) return null;
        s = s.trim();
        return s.isEmpty() || s.toLowerCase().contains("nhaccuatui") ? null : s;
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
        Map<String, String[]> edits = overrides;
        for (Track t : all) {
            String[] o = edits.get(t.path);
            list.add(o == null ? t : t.withOverride(o));
        }
        final Keys keys = new Keys();
        Collections.sort(list, (a, b) -> keys.of(a.title).compareTo(keys.of(b.title)));
        final List<Group> al = buildAlbums(list, keys), ar = buildArtists(list, keys), fo = buildFolders(list, keys);
        ArrayList<Track> byDate = new ArrayList<>(list);
        Collections.sort(byDate, (a, b) -> a.mtime > b.mtime ? -1 : a.mtime < b.mtime ? 1 : 0);
        final List<Track> newest = Collections.unmodifiableList(
                new ArrayList<>(byDate.subList(0, Math.min(RECENT_KEPT, byDate.size()))));
        main.post(() -> {
            tracks = Collections.unmodifiableList(list);
            byPath.clear();
            for (Track t : list) byPath.put(t.path, t);
            albums = al;
            artists = ar;
            folders = fo;
            recent = newest;
            if (markLoaded) loaded = true;
            for (Listener l : new ArrayList<>(listeners)) l.onLibraryChanged();
        });
    }

    private void postStatus(String s, boolean busy) {
        main.post(() -> {
            status = s;
            scanning = busy;
            if (!busy) scanEnded = SystemClock.elapsedRealtime();
            for (Listener l : new ArrayList<>(listeners)) l.onScanStatus(s, busy);
            if (!busy && rescanPending) {
                rescanPending = false;
                rescan();
            }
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
                    t.title = clean(c.getString(3));
                    t.artist = clean(c.getString(4));
                    t.album = clean(c.getString(5));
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
