package io.github.tinelese.nfccardcontrol.core;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

/** Contract and counterexample tests. These sources were added without executing a local toolchain. */
public class SceneUpgradeTest {
    private static final long WALL = 2_000_000_000_000L, ELAPSED = 1_000_000;
    private static final List<SmartEngine.Card> CARDS = List.of(new SmartEngine.Card("A","one",true,""),
        new SmartEngine.Card("B","two",true,""),new SmartEngine.Card("C","three",true,""));
    private static SmartEngine.Frame frame(Map<String,Integer> signals) {
        return new SmartEngine.Frame(signals,Set.of(),ELAPSED,9);
    }
    private static EvidenceIdentity id(String contact,String visit,String measurement) {
        return new EvidenceIdentity(contact,visit,measurement,"episode:"+visit,EvidenceIdentity.Origin.NATIVE_RESULT);
    }
    private static void add(SmartEngine engine,String aid,Map<String,Integer> signals,int n) {
        EvidenceFixtures.learnMeasured(engine,aid,frame(signals),WALL+n*1000L,false,false,true,id(aid+"c"+n,aid+"v"+n,aid+"m"+n));
    }
    private static void train(SmartEngine engine,String aid,Map<String,Integer> signals) {
        add(engine,aid,signals,0); add(engine,aid,signals,1);
    }
    private static SmartEngine.Evaluation evaluate(SmartEngine engine,Map<String,Integer> signals) {
        return engine.evaluate(CARDS,frame(signals),"A","",0,Map.of(),WALL+1_000_000,ELAPSED);
    }
    private static SmartEngine.CandidateEvidence candidate(SmartEngine.Evaluation evaluation,String aid) {
        return evaluation.candidates().stream().filter(c -> c.aid().equals(aid)).findFirst().orElseThrow();
    }
    @Test public void immutableScenePrototypeIsReusedWithoutPreservingCorrectedEvidence() {
        SmartEngine engine=new SmartEngine();train(engine,"B",Map.of("w:site",-50));
        var first=engine.sceneMemory.entries("B",WALL+10000).get(0);
        for(int i=0;i<20;i++) assertSame(first.prototype(),engine.sceneMemory.entries("B",WALL+10000).get(0).prototype());
        var sample=first.witnesses().get(0);
        engine.sceneMemory.correctRecent("B",frame(Map.of("w:site",-50)),WALL+10000,sample.identity());
        assertTrue(engine.sceneMemory.entries("B",WALL+10000).isEmpty());
    }

    @Test public void threeMeasurementsOfOneVisitCannotCreateThreeVisitSupport() {
        SmartEngine engine = new SmartEngine();
        for (int n = 0; n < 3; n++) EvidenceFixtures.learnMeasured(engine,"B",frame(Map.of("w:site",-50+n,"w:other",-60+n)),
            WALL+n*20_000,false,false,true,id("c"+n,"one-visit","m"+n));
        var prototype = SceneFingerprint.prototypes(engine.samples).get(0);
        assertEquals(1,prototype.visits()); assertEquals(3,prototype.measurements());
        assertFalse(candidate(evaluate(engine,Map.of("w:site",-50,"w:other",-60)),"B").evidenceQualified());
        assertTrue(engine.sceneMemory.snapshot().entries().isEmpty());
    }

    @Test public void threeVisitsReusingOneScanCannotCreateANoiseDistribution() {
        SmartEngine engine = new SmartEngine();
        for (int n = 0; n < 3; n++) EvidenceFixtures.learnMeasured(engine,"B",frame(Map.of("w:site",-50)),WALL+n*20_000,
            false,false,true,id("c"+n,"v"+n,"one-scan"));
        assertEquals(3,LearningMemory.independent(engine.samples).size());
        assertTrue(SceneFingerprint.prototypes(engine.samples).isEmpty());
        assertFalse(evaluate(engine,Map.of("w:site",-50)).decision().change());
    }

    @Test public void explicitIndependentIdsDoNotNeedLegacyTenSecondSpacing() {
        SmartEngine engine = new SmartEngine(); train(engine,"B",Map.of("w:site",-50));
        var prototype = SceneFingerprint.prototypes(engine.samples).get(0);
        assertEquals(2,prototype.visits()); assertEquals(2,prototype.measurements());
        assertEquals("B",evaluate(engine,Map.of("w:site",-50)).decision().aid());
    }

