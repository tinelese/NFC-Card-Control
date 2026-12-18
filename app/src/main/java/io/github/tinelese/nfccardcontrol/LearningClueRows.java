package io.github.tinelese.nfccardcontrol;

import android.os.Bundle;
import io.github.tinelese.nfccardcontrol.core.RadioIdentity;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Read-only display rows. Only the archive owner's validated identity can merge observations. */
final class LearningClueRows {
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.CHINA);
    private static final DateTimeFormatter MONTH_DAY = DateTimeFormatter.ofPattern("M月d日 HH:mm:ss", Locale.CHINA);
    private static final DateTimeFormatter FULL_DATE = DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm:ss", Locale.CHINA);

    private LearningClueRows() {}

    record Row(String key, String title, String group, String summary, List<Bundle> fields) {}

    private static boolean groupsByDevice(String kind) {
        return "wifi".equals(kind) || "bluetooth".equals(kind) || "cell".equals(kind);
    }

    static int count(Bundle clue) {
        List<Bundle> entries = UiState.rows(clue, "entries");
        int count = entries.size();
        if (count < 2 || !groupsByDevice(clue.getString("kind", ""))) return count;
        HashSet<String> identities = null;
        for (Bundle entry : entries) {
            String identity = entry.getString("identity", "");
            if (identity.isBlank()) continue;
            if (identities == null) identities = new HashSet<>();
            if (!identities.add(identity)) count--;
        }
        return count;
    }

    static List<Row> rows(Bundle clue) {
        return rows(clue, System.currentTimeMillis());
    }

    static List<Row> rows(Bundle clue, long now) {
        String kind = clue.getString("kind", "");
        boolean devices = groupsByDevice(kind);
        Map<String, Bundle> latest = new LinkedHashMap<>();
        Map<String, Map<String, Bundle>> acquisitions = new LinkedHashMap<>();
        int ordinal = 0;
        for (Bundle entry : UiState.rows(clue, "entries")) {
            // No label, SSID, empty address or raw-value fingerprint is a device identity.
            String identity = devices ? entry.getString("identity", "") : "";
            String savedId = entry.getString("id", "");
            String key = identity.isBlank() ? "entry:" + (savedId.isBlank() ? "position:" + ordinal : savedId)
                    : "identity:" + identity;
            if (identity.isBlank()) {
                String base = key;
                int duplicate = 0;
                while (latest.containsKey(key)) key = base + ":observation:" + (++duplicate);
            }
            ++ordinal;
            String phase = entry.getString("phase", "");
            if (devices && (phase.equals("preHci") || phase.equals("contact"))) {
                Map<String, Bundle> phases = acquisitions.computeIfAbsent(key, ignored -> new LinkedHashMap<>());
                Bundle previous = phases.get(phase);
                if (previous == null || entry.getLong("sampledWall", -1) > previous.getLong("sampledWall", -1))
                    phases.put(phase, entry);
            }
            Bundle old = latest.get(key);
            if (old == null || entry.getLong("sampledWall", -1) > old.getLong("sampledWall", -1))
                latest.put(key, entry);
        }
        ArrayList<Row> rows = new ArrayList<>();
        ZoneId zone = null;
        LocalDate today = null;
        for (Map.Entry<String, Bundle> item : latest.entrySet()) {
            Bundle entry = item.getValue();
            List<Bundle> fields = UiState.rows(entry, "fields");
            String ssid = kind.equals("wifi") ? RadioIdentity.ssidValue(value(fields, "SSID")) : "";
            String group = kind.equals("wifi")
                    ? first(RadioIdentity.ssidValue(entry.getString("groupTitle")), ssid) : "";
            // Names describe a device; addresses remain complete in its expanded raw fields.
            String title = switch (kind) {
                case "wifi" -> first(ssid, group, "未命名接入点");
                case "bluetooth" -> first(value(fields, "设备名称"), "未命名蓝牙设备");
                case "cell" -> first(value(fields, "运营商", "运营商简称"),
                        value(fields, "网络制式", "网络类型"), "服务基站");
                default -> first(entry.getString("displayTitle", ""), entry.getString("title", ""), "原始观察");
            };
            List<String> summary = new ArrayList<>();
            String signal = value(fields, "信号强度", "采样强度");
            if (!signal.isBlank()) summary.add(signal);
            if (entry.get("sampledWall") instanceof Long wall && wall >= 0) {
                if (zone == null) {
                    zone = ZoneId.systemDefault();
                    today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
                }
                summary.add(compactTime(wall, zone, today));
            }
            ArrayList<Bundle> expanded = new ArrayList<>(fields);
            for (var phase : acquisitions.getOrDefault(item.getKey(), Map.of()).entrySet()) {
                if (phase.getValue() == entry) continue;
                String prefix = phase.getKey().equals("preHci") ? "交互时" : "感应期间";
                for (Bundle field : UiState.rows(phase.getValue(), "fields")) {
                    Bundle retained = new Bundle(field);
                    retained.putString("label", prefix + " · " + field.getString("label", ""));
                    expanded.add(retained);
                }
            }
            rows.add(new Row(item.getKey(), title, group, String.join(" · ", summary), List.copyOf(expanded)));
        }
        return List.copyOf(rows);
    }

    static String compactTime(long wall, long now) {
        ZoneId zone = ZoneId.systemDefault();
        return compactTime(wall, zone, Instant.ofEpochMilli(now).atZone(zone).toLocalDate());
    }

    private static String compactTime(long wall, ZoneId zone, LocalDate today) {
        var time = Instant.ofEpochMilli(wall).atZone(zone);
        DateTimeFormatter format = time.toLocalDate().equals(today) ? CLOCK
                : time.getYear() == today.getYear() ? MONTH_DAY : FULL_DATE;
        return time.format(format);
    }

    private static String first(String... values) {
        for (String value : values) if (!value.isBlank()) return value;
        return "";
    }

    private static String value(List<Bundle> fields, String... labels) {
        for (String label : labels) for (Bundle field : fields)
            if (label.equals(field.getString("label", ""))) {
                String value = field.getString("value", "");
                if (!value.isBlank() && !value.equals("未采集") && !value.equals("未保存")) return value;
            }
        return "";
    }
}
