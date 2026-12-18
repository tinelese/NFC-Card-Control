package io.github.tinelese.nfccardcontrol.hook;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.location.Location;
import android.location.LocationManager;
import android.net.wifi.SupplicantState;
import android.net.wifi.WifiInfo;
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
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowBluetoothAdapter;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.shadows.ShadowWifiInfo;
import org.robolectric.shadows.ShadowWifiManager;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Unknown services preserve only measured data; explicit off and native expiry still remove it. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = {RadioAcquisition0915Test.Adapter.class, RadioAcquisition0915Test.Wifi.class,
    io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class})
public class RadioAcquisition0915Test {
    private static final String WIFI = "w:12:34:56:78:90:AB", BLE = "b:12:34:56:78:90:AC";
    private static class Services extends ContextWrapper {
        int wifiMode, bluetoothMode;
        Services(Context base) { super(base); }
        @Override public Object getSystemService(String name) {
            int mode = Context.WIFI_SERVICE.equals(name) ? wifiMode
                : Context.BLUETOOTH_SERVICE.equals(name) ? bluetoothMode : 0;
            if (mode == 1) return null;
            if (mode == 2) throw new IllegalStateException("service unavailable");
            return super.getSystemService(name);
        }
    }
    @Implements(BluetoothAdapter.class)
    public static class Adapter extends ShadowBluetoothAdapter {
        boolean stateFailure;
        // BluetoothAdapter.ERROR is Integer.MIN_VALUE, so an integer sentinel
        // would silently turn the unknown-state fixture back into STATE_ON.
        Integer reportedState;
        @Override @Implementation public int getState() {
            if (stateFailure) throw new IllegalStateException("adapter state unavailable");
            return reportedState == null ? super.getState() : reportedState;
        }
    }
    @Implements(WifiManager.class)
    public static class Wifi extends ShadowWifiManager {
        boolean stateFailure;
        Integer reportedState;
        @Override @Implementation public int getWifiState() {
            if (stateFailure) throw new IllegalStateException("wifi state unavailable");
            return reportedState == null ? super.getWifiState() : reportedState;
        }
    }
    private Services context;
    private SystemEnvironment collector;
    private WifiManager wifi;
    private BluetoothAdapter bluetooth;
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
    private Bundle packet() throws Exception { return (Bundle) get("packet"); }
    private void collect() throws Exception {
        set("lastRequest", -1L); call("collect", new Class<?>[]{boolean.class}, false);
    }
    private void idle() throws Exception { shadowOf(((Handler) get("handler")).getLooper()).idle(); }
    private void observeWifi(long at) throws Exception {
        android.net.wifi.ScanResult result = new android.net.wifi.ScanResult();
        result.BSSID = "12:34:56:78:90:AB"; result.SSID = "Measured AP"; result.level = -55;
        result.timestamp = at * 1000; result.frequency = 5200;
        shadowOf(wifi).setScanResults(List.of(result)); collect();
    }
    private void observeBle(long at) throws Exception {
        set("scanStarted", at - 1); set("scanning", true);
        ScanCallback callback = (ScanCallback) call("scanCallback", new Class<?>[]{long.class}, 0L);
        callback.onScanResult(1, new ScanResult(bluetooth.getRemoteDevice("12:34:56:78:90:AC"), null, -60, at * 1000000));
        call("mergeBle", new Class<?>[]{}); call("stopScan", new Class<?>[]{}); collect();
    }
    private void expect(String key, long at, String identity) throws Exception {
        Bundle current = packet(); assertTrue(current.getBundle("signals").containsKey(key));
        assertEquals(at, current.getBundle("signalTimes").getLong(key));
        assertEquals(identity, current.getBundle("signalMeasurements").getString(key));
        assertTrue(current.getBundle("sampledSignals").getBoolean(key));
        Bundle details = current.getBundle("signalDetails").getBundle(key); assertNotNull(details);
        assertEquals(at, details.getLong("sampledElapsed")); assertEquals(identity, details.getString("measurementId"));
    }
    private void absent(String key) throws Exception {
        for (String field : List.of("signals", "signalTimes", "signalMeasurements", "sampledSignals", "signalDetails"))
            assertFalse(field, packet().getBundle(field).containsKey(key));
    }
    private String identity(String key) throws Exception { return packet().getBundle("signalMeasurements").getString(key); }
    @Before public void setup() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(300));
        context = new Services(RuntimeEnvironment.getApplication());
        wifi = context.getSystemService(WifiManager.class); wifi.setWifiEnabled(true); shadowOf(wifi).setScanResults(List.of());
        bluetooth = context.getSystemService(BluetoothManager.class).getAdapter(); shadowOf(bluetooth).setEnabled(true);
        collector = new SystemEnvironment(context); set("reply", new ResultReceiver(null));
        shadowOf(((Handler) get("handler")).getLooper()).pause();
    }
    @After public void cleanup() { assertTrue(collector.retire()); }

    @Implements(LocationManager.class)
    public static class NetworkLocation extends org.robolectric.shadows.ShadowLocationManager {
        Location fix, gps;
        @Implementation public boolean isLocationEnabled() { return true; }
        @Implementation public Location getLastKnownLocation(String provider) {
            if (LocationManager.GPS_PROVIDER.equals(provider) && gps != null) return gps;
            if (LocationManager.NETWORK_PROVIDER.equals(provider)) return fix;
            throw new IllegalArgumentException("provider unavailable");
        }
    }
    @Test @Config(shadows = NetworkLocation.class)
    public void newerUnusableGpsCannotDisplaceValidNetworkLocation() throws Exception {
        NetworkLocation service = Shadow.extract(context.getSystemService(LocationManager.class));
        Location real = new Location(LocationManager.NETWORK_PROVIDER);
        real.setAccuracy(5f); real.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos() - 1000000L);
        service.fix = real;
        for (String reason : List.of("mock", "range", "accuracy", "clock")) {
            Location bad = new Location(LocationManager.GPS_PROVIDER);
            bad.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos()); bad.setAccuracy(5f);
            switch (reason) {
                case "mock" -> bad.setMock(true);
                case "range" -> bad.setLatitude(91);
                case "accuracy" -> bad.setAccuracy(-1);
                case "clock" -> bad.setElapsedRealtimeNanos(0);
            }
            service.gps = bad; collect();
            assertFalse(reason, SystemEnvironment.usableNearbyFix(bad, SystemClock.elapsedRealtime()));
            assertEquals(reason, real.getProvider(), packet().getParcelable("location", Location.class).getProvider());
        }
    }
    @Test @Config(shadows = NetworkLocation.class)
    public void missingProvidersOnEitherSideOfNetworkKeepOnlyItsFreshFix() throws Exception {
        NetworkLocation service = Shadow.extract(context.getSystemService(LocationManager.class));
        Location fix = new Location(LocationManager.NETWORK_PROVIDER);
        fix.setAccuracy(12f); fix.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
        service.fix = fix; collect();
        Location stored = packet().getParcelable("location", Location.class);
        assertNotNull(stored); assertEquals(fix.getElapsedRealtimeNanos(), stored.getElapsedRealtimeNanos());
        assertFalse(packet().containsKey("locationError"));
        ShadowSystemClock.advanceBy(Duration.ofSeconds(90)); collect();
        assertFalse(packet().containsKey("location")); assertTrue(packet().containsKey("locationError"));
    }

    @Test public void nullWifiServiceReplaysOnlyScanWithOriginalIdentityAndExpiry() throws Exception {
        long at = SystemClock.elapsedRealtime() - 1000; observeWifi(at); String identity = identity(WIFI);
        long generation = packet().getLong("wifiScanGeneration"); context.wifiMode = 1; collect();
        expect(WIFI, at, identity); assertEquals(generation, packet().getLong("wifiScanGeneration"));
        assertFalse(packet().containsKey("wifiEnabled")); assertFalse(packet().containsKey("wifiConnectionObservedAt"));
        assertEquals(-1, packet().getInt("wifiScanReceived")); assertEquals(1, packet().getInt("wifiScanUsable"));
        assertEquals("unavailable", packet().getString("wifiObservationState"));
        ShadowSystemClock.advanceBy(Duration.ofMillis(29000)); collect(); absent(WIFI);
    }
    @Test public void throwingWifiServicePreservesMeasuredRowsWithoutRenewingThem() throws Exception {
        long at = SystemClock.elapsedRealtime() - 1000; observeWifi(at); String identity = identity(WIFI);
        context.wifiMode = 2; collect(); expect(WIFI, at, identity);
        assertEquals("IllegalStateException", packet().getString("wifiError"));
        assertEquals("failed", packet().getString("wifiObservationState"));
    }
    @Test public void wifiStateExceptionPreservesMeasuredRows() throws Exception {
        long at = SystemClock.elapsedRealtime() - 1000; observeWifi(at); String identity = identity(WIFI);
        ((Wifi) Shadow.extract(wifi)).stateFailure = true; collect(); expect(WIFI, at, identity);
        assertFalse(packet().containsKey("wifiEnabled")); assertEquals("IllegalStateException", packet().getString("wifiError"));
    }
    @Test public void unknownWifiCannotRecreateAnUnmeasuredConnectionHeartbeat() throws Exception {
        WifiInfo info = ShadowWifiInfo.newInstance(); shadowOf(info).setBSSID("12:34:56:78:90:AB");
        shadowOf(info).setSSID("Connected AP"); shadowOf(info).setRssi(-55);
        shadowOf(info).setSupplicantState(SupplicantState.COMPLETED); shadowOf(wifi).setConnectionInfo(info);
        collect(); assertTrue(packet().getBundle("signals").containsKey(WIFI));
        assertFalse(packet().getBundle("sampledSignals").getBoolean(WIFI));
        context.wifiMode = 1; collect(); absent(WIFI); assertFalse(packet().containsKey("wifiConnectionObservedAt"));
    }
    @Test public void confirmedWifiOffClearsCacheAndLaterUnknownCannotRestoreIt() throws Exception {
        observeWifi(SystemClock.elapsedRealtime() - 1000); wifi.setWifiEnabled(false); collect(); absent(WIFI);
        assertFalse(packet().getBoolean("wifiEnabled", true)); context.wifiMode = 1; collect(); absent(WIFI);
    }
    @Test public void successfulEmptyWifiScanStillClearsCachedMembership() throws Exception {
        observeWifi(SystemClock.elapsedRealtime() - 1000); shadowOf(wifi).setScanResults(List.of());
        ((BroadcastReceiver) get("passiveReceiver")).onReceive(context,
            new Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).putExtra(WifiManager.EXTRA_RESULTS_UPDATED, true));
        idle(); absent(WIFI); assertEquals("empty", packet().getString("wifiObservationState"));
        context.wifiMode = 1; collect(); absent(WIFI);
    }
    @Test public void nullBluetoothServicePreservesMeasuredDetailsUntilNativeExpiry() throws Exception {
        long at = SystemClock.elapsedRealtime() - 1000; observeBle(at); String identity = identity(BLE);
        context.bluetoothMode = 1; collect(); expect(BLE, at, identity);
        assertFalse(packet().containsKey("bluetoothEnabled")); assertEquals("服务不可用", packet().getString("btError"));
        ShadowSystemClock.advanceBy(Duration.ofMillis(29000)); collect(); absent(BLE);
    }
    @Test public void throwingBluetoothServicePreservesMeasuredRows() throws Exception {
        long at = SystemClock.elapsedRealtime() - 1000; observeBle(at); String identity = identity(BLE);
        context.bluetoothMode = 2; collect(); expect(BLE, at, identity);
        assertEquals("IllegalStateException", packet().getString("btError")); assertFalse(packet().containsKey("bluetoothEnabled"));
    }
    @Test public void bluetoothStateExceptionPreservesMeasuredRows() throws Exception {
        long at = SystemClock.elapsedRealtime() - 1000; observeBle(at); String identity = identity(BLE);
        ((Adapter) Shadow.extract(bluetooth)).stateFailure = true; collect(); expect(BLE, at, identity);
        assertEquals("IllegalStateException", packet().getString("btError")); assertFalse(packet().containsKey("bluetoothEnabled"));
    }
    @Test public void confirmedBluetoothOffClearsCacheAndLaterUnknownCannotRestoreIt() throws Exception {
        observeBle(SystemClock.elapsedRealtime() - 1000); shadowOf(bluetooth).setEnabled(false); collect(); absent(BLE);
        assertFalse(packet().getBoolean("bluetoothEnabled", true)); context.bluetoothMode = 1; collect(); absent(BLE);
    }
    @Test public void clearRemovesCachedRadiosBeforeAnyUnknownServiceRead() throws Exception {
        long at = SystemClock.elapsedRealtime() - 1000; observeBle(at); observeWifi(at);
        ((BroadcastReceiver) get("receiver")).onReceive(context, new Intent(io.github.tinelese.nfccardcontrol.EnvironmentProvider.REQUEST).putExtra("clear", true));
        idle(); context.wifiMode = context.bluetoothMode = 1; set("reply", new ResultReceiver(null)); collect();
        absent(WIFI); absent(BLE);
    }
    @Test public void unknownRadioBroadcastsCannotEraseMeasuredCacheDuringServiceFailure() throws Exception {
        long at = SystemClock.elapsedRealtime() - 1000; observeBle(at); observeWifi(at);
        String wifiIdentity = identity(WIFI), bleIdentity = identity(BLE);
        context.wifiMode = context.bluetoothMode = 1;
        BroadcastReceiver receiver = (BroadcastReceiver) get("passiveReceiver");
        receiver.onReceive(context, new Intent(WifiManager.WIFI_STATE_CHANGED_ACTION)
            .putExtra(WifiManager.EXTRA_WIFI_STATE, WifiManager.WIFI_STATE_UNKNOWN));
        receiver.onReceive(context, new Intent(BluetoothAdapter.ACTION_STATE_CHANGED)
            .putExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR));
        idle(); expect(WIFI, at, wifiIdentity); expect(BLE, at, bleIdentity);
    }
    @Test public void explicitOffBroadcastClearsCacheEvenWhenServiceStateIsUnavailable() throws Exception {
        long at = SystemClock.elapsedRealtime() - 1000; observeBle(at); observeWifi(at);
        context.wifiMode = context.bluetoothMode = 1;
        BroadcastReceiver receiver = (BroadcastReceiver) get("passiveReceiver");
        receiver.onReceive(context, new Intent(WifiManager.WIFI_STATE_CHANGED_ACTION)
            .putExtra(WifiManager.EXTRA_WIFI_STATE, WifiManager.WIFI_STATE_DISABLED));
        receiver.onReceive(context, new Intent(BluetoothAdapter.ACTION_STATE_CHANGED)
            .putExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.STATE_OFF));
        idle(); absent(WIFI); absent(BLE);
    }
    @Test public void unknownPlatformStatesPreserveMeasurementsWithoutClaimingRadiosAreOff() throws Exception {
        long at = SystemClock.elapsedRealtime() - 1000; observeBle(at); observeWifi(at);
        String wifiIdentity = identity(WIFI), bleIdentity = identity(BLE);
        ((Wifi) Shadow.extract(wifi)).reportedState = WifiManager.WIFI_STATE_UNKNOWN;
        ((Adapter) Shadow.extract(bluetooth)).reportedState = BluetoothAdapter.ERROR;
        assertEquals("The platform fixture must expose UNKNOWN", WifiManager.WIFI_STATE_UNKNOWN, wifi.getWifiState());
        assertEquals("The platform fixture must expose ERROR", BluetoothAdapter.ERROR, bluetooth.getState());
        collect(); expect(WIFI, at, wifiIdentity); expect(BLE, at, bleIdentity);
        assertFalse("Unknown Wi-Fi must not become an enabled/off claim", packet().containsKey("wifiEnabled"));
        assertFalse("Unknown Bluetooth must not become an enabled/off claim", packet().containsKey("bluetoothEnabled"));
        ((Wifi) Shadow.extract(wifi)).reportedState = WifiManager.WIFI_STATE_ENABLING;
        ((Adapter) Shadow.extract(bluetooth)).reportedState = BluetoothAdapter.STATE_TURNING_ON;
        assertEquals(WifiManager.WIFI_STATE_ENABLING, wifi.getWifiState());
        assertEquals(BluetoothAdapter.STATE_TURNING_ON, bluetooth.getState());
        collect(); expect(WIFI, at, wifiIdentity); expect(BLE, at, bleIdentity);
        assertFalse("Enabling Wi-Fi must not become an enabled/off claim", packet().containsKey("wifiEnabled"));
        assertFalse("Enabling Bluetooth must not become an enabled/off claim", packet().containsKey("bluetoothEnabled"));
    }
}
