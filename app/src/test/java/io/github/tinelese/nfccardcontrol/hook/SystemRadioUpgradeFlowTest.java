package io.github.tinelese.nfccardcontrol.hook;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.content.Context;
import android.net.wifi.SupplicantState;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ResultReceiver;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.core.RadioCache;
import io.github.tinelese.nfccardcontrol.core.RawEnvironmentDetails;
import io.github.tinelese.nfccardcontrol.core.RadioIdentity;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.shadows.ShadowWifiInfo;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class) @Config(sdk = 36, shadows = io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class)
public class SystemRadioUpgradeFlowTest {
    @org.robolectric.annotation.Implements(android.bluetooth.le.BluetoothLeScanner.class)
    public static class SlowScanner extends org.robolectric.shadows.ShadowBluetoothLeScanner {
        @org.robolectric.annotation.Implementation
        @Override protected void startScan(List<android.bluetooth.le.ScanFilter> filters,
                android.bluetooth.le.ScanSettings settings,ScanCallback callback) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(1500));
            super.startScan(filters,settings,callback);
        }
    }
    private SystemEnvironment collector;
    private Context context;
    private WifiManager wifi;
    private Object get(String name) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name); field.setAccessible(true); return field.get(collector);
    }
    private void set(String name, Object value) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name); field.setAccessible(true); field.set(collector, value);
    }
    private void collect() throws Exception {
        Method method = SystemEnvironment.class.getDeclaredMethod("collect", boolean.class); method.setAccessible(true); method.invoke(collector, false);
    }
    private void idle(long millis) throws Exception { shadowOf(((Handler) get("handler")).getLooper()).idleFor(Duration.ofMillis(millis)); }
    private Bundle packet() throws Exception { return (Bundle) get("packet"); }
    private String measurement(String key) throws Exception { return packet().getBundle("signalMeasurements").getString(key); }
    private boolean sampled(String key) throws Exception {
        Bundle flags = packet().getBundle("sampledSignals"); return flags != null && flags.getBoolean(key);
    }
    private void refreshWifi() throws Exception {
        Bundle out = packet(), signals = new Bundle(out.getBundle("signals")), times = new Bundle(out.getBundle("signalTimes"));
        Method method = SystemEnvironment.class.getDeclaredMethod("readWifi", Bundle.class, Bundle.class, Bundle.class, long.class);
        method.setAccessible(true); method.invoke(collector, out, signals, times, SystemClock.elapsedRealtime());
        out.putBundle("signals", signals); out.putBundle("signalTimes", times);
    }
    @Before public void setup() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(200)); context = RuntimeEnvironment.getApplication();
        collector = WifiManagerFallback.collector(context);
        shadowOf(collector.looper()).pause();
        set("reply", new ResultReceiver(new Handler(Looper.getMainLooper())));
        // These existing tests inject a partial scan directly. Its callback now has
        // explicit ownership, just as startGrantedScan supplies in production.
        Method callbackFactory=SystemEnvironment.class.getDeclaredMethod("scanCallback",long.class);
        callbackFactory.setAccessible(true);set("callback",callbackFactory.invoke(collector,0L));
        wifi = context.getSystemService(WifiManager.class); wifi.setWifiEnabled(true);
        shadowOf(wifi).setScanResults(List.of());
        shadowOf(context.getSystemService(BluetoothManager.class).getAdapter()).setEnabled(true);
    }
    @After public void cleanup() throws Exception { set("scanning", false); set("budgetPending", false); assertTrue(collector.retire()); }
    private android.net.wifi.ScanResult wifiResult(String address, String ssid, int rssi, long at) {
        android.net.wifi.ScanResult value = new android.net.wifi.ScanResult();
        value.BSSID = address; value.SSID = ssid; value.level = rssi; value.timestamp = at * 1000; return value;
    }
    private WifiInfo connected(String address, String ssid) {
        WifiInfo info = ShadowWifiInfo.newInstance(); shadowOf(info).setBSSID(address); shadowOf(info).setSSID(ssid);
        shadowOf(info).setRssi(-55); shadowOf(info).setSupplicantState(SupplicantState.COMPLETED);
        shadowOf(wifi).setConnectionInfo(info); return info;
    }
    private String measuredSnapshot() throws Exception {
        Bundle measured=packet().getBundle("signalMeasurements");java.util.Map<String,String> snapshot=new java.util.TreeMap<>();
        if(measured!=null)for(String key:measured.keySet())snapshot.put(key,measured.getString(key));
        return snapshot.toString();
    }
    @Test public void actualConnectionChangeBypassesReadCacheDuringActiveScan() throws Exception {
        connected("12:34:56:78:90:AB","First"); collect();
        set("scanning",true); set("scanStarted",SystemClock.elapsedRealtime());
        connected("12:34:56:78:90:AC","Second");
        ((android.content.BroadcastReceiver)get("passiveReceiver")).onReceive(context,
            new android.content.Intent(WifiManager.NETWORK_STATE_CHANGED_ACTION));
        idle(0);
        assertTrue(packet().getBundle("signals").containsKey("w:12:34:56:78:90:AC"));
        assertFalse(packet().getBundle("signals").containsKey("w:12:34:56:78:90:AB"));
        assertTrue((boolean)get("scanning"));
    }

    @Test public void cachedScanFreshnessUsesOnlyMeasuredRowsAcrossClockAndTtlBoundaries() throws Exception {
        long now = SystemClock.elapsedRealtime();
        String early = "12:34:56:78:90:AA", late = "12:34:56:78:90:AB";
        shadowOf(wifi).setScanResults(List.of(wifiResult(early, "early", -55, now - 20000),
            wifiResult(late, "late", -60, now - 100)));
        collect();
        Method fresh = SystemEnvironment.class.getDeclaredMethod("freshWifi", long.class);
        fresh.setAccessible(true);
        assertEquals(false, fresh.invoke(collector, now - 20001));
        assertEquals(true, fresh.invoke(collector, now - 20000));
        assertEquals(false, fresh.invoke(collector, now - 15000));
        assertEquals(true, fresh.invoke(collector, now + 4899));
        assertEquals(false, fresh.invoke(collector, now + 4900));
        shadowOf(wifi).setScanResults(List.of());
        ShadowSystemClock.advanceBy(Duration.ofMillis(10000));
        refreshWifi();
        assertFalse(packet().getBundle("signals").containsKey("w:" + early));
        assertEquals(now - 100, packet().getBundle("signalTimes").getLong("w:" + late));
        ShadowSystemClock.advanceBy(Duration.ofMillis(19900));
        refreshWifi();
        assertFalse(packet().getBundle("signals").containsKey("w:" + late));
    }

    @Test public void repeatedScanClockStillPublishesChangedMetadataAndSignalStrength() throws Exception {
        long now = SystemClock.elapsedRealtime();
        String address = "12:34:56:78:90:AB", key = "w:" + address;
        var row = wifiResult(address, "old", -65, now - 100);
        shadowOf(wifi).setScanResults(List.of(row));
        collect(); String measured = measurement(key);
        row.SSID = "new"; row.level = -53; row.frequency = 5180;
        refreshWifi();
        assertEquals("new", packet().getBundle("wifiAliases").getString(key));
        assertEquals(-53, packet().getBundle("signals").getInt(key));
        assertEquals("5180", packet().getBundle("signalDetails").getBundle(key).getString("frequency"));
        assertEquals(measured, measurement(key));
    }

    @Test public void wifiDetailsRetainWholeFieldsInTheOriginalCharacterBudgetOrder() throws Exception {
        collect();
        String address = "12:34:56:78:90:AB", key = "w:" + address;
        long at = SystemClock.elapsedRealtime() - 100;
        for (int ssidSize : new int[]{0, 31, 980, 1024, 1025}) {
            for (int capabilitySize : new int[]{0, 950, 1010, 1024, 1025}) {
                var row = wifiResult(address, "a".repeat(ssidSize), -50, at);
                row.capabilities = "b".repeat(capabilitySize); row.frequency = 5180;
                shadowOf(wifi).setScanResults(List.of(row)); refreshWifi();
                Bundle actual = packet().getBundle("signalDetails").getBundle(key);
                Bundle expected = RawEnvironmentDetails.create(at, measurement(key));
                RawEnvironmentDetails.put(expected, "type", "Wi-Fi");
                RawEnvironmentDetails.put(expected, "ssid", row.SSID);
                RawEnvironmentDetails.put(expected, "bssid", address);
                RawEnvironmentDetails.put(expected, "frequency", "5180");
                RawEnvironmentDetails.put(expected, "source", "scan");
                RawEnvironmentDetails.put(expected, "capabilities", row.capabilities);
                assertEquals(expected.keySet(), actual.keySet());
                for (String field : expected.keySet()) assertEquals(field, expected.get(field), actual.get(field));
            }
        }
    }
    @Test public void completedWifiRequestRemovesItsTimeoutAndNextRequestIsNotThirtySecondBlocked() throws Exception {
        collect();
        Method request=SystemEnvironment.class.getDeclaredMethod("requestWifi");request.setAccessible(true);
        request.invoke(collector); Runnable timeout=(Runnable)get("wifiTimeout"); assertNotNull(timeout);
        Handler handler=(Handler)get("handler");assertTrue(handler.hasCallbacks(timeout));
        ((android.content.BroadcastReceiver)get("passiveReceiver")).onReceive(context,
            new android.content.Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).putExtra(WifiManager.EXTRA_RESULTS_UPDATED,true));
        idle(0);assertFalse(handler.hasCallbacks(timeout));assertNull(get("wifiTimeout"));
        request.invoke(collector);assertEquals(2L,get("wifiRequests"));
    }
    @Test public void lowBatteryPowerSavingDoesNotDenyAnActiveScanAndBurstSharesWork() throws Exception {
        android.bluetooth.BluetoothAdapter adapter=context.getSystemService(BluetoothManager.class).getAdapter();
        shadowOf(adapter).setEnabled(true);
        shadowOf(context.getSystemService(android.os.PowerManager.class)).setIsPowerSaveMode(true);
        shadowOf(context.getSystemService(android.os.BatteryManager.class))
            .setIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY,5);
        set("budgetProtocol",2);int[] requests={0};
        set("budget",new ResultReceiver(null) {
            @Override protected void onReceiveResult(int code,Bundle request) {
                requests[0]++;Bundle grant=new Bundle();grant.putBoolean("allowed",true);
                request.getParcelable("reply",ResultReceiver.class).send(0,grant);
            }
        });
        Method active=SystemEnvironment.class.getDeclaredMethod("collect",boolean.class);active.setAccessible(true);
        active.invoke(collector,true);idle(0);shadowOf(Looper.getMainLooper()).idle();idle(0);
        assertTrue(packet().toString()+" / "+get("lastActiveStatus"),(boolean)get("scanning"));
        android.os.PowerManager.WakeLock wake=(android.os.PowerManager.WakeLock)get("scanWake");assertTrue(wake.isHeld());
        assertFalse(collector.retire());
        for(int i=0;i<40;i++)active.invoke(collector,true);
        assertEquals(1,requests[0]);assertEquals(1L,get("scanStarts"));
        Runnable timeout=(Runnable)get("scanTimeout");assertNotNull(timeout);
        idle(2500);assertFalse((boolean)get("scanning"));assertNull(get("scanTimeout"));
        assertFalse(wake.isHeld());
        assertFalse(((Handler)get("handler")).hasCallbacks(timeout));
        active.invoke(collector,true);idle(0);shadowOf(Looper.getMainLooper()).idle();idle(0);assertEquals(2L,get("scanStarts"));
        assertSame(wake,get("scanWake"));assertTrue(wake.isHeld());
        idle(2500);
        assertFalse(wake.isHeld());
    }
    @Test @Config(shadows=SlowScanner.class)
    public void registrationDelayDoesNotShortenRealCollectionWindow() throws Exception {
        var adapter=context.getSystemService(BluetoothManager.class).getAdapter();shadowOf(adapter).setEnabled(true);
        set("scanner",adapter.getBluetoothLeScanner());assertNotNull(get("scanner"));
        Bundle grant=new Bundle();grant.putBoolean("allowed",true);
        Method start=SystemEnvironment.class.getDeclaredMethod("startGrantedScan",android.bluetooth.BluetoothAdapter.class,Bundle.class);
        start.setAccessible(true);long before=SystemClock.elapsedRealtime();start.invoke(collector,adapter,grant);
        assertTrue(packet().toString(),(boolean)get("scanning"));
        assertEquals(before+1500,get("scanWindowStarted"));assertEquals(before,get("scanStarted"));
        idle(2499);assertTrue((boolean)get("scanning"));
        idle(1);assertFalse((boolean)get("scanning"));assertEquals(2500L,get("scanDurationMs"));
        assertFalse(((android.os.PowerManager.WakeLock)get("scanWake")).isHeld());
    }
    @Test public void wifiAliasesAreMetadataAndCaseVariantsAreOneObservation() throws Exception {
        long now = SystemClock.elapsedRealtime();
        shadowOf(wifi).setScanResults(List.of(wifiResult("12:34:56:78:90:ab", "Office-A", -50, now - 100),
            wifiResult("12:34:56:78:90:AB", "Office-A", -60, now - 200),
            wifiResult("12:34:56:78:90:AC", "<unknown ssid>", -50, now - 100),
            wifiResult("ff:ff:ff:ff:ff:ff", "Not a place", -30, now - 100)));
        collect(); Bundle signals = packet().getBundle("signals"), aliases = packet().getBundle("wifiAliases");
        assertEquals(2L, signals.keySet().stream().filter(k -> k.startsWith("w:")).count());
        assertEquals(-50, signals.getInt("w:12:34:56:78:90:AB"));
        assertEquals("Office-A", aliases.getString("w:12:34:56:78:90:AB"));
        assertFalse(aliases.containsKey("w:12:34:56:78:90:AC"));
        assertTrue(signals.keySet().stream().noneMatch(k -> k.contains("Office-A")));
    }
    @Test public void pollingSameWifiScanDoesNotCreateAnotherMeasurement() throws Exception {
        long now = SystemClock.elapsedRealtime(); android.net.wifi.ScanResult result = wifiResult("12:34:56:78:90:AB", "Office", -55, now - 100);
        shadowOf(wifi).setScanResults(List.of(result)); collect(); String first = measuredSnapshot();
        String feature = measurement("w:12:34:56:78:90:AB"); assertNotNull(feature);
        assertTrue(sampled("w:12:34:56:78:90:AB"));
        long generation = packet().getLong("wifiScanGeneration");
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2)); collect();
        assertEquals(first, measuredSnapshot()); assertEquals(generation, packet().getLong("wifiScanGeneration"));
        assertEquals(feature, measurement("w:12:34:56:78:90:AB"));
        assertTrue(sampled("w:12:34:56:78:90:AB"));
        assertEquals(now - 100, packet().getBundle("signalTimes").getLong("w:12:34:56:78:90:AB"));
        result.timestamp = SystemClock.elapsedRealtime() * 1000; ShadowSystemClock.advanceBy(Duration.ofSeconds(2)); collect();
        assertNotEquals(first, measuredSnapshot()); assertEquals(generation + 1, packet().getLong("wifiScanGeneration"));
        assertNotEquals(feature, measurement("w:12:34:56:78:90:AB"));
        assertTrue(sampled("w:12:34:56:78:90:AB"));
    }
    @Test public void unchangedLiveConnectionRemainsPresentWithoutGainingIndependentSupport() throws Exception {
        connected("12:34:56:78:90:AB", "Office"); collect(); String first = measuredSnapshot();
        String feature = measurement("w:12:34:56:78:90:AB"); assertNotNull(feature);
        assertFalse(sampled("w:12:34:56:78:90:AB"));
        long generation = packet().getLong("wifiConnectionGeneration");
        ShadowSystemClock.advanceBy(Duration.ofMinutes(2)); collect();
        assertEquals(-55, packet().getBundle("signals").getInt("w:12:34:56:78:90:AB"));
        assertEquals(SystemClock.elapsedRealtime(), packet().getBundle("signalTimes").getLong("w:12:34:56:78:90:AB"));
        assertEquals(first, measuredSnapshot()); assertEquals(generation, packet().getLong("wifiConnectionGeneration"));
        assertEquals(feature, measurement("w:12:34:56:78:90:AB"));
        assertFalse(sampled("w:12:34:56:78:90:AB"));
        connected("12:34:56:78:90:AC", "Office"); ShadowSystemClock.advanceBy(Duration.ofSeconds(2)); collect();
        assertNotEquals(first, measuredSnapshot()); assertEquals(generation + 1, packet().getLong("wifiConnectionGeneration"));
        assertFalse(sampled("w:12:34:56:78:90:AC"));
    }
    @Test public void redactedConnectionCannotManufactureAReconnect() throws Exception {
        String mac = "12:34:56:78:90:AB", key = "w:" + mac;
        connected(mac, "Office"); collect(); String first = measurement(key);
        connected("02:00:00:00:00:00", "Office"); refreshWifi();
        assertFalse(packet().getBundle("signals").containsKey(key));
        WifiInfo info = connected(mac, "Office"); refreshWifi();
        assertNotNull(first); assertEquals(first, measurement(key));
        shadowOf(info).setSupplicantState(SupplicantState.DISCONNECTED); refreshWifi();
        connected(mac, "Office"); refreshWifi();
        assertNotEquals(first, measurement(key));
    }
    @Test public void realConnectedApScanRetainsItsMeasurementAlongsideTheHeartbeat() throws Exception {
        String key = "w:12:34:56:78:90:AB";
        connected("12:34:56:78:90:AB", "Office"); collect(); String heartbeat = measurement(key);
        assertFalse(sampled(key));
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2)); long now = SystemClock.elapsedRealtime();
        android.net.wifi.ScanResult scan = wifiResult("12:34:56:78:90:AB", "Office", -78, now - 100);
        shadowOf(wifi).setScanResults(List.of(wifiResult("12:34:56:78:90:AB", "Office", -45, now - 500), scan)); collect();
        Bundle witness = packet().getBundle("wifiScanWitness"); assertNotNull(witness);
        String actual = witness.getString("measurement"); assertNotEquals(heartbeat, actual);
        assertEquals(key, witness.getString("key")); assertFalse(sampled(key));
        assertEquals(heartbeat, measurement(key)); assertEquals(-78, witness.getInt("level"));
        assertEquals(now - 100, witness.getLong("observedAt"));
        assertEquals(now, packet().getLong("wifiConnectionObservedAt"));
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2)); collect();
        assertEquals(actual, packet().getBundle("wifiScanWitness").getString("measurement"));
        assertEquals(-55, packet().getBundle("signals").getInt(key));
        scan.timestamp = SystemClock.elapsedRealtime() * 1000; scan.level = -71;
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2)); collect();
        Bundle next = packet().getBundle("wifiScanWitness"); assertNotEquals(actual, next.getString("measurement"));
        assertEquals(-71, next.getInt("level")); assertEquals(scan.timestamp / 1000, next.getLong("observedAt"));
        ShadowSystemClock.advanceBy(Duration.ofSeconds(31)); collect();
        assertNull(packet().getBundle("wifiScanWitness"));
        assertEquals(heartbeat, measurement(key)); assertEquals(-55, packet().getBundle("signals").getInt(key));
        assertEquals(SystemClock.elapsedRealtime(), packet().getBundle("signalTimes").getLong(key));
        assertFalse(sampled(key));
    }
    @Test public void invalidWifiResultsClearPreviousSampleOriginWithoutMarkingHeartbeat() throws Exception {
        String key = "w:12:34:56:78:90:AB"; long now = SystemClock.elapsedRealtime();
        connected("12:34:56:78:90:AB", "Office");
        shadowOf(wifi).setScanResults(List.of(wifiResult("12:34:56:78:90:AB", "Office", -78, now - 100)));
        collect(); assertNotNull(packet().getBundle("wifiScanWitness")); String heartbeat = measurement(key);
        shadowOf(wifi).setScanResults(List.of(
            wifiResult("12:34:56:78:90:AB", "Office", -78, now + 1000),
            wifiResult("12:34:56:78:90:AB", "Office", -78, now - 30000),
            wifiResult("12:34:56:78:90:AC", "Other", -60, 0),
            wifiResult("12:34:56:78:90:AD", "Other", -96, now - 100),
            wifiResult("FF:FF:FF:FF:FF:FF", "Other", -60, now - 100)));
        refreshWifi();
        assertFalse(sampled(key)); assertNull(packet().getBundle("wifiScanWitness"));
        assertEquals(heartbeat, measurement(key)); assertTrue(measurement(key).contains(":connection:"));
        assertEquals(-55, packet().getBundle("signals").getInt(key));
        assertEquals(now, packet().getBundle("signalTimes").getLong(key));
        shadowOf(wifi).setScanResults(List.of()); refreshWifi();
        assertFalse(sampled(key));
        wifi.setWifiEnabled(false); refreshWifi();
        assertFalse(sampled(key)); assertFalse(packet().getBundle("signals").containsKey(key));
        assertFalse(packet().getBundle("signalMeasurements").containsKey(key));
    }
    @Test public void connectedApScanSurvivesResultLimitAndKeepsItsMeasuredRssi() throws Exception {
        String key = "w:12:34:56:78:90:FE"; connected("12:34:56:78:90:FE", "Office");
        long now = SystemClock.elapsedRealtime(); List<android.net.wifi.ScanResult> results = new ArrayList<>();
        for (int i = 0; i < 70; i++) results.add(wifiResult(String.format(java.util.Locale.ROOT, "12:34:56:78:91:%02X", i), "Other", -40, now - 100));
        results.add(wifiResult("12:34:56:78:90:FE", "Office", -90, now - 50));
        shadowOf(wifi).setScanResults(results); collect();
        Bundle witness = packet().getBundle("wifiScanWitness"); assertNotNull(witness);
        assertEquals(key, witness.getString("key")); assertEquals(-90, witness.getInt("level"));
        assertEquals(now - 50, witness.getLong("observedAt")); assertTrue(witness.getString("measurement").contains(":wifi:"));
        assertEquals(32L, packet().getBundle("signals").keySet().stream().filter(k -> k.startsWith("w:")).count());
    }
    @Test public void anotherWifiResultCannotRenewAnUnchangedApMeasurement() throws Exception {
        long now = SystemClock.elapsedRealtime(); String firstKey = "w:12:34:56:78:90:AB", secondKey = "w:12:34:56:78:90:AC";
        android.net.wifi.ScanResult first = wifiResult("12:34:56:78:90:AB", "Office", -55, now - 200);
        android.net.wifi.ScanResult second = wifiResult("12:34:56:78:90:AC", "Office", -60, now - 100);
        shadowOf(wifi).setScanResults(List.of(first, second)); collect();
        String firstId = measurement(firstKey), secondId = measurement(secondKey), envelope = measuredSnapshot();
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2)); second.timestamp = SystemClock.elapsedRealtime() * 1000; collect();
        assertNotEquals(envelope, measuredSnapshot());
        assertEquals(firstId, measurement(firstKey)); assertNotEquals(secondId, measurement(secondKey));
        assertEquals(now - 200, packet().getBundle("signalTimes").getLong(firstKey));
    }
    private byte[] beacon() {
        byte[] data = new byte[23]; data[0] = 2; data[1] = 0x15;
        for (int i = 2; i < 18; i++) data[i] = (byte) i;
        data[19] = 7; data[21] = 9; data[22] = -59; return data;
    }
    private ScanRecord record(byte[] bytes) throws Exception {
        Method method = ScanRecord.class.getDeclaredMethod("parseFromBytes", byte[].class); method.setAccessible(true);
        return (ScanRecord) method.invoke(null, (Object) bytes);
    }
    private ScanRecord beaconRecord(byte[] data) throws Exception {
        byte[] bytes = new byte[data.length + 4]; bytes[0] = (byte) (data.length + 3); bytes[1] = (byte) 0xff; bytes[2] = 0x4c;
        System.arraycopy(data, 0, bytes, 4, data.length); return record(bytes);
    }
    private ScanResult ble(String address, ScanRecord record, int rssi, long at) {
        BluetoothDevice device = context.getSystemService(BluetoothManager.class).getAdapter().getRemoteDevice(address);
        return new ScanResult(device, record, rssi, at * 1000000);
    }
    @Test public void scanFailureKeepsLatestRealResultAndCancelsQueuedFlush() throws Exception {
        collect();long now=SystemClock.elapsedRealtime();set("scanning",true);set("scanStarted",now-1000);
        ScanCallback callback=(ScanCallback)get("callback");
        callback.onScanResult(1,ble("12:34:56:78:90:AB",null,-55,now));
        Runnable flush=(Runnable)get("bleFlushTask");assertNotNull(flush);
        callback.onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR);idle(0);
        assertFalse((boolean)get("scanning"));
        assertFalse(((Handler)get("handler")).hasCallbacks(flush));assertNull(get("bleFlushTask"));
        assertEquals(-55,packet().getBundle("signals").getInt("b:12:34:56:78:90:AB"));
        assertEquals(now,packet().getBundle("signalTimes").getLong("b:12:34:56:78:90:AB"));
        callback.onScanResult(1,ble("12:34:56:78:90:AC",null,-50,now));idle(75);
        assertFalse(packet().getBundle("signals").containsKey("b:12:34:56:78:90:AC"));
    }
    @Test public void oneAddressChangingBeaconCannotRemoveAnotherAddressesRetainedMeasurement() throws Exception {
        long now = SystemClock.elapsedRealtime(); set("scanning", true); set("scanStarted", now - 1000);
        ScanCallback callback = (ScanCallback) get("callback");
        String a = "12:34:56:78:90:AB", b = "C1:22:33:44:55:66";
        byte[] first = beacon(), second = first.clone();
        second[21]++;
        callback.onScanResult(1, ble(a, beaconRecord(first), -66, now - 30));
        callback.onScanResult(1, ble(b, beaconRecord(first), -51, now - 20));
        callback.onScanResult(1, ble(a, beaconRecord(second), -60, now - 10)); idle(75);
        String previous = RadioIdentity.bleKey(b, first, null), next = RadioIdentity.bleKey(a, second, null);
        Bundle packet = packet();
        assertEquals(Set.of(previous, next), packet.getBundle("signals").keySet());
        assertEquals(-51, packet.getBundle("signals").getInt(previous));
        assertEquals(now - 20, packet.getBundle("signalTimes").getLong(previous));
        assertEquals(b, packet.getBundle("signalDetails").getBundle(previous).getString("address"));
        assertEquals(previous, packet.getBundle("bleAliases").getString("b:" + b));
        assertEquals(next, packet.getBundle("bleAliases").getString("b:" + a));
    }

    @Test public void beaconAndItsMacAreNotDoubleCountedAndRotatingMacKeepsIdentity() throws Exception {
        long now = SystemClock.elapsedRealtime(); set("scanning", true); set("scanStarted", now - 1000);
        ScanCallback callback = (ScanCallback) get("callback"); byte[] data = beacon();
        callback.onScanResult(1, ble("12:34:56:78:90:AB", null, -60, now - 500));
        callback.onScanResult(1, ble("12:34:56:78:90:AB", beaconRecord(data), -55, now - 400));
        callback.onScanResult(1, ble("12:34:56:78:90:AB", null, -54, now - 300));
        callback.onScanResult(1, ble("C1:22:33:44:55:66", beaconRecord(data), -53, now - 200)); idle(75);
        String stable = RadioIdentity.bleKey("12:34:56:78:90:AB", data, null);
        assertEquals(Set.of(stable), packet().getBundle("signals").keySet());
        assertEquals(stable, packet().getBundle("bleAliases").getString("b:12:34:56:78:90:AB"));
        assertEquals(stable, packet().getBundle("bleAliases").getString("b:C1:22:33:44:55:66"));
        assertEquals(Set.of(stable), packet().getBundle("signalMeasurements").keySet()); assertNotNull(measurement(stable));
        assertEquals(Set.of(stable), packet().getBundle("sampledSignals").keySet()); assertTrue(sampled(stable));
        assertEquals(1, packet().getLong("bleScanGeneration")); String id = measuredSnapshot();
        callback.onScanResult(1, ble("C1:22:33:44:55:66", beaconRecord(data), -90, now - 600)); idle(75);
        assertEquals(-53, packet().getBundle("signals").getInt(stable)); assertEquals(id, measuredSnapshot());
    }
    @Test public void advertisementFiltersAreReusedUntilBondedAddressesChange() throws Exception {
        var read = SystemEnvironment.class.getDeclaredMethod("currentAdvertisementFilters"); read.setAccessible(true);
        var setAddresses = SystemEnvironment.class.getDeclaredMethod("setBondedFilterAddresses", List.class);
        setAddresses.setAccessible(true);
        String address = "12:34:56:78:90:AB";
        var initial = (List<?>)read.invoke(collector);
        setAddresses.invoke(collector, List.of(address));
        var withAddress = (List<?>)read.invoke(collector); assertEquals(initial.size() + 1, withAddress.size());
        setAddresses.invoke(collector, List.of(address)); assertSame(withAddress, read.invoke(collector));
        setAddresses.invoke(collector, List.of()); assertEquals(initial, read.invoke(collector));
    }
    @Test public void genericServiceUuidAndBatchCallbacksRetainDistinctMacIdentities() throws Exception {
        long now = SystemClock.elapsedRealtime(); set("scanning", true); set("scanStarted", now - 1000);
        ScanRecord generic = record(new byte[]{3, 3, (byte) 0xaa, (byte) 0xfe});
        ((ScanCallback) get("callback")).onBatchScanResults(List.of(ble("12:34:56:78:90:AB", generic, -55, now - 200),
            ble("C1:22:33:44:55:66", generic, -60, now - 100))); idle(75);
        assertEquals(Set.of("b:12:34:56:78:90:AB", "b:C1:22:33:44:55:66"), packet().getBundle("signals").keySet());
        assertTrue(packet().getBundle("bleAliases").isEmpty());
        assertEquals(1, packet().getLong("bleScanGeneration"));
    }
    @Test public void delayedBatchIncludesOnlyAdvertisementsMeasuredWithinWindow() throws Exception {
        long now = SystemClock.elapsedRealtime();
        set("scanning", true); set("scanStarted", now - 4000); set("scanWindowStarted", now - 3000);
        ((ScanCallback)get("callback")).onBatchScanResults(List.of(
                ble("12:34:56:78:90:AB", null, -55, now - 501),
                ble("C1:22:33:44:55:66", null, -60, now - 500),
                ble("12:34:56:78:90:AB", null, -65, now)));
        idle(75);
        assertEquals(Set.of("b:12:34:56:78:90:AB"), packet().getBundle("signals").keySet());
        assertEquals(-55, packet().getBundle("signals").getInt("b:12:34:56:78:90:AB"));
        assertEquals(now - 501, packet().getBundle("signalTimes").getLong("b:12:34:56:78:90:AB"));
    }
    @Test public void pendingBleResultCannotRelabelAnOldPacketBeforeMerge() throws Exception {
        collect(); String previous = measuredSnapshot();
        long now = SystemClock.elapsedRealtime(); set("scanning", true); set("scanStarted", now - 1000);
        ((ScanCallback) get("callback")).onScanResult(1, ble("12:34:56:78:90:AB", null, -55, now));
        Method push = SystemEnvironment.class.getDeclaredMethod("push", Bundle.class); push.setAccessible(true); push.invoke(collector, packet());
        assertEquals(previous, measuredSnapshot());
        assertFalse(packet().getBundle("signals").containsKey("b:12:34:56:78:90:AB"));
        idle(75);
        assertNotEquals(previous, measuredSnapshot());
        assertEquals(-55, packet().getBundle("signals").getInt("b:12:34:56:78:90:AB"));
    }
    @Test public void newBleResultCannotRenewCachedWifiMeasurement() throws Exception {
        long now = SystemClock.elapsedRealtime(); String wifiKey = "w:12:34:56:78:90:AB", bleKey = "b:C1:22:33:44:55:66";
        shadowOf(wifi).setScanResults(List.of(wifiResult("12:34:56:78:90:AB", "Office", -55, now - 100))); collect();
        String wifiId = measurement(wifiKey), envelope = measuredSnapshot();
        assertTrue(sampled(wifiKey));
        set("scanning", true); set("scanStarted", now - 1000);
        ((ScanCallback) get("callback")).onScanResult(1, ble("C1:22:33:44:55:66", null, -60, now)); idle(75);
        assertNotEquals(envelope, measuredSnapshot()); assertEquals(wifiId, measurement(wifiKey));
        assertEquals(now - 100, packet().getBundle("signalTimes").getLong(wifiKey)); assertNotNull(measurement(bleKey));
        assertTrue(sampled(wifiKey)); assertTrue(sampled(bleKey));
    }
    @Test public void newWifiResultCannotRenewCachedBleMeasurement() throws Exception {
        context.getSystemService(BluetoothManager.class).getAdapter().enable();
        long now = SystemClock.elapsedRealtime(); String bleKey = "b:C1:22:33:44:55:66";
        ((RadioCache) get("bleCache")).put(Map.of(bleKey, -60), Map.of(bleKey, now - 500)); collect();
        String bleId = measurement(bleKey), envelope = measuredSnapshot(); assertNotNull(bleId);
        assertTrue(sampled(bleKey));
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2));
        shadowOf(wifi).setScanResults(List.of(wifiResult("12:34:56:78:90:AB", "Office", -55, SystemClock.elapsedRealtime() - 100))); collect();
        assertNotEquals(envelope, measuredSnapshot()); assertEquals(bleId, measurement(bleKey));
        assertEquals(now - 500, packet().getBundle("signalTimes").getLong(bleKey));
        assertTrue(sampled(bleKey)); assertTrue(sampled("w:12:34:56:78:90:AB"));
    }
    @Test public void cachedBlePacketKeepsOnlyFreshItemsAndTheirOwnTimes() throws Exception {
        context.getSystemService(BluetoothManager.class).getAdapter().enable();
        long now = SystemClock.elapsedRealtime();
        ((RadioCache) get("bleCache")).put(Map.of("b:old", -50, "b:new", -60), Map.of("b:old", now - 30000, "b:new", now - 500));
        collect(); assertFalse(packet().getBundle("signals").containsKey("b:old"));
        assertEquals(-60, packet().getBundle("signals").getInt("b:new"));
        assertEquals(now - 500, packet().getBundle("signalTimes").getLong("b:new"));
        assertFalse(packet().getBundle("signalMeasurements").containsKey("b:old"));
        assertFalse(sampled("b:old")); assertTrue(sampled("b:new"));
        String feature = measurement("b:new"); assertNotNull(feature);
        String first = measuredSnapshot(); ShadowSystemClock.advanceBy(Duration.ofSeconds(2)); collect();
        assertEquals(first, measuredSnapshot());
        assertEquals(now - 500, packet().getBundle("signalTimes").getLong("b:new"));
        assertEquals(feature, measurement("b:new"));
        assertTrue(sampled("b:new"));
    }
}
