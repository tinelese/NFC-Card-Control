package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Counterexamples prepared for cloud verification; no local toolchain execution. */
public class SelectionFast082Test {
    private static final long WALL = 2_000_000_000_000L, ELAPSED = 1_000_000;
    private static final List<SmartEngine.Card> CARDS = List.of(
        new SmartEngine.Card("A","one",true,""),new SmartEngine.Card("B","two",true,""));
    private static SmartEngine.Frame frame(Map<String,Integer> signals) {
        return new SmartEngine.Frame(signals,Set.of(),ELAPSED,9);
    }
    private static SmartEngine.Frame measuredFrame(Map<String,Integer> signals) {
        Map<String,Long> observed=new HashMap<>(); signals.keySet().forEach(key -> observed.put(key,ELAPSED));
        return new SmartEngine.Frame(signals,Set.of(),ELAPSED,9,observed);
    }
    private static EvidenceIdentity identity(String contact,String visit,String measurement,EvidenceIdentity.Origin origin) {
        return new EvidenceIdentity(contact,visit,measurement,"episode:"+visit,origin);
    }
    private static void add(SmartEngine engine,String aid,Map<String,Integer> signals,String contact,String visit,String measurement,long offset) {
        engine.learn(aid,frame(signals),WALL+offset,false,false,true,
            EvidenceFixtures.measured(identity(contact,visit,measurement,EvidenceIdentity.Origin.NATIVE_RESULT),signals));
    }
    private static void train(SmartEngine engine,String aid,Map<String,Integer> signals) {
        add(engine,aid,signals,aid+"c1",aid+"v1",aid+"m1",0);
        add(engine,aid,signals,aid+"c2",aid+"v2",aid+"m2",1000);
    }
    private static SmartEngine.Evaluation evaluate(SmartEngine engine,SmartEngine.Frame current) {
        return engine.evaluate(CARDS,current,"B","",0,Map.of(),WALL+10000,ELAPSED);
    }
    private static void label(SmartEngine engine,String aid,Map<String,Integer> signals,int serial,
                              EvidenceIdentity.Origin origin,boolean settled,boolean measured) {
        EvidenceIdentity id=identity("label-contact:"+serial,"label-visit:"+serial,"label-scan:"+serial,origin);
        if (measured) {
            Map<String,String> ids=new HashMap<>(); signals.keySet().forEach(key -> ids.put(key,"scan:"+serial+":"+key));
            id=id.withMeasurements(ids);
        }
        engine.learn(aid,measuredFrame(signals),WALL+serial,origin != EvidenceIdentity.Origin.NATIVE_RESULT,
            origin == EvidenceIdentity.Origin.MANUAL,settled,id);
    }
    private static void reference(SmartEngine engine,String aid,Map<String,Integer> signals,int serial,String referenceId) {
        var id=identity("ref-contact:"+serial,"ref-visit:"+serial,"ref-scan:"+serial,EvidenceIdentity.Origin.PASSIVE)
            .withReaderReference(referenceId);
        Map<String,String> ids=new HashMap<>(); signals.keySet().forEach(key -> ids.put(key,"ref-scan:"+serial+":"+key));
        engine.learn(aid,measuredFrame(signals),WALL+serial,true,false,true,id.withMeasurements(ids));
    }
    private static EvidenceIdentity sharedEpisode(String contact,EvidenceIdentity.Origin origin,String referenceId) {
        return new EvidenceIdentity(contact,"visit:"+contact,"measurement:"+contact,"shared-model-episode",origin,
            Map.of("w:site","wifi:"+contact),referenceId);
    }

    @Test public void oneExplicitMeasuredTargetCreatesANarrowAssociationWithoutInventingVisits() {
        for (var origin : List.of(EvidenceIdentity.Origin.MANUAL,EvidenceIdentity.Origin.NATIVE_RESULT)) {
            SmartEngine engine=new SmartEngine(); var signals=Map.of("w:site",-50);
            label(engine,"A",signals,1,origin,true,true);
            var result=evaluate(engine,measuredFrame(signals));
            assertTrue(result.decision().change()); assertEquals("A",result.decision().aid());
            assertEquals(SmartEngine.Readiness.LABELLED,result.decision().readiness());
            assertTrue(SelectionFusion.confident(result.decision()));
            assertFalse(result.candidates().get(0).calibrationCandidate().executable());
            assertEquals(1,LearningMemory.independent(engine.samples).size());
            assertTrue(engine.sceneMemory.snapshot().entries().isEmpty());
        }
    }

