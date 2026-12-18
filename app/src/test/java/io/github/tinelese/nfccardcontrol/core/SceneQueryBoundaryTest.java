package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class SceneQueryBoundaryTest {
    private static SceneFingerprint.Prototype prototype(Map<String,Integer> values,int support) {
        Map<String,Integer> counts = new HashMap<>(); values.keySet().forEach(key -> counts.put(key,support));
        return new SceneFingerprint.Prototype(values,3,Map.of(),0,3,counts);
    }
    @Test public void missingDistinctBeaconKeepsAColocatedRivalUntilCompleteScan() {
        var here=prototype(Map.of("w:site",-50,"b:local",-45),3);
        var rival=prototype(Map.of("w:site",-50,"b:other",-45),3);
        var current=Map.of("w:site",-50,"b:local",-45);
        assertTrue(SceneFingerprint.unobservedCompetitor(current,Set.of(),here,rival,false));
        assertFalse(SceneFingerprint.unobservedCompetitor(current,Set.of("b:"),here,rival,false));
    }
    @Test public void observedBothDistinctBeaconsDoesNotInventAnUnobservedCompetitor() {
        var here=prototype(Map.of("w:site",-50,"b:local",-45),3);
        var rival=prototype(Map.of("w:site",-50,"b:other",-45),3);
        assertFalse(SceneFingerprint.unobservedCompetitor(Map.of("w:site",-50,"b:local",-45,"b:other",-45),
            Set.of(),here,rival,true));
    }
    @Test public void missingCommonDiscriminatorStillVetoesAfterDistinctMembershipPasses() {
        var here=prototype(Map.of("w:site",-40,"w:common",-50),3);
        var rival=prototype(Map.of("w:site",-70,"w:common",-50),3);
        assertTrue(SceneFingerprint.unobservedCompetitor(Map.of("w:common",-50),Set.of(),here,rival,true));
    }
    @Test public void independentlyMeasuredBleContradictionStillRulesOutRival() {
        var here=prototype(Map.of("w:site",-50,"b:gate",-40),3);
        var rival=prototype(Map.of("w:site",-50,"b:gate",-80),3);
        assertFalse(SceneFingerprint.unobservedCompetitor(Map.of("w:site",-50,"b:gate",-40),Set.of(),here,rival,false));
    }
    @Test public void oneOffSameAccessPointStillCannotDisambiguateTargets() {
        var here=prototype(Map.of("w:site",-40),1);var rival=prototype(Map.of("w:site",-65),1);
        assertTrue(SceneFingerprint.unobservedCompetitor(Map.of("w:site",-40),Set.of(),here,rival,true,1,1));
    }
    private static SmartEngine.Sample sample(int n,long wall) {
        var values=Map.of("w:site",-50);
        return new SmartEngine.Sample("A",values,9,wall,false,true,true,
            EvidenceFixtures.source("source:"+n,values,EvidenceIdentity.Origin.MANUAL));
    }
    @Test public void eligibilityProjectionPreservesOrderIdentityAndDoesNotMutateStoredEvidence() {
        var witnesses=List.of(sample(0,1000),sample(1,2000),sample(2,3000),sample(3,4000));
        var entry=new SceneMemory.Entry("scene","A",witnesses);var memory=new SceneMemory();
        assertTrue(memory.restore(new SceneMemory.Snapshot(1,List.of(entry),0)));
        assertSame(entry,memory.entries("A",4000,s->true).get(0));
        for(int omitted=0;omitted<4;omitted++) {
            int index=omitted;List<SmartEngine.Sample> seen=new ArrayList<>();
            var result=memory.entries("A",4000,s->{seen.add(s);return s!=witnesses.get(index);});
            assertEquals(witnesses,seen);assertEquals(1,result.size());
            assertEquals(witnesses.stream().filter(s->s!=witnesses.get(index)).toList(),result.get(0).witnesses());
            assertEquals("scene",result.get(0).id());
            assertEquals(List.of(entry),memory.snapshot().entries());
        }
        assertTrue(memory.entries("A",4000,s->false).isEmpty());
        assertSame(entry,memory.entries("A",4000,s->true).get(0));
    }
    @Test public void wallRollbackWithholdsFutureWitnessWithoutDroppingOlderPair() {
        var witnesses=List.of(sample(0,1000),sample(1,2000),sample(2,3000));
        var memory=new SceneMemory();var entry=new SceneMemory.Entry("scene","A",witnesses);
        assertTrue(memory.restore(new SceneMemory.Snapshot(1,List.of(entry),0)));
        assertEquals(witnesses.subList(0,2),memory.entries("A",2000).get(0).witnesses());
        assertTrue(memory.entries("A",1999).isEmpty());
        assertSame(entry,memory.entries("A",3000).get(0));
    }
    @Test public void lastWallUsesExactMaximumIncludingPublicInvalidEntries() {
        assertEquals(0,new SceneMemory.Entry("empty","A",List.of()).lastWall());
        assertEquals(4000,new SceneMemory.Entry("unordered","A",List.of(sample(0,4000),sample(1,1000))).lastWall());
        assertEquals(-1,new SceneMemory.Entry("invalid","A",List.of(sample(0,-2),sample(1,-1))).lastWall());
    }
}
