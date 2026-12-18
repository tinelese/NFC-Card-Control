package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import static org.junit.Assert.*;

/** Statistical expectations and provenance contracts, independent of the implementation. */
@RunWith(Parameterized.class)
public class SceneStatisticsWorkTest {
    @Parameterized.Parameters(name="radios={0}, evidence={1}")
    public static Collection<Object[]> cases() {
        List<Object[]> rows = new ArrayList<>();
        for (int size : new int[]{0,1,2,3,4,8,16,32,64,128})
            for (int mode=0; mode<10; mode++) rows.add(new Object[]{size,mode});
        return rows;
    }
    private final int size, mode;
    public SceneStatisticsWorkTest(int size,int mode) { this.size=size; this.mode=mode; }
    private String key(int i) {
        String suffix = mode==9 ? String.format("%8s",Integer.toBinaryString(i)).replace(' ','0')
            .replace("0","Aa").replace("1","BB") : "radio"+i;
        return (i%2==0 ? "w:" : "b:")+suffix;
    }
    @Test public void preservesStatisticsAndIndependentEvidenceAtEverySize() {
        int[] levels = switch(mode) {
            case 0 -> new int[]{-50,-51};
            case 1 -> new int[]{-40,-50,-80};
            case 2,8 -> new int[]{-40,-50,-60,-90};
            case 3 -> new int[]{-50,-50,-60,-60};
            case 4 -> new int[]{-30,-31,-40,-50,-60,-90};
            case 5 -> new int[]{-50,-50,-50,-50};
            case 6 -> new int[]{-40,-50,-60,-90};
            case 7 -> new int[]{-20,-20,-50,-60};
            default -> new int[]{-125,-115,-105,-95,-85};
        };
        List<SmartEngine.Sample> rows = new ArrayList<>();
        for (int n=0; n<levels.length; n++) {
            Map<String,Integer> signals = new LinkedHashMap<>();
            Map<String,String> measured = new HashMap<>();
            for (int i=0; i<size; i++) {
                signals.put(key(i),levels[n]);
                if (mode!=6 || n<2) measured.put(key(i),"scan:"+(mode==5 ? 0 : mode==3 ? n/2 : mode==4 && n<2 ? 0 : n));
            }
            signals.put("r:reader",-50); signals.put("t:cell",-70);
            measured.put("r:reader","reader"+n); measured.put("t:cell","cell"+n);
            var origin = mode==7 && n<2 ? EvidenceIdentity.Origin.EXPLORATION : EvidenceIdentity.Origin.MANUAL;
            var id = new EvidenceIdentity("c"+n,"v"+(mode==8 ? 0 : n),"m"+n,"e"+n,origin,measured);
            rows.add(new SmartEngine.Sample("A",signals,9,1000+n,false,true,true,id));
        }
        var frozen=List.copyOf(rows);
        var actual=SceneFingerprint.summarize(rows);
        if (size==0 || mode==5 || mode==6) assertNull(actual);
        else {
            int center = mode==0 || mode==1 ? -50 : mode==9 ? -105 : -55;
            int visits = switch(mode) { case 4 -> 4; case 7 -> 2; case 8 -> 1; default -> levels.length; };
            int measurements = switch(mode) { case 3,7 -> 2; case 4 -> 4; default -> levels.length; };
            assertEquals(size,actual.signals().size());
            assertEquals(visits,actual.visits()); assertEquals(measurements,actual.measurements());
            for (int i=0; i<size; i++) {
                assertEquals(Integer.valueOf(center),actual.signals().get(key(i)));
                assertEquals(Integer.valueOf(measurements),actual.featureMeasurements().get(key(i)));
                if (measurements>=3) assertEquals(14.826,actual.deviation().get(key(i)),0.00000000001);
                else assertFalse(actual.deviation().containsKey(key(i)));
            }
        }
        assertEquals(frozen,rows);
        Collections.reverse(rows);
        assertEquals(actual,SceneFingerprint.summarize(rows));
        assertEquals(actual,SceneFingerprint.summarize(List.copyOf(rows)));
    }
}
