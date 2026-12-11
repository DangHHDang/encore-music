package com.tune10;

import java.io.File;
import java.text.Normalizer;
import java.util.regex.Pattern;

final class Track {
    final String path;
    String title;
    String artist;
    String album;
    int trackNo;
    long duration;
    long mtime;
    long size;
    boolean hasMeta;
    String searchKey;

    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern LEADING_NUMBER = Pattern.compile("^\\d{1,3}\\s*[-._)]?\\s+");

    Track(String path) {
        this.path = path;
    }

    String folder() {
        int i = path.lastIndexOf('/');
        return i > 0 ? path.substring(0, i) : "/";
    }

    String fileName() {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    String artistOrUnknown() {
        return isBlank(artist) ? L.t("Không rõ nghệ sĩ", "Unknown artist") : artist;
    }

    String albumOrFolder() {
        if (!isBlank(album)) return album;
        return new File(folder()).getName();
    }

    String subtitle() {
        return artistOrUnknown();
    }

    /** Title and artist guessed from the file name, used until (or if) tags are read. */
    void fillFromFileName() {
        String name = fileName();
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        name = name.replace('_', ' ').trim();
        name = LEADING_NUMBER.matcher(name).replaceFirst("");
        int dash = name.indexOf(" - ");
        if (dash > 0 && isBlank(artist)) {
            artist = name.substring(0, dash).trim();
            name = name.substring(dash + 3).trim();
        }
        if (isBlank(title)) title = name.isEmpty() ? fileName() : name;
        updateSearchKey();
    }

    /** A copy showing the user's edits ({title, artist, album}; null keeps the tag value). */
    Track withOverride(String[] o) {
        Track t = new Track(path);
        t.title = o[0] != null ? o[0] : title;
        t.artist = o[1] != null ? o[1] : artist;
        t.album = o[2] != null ? o[2] : album;
        t.trackNo = trackNo;
        t.duration = duration;
        t.mtime = mtime;
        t.size = size;
        t.hasMeta = hasMeta;
        t.updateSearchKey();
        return t;
    }

    void updateSearchKey() {
        searchKey = fold(title) + " " + fold(artist) + " " + fold(album);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Track && ((Track) o).path.equals(path);
    }

    @Override
    public int hashCode() {
        return path.hashCode();
    }

    static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    /** Lower case without Vietnamese diacritics, so "son tung" finds "Sơn Tùng". */
    static String fold(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFD);
        n = MARKS.matcher(n).replaceAll("");
        return n.replace('đ', 'd').replace('Đ', 'D').toLowerCase();
    }
}
