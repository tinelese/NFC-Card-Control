package io.github.tinelese.nfccardcontrol.hook;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.ResultReceiver;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.core.RawEnvironmentDetails;
import io.github.tinelese.nfccardcontrol.core.RadioCache;
import io.github.tinelese.nfccardcontrol.core.RadioIdentity;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowSystemClock;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class)
public class RawEnvironmentDetailsTest {
    @Implements(BluetoothDevice.class)
    public static class NameDeniedDevice {
        @Implementation protected String getName() { throw new SecurityException("name unavailable"); }
    }

    private Context context;
    private SystemEnvironment collector;
    private WifiManager wifi;

    @Before public void setUp() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(300));
        context = RuntimeEnvironment.getApplication();
        collector = new SystemEnvironment(context);
        wifi = context.getSystemService(WifiManager.class);
        wifi.setWifiEnabled(true); shadowOf(wifi).setScanResults(List.of());
        shadowOf(context.getSystemService(BluetoothManager.class).getAdapter()).setEnabled(true);
    }
    @After public void tearDown() throws Exception {
        set("scanning", false); set("budgetPending", false); assertTrue(collector.retire());
    }
    private Object get(String name) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name); field.setAccessible(true); return field.get(collector);
    }
    private void set(String name, Object value) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name); field.setAccessible(true); field.set(collector, value);
    }
    private void collect() throws Exception {
        Method method = SystemEnvironment.class.getDeclaredMethod("collect", boolean.class);
        method.setAccessible(true); method.invoke(collector, false);
    }
    private Bundle packet() throws Exception { return (Bundle) get("packet"); }
    private Bundle detail(String key) throws Exception { return packet().getBundle("signalDetails").getBundle(key); }
    private void assertBound(String key, Bundle row) throws Exception {
        assertNotNull(row);
        assertEquals(packet().getBundle("signalTimes").getLong(key), row.getLong("sampledElapsed"));
        assertEquals(packet().getBundle("signalMeasurements").getString(key), row.getString("measurementId"));
    }
    private android.net.wifi.ScanResult wifiResult(String ssid, int level, long at, int frequency) {
        android.net.wifi.ScanResult result = new android.net.wifi.ScanResult();
        result.BSSID = "12:34:56:78:90:ab"; result.SSID = ssid;
        result.level = level; result.timestamp = at * 1000; result.frequency = frequency;
        return result;
    }
    private ScanRecord record(byte[] bytes) throws Exception {
        Method method = ScanRecord.class.getDeclaredMethod("parseFromBytes", byte[].class); method.setAccessible(true);
        return (ScanRecord) method.invoke(null, (Object) bytes);
    }
    private ScanCallback beginScan() throws Exception {
        set("scanning", true); set("scanStarted", SystemClock.elapsedRealtime() - 1000);
        Method factory = SystemEnvironment.class.getDeclaredMethod("scanCallback", long.class); factory.setAccessible(true);
        return (ScanCallback) factory.invoke(collector, (long) get("scanSerial"));
    }
    private ScanResult ble(String address, ScanRecord record, long at) {
        BluetoothDevice device = context.getSystemService(BluetoothManager.class).getAdapter().getRemoteDevice(address);
        return new ScanResult(device, record, -55, at * 1000000);
    }
    private void flush() throws Exception {
        shadowOf(((Handler) get("handler")).getLooper()).idleFor(Duration.ofMillis(75));
    }

    @Test public void wifiRawFieldsFollowNewestSelectedSampleAndOldSnapshotDoesNotChange() throws Exception {
        long now = SystemClock.elapsedRealtime(); String key = "w:12:34:56:78:90:AB";
        shadowOf(wifi).setScanResults(List.of(wifiResult("旧名称", -40, now - 500, 2412),
            wifiResult("  公司\"一楼  ", -75, now - 100, 5180)));
        collect(); Bundle original = detail(key); assertBound(key, original);
        assertEquals("  公司\"一楼  ", original.getString("ssid"));
        assertEquals("12:34:56:78:90:ab", original.getString("bssid"));
        assertEquals("5180", original.getString("frequency"));
        assertEquals(-75, packet().getBundle("signals").getInt(key));
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2));
        shadowOf(wifi).setScanResults(List.of(wifiResult("后来名称", -50, SystemClock.elapsedRealtime() - 50, 2462)));
        collect(); assertEquals("后来名称", detail(key).getString("ssid"));
        assertEquals("  公司\"一楼  ", original.getString("ssid"));
        assertEquals(now - 100, original.getLong("sampledElapsed"));
        assertNotEquals(original.getString("measurementId"), detail(key).getString("measurementId"));
    }

    @Test public void bluetoothAdvertisementKeepsFullNameAddressAndExistingServiceUuid() throws Exception {
        String address = "12:34:56:78:90:AB", key = "b:" + address;
        byte[] name = "读卡器 Door A".getBytes(StandardCharsets.UTF_8), bytes = new byte[name.length + 6];
        bytes[0] = 3; bytes[1] = 3; bytes[2] = (byte) 0xaa; bytes[3] = (byte) 0xfe;
        bytes[4] = (byte) (name.length + 1); bytes[5] = 9; System.arraycopy(name, 0, bytes, 6, name.length);
        long now = SystemClock.elapsedRealtime(); beginScan().onScanResult(1, ble(address, record(bytes), now)); flush();
        Bundle row = detail(key); assertBound(key, row);
        assertEquals(address, row.getString("address")); assertEquals("读卡器 Door A", row.getString("name"));
        assertEquals("0000feaa-0000-1000-8000-00805f9b34fb", row.getString("uuid"));
    }

    @Test public void beaconDigestRetainsActualMacAndUuidWithoutReconstructingTheDigest() throws Exception {
        byte[] apple = new byte[23]; apple[0] = 2; apple[1] = 0x15;
        for (int i = 2; i < 22; i++) apple[i] = (byte) i;
        byte[] bytes = new byte[27]; bytes[0] = 26; bytes[1] = (byte) 0xff; bytes[2] = 0x4c;
        System.arraycopy(apple, 0, bytes, 4, apple.length);
        String address = "C1:22:33:44:55:66", key = RadioIdentity.bleKey(address, apple, null);
        ScanCallback callback = beginScan();
        callback.onScanResult(1, ble(address, record(bytes), SystemClock.elapsedRealtime())); flush();
        Bundle row = detail(key); assertBound(key, row); assertTrue(key.startsWith("b:ibeacon:"));
        assertEquals(address, row.getString("address"));
        assertEquals("02030405-0607-0809-0a0b-0c0d0e0f1011", row.getString("beaconUuid"));
        assertEquals("4627", row.getString("major")); assertEquals("5141", row.getString("minor"));
        callback.onScanResult(1, ble(address, null, SystemClock.elapsedRealtime())); flush();
        Bundle later = detail(key); assertBound(key, later);
        assertFalse(later.containsKey("beaconUuid"));
        assertFalse(later.containsKey("major"));
    }

    @Test @Config(shadows = NameDeniedDevice.class)
    public void deniedBluetoothNameStillPublishesTheRadioMeasurement() throws Exception {
        String address = "12:34:56:78:90:AB", key = "b:" + address;
        beginScan().onScanResult(1, ble(address, null, SystemClock.elapsedRealtime())); flush();
        assertEquals(-55, packet().getBundle("signals").getInt(key)); assertBound(key, detail(key));
        assertEquals(address, detail(key).getString("address")); assertFalse(detail(key).containsKey("name"));
    }

    @Test public void bluetoothCacheOwnsItsDetailsAndExpiresThemWithTheirSignals() throws Exception {
        String address = "12:34:56:78:90:AB", key = "b:" + address; long now = SystemClock.elapsedRealtime();
        ScanCallback callback = beginScan(); callback.onScanResult(1, ble(address, null, now)); flush();
        Bundle first = detail(key);
        first.putString("address", "published-copy-mutation");
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2));
        // A newer result waiting for its flush must not relabel the already published cache.
        callback.onScanResult(1, ble(address, null, SystemClock.elapsedRealtime()));
        set("scanning", false); collect();
        assertBound(key, detail(key)); assertEquals(address, detail(key).getString("address"));
        assertEquals("published-copy-mutation", first.getString("address"));
        assertEquals(now, detail(key).getLong("sampledElapsed"));
        ShadowSystemClock.advanceBy(Duration.ofSeconds(31)); collect();
        assertFalse(packet().getBundle("signals").containsKey(key));
        assertFalse(packet().getBundle("signalDetails").containsKey(key));
        assertTrue(((Map<?, ?>) get("cachedBleDetails")).isEmpty());
        // Reusing the address without its own raw row must not resurrect the expired description.
        long later = SystemClock.elapsedRealtime();
        ((RadioCache) get("bleCache")).put(Map.of(key, -60), Map.of(key, later));
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2)); collect();
        assertEquals(-60, packet().getBundle("signals").getInt(key));
        assertFalse(packet().getBundle("signalDetails").containsKey(key));
    }

    @Test public void ipcRecipientCannotMutatePublishedDetailsOrTheirCache() throws Exception {
        String address = "12:34:56:78:90:AB", key = "b:" + address;
        beginScan().onScanResult(1, ble(address, null, SystemClock.elapsedRealtime())); flush();
        Bundle[] delivered = new Bundle[1];
        set("reply", new ResultReceiver(null) {
            @Override protected void onReceiveResult(int code, Bundle data) { delivered[0] = data; }
        });
        Method push = SystemEnvironment.class.getDeclaredMethod("push", Bundle.class); push.setAccessible(true);
        push.invoke(collector, packet()); assertNotNull(delivered[0]);
        delivered[0].getBundle("signalDetails").getBundle(key).putString("address", "receiver-mutation");
        assertEquals(address, detail(key).getString("address"));
        set("scanning", false); ShadowSystemClock.advanceBy(Duration.ofSeconds(2)); collect();
        assertEquals(address, detail(key).getString("address")); assertBound(key, detail(key));
    }

    @Test public void cellDetailsMatchNewestCellAndDisappearWhenItsObservationExpires() {
        long now = SystemClock.elapsedRealtime(); Bundle signals = new Bundle(), times = new Bundle(), out = new Bundle();
        String key = "t:lte:460:00:1:654321";
        CellEnvironment.read(List.of(CellCallbackFlowTest.cell(now - 500, 654321, -80),
            CellCallbackFlowTest.cell(now - 100, 654321, -105)), signals, times, out, now, "callback");
        Bundle row = out.getBundle("signalDetails").getBundle(key);
        assertEquals("654321", row.getString("cellId")); assertEquals("LTE", row.getString("networkType"));
        assertEquals("460", row.getString("mcc")); assertEquals("00", row.getString("mnc"));
        assertEquals("1", row.getString("tac")); assertEquals(now - 100, row.getLong("sampledElapsed"));
        assertEquals(out.getBundle("signalMeasurements").getString(key), row.getString("measurementId"));
        assertEquals(-105, signals.getInt(key));
        CellEnvironment.read(List.of(CellCallbackFlowTest.cell(now - 121000, 654321, -80)), signals, times, out, now, "callback");
        assertFalse(signals.containsKey(key)); assertFalse(times.containsKey(key));
        assertFalse(out.getBundle("signalMeasurements").containsKey(key));
        assertFalse(out.getBundle("signalDetails").containsKey(key));
        assertEquals("654321", row.getString("cellId"));
    }

    @Test public void copiedDetailsKeepOriginalValuesAndRejectAnotherSample() {
        Bundle row = RawEnvironmentDetails.create(123, "sample:one"), rows = new Bundle();
        RawEnvironmentDetails.put(row, "ssid", "  公司网络  "); RawEnvironmentDetails.put(row, "operator", "中国移动");
        rows.putBundle("w:12:34:56:78:90:AB", row);
        Bundle copy = RawEnvironmentDetails.copyRows(rows).getBundle("w:12:34:56:78:90:AB");
        row.putString("ssid", "新网络"); row.putLong("sampledElapsed", 124);
        assertEquals("  公司网络  ", copy.getString("ssid")); assertEquals("中国移动", copy.getString("operator"));
        assertTrue(RawEnvironmentDetails.matches(copy, 123, "sample:one"));
        assertFalse(RawEnvironmentDetails.matches(copy, 124, "sample:one"));
        assertFalse(RawEnvironmentDetails.matches(copy, 123, "sample:two"));
    }

    @Test public void rawDescriptionBoundsKeepBinderPayloadFinite() {
        Bundle row = RawEnvironmentDetails.create(123, "sample:one");
        for (int i = 0; i < 100; i++) RawEnvironmentDetails.put(row, "field" + i, "原".repeat(5000));
        int chars = 0;
        assertTrue(row.size() <= RawEnvironmentDetails.MAX_FIELDS);
        for (String key : row.keySet()) {
            Object value = row.get(key);
            if (key.equals("sampledElapsed")) assertTrue(value instanceof Long);
            else { assertTrue(value instanceof String); assertTrue(((String) value).length() <= 1024); chars += ((String) value).length(); }
        }
        assertTrue(chars <= RawEnvironmentDetails.MAX_ROW_CHARS);
        assertFalse(row.containsKey("field0"));
    }

    @Test public void oversizedFieldsAndMeasurementIdsAreNeverStoredAsPrefixes() {
        String tooLong = "原".repeat(RawEnvironmentDetails.MAX_VALUE_CHARS + 1);
        Bundle row = RawEnvironmentDetails.create(123, "sample:one");
        RawEnvironmentDetails.put(row, "ssid", tooLong);
        RawEnvironmentDetails.put(row, "address", "12:34:56:78:90:AB");
        assertFalse(row.containsKey("ssid"));
        assertEquals("12:34:56:78:90:AB", row.getString("address"));
        RawEnvironmentDetails.put(row, "first", "a".repeat(1024));
        RawEnvironmentDetails.put(row, "second", "b".repeat(980));
        RawEnvironmentDetails.put(row, "uuid", "0000feaa-0000-1000-8000-00805f9b34fb");
        assertFalse(row.containsKey("uuid"));
        assertEquals("a".repeat(1024), row.getString("first"));
        assertEquals("b".repeat(980), row.getString("second"));
        Bundle invalid = RawEnvironmentDetails.create(123, "m".repeat(257));
        assertEquals("", invalid.getString("measurementId"));
        assertFalse(RawEnvironmentDetails.matches(invalid, 123, "m".repeat(257)));
        assertFalse(RawEnvironmentDetails.matches(invalid, 123, "m".repeat(256)));
        assertFalse(RawEnvironmentDetails.matches(invalid, 123, ""));
    }

    @Test public void copiedIdentityFieldsTakePriorityOverOptionalDescriptionCapacity() {
        Bundle raw = RawEnvironmentDetails.create(123, "sample:one");
        raw.putString("descriptionA", "a".repeat(1024)); raw.putString("descriptionB", "b".repeat(1024));
        raw.putString("address", "12:34:56:78:90:AB"); raw.putString("ssid", "公司");
        Bundle copy = RawEnvironmentDetails.copyRow(raw);
        assertEquals("12:34:56:78:90:AB", copy.getString("address")); assertEquals("公司", copy.getString("ssid"));
        for (String field : List.of("descriptionA", "descriptionB"))
            assertTrue(!copy.containsKey(field) || copy.getString(field).equals(raw.getString(field)));
    }

    @Test public void copyingPreservesExactCharacterBudgetAndRejectsNestedPayloads() {
        Bundle raw = RawEnvironmentDetails.create(123, "m");
        raw.putString("ssid", "s".repeat(1024)); raw.putString("address", "aa");
        raw.putString("description", "d".repeat(1021));
        raw.putString("oversized", "x".repeat(1025)); raw.putBundle("nested", new Bundle());
        Bundle copy = RawEnvironmentDetails.copyRow(raw);
        assertEquals("s".repeat(1024), copy.getString("ssid"));
        assertEquals("aa", copy.getString("address"));
        assertEquals("d".repeat(1021), copy.getString("description"));
        assertTrue(RawEnvironmentDetails.matches(copy, 123, "m"));
        assertFalse(copy.containsKey("nested")); assertFalse(copy.containsKey("oversized"));
        RawEnvironmentDetails.put(copy, "extra", "x"); assertFalse(copy.containsKey("extra"));
        RawEnvironmentDetails.put(copy, "description", "short");
        RawEnvironmentDetails.put(copy, "extra", "x"); assertEquals("x", copy.getString("extra"));
        assertEquals("d".repeat(1021), raw.getString("description"));
    }

    @Test public void oversizedUuidListIsAbsentInsteadOfPublishingOnlyItsFirstServices() throws Exception {
        byte[] bytes = new byte[62]; bytes[0] = 61; bytes[1] = 3;
        for (int i = 0; i < 30; i++) { bytes[2 + i * 2] = (byte) i; bytes[3 + i * 2] = 0x18; }
        String address = "12:34:56:78:90:AB", key = "b:" + address;
        beginScan().onScanResult(1, ble(address, record(bytes), SystemClock.elapsedRealtime())); flush();
        assertBound(key, detail(key));
        assertEquals(address, detail(key).getString("address")); assertFalse(detail(key).containsKey("uuid"));
    }
}
