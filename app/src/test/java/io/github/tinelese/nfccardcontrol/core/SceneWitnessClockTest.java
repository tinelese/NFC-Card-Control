package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class SceneWitnessClockTest {
    private static final long WALL=2_000_000_000_000L;
    private static final Map<String,Integer> SIGNALS=Map.of("w:site",-50,"b:beacon",-60);
    private static SmartEngine.Sample sample(String contact,boolean referenced,long time){
        var source=EvidenceFixtures.source(contact,SIGNALS,EvidenceIdentity.Origin.MANUAL);
        if(referenced)source=source.withReaderReference("parent");
        return new SmartEngine.Sample("A",SIGNALS,9,time,referenced,!referenced,true,source,time+500);
    }
    private static SmartEngine model(SmartEngine.Sample a,SmartEngine.Sample b){
        var engine=new SmartEngine();
        assertTrue(engine.sceneMemory.restore(new SceneMemory.Snapshot(1,List.of(new SceneMemory.Entry("capsule","A",List.of(a,b))),0)));
        return engine;
    }
    @Test public void correctionRehomesExactSurvivorIncludingLastPresence(){
        var survivor=sample("independent",false,WALL);var removed=sample("wrong-target",false,WALL+1000);
        var engine=model(survivor,removed);
        engine.correctRecent("A",new SmartEngine.Frame(SIGNALS,Set.of(),1000,9),WALL+2000,removed.identity());
        assertEquals(List.of(survivor),engine.samples);assertTrue(engine.sceneMemory.snapshot().entries().isEmpty());
    }
    @Test public void parentWithdrawalRehomesExactIndependentWitness(){
        var survivor=sample("independent",false,WALL);var removed=sample("borrowed",true,WALL+1000);
        var engine=model(survivor,removed);engine.revokeReference("A","parent");
        assertEquals(List.of(survivor),engine.samples);assertTrue(engine.sceneMemory.snapshot().entries().isEmpty());
        engine.revokeReference("A","parent");assertEquals(List.of(survivor),engine.samples);
    }
    @Test public void existingExactRawSurvivorIsNotDuplicated(){
        var survivor=sample("independent",false,WALL);var removed=sample("borrowed",true,WALL+1000);
        var engine=model(survivor,removed);engine.samples.add(survivor);engine.revokeReference("A","parent");
        assertEquals(List.of(survivor),engine.samples);
    }
    @Test public void ordinaryRedeliveryDoesNotRenewOriginalPresence(){
        var sample=sample("same-contact",false,WALL);var engine=new SmartEngine();engine.samples.add(sample);
        engine.learn("A",new SmartEngine.Frame(SIGNALS,Set.of(),1000,9),WALL+2000,false,true,true,sample.identity());
        assertEquals(List.of(sample),engine.samples);
    }
}
