package io.github.tinelese.nfccardcontrol.hook;

import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.*;
import android.net.wifi.WifiManager;
import android.os.*;
import java.lang.reflect.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Real scanner start/stop boundaries and native result sets, without an Activity. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class RadioWorkOwnershipTest {
    private SystemEnvironment collector;private Context context;private WifiManager wifi;
    private final AtomicInteger deliveries=new AtomicInteger();
    private Object get(String key)throws Exception {Field f=SystemEnvironment.class.getDeclaredField(key);f.setAccessible(true);return f.get(collector);}
    private void set(String key,Object value)throws Exception {Field f=SystemEnvironment.class.getDeclaredField(key);f.setAccessible(true);f.set(collector,value);}
    private void invoke(String name)throws Exception {Method m=SystemEnvironment.class.getDeclaredMethod(name);m.setAccessible(true);m.invoke(collector);}
    private void idle(long ms)throws Exception {shadowOf(((Handler)get("handler")).getLooper()).idleFor(Duration.ofMillis(ms));}
    private Bundle packet()throws Exception{return (Bundle)get("packet");}
    @Before public void setup()throws Exception {
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(200));context=RuntimeEnvironment.getApplication();
        collector=new SystemEnvironment(context);set("reply",new ResultReceiver(null){
            @Override protected void onReceiveResult(int code,Bundle data){deliveries.incrementAndGet();}
        });
        wifi=context.getSystemService(WifiManager.class);wifi.setWifiEnabled(true);shadowOf(wifi).setScanResults(List.of());
        collect();
    }
    @After public void cleanup()throws Exception {invoke("stopScan");set("budgetPending",false);assertTrue(collector.retire());}
    private void collect()throws Exception {
        set("lastRequest",-1L);Method m=SystemEnvironment.class.getDeclaredMethod("collect",boolean.class);m.setAccessible(true);m.invoke(collector,false);
    }
    private ScanCallback start()throws Exception {
        var adapter=context.getSystemService(BluetoothManager.class).getAdapter();shadowOf(adapter).setEnabled(true);
        set("scanner",adapter.getBluetoothLeScanner());Bundle grant=new Bundle();grant.putBoolean("allowed",true);
        Method m=SystemEnvironment.class.getDeclaredMethod("startGrantedScan",BluetoothAdapter.class,Bundle.class);
        m.setAccessible(true);m.invoke(collector,adapter,grant);assertTrue((boolean)get("scanning"));return (ScanCallback)get("callback");
    }
    private android.bluetooth.le.ScanResult ble(int rssi,long at){
        var device=context.getSystemService(BluetoothManager.class).getAdapter().getRemoteDevice("12:34:56:78:90:AB");
        return new android.bluetooth.le.ScanResult(device,null,rssi,at*1000000);
    }
    @Test public void lateFailureAndResultFromPreviousScanCannotStopOrPolluteNewScan()throws Exception {
        ScanCallback old=start();idle(2500);assertFalse((boolean)get("scanning"));ScanCallback current=start();
        old.onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR);
        old.onScanResult(1,ble(-30,SystemClock.elapsedRealtime()));idle(0);
        assertTrue((boolean)get("scanning"));assertEquals(0L,get("scanFailures"));
        assertFalse(packet().getBundle("signals").containsKey("b:12:34:56:78:90:AB"));
        current.onScanResult(1,ble(-60,SystemClock.elapsedRealtime()));idle(75);
        assertEquals(-60,packet().getBundle("signals").getInt("b:12:34:56:78:90:AB"));
        idle(2425);assertFalse((boolean)get("scanning"));assertEquals(2L,get("scanStarts"));
    }
    @Test public void failureAlreadyQueuedBeforeReplacementCannotCancelReplacement()throws Exception {
        // Keep the old failure queued until the replacement owns the scanner;
        // processing it before replacement is a different, legitimate failure.
        shadowOf(((Handler)get("handler")).getLooper()).pause();
        ScanCallback old=start();old.onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR);
        invoke("stopScan");start();idle(0);
        assertTrue((boolean)get("scanning"));assertEquals(0L,get("scanFailures"));
        assertTrue(((PowerManager.WakeLock)get("scanWake")).isHeld());
        idle(2500);assertFalse(((PowerManager.WakeLock)get("scanWake")).isHeld());
    }
    @Test public void identicalBleCallbacksDoNotRequeueFlushButChangedResultIsPublished()throws Exception {
        ScanCallback callback=start();long at=SystemClock.elapsedRealtime();var observation=ble(-60,at);
        callback.onScanResult(1,observation);idle(75);int before=deliveries.get();
        for(int i=0;i<60;i++)callback.onScanResult(1,observation);
        assertNull(get("bleFlushTask"));idle(75);assertEquals(before,deliveries.get());
        callback.onScanResult(1,ble(-54,at));idle(75);
        assertEquals(before+1,deliveries.get());assertEquals(-54,packet().getBundle("signals").getInt("b:12:34:56:78:90:AB"));
        assertEquals(at,packet().getBundle("signalTimes").getLong("b:12:34:56:78:90:AB"));
    }
    private android.net.wifi.ScanResult wifiResult(String mac,int level,long at){
        var r=new android.net.wifi.ScanResult();r.BSSID=mac;r.SSID="Network";r.level=level;r.timestamp=at*1000;return r;
    }
    @Test public void expiredStrongResultsCannotConsumeCapacityBeforeFreshResults()throws Exception {
        long now=SystemClock.elapsedRealtime();List<android.net.wifi.ScanResult> values=new ArrayList<>();
        for(int i=0;i<80;i++)values.add(wifiResult(String.format(Locale.ROOT,"12:34:56:78:91:%02X",i),-30,now-31000));
        values.add(wifiResult("12:34:56:78:90:AB",-70,now-100));shadowOf(wifi).setScanResults(values);collect();
        assertEquals(Set.of("w:12:34:56:78:90:AB"),packet().getBundle("signals").keySet());
        assertEquals(now-100,packet().getBundle("signalTimes").getLong("w:12:34:56:78:90:AB"));
    }
    @Test public void duplicateRowsCannotHideOtherApsOrTheLatestSampleOfTheirOwnAp()throws Exception {
        long now=SystemClock.elapsedRealtime();List<android.net.wifi.ScanResult> values=new ArrayList<>();
        for(int i=0;i<80;i++)values.add(wifiResult("12:34:56:78:90:AB",-30,now-1000-i));
        values.add(wifiResult("12:34:56:78:90:AB",-79,now-50));
        values.add(wifiResult("12:34:56:78:90:AC",-75,now-100));shadowOf(wifi).setScanResults(values);collect();
        assertEquals(2,packet().getBundle("signals").size());assertEquals(-79,packet().getBundle("signals").getInt("w:12:34:56:78:90:AB"));
        assertEquals(now-50,packet().getBundle("signalTimes").getLong("w:12:34:56:78:90:AB"));
        assertTrue(packet().getBundle("signalMeasurements").getString("w:12:34:56:78:90:AB").endsWith(":wifi:"+(now-50)*1000));
    }
    @Test public void sameTimestampDuplicatesHaveOneStableStrongestObservation()throws Exception {
        long now=SystemClock.elapsedRealtime();var a=wifiResult("12:34:56:78:90:AB",-40,now-100);
        var b=wifiResult("12:34:56:78:90:AB",-78,now-100);shadowOf(wifi).setScanResults(List.of(a,b));collect();
        assertEquals(-40,packet().getBundle("signals").getInt("w:12:34:56:78:90:AB"));
        Bundle first=new Bundle(packet().getBundle("signalMeasurements"));shadowOf(wifi).setScanResults(List.of(b,a));collect();
        assertEquals(-40,packet().getBundle("signals").getInt("w:12:34:56:78:90:AB"));
        assertEquals(first.getString("w:12:34:56:78:90:AB"),packet().getBundle("signalMeasurements").getString("w:12:34:56:78:90:AB"));
    }
}