    @Test public void twoExplicitTargetsAtOneSharedAccessPointRemainAmbiguous() {
        SmartEngine engine=new SmartEngine(); var signals=Map.of("w:shared",-50);
        label(engine,"A",signals,1,EvidenceIdentity.Origin.MANUAL,true,true);
        label(engine,"B",signals,2,EvidenceIdentity.Origin.MANUAL,true,true);
        var result=evaluate(engine,measuredFrame(signals));
        assertFalse(result.decision().change()); assertEquals(SmartEngine.Readiness.NONE,result.decision().readiness());
        assertTrue(result.candidates().stream().allMatch(SmartEngine.CandidateEvidence::evidenceQualified));
    }

    @Test public void twoOneOffLabelsCannotTurnLoneAccessPointRssiNoiseIntoDiscrimination() {
        SmartEngine engine=new SmartEngine();
        label(engine,"A",Map.of("w:shared",-50),1,EvidenceIdentity.Origin.MANUAL,true,true);
        label(engine,"B",Map.of("w:shared",-60),2,EvidenceIdentity.Origin.MANUAL,true,true);
        for (int rssi : new int[]{-50,-60}) {
            var result=evaluate(engine,measuredFrame(Map.of("w:shared",rssi)));
            assertFalse(result.decision().change()); assertEquals(SmartEngine.Readiness.NONE,result.decision().readiness());
            String candidate=rssi==-50 ? "A" : "B",rival=rssi==-50 ? "B" : "A";
            assertTrue(result.radioCounterexamples().get(candidate).contains(rival));
        }
    }

    @Test public void independentlyLabelledDifferentRadioScenesCanBeSeparated() {
        SmartEngine engine=new SmartEngine();
        label(engine,"A",Map.of("w:one",-50),1,EvidenceIdentity.Origin.MANUAL,true,true);
        label(engine,"B",Map.of("w:two",-50),2,EvidenceIdentity.Origin.MANUAL,true,true);
        assertEquals("A",evaluate(engine,measuredFrame(Map.of("w:one",-50))).decision().aid());
    }

    @Test public void singletonBleOrWeakWifiDoesNotUseTheLabelledPath() {
        for (var signals : List.of(Map.of("b:single",-50),Map.of("w:weak",-95))) {
            SmartEngine engine=new SmartEngine(); label(engine,"A",signals,1,EvidenceIdentity.Origin.MANUAL,true,true);
            assertFalse(evaluate(engine,measuredFrame(signals)).decision().change());
        }
    }

    @Test public void weakModelExplorationAndUnsettledEvidenceCannotUseTheLabelledPath() {
        var signals=Map.of("w:site",-50);
        for (var origin : List.of(EvidenceIdentity.Origin.PASSIVE,EvidenceIdentity.Origin.MODEL,
                EvidenceIdentity.Origin.EXPLORATION,EvidenceIdentity.Origin.UNATTRIBUTED)) {
            SmartEngine engine=new SmartEngine(); label(engine,"A",signals,1,origin,true,true);
            assertFalse(evaluate(engine,measuredFrame(signals)).decision().change());
        }
        for (var origin : List.of(EvidenceIdentity.Origin.MANUAL,EvidenceIdentity.Origin.NATIVE_RESULT)) {
            SmartEngine engine=new SmartEngine(); label(engine,"A",signals,1,origin,false,true);
            assertFalse(evaluate(engine,measuredFrame(signals)).decision().change());
        }
    }

    @Test public void labelledPathRequiresStoredMeasurementIdentityAndCurrentPerFeatureClocks() {
        var signals=Map.of("w:site",-50);
        SmartEngine missingHistory=new SmartEngine();
        label(missingHistory,"A",signals,1,EvidenceIdentity.Origin.MANUAL,true,false);
        assertFalse(evaluate(missingHistory,measuredFrame(signals)).decision().change());
        SmartEngine engine=new SmartEngine(); label(engine,"A",signals,1,EvidenceIdentity.Origin.MANUAL,true,true);
        assertFalse(evaluate(engine,frame(signals)).decision().change());
        var expired=new SmartEngine.Frame(signals,Set.of(),ELAPSED,9,Map.of("w:site",ELAPSED-90001));
        assertFalse(evaluate(engine,expired).decision().change());
        assertFalse(evaluate(engine,measuredFrame(Map.of("w:site",-56))).decision().change());
    }

    @Test public void ordinaryIndependentPassiveLearningStillNeedsTwoVisits() {
        SmartEngine engine=new SmartEngine(); var signals=Map.of("w:site",-50);
        label(engine,"A",signals,1,EvidenceIdentity.Origin.PASSIVE,true,true);
        assertFalse(evaluate(engine,measuredFrame(signals)).decision().change());
        label(engine,"A",signals,2,EvidenceIdentity.Origin.PASSIVE,true,true);
        var result=evaluate(engine,measuredFrame(signals));
        assertTrue(result.decision().change()); assertEquals(SmartEngine.Readiness.SCENE,result.decision().readiness());
    }

