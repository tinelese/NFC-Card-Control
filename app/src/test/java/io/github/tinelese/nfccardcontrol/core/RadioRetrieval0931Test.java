package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class RadioRetrieval0931Test {
    private static final long WALL = 2_000_000_000_000L;
    private static final List<SmartEngine.Card> CARDS = List.of(
        new SmartEngine.Card("A","office",true,""),new SmartEngine.Card("B","bike",true,""));
    private static final Map<String,Integer> WIFI = Map.of("w:shared",-50);

    private static SmartEngine.Frame frame(Map<String,Integer> signals) {
        Map<String,Long> clocks = new HashMap<>();
        signals.keySet().forEach(k -> clocks.put(k,1000L));
        return new SmartEngine.Frame(signals,Set.of(),1000,12,clocks);
    }
    private static void add(SmartEngine engine,String aid,Map<String,Integer> signals,int n,boolean mature) {
        var origin = mature ? EvidenceIdentity.Origin.PASSIVE : EvidenceIdentity.Origin.ASSOCIATION;
        engine.learn(aid,frame(signals),WALL+n,!mature,false,mature,EvidenceFixtures.source(aid+n,signals,origin));
    }
    private static SmartEngine.Evaluation evaluate(SmartEngine engine,Map<String,Integer> signals,long wall) {
        return engine.evaluate(CARDS,frame(signals),"B","",0,Map.of(),wall,1100);
    }

    @Test public void warmMatureWinnerYieldsToNewUnprojectableRivalAndRecoversAfterExpiry() {
        SmartEngine engine = new SmartEngine(s -> null);
        add(engine,"A",WIFI,1,true); add(engine,"A",WIFI,2,true);
        assertTrue(evaluate(engine,WIFI,WALL+10).decision().change());
        add(engine,"B",Map.of("w:shared",-70,"w:other",-48),3,false);
        var conflict = evaluate(engine,WIFI,WALL+10);
        assertEquals(SmartEngine.Readiness.NONE,conflict.decision().readiness());
        assertEquals(Set.of("B"),conflict.radioCounterexamples().get("A"));
        assertTrue(evaluate(engine,WIFI,WALL+4+MemoryPolicy.OBSERVATION_MS).decision().change());
        assertFalse(evaluate(engine,WIFI,WALL+10).decision().change());
        engine.samples.removeIf(s -> s.aid().equals("B"));
        assertTrue(evaluate(engine,WIFI,WALL+10).decision().change());
    }
    @Test public void twoMeasuredLocalContrastsExcludeASharedWeakRival() {
        SmartEngine engine = new SmartEngine();
        var here = Map.of("w:a",-47,"w:b",-49);
        add(engine,"A",here,1,true); add(engine,"A",here,2,true);
        add(engine,"B",Map.of("w:a",-68,"w:b",-70),3,false);
        assertEquals(SmartEngine.Readiness.SCENE,evaluate(engine,here,WALL+10).decision().readiness());
    }
    @Test public void aMatchingCardRetainsAllSiblingsWithoutProjectingUnrelatedCards() {
        List<String> projections = new ArrayList<>();
        SmartEngine engine = new SmartEngine(s -> { projections.add(s.aid()); return s; });
        add(engine,"A",WIFI,1,false);
        add(engine,"B",Map.of("w:remote",-48),2,false);
        assertEquals(SmartEngine.Readiness.TRIAL,evaluate(engine,WIFI,WALL+10).decision().readiness());
        assertEquals(List.of("A"),projections);
    }
    @Test public void opposingRssiMeasurementsCannotCountAsTwoContrastsForOneCard() {
        SmartEngine engine = new SmartEngine();
        Map<String,Integer> a = new HashMap<>(), b = new HashMap<>();
        for (int i=0;i<12;i++) { a.put("w:shared"+i,-50); b.put("w:shared"+i,-50); }
        a.put("w:x",-45); b.put("w:x",-72);
        a.put("w:y",-50); b.put("w:y",-62);
        add(engine,"A",a,1,false); add(engine,"B",b,2,false);
        Map<String,Integer> observed = new HashMap<>(a);
        observed.put("w:y",-57);
        var assessment = ContinuationLearning.assess(CARDS,engine.samples,frame(observed),WALL+10).get("A");
        assertTrue(assessment.matched()); assertEquals(Set.of("B"),assessment.rivals());
        assertFalse(evaluate(engine,observed,WALL+10).decision().change());
    }
    @Test public void firstContactPartialProtocolAndTrialMustAgreeAndRemainARevocableTrial() {
        SmartEngine engine = new SmartEngine();
        add(engine,"A",WIFI,1,false);
        var trial = evaluate(engine,WIFI,WALL+10).decision();
        var match = SelectionFusion.choose("B","",Map.of("A",88),false,trial,trial);
        assertEquals(SmartEngine.Readiness.TRIAL,match.decision().readiness());
        assertTrue(match.fused()); assertTrue(match.decision().change()); assertEquals("A",match.readerAid());
        assertTrue(SelectionFusion.choose("B","",Map.of("A",88,"B",88),false,trial,trial).conflict());
        assertTrue(SelectionFusion.choose("B","B",Map.of("B",99),false,trial,trial).conflict());
        assertEquals(SmartEngine.Readiness.PROTOCOL,SelectionFusion.choose("B","B",Map.of("B",99),true,trial,trial).decision().readiness());
        var empty = new SmartEngine.Decision("B",false,"waiting",List.of());
        assertTrue(SelectionFusion.choose("B","",Map.of(),false,empty,trial).conflict());
    }
    @Test public void trialQueueDeadlineComesFromTheOriginalMeasurement() {
        var f = frame(WIFI);
        assertEquals(11000,ContinuationLearning.validThrough(f,10999));
        assertEquals(11000,ContinuationLearning.validThrough(f,11000));
        assertEquals(-1,ContinuationLearning.validThrough(f,11001));
    }
}
