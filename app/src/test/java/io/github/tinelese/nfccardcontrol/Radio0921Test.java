package io.github.tinelese.nfccardcontrol;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.ResultReceiver;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.core.ContinuationLearning;
import io.github.tinelese.nfccardcontrol.core.DailyLearning;
import io.github.tinelese.nfccardcontrol.core.EvidenceIdentity;
import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import io.github.tinelese.nfccardcontrol.hook.WifiManagerFallback;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.shadows.ShadowWifiManager;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Actual acquisition age gates both trial creation and queries; diagnostics do not own it. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = {Radio0921Test.Wifi.class, FrameworkResultReceiver.class})
public class Radio0921Test {
    private static final String WIFI = "w:12:34:56:78:90:AB", OTHER = "w:12:34:56:78:90:AC";
    private static final long WALL = 2_000_000_000_000L, HCI = 373585365;
    private static final List<SmartEngine.Card> CARDS = List.of(
        new SmartEngine.Card("A", "A", true, ""), new SmartEngine.Card("B", "B", true, ""));
    @Implements(WifiManager.class)
    public static class Wifi extends ShadowWifiManager {
        boolean accepted;
        int requests;
        @Override @Implementation protected boolean startScan() { requests++; return accepted; }
    }
    private Object collector;
    private WifiManager wifiManager;
    private Context context;
    @Before public void setup() { ShadowSystemClock.advanceBy(Duration.ofSeconds(300)); }
    @After public void cleanup() throws Exception {
        if (collector != null) assertEquals(Boolean.TRUE, call("retire", new Class<?>[]{}));
    }
    private Object get(String name) throws Exception {
        Field field = collector.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(collector);
    }
    private void set(String name, Object value) throws Exception {
        Field field = collector.getClass().getDeclaredField(name); field.setAccessible(true); field.set(collector, value);
    }
    private Object call(String name, Class<?>[] types, Object... args) throws Exception {
        Method method = collector.getClass().getDeclaredMethod(name, types); method.setAccessible(true);
        return method.invoke(collector, args);
    }
    private void start() throws Exception {
        context = RuntimeEnvironment.getApplication(); wifiManager = context.getSystemService(WifiManager.class);
        wifiManager.setWifiEnabled(true); shadowOf(wifiManager).setScanResults(List.of());
        collector = WifiManagerFallback.collector(context);
        set("reply", new ResultReceiver(null)); shadowOf(((Handler) get("handler")).getLooper()).pause();
    }
    private Bundle collect(android.net.wifi.ScanResult... rows) throws Exception {
        shadowOf(wifiManager).setScanResults(List.of(rows)); set("lastRequest", -1L);
        call("collect", new Class<?>[]{boolean.class}, false); return ((Bundle) get("packet")).deepCopy();
    }
    private void broadcast(boolean updated) throws Exception {
        ((BroadcastReceiver) get("passiveReceiver")).onReceive(context,
            new Intent(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).putExtra(WifiManager.EXTRA_RESULTS_UPDATED, updated));
        shadowOf(((Handler) get("handler")).getLooper()).idle();
    }
    private static android.net.wifi.ScanResult ap(long at) {
        android.net.wifi.ScanResult ap = new android.net.wifi.ScanResult();
        ap.BSSID = WIFI.substring(2); ap.SSID = "Measured AP"; ap.level = -55; ap.timestamp = at * 1000;
        return ap;
    }
    private static EvidenceIdentity identity(EvidenceIdentity.Origin origin, Map<String,Integer> values) {
        Map<String,String> ids = new LinkedHashMap<>(); values.keySet().forEach(key -> ids.put(key, "native:" + key));
        return new EvidenceIdentity("contact", "visit", "measurement", "selection", origin, ids);
    }
    private static SmartEngine.Frame frame(long at, Map<String,Long> observations) {
        Map<String,Integer> values = new LinkedHashMap<>(); observations.keySet().forEach(key -> values.put(key, -55));
        return new SmartEngine.Frame(values, Set.of(), at, 10, observations);
    }
    private static DailyLearning.Result accept(DailyLearning daily, SmartEngine.Frame frame, EvidenceIdentity.Origin origin, long at) {
        return daily.accept("A", frame, DailyLearning.Evidence.REPORTED, WALL, at, "contact", identity(origin, frame.signals()));
    }

