package io.github.tinelese.nfccardcontrol.hook;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.location.Location;
import android.location.LocationManager;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.telephony.CellInfo;
import android.telephony.TelephonyManager;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.ScanPolicy;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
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
import org.robolectric.shadows.ShadowBluetoothAdapter;
import org.robolectric.shadows.ShadowBluetoothLeScanner;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.shadows.ShadowTelephonyManager;
import org.robolectric.shadows.ShadowWifiManager;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Actual receiver/grant continuation ordering, retaining every measurement's native clock. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {33, 36}, shadows = {CellTestSubscriptions.class, RadioStartup0911Test.Phone.class,
    RadioStartup0911Test.Wifi.class, RadioStartup0911Test.Adapter.class,
    RadioStartup0911Test.Scanner.class, io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class})
public class RadioStartup0911Test {
    private static final String BLE = "b:12:34:56:78:90:AB";
    private static Scanner activeScanner;
    private static BluetoothAdapter activeAdapter;
    private static final List<String> operations = new ArrayList<>();

    @Implements(WifiManager.class)
    public static class Wifi extends ShadowWifiManager {
        int requests, reads;
        long delay, sampleAt = -1, readAt = -1;
        boolean sampleDuringRead;
        @Override @Implementation protected boolean startScan() {
            requests++; operations.add("wifi-request"); return true;
        }
        @Override @Implementation protected List<android.net.wifi.ScanResult> getScanResults() {
            reads++; readAt = SystemClock.elapsedRealtime(); operations.add("wifi-cache");
            long first = Math.min(100, delay);
            ShadowSystemClock.advanceBy(Duration.ofMillis(first));
            if (sampleDuringRead && activeScanner.callback != null) {
                sampleAt = SystemClock.elapsedRealtime();
                activeScanner.callback.onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES,
                    new ScanResult(activeAdapter.getRemoteDevice("12:34:56:78:90:AB"), null, -55, sampleAt * 1000000));
            }
            ShadowSystemClock.advanceBy(Duration.ofMillis(delay - first));
            return List.of();
        }
    }
    @Implements(TelephonyManager.class)
    public static class Phone extends ShadowTelephonyManager {
        @Override @Implementation protected List<CellInfo> getAllCellInfo() {
            operations.add("cell-cache"); return List.of();
        }
    }
    @Implements(BluetoothAdapter.class)
    public static class Adapter extends ShadowBluetoothAdapter {
        long bondedDelay;
        int bondedReads;
        Set<BluetoothDevice> bonded = Set.of();
        @Override @Implementation public boolean isLeExtendedAdvertisingSupported() { return true; }
        @Override @Implementation public Set<BluetoothDevice> getBondedDevices() {
            bondedReads++; operations.add("bonded-cache");
            ShadowSystemClock.advanceBy(Duration.ofMillis(bondedDelay));
            return bonded;
        }
    }
    @Implements(BluetoothLeScanner.class)
    public static class Scanner extends ShadowBluetoothLeScanner {
        ScanCallback callback;
        long startedAt = -1;
        int starts;
        List<ScanFilter> filters;
        @Override @Implementation protected void startScan(List<ScanFilter> filters, ScanSettings settings, ScanCallback callback) {
            this.callback = callback; startedAt = SystemClock.elapsedRealtime(); starts++;
            this.filters = List.copyOf(filters);
            operations.add("ble-start"); super.startScan(filters, settings, callback);
        }
    }

    private Context context;
    private SystemEnvironment collector;
    private Wifi wifi;
    private final List<ResultReceiver> grants = new ArrayList<>();
    private final ResultReceiver discard = new ResultReceiver(null);
    private final ResultReceiver budget = new ResultReceiver(null) {
        @Override protected void onReceiveResult(int code, Bundle request) {
            operations.add("ble-permit"); grants.add(request.getParcelable("reply", ResultReceiver.class));
        }
    };

    private Object get(String key) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(key); field.setAccessible(true); return field.get(collector);
    }
    private void set(String key, Object value) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(key); field.setAccessible(true); field.set(collector, value);
    }
    private Object call(String name, Class<?>[] types, Object... args) throws Exception {
        Method method = SystemEnvironment.class.getDeclaredMethod(name, types); method.setAccessible(true);
        return method.invoke(collector, args);
    }
    private void idle(long millis) throws Exception {
        shadowOf(((Handler)get("handler")).getLooper()).idleFor(Duration.ofMillis(millis));
    }
    private Bundle packet() throws Exception { return (Bundle)get("packet"); }
    private void request(boolean active) throws Exception {
        Intent intent = new Intent(EnvironmentProvider.REQUEST).putExtra("reply", discard)
            .putExtra("budget", budget).putExtra("budgetProtocol", 2).putExtra("scan", active);
        ((BroadcastReceiver)get("receiver")).onReceive(context, intent); idle(0);
    }
    private void grant(int index, boolean allowed) throws Exception {
        Bundle claim = new Bundle(); claim.putBoolean("allowed", allowed); grants.get(index).send(0, claim); idle(0);
    }
    private void clear() throws Exception {
        ((BroadcastReceiver)get("receiver")).onReceive(context, new Intent(EnvironmentProvider.REQUEST).putExtra("clear", true));
        idle(0);
    }
    private void addObservation(Bundle target, String key, boolean sampled) {
        long at = SystemClock.elapsedRealtime() - 100;
        for (String name : List.of("signals", "signalTimes", "signalMeasurements", "sampledSignals", "signalDetails")) {
            Bundle rows = target.getBundle(name);
            if (rows == null) { rows = new Bundle(); target.putBundle(name, rows); }
            switch (name) {
                case "signals" -> rows.putInt(key, -55);
                case "signalTimes" -> rows.putLong(key, at);
                case "signalMeasurements" -> rows.putString(key, "test:" + key);
                case "sampledSignals" -> rows.putBoolean(key, sampled);
                case "signalDetails" -> rows.putBundle(key, io.github.tinelese.nfccardcontrol.core.RawEnvironmentDetails.create(at, "test:" + key));
            }
        }
    }
    private void stateChanged(Intent event) throws Exception {
        ((BroadcastReceiver)get("passiveReceiver")).onReceive(context, event); idle(0);
    }
    @Before public void setup() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(300)); operations.clear(); grants.clear();
        context = RuntimeEnvironment.getApplication(); CellTestSubscriptions.activateSingle(context);
        WifiManager manager = context.getSystemService(WifiManager.class); manager.setWifiEnabled(true); wifi = Shadow.extract(manager);
        activeAdapter = context.getSystemService(BluetoothManager.class).getAdapter(); shadowOf(activeAdapter).setEnabled(true);
        activeScanner = Shadow.extract(activeAdapter.getBluetoothLeScanner());
        collector = WifiManagerFallback.collector(context); shadowOf(((Handler)get("handler")).getLooper()).pause();
    }
    @After public void cleanup() throws Exception {
        call("stopScan", new Class<?>[]{}); set("budgetPending", false); assertTrue(collector.retire());
        activeScanner = null; activeAdapter = null;
    }

    @Test public void rfReceiverRequestsBlePermitBeforeSynchronousContextReads() throws Exception {
        wifi.delay = 400; request(true);
        assertEquals(1, grants.size());
        assertEquals("The grant handler must be free before cache reads begin", 0, wifi.reads);
        assertFalse(operations.contains("cell-cache"));
        assertEquals(0, activeScanner.starts);
        grant(0, true);
        assertEquals(1, activeScanner.starts); assertEquals(1, wifi.requests); assertEquals(1, wifi.reads);
        assertTrue(operations.toString(), operations.indexOf("ble-start") < operations.indexOf("wifi-cache"));
        assertTrue(operations.toString(), operations.indexOf("ble-start") < operations.indexOf("cell-cache"));
    }

    @Test public void slowCacheReadKeepsBleMeasuredBeforeTheRfExchangeAtItsNativeTime() throws Exception {
        long requestedAt = SystemClock.elapsedRealtime();
        wifi.delay = 400; wifi.sampleDuringRead = true; request(true); grant(0, true);
        assertTrue("The scanner has to exist while the slow cache call is in progress", wifi.sampleAt >= requestedAt);
        assertTrue("A 250 ms exchange must retain the earlier radio observation", wifi.sampleAt < requestedAt + 250);
        assertEquals(wifi.sampleAt, packet().getBundle("signalTimes").getLong(BLE));
        assertEquals(wifi.sampleAt, packet().getBundle("signalDetails").getBundle(BLE).getLong("sampledElapsed"));
        assertTrue(packet().getBundle("signalMeasurements").getString(BLE).endsWith(":ble:" + wifi.sampleAt));
        assertEquals(requestedAt + 400, packet().getLong("at"));
    }

    @Test public void passiveRequestsAndWifiCompletionCannotBlockThePendingGrantHandler() throws Exception {
        request(true); request(false);
        ((BroadcastReceiver)get("passiveReceiver")).onReceive(context,
            new Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).putExtra(WifiManager.EXTRA_RESULTS_UPDATED, true));
        idle(0); assertEquals(0, wifi.reads); assertTrue((boolean)get("wifiPending"));
        grant(0, true);
        assertFalse((boolean)get("wifiPending"));
        assertEquals(1, wifi.reads); assertEquals("empty", packet().getString("wifiObservationState"));
        assertTrue(packet().containsKey("wifiScanCompletedAt")); assertEquals(1, grants.size());
    }

    @Test public void earlyWifiCompletionAndRepeatedRfRequestsDoNotRestartThePendingCollection() throws Exception {
        request(true);
        ((BroadcastReceiver)get("passiveReceiver")).onReceive(context,
            new Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).putExtra(WifiManager.EXTRA_RESULTS_UPDATED, true));
        idle(0);
        for (int i = 0; i < 20; i++) request(true);
        assertEquals("The pending collection must consume its completed Wi-Fi result once", 1, wifi.requests);
        assertEquals(1, grants.size()); assertEquals(0, wifi.reads);
        grant(0, true); assertEquals(1, wifi.requests); assertEquals(1, wifi.reads);
        assertEquals("empty", packet().getString("wifiObservationState"));
    }

    @Test public void disablingWifiWhileWaitingForBleRemovesOldWifiWithoutBlockingTheGrant() throws Exception {
        String wifiKey = "w:12:34:56:78:90:AB", cellKey = "t:lte:460:00:1:2";
        Bundle old = new Bundle();
        long sampledAt = SystemClock.elapsedRealtime() - 100;
        for (String key : List.of("signals", "signalTimes", "signalMeasurements", "sampledSignals", "signalDetails")) {
            Bundle rows = new Bundle();
            for (String signal : List.of(wifiKey, cellKey)) {
                switch (key) {
                    case "signals" -> rows.putInt(signal, -55);
                    case "signalTimes" -> rows.putLong(signal, sampledAt);
                    case "signalMeasurements" -> rows.putString(signal, "test:" + signal);
                    case "sampledSignals" -> rows.putBoolean(signal, true);
                    case "signalDetails" -> rows.putBundle(signal,
                        io.github.tinelese.nfccardcontrol.core.RawEnvironmentDetails.create(sampledAt, "test:" + signal));
                }
            }
            old.putBundle(key, rows);
        }
        Bundle aliases = new Bundle(); aliases.putString(wifiKey, "Old AP"); old.putBundle("wifiAliases", aliases);
        old.putBoolean("wifiEnabled", true); old.putLong("wifiScanCompletedAt", SystemClock.elapsedRealtime());
        set("packet", old); request(true);
        context.getSystemService(WifiManager.class).setWifiEnabled(false);
        ((BroadcastReceiver)get("passiveReceiver")).onReceive(context,
            new Intent(WifiManager.WIFI_STATE_CHANGED_ACTION).putExtra(WifiManager.EXTRA_WIFI_STATE, WifiManager.WIFI_STATE_DISABLED));
        idle(0);
        for (String key : List.of("signals", "signalTimes", "signalMeasurements", "sampledSignals", "signalDetails")) {
            assertFalse(key, packet().getBundle(key).containsKey(wifiKey));
            assertTrue(key, packet().getBundle(key).containsKey(cellKey));
        }
        assertEquals(-55, packet().getBundle("signals").getInt(cellKey));
        assertEquals(sampledAt, packet().getBundle("signalTimes").getLong(cellKey));
        assertEquals("test:" + cellKey, packet().getBundle("signalMeasurements").getString(cellKey));
        assertFalse(packet().getBoolean("wifiEnabled")); assertTrue(packet().getBundle("wifiAliases").isEmpty());
        assertFalse(packet().containsKey("wifiScanCompletedAt")); assertEquals("disabled", packet().getString("wifiObservationState"));
        assertEquals(0, wifi.reads); assertEquals(0, activeScanner.starts);
        grant(0, true); assertEquals(1, activeScanner.starts);
        assertFalse(packet().getBoolean("wifiEnabled"));
    }

    @Test public void grantedScannerStartDoesNotWaitForTheBondedDeviceBinder() throws Exception {
        Adapter adapter = Shadow.extract(activeAdapter); adapter.bondedDelay = 400;
        long now = SystemClock.elapsedRealtime(); set("scanner", activeAdapter.getBluetoothLeScanner());
        Bundle claim = new Bundle(); claim.putBoolean("allowed", true);
        call("startGrantedScan", new Class<?>[]{BluetoothAdapter.class, Bundle.class}, activeAdapter, claim);
        assertEquals("Pairing cache reads must not delay a granted scan", now, activeScanner.startedAt);
        assertEquals(0, adapter.bondedReads); assertEquals(1, activeScanner.starts);
        assertTrue(activeScanner.filters.stream().noneMatch(filter -> filter.getDeviceAddress() != null));
    }

    @Test public void contextReadSeedsAddressFiltersForTheNextWindowWithoutRequeryingAtStart() throws Exception {
        Adapter adapter = Shadow.extract(activeAdapter);
        adapter.bonded = Set.of(activeAdapter.getRemoteDevice("12:34:56:78:90:AB"));
        request(false); assertEquals(1, adapter.bondedReads);
        adapter.bondedDelay = 400; set("scanner", activeAdapter.getBluetoothLeScanner());
        long now = SystemClock.elapsedRealtime(); Bundle claim = new Bundle(); claim.putBoolean("allowed", true);
        call("startGrantedScan", new Class<?>[]{BluetoothAdapter.class, Bundle.class}, activeAdapter, claim);
        assertEquals(now, activeScanner.startedAt); assertEquals(1, adapter.bondedReads);
        assertTrue(activeScanner.filters.stream().anyMatch(filter -> "12:34:56:78:90:AB".equals(filter.getDeviceAddress())));
    }

    @Test public void locationToggleInvalidatesTheOldPositionWhilePermissionIsPending() throws Exception {
        Bundle old = new Bundle(); addObservation(old, BLE, true);
        long at = old.getBundle("signalTimes").getLong(BLE);
        Location location = new Location("test"); location.setElapsedRealtimeNanos(at * 1000000);
        old.putParcelable("location", location); old.putBoolean("locationEnabled", true); old.putLong("locationReceivedAt", at);
        set("packet", old); request(true);
        stateChanged(new Intent(LocationManager.MODE_CHANGED_ACTION).putExtra(LocationManager.EXTRA_LOCATION_ENABLED, false));
        assertFalse(packet().containsKey("location")); assertFalse(packet().containsKey("locationReceivedAt"));
        assertFalse(packet().getBoolean("locationEnabled"));
        assertEquals(at, packet().getBundle("signalTimes").getLong(BLE));
        assertEquals(0, wifi.reads); assertTrue((boolean)get("budgetPending"));
        grant(0, true); assertEquals(1, activeScanner.starts);
    }

    @Test public void aclDisconnectInvalidatesOnlyThatConnectionWhilePermissionIsPending() throws Exception {
        String disconnected = "c:12:34:56:78:90:AB", other = "c:12:34:56:78:90:AC";
        Bundle old = new Bundle(); addObservation(old, BLE, true); addObservation(old, disconnected, false); addObservation(old, other, false);
        long at = old.getBundle("signalTimes").getLong(BLE);
        set("packet", old); request(true);
        stateChanged(new Intent(BluetoothDevice.ACTION_ACL_DISCONNECTED).putExtra(BluetoothDevice.EXTRA_DEVICE,
            activeAdapter.getRemoteDevice("12:34:56:78:90:AB")));
        for (String key : List.of("signals", "signalTimes", "signalMeasurements", "sampledSignals", "signalDetails")) {
            assertFalse(packet().getBundle(key).containsKey(disconnected));
            assertTrue(packet().getBundle(key).containsKey(other)); assertTrue(packet().getBundle(key).containsKey(BLE));
        }
        assertEquals(at, packet().getBundle("signalTimes").getLong(BLE));
        assertEquals(0, wifi.reads); assertTrue((boolean)get("budgetPending"));
        grant(0, true); assertEquals(1, activeScanner.starts);
    }

    @Test public void wifiConnectionChangeKeepsRealScanMeasurementsWhilePermissionIsPending() throws Exception {
        String connected = "w:12:34:56:78:90:AB", scanned = "w:12:34:56:78:90:AC";
        Bundle old = new Bundle(); addObservation(old, connected, false); addObservation(old, scanned, true);
        Bundle aliases = new Bundle(); aliases.putString(connected, "Old connection"); aliases.putString(scanned, "Measured AP");
        old.putBundle("wifiAliases", aliases); old.putLong("wifiConnectionObservedAt", SystemClock.elapsedRealtime());
        long at = old.getBundle("signalTimes").getLong(scanned);
        set("packet", old); set("connectedWifi", connected); request(true);
        stateChanged(new Intent(WifiManager.NETWORK_STATE_CHANGED_ACTION));
        for (String key : List.of("signals", "signalTimes", "signalMeasurements", "sampledSignals", "signalDetails")) {
            assertFalse(packet().getBundle(key).containsKey(connected)); assertTrue(packet().getBundle(key).containsKey(scanned));
        }
        assertFalse(packet().getBundle("wifiAliases").containsKey(connected));
        assertEquals("Measured AP", packet().getBundle("wifiAliases").getString(scanned));
        assertFalse(packet().containsKey("wifiConnectionObservedAt"));
        assertEquals(at, packet().getBundle("signalTimes").getLong(scanned)); assertEquals(connected, get("connectedWifi"));
        assertEquals(0, wifi.reads); assertTrue((boolean)get("budgetPending"));
        grant(0, true); assertEquals(1, activeScanner.starts);
    }

    @Test public void passiveSnapshotPreservesObservedScanCapabilityAndNeverRestartsBle() throws Exception {
        request(true); grant(0, true); idle(ScanPolicy.WINDOW_MS);
        assertFalse((boolean)get("scanning"));
        set("lastRequest", -1L); request(false);
        assertTrue("Capability belongs to the collector, not the replaced packet", packet().containsKey("bleLegacyOnly"));
        assertFalse(packet().getBoolean("bleLegacyOnly"));
        assertEquals(1, activeScanner.starts); assertEquals(1, grants.size());
        assertEquals("仅被动缓存", packet().getString("scanStatus"));
    }

    @Test public void repeatedRequestsAndTheContextContinuationCannotExtendTheExistingWindow() throws Exception {
        request(true); for (int i = 0; i < 20; i++) request(true);
        assertEquals(1, grants.size()); grant(0, true);
        long started = (long)get("scanWindowStarted"); Runnable timeout = (Runnable)get("scanTimeout");
        idle(1000); for (int i = 0; i < 20; i++) request(true);
        assertEquals(started, get("scanWindowStarted")); assertSame(timeout, get("scanTimeout"));
        idle(1499); assertTrue((boolean)get("scanning"));
        idle(1); assertFalse((boolean)get("scanning"));
        assertEquals(ScanPolicy.WINDOW_MS, get("scanDurationMs"));
        assertEquals(1, grants.size()); assertEquals(1, activeScanner.starts);
    }

    @Test public void deniedAndTimedOutBleStillCompleteOtherRadiosWithoutSpendingAnotherPermit() throws Exception {
        request(true); grant(0, false);
        assertEquals(1, wifi.requests); assertEquals(1, wifi.reads); assertEquals(0, activeScanner.starts);
        clear(); wifi.requests = wifi.reads = 0; request(true); idle(1500);
        assertEquals(1, wifi.requests); assertEquals(1, wifi.reads);
        assertEquals(0, activeScanner.starts); assertEquals(2, grants.size());
        grant(1, true); assertEquals(0, activeScanner.starts);
    }

    @Test public void clearCancelsTheContinuationAndAnOldGrantCannotResumeTheNextRequest() throws Exception {
        request(true); clear(); request(true);
        assertEquals(2, grants.size()); grant(0, true);
        assertEquals("An obsolete grant cannot start cache work for a newer pending grant", 0, wifi.reads);
        assertEquals(0, activeScanner.starts); assertTrue((boolean)get("budgetPending"));
        grant(1, true); assertEquals(1, activeScanner.starts); assertEquals(1, wifi.reads);
    }

    @Test public void passiveRequestsNeverAskForPermissionOrStartActiveRadioWork() throws Exception {
        request(false); request(false);
        assertEquals(0, grants.size()); assertEquals(0, activeScanner.starts); assertEquals(0, wifi.requests);
        assertFalse(packet().containsKey("bleLegacyOnly"));
    }

    @Test public void unavailableBleImmediatelyCollectsTheOtherRadiosWithoutWaitingForATimeout() throws Exception {
        shadowOf(activeAdapter).setEnabled(false); long requestedAt = SystemClock.elapsedRealtime(); request(true);
        assertEquals(0, grants.size()); assertEquals(0, activeScanner.starts);
        assertEquals(1, wifi.requests); assertEquals(1, wifi.reads);
        assertEquals(requestedAt, wifi.readAt); assertTrue(operations.contains("cell-cache"));
        assertFalse((boolean)get("budgetPending")); assertEquals("蓝牙未开启或不可用", packet().getString("scanStatus"));
    }
}
