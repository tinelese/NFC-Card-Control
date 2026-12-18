package io.github.tinelese.nfccardcontrol;

import android.os.Handler;
import android.os.Looper;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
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
public class AsyncLaneRecoveryTest {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
    private final List<String> events = new ArrayList<>();

    private void failedAdmission(Throwable problem) {
        Executor worker = new Executor() {
            boolean reject = true;
            @Override public void execute(Runnable job) {
                if (reject) {
                    reject = false;
                    if (problem instanceof RuntimeException runtime) throw runtime;
                    throw (LinkageError) problem;
                }
                jobs.add(job);
            }
        };
        AsyncLane lane = new AsyncLane(worker, main);
        assertTrue(lane.submit(1000, () -> { fail("Rejected work must not execute"); return "unexpected"; },
            events::add, error -> { assertSame(problem, error); events.add("failure"); },
            () -> events.add("timeout"), () -> events.add("settled")));
        assertFalse(lane.occupied());
        assertEquals(List.of("settled", "failure"), events);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1001));
        assertEquals(List.of("settled", "failure"), events);
        assertTrue(lane.submit(1000, () -> "recovered", events::add, error -> fail(), () -> fail()));
        jobs.remove().run(); shadowOf(Looper.getMainLooper()).idle();
        assertFalse(lane.occupied());
        assertEquals(List.of("settled", "failure", "recovered"), events);
    }

    @Test public void rejectedExecutionReleasesThePhysicalSlotAndCancelsItsAlarm() {
        failedAdmission(new RejectedExecutionException("executor unavailable"));
    }
    @Test public void failedExecutorInitializationReleasesThePhysicalSlot() {
        failedAdmission(new ExceptionInInitializerError("executor initialization failed"));
    }
    @Test public void missingExecutorDependencyAllowsTheUserToRetry() {
        failedAdmission(new NoClassDefFoundError("executor dependency unavailable"));
    }
    @Test public void rejectedOperationMaySubmitRecoveryFromItsCompletion() {
        Executor worker = new Executor() {
            boolean reject = true;
            @Override public void execute(Runnable job) {
                if (reject) { reject = false; throw new NoClassDefFoundError("first submission"); }
                jobs.add(job);
            }
        };
        AsyncLane lane = new AsyncLane(worker, main);
        assertTrue(lane.submit(1000, () -> "bad", events::add, error -> {
            events.add("failed");
            assertTrue(lane.submit(2000, () -> "next", events::add, ignored -> fail(), () -> fail()));
        }, () -> fail(), () -> events.add("settled")));
        assertTrue(lane.occupied());
        assertFalse(lane.submit(1000, () -> "overlap", events::add, error -> fail(), () -> fail()));
        jobs.remove().run(); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3000));
        assertFalse(lane.occupied()); assertEquals(List.of("settled", "failed", "next"), events);
    }
    @Test public void workLinkageFailureStillCompletesOnMainAndDoesNotOverlap() {
        AsyncLane lane = new AsyncLane(jobs::add, main);
        var problem = new NoSuchMethodError("operation unavailable");
        assertTrue(lane.<String>submit(1000, () -> { throw problem; }, events::add,
            error -> { assertSame(problem, error); events.add("failure"); }, () -> fail(), () -> events.add("settled")));
        assertTrue(lane.occupied());
        jobs.remove().run();
        assertTrue(lane.occupied()); assertTrue(events.isEmpty());
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(lane.occupied()); assertEquals(List.of("settled", "failure"), events);
    }
    @Test public void timeoutDoesNotReleaseWorkOrDeliverItsLateError() {
        AsyncLane lane = new AsyncLane(jobs::add, main);
        assertTrue(lane.<String>submit(1000, () -> { throw new NoSuchMethodError("late"); }, events::add,
            error -> events.add("late error"), () -> events.add("timeout"), () -> events.add("settled")));
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1001));
        assertTrue(lane.occupied()); assertEquals(List.of("timeout"), events);
        assertFalse(lane.submit(1000, () -> "overlap", events::add, error -> fail(), () -> fail()));
        jobs.remove().run(); shadowOf(Looper.getMainLooper()).idle();
        assertFalse(lane.occupied()); assertEquals(List.of("timeout", "settled"), events);
    }
}
