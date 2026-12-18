package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import io.github.tinelese.nfccardcontrol.core.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.util.*;
import static org.junit.Assert.*;

/** Restored evidence must supply the same support and conflicts before and after disk reload. Cloud execution only. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class LearningRestore092Test {
    private static final long WALL = 2_000_000_000_000L;
    private static final String PARENT = "reader-parent";
    private static final Map<String,Integer> RADIO = Map.of("w:office", -51, "b:entrance", -63);
    private static final List<SmartEngine.Card> CARDS = List.of(
        new SmartEngine.Card("A", "Card A", true, ""), new SmartEngine.Card("B", "Card B", true, ""));
    private record Fixture(ObservationLedger ledger, SmartEngine engine, DailyLearning daily,
                           SmartEngine.Sample original, String recordId) {}

    private static SmartEngine.Frame frame(long delta) {
        return new SmartEngine.Frame(RADIO, Set.of(), 1000 + delta, 9,
            Map.of("w:office", 900 + delta, "b:entrance", 950 + delta));
    }
    private static EvidenceIdentity identity(String contact, EvidenceIdentity.Origin origin) {
        return new EvidenceIdentity(contact, "visit-" + contact, "measurement-" + contact, "episode-" + contact,
            origin, Map.of("w:office", "wifi-" + contact, "b:entrance", "ble-" + contact),
            origin == EvidenceIdentity.Origin.READER_REFERENCE ? PARENT : "");
    }
    private static void allowParent(Fixture fixture) {
        fixture.ledger().clearReferencePermissions(); fixture.daily().clearReferencePermissions();
        fixture.ledger().allowReference("A", PARENT); fixture.daily().allowReference("A", PARENT);
    }
    private static LearningBrowserModel.State state(Fixture fixture, long delta) {
        return new LearningBrowserModel.State(fixture.ledger(), fixture.engine(), fixture.daily(), CARDS, WALL + delta);
    }
    private static Bundle action(Fixture fixture, String operation, long delta) {
        var visit = fixture.ledger().find(fixture.recordId());
        return LearningBrowserModel.action(state(fixture, delta), LearningBrowserModel.observationId(visit), operation, visit.revision());
    }
    private static Fixture restored(EvidenceIdentity.Origin origin) {
        var source = identity("original", origin);
        boolean trial = source.supportsTrialObservation(), trusted = origin == EvidenceIdentity.Origin.NATIVE_RESULT;
        var original = new SmartEngine.Sample("A", RADIO, 9, WALL, !trusted,
            origin == EvidenceIdentity.Origin.MANUAL, !trial, source, WALL + 50);
        var ledger = new ObservationLedger(); var engine = new SmartEngine(); var daily = new DailyLearning();
        if (origin == EvidenceIdentity.Origin.READER_REFERENCE) ledger.allowReference("A", PARENT);
        var visit = ledger.record("original-delivery", "A", frame(0), WALL, false, trusted, source);
        var fixture = new Fixture(ledger, engine, daily, original, visit.recordId()); allowParent(fixture);
        engine.samples.add(original); ledger.captureSamples(engine.samples);
        if (MemoryPolicy.established(original)) daily.confirm(new DailyLearning.Observation("A", frame(0), WALL, true, source));
        assertEquals("OK", action(fixture, "revoke", 1000).getString("code")); assertTrue(engine.samples.isEmpty());
        assertEquals("OK", action(fixture, "restore", 2000).getString("code"));
        assertEquals(List.of(original), engine.samples); assertTrue(daily.tentative.isEmpty());
        assertTrue(engine.trips.isEmpty()); assertTrue(engine.sceneMemory.snapshot().entries().isEmpty());
        return fixture;
    }
    private static LearningPersistence.Data data(Fixture fixture) {
        return new LearningPersistence.Data(fixture.engine().samples, fixture.engine().trips, fixture.daily().tentative,
            fixture.ledger().visits, 0, 0, null, fixture.engine().sceneMemory.snapshot());
    }
    /** Real format round trip, followed by the existing startup reconstruction of engine and daily evidence. */
    private static Fixture restart(Fixture fixture, long delta) throws Exception {
        var before = data(fixture); var decoded = LearningPersistence.readDetailed(LearningPersistence.write(before));
        assertEquals(0, decoded.rejectedRows()); assertEquals(0, decoded.overflowRows()); assertEquals(before, decoded.data());
        var saved = decoded.data(); var ledger = new ObservationLedger(); var engine = new SmartEngine(); var daily = new DailyLearning();
        ledger.visits.addAll(saved.visits()); engine.samples.addAll(saved.samples()); engine.trips.addAll(saved.trips());
        daily.tentative.addAll(saved.pending()); assertTrue(engine.sceneMemory.restore(saved.scenes())); engine.rebuildSceneMemory();
        for (var visit : ledger.visits) if (!visit.isActive()) daily.revokeObservation(visit.aid(), visit.identity());
        var loaded = new Fixture(ledger, engine, daily, fixture.original(), fixture.recordId()); allowParent(loaded);
        for (var sample : engine.samples) if (LearningMemory.established(sample) && MemoryPolicy.usable(sample, WALL + delta))
            daily.confirm(new DailyLearning.Observation(sample.aid(), new SmartEngine.Frame(sample.signals(), Set.of(), -1, sample.hour()),
                sample.time(), true, sample.identity()));
        for (var entry : engine.sceneMemory.snapshot().entries()) for (var sample : entry.witnesses())
            if (MemoryPolicy.usable(sample, WALL + delta)) daily.confirm(new DailyLearning.Observation(sample.aid(),
                new SmartEngine.Frame(sample.signals(), Set.of(), -1, sample.hour()), sample.time(), true, sample.identity()));
        assertTrue(daily.reconcile(WALL + delta).isEmpty()); return loaded;
    }
    private static DailyLearning.Result accept(Fixture fixture, String aid, EvidenceIdentity source, long delta) {
        return fixture.daily().accept(aid, frame(delta), source.origin() == EvidenceIdentity.Origin.READER_REFERENCE
            ? DailyLearning.Evidence.PROTOCOL_REFERENCE : DailyLearning.Evidence.REPORTED,
            WALL + delta, 1000 + delta, source.contactId(), source);
    }
    private static Set<String> measurements(DailyLearning.Result result) {
        Set<String> ids = new HashSet<>();
        for (var sample : result.samples()) assertTrue("One output per original measurement", ids.add(sample.identity().measurementId()));
        return ids;
    }
    private static void weak(DailyLearning.Result result, String measurement) {
        assertFalse(result.trusted()); assertFalse(result.directed()); assertEquals(1, result.samples().size());
        assertFalse(result.samples().get(0).settled()); assertEquals(Set.of(measurement), measurements(result));
    }
    private static void mature(DailyLearning.Result result, String... ids) {
        assertFalse(result.trusted()); assertFalse(result.directed()); assertEquals(ids.length, result.samples().size());
        assertTrue(result.samples().stream().allMatch(DailyLearning.Observation::settled));
        assertEquals(Set.of(ids), measurements(result));
    }

    @Test public void restoredMatureEvidenceSupportsTheNextIndependentContactEquallyAcrossRestart() throws Exception {
        for (var origin : List.of(EvidenceIdentity.Origin.PASSIVE, EvidenceIdentity.Origin.MANUAL,
                EvidenceIdentity.Origin.NATIVE_RESULT, EvidenceIdentity.Origin.READER_REFERENCE)) {
            var live = restored(origin); var loaded = restart(live, 3000);
            var next = identity("next", origin == EvidenceIdentity.Origin.READER_REFERENCE ? origin : EvidenceIdentity.Origin.PASSIVE);
            var beforeReload = accept(live, "A", next, 30000); var afterReload = accept(loaded, "A", next, 30000);
            mature(beforeReload, "measurement-original", "measurement-next"); assertEquals(beforeReload, afterReload);
            var old = beforeReload.samples().stream().filter(sample -> sample.identity().sameMeasurement(live.original().identity())).findFirst().orElseThrow();
            assertEquals(WALL, old.wall()); assertEquals(RADIO, old.frame().signals()); assertEquals(live.original().identity(), old.identity());
            assertEquals(List.of(live.original()), live.engine().samples); assertEquals(live.engine().samples, loaded.engine().samples);
            assertTrue(live.engine().trips.isEmpty()); assertTrue(loaded.engine().trips.isEmpty());
        }
    }

    @Test public void restoredMatureEvidencePreventsAnotherCardsSameScenePromotionAcrossRestart() throws Exception {
        for (var origin : List.of(EvidenceIdentity.Origin.MANUAL, EvidenceIdentity.Origin.READER_REFERENCE)) {
            var live = restored(origin); var loaded = restart(live, 3000);
            for (int i = 1; i <= 2; i++) {
                var rival = identity("rival-" + i, EvidenceIdentity.Origin.PASSIVE);
                var beforeReload = accept(live, "B", rival, i * 30000); var afterReload = accept(loaded, "B", rival, i * 30000);
                weak(beforeReload, rival.measurementId()); assertTrue(beforeReload.reason().contains("冲突"));
                assertEquals(beforeReload, afterReload);
            }
            assertTrue(live.daily().reconcile(WALL + 70000).isEmpty()); assertTrue(loaded.daily().reconcile(WALL + 70000).isEmpty());
            assertEquals(2, live.daily().tentative.size()); assertEquals(live.daily().tentative, loaded.daily().tentative);
            assertEquals(List.of(live.original()), live.engine().samples); assertEquals(live.engine().samples, loaded.engine().samples);
        }
    }

    @Test public void restoredTrialsNeverSupplyMatureSupportOrExtraVisitsAcrossRestart() throws Exception {
        for (var origin : List.of(EvidenceIdentity.Origin.ASSOCIATION)) {
            var live = restored(origin); var loaded = restart(live, 3000);
            var first = identity("first", EvidenceIdentity.Origin.PASSIVE); var second = identity("second", EvidenceIdentity.Origin.PASSIVE);
            var beforeFirst = accept(live, "A", first, 30000); var afterFirst = accept(loaded, "A", first, 30000);
            weak(beforeFirst, first.measurementId()); assertEquals(beforeFirst, afterFirst);
            var beforeSecond = accept(live, "A", second, 60000); var afterSecond = accept(loaded, "A", second, 60000);
            mature(beforeSecond, first.measurementId(), second.measurementId()); assertEquals(beforeSecond, afterSecond);
            assertFalse(measurements(beforeSecond).contains(live.original().identity().measurementId()));
            assertEquals(List.of(live.original()), live.engine().samples); assertEquals(live.engine().samples, loaded.engine().samples);
            assertFalse(MemoryPolicy.established(live.engine().samples.get(0)));
            assertTrue(live.engine().sceneMemory.snapshot().entries().isEmpty()); assertTrue(loaded.engine().sceneMemory.snapshot().entries().isEmpty());
        }
    }

    @Test public void delayedDuplicatesOfTheRestoredAcquisitionCannotBecomeIndependentSupport() throws Exception {
        var live = restored(EvidenceIdentity.Origin.PASSIVE); var loaded = restart(live, 3000);
        for (int i = 1; i <= 6; i++) {
            var beforeReload = accept(live, "A", live.original().identity(), i * 10000);
            var afterReload = accept(loaded, "A", loaded.original().identity(), i * 10000);
            assertEquals(beforeReload, afterReload);
            assertTrue(beforeReload.samples().stream().noneMatch(DailyLearning.Observation::settled));
            for (var sample : beforeReload.samples()) {
                assertEquals(WALL, sample.wall()); assertEquals(live.original().identity(), sample.identity());
            }
            assertTrue(live.daily().reconcile(WALL + i * 10000).isEmpty());
            assertTrue(loaded.daily().reconcile(WALL + i * 10000).isEmpty());
        }
        var next = identity("independent", EvidenceIdentity.Origin.PASSIVE);
        var beforeReload = accept(live, "A", next, 90000); var afterReload = accept(loaded, "A", next, 90000);
        mature(beforeReload, live.original().identity().measurementId(), next.measurementId()); assertEquals(beforeReload, afterReload);
        assertEquals(List.of(live.original()), live.engine().samples); assertEquals(live.engine().samples, loaded.engine().samples);
    }

    @Test public void revokingTheRestoredAcquisitionAgainRemovesItsSupportAndRejectsLateDelivery() throws Exception {
        for (var origin : List.of(EvidenceIdentity.Origin.MANUAL, EvidenceIdentity.Origin.READER_REFERENCE)) {
            var live = restored(origin); var loaded = restart(live, 3000);
            assertEquals("OK", action(live, "revoke", 4000).getString("code"));
            assertEquals("OK", action(loaded, "revoke", 4000).getString("code")); loaded = restart(loaded, 5000);
            assertTrue(live.engine().samples.isEmpty()); assertTrue(loaded.engine().samples.isEmpty());
            assertTrue(accept(live, "A", live.original().identity(), 10000).samples().isEmpty());
            assertTrue(accept(loaded, "A", loaded.original().identity(), 10000).samples().isEmpty());
            var first = identity("first-after-revoke", EvidenceIdentity.Origin.PASSIVE);
            var second = identity("second-after-revoke", EvidenceIdentity.Origin.PASSIVE);
            var beforeFirst = accept(live, "A", first, 30000); var afterFirst = accept(loaded, "A", first, 30000);
            weak(beforeFirst, first.measurementId()); assertEquals(beforeFirst, afterFirst);
            var beforeSecond = accept(live, "A", second, 60000); var afterSecond = accept(loaded, "A", second, 60000);
            mature(beforeSecond, first.measurementId(), second.measurementId()); assertEquals(beforeSecond, afterSecond);
            assertEquals(ObservationLedger.State.REVOKED, live.ledger().find(live.recordId()).state());
            assertEquals(ObservationLedger.State.REVOKED, loaded.ledger().find(loaded.recordId()).state());
        }
    }
}
