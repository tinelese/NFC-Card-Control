package io.github.tinelese.nfccardcontrol.hook;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.telephony.CellInfo;
import android.telephony.TelephonyManager;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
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
import org.robolectric.annotation.ClassName;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.CellIdentityLteBuilder;
import org.robolectric.shadows.CellInfoLteBuilder;
import org.robolectric.shadows.CellSignalStrengthLteBuilder;
import org.robolectric.shadows.ShadowBluetoothAdapter;
import org.robolectric.shadows.ShadowBluetoothLeScanner;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.shadows.ShadowTelephonyManager;
import org.robolectric.shadows.ShadowWifiManager;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Acquisition regressions through the collector entry points, with native measurement clocks. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = {CellTestSubscriptions.class, RadioAcquisition0910Test.Phone.class,
    RadioAcquisition0910Test.Wifi.class, RadioAcquisition0910Test.Adapter.class,
    RadioAcquisition0910Test.Scanner.class, io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class})
public class RadioAcquisition0910Test {
    private static final String WIFI = "w:12:34:56:78:90:AB", CELL = "t:lte:460:00:1:2";
    private record CellRequest(Executor executor, TelephonyManager.CellInfoCallback callback) {
        void deliver(List<CellInfo> cells) { executor.execute(() -> callback.onCellInfo(cells)); }
    }
    @Implements(TelephonyManager.class)
    public static class Phone extends ShadowTelephonyManager {
        final List<CellRequest> requests = new ArrayList<>();
        @Override @Implementation(minSdk = 29)
        protected void requestCellInfoUpdate(Executor executor,
                @ClassName("android.telephony.TelephonyManager$CellInfoCallback") Object callback) {
            requests.add(new CellRequest(executor, (TelephonyManager.CellInfoCallback) callback));
        }
    }
    @Implements(WifiManager.class)
    public static class Wifi extends ShadowWifiManager {
        boolean connectionFailure, measuredAfterRequest;
        long readDelay, requestedAt = -1, readAt = -1;
        int starts;
        @Override @Implementation protected WifiInfo getConnectionInfo() {
            if (connectionFailure) throw new SecurityException("connection cache unavailable");
            return super.getConnectionInfo();
        }
        @Override @Implementation protected boolean startScan() {
            starts++; requestedAt = SystemClock.elapsedRealtime(); return true;
        }
        @Override @Implementation protected List<android.net.wifi.ScanResult> getScanResults() {
            readAt = SystemClock.elapsedRealtime();
            ShadowSystemClock.advanceBy(Duration.ofMillis(readDelay));
            if (measuredAfterRequest)
                return requestedAt < 0 ? List.of() : List.of(ap(requestedAt + 100));
            return super.getScanResults();
        }
    }
    @Implements(BluetoothAdapter.class)
    public static class Adapter extends ShadowBluetoothAdapter {
        boolean extended, capabilityFailure;
        @Override @Implementation public boolean isLeExtendedAdvertisingSupported() {
            if (capabilityFailure) throw new IllegalStateException("capability unavailable");
            return extended;
        }
    }
    @Implements(BluetoothLeScanner.class)
    public static class Scanner extends ShadowBluetoothLeScanner {
        ScanSettings settings;
        ScanCallback callback;
        @Override @Implementation protected void startScan(List<ScanFilter> filters, ScanSettings settings, ScanCallback callback) {
            this.settings = settings; this.callback = callback;
            super.startScan(filters, settings, callback);
        }
    }
    private Context context;
    private SystemEnvironment collector;
    private TelephonyManager phone;
    private Phone phoneShadow;
    private WifiManager wifi;
    private Wifi wifiShadow;
    private BluetoothAdapter adapter;
    private Object get(String name) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name); field.setAccessible(true); return field.get(collector);
    }
    private void set(String name, Object value) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name); field.setAccessible(true); field.set(collector, value);
    }
    private Object call(String name, Class<?>[] types, Object... args) throws Exception {
        Method method = SystemEnvironment.class.getDeclaredMethod(name, types); method.setAccessible(true);
        return method.invoke(collector, args);
    }
    private void invoke(String name) throws Exception { call(name, new Class<?>[]{}); }
    private void idle() throws Exception { shadowOf(((Handler)get("handler")).getLooper()).idle(); }
    private Bundle packet() throws Exception { return (Bundle)get("packet"); }
    private void collect(boolean active) throws Exception { call("collect", new Class<?>[]{boolean.class}, active); }
    private void cells(long at) throws Exception {
        CellTestSubscriptions.listener(phone).onCellInfoChanged(List.of(cell(at))); idle();
    }
    private static CellInfo cell(long at) {
        return CellInfoLteBuilder.newBuilder().setTimeStampNanos(at * 1000000).setRegistered(true)
            .setCellIdentity(CellIdentityLteBuilder.newBuilder().setMcc("460").setMnc("00").setTac(1).setCi(2).build())
            .setCellSignalStrength(CellSignalStrengthLteBuilder.newBuilder().setRsrp(-90).build()).build();
    }
    private static android.net.wifi.ScanResult ap(long at) {
        android.net.wifi.ScanResult result = new android.net.wifi.ScanResult();
        result.BSSID = "12:34:56:78:90:AB"; result.SSID = "Measured AP";
        result.timestamp = at * 1000; result.level = -55; return result;
    }
    @Before public void setup() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(300)); context = RuntimeEnvironment.getApplication();
        phone = CellTestSubscriptions.activateSingle(context); phoneShadow = Shadow.extract(phone);
        collector = WifiManagerFallback.collector(context); set("reply", new ResultReceiver(null));
        shadowOf(((Handler)get("handler")).getLooper()).pause();
        invoke("monitorCells"); idle();
        wifi = context.getSystemService(WifiManager.class); wifi.setWifiEnabled(true);
        wifiShadow = Shadow.extract(wifi); shadowOf(wifi).setScanResults(List.of());
        adapter = context.getSystemService(BluetoothManager.class).getAdapter(); shadowOf(adapter).setEnabled(false);
    }
    @After public void cleanup() throws Exception {
        invoke("stopScan"); set("budgetPending", false); assertTrue(collector.retire());
    }
    @Test public void validNinetySecondCellIsRefreshedBeforeItExpiresWithoutRestampingIt() throws Exception {
        long at = SystemClock.elapsedRealtime() - 90000; cells(at);
        String identity = packet().getBundle("signalMeasurements").getString(CELL);
        invoke("requestCellsIfMissing"); assertEquals(1, phoneShadow.requests.size());
        assertEquals(at, packet().getBundle("signalTimes").getLong(CELL));
        assertEquals(identity, packet().getBundle("signalMeasurements").getString(CELL));
        long fresh = SystemClock.elapsedRealtime(); phoneShadow.requests.get(0).deliver(List.of(cell(fresh))); idle();
        assertEquals(fresh, packet().getBundle("signalTimes").getLong(CELL));
        assertFalse((boolean)get("cellUpdatePending"));
    }
    @Test public void nativeAgeAdvancesEvenWhenTheLastPacketStillSaysYoung() throws Exception {
        long at = SystemClock.elapsedRealtime() - 89900; cells(at);
        ShadowSystemClock.advanceBy(Duration.ofMillis(100)); invoke("requestCellsIfMissing");
        assertEquals(1, phoneShadow.requests.size());
    }
    @Test public void recentCellAndPassiveReadsDoNotRequestUpdates() throws Exception {
        cells(SystemClock.elapsedRealtime() - 89000); invoke("requestCellsIfMissing");
        assertEquals(0, phoneShadow.requests.size());
        ShadowSystemClock.advanceBy(Duration.ofSeconds(10)); collect(false); idle();
        assertEquals(0, phoneShadow.requests.size()); assertEquals(0, wifiShadow.starts);
    }
    @Test public void pendingBleDoesNotSuppressMissingCellRefreshOnActiveRequest() throws Exception {
        set("scanning", true); collect(true);
        assertEquals(1, phoneShadow.requests.size()); assertEquals(1, wifiShadow.starts);
        collect(true); assertEquals(1, phoneShadow.requests.size()); assertEquals(1, wifiShadow.starts);
    }
    @Test public void unchangedOldReplyDoesNotCreateRepeatedRequestsDuringRetaps() throws Exception {
        long at = SystemClock.elapsedRealtime() - 90000; cells(at); invoke("requestCellsIfMissing");
        assertEquals(1, phoneShadow.requests.size());
        phoneShadow.requests.get(0).deliver(List.of(cell(at))); idle(); invoke("requestCellsIfMissing");
        assertEquals(1, phoneShadow.requests.size());
        ShadowSystemClock.advanceBy(Duration.ofSeconds(30)); invoke("requestCellsIfMissing");
        assertEquals(2, phoneShadow.requests.size());
        assertEquals(at, packet().getBundle("signalTimes").getLong(CELL));
    }
    @Test public void authoritativeEmptyReplyDoesNotThrottleTheNextRealRequestForMissingCells() throws Exception {
        cells(SystemClock.elapsedRealtime() - 90000); invoke("requestCellsIfMissing");
        assertEquals(1, phoneShadow.requests.size());
        phoneShadow.requests.get(0).deliver(List.of()); idle();
        invoke("requestCellsIfMissing");
        assertEquals(2, phoneShadow.requests.size());
    }
    @Test public void connectionReadFailureDoesNotHideValidWifiScanMeasurement() throws Exception {
        long at = SystemClock.elapsedRealtime() - 100;
        shadowOf(wifi).setScanResults(List.of(ap(at))); wifiShadow.connectionFailure = true; collect(false);
        assertEquals(-55, packet().getBundle("signals").getInt(WIFI));
        assertEquals(at, packet().getBundle("signalTimes").getLong(WIFI));
        assertEquals("Measured AP", packet().getBundle("signalDetails").getBundle(WIFI).getString("ssid"));
        assertTrue(packet().getString("wifiScanStatus").contains("SecurityException"));
    }
    @Test public void activeWifiRequestPrecedesSlowCacheReadAndAcceptsMeasurementMadeDuringIt() throws Exception {
        wifiShadow.measuredAfterRequest = true; wifiShadow.readDelay = 400; collect(true);
        assertEquals(1, wifiShadow.starts); assertTrue(wifiShadow.requestedAt <= wifiShadow.readAt);
        assertEquals(wifiShadow.requestedAt + 100, packet().getBundle("signalTimes").getLong(WIFI));
        assertEquals(-55, packet().getBundle("signals").getInt(WIFI));
    }
    @Test public void wifiBroadcastStillPublishesCompletedResultsWithTheirOwnTime() throws Exception {
        collect(true); assertTrue((boolean)get("wifiPending"));
        ShadowSystemClock.advanceBy(Duration.ofMillis(250)); long at = SystemClock.elapsedRealtime();
        shadowOf(wifi).setScanResults(List.of(ap(at)));
        ((BroadcastReceiver)get("passiveReceiver")).onReceive(context,
            new Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).putExtra(WifiManager.EXTRA_RESULTS_UPDATED, true));
        idle(); assertFalse((boolean)get("wifiPending"));
        assertEquals(at, packet().getBundle("signalTimes").getLong(WIFI));
        assertEquals(1, wifiShadow.starts);
    }
    private Scanner startBle(boolean extended) throws Exception {
        shadowOf(adapter).setEnabled(true); ((Adapter)Shadow.extract(adapter)).extended = extended;
        BluetoothLeScanner scanner = adapter.getBluetoothLeScanner(); set("scanner", scanner);
        Bundle grant = new Bundle(); grant.putBoolean("allowed", true);
        call("startGrantedScan", new Class<?>[]{BluetoothAdapter.class, Bundle.class}, adapter, grant);
        Scanner result = Shadow.extract(scanner); assertNotNull(result.settings); return result;
    }
    @Test @Config(sdk = {33, 36}) public void supportedExtendedBroadcastsAreIncludedWithoutBatchDelayOrLongerScan() throws Exception {
        Scanner scanner = startBle(true); assertFalse(scanner.settings.getLegacy());
        assertEquals(ScanSettings.PHY_LE_ALL_SUPPORTED, scanner.settings.getPhy());
        assertEquals(0, scanner.settings.getReportDelayMillis());
        assertEquals(ScanSettings.SCAN_MODE_LOW_LATENCY, scanner.settings.getScanMode());
        long at = SystemClock.elapsedRealtime();
        scanner.callback.onBatchScanResults(List.of(new ScanResult(adapter.getRemoteDevice("12:34:56:78:90:AB"), null, -55, at * 1000000)));
        shadowOf(((Handler)get("handler")).getLooper()).idleFor(Duration.ofMillis(75));
        assertEquals(at, packet().getBundle("signalTimes").getLong("b:12:34:56:78:90:AB"));
        shadowOf(((Handler)get("handler")).getLooper()).idleFor(Duration.ofMillis(2425));
        assertFalse((boolean)get("scanning")); assertEquals(2500L, get("scanDurationMs"));
    }
    @Test public void olderChipsetRetainsWorkingLegacyScan() throws Exception {
        assertTrue(startBle(false).settings.getLegacy()); assertTrue((boolean)get("scanning"));
    }
    @Test public void unavailableCapabilityDoesNotDropLegacyAcquisition() throws Exception {
        ((Adapter)Shadow.extract(adapter)).capabilityFailure = true;
        assertTrue(startBle(true).settings.getLegacy()); assertTrue((boolean)get("scanning"));
    }
}