    @Test public void unrelatedThirdCardCannotManufactureAnABWinner() {
        SmartEngine engine = new SmartEngine();
        train(engine,"A",Map.of("w:1",-50,"w:2",-60)); train(engine,"B",Map.of("w:1",-60,"w:2",-50));
        var query = Map.of("w:1",-50,"w:2",-50); var before = evaluate(engine,query);
        train(engine,"C",Map.of("w:1",-90,"w:2",-55)); var after = evaluate(engine,query);
        for (String aid : List.of("A","B")) assertEquals(candidate(before,aid).baseScore(),candidate(after,aid).baseScore(),0);
        assertFalse(before.decision().change()); assertFalse(after.decision().change());
    }

    @Test public void equalAccessPointCountCannotDrownPairwiseWifiContrast() {
        double expectedMargin = Double.NaN;
        for (int count : new int[]{1,4,32}) {
            SmartEngine engine = new SmartEngine(); Map<String,Integer> a = new HashMap<>(),b = new HashMap<>();
            for (int n = 0; n < count; n++) { a.put("w:shared"+n,-50); b.put("w:shared"+n,-50); }
            a.put("w:distance",-45); b.put("w:distance",-75); train(engine,"A",a); train(engine,"B",b);
            var ap = SceneFingerprint.prototypes(engine.samples.stream().filter(s -> s.aid().equals("A")).toList()).get(0);
            var bp = SceneFingerprint.prototypes(engine.samples.stream().filter(s -> s.aid().equals("B")).toList()).get(0);
            double margin = SceneFingerprint.pairMargin(b,bp,ap);
            if (Double.isNaN(expectedMargin)) expectedMargin = margin; else assertEquals(expectedMargin,margin,0);
            assertEquals("B",evaluate(engine,b).decision().aid());
        }
    }

    @Test public void knownBleCounterexampleAndUnscannedBleAreDifferent() {
        for (int count : new int[]{1,4,32}) {
            SmartEngine engine = new SmartEngine(); Map<String,Integer> a = new HashMap<>(),b = new HashMap<>(),missing = new HashMap<>();
            for (int n = 0; n < count; n++) { a.put("w:"+n,-50); b.put("w:"+n,-50); missing.put("w:"+n,-50); }
            a.put("b:stable",-45); b.put("b:stable",-80); train(engine,"A",a); train(engine,"B",b);
            var known = evaluate(engine,b);
            assertEquals("B",known.decision().aid()); assertFalse(candidate(known,"A").evidenceQualified());
            var unknown = evaluate(engine,missing);
            assertTrue(candidate(unknown,"A").evidenceQualified()); assertTrue(candidate(unknown,"B").evidenceQualified());
            assertFalse(unknown.decision().change());
        }
    }

    @Test public void singleStableBleNeedsThreeIndependentMeasurementsAndVisits() {
        SmartEngine engine = new SmartEngine(); train(engine,"B",Map.of("b:stable",-55));
        assertFalse(evaluate(engine,Map.of("b:stable",-55)).decision().change());
        add(engine,"B",Map.of("b:stable",-55),2);
        assertEquals("B",evaluate(engine,Map.of("b:stable",-55)).decision().aid());
    }

    @Test public void perfectWeakRowsCannotRaiseAMarginalMatureSceneScore() {
        SmartEngine engine = new SmartEngine(); train(engine,"B",Map.of("w:site",-60));
        var query = Map.of("w:site",-50); double before = candidate(evaluate(engine,query),"B").baseScore();
        for (int n = 2; n < 8; n++) EvidenceFixtures.learnMeasured(engine,"B",frame(query),WALL+n*1000,true,false,false,
            new EvidenceIdentity("c"+n,"v"+n,"m"+n,"",EvidenceIdentity.Origin.PASSIVE));
        assertEquals(before,candidate(evaluate(engine,query),"B").baseScore(),0);
        assertFalse(evaluate(engine,query).decision().change());
    }

