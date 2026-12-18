package io.github.tinelese.nfccardcontrol;

import android.os.Handler;
import android.os.SystemClock;

import java.util.LinkedHashMap;
import java.util.Map;

/** Main-thread operation state. Feedback never owns or cancels the work it describes. */
final class UiTasks {
    private static final long PROGRESS_DELAY = 160;

    record Task(String key, String label, long id, long started) {}

    final Map<String, Task> running = new LinkedHashMap<>();
    private final Handler main;
    private final Runnable changed;
    private final Runnable expire = this::expire;
    private boolean observed;
    private long scheduledUntil;
    long sequence;
    long feedbackId;
    long visibleUntil;
    String text = "";
    String selected = "";
    boolean pending;

    UiTasks(Handler main, Runnable changed) {
        this(main, changed, true);
    }

    UiTasks(Handler main, Runnable changed, boolean observed) {
        this.observed = observed;
        this.main = main;
        this.changed = changed;
    }

    long begin(String key, String label) {
        // A duplicate neither queues work nor takes the feedback away from another action.
        if (active(key)) return -1;
        long id = ++sequence;
        running.put(key, new Task(key, label, id, SystemClock.elapsedRealtime()));
        if (!show(label, key, true)) changed.run();
        return id;
    }

    boolean current(String key, long id) {
        Task task = running.get(key);
        return task != null && task.id() == id;
    }

    boolean active(String key) {
        return running.containsKey(key);
    }

    void progress(String key, String value) {
        Task task = running.get(key);
        if (task == null || value == null || value.isBlank()) return;
        if (!value.equals(task.label()))
            running.put(key, new Task(key, value, task.id(), task.started()));
        // Retain results for reading and keep older tasks from stealing a newer task's progress.
        // The latest progress is still kept above, ready when the result expires.
        if (!pending && !visible()) resumeExpired();
        else if (pending && selected.equals(key)) show(value, key, true);
    }

    void finish(String key, long id, String value) {
        if (!current(key, id)) return;
        running.remove(key);
        if (pending && key.equals(selected) && (value == null || value.isBlank()))
            value = "操作已结束，未返回结果说明";
        if (!show(value, key, false)) {
            updateExpiry();
            changed.run();
        }
    }

    void notice(String value) {
        show(value, "", false);
    }

    private boolean show(String value, String key, boolean inProgress) {
        if (value == null || value.isBlank()) return false;
        boolean same =
                value.equals(text)
                        && key.equals(selected)
                        && pending == inProgress
                        && visible();
        if (same && inProgress) return false;
        text = value;
        selected = key;
        pending = inProgress;
        long duration = Math.min(8000, Math.max(4200, value.length() * 65L));
        visibleUntil = inProgress ? Long.MAX_VALUE : SystemClock.elapsedRealtime() + duration;
        // One expiry is enough even when results arrive quickly or the same notice is repeated.
        updateExpiry();
        if (same) return false;
        feedbackId++;
        changed.run();
        return true;
    }

    void setObserved(boolean value) {
        if (observed == value) return;
        observed = value;
        if (value) resumeExpired();
        updateExpiry();
    }

    // Handler delays use uptime. On return from deep sleep, elapsed time may
    // already have ended the notice while its callback is still queued.
    void resumeExpired() {
        if (pending || running.isEmpty() || visible()) return;
        if (scheduledUntil != 0) main.removeCallbacks(expire);
        expire();
    }

    private void updateExpiry() {
        // A result with no viewers or remaining work can expire by its timestamp alone.
        long until = !pending && (observed || !running.isEmpty()) ? visibleUntil : 0;
        if (until == scheduledUntil) return;
        if (scheduledUntil != 0) main.removeCallbacks(expire);
        scheduledUntil = 0;
        long delay = until - SystemClock.elapsedRealtime();
        if (until != 0 && delay > 0 && main.postDelayed(expire, delay)) scheduledUntil = until;
    }

    private void expire() {
        scheduledUntil = 0;
        if (pending) return;
        if (visible()) {
            updateExpiry();
            return;
        }
        Task latest = null;
        for (Task task : running.values()) latest = task;
        if (latest != null) show(latest.label(), latest.key(), true);
        else changed.run();
    }

    long revealDelay() {
        Task task = running.get(selected);
        return pending && task != null
                ? Math.max(0, PROGRESS_DELAY - (SystemClock.elapsedRealtime() - task.started()))
                : 0;
    }

    boolean presentable() {
        return visible() && revealDelay() == 0;
    }

    boolean visible() {
        return !text.isBlank() && SystemClock.elapsedRealtime() < visibleUntil;
    }
}
