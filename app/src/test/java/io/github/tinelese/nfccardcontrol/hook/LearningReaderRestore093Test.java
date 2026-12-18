package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import io.github.tinelese.nfccardcontrol.core.*;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** Restore uses the existing learned-reader distinction without weakening unknown/shared-reader conflicts. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class LearningReaderRestore093Test {
    private static final long WALL = 2_000_000_000_000L;
    private static final List<SmartEngine.Card> CARDS = List.of(new SmartEngine.Card("A", "A", true, ""), new SmartEngine.Card("B", "B", true, ""));
    private record Fixture(ObservationLedger ledger, SmartEngine engine, DailyLearning daily,
                           SmartEngine.Sample original, String recordId) {}
    private static Map<String,Integer> signals(String... readers) {
        Map<String,Integer> result = new LinkedHashMap<>(); result.put("w:shared-place", -50);
        for (String reader : readers) result.put("r:" + reader, -40);
        return Map.copyOf(result);
    }
    private static SmartEngine.Sample sample(String aid, String contact, Map<String,Integer> signals, long wall) {
        Map<String,String> measurements = new HashMap<>(); signals.keySet().forEach(key -> measurements.put(key, contact + ":" + key));
        var identity = new EvidenceIdentity(contact, "visit-" + contact, "measurement-" + contact, "",
            EvidenceIdentity.Origin.MANUAL, measurements);
        return new SmartEngine.Sample(aid, signals, 9, wall, true, true, true, identity);
    }
    private static SmartEngine.Frame frame(SmartEngine.Sample sample) {
        Map<String,Long> observed = new HashMap<>(); sample.signals().keySet().forEach(key -> observed.put(key, 1000L));
        return new SmartEngine.Frame(sample.signals(), Set.of(), 1000, sample.hour(), observed);
    }
    private static Fixture fixture(Map<String,Integer> originalSignals, Map<String,Integer> rivalSignals, boolean capsule, boolean raw) {
        ObservationLedger ledger = new ObservationLedger(); SmartEngine engine = new SmartEngine(); DailyLearning daily = new DailyLearning();
        SmartEngine.Sample original = sample("A", "original", originalSignals, WALL);
        var visit = ledger.record("delivery-original", "A", frame(original), WALL, false, false, original.identity());
        ledger.captureSamples(List.of(original)); visit = ledger.find(visit.recordId());
        ledger.revoke(visit.recordId(), visit.revision(), "用户撤销", WALL + 1000);
        SmartEngine.Sample rival = sample("B", "rival-one", rivalSignals, WALL + 2000);
        if (raw) engine.samples.add(rival);
        if (capsule) {
            engine.sceneMemory.absorb(List.of(rival, sample("B", "rival-two", rivalSignals, WALL + 3000)));
            assertEquals(1, engine.sceneMemory.snapshot().entries().size());
        }
        return new Fixture(ledger, engine, daily, original, visit.recordId());
    }
    private static LearningBrowserModel.State state(Fixture fixture) {
        return new LearningBrowserModel.State(fixture.ledger(), fixture.engine(), fixture.daily(), CARDS, WALL + 10000);
    }
    private static Bundle restore(Fixture fixture) {
        var visit = fixture.ledger().find(fixture.recordId());
        return LearningBrowserModel.action(state(fixture), LearningBrowserModel.observationId(visit), "restore", visit.revision());
    }
    private static void restored(Fixture fixture) {
        List<SmartEngine.Sample> rivals = List.copyOf(fixture.engine().samples); var capsules = fixture.engine().sceneMemory.snapshot();
        Bundle result = restore(fixture); assertEquals("OK", result.getString("code"));
        assertTrue(fixture.engine().samples.contains(fixture.original())); assertTrue(fixture.engine().samples.containsAll(rivals));
        assertEquals(capsules, fixture.engine().sceneMemory.snapshot());
        assertEquals(List.of(fixture.original()), fixture.ledger().find(fixture.recordId()).samples());
        assertTrue(fixture.ledger().find(fixture.recordId()).isActive());
    }
    private static void conflict(Fixture fixture) {
        List<SmartEngine.Sample> samples = List.copyOf(fixture.engine().samples); var capsules = fixture.engine().sceneMemory.snapshot();
        Bundle result = restore(fixture); assertEquals("CONFLICT", result.getString("code"));
        assertEquals(ObservationLedger.State.CONFLICT, fixture.ledger().find(fixture.recordId()).state());
        assertEquals(samples, fixture.engine().samples); assertEquals(capsules, fixture.engine().sceneMemory.snapshot());
        ArrayList<Bundle> rivals = result.getParcelableArrayList("conflicts"); assertNotNull(rivals); assertFalse(rivals.isEmpty());
        assertTrue(rivals.stream().allMatch(row -> "B".equals(row.getString("aid"))));
    }

    @Test public void separateObservedReadersAllowRestoreAtTheSameWirelessPlace() {
        restored(fixture(signals("door-a"), signals("door-b"), false, true));
    }
    @Test public void separateReadersAlsoAllowRestoreAgainstMixedRawAndCapsuleWitnesses() {
        restored(fixture(signals("door-a"), signals("door-b"), true, true));
    }
    @Test public void sharedReaderStillBlocksRestoreWithMixedRawAndCapsuleWitnesses() {
        conflict(fixture(signals("door-a", "shared-reader"), signals("door-b", "shared-reader"), true, true));
    }
    @Test public void missingReaderOnEitherSideStillBlocksRestore() {
        conflict(fixture(signals(), signals("door-b"), false, true));
        conflict(fixture(signals("door-a"), signals(), true, false));
    }
    @Test public void laterUnidentifiedRivalIsNotHiddenByAnotherDistinctReaderWitness() {
        Fixture fixture = fixture(signals("door-a"), signals("door-b"), true, true);
        fixture.engine().samples.add(sample("B", "unidentified", signals(), WALL + 4000));
        conflict(fixture);
    }
    @Test public void currentFormatReloadPreservesReaderDistinctionAndOriginalRestoration() throws Exception {
        Fixture before = fixture(signals("door-a"), signals("door-b"), true, true);
        var data = new LearningPersistence.Data(before.engine().samples, before.engine().trips, before.daily().tentative,
            before.ledger().visits, 0, 0, null, before.engine().sceneMemory.snapshot());
        var decoded = LearningPersistence.readDetailed(LearningPersistence.write(data));
        assertEquals(0, decoded.rejectedRows()); assertEquals(data, decoded.data());
        var ledger = new ObservationLedger(); var engine = new SmartEngine(); var daily = new DailyLearning();
        ledger.visits.addAll(decoded.data().visits()); engine.samples.addAll(decoded.data().samples());
        assertTrue(engine.sceneMemory.restore(decoded.data().scenes()));
        daily.revokeObservation(before.original().aid(), before.original().identity());
        restored(new Fixture(ledger, engine, daily, before.original(), before.recordId()));
    }
}