    @Test public void unresolvedQualifiedScenesAreAvailableForProspectiveCalibration() {
        SmartEngine engine = new SmartEngine(); var signals = Map.of("w:site",-50);
        train(engine,"A",signals); train(engine,"B",signals); var result = evaluate(engine,signals);
        assertEquals(SmartEngine.Readiness.NONE,result.decision().readiness());
        for (String aid : List.of("A","B")) {
            var candidate = candidate(result,aid);
            assertTrue(candidate.evidenceQualified()); assertTrue(candidate.calibrationCandidate().executable());
            assertEquals(1,candidate.features().knownMask()); assertEquals(1,candidate.features().values()[0],0);
        }
        assertFalse(candidate(result,"C").evidenceQualified());
    }

    @Test public void matureThirteenthSceneSurvivesRawSampleEvictionAndRestart() {
        SmartEngine engine = new SmartEngine();
        for (int scene = 0; scene < 13; scene++) for (int visit = 0; visit < 2; visit++)
            add(engine,"B",Map.of("w:site"+scene,-50),scene*2+visit);
        assertEquals(24,engine.samples.size());
        assertFalse(engine.samples.stream().anyMatch(s -> s.signals().containsKey("w:site0")));
        assertEquals(13,engine.sceneMemory.snapshot().entries().size());
        SmartEngine restored = new SmartEngine(); assertTrue(restored.sceneMemory.restore(engine.sceneMemory.snapshot()));
        assertEquals("B",evaluate(restored,Map.of("w:site0",-50)).decision().aid());
    }

    @Test public void matureSceneCapacityIsBoundedAndEvictionsAreVisible() {
        SmartEngine engine = new SmartEngine();
        for (int scene = 0; scene < 20; scene++) for (int visit = 0; visit < 2; visit++)
            add(engine,"B",Map.of("w:site"+scene,-50),scene*2+visit);
        var snapshot = engine.sceneMemory.snapshot(); assertEquals(SceneMemory.PER_CARD,snapshot.entries().size());
        assertTrue(snapshot.evictions() > 0); assertTrue(snapshot.entries().stream().allMatch(e -> e.witnesses().size() <= 4));
    }

    @Test public void exactCorrectionPreservesOtherContactsAtTheSamePlace() {
        SmartEngine engine = new SmartEngine(); var signals = Map.of("w:site",-50);
        for (int n = 0; n < 4; n++) add(engine,"B",signals,n);
        engine.correctRecent("B",frame(signals),WALL+3000,id("Bc1","Bv1","Bm1"));
        assertEquals(3,engine.samples.size());
        assertTrue(engine.samples.stream().noneMatch(s -> s.identity().contactId().equals("Bc1")));
        assertEquals(3,engine.sceneMemory.snapshot().entries().get(0).prototype().visits());
    }

    @Test public void signalMigrationKeepsIdentityTimesAndDoesNotCountAliasTwice() {
        SmartEngine engine = new SmartEngine(); var signals = Map.of("w:site",-50,"b:mac",-60,"b:stable",-55);
        train(engine,"B",signals); List<Long> times = engine.samples.stream().map(SmartEngine.Sample::time).toList();
        engine.remapSignals(Map.of("b:mac","b:stable"));
        assertEquals(times,engine.samples.stream().map(SmartEngine.Sample::time).toList());
        assertTrue(engine.samples.stream().allMatch(s -> s.signals().size() == 2 && s.signals().get("b:stable") == -55));
        var prototype = engine.sceneMemory.snapshot().entries().get(0).prototype();
        assertEquals(2,prototype.visits()); assertEquals(2,prototype.measurements()); assertFalse(prototype.signals().containsKey("b:mac"));
    }

    @Test public void duplicateSupportSnapshotFailsAtomically() {
        SmartEngine engine = new SmartEngine(); train(engine,"B",Map.of("w:site",-50));
        var saved = engine.sceneMemory.snapshot(); var entry = saved.entries().get(0); var one = entry.witnesses().get(0);
        var invalid = new SceneMemory.Snapshot(1,List.of(new SceneMemory.Entry(entry.id(),entry.aid(),List.of(one,one))),0);
        assertFalse(engine.sceneMemory.restore(invalid)); assertEquals(saved,engine.sceneMemory.snapshot());
    }

    @Test public void ssidAliasAloneCannotQualifyOrCreateRadioCoverage() {
        SmartEngine engine = new SmartEngine(); train(engine,"B",Map.of("w:site",-50,"s:network",-1));
        var result = evaluate(engine,Map.of("s:network",-1)); var candidate = candidate(result,"B");
        assertEquals(2,candidate.baseScore(),0); assertFalse(candidate.evidenceQualified());
        assertEquals(0,candidate.features().knownMask()); assertFalse(result.decision().change());
    }

