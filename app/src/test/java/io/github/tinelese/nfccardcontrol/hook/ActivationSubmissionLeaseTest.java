package io.github.tinelese.nfccardcontrol.hook;

import io.github.tinelese.nfccardcontrol.core.ReloadGate;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import org.json.*;
import android.os.Bundle;

@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class ActivationSubmissionLeaseTest {
    private static class Queue extends AbstractExecutorService {
        final List<Runnable> jobs=new ArrayList<>(); boolean closed;
        public void shutdown(){closed=true;}
        public List<Runnable> shutdownNow(){closed=true;return List.copyOf(jobs);}
        public boolean isShutdown(){return closed;}
        public boolean isTerminated(){return closed;}
        public boolean awaitTermination(long time,TimeUnit unit){return closed;}
        public void execute(Runnable job){if(closed)throw new RejectedExecutionException();jobs.add(job);}
    }
    private static void fail(boolean linkage) { if(linkage)throw new NoSuchMethodError("unavailable callback"); throw new IllegalStateException("callback failed"); }
    private void check(String boundary,boolean linkage) {
        var prefs=RuntimeEnvironment.getApplication().getSharedPreferences("submission-lease",0);assertTrue(prefs.edit().clear().commit());
        ReloadGate gate=new ReloadGate();Queue queue=new Queue();AtomicInteger hardware=new AtomicInteger();
        ActivationController controller=new ActivationController(prefs,gate,aid->{hardware.incrementAndGet();throw new AssertionError();},"generation",queue);
        var admission=new ActivationController.Admission(){
            public boolean getAsBoolean(){return true;}
            public String reason(){return "test";}
            public String decisionSource(){if(boundary.equals("source"))fail(linkage);return "independent evidence";}
            public long contact(){if(boundary.equals("contact"))fail(linkage);return 1;}
        };
        try {
            Class<? extends Throwable> expected=linkage?NoSuchMethodError.class:IllegalStateException.class;
            assertThrows(expected,()->controller.submit("failed_request","0102030405","automatic",admission,
                ()->{if(boundary.equals("accepted"))fail(linkage);}, result->org.junit.Assert.fail("Unexpected completion")));
            assertEquals(0,hardware.get());assertTrue(queue.jobs.isEmpty());
            assertEquals("",controller.snapshot().getString("activeId"));
            assertEquals("NOT_FOUND",controller.status("failed_request").getString("code"));
            assertTrue("Submission failure leaked reload lease",gate.retire());
        } finally {controller.close();}
    }
    @Test public void sourceRuntimeFailureReleasesLease(){check("source",false);}
    @Test public void sourceLinkageFailureReleasesLease(){check("source",true);}
    @Test public void contactRuntimeFailureReleasesLease(){check("contact",false);}
    @Test public void contactLinkageFailureReleasesLease(){check("contact",true);}
    @Test public void acceptedRuntimeFailureReleasesLease(){check("accepted",false);}
    @Test public void acceptedLinkageFailureReleasesLease(){check("accepted",true);}

    private void fullJournal(boolean rejectQueue) throws Exception {
        var prefs=RuntimeEnvironment.getApplication().getSharedPreferences("submission-full",0);
        JSONArray rows=new JSONArray();
        for(int i=0;i<32;i++) rows.put(new JSONObject().put("id","old_request_"+i).put("aid","0102030405")
            .put("source","automatic").put("generation","old").put("version","0.9.79")
            .put("decisionSource","test").put("stage","SERVICE_ACCEPTED").put("message","done")
            .put("startedElapsed",1000+i).put("startedWall",2000+i).put("pid",1).put("contact",i)
            .put("terminal",true).put("activationStarted",true));
        String encoded=new JSONObject().put("schema",1).put("requests",rows).toString();
        assertTrue(prefs.edit().clear().putString("journal",encoded).commit());
        ReloadGate gate=new ReloadGate();Queue queue=new Queue();if(rejectQueue)queue.shutdown();
        var controller=new ActivationController(prefs,gate,aid->{throw new AssertionError("No hardware");},"current",queue);
        try {
            assertThrows(RuntimeException.class,()->controller.submit("new_request","0102030405","automatic",()->true,
                ()->{if(!rejectQueue)throw new IllegalStateException("acceptance failed");},b->{}));
            for(int i=0;i<32;i++) assertEquals("old request "+i,"OK",controller.status("old_request_"+i).getString("code"));
            assertEquals("NOT_FOUND",controller.status("new_request").getString("code"));
            assertEquals(encoded,prefs.getString("journal",""));assertTrue(queue.jobs.isEmpty());
            assertEquals("REQUESTED",controller.submit("old_request_0","0102030405","automatic",()->true,b->{}).getString("code"));
            assertTrue(queue.jobs.isEmpty());assertTrue(gate.retire());
        } finally {controller.close();}
    }
    @Test public void rejectedQueueCannotEvictOldDeduplicationIdentity() throws Exception {fullJournal(true);}
    @Test public void failedAcceptanceCannotEvictOldDeduplicationIdentity() throws Exception {fullJournal(false);}
    @Test public void inlineCompletionFailureCannotUndoExecutedRequestOrReleaseTwice() {
        var prefs=RuntimeEnvironment.getApplication().getSharedPreferences("submission-inline",0);assertTrue(prefs.edit().clear().commit());
        ReloadGate gate=new ReloadGate();AtomicInteger hardware=new AtomicInteger();
        var queue=new Queue(){@Override public void execute(Runnable job){job.run();}};
        var controller=new ActivationController(prefs,gate,aid->new ActivationController.Session(){
            public boolean activate(){hardware.incrementAndGet();return true;}
            public Bundle verify(){return new Bundle();}
            public void close(){}
        },"current",queue);
        RuntimeException failure=new IllegalStateException("completion failed");
        try {
            assertSame(failure,assertThrows(RuntimeException.class,()->controller.submit("inline_request","0102030405","automatic",()->true,b->{throw failure;})));
            assertEquals(1,hardware.get());assertEquals("SERVICE_ACCEPTED",controller.status("inline_request").getString("stage"));
            assertTrue(gate.retire());
        } finally {controller.close();}
    }
}
