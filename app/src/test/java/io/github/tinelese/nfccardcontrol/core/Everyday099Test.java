package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class Everyday099Test {
    private static final long WALL=1_730_000_000_000L;
    private static final SmartEngine.Frame HERE = new SmartEngine.Frame(Map.of("w:a",-55,"b:b",-60),Set.of(),100000,8);
    private final List<SmartEngine.Card> cards = List.of(new SmartEngine.Card("b","B",true,""),
            new SmartEngine.Card("a","A",true,""), new SmartEngine.Card("b","B",true,""),
            new SmartEngine.Card("old","Old",false,""));
    private final SmartEngine engine = new SmartEngine();
    private SmartEngine.Evaluation evaluate(long elapsed) {
        return engine.evaluate(cards,HERE,"","previous",elapsed,Map.of(),WALL,HERE.elapsed());
    }
    @Test public void learnedTimingPreservesAbsentDestinationsProvenanceAndExactBoundaries() {
        for (int i=0;i<8;i++) {
            String to = i == 0 ? "old" : i==1 ? "b" : "a";
            engine.trips.add(new SmartEngine.Trip(i==4 ? "other":"previous",to,
                i==5 ? Map.of("w:distant",-40):HERE.signals(),
                i==6 ? WALL+1 : WALL-SmartEngine.MAX_AGE-(i==7 ? 1 : 0), 9000, i==2,
                "first"+i,"m"+i,"last"+i,"n"+i));
        }
        engine.trips.add(new SmartEngine.Trip("previous","a",HERE.signals(),WALL,9000,false,"same","x","same","y"));
        for(long gap : new long[]{4000,9000,24000}) {
            var rows = evaluate(gap).candidates();
            assertEquals(List.of("a","b"), rows.stream().map(SmartEngine.CandidateEvidence::aid).toList());
            assertEquals(16, rows.get(0).features().knownMask() & 16);
            assertEquals(.5,rows.get(0).features().values()[4],0);
            assertEquals(.25,rows.get(1).features().values()[4],0);
        }
        for(long gap : new long[]{3999,24001,1800001})
            assertEquals(0,evaluate(gap).candidates().get(0).features().knownMask() & 16);
    }
    @Test public void weakSamplesDoNotOutliveChangesToTheModelOrClock() {
        var sample = EvidenceFixtures.sample("a",HERE.signals(),8,WALL-1,true);
        engine.samples.add(sample);
        assertTrue(evaluate(9000).candidates().get(0).baseScore()>0);
        assertEquals(0,engine.evaluate(cards,HERE,"","previous",9000,Map.of(),WALL-2,HERE.elapsed())
                .candidates().get(0).baseScore(),0);
        engine.samples.clear(); var empty=evaluate(9000);
        assertEquals(0,empty.candidates().get(0).baseScore(),0);
        assertEquals(List.of("a","b"),empty.decision().ranks().stream().map(SmartEngine.Rank::aid).toList());
    }
}
