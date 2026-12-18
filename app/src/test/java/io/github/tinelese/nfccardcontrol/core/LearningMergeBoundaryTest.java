package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import static org.junit.Assert.*;

@RunWith(Parameterized.class)
public class LearningMergeBoundaryTest {
    @Parameterized.Parameters(name="history={0}") public static Collection<Object[]> cases() {
        List<Object[]> rows=new ArrayList<>();for(int n:new int[]{0,1,2,4,8,15,16,17,48,63,64,65,240})rows.add(new Object[]{n});return rows;
    }
    final int size;
    public LearningMergeBoundaryTest(int size){this.size=size;}
    private static DailyLearning.Observation row(int n,long wall,String visit,EvidenceIdentity.Origin origin,String reference) {
        Map<String,Integer> signals=Map.of("w:site",-50);
        var id=new EvidenceIdentity("c"+n,visit,"m"+n,"e"+n,origin,Map.of("w:site","scan"+n),reference);
        return new DailyLearning.Observation("A",new SmartEngine.Frame(signals,Set.of(),wall,9),wall,true,id);
    }
    private static SmartEngine.Sample sample(DailyLearning.Observation o) {
        return new SmartEngine.Sample(o.aid(),o.frame().signals(),9,o.wall(),false,false,o.settled(),o.identity());
    }
    @Test public void uniqueAcquisitionsStayIndependentAndResultsRemainCallerOwned() {
        List<DailyLearning.Observation> input=new ArrayList<>();for(int n=0;n<size;n++)input.add(row(n,1000+n,"v"+n,EvidenceIdentity.Origin.MANUAL,""));
        var frozen=List.copyOf(input);Collections.reverse(input);
        var result=DailyLearning.independent(input);
        assertEquals(frozen,result);assertEquals(size,LearningMemory.independent(input.stream().map(LearningMergeBoundaryTest::sample).toList()).size());
        result.add(row(9999,9999,"extra",EvidenceIdentity.Origin.MANUAL,""));result.clear();assertEquals(size,input.size());
    }
    @Test public void repeatedLabelsRetainOriginalVisitsAndNeverAddVotes() {
        List<DailyLearning.Observation> rows=new ArrayList<>();
        for(int n=0;n<size;n++) {
            var original=row(n,1000+n,"v"+n,EvidenceIdentity.Origin.MANUAL,"");rows.add(original);rows.add(original);
            rows.add(row(n,10000+n,"later"+n,EvidenceIdentity.Origin.NATIVE_RESULT,""));
        }
        Collections.reverse(rows);
        var result=DailyLearning.independent(rows);assertEquals(size,result.size());
        var samples=LearningMemory.independent(rows.stream().map(LearningMergeBoundaryTest::sample).toList());assertEquals(size,samples.size());
        for(int n=0;n<size;n++) {
            assertEquals("v"+n,result.get(n).identity().visitId());assertEquals(1000+n,result.get(n).wall());
            assertEquals(EvidenceIdentity.Origin.NATIVE_RESULT,result.get(n).identity().origin());
            assertEquals(result.get(n).identity(),samples.get(n).identity());
        }
    }
    @Test public void sameTimeReferenceChangesKeepTheirActualArrivalOrder() {
        List<DailyLearning.Observation> rows=new ArrayList<>();for(int n=0;n<size;n++)rows.add(row(0,1000,"v",EvidenceIdentity.Origin.READER_REFERENCE,"parent"+n));
        for(int rotation=0;rotation<3;rotation++) {
            Collections.rotate(rows,1);var result=DailyLearning.independent(rows);
            assertEquals(size==0?0:1,result.size());
            if(size>0) {
                assertEquals(rows.get(rows.size()-1).identity().referenceId(),result.get(0).identity().referenceId());
                assertEquals(rows.get(rows.size()-1).identity().referenceId(),LearningMemory.independentMeasurements(
                    rows.stream().map(LearningMergeBoundaryTest::sample).toList()).get(0).identity().referenceId());
            }
        }
    }
}
