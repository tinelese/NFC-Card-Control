package io.github.tinelese.nfccardcontrol.core;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class SmartEngineTest {
    private static final long WALL = 2000000000000L, ELAPSED = 1000000;
    private final SmartEngine engine = new SmartEngine();
    private final List<SmartEngine.Card> company = List.of(
        new SmartEngine.Card("P", "停车场", true, "company"),
        new SmartEngine.Card("E", "电梯", true, "company"));
    private int trainingSerial;
    private SmartEngine.Frame frame(Map<String,Integer> radios) { return new SmartEngine.Frame(radios, Set.of(), ELAPSED, 9); }
    private void train(String aid, Map<String,Integer> radios) {
        for (int visit = 0; visit < 2; visit++) {
            int serial = ++trainingSerial;
            long at = ELAPSED - 100000 + serial * 10000L;
            EvidenceIdentity identity = new EvidenceIdentity("contact:"+serial,"visit:"+serial,
                "measurement:"+serial,"",EvidenceIdentity.Origin.NATIVE_RESULT);
            engine.learn(aid,new SmartEngine.Frame(radios,Set.of(),at,9),WALL-(ELAPSED-at),false,false,true,EvidenceFixtures.measured(identity,radios));
        }
    }
    private SmartEngine.Decision choose(SmartEngine.Frame frame) { return engine.decide(company, frame, "E", "", 0, Map.of(), WALL, ELAPSED); }
    @Test public void sameLocationDifferentRadiosWorksWithLocationOff() {
        train("P", Map.of("w:garage", -50, "b:gate", -60)); train("E", Map.of("w:lift", -50, "b:lift", -60));
        var chosen = choose(frame(Map.of("w:garage", -51, "b:gate", -61)));
        assertTrue(chosen.change()); assertEquals("P", chosen.aid());
    }
    @Test public void sameAccessPointsDifferentSignalStrengthsCanSeparate() {
        train("P", Map.of("w:a", -45, "w:b", -78)); train("E", Map.of("w:a", -78, "w:b", -45));
        assertTrue(choose(frame(Map.of("w:a", -46, "w:b", -77))).change());
    }
    @Test public void identicalFingerprintsHoldInsteadOfAlternating() {
        train("P", Map.of("w:shared", -50)); train("E", Map.of("w:shared", -50));
        assertFalse(choose(frame(Map.of("w:shared", -50))).change());
    }
    @Test public void repeatedKnownFingerprintCanBootstrapBeforeOtherCardsAreLearned() {
        train("P", Map.of("w:a", -50));
        assertTrue(choose(frame(Map.of("w:a", -50))).change());
    }
    @Test public void connectedWearableAloneCannotChoosePlace() {
        train("P", Map.of("c:watch", -45)); train("E", Map.of("w:b", -50));
        assertFalse(choose(frame(Map.of("c:watch", -45))).change());
    }
    @Test public void expiredAndFutureObservationsCannotActivate() {
        train("P", Map.of("w:a", -50)); train("E", Map.of("w:b", -50));
        for (long at : new long[]{ELAPSED - 90001, ELAPSED + 1})
            assertFalse(choose(new SmartEngine.Frame(Map.of("w:a", -50), Set.of(), at, 9)).change());
    }
    @Test public void coldStartSingleUniqueExistingLocationCanChoose() {
        var cards = List.of(new SmartEngine.Card("P", "公司", true, "company"), new SmartEngine.Card("E", "家", true, "home"));
        assertTrue(engine.decide(cards, new SmartEngine.Frame(Map.of(), Set.of("P"), ELAPSED, 9), "E", "", 0, Map.of(), WALL, ELAPSED).change());
        assertFalse(choose(new SmartEngine.Frame(Map.of(), Set.of("P", "E"), ELAPSED, 9)).change());
    }
    @Test public void freshStrongNfcHintCanWorkWithoutRadiosButConflictingHintsHold() {
        var empty = frame(Map.of());
        assertTrue(engine.decide(company, empty, "E", "", 0, Map.of("P", 100), WALL, ELAPSED).change());
        assertFalse(engine.decide(company, empty, "E", "", 0, Map.of("P", 100, "E", 99), WALL, ELAPSED).change());
    }
    @Test public void sequenceNeedsThreeConsistentTrustedExamples() {
        Map<String,Integer> shared = Map.of("w:shared", -50);
        train("P", shared); train("E", shared);
        for (int n = 0; n < 3; n++) EvidenceFixtures.transition(engine,"E", "P", frame(shared), WALL, 30000);
        var chosen = engine.decide(company, frame(shared), "E", "E", 30000, Map.of(), WALL, ELAPSED);
        assertTrue(chosen.change()); assertEquals("P", chosen.aid());
        engine.trips.remove(0);
        assertFalse(engine.decide(company, frame(shared), "E", "E", 30000, Map.of(), WALL, ELAPSED).change());
    }
    @Test public void sequenceRejectsWrongContextLateArrivalAndContradictoryHistory() {
        Map<String,Integer> shared = Map.of("w:shared", -50);
        train("P", shared); train("E", shared);
        for (int n = 0; n < 3; n++) EvidenceFixtures.transition(engine,"E", "P", frame(shared), WALL, 30000);
        assertFalse(engine.decide(company, frame(shared), "E", "E", 180001, Map.of(), WALL, ELAPSED).change());
        assertFalse(engine.decide(company, frame(Map.of("w:elsewhere", -50)), "E", "E", 30000, Map.of(), WALL, ELAPSED).change());
        engine.trips.add(new SmartEngine.Trip("E", "X", shared, WALL, 30000, false, "contradictory-from", "contradictory-from-scan", "contradictory-target", "contradictory-target-scan"));
        assertFalse(engine.decide(company, frame(shared), "E", "E", 30000, Map.of(), WALL, ELAPSED).change());
    }
    @Test public void matureHistoryRemainsUsableWhileRawStorageIsBounded() {
        train("P", Map.of("w:a", -50)); train("E", Map.of("w:b", -50));
        var old = engine.decide(company, frame(Map.of("w:a", -50)), "E", "", 0, Map.of(), WALL + 365L*86400000, ELAPSED);
        assertTrue(old.change()); assertEquals("P",old.aid()); assertEquals(SmartEngine.Readiness.SCENE,old.readiness());
        assertEquals(MemoryPolicy.State.DORMANT,MemoryPolicy.state(engine.samples.get(0),WALL+365L*86400000));
        for (int i = 0; i < 30; i++) io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(engine,"P", frame(Map.of("w:a", -50)), WALL - 300000 + i * 10000);
        assertEquals(24, engine.samples.stream().filter(s -> s.aid().equals("P")).count());
        for (int i = 0; i < 300; i++) io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(engine,"C" + i, frame(Map.of("w:a", -50)), WALL);
        assertEquals(240, engine.samples.size());
    }
    @Test public void expiredWeakObservationsStillCannotActivate() {
        for (int visit = 0; visit < 2; visit++) engine.learn("P",frame(Map.of("w:a",-50)),WALL+visit*1000L,
            true,false,false,new EvidenceIdentity("weak:"+visit,"visit:"+visit,"scan:"+visit,"",EvidenceIdentity.Origin.PASSIVE));
        assertFalse(engine.decide(company,frame(Map.of("w:a",-50)),"E","",0,Map.of(),
            WALL+MemoryPolicy.OBSERVATION_MS+2000,ELAPSED).change());
        assertTrue(engine.sceneMemory.snapshot().entries().isEmpty());
    }
    @Test public void protectedCardNeverBecomesAutomaticCandidateEvenWithHint() {
        var cards = List.of(new SmartEngine.Card("P", "安全卡", false, "company"), company.get(1));
        assertFalse(engine.decide(cards, frame(Map.of()), "E", "", 0, Map.of("P", 100), WALL, ELAPSED).change());
    }
    @Test public void evaluatingPredictionsDoesNotTrainTheModel() {
        train("P", Map.of("w:a", -50)); train("E", Map.of("w:b", -50));
        int before = engine.samples.size();
        for (int i = 0; i < 100; i++) choose(frame(Map.of("w:a", -50)));
        assertEquals(before, engine.samples.size()); assertTrue(engine.trips.isEmpty());
    }
    @Test public void arbitraryCardsSupportContextDependentBranchesWithoutFixedRoutes() {
        Map<String,Integer> x = Map.of("w:context_x", -50), y = Map.of("w:context_y", -50);
        var candidates = List.of(new SmartEngine.Card("B", "任意卡一", true, "same"), new SmartEngine.Card("C", "任意卡二", true, "same"));
        for (String card : List.of("B", "C")) { train(card, x); train(card, y); }
        for (int n = 0; n < 3; n++) {
            EvidenceFixtures.transition(engine,"A", "B", frame(x), WALL, 45000);
            EvidenceFixtures.transition(engine,"A", "C", frame(y), WALL, 45000);
        }
        assertEquals("B", engine.decide(candidates, frame(x), "A", "A", 45000, Map.of(), WALL, ELAPSED).aid());
        assertEquals("C", engine.decide(candidates, frame(y), "A", "A", 45000, Map.of(), WALL, ELAPSED).aid());
        // Card names and list ordering carry no semantics.
        var renamed = List.of(new SmartEngine.Card("C", "改名 X", true, "same"), new SmartEngine.Card("B", "改名 Y", true, "same"));
        assertEquals("B", engine.decide(renamed, frame(x), "A", "A", 45000, Map.of(), WALL, ELAPSED).aid());
    }
    @Test public void transitionTimingIsLearnedAndCanDistinguishDifferentSuccessors() {
        Map<String,Integer> same = Map.of("w:shared", -50);
        var candidates = List.of(new SmartEngine.Card("B", "卡一", true, "s"), new SmartEngine.Card("C", "卡二", true, "s"));
        train("B", same); train("C", same);
        for (int n = 0; n < 3; n++) {
            EvidenceFixtures.transition(engine,"A", "B", frame(same), WALL, 30000);
            EvidenceFixtures.transition(engine,"A", "C", frame(same), WALL, 600000);
        }
        assertEquals("B", engine.decide(candidates, frame(same), "A", "A", 30000, Map.of(), WALL, ELAPSED).aid());
        assertEquals("C", engine.decide(candidates, frame(same), "A", "A", 600000, Map.of(), WALL, ELAPSED).aid());
        assertFalse(engine.decide(candidates, frame(same), "A", "A", 200000, Map.of(), WALL, ELAPSED).change());
    }
    @Test public void habitCannotOverrideClearlyStrongerEnvironmentalEvidence() {
        Map<String,Integer> current = Map.of("w:shared", -50);
        train("P", Map.of("w:shared", -56)); train("E", current);
        for (int n = 0; n < 5; n++) EvidenceFixtures.transition(engine,"A", "P", frame(current), WALL, 30000);
        var result = engine.decide(company, frame(current), "E", "A", 30000, Map.of(), WALL, ELAPSED);
        assertEquals("E", result.aid()); assertFalse(result.change());
    }
    @Test public void noLearnedPredecessorIsRequiredToRecognizeCurrentScene() {
        train("P", Map.of("w:one", -50)); train("E", Map.of("w:two", -50));
        for (int n = 0; n < 3; n++) EvidenceFixtures.transition(engine,"A", "E", frame(Map.of("w:two", -50)), WALL, 30000);
        assertEquals("P", engine.decide(company, frame(Map.of("w:one", -50)), "E", "unseen", 30000, Map.of(), WALL, ELAPSED).aid());
    }
    @Test public void optionalObservationUsesLearnedTimingWithinPowerBounds() {
        assertEquals(0, engine.nextObservationDelay("A", WALL));
        for (long gap : new long[]{100000, 110000, 120000}) EvidenceFixtures.transition(engine,"A", "B", frame(Map.of("w:one", -50)), WALL, gap);
        assertEquals(88000, engine.nextObservationDelay("A", WALL));
        assertEquals(0, engine.nextObservationDelay("unseen", WALL));
        assertEquals(0, engine.nextObservationDelay("A", WALL + SmartEngine.MAX_AGE + 1));
    }

    @Test public void modestRssiNoiseAndUnseenTransientDevicesDoNotEraseKnownScene() {
        train("P", Map.of("w:one", -50, "w:two", -60));
        train("E", Map.of("w:elsewhere", -50));
        var noisy = frame(Map.of("w:one", -55, "w:two", -65, "b:passing_phone", -72, "w:temporary", -80));
        assertEquals("P", choose(noisy).aid()); assertTrue(choose(noisy).change());
    }
    @Test public void additiveEvidenceDoesNotLoseSequenceMarginWhenLocationIsAlsoOn() {
        Map<String,Integer> same = Map.of("w:shared", -50);
        train("P", same); train("E", same);
        io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(engine,"P", frame(same), WALL); io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(engine,"E", frame(same), WALL);
        for (int i = 0; i < 3; i++) EvidenceFixtures.transition(engine,"E", "P", frame(same), WALL, 30000);
        var located = new SmartEngine.Frame(same, Set.of("P", "E"), ELAPSED, 9);
        var choice = engine.decide(company, located, "E", "E", 30000, Map.of(), WALL, ELAPSED);
        assertEquals("P", choice.aid()); assertTrue(choice.change());
    }

    @Test public void firstEverSampleCanBeAddedWithLocationOff() {
        assertTrue(engine.samples.isEmpty());
        io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(engine,"P", frame(Map.of("w:first", -50)), WALL);
        assertEquals(1, engine.samples.size());
        assertTrue(frame(Map.of("w:first", -50)).near().isEmpty());
    }

}
