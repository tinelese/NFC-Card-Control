package io.github.tinelese.nfccardcontrol.core;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
public class PowerReuseTest {
    @Test public void repeatedCacheReadsReuseObservationsUntilOneDeviceExpires() {
        RadioCache cache = new RadioCache();
        cache.put(Map.of("b:older", -60, "b:newer", -50), Map.of("b:older", 1000L, "b:newer", 2000L));
        var original = cache.get(3000, true);
        var originalTimes = cache.observedTimes();
        for (int i = 0; i < 100; i++) {
            assertSame(original, cache.get(3000 + i, true));
            assertSame(originalTimes, cache.observedTimes());
        }
        assertEquals(Map.of("b:newer", -50), cache.get(31000, true));
        assertEquals(Map.of("b:newer", 2000L), cache.observedTimes());
        assertTrue(cache.get(32000, true).isEmpty());
        assertEquals(Set.of("b:older", "b:newer"), original.keySet());
        assertEquals(2, originalTimes.size());
    }
    @Test public void bleCachePreservesObservationTimeAndExpiresWithoutRenewal() {
        RadioCache cache = new RadioCache(); cache.put(Map.of("b:beacon", -60), Map.of("b:beacon", 1000L));
        assertEquals(-60, (int) cache.get(2000, true).get("b:beacon")); assertEquals(Map.of("b:beacon",1000L), cache.observedTimes());
        assertFalse(cache.get(30999, true).isEmpty()); assertEquals(Map.of("b:beacon",1000L), cache.observedTimes());
        assertTrue(cache.get(31000, true).isEmpty()); assertTrue(cache.observedTimes().isEmpty());
    }
    @Test public void disablingBluetoothOrClockRollbackInvalidatesCache() {
        RadioCache cache = new RadioCache(); cache.put(Map.of("b:one", -50), Map.of("b:one", 1000L));
        assertTrue(cache.get(2000, false).isEmpty()); assertTrue(cache.get(2100, true).isEmpty());
        cache.put(Map.of("b:one", -50), Map.of("b:one", 1000L)); assertTrue(cache.get(999, true).isEmpty());
    }
    @Test public void latestSuccessfulScanReplacesRatherThanAccumulatesPhantomBeacons() {
        RadioCache cache = new RadioCache(); cache.put(Map.of("b:old", -50), Map.of("b:old", 1000L));
        cache.put(Map.of("b:new", -50), Map.of("b:new", 31000L));
        assertEquals(Set.of("b:new"), cache.get(32000, true).keySet());
        cache.put(Map.of(), Map.of()); assertTrue(cache.get(34000, true).isEmpty());
    }
    @Test public void requestBurstAndUpgradeHaveNoTimerDelay() {
        RequestWindow window = new RequestWindow(); assertTrue(window.send(1000, false));
        for (int i = 0; i < 100; i++) assertFalse(window.send(1000 + i, false));
        assertTrue(window.send(1100, true));
        assertFalse(window.send(1200, false)); assertFalse(window.send(1200, true));
        assertTrue(window.send(2100, true));
        window.clear(); assertTrue(window.send(2100, false));
        assertTrue(window.send(0, true));
    }
}