    @Test public void readerReferencesNeedTwoVisitsAndCannotReinforceTheirProtocolSource() {
        SmartEngine engine=new SmartEngine(); var signals=Map.of("w:site",-50,"r:reader",-40);
        engine.setReaderReferenceAuthority(Map.of("A",Set.of("trusted-reader")));
        reference(engine,"A",signals,1,"trusted-reader");
        assertFalse(evaluate(engine,measuredFrame(signals)).decision().change());
        reference(engine,"A",signals,2,"trusted-reader");
        var result=evaluate(engine,measuredFrame(signals));
        assertTrue(result.decision().change()); assertEquals(SmartEngine.Readiness.SCENE,result.decision().readiness());
        assertEquals(80,result.candidates().get(0).baseScore(),0);
        assertEquals(0,result.candidates().get(0).features().knownMask() & 2);
        assertTrue(engine.samples.stream().noneMatch(MemoryPolicy::calibrationTarget));
    }

    @Test public void referenceRevocationMatchesAidSourceAndReferenceExactly() {
        SmartEngine engine=new SmartEngine();
        reference(engine,"A",Map.of("w:derived",-50),1,"reader-x");
        reference(engine,"A",Map.of("w:derived",-50),2,"reader-x");
        reference(engine,"A",Map.of("w:other-reference",-50),3,"reader-y");
        reference(engine,"A",Map.of("w:other-reference",-50),4,"reader-y");
        reference(engine,"B",Map.of("w:derived",-50),5,"reader-x");
        reference(engine,"B",Map.of("w:derived",-50),6,"reader-x");
        label(engine,"A",Map.of("w:manual",-50),7,EvidenceIdentity.Origin.MANUAL,true,true);
        label(engine,"A",Map.of("w:manual",-50),8,EvidenceIdentity.Origin.MANUAL,true,true);
        assertEquals(4,engine.sceneMemory.snapshot().entries().size());
        engine.revokeReference("A","reader-x");
        assertEquals(6,engine.samples.size()); assertEquals(3,engine.sceneMemory.snapshot().entries().size());
        assertTrue(engine.samples.stream().noneMatch(s -> s.aid().equals("A") && s.identity().referenceId().equals("reader-x")));
        assertEquals(2,engine.samples.stream().filter(s -> s.identity().origin()==EvidenceIdentity.Origin.MANUAL).count());
        assertEquals(2,engine.samples.stream().filter(s -> s.aid().equals("B") && s.identity().referenceId().equals("reader-x")).count());
        assertEquals(2,engine.samples.stream().filter(s -> s.aid().equals("A") && s.identity().referenceId().equals("reader-y")).count());
        engine.revokeReference("A",""); assertEquals(6,engine.samples.size());
    }

    @Test public void referenceWithdrawalRemovesAnUnderSupportedCapsuleButNotStrongRows() {
        SmartEngine engine=new SmartEngine(); var signals=Map.of("w:site",-50);
        reference(engine,"A",signals,1,"reader-x"); reference(engine,"A",signals,2,"reader-x");
        label(engine,"A",signals,3,EvidenceIdentity.Origin.MANUAL,true,true);
        assertEquals(1,engine.sceneMemory.snapshot().entries().size());
        engine.revokeReference("A","reader-x");
        assertEquals(1,engine.samples.size());
        assertEquals(EvidenceIdentity.Origin.MANUAL,engine.samples.get(0).identity().origin());
        assertTrue(engine.sceneMemory.snapshot().entries().isEmpty());
        assertEquals(SmartEngine.Readiness.LABELLED,evaluate(engine,measuredFrame(signals)).decision().readiness());
    }

    @Test public void referenceWithdrawalRehomesStrongWitnessesAfterTheirRawRowsWereEvicted() {
        SmartEngine engine=new SmartEngine(); var signals=Map.of("w:site",-50);
        reference(engine,"A",signals,1,"reader-x"); reference(engine,"A",signals,2,"reader-x");
        label(engine,"A",signals,3,EvidenceIdentity.Origin.MANUAL,true,true);
        var original=engine.samples.get(2);
        engine.samples.clear(); engine.revokeReference("A","reader-x");
        assertEquals(List.of(original),engine.samples);
        assertTrue(engine.sceneMemory.snapshot().entries().isEmpty());
        assertEquals(SmartEngine.Readiness.LABELLED,evaluate(engine,measuredFrame(signals)).decision().readiness());
    }

