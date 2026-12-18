package io.github.tinelese.nfccardcontrol.hook;
import io.github.tinelese.nfccardcontrol.core.*;
import java.util.*;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class SceneStorageRecoveryTest {
    private static SmartEngine.Sample sample(String aid,int n,Map<String,Integer> signals) {
        return new SmartEngine.Sample(aid,signals,9,2000000000000L+n,false,true,true,
            EvidenceFixtures.source(aid+"-"+n,signals,EvidenceIdentity.Origin.MANUAL));
    }
    private static JSONObject root() throws Exception {
        return new JSONObject(LearningPersistence.write(new LearningPersistence.Data(List.of(),List.of(),List.of(),List.of(),0,0)));
    }
    private static JSONObject scene(String id,String aid) throws Exception {
        var signals=Map.of("w:site",-50);
        var memory=new SceneMemory.Snapshot(1,List.of(new SceneMemory.Entry(id,aid,List.of(sample(aid,0,signals),sample(aid,1,signals)))),0);
        var data=new LearningPersistence.Data(List.of(),List.of(),List.of(),List.of(),0,0,null,memory);
        return new JSONObject(LearningPersistence.write(data)).getJSONObject("scenes").getJSONArray("entries").getJSONObject(0);
    }
    private static LearningPersistence.ReadResult read(JSONArray scenes)throws Exception{
        JSONObject root=root();root.getJSONObject("scenes").put("entries",scenes);
        return LearningPersistence.readDetailed(root.toString());
    }
    private static void duplicate(boolean reverse,boolean third)throws Exception{
        var first=scene("same-calibration-id","A");var second=scene("same-calibration-id","B");
        var rows=new JSONArray().put(reverse?second:first).put(scene("unrelated","C")).put(reverse?first:second);
        if(third)rows.put(first);
        var recovered=read(rows);
        assertEquals(List.of("unrelated"),recovered.data().scenes().entries().stream().map(SceneMemory.Entry::id).toList());
        assertEquals(third?3:2,recovered.rejectedRows());assertEquals(0,recovered.overflowRows());
        assertEquals(recovered.data(),LearningPersistence.read(LearningPersistence.write(recovered.data())));
    }
    @Test public void firstDuplicateSceneCannotChooseItsCardByStorageOrder()throws Exception{duplicate(false,false);}
    @Test public void reverseDuplicateSceneCannotChooseItsCardEither()throws Exception{duplicate(true,false);}
    @Test public void thirdDuplicateCannotReintroduceAmbiguousScene()throws Exception{duplicate(false,true);}
    @Test public void duplicateAtCapacityDoesNotDisplaceUnrelatedFinalScene()throws Exception{
        var rows=new JSONArray().put(scene("duplicate","A"));
        for(int i=0;i<96;i++)rows.put(scene("valid"+i,"C"+(i/16)));
        rows.put(scene("duplicate","B"));
        var recovered=read(rows);
        assertEquals(96,recovered.data().scenes().entries().size());
        assertTrue(recovered.data().scenes().entries().stream().anyMatch(e->e.id().equals("valid95")));
        assertFalse(recovered.data().scenes().entries().stream().anyMatch(e->e.id().equals("duplicate")));
        assertEquals(2,recovered.rejectedRows());assertEquals(0,recovered.overflowRows());
    }
    @Test public void remappedWitnessesRemainPersistableAcrossRestart()throws Exception{
        var a=sample("A",0,Map.of("w:site",-50,"b:old",-40,"b:stable",-100));
        var b=sample("A",1,Map.of("w:site",-50,"b:old",-40));
        var engine=new SmartEngine();
        assertTrue(engine.sceneMemory.restore(new SceneMemory.Snapshot(1,List.of(new SceneMemory.Entry("scene","A",List.of(a,b))),0)));
        engine.remapSignals(Map.of("b:old","b:stable"));
        var data=new LearningPersistence.Data(engine.samples,List.of(),List.of(),List.of(),0,0,null,engine.sceneMemory.snapshot());
        var recovered=LearningPersistence.readDetailed(LearningPersistence.write(data));
        assertEquals(data,recovered.data());assertEquals(0,recovered.rejectedRows());assertEquals(2,recovered.data().samples().size());
    }
    @Test public void malformedDuplicateCannotLendItsIdentityToAValidScene()throws Exception{
        var damaged=scene("duplicate","B");damaged.remove("witnesses");
        var recovered=read(new JSONArray().put(scene("duplicate","A")).put(damaged).put(scene("valid","C")));
        assertEquals(List.of("valid"),recovered.data().scenes().entries().stream().map(SceneMemory.Entry::id).toList());
        assertEquals(2,recovered.rejectedRows());
    }
    @Test public void perCardCapacityIsAppliedAfterDuplicateRemoval()throws Exception{
        var rows=new JSONArray().put(scene("duplicate","A"));
        for(int i=0;i<16;i++)rows.put(scene("valid"+i,"A"));
        rows.put(scene("duplicate","A"));
        var recovered=read(rows);
        assertEquals(16,recovered.data().scenes().entries().size());
        assertEquals("valid15",recovered.data().scenes().entries().get(15).id());
        assertEquals(2,recovered.rejectedRows());assertEquals(0,recovered.overflowRows());
    }
    @Test public void unambiguousCapacityOverflowStillHasHonestAccounting()throws Exception{
        var rows=new JSONArray();for(int i=0;i<97;i++)rows.put(scene("scene"+i,"A"+(i/16)));
        var recovered=read(rows);assertEquals(96,recovered.data().scenes().entries().size());
        assertEquals(0,recovered.rejectedRows());assertEquals(1,recovered.overflowRows());
    }
}