    @Test public void evaluationDoesNotCreateLabelsOrMutateMatureSceneMemory() {
        SmartEngine engine = new SmartEngine(); train(engine,"B",Map.of("w:site",-50));
        var before = engine.sceneMemory.snapshot(); var samples = List.copyOf(engine.samples);
        for (int n = 0; n < 10; n++) evaluate(engine,Map.of("w:site",-50));
        assertEquals(before,engine.sceneMemory.snapshot()); assertEquals(samples,engine.samples);
    }

    @Test public void replacedPasserDoesNotPreventARepeatedStableCoreFromForming() {
        SmartEngine engine = new SmartEngine();
        add(engine,"B",Map.of("w:1",-50,"w:2",-60,"w:3",-65,"w:passer1",-70),0);
        add(engine,"B",Map.of("w:1",-50,"w:2",-60,"w:3",-65,"w:passer2",-70),1);
        var result = evaluate(engine,Map.of("w:1",-50,"w:2",-60,"w:3",-65));
        assertEquals("B",result.decision().aid());
        assertEquals(3,engine.sceneMemory.snapshot().entries().get(0).prototype().signals().size());
    }

    @Test public void futureWitnessDoesNotHideTwoOlderMatureVisits() {
        SmartEngine engine = new SmartEngine(); train(engine,"B",Map.of("w:site",-50));
        add(engine,"B",Map.of("w:site",-50),2_000_000);
        SmartEngine restored = new SmartEngine(); assertTrue(restored.sceneMemory.restore(engine.sceneMemory.snapshot()));
        assertEquals("B",evaluate(restored,Map.of("w:site",-50)).decision().aid());
        assertEquals(3,restored.sceneMemory.snapshot().entries().get(0).prototype().visits());
    }

    @Test public void unrelatedBleObservationIsUnknownUntilAScanActuallyCompletes() {
        SmartEngine engine = new SmartEngine(); train(engine,"B",Map.of("w:site",-50,"b:door",-55));
        var signals = Map.of("w:site",-50,"b:passing",-60);
        assertEquals("B",evaluate(engine,signals).decision().aid());
        var complete = new SmartEngine.Frame(signals,Set.of(),ELAPSED,9,Map.of(),Map.of("b:",ELAPSED));
        assertFalse(engine.evaluate(CARDS,complete,"A","",0,Map.of(),WALL+100000,ELAPSED).decision().change());
        var expired = new SmartEngine.Frame(signals,Set.of(),ELAPSED,9,Map.of(),Map.of("b:",ELAPSED-90001));
        assertEquals("B",engine.evaluate(CARDS,expired,"A","",0,Map.of(),WALL+100000,ELAPSED).decision().aid());
    }

    @Test public void calibrationCannotReverseFrozenWifiCounterevidenceWhenBaselineHolds() {
        SmartEngine engine = new SmartEngine(); Map<String,Integer> a = new HashMap<>(),b = new HashMap<>(),query = new HashMap<>();
        for (int n = 0; n < 4; n++) { a.put("w:"+n,-50); b.put("w:"+n,-50); query.put("w:"+n,-42); }
        a.put("w:distance",-45); b.put("w:distance",-75); query.put("w:distance",-67);
        a.put("r:shared",-40); query.put("r:shared",-40); train(engine,"A",a); train(engine,"B",b);
        var frozen = evaluate(engine,query);
        assertEquals(SmartEngine.Readiness.NONE,frozen.decision().readiness());
        assertTrue(candidate(frozen,"A").evidenceQualified()); assertTrue(candidate(frozen,"B").evidenceQualified());
        assertTrue(frozen.radioCounterexamples().get("A").contains("B"));
        assertEquals(SmartEngine.Readiness.NONE,engine.applyCalibration(frozen,Map.of("A",10d,"B",-10d),"A").readiness());
    }

