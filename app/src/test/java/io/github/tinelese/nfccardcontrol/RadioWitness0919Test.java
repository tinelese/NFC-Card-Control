package io.github.tinelese.nfccardcontrol;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.net.wifi.SupplicantState;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ResultReceiver;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.tinelese.nfccardcontrol.core.EvidenceIdentity;
import io.github.tinelese.nfccardcontrol.core.IpcReceivers;
import io.github.tinelese.nfccardcontrol.core.ObservationLedger;
import io.github.tinelese.nfccardcontrol.core.RadioAcquisition;
import io.github.tinelese.nfccardcontrol.core.RawEnvironmentDetails;
import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import io.github.tinelese.nfccardcontrol.core.VisitTracker;
import io.github.tinelese.nfccardcontrol.hook.LearningPersistence;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.shadows.ShadowWifiInfo;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Collector, causal archive and consumer boundaries; no native time is replaced by receipt time. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = FrameworkResultReceiver.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class RadioWitness0919Test {
    private static final String ADDRESS = "12:34:56:78:90:AB", WIFI = "w:" + ADDRESS;
    private static final String OTHER_ADDRESS = "12:34:56:78:90:AC", OTHER = "w:" + OTHER_ADDRESS;
    private static final String AID = "0102030405";
    private static final long WALL = 2_000_000_000_000L;
    private Object collector;
    private WifiManager wifi;
    private WifiInfo connection;

    @Before public void setup() { ShadowSystemClock.advanceBy(Duration.ofSeconds(300)); }
    @After public void cleanup() throws Exception {
        if (collector != null) assertEquals(Boolean.TRUE, invoke(collector, "retire", new Class<?>[]{}));
    }
    private static long now() { return SystemClock.elapsedRealtime(); }
    private static void advance(long millis) { ShadowSystemClock.advanceBy(Duration.ofMillis(millis)); }
    private static Object field(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    private static void set(Object owner, String name, Object value) throws Exception {
        Field field = owner.getClass().getDeclaredField(name); field.setAccessible(true); field.set(owner, value);
    }
    private static Object invoke(Object owner, String name, Class<?>[] types, Object... args) throws Exception {
        Method method = owner.getClass().getDeclaredMethod(name, types); method.setAccessible(true); return method.invoke(owner, args);
    }
    private void startCollector() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        wifi = context.getSystemService(WifiManager.class); wifi.setWifiEnabled(true);
        connection = ShadowWifiInfo.newInstance(); shadowOf(connection).setBSSID(ADDRESS);
        shadowOf(connection).setSSID("Connected AP"); shadowOf(connection).setRssi(-42);
        shadowOf(connection).setSupplicantState(SupplicantState.COMPLETED); shadowOf(wifi).setConnectionInfo(connection);
        Constructor<?> constructor = Class.forName("io.github.tinelese.nfccardcontrol.hook.SystemEnvironment").getDeclaredConstructor(Context.class);
        constructor.setAccessible(true); collector = constructor.newInstance(context);
        set(collector, "reply", new ResultReceiver(null));
        shadowOf(((Handler) field(collector, "handler")).getLooper()).pause();
    }
    private static android.net.wifi.ScanResult scan(String address, long at, int level) {
        android.net.wifi.ScanResult result = new android.net.wifi.ScanResult(); result.BSSID = address;
        result.SSID = "Scan AP"; result.level = level; result.timestamp = at * 1000; result.frequency = 5200; return result;
    }
    private Bundle collect(android.net.wifi.ScanResult... results) throws Exception {
        shadowOf(wifi).setScanResults(List.of(results)); set(collector, "lastRequest", -1L);
        invoke(collector, "collect", new Class<?>[]{boolean.class}, false);
        return ((Bundle) field(collector, "packet")).deepCopy();
    }
    private static Bundle witnessed(long envelope, long sampled) {
        Bundle packet = new Bundle(), signals = new Bundle(), times = new Bundle(), ids = new Bundle(), details = new Bundle();
        String scanId = "collector:wifi:" + sampled * 1000;
        signals.putInt(WIFI, -42); times.putLong(WIFI, envelope); ids.putString(WIFI, "collector:connection:1");
        Bundle connection = RawEnvironmentDetails.create(envelope, "collector:connection:1");
        RawEnvironmentDetails.put(connection, "source", "connection"); details.putBundle(WIFI, connection);
        Bundle witness = new Bundle(), scan = RawEnvironmentDetails.create(sampled, scanId);
        RawEnvironmentDetails.put(scan, "source", "scan"); RawEnvironmentDetails.put(scan, "ssid", "Scan AP");
        witness.putString("key", WIFI); witness.putInt("level", -71); witness.putLong("observedAt", sampled);
        witness.putString("measurement", scanId); witness.putBundle("details", scan); witness.putString("ssid", "Scan AP");
        packet.putBundle("signals", signals); packet.putBundle("signalTimes", times); packet.putBundle("signalMeasurements", ids);
        packet.putBundle("signalDetails", details); packet.putBundle("sampledSignals", new Bundle());
        packet.putBundle("wifiAliases", new Bundle()); packet.putBundle("wifiScanWitness", witness);
        packet.putLong("at", envelope); packet.putString("collectorSession", "witness-0919");
        packet.putLong("collectorStartedAt", envelope - 10000); packet.putBoolean("collectorConnected", true); return packet;
    }
    private static void assertScan(Bundle packet, long sampled, String measurement, int level) {
        assertEquals(level, packet.getBundle("signals").getInt(WIFI));
        assertEquals(sampled, packet.getBundle("signalTimes").getLong(WIFI));
        assertEquals(measurement, packet.getBundle("signalMeasurements").getString(WIFI));
        assertTrue(packet.getBundle("sampledSignals").getBoolean(WIFI));
        Bundle detail = packet.getBundle("signalDetails").getBundle(WIFI);
        assertTrue(RawEnvironmentDetails.matches(detail, sampled, measurement)); assertEquals("scan", detail.getString("source"));
    }

    @Test public void expiredScanCannotEraseTheStillFreshConnectionAtHci() {
        long hci = now(), sampled = hci - 90001, connected = hci - 70000;
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        history.add(witnessed(connected, sampled), connected);
        for (Bundle packet : List.of(history.before(hci, hci), history.causalBefore(hci, hci))) {
            assertEquals(connected, packet.getBundle("signalTimes").getLong(WIFI));
            assertEquals("collector:connection:1", packet.getBundle("signalMeasurements").getString(WIFI));
            assertFalse(packet.getBundle("sampledSignals").getBoolean(WIFI));
        }
        assertScan(history.causalBefore(hci - 1, hci), sampled, "collector:wifi:" + sampled * 1000, -71);
    }

    @Test public void contactWindowSelectsTheScanOnlyWhenItWasMeasuredInsideThisStage() {
        long hci = now(), through = hci + 100;
        for (long scanAt : List.of(hci - 1, hci, hci + 1)) {
            RadioSnapshotHistory history = new RadioSnapshotHistory();
            history.add(witnessed(hci - 5, hci - 10), hci - 5);
            history.add(witnessed(hci + 20, scanAt), hci + 55);
            Bundle window = history.contactWindow(hci - 100, hci, through, through);
            if (scanAt > hci) assertScan(window, scanAt, "collector:wifi:" + scanAt * 1000, -71);
            else {
                assertEquals("collector:connection:1", window.getBundle("signalMeasurements").getString(WIFI));
                assertEquals(hci + 20, window.getBundle("signalTimes").getLong(WIFI));
            }
            assertEquals(hci + 55, window.getBundle("signalReceivedTimes").getLong(WIFI));
        }
    }

    @Test public void unnamedOptionalFieldSurvivesNeitherSnapshotNorDetailCopy() {
        long at = now();
        Bundle packet = witnessed(at, at - 5);
        packet.putString(null, "unused"); packet.getBundle("signals").putInt(null, -62);
        Bundle detail = packet.getBundle("signalDetails").getBundle(WIFI);
        detail.putString(null, "unused");
        RawEnvironmentDetails.put(detail, "name", "Office");
        packet.getBundle("signalDetails").putBundle(null, detail);
        Bundle cleaned = RawEnvironmentDetails.copyRowsExcept(packet.getBundle("signalDetails"), "b:");
        assertEquals("Office", cleaned.getBundle(WIFI).getString("name"));
        assertFalse(cleaned.containsKey(null));
        RadioSnapshotHistory history = new RadioSnapshotHistory();
        history.add(packet, at);
        history.add(packet, at + 1);
        assertEquals(1, history.size());
        Bundle before = history.before(at, at);
        assertFalse(before.containsKey(null));
        assertFalse(before.getBundle("signals").containsKey(null));
        assertScan(history.causalBefore(at, at + 1), at - 5, "collector:wifi:" + (at - 5) * 1000, -71);
    }

    @Test public void immediateReadRespectsOnlyAlreadyDeliveredInvalidationsAcrossPruning() {
        long now = now(), start = now - 17000, sampled = start - 50;
        for (boolean powerOff : List.of(false, true)) {
            RadioSnapshotHistory history = new RadioSnapshotHistory();
            history.add(witnessed(start, sampled), start);
            Bundle invalidate = witnessed(start + 20, sampled);
            invalidate.remove("wifiScanWitness");
            if (powerOff) invalidate.putBoolean("wifiEnabled", false);
            else {
                invalidate.putLong("wifiScanCompletedAt", start + 20); invalidate.putInt("wifiScanUsable", 0);
                invalidate.putString("wifiObservationState", "empty");
            }
            history.add(invalidate, start + 60);
            assertScan(history.before(start + 40, start + 60), sampled, "collector:wifi:" + sampled * 1000, -71);
            history.add(witnessed(start + 100, sampled), start + 100);
            history.add(witnessed(now - 1, sampled), now - 1);
            for (Bundle result : List.of(history.before(now, now), history.causalBefore(now, now))) {
                assertEquals("collector:connection:1", result.getBundle("signalMeasurements").getString(WIFI));
                assertFalse(result.getBundle("sampledSignals").getBoolean(WIFI));
            }
        }
    }

    @Test public void invalidatedScanWitnessCannotReplaceANewerConnectedObservation() {
        long hci = now();
        for (boolean poweredOff : List.of(false, true)) {
            RadioSnapshotHistory history = new RadioSnapshotHistory();
            Bundle earlier = witnessed(hci - 20, hci - 30);
            earlier.putBoolean("wifiEnabled", !poweredOff);
            if (!poweredOff) {
                earlier.putString("wifiObservationState", "empty");
                earlier.putInt("wifiScanUsable", 0); earlier.putLong("wifiScanCompletedAt", hci - 20);
            }
            for (String key : List.of("signals", "signalTimes", "signalMeasurements", "signalDetails"))
                earlier.putBundle(key, new Bundle());
            earlier.remove("wifiScanWitness"); history.add(earlier, hci - 20);
            Bundle connected = witnessed(hci - 1, hci - 30);
            history.add(connected, hci + 5);
            Bundle archived = history.causalBefore(hci, hci + 10);
            assertEquals("collector:connection:1", archived.getBundle("signalMeasurements").getString(WIFI));
            assertFalse(archived.getBundle("sampledSignals").getBoolean(WIFI));
            assertFalse("Boundary reconstruction must not see the invalidated scan a second time",
                    archived.containsKey("wifiScanWitness"));
        }
    }

    @Test public void newerConnectionStaysLiveWhileOriginalScanSurvivesTheHciArchive() throws Exception {
        startCollector(); long sampled = now() - 100;
        Bundle live = collect(scan(ADDRESS, sampled, -71)); long connectionAt = live.getBundle("signalTimes").getLong(WIFI);
        assertEquals(-42, live.getBundle("signals").getInt(WIFI)); assertTrue(connectionAt > sampled);
        assertFalse(live.getBundle("sampledSignals").getBoolean(WIFI));
        assertEquals("connection", live.getBundle("signalDetails").getBundle(WIFI).getString("source"));
        Bundle witness = live.getBundle("wifiScanWitness"); assertNotNull(witness);
        String id = witness.getString("measurement"); assertEquals(sampled, witness.getLong("observedAt"));
        RadioSnapshotHistory history = new RadioSnapshotHistory(); long received = now(); history.add(live, received);
        long hci = received + 10;
        assertScan(history.before(hci, hci), sampled, id, -71);
        Bundle archived = history.causalBefore(hci, hci + 3000); assertScan(archived, sampled, id, -71);
        assertEquals(received, archived.getBundle("signalReceivedTimes").getLong(WIFI));
        // The archive projection owns a copy; consuming it cannot rewrite the live context.
        assertEquals(-42, live.getBundle("signals").getInt(WIFI)); assertEquals(connectionAt, live.getBundle("signalTimes").getLong(WIFI));
    }

    @Test public void postHciOrLateDeliveredWitnessCannotBeBackdatedIntoTheOriginalTarget() {
        long hci = now(); RadioSnapshotHistory history = new RadioSnapshotHistory();
        Bundle future = witnessed(hci + 200, hci + 100); history.add(future, hci + 250);
        assertTrue(history.causalBefore(hci, hci + 3000).getBundle("signals").isEmpty());
        Bundle contact = history.contactWindow(hci - 100, hci, hci + 50, hci + 3000);
        assertTrue(contact.getBoolean("contactProjection")); assertTrue(contact.getBundle("signals").isEmpty());
        RadioSnapshotHistory late = new RadioSnapshotHistory(); late.add(witnessed(hci + 200, hci - 1), hci + 6501);
        assertTrue(late.causalBefore(hci, hci + 7000).isEmpty());
    }

    @Test public void repeatedCachedWitnessKeepsOneBoundaryAcquisitionDespiteNewConnectionHeartbeats() throws Exception {
        startCollector(); long sampled = now() - 100;
        Bundle first = collect(scan(ADDRESS, sampled, -71));
        Constructor<?> constructor = Class.forName("io.github.tinelese.nfccardcontrol.hook.WalletRuntime").getDeclaredConstructor(ClassLoader.class);
        constructor.setAccessible(true); Object wallet = constructor.newInstance(getClass().getClassLoader()), smart = field(wallet, "smart");
        set(smart, "salt", new byte[32]);
        Object firstCapture = invoke(smart, "capturePacket", new Class<?>[]{Bundle.class, Set.class, long.class}, first, Set.of(), now());
        SmartEngine.Frame firstBoundary = (SmartEngine.Frame) invoke(firstCapture, "boundaryFrame", new Class<?>[]{});
        @SuppressWarnings("unchecked") Map<String,String> firstIds = (Map<String,String>) invoke(firstCapture, "boundaryMeasurements", new Class<?>[]{});
        String key = firstIds.keySet().stream().filter(value -> value.startsWith("w:")).findFirst().orElseThrow();
        assertEquals(sampled, firstBoundary.observed().get(key).longValue()); assertEquals(-71, firstBoundary.signals().get(key).intValue());
        advance(100); Bundle second = collect(scan(ADDRESS, sampled, -71));
        assertTrue(second.getBundle("signalTimes").getLong(WIFI) > first.getBundle("signalTimes").getLong(WIFI));
        Object secondCapture = invoke(smart, "capturePacket", new Class<?>[]{Bundle.class, Set.class, long.class}, second, Set.of(), now());
        SmartEngine.Frame secondBoundary = (SmartEngine.Frame) invoke(secondCapture, "boundaryFrame", new Class<?>[]{});
        @SuppressWarnings("unchecked") Map<String,String> secondIds = (Map<String,String>) invoke(secondCapture, "boundaryMeasurements", new Class<?>[]{});
        assertEquals(firstIds, secondIds); assertEquals(sampled, secondBoundary.observed().get(key).longValue());
        VisitTracker tracker = new VisitTracker("witness-boot"); long home = sampled - 3000, off = sampled - 1000;
        SmartEngine.Frame homeFrame = new SmartEngine.Frame(Map.of("w:home", -50), Set.of(), home, 9, Map.of("w:home", home));
        tracker.begin("first", AID, homeFrame, Map.of("w:home", "home:1"), home, home, WALL + home, false);
        tracker.selected(AID, "choice", EvidenceIdentity.Origin.MODEL, home + 100, WALL + home + 100); tracker.off(off, WALL + off);
        tracker.observe(firstBoundary, firstIds, now() - 100, WALL + now() - 100);
        tracker.observe(secondBoundary, secondIds, now(), WALL + now());
        assertEquals(sampled, tracker.snapshot().sparse().firstAway().at());
        assertEquals(-1, tracker.snapshot().sparse().secondAway().at()); assertEquals(EvidenceIdentity.Origin.MODEL, tracker.origin());
    }

    @Test public void wifiOffAndReplacementMembershipRemoveTheWitnessWithoutUnioningOldAps() throws Exception {
        startCollector(); long sampled = now() - 100; Bundle first = collect(scan(ADDRESS, sampled, -71));
        assertNotNull(first.getBundle("wifiScanWitness")); RadioSnapshotHistory history = new RadioSnapshotHistory(); history.add(first, now());
        advance(10); shadowOf(connection).setSupplicantState(SupplicantState.DISCONNECTED);
        Bundle replaced = collect(scan(OTHER_ADDRESS, now() - 1, -60)); history.add(replaced, now());
        assertEquals(Set.of(OTHER), replaced.getBundle("signals").keySet()); assertFalse(replaced.containsKey("wifiScanWitness"));
        assertEquals(Set.of(OTHER), history.causalBefore(now(), now()).getBundle("signals").keySet());
        advance(10); shadowOf(connection).setSupplicantState(SupplicantState.COMPLETED);
        Bundle reconnected = collect(scan(ADDRESS, now() - 1, -71)); history.add(reconnected, now());
        assertNotNull(reconnected.getBundle("wifiScanWitness"));
        advance(10); wifi.setWifiEnabled(false); Bundle off = collect();
        assertFalse(off.getBundle("signals").containsKey(WIFI)); assertFalse(off.containsKey("wifiScanWitness"));
        history.add(off, now()); assertTrue(history.causalBefore(now(), now()).getBundle("signals").isEmpty());
    }

    @Test public void collectionDiagnosticsRoundTripWhileOrdinaryRadioDetailsRemainLimitedTo24() throws Exception {
        long at = now(); SmartEngine.Frame frame = new SmartEngine.Frame(Map.of(WIFI, -55), Set.of(), at, 9, Map.of(WIFI, at));
        Map<String,String> collection = new LinkedHashMap<>(); collection.put("snapshotAt", Long.toString(at));
        for (String key : List.of("wifiState", "bleState", "cellState")) collection.put(key, "observed");
        collection.put("wifiRequestState", "accepted");
        for (String key : List.of("wifiScanReceived", "wifiScanUsable", "bleWindowCount", "cellReceived", "cellCount",
                "cellStale", "cellInvalid", "cellWeak", "cellUnsupported", "wifiExpiredCount", "bleExpiredCount",
                "wifiScanEligible", "wifiScanOmitted", "wifiFilteredStale", "wifiFilteredInvalid", "wifiFilteredWeak")) collection.put(key, "1");
        for (String key : List.of("wifiError", "wifiConnectionError", "wifiRequestError", "bleError", "cellStatus", "cellListener", "collectorSession"))
            collection.put(key, "diagnostic");
        assertEquals(28, collection.size());
        for (String key : RadioAcquisition.WIFI_DIAGNOSTIC_LABELS.keySet()) collection.put(key, "1");
        assertTrue(collection.size() <= RadioAcquisition.MAX_FIELDS);
        Map<String,String> ordinary = new LinkedHashMap<>(); for (int i = 0; i < 24; i++) ordinary.put("field" + i, "value");
        Map<String,Map<String,String>> raw = Map.of(RadioAcquisition.RAW_KEY, collection, WIFI, ordinary);
        assertEquals(raw, ObservationLedger.freezeRawDetails(frame, raw));
        ObservationLedger.RawDetailsFit fitted = ObservationLedger.fitRawDetailsDetailed(frame, raw);
        assertEquals(0, fitted.invalidRows()); assertEquals(0, fitted.omittedRows()); assertEquals(raw, fitted.details());
        EvidenceIdentity identity = new EvidenceIdentity("contact", "visit", "measurement", "", EvidenceIdentity.Origin.PASSIVE, Map.of(WIFI, "wifi:1"));
        ObservationLedger ledger = new ObservationLedger();
        ObservationLedger.Visit visit = ledger.record("archive", AID, frame, WALL, false, false, identity, raw);
        String encoded = LearningPersistence.write(new LearningPersistence.Data(List.of(), List.of(), List.of(), List.of(visit), 0, 0));
        LearningPersistence.ReadResult restored = LearningPersistence.readDetailed(encoded);
        assertEquals(0, restored.rejectedRows()); assertEquals(List.of(visit), restored.data().visits());
        Map<String,String> oversized = new LinkedHashMap<>(ordinary); oversized.put("field24", "value");
        assertThrows(IllegalArgumentException.class, () -> ObservationLedger.freezeRawDetails(frame, Map.of(WIFI, oversized)));
        JSONObject tampered = new JSONObject(encoded);
        tampered.getJSONArray("visits").getJSONObject(0).getJSONObject("rawDetails").getJSONObject(WIFI).put("field24", "value");
        LearningPersistence.ReadResult rejected = LearningPersistence.readDetailed(tampered.toString());
        assertEquals(1, rejected.rejectedRows()); assertTrue(rejected.data().visits().isEmpty());
    }

    @Test public void providerNotifiesWitnessOnlyChangesButIgnoresItsUnchangedResend() {
        Context context = RuntimeEnvironment.getApplication(); PackageInfo info = new PackageInfo(); info.packageName = Contract.WALLET;
        info.applicationInfo = new ApplicationInfo(); info.applicationInfo.packageName = Contract.WALLET; info.applicationInfo.uid = 1027;
        shadowOf(context.getPackageManager()).installPackage(info); ShadowBinder.setCallingUid(1027);
        EnvironmentProvider provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        AtomicInteger notifications = new AtomicInteger(); Bundle subscription = new Bundle(); subscription.putString("subscription", "witness");
        subscription.putParcelable("reply", IpcReceivers.transport(new ResultReceiver(null) {
            @Override protected void onReceiveResult(int code, Bundle data) { notifications.incrementAndGet(); }
        }));
        assertTrue(provider.call("radioSubscribe", null, subscription).getBoolean("subscribed"));
        provider.call("request", null, new Bundle());
        var broadcasts = shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents();
        ResultReceiver reply = broadcasts.get(broadcasts.size() - 1).getParcelableExtra("reply", ResultReceiver.class); assertNotNull(reply);
        Bundle first = witnessed(now(), now() - 100); reply.send(0, first); shadowOf(Looper.getMainLooper()).idle(); assertEquals(1, notifications.get());
        Bundle newer = first.deepCopy(); Bundle witness = newer.getBundle("wifiScanWitness"); long sampled = now() - 50;
        String id = "collector:wifi:" + sampled * 1000; witness.putLong("observedAt", sampled); witness.putString("measurement", id);
        Bundle details = RawEnvironmentDetails.create(sampled, id); RawEnvironmentDetails.put(details, "source", "scan"); witness.putBundle("details", details);
        reply.send(0, newer); shadowOf(Looper.getMainLooper()).idle(); assertEquals(2, notifications.get());
        reply.send(0, newer.deepCopy()); shadowOf(Looper.getMainLooper()).idle(); assertEquals(2, notifications.get());
        assertEquals(id, provider.call("peek", null, null).getBundle("wifiScanWitness").getString("measurement"));
    }
}
