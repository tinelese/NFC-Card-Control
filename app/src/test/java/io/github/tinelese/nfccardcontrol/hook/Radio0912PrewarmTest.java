package io.github.tinelese.nfccardcontrol.hook;

import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.telephony.CellInfo;
import android.telephony.TelephonyManager;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import java.lang.reflect.Field;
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
import org.robolectric.shadows.ShadowWifiManager;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Real collector events: preparation has bounded work and never owns observation time. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = {CellTestSubscriptions.class, Radio0912PrewarmTest.Wifi.class,
    io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class})
public class Radio0912PrewarmTest {
    private static final String WIFI = "w:12:34:56:78:90:AB";
    @Implements(WifiManager.class)
    public static class Wifi extends ShadowWifiManager {
        int requests;
        boolean accepted = true;
        RuntimeException requestFailure;
        @Override @Implementation protected boolean startScan() {
            requests++;
            if (requestFailure != null) throw requestFailure;
            return accepted;
        }
    }
    private Context context;
    private SystemEnvironment collector;
    private WifiManager wifiManager;
    private Wifi wifi;
    private TelephonyManager phone;
    private long revision;
    private Object get(String name) throws Exception {
        Field field = SystemEnvironment.class.getDeclaredField(name); field.setAccessible(true); return field.get(collector);
    }
    private void idle(long millis) throws Exception {
        shadowOf(((Handler)get("handler")).getLooper()).idleFor(Duration.ofMillis(millis));
    }
    private Bundle packet() throws Exception { return (Bundle)get("packet"); }
    private void command(Intent intent) throws Exception {
        if (!intent.hasExtra("wifiPrewarmRevision")) intent.putExtra("wifiPrewarmRevision", ++revision);
        ((BroadcastReceiver)get("receiver")).onReceive(context, intent); idle(0);
    }
    private void request(boolean allowed, boolean scan) throws Exception {
        command(new Intent(EnvironmentProvider.REQUEST).putExtra("reply", new ResultReceiver(null))
            .putExtra("budgetProtocol", 2).putExtra("wifiPrewarmAllowed", allowed).putExtra("scan", scan));
    }
    private void event(Intent event) throws Exception {
        ((BroadcastReceiver)get("passiveReceiver")).onReceive(context, event); idle(0);
    }
    private void screen() throws Exception { event(new Intent(Intent.ACTION_SCREEN_ON)); }
    private void completion(boolean updated) throws Exception {
        event(new Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).putExtra(WifiManager.EXTRA_RESULTS_UPDATED, updated));
    }
    private static android.net.wifi.ScanResult ap(long at) {
        android.net.wifi.ScanResult ap = new android.net.wifi.ScanResult();
        ap.BSSID = "12:34:56:78:90:AB"; ap.SSID = "Measured AP";
        ap.timestamp = at * 1000; ap.level = -55; return ap;
    }
    private static CellInfo cell(int ci, long at) {
        return cell(ci, at, true);
    }
    private static CellInfo cell(int ci, long at, boolean registered) {
        return CellInfoLteBuilder.newBuilder().setTimeStampNanos(at * 1000000).setRegistered(registered)
            .setCellIdentity(CellIdentityLteBuilder.newBuilder().setMcc("460").setMnc("00").setTac(1).setCi(ci).build())
            .setCellSignalStrength(CellSignalStrengthLteBuilder.newBuilder().setRsrp(-90).build()).build();
    }
    private void cells(int ci) throws Exception {
        CellTestSubscriptions.listener(phone).onCellInfoChanged(List.of(cell(ci, SystemClock.elapsedRealtime()))); idle(0);
    }
    @Before public void setup() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(300)); context = RuntimeEnvironment.getApplication();
        phone = CellTestSubscriptions.activateSingle(context);
        wifiManager = context.getSystemService(WifiManager.class); wifiManager.setWifiEnabled(true);
        wifi = Shadow.extract(wifiManager); wifi.setScanResults(List.of());
        shadowOf(context.getSystemService(BluetoothManager.class).getAdapter()).setEnabled(false);
        collector = WifiManagerFallback.collector(context); shadowOf(((Handler)get("handler")).getLooper()).pause();
    }
    @After public void cleanup() { assertTrue(collector.retire()); }

    @Test public void screenCannotStartBeforeHandshakeOrWithoutSmartSwitchPermission() throws Exception {
        screen(); assertEquals(0, wifi.requests);
        request(false, false); screen(); event(new Intent(Intent.ACTION_USER_PRESENT));
        assertEquals(0, wifi.requests); assertFalse((boolean)get("budgetPending"));
        assertEquals(0L, get("scanStarts"));
    }
    @Test public void screenAndUnlockShareBoundedInteractiveMaintenance() throws Exception {
        assertTrue(collector.retire());
        collector = WifiManagerFallback.collector(context);
        shadowOf(((Handler)get("handler")).getLooper()).pause();
        shadowOf(context.getSystemService(android.os.PowerManager.class)).setIsInteractive(true);
        request(true, false); screen();
        long at = SystemClock.elapsedRealtime();
        assertEquals(1, wifi.requests); assertTrue(packet().getBoolean("wifiInProgress"));
        assertEquals("prewarm:screen-on", packet().getString("wifiRequestReason"));
        for (int i = 0; i < 20; i++) event(new Intent(Intent.ACTION_USER_PRESENT));
        assertEquals(1, wifi.requests); idle(6000);
        assertFalse(packet().getBoolean("wifiInProgress")); assertEquals("timeout", packet().getString("wifiObservationState"));
        screen(); assertEquals(1, wifi.requests);
        idle(14000); assertEquals(at + 20000, SystemClock.elapsedRealtime());
        assertEquals("Interactive maintenance prepares at most once per twenty seconds", 2, wifi.requests);
        screen(); assertEquals(2, wifi.requests); assertEquals(2L, packet().getLong("wifiPrewarms"));
        shadowOf(context.getSystemService(android.os.PowerManager.class)).setIsInteractive(false);
        event(new Intent(Intent.ACTION_SCREEN_OFF)); idle(60000);
        assertEquals(2, wifi.requests);
        assertEquals(0L, get("scanStarts"));
    }
    @Test public void actualRfReusesInFlightPreparationButIsNotHeldByItsCooldown() throws Exception {
        request(true, false); screen(); request(true, true);
        assertEquals(1, wifi.requests); completion(false);
        request(true, true); assertEquals(1, wifi.requests);
        assertTrue(packet().getBoolean("wifiInProgress"));
        idle(6000); request(true, true); assertEquals(2, wifi.requests);
        assertEquals("active", packet().getString("wifiRequestReason"));
        assertEquals(1L, packet().getLong("wifiPrewarms"));
    }
    @Test public void existingFreshPlatformScanAvoidsPreparationWithoutRenewingItsMeasurement() throws Exception {
        long observed = SystemClock.elapsedRealtime() - 2000;
        wifi.setScanResults(List.of(ap(observed))); request(true, false);
        String identity = packet().getBundle("signalMeasurements").getString(WIFI);
        screen(); assertEquals(0, wifi.requests);
        assertEquals(observed, packet().getBundle("signalTimes").getLong(WIFI));
        assertEquals(identity, packet().getBundle("signalMeasurements").getString(WIFI));
        assertEquals(observed, packet().getBundle("signalDetails").getBundle(WIFI).getLong("sampledElapsed"));
    }
    @Test public void staleAndFuturePlatformRowsDoNotSuppressPreparationOrBecomeObservations() throws Exception {
        long now = SystemClock.elapsedRealtime();
        wifi.setScanResults(List.of(ap(now - 30000), ap(now + 1))); request(true, false); screen();
        assertEquals(1, wifi.requests); assertFalse(packet().getBundle("signals").containsKey(WIFI));
        assertEquals(-1, packet().getLong("wifiNativeNewestAt"));
    }
    @Test public void nativeMeasurementBroadcastAndReadRemainSeparateWhenResultsArriveLate() throws Exception {
        request(true, false); screen(); long requested = SystemClock.elapsedRealtime();
        idle(2000); wifi.setScanResults(List.of(ap(requested + 300))); completion(true);
        assertEquals(requested, packet().getLong("wifiRequestedAt"));
        assertEquals(requested + 2000, packet().getLong("wifiBroadcastAt"));
        assertEquals(requested + 2000, packet().getLong("wifiReadAt"));
        assertEquals(requested + 300, packet().getLong("wifiNativeNewestAt"));
        assertEquals(requested + 300, packet().getBundle("signalTimes").getLong(WIFI));
        assertTrue(packet().getBoolean("wifiResultsUpdated"));
        String id = packet().getBundle("signalMeasurements").getString(WIFI);
        idle(100); completion(false);
        assertFalse(packet().getBoolean("wifiResultsUpdated"));
        assertEquals(id, packet().getBundle("signalMeasurements").getString(WIFI));
        assertEquals(requested + 300, packet().getBundle("signalTimes").getLong(WIFI));
    }
    @Test public void cellHandoverPreparesOnceButInventoryAndRepeatedIdentityDoNot() throws Exception {
        request(true, false); cells(2); assertEquals(0, wifi.requests);
        idle(1); cells(2); assertEquals(0, wifi.requests);
        idle(1); cells(3); assertEquals(1, wifi.requests);
        assertEquals("prewarm:cell-change", packet().getString("wifiRequestReason"));
        completion(false); idle(6000); cells(3); assertEquals(1, wifi.requests);
        idle(13999); cells(4); assertEquals(1, wifi.requests);
        idle(1); assertEquals(2, wifi.requests);
    }
    @Test public void changingNeighborListsCannotCauseBackgroundPreparation() throws Exception {
        request(true, false); cells(2);
        for (int neighbor = 3; neighbor < 8; neighbor++) {
            idle(1000); long now = SystemClock.elapsedRealtime();
            CellTestSubscriptions.listener(phone).onCellInfoChanged(List.of(cell(2, now), cell(neighbor, now, false))); idle(0);
        }
        assertEquals(0, wifi.requests);
    }
    @Test public void rejectedPreparationDoesNotRetryWithoutAnEventOrBlockRealRf() throws Exception {
        request(true, false); wifi.accepted = false; screen();
        assertEquals(1, wifi.requests); assertFalse(packet().getBoolean("wifiInProgress"));
        assertEquals("unavailable", packet().getString("wifiObservationState"));
        idle(10000); event(new Intent(Intent.ACTION_USER_PRESENT)); assertEquals(1, wifi.requests);
        wifi.accepted = true; request(true, true); assertEquals(2, wifi.requests);
    }
    @Test public void revocationAndClearPreventFurtherPreparation() throws Exception {
        request(true, false);
        command(new Intent(EnvironmentProvider.REQUEST).putExtra("prewarmConfig", true).putExtra("wifiPrewarmAllowed", false));
        screen(); assertEquals(0, wifi.requests);
        request(true, false); command(new Intent(EnvironmentProvider.REQUEST).putExtra("clear", true));
        screen(); assertEquals(0, wifi.requests); assertNull(get("reply"));
        idle(60000); assertEquals(0, wifi.requests);
    }
    @Test public void delayedOlderPermissionCannotReenablePreparationAfterRevocation() throws Exception {
        request(true, false);
        Intent delayed = new Intent(EnvironmentProvider.REQUEST).putExtra("reply", new ResultReceiver(null))
            .putExtra("wifiPrewarmAllowed", true).putExtra("wifiPrewarmRevision", revision);
        command(new Intent(EnvironmentProvider.REQUEST).putExtra("prewarmConfig", true).putExtra("wifiPrewarmAllowed", false));
        command(delayed); screen(); assertEquals(0, wifi.requests);
        assertFalse((boolean)get("wifiPrewarmAllowed"));
        request(true, false); screen(); assertEquals(1, wifi.requests);
    }
    @Test public void disabledWifiAndUnrelatedStateEventsDoNotStartPreparation() throws Exception {
        request(true, false); wifiManager.setWifiEnabled(false);
        event(new Intent(WifiManager.WIFI_STATE_CHANGED_ACTION).putExtra(WifiManager.EXTRA_WIFI_STATE, WifiManager.WIFI_STATE_DISABLED));
        screen(); assertEquals(0, wifi.requests);
        wifiManager.setWifiEnabled(true); idle(30000);
        event(new Intent(WifiManager.WIFI_STATE_CHANGED_ACTION).putExtra(WifiManager.EXTRA_WIFI_STATE, WifiManager.WIFI_STATE_ENABLED));
        assertEquals(1, wifi.requests); completion(false); idle(6000);
        event(new Intent(WifiManager.NETWORK_STATE_CHANGED_ACTION));
        assertEquals(1, wifi.requests);
    }
    @Test public void delayedClearCannotEraseANewerAuthenticatedEndpointOrItsScan() throws Exception {
        request(true, false);
        Intent oldClear = new Intent(EnvironmentProvider.REQUEST).putExtra("clear", true)
                .putExtra("wifiPrewarmRevision", ++revision);
        request(true, false); Object endpoint = get("reply"); screen();
        command(oldClear);
        assertSame(endpoint, get("reply")); assertTrue((boolean)get("wifiPending"));
        assertTrue((boolean)get("wifiPrewarmAllowed")); assertEquals(1, wifi.requests);
    }
    @Test public void delayedOldRequestCannotReattachAfterClear() throws Exception {
        Intent oldRequest = new Intent(EnvironmentProvider.REQUEST).putExtra("reply", new ResultReceiver(null))
                .putExtra("wifiPrewarmAllowed", true).putExtra("scan", true)
                .putExtra("wifiPrewarmRevision", ++revision);
        command(new Intent(EnvironmentProvider.REQUEST).putExtra("clear", true));
        command(oldRequest); screen();
        assertNull(get("reply")); assertEquals(0, wifi.requests);
        assertFalse((boolean)get("wifiPrewarmAllowed"));
    }
    @Test public void configAndDataOrderingAreIndependentAndNeverLoseAnAcceptedEnable() throws Exception {
        Intent data = new Intent(EnvironmentProvider.REQUEST).putExtra("reply", new ResultReceiver(null))
                .putExtra("wifiPrewarmAllowed", false).putExtra("wifiPrewarmRevision", ++revision);
        command(new Intent(EnvironmentProvider.REQUEST).putExtra("prewarmConfig", true).putExtra("wifiPrewarmAllowed", true));
        screen(); assertEquals(0, wifi.requests); // Config alone grants no endpoint.
        command(data); screen();
        assertNotNull(get("reply")); assertTrue((boolean)get("wifiPrewarmAllowed")); assertEquals(1, wifi.requests);
    }
    @Test public void lateClearRemovesOldEndpointButCannotUndoANewerEnableConfig() throws Exception {
        request(true, false);
        Intent clear = new Intent(EnvironmentProvider.REQUEST).putExtra("clear", true)
                .putExtra("wifiPrewarmRevision", ++revision);
        Intent data = new Intent(EnvironmentProvider.REQUEST).putExtra("reply", new ResultReceiver(null))
                .putExtra("wifiPrewarmAllowed", false).putExtra("wifiPrewarmRevision", ++revision);
        command(new Intent(EnvironmentProvider.REQUEST).putExtra("prewarmConfig", true).putExtra("wifiPrewarmAllowed", true));
        command(clear); assertNull(get("reply")); assertTrue((boolean)get("wifiPrewarmAllowed"));
        screen(); assertEquals(0, wifi.requests);
        command(data); screen(); assertEquals(1, wifi.requests);
    }
    @Test public void screenAfterActiveRequestSharesCooldownButNextActiveStillRuns0916() throws Exception {
        assertTrue(collector.retire());
        collector = WifiManagerFallback.collector(context);
        shadowOf(((Handler)get("handler")).getLooper()).pause();
        shadowOf(context.getSystemService(android.os.PowerManager.class)).setIsInteractive(true);
        request(true, true); completion(false); assertEquals(1, wifi.requests);
        idle(10000); screen(); event(new Intent(Intent.ACTION_USER_PRESENT)); assertEquals(1, wifi.requests);
        request(true, true); assertEquals(2, wifi.requests); completion(false);
        long secondActive = SystemClock.elapsedRealtime();
        idle(19999); screen(); assertEquals(2, wifi.requests);
        idle(1); assertEquals(secondActive + 20000, SystemClock.elapsedRealtime());
        assertEquals(3, wifi.requests);
        for (int i = 0; i < 10; i++) { screen(); event(new Intent(Intent.ACTION_USER_PRESENT)); }
        assertEquals(3, wifi.requests);
        assertEquals(1L, packet().getLong("wifiPrewarms"));
        assertTrue(packet().getString("wifiScanStatus").contains("主动请求/接受=2/2"));
        idle(6000); request(true, true); assertEquals(4, wifi.requests);
        long thirdActive = SystemClock.elapsedRealtime();
        screen(); assertEquals(4, wifi.requests);
        assertEquals(1L, packet().getLong("wifiPrewarms"));
        assertTrue(packet().getString("wifiScanStatus").contains("主动请求/接受=3/3"));
        idle(19999); assertEquals(4, wifi.requests); idle(1);
        assertEquals(thirdActive + 20000, SystemClock.elapsedRealtime());
        assertEquals(5, wifi.requests); assertEquals(2L, packet().getLong("wifiPrewarms"));
    }
    @Test public void readingFreshCacheDoesNotSpendTheNextRealPrewarmOpportunity0916() throws Exception {
        long observed = SystemClock.elapsedRealtime() - 2000;
        wifi.setScanResults(List.of(ap(observed))); request(true, false);
        String identity = packet().getBundle("signalMeasurements").getString(WIFI);
        screen(); assertEquals(0, wifi.requests); assertEquals(-1L, packet().getLong("wifiPrewarmAt"));
        idle(3000); screen(); assertEquals(1, wifi.requests);
        assertEquals(observed, packet().getBundle("signalTimes").getLong(WIFI));
        assertEquals(identity, packet().getBundle("signalMeasurements").getString(WIFI));
        assertEquals(1L, packet().getLong("wifiPrewarms"));
    }
    @Test public void unavailableRadioDoesNotSpendTheNextEnabledPrewarmOpportunity0916() throws Exception {
        request(true, false); wifiManager.setWifiEnabled(false); screen(); assertEquals(0, wifi.requests);
        wifiManager.setWifiEnabled(true);
        event(new Intent(WifiManager.WIFI_STATE_CHANGED_ACTION)
            .putExtra(WifiManager.EXTRA_PREVIOUS_WIFI_STATE, WifiManager.WIFI_STATE_ENABLING)
            .putExtra(WifiManager.EXTRA_WIFI_STATE, WifiManager.WIFI_STATE_ENABLED));
        assertEquals(1, wifi.requests); assertEquals("accepted", packet().getString("wifiRequestState"));
    }
    @Test public void laterDeviceScanCannotRewriteARejectedRequestAsAcceptedOrDenied0916() throws Exception {
        request(true, false); wifi.accepted = false; screen();
        assertEquals("rejected", packet().getString("wifiRequestState")); assertEquals("", packet().getString("wifiRequestError"));
        long at = SystemClock.elapsedRealtime(); idle(1000); wifi.setScanResults(List.of(ap(at))); completion(true);
        assertEquals("observed", packet().getString("wifiObservationState"));
        assertEquals("rejected", packet().getString("wifiRequestState"));
        assertTrue(packet().getString("wifiScanStatus").contains("未接受=1"));
        assertTrue(packet().getString("wifiScanStatus").contains("预热接受=0"));
        assertEquals(at, packet().getBundle("signalTimes").getLong(WIFI));
    }
    @Test public void deniedRequestRemainsDiagnosableAfterIndependentScanSucceeds0916() throws Exception {
        wifi.requestFailure = new SecurityException("denied by platform"); request(true, true);
        assertEquals("denied", packet().getString("wifiRequestState"));
        assertEquals("SecurityException", packet().getString("wifiRequestError"));
        long at = SystemClock.elapsedRealtime(); idle(1000); wifi.setScanResults(List.of(ap(at))); completion(true);
        assertEquals("observed", packet().getString("wifiObservationState"));
        assertEquals("denied", packet().getString("wifiRequestState"));
        assertEquals("SecurityException", packet().getString("wifiRequestError"));
        assertTrue(packet().getString("wifiScanStatus").contains("主动请求/接受=1/0"));
        assertTrue(packet().getString("wifiScanStatus").contains("未接受=0"));
        assertEquals(at, packet().getBundle("signalTimes").getLong(WIFI));
    }
    @Test public void failedBroadcastCannotInventDenialOfAnAcceptedRequest0916() throws Exception {
        request(true, true); completion(false);
        assertEquals("accepted", packet().getString("wifiRequestState"));
        assertEquals("pending", packet().getString("wifiObservationState"));
        assertTrue(packet().getBoolean("wifiInProgress"));
        assertEquals("", packet().getString("wifiRequestError"));
        assertTrue(packet().getString("wifiScanStatus").contains("主动请求/接受=1/1"));
    }
    @Test public void filteredPlatformRowsExposeWhyUpdatedBroadcastHasNoUsableAps0916() throws Exception {
        request(true, true); long now = SystemClock.elapsedRealtime();
        var stale = ap(now - 30000); var invalid = ap(now); invalid.BSSID = "not-a-bssid";
        var weak = ap(now); weak.level = -90;
        wifi.setScanResults(List.of(stale, invalid, weak)); completion(true);
        assertEquals(3, packet().getInt("wifiScanReceived")); assertEquals(0, packet().getInt("wifiScanUsable"));
        assertEquals("observed", packet().getString("wifiObservationState"));
        assertFalse(packet().getBundle("signals").containsKey(WIFI));
        assertTrue(packet().getString("wifiScanStatus").contains("读取/保留=3/0"));
        assertTrue(packet().getString("wifiScanStatus").contains("过滤旧时/无效/弱=1/1/1"));
    }
    @Test public void clearRemovesRequestFailureAndCooldownButDoesNotScheduleWork0916() throws Exception {
        wifi.accepted = false; request(true, true);
        assertEquals("rejected", packet().getString("wifiRequestState"));
        command(new Intent(EnvironmentProvider.REQUEST).putExtra("clear", true));
        assertEquals("idle", get("wifiRequestState")); assertEquals("", get("wifiRequestError"));
        assertEquals(-1L, get("wifiAttemptAt")); idle(60000); assertEquals(1, wifi.requests);
        wifi.accepted = true; request(true, false); screen(); assertEquals(2, wifi.requests);
    }
}