    @Test public void calibrationCannotInventQualificationsOrUseUnboundedAdjustments() {
        SmartEngine engine = new SmartEngine(); train(engine,"A",Map.of("w:site",-50)); train(engine,"B",Map.of("w:site",-50));
        var frozen = evaluate(engine,Map.of("w:site",-50));
        assertEquals(SmartEngine.Readiness.NONE,engine.applyCalibration(frozen,Map.of("A",100d),"A").readiness());
        assertEquals(SmartEngine.Readiness.NONE,engine.applyCalibration(frozen,Map.of("C",10d),"A").readiness());
        var withoutCounterevidence = new SmartEngine.Evaluation(frozen.decision(),frozen.candidates());
        assertEquals(SmartEngine.Readiness.NONE,engine.applyCalibration(withoutCounterevidence,Map.of("B",10d,"A",-10d),"A").readiness());
    }

    @Test public void duplicateCandidatesAndRemovedCardHintsDoNotCreateCompetitors() {
        SmartEngine engine = new SmartEngine(); train(engine,"B",Map.of("w:site",-50));
        var duplicate = new SmartEngine.Card("B","duplicate name",true,"");
        var cards = List.of(CARDS.get(1),CARDS.get(0),duplicate,new SmartEngine.Card("removed","x",false,""));
        var result = engine.evaluate(cards,frame(Map.of("w:site",-50)),"A","",0,Map.of(),WALL+100000,ELAPSED);
        assertEquals(2,result.candidates().size()); assertEquals("B",result.decision().aid());
        var protocol = engine.evaluate(cards,frame(Map.of()),"A","",0,Map.of("B",100,"removed",100),WALL+100000,ELAPSED);
        assertEquals("B",protocol.decision().aid()); assertEquals(SmartEngine.Readiness.PROTOCOL,protocol.decision().readiness());
    }

    @Test public void currentFrameRemovesExpiredAndOrphanClocksAlongWithTheirSignals() {
        var original = new SmartEngine.Frame(Map.of("w:site",-50,"w:implicit",-60,"b:old",-55,"r:old",-40,"t:cell",-80),
            Set.of(),ELAPSED,9,Map.of("w:site",ELAPSED-100,"b:old",ELAPSED-90001,"r:old",ELAPSED-30001,
                "t:cell",ELAPSED-119999,"w:orphan",ELAPSED),Map.of("w:",ELAPSED));
        var current = original.current(ELAPSED);
        assertEquals(Set.of("w:site","w:implicit","t:cell"),current.signals().keySet());
        assertEquals(Map.of("w:site",ELAPSED-100,"t:cell",ELAPSED-119999),current.observed());
        assertTrue(current.signals().keySet().containsAll(current.observed().keySet()));
        assertEquals(Map.of("w:",ELAPSED),current.completeScans());
    }

    @Test public void missingBleDoesNotEraseAKnownBleOnlyCompetitor() {
        SmartEngine engine = new SmartEngine(); train(engine,"A",Map.of("w:site",-50,"b:stable",-45));
        for (int n = 0; n < 3; n++) add(engine,"B",Map.of("b:stable",-80),n);
        var missing = evaluate(engine,Map.of("w:site",-50));
        assertTrue(candidate(missing,"A").evidenceQualified()); assertFalse(candidate(missing,"B").evidenceQualified());
        assertTrue(missing.radioCounterexamples().get("A").contains("B"));
        assertEquals(SmartEngine.Readiness.NONE,missing.decision().readiness());
        var unknownCurrent = engine.evaluate(CARDS,frame(Map.of("w:site",-50)),"C","",0,Map.of(),WALL+100000,ELAPSED);
        assertEquals("C",unknownCurrent.decision().aid()); assertFalse(unknownCurrent.decision().change());
        var protocol = engine.evaluate(CARDS,frame(Map.of("w:site",-50)),"A","",0,Map.of("B",100),WALL+100000,ELAPSED);
        assertEquals("B",protocol.decision().aid()); assertEquals(SmartEngine.Readiness.PROTOCOL,protocol.decision().readiness());
        assertEquals("A",evaluate(engine,Map.of("w:site",-50,"b:stable",-45)).decision().aid());
        assertEquals("B",evaluate(engine,Map.of("w:site",-50,"b:stable",-80)).decision().aid());
    }