    @Test public void rejectedRequestLaterReadsMeasuredCacheWithoutBackfillingPostHciWifi() throws Exception {
        start(); long hci = SystemClock.elapsedRealtime() + 1;
        call("requestWifi", new Class<?>[]{});
        Bundle initial = collect(ap(hci - 30001));
        assertEquals("rejected", initial.getString("wifiRequestState"));
        assertEquals("unavailable", initial.getString("wifiObservationState"));
        assertEquals(1, initial.getInt("wifiFilteredStale"));
        RadioSnapshotHistory history = new RadioSnapshotHistory(); history.add(initial, hci - 1);
        ShadowSystemClock.advanceBy(Duration.ofMillis(2000)); long measured = SystemClock.elapsedRealtime() - 100;
        shadowOf(wifiManager).setScanResults(List.of(ap(measured))); broadcast(false);
        Bundle later = ((Bundle) get("packet")).deepCopy();
        assertEquals("rejected", later.getString("wifiRequestState"));
        assertEquals("observed", later.getString("wifiObservationState"));
        assertFalse(later.getBoolean("wifiResultsUpdated")); assertFalse(later.containsKey("wifiScanCompletedAt"));
        assertEquals(1, later.getInt("wifiScanUsable"));
        assertEquals(measured, later.getBundle("signalTimes").getLong(WIFI));
        assertEquals(measured, later.getBundle("signalDetails").getBundle(WIFI).getLong("sampledElapsed"));
        assertEquals("The active window permits one retry after rejection", 2, ((Wifi) Shadow.extract(wifiManager)).requests);
        history.add(later, SystemClock.elapsedRealtime());
        assertFalse(history.causalBefore(hci, SystemClock.elapsedRealtime()).getBundle("signals").containsKey(WIFI));
    }

    @Test public void realLateDeliveryBeforeHciKeepsItsClockEvenAfterRequestRejection() throws Exception {
        start(); long hci = SystemClock.elapsedRealtime() + 100;
        call("requestWifi", new Class<?>[]{}); Bundle initial = collect();
        RadioSnapshotHistory history = new RadioSnapshotHistory(); history.add(initial, hci - 100);
        ShadowSystemClock.advanceBy(Duration.ofMillis(2000));
        Bundle later = collect(ap(hci - 10)); history.add(later, SystemClock.elapsedRealtime());
        Bundle projected = history.causalBefore(hci, SystemClock.elapsedRealtime());
        assertEquals(hci - 10, projected.getBundle("signalTimes").getLong(WIFI));
        assertEquals(later.getBundle("signalMeasurements").getString(WIFI), projected.getBundle("signalMeasurements").getString(WIFI));
        assertEquals("observed", later.getString("wifiObservationState"));
        assertEquals("rejected", later.getString("wifiRequestState"));
    }

    @Test public void cachedObservationDoesNotCompleteAcceptedPendingRequest() throws Exception {
        start(); ((Wifi) Shadow.extract(wifiManager)).accepted = true;
        call("requestWifi", new Class<?>[]{}); Bundle packet = collect(ap(SystemClock.elapsedRealtime() - 100));
        assertEquals("accepted", packet.getString("wifiRequestState"));
        assertEquals("observed", packet.getString("wifiObservationState")); assertTrue(packet.getBoolean("wifiInProgress"));
        assertFalse(packet.containsKey("wifiScanCompletedAt")); assertNotNull(get("wifiTimeout"));
    }

    @Test public void associationKeepsOnlyTenSecondMeasurementsAndTheirOwnIdentities() {
        SmartEngine.Frame source = frame(HCI, Map.of(WIFI, HCI - 32626, OTHER, HCI - 10000));
        DailyLearning.Result result = accept(new DailyLearning(), source, EvidenceIdentity.Origin.ASSOCIATION, HCI);
        assertEquals(1, result.samples().size()); DailyLearning.Observation trial = result.samples().get(0);
        assertEquals(Set.of(OTHER), trial.frame().signals().keySet());
        assertEquals(Map.of(OTHER, HCI - 10000), trial.frame().observed());
        assertEquals(Set.of(OTHER), trial.identity().featureMeasurements().keySet());
        assertEquals(2, source.signals().size()); assertFalse(trial.settled());
    }

