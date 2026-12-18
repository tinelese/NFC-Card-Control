package io.github.tinelese.nfccardcontrol.core;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

public class RadioCacheSequenceTest {
    @Test public void tenThousandSequencesPreserveMembershipSignalClocksAndPreviouslyReturnedMaps() {
        Random random = new Random(0x70180985);
        for (int i = 0; i < 10000; i++) {
            RadioCache cache = new RadioCache();
            long base = 100000L + i * 10L;
            Map<String,Integer> levels = new HashMap<>();
            Map<String,Long> clocks = new HashMap<>();
            int count = random.nextInt(33);
            for (int j = 0; j < count; j++) {
                levels.put("b:" + j, -25 - random.nextInt(95));
                clocks.put("b:" + j, base - random.nextInt(30001));
            }
            cache.put(levels, clocks);
            Map<String,Long> saved = cache.observedTimes();
            Map<String,Long> original = new HashMap<>(clocks);
            for (int step = 0; step < 6; step++) {
                long now = switch (step) {
                    case 0 -> base; case 1 -> base + random.nextInt(30001);
                    case 2 -> base + 29999; case 3 -> base + 30000;
                    default -> base + random.nextInt(120001) - 60000;
                };
                boolean enabled = random.nextInt(16) != 0;
                clocks.entrySet().removeIf(e -> !enabled || now < e.getValue() || now - e.getValue() >= 30000);
                levels.keySet().retainAll(clocks.keySet());
                assertEquals("signals case " + i + " step " + step, levels, cache.get(now, enabled));
                assertEquals(clocks, cache.observedTimes());
                assertEquals(original, saved);
            }
        }
    }
}
