package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.ResultReceiver;
import android.os.SystemClock;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.shadows.ShadowWifiManager;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Explain rejected native clocks without turning diagnostic timestamps into radio evidence. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = {WifiTime0928Test.Wifi.class, io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class})
public class WifiTime0928Test {
    @Implements(WifiManager.class)
    public static class Wifi extends ShadowWifiManager {
        List<ScanResult> rows = List.of();
        RuntimeException failure;
        long delay;
        int state = WifiManager.WIFI_STATE_ENABLED, reads;
        @Override @Implementation public int getWifiState() { return state; }
        @Override @Implementation protected List<ScanResult> getScanResults() {
            reads++;
            long elapsed = delay; delay = 0;
            ShadowSystemClock.advanceBy(Duration.ofMillis(elapsed));
            if (failure != null) throw failure;
            return rows;
        }
    }
    private SystemEnvironment collector;
    private Wifi wifi;
    private static ScanResult ap(int suffix, long at, int level) {
        ScanResult row = new ScanResult();
        row.BSSID = String.format("12:34:56:78:90:%02X", suffix);
        row.SSID = "Clock sample"; row.timestamp = at * 1000; row.level = level;
        return row;
    }
    private Object get(String name) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name); field.setAccessible(true);
        return field.get(collector);
    }
    private void set(String name, Object value) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name); field.setAccessible(true); field.set(collector, value);
    }
    private void probeEvent(long epoch, long sequence, String trace) throws Exception {
        Bundle event = new Bundle(); event.putLong("wifiPlatformRequestSeq", sequence);
        event.putLong("wifiPlatformObservedAt", SystemClock.elapsedRealtime());
        event.putString("wifiPlatformStatus", "supported"); event.putString("wifiPlatformTrace", "#" + sequence + " " + trace);
        Method enqueue = SystemEnvironment.class.getDeclaredMethod("enqueueWifiPlatformDiagnostic", long.class, long.class, Bundle.class);
        enqueue.setAccessible(true); enqueue.invoke(collector, epoch, sequence, event);
    }
    private List<Bundle> probeDeliveries() throws Exception {
        List<Bundle> updates = new ArrayList<>();
        set("reply", new ResultReceiver(null) {
            @Override protected void onReceiveResult(int code, Bundle data) { updates.add(data.deepCopy()); }
        });
        return updates;
    }
    @Before public void setup() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(400));
        Context context = RuntimeEnvironment.getApplication();
        wifi = Shadow.extract(context.getSystemService(WifiManager.class));
        collector = new SystemEnvironment(context);
        shadowOf(((Handler)get("handler")).getLooper()).pause();
    }
    @After public void cleanup() { assertTrue(collector.retire()); }
    private Bundle read(boolean completed) throws Exception {
        Bundle out = new Bundle(), signals = new Bundle(), times = new Bundle();
        Method read = SystemEnvironment.class.getDeclaredMethod("readWifi", Bundle.class,
            Bundle.class, Bundle.class, long.class, boolean.class);
        read.setAccessible(true); read.invoke(collector, out, signals, times, SystemClock.elapsedRealtime(), completed);
        out.putBundle("signals", signals); out.putBundle("signalTimes", times);
        Method publish = SystemEnvironment.class.getDeclaredMethod("push", Bundle.class);
        publish.setAccessible(true); publish.invoke(collector, out);
        return out;
    }
    private static void assertNoRawRange(Bundle data) {
        assertEquals(-1, data.getLong("wifiRawTimestampMin", Long.MIN_VALUE));
        assertEquals(-1, data.getLong("wifiRawTimestampMax", Long.MIN_VALUE));
    }
    @Test public void splitClockReasonsKeepThirtySecondAndFutureBoundaries() throws Exception {
        long now = SystemClock.elapsedRealtime();
        wifi.rows = List.of(ap(1, now - 29999, -55), ap(2, now, -55),
            ap(3, now - 30000, -55), ap(4, now + 1, -55), ap(5, 0, -55), ap(6, -1, -55));
        Bundle data = read(false);
        assertEquals(1, data.getInt("wifiFilteredExpired"));
        assertEquals(1, data.getInt("wifiFilteredFuture"));
        assertEquals(2, data.getInt("wifiFilteredNonpositive"));
        assertEquals(4, data.getInt("wifiFilteredStale"));
        assertEquals(2, data.getInt("wifiScanUsable"));
        assertEquals(java.util.Set.of("w:12:34:56:78:90:01", "w:12:34:56:78:90:02"),
            data.getBundle("signals").keySet());
        assertEquals(now - 29999, data.getBundle("signalTimes").getLong("w:12:34:56:78:90:01"));
        assertEquals(now - 30000, data.getLong("wifiRawTimestampMin"));
        assertEquals(now + 1, data.getLong("wifiRawTimestampMax"));
        assertEquals(now, data.getLong("wifiNativeNewestAt"));
    }
    @Test public void rawRangeIncludesInvalidWeakAndFutureRowsWithoutPublishingThem() throws Exception {
        long now = SystemClock.elapsedRealtime();
        ScanResult invalid = ap(1, now - 350000, -55); invalid.BSSID = "invalid";
        ScanResult submillisecond = ap(2, 0, -55); submillisecond.timestamp = 999;
        wifi.rows = Arrays.asList(null, invalid, submillisecond,
            ap(3, now - 10, -100), ap(4, now + 5000, -55), ap(5, now - 50, -55));
        Bundle data = read(false);
        assertEquals(0, data.getLong("wifiRawTimestampMin"));
        assertEquals(now + 5000, data.getLong("wifiRawTimestampMax"));
        assertEquals(2, data.getInt("wifiFilteredInvalid"));
        assertEquals(1, data.getInt("wifiFilteredWeak"));
        assertEquals(1, data.getInt("wifiFilteredFuture"));
        assertEquals(1, data.getInt("wifiFilteredNonpositive"));
        assertEquals(1, data.getInt("wifiScanUsable"));
        assertEquals(java.util.Set.of("w:12:34:56:78:90:05"), data.getBundle("signals").keySet());
        assertEquals(now - 50, data.getLong("wifiNativeNewestAt"));
    }
    @Test public void readClocksCoverBinderDelayAndAdmitOnlyAlreadyMeasuredRows() throws Exception {
        long started = SystemClock.elapsedRealtime(), uptime = SystemClock.uptimeMillis();
        wifi.delay = 120;
        wifi.rows = List.of(ap(1, started + 60, -55), ap(2, started + 121, -55));
        Bundle data = read(false);
        assertEquals(started, data.getLong("wifiReadStartedAt"));
        assertEquals(started + 120, data.getLong("wifiReadCompletedAt"));
        assertEquals(started + 120, data.getLong("wifiReadAt"));
        assertEquals(started + 120, data.getLong("wifiClockElapsedAt"));
        assertEquals(uptime + 120, data.getLong("wifiClockUptimeAt"));
        assertEquals(started + 60, data.getBundle("signalTimes").getLong("w:12:34:56:78:90:01"));
        assertFalse(data.getBundle("signals").containsKey("w:12:34:56:78:90:02"));
        assertEquals(1, data.getInt("wifiFilteredFuture"));
    }
    @Test public void cacheOnlyAndCompletedEmptyReadsClearRawRangeButKeepTheirDifferentMeaning() throws Exception {
        long measured = SystemClock.elapsedRealtime() - 20;
        wifi.rows = List.of(ap(1, measured, -55)); read(false);
        wifi.rows = List.of();
        Bundle cached = read(false);
        assertNoRawRange(cached);
        assertEquals(0, cached.getInt("wifiScanReceived"));
        assertEquals(measured, cached.getBundle("signalTimes").getLong("w:12:34:56:78:90:01"));
        assertTrue(cached.getLong("wifiReadCompletedAt") >= 0);
        Bundle empty = read(true);
        assertNoRawRange(empty);
        assertTrue(empty.getBundle("signals").isEmpty());
        assertEquals("empty", empty.getString("wifiObservationState"));
    }
    @Test public void nullAndThrownReadsCannotReuseRawRangeOrRenewCachedMeasurement() throws Exception {
        long measured = SystemClock.elapsedRealtime() - 20;
        wifi.rows = List.of(ap(1, measured, -55)); read(false);
        wifi.rows = null;
        Bundle missing = read(false);
        assertNoRawRange(missing);
        assertEquals(-1, missing.getInt("wifiScanReceived"));
        assertEquals(measured, missing.getBundle("signalTimes").getLong("w:12:34:56:78:90:01"));
        wifi.rows = List.of(ap(1, measured, -55)); read(false);
        wifi.failure = new SecurityException("fixture denial"); wifi.delay = 30;
        long started = SystemClock.elapsedRealtime();
        Bundle denied = read(false);
        assertNoRawRange(denied);
        assertEquals("denied", denied.getString("wifiObservationState"));
        assertEquals(started, denied.getLong("wifiReadStartedAt"));
        assertEquals(started + 30, denied.getLong("wifiReadCompletedAt"));
        assertEquals(measured, denied.getBundle("signalTimes").getLong("w:12:34:56:78:90:01"));
    }
    @Test public void unavailableOrDisabledWifiClearsCurrentReadFactsWithoutPretendingToRead() throws Exception {
        long measured = SystemClock.elapsedRealtime() - 20;
        wifi.rows = List.of(ap(1, measured, -55));
        Bundle before = read(false); int calls = wifi.reads;
        wifi.state = WifiManager.WIFI_STATE_UNKNOWN;
        Bundle unavailable = read(false);
        assertEquals(calls, wifi.reads); assertNoRawRange(unavailable);
        for (String key : List.of("wifiReadStartedAt", "wifiReadCompletedAt", "wifiClockUptimeAt", "wifiClockElapsedAt"))
            assertEquals(key, -1, unavailable.getLong(key, Long.MIN_VALUE));
        assertEquals(before.getLong("wifiReadAt"), unavailable.getLong("wifiReadAt"));
        assertEquals(measured, unavailable.getBundle("signalTimes").getLong("w:12:34:56:78:90:01"));
        wifi.state = WifiManager.WIFI_STATE_DISABLED;
        Bundle disabled = read(false);
        assertEquals(calls, wifi.reads); assertNoRawRange(disabled);
        assertEquals(-1, disabled.getLong("wifiReadCompletedAt", Long.MIN_VALUE));
        assertTrue(disabled.getBundle("signals").isEmpty());
        assertEquals("disabled", disabled.getString("wifiObservationState"));
    }
    @Test public void platformStagesCoalesceToOnePushWithCurrentAndLateFailureSeparated() throws Exception {
        List<Bundle> deliveries = probeDeliveries(); set("wifiPlatformActiveRequestSeq", 2L);
        probeEvent(0, 2, "stage=0"); Object flush = get("wifiPlatformFlush");
        for (int i = 1; i < 25; i++) probeEvent(0, 2, "api=true;stage=" + i);
        probeEvent(0, 1, "failure!=7:late failure");
        probeEvent(0, 1, "api=true");
        probeEvent(0, 3, "api=true");
        assertSame(flush, get("wifiPlatformFlush")); assertTrue(deliveries.isEmpty());
        shadowOf(((Handler)get("handler")).getLooper()).idle();
        assertEquals(1, deliveries.size());
        assertEquals(2, deliveries.get(0).getLong("wifiPlatformRequestSeq"));
        assertTrue(deliveries.get(0).getString("wifiPlatformTrace").contains("stage=24"));
        assertTrue(deliveries.get(0).getString("wifiPlatformPreviousTrace").contains("#1 failure!=7"));
        assertNull(get("wifiPlatformFlush"));
    }
    @Test public void boundedPlatformQueueClearInvalidatesFlushAndLateOldEpoch() throws Exception {
        List<Bundle> deliveries = probeDeliveries(); set("wifiPlatformActiveRequestSeq", 12L);
        probeEvent(0, 1, "failure!=2:older failure");
        for (int i = 2; i <= 12; i++) probeEvent(0, i, "api=true");
        java.util.Map<?, ?> queued = (java.util.Map<?, ?>)get("wifiPlatformUpdates");
        assertEquals(8, queued.size()); assertTrue(queued.containsKey(1L)); assertTrue(queued.containsKey(12L));
        Method clear = SystemEnvironment.class.getDeclaredMethod("clearWifiPlatformProbe", boolean.class);
        clear.setAccessible(true); clear.invoke(collector, false);
        probeEvent(0, 1, "failure!=3:after clear");
        shadowOf(((Handler)get("handler")).getLooper()).idle();
        assertTrue(deliveries.isEmpty()); assertTrue(queued.isEmpty());
        set("wifiPlatformActiveRequestSeq", 13L);
        probeEvent((long)get("wifiPlatformEpoch"), 13, "api=true");
        shadowOf(((Handler)get("handler")).getLooper()).idle();
        assertEquals(1, deliveries.size()); assertEquals(13, deliveries.get(0).getLong("wifiPlatformRequestSeq"));
        assertEquals("", deliveries.get(0).getString("wifiPlatformPreviousTrace"));
    }
}
