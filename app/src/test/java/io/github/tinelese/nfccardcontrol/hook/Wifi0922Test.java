package io.github.tinelese.nfccardcontrol.hook;

import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.SupplicantState;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.ResultReceiver;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import java.lang.reflect.Field;
import java.time.Duration;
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
import org.robolectric.shadows.ShadowWifiInfo;
import org.robolectric.shadows.ShadowWifiManager;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Requests and device-wide broadcasts are independent; only native rows prove acquisition. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = {CellTestSubscriptions.class, Wifi0922Test.Wifi.class,
    io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class})
public class Wifi0922Test {
    private static final String ADDRESS = "12:34:56:78:90:AB", WIFI = "w:" + ADDRESS;
    @Implements(WifiManager.class)
    public static class Wifi extends ShadowWifiManager {
        boolean accepted = true;
        final List<Long> starts = new ArrayList<>();
        @Override @Implementation protected boolean startScan() {
            starts.add(SystemClock.elapsedRealtime()); return accepted;
        }
    }
    private Context context;
    private SystemEnvironment collector;
    private WifiManager manager;
    private Wifi wifi;
    private long revision;
    private Object get(String name) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name); field.setAccessible(true); return field.get(collector);
    }
    private void idle(long millis) throws Exception {
        shadowOf(((Handler)get("handler")).getLooper()).idleFor(Duration.ofMillis(millis));
    }
    private Bundle packet() throws Exception { return (Bundle)get("packet"); }
    private void command(Intent intent) throws Exception {
        intent.putExtra("wifiPrewarmRevision", ++revision);
        ((BroadcastReceiver)get("receiver")).onReceive(context, intent); idle(0);
    }
    private void request(boolean active) throws Exception {
        command(new Intent(EnvironmentProvider.REQUEST).putExtra("reply", new ResultReceiver(null))
            .putExtra("budgetProtocol", 2).putExtra("wifiPrewarmAllowed", true).putExtra("scan", active));
    }
    private void event(Intent intent) throws Exception {
        ((BroadcastReceiver)get("passiveReceiver")).onReceive(context, intent); idle(0);
    }
    private void completion(boolean updated) throws Exception {
        event(new Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).putExtra(WifiManager.EXTRA_RESULTS_UPDATED, updated));
    }
    private static android.net.wifi.ScanResult ap(String address, long at, int level) {
        var result = new android.net.wifi.ScanResult();
        result.BSSID = address; result.SSID = "Native AP"; result.timestamp = at * 1000; result.level = level;
        return result;
    }
    private void measured(long at) { wifi.setScanResults(List.of(ap(ADDRESS, at, -55))); }
    private void connect() {
        WifiInfo info = ShadowWifiInfo.newInstance(); shadowOf(info).setBSSID(ADDRESS);
        shadowOf(info).setSSID("Connected AP"); shadowOf(info).setRssi(-48);
        shadowOf(info).setSupplicantState(SupplicantState.COMPLETED); wifi.setConnectionInfo(info);
    }
    @Before public void setup() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(400)); context = RuntimeEnvironment.getApplication();
        CellTestSubscriptions.activateSingle(context);
        manager = context.getSystemService(WifiManager.class); manager.setWifiEnabled(true);
        wifi = Shadow.extract(manager); wifi.setScanResults(List.of());
        shadowOf(context.getSystemService(BluetoothManager.class).getAdapter()).setEnabled(false);
        collector = WifiManagerFallback.collector(context); shadowOf(((Handler)get("handler")).getLooper()).pause();
    }
    @After public void cleanup() { assertTrue(collector.retire()); }

    @Test public void delayedFailureCannotReleaseNewAcceptedOwnerOrTriggerAnotherScan() throws Exception {
        wifi.accepted = false; request(false); event(new Intent(Intent.ACTION_SCREEN_ON));
        assertEquals(1, wifi.starts.size());
        wifi.accepted = true; request(true); long owner = packet().getLong("wifiRequestedAt");
        assertEquals(2, wifi.starts.size()); Object timeout = get("wifiTimeout");
        idle(100); completion(false); request(true);
        assertTrue((boolean)get("wifiPending")); assertSame(timeout, get("wifiTimeout"));
        assertEquals(owner, packet().getLong("wifiRequestedAt")); assertEquals(2, wifi.starts.size());
        measured(owner + 50); completion(true);
        assertFalse((boolean)get("wifiPending")); assertNull(get("wifiTimeout"));
        assertEquals(owner + 50, packet().getBundle("signalTimes").getLong(WIFI));
        assertEquals("accepted", packet().getString("wifiRequestState"));
    }
    @Test public void updatedBroadcastWithOnlyPreRequestRowsDoesNotCompleteAcceptedOwner() throws Exception {
        long old = SystemClock.elapsedRealtime() - 6000;
        measured(old); request(true); Object timeout = get("wifiTimeout");
        completion(true);
        assertTrue((boolean)get("wifiPending")); assertSame(timeout, get("wifiTimeout"));
        assertEquals(old, packet().getBundle("signalTimes").getLong(WIFI));
        idle(100); measured(SystemClock.elapsedRealtime()); completion(true);
        assertFalse((boolean)get("wifiPending")); assertNull(get("wifiTimeout"));
    }
    @Test public void freshNativeScanIsReusedButConnectionHeartbeatCannotSuppressAcquisition() throws Exception {
        connect(); request(false); assertEquals(0, wifi.starts.size());
        String identity = packet().getBundle("signalMeasurements").getString(WIFI);
        assertFalse(packet().getBundle("sampledSignals").getBoolean(WIFI));
        request(true); assertEquals(1, wifi.starts.size());
        idle(100); measured(SystemClock.elapsedRealtime() - 1); completion(true);
        request(true); assertEquals(1, wifi.starts.size());
        assertEquals(identity, packet().getBundle("signalMeasurements").getString(WIFI));
        assertFalse(packet().getBundle("sampledSignals").getBoolean(WIFI));
        idle(5000); request(true); assertEquals(2, wifi.starts.size());
    }
    @Test public void oneRetryRecoversTransientRejectAndKeepsNativeTime() throws Exception {
        wifi.accepted = false; request(true); long first = wifi.starts.get(0);
        assertTrue(packet().getBoolean("wifiInProgress"));
        idle(300); completion(false); request(true);
        assertEquals(1, wifi.starts.size());
        wifi.accepted = true; idle(450);
        assertEquals(List.of(first, first + 750), wifi.starts);
        idle(200); measured(first + 850); completion(true);
        assertEquals(first + 850, packet().getBundle("signalTimes").getLong(WIFI));
        assertTrue(packet().getBundle("sampledSignals").getBoolean(WIFI));
        assertFalse(packet().getBoolean("wifiInProgress"));
        idle(10000); assertEquals(2, wifi.starts.size());
    }
    @Test public void repeatedRfCannotReplenishRetryAndNextWindowRequiresAnotherEvent() throws Exception {
        wifi.accepted = false; request(true); long first = wifi.starts.get(0);
        for (int i = 0; i < 5; i++) { idle(100); request(true); completion(false); }
        idle(250); assertEquals(List.of(first, first + 750), wifi.starts);
        request(true); assertEquals(2, wifi.starts.size());
        idle(5250); assertEquals(2, wifi.starts.size());
        wifi.accepted = true; request(true); assertEquals(3, wifi.starts.size());
        assertEquals(first + 6000, wifi.starts.get(2).longValue());
    }
    @Test public void retryAcceptanceCannotExtendOriginalSixSecondDeadline() throws Exception {
        wifi.accepted = false; request(true); long first = wifi.starts.get(0);
        wifi.accepted = true; idle(750); assertTrue((boolean)get("wifiPending"));
        idle(5000); completion(false); request(true); assertTrue((boolean)get("wifiPending"));
        idle(250); assertEquals(first + 6000, SystemClock.elapsedRealtime());
        assertFalse((boolean)get("wifiPending")); assertEquals("timeout", packet().getString("wifiObservationState"));
        assertEquals(2, wifi.starts.size());
    }
    @Test public void realScanBeforeRetryCancelsItWithoutRewritingRejectedOutcome() throws Exception {
        wifi.accepted = false; request(true); long first = wifi.starts.get(0);
        idle(500); measured(first + 400); completion(true);
        assertNull(get("wifiRetryTask")); assertEquals("rejected", packet().getString("wifiRequestState"));
        assertEquals(first + 400, packet().getBundle("signalTimes").getLong(WIFI));
        idle(6000); assertEquals(1, wifi.starts.size());
    }
    @Test public void rejectedPrewarmNeverSchedulesItsOwnRetry() throws Exception {
        wifi.accepted = false; request(false); event(new Intent(Intent.ACTION_SCREEN_ON));
        idle(10000); assertEquals(1, wifi.starts.size()); assertNull(get("wifiRetryTask"));
        request(true); assertEquals(2, wifi.starts.size()); idle(750); assertEquals(3, wifi.starts.size());
    }
    @Test public void wifiOffCancelsRetryAndClearsConnectionWithoutRefreshingStaleRows() throws Exception {
        connect(); measured(SystemClock.elapsedRealtime() - 30000); wifi.accepted = false; request(true);
        assertFalse(packet().getBundle("sampledSignals").getBoolean(WIFI));
        manager.setWifiEnabled(false);
        event(new Intent(WifiManager.WIFI_STATE_CHANGED_ACTION).putExtra(WifiManager.EXTRA_WIFI_STATE, WifiManager.WIFI_STATE_DISABLED));
        idle(6000); assertEquals(1, wifi.starts.size()); assertNull(get("wifiRetryTask"));
        assertFalse(packet().getBundle("signals").containsKey(WIFI));
    }
    @Test public void permissionRevocationAndRetirementCancelScheduledRetry() throws Exception {
        wifi.accepted = false; request(true);
        command(new Intent(EnvironmentProvider.REQUEST).putExtra("prewarmConfig", true).putExtra("wifiPrewarmAllowed", false));
        idle(1000); assertEquals(1, wifi.starts.size()); assertNull(get("wifiRetryTask"));
        request(true); assertEquals(2, wifi.starts.size()); assertNotNull(get("wifiRetryTask"));
        assertTrue(collector.retire()); assertNull(get("wifiRetryTask"));
        ShadowSystemClock.advanceBy(Duration.ofSeconds(10)); assertEquals(2, wifi.starts.size());
    }
    @Test public void expiredPlatformRowsStayAbsentUntilNativeMeasurementArrives() throws Exception {
        connect(); long initial = SystemClock.elapsedRealtime();
        List<android.net.wifi.ScanResult> stale = new ArrayList<>();
        for (int i = 0; i < 81; i++) stale.add(ap(String.format("12:34:56:78:90:%02X", i), initial - 30000, -55));
        wifi.setScanResults(stale); wifi.accepted = false; request(true);
        String connection = packet().getBundle("signalMeasurements").getString(WIFI);
        assertEquals(81, packet().getInt("wifiScanReceived")); assertEquals(0, packet().getInt("wifiScanUsable"));
        assertEquals(81, packet().getInt("wifiFilteredStale"));
        assertEquals(1, packet().getBundle("signals").keySet().stream().filter(key -> key.startsWith("w:")).count());
        assertFalse(packet().getBundle("sampledSignals").getBoolean(WIFI));
        assertEquals("connection", packet().getBundle("signalDetails").getBundle(WIFI).getString("source"));
        idle(6000); completion(false);
        assertEquals(connection, packet().getBundle("signalMeasurements").getString(WIFI));
        assertEquals(0, packet().getInt("wifiScanUsable"));
        long measured = SystemClock.elapsedRealtime();
        wifi.setScanResults(List.of(ap("12:34:56:78:90:AC", measured, -60))); completion(true);
        assertEquals(measured, packet().getBundle("signalTimes").getLong("w:12:34:56:78:90:AC"));
        assertTrue(packet().getBundle("sampledSignals").getBoolean("w:12:34:56:78:90:AC"));
        assertEquals("rejected", packet().getString("wifiRequestState"));
    }
}
