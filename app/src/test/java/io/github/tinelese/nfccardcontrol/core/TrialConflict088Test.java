package io.github.tinelese.nfccardcontrol.core;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class TrialConflict088Test {
    private static final long WALL=2_000_000_000_000L;
    private static final List<SmartEngine.Card> CARDS=List.of(new SmartEngine.Card("A","one",true,""),new SmartEngine.Card("B","two",true,""));
    private SmartEngine.Frame frame(Map<String,Integer> signals,Map<String,Long> scans) {
        Map<String,Long> times=new HashMap<>();signals.keySet().forEach(k->times.put(k,2000L));
        return new SmartEngine.Frame(signals,Set.of(),2000,9,times,scans);
    }
    private SmartEngine engine(Map<String,Integer> rival) {
        SmartEngine engine=new SmartEngine();
        for(String aid:List.of("A","B")) {
            var signals=aid.equals("A")?Map.of("w:shared",-50):rival;
            var id=EvidenceFixtures.source(aid,signals,EvidenceIdentity.Origin.ASSOCIATION);
            engine.learn(aid,frame(signals,Map.of()),WALL,true,false,false,id);
        }
        return engine;
    }
    @Test public void unknownRivalBluetoothCannotMakeSharedWifiAUniqueTrial() {
        var engine=engine(Map.of("w:shared",-50,"b:rival",-55));
        var current=frame(Map.of("w:shared",-50),Map.of());
        assertNull(ContinuationLearning.choose(CARDS,engine.samples,current,"B",WALL+1000,List.of()));
        assertFalse(engine.decide(CARDS,current,"B","",0,Map.of(),WALL+1000,2000).change());
    }
    @Test public void missingOneOffBeaconOrSingleWifiContrastCannotResolveTheRival() {
        for(var rival:List.of(Map.of("w:shared",-50,"b:rival",-55),Map.of("w:shared",-85,"b:rival",-55))) {
            var engine=engine(rival);
            var current=frame(Map.of("w:shared",-50),rival.get("w:shared")==-50?Map.of("b:",2000L):Map.of());
            assertNull(ContinuationLearning.choose(CARDS,engine.samples,current,"B",WALL+1000,List.of()));
            assertEquals(Set.of("B"),ContinuationLearning.assess(CARDS,engine.samples,current,WALL+1000).get("A").rivals());
        }
    }
    @Test public void twoActualWifiContrastsCanResolveTheRival() {
        var engine = new SmartEngine();
        for (String aid : List.of("A", "B")) {
            var signals = aid.equals("A") ? Map.of("w:one", -40, "w:two", -45) : Map.of("w:one", -68, "w:two", -70);
            engine.learn(aid, frame(signals, Map.of()), WALL, true, false, false,
                EvidenceFixtures.source(aid, signals, EvidenceIdentity.Origin.ASSOCIATION));
        }
        var result = ContinuationLearning.choose(CARDS,engine.samples,frame(Map.of("w:one", -40, "w:two", -45),Map.of()),"B",WALL+1000,List.of());
        assertNotNull(result); assertEquals("A", result.aid());
    }
}
