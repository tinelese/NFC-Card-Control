package io.github.tinelese.nfccardcontrol;

import android.content.SharedPreferences;

/** Read a saved switch even when restored preferences contain an older scalar type. */
final class ControllerPreferences {
    private ControllerPreferences() {}

    static boolean flag(SharedPreferences prefs, String key, boolean fallback) {
        try { return prefs.getBoolean(key, fallback); }
        catch (ClassCastException invalidType) {
            Object value = prefs.getAll().get(key);
            if (value instanceof String text) {
                if ("false".equalsIgnoreCase(text)) return false;
                if ("true".equalsIgnoreCase(text)) return true;
            }
            if (Integer.valueOf(0).equals(value)) return false;
            if (Integer.valueOf(1).equals(value)) return true;
            return fallback;
        }
    }
}
