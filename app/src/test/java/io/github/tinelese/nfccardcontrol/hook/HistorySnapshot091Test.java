package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import io.github.tinelese.nfccardcontrol.core.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.util.*;
import static org.junit.Assert.*;

/** Complete historical acquisitions must survive their smaller scene-memory witnesses. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class HistorySnapshot091Test {
    private static final long WALL = 2_000_000_000_000L;
    private static final List<SmartEngine.Card> CARDS = List.of(new SmartEngine.Card("A", "Card A", true, ""));
    private record Fixture(ObservationLedger ledger, SmartEngine engine, DailyLearning daily,
                           SmartEngine.Sample original, SmartEngine.Sample peer, String recordId) {}

    private static Map<String,Integer> signals() {
        Map<String,Integer> values = new TreeMap<>();
        for (int i = 0; i < 80; i++) values.put((i < 40 ? "w:" : "b:") + "radio-" + i, -45 - i % 18);
        return Map.copyOf(values);
    }
    private static SmartEngine.Frame frame(Map<String,Integer> signals) {
        Map<String,Long> observed = new HashMap<>(); signals.keySet().forEach(key -> observed.put(key, 900L));
        return new SmartEngine.Frame(signals, Set.of(), 1000, 9, observed, Map.of("w:", 950L, "b:", 950L));
    }
    private static SmartEngine.Sample sample(String contact, Map<String,Integer> signals, long wall) {
        Map<String,String> measurements = new HashMap<>();
        signals.keySet().forEach(key -> measurements.put(key, contact + ":" + key));
        EvidenceIdentity identity = new EvidenceIdentity(contact, "visit-" + contact, "measurement-" + contact,
            "episode-" + contact, EvidenceIdentity.Origin.MANUAL, measurements);
        return new SmartEngine.Sample("A", signals, 9, wall, true, true, true, identity);
    }
    private static SmartEngine.Sample subset(SmartEngine.Sample sample, int count) {
        Map<String,Integer> signals = new TreeMap<>(); Map<String,String> measurements = new TreeMap<>();
        sample.signals().keySet().stream().sorted().limit(count).forEach(key -> {
            signals.put(key, sample.signals().get(key)); measurements.put(key, sample.identity().measurementFor(key));
        });
        return new SmartEngine.Sample(sample.aid(), signals, sample.hour(), sample.time(), sample.inferred(), sample.directed(),
            sample.settled(), sample.identity().withMeasurements(measurements), sample.lastSeen());
    }
    private static Fixture fixture() { return fixture(""); }
    private static Fixture fixture(String referenceId) {
        var ledger = new ObservationLedger(); var engine = new SmartEngine(); var daily = new DailyLearning();
        var original = sample("first", signals(), WALL); var peer = sample("second", signals(), WALL + 1000);
        if (!referenceId.isEmpty()) {
            ledger.allowReference("A", referenceId);
            original = referenced(original, referenceId); peer = referenced(peer, referenceId);
        }
        var visit = ledger.record("delivery-first", "A", frame(original.signals()), original.time(), false, false, original.identity());
        for (var sample : List.of(original, peer)) engine.learn(sample.aid(), frame(sample.signals()), sample.time(),
            sample.inferred(), sample.directed(), sample.settled(), sample.identity());
        assertEquals(List.of(original, peer), engine.samples);
        assertEquals(1, engine.sceneMemory.snapshot().entries().size());
        var witnesses = engine.sceneMemory.snapshot().entries().get(0).witnesses();
        assertEquals(2, witnesses.size());
        for (var witness : witnesses) assertEquals(SceneMemory.MAX_SIGNALS, witness.signals().size());
        return new Fixture(ledger, engine, daily, original, peer, visit.recordId());
    }
    private static SmartEngine.Sample referenced(SmartEngine.Sample sample, String referenceId) {
        return new SmartEngine.Sample(sample.aid(), sample.signals(), sample.hour(), sample.time(), true, false, true,
            sample.identity().withReaderReference(referenceId), sample.lastSeen());
    }
    private static LearningBrowserModel.State state(Fixture fixture) {
        return new LearningBrowserModel.State(fixture.ledger(), fixture.engine(), fixture.daily(), CARDS, WALL + 5000);
    }
    private static ObservationLedger.Visit visit(Fixture fixture) { return fixture.ledger().find(fixture.recordId()); }
    private static Bundle action(Fixture fixture, String action) {
        return LearningBrowserModel.action(state(fixture), LearningBrowserModel.observationId(visit(fixture)), action, visit(fixture).revision());
    }
    private static LearningPersistence.Data snapshot(Fixture fixture) {
        return new LearningPersistence.Data(fixture.engine().samples, fixture.engine().trips, fixture.daily().tentative,
            fixture.ledger().visits, 0, 0, null, fixture.engine().sceneMemory.snapshot());
    }
    private static Fixture restart(Fixture fixture) throws Exception {
        var data = LearningPersistence.read(LearningPersistence.write(snapshot(fixture)));
        var ledger = new ObservationLedger(); ledger.visits.addAll(data.visits());
        var engine = new SmartEngine(); engine.samples.addAll(data.samples()); engine.trips.addAll(data.trips());
        assertTrue(engine.sceneMemory.restore(data.scenes()));
        var daily = new DailyLearning(); daily.tentative.addAll(data.pending());
        for (var visit : ledger.visits) if (!visit.isActive()) daily.revokeObservation(visit.aid(), visit.identity());
        return new Fixture(ledger, engine, daily, fixture.original(), fixture.peer(), fixture.recordId());
    }

    @Test public void rawAndActualCapsuleOrdersBothKeepTheCompleteAcquisition() {
        for (boolean reverse : List.of(false, true)) {
            var fixture = fixture(); var samples = new ArrayList<>(LearningBrowserModel.allSamples(state(fixture)));
            if (reverse) Collections.reverse(samples);
            fixture.ledger().captureSamples(samples);
            assertEquals(List.of(fixture.original()), visit(fixture).samples());
            var before = visit(fixture);
            Collections.reverse(samples); fixture.ledger().captureSamples(samples);
            assertEquals(before, visit(fixture)); // Repeated saves neither shrink evidence nor churn its revision.
        }
    }

    @Test public void revokeAndRestoreAcrossRestartsPreserveAllSignalsAndMeasurementIdentities() throws Exception {
        var fixture = fixture(); fixture.ledger().captureSamples(LearningBrowserModel.allSamples(state(fixture)));
        fixture = restart(fixture);
        assertEquals(List.of(fixture.original()), visit(fixture).samples());
        assertEquals("OK", action(fixture, "revoke").getString("code"));
        assertEquals(List.of(fixture.peer()), fixture.engine().samples);
        assertTrue(fixture.engine().sceneMemory.snapshot().entries().isEmpty());
        fixture = restart(fixture);
        assertEquals(List.of(fixture.original()), visit(fixture).samples());
        assertEquals("OK", action(fixture, "restore").getString("code"));
        assertTrue(visit(fixture).isActive()); assertEquals(2, fixture.engine().samples.size());
        assertTrue(fixture.engine().samples.containsAll(List.of(fixture.original(), fixture.peer())));
        fixture = restart(fixture);
        assertEquals(List.of(fixture.original()), visit(fixture).samples());
        assertTrue(fixture.engine().samples.contains(fixture.original()));
        assertEquals(80, fixture.original().identity().featureMeasurements().size());
    }

    @Test public void capacityRollbackDoesNotReplaceAnArchivedFullSampleWithItsCapsule() {
        var fixture = fixture(); fixture.ledger().captureSamples(LearningBrowserModel.allSamples(state(fixture)));
        fixture.engine().samples.clear();
        for (int i = 0; i < 24; i++) fixture.engine().samples.add(sample("unrelated-" + i,
            Map.of("w:away", -50, "b:away", -61), WALL + 2000 + i));
        var beforeSamples = List.copyOf(fixture.engine().samples); var beforeScenes = fixture.engine().sceneMemory.snapshot();
        var beforeVisit = visit(fixture);
        assertEquals("CAPACITY", action(fixture, "revoke").getString("code"));
        assertEquals(beforeSamples, fixture.engine().samples); assertEquals(beforeScenes, fixture.engine().sceneMemory.snapshot());
        assertEquals(beforeVisit, visit(fixture)); assertEquals(List.of(fixture.original()), visit(fixture).samples());
    }

    @Test public void strongerEvidenceAndExplicitSourceUpgradesStillTakePriorityOverSize() {
        var fixture = fixture(); var original = fixture.original(); var compact = subset(original, 64);
        var weakFull = new SmartEngine.Sample("A", original.signals(), 9, WALL, true, false, false, original.identity());
        fixture.ledger().captureSamples(List.of(weakFull, compact, weakFull));
        assertEquals(List.of(compact), visit(fixture).samples());
        var nativeIdentity = original.identity().withOrigin(EvidenceIdentity.Origin.NATIVE_RESULT);
        fixture.ledger().record("delivery-first", "A", frame(original.signals()), WALL, false, true, nativeIdentity);
        var nativeCompact = new SmartEngine.Sample("A", compact.signals(), 9, WALL, false, false, true,
            nativeIdentity.withMeasurements(compact.identity().featureMeasurements()));
        fixture.ledger().captureSamples(List.of(original, nativeCompact, original));
        assertEquals(List.of(nativeCompact), visit(fixture).samples());
        assertEquals(EvidenceIdentity.Origin.NATIVE_RESULT, visit(fixture).evidenceIdentity().origin());
        assertEquals(64, visit(fixture).samples().get(0).signals().size()); // No grafting from the old source.
    }

    @Test public void conflictingValuesOrMeasurementIdsCannotReplaceOrExtendSavedFacts() {
        for (boolean conflictingMeasurement : List.of(false, true)) {
            var fixture = fixture(); var original = fixture.original(); fixture.ledger().captureSamples(List.of(original));
            var compact = subset(original, 64); var signals = new HashMap<>(compact.signals());
            var measurements = new HashMap<>(compact.identity().featureMeasurements());
            String key = new TreeSet<>(signals.keySet()).first();
            if (conflictingMeasurement) measurements.put(key, "another-acquisition"); else signals.put(key, signals.get(key) - 5);
            var incompatible = new SmartEngine.Sample("A", signals, 9, WALL, true, true, true,
                compact.identity().withMeasurements(measurements), WALL + 1000);
            fixture.ledger().captureSamples(List.of(incompatible));
            assertEquals(List.of(original), visit(fixture).samples());
        }
    }

    @Test public void identicalAcquisitionStillKeepsItsLatestRecordedPresence() {
        var fixture = fixture(); var original = fixture.original();
        var refreshed = new SmartEngine.Sample("A", original.signals(), 9, WALL, true, true, true, original.identity(), WALL + 1000);
        fixture.ledger().captureSamples(List.of(original, refreshed, original));
        assertEquals(List.of(refreshed), visit(fixture).samples());
    }

    @Test public void unavailableParentPreservesWithdrawalsAndRequiresIndividualChildRestoration() {
        var fixture = fixture("parent"); var peer = fixture.peer();
        var sibling = fixture.ledger().record("delivery-second", "A", frame(peer.signals()), peer.time(), false, false, peer.identity());
        fixture.ledger().captureSamples(LearningBrowserModel.allSamples(state(fixture)));
        var originalVisit = visit(fixture);
        var siblingFixture = new Fixture(fixture.ledger(), fixture.engine(), fixture.daily(), peer, fixture.original(), sibling.recordId());
        assertEquals("OK", action(siblingFixture, "revoke").getString("code"));
        String withdrawalReason = visit(siblingFixture).reason();
        fixture.engine().revokeReference("A", "parent"); fixture.daily().revokeReference("A", "parent");
        fixture.ledger().quarantineReference("A", "parent", WALL + 6000);
        var quarantined = visit(fixture); var withdrawn = visit(siblingFixture);
        assertEquals(ObservationLedger.State.CONFLICT, quarantined.state()); assertTrue(quarantined.referenceRevoked());
        assertEquals("来源读卡器关联当前不可用，需要重新复核", quarantined.reason());
        assertEquals(originalVisit.identity(), quarantined.identity()); assertEquals(originalVisit.frame(), quarantined.frame());
        assertEquals(originalVisit.wall(), quarantined.wall()); assertEquals(List.of(fixture.original()), quarantined.samples());
        assertEquals(ObservationLedger.State.REVOKED, withdrawn.state()); assertTrue(withdrawn.referenceRevoked());
        assertEquals(withdrawalReason, withdrawn.reason()); assertEquals(List.of(peer), withdrawn.samples());
        fixture.ledger().quarantineReference("A", "parent", WALL + 7000);
        assertEquals(quarantined, visit(fixture)); assertEquals(withdrawn, visit(siblingFixture));
        assertFalse(fixture.ledger().allows("A", fixture.original().identity()));
        fixture.ledger().allowReference("A", "parent"); fixture.daily().allowReference("A", "parent");
        assertTrue(fixture.engine().samples.isEmpty()); assertFalse(fixture.ledger().allows("A", fixture.original().identity()));
        assertEquals("OK", LearningBrowserModel.action(new LearningBrowserModel.State(fixture.ledger(), fixture.engine(), fixture.daily(),
            CARDS, WALL + 9000), LearningBrowserModel.observationId(visit(fixture)), "restore", visit(fixture).revision()).getString("code"));
        assertEquals(List.of(fixture.original()), fixture.engine().samples); assertFalse(visit(fixture).referenceRevoked());
        assertEquals(withdrawn, visit(siblingFixture)); assertFalse(fixture.ledger().allows("A", peer.identity()));
    }

    @Test public void explicitWithdrawalAfterUnavailabilityRecordsTheConfirmedWithdrawalOnce() {
        var fixture = fixture("parent"); fixture.ledger().captureSamples(LearningBrowserModel.allSamples(state(fixture)));
        fixture.ledger().quarantineReference("A", "parent", WALL + 6000);
        var quarantined = visit(fixture);
        fixture.ledger().revokeReference("A", "parent", WALL + 7000);
        var revoked = visit(fixture);
        assertEquals(ObservationLedger.State.REVOKED, revoked.state()); assertTrue(revoked.referenceRevoked());
        assertEquals("来源读卡器引用已撤回", revoked.reason()); assertTrue(revoked.revision() > quarantined.revision());
        assertEquals(List.of(fixture.original()), revoked.samples());
        fixture.ledger().revokeReference("A", "parent", WALL + 8000); assertEquals(revoked, visit(fixture));
    }
}
