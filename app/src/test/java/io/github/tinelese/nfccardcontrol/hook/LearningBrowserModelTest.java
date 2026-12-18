package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import io.github.tinelese.nfccardcontrol.core.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.util.*;
import static org.junit.Assert.*;

/** Source contracts only until the final cloud validation of the complete feature. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class LearningBrowserModelTest {
    private static final long WALL = 2_000_000_000_000L;
    private static final Map<String,Integer> RADIO = Map.of("w:opaque-wifi", -51, "b:opaque-ble", -63);
    private static final Map<String,Integer> AWAY = Map.of("w:opaque-away", -50, "b:opaque-away", -60);
    private static final List<SmartEngine.Card> CARDS = List.of(new SmartEngine.Card("A", "公司", true, ""), new SmartEngine.Card("B", "车辆", true, ""));
    private static EvidenceIdentity identity(String contact, String measurement, EvidenceIdentity.Origin origin, Map<String,Integer> radio) {
        Map<String,String> features = new HashMap<>(); radio.keySet().forEach(key -> features.put(key, measurement + ":" + key));
        return new EvidenceIdentity(contact, "visit-" + contact, measurement, "episode", origin, features,
            origin == EvidenceIdentity.Origin.READER_REFERENCE ? "reference" : "");
    }
    private static SmartEngine.Frame frame(Map<String,Integer> radio, Set<String> near) {
        Map<String,Long> times = new HashMap<>(); radio.keySet().forEach(key -> times.put(key, 900L));
        return new SmartEngine.Frame(radio, near, 1000, 9, times, Map.of("w:", 950L));
    }
    private static SmartEngine.Sample sample(String aid, String contact, String measurement, Map<String,Integer> radio, long wall) {
        return new SmartEngine.Sample(aid, radio, 9, wall, false, true, true, identity(contact, measurement, EvidenceIdentity.Origin.MANUAL, radio));
    }
    private static ObservationLedger.Visit archive(ObservationLedger ledger, SmartEngine.Sample sample) {
        var visit = ledger.record("event-" + sample.identity().measurementId(), sample.aid(), frame(sample.signals(), Set.of()), sample.time(),
            false, sample.identity().origin() == EvidenceIdentity.Origin.NATIVE_RESULT, sample.identity());
        ledger.captureSamples(List.of(sample)); return ledger.find(visit.recordId());
    }
    private static LearningBrowserModel.State state(ObservationLedger ledger, SmartEngine engine, DailyLearning daily, long wall) {
        return new LearningBrowserModel.State(ledger, engine, daily, CARDS, wall);
    }
    private static ArrayList<Bundle> rows(Bundle bundle, String key) {
        ArrayList<Bundle> value = bundle.getParcelableArrayList(key); return value == null ? new ArrayList<>() : value;
    }
    private static Bundle clue(Bundle record, String kind) {
        return rows(record, "clues").stream().filter(row -> kind.equals(row.getString("kind"))).findFirst().orElseThrow();
    }
    private static String value(Bundle entry, String label) {
        return rows(entry, "fields").stream().filter(row -> label.equals(row.getString("label")))
            .map(row -> row.getString("value")).findFirst().orElseThrow();
    }
    private static String id(ObservationLedger.Visit visit) { return LearningBrowserModel.observationId(visit); }

    @Test public void detailsUseFrozenOriginalFieldsLevelsAndSamplingClocksWithoutCurrentBackfill() {
        ObservationLedger ledger = new ObservationLedger(); SmartEngine engine = new SmartEngine();
        Map<String,Integer> original = Map.of("w:opaque-old", -67, "b:opaque-beacon", -58, "t:opaque-cell", -91, "r:opaque-reader", -40);
        var source = identity("contact", "measurement", EvidenceIdentity.Origin.MANUAL, original);
        var visit = ledger.record("event", "A", frame(original, Set.of("A")), WALL, false, false, source,
            Map.of("w:opaque-old", Map.of("ssid", "Office Guest 5G", "bssid", "10:20:30:40:50:60")));
        engine.samples.add(sample("A", "current", "now", Map.of("w:current-only", -20), WALL + 5000));
        Bundle record = LearningBrowserModel.record(state(ledger, engine, new DailyLearning(), WALL + 5000), id(visit));
        Bundle wifi = rows(clue(record, "wifi"), "entries").get(0);
        assertEquals("Office Guest 5G", value(wifi, "SSID")); assertEquals("10:20:30:40:50:60", value(wifi, "BSSID"));
        assertEquals("-67 dBm", value(wifi, "信号强度"));
        String expected = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.CHINA).format(new Date(WALL - 100));
        assertEquals(expected, value(wifi, "单项采样时间"));
        assertEquals(1, clue(record, "wifi").getInt("count")); assertEquals(1, clue(record, "location").getInt("count"));
        Bundle reader = rows(clue(record, "reader"), "entries").get(0);
        assertEquals("-40", value(reader, "保存的特征值"));
        assertFalse(record.toString().contains("current-only"));
    }

    @Test public void missingOrFutureFeatureClocksStayUnknownAndEmptyNearCreatesNoLocation() {
        ObservationLedger ledger = new ObservationLedger(); SmartEngine engine = new SmartEngine();
        var frozen = new SmartEngine.Frame(RADIO, Set.of(), 1000, 9, Map.of("w:opaque-wifi", 1100L));
        var visit = ledger.record("event", "A", frozen, WALL, false, false,
            identity("c", "m", EvidenceIdentity.Origin.MANUAL, RADIO));
        Bundle record = LearningBrowserModel.record(state(ledger, engine, new DailyLearning(), WALL), id(visit));
        assertTrue(value(rows(clue(record, "wifi"), "entries").get(0), "单项采样时间").startsWith("未知"));
        assertTrue(value(rows(clue(record, "bluetooth"), "entries").get(0), "单项采样时间").startsWith("未知"));
        assertTrue(rows(record, "clues").stream().noneMatch(row -> "location".equals(row.getString("kind"))));
    }

    @Test public void longLivedOrphanSamplesAreBrowsableReadOnlyAndNotGivenSyntheticFeatureClocks() {
        ObservationLedger ledger = new ObservationLedger(); SmartEngine engine = new SmartEngine();
        var original = sample("A", "old", "old-measurement", RADIO, WALL - 100L * 86400000); engine.samples.add(original);
        var state = state(ledger, engine, new DailyLearning(), WALL); var rows = LearningBrowserModel.groupRows(state, "radio");
        assertEquals(1, rows.size()); String id = rows.get(0).getString("id"); assertTrue(id.startsWith("sample:"));
        assertEquals("active", rows.get(0).getString("status")); assertEquals(original.time(), rows.get(0).getLong("wall"));
        assertFalse(rows.get(0).getBoolean("canRevoke")); assertFalse(rows.get(0).getBoolean("canRestore"));
        Bundle record = LearningBrowserModel.record(state, id);
        assertTrue(value(rows(clue(record, "wifi"), "entries").get(0), "单项采样时间").startsWith("未知"));
        assertEquals("READ_ONLY", LearningBrowserModel.action(state, id, "revoke", 0).getString("code"));
        assertEquals(List.of(original), engine.samples);
    }

    @Test public void groupsCountActualUsableEvidenceOnceAndKeepWithdrawnRowsOutOfRadioCount() {
        ObservationLedger ledger = new ObservationLedger(); SmartEngine engine = new SmartEngine(); DailyLearning daily = new DailyLearning();
        var one = sample("A", "one", "one", RADIO, WALL); var two = sample("A", "two", "two", RADIO, WALL + 1000);
        var visit = archive(ledger, one); engine.samples.addAll(List.of(one, two)); engine.sceneMemory.absorb(List.of(one, two));
        var state = state(ledger, engine, daily, WALL + 2000);
        assertEquals(2, LearningBrowserModel.groupRows(state, "radio").size());
        assertEquals(2, LearningBrowserModel.overview(state).radioCount());
        ledger.revoke(visit.recordId(), visit.revision(), "撤销", WALL + 2000);
        assertEquals(1, LearningBrowserModel.groupRows(state, "radio").size());
        assertEquals(2, engine.samples.size()); // Listing does not mutate even an inconsistent external snapshot.
        var overview = LearningBrowserModel.overview(state);
        assertEquals(1, overview.radioCount());
        assertEquals(LearningBrowserModel.groupRows(state, "pending").size(), overview.pendingCount());
        assertEquals("revoked", overview.history().get(0).getString("status"));
        assertEquals("revoked", LearningBrowserModel.metadata(state, LearningBrowserModel.observationId(visit)).getString("status"));
    }

    @Test public void exactWithdrawalPreservesSameContactOtherMeasurementAndRehomesSceneSurvivors() {
        ObservationLedger ledger = new ObservationLedger(); SmartEngine engine = new SmartEngine(); DailyLearning daily = new DailyLearning();
        var target = sample("A", "contact", "first", RADIO, WALL);
        var sibling = sample("A", "contact", "second", RADIO, WALL + 1000);
        var peer = sample("A", "other-contact", "peer", RADIO, WALL + 2000);
        var otherCard = sample("B", "b", "b", AWAY, WALL + 3000);
        var visit = archive(ledger, target); engine.samples.addAll(List.of(target, sibling, otherCard));
        assertTrue(engine.sceneMemory.restore(new SceneMemory.Snapshot(SceneMemory.VERSION,
            List.of(new SceneMemory.Entry("scene-a", "A", List.of(target, peer))), 0)));
        var targetObservation = new DailyLearning.Observation("A", frame(RADIO, Set.of()), WALL, true, target.identity());
        var siblingObservation = new DailyLearning.Observation("A", frame(RADIO, Set.of()), WALL + 1000, true, sibling.identity());
        var peerObservation = new DailyLearning.Observation("A", frame(RADIO, Set.of()), WALL + 2000, true, peer.identity());
        daily.confirm(targetObservation); daily.confirm(siblingObservation); daily.tentative.addAll(List.of(targetObservation, peerObservation));
        Bundle result = LearningBrowserModel.action(state(ledger, engine, daily, WALL + 4000), id(visit), "revoke", visit.revision());
        assertEquals("OK", result.getString("code")); assertEquals(ObservationLedger.State.REVOKED, ledger.find(visit.recordId()).state());
        assertFalse(engine.samples.contains(target)); assertTrue(engine.samples.containsAll(List.of(sibling, peer, otherCard)));
        assertTrue(engine.sceneMemory.snapshot().entries().isEmpty());
        assertFalse(daily.tentative.contains(targetObservation));
        assertTrue(daily.reconcile(WALL + 5000).isEmpty()); // Mature, rehomed evidence does not train twice.
        assertTrue(daily.describe("A", frame(RADIO, Set.of()), WALL + 5000).contains("待确认 2/2"));
        assertTrue(engine.samples.containsAll(List.of(sibling, peer, otherCard)));
    }

    @Test public void restoringTrialKeepsOriginalFlagsIdentityTimeAndLastSeenAndDoesNotInventDailyAnchors() {
        ObservationLedger ledger = new ObservationLedger(); SmartEngine engine = new SmartEngine(); DailyLearning daily = new DailyLearning();
        var identity = identity("contact", "measurement", EvidenceIdentity.Origin.ASSOCIATION, RADIO);
        var original = new SmartEngine.Sample("A", RADIO, 9, WALL, true, false, false, identity, WALL + 500);
        var visit = archive(ledger, original); engine.samples.add(original);
        var state = state(ledger, engine, daily, WALL + 1000);
        assertEquals("OK", LearningBrowserModel.action(state, id(visit), "revoke", visit.revision()).getString("code"));
        var withdrawn = ledger.find(visit.recordId());
        Bundle restored = LearningBrowserModel.action(state(ledger, engine, daily, WALL + 6000), id(visit), "restore", withdrawn.revision());
        assertEquals("OK", restored.getString("code")); assertEquals(List.of(original), engine.samples);
        assertFalse(MemoryPolicy.established(engine.samples.get(0))); assertTrue(daily.tentative.isEmpty());
        assertEquals("trial", restored.getBundle("row").getString("status"));
        assertEquals("OK", LearningBrowserModel.action(state, id(visit), "restore", ledger.find(visit.recordId()).revision()).getString("code"));
        assertEquals(1, engine.samples.size());
    }

    @Test public void conflictingOtherCardSceneWitnessesQuarantineRestorationWithoutChangingTheirEvidence() {
        ObservationLedger ledger = new ObservationLedger(); SmartEngine engine = new SmartEngine(); DailyLearning daily = new DailyLearning();
        var target = sample("A", "a", "a", RADIO, WALL); var visit = archive(ledger, target);
        ledger.revoke(visit.recordId(), visit.revision(), "撤销", WALL + 1000); var withdrawn = ledger.find(visit.recordId());
        var b1 = sample("B", "b1", "b1", RADIO, WALL + 2000); var b2 = sample("B", "b2", "b2", RADIO, WALL + 3000);
        engine.sceneMemory.absorb(List.of(b1, b2)); var before = engine.sceneMemory.snapshot(); assertEquals(1, before.entries().size());
        var current = new LearningBrowserModel.State(ledger, engine, daily,
            List.of(CARDS.get(0), new SmartEngine.Card("B", "车辆", false, "")), WALL + 4000);
        Bundle result = LearningBrowserModel.action(current, id(visit), "restore", withdrawn.revision());
        assertEquals("CONFLICT", result.getString("code")); assertEquals(ObservationLedger.State.CONFLICT, ledger.find(visit.recordId()).state());
        assertFalse(rows(result, "conflicts").isEmpty()); assertEquals("B", rows(result, "conflicts").get(0).getString("aid"));
        assertTrue(engine.samples.isEmpty()); assertEquals(before, engine.sceneMemory.snapshot());
        for (Bundle conflict : rows(result, "conflicts")) assertNotNull(LearningBrowserModel.record(state(ledger, engine, daily, WALL + 4000), conflict.getString("id")));
    }

    @Test public void conflictingRestoreCanBeExplicitlyWithdrawnWithoutChangingTheRival() {
        ObservationLedger ledger = new ObservationLedger(); SmartEngine engine = new SmartEngine(); DailyLearning daily = new DailyLearning();
        var original = sample("A", "a", "a", RADIO, WALL); var visit = archive(ledger, original);
        ledger.revoke(visit.recordId(), visit.revision(), "撤销", WALL + 1000);
        var rival = sample("B", "b", "b", RADIO, WALL + 2000); engine.samples.add(rival);
        var current = state(ledger, engine, daily, WALL + 3000);
        Bundle conflict = LearningBrowserModel.action(current, id(visit), "restore", ledger.find(visit.recordId()).revision());
        assertEquals("CONFLICT", conflict.getString("code")); assertTrue(conflict.getBundle("row").getBoolean("canRevoke"));
        long revision = ledger.find(visit.recordId()).revision();
        Bundle revoked = LearningBrowserModel.action(current, id(visit), "revoke", revision);
        assertEquals("OK", revoked.getString("code")); assertEquals("revoked", revoked.getBundle("row").getString("status"));
        assertFalse(revoked.getBundle("row").getBoolean("canRevoke")); assertTrue(revoked.getBundle("row").getBoolean("canRestore"));
        assertTrue(ledger.find(visit.recordId()).revision() > revision); assertEquals(List.of(original), ledger.find(visit.recordId()).samples());
        assertEquals(List.of(rival), engine.samples); assertTrue(rows(revoked, "conflicts").isEmpty());
    }

    @Test public void exactWithdrawalRetractsBothTripEndpointsButRestoreDoesNotRebuildThem() {
        ObservationLedger ledger = new ObservationLedger(); SmartEngine engine = new SmartEngine(); DailyLearning daily = new DailyLearning();
        var original = sample("A", "contact", "first", RADIO, WALL);
        var sibling = sample("A", "contact", "second", AWAY, WALL + 1000);
        var visit = archive(ledger, original); engine.samples.addAll(List.of(original, sibling));
        var target = new SmartEngine.Trip("B", "A", RADIO, WALL, 5000, false, "source-b", "source-b-m", "contact", "first");
        var sameContact = new SmartEngine.Trip("C", "A", RADIO, WALL + 1000, 6000, true, "source-c", "source-c-m", "contact", "second");
        var otherContact = new SmartEngine.Trip("B", "A", RADIO, WALL + 2000, 7000, false, "source-b2", "source-b2-m", "other-contact", "other-target-m");
        var otherTarget = new SmartEngine.Trip("C", "B", AWAY, WALL + 3000, 8000, false, "source-c2", "source-c2-m", "contact", "first");
        var exactSource = new SmartEngine.Trip("A", "B", AWAY, WALL + 4000, 9000, false, "contact", "first", "later-target", "later-m");
        var otherSource = new SmartEngine.Trip("A", "B", AWAY, WALL + 5000, 10000, false, "another-source", "another-m", "another-target", "another-target-m");
        engine.trips.addAll(List.of(target, sameContact, otherContact, otherTarget, exactSource, otherSource));
        var retained = List.of(sameContact, otherContact, otherTarget, otherSource);
        var current = state(ledger, engine, daily, WALL + 6000);
        assertEquals("OK", LearningBrowserModel.action(current, id(visit), "revoke", visit.revision()).getString("code"));
        assertEquals(List.of(sibling), engine.samples); assertEquals(retained, engine.trips);
        assertEquals("OK", LearningBrowserModel.action(current, id(visit), "restore", ledger.find(visit.recordId()).revision()).getString("code"));
        assertTrue(engine.samples.containsAll(List.of(original, sibling))); assertEquals(retained, engine.trips);
    }

    @Test public void missingAndExpiredOriginalSnapshotsNeverBecomeNewLearning() {
        for (boolean expired : List.of(false, true)) {
            ObservationLedger ledger = new ObservationLedger(); SmartEngine engine = new SmartEngine(); DailyLearning daily = new DailyLearning();
            long observed = expired ? WALL - 8L * 86400000 : WALL;
            var source = identity("c", "m", EvidenceIdentity.Origin.ASSOCIATION, RADIO);
            var visit = ledger.record("event", "A", frame(RADIO, Set.of()), observed, false, false, source);
            if (expired) ledger.captureSamples(List.of(new SmartEngine.Sample("A", RADIO, 9, observed, true, false, false, source)));
            visit = ledger.find(visit.recordId()); ledger.revoke(visit.recordId(), visit.revision(), "撤销", WALL);
            var withdrawn = ledger.find(visit.recordId());
            Bundle result = LearningBrowserModel.action(state(ledger, engine, daily, WALL + 1000), id(visit), "restore", withdrawn.revision());
            assertEquals("CONFLICT", result.getString("code")); assertTrue(engine.samples.isEmpty());
            assertEquals(observed, ledger.find(visit.recordId()).wall());
        }
    }

    @Test public void revokedReaderReferenceAndUnavailableCardCannotBeRestoredIntoEffectiveModel() {
        ObservationLedger ledger = new ObservationLedger(); SmartEngine engine = new SmartEngine(); DailyLearning daily = new DailyLearning();
        var source = identity("c", "m", EvidenceIdentity.Origin.READER_REFERENCE, RADIO);
        ledger.allowReference("A", source.referenceId());
        var original = new SmartEngine.Sample("A", RADIO, 9, WALL, true, false, true, source);
        var visit = archive(ledger, original); ledger.revokeReference("A", "reference", WALL + 1000);
        Bundle result = LearningBrowserModel.action(state(ledger, engine, daily, WALL + 2000), id(visit), "restore", ledger.find(visit.recordId()).revision());
        assertEquals("CONFLICT", result.getString("code")); assertTrue(engine.samples.isEmpty());
        var manual = archive(ledger, sample("A", "manual", "manual", AWAY, WALL));
        ledger.revoke(manual.recordId(), manual.revision(), "撤销", WALL + 1000);
        result = LearningBrowserModel.action(new LearningBrowserModel.State(ledger, engine, daily, List.of(), WALL + 2000),
            id(manual), "restore", ledger.find(manual.recordId()).revision());
        assertEquals("CONFLICT", result.getString("code")); assertTrue(engine.samples.isEmpty());
    }

    @Test public void stalePagesDuplicateControlsAndExternalClearCannotApplyAnUnreviewedStateChange() {
        ObservationLedger ledger = new ObservationLedger(); SmartEngine engine = new SmartEngine(); DailyLearning daily = new DailyLearning();
        var original = sample("A", "c", "m", RADIO, WALL); var visit = archive(ledger, original); engine.samples.add(original);
        var state = state(ledger, engine, daily, WALL + 1000);
        assertEquals("OK", LearningBrowserModel.action(state, id(visit), "revoke", visit.revision()).getString("code"));
        assertEquals("STALE", LearningBrowserModel.action(state, id(visit), "restore", visit.revision()).getString("code"));
        long revision = ledger.find(visit.recordId()).revision();
        assertEquals("OK", LearningBrowserModel.action(state, id(visit), "revoke", revision).getString("code"));
        assertEquals(revision, ledger.find(visit.recordId()).revision());
        assertEquals("OK", LearningBrowserModel.action(state, id(visit), "restore", revision).getString("code"));
        engine.samples.clear(); engine.sceneMemory.clear();
        assertEquals("STALE", LearningBrowserModel.action(state, id(visit), "restore", ledger.find(visit.recordId()).revision()).getString("code"));
        assertTrue(engine.samples.isEmpty()); ledger.clear();
        assertEquals("NOT_FOUND", LearningBrowserModel.action(state, id(visit), "restore", revision).getString("code"));
    }

    @Test public void conflictingContentUnderTheSameAcquisitionIdentityIsNotSilentlyOverwritten() {
        ObservationLedger ledger = new ObservationLedger(); SmartEngine engine = new SmartEngine(); DailyLearning daily = new DailyLearning();
        var original = sample("A", "c", "m", RADIO, WALL); var visit = archive(ledger, original);
        ledger.revoke(visit.recordId(), visit.revision(), "撤销", WALL + 1000);
        var different = new SmartEngine.Sample("A", AWAY, 9, WALL, false, true, true, original.identity().withMeasurements(Map.of()));
        engine.samples.add(different);
        Bundle result = LearningBrowserModel.action(state(ledger, engine, daily, WALL + 2000), id(visit), "restore", ledger.find(visit.recordId()).revision());
        assertEquals("CONFLICT", result.getString("code")); assertEquals(List.of(different), engine.samples);
    }

    @Test public void exactWithdrawalRollsBackWhenOtherSceneEvidenceCannotFitWithoutEviction() {
        ObservationLedger ledger = new ObservationLedger(); SmartEngine engine = new SmartEngine(); DailyLearning daily = new DailyLearning();
        var target = sample("A", "target", "target", RADIO, WALL); var peer = sample("A", "peer", "peer", RADIO, WALL + 1000);
        var visit = archive(ledger, target); engine.sceneMemory.absorb(List.of(target, peer));
        for (int i = 0; i < 24; i++) engine.samples.add(sample("A", "raw-" + i, "raw-" + i, AWAY, WALL + 2000 + i));
        engine.trips.add(new SmartEngine.Trip("B", "A", RADIO, WALL, 5000, false, "source", "source-m", "target", "target"));
        var beforeSamples = List.copyOf(engine.samples); var beforeScenes = engine.sceneMemory.snapshot(); var beforeTrips = List.copyOf(engine.trips);
        Bundle result = LearningBrowserModel.action(state(ledger, engine, daily, WALL + 4000), id(visit), "revoke", visit.revision());
        assertEquals("CAPACITY", result.getString("code")); assertEquals(beforeSamples, engine.samples);
        assertEquals(beforeScenes, engine.sceneMemory.snapshot()); assertEquals(beforeTrips, engine.trips);
        assertTrue(ledger.find(visit.recordId()).isActive());
    }

    @Test public void restorationDoesNotRotateOtherWitnessesOutOfAFullSceneCapsule() {
        ObservationLedger ledger = new ObservationLedger(); SmartEngine engine = new SmartEngine(); DailyLearning daily = new DailyLearning();
        var original = sample("A", "original", "original", RADIO, WALL); var visit = archive(ledger, original);
        ledger.revoke(visit.recordId(), visit.revision(), "撤销", WALL + 1000);
        List<SmartEngine.Sample> witnesses = new ArrayList<>();
        for (int i = 0; i < SceneMemory.MAX_WITNESSES; i++) witnesses.add(sample("A", "peer-" + i, "peer-" + i, RADIO, WALL + 2000 + i));
        assertTrue(engine.sceneMemory.restore(new SceneMemory.Snapshot(SceneMemory.VERSION,
            List.of(new SceneMemory.Entry("full", "A", witnesses)), 0)));
        var before = engine.sceneMemory.snapshot();
        Bundle result = LearningBrowserModel.action(state(ledger, engine, daily, WALL + 4000), id(visit), "restore", ledger.find(visit.recordId()).revision());
        assertEquals("OK", result.getString("code")); assertEquals(List.of(original), engine.samples);
        assertEquals(before, engine.sceneMemory.snapshot());
    }

    @Test public void pendingQueueWithoutLedgerHasAStableReadOnlyDetailAndDoesNotChangeOnRead() {
        ObservationLedger ledger = new ObservationLedger(); SmartEngine engine = new SmartEngine(); DailyLearning daily = new DailyLearning();
        var original = new DailyLearning.Observation("A", frame(RADIO, Set.of()), WALL, false,
            identity("c", "m", EvidenceIdentity.Origin.EXPLORATION, RADIO)); daily.tentative.add(original);
        var state = state(ledger, engine, daily, WALL + 1000); var pending = LearningBrowserModel.historyRows(state);
        assertTrue(LearningBrowserModel.groupRows(state, "pending").isEmpty());
        assertEquals(1, pending.size()); assertTrue(pending.get(0).getString("id").startsWith("pending:"));
        assertFalse(pending.get(0).getBoolean("canRevoke"));
        assertNotNull(LearningBrowserModel.record(state, pending.get(0).getString("id")));
        assertEquals(List.of(original), daily.tentative); assertTrue(engine.samples.isEmpty()); assertTrue(ledger.visits.isEmpty());
    }
}