    @Test public void sameMeasurementReferenceUpgradeKeepsTheNewPointerAndOldFrame() {
        SmartEngine engine=new SmartEngine(); var original=Map.of("w:site",-60);
        var passive=identity("contact","visit","measurement",EvidenceIdentity.Origin.PASSIVE)
            .withMeasurements(Map.of("w:site","old-wifi"));
        engine.learn("A",measuredFrame(original),WALL,true,false,false,passive);
        engine.learn("A",measuredFrame(Map.of("w:site",-50)),WALL+1000,true,false,true,
            passive.withReaderReference("reader-x").withMeasurements(Map.of("w:site","later-wifi")));
        assertEquals(1,engine.samples.size());
        assertEquals("reader-x",engine.samples.get(0).identity().referenceId());
        assertEquals(original,engine.samples.get(0).signals());
        assertEquals(Map.of("w:site","old-wifi"),engine.samples.get(0).identity().featureMeasurements());
        engine.learn("A",measuredFrame(Map.of("w:site",-50)),WALL+2000,true,false,true,passive.withReaderReference("reader-y"));
        engine.revokeReference("A","reader-x"); assertEquals(1,engine.samples.size());
        engine.revokeReference("A","reader-y"); assertTrue(engine.samples.isEmpty());
    }

    @Test public void explicitEvidenceUsesTheMatureDomainOnceItsSceneHasTwoVisits() {
        SmartEngine engine=new SmartEngine(); var signals=Map.of("w:site",-50);
        label(engine,"A",signals,1,EvidenceIdentity.Origin.MANUAL,true,true);
        label(engine,"A",signals,2,EvidenceIdentity.Origin.MANUAL,true,true);
        var result=evaluate(engine,measuredFrame(signals));
        assertEquals(SmartEngine.Readiness.SCENE,result.decision().readiness());
        assertTrue(result.candidates().get(0).calibrationCandidate().executable());
    }

    @Test public void oneLabelCannotHideAKnownCompetitorWhoseDistinguishingBleIsMissing() {
        SmartEngine engine=new SmartEngine();
        label(engine,"A",Map.of("w:site",-50,"b:shared",-45),1,EvidenceIdentity.Origin.MANUAL,true,true);
        train(engine,"B",Map.of("b:shared",-80));
        add(engine,"B",Map.of("b:shared",-80),"Bc3","Bv3","Bm3",2000);
        var missing=evaluate(engine,measuredFrame(Map.of("w:site",-50)));
        assertFalse(missing.decision().change()); assertEquals(SmartEngine.Readiness.NONE,missing.decision().readiness());
        assertTrue(missing.radioCounterexamples().get("A").contains("B"));
        var present=evaluate(engine,measuredFrame(Map.of("w:site",-50,"b:shared",-45)));
        assertTrue(present.decision().change()); assertEquals(SmartEngine.Readiness.LABELLED,present.decision().readiness());
        var contrary=evaluate(engine,measuredFrame(Map.of("w:site",-50,"b:shared",-80)));
        assertFalse(contrary.candidates().get(0).evidenceQualified());
    }

    @Test public void accuratePartialBleDoesNotEraseEstablishedWifi() {
        SmartEngine engine = new SmartEngine();
        train(engine,"A",Map.of("w:site",-50,"b:x",-50,"b:y",-60));
        var wifi = evaluate(engine,frame(Map.of("w:site",-50)));
        var partial = evaluate(engine,frame(Map.of("w:site",-50,"b:x",-50)));
        assertTrue(wifi.decision().change()); assertTrue(partial.decision().change());
        assertEquals("A",partial.decision().aid());
        assertEquals(wifi.candidates().get(0).baseScore(),partial.candidates().get(0).baseScore(),0);
    }

    @Test public void partialBleStillCarriesAnActuallyMeasuredContradiction() {
        SmartEngine engine = new SmartEngine();
        train(engine,"A",Map.of("w:site",-50,"b:x",-50,"b:y",-60));
        var result = evaluate(engine,frame(Map.of("w:site",-50,"b:x",-85)));
        assertFalse(result.decision().change());
        assertFalse(result.candidates().get(0).evidenceQualified());
    }

    @Test public void completedBleScanStillRejectsInsufficientStableCoreCoverage() {
        SmartEngine engine = new SmartEngine();
        train(engine,"A",Map.of("w:site",-50,"b:x",-50,"b:y",-60));
        var complete = new SmartEngine.Frame(Map.of("w:site",-50,"b:x",-50),Set.of(),ELAPSED,9,
            Map.of(),Map.of("b:",ELAPSED));
        assertFalse(evaluate(engine,complete).decision().change());
    }

    @Test public void partialBleCannotEraseAKnownUnobservedCompetitor() {
        SmartEngine engine = new SmartEngine();
        train(engine,"A",Map.of("w:site",-50,"b:x",-50,"b:y",-60));
        train(engine,"B",Map.of("w:site",-50,"b:z",-50,"b:q",-60));
        var result = evaluate(engine,frame(Map.of("w:site",-50,"b:x",-50)));
        assertFalse(result.decision().change());
        assertTrue(result.radioCounterexamples().get("A").contains("B"));
    }

