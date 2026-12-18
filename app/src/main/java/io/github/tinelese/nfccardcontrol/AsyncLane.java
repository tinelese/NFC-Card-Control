package io.github.tinelese.nfccardcontrol;

import android.os.Handler;

import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** One physical call per lane. Timeout releases the UI, never starts an overlapping call. */
final class AsyncLane {
    private final Executor worker;
    private final Handler main;
    private final AtomicBoolean occupied = new AtomicBoolean();

    AsyncLane(Executor worker, Handler main) {
        this.worker = worker;
        this.main = main;
    }

    private Runnable onRelease;

    /** One visible poll may wait for this lane. Registration and release both run on main. */
    void whenReleased(Runnable listener) {
        onRelease = listener;
    }

    private void notifyWaiter() {
        if (onRelease == null) return;
        Runnable listener = onRelease;
        onRelease = null;
        listener.run();
    }

    boolean occupied() {
        return occupied.get();
    }

    <T> boolean submit(
            long timeout,
            Callable<T> work,
            Consumer<T> success,
            Consumer<Throwable> failure,
            Runnable overdue) {
        return submit(timeout, work, success, failure, overdue, () -> {});
    }

    /** settled runs only when the physical call returns, including after its UI deadline. */
    <T> boolean submit(
            long timeout,
            Callable<T> work,
            Consumer<T> success,
            Consumer<Throwable> failure,
            Runnable overdue,
            Runnable settled) {
        if (!occupied.compareAndSet(false, true)) return false;
        AtomicBoolean delivered = new AtomicBoolean();
        AtomicInteger admission = new AtomicInteger(); // queued, running, cancelled before execution
        Runnable alarm =
                () -> {
                    if (delivered.compareAndSet(false, true)) overdue.run();
                };
        main.postDelayed(alarm, timeout);
        try {
            worker.execute(
                    () -> {
                        // execute() may enqueue before its thread factory throws. A
                        // cancelled admission must never run later or release a newer slot.
                        if (!admission.compareAndSet(0, 1)) return;
                        T result = null;
                        Throwable error = null;
                        try {
                            result = work.call();
                        } catch (Exception | LinkageError e) {
                            error = e;
                        }
                        T value = result;
                        Throwable problem = error;
                        main.post(
                                () -> {
                                    occupied.set(false);
                                    main.removeCallbacks(alarm);
                                    notifyWaiter();
                                    settled.run();
                                    if (!delivered.compareAndSet(false, true)) return;
                                    if (problem == null) success.accept(value);
                                    else failure.accept(problem);
                                });
                    });
        } catch (RuntimeException | LinkageError e) {
            // Once work has started, its real completion owns both the slot and result.
            if (!admission.compareAndSet(0, 2)) return true;
            occupied.set(false);
            main.removeCallbacks(alarm);
            notifyWaiter();
            settled.run();
            if (delivered.compareAndSet(false, true)) failure.accept(e);
        }
        return true;
    }
}
