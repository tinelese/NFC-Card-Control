package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class Repair067Test {
    private static final long WALL = 2000000000000L;
    private static final List<SmartEngine.Card> CARDS = List.of(
        new SmartEngine.Card("A", "公司", true, "same"), new SmartEngine.Card("B", "小区", true, "same"));
    private static SmartEngine.Frame scene(Map<String,Integer> radios, long at) { return new SmartEngine.Frame(radios, Set.of(), at, 9); }
    private static Map<String,Integer> radio(int shift, String transientKey) {
        return Map.of("w:fixed1", -50 + shift, "w:fixed2", -65 + shift, "w:" + transientKey, -80);
    }
    private static Map<String,Integer> stableRadio(int shift,String transientKey) {
        return Map.of("w:fixed1",-50+shift,"w:fixed2",-60+shift,"w:fixed3",-65+shift,"w:"+transientKey,-80);
    }
    private static EvidenceIdentity identity(String contact,String visit,String measurement) {
        return new EvidenceIdentity(contact,visit,measurement,"",EvidenceIdentity.Origin.PASSIVE);
    }
    private static void apply(SmartEngine e, DailyLearning.Result r) {
        for (var o : r.samples())
            e.learn(o.aid(), o.frame(), o.wall(), !r.trusted(), r.directed(), o.settled(), o.identity());
    }
    private static SmartEngine.Decision choose(SmartEngine e, Map<String,Integer> signals) {
        return e.decide(CARDS, scene(signals, 30000), "A", "", 0, Map.of(), WALL + 30000, 30000);
    }
    @Test public void twoAccessPointsCannotTurnAnUnverifiedUniformShiftIntoPosture() {
        for (int shift : new int[]{12,15,18}) {
            DailyLearning d = new DailyLearning(); SmartEngine e = new SmartEngine();
            var first = Map.of("w:one",-50,"w:two",-65);
            var second = Map.of("w:one",-50+shift,"w:two",-65+shift);
            apply(e,d.accept("B",scene(first,1000),DailyLearning.Evidence.REPORTED,WALL,1000,"one",EvidenceFixtures.measured(identity("one","visit1","scan1"),first)));
            apply(e,d.accept("B",scene(second,21000),DailyLearning.Evidence.REPORTED,WALL+20000,21000,"two",EvidenceFixtures.measured(identity("two","visit2","scan2"),second)));
            assertTrue(SceneFingerprint.similarity(first,second)<.7);
            assertEquals(2,d.tentative.size()); assertTrue(e.samples.stream().noneMatch(SmartEngine.Sample::settled));
            assertTrue(SceneFingerprint.prototypes(e.samples).isEmpty()); assertFalse(choose(e,second).change());
        }
    }
    @Test public void independentlyRepeatedThreeApCoreCanIgnoreOnePassingAccessPoint() {
        DailyLearning d = new DailyLearning(); SmartEngine e = new SmartEngine();
        var first = scene(stableRadio(0, "passer1"), 1000);
        var second = scene(stableRadio(2, "passer2"), 21000);
        var firstIdentity = EvidenceFixtures.measured(identity("one","visit1","scan1"),first.signals());
        var secondIdentity = EvidenceFixtures.measured(identity("two","visit2","scan2"),second.signals());
        apply(e, d.accept("B", first, DailyLearning.Evidence.REPORTED, WALL, 1000, "one", firstIdentity));
        apply(e, d.accept("B", second, DailyLearning.Evidence.REPORTED, WALL + 20000, 21000, "two", secondIdentity));
        assertEquals(2, e.samples.size()); assertTrue(d.tentative.isEmpty());
        assertTrue(e.samples.stream().allMatch(SmartEngine.Sample::settled));
        assertEquals(Set.of(firstIdentity, secondIdentity),
            new HashSet<>(e.samples.stream().map(SmartEngine.Sample::identity).toList()));
        var decision = choose(e, stableRadio(2, "passer3"));
        assertTrue(decision.change()); assertEquals("B", decision.aid());
        var prototype = SceneFingerprint.prototypes(e.samples).get(0);
        assertEquals(3,prototype.signals().size()); assertEquals(2,prototype.visits()); assertEquals(2,prototype.measurements());
        assertEquals(SmartEngine.Readiness.SCENE,decision.readiness());
    }
    @Test public void sharedReaderAndWearableCannotJoinDifferentRadioPlaces() {
        var a = Map.of("r:generic", -40, "c:watch", -45, "t:cell", -80, "w:home", -50);
        var b = Map.of("r:generic", -40, "c:watch", -45, "t:cell", -80, "w:work", -50);
        assertEquals(0, SceneFingerprint.similarity(a, b), 0);
        DailyLearning d = new DailyLearning();
        EvidenceFixtures.accept(d,"B", scene(a, 1000), DailyLearning.Evidence.REPORTED, WALL, 1000, "one");
        var result = EvidenceFixtures.accept(d,"B", new SmartEngine.Frame(b, Set.of(), 21000, 9, Map.of("w:work", 21000L)), DailyLearning.Evidence.REPORTED, WALL + 20000, 21000, "two");
        assertFalse(result.samples().get(0).settled()); assertEquals(2, d.sceneGroups());
    }
    @Test public void oppositeRssiOrderingAndContraryBlePreventOrientationCompensation() {
        assertTrue(SceneFingerprint.similarity(Map.of("w:a", -45, "w:b", -78), Map.of("w:a", -78, "w:b", -45)) < .7);
        assertTrue(SceneFingerprint.similarity(Map.of("w:a", -45, "w:b", -60, "b:door", -45),
            Map.of("w:a", -60, "w:b", -75, "b:door", -80)) < .7);
    }
    @Test public void sparseOrUnseenPlaceCannotBorrowAPresenceConfidence() {
        assertTrue(SceneFingerprint.similarity(Map.of("w:one", -45), Map.of("w:one", -63)) < .7);
        assertEquals(0, SceneFingerprint.similarity(Map.of("w:one", -50), Map.of("r:reader", -40)), 0);
        assertEquals(0, SceneFingerprint.match(Map.of("w:a", -50),
            new SceneFingerprint.Prototype(Map.of("w:a", -50, "w:b", -60), 2)), 0);
    }
    @Test public void prototypesKeepHomeAndWorkSeparateAndIgnorePredictedOrDuplicateVisits() {
        SmartEngine e = new SmartEngine();
        for (String site : List.of("home", "work")) for (int i = 0; i < 2; i++)
            EvidenceFixtures.learnMeasured(e,"B", scene(Map.of("w:" + site + "1", -50, "w:" + site + "2", -60), 1000), WALL + i * 20000,
                true, false, true,identity(site+"contact"+i,site+"visit"+i,site+"scan"+i));
        var prototypes = SceneFingerprint.prototypes(e.samples);
        assertEquals(2, prototypes.size()); assertTrue(prototypes.stream().allMatch(p -> p.signals().size() == 2 && p.visits() == 2));
        var one = scene(radio(0, "noise"), 1000);
        List<SmartEngine.Sample> unconfirmed = List.of(io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.sample("B", one.signals(), 9, WALL, true, false, false),
            io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.sample("B", one.signals(), 9, WALL + 20000, true, false, false));
        assertTrue(SceneFingerprint.prototypes(unconfirmed).isEmpty());
        assertTrue(SceneFingerprint.prototypes(List.of(io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.sample("B", one.signals(), 9, WALL),
            new SmartEngine.Sample("B", one.signals(), 9, WALL+1,false,false,true,EvidenceFixtures.sample("B",one.signals(),9,WALL).identity()))).isEmpty());
    }
    @Test public void prototypeCannotMakeTwoCoLocatedCardsUnambiguous() {
        SmartEngine e = new SmartEngine();
        for (String aid : List.of("A", "B")) for (int i = 0; i < 2; i++)
            EvidenceFixtures.learnMeasured(e,aid, scene(stableRadio(i,aid+i),1000),WALL+i*20000,true,false,true,
                identity(aid+"contact"+i,aid+"visit"+i,aid+"scan"+i));
        var evaluation = e.evaluate(CARDS,scene(stableRadio(1,"new"),30000),"A","",0,Map.of(),WALL+30000,30000);
        assertEquals(2,evaluation.candidates().stream().filter(SmartEngine.CandidateEvidence::evidenceQualified).count());
        assertFalse(evaluation.decision().change());
    }
    @Test public void reconcileOldQuietRowsPromotesOriginalTimesOnceAndPreservesWeakOrConflictingRows() {
        DailyLearning d = new DailyLearning();
        d.tentative.add(new DailyLearning.Observation("B", scene(stableRadio(0, "old1"), 0), WALL, true, EvidenceFixtures.source("one",stableRadio(0,"old1"),EvidenceIdentity.Origin.PASSIVE)));
        d.tentative.add(new DailyLearning.Observation("B", scene(stableRadio(2, "old2"), 0), WALL + 20000, true, EvidenceFixtures.source("two",stableRadio(2,"old2"),EvidenceIdentity.Origin.PASSIVE)));
        d.tentative.add(new DailyLearning.Observation("A", scene(Map.of("w:legacy", -50), 0), WALL, false));
        var promoted = d.reconcile(WALL + 30000);
        assertEquals(List.of(WALL, WALL + 20000), promoted.stream().map(DailyLearning.Observation::wall).toList());
        assertEquals(1, d.tentative.size()); assertTrue(d.reconcile(WALL + 30000).isEmpty());
        var shared = scene(radio(0, "shared"), 0);
        d.tentative.add(EvidenceFixtures.observation("A", shared, WALL, true));
        d.tentative.add(EvidenceFixtures.observation("B", shared, WALL + 20000, true));
        d.tentative.add(EvidenceFixtures.observation("B", shared, WALL + 40000, true));
        assertTrue(d.reconcile(WALL + 50000).isEmpty());
    }
    @Test public void persistedBurstDuplicatesAndExpiredRowsNeverPromote() {
        DailyLearning d = new DailyLearning();
        for (int i = 0; i < 10; i++) d.tentative.add(new DailyLearning.Observation("B", scene(radio(0, "same"), 0), WALL + i, true, EvidenceFixtures.source("same",radio(0,"same"),EvidenceIdentity.Origin.PASSIVE)));
        assertTrue(d.reconcile(WALL + 10000).isEmpty());
        assertTrue(d.reconcile(WALL + DailyLearning.HISTORY_MS + 10000).isEmpty());
        assertEquals(10, d.tentative.size()); assertEquals(0, d.activePending(WALL + DailyLearning.HISTORY_MS + 10000));
    }
    @Test public void predictedObservationCorroborationDoesNotCreateTrainingLabels() {
        ObservationLedger l = new ObservationLedger();
        EvidenceFixtures.record(l,"predicted", "B", scene(stableRadio(0, "p"), 1000), WALL, true, false);
        EvidenceFixtures.record(l,"one", "B", scene(stableRadio(2, "one"), 21000), WALL + 20000, false, false);
        EvidenceFixtures.record(l,"two", "B", scene(stableRadio(1, "two"), 41000), WALL + 40000, false, false);
        assertEquals(1, l.corroborated()); assertEquals(3, l.visits.size());
        assertEquals(1, l.visits.stream().filter(ObservationLedger.Visit::predicted).count());
    }
    @Test public void robustPrototypeCannotEraseAnotherCardsClearMeasuredRssiAdvantage() {
        SmartEngine e = new SmartEngine();
        for (int i = 0; i < 2; i++) {
            io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(e,"A", scene(Map.of("w:one", -50, "w:two", -65), 1000), WALL + i * 20000, true, false, true);
            io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(e,"B", scene(Map.of("w:one", -35, "w:two", -50), 1000), WALL + i * 20000, true, false, true);
        }
        var decision = choose(e, Map.of("w:one", -35, "w:two", -50));
        assertTrue(decision.change()); assertEquals("B", decision.aid());
    }

}