    @Test public void associationRejectsOldOnlyMissingAndFutureMeasurementClocks() {
        for (long sampled : List.of(HCI - 10001, HCI - 32626, HCI + 1, -1L)) {
            SmartEngine.Frame source = frame(HCI, Map.of(WIFI, sampled));
            assertFalse(ContinuationLearning.measured(source, identity(EvidenceIdentity.Origin.ASSOCIATION, source.signals())));
            assertTrue(accept(new DailyLearning(), source, EvidenceIdentity.Origin.ASSOCIATION, HCI).samples().isEmpty());
        }
        SmartEngine.Frame noClock = new SmartEngine.Frame(Map.of(WIFI, -55), Set.of(), HCI, 10);
        assertTrue(accept(new DailyLearning(), noClock, EvidenceIdentity.Origin.ASSOCIATION, HCI).samples().isEmpty());
    }

    @Test public void passiveSeedFiltersTrialWhilePendingArchiveKeepsOriginalIndependentObservation() {
        DailyLearning daily = new DailyLearning(); SmartEngine.Frame source = frame(HCI, Map.of(WIFI, HCI - 32626, OTHER, HCI - 500));
        DailyLearning.Result result = accept(daily, source, EvidenceIdentity.Origin.PASSIVE, HCI);
        assertEquals(1, result.samples().size()); assertEquals(Set.of(OTHER), result.samples().get(0).frame().signals().keySet());
        assertEquals(EvidenceIdentity.Origin.PASSIVE, result.samples().get(0).identity().origin());
        assertEquals(1, daily.tentative.size()); assertEquals(source, daily.tentative.get(0).frame());
        assertEquals(Set.of(WIFI, OTHER), daily.tentative.get(0).identity().featureMeasurements().keySet());
    }

    @Test public void passiveOldOnlyRemainsArchivedWithoutEmittingTrialSample() {
        DailyLearning daily = new DailyLearning(); SmartEngine.Frame source = frame(HCI, Map.of(WIFI, HCI - 32626));
        assertTrue(accept(daily, source, EvidenceIdentity.Origin.PASSIVE, HCI).samples().isEmpty());
        assertEquals(1, daily.tentative.size()); assertEquals(source, daily.tentative.get(0).frame());
    }

    @Test public void explicitObservationTimeCannotBorrowOlderPacketElapsedForTrialAge() {
        SmartEngine.Frame source = frame(HCI - 9000, Map.of(WIFI, HCI - 10001));
        assertTrue(accept(new DailyLearning(), source, EvidenceIdentity.Origin.ASSOCIATION, HCI).samples().isEmpty());
        DailyLearning daily = new DailyLearning(); assertTrue(accept(daily, source, EvidenceIdentity.Origin.PASSIVE, HCI).samples().isEmpty());
        assertEquals(source, daily.tentative.get(0).frame());
    }

    @Test public void completeScanCannotSurviveAnOldOrUnidentifiedTrialMember() {
        Map<String,Integer> values = Map.of(WIFI, -55, OTHER, -55);
        SmartEngine.Frame source = new SmartEngine.Frame(values, Set.of(), HCI, 10,
            Map.of(WIFI, HCI - 32626, OTHER, HCI - 100), Map.of("w:", HCI));
        assertTrue(ContinuationLearning.radios(source, identity(EvidenceIdentity.Origin.ASSOCIATION, values)).completeScans().isEmpty());
        SmartEngine.Frame bothFresh = new SmartEngine.Frame(values, Set.of(), HCI, 10,
            Map.of(WIFI, HCI - 100, OTHER, HCI - 100), Map.of("w:", HCI));
        EvidenceIdentity partial = identity(EvidenceIdentity.Origin.ASSOCIATION, Map.of(OTHER, -55));
        assertTrue(ContinuationLearning.radios(bothFresh, partial).completeScans().isEmpty());
    }

