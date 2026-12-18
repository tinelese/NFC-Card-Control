package io.github.tinelese.nfccardcontrol.core;

import android.os.Bundle;
import java.util.List;
import java.util.Objects;

/** Display facts belonging to one radio measurement, independent of its model identity. */
public final class RawEnvironmentDetails {
    public static final int MAX_ROWS = 128;
    public static final int MAX_FIELDS = 24;
    public static final int MAX_VALUE_CHARS = 1024;
    public static final int MAX_ROW_CHARS = 2048;

    public static Bundle create(long sampledElapsed, String measurementId) {
        Bundle row = new Bundle();
        row.putLong("sampledElapsed", sampledElapsed);
        row.putString("measurementId", measurementId == null || measurementId.length() > 256 ? "" : measurementId);
        return row;
    }

    /** These six distinct fields are written once to a private row in collector order. */
    public static Bundle wifi(long at, String measurement, String ssid, String bssid, int frequency,
            String source, String capabilities) {
        Bundle row = create(at, measurement);
        int used = row.getString("measurementId", "").length();
        used = appendValue(row, "type", "Wi-Fi", used);
        used = appendValue(row, "ssid", ssid, used);
        used = appendValue(row, "bssid", bssid, used);
        if (frequency > 0) used = appendValue(row, "frequency", Integer.toString(frequency), used);
        used = appendValue(row, "source", source, used);
        appendValue(row, "capabilities", capabilities, used);
        return row;
    }

    /** Preserve complete values; a value that does not fit is absent, never a partial original. */
    public static void put(Bundle row, String field, String value) {
        if (row == null || field == null || field.length() > 48 || value == null || value.isEmpty()
                || value.length() > MAX_VALUE_CHARS || field.equals("sampledElapsed") || field.equals("measurementId")
                || !row.containsKey(field) && row.size() >= MAX_FIELDS) return;
        int used = 0;
        for (String key : row.keySet()) {
            Object old = row.get(key);
            if (!field.equals(key) && old instanceof String text) used += text.length();
        }
        if (used + value.length() <= MAX_ROW_CHARS) row.putString(field, value);
    }

    public static boolean matches(Bundle row, long sampledElapsed, String measurementId) {
        return row != null && measurementId != null && !measurementId.isEmpty() && measurementId.length() <= 256
            && row.getLong("sampledElapsed", -1) == sampledElapsed
            && Objects.equals(row.getString("measurementId", ""), measurementId);
    }

    /** Only these scalar values cross the collector boundary; nested mutable values are excluded. */
    public static Bundle copyRow(Bundle source) {
        if (source == null) return null;
        Bundle row = create(source.getLong("sampledElapsed", -1), source.getString("measurementId", ""));
        int used = row.getString("measurementId", "").length();
        // Identity fields get room before an optional long service list or descriptive text.
        for (String key : List.of("ssid", "bssid", "address", "cellId", "beaconUuid", "namespace", "instance")) {
            used = copyField(source, row, key, used);
        }
        for (String key : source.keySet()) used = copyField(source, row, key, used);
        return row;
    }

    /** The destination is private to this copy, so its character budget can be
     * accumulated once. Public put still recounts caller-owned mutable bundles. */
    private static int copyField(Bundle source, Bundle row, String key, int used) {
        if (key == null || key.length() > 48 || row.containsKey(key) || row.size() >= MAX_FIELDS) return used;
        Object value = source.get(key);
        return value instanceof String text ? appendValue(row, key, text, used) : used;
    }

    private static int appendValue(Bundle row, String key, String text, int used) {
        if (text == null || text.isEmpty() || text.length() > MAX_VALUE_CHARS || used + text.length() > MAX_ROW_CHARS) return used;
        row.putString(key, text);
        return used + text.length();
    }

    public static Bundle copyRows(Bundle source) {
        return copyRowsExcept(source, "");
    }

    /** Filter replaced observations before allocating any copies of their field bundles. */
    public static Bundle copyRowsExcept(Bundle source, String excludedPrefix) {
        Bundle rows = new Bundle();
        if (source != null) for (String key : source.keySet()) {
            if (rows.size() >= MAX_ROWS) break;
            if (key == null || !excludedPrefix.isEmpty() && key.startsWith(excludedPrefix)) continue;
            Object value = source.get(key);
            if (key.length() <= 256 && value instanceof Bundle row) rows.putBundle(key, copyRow(row));
        }
        return rows;
    }

    private RawEnvironmentDetails() {}
}
