package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ContinuationLearning085Test {
    private static final long WALL=2_000_000_000_000L;
    private static final List<SmartEngine.Card> CARDS=List.of(new SmartEngine.Card("A","one",true,"same"),new SmartEngine.Card("B","two",true,"same"));
    private SmartEngine.Frame frame(long elapsed) {
        return new SmartEngine.Frame(Map.of("w:one",-48,"w:two",-54),Set.of(),elapsed,9,Map.of("w:one",elapsed,"w:two",elapsed));
    }
    private EvidenceIdentity id(String contact,String visit,String measurement) {
        return new EvidenceIdentity(contact,visit,measurement,"original-exploration",EvidenceIdentity.Origin.ASSOCIATION,
            Map.of("w:one",measurement+":1","w:two",measurement+":2"));
    }
    private void add(SmartEngine engine,String aid,EvidenceIdentity identity,long elapsed) {
        DailyLearning.Result result=new DailyLearning().accept(aid,frame(elapsed),DailyLearning.Evidence.REPORTED,WALL+elapsed,elapsed,identity.contactId(),identity);
        assertEquals(1,result.samples().size()); assertFalse(result.trusted());
        var sample=result.samples().get(0); assertFalse(sample.settled());
        engine.learn(aid,sample.frame(),sample.wall(),true,false,sample.settled(),sample.identity());
    }
    private SmartEngine.Decision choice(SmartEngine engine,long elapsed) {
        return engine.decide(CARDS,frame(elapsed),"B","",0,Map.of(),WALL+elapsed,elapsed);
    }
    @Test public void firstAssociationGuidesATrialAndRepeatedContactsDoNotCreateMatureLabels() {
        SmartEngine engine=new SmartEngine(); add(engine,"A",id("c1","v1","m1"),1000);
        assertTrue(choice(engine,1001).change()); add(engine,"A",id("c2","v2","m2"),21000);
        var decision=choice(engine,22000); assertTrue(decision.change()); assertEquals("A",decision.aid());
        assertEquals(SmartEngine.Readiness.TRIAL,decision.readiness()); assertTrue(SelectionFusion.confident(decision));
        assertEquals(2,MemoryPolicy.counts(engine.samples,WALL+22000).weak());
        assertTrue(engine.samples.stream().noneMatch(MemoryPolicy::established)); assertTrue(engine.trips.isEmpty());
        assertTrue(engine.sceneMemory.snapshot().entries().isEmpty());
        assertTrue(engine.evaluate(CARDS,frame(22000),"B","",0,Map.of(),WALL+22000,22000).candidates().stream().noneMatch(SmartEngine.CandidateEvidence::evidenceQualified));
    }
    @Test public void repeatedContactVisitOrAcquisitionNeverCreatesMatureSupport() {
        for (EvidenceIdentity next:List.of(id("c1","v2","m2"),id("c2","v1","m2"),id("c2","v2","m1"))) {
            SmartEngine engine=new SmartEngine(); add(engine,"A",id("c1","v1","m1"),1000); add(engine,"A",next,21000);
            assertEquals(SmartEngine.Readiness.TRIAL,choice(engine,22000).readiness());
            assertTrue(engine.samples.stream().noneMatch(MemoryPolicy::established));
            assertTrue(engine.samples.stream().noneMatch(MemoryPolicy::calibrationTarget));
        }
    }
    @Test public void aSingleOtherCardObservationVetoesTheSameWirelessTrial() {
        SmartEngine engine=new SmartEngine(); add(engine,"A",id("c1","v1","m1"),1000); add(engine,"A",id("c2","v2","m2"),21000);
        add(engine,"B",id("c3","v3","m3"),41000); assertFalse(choice(engine,42000).change());
    }
    @Test public void expiryAndCorrectionRemovePermissionWithoutCountingItAsFailureOrSuccess() {
        SmartEngine engine=new SmartEngine(); var first=id("c1","v1","m1"); add(engine,"A",first,1000); add(engine,"A",id("c2","v2","m2"),21000);
        assertFalse(choice(engine,21000+MemoryPolicy.OBSERVATION_MS+1).change());
        engine.correctRecent("A",frame(22000),WALL+22000,first); assertTrue(engine.samples.isEmpty());
    }
    @Test public void associationCannotBePromotedByCallerFlagsOrUsedAsAnExplicitTeacher() {
        SmartEngine engine=new SmartEngine(); engine.learn("A",frame(1000),WALL+1000,false,true,true,id("c1","v1","m1"));
        var sample=engine.samples.get(0); assertTrue(sample.inferred()); assertFalse(sample.directed()); assertFalse(sample.settled());
        assertFalse(MemoryPolicy.established(sample)); assertFalse(MemoryPolicy.calibrationTarget(sample));
        assertFalse(sample.identity().supportsMatureSupport());
    }
    @Test public void laterCorrectionWithdrawsTheMatchedTrialEvenAfterSelectionEpisodeChanges() {
        SmartEngine engine=new SmartEngine(); add(engine,"A",id("c1","v1","m1"),1000); add(engine,"A",id("c2","v2","m2"),21000);
        var other=new SmartEngine.Frame(Map.of("w:other",-48),Set.of(),23000,9,Map.of("w:other",23000L));
        var otherId=new EvidenceIdentity("else","else","else","old",EvidenceIdentity.Origin.ASSOCIATION,Map.of("w:other","else"));
        engine.learn("A",other,WALL+23000,true,false,false,otherId);
        var correction=new EvidenceIdentity("later","later","later","new-request",EvidenceIdentity.Origin.MODEL);
        engine.correctRecent("A",frame(25000),WALL+25000,correction);
        assertEquals(1,engine.samples.size()); assertTrue(engine.samples.get(0).signals().containsKey("w:other"));
    }
    @Test public void missingBluetoothCannotBeHiddenBySeveralMatchingWifiSignals() {
        SmartEngine engine=new SmartEngine(); Map<String,Integer> values=Map.of("w:1",-48,"w:2",-50,"w:3",-52,"w:4",-54,"b:1",-50);
        for (int i=0;i<2;i++) {
            long elapsed=1000+i*20000; Map<String,String> ids=new HashMap<>(); Map<String,Long> times=new HashMap<>();
            for (String key:values.keySet()) { ids.put(key,key+":"+i); times.put(key,elapsed); }
            var identity=new EvidenceIdentity("c"+i,"v"+i,"m"+i,"origin",EvidenceIdentity.Origin.ASSOCIATION,ids);
            engine.learn("A",new SmartEngine.Frame(values,Set.of(),elapsed,9,times),WALL+elapsed,true,false,false,identity);
        }
        Map<String,Integer> current=new HashMap<>(values); current.remove("b:1"); Map<String,Long> times=new HashMap<>();
        current.keySet().forEach(k -> times.put(k,22000L));
        assertFalse(engine.decide(CARDS,new SmartEngine.Frame(current,Set.of(),22000,9,times),"B","",0,Map.of(),WALL+22000,22000).change());
    }
    @Test public void aLateDuplicateOffCannotEraseANewerOutsideFieldPreparation() {
        VisitTracker tracker=new VisitTracker("boot"); tracker.begin("first","A",frame(1000),1000,WALL+1000,false);
        tracker.selected("A","first-selection",EvidenceIdentity.Origin.MODEL,1100,WALL+1100); tracker.off(2000,WALL+2000);
        tracker.selected("A","prepared-outside",EvidenceIdentity.Origin.MODEL,3000,WALL+3000);
        tracker.off(2000,4000,WALL+4000);
        tracker.begin("after-preparation","A",frame(20000),20000,WALL+20000,false); assertFalse(tracker.allowsContinuation());
        tracker.off(21000,WALL+21000); tracker.begin("later","A",frame(40000),40000,WALL+40000,false);
        assertTrue(tracker.allowsContinuation());
    }
}