    @Test public void closerImmatureSceneCannotHideAnExecutableMatureScene() {
        SmartEngine engine = new SmartEngine(); train(engine,"A",Map.of("w:site",-50));
        var before = evaluate(engine,frame(Map.of("w:site",-56)));
        assertTrue(before.decision().change());
        add(engine,"A",Map.of("w:site",-60),"new-c1","one-new-visit","new-m1",2000);
        add(engine,"A",Map.of("w:site",-60),"new-c2","one-new-visit","new-m2",3000);
        var after = evaluate(engine,frame(Map.of("w:site",-56)));
        assertTrue(after.decision().change()); assertEquals("A",after.decision().aid());
        assertEquals(before.candidates().get(0).baseScore(),after.candidates().get(0).baseScore(),0);
        assertEquals(SmartEngine.Readiness.SCENE,after.decision().readiness());
    }

    @Test public void aNewMeasurementOfOneContactKeepsItsOwnFrozenFrame() {
        SmartEngine engine = new SmartEngine();
        engine.learn("A",measuredFrame(Map.of("w:site",-60)),WALL,true,false,false,
            identity("contact","visit","m1",EvidenceIdentity.Origin.PASSIVE).withMeasurements(Map.of("w:site","m1:w:site")));
        add(engine,"A",Map.of("w:site",-50),"contact","visit","m2",1000);
        assertEquals(2,engine.samples.size());
        assertEquals(Integer.valueOf(-60),engine.samples.get(0).signals().get("w:site"));
        assertEquals(Integer.valueOf(-50),engine.samples.get(1).signals().get("w:site"));
        assertEquals(WALL+1000,engine.samples.get(1).time());
        assertEquals(1,LearningMemory.independent(engine.samples).size());
        assertFalse(evaluate(engine,frame(Map.of("w:site",-50))).decision().change());
    }

    @Test public void sameAggregatePromotionCannotBackfillLaterFeatureMeasurements() {
        SmartEngine engine = new SmartEngine();
        for (int i=0;i<2;i++) engine.learn("A",measuredFrame(Map.of("w:site",-50+i)),WALL+i*1000L,
            i==0,false,i>0,identity("contact","visit","aggregate",i==0
                ? EvidenceIdentity.Origin.PASSIVE : EvidenceIdentity.Origin.NATIVE_RESULT)
                .withMeasurements(Map.of("w:site","wifi:"+i)));
        assertEquals(1,engine.samples.size());
        var kept=engine.samples.get(0);
        assertEquals(EvidenceIdentity.Origin.NATIVE_RESULT,kept.identity().origin());
        assertEquals(Map.of("w:site","wifi:0"),kept.identity().featureMeasurements());
        assertEquals(Integer.valueOf(-50),kept.signals().get("w:site"));
        assertEquals(WALL,kept.time());
        assertFalse(evaluate(engine,frame(Map.of("w:site",-50))).decision().change());
    }

    @Test public void oneNewVisitRefreshesAMatureCapsuleAfterRawEviction() {
        SmartEngine engine = new SmartEngine(); train(engine,"A",Map.of("w:site",-50));
        assertEquals(2,engine.sceneMemory.snapshot().entries().get(0).prototype().visits());
        engine.samples.clear();
        add(engine,"A",Map.of("w:site",-51),"new-contact","new-visit","new-measurement",2000);
        assertEquals(1,engine.samples.size());
        var capsule=engine.sceneMemory.snapshot().entries().get(0);
        assertEquals(WALL+2000,capsule.lastWall());
        assertEquals(3,capsule.prototype().visits());
        assertEquals(3,capsule.prototype().measurements());
    }

    @Test public void weakerRepeatCannotDowngradeStrongMeasurementProvenance() {
        SmartEngine engine = new SmartEngine();
        add(engine,"A",Map.of("w:site",-50),"contact","visit","m1",0);
        engine.learn("A",frame(Map.of("w:site",-60)),WALL+1000,true,false,false,
            identity("contact","visit","m1",EvidenceIdentity.Origin.PASSIVE));
        assertEquals(1,engine.samples.size());
        var kept=engine.samples.get(0);
        assertEquals(EvidenceIdentity.Origin.NATIVE_RESULT,kept.identity().origin());
        assertTrue(MemoryPolicy.calibrationTarget(kept));
        assertEquals(WALL,kept.time()); assertEquals(Integer.valueOf(-50),kept.signals().get("w:site"));
    }

    @Test public void strongPromotionRetainsOriginalMeasurementCutoff() {
        SmartEngine engine = new SmartEngine();
        engine.learn("A",measuredFrame(Map.of("w:site",-60)),WALL,true,false,false,
            identity("contact","visit","m1",EvidenceIdentity.Origin.PASSIVE).withMeasurements(Map.of("w:site","m1:w:site")));
        add(engine,"A",Map.of("w:site",-50),"contact","visit","m1",1000);
        assertEquals(1,engine.samples.size());
        var kept=engine.samples.get(0);
        assertEquals(EvidenceIdentity.Origin.NATIVE_RESULT,kept.identity().origin());
        assertTrue(MemoryPolicy.calibrationTarget(kept));
        assertEquals(WALL,kept.time()); assertEquals(Integer.valueOf(-60),kept.signals().get("w:site"));
    }

