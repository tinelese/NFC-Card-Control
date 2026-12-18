package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.telephony.CellInfo;
import android.telephony.TelephonyCallback;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.FrameworkResultReceiver;
import io.github.tinelese.nfccardcontrol.core.RadioAcquisition;
import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowSystemClock;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Exercise collector callbacks through the provider's actual request reply and peek boundary. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = {FrameworkResultReceiver.class, CellTestSubscriptions.class})
public class RadioFreshness092Test {
    private static final String WIFI = "w:12:34:56:78:90:AB";
    private static final String CELL = "t:lte:460:00:1:1234";
    private Context context;
    private EnvironmentProvider provider;
    private SystemEnvironment collector;
    private TelephonyCallback.CellInfoListener listener;

    private Object get(String name) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name);
        field.setAccessible(true); return field.get(collector);
    }
    private void set(String name, Object value) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name);
        field.setAccessible(true); field.set(collector, value);
    }
    private void idle() throws Exception {
        shadowOf(((Handler) get("handler")).getLooper()).idle();
        shadowOf(Looper.getMainLooper()).idle();
    }
    private Bundle peek() { return provider.call("peek", null, null); }
    private void deliver(List<CellInfo> cells) throws Exception {
        listener.onCellInfoChanged(cells); idle();
    }
    private Object component(Object captured, String name) throws Exception {
        Method accessor = captured.getClass().getDeclaredMethod(name);
        accessor.setAccessible(true); return accessor.invoke(captured);
    }
    @SuppressWarnings("unchecked")
    private void assertOnlyFreshCellReachesModel(Bundle data, long cutoff, long observed) throws Exception {
        WalletRuntime wallet = new WalletRuntime(getClass().getClassLoader());
        try {
            SmartCoordinator smart = wallet.smart;
            Field salt = SmartCoordinator.class.getDeclaredField("salt");
            salt.setAccessible(true); salt.set(smart, new byte[32]);
            Method capture = SmartCoordinator.class.getDeclaredMethod("capturePacket", Bundle.class, Set.class, long.class);
            capture.setAccessible(true);
            Object captured = capture.invoke(smart, data, Set.of(), cutoff);
            Method key = SmartCoordinator.class.getDeclaredMethod("radioKey", String.class);
            key.setAccessible(true);
            String cellKey = (String) key.invoke(smart, CELL), wifiKey = (String) key.invoke(smart, WIFI);
            SmartEngine.Frame frame = (SmartEngine.Frame) component(captured, "frame");
            Map<String,String> measurements = (Map<String,String>) component(captured, "measurements");
            Map<String,String> boundaries = (Map<String,String>) component(captured, "boundaryMeasurements");
            Map<String,Map<String,String>> details = (Map<String,Map<String,String>>) component(captured, "rawDetails");
            assertEquals(Set.of(cellKey), frame.signals().keySet());
            assertEquals(Integer.valueOf(-95), frame.signals().get(cellKey));
            assertEquals(Long.valueOf(observed), frame.observed().get(cellKey));
            assertFalse(frame.observed().containsKey(wifiKey));
            assertEquals(Set.of(cellKey), measurements.keySet());
            assertFalse(measurements.get(cellKey).isEmpty());
            assertTrue("The expired Wi-Fi scan cannot become an independent boundary sample", boundaries.isEmpty());
            assertEquals(Set.of(cellKey, RadioAcquisition.RAW_KEY), details.keySet());
            assertEquals("1234", details.get(cellKey).get("cellId"));
            assertEquals("LTE", details.get(cellKey).get("networkType"));
        } finally { wallet.clear(); }
    }
    @Before public void setup() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(300));
        context = RuntimeEnvironment.getApplication();
        var phone = CellTestSubscriptions.activateSingle(context);
        ShadowBinder.setCallingUid(android.os.Process.myUid());
        provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        // The production request targets the system process. Wire its real transported
        // receiver into this in-process collector without replacing provider.receive().
        provider.call("request", null, new Bundle());
        var broadcasts = shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents();
        ResultReceiver reply = broadcasts.get(broadcasts.size() - 1).getParcelableExtra("reply", ResultReceiver.class);
        assertNotNull(reply);
        collector = new SystemEnvironment(context); set("reply", reply);
        shadowOf(((Handler) get("handler")).getLooper()).pause();
        Method monitor = SystemEnvironment.class.getDeclaredMethod("monitorCells");
        monitor.setAccessible(true); monitor.invoke(collector); idle();
        listener = CellTestSubscriptions.listener(phone);
        WifiManager wifi = context.getSystemService(WifiManager.class);
        wifi.setWifiEnabled(true);
        android.net.wifi.ScanResult observation = new android.net.wifi.ScanResult();
        observation.BSSID = "12:34:56:78:90:AB"; observation.SSID = "Original AP";
        observation.level = -55; observation.frequency = 2412;
        observation.timestamp = (SystemClock.elapsedRealtime() - 100) * 1000;
        shadowOf(wifi).setScanResults(List.of(observation)); idle();
        Method collect = SystemEnvironment.class.getDeclaredMethod("collect", boolean.class);
        collect.setAccessible(true); set("lastRequest", -1L); collect.invoke(collector, false); idle();
        assertTrue(peek().getBundle("signals").containsKey(WIFI));
    }
    @After public void cleanup() {
        if (collector != null) assertTrue(collector.retire());
    }

    @Test public void freshCellsRemainReadableAfterOldEnvelopeExpiresWithoutRenewingWifi() throws Exception {
        Bundle original = peek();
        long passiveReads = (long) get("passiveReads");
        long captured = original.getLong("capturedAt"), wifiAt = original.getBundle("signalTimes").getLong(WIFI);
        String wifiMeasurement = original.getBundle("signalMeasurements").getString(WIFI);
        Bundle wifiDetails = original.getBundle("signalDetails").getBundle(WIFI);
        ShadowSystemClock.advanceBy(Duration.ofMillis(90001));
        assertFalse(peek().containsKey("signals"));
        long received = SystemClock.elapsedRealtime(), observed = received - 250;
        deliver(List.of(CellCallbackFlowTest.cell(observed, 1234, -95)));

        Bundle current = peek();
        assertNotNull(current.getBundle("signals"));
        assertEquals(received, current.getLong("at"));
        assertEquals(captured, current.getLong("capturedAt"));
        assertEquals(-95, current.getBundle("signals").getInt(CELL));
        assertEquals(observed, current.getBundle("signalTimes").getLong(CELL));
        assertEquals(observed, current.getBundle("signalDetails").getBundle(CELL).getLong("sampledElapsed"));
        assertEquals(current.getBundle("signalMeasurements").getString(CELL),
            current.getBundle("signalDetails").getBundle(CELL).getString("measurementId"));
        assertEquals(wifiAt, current.getBundle("signalTimes").getLong(WIFI));
        assertEquals(wifiMeasurement, current.getBundle("signalMeasurements").getString(WIFI));
        Bundle retainedWifi = current.getBundle("signalDetails").getBundle(WIFI);
        assertEquals(wifiDetails.getLong("sampledElapsed"), retainedWifi.getLong("sampledElapsed"));
        assertEquals(wifiDetails.getString("measurementId"), retainedWifi.getString("measurementId"));
        assertEquals("Original AP", retainedWifi.getString("ssid"));
        Bundle query = new Bundle(); query.putLong("cutoff", received);
        assertEquals(observed, provider.call("before", null, query).getBundle("signalTimes").getLong(CELL));
        // Follow the real consumer path: a fresh envelope admits the cell, while
        // per-feature expiry still removes the old AP, SSID alias and measurement.
        assertOnlyFreshCellReachesModel(current, received, observed);
        assertEquals(wifiAt, current.getBundle("signalTimes").getLong(WIFI));
        assertEquals(wifiAt, retainedWifi.getLong("sampledElapsed"));
        assertEquals(observed, current.getBundle("signalDetails").getBundle(CELL).getLong("sampledElapsed"));
        assertEquals(passiveReads, get("passiveReads"));
        assertEquals(0L, get("scanStarts"));
    }

    @Test public void callbackEnvelopeDoesNotExtendTheCellsOriginalMeasurementLifetime() throws Exception {
        long observed = SystemClock.elapsedRealtime() - 119500;
        List<CellInfo> cells = List.of(CellCallbackFlowTest.cell(observed, 1234, -100));
        deliver(cells);
        assertEquals(observed, peek().getBundle("signalTimes").getLong(CELL));
        ShadowSystemClock.advanceBy(Duration.ofMillis(501));
        deliver(cells);

        Bundle current = peek();
        assertEquals(SystemClock.elapsedRealtime(), current.getLong("at"));
        assertFalse(current.getBundle("signals").containsKey(CELL));
        assertFalse(current.getBundle("signalTimes").containsKey(CELL));
        assertFalse(current.getBundle("signalMeasurements").containsKey(CELL));
        assertFalse(current.getBundle("signalDetails").containsKey(CELL));
        assertEquals(1, current.getInt("cellStale"));
        assertEquals(0, current.getInt("cellCount"));
    }
}
