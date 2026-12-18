package io.github.tinelese.nfccardcontrol.hook;

import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.PowerManager;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.os.WorkSource;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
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
import org.robolectric.shadows.ShadowPowerManager;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.shadows.ShadowWifiManager;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Collector ownership, real result filtering and the bounded interactive preparation loop. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = {CellTestSubscriptions.class, WifiRecovery0929Test.Wifi.class,
    WifiRecovery0929Test.Power.class, io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class})
public class WifiRecovery0929Test {
    private static final String ADDRESS = "12:34:56:78:90:AB", KEY = "w:" + ADDRESS;
    @Implements(WifiManager.class) public static class Wifi extends ShadowWifiManager {
        int requests, reads;
        boolean accepted = true;
        @Override @Implementation protected boolean startScan() { requests++; return accepted; }
        @Override @Implementation protected List<ScanResult> getScanResults() { reads++; return super.getScanResults(); }
    }
    @Implements(PowerManager.class) public static class Power extends ShadowPowerManager {
        boolean interactive = true, idle;
        int interactiveChecks;
        @Implementation public boolean isInteractive() { interactiveChecks++; return interactive; }
        @Implementation public boolean isDeviceIdleMode() { return idle; }
    }
    public static class Settings {
        public int type, band, reportEvents;
        public boolean ignoreLocationSettings, hideFromAppOps;
    }
    public interface Listener {
        void onSuccess();
        void onFailure(int reason, String description);
        void onResults(Data[] results);
        void onFullResult(ScanResult result);
        void onPeriodChanged(int period);
    }
    public static class Data {
        private final ScanResult[] results;
        public Data(ScanResult... results) { this.results = results; }
        public ScanResult[] getResults() { return results; }
    }
    public static class Scanner {
        public static final int SCAN_TYPE_LOW_LATENCY = 0, WIFI_BAND_ALL = 15, REPORT_EVENT_AFTER_EACH_SCAN = 1;
        final List<Long> starts = new ArrayList<>();
        final List<Listener> listeners = new ArrayList<>();
        int stops;
        boolean throwsAfterSubmit;
        public void startScan(Settings settings, Executor executor, Listener listener, WorkSource source) {
            assertEquals(SCAN_TYPE_LOW_LATENCY, settings.type); assertEquals(WIFI_BAND_ALL, settings.band);
            assertFalse(settings.ignoreLocationSettings); assertFalse(settings.hideFromAppOps);
            starts.add(SystemClock.elapsedRealtime()); listeners.add(listener);
            if (throwsAfterSubmit) throw new IllegalStateException("submitted then failed");
        }
        public void stopScan(Listener listener) { assertTrue(listeners.contains(listener)); stops++; }
        Listener latest() { return listeners.get(listeners.size() - 1); }
    }
    private Context context;
    private SystemEnvironment collector;
    private WifiManager manager;
    private Wifi wifi;
    private Power power;
    private Scanner scanner;
    private boolean unsupported;
    private long revision;
    private Object get(String name) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name); field.setAccessible(true); return field.get(collector);
    }
    private Bundle packet() throws Exception { return (Bundle)get("packet"); }
    private void idle(long millis) throws Exception {
        shadowOf(((Handler)get("handler")).getLooper()).idleFor(Duration.ofMillis(millis));
    }
    private void command(Intent intent) throws Exception {
        intent.putExtra("wifiPrewarmRevision", ++revision);
        ((BroadcastReceiver)get("receiver")).onReceive(context, intent); idle(0);
    }
    private void request(boolean active) throws Exception {
        command(new Intent(EnvironmentProvider.REQUEST).putExtra("reply", new ResultReceiver(null))
            .putExtra("budgetProtocol", 2).putExtra("wifiPrewarmAllowed", true).putExtra("scan", active));
    }
    private void event(String action) throws Exception {
        ((BroadcastReceiver)get("passiveReceiver")).onReceive(context, new Intent(action)); idle(0);
    }
    private static ScanResult ap(String bssid, long at, int level) {
        ScanResult row = new ScanResult(); row.BSSID = bssid; row.SSID = "Measured AP";
        row.timestamp = at * 1000; row.level = level; return row;
    }
    private void results(ScanResult... rows) throws Exception { scanner.latest().onResults(new Data[]{new Data(rows)}); idle(0); }
    @Before public void setup() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(400)); context = RuntimeEnvironment.getApplication();
        CellTestSubscriptions.activateSingle(context); manager = context.getSystemService(WifiManager.class);
        manager.setWifiEnabled(true); wifi = Shadow.extract(manager); wifi.setScanResults(List.of());
        power = Shadow.extract(context.getSystemService(PowerManager.class));
        shadowOf(context.getSystemService(BluetoothManager.class).getAdapter()).setEnabled(false);
        scanner = new Scanner();
        collector = new SystemEnvironment(context, WifiRequestProbe.disabled(), handler -> new WifiSingleScan(handler,
            SystemClock::elapsedRealtime, () -> unsupported ? null : WifiSingleScan.Binding.create(scanner,
                Scanner.class, Settings.class, Listener.class, Data.class), WorkSource::new));
        shadowOf(((Handler)get("handler")).getLooper()).pause();
    }
    @After public void cleanup() { assertTrue(collector.retire()); }

    @Test public void passiveRequestWithFreshConfigSchedulesMaintenanceOnce() throws Exception {
        int checks = power.interactiveChecks;
        request(false);
        assertEquals(checks + 1, power.interactiveChecks);
        assertNotNull(get("wifiMaintenanceTask"));
        assertTrue(scanner.starts.isEmpty());
        idle(20000); assertEquals(1, scanner.starts.size());
    }
    @Test public void interactiveMaintenanceCoalescesAndKeepsTwentySecondAttemptSpacing() throws Exception {
        request(false); event(Intent.ACTION_SCREEN_ON); long first = scanner.starts.get(0);
        int checks = power.interactiveChecks;
        for (int i = 0; i < 20; i++) event(Intent.ACTION_USER_PRESENT);
        assertEquals(checks, power.interactiveChecks);
        results(ap(ADDRESS, first, -55));
        idle(19999); assertEquals(1, scanner.starts.size()); idle(1);
        assertEquals(List.of(first, first + 20000), scanner.starts);
        assertEquals(first, packet().getBundle("signalTimes").getLong(KEY));
        idle(20000); assertEquals(List.of(first, first + 20000, first + 40000), scanner.starts);
        assertEquals(0, wifi.requests); assertEquals(0L, get("scanStarts"));
    }
    @Test public void maintenanceReadsFreshPlatformRowsWithoutRefreshingTheirClockOrStartingScan() throws Exception {
        request(false); idle(19000); long measured = SystemClock.elapsedRealtime() - 100;
        int checks = power.interactiveChecks;
        wifi.setScanResults(List.of(ap(ADDRESS, measured, -55))); idle(1000);
        assertEquals(checks + 1, power.interactiveChecks);
        assertTrue(scanner.starts.isEmpty()); assertEquals(measured, packet().getBundle("signalTimes").getLong(KEY));
        String identity = packet().getBundle("signalMeasurements").getString(KEY);
        event(Intent.ACTION_USER_PRESENT); assertTrue(scanner.starts.isEmpty());
        assertEquals(identity, packet().getBundle("signalMeasurements").getString(KEY));
        idle(20000); assertEquals(1, scanner.starts.size()); assertEquals(0, wifi.requests);
    }
    @Test public void idleExitDefersToCooldownAndCancelsPreviousNativeOwner() throws Exception {
        request(false); event(Intent.ACTION_SCREEN_ON); Listener old = scanner.latest(); long first = scanner.starts.get(0);
        idle(1000); power.idle = true; event(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED);
        assertNull(get("wifiMaintenanceTask")); assertEquals(-1L, get("wifiDirectOwner"));
        old.onResults(new Data[]{new Data(ap(ADDRESS, first + 500, -55))}); idle(0);
        assertFalse(packet().getBundle("signals").containsKey(KEY));
        power.idle = false; event(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED);
        for (int i = 0; i < 10; i++) event(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED);
        idle(18999); assertEquals(1, scanner.starts.size()); idle(1);
        assertEquals(List.of(first, first + 20000), scanner.starts);
    }
    @Test public void lifecycleStopsPreparationAndNeverLetsOldCallbacksReattach() throws Exception {
        request(false); event(Intent.ACTION_SCREEN_ON); Listener old = scanner.latest();
        power.interactive = false; event(Intent.ACTION_SCREEN_OFF); idle(60000);
        assertEquals(1, scanner.starts.size()); assertNull(get("wifiMaintenanceTask"));
        power.interactive = true; event(Intent.ACTION_SCREEN_ON); assertEquals(2, scanner.starts.size());
        command(new Intent(EnvironmentProvider.REQUEST).putExtra("prewarmConfig", true).putExtra("wifiPrewarmAllowed", false));
        idle(60000); assertEquals(2, scanner.starts.size()); assertEquals(-1L, get("wifiDirectOwner"));
        request(false); idle(20000); assertEquals(3, scanner.starts.size());
        manager.setWifiEnabled(false);
        ((BroadcastReceiver)get("passiveReceiver")).onReceive(context, new Intent(WifiManager.WIFI_STATE_CHANGED_ACTION)
            .putExtra(WifiManager.EXTRA_WIFI_STATE, WifiManager.WIFI_STATE_DISABLED)); idle(0);
        assertNull(get("wifiMaintenanceTask")); idle(60000); assertEquals(3, scanner.starts.size());
        manager.setWifiEnabled(true); request(false); idle(20000); assertEquals(4, scanner.starts.size());
        command(new Intent(EnvironmentProvider.REQUEST).putExtra("clear", true));
        old.onResults(new Data[]{new Data(ap(ADDRESS, SystemClock.elapsedRealtime(), -55))}); idle(60000);
        assertNull(get("reply")); assertFalse(packet().containsKey("signals")); assertEquals(4, scanner.starts.size());
        request(false); assertNotNull(get("wifiMaintenanceTask")); assertTrue(collector.retire());
        assertNull(get("wifiMaintenanceTask")); assertEquals(-1L, get("wifiDirectOwner"));
    }
    @Test public void observedRadioOffRetiresOwnerAndRejectsPreDisablePlatformRows() throws Exception {
        request(true);
        long first = scanner.starts.get(0);
        results();
        assertTrue(packet().containsKey("wifiScanCompletedAt"));
        idle(6001);
        request(true);
        Listener old = scanner.latest();
        assertTrue((long)get("wifiDirectOwner") >= 0);
        manager.setWifiEnabled(false);
        event(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        assertEquals(-1L, get("wifiDirectOwner"));
        assertFalse(packet().containsKey("wifiScanCompletedAt"));
        assertEquals("disabled", packet().getString("wifiObservationState"));

        manager.setWifiEnabled(true);
        wifi.setScanResults(List.of(ap(ADDRESS, first, -50)));
        event(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        assertFalse(packet().getBundle("signals").containsKey(KEY));
        long now = SystemClock.elapsedRealtime();
        old.onResults(new Data[]{new Data(ap(ADDRESS, now, -45))}); idle(0);
        assertFalse(packet().getBundle("signals").containsKey(KEY));
        idle(1);
        long fresh = SystemClock.elapsedRealtime();
        wifi.setScanResults(List.of(ap(ADDRESS, fresh, -52)));
        event(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        assertEquals(fresh, packet().getBundle("signalTimes").getLong(KEY));
        long completed = packet().getLong("wifiScanCompletedAt", -1);
        idle(4);
        wifi.setScanResults(List.of(ap(ADDRESS, first, -90)));
        ((BroadcastReceiver)get("passiveReceiver")).onReceive(context, new Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
                .putExtra(WifiManager.EXTRA_RESULTS_UPDATED, true));
        idle(0);
        assertEquals(-52, packet().getBundle("signals").getInt(KEY));
        assertEquals(fresh, packet().getBundle("signalTimes").getLong(KEY));
        assertEquals(completed, packet().getLong("wifiScanCompletedAt", -1));
    }

    @Test public void sixSecondObservationTimeoutRetainsNativeOwnerAndAcceptsNineSecondRows() throws Exception {
        request(true); long first = scanner.starts.get(0); scanner.latest().onSuccess(); idle(0);
        idle(6000); assertEquals("timeout", packet().getString("wifiObservationState"));
        assertTrue(packet().getBoolean("wifiInProgress")); request(true);
        assertEquals(1, scanner.starts.size()); idle(3500);
        long measured = first + 9200; int reads = wifi.reads; results(ap(ADDRESS, measured, -55));
        assertEquals(reads, wifi.reads); assertEquals(measured, packet().getBundle("signalTimes").getLong(KEY));
        assertEquals("observed", packet().getString("wifiObservationState"));
        assertFalse(packet().getBoolean("wifiInProgress")); assertEquals(0, wifi.requests);
        wifi.setScanResults(List.of(ap("12:34:56:78:90:AC", first - 6000, -45)));
        event(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        assertEquals(measured, packet().getBundle("signalTimes").getLong(KEY));
        assertFalse(packet().getBundle("signals").containsKey("w:12:34:56:78:90:AC"));
    }
    @Test public void directRowsUseSharedAgeIdentityDeduplicationAndCapacityRules() throws Exception {
        request(true); long now = SystemClock.elapsedRealtime(); List<ScanResult> rows = new ArrayList<>();
        for (int i = 0; i < 35; i++) rows.add(ap(String.format("12:34:56:78:91:%02X", i), now - 10, -55));
        rows.add(ap("12:34:56:78:91:00", now, -40));
        rows.add(ap(ADDRESS, now - 30000, -40)); rows.add(ap(ADDRESS, now + 1, -40));
        rows.add(ap("invalid", now, -40)); rows.add(ap(ADDRESS, now, -90));
        results(rows.toArray(new ScanResult[0]));
        assertEquals(32, packet().getInt("wifiScanUsable")); assertEquals(35, packet().getInt("wifiScanEligible"));
        assertEquals(3, packet().getInt("wifiScanOmitted")); assertEquals(1, packet().getInt("wifiFilteredExpired"));
        assertEquals(1, packet().getInt("wifiFilteredFuture")); assertEquals(1, packet().getInt("wifiFilteredInvalid"));
        assertEquals(1, packet().getInt("wifiFilteredWeak"));
        assertEquals(now, packet().getBundle("signalTimes").getLong("w:12:34:56:78:91:00"));
        assertFalse(packet().getBundle("signals").containsKey(KEY));
    }
    @Test public void submittedFailureNeverFallsBackOrReplenishesSameActiveWindow() throws Exception {
        scanner.throwsAfterSubmit = true; request(true); long first = scanner.starts.get(0);
        assertEquals("failed", packet().getString("wifiRequestState"));
        for (int i = 0; i < 5; i++) { idle(100); request(true); }
        assertEquals(1, scanner.starts.size()); assertEquals(0, wifi.requests);
        idle(5500); request(true); assertEquals(List.of(first, first + 6000), scanner.starts);
        assertEquals(0, wifi.requests);
    }
    @Test public void unsupportedBeforeSubmissionUsesExactlyTheExistingBoundedFallback() throws Exception {
        unsupported = true; wifi.accepted = false; request(true);
        assertTrue(scanner.starts.isEmpty()); assertEquals(1, wifi.requests);
        request(true); idle(750); assertEquals(2, wifi.requests);
        request(true); idle(5250); assertEquals(2, wifi.requests);
        assertTrue(packet().getString("wifiScanStatus").contains("manager-fallback/unsupported"));
    }
    @Test public void differentBatchesWithinOneMillisecondKeepTheNewerScan() throws Exception {
        request(true); long measured = scanner.starts.get(0) + 100; idle(101);
        ScanResult direct = ap(ADDRESS, measured, -55); direct.timestamp += 900;
        results(direct);
        String other = "12:34:56:78:90:AC";
        ScanResult platform = ap(other, measured, -45); platform.timestamp += 100;
        wifi.setScanResults(List.of(platform)); event(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        assertEquals(measured, packet().getBundle("signalTimes").getLong(KEY));
        assertFalse(packet().getBundle("signals").containsKey("w:" + other));
        platform = ap(other, measured, -45); platform.timestamp += 950;
        wifi.setScanResults(List.of(platform)); event(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        assertEquals(measured, packet().getBundle("signalTimes").getLong("w:" + other));
        assertFalse(packet().getBundle("signals").containsKey(KEY));
        long expires = (long)get("wifiDirectWatermarkExpiresAt");
        ScanResult delayed = ap(ADDRESS, measured, -45); delayed.timestamp += 925;
        wifi.setScanResults(List.of(delayed)); event(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        assertEquals(measured, packet().getBundle("signalTimes").getLong("w:" + other));
        assertFalse(packet().getBundle("signals").containsKey(KEY));
        assertEquals(expires, get("wifiDirectWatermarkExpiresAt"));
    }
    @Test public void directCompletionWatermarkPreventsOldCacheRevivalAndExpires() throws Exception {
        request(true); long first = scanner.starts.get(0); results();
        wifi.setScanResults(List.of(ap(ADDRESS, first - 1000, -55)));
        event(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        assertFalse(packet().getBundle("signals").containsKey(KEY));
        assertEquals(0, packet().getInt("wifiScanUsable"));
        request(true); idle(5999); request(true); assertEquals(1, scanner.starts.size());
        idle(1); request(true); assertEquals(2, scanner.starts.size());
        long second = scanner.starts.get(1);
        results(ap(ADDRESS, second, -90), ap("invalid", second, -45), ap(ADDRESS, second + 100000, -55));
        wifi.setScanResults(List.of(ap(ADDRESS, second - 1, -55)));
        event(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        assertFalse(packet().getBundle("signals").containsKey(KEY));
        assertEquals(second * 1000, get("wifiDirectWatermarkMicros"));
        request(true); assertEquals(2, scanner.starts.size());

        // Stop maintenance so only explicit requests exercise the completion watermark.
        power.interactive = false; event(Intent.ACTION_SCREEN_OFF);
        idle(6000); request(true); assertEquals(3, scanner.starts.size());
        long third = scanner.starts.get(2); idle(100);
        List<ScanResult> rows = new ArrayList<>();
        for (int i = 0; i < 32; i++) rows.add(ap(String.format("12:34:56:78:91:%02X", i), third - 100, -45));
        rows.add(ap(ADDRESS, third + 100, -80)); // Newest native row loses the capacity ranking.
        results(rows.toArray(new ScanResult[0]));
        assertEquals(32, packet().getInt("wifiScanUsable"));
        assertEquals(1, packet().getInt("wifiScanOmitted"));
        assertFalse(packet().getBundle("signals").containsKey(KEY));
        assertEquals((third + 100) * 1000, get("wifiDirectWatermarkMicros"));
        wifi.setScanResults(List.of(ap(ADDRESS, third + 50, -55)));
        event(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        assertFalse(packet().getBundle("signals").containsKey(KEY));
        wifi.setScanResults(List.of(ap(ADDRESS, third + 100, -55)));
        event(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        assertEquals(third + 100, packet().getBundle("signalTimes").getLong(KEY));

        long expires = (long)get("wifiDirectWatermarkExpiresAt");
        idle(29999); event(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        assertEquals(third + 100, packet().getBundle("signalTimes").getLong(KEY));
        idle(1); assertEquals(expires, SystemClock.elapsedRealtime());
        event(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        assertEquals(-1L, get("wifiDirectWatermarkMicros"));
        assertEquals(-1L, get("wifiDirectWatermarkExpiresAt"));
        assertFalse(packet().getBundle("signals").containsKey(KEY));
        wifi.setScanResults(List.of(ap(ADDRESS, expires - 1, -55)));
        event(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        assertEquals(expires - 1, packet().getBundle("signalTimes").getLong(KEY));
        assertEquals(3, scanner.starts.size()); assertEquals(0, wifi.requests);
    }
}
