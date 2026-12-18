package io.github.tinelese.nfccardcontrol.hook;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.core.ReloadGate;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.json.*;

/** One physical operation at a time. A Binder timeout must never release the execution slot. */
final class ActivationController {
    interface Session extends AutoCloseable {
        boolean activate() throws Exception;
        /** Backends with additional preparation override this and check immediately before Binder. */
        default boolean activate(BooleanSupplier permitted) throws Exception {
            if (!permitted.getAsBoolean()) throw new NotExecuted();
            return activate();
        }
        Bundle verify() throws Exception;
        default Bundle observe() throws Exception { return new Bundle(); }
        default boolean avoidChipRead() { return false; }
        @Override void close();
    }
    /** The backend positively knows the physical activation call was never made. */
    static final class NotExecuted extends Exception {}
    interface Backend { Session connect(String aid) throws Exception; }
    interface Admission extends BooleanSupplier {
        String reason();
        default String decisionSource() { return ""; }
        default long contact() { return -1; }
        default void executing() throws Exception {}
        default boolean retryCollision() { return false; }
        /** Retract this request's execution boundary only when hardware was never called. */
        default void revoked() {}
    }
    static final int JOURNAL_SCHEMA = 1;
    private final SharedPreferences prefs;
    private final ReloadGate gate;
    private final Backend backend;
    private final String generation;
    private final ExecutorService worker;
    private final LinkedHashMap<String, Bundle> journal = new LinkedHashMap<>();
    private final Object journalIo = new Object();
    private long journalRevision, savedJournalRevision = -1;
    private long journalSerializations, journalWrites, journalWriteSkips;
    private boolean observationFlushQueued;
    private String active = "", confirmedAid = "";
    private long confirmedAt;
    private String confirmedRequest = "", verifyingAid = "";
    private long verificationStarted = -1;
    private boolean verificationInvalidated;
    private boolean closed;

    ActivationController(SharedPreferences prefs, ReloadGate gate, Backend backend, String generation) {
        this(prefs, gate, backend, generation, Executors.newSingleThreadExecutor(r -> new Thread(r, "NfcCardControl")));
    }
    ActivationController(SharedPreferences prefs, ReloadGate gate, Backend backend, String generation, ExecutorService worker) {
        this.prefs = prefs; this.gate = gate; this.backend = backend; this.generation = generation;
        this.worker = worker;
        if (prefs.contains("journal")) try {
            String encoded = prefs.getString("journal", "");
            LearningPersistence.validateEnvelope(encoded, 262144, 8, 150000);
            JSONTokener tokener = new JSONTokener(encoded); Object decoded = tokener.nextValue();
            if (!(decoded instanceof JSONObject root) || tokener.nextClean() != 0 || root.length() != 2
                    || !(root.get("schema") instanceof Integer schema) || schema != JOURNAL_SCHEMA)
                throw new JSONException("Unsupported journal format");
            JSONArray rows = root.getJSONArray("requests");
            if (rows.length() > 32) throw new JSONException("Journal capacity");
            for (int i = 0; i < rows.length(); i++) {
                Bundle b = readRequest(rows.getJSONObject(i));
                if (journal.containsKey(b.getString("id"))) throw new JSONException("Duplicate request ID");
                if (!b.getBoolean("terminal")) {
                    b.putString("stage", "INTERRUPTED_UNKNOWN"); b.putBoolean("terminal", true);
                    b.putString("message", "进程已重建，上次请求结果未知；不会自动重放");
                }
                journal.put(b.getString("id"), b);
            }
        } catch (JSONException | RuntimeException invalid) {
            journal.clear(); prefs.edit().remove("journal").apply();
        }
    }
    private static Bundle readRequest(JSONObject row) throws JSONException {
        if (row.length() > 80) throw new JSONException("Request capacity");
        for (String key : List.of("id", "aid", "source", "generation", "version", "decisionSource", "stage", "message"))
            if (!(row.get(key) instanceof String)) throw new JSONException("Missing request text");
        for (String key : List.of("startedElapsed", "startedWall", "pid", "contact")) {
            Object value = row.get(key);
            if (!(value instanceof Integer) && !(value instanceof Long)) throw new JSONException("Missing request clock");
        }
        for (String key : List.of("terminal", "activationStarted"))
            if (!(row.get(key) instanceof Boolean)) throw new JSONException("Missing request state");
        if (!row.getString("id").matches("[A-Za-z0-9_-]{8,80}") || row.getString("version").isEmpty()
                || row.getString("generation").isEmpty() || !Set.of("manual", "automatic", "prepare").contains(row.getString("source")))
            throw new JSONException("Invalid request identity");
        io.github.tinelese.nfccardcontrol.core.Contract.normalizeAid(row.getString("aid"));
        Bundle result = new Bundle();
        for (Iterator<String> keys = row.keys(); keys.hasNext();) {
            String key = keys.next(); Object value = row.get(key);
            if (value instanceof Boolean flag) result.putBoolean(key, flag);
            else if (value instanceof Integer || value instanceof Long) result.putLong(key, ((Number)value).longValue());
            else if (value instanceof String text && text.length() <= 8192) result.putString(key, text);
            else throw new JSONException("Invalid request value");
        }
        return result;
    }

