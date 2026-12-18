package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import static org.junit.Assert.*;

/** Frozen 0.9.76 projection oracle. Clock changes must never be hidden by immutable reuse. */
@RunWith(Parameterized.class)
public class FrameProjectionEquivalenceTest {
    @Parameterized.Parameters(name="signals={0}, shape={1}") public static Collection<Object[]> cases() {
        List<Object[]> rows=new ArrayList<>();
        for(int size:new int[]{0,1,2,4,8,16,32,64,96,128}) for(int mode=0;mode<5;mode++) rows.add(new Object[]{size,mode});
        return rows;
    }
    final int size,mode;
    public FrameProjectionEquivalenceTest(int size,int mode){this.size=size;this.mode=mode;}
    static SmartEngine.Frame original(SmartEngine.Frame frame,long now) {
        Map<String,Integer> fresh=new HashMap<>();
        frame.signals().forEach((key,value)->{if(frame.signalCurrent(key,now))fresh.put(key,value);});
        Map<String,Long> complete=new HashMap<>();
        frame.completeScans().forEach((key,at)->{if((key.equals("w:")||key.equals("b:"))&&at>=0&&now>=at&&now-at<=90000)complete.put(key,at);});
        Map<String,Long> clocks=new HashMap<>();
        frame.observed().forEach((key,at)->{if(fresh.containsKey(key))clocks.put(key,at);});
        return new SmartEngine.Frame(fresh,now>=frame.elapsed()&&now-frame.elapsed()<=90000?frame.near():Set.of(),
            frame.elapsed(),frame.hour(),clocks,complete);
    }
    @Test public void evolvingClocksAndMapsMatchFrozenProjection() {
        long sampled=1_000_000;
        Map<String,Integer> input=new LinkedHashMap<>();Map<String,Long> observed=new LinkedHashMap<>();
        Map<String,Long> scans=new HashMap<>(Map.of("w:",sampled,"b:",sampled-10000));
        Set<String> near=new HashSet<>(Set.of("A","B"));
        for(int i=0;i<size;i++) {
            String key=new String[]{"w:","b:","t:","r:","c:"}[i%5]+i;
            input.put(key,-40-i%60);
            long at=switch(mode){case 1->i==0?sampled-130000:sampled;case 2->sampled-130000;
                case 3->i%2==0?sampled+1:-1;case 4->sampled-(i%4)*30000;default->sampled;};
            if(mode!=4||i%3!=0)observed.put(key,at);
        }
        if(mode==4)observed.put("b:orphan",sampled);
        var frozen=new SmartEngine.Frame(input,near,sampled,9,observed,scans);
        var expectedInput=new HashMap<>(input);var expectedTimes=new HashMap<>(observed);
        input.clear();observed.clear();scans.clear();near.clear();
        for(long shift:new long[]{0,1,-1,29999,30000,30001,89999,90000,90001,119999,120000,120001,200000,0,-1000001}) {
            long now=sampled+shift;
            var expected=original(frozen,now);var actual=frozen.current(now);
            assertEquals("now="+now,expected,actual);
            assertEquals(expectedInput,frozen.signals());assertEquals(expectedTimes,frozen.observed());
            assertEquals(original(expected,now+1),actual.current(now+1));
            assertThrows(UnsupportedOperationException.class,()->actual.signals().put("w:fake",-40));
            assertThrows(UnsupportedOperationException.class,()->actual.observed().put("w:fake",now));
        }
    }
}
