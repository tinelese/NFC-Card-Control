package io.github.tinelese.nfccardcontrol.hook;

import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.PowerManager;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.os.WorkSource;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.hook.WifiRecovery0929Test.Data;
import io.github.tinelese.nfccardcontrol.hook.WifiRecovery0929Test.Listener;
import io.github.tinelese.nfccardcontrol.hook.WifiRecovery0929Test.Power;
import io.github.tinelese.nfccardcontrol.hook.WifiRecovery0929Test.Scanner;
import io.github.tinelese.nfccardcontrol.hook.WifiRecovery0929Test.Settings;
import io.github.tinelese.nfccardcontrol.hook.WifiRecovery0929Test.Wifi;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowSystemClock;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Real callback transitions, original deadlines and lifecycle ownership after 0.9.29. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = {CellTestSubscriptions.class, Wifi.class, Power.class,
    io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class})
@LooperMode(LooperMode.Mode.PAUSED)
public class WifiAbortRecovery0930Test {
    private static final String ADDRESS = "12:34:56:78:90:AB", KEY = "w:" + ADDRESS;
    private Context context;
    private SystemEnvironment collector;
    private WifiManager manager;
    private Wifi wifi;
    private Power power;
    private Scanner scanner;
    private boolean unsupported;
    private long revision;

