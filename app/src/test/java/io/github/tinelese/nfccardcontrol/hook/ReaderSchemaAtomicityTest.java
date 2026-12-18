package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProviderTest;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class ReaderSchemaAtomicityTest {
    private Context context; private ReaderRuntime reader;
    @Before public void setup() throws Exception {
        context=RuntimeEnvironment.getApplication();
        context.getSharedPreferences("nfc_probe_reader_v1",0).edit().clear().putInt("schema",ReaderRuntime.MEMORY_SCHEMA)
            .putInt("association_policy",1).commit();
        reader=new ReaderRuntime(getClass().getClassLoader());field("context").set(reader,context);
    }
    @After public void cleanup(){assertTrue(reader.retire());}
    private Field field(String key) throws Exception {var f=ReaderRuntime.class.getDeclaredField(key);f.setAccessible(true);return f;}
    private Object call(String name,Class<?>[] types,Object... args) throws Exception {
        var m=ReaderRuntime.class.getDeclaredMethod(name,types);m.setAccessible(true);
        try{return m.invoke(reader,args);}catch(InvocationTargetException e){if(e.getCause() instanceof Exception x)throw x;throw e;}
    }
    @SuppressWarnings("unchecked") private List<ReaderProfileMatcher.Profile> live()throws Exception{return (List<ReaderProfileMatcher.Profile>)field("profiles").get(reader);}
    private void failedReset(boolean exceptional,boolean absent) throws Exception {
        var p=new ReaderProfileMatcher.Profile("0102030405",ReaderLearningHistoryTest.phase(),true,1000,"current",EvidenceIdentity.Origin.MANUAL);
        live().add(p);call("save",new Class<?>[]{boolean.class},true);
        SharedPreferences prefs=context.getSharedPreferences("nfc_probe_reader_v1",0);
        var editor=prefs.edit();if(absent)editor.remove("schema");else editor.putInt("schema",5);
        editor.putString("unrelated","preserve").commit();
        Map<String,?> before=new HashMap<>(prefs.getAll());
        var history=(ReaderLearningHistory)field("learningHistory").get(reader);var rows=history.rows();long revision=history.revision();
        var fault=new EnvironmentProviderTest.CommitFault(prefs,exceptional);
        field("context").set(reader,new ContextWrapper(context){
            @Override public SharedPreferences getSharedPreferences(String key,int mode){return key.equals("nfc_probe_reader_v1")?fault.preferences:super.getSharedPreferences(key,mode);}
        });
        assertThrows(Exception.class,()->call("prepareStorage",new Class<?>[0]));
        assertEquals("Failed reset must not publish current schema in Android cache",before,prefs.getAll());
        assertEquals(rows,history.rows());assertEquals(revision,history.revision());
        assertEquals(false,call("prepareStorage",new Class<?>[0]));
        assertTrue(history.rows().isEmpty());assertEquals(ReaderRuntime.MEMORY_SCHEMA,prefs.getInt("schema",-1));
        assertEquals("preserve",prefs.getString("unrelated",""));
    }
    @Test public void falseSchemaResetRestoresCacheAndCanRetry()throws Exception{failedReset(false,false);}
    @Test public void throwingSchemaResetRestoresCacheAndCanRetry()throws Exception{failedReset(true,false);}
    @Test public void failedFirstSchemaResetRestoresAbsentKey()throws Exception{failedReset(false,true);}
    @Test public void durableGenerationClearRecoversExhaustedInMemoryRevision() throws Exception {
        var p=new ReaderProfileMatcher.Profile("0102030405",ReaderLearningHistoryTest.phase(),true,1000,"old",EvidenceIdentity.Origin.MANUAL);
        var history=(ReaderLearningHistory)field("learningHistory").get(reader);
        history.restoreStored(new ReaderLearningHistory.Row(ReaderLearningHistory.id("profiles",p),"profiles",p,"active","",Long.MAX_VALUE,"",""));
        android.os.Bundle config=new android.os.Bundle();config.putLong("generation",1);
        assertEquals(true,call("reconcileReaderGeneration",new Class<?>[]{android.os.Bundle.class,long.class},config,1000L));
        assertEquals(0,history.revision());assertTrue(history.rows().isEmpty());
        assertTrue(history.retain("profiles",p));assertEquals(1,history.revision());
        assertEquals(1,context.getSharedPreferences("nfc_probe_reader_v1",0).getLong("generation",-1));
    }
}
