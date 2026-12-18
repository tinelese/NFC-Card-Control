package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowSystemClock;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.*;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static org.junit.Assert.*;

/** Real RF/HCI learning at device-scale uptime, followed by strict persistence and fail-closed diagnostics. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 36) @LooperMode(LooperMode.Mode.PAUSED)
public class Persistence0920Test {
    private static final long UPTIME = 301_613_256L, WALL = 2_000_000_000_000L;

    private static Bundle densePacket(long at) {
        Map<String,Integer> signals = new TreeMap<>(); Bundle aliases = new Bundle();
        for (int i = 0; i < 23; i++) {
            String wifi = String.format(Locale.ROOT, "w:02:11:22:33:44:%02x", i);
            signals.put(wifi, -50 - i); aliases.putString(wifi, "site-" + i);
            signals.put(String.format(Locale.ROOT, "b:02:22:33:44:55:%02x", i), -53 - i);
        }
        signals.put("w:02:aa:bb:cc:dd:01", -60); signals.put("b:02:aa:bb:cc:dd:02", -60);
        Bundle packet = FrameCapture097Test.packet(signals, at, "device-acquisition");
        packet.putBundle("wifiAliases", aliases);
        packet.getBundle("signalTimes").putLong("w:02:aa:bb:cc:dd:01", at - 90_001);
        packet.getBundle("signalTimes").putLong("b:02:aa:bb:cc:dd:02", at - 90_001);
        packet.putString("wifiObservationState", "observed"); packet.putString("bleObservationState", "observed");
        packet.putBoolean("cellInProgress", true); packet.putString("wifiRequestState", "rejected");
        for (String key : List.of("wifiScanReceived", "wifiScanUsable", "bleWindowCount", "cellReceived", "cellCount",
                "cellStale", "cellInvalid", "cellWeak", "cellUnsupported", "wifiScanEligible", "wifiScanOmitted",
                "wifiFilteredStale", "wifiFilteredInvalid", "wifiFilteredWeak")) packet.putInt(key, 0);
        for (String key : List.of("wifiError", "wifiConnectionError", "wifiRequestError", "bleError", "cellStatus",
                "cellListener", "collectorSession")) packet.putString(key, "original diagnostic");
        return packet;
    }

    @Test public void denseRealLearningAtLongUptimeRoundTripsAndReportsAnInvalidIdentityWithoutDroppingIt() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofMillis(UPTIME));
        FrameCapture097Test.Rig rig = new FrameCapture097Test.Rig(); rig.setup();
        try {
            rig.begin("device-scale-contact", densePacket(SystemClock.elapsedRealtime()));
            rig.fixture.waitMs(40); rig.hci(FrameCapture097Test.A, SystemClock.elapsedRealtime());
            Method outcome = SmartCoordinator.class.getDeclaredMethod("evidence", String.class, DailyLearning.Evidence.class);
            outcome.setAccessible(true); outcome.invoke(rig.smart, FrameCapture097Test.A, DailyLearning.Evidence.PARSED_SUCCESS);
            rig.finish();
            assertEquals(1, rig.ledger().visits.size()); assertEquals(1, rig.engine().samples.size());
            var visit = rig.ledger().visits.get(0);
            assertEquals(69, visit.frame().signals().size());
            assertEquals(23, visit.frame().signals().keySet().stream().filter(k -> k.startsWith("w:")).count());
            assertEquals(28, visit.rawDetails().get(RadioAcquisition.RAW_KEY).size());
            assertEquals(EvidenceIdentity.Origin.NATIVE_RESULT, visit.identity().origin());
            var stored = rig.fixture.context.getSharedPreferences("audit060_model", 0);
            var decoded = LearningPersistence.readDetailed(stored.getString("model", ""));
            assertEquals(0, decoded.rejectedRows()); assertEquals(0, decoded.overflowRows());
            assertEquals(rig.engine().samples, decoded.data().samples());
            assertEquals(rig.ledger().visits, decoded.data().visits());
            assertEquals(rig.daily().tentative, decoded.data().pending());
            assertEquals(((VisitTracker)get(rig.smart, "visits")).snapshot().contact(), decoded.data().tracker().contact());
            assertTrue(decoded.data().tracker().clock().elapsed() >= UPTIME);
            assertFalse(decoded.data().samples().get(0).inferred()); assertTrue(decoded.data().samples().get(0).settled());

            // Corrupt a real generated row, so the diagnostic test cannot pass by silently omitting it.
            var sample = decoded.data().samples().get(0);
            Map<String,String> mismatched = new HashMap<>(sample.identity().featureMeasurements());
            mismatched.put("w:private-absent-radio", "private-acquisition-value");
            var source = sample.identity();
            var brokenIdentity = new EvidenceIdentity(source.contactId(), source.visitId(), "different-private-acquisition",
                source.selectionEpisodeId(), source.origin(), mismatched, source.referenceId());
            var invalid = new SmartEngine.Sample(sample.aid(), sample.signals(), sample.hour(), sample.time(), sample.inferred(),
                sample.directed(), sample.settled(), brokenIdentity, sample.lastSeen());
            var snapshot = decoded.data();
            var damaged = new LearningPersistence.Data(List.of(invalid), snapshot.trips(), snapshot.pending(), snapshot.visits(),
                snapshot.automatic(), snapshot.inferred(), snapshot.tracker(), snapshot.scenes());
            var failure = assertThrows(LearningPersistence.WriteException.class, () -> LearningPersistence.write(damaged));
            assertEquals("MODEL_INVALID_SNAPSHOT", failure.code()); assertEquals("$.s[0].identity", failure.path());
            assertFalse(failure.getMessage().contains("private")); assertNotNull(failure.getCause());
            assertEquals(snapshot, LearningPersistence.read(stored.getString("model", "")));

            // Exercise the real transaction owner and both recovery paths, not just the JSON encoder.
            assertTrue(save(rig.smart)); // Freeze any clock-only refresh since the quiet learning commit.
            Map<String,?> committed = new HashMap<>(stored.getAll());
            long writes = (Long)get(rig.smart, "modelWrites");
            Review060RegressionTest.set(rig.smart, "persistenceStatus", "学习存储已恢复；隔离损坏行 1");
            Review060RegressionTest.set(rig.smart, "persistenceSourceStatus", "选择来源无法保存，本次来源未获持久确认");
            rig.engine().samples.set(0, invalid);
            assertFalse(save(rig.smart));
            assertEquals(committed, stored.getAll());
            String status = (String)get(rig.smart, "persistenceSaveStatus");
            assertTrue(status.contains("学习序列化")); assertTrue(status.contains("$.s[0].identity"));
            assertFalse(status.contains("private")); assertTrue((Boolean)get(rig.smart, "persistenceSaveFailed"));
            rig.engine().samples.set(0, sample);
            assertTrue(save(rig.smart)); assertEquals(writes, ((Long)get(rig.smart, "modelWrites")).longValue());
            assertEquals("学习及校准与已保存状态一致", get(rig.smart, "persistenceSaveStatus"));
            assertFalse((Boolean)get(rig.smart, "persistenceSaveFailed"));

            rig.engine().samples.set(0, invalid); assertFalse(save(rig.smart));
            var refreshed = new SmartEngine.Sample(sample.aid(), sample.signals(), sample.hour(), sample.time(), sample.inferred(),
                sample.directed(), sample.settled(), source, sample.lastSeen() + 1);
            rig.engine().samples.set(0, refreshed); assertTrue(save(rig.smart));
            assertEquals(writes + 1, ((Long)get(rig.smart, "modelWrites")).longValue());
            assertTrue(((String)get(rig.smart, "persistenceSaveStatus")).contains("学习及校准已保存"));
            assertFalse((Boolean)get(rig.smart, "persistenceSaveFailed"));
            assertEquals(List.of(refreshed), LearningPersistence.read(stored.getString("model", "")).samples());
            Method report = SmartCoordinator.class.getDeclaredMethod("persistenceReport"); report.setAccessible(true);
            String combined = (String)report.invoke(rig.smart);
            assertTrue(combined.contains("隔离损坏行 1")); assertTrue(combined.contains("来源未获持久确认"));
            assertTrue(combined.contains("学习及校准已保存")); assertFalse(combined.contains("学习序列化"));
        } finally { rig.close(); }
    }

    private static boolean save(SmartCoordinator smart) throws Exception {
        Method method = SmartCoordinator.class.getDeclaredMethod("save"); method.setAccessible(true);
        return (Boolean)method.invoke(smart);
    }

    @Test public void passiveHciAndPostHciArchiveKeepTheirOwnFramesAndIdentitiesThroughTheRealSave() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofMillis(UPTIME));
        FrameCapture097Test.Rig rig = new FrameCapture097Test.Rig(); rig.setup();
        try {
            ContactLearning0910Test.Broker.contact = ContactLearning0910Test.Broker.query = ContactLearning0910Test.Broker.pre = null;
            ContactLearning0910Test.Broker.causal = null;
            ContactLearning0910Test.Broker.contactCalls = ContactLearning0910Test.Broker.causalCalls = 0;
            ContactLearning0910Test.Broker.hciOffset = 0; ContactLearning0910Test.Broker.receiptAfterRead = "";
            ContactLearning0910Test.Broker.readerGeneration = -1; ContactLearning0910Test.Broker.clearCalls = 0;
            ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
                Robolectric.buildContentProvider(ContactLearning0910Test.Broker.class).create().get());
            rig.begin("passive-with-contact-archive", densePacket(SystemClock.elapsedRealtime()));
            rig.fixture.waitMs(40); long hci = SystemClock.elapsedRealtime(); rig.hci(FrameCapture097Test.A, hci);
            assertNotNull(get(rig.smart, "pendingLearning"));
            rig.fixture.waitMs(400); long received = SystemClock.elapsedRealtime();
            Map<String,Integer> laterSignals = new TreeMap<>();
            for (int i = 0; i < 11; i++)
                laterSignals.put(String.format(Locale.ROOT, "w:02:11:22:33:44:%02x", i), -48 - i);
            Bundle contactPacket = FrameCapture097Test.packet(laterSignals, hci + 200, "post-hci-acquisition");
            contactPacket.putLong("at", received); contactPacket.putLong("receivedAt", received);
            Bundle receipts = new Bundle(); laterSignals.keySet().forEach(key -> receipts.putLong(key, received));
            contactPacket.putBundle("signalReceivedTimes", receipts);
            ContactLearning0910Test.Broker.contact = contactPacket;
            rig.finish();
            assertEquals(1, rig.ledger().visits.size());
            ObservationLedger.Visit visit = rig.ledger().visits.get(0); ContactEvidence contact = visit.contactEvidence();
            assertNotNull(contact); assertFalse(contact.usedForLearning());
            assertEquals(EvidenceIdentity.Origin.UNATTRIBUTED, visit.identity().origin());
            assertEquals(69, visit.frame().signals().size()); assertEquals(11, contact.frame().signals().size());
            assertEquals(28, visit.rawDetails().get(RadioAcquisition.RAW_KEY).size());
            assertFalse(contact.rawDetails().containsKey(RadioAcquisition.RAW_KEY));
            assertEquals(11, contact.rawDetails().size());
            assertTrue(contact.rawDetails().values().stream().allMatch(row -> "post-hci-acquisition".equals(row.get("label"))));
            assertEquals(hci, visit.frame().elapsed()); assertEquals(hci, contact.hci());
            assertTrue(contact.frame().observed().values().stream().allMatch(at -> at == hci + 200));
            assertTrue(contact.received().values().stream().allMatch(at -> at == received));
            assertEquals(contact.frame().signals().keySet(), contact.identity().featureMeasurements().keySet());
            assertNotEquals(visit.identity().measurementId(), contact.identity().measurementId());
            assertTrue(rig.engine().samples.isEmpty());
            var pending = rig.daily().tentative;
            assertEquals(1, pending.size());
            assertEquals(visit.identity(), pending.get(0).identity());
            assertEquals(visit.frame().signals(), pending.get(0).frame().signals());
            assertTrue(save(rig.smart));
            var stored = rig.fixture.context.getSharedPreferences("audit060_model", 0);
            var decoded = LearningPersistence.readDetailed(stored.getString("model", ""));
            assertEquals(0, decoded.rejectedRows()); assertEquals(0, decoded.overflowRows());
            assertEquals(rig.ledger().visits, decoded.data().visits());
            assertEquals(contact, decoded.data().visits().get(0).contactEvidence());
            assertEquals(rig.engine().samples, decoded.data().samples()); assertEquals(rig.daily().tentative, decoded.data().pending());
            assertFalse((Boolean)get(rig.smart, "persistenceSaveFailed"));
        } finally { rig.close(); }
    }

    private static SmartEngine.Frame radioFrame(String site, long elapsed) {
        return new SmartEngine.Frame(Map.of("w:" + site, -50, "b:" + site, -55), Set.of(), elapsed, 14,
            Map.of("w:" + site, elapsed, "b:" + site, elapsed));
    }
    private static Map<String,String> measurements(String site, long elapsed) {
        return Map.of("w:" + site, "wifi-" + elapsed, "b:" + site, "ble-" + elapsed);
    }
    private static void roundTrip(VisitTracker tracker) throws Exception {
        var data = new LearningPersistence.Data(List.of(), List.of(), List.of(), List.of(), 0, 0, tracker.snapshot(), null);
        var decoded = LearningPersistence.readDetailed(LearningPersistence.write(data));
        assertEquals(0, decoded.rejectedRows()); assertEquals(0, decoded.trackerRejections()); assertEquals(data, decoded.data());
    }

    @Test public void productionTrackerDepartureAndReturnStatesStaySerializableAcrossEveryBoundary() throws Exception {
        VisitTracker tracker = new VisitTracker("boot-0920"); long at = UPTIME;
        tracker.begin("first-contact", "A", radioFrame("home", at), measurements("home", at), at, at, WALL, false);
        roundTrip(tracker);
        tracker.selected("A", "executed-request", EvidenceIdentity.Origin.MODEL, at + 10, WALL + 10); roundTrip(tracker);
        tracker.off(at + 100, WALL + 100); roundTrip(tracker);
        tracker.observe(radioFrame("away", at + 1000), measurements("away", at + 1000), at + 1000, WALL + 1000); roundTrip(tracker);
        tracker.observe(radioFrame("away", at + 2000), measurements("away", at + 2000), at + 2000, WALL + 2000);
        assertTrue(tracker.snapshot().departure().confirmed()); roundTrip(tracker);
        tracker.begin("return-contact", "A", radioFrame("home", at + 20000), measurements("home", at + 20000),
            at + 20000, at + 20000, WALL + 20000, false);
        assertEquals(EvidenceIdentity.Origin.PASSIVE, tracker.origin()); roundTrip(tracker);
        VisitTracker rebooted = new VisitTracker("different-boot");
        assertTrue(rebooted.restore(tracker.snapshot(), 1000, WALL + 30000)); roundTrip(rebooted);
    }
}
