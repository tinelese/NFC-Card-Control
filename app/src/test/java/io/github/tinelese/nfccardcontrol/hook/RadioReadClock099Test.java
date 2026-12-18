package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.telephony.CellInfo;
import android.telephony.CellInfoLte;
import android.telephony.TelephonyManager;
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
import org.robolectric.shadows.CellIdentityLteBuilder;
import org.robolectric.shadows.CellInfoLteBuilder;
import org.robolectric.shadows.CellSignalStrengthLteBuilder;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.shadows.ShadowTelephonyManager;
import org.robolectric.shadows.ShadowWifiManager;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** The radio service can measure a row while the Binder read is in progress. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = {RadioReadClock099Test.AdvancingWifi.class,
    RadioReadClock099Test.AdvancingPhone.class, io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class})
public class RadioReadClock099Test {
    @Implements(WifiManager.class)
    public static class AdvancingWifi extends ShadowWifiManager {
        long delay;
        List<android.net.wifi.ScanResult> results = List.of();
        @Override @Implementation protected List<android.net.wifi.ScanResult> getScanResults() {
            long elapsed = delay; delay = 0; ShadowSystemClock.advanceBy(Duration.ofMillis(elapsed)); return results;
        }
    }
    @Implements(TelephonyManager.class)
    public static class AdvancingPhone extends ShadowTelephonyManager {
        long delay;
        List<CellInfo> cells = List.of();
        @Override @Implementation protected List<CellInfo> getAllCellInfo() {
            long elapsed = delay; delay = 0; ShadowSystemClock.advanceBy(Duration.ofMillis(elapsed)); return cells;
        }
    }
    private Context context;
    private SystemEnvironment collector;
    private AdvancingWifi wifi;
    private AdvancingPhone phone;
    private Object get(String name) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name); field.setAccessible(true); return field.get(collector);
    }
    @Before public void setup() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(200)); context = RuntimeEnvironment.getApplication();
        collector = new SystemEnvironment(context);
        Field reply = SystemEnvironment.class.getDeclaredField("reply"); reply.setAccessible(true); reply.set(collector, new ResultReceiver(null));
        shadowOf(((Handler)get("handler")).getLooper()).pause();
        WifiManager manager = context.getSystemService(WifiManager.class); manager.setWifiEnabled(true); wifi = Shadow.extract(manager);
        phone = Shadow.extract(context.getSystemService(TelephonyManager.class));
    }
    @After public void cleanup() { assertTrue(collector.retire()); }
    private Bundle collect() throws Exception {
        Method method = SystemEnvironment.class.getDeclaredMethod("collect", boolean.class); method.setAccessible(true);
        method.invoke(collector, false); return (Bundle)get("packet");
    }
    private static android.net.wifi.ScanResult ap(long at) {
        android.net.wifi.ScanResult result = new android.net.wifi.ScanResult(); result.BSSID = "12:34:56:78:90:AB";
        result.SSID = "Radio measured during read"; result.timestamp = at * 1000; result.level = -55; return result;
    }
    private static CellInfoLte cell(long at) {
        return CellInfoLteBuilder.newBuilder().setTimeStampNanos(at * 1000000).setRegistered(true)
            .setCellIdentity(CellIdentityLteBuilder.newBuilder().setMcc("460").setMnc("00").setTac(1).setCi(17).build())
            .setCellSignalStrength(CellSignalStrengthLteBuilder.newBuilder().setRsrp(-95).build()).build();
    }
    @Test public void wifiMeasuredDuringBinderReadIsKeptWithItsNativeClock() throws Exception {
        long started = SystemClock.elapsedRealtime(); wifi.delay = 100; wifi.results = List.of(ap(started + 50));
        Bundle packet = collect(); String key = "w:12:34:56:78:90:AB";
        assertTrue(packet.getBundle("signals").containsKey(key));
        assertEquals(started + 50, packet.getBundle("signalTimes").getLong(key));
        assertEquals(started, packet.getLong("capturedAt")); assertEquals(started + 100, packet.getLong("at"));
        assertEquals(started + 50, packet.getBundle("signalDetails").getBundle(key).getLong("sampledElapsed"));
    }
    @Test public void wifiTimestampAfterTheCompletedReadStillRemainsInvalid() throws Exception {
        long started = SystemClock.elapsedRealtime(); wifi.delay = 100; wifi.results = List.of(ap(started + 101));
        Bundle packet = collect(); assertFalse(packet.getBundle("signals").containsKey("w:12:34:56:78:90:AB"));
    }
    @Test public void cellMeasuredDuringGlobalBinderReadIsKeptWithItsNativeClock() throws Exception {
        long started = SystemClock.elapsedRealtime(); phone.delay = 100; phone.cells = List.of(cell(started + 50));
        Bundle packet = collect(); String key = "t:lte:460:00:1:17";
        assertEquals(1, packet.getInt("cellCount")); assertEquals(0, packet.getInt("cellStale"));
        assertEquals(started + 50, packet.getBundle("signalTimes").getLong(key));
        assertEquals(started + 50, packet.getBundle("signalDetails").getBundle(key).getLong("sampledElapsed"));
        assertEquals(started + 100, packet.getLong("at"));
    }
    @Test public void standaloneCellReadAlsoUsesTheCompletedBinderReadClock() {
        long started = SystemClock.elapsedRealtime(); phone.delay = 100; phone.cells = List.of(cell(started + 50));
        Bundle signals = new Bundle(), times = new Bundle(), diagnostics = new Bundle();
        CellEnvironment.read(context, signals, times, diagnostics, started);
        assertEquals(1, diagnostics.getInt("cellCount")); assertEquals(started + 50, times.getLong("t:lte:460:00:1:17"));
    }
}
