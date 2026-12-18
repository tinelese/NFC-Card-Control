package io.github.tinelese.nfccardcontrol.core;

import java.util.HashMap;
import java.util.Map;

/** Reuse observed BLE results without pretending that a read refreshes their age. */
public final class RadioCache {
    public static final long TTL_MS = 30000;
    private Map<String, Integer> signals = Map.of();
    private Map<String, Long> timestamps = Map.of();
    private long earliest, latest;

    /** Each device retains the timestamp supplied by its own scan result. */
    public void put(Map<String, Integer> data, Map<String, Long> times) {
        replace(data, times, 0, false);
    }

    private void replace(Map<String, Integer> data, Map<String, Long> times, long now, boolean prune) {
        if (data.isEmpty()) { clear(); return; }
        Map<String, Integer> levels = new HashMap<>();
        Map<String, Long> clocks = new HashMap<>();
        long first = Long.MAX_VALUE, last = -1;
        for (var entry : data.entrySet()) {
            String key = entry.getKey();
            if (key == null || entry.getValue() == null) continue;
            Long at = times.get(key);
            if (at == null || at < 0 || prune && (now < at || now - at >= TTL_MS)) continue;
            levels.put(key, entry.getValue());
            clocks.put(key, at);
            first = Math.min(first, at);
            last = Math.max(last, at);
        }
        signals = Map.copyOf(levels);
        timestamps = Map.copyOf(clocks);
        earliest = first;
        latest = last;
    }

    public Map<String, Integer> get(long now, boolean enabled) {
        if (!enabled) clear();
        else if (!signals.isEmpty() && (now < latest || now - earliest >= TTL_MS)) {
            if (now < earliest || now >= latest && now - latest >= TTL_MS) clear();
            else replace(signals, timestamps, now, true);
        }
        return signals;
    }

    public Map<String, Long> observedTimes() { return timestamps; }

    public void clear() {
        signals = Map.of();
        timestamps = Map.of();
        earliest = Long.MAX_VALUE;
        latest = -1;
    }
}
