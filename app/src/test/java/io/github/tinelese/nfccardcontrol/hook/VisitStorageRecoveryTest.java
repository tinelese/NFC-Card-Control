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
public class VisitStorageRecoveryTest {
    private static final long WALL=2_000_000_000_000L;
    private static LearningPersistence.Data data(List<ObservationLedger.Visit> visits) {
        return new LearningPersistence.Data(List.of(),List.of(),List.of(),visits,0,0);
    }
    private static JSONObject visit(String record,String aid)throws Exception{
        Map<String,Integer> signals=Map.of("w:site",-50);
        var frame=new SmartEngine.Frame(signals,Set.of(),1000,9,Map.of("w:site",1000L));
        var source=EvidenceFixtures.source(record,signals,EvidenceIdentity.Origin.MANUAL);
        var row=new ObservationLedger.Visit("event:"+record,aid,frame,WALL,false,false,source,record,
            ObservationLedger.State.ACTIVE,"recorded",WALL,0,source,List.of(),false,Map.of());
        return new JSONObject(LearningPersistence.write(data(List.of(row)))).getJSONArray("visits").getJSONObject(0);
    }
    private static LearningPersistence.ReadResult read(JSONArray visits)throws Exception{
        JSONObject root=new JSONObject(LearningPersistence.write(data(List.of())));root.put("visits",visits);
        return LearningPersistence.readDetailed(root.toString());
    }
    private static void onlyValid(LearningPersistence.ReadResult result,int rejected)throws Exception{
        assertEquals(List.of("valid"),result.data().visits().stream().map(ObservationLedger.Visit::recordId).toList());
        assertEquals(rejected,result.rejectedRows());assertEquals(0,result.overflowRows());
        assertEquals(result.data(),LearningPersistence.read(LearningPersistence.write(result.data())));
    }
    @Test public void malformedLaterDuplicateInvalidatesBothIdentities()throws Exception{
        JSONObject damaged=visit("duplicate","B");damaged.remove("r");
        onlyValid(read(new JSONArray().put(visit("duplicate","A")).put(damaged).put(visit("valid","C"))),2);
    }
    @Test public void malformedEarlierDuplicateCannotLeaveLaterActiveRecord()throws Exception{
        JSONObject damaged=visit("duplicate","B");damaged.put("revision","invalid");
        onlyValid(read(new JSONArray().put(damaged).put(visit("valid","C")).put(visit("duplicate","A"))),2);
    }
    @Test public void thirdOccurrenceCannotReviveInvalidIdentity()throws Exception{
        JSONObject damaged=visit("duplicate","B");damaged.remove("identity");
        onlyValid(read(new JSONArray().put(damaged).put(visit("duplicate","A")).put(visit("valid","C"))
            .put(visit("duplicate","A"))),3);
    }
    @Test public void semanticallyInvalidReferenceDuplicateCannotChooseItsControlTarget()throws Exception{
        JSONObject damaged=visit("duplicate","B");
        for(String field:List.of("identity","evidenceIdentity"))damaged.getJSONObject(field)
            .put("origin","READER_REFERENCE").put("referenceId","parent");
        damaged.put("trusted",true);
        onlyValid(read(new JSONArray().put(visit("duplicate","A")).put(damaged).put(visit("valid","C"))),2);
    }
    @Test public void duplicateAfterCapacityCannotSurviveOrDisplaceUnrelatedHistory()throws Exception{
        JSONArray rows=new JSONArray().put(visit("duplicate","A"));
        for(int i=0;i<ObservationLedger.MAX_VISITS;i++)rows.put(visit("valid"+i,"C"));
        rows.put(visit("duplicate","B"));
        var result=read(rows);
        assertEquals(120,result.data().visits().size());
        assertEquals("valid119",result.data().visits().get(119).recordId());
        assertTrue(result.data().visits().stream().noneMatch(v->v.recordId().equals("duplicate")));
        assertEquals(2,result.rejectedRows());assertEquals(0,result.overflowRows());
    }
    @Test public void ordinaryDuplicateBeforeCapacityCannotConsumeValidSlot()throws Exception{
        JSONArray rows=new JSONArray().put(visit("duplicate","A")).put(visit("duplicate","B"));
        for(int i=0;i<ObservationLedger.MAX_VISITS;i++)rows.put(visit("valid"+i,"C"));
        var result=read(rows);assertEquals(120,result.data().visits().size());
        assertEquals(2,result.rejectedRows());assertEquals(0,result.overflowRows());
    }
    @Test public void exhaustedRevisionDoesNotPoisonLaterHistoryOperations()throws Exception{
        JSONObject exhausted=visit("exhausted","A");exhausted.put("revision",Long.MAX_VALUE);
        var result=read(new JSONArray().put(exhausted).put(visit("valid","C")));onlyValid(result,1);
        var ledger=new ObservationLedger();ledger.visits.addAll(result.data().visits());
        var row=ledger.find("valid");assertNotNull(ledger.revoke(row.recordId(),row.revision(),"withdrawn",WALL+1));
    }
    @Test public void largestUsableRevisionKeepsOriginalFacts()throws Exception{
        JSONObject row=visit("valid","C");row.put("revision",Long.MAX_VALUE-1);
        var result=read(new JSONArray().put(row));onlyValid(result,0);
        assertEquals(Long.MAX_VALUE-1,result.data().visits().get(0).revision());
    }
    @Test public void invalidIdentityDoesNotSuppressUnrelatedValidRecord()throws Exception{
        JSONObject damaged=visit("damaged","B");damaged.put("recordId",JSONObject.NULL);
        onlyValid(read(new JSONArray().put(damaged).put(visit("valid","C"))),1);
    }
    @Test public void uniqueHistoryOverflowKeepsHonestAccounting()throws Exception{
        JSONArray rows=new JSONArray();for(int i=0;i<=ObservationLedger.MAX_VISITS;i++)rows.put(visit("valid"+i,"C"));
        var result=read(rows);assertEquals(120,result.data().visits().size());assertEquals(0,result.rejectedRows());assertEquals(1,result.overflowRows());
    }
}
