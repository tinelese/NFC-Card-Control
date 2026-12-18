package io.github.tinelese.nfccardcontrol.core;

import java.util.*;

/** Optional collector diagnostics frozen at receipt; never classifier features or measurement identities. */
public final class RadioAcquisition {
    public static final String RAW_KEY = "collection:state";
    public static final int MAX_TEXT_CHARS = 256, MAX_COUNT = 1_000_000, MAX_FIELDS = 48, MAX_VALUE_CHARS = 4096;
    public static final Map<String,String> WIFI_DIAGNOSTIC_LABELS = Map.ofEntries(
        Map.entry("wifiFilteredExpired", "扫描时间过旧"), Map.entry("wifiFilteredFuture", "扫描时间在未来"),
        Map.entry("wifiFilteredNonpositive", "扫描时间非正"),
        Map.entry("wifiRawTimestampMin", "过滤前最早时间（开机毫秒）"),
        Map.entry("wifiRawTimestampMax", "过滤前最晚时间（开机毫秒）"),
        Map.entry("wifiReadStartedAt", "扫描读取开始（开机毫秒）"),
        Map.entry("wifiReadCompletedAt", "扫描读取完成（开机毫秒）"),
        Map.entry("wifiClockElapsedAt", "读取时 elapsed 时钟（毫秒）"),
        Map.entry("wifiClockUptimeAt", "读取时 uptime 时钟（毫秒）"),
        Map.entry("wifiPlatformRequestSeq", "系统扫描请求编号"),
        Map.entry("wifiPlatformObservedAt", "系统追踪时刻（开机毫秒）"),
        Map.entry("wifiPlatformStatus", "系统请求观测能力"),
        Map.entry("wifiPlatformTrace", "本次系统请求路径"),
        Map.entry("wifiPlatformPreviousTrace", "先前请求迟到回执"));
    private static final Set<String> WIFI_LONG_FIELDS = Set.of("wifiRawTimestampMin", "wifiRawTimestampMax",
        "wifiReadStartedAt", "wifiReadCompletedAt", "wifiClockElapsedAt", "wifiClockUptimeAt",
        "wifiPlatformRequestSeq", "wifiPlatformObservedAt");
    private static final Set<String> STATES = Set.of("idle", "pending", "observed", "empty", "unavailable",
        "denied", "failed", "timeout", "cancelled", "disabled", "unknown");
    private static final Set<String> STATE_FIELDS = Set.of("wifiState", "bleState", "cellState");
    // A request outcome is independent of an observation; accepted is not a completed scan.
    private static final Set<String> REQUEST_STATES = Set.of("accepted", "rejected", "denied", "failed", "unavailable", "disabled");
    private static final Set<String> COUNT_FIELDS = Set.of("wifiScanReceived", "wifiScanUsable", "bleWindowCount",
        "cellReceived", "cellCount", "cellStale", "cellInvalid", "cellWeak", "cellUnsupported",
        "wifiExpiredCount", "bleExpiredCount", "wifiScanEligible", "wifiScanOmitted",
        "wifiFilteredStale", "wifiFilteredInvalid", "wifiFilteredWeak",
        "wifiFilteredExpired", "wifiFilteredFuture", "wifiFilteredNonpositive");
    private static final Set<String> TEXT_FIELDS = Set.of("wifiError", "wifiConnectionError", "wifiRequestError", "bleError",
        "cellStatus", "cellListener", "collectorSession", "wifiPlatformStatus", "wifiPlatformTrace", "wifiPlatformPreviousTrace");

    /** snapshotAt is the Provider's actual receivedAt, not a reused packet header or the archive time.
     * Missing fields stay missing. A later delivery cannot describe an earlier frozen frame. */
    public static Map<String,String> validate(SmartEngine.Frame frame, Map<?,?> fields) {
        if (frame == null || frame.elapsed() < 0 || frame.signals().containsKey(RAW_KEY)
                || frame.observed().containsKey(RAW_KEY) || fields == null || fields.size() < 2 || fields.size() > MAX_FIELDS)
            throw new IllegalArgumentException("Collector state must be a separate bounded diagnostic snapshot");
        Map<String,String> frozen = new LinkedHashMap<>(); boolean diagnostic = false;
        for (var entry : fields.entrySet()) {
            if (!(entry.getKey() instanceof String key) || !(entry.getValue() instanceof String value))
                throw new IllegalArgumentException("Collector state fields must be strings");
            if (key.equals("snapshotAt")) {
                long at = integer(value);
                if (at < 0 || at > frame.elapsed()) throw new IllegalArgumentException("Collector snapshot is after its frozen frame");
            } else if (STATE_FIELDS.contains(key)) {
                if (!STATES.contains(value)) throw new IllegalArgumentException("Unknown collector state");
                diagnostic = true;
            } else if (key.equals("wifiRequestState")) {
                if (!REQUEST_STATES.contains(value)) throw new IllegalArgumentException("Unknown Wi-Fi request outcome");
                diagnostic = true;
            } else if (COUNT_FIELDS.contains(key)) {
                long count = integer(value);
                if (count < -1 || count > MAX_COUNT) throw new IllegalArgumentException("Collector count is out of range");
                diagnostic = true;
            } else if (WIFI_LONG_FIELDS.contains(key)) {
                // Raw timestamps can be ahead of the read clock: that is the diagnostic fact,
                // never permission to use the corresponding row as a scene measurement.
                if (integer(value) < -1) throw new IllegalArgumentException("Invalid Wi-Fi diagnostic clock");
                diagnostic = true;
            } else if (TEXT_FIELDS.contains(key)) {
                if (!text(value)) throw new IllegalArgumentException("Collector diagnostic text is invalid");
                diagnostic |= !key.equals("collectorSession");
            } else throw new IllegalArgumentException("Unknown collector diagnostic field");
            frozen.put(key,value);
        }
        if (!frozen.containsKey("snapshotAt") || !diagnostic)
            throw new IllegalArgumentException("Collector state has no receipt time or diagnostic fact");
        return Collections.unmodifiableMap(frozen);
    }
    private static long integer(String value) {
        try {
            if (value.isEmpty() || value.length() > 20) throw new NumberFormatException();
            long parsed = Long.parseLong(value);
            if (!Long.toString(parsed).equals(value)) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException malformed) {
            throw new IllegalArgumentException("Collector diagnostic integer is invalid",malformed);
        }
    }
    private static boolean text(String value) {
        if (value.isBlank() || value.length() > MAX_TEXT_CHARS) return false;
        for (int i=0;i<value.length();i++) {
            char ch = value.charAt(i);
            if (Character.isISOControl(ch)) return false;
            if (Character.isHighSurrogate(ch)) {
                if (i+1 == value.length() || !Character.isLowSurrogate(value.charAt(++i))) return false;
            } else if (Character.isLowSurrogate(ch)) return false;
        }
        return true;
    }
    private RadioAcquisition() {}
}
