package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import io.github.tinelese.nfccardcontrol.core.ReloadGate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class ActivationQueuedAdmissionTest {
    /** Models ThreadPoolExecutor's offer-before-thread-factory boundary deterministically. */
    private static final class Queue extends AbstractExecutorService {
        final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
        boolean first = true, closed;
        @Override public void execute(Runnable job) {
            jobs.add(job);
            if (first) { first = false; throw new IllegalStateException("worker creation failed after offer"); }
        }
        @Override public void shutdown() { closed = true; }
        @Override public List<Runnable> shutdownNow() { closed = true; return List.copyOf(jobs); }
        @Override public boolean isShutdown() { return closed; }
        @Override public boolean isTerminated() { return closed; }
        @Override public boolean awaitTermination(long time, TimeUnit unit) { return closed; }
    }
    private void check(boolean retry, boolean reuseIdentity) {
        var prefs = RuntimeEnvironment.getApplication().getSharedPreferences("activation-queued-admission", 0);
        assertTrue(prefs.edit().clear().commit());
        var gate = new ReloadGate(); var queue = new Queue();
        var hardware = new ArrayList<String>(); var completed = new ArrayList<Bundle>();
        var controller = new ActivationController(prefs, gate, aid -> new ActivationController.Session() {
            @Override public boolean activate() { hardware.add(aid); return true; }
            @Override public Bundle verify() { return new Bundle(); }
            @Override public void close() {}
        }, "generation", queue);
        try {
            assertThrows(IllegalStateException.class, () -> controller.submit("failed_request", "0102030405",
                "automatic", () -> true, ignored -> fail("Rejected activation must never complete")));
            assertEquals("NOT_FOUND", controller.status("failed_request").getString("code"));
            String next = reuseIdentity ? "failed_request" : "retry_request";
            if (retry) {
                assertEquals("REQUESTED", controller.submit(next, "0102030406", "automatic", () -> true,
                    completed::add).getString("code"));
                assertFalse(gate.retire());
            }
            queue.jobs.remove().run();
            assertTrue("Cancelled admission must not reach activation", hardware.isEmpty());
            assertTrue(completed.isEmpty());
            if (retry) {
                assertEquals(next, controller.snapshot().getString("activeId"));
                assertEquals("QUEUED", controller.status(next).getString("stage"));
                assertFalse("Cancelled job must not release the newer reload lease", gate.retire());
                queue.jobs.remove().run();
                assertEquals(List.of("0102030406"), hardware); assertEquals(1, completed.size());
                assertEquals("SERVICE_ACCEPTED", completed.get(0).getString("stage"));
            }
            assertTrue(gate.retire());
        } finally { controller.close(); }
    }
    @Test public void queuedRejectedOperationCanBeDrainedWithoutTouchingItsReleasedLease() { check(false, false); }
    @Test public void queuedRejectedOperationCannotClearTheFollowingRequest() { check(true, false); }
    @Test public void sameIdRetryCannotExecuteTheRejectedRequestsOldTarget() { check(true, true); }
}
