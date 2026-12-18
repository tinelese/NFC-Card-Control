package io.github.tinelese.nfccardcontrol.hook;

import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.*;
import android.net.wifi.WifiManager;
import android.os.*;
import java.lang.reflect.*;
import java.time.Duration;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class Wireless068FlowTest {
    SystemEnvironment collector; Context context;
    Object get(String name)throws Exception { Field f=SystemEnvironment.class.getDeclaredField(name);f.setAccessible(true);return f.get(collector); }
    void set(String name,Object value)throws Exception { Field f=SystemEnvironment.class.getDeclaredField(name);f.setAccessible(true);f.set(collector,value); }
    void invoke(String name)throws Exception { Method m=SystemEnvironment.class.getDeclaredMethod(name);m.setAccessible(true);m.invoke(collector); }
    void idle(long ms)throws Exception { shadowOf(((Handler)get("handler")).getLooper()).idleFor(Duration.ofMillis(ms)); }
    @Before public void setup()throws Exception {
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(200));
        context=RuntimeEnvironment.getApplication();collector=new SystemEnvironment(context);
        set("reply",new ResultReceiver(new Handler(Looper.getMainLooper())));
        Method callbackFactory=SystemEnvironment.class.getDeclaredMethod("scanCallback",long.class);
        callbackFactory.setAccessible(true);set("callback",callbackFactory.invoke(collector,0L));
    }
    @After public void cleanup()throws Exception { set("scanning",false);set("budgetPending",false);assertTrue(collector.retire()); }
    private Bundle base() {
        Bundle packet=new Bundle(),signals=new Bundle(),times=new Bundle(),measurements=new Bundle();long now=SystemClock.elapsedRealtime();
        signals.putInt("b:existing",-65);times.putLong("b:existing",now-2000);
        measurements.putString("b:existing","ble-cached-measurement");
        packet.putBundle("signals",signals);packet.putBundle("signalTimes",times);packet.putBundle("signalMeasurements",measurements);
        packet.putLong("at",now);return packet;
    }
    @Test public void wifiResultIsConsumedDuringBleWindowAndKeepsIndependentTimes()throws Exception {
        WifiManager wifi=context.getSystemService(WifiManager.class);wifi.setWifiEnabled(true);
        long now=SystemClock.elapsedRealtime();android.net.wifi.ScanResult fresh=new android.net.wifi.ScanResult();
        fresh.BSSID="12:34:56:78:90:ab";fresh.level=-50;fresh.timestamp=(now-500)*1000;
        android.net.wifi.ScanResult old=new android.net.wifi.ScanResult();old.BSSID="12:34:56:78:90:ac";old.level=-40;old.timestamp=(now-31000)*1000;
        shadowOf(wifi).setScanResults(List.of(fresh,old));set("packet",base());set("scanning",true);
        ((BroadcastReceiver)get("passiveReceiver")).onReceive(context,new Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).putExtra(WifiManager.EXTRA_RESULTS_UPDATED,true));idle(0);
        String freshKey="w:12:34:56:78:90:AB",oldKey="w:12:34:56:78:90:AC";
        Bundle packet=(Bundle)get("packet");assertTrue(packet.getBundle("signals").containsKey(freshKey));
        assertFalse("BSSID spelling must not create a second identity",packet.getBundle("signals").containsKey("w:"+fresh.BSSID));
        assertFalse(packet.getBundle("signals").containsKey(oldKey));
        assertEquals(now-500,packet.getBundle("signalTimes").getLong(freshKey));
        assertEquals(now-2000,packet.getBundle("signalTimes").getLong("b:existing"));
        String measurement=packet.getBundle("signalMeasurements").getString(freshKey);
        assertNotNull(measurement);assertFalse(measurement.isEmpty());
        assertEquals("ble-cached-measurement",packet.getBundle("signalMeasurements").getString("b:existing"));
        idle(1000);
        ((BroadcastReceiver)get("passiveReceiver")).onReceive(context,new Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).putExtra(WifiManager.EXTRA_RESULTS_UPDATED,true));idle(0);
        Bundle repeated=(Bundle)get("packet");
        assertEquals(now-500,repeated.getBundle("signalTimes").getLong(freshKey));
        assertEquals(measurement,repeated.getBundle("signalMeasurements").getString(freshKey));
        assertEquals(now-2000,repeated.getBundle("signalTimes").getLong("b:existing"));
        assertEquals("ble-cached-measurement",repeated.getBundle("signalMeasurements").getString("b:existing"));
    }
    @Test public void activeWifiUpdatesAreCoalescedWithoutChangingWifiSwitch()throws Exception {
        WifiManager wifi=context.getSystemService(WifiManager.class);wifi.setWifiEnabled(true);
        invoke("requestWifi");invoke("requestWifi");assertEquals(1L,get("wifiRequests"));assertTrue(wifi.isWifiEnabled());
        set("wifiPending",false);set("wifiRequestAt",-1L);wifi.setWifiEnabled(false);
        invoke("requestWifi");assertEquals(1L,get("wifiRequests"));assertFalse(wifi.isWifiEnabled());
    }
    @Test public void earlyBleResultIsPublishedBeforeWindowEndsWithActualTimestamp()throws Exception {
        long now=SystemClock.elapsedRealtime();Bundle packet=base();
        packet.getBundle("signals").putInt("w:old",-50);packet.getBundle("signalTimes").putLong("w:old",now-15000);
        set("packet",packet);set("scanning",true);set("scanStarted",now-500);
        BluetoothDevice device=context.getSystemService(BluetoothManager.class).getAdapter().getRemoteDevice("12:34:56:78:90:AB");
        ((ScanCallback)get("callback")).onScanResult(1,new ScanResult(device,null,-55,now*1000000));idle(75);
        Bundle after=(Bundle)get("packet");assertEquals(-55,after.getBundle("signals").getInt("b:12:34:56:78:90:AB"));
        assertEquals(now,after.getBundle("signalTimes").getLong("b:12:34:56:78:90:AB"));
        assertEquals(now-15000,after.getBundle("signalTimes").getLong("w:old"));assertTrue((Boolean)get("scanning"));
    }
    @Test public void clearInvalidatesPendingWifiAndBleCallbacks()throws Exception {
        WifiManager wifi=context.getSystemService(WifiManager.class);wifi.setWifiEnabled(true);invoke("requestWifi");
        ((BroadcastReceiver)get("receiver")).onReceive(context,new Intent(io.github.tinelese.nfccardcontrol.EnvironmentProvider.REQUEST).putExtra("clear",true));idle(7000);
        assertFalse((Boolean)get("wifiPending"));assertNull(get("reply"));assertTrue(((Bundle)get("packet")).isEmpty());
    }
}