    @Test public void distinctVisitsWithEqualWallAndSignalsAreNotLegacyDuplicates() {
        SmartEngine engine = new SmartEngine();
        add(engine,"A",Map.of("w:site",-50),"contact1","visit1","m1",0);
        add(engine,"A",Map.of("w:site",-50),"contact2","visit2","m2",0);
        assertEquals(2,engine.samples.size());
        assertEquals(2,LearningMemory.independent(engine.samples).size());
        assertTrue(evaluate(engine,frame(Map.of("w:site",-50))).decision().change());
    }

    @Test public void calibrationUsesTheBaselineMarginUntilItsDedicatedPolicyIsExplicitlySelected() {
        SmartEngine engine=new SmartEngine(); var signals=Map.of("w:site",-50);
        train(engine,"A",signals); train(engine,"B",signals);
        var frozen=engine.evaluate(CARDS,frame(signals),"A","",0,Map.of(),WALL+10000,ELAPSED);
        var adjustments=Map.of("A",0d,"B",3d);
        assertEquals(SmartEngine.Readiness.NONE,engine.applyCalibration(frozen,adjustments,"A").readiness());
        var specialized=engine.applyCalibration(frozen,adjustments,"A",SelectionCalibration.CALIBRATED_MINIMUM_MARGIN);
        assertEquals("B",specialized.aid()); assertTrue(specialized.change());
        assertEquals(SmartEngine.Readiness.SCENE,specialized.readiness());
        for (double invalid : new double[]{0,2,4,Double.NaN,Double.POSITIVE_INFINITY})
            assertEquals(SmartEngine.Readiness.NONE,engine.applyCalibration(frozen,adjustments,"A",invalid).readiness());
    }

    @Test public void dedicatedCalibrationMarginCannotReverseActualRadioCounterevidence() {
        SmartEngine engine=new SmartEngine();
        Map<String,Integer> a=new HashMap<>(),b=new HashMap<>(),query=new HashMap<>();
        for (int n=0;n<4;n++) { a.put("w:"+n,-50); b.put("w:"+n,-50); query.put("w:"+n,-42); }
        a.put("w:distance",-45); b.put("w:distance",-75); query.put("w:distance",-67);
        a.put("r:shared",-40); query.put("r:shared",-40); train(engine,"A",a); train(engine,"B",b);
        var frozen=engine.evaluate(CARDS,frame(query),"A","",0,Map.of(),WALL+10000,ELAPSED);
        assertEquals(SmartEngine.Readiness.NONE,frozen.decision().readiness());
        assertTrue(frozen.radioCounterexamples().get("A").contains("B"));
        assertEquals(SmartEngine.Readiness.NONE,engine.applyCalibration(frozen,Map.of("A",10d,"B",-10d),"A",
            SelectionCalibration.CALIBRATED_MINIMUM_MARGIN).readiness());
    }

    @Test public void dedicatedCalibrationMarginCannotLowerTheScoreFloorOrAdmitSingletonLabels() {
        SmartEngine lowScore=new SmartEngine();
        Map<String,Integer> weakFit=Map.of("w:site",-60),query=Map.of("w:site",-50);
        train(lowScore,"A",weakFit); train(lowScore,"B",weakFit);
        var frozen=lowScore.evaluate(CARDS,frame(query),"A","",0,Map.of(),WALL+10000,ELAPSED);
        assertTrue(frozen.candidates().stream().allMatch(SmartEngine.CandidateEvidence::evidenceQualified));
        assertEquals(SmartEngine.Readiness.NONE,lowScore.applyCalibration(frozen,Map.of("B",3d),"A",
            SelectionCalibration.CALIBRATED_MINIMUM_MARGIN).readiness());
        SmartEngine labelled=new SmartEngine();
        label(labelled,"A",query,1,EvidenceIdentity.Origin.MANUAL,true,true);
        label(labelled,"B",query,2,EvidenceIdentity.Origin.MANUAL,true,true);
        var singletons=labelled.evaluate(CARDS,measuredFrame(query),"A","",0,Map.of(),WALL+10000,ELAPSED);
        assertEquals(SmartEngine.Readiness.NONE,labelled.applyCalibration(singletons,Map.of("B",3d),"A",
            SelectionCalibration.CALIBRATED_MINIMUM_MARGIN).readiness());
    }

