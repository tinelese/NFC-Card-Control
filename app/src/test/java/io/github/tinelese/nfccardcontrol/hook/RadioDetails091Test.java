package io.github.tinelese.nfccardcontrol.hook;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.telephony.TelephonyCallback;
import io.github.tinelese.nfccardcontrol.core.RawEnvironmentDetails;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.List;
import java.util.Set;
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

/** Updating one radio family preserves the other observations and their owned raw rows. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = {io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class, CellTestSubscriptions.class})
public class RadioDetails091Test {
    private static final String WIFI = "w:12:34:56:78:90:AA";
    private static final String BLE = "b:12:34:56:78:90:BB";
    private static final String CONNECTED = "c:12:34:56:78:90:CC";
    private static final String CELL = "t:lte:460:00:1:1";
    private Context context;
    private SystemEnvironment collector;
    private TelephonyCallback.CellInfoListener cellListener;
    private WifiManager wifi;
    private Bundle delivered;

    @Before public void setUp() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(300));
        context = RuntimeEnvironment.getApplication();
        var phone = CellTestSubscriptions.activateSingle(context);
        wifi = context.getSystemService(WifiManager.class);
        wifi.setWifiEnabled(true); shadowOf(wifi).setScanResults(List.of());
        collector = new SystemEnvironment(context);
        shadowOf(((Handler) get("handler")).getLooper()).pause();
        set("reply", new ResultReceiver(null) {
            @Override protected void onReceiveResult(int code, Bundle data) { delivered = data; }
        });
        Method monitor = SystemEnvironment.class.getDeclaredMethod("monitorCells");
        monitor.setAccessible(true); monitor.invoke(collector); idle();
        cellListener = CellTestSubscriptions.listener(phone);
        Bundle out = new Bundle();
        for (String name : List.of("signals", "signalTimes", "signalMeasurements", "signalDetails"))
            out.putBundle(name, new Bundle());
        long at = SystemClock.elapsedRealtime() - 5000;
        add(out, WIFI, at, "Wi-Fi", "ssid", "  原网络\"一楼  ");
        add(out, BLE, at + 100, "BLE", "address", "12:34:56:78:90:BB");
        add(out, CONNECTED, at + 200, "Bluetooth", "name", "原耳机名称");
        add(out, CELL, at + 300, "Cell", "operator", "原运营商");
        set("packet", out);
    }
    @After public void tearDown() { assertTrue(collector.retire()); }
    private Object get(String name) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name); field.setAccessible(true); return field.get(collector);
    }
    private void set(String name, Object value) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name); field.setAccessible(true); field.set(collector, value);
    }
    private Bundle packet() throws Exception { return (Bundle) get("packet"); }
    private void idle() throws Exception { shadowOf(((Handler) get("handler")).getLooper()).idle(); }
    private static void add(Bundle out, String key, long at, String type, String field, String value) {
        String measurement = "original:" + key + ":" + at;
        out.getBundle("signals").putInt(key, -65);
        out.getBundle("signalTimes").putLong(key, at);
        out.getBundle("signalMeasurements").putString(key, measurement);
        Bundle row = RawEnvironmentDetails.create(at, measurement);
        RawEnvironmentDetails.put(row, "type", type); RawEnvironmentDetails.put(row, field, value);
        out.getBundle("signalDetails").putBundle(key, row);
    }
    private static void assertBound(Bundle packet, String key) {
        Bundle row = packet.getBundle("signalDetails").getBundle(key);
        assertNotNull(row);
        assertEquals(packet.getBundle("signalTimes").getLong(key), row.getLong("sampledElapsed"));
        assertEquals(packet.getBundle("signalMeasurements").getString(key), row.getString("measurementId"));
    }
    private void assertPreserved(Bundle oldRows, Bundle oldPacket, Set<String> keys) throws Exception {
        Bundle current = packet();
        for (String key : keys) {
            Bundle expected = oldPacket.getBundle("signalDetails").getBundle(key);
            Bundle row = current.getBundle("signalDetails").getBundle(key);
            assertNotNull(row); assertNotSame(oldRows.getBundle(key), row);
            assertEquals(expected.keySet(), row.keySet());
            for (String field : expected.keySet()) assertEquals(expected.get(field), row.get(field));
            assertEquals(oldPacket.getBundle("signals").getInt(key), current.getBundle("signals").getInt(key));
            assertBound(current, key);
            oldRows.getBundle(key).putString("type", "changed old snapshot");
            assertEquals(expected.getString("type"), row.getString("type"));
            delivered.getBundle("signalDetails").getBundle(key).putString("type", "changed IPC result");
            assertEquals(expected.getString("type"), row.getString("type"));
        }
    }
    private static void assertAbsent(Bundle packet, String key) {
        for (String name : List.of("signals", "signalTimes", "signalMeasurements", "signalDetails"))
            assertFalse(name, packet.getBundle(name).containsKey(key));
    }
    private void wifiUpdated() throws Exception {
        ((BroadcastReceiver) get("passiveReceiver")).onReceive(context,
            new Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).putExtra(WifiManager.EXTRA_RESULTS_UPDATED, true));
        idle();
    }

    @Test public void wifiUpdateAndEmptyResultPreserveIndependentBleConnectedAndCellRows() throws Exception {
        Bundle original = packet().deepCopy(), oldRows = packet().getBundle("signalDetails");
        long at = SystemClock.elapsedRealtime() - 100;
        var result = new android.net.wifi.ScanResult();
        result.BSSID = "12:34:56:78:90:ab"; result.SSID = "  新网络\"二楼  ";
        result.timestamp = at * 1000; result.level = -55; result.frequency = 5180;
        shadowOf(wifi).setScanResults(List.of(result)); wifiUpdated();
        String key = "w:12:34:56:78:90:AB";
        assertAbsent(packet(), WIFI); assertBound(packet(), key);
        Bundle row = packet().getBundle("signalDetails").getBundle(key);
        assertEquals(at, row.getLong("sampledElapsed"));
        assertEquals(result.SSID, row.getString("ssid")); assertEquals(result.BSSID, row.getString("bssid"));
        assertEquals("5180", row.getString("frequency"));
        assertPreserved(oldRows, original, Set.of(BLE, CONNECTED, CELL));
        Bundle beforeEmpty = packet().deepCopy(), previousRows = packet().getBundle("signalDetails");
        shadowOf(wifi).setScanResults(List.of()); wifiUpdated();
        assertAbsent(packet(), key); assertEquals(result.SSID, row.getString("ssid"));
        assertPreserved(previousRows, beforeEmpty, Set.of(BLE, CONNECTED, CELL));
    }

    @Test public void cellCallbackAndEmptyResultPreserveIndependentWifiBleAndConnectedRows() throws Exception {
        Bundle original = packet().deepCopy(), oldRows = packet().getBundle("signalDetails");
        long at = SystemClock.elapsedRealtime() - 100;
        cellListener.onCellInfoChanged(List.of(CellCallbackFlowTest.cell(at, 2, -90))); idle();
        String key = "t:lte:460:00:1:2";
        assertAbsent(packet(), CELL); assertBound(packet(), key);
        Bundle row = packet().getBundle("signalDetails").getBundle(key);
        assertEquals(at, row.getLong("sampledElapsed")); assertEquals("2", row.getString("cellId"));
        assertEquals("LTE", row.getString("networkType")); assertEquals("460", row.getString("mcc"));
        assertEquals("00", row.getString("mnc")); assertEquals("1", row.getString("tac"));
        assertPreserved(oldRows, original, Set.of(WIFI, BLE, CONNECTED));
        Bundle beforeEmpty = packet().deepCopy(), previousRows = packet().getBundle("signalDetails");
        cellListener.onCellInfoChanged(List.of()); idle();
        assertAbsent(packet(), key); assertEquals("2", row.getString("cellId"));
        assertPreserved(previousRows, beforeEmpty, Set.of(WIFI, BLE, CONNECTED));
    }
}