    @Test public void anUnobservedRivalSceneCannotBeHiddenByAnotherMoreFrequentScene() {
        SmartEngine engine = new SmartEngine(); train(engine,"A",Map.of("w:site",-50,"b:stable",-45));
        for (int n = 0; n < 3; n++) add(engine,"B",Map.of("b:stable",-80),n);
        for (int n = 3; n < 7; n++) add(engine,"B",Map.of("b:elsewhere",-60),n);
        var result = evaluate(engine,Map.of("w:site",-50));
        assertFalse(candidate(result,"B").evidenceQualified());
        assertTrue(result.radioCounterexamples().get("A").contains("B"));
        assertEquals(SmartEngine.Readiness.NONE,result.decision().readiness());
    }

    @Test public void newRfBatchesCannotTurnOneCachedWifiReadingIntoRepeatedMeasurements() {
        SmartEngine engine = new SmartEngine();
        for (int n = 0; n < 3; n++) EvidenceFixtures.learnMeasured(engine,"B",frame(Map.of("w:site",-50,"r:reader",-40)),WALL+n*1000,
            false,false,true,new EvidenceIdentity("rf"+n,"visit"+n,"batch"+n,"",EvidenceIdentity.Origin.NATIVE_RESULT,
                Map.of("w:site","wifi-original","r:reader","rf"+n)));
        assertTrue(SceneFingerprint.prototypes(engine.samples).isEmpty());
        assertTrue(engine.sceneMemory.snapshot().entries().isEmpty());
        assertFalse(candidate(evaluate(engine,Map.of("w:site",-50)),"B").evidenceQualified());
    }

    @Test public void freshBleCanLearnWithoutRenewingCachedWifiStatistics() {
        SmartEngine engine = new SmartEngine();
        for (int n = 0; n < 3; n++) EvidenceFixtures.learnMeasured(engine,"B",frame(Map.of("w:site",-50,"b:stable",-55)),WALL+n*1000,
            false,false,true,new EvidenceIdentity("contact"+n,"visit"+n,"batch"+n,"",EvidenceIdentity.Origin.NATIVE_RESULT,
                Map.of("w:site","wifi-original","b:stable","ble"+n)));
        var prototype = SceneFingerprint.prototypes(engine.samples).get(0);
        assertEquals(Map.of("b:stable",-55),prototype.signals()); assertEquals(3,prototype.measurements());
        assertFalse(candidate(evaluate(engine,Map.of("w:site",-50)),"B").evidenceQualified());
        assertEquals("B",evaluate(engine,Map.of("b:stable",-55)).decision().aid());
    }

    @Test public void actualFeatureMeasurementsSurviveAnUnchangedAggregateBatchIdentifier() {
        SmartEngine engine = new SmartEngine();
        for (int n = 0; n < 3; n++) EvidenceFixtures.learnMeasured(engine,"B",frame(Map.of("w:site",-50+n)),WALL+n*1000,
            false,false,true,new EvidenceIdentity("contact"+n,"visit"+n,"same-aggregate","",EvidenceIdentity.Origin.NATIVE_RESULT,
                Map.of("w:site","wifi"+n)));
        var prototype = SceneFingerprint.prototypes(engine.samples).get(0);
        assertEquals(3,prototype.visits()); assertEquals(3,prototype.measurements());
        assertEquals(Integer.valueOf(3),prototype.featureMeasurements().get("w:site"));
    }

    @Test public void missingKeyInAnExplicitMeasurementMapNeverBorrowsTheAggregateIdentity() {
        SmartEngine engine = new SmartEngine();
        for (int n = 0; n < 3; n++) EvidenceFixtures.learnMeasured(engine,"B",frame(Map.of("w:site",-50,"r:reader",-40)),WALL+n*1000,
            false,false,true,new EvidenceIdentity("contact"+n,"visit"+n,"batch"+n,"",EvidenceIdentity.Origin.NATIVE_RESULT,
                Map.of("r:reader","rf"+n)));
        assertTrue(SceneFingerprint.prototypes(engine.samples).isEmpty());
        assertFalse(candidate(evaluate(engine,Map.of("w:site",-50)),"B").evidenceQualified());
    }