    private Object get(String name) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name); field.setAccessible(true); return field.get(collector);
    }
    private Bundle packet() throws Exception { return (Bundle)get("packet"); }
    private void idle(long millis) throws Exception {
        shadowOf(((Handler)get("handler")).getLooper()).idleFor(Duration.ofMillis(millis));
    }
    private void command(Intent intent) throws Exception {
        intent.putExtra("wifiPrewarmRevision", ++revision);
        ((BroadcastReceiver)get("receiver")).onReceive(context, intent); idle(0);
    }
    private Intent requestIntent(boolean active) {
        return new Intent(EnvironmentProvider.REQUEST).putExtra("reply", new ResultReceiver(null))
            .putExtra("budgetProtocol", 2).putExtra("wifiPrewarmAllowed", true).putExtra("scan", active);
    }
    private void request(boolean active) throws Exception { command(requestIntent(active)); }
    private void event(Intent intent) throws Exception {
        ((BroadcastReceiver)get("passiveReceiver")).onReceive(context, intent); idle(0);
    }
    private void event(String action) throws Exception { event(new Intent(action)); }
    private void clear() throws Exception {
        command(new Intent(EnvironmentProvider.REQUEST).putExtra("clear", true));
        power.interactive = true; power.idle = false; manager.setWifiEnabled(true);
        unsupported = false; scanner.throwsAfterSubmit = false; wifi.setScanResults(List.of());
    }
    private static ScanResult ap(String address, long at, int level) {
        ScanResult row = new ScanResult(); row.BSSID = address; row.SSID = "Native AP";
        row.timestamp = at * 1000; row.level = level; return row;
    }
    private void failure(int reason, String description) throws Exception {
        scanner.latest().onFailure(reason, description); idle(0);
    }
    private void results(ScanResult... rows) throws Exception {
        scanner.latest().onResults(new Data[]{new Data(rows)}); idle(0);
    }
    @Before public void setup() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(400)); context = RuntimeEnvironment.getApplication();
        CellTestSubscriptions.activateSingle(context); manager = context.getSystemService(WifiManager.class);
        manager.setWifiEnabled(true); wifi = Shadow.extract(manager); wifi.setScanResults(List.of());
        power = Shadow.extract(context.getSystemService(PowerManager.class));
        shadowOf(context.getSystemService(BluetoothManager.class).getAdapter()).setEnabled(false);
        scanner = new Scanner();
        collector = new SystemEnvironment(context, WifiRequestProbe.disabled(), handler -> new WifiSingleScan(handler,
            SystemClock::elapsedRealtime, () -> unsupported ? null : WifiSingleScan.Binding.create(scanner,
                Scanner.class, Settings.class, Listener.class, Data.class), WorkSource::new));
        shadowOf(((Handler)get("handler")).getLooper()).pause();
    }
    @After public void cleanup() { assertTrue(collector.retire()); }

    @Test public void cancelledNativeScanKeepsItsAcquisitionDiagnostics() throws Exception {
        request(true);
        ((WifiSingleScan)get("wifiSingleScan")).cancel((Long)get("wifiDirectOwner"));
        idle(0);
        Bundle data = new Bundle(packet());
        assertEquals("cancelled", data.getString("wifiObservationState"));
        data.putLong("receivedAt", SystemClock.elapsedRealtime());
        var capture = SmartCoordinator.class.getDeclaredMethod("captureAcquisition", Bundle.class, long.class);
        capture.setAccessible(true);
        @SuppressWarnings("unchecked") java.util.Map<String,String> archived = (java.util.Map<String,String>) capture.invoke(null, data, SystemClock.elapsedRealtime());
        assertEquals("cancelled", archived.get("wifiState"));
        assertEquals(data.getString("wifiPlatformTrace"), archived.get("wifiPlatformTrace"));
        assertEquals(1, scanner.starts.size());
        assertNull(get("wifiRetryTask"));
    }

    @Test public void abortRetriesAfterThreeHundredMillisAndOnlyNewOwnerPublishesRows() throws Exception {
        request(true); long first = scanner.starts.get(0); Listener old = scanner.latest();
        old.onSuccess(); idle(100); failure(-7, "Scan was interrupted\nby platform");
        String failedTrace = packet().getString("wifiPlatformTrace");
        assertTrue(failedTrace.contains("direct=failure;reason=-7;at=" + (first + 100)));
        assertTrue(failedTrace.contains("detail=Scan was interrupted by platform"));
        event(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        assertEquals(failedTrace, packet().getString("wifiPlatformTrace"));
        request(true); idle(299); assertEquals(1, scanner.starts.size()); idle(1);
        assertEquals(List.of(first, first + 400), scanner.starts);
        assertEquals(first + 6000, (long)get("wifiPendingDeadline"));
        assertEquals(failedTrace, packet().getString("wifiPlatformPreviousTrace"));
        old.onFailure(-7, "late failure"); old.onResults(new Data[]{new Data(ap(ADDRESS, first + 100, -40))}); idle(0);
        assertEquals(2L, get("wifiDirectOwner"));
        assertFalse(packet().getBundle("signals").containsKey(KEY));
        results(ap(ADDRESS, first + 400, -55), ap("12:34:56:78:90:AC", first - 100, -90));
        assertEquals(first + 400, packet().getBundle("signalTimes").getLong(KEY));
        String completedTrace = packet().getString("wifiPlatformTrace");
        assertTrue(completedTrace.contains("retainedCount=1;retainedMin=" + (first + 400)
            + ";retainedMax=" + (first + 400)));
        event(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        assertEquals(completedTrace, packet().getString("wifiPlatformTrace"));
        assertEquals(0, wifi.requests); assertNull(get("wifiRetryTask"));
    }

    @Test public void busyThenAbortCannotReplenishOneRetryOrTheOriginalWindow() throws Exception {
        request(true); long first = scanner.starts.get(0); failure(-6, "Busy");
        request(true); idle(300); assertEquals(List.of(first, first + 300), scanner.starts);
        scanner.latest().onSuccess(); idle(0); assertEquals(first + 6000, (long)get("wifiPendingDeadline"));
        failure(-7, "Interrupted again"); assertNull(get("wifiRetryTask"));
        for (int i = 0; i < 5; i++) { idle(1000); request(true); }
        assertEquals(2, scanner.starts.size()); assertEquals(first + 6000, (long)get("wifiActiveWindowDeadline"));
        idle(700); assertEquals(2, scanner.starts.size()); request(true);
        assertEquals(List.of(first, first + 300, first + 6000), scanner.starts); assertEquals(0, wifi.requests);
    }

    @Test public void activeFollowupRecoversAbortedScanWhilePreparationIsSuspended() throws Exception {
        power.idle = true;
        request(true);
        long first = scanner.starts.get(0);
        scanner.latest().onSuccess(); idle(118); failure(-7, "Scan aborted");
        assertNull(get("wifiRetryTask"));
        request(false); idle(993);
        assertEquals(1, scanner.starts.size());
        request(true);
        assertEquals(List.of(first, first + 1111), scanner.starts);
        assertEquals(first + 6000, (long)get("wifiPendingDeadline"));
        results(ap(ADDRESS, first + 1111, -55));
        assertEquals(first + 1111, packet().getBundle("signalTimes").getLong(KEY));
    }
    @Test public void unrelatedEmptyBroadcastCannotConsumeDirectRetry() throws Exception {
        request(true); long first=scanner.starts.get(0); failure(-7,"Scan aborted");
        idle(100); event(new Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
            .putExtra(WifiManager.EXTRA_RESULTS_UPDATED,true));
        idle(200); assertEquals(List.of(first,first+300),scanner.starts);
        results(ap(ADDRESS,first+300,-50));
        assertEquals(first+300,packet().getBundle("signalTimes").getLong(KEY));
    }

    @Test public void cancelledTimerDoesNotSpendActiveConsumersOnlyRetry() throws Exception {
        request(true); long first = scanner.starts.get(0);
        failure(-6, "Busy");
        assertNotNull(get("wifiRetryTask"));
        power.interactive = false; event(Intent.ACTION_SCREEN_OFF);
        idle(1100); assertEquals(1, scanner.starts.size());
        request(true); failure(-7, "Scan aborted");
        idle(1000); request(true);
        assertEquals(List.of(first, first + 1100), scanner.starts);
        assertEquals(first + 6000, (long)get("wifiActiveWindowDeadline"));
    }

    @Test public void otherReasonsExceptionsEmptyResultsAndTimeoutDoNotRetry() throws Exception {
        for (int reason : new int[]{-1, -2, -3, -4, -5, 0, 7, -99}) {
            clear(); int before = scanner.starts.size(); request(true); failure(reason, "non-retryable");
            request(true); idle(1000); assertEquals(before + 1, scanner.starts.size()); assertNull(get("wifiRetryTask"));
        }
        clear(); scanner.throwsAfterSubmit = true; int before = scanner.starts.size();
        request(true); idle(1000); assertEquals(before + 1, scanner.starts.size()); assertNull(get("wifiRetryTask"));
        clear(); before = scanner.starts.size(); request(true); results(); request(true); idle(1000);
        assertEquals(before + 1, scanner.starts.size()); assertNull(get("wifiRetryTask"));
        clear(); before = scanner.starts.size(); request(true); idle(6000); request(true);
        assertTrue(packet().getBoolean("wifiInProgress")); assertEquals(before + 1, scanner.starts.size());
        idle(9000); assertFalse(packet().getBoolean("wifiInProgress")); assertNull(get("wifiRetryTask"));
        assertEquals(before + 1, scanner.starts.size()); assertEquals(0, wifi.requests);
    }

    @Test public void retryRequiresRemainingTimeAndCannotSwitchToManagerFallback() throws Exception {
        request(true); idle(5700); failure(-7, "too late for bounded delay");
        assertNull(get("wifiRetryTask")); idle(300); assertEquals(1, scanner.starts.size());
        request(true); failure(-6, "busy"); assertNotNull(get("wifiRetryTask"));
        unsupported = true; idle(300); request(true);
        assertEquals(2, scanner.starts.size()); assertEquals(0, wifi.requests); assertNull(get("wifiRetryTask"));
        clear(); request(true); failure(-7, "timer will be delayed");
        ShadowSystemClock.advanceBy(Duration.ofSeconds(6)); idle(0);
        assertEquals(3, scanner.starts.size()); assertEquals(0, wifi.requests); assertNull(get("wifiRetryTask"));
    }

    @Test public void lifecycleCancelsQueuedRetryAndOldCallbacksCannotRestartIt() throws Exception {
        for (String stop : List.of("screen-off", "idle", "revoke", "wifi-off", "clear", "retire")) {
            clear(); int before = scanner.starts.size(); request(true); Listener old = scanner.latest();
            failure(-7, "interrupted"); Runnable queued = (Runnable)get("wifiRetryTask"); assertNotNull(queued);
            switch (stop) {
                case "screen-off" -> { power.interactive = false; event(Intent.ACTION_SCREEN_OFF); }
                case "idle" -> { power.idle = true; event(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED); }
                case "revoke" -> command(new Intent(EnvironmentProvider.REQUEST).putExtra("prewarmConfig", true)
                    .putExtra("wifiPrewarmAllowed", false));
                case "wifi-off" -> {
                    manager.setWifiEnabled(false); event(new Intent(WifiManager.WIFI_STATE_CHANGED_ACTION)
                        .putExtra(WifiManager.EXTRA_WIFI_STATE, WifiManager.WIFI_STATE_DISABLED));
                }
                case "clear" -> command(new Intent(EnvironmentProvider.REQUEST).putExtra("clear", true));
                case "retire" -> assertTrue(collector.retire());
            }
            assertNull(get("wifiRetryTask")); queued.run();
            old.onFailure(-6, "late"); old.onResults(new Data[]{new Data(ap(ADDRESS, SystemClock.elapsedRealtime(), -50))});
            if (!"retire".equals(stop)) idle(1000);
            assertEquals(before + 1, scanner.starts.size()); assertNull(get("wifiRetryTask")); assertEquals(0, wifi.requests);
        }
    }

    @Test public void prewarmFailureWaitsForMaintenanceAndManagerKeepsItsSevenFiftyMillisRetry() throws Exception {
        request(false); event(Intent.ACTION_SCREEN_ON); long first = scanner.starts.get(0);
        failure(-7, "prewarm aborted"); assertNull(get("wifiRetryTask"));
        idle(19999); assertEquals(1, scanner.starts.size()); idle(1);
        assertEquals(List.of(first, first + 20000), scanner.starts);
        clear(); unsupported = true; wifi.accepted = false; request(true);
        assertEquals(1, wifi.requests); request(true); idle(749); assertEquals(1, wifi.requests);
        idle(1); assertEquals(2, wifi.requests); request(true); idle(5250);
        assertEquals(2, wifi.requests); assertEquals(2, scanner.starts.size());
    }

    @Test public void activeOwnerSurvivesPowerTransitionsWithOriginalSixAndFifteenSecondDeadlines() throws Exception {
        request(true); long first = scanner.starts.get(0); Listener old = scanner.latest();
        old.onSuccess(); idle(0); Object timeout = get("wifiTimeout"); long owner = (long)get("wifiDirectOwner");
        power.interactive = false; event(Intent.ACTION_SCREEN_OFF); idle(1000);
        power.idle = true; event(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED);
        assertEquals(owner, (long)get("wifiDirectOwner")); assertSame(timeout, get("wifiTimeout"));
        assertNull(get("wifiMaintenanceTask")); assertEquals(0, scanner.stops);
        idle(5000); assertEquals(first + 6000, SystemClock.elapsedRealtime());
        assertEquals("timeout", packet().getString("wifiObservationState")); assertTrue(packet().getBoolean("wifiInProgress"));
        idle(8999); assertEquals(owner, (long)get("wifiDirectOwner")); assertEquals(0, scanner.stops);
        idle(1); assertEquals(-1L, get("wifiDirectOwner")); assertEquals(1, scanner.stops);
        old.onResults(new Data[]{new Data(ap(ADDRESS, first + 14900, -55))}); idle(0);
        assertFalse(packet().getBundle("signals").containsKey(KEY)); assertEquals(1, scanner.starts.size());
        assertFalse(packet().getBoolean("wifiInProgress")); assertEquals(0, wifi.requests);

        clear(); request(true); long beforeSleep = scanner.starts.get(1); Listener sleepingOwner = scanner.latest();
        Runnable oldObservationTimeout = (Runnable)get("wifiTimeout");
        idle(100); wifi.setScanResults(List.of(ap(ADDRESS, beforeSleep + 100, -55)));
        event(new Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).putExtra(WifiManager.EXTRA_RESULTS_UPDATED, true));
        assertFalse((boolean)get("wifiPending")); assertEquals(2L, get("wifiDirectOwner"));
        power.interactive = false; event(Intent.ACTION_SCREEN_OFF); long uptime = SystemClock.uptimeMillis();
        ShadowSystemClock.simulateDeepSleep(Duration.ofSeconds(20));
        assertEquals(uptime, SystemClock.uptimeMillis()); assertEquals(beforeSleep + 20100, SystemClock.elapsedRealtime());
        power.interactive = true; event(Intent.ACTION_SCREEN_ON);
        assertEquals(3, scanner.starts.size()); assertEquals(beforeSleep + 20100, scanner.starts.get(2).longValue());
        long resumedOwner = (long)get("wifiDirectOwner"); assertEquals(3L, resumedOwner);
        Object resumedTimeout = get("wifiTimeout");
        oldObservationTimeout.run(); sleepingOwner.onFailure(-7, "late after sleep"); idle(0);
        assertEquals(resumedOwner, (long)get("wifiDirectOwner")); assertTrue((boolean)get("wifiPending"));
        assertSame(resumedTimeout, get("wifiTimeout"));
        // Crossing the old lease's remaining uptime cannot terminate the resumed owner.
        idle(14900); assertEquals(resumedOwner, (long)get("wifiDirectOwner")); assertEquals(3, scanner.starts.size());
        idle(100); assertEquals(-1L, get("wifiDirectOwner")); assertEquals(0, wifi.requests);

        clear(); request(true); power.interactive = false; event(Intent.ACTION_SCREEN_OFF);
        ShadowSystemClock.simulateDeepSleep(Duration.ofSeconds(20)); power.interactive = true;
        // Queue clear/resubscribe behind the wake event but ahead of its continuation.
        ((BroadcastReceiver)get("passiveReceiver")).onReceive(context, new Intent(Intent.ACTION_SCREEN_ON));
        ((BroadcastReceiver)get("receiver")).onReceive(context, new Intent(EnvironmentProvider.REQUEST)
            .putExtra("clear", true).putExtra("wifiPrewarmRevision", ++revision));
        ((BroadcastReceiver)get("receiver")).onReceive(context, requestIntent(false)
            .putExtra("wifiPrewarmRevision", ++revision));
        idle(0); assertEquals(4, scanner.starts.size()); assertEquals(-1L, get("wifiDirectOwner"));
        assertNotNull(get("wifiMaintenanceTask"));
        idle(19999); assertEquals(4, scanner.starts.size()); idle(1); assertEquals(5, scanner.starts.size());
    }

    @Test public void activeReuseProtectsPrewarmWithoutChangingItsAttributionOrDeadline() throws Exception {
        request(false); event(Intent.ACTION_SCREEN_ON); power.interactive = false; event(Intent.ACTION_SCREEN_OFF);
        assertEquals(-1L, get("wifiDirectOwner")); assertEquals(1, scanner.stops);
        clear(); request(false); event(Intent.ACTION_SCREEN_ON); long first = scanner.starts.get(1);
        long owner = (long)get("wifiDirectOwner"); Object timeout = get("wifiTimeout");
        idle(1000); request(true); power.interactive = false; event(Intent.ACTION_SCREEN_OFF);
        power.idle = true; event(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED);
        assertEquals(owner, (long)get("wifiDirectOwner")); assertSame(timeout, get("wifiTimeout"));
        assertEquals(first + 6000, (long)get("wifiPendingDeadline"));
        scanner.latest().onSuccess(); idle(1000); results(ap(ADDRESS, first + 2000, -55));
        assertEquals(first + 2000, packet().getBundle("signalTimes").getLong(KEY));
        assertEquals(0L, get("wifiActiveRequests")); assertEquals(0L, get("wifiActiveAccepted"));
        assertEquals(1L, get("wifiPrewarmAccepted")); assertEquals(2, scanner.starts.size()); assertEquals(0, wifi.requests);
    }

    @Test public void screenOffPreservesDeferredResultsAndOnlyOwnerRowsSupplyRetainedTimes() throws Exception {
        // A newer global row must remain published without becoming this owner's result.
        // Both native clocks are in the same millisecond, so millisecond matching is insufficient.
        request(true); long immediate = scanner.starts.get(0); idle(201);
        ScanResult newer = ap(ADDRESS, immediate + 200, -55); newer.timestamp += 900;
        wifi.setScanResults(List.of(newer));
        event(new Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).putExtra(WifiManager.EXTRA_RESULTS_UPDATED, true));
        ScanResult older = ap(ADDRESS, immediate + 200, -55); older.timestamp += 100; results(older);
        assertEquals(immediate + 200, packet().getBundle("signalTimes").getLong(KEY));
        assertTrue(packet().getBundle("signalMeasurements").getString(KEY).endsWith(":" + newer.timestamp));
        assertTrue(packet().getString("wifiPlatformTrace").contains("retainedCount=0;retainedMin=-1;retainedMax=-1"));

        clear(); long cachedAt = SystemClock.elapsedRealtime() - 6000;
        ScanResult cached = ap(ADDRESS, cachedAt, -55); cached.timestamp += 900;
        wifi.setScanResults(List.of(cached)); request(false);
        shadowOf(context.getSystemService(BluetoothManager.class).getAdapter()).setEnabled(true);
        ResultReceiver[] grant = new ResultReceiver[1];
        ResultReceiver budget = new ResultReceiver(null) {
            @Override protected void onReceiveResult(int code, Bundle data) {
                grant[0] = data.getParcelable("reply", ResultReceiver.class);
            }
        };
        command(requestIntent(true).putExtra("budget", budget)); long first = scanner.starts.get(1);
        assertNotNull(grant[0]); assertTrue((boolean)get("budgetPending")); idle(100);
        ScanResult ownedOlder = ap(ADDRESS, cachedAt, -55); ownedOlder.timestamp += 100;
        List<ScanResult> rows = new ArrayList<>(); rows.add(ownedOlder);
        for (int i = 1; i < 32; i++) rows.add(ap(String.format("12:34:56:78:91:%02X", i), first + 50 + i, -55));
        rows.add(ap("12:34:56:78:90:AC", first + 100, -80)); // Eligible, omitted by the capacity ranking.
        rows.add(ap("12:34:56:78:90:AD", first - 6100, -90)); // Oldest raw clock, filtered as weak.
        results(rows.toArray(new ScanResult[0]));
        Object pendingRows = get("wifiDirectResultsPending"); assertNotNull(pendingRows);
        power.interactive = false; event(Intent.ACTION_SCREEN_OFF);
        assertSame(pendingRows, get("wifiDirectResultsPending")); assertTrue((boolean)get("wifiCompletionPending"));
        Bundle denied = new Bundle(); denied.putBoolean("allowed", false); grant[0].send(0, denied); idle(0);
        assertNull(get("wifiDirectResultsPending")); assertEquals(cachedAt, packet().getBundle("signalTimes").getLong(KEY));
        assertTrue(packet().getBundle("signalMeasurements").getString(KEY).endsWith(":" + cached.timestamp));
        assertEquals(1, packet().getInt("wifiScanOmitted")); assertEquals(1, packet().getInt("wifiFilteredWeak"));
        String ownedTrace = packet().getString("wifiPlatformTrace");
        assertTrue(ownedTrace.contains("retainedCount=31;retainedMin=" + (first + 51)
            + ";retainedMax=" + (first + 81)));
        idle(1000); wifi.setScanResults(List.of(ap(ADDRESS, first + 1100, -50)));
        event(new Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).putExtra(WifiManager.EXTRA_RESULTS_UPDATED, true));
        assertEquals(ownedTrace, packet().getString("wifiPlatformTrace"));
        assertEquals(first + 1100, packet().getBundle("signalTimes").getLong(KEY));
        assertEquals(2, scanner.starts.size()); assertEquals(0, wifi.requests);
    }
    private ArrayList<Bundle> observed(boolean active) throws Exception {
        ArrayList<Bundle> received = new ArrayList<>();
        command(requestIntent(active).putExtra("reply", new ResultReceiver(null) {
            @Override protected void onReceiveResult(int code, Bundle data) { received.add(data); }
        }));
        assertFalse(received.isEmpty());
        return received;
    }
    @Test public void repeatedSleepWhileActiveDoesNotRepeatPacketOrLoseResult() throws Exception {
        var deliveries = observed(true);
        long owner = (long)get("wifiDirectOwner");
        scanner.latest().onSuccess(); idle(0);
        int before = deliveries.size(); power.interactive = false; power.idle = true;
        for(int i=0;i<12;i++) { event(Intent.ACTION_SCREEN_OFF); event(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED); }
        assertEquals(before, deliveries.size()); assertEquals(owner, get("wifiDirectOwner"));
        idle(100); results(ap(ADDRESS,SystemClock.elapsedRealtime(),-55));
        assertTrue(deliveries.size() > before);
        assertTrue(deliveries.get(deliveries.size()-1).getBundle("signals").containsKey(KEY));
    }
    @Test public void stoppingOptionalPreparationPublishesExactlyOneCancellation() throws Exception {
        var deliveries = observed(false); event(Intent.ACTION_SCREEN_ON);
        assertEquals(1, scanner.starts.size()); int before = deliveries.size();
        power.interactive = false; event(Intent.ACTION_SCREEN_OFF);
        assertEquals(1, scanner.stops); assertEquals(before+1, deliveries.size());
        assertFalse(deliveries.get(before).getBoolean("wifiInProgress"));
        event(Intent.ACTION_SCREEN_OFF); assertEquals(before+1, deliveries.size());
    }
    @Test public void cancellingRetryPublishesEndOfWorkInsteadOfAnUnreachableScheduledState() throws Exception {
        var deliveries = observed(true); failure(-7,"interrupted");
        assertNotNull(get("wifiRetryTask")); int before = deliveries.size();
        power.interactive = false; event(Intent.ACTION_SCREEN_OFF);
        assertNull(get("wifiRetryTask")); assertEquals(before+1, deliveries.size());
        Bundle cancelled = deliveries.get(before);
        assertFalse(cancelled.getBoolean("wifiInProgress"));
        assertFalse(cancelled.getString("wifiScheduling").endsWith("scheduled"));
        idle(1000); assertEquals(1, scanner.starts.size());
    }
}