    @Test public void queryAgeUsesSameTenSecondBoundaryAsTemplateFormation() {
        SmartEngine.Frame source = frame(HCI, Map.of(WIFI, HCI));
        SmartEngine engine = new SmartEngine(); DailyLearning.Observation trial =
            accept(new DailyLearning(), source, EvidenceIdentity.Origin.ASSOCIATION, HCI).samples().get(0);
        engine.learn("A", trial.frame(), WALL, true, false, false, trial.identity());
        assertTrue(ContinuationLearning.assess(CARDS, engine.samples, frame(HCI + 10000, Map.of(WIFI, HCI)), WALL + 10000).get("A").qualified());
        var expired = ContinuationLearning.assess(CARDS, engine.samples,
            frame(HCI + 10001, Map.of(WIFI, HCI, "b:fresh", HCI + 10001)), WALL + 10001);
        assertFalse(expired.containsKey("A") && expired.get("A").qualified());
    }

    @Test public void directEngineTrialEntryCannotBypassFormationAgeButMatureEvidenceRemainsIntact() {
        SmartEngine.Frame mixed = frame(HCI, Map.of(WIFI, HCI - 32626, OTHER, HCI - 100));
        for (EvidenceIdentity.Origin origin : List.of(EvidenceIdentity.Origin.ASSOCIATION, EvidenceIdentity.Origin.PASSIVE)) {
            SmartEngine engine = new SmartEngine(); engine.learn("A", mixed, WALL, true, false, false, identity(origin, mixed.signals()));
            assertEquals(1, engine.samples.size()); assertEquals(Set.of(OTHER), engine.samples.get(0).signals().keySet());
            assertEquals(Set.of(OTHER), engine.samples.get(0).identity().featureMeasurements().keySet());
            SmartEngine oldOnly = new SmartEngine(); SmartEngine.Frame old = frame(HCI, Map.of(WIFI, HCI - 32626));
            oldOnly.learn("A", old, WALL, true, false, false, identity(origin, old.signals())); assertTrue(oldOnly.samples.isEmpty());
        }
        SmartEngine established = new SmartEngine(); established.learn("A", mixed, WALL, false, false, true,
            identity(EvidenceIdentity.Origin.NATIVE_RESULT, mixed.signals()));
        assertEquals(mixed.signals(), established.samples.get(0).signals());
    }

    @Test public void missingHistoricalTimeCannotRemoveTheOriginalRival() {
        Map<String,Integer> values = Map.of(WIFI, -55);
        SmartEngine.Sample candidate = new SmartEngine.Sample("A", values, 10, WALL, true, false, false,
            identity(EvidenceIdentity.Origin.ASSOCIATION, values));
        SmartEngine.Sample rival = new SmartEngine.Sample("B", values, 10, WALL, true, false, false,
            identity(EvidenceIdentity.Origin.ASSOCIATION, values));
        var matches = ContinuationLearning.assess(CARDS, List.of(candidate, rival), frame(HCI, Map.of(WIFI, HCI)),
            WALL, HCI, sample -> sample.aid().equals("A") ? sample : null);
        assertTrue(matches.get("A").matched()); assertEquals(Set.of("B"), matches.get("A").rivals());
        assertFalse(matches.get("A").qualified()); assertFalse(matches.containsKey("B"));
    }

    @Test public void filteringPositiveTemplateCannotEraseItsOriginalBridgeToARival() {
        Map<String,Integer> original = Map.of(WIFI, -55, "b:bridge", -55);
        SmartEngine.Sample candidate = new SmartEngine.Sample("A", original, 10, WALL, true, false, false,
            identity(EvidenceIdentity.Origin.ASSOCIATION, original));
        Map<String,Integer> rivalValues = Map.of("b:bridge", -55);
        SmartEngine.Sample rival = new SmartEngine.Sample("B", rivalValues, 10, WALL, true, false, false,
            identity(EvidenceIdentity.Origin.ASSOCIATION, rivalValues));
        SmartEngine.Sample verified = new SmartEngine.Sample("A", Map.of(WIFI, -55), 10, WALL, true, false, false,
            identity(EvidenceIdentity.Origin.ASSOCIATION, Map.of(WIFI, -55)));
        var matches = ContinuationLearning.assess(CARDS, List.of(candidate, rival), frame(HCI, Map.of(WIFI, HCI)),
            WALL, HCI, sample -> sample.aid().equals("A") ? verified : null);
        assertTrue(matches.get("A").matched()); assertEquals(Set.of("B"), matches.get("A").rivals());
        assertFalse(matches.get("A").qualified());
    }
}
