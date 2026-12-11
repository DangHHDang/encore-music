package com.tune10;

/** The interface language. Every visible text is written as L.t("Vietnamese", "English"). */
final class L {
    /** Set from Settings when the activity or the player service starts. */
    static boolean en;

    private L() {}

    static String t(String vi, String english) {
        return en ? english : vi;
    }
}
