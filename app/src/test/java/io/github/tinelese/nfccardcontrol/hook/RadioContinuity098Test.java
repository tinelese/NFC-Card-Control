package io.github.tinelese.nfccardcontrol.hook;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Parcel;
import android.os.ResultReceiver;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.core.RadioCache;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

/** Real observations survive incomplete acquisition, without changing their clock or identity. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class)
public class RadioContinuity098Test {
    private SystemEnvironment collector;
    private Context context;
    private WifiManager wifi;
    private BluetoothAdapter bluetooth;
    private static final String BLE = "b:12:34:56:78:90:AB", WIFI = "w:12:34:56:78:90:AB";
    private Object get(String name) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name); field.setAccessible(true); return field.get(collector);
    }
    private void set(String name, Object value) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name); field.setAccessible(true); field.set(collector, value);
    }
    private Object call(String name, Class<?>[] types, Object... args) throws Exception {
        Method method = SystemEnvironment.class.getDeclaredMethod(name, types); method.setAccessible(true); return method.invoke(collector, args);
    }
    private Bundle packet() throws Exception { return (Bundle) get("packet"); }
    private void idle() throws Exception { shadowOf(((Handler)get("handler")).getLooper()).idle(); }
    private void collect() throws Exception { set("lastRequest", -1L); call("collect", new Class<?>[]{boolean.class}, false); }
    private android.net.wifi.ScanResult ap(long at) {
        android.net.wifi.ScanResult value = new android.net.wifi.ScanResult();
        value.BSSID = "12:34:56:78:90:AB"; value.SSID = "Measured AP"; value.level = -55; value.timestamp = at * 1000;
        return value;
    }
    @Before public void setup() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(200)); context = RuntimeEnvironment.getApplication();
        collector = new SystemEnvironment(context); set("reply", new ResultReceiver(null));
        shadowOf(((Handler)get("handler")).getLooper()).pause();
        wifi = context.getSystemService(WifiManager.class); wifi.setWifiEnabled(true); shadowOf(wifi).setScanResults(List.of());
        bluetooth = context.getSystemService(BluetoothManager.class).getAdapter(); shadowOf(bluetooth).setEnabled(true);
    }
    @After public void cleanup() throws Exception {
        set("scanning", false); set("budgetPending", false); assertTrue(collector.retire());
    }
    @Test public void emptyBleWindowRetainsOriginalObservationWithoutCallingItCurrent() throws Exception {
        long at = SystemClock.elapsedRealtime() - 1000;
        ((RadioCache)get("bleCache")).put(Map.of(BLE, -60), Map.of(BLE, at)); collect();
        String id = packet().getBundle("signalMeasurements").getString(BLE);
        call("seedBleWindow", new Class<?>[]{long.class}, SystemClock.elapsedRealtime());
        call("mergeBle", new Class<?>[]{});
        assertEquals(-60, packet().getBundle("signals").getInt(BLE));
        assertEquals(at, packet().getBundle("signalTimes").getLong(BLE));
        assertEquals(id, packet().getBundle("signalMeasurements").getString(BLE));
        assertEquals(0, call("currentBleCount", new Class<?>[]{}));
        assertNull(packet().getBundle("completeScans"));
        ShadowSystemClock.advanceBy(Duration.ofSeconds(29)); call("mergeBle", new Class<?>[]{});
        assertFalse(packet().getBundle("signals").containsKey(BLE));
        assertFalse(packet().getBundle("signalTimes").containsKey(BLE));
        assertFalse(packet().getBundle("signalMeasurements").containsKey(BLE));
    }
    @Test public void newBleResultCanReplaceCachedCapacityWithoutReplacingItsOwnTime() throws Exception {
        long at = SystemClock.elapsedRealtime(); Map<String,Integer> data = new HashMap<>(); Map<String,Long> times = new HashMap<>();
        for (int i = 0; i < 32; i++) { data.put("b:cached:" + i, -60); times.put("b:cached:" + i, at - 1000 - i); }
        ((RadioCache)get("bleCache")).put(data, times); collect();
        call("seedBleWindow", new Class<?>[]{long.class}, at); set("scanStarted", at); set("scanning", true);
        ScanCallback callback = (ScanCallback)call("scanCallback", new Class<?>[]{long.class}, 0L);
        callback.onScanResult(1, new ScanResult(bluetooth.getRemoteDevice("12:34:56:78:90:AB"), null, -50, at * 1000000));
        call("mergeBle", new Class<?>[]{});
        assertEquals(32, packet().getBundle("signals").size()); assertEquals(-50, packet().getBundle("signals").getInt(BLE));
        assertEquals(at, packet().getBundle("signalTimes").getLong(BLE));
        assertEquals(1, call("currentBleCount", new Class<?>[]{}));
    }
    @Test public void laterStrongBleDeviceCanEnterFullCurrentWindow() throws Exception {
        long at=SystemClock.elapsedRealtime(); set("scanStarted",at); set("scanning",true);
        ScanCallback cb=(ScanCallback)call("scanCallback",new Class<?>[]{long.class},0L);
        for (int i=0;i<32;i++) cb.onScanResult(1,new ScanResult(bluetooth.getRemoteDevice(
            String.format(java.util.Locale.ROOT,"12:34:56:78:91:%02X",i)),null,-85,at*1000000));
        cb.onScanResult(1,new ScanResult(bluetooth.getRemoteDevice("12:34:56:78:90:AB"),null,-50,at*1000000));
        call("mergeBle",new Class<?>[]{});
        assertEquals(32,call("currentBleCount",new Class<?>[]{}));
        assertEquals(-50,packet().getBundle("signals").getInt(BLE));
        assertEquals(32,packet().getBundle("signals").size());
    }
    @Test @Config(sdk = {33, 36})
    public void ordinaryAdvertisementFiltersSurviveFrameworkParcelAndMatchOnlyPresentFields() throws Exception {
        List<ScanFilter> filters = SystemEnvironment.advertisementFilters(List.of());
        List<ScanFilter> transported = new ArrayList<>();
        ScanFilter empty = new ScanFilter.Builder().build();
        for (ScanFilter filter : filters) {
            Parcel parcel = Parcel.obtain();
            try {
                // Exercise the actual framework CREATOR: type-only filters used to lose
                // their AD field here, even though equals(empty) was false before IPC.
                filter.writeToParcel(parcel, 0); parcel.setDataPosition(0);
                ScanFilter restored = ScanFilter.CREATOR.createFromParcel(parcel);
                assertFalse("A transported filter must remain constrained", empty.equals(restored));
                assertEquals(filter, restored);
                assertEquals(filter.getAdvertisingDataType(), restored.getAdvertisingDataType());
                if (filter.getAdvertisingDataType() > 0) {
                    assertArrayEquals(new byte[0], restored.getAdvertisingData());
                    assertArrayEquals(new byte[0], restored.getAdvertisingDataMask());
                }
                transported.add(restored);
            } finally { parcel.recycle(); }
        }
        Map<Integer, byte[]> payloads = Map.of(
            ScanRecord.DATA_TYPE_MANUFACTURER_SPECIFIC_DATA, new byte[]{0x34, 0x12, 0x01, 0x02},
            ScanRecord.DATA_TYPE_SERVICE_DATA_16_BIT, new byte[]{(byte)0xaa, (byte)0xfe, 0x01},
            ScanRecord.DATA_TYPE_SERVICE_DATA_32_BIT, new byte[]{0x01, 0x02, 0x03, 0x04, 0x05},
            ScanRecord.DATA_TYPE_SERVICE_DATA_128_BIT, new byte[17],
            ScanRecord.DATA_TYPE_LOCAL_NAME_SHORT, new byte[]{'T'},
            ScanRecord.DATA_TYPE_LOCAL_NAME_COMPLETE, new byte[]{'T', 'a', 'g'},
            ScanRecord.DATA_TYPE_FLAGS, new byte[]{0x06});
        ScanResult unrelated = advertisement(ScanRecord.DATA_TYPE_TX_POWER_LEVEL, new byte[]{-20});
        assertTrue("An unrelated AD must not pass any OR condition",
            transported.stream().noneMatch(filter -> filter.matches(unrelated)));
        for (var fixture : payloads.entrySet()) {
            ScanFilter matched = transported.stream().filter(filter -> filter.getAdvertisingDataType() == fixture.getKey())
                .findFirst().orElseThrow();
            ScanResult present = advertisement(fixture.getKey(), fixture.getValue());
            assertTrue("The selected AD field must match after IPC", matched.matches(present));
            assertFalse("Absent selected AD must not match after IPC", matched.matches(unrelated));
            assertTrue(transported.stream().anyMatch(filter -> filter.matches(present)));
        }
        ScanResult service = advertisement(ScanRecord.DATA_TYPE_SERVICE_UUIDS_16_BIT_COMPLETE,
            new byte[]{(byte)0xaa, (byte)0xfe});
        assertTrue("The existing service UUID condition remains usable", transported.stream()
            .anyMatch(filter -> filter.matches(service)));
    }
    private ScanResult advertisement(int type, byte[] payload) throws Exception {
        byte[] bytes = new byte[payload.length + 2]; bytes[0] = (byte)(payload.length + 1); bytes[1] = (byte)type;
        System.arraycopy(payload, 0, bytes, 2, payload.length);
        Method parse = ScanRecord.class.getDeclaredMethod("parseFromBytes", byte[].class); parse.setAccessible(true);
        ScanRecord record = (ScanRecord)parse.invoke(null, (Object)bytes);
        return new ScanResult(bluetooth.getRemoteDevice("12:34:56:78:90:AB"), record, -55,
            SystemClock.elapsedRealtime() * 1000000);
    }
    private void wifiBroadcast(boolean updated) throws Exception {
        ((BroadcastReceiver)get("passiveReceiver")).onReceive(context,
            new Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).putExtra(WifiManager.EXTRA_RESULTS_UPDATED, updated));
        idle();
    }
    @Test public void failedWifiUpdatePreservesMeasuredCacheAndSuccessfulEmptyClearsIt() throws Exception {
        long at = SystemClock.elapsedRealtime() - 100;
        shadowOf(wifi).setScanResults(List.of(ap(at))); collect();
        String id = packet().getBundle("signalMeasurements").getString(WIFI);
        shadowOf(wifi).setScanResults(List.of()); wifiBroadcast(false);
        assertEquals(at, packet().getBundle("signalTimes").getLong(WIFI));
        assertEquals(id, packet().getBundle("signalMeasurements").getString(WIFI));
        assertEquals("unavailable", packet().getString("wifiObservationState"));
        assertNull(packet().getBundle("completeScans"));
        wifiBroadcast(true);
        assertFalse(packet().getBundle("signals").containsKey(WIFI));
        assertEquals("empty", packet().getString("wifiObservationState"));
        assertEquals(SystemClock.elapsedRealtime(), packet().getLong("wifiScanCompletedAt"));
        assertNull(packet().getBundle("completeScans"));
    }
    @Test public void repeatedCacheOnlyWifiReadsCannotExtendTtl() throws Exception {
        long at = SystemClock.elapsedRealtime() - 29900;
        shadowOf(wifi).setScanResults(List.of(ap(at))); collect(); assertTrue(packet().getBundle("signals").containsKey(WIFI));
        shadowOf(wifi).setScanResults(List.of()); ShadowSystemClock.advanceBy(Duration.ofMillis(100)); wifiBroadcast(false);
        assertFalse(packet().getBundle("signals").containsKey(WIFI));
        assertFalse(packet().getBundle("signalDetails").containsKey(WIFI));
    }
    @Test public void wifiAndCellPendingKeepCollectionOpenAfterBleStops() throws Exception {
        collect(); set("wifiPending", true); set("cellUpdatePending", true);
        call("push", new Class<?>[]{Bundle.class}, packet());
        assertFalse(packet().getBoolean("scanInProgress")); assertTrue(packet().getBoolean("radioInProgress"));
        set("wifiPending", false); call("push", new Class<?>[]{Bundle.class}, packet()); assertTrue(packet().getBoolean("radioInProgress"));
        set("cellUpdatePending", false); call("push", new Class<?>[]{Bundle.class}, packet()); assertFalse(packet().getBoolean("radioInProgress"));
    }
}
