package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class TripAliasConsistencyTest {
    private static final long WALL = 2_000_000_000_000L;
    private static SmartEngine engine(Map<String,Integer> signals) {
        var engine = new SmartEngine();
        var frame = new SmartEngine.Frame(signals, Set.of(), 1000, 9);
        var from = EvidenceFixtures.source("from", signals, EvidenceIdentity.Origin.MANUAL);
        var to = EvidenceFixtures.source("to", signals, EvidenceIdentity.Origin.MANUAL);
        engine.learn("B", frame, WALL, false, true, true, to);
        engine.transition("A", "B", frame, WALL, 5000, false, from, to);
        assertEquals(1, engine.trips.size());
        return engine;
    }
    private static void assertSignals(SmartEngine engine, Map<String,Integer> expected) {
        assertEquals(expected, engine.samples.get(0).signals());
        assertEquals("Trajectory must describe the same original radio facts", expected, engine.trips.get(0).signals());
    }
    @Test public void chainedAliasReachesTheSameDeviceInSamplesAndTrips() {
        var engine = engine(Map.of("b:old", -50));
        engine.remapSignals(Map.of("b:old", "b:middle", "b:middle", "b:stable"));
        assertSignals(engine, Map.of("b:stable", -50));
    }
    @Test public void canonicalReadingWinsCollisionWithoutBorrowingStrongerAlias() {
        var engine = engine(Map.of("b:old", -35, "b:stable", -90));
        engine.remapSignals(Map.of("b:old", "b:stable"));
        assertSignals(engine, Map.of("b:stable", -90));
    }
    @Test public void cyclicAliasPreservesBothOriginalReadings() {
        var original = Map.of("b:one", -45, "b:two", -80);
        var engine = engine(original);
        engine.remapSignals(Map.of("b:one", "b:two", "b:two", "b:one"));
        assertSignals(engine, original);
    }
    @Test public void invalidEndOfChainDoesNotPartiallyRenameATrip() {
        var engine = engine(Map.of("b:old", -50));
        engine.remapSignals(Map.of("b:old", "b:middle", "b:middle", "w:wrong-type"));
        assertSignals(engine, Map.of("b:old", -50));
    }
    @Test public void convergingAliasesUseTheSameDeterministicOriginalReading() {
        var engine = engine(Map.of("b:alpha", -85, "b:zeta", -35));
        engine.remapSignals(Map.of("b:alpha", "b:stable", "b:zeta", "b:stable"));
        assertSignals(engine, Map.of("b:stable", -85));
    }
    @Test public void repeatedMappingIsIdempotentAndKeepsEndpointClocks() {
        var engine = engine(Map.of("b:old", -50));
        var original = engine.trips.get(0);
        var aliases = Map.of("b:old", "b:middle", "b:middle", "b:stable");
        engine.remapSignals(aliases); var once = engine.trips.get(0);
        engine.remapSignals(aliases); assertEquals(once, engine.trips.get(0));
        assertEquals(original.time(), once.time()); assertEquals(original.gapMillis(), once.gapMillis());
        assertEquals(original.fromContact(), once.fromContact()); assertEquals(original.fromMeasurement(), once.fromMeasurement());
        assertEquals(original.targetContact(), once.targetContact()); assertEquals(original.targetMeasurement(), once.targetMeasurement());
        assertEquals(original.inferred(), once.inferred());
    }
    @Test public void ordinarySingleAliasKeepsSequenceEvidenceUsable() {
        assertSequence(Map.of("b:old", "b:stable"));
    }
    @Test public void chainedAliasKeepsSequenceEvidenceUsable() {
        assertSequence(Map.of("b:old", "b:middle", "b:middle", "b:stable"));
    }
    private static void assertSequence(Map<String,String> aliases) {
        var engine = engine(Map.of("b:old", -50));
        for (int i = 0; i < 2; i++) EvidenceFixtures.transition(engine, "A", "B",
            new SmartEngine.Frame(Map.of("b:old", -50), Set.of(), 1000, 9), WALL + i + 1, 5000);
        engine.remapSignals(aliases);
        var result = engine.evaluate(List.of(new SmartEngine.Card("A", "A", true, ""),
                new SmartEngine.Card("B", "B", true, "")),
            new SmartEngine.Frame(Map.of("b:stable", -50), Set.of(), 2000, 9), "A", "A", 5000, Map.of(), WALL + 1000, 2000);
        var candidate = result.candidates().stream().filter(c -> c.aid().equals("B")).findFirst().orElseThrow();
        assertEquals(16, candidate.features().knownMask() & 16);
        assertEquals(1, candidate.features().values()[4], 0);
    }
}
