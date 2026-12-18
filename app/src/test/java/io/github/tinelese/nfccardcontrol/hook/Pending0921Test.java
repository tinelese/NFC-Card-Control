package io.github.tinelese.nfccardcontrol.hook;

import io.github.tinelese.nfccardcontrol.core.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.util.*;
import static org.junit.Assert.*;

/** Real pending generation, history restoration and alias updates through the strict model codec. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class Pending0921Test {
    private static final long WALL = 2_000_000_000_000L, UPTIME = 373_580_000L;
    private static final Map<String,Integer> RADIO = Map.of("w:office", -51, "b:old", -63);
    private static final List<SmartEngine.Card> CARDS = List.of(new SmartEngine.Card("A", "Office", true, ""));

    private static EvidenceIdentity source(String suffix, EvidenceIdentity.Origin origin, Map<String,Integer> signals) {
        Map<String,String> measurements = new TreeMap<>();
        for (String key : signals.keySet()) measurements.put(key, "acquisition-" + suffix + ":" + key);
        return new EvidenceIdentity("contact-" + suffix, "visit-" + suffix, "packet-" + suffix,
            "episode-" + suffix, origin, measurements, origin == EvidenceIdentity.Origin.READER_REFERENCE ? "parent" : "");
    }
    private static SmartEngine.Frame frame(Map<String,Integer> signals, long at) {
        Map<String,Long> clocks = new TreeMap<>(); signals.keySet().forEach(key -> clocks.put(key, at - 20));
        return new SmartEngine.Frame(signals, Set.of(), at, 10, clocks, Map.of("w:", at - 10));
    }
    private static LearningPersistence.Data data(SmartEngine engine, DailyLearning daily, ObservationLedger ledger) {
        return new LearningPersistence.Data(engine.samples, engine.trips, daily.tentative, ledger.visits,
            0, 1, null, engine.sceneMemory.snapshot());
    }
    private static LearningPersistence.Data pending(DailyLearning.Observation row) {
        return new LearningPersistence.Data(List.of(), List.of(), List.of(row), List.of(), 0, 0);
    }
    private static void roundTrip(LearningPersistence.Data before) throws Exception {
        var decoded = LearningPersistence.readDetailed(LearningPersistence.write(before));
        assertEquals(0, decoded.rejectedRows()); assertEquals(0, decoded.overflowRows());
        assertEquals(0, decoded.trackerRejections()); assertEquals(before, decoded.data());
    }

    @Test public void realQuietLearningRevokeRestoreAndAliasUpdateKeepAllFourPendingRowsSerializable() throws Exception {
        var engine = new SmartEngine(); var daily = new DailyLearning(); var ledger = new ObservationLedger();
        // Three earlier ordinary pending observations make the restored acquisition pending[3].
        for (int i = 0; i < 3; i++) {
            Map<String,Integer> signals = Map.of("w:waiting-" + i, -52);
            var identity = source("waiting-" + i, EvidenceIdentity.Origin.EXPLORATION, signals);
            daily.accept("A", frame(signals, UPTIME + i), DailyLearning.Evidence.REPORTED,
                WALL + i, UPTIME + i, identity.contactId(), identity);
        }
        var identity = source("passive", EvidenceIdentity.Origin.PASSIVE, RADIO);
        var captured = frame(RADIO, UPTIME + 100);
        var result = daily.accept("A", captured, DailyLearning.Evidence.REPORTED,
            WALL + 100, UPTIME + 100, identity.contactId(), identity);
        assertEquals(1, result.samples().size()); assertFalse(result.trusted());
        var learned = result.samples().get(0);
        engine.learn(learned.aid(), learned.frame(), learned.wall(), !result.trusted(), result.directed(),
            learned.settled(), learned.identity());
        assertEquals(1, engine.samples.size()); var originalSample = engine.samples.get(0);
        assertTrue(MemoryPolicy.trialEvidence(originalSample)); assertFalse(MemoryPolicy.established(originalSample));
        var recorded = ledger.record("real-quiet-delivery", "A", captured, WALL + 100, false, false, identity);
        ledger.captureSamples(engine.samples);
        assertEquals(4, daily.tentative.size()); roundTrip(data(engine, daily, ledger));

        var state = new LearningBrowserModel.State(ledger, engine, daily, CARDS, WALL + 1000);
        String id = LearningBrowserModel.observationId(recorded);
        assertEquals("OK", LearningBrowserModel.action(state, id, "revoke", ledger.find(recorded.recordId()).revision()).getString("code"));
        assertEquals(3, daily.tentative.size()); assertTrue(engine.samples.isEmpty());
        assertEquals("OK", LearningBrowserModel.action(state, id, "restore", ledger.find(recorded.recordId()).revision()).getString("code"));
        assertEquals(List.of(originalSample), engine.samples); assertEquals(4, daily.tentative.size());
        var restored = daily.tentative.get(3);
        assertEquals(-1, restored.frame().elapsed()); assertTrue(restored.frame().observed().isEmpty());
        assertEquals(identity, restored.identity()); assertEquals(originalSample.time(), restored.wall());
        roundTrip(data(engine, daily, ledger));

        Map<String,String> aliases = Map.of("b:old", "b:stable");
        engine.remapSignals(aliases); daily.remapSignals(aliases); ledger.remapSignals(aliases);
        var remapped = daily.tentative.get(3);
        assertEquals(4, daily.tentative.size()); assertEquals(1, engine.samples.size());
        assertEquals(-1, remapped.frame().elapsed()); assertTrue(remapped.frame().observed().isEmpty());
        assertTrue(remapped.frame().current(UPTIME + 3000).signals().isEmpty());
        assertEquals(Map.of("w:office", -51, "b:stable", -63), remapped.frame().signals());
        assertEquals(identity.measurementFor("b:old"), remapped.identity().measurementFor("b:stable"));
        assertEquals(identity.contactId(), remapped.identity().contactId());
        assertEquals(identity.measurementId(), remapped.identity().measurementId());
        assertEquals(identity.visitId(), remapped.identity().visitId()); assertEquals(restored.wall(), remapped.wall());
        assertEquals(captured, ledger.find(recorded.recordId()).frame());
        assertFalse(MemoryPolicy.established(engine.samples.get(0)));
        assertEquals(originalSample.time(), engine.samples.get(0).time());
        assertEquals(originalSample.lastSeen(), engine.samples.get(0).lastSeen());
        roundTrip(data(engine, daily, ledger));
        daily.remapSignals(aliases); roundTrip(data(engine, daily, ledger));
    }

    @Test public void aliasCollisionsKeepTheWinningLevelClockAndAcquisitionTogether() throws Exception {
        Map<String,Integer> signals = Map.of("b:old", -51, "b:stable", -67, "w:office", -50);
        var identity = source("collision", EvidenceIdentity.Origin.PASSIVE, signals);
        List<Map<String,Long>> clocks = List.of(Map.of("b:old", 900L), Map.of("b:stable", 900L),
            Map.of(), Map.of("b:old", 900L, "b:stable", 800L), Map.of("b:old", 900L, "b:stable", 900L));
        List<String> winners = List.of("b:old", "b:stable", "b:stable", "b:old", "b:stable");
        for (int i = 0; i < clocks.size(); i++) {
            var original = new SmartEngine.Frame(signals, Set.of("A"), -1, 10, clocks.get(i), Map.of("w:", 800L));
            Map<String,String> aliases = Map.of("b:old", "b:stable");
            var mapped = MemoryPolicy.remapFrame(original, aliases);
            var mappedIdentity = MemoryPolicy.remapIdentity(identity, original, aliases);
            String winner = winners.get(i);
            assertEquals(signals.get(winner), mapped.signals().get("b:stable"));
            assertEquals(clocks.get(i).get(winner), mapped.observed().get("b:stable"));
            assertFalse(mapped.observed().containsKey("w:office"));
            assertEquals(identity.measurementFor(winner), mappedIdentity.measurementFor("b:stable"));
            assertEquals(original.near(), mapped.near()); assertEquals(original.completeScans(), mapped.completeScans());
            assertEquals(original.elapsed(), mapped.elapsed()); assertEquals(identity.measurementId(), mappedIdentity.measurementId());
            assertEquals(mapped, MemoryPolicy.remapFrame(mapped, aliases));
            roundTrip(pending(new DailyLearning.Observation("A", mapped, WALL, true, mappedIdentity)));
        }
    }

    @Test public void missingExplicitClockStaysMissingWhenItsFrameFallbackWinsACollision() throws Exception {
        Map<String,Integer> signals = Map.of("b:old", -51, "b:stable", -67);
        var original = new SmartEngine.Frame(signals, Set.of(), 1000, 10, Map.of("b:old", 900L));
        var identity = source("fallback", EvidenceIdentity.Origin.PASSIVE, signals);
        Map<String,String> aliases = Map.of("b:old", "b:stable");
        var mapped = MemoryPolicy.remapFrame(original, aliases);
        var mappedIdentity = MemoryPolicy.remapIdentity(identity, original, aliases);
        assertEquals(Integer.valueOf(-67), mapped.signals().get("b:stable"));
        assertTrue(mapped.observed().isEmpty()); assertEquals(1000, mapped.elapsed());
        assertEquals(Map.of("b:stable", -67), mapped.current(1000).signals());
        assertEquals(identity.measurementFor("b:stable"), mappedIdentity.measurementFor("b:stable"));
        roundTrip(pending(new DailyLearning.Observation("A", mapped, WALL, false, mappedIdentity)));
    }

    @Test public void unrelatedAliasDoesNotCreateHistoricalClocksOrRemoveExplicitInvalidClocks() throws Exception {
        var source = source("unknown", EvidenceIdentity.Origin.PASSIVE, RADIO);
        var unknown = new SmartEngine.Frame(RADIO, Set.of(), -1, 10);
        assertEquals(unknown, MemoryPolicy.remapFrame(unknown, Map.of("b:unrelated", "b:elsewhere")));
        var invalid = new SmartEngine.Frame(RADIO, Set.of(), -1, 10, Map.of("b:old", -1L));
        var mapped = MemoryPolicy.remapFrame(invalid, Map.of("b:old", "b:stable"));
        var identity = MemoryPolicy.remapIdentity(source, invalid, Map.of("b:old", "b:stable"));
        assertEquals(Long.valueOf(-1), mapped.observed().get("b:stable"));
        var failure = assertThrows(LearningPersistence.WriteException.class,
            () -> LearningPersistence.write(pending(new DailyLearning.Observation("A", mapped, WALL, true, identity))));
        assertEquals("MODEL_INVALID_SNAPSHOT", failure.code()); assertEquals("$.pending[0]", failure.path());
    }

    @Test public void orphanAndIncompleteReferenceIdentitiesRemainRejectedAfterRemapping() {
        var captured = frame(RADIO, UPTIME);
        var valid = source("private", EvidenceIdentity.Origin.PASSIVE, RADIO);
        Map<String,String> orphan = new HashMap<>(valid.featureMeasurements()); orphan.put("w:private-orphan", "private-acquisition");
        var incomplete = source("reference", EvidenceIdentity.Origin.READER_REFERENCE, RADIO)
            .withMeasurements(Map.of("w:office", "known-wifi"));
        for (var identity : List.of(valid.withMeasurements(orphan), incomplete)) {
            var mapped = MemoryPolicy.remapFrame(captured, Map.of("b:old", "b:stable"));
            var mappedIdentity = MemoryPolicy.remapIdentity(identity, captured, Map.of("b:old", "b:stable"));
            var failure = assertThrows(LearningPersistence.WriteException.class,
                () -> LearningPersistence.write(pending(new DailyLearning.Observation("A", mapped, WALL, false, mappedIdentity))));
            assertEquals("MODEL_INVALID_SNAPSHOT", failure.code()); assertEquals("$.pending[0].identity", failure.path());
            assertFalse(failure.getMessage().contains("private"));
        }
    }
}
