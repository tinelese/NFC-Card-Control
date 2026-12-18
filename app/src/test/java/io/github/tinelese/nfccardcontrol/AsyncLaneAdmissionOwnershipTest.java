package io.github.tinelese.nfccardcontrol;

import android.os.Handler;
import android.os.Looper;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class AsyncLaneAdmissionOwnershipTest {
    private void retainedQueue(boolean linkage) throws Exception {
        AtomicBoolean rejectThread = new AtomicBoolean(true);
        ThreadPoolExecutor worker = new ThreadPoolExecutor(0, 1, 1, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(), job -> {
                if (rejectThread.getAndSet(false)) {
                    if (linkage) throw new NoClassDefFoundError("thread factory dependency");
                    throw new IllegalStateException("thread factory unavailable");
                }
                return new Thread(job, "lane-admission-test");
            });
        var lane = new AsyncLane(worker, new Handler(Looper.getMainLooper()));
        var calls = new ArrayList<String>(); var events = new ArrayList<String>();
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        try {
            assertTrue(lane.submit(10000, () -> { calls.add("cancelled write"); return "stale success"; },
                events::add, error -> events.add("rejected"), () -> fail(), () -> events.add("settled rejected")));
            // ThreadPoolExecutor offered the command before the factory failed.
            assertEquals(1, worker.getQueue().size()); assertFalse(lane.occupied());
            assertEquals(List.of("settled rejected", "rejected"), events);
            assertTrue(lane.submit(10000, () -> {
                calls.add("retry write"); entered.countDown();
                if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("test release deadline");
                return "retry success";
            }, events::add, error -> fail(error.toString()), () -> fail(), () -> events.add("settled retry")));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(List.of("retry write"), calls);
            assertTrue("Cancelled work must not release the retry's slot", lane.occupied());
            assertFalse(lane.submit(10000, () -> "overlap", events::add, error -> fail(), () -> fail()));
            release.countDown(); worker.shutdown(); assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS));
            shadowOf(Looper.getMainLooper()).idle();
            assertFalse(lane.occupied());
            assertEquals(List.of("settled rejected", "rejected", "settled retry", "retry success"), events);
        } finally {
            release.countDown(); worker.shutdownNow(); worker.awaitTermination(5, TimeUnit.SECONDS);
        }
    }
    @Test public void runtimeFailureAfterQueueOfferCannotExecuteAWriteReportedAsRejected() throws Exception {
        retainedQueue(false);
    }
    @Test public void linkageFailureAfterQueueOfferCannotExecuteAWriteReportedAsRejected() throws Exception {
        retainedQueue(true);
    }
    @Test public void executionAlreadyStartedKeepsCompletionOwnershipWhenSubmissionThrows() {
        var events = new ArrayList<String>();
        var lane = new AsyncLane(job -> {
            job.run();
            throw new IllegalStateException("executor bookkeeping failed after dispatch");
        }, new Handler(Looper.getMainLooper()));
        assertTrue(lane.submit(1000, () -> "actual result", events::add,
            error -> events.add("incorrect rejection"), () -> fail(), () -> events.add("settled")));
        assertTrue(lane.occupied()); assertTrue(events.isEmpty());
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(lane.occupied()); assertEquals(List.of("settled", "actual result"), events);
    }
}
