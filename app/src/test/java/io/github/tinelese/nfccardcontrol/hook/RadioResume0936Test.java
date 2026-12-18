package io.github.tinelese.nfccardcontrol.hook;

import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiManager;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.hook.WifiRecovery0929Test.*;
import io.github.tinelese.nfccardcontrol.hook.WifiRecovery0929Test.Scanner;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowSystemClock;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, shadows={CellTestSubscriptions.class, Wifi.class, Power.class,
    io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class})
@LooperMode(LooperMode.Mode.PAUSED)
public class RadioResume0936Test {
    private Context context;
    private SystemEnvironment collector;
    private Scanner scanner;
    private long revision;
    private final List<ResultReceiver> grants = new ArrayList<>();
    private final ResultReceiver budget = new ResultReceiver(null) {
        @Override protected void onReceiveResult(int code, Bundle request) {
            grants.add(request.getParcelable("reply", ResultReceiver.class));
        }
    };
    private Object get(String key) throws Exception {
        Field field=SystemEnvironment.class.getDeclaredField(key); field.setAccessible(true); return field.get(collector);
    }
    private void idle(long ms) throws Exception { shadowOf(((Handler)get("handler")).getLooper()).idleFor(Duration.ofMillis(ms)); }
    private void queue(Intent intent) throws Exception {
        intent.putExtra("wifiPrewarmRevision",++revision);
        ((BroadcastReceiver)get("receiver")).onReceive(context,intent);
    }
    private Intent request(boolean active) {
        return new Intent(EnvironmentProvider.REQUEST).putExtra("reply",new ResultReceiver(null))
            .putExtra("budget",budget).putExtra("budgetProtocol",2).putExtra("scan",active)
            .putExtra("wifiPrewarmAllowed",true);
    }
    private void start() throws Exception { queue(request(true)); idle(0); }
    private Bundle packet() throws Exception { return (Bundle)get("packet"); }
    private ScanResult row(long at) {
        ScanResult row=new ScanResult(); row.BSSID="12:34:56:78:90:AB";row.SSID="Test network";
        row.level=-50;row.timestamp=at*1000;return row;
    }
    private void grant(int index) throws Exception {
        Bundle claim=new Bundle();claim.putBoolean("allowed",true);grants.get(index).send(0,claim);idle(0);
    }
    @Before public void setup() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(400));context=RuntimeEnvironment.getApplication();
        CellTestSubscriptions.activateSingle(context);
        WifiManager wifi=context.getSystemService(WifiManager.class);wifi.setWifiEnabled(true);
        shadowOf(wifi).setScanResults(List.of());
        Power power=Shadow.extract(context.getSystemService(PowerManager.class));power.interactive=true;power.idle=false;
        shadowOf(context.getSystemService(BluetoothManager.class).getAdapter()).setEnabled(false);
        scanner=new Scanner();
        collector=new SystemEnvironment(context,WifiRequestProbe.disabled(),handler -> new WifiSingleScan(handler,
            SystemClock::elapsedRealtime,() -> WifiSingleScan.Binding.create(scanner,Scanner.class,Settings.class,
            Listener.class,Data.class),WorkSource::new));
        shadowOf(((Handler)get("handler")).getLooper()).pause();
    }
    @After public void close() throws Exception {
        queue(new Intent(EnvironmentProvider.REQUEST).putExtra("clear",true));idle(0);assertTrue(collector.retire());
    }
    @Test public void firstActiveRequestAfterDeepSleepReplacesExpiredOwnerWithoutScreenEvent() throws Exception {
        start();Listener old=scanner.latest();long first=scanner.starts.get(0);
        ShadowSystemClock.simulateDeepSleep(Duration.ofSeconds(20));
        queue(request(true));queue(request(true));idle(0);
        assertEquals(List.of(first,first+20000),scanner.starts);
        assertEquals(2L,get("wifiDirectOwner"));assertEquals(first+26000,get("wifiPendingDeadline"));
        old.onFailure(-7,"old");old.onResults(new Data[]{new Data(row(first))});idle(0);
        assertEquals(2L,get("wifiDirectOwner"));assertEquals(2,scanner.starts.size());
    }
    @Test public void activeContinuationCannotCrossClearAndReplacementSubscription() throws Exception {
        start();ShadowSystemClock.simulateDeepSleep(Duration.ofSeconds(20));
        queue(request(true));queue(new Intent(EnvironmentProvider.REQUEST).putExtra("clear",true));
        queue(request(false));idle(0);
        assertEquals(1,scanner.starts.size());assertEquals(-1L,get("wifiDirectOwner"));
        idle(19999);assertEquals(1,scanner.starts.size());idle(1);assertEquals(2,scanner.starts.size());
    }
    @Test public void queuedOwnedResultsAreConsumedBeforeDecidingWhetherToScanAgain() throws Exception {
        start();queue(request(true));long measured=SystemClock.elapsedRealtime();
        scanner.latest().onResults(new Data[]{new Data(row(measured))});idle(0);
        assertEquals(1,scanner.starts.size());assertEquals(-1L,get("wifiDirectOwner"));
        assertEquals(measured,packet().getBundle("signalTimes").getLong("w:12:34:56:78:90:AB"));
    }
    @Test public void elapsedExpiredBleGrantCannotStartScanAndStillPublishesDeferredWifi() throws Exception {
        shadowOf(context.getSystemService(BluetoothManager.class).getAdapter()).setEnabled(true);
        start();assertEquals(1,grants.size());long measured=SystemClock.elapsedRealtime();
        scanner.latest().onResults(new Data[]{new Data(row(measured))});idle(0);
        assertTrue((boolean)get("budgetPending"));
        ShadowSystemClock.simulateDeepSleep(Duration.ofMillis(1500));grant(0);
        assertEquals(0L,get("scanStarts"));assertFalse((boolean)get("scanning"));
        assertFalse((boolean)get("activeCollectionPending"));assertFalse((boolean)get("budgetPending"));
        assertEquals("timeout",packet().getString("bleObservationState"));
        assertEquals(measured,packet().getBundle("signalTimes").getLong("w:12:34:56:78:90:AB"));
    }
    @Test public void timelyBleGrantRetainsFullWindowAndOldTimeoutCannotClearNewOwner() throws Exception {
        shadowOf(context.getSystemService(BluetoothManager.class).getAdapter()).setEnabled(true);
        start();Runnable old=(Runnable)get("budgetTimeout");
        queue(new Intent(EnvironmentProvider.REQUEST).putExtra("clear",true));idle(0);start();
        Object current=get("budgetTimeout");old.run();assertSame(current,get("budgetTimeout"));
        ShadowSystemClock.simulateDeepSleep(Duration.ofMillis(1499));grant(1);
        assertEquals(1L,get("scanStarts"));assertTrue((boolean)get("scanning"));
        idle(2499);assertTrue((boolean)get("scanning"));idle(1);assertFalse((boolean)get("scanning"));
        assertFalse(((PowerManager.WakeLock)get("scanWake")).isHeld());
    }
    @Test public void unansweredGrantCannotConsumeNextContactAfterDeepSleep() throws Exception {
        shadowOf(context.getSystemService(BluetoothManager.class).getAdapter()).setEnabled(true);
        start();assertEquals(1,grants.size());
        ShadowSystemClock.simulateDeepSleep(Duration.ofSeconds(20));start();
        assertEquals(2,grants.size());assertEquals(2,scanner.starts.size());
        Object current=get("budgetTimeout");grant(0);
        assertEquals(0L,get("scanStarts"));assertTrue((boolean)get("budgetPending"));
        assertSame(current,get("budgetTimeout"));grant(1);
        assertEquals(1L,get("scanStarts"));assertFalse((boolean)get("budgetPending"));
        idle(2500);assertFalse((boolean)get("scanning"));
    }
    @Test public void failedGrantDispatchImmediatelyReleasesDeferredCollectionAndRejectsLateReply() throws Exception {
        shadowOf(context.getSystemService(BluetoothManager.class).getAdapter()).setEnabled(true);
        ResultReceiver broken = new ResultReceiver(null) {
            @Override protected void onReceiveResult(int code, Bundle request) {
                grants.add(request.getParcelable("reply",ResultReceiver.class));
                throw new IllegalStateException("transport closed");
            }
        };
        queue(request(true).putExtra("budget",broken)); idle(0);
        assertEquals(1,grants.size()); assertFalse((boolean)get("budgetPending"));
        assertFalse((boolean)get("activeCollectionPending")); assertNull(get("budgetTimeout"));
        assertNotNull(packet().getBundle("signals")); grant(0); assertEquals(0L,get("scanStarts"));
        start(); assertEquals(2,grants.size()); grant(1); assertEquals(1L,get("scanStarts"));
    }
    @Test public void passiveReadReleasesExpiredGrantAndDeliversDeferredResultAfterSleep() throws Exception {
        shadowOf(context.getSystemService(BluetoothManager.class).getAdapter()).setEnabled(true);
        start(); long measured=SystemClock.elapsedRealtime();
        scanner.latest().onResults(new Data[]{new Data(row(measured))}); idle(0);
        ShadowSystemClock.simulateDeepSleep(Duration.ofMillis(1500)); queue(request(false)); idle(0);
        assertFalse((boolean)get("budgetPending")); assertFalse((boolean)get("activeCollectionPending"));
        assertNull(get("budgetTimeout")); assertEquals(1,grants.size());
        assertEquals(measured,packet().getBundle("signalTimes").getLong("w:12:34:56:78:90:AB"));
        grant(0); assertEquals(0L,get("scanStarts"));
    }
    @Test public void staleScanTimeoutCannotDetachTheNextWindow() throws Exception {
        shadowOf(context.getSystemService(BluetoothManager.class).getAdapter()).setEnabled(true);
        start(); grant(0); Runnable old=(Runnable)get("scanTimeout"); assertNotNull(old);
        queue(new Intent(EnvironmentProvider.REQUEST).putExtra("clear",true));idle(0);
        start(); grant(1); Object current=get("scanTimeout"); assertNotNull(current);
        old.run(); assertSame(current,get("scanTimeout")); assertTrue((boolean)get("scanning"));
        idle(2500); assertFalse((boolean)get("scanning"));
    }
    @Test public void clearDropsBudgetCallbackReferenceAndDeadline() throws Exception {
        shadowOf(context.getSystemService(BluetoothManager.class).getAdapter()).setEnabled(true);
        start(); queue(new Intent(EnvironmentProvider.REQUEST).putExtra("clear",true)); idle(0);
        assertNull(get("budgetTimeout")); assertEquals(-1L,get("budgetDeadline"));
        grant(0); assertEquals(0L,get("scanStarts"));
    }
}