    synchronized Bundle submit(String id, String aid, String source, BooleanSupplier permitted, Consumer<Bundle> completion) {
        return submit(id, aid, source, permitted, () -> {}, completion);
    }
    synchronized Bundle submit(String id, String aid, String source, BooleanSupplier permitted, Runnable accepted, Consumer<Bundle> completion) {
        if (id == null || id.length() < 8 || id.length() > 80 || !id.matches("[A-Za-z0-9_-]+"))
            return WalletRuntime.error("BAD_REQUEST", "请求编号无效");
        Bundle old = journal.get(id);
        if (old != null) {
            if (!aid.equals(old.getString("aid"))) return WalletRuntime.error("ID_CONFLICT", "请求编号已用于另一张卡");
            Bundle result = receipt(old); result.putInt("protocol", io.github.tinelese.nfccardcontrol.core.Contract.PROTOCOL); result.putString("code", "REQUESTED"); return result;
        }
        if (!active.isEmpty()) return WalletRuntime.error("BUSY", "上一请求仍在执行：" + active);
        if (closed || !gate.enter()) return WalletRuntime.error("RELOADING", "控制器已退役");
        Bundle row = new Bundle(); row.putString("id", id); row.putString("aid", aid);
        row.putString("source", source); row.putString("generation", generation);
        row.putString("version", io.github.tinelese.nfccardcontrol.BuildConfig.VERSION_NAME);
        row.putLong("startedElapsed", SystemClock.elapsedRealtime());
        row.putString("decisionSource", "manual".equals(source) ? "手动选择" : "自动选择"); row.putLong("contact", -1);
        try {
            if (permitted instanceof Admission admission) { row.putString("decisionSource", admission.decisionSource()); row.putLong("contact", admission.contact()); }
        } catch (RuntimeException | LinkageError failure) {
            // No request owns the lease yet: metadata callbacks can fail before queueing.
            gate.leave(); throw failure;
        }
        row.putString("stage", "QUEUED"); row.putString("message", "请求已接收");
        row.putBoolean("terminal", false); row.putLong("startedWall", System.currentTimeMillis());
        row.putBoolean("activationStarted", false);
        row.putLong("pid", android.os.Process.myPid());
        journal.put(id, row); active = id; journalRevision++;
        Map.Entry<String,Bundle> evicted = null;
        if (journal.size() > 32) {
            String oldest = journal.keySet().iterator().next();
            evicted = Map.entry(oldest, journal.remove(oldest));
        }
        var execution = new java.util.concurrent.atomic.AtomicInteger(); // queued, running, cancelled
        try {
            accepted.run();
            worker.execute(() -> {
                // A thread factory can fail after the executor queued this runnable.
                // Do not let that rejected admission consume a later request's journal/lease.
                if (!execution.compareAndSet(0, 1)) return;
                execute(id, aid, source, permitted, completion);
            });
        } catch (RuntimeException | LinkageError e) {
            if (execution.compareAndSet(0, 2)) {
                active = ""; journal.remove(id);
                if (evicted != null) {
                    var remaining = new LinkedHashMap<>(journal);
                    journal.clear(); journal.put(evicted.getKey(), evicted.getValue()); journal.putAll(remaining);
                }
                journalRevision++; gate.leave();
            }
            // Inline executors can propagate a completion exception after execute's
            // finally has released the lease. Its real operation and receipt must remain.
            throw e;
        }
        Bundle result = new Bundle(row); result.putInt("protocol", io.github.tinelese.nfccardcontrol.core.Contract.PROTOCOL); result.putString("code", "REQUESTED"); return result;
    }