    @Test public void prototypeCountIsTheStableFeatureFloorAndCurrentBleUsesItsOwnCount() {
        SmartEngine engine = new SmartEngine();
        for (int n = 0; n < 3; n++) EvidenceFixtures.learnMeasured(engine,"B",frame(Map.of("w:site",-50,"b:stable",-55)),WALL+n*1000,
            false,false,true,new EvidenceIdentity("contact"+n,"visit"+n,"batch"+n,"",EvidenceIdentity.Origin.NATIVE_RESULT,
                Map.of("w:site","wifi"+Math.min(n,1),"b:stable","ble"+n)));
        var prototype = SceneFingerprint.prototypes(engine.samples).get(0);
        assertEquals(2,prototype.measurements()); assertEquals(Integer.valueOf(2),prototype.featureMeasurements().get("w:site"));
        assertEquals(Integer.valueOf(3),prototype.featureMeasurements().get("b:stable"));
        assertEquals("B",evaluate(engine,Map.of("b:stable",-55)).decision().aid());
    }

    @Test public void signalMigrationMovesTheMeasurementOfTheSameWinningEntity() {
        SmartEngine engine = new SmartEngine();
        for (int n = 0; n < 2; n++) EvidenceFixtures.learnMeasured(engine,"B",frame(Map.of("w:site",-50,"b:mac",-50,"b:stable",-70)),WALL+n*1000,
            false,false,true,new EvidenceIdentity("contact"+n,"visit"+n,"batch"+n,"",EvidenceIdentity.Origin.NATIVE_RESULT,
                Map.of("w:site","wifi"+n,"b:mac","mac"+n,"b:stable","stable"+n)));
        engine.remapSignals(Map.of("b:mac","b:stable"));
        for (int n = 0; n < 2; n++) {
            var sample = engine.samples.get(n); assertEquals(Integer.valueOf(-70),sample.signals().get("b:stable"));
            assertEquals("stable"+n,sample.identity().measurementFor("b:stable"));
            assertFalse(sample.identity().featureMeasurements().containsKey("b:mac"));
        }
    }

    @Test public void boundedSceneWitnessesKeepOnlyMeasurementMetadataForRetainedFeatures() {
        SmartEngine engine = new SmartEngine();
        for (int visit = 0; visit < 2; visit++) {
            Map<String,Integer> signals = new HashMap<>(); Map<String,String> measurements = new HashMap<>();
            for (int key = 0; key < 70; key++) { signals.put("w:"+key,-50); measurements.put("w:"+key,"scan"+visit); }
            EvidenceFixtures.learnMeasured(engine,"B",frame(signals),WALL+visit*1000,false,false,true,
                new EvidenceIdentity("contact"+visit,"visit"+visit,"batch"+visit,"",EvidenceIdentity.Origin.NATIVE_RESULT,measurements));
        }
        for (var witness : engine.sceneMemory.snapshot().entries().get(0).witnesses()) {
            assertEquals(64,witness.signals().size()); assertEquals(witness.signals().keySet(),witness.identity().featureMeasurements().keySet());
        }
    }

    @Test public void sceneSummaryPreservesNewPerFeatureMeasurementsWithinAnExistingVisit() {
        SmartEngine engine = new SmartEngine();
        for (int n = 0; n < 3; n++) EvidenceFixtures.learnMeasured(engine,"B",frame(Map.of("w:site",-50+n)),WALL+n*1000,
            false,false,true,new EvidenceIdentity("contact"+n,"visit"+(n==2?1:0),"same-aggregate","",EvidenceIdentity.Origin.NATIVE_RESULT,
                Map.of("w:site","actual-wifi"+n)));
        var summary = engine.sceneMemory.snapshot().entries().get(0).prototype();
        assertEquals(2,summary.visits()); assertEquals(3,summary.measurements());
    }

    @Test public void observedWifiContrastCanResolveAKnownRivalEvenWhenBleIsUnobserved() {
        SmartEngine engine = new SmartEngine();
        train(engine,"A",Map.of("w:site",-50,"b:stable",-45)); train(engine,"B",Map.of("w:site",-80,"b:stable",-80));
        var result = evaluate(engine,Map.of("w:site",-50));
        assertEquals(SmartEngine.Readiness.SCENE,result.decision().readiness()); assertEquals("A",result.decision().aid());
        assertFalse(result.radioCounterexamples().get("A").contains("B"));
    }

