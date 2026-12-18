package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import static org.junit.Assert.*;

/** Keep exact double results, modality absence and hard-negative BLE vetoes. */
@RunWith(Parameterized.class)
public class SceneComparisonEquivalenceTest {
    @Parameterized.Parameters(name="signals={0}, map={1}") public static Collection<Object[]> cases() {
        List<Object[]> rows=new ArrayList<>();
        for(int size:new int[]{0,1,2,3,4,8,16,32,64,128})for(int mode=0;mode<5;mode++)rows.add(new Object[]{size,mode});
        return rows;
    }
    final int size,mode;
    public SceneComparisonEquivalenceTest(int size,int mode){this.size=size;this.mode=mode;}
    static Set<String> keys(Map<String,Integer> input,String prefix){
        Set<String> result=new HashSet<>();for(String key:input.keySet())if(key.startsWith(prefix))result.add(key);return result;
    }
    static double kernel(double delta,double sigma){return Math.exp(-delta*delta/(2*sigma*sigma));}
    static double originalRadio(Map<String,Integer>a,Map<String,Integer>b){
        double total=0;int modalities=0;
        for(String prefix:List.of("w:","b:")){
            Set<String>left=keys(a,prefix),right=keys(b,prefix);
            if(left.isEmpty()||right.isEmpty())continue;
            if(prefix.equals("b:")&&Collections.disjoint(left,right))continue;
            double matched=0;for(String key:left)if(b.containsKey(key))matched+=kernel(a.get(key)-b.get(key),10);
            total+=matched/Math.max(left.size(),right.size());modalities++;
        }
        return modalities==0?0:total/modalities;
    }
    static boolean originalContradiction(Map<String,Integer>current,SceneFingerprint.Prototype p,int support){
        for(String key:keys(p.signals(),"b:"))if(current.containsKey(key)&&p.featureMeasurements().getOrDefault(key,0)>=support
            &&Math.abs(current.get(key)-p.signals().get(key))>Math.max(15,3*p.deviation().getOrDefault(key,4d)))return true;
        return false;
    }
    static double originalMatch(Map<String,Integer> current,SceneFingerprint.Prototype p,Set<String>complete){
        double total=0;int modalities=0;
        for(String prefix:List.of("w:","b:")){
            Set<String>core=keys(p.signals(),prefix),observed=keys(current,prefix);
            if(core.isEmpty()||observed.isEmpty())continue;
            observed.retainAll(core);
            if(prefix.equals("b:")&&observed.size()<.7*core.size()&&!complete.contains(prefix))continue;
            double matched=0;for(String key:core)if(current.containsKey(key)){
                double sigma=Math.max(10,p.deviation().getOrDefault(key,4d));
                matched+=kernel(current.get(key)-p.signals().get(key),sigma);
            }
            total+=matched/core.size();modalities++;
        }
        double score=modalities==0?0:total/modalities;
        return originalContradiction(current,p,2)?Math.min(.59,score):score;
    }
    private Map<String,Integer> map(){return switch(mode){case 1->new LinkedHashMap<>();case 2->new TreeMap<>();default->new HashMap<>();};}
    @Test public void changingSignalsPreserveExactScoresAndVetoes(){
        Random random=new Random(77000L+size*31L+mode);
        for(int round=0;round<100;round++){
            Map<String,Integer>a=map(),b=map();Map<String,Double>noise=new HashMap<>();Map<String,Integer>support=new HashMap<>();
            for(int i=0;i<size;i++){
                String suffix=mode==4?Integer.toBinaryString(i).replace("0","Aa").replace("1","BB"):"signal"+i;
                String key=new String[]{"w:","b:","t:","r:"}[(i+round)%4]+suffix;
                a.put(key,-30-random.nextInt(90));
                if(round%7!=0&&random.nextInt(10)>=round%4)b.put(key,a.get(key)+random.nextInt(33)-16);
                if(round%9==0)b.put("b:rival"+i,-48);
                noise.put(key,new double[]{4,5,8,10,16}[i%5]);support.put(key,i%4);
            }
            if(mode==3){a=Map.copyOf(a);b=Map.copyOf(b);}
            var aBefore=new HashMap<>(a);var bBefore=new HashMap<>(b);
            var p=new SceneFingerprint.Prototype(a,2,noise,0,2,support);
            assertEquals(Double.doubleToLongBits(originalRadio(a,b)),Double.doubleToLongBits(SceneFingerprint.radioSimilarity(a,b)));
            assertEquals(Double.doubleToLongBits(originalRadio(b,a)),Double.doubleToLongBits(SceneFingerprint.radioSimilarity(b,a)));
            for(Set<String>complete:List.of(Set.<String>of(),Set.of("w:"),Set.of("b:"),Set.of("w:","b:"))){
                double old=originalMatch(b,p,complete);
                assertEquals(Double.doubleToLongBits(old),Double.doubleToLongBits(SceneFingerprint.matchCovered(b,p,complete)));
                assertEquals(Double.doubleToLongBits(SceneFingerprint.coverage(b,p,complete)?old:0),Double.doubleToLongBits(SceneFingerprint.match(b,p,complete)));
            }
            for(int count=1;count<=3;count++)assertEquals(originalContradiction(b,p,count),SceneFingerprint.contradicted(b,p,count));
            assertEquals(aBefore,a);assertEquals(bBefore,b);
        }
    }
}
