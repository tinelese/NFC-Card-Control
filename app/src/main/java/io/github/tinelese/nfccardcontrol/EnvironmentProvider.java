package io.github.tinelese.nfccardcontrol;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.os.Process;
import io.github.tinelese.nfccardcontrol.core.Contract;
import io.github.tinelese.nfccardcontrol.core.RequestWindow;
import io.github.tinelese.nfccardcontrol.core.IpcReceivers;

/** Ephemeral sensor broker. No coordinates or raw radio identifiers are written to disk. */
public final class EnvironmentProvider extends ContentProvider {
    public static final String AUTHORITY = Contract.APP + ".environment";
    public static final String REQUEST = Contract.APP + ".SAMPLE_ENVIRONMENT";
    public static final String PERMISSION = Contract.APP + ".permission.ENVIRONMENT";
    public static final int CANDIDATE_SCHEMA = 10;
    private Bundle latest = new Bundle(), handshake = new Bundle();
    private Bundle readerStatus = new Bundle();
    private final Object shortcutPreferencesLock = new Object();
    private Bundle shortcutStatus = new Bundle();
    private long shortcutRefreshRequestedAt = -1;
    private long diagnosticGeneration = -1;
    private long diagnosticGeneration() {
        if (diagnosticGeneration < 0) diagnosticGeneration = getContext()
            .getSharedPreferences("diagnostic_history", 0).getLong("generation", 0);
        return diagnosticGeneration;
    }
    private boolean currentDiagnostics(Bundle data) {
        return data != null && data.getLong("diagnosticGeneration", 0) == diagnosticGeneration();
    }
    private Bundle clearDiagnostics() {
        long previous = diagnosticGeneration();
        Bundle result = new Bundle();
        if (previous == Long.MAX_VALUE) {
            result.putString("code", "SAVE_FAILED"); result.putString("message", "诊断清空代次已达上限，未执行清空"); return result;
        }
        long next = previous + 1;
        SharedPreferences prefs = getContext().getSharedPreferences("diagnostic_history", 0);
        boolean existed = prefs.contains("generation"), committed;
        try { committed = prefs.edit().putLong("generation", next).commit(); }
        catch (RuntimeException failed) { committed = false; }
        if (!committed) {
            // commit may update Android's process cache before reporting an I/O
            // failure. Keep the last confirmed boundary authoritative on retry.
            try {
                SharedPreferences.Editor rollback = prefs.edit();
                if (existed) rollback.putLong("generation", previous); else rollback.remove("generation");
                rollback.commit();
            } catch (RuntimeException ignored) {}
            result.putString("code", "SAVE_FAILED"); result.putString("message", "诊断清空边界保存失败，结果未确认，请重试");
            return result;
        }
        diagnosticGeneration = next;
        readerStatus.remove("readerTrace"); shortcutStatus.remove("routes");
        getContext().getContentResolver().notifyChange(Uri.parse("content://" + AUTHORITY + "/reader-learning"), null);
        getContext().getContentResolver().notifyChange(Uri.parse("content://" + AUTHORITY + "/shortcut"), null);
        result.putString("code", "OK"); result.putLong("diagnosticGeneration", next);
        return result;
    }
    private ResultReceiver readerSubscriber;
    private RadioSubscription radioSubscriber;
    private static final class RadioSubscription {
        final String token;
        final ResultReceiver receiver;
        final IBinder binder;
        IBinder.DeathRecipient death;
        RadioSubscription(String token, ResultReceiver receiver, IBinder binder) {
            this.token = token; this.receiver = receiver; this.binder = binder;
        }
    }
    private Bundle readerExecutionState = new Bundle();
    private long readerExecutionOrderAt = -1;
    private final java.util.LinkedHashSet<String> readerRevokedExecutions = new java.util.LinkedHashSet<>();
    private Bundle readerCandidate = new Bundle();
    private long discoveryAt = -1, heldHciAt = -1, discoveryEpoch;
    private long discoveryEventAt = -1;
    private String heldHciAid = "", stalledAid = "";
    private long stalledAt = -1;
    private long readerCandidateCutoff = -1;
    private String readerContact = "";
    private long readerContactAt = -1, readerFieldAt = -1;
    private String readerFieldType = "";
    private Bundle readerFieldState = new Bundle();
    private long readerFieldReplayCutoff = -1;
    private final java.util.ArrayDeque<Bundle> readerRejections = new java.util.ArrayDeque<>();
    private final java.util.LinkedHashMap<String,Bundle> readerVisitSources = new java.util.LinkedHashMap<>();
    private final java.util.LinkedHashMap<String,Long> readerVisitOrderAt = new java.util.LinkedHashMap<>();
    private final RadioSnapshotHistory history = new RadioSnapshotHistory();
    private static final int LEARNING_CONTROLS = 32;
    private static final long LEARNING_CONTROL_MS = 15000;
    private record LearningControl(Bundle command, ResultReceiver reply) {}
    private final java.util.LinkedHashMap<String,LearningControl> readerLearningControls = new java.util.LinkedHashMap<>();
    private final java.util.LinkedHashMap<String,Bundle> readerLearningResults = new java.util.LinkedHashMap<>();
    private final Handler learningControlHandler = new Handler(Looper.getMainLooper());
    private Runnable learningExpiryTask;
    private long learningExpiryElapsed, learningExpiryUptime;
    private String readerLearningEpoch = "";
    private long readerLearningStarted = -1, readerLearningKnownRevision = -1;
    private int readerLearningSchema = -1;
    private long readerDurableGeneration = -1, readerClearConfirmedGeneration = -1;
    private String readerClearFailure = "";
    private static boolean newerReaderStamp(long at, String epoch, long sequence, long orderAt, String oldEpoch, long oldSequence) {
        return !epoch.isEmpty() && epoch.equals(oldEpoch) ? sequence > oldSequence : at > orderAt;
    }
    private void remember(Bundle data, long receivedAt) {
        Bundle observation = new Bundle(data);
        observation.putLong("receivedAt", receivedAt);
        observation.putBoolean("collectorConnected", true);
        history.add(observation, receivedAt);
        if (data.getLong("at") >= latest.getLong("at", -1)) latest = observation;
    }
    private long requestGeneration, responseGeneration;
    private String collectorSession = "";
    private long collectorStartFloor = -1;
    private final java.util.LinkedHashSet<String> retiredCollectorSessions = new java.util.LinkedHashSet<>();
    // A passive refresh may replace the data subscriber, but not an in-flight scan capability.
    private long clearGeneration;
    private long wifiPrewarmRevision;
    private static boolean readerEnabled(SharedPreferences prefs) {
        try { return prefs.getBoolean("enabled", false); }
        catch (ClassCastException malformed) { return false; }
    }
    private static java.util.Set<String> readerCatalog(SharedPreferences prefs) {
        try { return prefs.getStringSet("accessAids", java.util.Set.of()); }
        catch (ClassCastException malformed) { return java.util.Set.of(); }
    }
    private static long pauseRevision(SharedPreferences prefs) {
        try { return prefs.getLong("pauseRevision", 0); }
        catch (ClassCastException malformed) { return -1; }
    }
    private static long nextPause(long revision) {
        if (revision >= 0 && revision < Long.MAX_VALUE) return revision + 1;
        return Math.max(1, SystemClock.elapsedRealtimeNanos());
    }
    private void putPauseBoundary(SharedPreferences prefs, Bundle config) {
        long revision = pauseRevision(prefs), at;
        try { at = prefs.getLong("pausedAt", -1); }
        catch (ClassCastException malformed) { at = -2; }
        if (revision < 0 || (revision == 0 ? at != -1 : at < 0)) {
            // Never infer uninterrupted learning from a damaged pause pair. A
            // valid pair from a previous boot is left for the reader to interpret.
            revision = nextPause(revision);
            at = SystemClock.elapsedRealtime();
            prefs.edit().putLong("pauseRevision", revision).putLong("pausedAt", at).apply();
            revokeReaderCandidate();
            revokeReaderFieldReplay();
        }
        config.putLong("pauseRevision", revision);
        config.putLong("pausedAt", at);
    }
    private void publishPrewarm(SharedPreferences prefs, boolean enabled) {
        // Never poll for delivery. A subsequent authorized write can replay a
        // failed switch after a provider restart, using the current value only.
        boolean retry = prefs.contains("prewarmUndelivered");
        try {
            getContext().sendBroadcast(new Intent(REQUEST).setPackage(Contract.SYSTEM_CONTEXT_PACKAGE)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND | Intent.FLAG_RECEIVER_REGISTERED_ONLY)
                .putExtra("prewarmConfig", true).putExtra("wifiPrewarmAllowed", enabled)
                .putExtra("wifiPrewarmRevision", nextWifiPrewarmRevision()));
        } catch (RuntimeException failure) {
            if (!retry) prefs.edit().putBoolean("prewarmUndelivered", true).apply();
            throw failure;
        }
        if (retry) prefs.edit().remove("prewarmUndelivered").apply();
    }
    private long nextWifiPrewarmRevision() {
        wifiPrewarmRevision = Math.max(wifiPrewarmRevision + 1, SystemClock.elapsedRealtimeNanos());
        return wifiPrewarmRevision;
    }
    private long lastRequestAt = -1;
    private final RequestWindow requestWindow = new RequestWindow();
    private long requestsSent, requestsMerged;
    private long budgetCallbacks, budgetReplies;
    private void grantBudget(long epoch, long issuedAt, java.util.concurrent.atomic.AtomicBoolean used, Bundle request) {
        synchronized (this) { budgetCallbacks++; }
        ResultReceiver reply = request == null ? null : request.getParcelable("reply", ResultReceiver.class);
        if (reply == null) return;
        Bundle result = new Bundle();
        synchronized (this) {
            long age = SystemClock.elapsedRealtime() - issuedAt;
            if (epoch == clearGeneration && age >= 0 && age <= 4000 && used.compareAndSet(false, true)) {
                long identity = Binder.clearCallingIdentity();
                try { result = allocateScan(); } finally { Binder.restoreCallingIdentity(identity); }
            }
        }
        reply.send(0, result);
        synchronized (this) { budgetReplies++; }
    }
    private void receive(long generation, Bundle data, java.util.concurrent.atomic.AtomicBoolean failed) {
        boolean changed = false;
        RadioSubscription subscriber;
        synchronized (this) {
            // A replacement broadcast has not taken ownership until its endpoint answers.
            // Keep the existing stream live during dispatch, then retire it monotonically.
            if (failed.get() || generation < responseGeneration || generation > requestGeneration || data == null) return;
            long receivedAt = SystemClock.elapsedRealtime();
            if (data.containsKey("at") && (!(data.get("at") instanceof Long at) || at < 0 || at > receivedAt)) return;
            Object name = data.get("collectorSession");
            if (data.containsKey("collectorSession") && (!(name instanceof String id) || id.isBlank() || id.length() > 256)) return;
            String session = name == null ? "" : (String) name;
            // An anonymous startup status can precede the first context read. Once a
            // collector identifies itself, anonymous replies cannot take ownership.
            if (session.isEmpty() && !collectorSession.isEmpty()) return;
            boolean replacement = !session.isEmpty() && !session.equals(collectorSession);
            long started = -1;
            if (!session.isEmpty() && data.containsKey("collectorStartedAt")) {
                if (!(data.get("collectorStartedAt") instanceof Long stamp) || stamp < 0 || stamp > receivedAt
                        || stamp < collectorStartFloor) return;
                started = stamp;
            }
            // The bounded identity list also covers restarts within the same clock tick.
            // Reject old replies before granting their endpoint the new generation.
            if (replacement && retiredCollectorSessions.contains(session)) return;
            responseGeneration = generation;
            if (replacement) {
                if (!collectorSession.isEmpty()) {
                    retiredCollectorSessions.add(collectorSession);
                    while (retiredCollectorSessions.size() > 16) retiredCollectorSessions.remove(retiredCollectorSessions.iterator().next());
                }
                changed = radioSubscriber != null && !sameRadioSnapshot(latest, Bundle.EMPTY);
                latest = new Bundle();
                history.clear(started >= 0 ? started : receivedAt);
                collectorSession = session;
            }
            if (started >= 0) collectorStartFloor = started;
            if (data.containsKey("at") && data.getLong("at") < latest.getLong("at", -1)) {
                remember(data, receivedAt);
                return;
            }
            if (radioSubscriber != null && data.containsKey("at")) changed |= !sameRadioSnapshot(latest, data);
            if (data.containsKey("at")) {
                remember(data, receivedAt);
                // A fresh packet already owns every diagnostic. Only project the
                // restricted set if a caller reads it after its observations expire.
                handshake = latest;
            } else {
                handshake = collectorDiagnostics(data);
                handshake.putBoolean("collectorConnected", true);
            }
            subscriber = changed ? radioSubscriber : null;
        }
        // Only the authenticated wallet has this endpoint. A receiver-local token rejects
        // queued deliveries after replacement/clear; no public observer timing channel exists.
        if (subscriber != null) {
            Bundle notification = new Bundle(); notification.putString("subscription", subscriber.token);
            try { subscriber.receiver.send(0, notification); }
            catch (RuntimeException ignored) {
                synchronized (this) { if (radioSubscriber == subscriber) clearRadioSubscriber(); }
            }
        }
    }
    private Bundle subscribeRadio(Bundle extras) {
        ResultReceiver receiver = extras == null ? null : extras.getParcelable("reply", ResultReceiver.class);
        String token = extras == null ? "" : extras.getString("subscription", "");
        if (receiver == null || token.isBlank() || token.length() > 80)
            throw new IllegalArgumentException("radio subscription");
        // ResultReceiver's framework parcel is its IResultReceiver binder. Observe ownership
        // death without reflection into private fields or periodic liveness polling.
        IBinder binder;
        Parcel parcel = Parcel.obtain();
        try { receiver.writeToParcel(parcel, 0); parcel.setDataPosition(0); binder = parcel.readStrongBinder(); }
        finally { parcel.recycle(); }
        Bundle result = new Bundle(); result.putString("subscription", token);
        if (binder == null) { result.putBoolean("subscribed", false); return result; }
        if (radioSubscriber != null && radioSubscriber.binder == binder && token.equals(radioSubscriber.token)
                && binder.isBinderAlive()) {
            result.putBoolean("subscribed", true);
            return result;
        }
        RadioSubscription next = new RadioSubscription(token, receiver, binder);
        next.death = () -> { synchronized (EnvironmentProvider.this) {
            if (radioSubscriber == next) clearRadioSubscriber();
        } };
        try {
            binder.linkToDeath(next.death, 0);
            if (!binder.isBinderAlive()) {
                binder.unlinkToDeath(next.death, 0);
                result.putBoolean("subscribed", false);
                return result;
            }
            clearRadioSubscriber();
            radioSubscriber = next;
        } catch (RemoteException | RuntimeException unavailable) { /* Keep the last working endpoint. */ }
        result.putBoolean("subscribed", radioSubscriber == next); return result;
    }
    private void clearRadioSubscriber() {
        RadioSubscription previous = radioSubscriber; radioSubscriber = null;
        if (previous != null) try { previous.binder.unlinkToDeath(previous.death, 0); }
        catch (RuntimeException ignored) { /* An already-dead endpoint owns no further callback. */ }
    }
    private static final String[] RADIO_SNAPSHOT_FIELDS = {
            "signals", "signalTimes", "signalMeasurements", "signalDetails",
            "sampledSignals", "wifiAliases", "wifiScanWitness", "bleAliases", "completeScans", "location", "radioInProgress",
            "wifiInProgress", "cellInProgress", "wifiObservationState", "bleObservationState",
            "wifiEnabled", "bluetoothEnabled", "locationEnabled"};

    private static boolean sameRadioSnapshot(Bundle left, Bundle right) {
        for (String key : RADIO_SNAPSHOT_FIELDS)
            if (!sameRadioValue(left.get(key), right.get(key))) return false;
        return true;
    }
    private static boolean sameRadioValue(Object left, Object right) {
        if (left instanceof Bundle a && right instanceof Bundle b) {
            if (a.size() != b.size()) return false;
            for (String key : a.keySet()) {
                Object value = a.get(key);
                if ((value == null && !b.containsKey(key)) || !sameRadioValue(value, b.get(key))) return false;
            }
            return true;
        }
        if (left instanceof android.location.Location a && right instanceof android.location.Location b)
            return a.getElapsedRealtimeNanos() == b.getElapsedRealtimeNanos()
                && java.util.Objects.equals(a.getProvider(), b.getProvider())
                && a.hasAccuracy() == b.hasAccuracy() && a.isMock() == b.isMock()
                && a.getLatitude() == b.getLatitude() && a.getLongitude() == b.getLongitude()
                && a.getAccuracy() == b.getAccuracy();
        return java.util.Objects.equals(left, right);
    }
    private static final String[] COLLECTOR_DIAGNOSTIC_FIELDS = {
            "source", "collectorConnected", "collectorVersion", "collectorUid", "collectorPid", "collectorSession", "collectorStartedAt",
            "collectorPermissions", "collectorError", "wifiScanStatus", "wifiError", "wifiConnectionError", "wifiEnabled", "btError", "bluetoothEnabled",
            "locationEnabled", "locationError", "cellListener", "cellStatus", "cellCount", "cellReceived", "cellStale", "cellInvalid",
            "cellWeak", "cellUnsupported", "cellAge", "bleCoverage", "bleError", "scanStatus", "lastActiveStatus",
            "activeRequests", "passiveReads", "sensorCacheHits", "bleCacheHits", "scanStarts", "scanDurationMs", "scanFailures",
            "deferredBudget", "scanInProgress", "radioInProgress", "wifiInProgress", "cellInProgress", "cellPendingCount",
            "wifiObservationState", "wifiRequestState", "wifiRequestError", "wifiScheduling", "bleObservationState", "bleWindowCount", "wifiScanReceived", "wifiScanUsable",
            "wifiScanEligible", "wifiScanOmitted", "wifiFilteredStale", "wifiFilteredInvalid", "wifiFilteredWeak",
            "activeRequestedAt", "wifiRequestedAt", "bleStartedAt", "bleFirstResultAt", "cellRequestedAt", "bleLegacyOnly",
            "wifiBroadcastAt", "wifiReadAt", "wifiNativeNewestAt", "wifiResultsUpdated", "wifiRequestReason",
            "wifiPrewarmAllowed", "wifiPrewarmAt", "wifiPrewarms"};

    private static Bundle collectorDiagnostics(Bundle data) {
        Bundle result = new Bundle();
        for (String key : io.github.tinelese.nfccardcontrol.core.RadioAcquisition.WIFI_DIAGNOSTIC_LABELS.keySet()) {
            Object value = data.get(key);
            if (value instanceof String text && text.length() <= 256) result.putString(key, text);
            else if (value instanceof Long number) result.putLong(key, number);
            else if (value instanceof Integer number) result.putInt(key, number);
        }
        for (String key : COLLECTOR_DIAGNOSTIC_FIELDS) {
            Object value = data.get(key);
            if (value instanceof String text && text.length() <= 2048) result.putString(key, text);
            else if (value instanceof Long number) result.putLong(key, number);
            else if (value instanceof Integer number) result.putInt(key, number);
            else if (value instanceof Boolean flag) result.putBoolean(key, flag);
        }
        return result;
    }
    private static boolean validExecution(Bundle row) {
        if (row == null || row.size() != 8) return false;
        for (String key : java.util.List.of("aid", "id", "session", "source", "stage", "epoch"))
            if (!(row.get(key) instanceof String)) return false;
        if (!(row.get("at") instanceof Long) || !(row.get("sequence") instanceof Long)) return false;
        if (row.getString("id").isEmpty() || row.getString("epoch").isEmpty()) return false;
        try { Contract.normalizeAid(row.getString("aid")); return true; }
        catch (IllegalArgumentException invalid) { return false; }
    }
    @Override public boolean onCreate() {
        readerSubscriber = null;
        revokeReaderCandidate();
        revokeReaderFieldReplay();
        return true;
    }
    private static boolean acceptsCandidateSchema(Bundle request) {
        return request != null && request.get("candidateSchema") instanceof Integer schema && schema == CANDIDATE_SCHEMA;
    }
    private void revokeReaderCandidate() {
        readerCandidate = new Bundle();
        discoveryAt = heldHciAt = stalledAt = -1; heldHciAid = stalledAid = "";
        // Process-local monotonic time must never be restored across a device boot.
        readerCandidateCutoff = Math.max(readerCandidateCutoff, SystemClock.elapsedRealtime());
    }
    private void revokeReaderFieldReplay() {
        readerFieldState = new Bundle();
        readerFieldReplayCutoff = Math.max(readerFieldReplayCutoff, SystemClock.elapsedRealtime());
    }
    private Bundle readerSubscriptionState() {
        Bundle result = new Bundle(); result.putInt("candidateSchema", CANDIDATE_SCHEMA);
        long at = readerFieldState.getLong("at", -1), age = SystemClock.elapsedRealtime() - at;
        // A late subscriber may recover only a real, recent native field edge. The
        // original event time and generation remain authoritative; subscription is
        // neither a new contact nor a new measurement. Equal-clock boundaries are
        // deliberately not ordered by the arrival time of a later Binder call.
        if (readerSubscriber != null && readerLearningSchema == CANDIDATE_SCHEMA
                && !readerLearningEpoch.isEmpty()
                && readerFieldState.getString("session", "").startsWith(readerLearningEpoch + ":")
                && readerFieldState.get("readerLearningGeneration") instanceof Long generation
                && generation == learningGeneration() && at > readerFieldReplayCutoff
                && age >= 0 && age <= 3000
                && readerEnabled(getContext().getSharedPreferences("reader_config", 0)))
            result.putBundle("rfState", readerFieldState.deepCopy());
        return result;
    }
    /** Catalog changes revoke positive authority but retain the old-domain conflict fact. */
    private void revokeReaderCandidateForCatalog() {
        java.util.ArrayList<String> conflicts = readerCandidate.getStringArrayList("requestConflicts");
        if (conflicts == null || conflicts.size() < 2) { revokeReaderCandidate(); return; }
        Bundle retained = new Bundle();
        retained.putString("type", "CANDIDATE"); retained.putString("session", readerCandidate.getString("session", ""));
        retained.putString("value", ""); retained.putLong("at", readerCandidate.getLong("at", -1));
        retained.putLong("revision", readerCandidate.getLong("revision", -1));
        retained.putString("scene", readerCandidate.getString("scene", ""));
        retained.putString("measurement", readerCandidate.getString("measurement", ""));
        retained.putString("detail", "目录变化后保留原域已知协议竞争约束");
        retained.putBundle("matches", new Bundle()); retained.putBoolean("evidenceReady", false); retained.putBoolean("requestComplete", false);
        retained.putLong("requestQualifiedAt", -1); retained.putLong("requestObservedAt", -1); retained.putLong("requestEpoch", -1);
        retained.putStringArrayList("requestEligible", new java.util.ArrayList<>(readerCandidate.getStringArrayList("requestEligible")));
        retained.putStringArrayList("requestConflicts", new java.util.ArrayList<>(conflicts));
        retained.putLong("requestConflictAt", readerCandidate.getLong("requestConflictAt", -1));
        readerCandidate = retained;
        readerCandidateCutoff = Math.max(readerCandidateCutoff, SystemClock.elapsedRealtime());
    }
    @Override public Bundle call(String method, String arg, Bundle extras) {
        int caller = Binder.getCallingUid();
        boolean write = "shortcutWrite".equals(method);
        if (write || "shortcutConfig".equals(method)) {
            if (caller != Process.myUid() && (write || caller != Process.SYSTEM_UID))
                throw new SecurityException("shortcut access");
            long identity = Binder.clearCallingIdentity();
            try { return shortcutConfig(write, extras); }
            finally { Binder.restoreCallingIdentity(identity); }
        }
        return callLocked(method, extras, caller);
    }

    private Bundle shortcutConfig(boolean write, Bundle extras) {
        if (write && (extras == null || !(extras.get("enabled") instanceof Boolean)))
            return learningReply("INVALID", "");
        boolean enabled, changed = false;
        // Preference I/O may stall. Serialize readers and writers of this setting only.
        synchronized (shortcutPreferencesLock) {
            var prefs = getContext().getSharedPreferences("controller_ui", 0);
            enabled = ControllerPreferences.flag(prefs, "powerEntry", true);
            boolean requested = write ? extras.getBoolean("enabled") : enabled;
            if (requested != enabled) {
                boolean existed = prefs.contains("powerEntry"), committed;
                try { committed = prefs.edit().putBoolean("powerEntry", requested).commit(); }
                catch (RuntimeException failed) { committed = false; }
                if (!committed) {
                    // A failed commit can still publish the new value to this process.
                    try {
                        var rollback = prefs.edit();
                        if (existed) rollback.putBoolean("powerEntry", enabled);
                        else rollback.remove("powerEntry");
                        rollback.commit();
                    } catch (RuntimeException ignored) { }
                    return learningReply("SAVE_FAILED", "");
                }
                enabled = requested;
                changed = true;
            }
        }
        if (changed) getContext().getContentResolver().notifyChange(
                Uri.parse("content://" + AUTHORITY + "/shortcut"), null);
        Bundle config = new Bundle();
        config.putBoolean("enabled", enabled);
        synchronized (this) { config.putLong("diagnosticGeneration", diagnosticGeneration()); }
        return config;
    }

    private synchronized Bundle callLocked(String method, Bundle extras, int caller) {
        boolean system = caller == Process.SYSTEM_UID;
        if ("clearDiagnostics".equals(method)) {
            if (caller != Process.myUid() && !packageUid(caller, Contract.WALLET))
                throw new SecurityException("diagnostic history controller");
            long identity = Binder.clearCallingIdentity();
            try { return clearDiagnostics(); } finally { Binder.restoreCallingIdentity(identity); }
        }
        if ("shortcutStatus".equals(method)) {
            boolean own = caller == Process.myUid();
            if (!own && !system) throw new SecurityException("shortcut access");
            if (extras != null && !system) throw new SecurityException("shortcut writer");
            long identity = Binder.clearCallingIdentity();
            try {
                if (extras != null) {
                    Bundle incoming = new Bundle(extras);
                    if (currentDiagnostics(extras)) shortcutStatus = incoming;
                    else {
                        incoming.remove("routes"); incoming.remove("diagnosticGeneration"); shortcutStatus.putAll(incoming);
                    }
                }
                else if (own && shortcutStatus.isEmpty()) {
                    // The app process may have been recreated while the system hook stayed
                    // alive. Ask that existing observer for a fresh report only on demand.
                    // Never persist an old UP_TO_DATE status or introduce background polling.
                    long now = SystemClock.elapsedRealtime();
                    if (shortcutRefreshRequestedAt < 0 || now < shortcutRefreshRequestedAt
                            || now - shortcutRefreshRequestedAt >= 5000) {
                        shortcutRefreshRequestedAt = now;
                        getContext().getContentResolver().notifyChange(
                            Uri.parse("content://" + AUTHORITY + "/shortcut"), null);
                    }
                }
                return new Bundle(shortcutStatus);
            } finally { Binder.restoreCallingIdentity(identity); }
        }
        if ("readerSubscribe".equals(method)) {
            if (!packageUid(caller, Contract.WALLET)) throw new SecurityException("reader event subscriber");
            if (!acceptsCandidateSchema(extras)) {
                Bundle rejected = new Bundle(); rejected.putString("code", "INCOMPATIBLE_CANDIDATE_SCHEMA"); return rejected;
            }
            Object reply = extras.get("reply");
            if (reply != null && !(reply instanceof ResultReceiver)) {
                Bundle rejected = new Bundle(); rejected.putString("code", "INVALID_RECEIVER"); return rejected;
            }
            readerSubscriber = (ResultReceiver)reply;
            return readerSubscriptionState();
        }
        if ("radioSubscribe".equals(method) || "radioUnsubscribe".equals(method)) {
            if (!packageUid(caller, Contract.WALLET)) throw new SecurityException("radio event subscriber");
            if ("radioSubscribe".equals(method)) return subscribeRadio(extras);
            String token = extras == null ? "" : extras.getString("subscription", "");
            boolean removed = radioSubscriber != null && radioSubscriber.token.equals(token);
            if (removed) clearRadioSubscriber();
            Bundle result = new Bundle(); result.putBoolean("unsubscribed", removed); return result;
        }
        if ("readerExecution".equals(method)) {
            if (!packageUid(caller, Contract.WALLET)) throw new SecurityException("reader prediction writer");
            if (validExecution(extras)) {
                String aid = Contract.normalizeAid(extras.getString("aid"));
                long now = SystemClock.elapsedRealtime(), at = extras.getLong("at", -1);
                String id = extras.getString("id", ""), session = extras.getString("session", "");
                String source = extras.getString("source", ""), stage = extras.getString("stage", "");
                String epoch = extras.getString("epoch", ""); long sequence = extras.getLong("sequence", 0);
                long previous = readerExecutionState.getLong("executionAt", -1);
                if (previous < 0) readerExecutionOrderAt = -1; // Explicit reader clear also resets ordering state.
                boolean same = id.equals(readerExecutionState.getString("executionId", "")) && at == previous;
                same &= epoch.equals(readerExecutionState.getString("executionEpoch", "")) && sequence == readerExecutionState.getLong("executionSequence", 0);
                if (aid.isEmpty() || id.length() > 80 || session.length() > 120 || epoch.length() > 80 || sequence < 0
                    || at < 0 || at > now || stage.equals("started") && now - at > 30000
                    || !java.util.Set.of("prediction", "exploration", "manual").contains(source)
                    || !java.util.Set.of("started", "revoked").contains(stage)
                    || stage.equals("started") && (!id.isEmpty() && (id.equals(readerExecutionState.getString("executionId", ""))
                            || readerRevokedExecutions.contains(id))
                        || !newerReaderStamp(at, epoch, sequence, readerExecutionOrderAt,
                            readerExecutionState.getString("executionEpoch", ""), readerExecutionState.getLong("executionSequence", 0)))
                    || stage.equals("revoked") && (!same || !aid.equals(readerExecutionState.getString("executionAid"))
                        || !session.equals(readerExecutionState.getString("executionSession"))
                        || !source.equals(readerExecutionState.getString("executionSource")))) return new Bundle();
                if (stage.equals("revoked") && !id.isEmpty()) {
                    readerRevokedExecutions.add(id);
                    while (readerRevokedExecutions.size() > 32) readerRevokedExecutions.remove(readerRevokedExecutions.iterator().next());
                }
                readerExecutionOrderAt = Math.max(readerExecutionOrderAt, at);
                // Preserve the event clock across IPC; receipt time cannot establish a hardware boundary.
                readerExecutionState = new Bundle();
                readerExecutionState.putString("executionAid", aid); readerExecutionState.putLong("executionAt", at);
                readerExecutionState.putString("executionId", id); readerExecutionState.putString("executionSession", session);
                readerExecutionState.putString("executionSource", source); readerExecutionState.putString("executionStage", stage);
                readerExecutionState.putString("executionEpoch", epoch); readerExecutionState.putLong("executionSequence", sequence);
            }
            return new Bundle();
        }
        if ("readerVisit".equals(method)) {
            if (!packageUid(caller, Contract.WALLET)) throw new SecurityException("reader visit source writer");
            if (extras == null || extras.size() != 7) return new Bundle();
            String contact = extras.getString("contact", ""), aid = Contract.normalizeAid(extras.getString("aid"));
            String origin = extras.getString("origin", ""), episode = extras.getString("episode", ""), epoch = extras.getString("epoch", "");
            long at = extras.getLong("at", -1), sequence = extras.getLong("sequence", -1);
            if (contact.isEmpty() || contact.length() > 120 || aid.isEmpty() || episode.length() > 120 || epoch.isEmpty() || epoch.length() > 80
                || at < 0 || at > SystemClock.elapsedRealtime() || sequence < 0
                || !java.util.Set.of("PASSIVE", "MANUAL", "NATIVE_RESULT", "MODEL", "EXPLORATION", "UNATTRIBUTED").contains(origin)) return new Bundle();
            Bundle old = readerVisitSources.get(contact);
            if (readerVisitSources.isEmpty()) readerVisitOrderAt.clear();
            long orderAt = readerVisitOrderAt.getOrDefault(contact, old == null ? -1 : old.getLong("at"));
            boolean withdrawal = old != null && origin.equals("UNATTRIBUTED") && at == old.getLong("at")
                && epoch.equals(old.getString("epoch")) && sequence == old.getLong("sequence")
                && aid.equals(old.getString("aid")) && episode.equals(old.getString("episode"));
            if (old != null && !withdrawal && !newerReaderStamp(at, epoch, sequence, orderAt, old.getString("epoch"), old.getLong("sequence"))) {
                // An unordered same-time process change can withdraw permission, but
                // cannot replace the identity/clock or later restore a strong source.
                if (!epoch.equals(old.getString("epoch")) && at == orderAt) old.putString("origin", "UNATTRIBUTED");
                return new Bundle();
            }
            Bundle accepted = new Bundle(extras);
            readerVisitSources.remove(contact); readerVisitSources.put(contact, accepted);
            readerVisitOrderAt.put(contact, Math.max(orderAt, at));
            while (readerVisitSources.size() > 32) {
                String evicted = readerVisitSources.keySet().iterator().next(); readerVisitSources.remove(evicted); readerVisitOrderAt.remove(evicted);
            }
            return new Bundle();
        }
        if ("readerEvent".equals(method)) {
            if (!packageUid(caller, Contract.NFC)) throw new SecurityException("native event writer");
            // Candidate capability data must not share its list or score Bundle with
            // an in-process producer, a returned snapshot, or a subscriber callback.
            Bundle event = extras == null ? null : extras.deepCopy();
            boolean activePublisher = event != null && readerLearningSchema == CANDIDATE_SCHEMA
                && !readerLearningEpoch.isEmpty()
                && event.getString("session", "").startsWith(readerLearningEpoch + ":");
            if (activePublisher && validReaderEvent(event)) {
                if (event.containsKey("readerLearningGeneration")
                        && event.getLong("readerLearningGeneration") != learningGeneration()) return new Bundle();
                long age = SystemClock.elapsedRealtime() - event.getLong("at", -1);
                if (age >= 0 && age <= 3000) {
                    String type = event.getString("type", "");
                    long at = event.getLong("at", -1);
                    String contact = event.getString("session", "");
                    if (type.equals("RF_ON") || type.equals("RF_OFF")) {
                        if (at < readerFieldAt) return new Bundle();
                        // A delayed OFF from an earlier contact cannot close a newer
                        // contact, even if its arrival or claimed time is later.
                        if (type.equals("RF_OFF") && !readerContact.isEmpty() && !contact.equals(readerContact))
                            return new Bundle();
                        // At millisecond resolution an equal-time ON cannot prove
                        // that it follows an observed OFF. Keep the closed boundary.
                        if (at == readerFieldAt && type.equals("RF_ON") && readerFieldType.equals("RF_OFF"))
                            return new Bundle();
                        if (type.equals("RF_OFF") && readerFieldType.equals("RF_OFF")) return new Bundle();
                        if (type.equals("RF_ON") && readerFieldType.equals("RF_OFF")
                                && at-readerFieldAt >= io.github.tinelese.nfccardcontrol.core.TapExplorer.MIN_OFF_MS) {
                            discoveryAt = heldHciAt = stalledAt = -1;
                            heldHciAid = stalledAid = "";
                        }
                        readerFieldAt = at;
                        readerFieldType = type;
                        readerFieldState = new Bundle(event);
                        if (type.equals("RF_ON") && !contact.equals(readerContact)) {
                            readerContact = contact; readerContactAt = at; readerCandidate = new Bundle();
                            discoveryEventAt = -1;
                            discoveryAt = heldHciAt = stalledAt = -1; heldHciAid = stalledAid = "";
                        }
                        // Short controller field gaps suspend delivery, not the identity of the trial.
                    } else if (!readerContact.isEmpty() && (!contact.equals(readerContact) || at < readerContactAt)) return new Bundle();
                    if (type.equals("STALLED")) {
                        if (heldHciAt < readerContactAt || at <= heldHciAt || !heldHciAid.equals(event.getString("value"))) return new Bundle();
                        stalledAt=at; stalledAid=heldHciAid;
                    }
                    if (type.equals("DISCOVERY")) {
                        if (!contact.equals(readerContact) || at < readerFieldAt || at < discoveryEventAt) return new Bundle();
                        String discovery = event.getString("value");
                        if (!discovery.equals("end") && !"RF_ON".equals(readerFieldType)) return new Bundle();
                        discoveryEventAt = at;
                        boolean offered = !discovery.equals("end") && (heldHciAt < 0
                            || discovery.equals("repeat") && at > heldHciAt
                            || discovery.equals("stalled") && at>=stalledAt && stalledAt>heldHciAt
                                && stalledAid.equals(heldHciAid));
                        if (offered && discoveryAt < 0) discoveryEpoch++;
                        discoveryAt = offered ? at : -1;
                        event.putLong("discoveryEpoch", discoveryEpoch);
                    }
                    if (type.equals("HCI") && contact.equals(readerContact)) {
                        if (at < heldHciAt) return new Bundle();
                        discoveryAt = stalledAt = -1; stalledAid=""; heldHciAt = at; heldHciAid = event.getString("value");
                    }
                    if (type.equals("CANDIDATE")) {
                        boolean completeRequest = event.getBoolean("requestComplete");
                        boolean conflictingRequest = !event.getStringArrayList("requestConflicts").isEmpty();
                        if (completeRequest || conflictingRequest) {
                            var prefs = getContext().getSharedPreferences("reader_config", 0);
                            long requestAt = event.getLong(completeRequest ? "requestObservedAt" : "requestConflictAt");
                            if (!readerEnabled(prefs) || !prefs.contains("accessAids")
                                    // Equal millisecond timestamps cannot establish whether
                                    // RX preceded or followed a catalog/publisher boundary.
                                    || requestAt <= readerCandidateCutoff
                                    || !readerCatalog(prefs).equals(
                                        new java.util.HashSet<>(event.getStringArrayList("requestEligible")))) return new Bundle();
                        }
                        long revision = event.getLong("revision", -1), previous = readerCandidate.getLong("revision", -1);
                        if (revision < previous || revision == previous && at < readerCandidate.getLong("at", -1)) return new Bundle();
                        java.util.ArrayList<String> heldConflicts = readerCandidate.getStringArrayList("requestConflicts");
                        if (contact.equals(readerCandidate.getString("session", "")) && heldConflicts != null && !heldConflicts.isEmpty()) {
                            long heldAt = readerCandidate.getLong("requestConflictAt", -1);
                            if (conflictingRequest && event.getLong("requestConflictAt") < heldAt
                                    || completeRequest && event.getLong("requestObservedAt") <= heldAt) return new Bundle();
                            if (!conflictingRequest && !completeRequest && (!event.getString("value").isEmpty()
                                    || !event.getBundle("matches").isEmpty() || event.getBoolean("evidenceReady"))) return new Bundle();
                            if (revision == previous) {
                                if (!new java.util.HashSet<>(heldConflicts).equals(new java.util.HashSet<>(event.getStringArrayList("requestConflicts")))
                                        || event.getLong("requestConflictAt") != heldAt) return new Bundle();
                                Bundle heldScores = readerCandidate.getBundle("matches"), nextScores = event.getBundle("matches");
                                if (!heldScores.keySet().equals(nextScores.keySet())) return new Bundle();
                                for (String aid : heldScores.keySet()) if (!heldScores.get(aid).equals(nextScores.get(aid))) return new Bundle();
                            }
                            if (!conflictingRequest && !completeRequest) {
                                if (at < heldAt) return new Bundle();
                                // An empty snapshot withdraws positive authority. It cannot
                                // erase a known conflict or synthesize a newer RX measurement.
                                event.putStringArrayList("requestConflicts", new java.util.ArrayList<>(heldConflicts));
                                event.putLong("requestConflictAt", heldAt);
                                event.putStringArrayList("requestEligible", new java.util.ArrayList<>(readerCandidate.getStringArrayList("requestEligible")));
                            }
                        }
                        if (!event.getBundle("matches").isEmpty() || !event.getStringArrayList("requestConflicts").isEmpty()) {
                            discoveryAt = -1;
                            discoveryEventAt = Math.max(discoveryEventAt, at);
                        }
                        readerCandidate = event;
                    }
                    if (readerSubscriber != null) readerSubscriber.send(0,
                        type.equals("CANDIDATE") ? event.deepCopy() : new Bundle(event));
                }
            }
            return new Bundle();
        }
        if ("readerHeldFallback".equals(method)) {
            if (!packageUid(caller,Contract.WALLET)) throw new SecurityException("wallet fallback reader");
            Bundle result = new Bundle();
            if (acceptsCandidateSchema(extras) && readerLearningSchema == CANDIDATE_SCHEMA
                    && ("RF_ON".equals(readerFieldType) || "RF_OFF".equals(readerFieldType)
                        && SystemClock.elapsedRealtime()-readerFieldAt < io.github.tinelese.nfccardcontrol.core.TapExplorer.MIN_OFF_MS)
                    && readerContactAt > readerCandidateCutoff
                    && readerFieldState.getLong("readerLearningGeneration",-1) == learningGeneration()
                    && readerFieldState.getString("session","").equals(readerContact)
                    && readerEnabled(getContext().getSharedPreferences("reader_config", 0))) {
                result.putString("stalledAid",stalledAid); result.putLong("stalledAt",stalledAt);
                result.putString("session",readerContact); result.putLong("discoveryAt",discoveryAt);
                result.putLong("discoveryEpoch",discoveryEpoch);
                result.putBoolean("fieldOn","RF_ON".equals(readerFieldType)); result.putLong("fieldAt",readerFieldAt);
                result.putLong("hciAt",heldHciAt); result.putString("hciAid",heldHciAid);
                result.putInt("candidateSchema",CANDIDATE_SCHEMA);
                Bundle scores = readerCandidate.getBundle("matches");
                var conflicts = readerCandidate.getStringArrayList("requestConflicts");
                result.putBoolean("unmatched",(scores == null || scores.isEmpty()) && (conflicts == null || conflicts.isEmpty()));
            }
            return result;
        }
        if ("readerCandidateState".equals(method)) {
            if (!packageUid(caller, Contract.WALLET)) throw new SecurityException("reader candidate reader");
            if (!acceptsCandidateSchema(extras)) return new Bundle();
            Bundle state = readerCandidate.deepCopy();
            // Distinguish a valid empty state from an old provider that ignored
            // the schema request and returned an unversioned empty Bundle.
            state.putInt("candidateSchema", CANDIDATE_SCHEMA);
            return state;
        }
        if ("readerLearningSubmit".equals(method) || "readerLearningResult".equals(method)) {
            if (!packageUid(caller, Contract.WALLET)) throw new SecurityException("reader learning controller");
            long token = Binder.clearCallingIdentity();
            try {
                expireLearningControls();
                return method.equals("readerLearningSubmit") ? submitLearningControl(extras) : readLearningResult(extras);
            } finally { Binder.restoreCallingIdentity(token); }
        }
        if ("readerLearningControlResult".equals(method)) {
            if (!packageUid(caller, Contract.NFC)) throw new SecurityException("reader learning result writer");
            long token = Binder.clearCallingIdentity();
            try { return receiveLearningResult(extras); } finally { Binder.restoreCallingIdentity(token); }
        }
        if ("readerClearResult".equals(method)) {
            if (!packageUid(caller, Contract.NFC)) throw new SecurityException("reader clear result writer");
            long token = Binder.clearCallingIdentity();
            try { return receiveReaderClearResult(extras); } finally { Binder.restoreCallingIdentity(token); }
        }
        if ("readerInit".equals(method)) {
            if (!packageUid(caller, Contract.NFC)) throw new SecurityException("reader learning publisher");
            return initializeReaderPublisher(extras);
        }
        if ("readerConfigWrite".equals(method)) {
            if (!packageUid(caller, Contract.WALLET)) throw new SecurityException("reader config writer");
            long token=Binder.clearCallingIdentity();
            try {
                var prefs = getContext().getSharedPreferences("reader_config", 0);
                java.util.Set<String> aids = null;
                if (extras != null && extras.containsKey("accessAids")) {
                    if (!(extras.get("accessAids") instanceof java.util.ArrayList<?> values) || values.size() > 120)
                        return learningReply("INVALID", "");
                    aids = new java.util.HashSet<>();
                    for (Object value : values) {
                        if (!(value instanceof String aid)) return learningReply("INVALID", "");
                        try { if (!aid.equals(Contract.normalizeAid(aid)) || !aids.add(aid)) return learningReply("INVALID", ""); }
                        catch (IllegalArgumentException invalidAid) { return learningReply("INVALID", ""); }
                    }
                }
                if (extras == null || !(extras.get("enabled") instanceof Boolean enabled)) return learningReply("INVALID", "");
                boolean wasEnabled, repair = false;
                try { wasEnabled = prefs.getBoolean("enabled", false); }
                catch (ClassCastException malformed) { wasEnabled = false; repair = true; }
                boolean inventoryChanged = false;
                if (aids != null) {
                    try { inventoryChanged = !aids.equals(prefs.getStringSet("accessAids", null)); }
                    catch (ClassCastException malformed) { inventoryChanged = true; }
                }
                boolean publish = repair || enabled != wasEnabled || prefs.contains("prewarmUndelivered");
                if (!repair && enabled == wasEnabled && !inventoryChanged) {
                    if (publish) publishPrewarm(prefs, enabled);
                    return new Bundle();
                }
                var editor = prefs.edit().putBoolean("enabled", enabled);
                // A reader can be idle throughout an OFF/ON interval. Preserve the
                // interruption independently of the latest value and learned-memory generation.
                if (repair || wasEnabled && !enabled)
                    editor.putLong("pauseRevision", nextPause(pauseRevision(prefs)))
                        .putLong("pausedAt", SystemClock.elapsedRealtime());
                if (aids != null) editor.putStringSet("accessAids", aids);
                editor.apply();
                if (inventoryChanged) revokeReaderCandidateForCatalog();
                if (repair || wasEnabled && !enabled) revokeReaderCandidate();
                if (repair || inventoryChanged || wasEnabled != enabled) revokeReaderFieldReplay();
                // Send both edges independently of merged data requests. Preparation still
                // requires an authenticated data endpoint; unchanged config does no radio work.
                if (publish) publishPrewarm(prefs, enabled);
            }
            finally { Binder.restoreCallingIdentity(token); }
            return new Bundle();
        }
        if ("readerReject".equals(method)) {
            if (!packageUid(caller, Contract.WALLET)) throw new SecurityException("reader correction writer");
            if (extras != null) {
                String aid = extras.getString("aid", "");
                if (!aid.isEmpty() && aid.length() <= 64) {
                    Bundle b = new Bundle(); b.putString("aid", aid); b.putLong("at", SystemClock.elapsedRealtime());
                    b.putString("id", java.util.UUID.randomUUID().toString());
                    b.putString("session", extras.getString("session", ""));
                    b.putString("cause", "retry".equals(extras.getString("cause")) ? "retry" : "correction");
                    Object reference = extras.get("referenceId");
                    if (!"retry".equals(b.getString("cause")) && reference instanceof String id && !id.isEmpty() && id.length() <= 120)
                        b.putString("referenceId", id);
                    readerRejections.addLast(b); while (readerRejections.size() > 16) readerRejections.removeFirst();
                }
            }
            return new Bundle();
        }
        if ("readerClear".equals(method)) {
            if(caller!=Process.myUid() && !packageUid(caller, Contract.WALLET))throw new SecurityException("reader clear");
            long token=Binder.clearCallingIdentity();
            try {
                return clearReader(extras);
            }
            finally{Binder.restoreCallingIdentity(token);}
        }
        if ("readerEnabled".equals(method)) {
            if (!packageUid(caller, Contract.NFC)) throw new SecurityException("reader switch reader");
            long token = Binder.clearCallingIdentity();
            try {
                Bundle state = new Bundle();
                state.putBoolean("enabled", readerEnabled(getContext().getSharedPreferences("reader_config", 0)));
                return state;
            } finally { Binder.restoreCallingIdentity(token); }
        }
        if ("readerConfig".equals(method)) {
            if (!packageUid(caller, Contract.NFC)) throw new SecurityException("reader config reader");
            long token = Binder.clearCallingIdentity();
            try {
                expireLearningControls();
                Object stored = extras == null ? null : extras.get("readerStoredGeneration");
                boolean validStoredGeneration = extras != null && (!extras.containsKey("readerStoredGeneration")
                    || stored instanceof Long value && value >= 0 && value < Long.MAX_VALUE);
                boolean owner = validStoredGeneration && acceptsCandidateSchema(extras) && initLearningPublisher(extras);
                if (owner && stored instanceof Long nativeGeneration) {
                    if (nativeGeneration > learningGeneration()) {
                        // The module's storage may have been replaced while NFC's
                        // private storage survived. Advance beyond both stores and
                        // require a real native clear before accepting old contents.
                        Bundle recovery = new Bundle(); recovery.putLong("generation", nativeGeneration + 1);
                        owner = "OK".equals(clearReader(recovery, true).getString("code"));
                    }
                }
                if (owner) readerLearningSchema = CANDIDATE_SCHEMA;
                Bundle config = new Bundle(readerExecutionState); var prefs = getContext().getSharedPreferences("reader_config", 0);
                config.putLong("diagnosticGeneration", diagnosticGeneration());
                config.putBoolean("enabled", (extras == null || owner) && readerEnabled(prefs));
                config.putLong("generation", learningGeneration()); putReaderClearState(config);
                putPauseBoundary(prefs,config);
                config.putStringArrayList("accessAids", new java.util.ArrayList<>(readerCatalog(prefs)));
                config.putParcelableArrayList("rejections", new java.util.ArrayList<>(readerRejections));
                config.putParcelableArrayList("visitSources", new java.util.ArrayList<>(readerVisitSources.values()));
                config.putBoolean("readerLearningAccepted", owner);
                if (owner) {
                    config.putInt("candidateSchema", CANDIDATE_SCHEMA);
                    config.putString("readerLearningEpoch", readerLearningEpoch);
                    config.putLong("readerLearningStarted", readerLearningStarted);
                }
                config.putLong("readerLearningKnownRevision", owner ? readerLearningKnownRevision : -1);
                java.util.ArrayList<Bundle> controls = new java.util.ArrayList<>();
                if (owner) for (var pending : readerLearningControls.values()) controls.add(new Bundle(pending.command()));
                config.putParcelableArrayList("readerLearningControls", controls); return config;
            } finally { Binder.restoreCallingIdentity(token); }
        }
        if ("readerStatus".equals(method)) {
            if (!packageUid(caller, Contract.NFC)) throw new SecurityException("reader status writer");
            long token = Binder.clearCallingIdentity();
            try { return receiveReaderStatus(extras); } finally { Binder.restoreCallingIdentity(token); }
        }
        if (caller != Process.myUid() && !packageUid(caller, Contract.WALLET)) throw new SecurityException("sensor reader");
        if ("contactWindow".equals(method)) {
            if (extras == null || !(extras.get("from") instanceof Long from)
                    || !(extras.get("hci") instanceof Long hci) || !(extras.get("through") instanceof Long through)) return new Bundle();
            return history.contactWindow(from, hci, through, SystemClock.elapsedRealtime());
        }
        if ("before".equals(method) || "causalBefore".equals(method)) {
            long cutoff = extras == null ? -1 : extras.getLong("cutoff", -1);
            return "causalBefore".equals(method) ? history.causalBefore(cutoff, SystemClock.elapsedRealtime())
                : history.before(cutoff, SystemClock.elapsedRealtime());
        }
        if (!java.util.Set.of("peek", "request", "clear").contains(method)) throw new IllegalArgumentException("Unknown sensor method");
        long identity = Binder.clearCallingIdentity();
        try {
            if ("clear".equals(method)) { latest = new Bundle(); handshake = new Bundle(); history.clear(SystemClock.elapsedRealtime()); responseGeneration = ++requestGeneration; clearGeneration++; requestWindow.clear(); clearRadioSubscriber(); }
            boolean active = extras != null && extras.getBoolean("scan");
            long issuedAt = SystemClock.elapsedRealtime();
            boolean send = "request".equals(method) && requestWindow.shouldSend(issuedAt, active);
            if ("request".equals(method) && !send) requestsMerged++;
            if (send || "clear".equals(method)) {
                Intent request = new Intent(REQUEST).setPackage(Contract.SYSTEM_CONTEXT_PACKAGE).addFlags(Intent.FLAG_RECEIVER_FOREGROUND | Intent.FLAG_RECEIVER_REGISTERED_ONLY);
                boolean scan = active;
                request.putExtra("scan", scan);
                request.putExtra("wifiPrewarmRevision", nextWifiPrewarmRevision());
                
                request.putExtra("clear", "clear".equals(method));
                if (send) {
                    final long generation = ++requestGeneration, epoch = clearGeneration;
                    final var used = new java.util.concurrent.atomic.AtomicBoolean();
                    final var failed = new java.util.concurrent.atomic.AtomicBoolean();
                    request.putExtra("budgetProtocol", 2);
                    request.putExtra("wifiPrewarmAllowed", readerEnabled(getContext().getSharedPreferences("reader_config", 0)));
                    if (scan) request.putExtra("budget", IpcReceivers.transport(new ResultReceiver(null) {
                        @Override protected void onReceiveResult(int code, Bundle data) { grantBudget(epoch, issuedAt, used, data); }
                    }));
                    request.putExtra("reply", IpcReceivers.transport(new ResultReceiver(null) {
                        @Override protected void onReceiveResult(int code, Bundle data) {
                            receive(generation, data, failed);
                        }
                    }));
                    // A failed dispatch must not consume a merge window or disconnect
                    // the old receiver. Never reuse a generation given to a transport.
                    try { getContext().sendBroadcast(request); }
                    catch (RuntimeException error) {
                        failed.set(true); used.set(true);
                        throw error;
                    }
                    requestWindow.send(issuedAt, active);
                    requestsSent++;
                    lastRequestAt = issuedAt;
                    if (responseGeneration < generation) handshake = new Bundle();
                } else getContext().sendBroadcast(request);
            }
            long age = SystemClock.elapsedRealtime() - latest.getLong("at", -90001);
            boolean fresh = age >= 0 && age <= 90000;
            Bundle result = fresh ? new Bundle(latest) : new Bundle();
            if (handshake != latest) result.putAll(handshake);
            else if (!fresh) {
                handshake = collectorDiagnostics(latest);
                result.putAll(handshake);
            }
            result.putAll(readerStatus);
            result.putLong("diagnosticGeneration", diagnosticGeneration());
            putReaderClearState(result);
            result.putLong("requestedAt", lastRequestAt);
            result.putLong("requestsSent", requestsSent); result.putLong("requestsMerged", requestsMerged);
            result.putLong("budgetCallbacks", budgetCallbacks); result.putLong("budgetReplies", budgetReplies);
            if (!handshake.getBoolean("collectorConnected")) result.putBoolean("collectorConnected", false);
            SharedPreferences budget = getContext().getSharedPreferences("scan_budget", 0);
            result.putInt("scanCount", scanCount(budget, System.currentTimeMillis() / 86400000));
            return result;
        } finally { Binder.restoreCallingIdentity(identity); }
    }
    private long learningGeneration() {
        if (readerDurableGeneration < 0) readerDurableGeneration = getContext().getSharedPreferences("reader_config", 0).getLong("generation", 0);
        return readerDurableGeneration;
    }
    private void putReaderClearState(Bundle target) {
        long generation = learningGeneration(); boolean pending = generation > 0 && readerClearConfirmedGeneration < generation;
        target.putLong("readerGeneration", generation); target.putLong("readerClearGeneration", generation);
        target.putBoolean("readerClearPending", pending);
        target.putString("readerClearCode", pending ? readerClearFailure.isEmpty() ? "PENDING" : "SAVE_FAILED" : "OK");
        target.putString("readerClearReason", pending ? readerClearFailure : "");
    }
    private Bundle clearReader(Bundle request) {
        return clearReader(request, false);
    }
    private Bundle clearReader(Bundle request, boolean recoveringNativeStore) {
        long current = learningGeneration(); long target = current == Long.MAX_VALUE ? current : current + 1;
        boolean explicit = request != null && !request.isEmpty();
        if (explicit) {
            if (request.size() != 1 || !(request.get("generation") instanceof Long value) || value < 0)
                return clearReceipt("INVALID", current, "清空目标代次无效");
            target = value;
        }
        if ((!recoveringNativeStore && target > current && target - current != 1) || current == Long.MAX_VALUE && !explicit)
            return clearReceipt("INVALID", current, "清空目标代次必须连续");
        if (target > current) {
            SharedPreferences prefs = getContext().getSharedPreferences("reader_config", 0);
            boolean existed = prefs.contains("generation"), committed;
            try { committed = prefs.edit().putLong("generation", target).commit(); }
            catch (RuntimeException failure) { committed = false; }
            if (!committed) {
                // Android may update its process cache before commit reports failure.
                // Restore that cache and keep the last confirmed generation authoritative.
                try {
                    SharedPreferences.Editor rollback = prefs.edit();
                    if (existed) rollback.putLong("generation", current); else rollback.remove("generation");
                    rollback.commit();
                } catch (RuntimeException ignored) {}
                return clearReceipt("SAVE_FAILED", current, "清空请求未能持久保存，请重试");
            }
            readerDurableGeneration = target; readerClearFailure = "";
            // Version-refusal diagnostics contain no learned contents and stay useful
            // while the unavailable native owner cannot consume this clear request.
            if (readerStatus.containsKey("readerLearningGeneration")) readerStatus = new Bundle();
            readerLearningKnownRevision = -1;
            readerRejections.clear(); readerExecutionState = new Bundle(); revokeReaderCandidate(); readerVisitSources.clear();
            revokeReaderFieldReplay();
            clearLearningControls();
        }
        if (readerClearConfirmedGeneration < learningGeneration()) notifyLearningChange();
        return clearReceipt("OK", learningGeneration(), "清空请求已持久保存");
    }
    private Bundle clearReceipt(String code, long generation, String reason) {
        Bundle result = new Bundle(); result.putString("code", code); result.putLong("generation", generation);
        result.putString("reason", reason); putReaderClearState(result); return result;
    }
    private Bundle receiveReaderClearResult(Bundle result) {
        long generation = learningGeneration();
        if (!learningPublisher(result) || !(result.get("generation") instanceof Long target) || target != generation)
            return clearReceipt("STALE", generation, "原生清空回执不属于当前代次");
        String code = learningText(result, "code", 16, false), reason = learningText(result, "reason", 240, true);
        if (code == null || reason == null || !java.util.Set.of("OK", "SAVE_FAILED").contains(code))
            return clearReceipt("INVALID", generation, "原生清空回执无效");
        if (code.equals("OK")) { readerClearConfirmedGeneration = generation; readerClearFailure = ""; }
        else if (readerClearConfirmedGeneration < generation) readerClearFailure = reason;
        return clearReceipt("OK", generation, "已记录原生清空结果");
    }
    private static Bundle learningReply(String code, String id) {
        Bundle reply = new Bundle(); reply.putString("code", code); reply.putString("controlId", id); return reply;
    }
    private static String learningText(Bundle data, String name, int maximum, boolean empty) {
        Object value = data == null ? null : data.get(name);
        return value instanceof String text && text.length() <= maximum && (empty || !text.isEmpty()) ? text : null;
    }
    private void notifyLearningChange() {
        getContext().getContentResolver().notifyChange(Uri.parse("content://" + AUTHORITY + "/reader-learning"), null);
    }
    private static final java.util.Set<String> READER_DIAGNOSTICS_FIELDS = java.util.Set.of(
        "readerVersion", "readerResult", "readerInit", "readerFeature", "readerHooks");
    private Bundle initializeReaderPublisher(Bundle data) {
        java.util.Set<String> fields = new java.util.HashSet<>(java.util.List.of("readerLearningEpoch", "readerLearningStarted"));
        boolean diagnostics = data != null && data.containsKey("readerInit");
        if (diagnostics) fields.addAll(READER_DIAGNOSTICS_FIELDS);
        boolean declaredSchema = data != null && data.containsKey("candidateSchema");
        if (declaredSchema) fields.add("candidateSchema");
        if (!diagnostics && !declaredSchema) return learningReply("INVALID", "");
        if (data == null || !data.keySet().equals(fields)) return learningReply("INVALID", "");
        if (declaredSchema && !acceptsCandidateSchema(data)) return learningReply("INVALID", "");
        if (diagnostics) for (String field : READER_DIAGNOSTICS_FIELDS)
            if (learningText(data, field, 512, true) == null) return learningReply("INVALID", "");
        if (!initLearningPublisher(data)) return learningReply("STALE", "");
        if (diagnostics) {
            // A refused host version can describe its state without publishing empty
            // history or falsely confirming that a pending clear reached native storage.
            readerStatus = new Bundle(); readerLearningKnownRevision = -1;
            for (String field : READER_DIAGNOSTICS_FIELDS) readerStatus.putString(field, data.getString(field));
            readerStatus.putLong("readerAt", SystemClock.elapsedRealtime());
        }
        Bundle answer = learningReply("OK", "");
        answer.putLong("readerLearningKnownRevision", readerLearningKnownRevision); return answer;
    }
    /** Epochs are created by the NFC runtime, and ordered by their elapsedRealtimeNanos start. */
    private boolean initLearningPublisher(Bundle data) {
        String epoch = learningText(data, "readerLearningEpoch", 80, false);
        if (epoch == null || !(data.get("readerLearningStarted") instanceof Long started)
                || started < 0 || started > SystemClock.elapsedRealtimeNanos()) return false;
        if (epoch.equals(readerLearningEpoch)) return started == readerLearningStarted;
        if (started <= readerLearningStarted) return false;
        readerLearningEpoch = epoch; readerLearningStarted = started;
        // A new publisher epoch must complete the current-schema handshake before
        // any RF/HCI/CANDIDATE event is accepted. A diagnostic/legacy readerInit
        // therefore cannot inherit the previous publisher's authorization.
        readerLearningSchema = -1;
        revokeReaderCandidate();
        revokeReaderFieldReplay();
        readerContact = ""; readerContactAt = -1; readerFieldAt = -1; readerFieldType = "";
        readerLearningKnownRevision = -1; readerStatus = new Bundle(); return true;
    }
    private boolean learningPublisher(Bundle data) {
        return readerLearningSchema == CANDIDATE_SCHEMA && acceptsCandidateSchema(data) && !readerLearningEpoch.isEmpty()
            && readerLearningEpoch.equals(data.get("readerLearningEpoch"))
            && data.get("readerLearningStarted") instanceof Long started && started == readerLearningStarted;
    }
    private Bundle submitLearningControl(Bundle input) {
        java.util.Set<String> fields = java.util.Set.of("recordId", "aid", "contact", "action", "expectedRevision", "generation", "reply");
        if (input == null || input.keySet().stream().anyMatch(key -> !fields.contains(key))) return learningReply("INVALID", "");
        String id = learningText(input, "recordId", 160, false), aid = learningText(input, "aid", 64, false);
        String contact = learningText(input, "contact", 120, false), action = learningText(input, "action", 16, false);
        if (id == null || aid == null || contact == null || action == null
                || !java.util.Set.of("revoke", "restore", "detail").contains(action)
                || !(input.get("expectedRevision") instanceof Long revision) || revision <= 0
                || !(input.get("generation") instanceof Long generation) || generation < 0
                || input.containsKey("reply") && !(input.get("reply") instanceof ResultReceiver)) return learningReply("INVALID", "");
        try { if (!Contract.normalizeAid(aid).equals(aid)) return learningReply("INVALID", ""); }
        catch (IllegalArgumentException invalid) { return learningReply("INVALID", ""); }
        if (generation != learningGeneration()) return learningReply("STALE_GENERATION", "");
        if (readerLearningControls.size() >= LEARNING_CONTROLS) return learningReply("BUSY", "");
        String control = java.util.UUID.randomUUID().toString(); long expires = SystemClock.elapsedRealtime() + LEARNING_CONTROL_MS;
        Bundle command = new Bundle(); command.putString("controlId", control); command.putString("recordId", id);
        command.putString("aid", aid); command.putString("contact", contact); command.putString("action", action);
        command.putLong("expectedRevision", revision); command.putLong("generation", generation); command.putLong("expiresAt", expires);
        ResultReceiver receiver = input.getParcelable("reply", ResultReceiver.class);
        readerLearningControls.put(control, new LearningControl(command, receiver));
        scheduleLearningExpiry(); notifyLearningChange();
        Bundle reply = learningReply("QUEUED", control); reply.putLong("expiresAt", expires); reply.putLong("generation", generation); return reply;
    }
    private Bundle readLearningResult(Bundle input) {
        String id = learningText(input, "controlId", 80, false);
        if (id == null || input.size() != 1) return learningReply("MISSING", "");
        Bundle result = readerLearningResults.get(id);
        if (result != null) return new Bundle(result);
        var pending = readerLearningControls.get(id);
        Bundle reply = learningReply(pending == null ? "MISSING" : "PENDING", id);
        if (pending != null) reply.putLong("expiresAt", pending.command().getLong("expiresAt"));
        return reply;
    }
    private void completeLearningControl(String id, Bundle result) {
        var pending = readerLearningControls.remove(id); if (pending == null) return;
        Bundle completed = new Bundle(result); completed.putString("code", "RESULT"); completed.putString("controlId", id);
        readerLearningResults.put(id, completed);
        while (readerLearningResults.size() > LEARNING_CONTROLS)
            readerLearningResults.remove(readerLearningResults.keySet().iterator().next());
        if (pending.reply() != null) {
            try { pending.reply().send(0, new Bundle(completed)); } catch (RuntimeException unavailable) { /* The bounded result cache remains readable. */ }
        }
    }
    private static Bundle endedLearningControl(LearningControl pending, String outcome, String reason) {
        Bundle result = new Bundle(pending.command()); result.remove("expectedRevision"); result.remove("expiresAt");
        result.putBoolean("success", false); result.putString("outcome", outcome); result.putString("status", "");
        result.putString("reason", reason); result.putLong("revision", -1); return result;
    }
    private void expireLearningControls() {
        if (readerLearningControls.isEmpty()) return;
        long now = SystemClock.elapsedRealtime();
        // All controls have the same lifetime and are inserted in elapsed-clock order.
        while (!readerLearningControls.isEmpty()) {
            var entry = readerLearningControls.entrySet().iterator().next();
            if (now < entry.getValue().command().getLong("expiresAt")) break;
            completeLearningControl(entry.getKey(), endedLearningControl(entry.getValue(), "expired", "请求已过期，请刷新记录状态"));
        }
        scheduleLearningExpiry();
    }
    private void scheduleLearningExpiry() {
        long first = readerLearningControls.isEmpty() ? -1
                : readerLearningControls.values().iterator().next().command().getLong("expiresAt");
        long when = first < 0 ? -1 : SystemClock.uptimeMillis() + Math.max(0, first - SystemClock.elapsedRealtime());
        if (learningExpiryTask != null && first == learningExpiryElapsed && learningExpiryUptime <= when) return;
        if (learningExpiryTask != null) { learningControlHandler.removeCallbacks(learningExpiryTask); learningExpiryTask = null; }
        if (first < 0) return;
        learningExpiryElapsed = first;
        learningExpiryUptime = when;
        learningExpiryTask = new Runnable() {
            @Override public void run() {
                synchronized (EnvironmentProvider.this) {
                    if (learningExpiryTask != this) return;
                    learningExpiryTask = null;
                    expireLearningControls();
                }
            }
        };
        if (!learningControlHandler.postAtTime(learningExpiryTask, when)) learningExpiryTask = null;
    }
    private void clearLearningControls() {
        if (learningExpiryTask != null) { learningControlHandler.removeCallbacks(learningExpiryTask); learningExpiryTask = null; }
        var pending = new java.util.ArrayList<>(readerLearningControls.values());
        readerLearningControls.clear(); readerLearningResults.clear();
        for (var control : pending) if (control.reply() != null) {
            Bundle result = endedLearningControl(control, "cleared", "学习记录已清空，本次请求已取消"); result.putString("code", "RESULT");
            try { control.reply().send(0, result); } catch (RuntimeException ignored) {}
        }
    }
    private Bundle receiveLearningResult(Bundle result) {
        if (!learningPublisher(result)) return learningReply("STALE", "");
        String id = learningText(result, "controlId", 80, false);
        var pending = id == null ? null : readerLearningControls.get(id);
        if (pending == null) return learningReply("MISSING", id == null ? "" : id);
        Bundle command = pending.command();
        if (SystemClock.elapsedRealtime() >= command.getLong("expiresAt")) {
            expireLearningControls();
            return learningReply("MISSING", id);
        }
        for (String field : java.util.List.of("recordId", "aid", "contact", "action", "generation"))
            if (!command.get(field).equals(result.get(field))) return learningReply("INVALID", id);
        if (command.getLong("generation") != learningGeneration()) return learningReply("STALE_GENERATION", id);
        String outcome = learningText(result, "outcome", 16, false), status = learningText(result, "status", 16, true);
        String reason = learningText(result, "reason", 240, true);
        if (outcome == null || status == null || reason == null || !(result.get("revision") instanceof Long revision)
                || revision < -1 || !(result.get("success") instanceof Boolean success)
                || !java.util.Set.of("revoked", "restored", "conflict", "stale", "missing", "invalid", "expired", "detail").contains(outcome)
                || !java.util.Set.of("", "active", "withdrawn", "quarantined").contains(status)
                || success != java.util.Set.of("revoked", "restored", "detail").contains(outcome)) return learningReply("INVALID", id);
        if (outcome.equals("revoked") && (!command.getString("action").equals("revoke") || !status.equals("withdrawn") || revision <= 0)
                || outcome.equals("restored") && (!command.getString("action").equals("restore") || !status.equals("active") || revision <= 0)
                || outcome.equals("conflict") && (!command.getString("action").equals("restore") || !status.equals("quarantined") || revision <= 0)
                || outcome.equals("detail") && (!command.getString("action").equals("detail") || !validLearningRow(result, true)
                    || !command.getString("recordId").equals(result.getString("id")))) return learningReply("INVALID", id);
        if (java.util.Set.of("revoked", "restored", "conflict").contains(outcome) && revision <= command.getLong("expectedRevision")
                || outcome.equals("detail") && revision != command.getLong("expectedRevision")) return learningReply("INVALID", id);
        java.util.Set<String> allowed = new java.util.HashSet<>(java.util.List.of("controlId", "recordId", "aid", "contact", "action", "generation",
            "success", "outcome", "status", "reason", "revision", "readerLearningEpoch", "readerLearningStarted", "candidateSchema"));
        if (outcome.equals("detail")) allowed.addAll(LEARNING_ROW_FIELDS);
        if (outcome.equals("detail") || outcome.equals("conflict")) {
            allowed.add("conflicts"); allowed.add("conflictsComplete");
            if ((result.containsKey("conflicts") || result.containsKey("conflictsComplete") || status.equals("quarantined"))
                    && !validLearningConflicts(result)) return learningReply("INVALID", id);
        }
        if (result.keySet().stream().anyMatch(key -> !allowed.contains(key))) return learningReply("INVALID", id);
        completeLearningControl(id, result); scheduleLearningExpiry(); return learningReply("OK", id);
    }
    private static final java.util.Set<String> LEARNING_ROW_FIELDS = java.util.Set.of("id", "aid", "contact", "collection", "wall", "lastSeen",
        "status", "reason", "revision", "source", "settled", "trialEligible", "eventCount", "eventsTruncated", "protocolEvents", "technologies", "commands", "intervals");
    private static boolean validLearningRow(Bundle row, boolean detail) {
        if (row == null || !row.keySet().containsAll(LEARNING_ROW_FIELDS)) return false;
        if (!detail && row.keySet().stream().anyMatch(key -> !LEARNING_ROW_FIELDS.contains(key)
                && !key.equals("conflicts") && !key.equals("conflictsComplete"))) return false;
        if ((row.containsKey("conflicts") || row.containsKey("conflictsComplete")) && !validLearningConflicts(row)) return false;
        if (learningText(row, "id", 160, false) == null || learningText(row, "aid", 64, false) == null
                || learningText(row, "contact", 120, false) == null || learningText(row, "reason", 240, true) == null
                || learningText(row, "protocolEvents", detail ? 7000 : 800, true) == null
                || learningText(row, "technologies", detail ? 1000 : 80, true) == null
                || learningText(row, "commands", detail ? 2000 : 160, true) == null
                || learningText(row, "intervals", detail ? 2000 : 120, true) == null
                || !(row.get("collection") instanceof String collection) || !java.util.Set.of("profiles", "observedProfiles").contains(collection)
                || !(row.get("status") instanceof String status) || !java.util.Set.of("active", "withdrawn", "quarantined").contains(status)
                || !(row.get("source") instanceof String source) || !java.util.Set.of("PASSIVE", "MANUAL", "NATIVE_RESULT", "MODEL", "EXPLORATION", "UNATTRIBUTED").contains(source)
                || !(row.get("wall") instanceof Long wall) || wall <= 0
                || !(row.get("lastSeen") instanceof Long seen) || seen < wall
                || !(row.get("revision") instanceof Long revision) || revision <= 0
                || !(row.get("eventCount") instanceof Integer count) || count < 1 || count > 60
                || !(row.get("eventsTruncated") instanceof Boolean) || !(row.get("settled") instanceof Boolean)
                || !(row.get("trialEligible") instanceof Boolean)) return false;
        if (row.getBoolean("trialEligible") && (row.getBoolean("settled") || !collection.equals("observedProfiles"))
                || row.getBoolean("settled") && (!collection.equals("profiles")
                    || !java.util.Set.of("PASSIVE", "MANUAL", "NATIVE_RESULT").contains(source))) return false;
        try { return Contract.normalizeAid(row.getString("aid")).equals(row.getString("aid")); }
        catch (IllegalArgumentException invalid) { return false; }
    }
    private static boolean validLearningConflicts(Bundle data) {
        if (!(data.get("conflicts") instanceof java.util.ArrayList<?> rows) || rows.size() > 32
                || !(data.get("conflictsComplete") instanceof Boolean)) return false;
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (Object item : rows) {
            if (!(item instanceof Bundle row) || !row.keySet().equals(java.util.Set.of("id", "aid", "reason"))
                    || learningText(row, "id", 160, false) == null || learningText(row, "aid", 64, false) == null
                    || learningText(row, "reason", 240, false) == null || !ids.add(row.getString("id"))
                    || row.getString("aid").equals(data.getString("aid"))) return false;
            try { if (!Contract.normalizeAid(row.getString("aid")).equals(row.getString("aid"))) return false; }
            catch (IllegalArgumentException invalid) { return false; }
        }
        return true;
    }
    private Bundle receiveReaderStatus(Bundle data) {
        if (!learningPublisher(data) || !(data.get("readerLearningGeneration") instanceof Long generation)
                || generation != learningGeneration() || !(data.get("readerLearningRevision") instanceof Long revision)
                || revision < 0 || revision < readerLearningKnownRevision) return learningReply("STALE", "");
        java.util.ArrayList<Bundle> rows = null;
        if (data.containsKey("readerLearningRows")) {
            Object raw = data.get("readerLearningRows");
            if (!(raw instanceof java.util.ArrayList<?> items) || items.size() > 240) return learningReply("INVALID", "");
            rows = new java.util.ArrayList<>(); java.util.Set<String> ids = new java.util.HashSet<>();
            for (Object item : items) {
                if (!(item instanceof Bundle row) || !validLearningRow(row, false) || row.getLong("revision") > revision
                        || !ids.add(row.getString("id"))) return learningReply("INVALID", "");
                rows.add(new Bundle(row));
            }
        } else if (revision != readerLearningKnownRevision) return learningReply("MISSING_ROWS", "");
        if (rows != null && revision == readerLearningKnownRevision && !sameLearningRows(rows)) return learningReply("STALE", "");
        Bundle incoming = new Bundle(data);
        if (!currentDiagnostics(data)) { incoming.remove("readerTrace"); incoming.remove("diagnosticGeneration"); }
        readerStatus.putAll(incoming);
        if (rows != null) readerStatus.putParcelableArrayList("readerLearningRows", rows);
        readerStatus.putLong("readerAt", SystemClock.elapsedRealtime()); readerLearningKnownRevision = revision;
        if (generation > 0) { readerClearConfirmedGeneration = generation; readerClearFailure = ""; }
        Bundle reply = learningReply("OK", ""); reply.putLong("readerLearningKnownRevision", revision); return reply;
    }
    private boolean sameLearningRows(java.util.ArrayList<Bundle> incoming) {
        java.util.ArrayList<Bundle> known = readerStatus.getParcelableArrayList("readerLearningRows");
        if (known == null || known.size() != incoming.size()) return false;
        java.util.Map<String,Bundle> previous = new java.util.HashMap<>();
        for (Bundle row : known) previous.put(row.getString("id"), row);
        for (Bundle row : incoming) {
            Bundle old = previous.get(row.getString("id"));
            if (old == null) return false;
            for (String field : LEARNING_ROW_FIELDS) if (!java.util.Objects.equals(old.get(field), row.get(field))) return false;
        }
        return true;
    }
    private boolean packageUid(int caller, String name) {
        try { return caller == getContext().getPackageManager().getPackageUid(name, 0); }
        catch (android.content.pm.PackageManager.NameNotFoundException missing) { return false; }
    }
    private static final java.util.Set<String> READER_EVENT_FIELDS=java.util.Set.of("type","session","value","at","revision");
    private static final java.util.Set<String> HCI_EVENT_FIELDS=java.util.Set.of("type","session","value","at","revision","fingerprint");
    private static final java.util.Set<String> HCI_REFERENCE_FIELDS=java.util.Set.of("type","session","value","at","revision","fingerprint",
        "readerReference","readerReferenceAt","readerMeasurement");
    private static final java.util.Set<String> CANDIDATE_FIELDS=java.util.Set.of("type","session","value","at","revision",
        "scene","measurement","matches","detail","evidenceReady","requestComplete",
        "requestQualifiedAt","requestObservedAt","requestEpoch","requestEligible","requestConflicts","requestConflictAt");
    private static java.util.Set<String> candidateAids(Object raw) {
        if (!(raw instanceof java.util.ArrayList<?> values) || values.size() > 16) return null;
        java.util.Set<String> unique = new java.util.HashSet<>();
        for (Object value : values) {
            if (!(value instanceof String aid)) return null;
            try { if (!aid.equals(Contract.normalizeAid(aid)) || !unique.add(aid)) return null; }
            catch (IllegalArgumentException invalidAid) { return null; }
        }
        return unique;
    }
    private static boolean validReaderEvent(Bundle event) {
        if (event == null || !(event.get("type") instanceof String type)) return false;
        java.util.Set<String> keys=switch(type) {
            case "RF_ON","RF_OFF","SCENE","DISCOVERY","STALLED" -> READER_EVENT_FIELDS;
            case "HCI" -> event.containsKey("readerReference") || event.containsKey("readerReferenceAt") || event.containsKey("readerMeasurement")
                ? HCI_REFERENCE_FIELDS : HCI_EVENT_FIELDS;
            case "CANDIDATE" -> CANDIDATE_FIELDS;
            default -> java.util.Set.of();
        };
        if (type.equals("HCI") || type.equals("CANDIDATE") || event.containsKey("readerLearningGeneration")) {
            keys = new java.util.HashSet<>(keys); keys.add("readerLearningGeneration");
            if (!(event.get("readerLearningGeneration") instanceof Long generation) || generation < 0) return false;
        }
        if (!event.keySet().equals(keys)) return false;
        if (!(event.get("at") instanceof Long at) || at < 0 || !(event.get("revision") instanceof Long revision) || revision < 0) return false;
        for (String key : java.util.List.of("session", "value"))
            if (!(event.get(key) instanceof String text) || text.length()>120) return false;
        if (event.getString("session").isEmpty()) return false;
        if (type.equals("STALLED") && (!event.containsKey("readerLearningGeneration") || event.getString("value").isEmpty())) return false;
        if (type.equals("DISCOVERY") && (!event.containsKey("readerLearningGeneration")
                || !java.util.Set.of("open","repeat","stalled","end").contains(event.getString("value")))) return false;
        if (type.equals("HCI") && !(event.get("fingerprint") instanceof String)) return false;
        if (type.equals("CANDIDATE")) {
            for (String key:java.util.List.of("scene","measurement","detail"))
                if (!(event.get(key) instanceof String text) || text.length()>(key.equals("detail")?600:120)) return false;
            if (!(event.get("matches") instanceof Bundle) || !(event.get("evidenceReady") instanceof Boolean)
                    || !(event.get("requestComplete") instanceof Boolean)) return false;
            if (!(event.get("requestQualifiedAt") instanceof Long qualified)
                    || !(event.get("requestObservedAt") instanceof Long observed)
                    || !(event.get("requestEpoch") instanceof Long epoch)
                    || !(event.get("requestConflictAt") instanceof Long conflictAt)) return false;
            java.util.Set<String> eligible = candidateAids(event.get("requestEligible"));
            java.util.Set<String> conflicts = candidateAids(event.get("requestConflicts"));
            if (eligible == null || conflicts == null || conflicts.isEmpty() && conflictAt != -1) return false;
            if (event.getBoolean("requestComplete")) {
                if (qualified < 0 || observed < qualified || observed > at || at - observed > 1500 || epoch < 0
                        || !conflicts.isEmpty()
                        || event.getBundle("matches").size() != 1 || event.getString("value").isEmpty()
                        || !event.getBundle("matches").containsKey(event.getString("value"))
                        || !eligible.contains(event.getString("value"))) return false;
            } else {
                if (qualified != -1 || observed != -1 || epoch != -1) return false;
                if (conflicts.isEmpty()) {
                    if (!eligible.isEmpty()) return false;
                } else if (conflicts.size() < 2 || !eligible.containsAll(conflicts) || conflictAt < 0 || conflictAt > at
                        || !event.getString("value").isEmpty() || event.getBoolean("evidenceReady")) return false;
            }
        }
        String fingerprint = event.getString("fingerprint", "");
        if (!fingerprint.isEmpty() && !io.github.tinelese.nfccardcontrol.core.HciFingerprint.valid(fingerprint)) return false;
        boolean reference = event.containsKey("readerReference"), referenceAt = event.containsKey("readerReferenceAt"), measurement = event.containsKey("readerMeasurement");
        if (reference || referenceAt || measurement) {
            if (!"HCI".equals(event.getString("type")) || !reference || !referenceAt || !measurement
                    || !(event.get("readerReference") instanceof String id) || id.isEmpty() || id.length() > 120
                    || !(event.get("readerMeasurement") instanceof String batch) || batch.isEmpty() || batch.length() > 120
                    || !(event.get("readerReferenceAt") instanceof Long observed)) return false;
            long hci = event.getLong("at", -1);
            if (observed < 0 || observed > hci || hci - observed > 3000) return false;
        }
        Bundle matches = event.getBundle("matches");
        if (matches != null) {
            if (matches.size() > 16) return false;
            for (String aid : matches.keySet())
                if (aid.isEmpty() || aid.length() > 64 || !(matches.get(aid) instanceof Integer score) || score < 0 || score > 100) return false;
        }
        return true;
    }
    private static int scanCount(SharedPreferences prefs, long day) {
        try {
            return prefs.getLong("day", -1) == day ? Math.max(0, prefs.getInt("count", 0)) : 0;
        } catch (ClassCastException invalidCounter) {
            return 0; // Only the next real grant rewrites malformed diagnostic values.
        }
    }
    private Bundle allocateScan() {
        SharedPreferences prefs = getContext().getSharedPreferences("scan_budget", 0);
        long day = System.currentTimeMillis() / 86400000;
        int count = scanCount(prefs, day);
        // Diagnostic accounting only. A previous request, battery level or daily
        // total cannot disable a new scene.
        if (count < Integer.MAX_VALUE) {
            count++;
            prefs.edit().putLong("day", day).putInt("count", count).apply();
        }
        Bundle b = new Bundle(); b.putBoolean("allowed", true); b.putInt("count", count); return b;
    }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri u, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
}
