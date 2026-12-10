package com.tune10;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** What the user makes: play history, playlists and edited song details. Separate from the scan cache. */
final class UserData extends SQLiteOpenHelper {
    static final class Playlist {
        final long id;
        final String name;
        final int count;

        Playlist(long id, String name, int count) {
            this.id = id;
            this.name = name;
            this.count = count;
        }
    }

    private static UserData instance;

    static synchronized UserData get(Context c) {
        if (instance == null) instance = new UserData(c.getApplicationContext());
        return instance;
    }

    private UserData(Context c) {
        super(c, "user.db", null, 1);
    }

    @Override
    public void onCreate(SQLiteDatabase d) {
        d.execSQL("CREATE TABLE plays (path TEXT PRIMARY KEY, count INTEGER NOT NULL, last INTEGER NOT NULL)");
        d.execSQL("CREATE TABLE playlists (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL,"
                + " created INTEGER NOT NULL)");
        d.execSQL("CREATE TABLE playlist_tracks (playlist_id INTEGER NOT NULL, pos INTEGER NOT NULL,"
                + " path TEXT NOT NULL)");
        d.execSQL("CREATE INDEX playlist_tracks_by_list ON playlist_tracks (playlist_id, pos)");
        d.execSQL("CREATE TABLE overrides (path TEXT PRIMARY KEY, title TEXT, artist TEXT, album TEXT)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase d, int oldV, int newV) {
        // Version 1 is the only schema so far.
    }

    // ---- play history ----

    void recordPlay(String path) {
        SQLiteDatabase d = getWritableDatabase();
        long now = System.currentTimeMillis();
        d.execSQL("INSERT OR IGNORE INTO plays (path, count, last) VALUES (?, 0, ?)", new Object[] {path, now});
        d.execSQL("UPDATE plays SET count = count + 1, last = ? WHERE path = ?", new Object[] {now, path});
    }

    List<String> recent(int limit) {
        return paths("SELECT path FROM plays ORDER BY last DESC LIMIT " + limit, null);
    }

    /** Paths with their play counts, most played first. */
    Map<String, Integer> mostPlayed(int limit) {
        java.util.LinkedHashMap<String, Integer> out = new java.util.LinkedHashMap<>();
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT path, count FROM plays ORDER BY count DESC, last DESC LIMIT " + limit, null);
        try {
            while (c.moveToNext()) out.put(c.getString(0), c.getInt(1));
        } finally {
            c.close();
        }
        return out;
    }

    // ---- playlists ----

    List<Playlist> playlists() {
        ArrayList<Playlist> out = new ArrayList<>();
        Cursor c = getReadableDatabase().rawQuery("SELECT p.id, p.name, COUNT(t.path) FROM playlists p"
                + " LEFT JOIN playlist_tracks t ON t.playlist_id = p.id GROUP BY p.id ORDER BY p.name COLLATE NOCASE",
                null);
        try {
            while (c.moveToNext()) out.add(new Playlist(c.getLong(0), c.getString(1), c.getInt(2)));
        } finally {
            c.close();
        }
        return out;
    }

    String playlistName(long id) {
        Cursor c = getReadableDatabase().rawQuery("SELECT name FROM playlists WHERE id = ?",
                new String[] {String.valueOf(id)});
        try {
            return c.moveToNext() ? c.getString(0) : null;
        } finally {
            c.close();
        }
    }

    List<String> playlistPaths(long id) {
        return paths("SELECT path FROM playlist_tracks WHERE playlist_id = ? ORDER BY pos",
                new String[] {String.valueOf(id)});
    }

    long createPlaylist(String name) {
        ContentValues v = new ContentValues();
        v.put("name", name);
        v.put("created", System.currentTimeMillis());
        return getWritableDatabase().insert("playlists", null, v);
    }

    void renamePlaylist(long id, String name) {
        ContentValues v = new ContentValues();
        v.put("name", name);
        getWritableDatabase().update("playlists", v, "id = ?", new String[] {String.valueOf(id)});
    }

    void deletePlaylist(long id) {
        SQLiteDatabase d = getWritableDatabase();
        d.beginTransaction();
        try {
            String[] arg = {String.valueOf(id)};
            d.delete("playlist_tracks", "playlist_id = ?", arg);
            d.delete("playlists", "id = ?", arg);
            d.setTransactionSuccessful();
        } finally {
            d.endTransaction();
        }
    }

    void addToPlaylist(long id, List<String> paths) {
        List<String> all = playlistPaths(id);
        all.addAll(paths);
        writePlaylist(id, all);
    }

    void removeFromPlaylist(long id, int index) {
        List<String> all = playlistPaths(id);
        if (index < 0 || index >= all.size()) return;
        all.remove(index);
        writePlaylist(id, all);
    }

    void movePlaylistItem(long id, int from, int to) {
        List<String> all = playlistPaths(id);
        if (from < 0 || from >= all.size() || to < 0 || to >= all.size()) return;
        all.add(to, all.remove(from));
        writePlaylist(id, all);
    }

    private void writePlaylist(long id, List<String> paths) {
        SQLiteDatabase d = getWritableDatabase();
        d.beginTransaction();
        try {
            d.delete("playlist_tracks", "playlist_id = ?", new String[] {String.valueOf(id)});
            ContentValues v = new ContentValues();
            for (int i = 0; i < paths.size(); i++) {
                v.clear();
                v.put("playlist_id", id);
                v.put("pos", i);
                v.put("path", paths.get(i));
                d.insert("playlist_tracks", null, v);
            }
            d.setTransactionSuccessful();
        } finally {
            d.endTransaction();
        }
    }

    // ---- edited details ----

    /** path -> {title, artist, album}; a null field keeps the value from the file's tags. */
    Map<String, String[]> overrides() {
        HashMap<String, String[]> out = new HashMap<>();
        Cursor c = getReadableDatabase().rawQuery("SELECT path, title, artist, album FROM overrides", null);
        try {
            while (c.moveToNext()) {
                out.put(c.getString(0), new String[] {c.getString(1), c.getString(2), c.getString(3)});
            }
        } finally {
            c.close();
        }
        return out;
    }

    void setOverride(String path, String title, String artist, String album) {
        ContentValues v = new ContentValues();
        v.put("path", path);
        v.put("title", blankToNull(title));
        v.put("artist", blankToNull(artist));
        v.put("album", blankToNull(album));
        getWritableDatabase().insertWithOnConflict("overrides", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    /** Forgets everything about a deleted file. */
    void forget(String path) {
        SQLiteDatabase d = getWritableDatabase();
        String[] arg = {path};
        d.delete("plays", "path = ?", arg);
        d.delete("playlist_tracks", "path = ?", arg);
        d.delete("overrides", "path = ?", arg);
    }

    private static String blankToNull(String s) {
        return s == null || s.trim().isEmpty() ? null : s.trim();
    }

    private List<String> paths(String sql, String[] args) {
        ArrayList<String> out = new ArrayList<>();
        Cursor c = getReadableDatabase().rawQuery(sql, args);
        try {
            while (c.moveToNext()) out.add(c.getString(0));
        } finally {
            c.close();
        }
        return out;
    }
}
