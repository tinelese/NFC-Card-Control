package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.os.Bundle;
import io.github.tinelese.nfccardcontrol.core.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
public class ActivationControllerTest {
    private ActivationController controller;
    private SharedPreferences prefs;
    private final ReloadGate gate = new ReloadGate();
    @Before public void setup() { prefs = RuntimeEnvironment.getApplication().getSharedPreferences("controller_test", 0); prefs.edit().clear().commit(); }
    @After public void cleanup() { if (controller != null) controller.close(); }
    private ActivationController.Session session(boolean accepted, String chip, AtomicInteger calls, AtomicBoolean closed) {
        return new ActivationController.Session() {
            public boolean activate() { calls.incrementAndGet(); return accepted; }
            public Bundle verify() { Bundle b = new Bundle(); b.putString("chipState", chip); return b; }
            public void close() { closed.set(true); }
        };
    }
    @Test public void oneSlotIdempotencyAndReloadLeaseCoverEntireBinderCall() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1), done = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger(); AtomicBoolean closed = new AtomicBoolean();
        controller = new ActivationController(prefs, gate, aid -> new ActivationController.Session() {
            public boolean activate() throws Exception { calls.incrementAndGet(); entered.countDown(); assertTrue(release.await(10, TimeUnit.SECONDS)); return true; }
            public Bundle verify() { Bundle b = new Bundle(); b.putString("chipState", "ACTIVATED"); return b; }
            public void close() { closed.set(true); }
        }, "g1");
        assertEquals("REQUESTED", controller.submit("request_1", "A00001", "manual", () -> true, b -> done.countDown()).getString("code"));
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertFalse(gate.retire());
            assertEquals("BUSY", controller.submit("request_2", "A00002", "manual", () -> true, b -> {}).getString("code"));
            assertEquals("REQUESTED", controller.submit("request_1", "A00001", "manual", () -> true, b -> {}).getString("code"));
            assertEquals("ID_CONFLICT", controller.submit("request_1", "A00002", "manual", () -> true, b -> {}).getString("code"));
        } finally { release.countDown(); }
        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertEquals(1, calls.get()); assertTrue(closed.get());
        assertEquals("VERIFIED", controller.status("request_1").getString("stage"));
        assertEquals(Contract.PROTOCOL, controller.status("request_1").getInt("protocol"));
        assertEquals("A00001", controller.snapshot().getString("confirmedAid"));
        controller.close();
        ActivationController restored = new ActivationController(prefs, new ReloadGate(), a -> { throw new AssertionError("must not replay"); }, "g2");
        try {
            assertEquals("VERIFIED", restored.submit("request_1", "A00001", "manual", () -> true, b -> {}).getString("stage"));
            assertEquals("", restored.snapshot().getString("confirmedAid"));
        } finally { restored.close(); }
    }
    @Test public void cancelledDuringConnectionNeverActivatesAndUnbinds() throws Exception {
        AtomicBoolean allowed = new AtomicBoolean(true), closed = new AtomicBoolean(); AtomicInteger calls = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(1);
        controller = new ActivationController(prefs, gate, a -> { allowed.set(false); return session(true, "ACTIVATED", calls, closed); }, "g");
        controller.submit("request_1", "A00001", "automatic", allowed::get, b -> done.countDown());
        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertEquals(0, calls.get()); assertTrue(closed.get()); assertEquals("CANCELLED", controller.status("request_1").getString("stage"));
        assertFalse(controller.status("request_1").getBoolean("activationStarted"));
        assertEquals("连接后", controller.status("request_1").getString("cancelPhase"));
    }
    @Test public void nativeReturnTrueWithoutChipIsNotVerifiedOrPhysicalSuccess() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        controller = new ActivationController(prefs, gate, a -> session(true, "DEACTIVATED", new AtomicInteger(), new AtomicBoolean()), "g");
        controller.submit("request_1", "A00001", "manual", () -> true, b -> done.countDown());
        assertTrue(done.await(5, TimeUnit.SECONDS));
        Bundle result = controller.status("request_1");
        assertEquals("UNVERIFIED", result.getString("stage")); assertTrue(result.getBoolean("backendOk"));
        assertTrue(result.getBoolean("activationStarted"));
        assertFalse(result.containsKey("swipeSuccess")); assertEquals("", controller.snapshot().getString("confirmedAid"));
    }
    @Test public void connectionFailureIsRecordedAndNextRequestCanProceed() throws Exception {
        CountDownLatch first = new CountDownLatch(1), second = new CountDownLatch(1); AtomicInteger connects = new AtomicInteger();
        controller = new ActivationController(prefs, gate, a -> {
            if (connects.incrementAndGet() == 1) throw new TimeoutException("bind timeout");
            return session(false, "ACTIVATED", new AtomicInteger(), new AtomicBoolean());
        }, "g");
        controller.submit("request_1", "A00001", "manual", () -> true, b -> first.countDown()); assertTrue(first.await(5, TimeUnit.SECONDS));
        assertEquals("ERROR", controller.status("request_1").getString("stage"));
        assertTrue(controller.status("request_1").getString("message").contains("TimeoutException"));
        controller.submit("request_2", "A00002", "manual", () -> true, b -> second.countDown()); assertTrue(second.await(5, TimeUnit.SECONDS));
        assertEquals("REJECTED", controller.status("request_2").getString("stage"));
    }

    @Test public void cyclicConnectionFailureReleasesSlotAndAllowsNextRequest() throws Exception {
        Exception firstCause = new Exception("first"), secondCause = new Exception("second");
        firstCause.initCause(secondCause); secondCause.initCause(firstCause);
        CountDownLatch failed = new CountDownLatch(1), done = new CountDownLatch(1);
        AtomicInteger connects = new AtomicInteger(), activations = new AtomicInteger();
        controller = new ActivationController(prefs, gate, a -> {
            if (connects.incrementAndGet() == 1) throw firstCause;
            return session(true, "ACTIVATED", activations, new AtomicBoolean());
        }, "cycle");
        controller.submit("request_cycle", "A00001", "manual", () -> true, b -> failed.countDown());
        assertTrue(failed.await(5, TimeUnit.SECONDS));
        Bundle error = controller.status("request_cycle");
        assertEquals("ERROR", error.getString("stage")); assertTrue(error.getBoolean("terminal"));
        assertTrue(error.getString("message").length() <= 240); assertEquals(0, activations.get());
        controller.submit("request_after", "A00002", "manual", () -> true, b -> done.countDown());
        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertEquals("VERIFIED", controller.status("request_after").getString("stage"));
        assertEquals(1, activations.get());
    }
    @Test public void crashedPendingRequestIsUnknownAndNeverReplayed() {
        try {
            org.json.JSONObject row = new org.json.JSONObject().put("id", "request_1").put("aid", "A00001")
                .put("stage", "EXECUTING").put("terminal", false).put("activationStarted", true)
                .put("source", "manual").put("generation", "g1").put("version", io.github.tinelese.nfccardcontrol.BuildConfig.VERSION_NAME)
                .put("decisionSource", "手动选择").put("contact", -1).put("message", "执行中")
                .put("startedElapsed", 1000).put("startedWall", System.currentTimeMillis()).put("pid", 123);
            prefs.edit().putString("journal", new org.json.JSONObject().put("schema", ActivationController.JOURNAL_SCHEMA)
                .put("requests", new org.json.JSONArray().put(row)).toString()).commit();
        } catch (org.json.JSONException e) { throw new AssertionError(e); }
        controller = new ActivationController(prefs, gate, a -> { throw new AssertionError("replay"); }, "g2");
        assertEquals("INTERRUPTED_UNKNOWN", controller.status("request_1").getString("stage"));
        assertEquals("INTERRUPTED_UNKNOWN", controller.submit("request_1", "A00001", "manual", () -> true, b -> {}).getString("stage"));
    }
    @Test public void timelineCorrelatesActivationAndExchangeWithoutRewritingUnverifiedResult() throws Exception {
        CountDownLatch done=new CountDownLatch(1);
        controller=new ActivationController(prefs,gate,aid->new ActivationController.Session() {
            public boolean activate(){controller.observe(aid,"activation",android.os.SystemClock.elapsedRealtime(),0);return true;}
            public Bundle verify(){controller.observe(aid,"hci",android.os.SystemClock.elapsedRealtime(),-1);Bundle b=new Bundle();b.putString("chipState","DEACTIVATED");return b;}
            public void close(){}
        },"timeline");
        controller.submit("request_timeline","A00001","manual",()->true,b->done.countDown());assertTrue(done.await(5,TimeUnit.SECONDS));
        Bundle result=controller.status("request_timeline");
        assertEquals("UNVERIFIED",result.getString("stage"));assertTrue(result.containsKey("hciAt"));assertTrue(result.containsKey("nativeActivationAt"));
        assertTrue(result.getLong("executeAt")<=result.getLong("serviceReturnedAt"));assertTrue(result.getLong("chipReadStartedAt")<=result.getLong("chipReadAt"));
        assertFalse(result.containsKey("swipeSuccess"));
    }
    @Test public void anotherCardAndRestoredProcessCannotAttachEvidenceToOldRequest() throws Exception {
        CountDownLatch done=new CountDownLatch(1);
        controller=new ActivationController(prefs,gate,aid->session(true,"ACTIVATED",new AtomicInteger(),new AtomicBoolean()),"original");
        controller.submit("request_timeline","A00001","manual",()->true,b->done.countDown());assertTrue(done.await(5,TimeUnit.SECONDS));
        controller.observe("A00002","hci",android.os.SystemClock.elapsedRealtime(),-1);
        assertFalse(controller.status("request_timeline").containsKey("hciAt"));controller.close();
        controller=new ActivationController(prefs,new ReloadGate(),aid->{throw new AssertionError();},"restored");
        controller.observe("A00001","hci",android.os.SystemClock.elapsedRealtime(),-1);
        assertFalse(controller.status("request_timeline").containsKey("hciAt"));
    }
    @Test public void evidencePersistenceKeepsReloadLeaseUntilQueuedWriteDrains() throws Exception {
        CountDownLatch done=new CountDownLatch(1),blocked=new CountDownLatch(1),release=new CountDownLatch(1);
        ExecutorService worker=Executors.newSingleThreadExecutor();
        controller=new ActivationController(prefs,gate,aid->session(true,"ACTIVATED",new AtomicInteger(),new AtomicBoolean()),"persist",worker);
        controller.submit("request_persist","A00001","manual",()->true,b->done.countDown());assertTrue(done.await(5,TimeUnit.SECONDS));
        worker.submit(()->{blocked.countDown();try{release.await(5,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}});
        assertTrue(blocked.await(5,TimeUnit.SECONDS));
        try { controller.observe("A00001","hci",android.os.SystemClock.elapsedRealtime(),-1);assertFalse(gate.retire()); }
        finally { release.countDown(); }
        worker.submit(()->{}).get(5,TimeUnit.SECONDS);assertTrue(gate.retire());
        assertTrue(prefs.getString("journal","").contains("hciAt"));
    }
    @Test public void automaticAndPrepareDoNotReopenSecureElementForVerification() throws Exception {
        AtomicInteger reads=new AtomicInteger(),observations=new AtomicInteger();
        controller=new ActivationController(prefs,gate,aid->new ActivationController.Session(){
            public boolean activate(){return true;}
            public Bundle verify(){reads.incrementAndGet();return new Bundle();}
            public Bundle observe(){observations.incrementAndGet();return new Bundle();}
            public void close(){}
        },"passive");
        for(String source:new String[]{"automatic","prepare"}) {
            CountDownLatch done=new CountDownLatch(1);String id="request_"+source;
            controller.submit(id,"A00001",source,()->true,b->done.countDown());assertTrue(done.await(5,TimeUnit.SECONDS));
            Bundle result=controller.status(id);assertEquals("SERVICE_ACCEPTED",result.getString("stage"));
            assertTrue(result.getBoolean("chipReadSkipped"));assertFalse(result.containsKey("chipReadStartedAt"));assertFalse(result.containsKey("swipeSuccess"));
        }
        assertEquals(0,reads.get());assertEquals(2,observations.get());
    }
    @Test public void manualRequestDuringFieldAlsoAvoidsIntrusiveReadback() throws Exception {
        AtomicInteger reads=new AtomicInteger();CountDownLatch done=new CountDownLatch(1);
        controller=new ActivationController(prefs,gate,aid->new ActivationController.Session(){
            public boolean activate(){return true;}
            public boolean avoidChipRead(){return true;}
            public Bundle verify(){reads.incrementAndGet();return new Bundle();}
            public void close(){}
        },"manual-field");
        controller.submit("manual_field","A00001","manual",()->true,b->done.countDown());assertTrue(done.await(5,TimeUnit.SECONDS));
        assertEquals(0,reads.get());assertEquals("SERVICE_ACCEPTED",controller.status("manual_field").getString("stage"));
    }
    @Test public void everyCurrentExecutionSourceSurvivesJournalRecreationWithoutReplay() throws Exception {
        controller=new ActivationController(prefs,gate,aid->session(true,"ACTIVATED",new AtomicInteger(),new AtomicBoolean()),"source-g1");
        for(String source:java.util.List.of("manual","automatic","prepare")) {
            CountDownLatch done=new CountDownLatch(1);
            controller.submit("source_"+source,"A00001",source,()->true,b->done.countDown());assertTrue(done.await(5,TimeUnit.SECONDS));
        }
        controller.close();
        ActivationController restored=new ActivationController(prefs,new ReloadGate(),aid->{throw new AssertionError("must not replay");},"source-g2");
        try {
            assertEquals(3,restored.snapshot().getParcelableArrayList("history").size());
            for(String source:java.util.List.of("manual","automatic","prepare")) {
                Bundle existing=restored.submit("source_"+source,"A00001",source,()->true,b->{});
                assertTrue(existing.getBoolean("terminal"));assertEquals(source,existing.getString("source"));
            }
        } finally {restored.close();}
    }
    @Test public void onlyCurrentSuccessfulDeactivationClearsVerifiedCard() throws Exception {
        String aid = "A00001";
        CountDownLatch done = new CountDownLatch(1);
        controller = new ActivationController(prefs, gate,
            a -> session(true, "ACTIVATED", new AtomicInteger(), new AtomicBoolean()), "deactivation");
        controller.submit("verify_card", aid, "manual", () -> true, b -> done.countDown());
        assertTrue(done.await(5, TimeUnit.SECONDS));
        long started = controller.status("verify_card").getLong("chipReadStartedAt");
        controller.observe(aid, "deactivation", started - 1, 0);
        controller.observe(aid, "deactivation", started, 1);
        controller.observe("A00002", "deactivation", started, 0);
        assertEquals(aid, controller.snapshot().getString("confirmedAid"));
        controller.observe(aid, "deactivation", started, 0);
        assertEquals("", controller.snapshot().getString("confirmedAid"));
    }
    @Test public void nativeChangeDuringChipReadSupersedesItsResult() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        controller = new ActivationController(prefs, gate, aid -> new ActivationController.Session() {
            public boolean activate() { return true; }
            public Bundle verify() {
                controller.observe(aid, "deactivation", android.os.SystemClock.elapsedRealtime(), 0);
                Bundle b = new Bundle(); b.putString("chipState", "ACTIVATED"); return b;
            }
            public void close() {}
        }, "during-read");
        controller.submit("verify_race", "A00001", "manual", () -> true, b -> done.countDown());
        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertEquals("SUPERSEDED", controller.status("verify_race").getString("stage"));
        assertEquals("", controller.snapshot().getString("confirmedAid"));
    }
}