    @Test public void realSceneFeaturesCanPassProspectiveCalibrationAndChangeTheExecutedTarget() {
        SmartEngine engine=new SmartEngine(); SelectionCalibration calibration=new SelectionCalibration();
        train(engine,"A",Map.of("w:site",-56,"t:region",-80));
        train(engine,"B",Map.of("w:site",-54,"t:other",-80));
        var query=frame(Map.of("w:site",-50,"t:region",-80));
        String context="real-engine-radio-cell";
        SmartEngine.Evaluation last=null; long at=WALL+100000;
        for (int n=0;n<24;n++) {
            at=WALL+100000+n*20000L;
            last=engine.evaluate(CARDS,query,"A","",0,Map.of(),at,ELAPSED);
            assertEquals(SmartEngine.Readiness.NONE,last.decision().readiness());
            assertTrue(last.radioCounterexamples().values().stream().allMatch(Set::isEmpty));
            var candidates=last.candidates().stream().map(SmartEngine.CandidateEvidence::calibrationCandidate).toList();
            var frozen=new SelectionCalibration.FrozenExample("real-example:"+n,context,"real-visit:"+n,"real-measurement:"+n,
                "A",SelectionCalibration.Action.hold("A"),15,at,at-1,true,candidates,
                new SelectionCalibration.ActionConstraints(65,Set.of()));
            assertTrue(calibration.offer(frozen));
            assertTrue(calibration.feedback(frozen.id(),"B",SelectionCalibration.FeedbackSource.MANUAL_CORRECTION,
                at+10,frozen.visitId()).accepted());
        }
        var status=calibration.status(context,at+10);
        assertEquals(SelectionCalibration.Mode.ACTIVE,status.mode());
        assertTrue(status.disagreements()>=SelectionCalibration.MIN_DISAGREEMENTS);
        assertTrue(status.shadowHolds()<status.baselineHolds());
        var candidates=last.candidates().stream().map(SmartEngine.CandidateEvidence::calibrationCandidate).toList();
        var adjustments=calibration.adjust(context,candidates,at+10);
        assertEquals(SmartEngine.Readiness.NONE,engine.applyCalibration(last,adjustments,"A").readiness());
        var action=engine.applyCalibration(last,adjustments,"A",SelectionCalibration.CALIBRATED_MINIMUM_MARGIN);
        assertTrue(action.change()); assertEquals("B",action.aid());
        assertEquals(SmartEngine.Readiness.SCENE,action.readiness());
        var harm=new SelectionCalibration.FrozenExample("real-harm",context,"harm-visit","harm-measurement",
            "A",SelectionCalibration.Action.hold("A"),15,at+20000,at+19999,true,candidates,
            new SelectionCalibration.ActionConstraints(65,Set.of()));
        assertTrue(calibration.offer(harm));
        assertTrue(calibration.feedback(harm.id(),"A",SelectionCalibration.FeedbackSource.TRUSTED_NATIVE_TARGET,
            at+20010,harm.visitId()).accepted());
        assertEquals(SelectionCalibration.Mode.OBSERVING,calibration.status(context,at+20010).mode());
        assertTrue(calibration.adjust(context,candidates,at+20010).values().stream().allMatch(value -> value==0));
    }

