package io.github.tinelese.nfccardcontrol.core;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
public class SceneAliasRecoveryTest {
    private static SmartEngine.Sample row(Map<String,Integer> signals,int n){
        return new SmartEngine.Sample("A",signals,9,2000000000000L+n,false,false,true,
            EvidenceFixtures.source("contact"+n,signals,EvidenceIdentity.Origin.PASSIVE));
    }
    @Test public void aliasCollisionCannotLeaveAnUnserializableScene(){
        var first=row(Map.of("w:shared",-50,"b:old",-40,"b:stable",-100),0);
        var second=row(Map.of("w:shared",-50,"b:old",-40),1);
        var memory=new SceneMemory();
        assertTrue(memory.restore(new SceneMemory.Snapshot(1,List.of(new SceneMemory.Entry("scene","A",List.of(first,second))),0)));
        memory.remapSignals(Map.of("b:old","b:stable"));
        assertTrue("A live remap must not create a scene that persistence refuses",new SceneMemory().restore(memory.snapshot()));
    }
    @Test public void remapKeepsOrphanedWitnessesWithoutInventingMaturity(){
        var first=row(Map.of("w:shared",-50,"b:old",-40,"b:stable",-100),0);
        var second=row(Map.of("w:shared",-50,"b:old",-40),1);
        var engine=new SmartEngine();
        assertTrue(engine.sceneMemory.restore(new SceneMemory.Snapshot(1,List.of(new SceneMemory.Entry("scene","A",List.of(first,second))),0)));
        engine.remapSignals(Map.of("b:old","b:stable"));
        assertTrue(new SceneMemory().restore(engine.sceneMemory.snapshot()));
        assertEquals(List.of(SmartEngine.remap(first,Map.of("b:old","b:stable")),SmartEngine.remap(second,Map.of("b:old","b:stable"))),engine.samples);
        assertTrue("Conflicting measurements cannot stay one mature scene",engine.sceneMemory.snapshot().entries().isEmpty());
        assertEquals(first.identity().measurementFor("b:stable"),engine.samples.get(0).identity().measurementFor("b:stable"));
        assertEquals(second.time(),engine.samples.get(1).time());
    }
    @Test public void unaffectedSceneKeepsItsIdentityAndDoesNotDuplicateSamples(){
        var a=row(Map.of("w:shared",-50,"b:old",-40,"b:stable",-100),0);
        var b=row(Map.of("w:shared",-50,"b:old",-40),1);
        var c=row(Map.of("w:elsewhere",-45),2);var d=row(Map.of("w:elsewhere",-45),3);
        var engine=new SmartEngine();
        assertTrue(engine.sceneMemory.restore(new SceneMemory.Snapshot(1,List.of(
            new SceneMemory.Entry("collision","A",List.of(a,b)),new SceneMemory.Entry("unrelated","A",List.of(c,d))),0)));
        engine.samples.add(a);engine.samples.add(b);
        engine.remapSignals(Map.of("b:old","b:stable"));
        assertTrue(new SceneMemory().restore(engine.sceneMemory.snapshot()));
        assertEquals(2,engine.samples.size());
        var unrelated=engine.sceneMemory.snapshot().entries().stream().filter(e->e.id().equals("unrelated")).findFirst().orElseThrow();
        assertEquals(List.of(c,d),unrelated.witnesses());
        var before=engine.sceneMemory.snapshot();var samples=List.copyOf(engine.samples);
        engine.remapSignals(Map.of("b:old","b:stable"));
        assertEquals(before,engine.sceneMemory.snapshot());assertEquals(samples,engine.samples);
    }
}
