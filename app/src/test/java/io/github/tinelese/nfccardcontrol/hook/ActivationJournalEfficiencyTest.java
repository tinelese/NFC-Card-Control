package io.github.tinelese.nfccardcontrol.hook;

import android.content.SharedPreferences;
import android.os.*;
import io.github.tinelese.nfccardcontrol.core.ReloadGate;
import java.lang.reflect.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class ActivationJournalEfficiencyTest {
    private void failedClearKeepsJournal(boolean throwsAfterWrite) throws Exception {
        CountDownLatch done=new CountDownLatch(1);
        controller=new ActivationController(stored,new ReloadGate(),aid->session(),"generation",worker);
        controller.submit("journal_request","0102030405","automatic",()->true,b->done.countDown());
        assertTrue(done.await(5,TimeUnit.SECONDS)); worker.submit(()->{}).get(5,TimeUnit.SECONDS);
        String before=stored.getString("journal","");
        var fault=new io.github.tinelese.nfccardcontrol.EnvironmentProviderTest.CommitFault(stored,throwsAfterWrite);
        ActivationController clearing=new ActivationController(fault.preferences,new ReloadGate(),aid->{throw new AssertionError("No activation");},"new");
        try {
            assertEquals("SAVE_FAILED",clearing.clearDiagnosticHistory().getString("code"));
            assertEquals("Failed clear must restore the preference cache",before,stored.getString("journal",""));
            assertFalse(clearing.status("journal_request").getBoolean("diagnosticHidden"));
            stored.edit().putBoolean("unrelated",true).commit();
            ActivationController reloaded=new ActivationController(stored,new ReloadGate(),aid->{throw new AssertionError("No replay");},"reloaded");
            try { assertFalse(reloaded.status("journal_request").getBoolean("diagnosticHidden")); }
            finally { reloaded.close(); }
            assertEquals("OK",clearing.clearDiagnosticHistory().getString("code"));
            assertTrue(clearing.status("journal_request").getBoolean("diagnosticHidden"));
            assertTrue(stored.getBoolean("unrelated",false)); assertEquals(1,activations.get());
        } finally { clearing.close(); }
    }
    @Test public void falseClearRestoresJournalBeforeAnUnrelatedWrite() throws Exception { failedClearKeepsJournal(false); }
    @Test public void throwingClearRestoresJournalAndReportsFailure() throws Exception { failedClearKeepsJournal(true); }
    @Test public void failedFirstClearPreservesMissingJournal() {
        for(boolean throwing:new boolean[]{false,true}) {
            stored.edit().clear().commit();
            var fault=new io.github.tinelese.nfccardcontrol.EnvironmentProviderTest.CommitFault(stored,throwing);
            ActivationController clearing=new ActivationController(fault.preferences,new ReloadGate(),aid->{throw new AssertionError("No activation");},"new");
            try {
                assertEquals("SAVE_FAILED",clearing.clearDiagnosticHistory().getString("code"));
                assertFalse(stored.contains("journal"));
            } finally { clearing.close(); }
        }
    }
    private void ambiguousJournalIsRejected(boolean duplicate) throws Exception {
        CountDownLatch done=new CountDownLatch(1);
        controller=new ActivationController(stored,new ReloadGate(),aid->session(),"generation",worker);
        controller.submit("journal_request","0102030405","automatic",()->true,b->done.countDown());
        assertTrue(done.await(5,TimeUnit.SECONDS)); worker.submit(()->{}).get(5,TimeUnit.SECONDS);
        String valid=stored.getString("journal","");
        String bad=duplicate ? valid.replace("\"terminal\":true","\"terminal\":false,\"terminal\":true")
            : valid.substring(0,valid.length()-1)+",}";
        assertNotEquals(valid,bad); stored.edit().putString("journal",bad).commit();
        ActivationController restored=new ActivationController(stored,new ReloadGate(),aid->{throw new AssertionError("No replay");},"new");
        try {
            assertTrue(restored.snapshot().getParcelableArrayList("history").isEmpty());
            assertFalse(stored.contains("journal")); assertEquals(1,activations.get());
        } finally { restored.close(); }
    }
    @Test public void duplicateJournalStateCannotBeAcceptedAsACompletedRequest() throws Exception { ambiguousJournalIsRejected(true); }
    @Test public void nonJsonJournalCannotPassRecoveryAdmission() throws Exception { ambiguousJournalIsRejected(false); }
    private ActivationController controller;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final ExecutorService callbacks=Executors.newSingleThreadExecutor();
    private final CountDownLatch blocked=new CountDownLatch(1), release=new CountDownLatch(1);
    private final AtomicInteger writes=new AtomicInteger(), activations=new AtomicInteger();
    private SharedPreferences stored;
    @Before public void setup() {
        stored=RuntimeEnvironment.getApplication().getSharedPreferences("journal-efficiency",0);
        assertTrue(stored.edit().clear().commit());
    }
    @After public void cleanup() throws Exception {
        release.countDown();if(controller!=null)controller.close();worker.shutdown();callbacks.shutdown();
        assertTrue(worker.awaitTermination(5,TimeUnit.SECONDS));assertTrue(callbacks.awaitTermination(5,TimeUnit.SECONDS));
    }
    private Object invoke(Object target,Method method,Object[] args) throws Throwable {
        try{return method.invoke(target,args);}catch(InvocationTargetException e){throw e.getCause();}
    }
    private SharedPreferences preferences(boolean fail) {
        return preferences(2,fail,false);
    }
    private SharedPreferences preferences(int blockAt,boolean fail,boolean blockFailure) {
        return (SharedPreferences)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{SharedPreferences.class},(p,m,args)->{
            if(!m.getName().equals("edit"))return invoke(stored,m,args);
            SharedPreferences.Editor editor=stored.edit();
            return Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{SharedPreferences.Editor.class},(proxy,method,values)->{
                if(method.getName().equals("commit") && writes.incrementAndGet()==blockAt) {
                    if(fail && !blockFailure)return false;
                    blocked.countDown();if(!release.await(8,TimeUnit.SECONDS))throw new IllegalStateException("test release missing");
                    if(fail)return false;
                }
                Object result=invoke(editor,method,values);return result==editor?proxy:result;
            });
        });
    }
    private ActivationController.Session session() {
        return new ActivationController.Session() {
            public boolean activate(){activations.incrementAndGet();return true;}
            public Bundle verify(){throw new AssertionError("Automatic selection must not read the secure element");}
            public void close(){}
        };
    }
    @Test public void slowJournalCommitDoesNotBlockObservationsOrStatusAndQueuedWritesMerge() throws Exception {
        ReloadGate gate=new ReloadGate();CountDownLatch done=new CountDownLatch(1);
        controller=new ActivationController(preferences(false),gate,aid->session(),"generation",worker);
        controller.submit("journal_request","0102030405","automatic",()->true,b->done.countDown());
        try {
            assertTrue(blocked.await(5,TimeUnit.SECONDS));assertEquals(0,activations.get());
            Bundle visible=callbacks.submit(()->{
                long now=SystemClock.elapsedRealtime();
                controller.observe("0102030405","activation",now,0);
                controller.observe("0102030405","hci",now,-1);
                controller.observe("0102030405","deactivation",now,0);
                for(int i=0;i<20;i++)controller.observe("0102030405","hci",now,-1);
                return controller.status("journal_request");
            }).get(2,TimeUnit.SECONDS);
            assertEquals("EXECUTING",visible.getString("stage"));assertTrue(visible.containsKey("hciAt"));
            assertTrue(visible.containsKey("nativeActivationAt"));assertTrue(visible.containsKey("nativeDeactivationAt"));
            assertFalse(gate.retire());assertEquals(0,activations.get());
        } finally {release.countDown();}
        assertTrue(done.await(5,TimeUnit.SECONDS));worker.submit(()->{}).get(5,TimeUnit.SECONDS);
        assertEquals(1,activations.get());assertEquals(3,writes.get());assertTrue(gate.retire());
        JSONObject row=new JSONObject(stored.getString("journal","{}")).getJSONArray("requests").getJSONObject(0);
        assertEquals("SERVICE_ACCEPTED",row.getString("stage"));assertTrue(row.has("hciAt"));
        assertTrue(row.has("nativeActivationAt"));assertTrue(row.has("nativeDeactivationAt"));assertFalse(row.has("swipeSuccess"));
    }
    @Test public void journalKeepsLatestSuccessfulTransitionAcrossFailuresAndReplay() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        controller = new ActivationController(stored, new ReloadGate(), aid -> session(), "generation", worker);
        String id = "journal_request", aid = "0102030405";
        controller.submit(id, aid, "automatic", () -> true, b -> done.countDown());
        assertTrue(done.await(5, TimeUnit.SECONDS));
        long at = SystemClock.elapsedRealtime();
        controller.observe(aid, "activation", at, 2);
        controller.observe(aid, "activation", at + 1, 0);
        controller.observe(aid, "activation", at + 3, 0);
        controller.observe(aid, "deactivation", at + 2, 0);
        controller.observe(aid, "activation", at + 1, 0);
        controller.observe(aid, "activation", at + 4, 2);
        worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
        Bundle row = controller.status(id);
        assertEquals(at + 3, row.getLong("nativeActivationAt"));
        assertEquals(0L, row.getLong("nativeActivationResult"));
        assertEquals(at + 2, row.getLong("nativeDeactivationAt"));
        assertEquals(1, activations.get());
    }
    @Test public void failedPreActivationPersistenceDoesNotCallHardwareOrReplayRequest() throws Exception {
        CountDownLatch done=new CountDownLatch(1);
        controller=new ActivationController(preferences(true),new ReloadGate(),aid->session(),"generation",worker);
        controller.submit("journal_request","0102030405","automatic",()->true,b->done.countDown());
        assertTrue(done.await(5,TimeUnit.SECONDS));assertEquals(0,activations.get());
        assertEquals("ERROR",controller.status("journal_request").getString("stage"));
        ActivationController restored=new ActivationController(stored,new ReloadGate(),aid->{throw new AssertionError("No replay");},"new");
        try {assertEquals("ERROR",restored.submit("journal_request","0102030405","automatic",()->true,b->{}).getString("stage"));}
        finally{restored.close();}
    }
    @Test public void newerObservationDuringFailedDiagnosticCommitStillGetsWrittenWithoutReactivation() throws Exception {
        CountDownLatch done=new CountDownLatch(1);ReloadGate gate=new ReloadGate();
        controller=new ActivationController(preferences(4,true,true),gate,aid->session(),"generation",worker);
        controller.submit("journal_request","0102030405","automatic",()->true,b->done.countDown());
        assertTrue(done.await(5,TimeUnit.SECONDS));worker.submit(()->{}).get(5,TimeUnit.SECONDS);
        controller.observe("0102030405","activation",SystemClock.elapsedRealtime(),0);
        try {
            assertTrue(blocked.await(5,TimeUnit.SECONDS));
            callbacks.submit(()->controller.observe("0102030405","hci",SystemClock.elapsedRealtime(),-1)).get(2,TimeUnit.SECONDS);
        } finally {release.countDown();}
        worker.submit(()->{}).get(5,TimeUnit.SECONDS);
        JSONObject row=new JSONObject(stored.getString("journal","{}")).getJSONArray("requests").getJSONObject(0);
        assertTrue(row.has("hciAt"));assertTrue(row.has("nativeActivationAt"));
        assertEquals("SERVICE_ACCEPTED",row.getString("stage"));assertEquals(1,activations.get());
        assertEquals("One new revision gets one further attempt",5,writes.get());assertTrue(gate.retire());
    }
    @Test public void failedDiagnosticCommitWithoutNewDataStopsUntilAnotherRealObservation() throws Exception {
        CountDownLatch done=new CountDownLatch(1);
        controller=new ActivationController(preferences(4,true,true),new ReloadGate(),aid->session(),"generation",worker);
        controller.submit("journal_request","0102030405","automatic",()->true,b->done.countDown());
        assertTrue(done.await(5,TimeUnit.SECONDS));worker.submit(()->{}).get(5,TimeUnit.SECONDS);
        controller.observe("0102030405","activation",SystemClock.elapsedRealtime(),0);
        try {assertTrue(blocked.await(5,TimeUnit.SECONDS));}finally{release.countDown();}
        worker.submit(()->{}).get(5,TimeUnit.SECONDS);assertEquals(4,writes.get());
        assertFalse(new JSONObject(stored.getString("journal","{}")).getJSONArray("requests").getJSONObject(0).has("nativeActivationAt"));
        controller.observe("0102030405","hci",SystemClock.elapsedRealtime(),-1);
        worker.submit(()->{}).get(5,TimeUnit.SECONDS);assertEquals(5,writes.get());assertEquals(1,activations.get());
        JSONObject row=new JSONObject(stored.getString("journal","{}")).getJSONArray("requests").getJSONObject(0);
        assertTrue(row.has("nativeActivationAt"));assertTrue(row.has("hciAt"));
    }
}