    @Test public void episodeCorrectionPreservesIndependentTargetsAndOtherReaderReferences() {
        SmartEngine engine=new SmartEngine(); var signals=Map.of("w:site",-50); var current=measuredFrame(signals);
        var correctedContact=sharedEpisode("current",EvidenceIdentity.Origin.READER_REFERENCE,"reader-bad");
        var sameReference=sharedEpisode("same-reference",EvidenceIdentity.Origin.READER_REFERENCE,"reader-bad");
        var otherReference=sharedEpisode("other-reference",EvidenceIdentity.Origin.READER_REFERENCE,"reader-good");
        engine.learn("A",current,WALL,true,false,true,correctedContact);
        engine.learn("A",current,WALL+1000,true,false,true,sameReference);
        engine.learn("A",current,WALL+2000,true,false,true,otherReference);
        var manual=sharedEpisode("upgraded-manual",EvidenceIdentity.Origin.PASSIVE,"");
        engine.learn("A",current,WALL+3000,true,false,false,manual);
        engine.learn("A",current,WALL+3500,true,true,true,manual.withOrigin(EvidenceIdentity.Origin.MANUAL));
        var nativeTarget=sharedEpisode("upgraded-native",EvidenceIdentity.Origin.PASSIVE,"");
        engine.learn("A",current,WALL+4000,true,false,false,nativeTarget);
        engine.learn("A",current,WALL+4500,false,false,true,nativeTarget.withOrigin(EvidenceIdentity.Origin.NATIVE_RESULT));
        engine.learn("A",current,WALL+5000,true,false,false,sharedEpisode("dependent-weak",EvidenceIdentity.Origin.PASSIVE,""));
        var otherEpisode=new EvidenceIdentity("other-episode","other-visit","other-measurement","different-model-episode",
            EvidenceIdentity.Origin.PASSIVE,Map.of("w:site","other-wifi"));
        engine.learn("A",current,WALL+6000,true,false,false,otherEpisode);
        engine.learn("B",current,WALL+7000,true,false,true,correctedContact);
        var otherSiteFrame=measuredFrame(Map.of("w:elsewhere",-50));
        var otherSite=EvidenceFixtures.measured(sharedEpisode("other-site",EvidenceIdentity.Origin.PASSIVE,""),otherSiteFrame.signals());
        engine.learn("A",otherSiteFrame,WALL+7500,true,false,false,otherSite);
        assertEquals(9,engine.samples.size());
        engine.correctRecent("A",current,WALL+8000,correctedContact.withOrigin(EvidenceIdentity.Origin.MANUAL));
        assertEquals(6,engine.samples.size());
        assertTrue(engine.samples.stream().anyMatch(s -> s.identity().equals(otherSite)));
        assertTrue(engine.samples.stream().noneMatch(s -> s.aid().equals("A")
            && Set.of("current","dependent-weak","other-episode").contains(s.identity().contactId())));
        assertEquals(1,engine.samples.stream().filter(s -> s.identity().origin()==EvidenceIdentity.Origin.MANUAL).count());
        assertEquals(1,engine.samples.stream().filter(s -> s.identity().origin()==EvidenceIdentity.Origin.NATIVE_RESULT).count());
        assertTrue(engine.samples.stream().anyMatch(s -> s.identity().equals(sameReference)));
        assertTrue(engine.samples.stream().anyMatch(s -> s.identity().equals(otherReference)));
        assertFalse("An unconfirmed same-scene trial is withdrawn even from another episode",
            engine.samples.stream().anyMatch(s -> s.identity().equals(otherEpisode)));
        assertTrue(engine.sceneMemory.snapshot().entries().stream().flatMap(entry -> entry.witnesses().stream())
            .anyMatch(s -> s.identity().origin()==EvidenceIdentity.Origin.MANUAL));
        engine.revokeReference("A","reader-bad");
        assertEquals(5,engine.samples.size());
        assertTrue(engine.samples.stream().anyMatch(s -> s.identity().equals(otherSite)));
        assertTrue(engine.samples.stream().noneMatch(s -> s.aid().equals("A") && s.identity().referenceId().equals("reader-bad")));
        assertTrue(engine.samples.stream().anyMatch(s -> s.aid().equals("B") && s.identity().equals(correctedContact)));
        assertTrue(engine.samples.stream().anyMatch(s -> s.identity().equals(otherReference)));
        assertEquals(2,engine.samples.stream().filter(s -> s.identity().hasExplicitTarget()).count());
    }

    @Test public void exactContactCorrectionStillWithdrawsEveryIndependentTargetSource() {
        var signals=Map.of("w:site",-50); var current=measuredFrame(signals);
        for (var origin : List.of(EvidenceIdentity.Origin.MANUAL,EvidenceIdentity.Origin.NATIVE_RESULT,EvidenceIdentity.Origin.READER_REFERENCE)) {
            SmartEngine engine=new SmartEngine();
            var exact=sharedEpisode("current",origin,origin==EvidenceIdentity.Origin.READER_REFERENCE ? "reader-bad" : "");
            var sibling=sharedEpisode("sibling",origin,origin==EvidenceIdentity.Origin.READER_REFERENCE ? "reader-good" : "");
            engine.learn("A",current,WALL,true,true,true,exact);
            engine.learn("A",current,WALL+1000,true,true,true,sibling);
            engine.correctRecent("A",current,WALL+2000,exact.withOrigin(EvidenceIdentity.Origin.MANUAL));
            assertEquals(1,engine.samples.size()); assertEquals(sibling,engine.samples.get(0).identity());
        }
    }

    @Test public void contactCorrectionBeforeReferenceRevocationKeepsEvictedStrongWitnesses() {
        SmartEngine engine=new SmartEngine(); var signals=Map.of("w:site",-50); var current=measuredFrame(signals);
        var reference=sharedEpisode("current",EvidenceIdentity.Origin.READER_REFERENCE,"reader-bad");
        var manual=sharedEpisode("independent-manual",EvidenceIdentity.Origin.MANUAL,"");
        engine.learn("A",current,WALL,true,false,true,reference);
        engine.learn("A",current,WALL+1000,true,true,true,manual);
        var original=engine.samples.get(1); engine.samples.clear();
        engine.correctRecent("A",current,WALL+2000,reference.withOrigin(EvidenceIdentity.Origin.MANUAL));
        engine.revokeReference("A","reader-bad");
        assertEquals(List.of(original),engine.samples);
        assertTrue(engine.sceneMemory.snapshot().entries().isEmpty());
        assertEquals(SmartEngine.Readiness.LABELLED,evaluate(engine,current).decision().readiness());
    }
}
