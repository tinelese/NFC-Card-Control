package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Independent reference calculation frozen at 0.9.99. */
public class Release100Test {
    private static double reference(Map<String,Integer> a,Map<String,Integer> b,boolean raw) {
        if (!raw) {
            if(a.equals(b)) return SceneFingerprint.informative(a)?1:0;
            Map<String,Integer> left=SceneFingerprint.radios(a),right=SceneFingerprint.radios(b);
            if(left.isEmpty() || right.isEmpty()) {
                if(!left.isEmpty() || !right.isEmpty()) return 0;
                return Collections.disjoint(SmartEngine.readerKeys(a),SmartEngine.readerKeys(b))?0:1;
            }
            a=left; b=right;
        }
        int modalities=0; double total=0;
        for (String prefix:List.of("w:","b:")) {
            Set<String> left=new HashSet<>();
            for(String k:a.keySet()) if(k.startsWith(prefix)) left.add(k);
            int right=0;
            for(String k:b.keySet()) if(k.startsWith(prefix)) right++;
            if(left.isEmpty() || right==0) continue;
            boolean shared=false; double matched=0;
            for(String k:left) if(b.containsKey(k)) {
                shared=true; double diff=a.get(k)-b.get(k);
                matched+=Math.exp(-diff*diff/200);
            }
            if(!shared && prefix.equals("b:")) continue;
            total+=matched/Math.max(left.size(),right);modalities++;
        }
        double score=modalities==0?0:total/modalities;
        return !raw && SceneFingerprint.contraryBle(a,b)?Math.min(.59,score):score;
    }
    @Test public void randomAndCollidingSignalKeysKeepExactScores() {
        Random r=new Random(145);
        String[] types={"w:","b:","t:","r:","s:"};
        for(int i=0;i<12000;i++) {
            Map<String,Integer> a=new LinkedHashMap<>(), b=new TreeMap<>();
            for(int n=r.nextInt(65);n>0;n--) {
                String k=types[r.nextInt(types.length)]+(n%2==0?"Aa":"BB")+(n/2);
                int level=-35-r.nextInt(48);
                if(r.nextInt(5)>0)a.put(k,level);
                if(r.nextInt(5)>0)b.put(k,level+r.nextInt(35)-17);
            }
            if(i%11==0)b=new TreeMap<>(a);
            assertEquals(reference(a,b,false),SceneFingerprint.similarity(a,b),0);
            assertEquals(reference(a,b,true),SceneFingerprint.radioSimilarity(a,b),0);
        }
    }
    @Test public void partialCellHistoryDistinguishesAbsentAndDisjointMeasurements() {
        Random random = new Random(145);
        for (int i=0;i<4000;i++) {
            Map<String,Integer> current = new HashMap<>(), row = new TreeMap<>();
            current.put("t:here", -62);
            row.put("w:other", -71);
            for (int j=0;j<i%18;j++) {
                String key="t:"+(j%2==0?"Aa":"BB")+(j/2);
                if(random.nextBoolean()) current.put(key,-60-random.nextInt(35));
                if(random.nextBoolean()) row.put(key,-60-random.nextInt(35));
                row.put("r:"+j,-1);
            }
            long wall=1730000000000L;
            var sample=EvidenceFixtures.sample("card",row,8,wall-1000);
            var engine=new SmartEngine();
            engine.samples.add(sample);
            var frame=new SmartEngine.Frame(current,Set.of(),1000,8);
            var card=new SmartEngine.Card("card","card",true,"");
            var evaluation=engine.evaluate(List.of(card,card,new SmartEngine.Card("disabled","other",false,"")),
                frame,"card","",0,Map.of(),wall,1000);
            assertEquals(Map.of("card",Set.of()),evaluation.radioCounterexamples());
            var features=evaluation.candidates().get(0).features();
            Map<String,Integer> previous = new HashMap<>(sample.signals());
            previous.keySet().removeIf(k -> !k.startsWith("t:"));
            double expected = previous.isEmpty() ? 0 : SmartEngine.similarity(new HashMap<>(frame.signals()),previous);
            assertEquals(!previous.isEmpty(),(features.knownMask() & 4)!=0);
            assertEquals(expected,features.values()[2],0);
        }
    }
}