    @Test public void differentStableBeaconSetsCannotBeReplacedByHabitDuringAnIncompleteScan() {
        SmartEngine engine = new SmartEngine();
        for (int n = 0; n < 3; n++) {
            add(engine,"A",Map.of("w:shared",-50,"b:beaconA",-45),n);
            add(engine,"B",Map.of("w:shared",-50,"b:beaconB",-45),n);
            EvidenceFixtures.transition(engine,"X","A",frame(Map.of("w:shared",-50)),WALL+n*20000,30000);
        }
        for (Map<String,Integer> signals : List.of(Map.of("w:shared",-50),
                Map.of("w:shared",-50,"b:beaconA",-45),Map.of("w:shared",-50,"b:passing",-60))) {
            var result = engine.evaluate(CARDS,frame(signals),"C","X",30000,Map.of(),WALL+1000000,ELAPSED);
            assertTrue(candidate(result,"A").evidenceQualified()); assertTrue(candidate(result,"B").evidenceQualified());
            assertTrue(candidate(result,"A").baseScore()-candidate(result,"B").baseScore() >= 15);
            assertEquals(1,candidate(result,"A").features().values()[4],0);
            assertTrue(result.radioCounterexamples().get("A").contains("B"));
            assertEquals(SmartEngine.Readiness.NONE,result.decision().readiness()); assertFalse(result.decision().change());
            assertEquals(SmartEngine.Readiness.NONE,engine.applyCalibration(result,Map.of("A",10d,"B",-10d),"C").readiness());
        }
    }

    @Test public void completeBleScanCanResolveDifferentBeaconSetsAtTheSameWifi() {
        SmartEngine engine = new SmartEngine();
        train(engine,"A",Map.of("w:shared",-50,"b:beaconA",-45));
        train(engine,"B",Map.of("w:shared",-50,"b:beaconB",-45));
        var complete = new SmartEngine.Frame(Map.of("w:shared",-50,"b:beaconA",-45),Set.of(),ELAPSED,9,
            Map.of(),Map.of("b:",ELAPSED));
        var result = engine.evaluate(CARDS,complete,"C","",0,Map.of(),WALL+1000000,ELAPSED);
        assertTrue(candidate(result,"A").evidenceQualified()); assertFalse(candidate(result,"B").evidenceQualified());
        assertEquals("A",result.decision().aid()); assertEquals(SmartEngine.Readiness.SCENE,result.decision().readiness());
        assertFalse(result.radioCounterexamples().get("A").contains("B"));
    }

    @Test public void actualWifiContrastStillResolvesDifferentBeaconSetsWithoutBle() {
        SmartEngine engine = new SmartEngine();
        for (int n = 0; n < 3; n++) {
            add(engine,"A",Map.of("w:shared",-50,"b:beaconA",-45),n);
            add(engine,"B",Map.of("w:shared",-80,"b:beaconB",-45),n);
            EvidenceFixtures.transition(engine,"X","B",frame(Map.of("w:shared",-50)),WALL+n*20000,30000);
        }
        var query = Map.of("w:shared",-50);
        var a = SceneFingerprint.prototypes(engine.samples.stream().filter(s -> s.aid().equals("A")).toList()).get(0);
        var b = SceneFingerprint.prototypes(engine.samples.stream().filter(s -> s.aid().equals("B")).toList()).get(0);
        assertTrue(SceneFingerprint.pairMargin(query,a,b) >= 15);
        var result = engine.evaluate(CARDS,frame(query),"C","X",30000,Map.of(),WALL+1000000,ELAPSED);
        assertEquals("A",result.decision().aid()); assertEquals(SmartEngine.Readiness.SCENE,result.decision().readiness());
        assertFalse(result.radioCounterexamples().get("A").contains("B"));
    }

    @Test public void missingIdenticalBeaconSetsDoNotSuppressAnOtherwiseSupportedHabit() {
        SmartEngine engine = new SmartEngine();
        for (int n = 0; n < 3; n++) {
            add(engine,"A",Map.of("w:shared",-50,"b:same",-45),n);
            add(engine,"B",Map.of("w:shared",-50,"b:same",-45),n);
            EvidenceFixtures.transition(engine,"X","A",frame(Map.of("w:shared",-50)),WALL+n*20000,30000);
        }
        var result = engine.evaluate(CARDS,frame(Map.of("w:shared",-50)),"C","X",30000,Map.of(),WALL+1000000,ELAPSED);
        assertEquals("A",result.decision().aid()); assertEquals(SmartEngine.Readiness.SCENE,result.decision().readiness());
        assertFalse(result.radioCounterexamples().get("A").contains("B"));
    }
}
