package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.ResultReceiver;
import android.os.SystemClock;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class)
public class WifiOrdering099Test {
    private static final String ADDRESS = "12:34:56:78:90:AB", WIFI = "w:" + ADDRESS;
    private SystemEnvironment collector;
    private WifiManager wifi;
    private Object get(String name) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name); field.setAccessible(true); return field.get(collector);
    }
    private void set(String name, Object value) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name); field.setAccessible(true); field.set(collector, value);
    }
    private Bundle collect(android.net.wifi.ScanResult... results) throws Exception {
        shadowOf(wifi).setScanResults(List.of(results)); set("lastRequest", -1L);
        Method method = SystemEnvironment.class.getDeclaredMethod("collect", boolean.class); method.setAccessible(true);
        method.invoke(collector, false); return (Bundle)get("packet");
    }
    private static android.net.wifi.ScanResult ap(String address, long at, int level, String name) {
        android.net.wifi.ScanResult result = new android.net.wifi.ScanResult(); result.BSSID = address;
        result.timestamp = at * 1000; result.level = level; result.SSID = name; return result;
    }
    @Before public void setup() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(200)); Context context = RuntimeEnvironment.getApplication();
        collector = new SystemEnvironment(context); set("reply", new ResultReceiver(null));
        shadowOf(((Handler)get("handler")).getLooper()).pause();
        wifi = context.getSystemService(WifiManager.class); wifi.setWifiEnabled(true);
    }
    @After public void cleanup() { assertTrue(collector.retire()); }
    @Test public void delayedCachePreservesNewerTimeLevelIdentityAndDetailsForTheSameAp() throws Exception {
        long at = SystemClock.elapsedRealtime();
        Bundle original = collect(ap(ADDRESS, at - 10, -50, "Newest"));
        String measurement = original.getBundle("signalMeasurements").getString(WIFI);
        long generation = original.getLong("wifiScanGeneration");
        Bundle cached = collect(ap(ADDRESS, at - 1000, -80, "Older"));
        assertEquals(-50, cached.getBundle("signals").getInt(WIFI));
        assertEquals(at - 10, cached.getBundle("signalTimes").getLong(WIFI));
        assertEquals(measurement, cached.getBundle("signalMeasurements").getString(WIFI));
        assertEquals("Newest", cached.getBundle("signalDetails").getBundle(WIFI).getString("ssid"));
        assertEquals(generation, cached.getLong("wifiScanGeneration"));
    }
    @Test public void nonemptyIncomingMembershipDoesNotRetainAnApMissingFromTheList() throws Exception {
        long at = SystemClock.elapsedRealtime();
        collect(ap(ADDRESS, at - 10, -50, "New"), ap("12:34:56:78:90:AC", at - 10, -55, "Other"));
        Bundle cached = collect(ap(ADDRESS, at - 1000, -75, "Old"));
        assertEquals(java.util.Set.of(WIFI), cached.getBundle("signals").keySet());
        assertEquals(at - 10, cached.getBundle("signalTimes").getLong(WIFI));
    }
    @Test public void invalidReplacementCannotBorrowThePreviouslyValidRssi() throws Exception {
        long at = SystemClock.elapsedRealtime(); collect(ap(ADDRESS, at - 10, -50, "New"));
        Bundle invalid = collect(ap(ADDRESS, at - 1000, 0, "Invalid"));
        assertFalse(invalid.getBundle("signals").containsKey(WIFI));
        assertFalse(invalid.getBundle("signalDetails").containsKey(WIFI));
    }
    @Test public void expiredLocalObservationIsNotRetainedDuringAnOlderCacheRead() throws Exception {
        long at = SystemClock.elapsedRealtime(); collect(ap(ADDRESS, at - 100, -50, "New"));
        ShadowSystemClock.advanceBy(Duration.ofSeconds(30));
        Bundle expired = collect(ap(ADDRESS, at - 1000, -60, "Old"));
        assertFalse(expired.getBundle("signals").containsKey(WIFI));
    }
    @Test public void aNewerNativeMeasurementReplacesTheCacheWithoutChangingCollectorOwnership() throws Exception {
        long at = SystemClock.elapsedRealtime(); Bundle first = collect(ap(ADDRESS, at - 20, -50, "First"));
        String session = first.getString("collectorSession"); assertNotNull(session); assertFalse(session.isBlank());
        Bundle second = collect(ap(ADDRESS, at - 10, -55, "Second"));
        assertEquals(at - 10, second.getBundle("signalTimes").getLong(WIFI));
        assertEquals("Second", second.getBundle("signalDetails").getBundle(WIFI).getString("ssid"));
        assertEquals(session, second.getString("collectorSession"));
        assertEquals(first.getLong("collectorStartedAt"), second.getLong("collectorStartedAt"));
    }
}
