package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.*;
import java.util.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** Exercise persisted native history through the real loader; unrelated records must survive. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class ReaderHistoryRecoveryTest {
    private static final String A = "0102030405", B = "0102030406";
    private Context context;
    private ReaderRuntime reader;
    @Before public void setup() throws Exception {
        context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("nfc_probe_reader_v1",0).edit().clear()
            .putInt("schema",ReaderRuntime.MEMORY_SCHEMA).putInt("association_policy",1).commit();
        reader = new ReaderRuntime(getClass().getClassLoader());
        field("context").set(reader,context); field("accessAids").set(reader,Set.of(A,B));
    }
    @After public void close() { assertTrue(reader.retire()); }
    private Field field(String name) throws Exception {
        Field field = ReaderRuntime.class.getDeclaredField(name); field.setAccessible(true); return field;
    }
    private void load(String profiles, String observations) throws Exception {
        context.getSharedPreferences("nfc_probe_reader_v1",0).edit().putString("profiles",profiles)
            .putString("observedProfiles",observations).putString("scenes","[]").commit();
        Method load = ReaderRuntime.class.getDeclaredMethod("load"); load.setAccessible(true); load.invoke(reader);
    }
    @SuppressWarnings("unchecked") private List<ReaderProfileMatcher.Profile> live(String key) throws Exception {
        return (List<ReaderProfileMatcher.Profile>)field(key).get(reader);
    }
    private ReaderLearningHistory history() throws Exception { return (ReaderLearningHistory)field("learningHistory").get(reader); }
    private JSONObject row(String aid,String contact,String collection) throws Exception {
        boolean trial = collection.equals("observedProfiles");
        long wall = System.currentTimeMillis()-1000;
        var events=List.of(new ReaderProfileMatcher.Event(103,9,1000,0x52),new ReaderProfileMatcher.Event(103,9,21000,0x16027));
        var profile=new ReaderProfileMatcher.Profile(aid,events,!trial,wall,contact,EvidenceIdentity.Origin.MANUAL,trial,wall);
        return new JSONObject().put("aid",aid).put("contact",contact).put("wall",wall).put("seen",wall)
            .put("settled",!trial).put("trialEligible",trial).put("origin","MANUAL")
            .put("events",new JSONArray().put(new JSONArray().put(103).put(9).put(1000).put(0x52))
                .put(new JSONArray().put(103).put(9).put(21000).put(0x16027)))
            .put("id",ReaderLearningHistory.id(collection,profile)).put("status","active").put("reason","")
            .put("revision",1L).put("controlId","").put("outcome","");
    }
    private void duplicate(boolean activeFirst,String collection) throws Exception {
        JSONObject active=row(A,"ambiguous",collection), other=row(B,"unrelated",collection);
        JSONObject revoked=new JSONObject(active.toString()).put("status","withdrawn").put("revision",2L);
        String damaged=new JSONArray().put(activeFirst?active:revoked).put(other).put(activeFirst?revoked:active).toString();
        load(collection.equals("profiles")?damaged:"[]",collection.equals("observedProfiles")?damaged:"[]");
        assertEquals(List.of("unrelated"),live(collection).stream().map(ReaderProfileMatcher.Profile::contact).toList());
        assertEquals("Neither ambiguous state may win by array order",1,history().rows().size());
        assertEquals(2L,field("discardedProtocolRows").get(reader));
        assertEquals(1,new JSONArray(context.getSharedPreferences("nfc_probe_reader_v1",0).getString(collection,"")).length());
    }
    @Test public void activeBeforeWithdrawalCannotResurrectTeacher() throws Exception { duplicate(true,"profiles"); }
    @Test public void withdrawalBeforeActiveCannotSilentlyChooseAnotherState() throws Exception { duplicate(false,"profiles"); }
    @Test public void duplicateTrialIdentityIsNotRestoredEither() throws Exception { duplicate(true,"observedProfiles"); }
    @Test public void thirdDuplicateCannotReintroduceAnAmbiguousRecord() throws Exception {
        JSONObject active=row(A,"ambiguous","profiles");
        load(new JSONArray().put(active).put(new JSONObject(active.toString()).put("status","withdrawn"))
            .put(active).put(row(B,"unrelated","profiles")).toString(),"[]");
        assertEquals(List.of("unrelated"),live("profiles").stream().map(ReaderProfileMatcher.Profile::contact).toList());
        assertEquals(3L,field("discardedProtocolRows").get(reader));
    }
    @Test public void duplicateFieldsCannotOverwriteWithdrawalDuringJsonParsing() throws Exception {
        String good=row(A,"ambiguous","profiles").toString();
        String bad=good.replace("\"status\":\"active\"","\"status\":\"withdrawn\",\"status\":\"active\"");
        assertNotEquals(good,bad); load("["+bad+"]","[]");
        assertTrue(live("profiles").isEmpty()); assertTrue(history().rows().isEmpty());
    }
    @Test public void nonJsonTrailingCommaCannotBecomeExecutableHistory() throws Exception {
        String good=row(A,"ambiguous","profiles").toString();
        load("["+good.substring(0,good.length()-1)+",}]","[]");
        assertTrue(live("profiles").isEmpty());
    }
    @Test public void floatingLongOverflowCannotPoisonHistoryRevision() throws Exception {
        String bad=row(A,"overflow","profiles").toString().replace("\"revision\":1","\"revision\":9.223372036854776E18");
        load("["+bad+","+row(B,"unrelated","profiles")+"]","[]");
        assertEquals(List.of("unrelated"),live("profiles").stream().map(ReaderProfileMatcher.Profile::contact).toList());
        assertEquals(1,history().revision());
        assertTrue(history().retain("profiles",new ReaderProfileMatcher.Profile(A,List.of(),true,1000,"new",EvidenceIdentity.Origin.MANUAL)));
    }
    @Test public void validSameContactInSeparateCollectionsAndUnrelatedHistorySurvive() throws Exception {
        load(new JSONArray().put(row(A,"same","profiles")).put(row(B,"other","profiles")).toString(),
            new JSONArray().put(row(A,"same","observedProfiles")).toString());
        assertEquals(2,live("profiles").size()); assertEquals(1,live("observedProfiles").size());
        assertEquals(3,history().rows().size()); assertEquals(0L,field("discardedProtocolRows").get(reader));
    }
    @Test public void nonAsciiDigitsInUnicodeEscapeCannotRewriteAFieldName() throws Exception {
        String good=row(A,"ambiguous","profiles").toString();
        String bad=good.replace("\"status\"","\"\\u００７３tatus\"");
        assertNotEquals(good,bad); load("["+bad+"]","[]");
        assertTrue(live("profiles").isEmpty()); assertTrue(history().rows().isEmpty());
    }
    @Test public void duplicateBeforeCapacityCannotHideTheLastUnambiguousTeacher() throws Exception {
        JSONArray rows=new JSONArray(); JSONObject duplicate=row(A,"duplicate","profiles"); rows.put(duplicate);
        for(int n=0;n<120;n++) rows.put(row(B,"valid-"+n,"profiles"));
        rows.put(new JSONObject(duplicate.toString()).put("status","withdrawn"));
        load(rows.toString(),"[]");
        assertEquals(120,live("profiles").size());
        assertTrue(live("profiles").stream().anyMatch(p->p.contact().equals("valid-119")));
        assertFalse(live("profiles").stream().anyMatch(p->p.contact().equals("duplicate")));
        assertEquals(2L,field("discardedProtocolRows").get(reader));
    }
    @Test public void exhaustedStoredRevisionCannotDisableUnrelatedHistory() throws Exception {
        load(new JSONArray().put(row(A,"exhausted","profiles").put("revision",Long.MAX_VALUE))
            .put(row(B,"unrelated","profiles")).toString(),"[]");
        assertEquals(List.of("unrelated"),live("profiles").stream().map(ReaderProfileMatcher.Profile::contact).toList());
        assertEquals(1L,history().revision());
        assertEquals(1L,field("discardedProtocolRows").get(reader));
        assertTrue(history().retain("profiles",new ReaderProfileMatcher.Profile(A,List.of(),true,1000,"new",EvidenceIdentity.Origin.MANUAL)));
    }
    @Test public void malformedDuplicateCannotHideWithdrawalAmbiguity() throws Exception {
        JSONObject active=row(A,"ambiguous","profiles");
        JSONObject damaged=new JSONObject(active.toString()).put("status","withdrawn").put("revision","invalid");
        load(new JSONArray().put(active).put(damaged).put(row(B,"unrelated","profiles")).toString(),"[]");
        assertEquals(List.of("unrelated"),live("profiles").stream().map(ReaderProfileMatcher.Profile::contact).toList());
        assertEquals(2L,field("discardedProtocolRows").get(reader));
    }
    @Test public void malformedFirstDuplicateCannotBecomeALaterActiveRecord() throws Exception {
        JSONObject active=row(A,"ambiguous","profiles");
        JSONObject damaged=new JSONObject(active.toString()).put("reason",123);
        load(new JSONArray().put(damaged).put(active).put(row(B,"unrelated","profiles")).toString(),"[]");
        assertEquals(List.of("unrelated"),live("profiles").stream().map(ReaderProfileMatcher.Profile::contact).toList());
        assertEquals(2L,field("discardedProtocolRows").get(reader));
    }
}