    private void execute(String id, String aid, String source, BooleanSupplier permitted, Consumer<Bundle> completion) {
        try {
            stage(id, "BINDING", "正在连接小米卡片服务", false, null);
            if (!permitted.getAsBoolean()) { cancel(id, permitted, "连接前"); return; }
            try (Session session = backend.connect(aid)) {
                // Recheck after the asynchronous connection: a new tap/manual choice wins.
                if (!permitted.getAsBoolean()) { cancel(id, permitted, "连接后"); return; }
                synchronized (this) { confirmedAid = confirmedRequest = ""; }
                Bundle started = new Bundle(); started.putBoolean("activationStarted", true);
                started.putLong("executeAt", SystemClock.elapsedRealtime());
                stage(id, "EXECUTING", "已连接真实服务，正在激活目标卡", false, started);
                boolean accepted, backendEntered = false;
                try {
                    if (permitted instanceof Admission admission) admission.executing();
                    backendEntered = true;
                    accepted = session.activate(permitted);
                }
                catch (NotExecuted cancelled) {
                    retractUnexecuted(id, permitted);
                    cancel(id, permitted, "硬件调用前"); return;
                } catch (Exception | LinkageError failure) {
                    // Preparation can record selection provenance before failing. It
                    // has not entered the backend, so retract that boundary as well.
                    // A backend exception remains unknown unless it is NotExecuted.
                    if (!backendEntered) retractUnexecuted(id, permitted);
                    throw failure;
                }
                Bundle data = new Bundle();
                if (!accepted && "automatic".equals(source) && permitted instanceof Admission admission
                        && admission.retryCollision()) {
                    // Same slot, request, target and admission deadline. Never retry
                    // an exception or roll back the first, already executed attempt.
                    try {
                        accepted = session.activate(() -> admission.getAsBoolean() && admission.retryCollision());
                        data.putBoolean("collisionRetried",true);
                    } catch (NotExecuted expired) { /* Keep the original rejection. */ }
                }
                data.putBoolean("backendOk", accepted);
                data.putLong("serviceReturnedAt", SystemClock.elapsedRealtime());
                if (!accepted) { stage(id, "REJECTED", "小米服务返回激活失败", true, data); return; }
                if (!"manual".equals(source) || session.avoidChipRead()) {
                    data.putBoolean("chipReadSkipped", true);
                    data.putString("chipMessage", "自动/感应期间不打开安全芯片做诊断回读");
                    try { data.putAll(session.observe()); }
                    catch (Exception e) { data.putString("observationError", describe(e)); }
                    if (data.containsKey("observationCurrent") && !data.getBoolean("observationCurrent")) {
                        data.putBoolean("superseded", true);
                        stage(id, "SUPERSEDED", "服务已接受原请求，但已有更新的选卡状态；不覆盖当前卡", true, data); return;
                    }
                    stage(id, "SERVICE_ACCEPTED", "小米服务已接受切卡；保持感应，未以诊断回读确认激活或门控结果", true, data);
                    return;
                }
                stage(id, "VERIFYING", "小米服务返回成功，正在读取芯片", false, data);
                try {
                    synchronized (this) {
                        verifyingAid = aid; verificationInvalidated = false;
                        verificationStarted = SystemClock.elapsedRealtime();
                        data.putLong("chipReadStartedAt", verificationStarted);
                    }
                    Bundle verification = session.verify(); data.putAll(verification);
                    data.putLong("chipReadAt", SystemClock.elapsedRealtime());
                    synchronized (this) {
                        if (verificationInvalidated) data.putBoolean("observationCurrent", false);
                        if (data.getBoolean("observationCurrent", true) && "ACTIVATED".equals(data.getString("chipState"))) {
                            confirmedAid = aid; confirmedRequest = id; confirmedAt = data.getLong("chipReadAt");
                        }
                        verifyingAid = "";
                    }
                    if (data.containsKey("observationCurrent") && !data.getBoolean("observationCurrent")) {
                        data.putBoolean("superseded", true);
                        stage(id, "SUPERSEDED", "回读期间已收到更新的选卡状态；原请求不覆盖当前卡", true, data); return;
                    }
                    if ("ACTIVATED".equals(data.getString("chipState"))) {
                        stage(id, "VERIFIED", "芯片已确认目标卡激活；刷卡结果需由读卡器确认", true, data);
                    } else stage(id, "UNVERIFIED", "服务返回成功，芯片未确认目标卡激活", true, data);
                } catch (Exception e) {
                    data.putLong("chipReadAt", SystemClock.elapsedRealtime());
                    stage(id, "UNVERIFIED", "服务返回成功，芯片回读失败：" + describe(e), true, data);
                }
            }
        } catch (Exception | LinkageError e) {
            try { stage(id, "ERROR", describe(e), true, null); }
            catch (Exception persistError) {
                synchronized (this) { Bundle row = journal.get(id); row.putBoolean("terminal", true);
                    row.putString("stage", "ERROR"); row.putString("message", describe(e) + "；日志写入失败"); journalRevision++; }
            }
        } finally {
            Bundle done;
            synchronized (this) { active = verifyingAid = ""; done = new Bundle(journal.get(id)); }
            try { completion.accept(done); } finally { gate.leave(); }
        }
    }
    private void retractUnexecuted(String id, BooleanSupplier permitted) throws Exception {
        Bundle unexecuted = new Bundle(); unexecuted.putBoolean("activationStarted", false);
        try { stage(id, "CANCELLING", "最终执行条件失效，尚未调用硬件激活", false, unexecuted); }
        finally { if (permitted instanceof Admission admission) admission.revoked(); }
    }
    private void cancel(String id, BooleanSupplier permitted, String phase) throws Exception {
        String reason = permitted instanceof Admission admission ? admission.reason() : "执行条件已失效";
        Bundle data = new Bundle(); data.putString("cancelReason", reason); data.putString("cancelPhase", phase);
        stage(id, "CANCELLED", phase + "取消，尚未激活：" + reason, true, data);
    }
    static String describe(Throwable error) {
        Throwable root = error;
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        seen.add(root);
        // Throwable permits cycles spanning multiple causes. Diagnostics must
        // finish so execute() can release its slot and the module reload lease.
        while (seen.size() < 32) {
            Throwable cause = root.getCause();
            if (cause == null || !seen.add(cause)) break;
            root = cause;
        }
        String text = root.getClass().getSimpleName() + ": " + Objects.toString(root.getMessage(), "");
        return text.substring(0, Math.min(240, text.length()));
    }
    private void stage(String id, String stage, String message, boolean terminal, Bundle data) throws Exception {
        synchronized (this) {
            Bundle row = journal.get(id); row.putString("stage", stage); row.putString("message", message);
            row.putBoolean("terminal", terminal); row.putLong("updatedWall", System.currentTimeMillis());
            row.putString("stages", row.getString("stages", "") + (SystemClock.elapsedRealtime() - row.getLong("startedElapsed")) + "ms " + stage + "\n");
            if (data != null) row.putAll(data);
            journalRevision++;
        }
        persist();
    }
    private void persist() throws JSONException {
        // Only writers need the I/O lock. A slow fsync must not hold the state monitor
        // used by incoming activation/HCI callbacks and UI status readers.
        synchronized (journalIo) {
            final String encoded;
            final long revision;
            synchronized (this) {
                if (journalRevision == savedJournalRevision) { journalWriteSkips++; return; }
                JSONArray rows = new JSONArray();
                for (Bundle item : journal.values()) rows.put(journalRow(item, item.getBoolean("diagnosticHidden")));
                encoded = new JSONObject().put("schema", JOURNAL_SCHEMA).put("requests", rows).toString(); revision = journalRevision; journalSerializations++;
            }
            if (!prefs.edit().putString("journal", encoded).commit()) throw new IllegalStateException("执行日志无法持久化");
            synchronized (this) { savedJournalRevision = revision; journalWrites++; }
        }
    }
    /** Clear durable diagnostic details while retaining bounded request deduplication
     * and the in-memory row required by an operation already executing. */
    Bundle clearDiagnosticHistory() {
        synchronized (journalIo) {
            final Set<String> hidden;
            final String encoded;
            synchronized (this) {
                hidden = Set.copyOf(journal.keySet());
                try {
                    JSONArray rows = new JSONArray();
                    for (Bundle item : journal.values()) rows.put(journalRow(item, true));
                    encoded = new JSONObject().put("schema", JOURNAL_SCHEMA).put("requests", rows).toString();
                } catch (JSONException invalid) { return WalletRuntime.error("SAVE_FAILED", "控制诊断历史未能清空，请重试"); }
            }
            final boolean existed;
            final String previous;
            try {
                existed = prefs.contains("journal"); previous = prefs.getString("journal", null);
                if (existed && previous == null) throw new IllegalStateException("Unreadable journal");
            } catch (RuntimeException unreadable) {
                return WalletRuntime.error("SAVE_FAILED", "控制诊断历史未能保存清空结果，请重试");
            }
            boolean committed;
            try { committed = prefs.edit().putString("journal", encoded).commit(); }
            catch (RuntimeException failed) { committed = false; }
            if (!committed) {
                // A failed disk write may already have hidden the journal in the
                // preference cache. Restore only this key while holding journalIo.
                try {
                    SharedPreferences.Editor restore = prefs.edit();
                    if (existed) restore.putString("journal", previous); else restore.remove("journal");
                    restore.commit();
                } catch (RuntimeException ignored) { /* Failure never claims that either write is durable. */ }
                return WalletRuntime.error("SAVE_FAILED", "控制诊断历史未能保存清空结果，请重试");
            }
            synchronized (this) {
                for (String id : hidden) {
                    Bundle row = journal.get(id);
                    if (row != null) row.putBoolean("diagnosticHidden", true);
                }
                journalRevision++;
            }
        }
        return WalletRuntime.error("OK", "控制诊断历史已清空");
    }
    private static Bundle receipt(Bundle item) {
        return item.getBoolean("diagnosticHidden") ? hiddenReceipt(item) : new Bundle(item);
    }
    private static Bundle hiddenReceipt(Bundle item) {
        Bundle row = new Bundle(item);
        row.keySet().retainAll(Set.of("id", "aid", "source", "generation", "version", "stage",
            "startedElapsed", "startedWall", "pid", "contact", "terminal", "activationStarted"));
        row.putString("decisionSource", ""); row.putString("message", "诊断历史已清空，保留执行回执");
        row.putBoolean("diagnosticHidden", true);
        return row;
    }
    private static JSONObject journalRow(Bundle item, boolean hidden) throws JSONException {
        Bundle visible = hidden ? hiddenReceipt(item) : item;
        JSONObject row = new JSONObject();
        for (String key : visible.keySet()) row.put(key, visible.get(key));
        return row;
    }
    /** Correlate observations to the most recent executed request, never infer a door's acceptance. */
    synchronized void observe(String aid, String kind, long at, int result) {
        observe(aid, kind, at, result, -1);
    }
    synchronized void observe(String aid, String kind, long at, int result, long contact) {
        if (result == 0 && at >= verificationStarted) {
            if (invalidatesCard(verifyingAid, aid, kind)) verificationInvalidated = true;
            if (invalidatesCard(confirmedAid, aid, kind)) confirmedAid = confirmedRequest = "";
        }
        Bundle latest = null;
        for (Bundle row : journal.values()) if (row.getBoolean("activationStarted")) latest = row;
        if (latest == null || !generation.equals(latest.getString("generation")) || !aid.equalsIgnoreCase(latest.getString("aid", ""))
                || at < latest.getLong("executeAt", Long.MAX_VALUE) || at - latest.getLong("executeAt", -1) > 30000) return;
        long expectedContact = latest.getLong("contact", -1);
        if (contact >= 0 && expectedContact >= 0 && contact != expectedContact
                && !("prepare".equals(latest.getString("source")) && contact == expectedContact + 1)) return;
        String key = kind.equals("hci") ? "hciAt" : kind.equals("deactivation") ? "nativeDeactivationAt" : "nativeActivationAt";
        String resultKey = kind.equals("deactivation") ? "nativeDeactivationResult" : "nativeActivationResult";
        if (latest.containsKey(key)) {
            // Keep the first HCI marker. Native successes carry state even when a failure
            // arrived first; retain the newest successful time for ordering enable/disable.
            if (kind.equals("hci") || result != 0
                    || latest.getLong(resultKey, -1) == 0 && at <= latest.getLong(key)) return;
        }
        latest.putLong(key, at);
        if (!kind.equals("hci")) latest.putLong(resultKey, result);
        journalRevision++;
        if (observationFlushQueued || !gate.enter()) return;
        observationFlushQueued = true;
        try { worker.execute(() -> {
            boolean released = false;
            try {
                while (true) {
                    long attempted;
                    synchronized (ActivationController.this) { attempted = journalRevision; }
                    boolean saved;
                    try { persist(); saved = true; }
                    catch (Exception failed) { saved = false; }
                    synchronized (ActivationController.this) {
                        // New observations received during a failed commit still deserve
                        // their own write attempt. No retry loop for an unchanged failure.
                        if (journalRevision == savedJournalRevision || !saved && journalRevision == attempted) {
                            observationFlushQueued = false; released = true; break;
                        }
                    }
                }
            }
            finally { if (!released) synchronized (ActivationController.this) { observationFlushQueued = false; } gate.leave(); }
        }); } catch (RejectedExecutionException ignored) { observationFlushQueued = false; gate.leave(); }
    }
    synchronized Bundle status(String id) {
        Bundle row = journal.get(id);
        if (row == null) return WalletRuntime.error("NOT_FOUND", "未找到请求；进程重建或历史已淘汰，请刷新核验");
        Bundle result = receipt(row); result.putInt("protocol", io.github.tinelese.nfccardcontrol.core.Contract.PROTOCOL); result.putString("code", "OK"); return result;
    }
    private static boolean invalidatesCard(String current, String observed, String kind) {
        if (current.isEmpty()) return false;
        boolean same = current.equalsIgnoreCase(observed);
        return kind.equals("activation") && !same || kind.equals("deactivation") && same;
    }
    /** Completion can lose its card revision after the backend's final observation.
     * Keep the durable diagnostic row consistent with the result delivered to callers.
     */
    void superseded(String id, String message) {
        Bundle row;
        synchronized (this) {
            row = journal.get(id);
            if (row == null || !generation.equals(row.getString("generation")) || !row.getBoolean("terminal")) return;
            if (id.equals(confirmedRequest)) confirmedAid = confirmedRequest = "";
        }
        Bundle update = new Bundle(); update.putBoolean("superseded", true); update.putBoolean("observationCurrent", false);
        try { stage(id, "SUPERSEDED", message, true, update); }
        catch (Exception failed) { synchronized (this) { row.putString("journalError", "状态已更新，但持久化未完成：" + describe(failed)); journalRevision++; } }
    }
    synchronized Bundle snapshot() {
        Bundle result = new Bundle(); result.putString("activeId", active); result.putString("confirmedAid", confirmedAid);
        if (!confirmedAid.isEmpty()) result.putLong("confirmedAt", confirmedAt);
        result.putLong("journalSerializations", journalSerializations); result.putLong("journalWrites", journalWrites);
        result.putLong("journalWriteSkips", journalWriteSkips);
        ArrayList<Bundle> rows = new ArrayList<>();
        for (Bundle row : journal.values()) if (!row.getBoolean("diagnosticHidden")) rows.add(new Bundle(row));
        result.putParcelableArrayList("history", rows);
        if (!rows.isEmpty()) result.putBundle("last", rows.get(rows.size() - 1));
        return result;
    }
    synchronized void close() { closed = true; worker.shutdown(); }
}
