package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.os.*;
import io.github.tinelese.nfccardcontrol.core.RadioCache;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import java.lang.reflect.*;
import java.util.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class SystemPowerFlowTest {
    private SystemEnvironment collector;
    private CountingContext context;
    private static class CountingContext extends ContextWrapper {
        int lookups;
        CountingContext(Context base) { super(base); }
        @Override public Object getSystemService(String name) { lookups++; return null; }
    }
    @Before public void setup() {
        context = new CountingContext(RuntimeEnvironment.getApplication());
        collector = new SystemEnvironment(context);
    }
    @After public void cleanup() { assertTrue(collector.retire()); }
    private Object get(String name) throws Exception {
        Field f = SystemEnvironment.class.getDeclaredField(name); f.setAccessible(true); return f.get(collector);
    }
    private void set(String name, Object value) throws Exception {
        Field f = SystemEnvironment.class.getDeclaredField(name); f.setAccessible(true); f.set(collector, value);
    }
    private void collect(boolean active) throws Exception {
        Method m = SystemEnvironment.class.getDeclaredMethod("collect", boolean.class); m.setAccessible(true); m.invoke(collector, active);
    }
    private void discardReply() throws Exception { set("reply", new ResultReceiver(new Handler(Looper.getMainLooper()))); }
    @Test public void absentBluetoothDoesNotAskForOrSpendScanBudget() throws Exception {
        discardReply(); set("budgetProtocol", 2);
        int[] requests = {0};
        set("budget", new ResultReceiver(new Handler(Looper.getMainLooper())) {
            @Override protected void onReceiveResult(int code, Bundle data) { requests[0]++; }
        });
        collect(true); shadowOf(Looper.getMainLooper()).idle();
        assertEquals(0, requests[0]); assertEquals(0L, get("scanStarts"));
        assertEquals("蓝牙未开启或不可用", ((Bundle) get("packet")).getString("scanStatus"));
    }
    @Test public void repeatedPassiveReadsReusePacketWithoutTouchingServicesAgain() throws Exception {
        discardReply(); collect(false);
        int before = context.lookups;
        for (int i = 0; i < 50; i++) collect(false);
        assertEquals(before, context.lookups); assertEquals(1L, get("passiveReads")); assertEquals(50L, get("sensorCacheHits"));
    }
    @Test public void bluetoothUnavailableKeepsMeasuredBeaconsUntilTheirOriginalExpiry() throws Exception {
        discardReply();
        RadioCache cache = (RadioCache) get("bleCache");
        long observed = SystemClock.elapsedRealtime();
        cache.put(Map.of("b:old", -50), Map.of("b:old", observed));
        collect(false);
        Bundle packet = (Bundle) get("packet");
        assertEquals(-50, packet.getBundle("signals").getInt("b:old"));
        assertEquals(observed, packet.getBundle("signalTimes").getLong("b:old"));
        assertFalse(packet.containsKey("bluetoothEnabled")); assertEquals("服务不可用", packet.getString("btError"));
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(30000));
        collect(false);
        assertFalse(((Bundle) get("packet")).getBundle("signals").containsKey("b:old"));
        assertTrue(cache.get(SystemClock.elapsedRealtime(), true).isEmpty());
    }
    @Test public void activeRequestImmediatelyAfterClearRebuildsBaseObservation() throws Exception {
        discardReply(); collect(false);
        BroadcastReceiver receiver = (BroadcastReceiver) get("receiver");
        receiver.onReceive(context, new Intent(io.github.tinelese.nfccardcontrol.EnvironmentProvider.REQUEST).putExtra("clear", true));
        shadowOf(((Handler) get("handler")).getLooper()).idle();
        discardReply(); collect(true);
        Bundle packet = (Bundle) get("packet");
        assertEquals(2L, get("passiveReads"));
        assertTrue(packet.containsKey("capturedAt")); assertNotNull(packet.getBundle("signals"));
        assertEquals("蓝牙未开启或不可用", packet.getString("scanStatus"));
    }
    @Test public void passiveWorkQueuedAfterClearCannotResurrectObservation() throws Exception {
        discardReply(); collect(false); int before=context.lookups;
        ((BroadcastReceiver)get("receiver")).onReceive(context,
            new Intent(io.github.tinelese.nfccardcontrol.EnvironmentProvider.REQUEST).putExtra("clear",true));
        ((BroadcastReceiver)get("passiveReceiver")).onReceive(context,
            new Intent(android.net.wifi.WifiManager.NETWORK_STATE_CHANGED_ACTION));
        shadowOf(((Handler)get("handler")).getLooper()).idle();
        assertEquals(before,context.lookups); assertTrue(((Bundle)get("packet")).isEmpty());
    }
}
