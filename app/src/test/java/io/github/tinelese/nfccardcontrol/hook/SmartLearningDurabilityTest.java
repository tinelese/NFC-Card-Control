package io.github.tinelese.nfccardcontrol.hook;

import static org.junit.Assert.*;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.*;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowSystemClock;

/** Coordinator RPCs and durable native history survive failed writes and a lost wallet reply. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class SmartLearningDurabilityTest {
    private static final String A = "0102030405", B = "0102030406";
    private Context context;
    private SharedPreferences stored;
    private SmartCoordinator smart;
    private SmartEngine engine;
    private DailyLearning daily;
    private ObservationLedger ledger;
    private SelectionCalibration calibration;
    private long nextTap;

    public static class Broker extends ContentProvider {
        static Bundle state;
        static boolean failClear;
        static List<Long> clearRequests;
        @Override public boolean onCreate() { return true; }
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if (method.equals("readerClear")) {
                clearRequests.add(extras.getLong("generation"));
                if (failClear) throw new IllegalStateException("Reader IPC unavailable");
                Bundle accepted = new Bundle(); accepted.putString("code", "OK"); return accepted;
            }
            return new Bundle(state);
        }
        @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) { return null; }
        @Override public String getType(Uri uri) { return null; }
        @Override public Uri insert(Uri uri, ContentValues values) { return null; }
        @Override public int delete(Uri uri, String selection, String[] args) { return 0; }
        @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
    }

    @Before public void setup() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(20));
        context = RuntimeEnvironment.getApplication();
        stored = context.getSharedPreferences("learning-durability", 0);
        assertTrue(stored.edit().clear().putString("salt", android.util.Base64.encodeToString(new byte[32], 2)).commit());
        assertTrue(context.getSharedPreferences("nfc_probe_reader_v1", 0).edit().clear().commit());
        Broker.state = new Bundle(); Broker.state.putLong("readerLearningGeneration", 0); Broker.state.putLong("readerGeneration", 0);
        Broker.failClear = false; Broker.clearRequests = new ArrayList<>();
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
        openWallet(false);
    }

    private void openWallet(boolean load) throws Exception {
        smart = new WalletRuntime(getClass().getClassLoader()).smart;
        set(smart, "context", context); set(smart, "prefs", stored); set(smart, "salt", new byte[32]);
        set(smart, "worker", new Handler(Looper.getMainLooper())); set(smart, "enabled", true);
        set(smart, "cards", List.of(new SmartEngine.Card(A, "北门", true, ""), new SmartEngine.Card(B, "另一张", true, "")));
        engine = (SmartEngine)get(smart, "engine"); daily = (DailyLearning)get(smart, "daily");
        ledger = (ObservationLedger)get(smart, "observations"); calibration = (SelectionCalibration)get(smart, "calibration");
        if (load) call(smart, "load", new Class<?>[0]);
    }

    private static Object get(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(target);
    }
    private static void set(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name); field.setAccessible(true); field.set(target, value);
    }
    private static Object call(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        Method method = target.getClass().getDeclaredMethod(name, types); method.setAccessible(true); return method.invoke(target, args);
    }
    private void save() throws Exception { assertEquals(Boolean.TRUE, call(smart, "save", new Class<?>[0])); }
    @Test public void unknownOrMissingFormatPreservesAllLearningPreferences() throws Exception {
        for (String payload : java.util.Arrays.asList(null, "{}", "{\"s\":[]}", "{\"version\":\"2\"}",
                "{\"version\":0}", "{\"version\":-1}", "{\"version\":" + (LearningPersistence.VERSION + 1) + "}",
                "{\"version\":11,\"version\":2}", "{\"version\":2} trailing")) {
            assertTrue(stored.edit().putString("model", payload).putLong("learning_generation", 7)
                    .putString("calibration_v2", "preserve").putString(SelectionSourceStore.KEY, "preserve").commit());
            Map<String, ?> before = stored.getAll();
            openWallet(true);
            assertTrue((Boolean)get(smart, "modelReadBlocked"));
            assertEquals(Boolean.FALSE, call(smart, "save", new Class<?>[0]));
            assertEquals(before, stored.getAll());
        }
    }
    @Test public void failedFormatResetCannotLeakIntoLaterPreferenceWrite() throws Exception {
        String legacy = "{\"version\":2}";
        assertTrue(stored.edit().remove("salt").putString("model", legacy).putString(SelectionSourceStore.KEY, legacy)
                .putLong("learning_generation", 5).putString("calibration_v2", "previous").commit());
        Map<String, ?> before = stored.getAll();
        CachedPreferences probe = new CachedPreferences(stored);
        probe.failureKey = "learning_generation"; set(smart, "prefs", probe);
        call(smart, "load", new Class<?>[0]);
        assertTrue((Boolean)get(smart, "modelReadBlocked"));
        assertNotNull(probe.failedCache);
        assertNotEquals(before, probe.failedCache);
        assertEquals(before, probe.getAll());
        assertTrue(probe.edit().putBoolean("unrelated", true).commit());
        Map<String, Object> after = new HashMap<>(stored.getAll());
        assertEquals(true, after.remove("unrelated")); assertEquals(before, after);
    }
    private Bundle readGroup(String group) {
        Bundle request = new Bundle(); request.putString("kind", "group"); request.putString("id", group);
        return smart.learningRead(request);
    }
    private Bundle revoke(ObservationLedger.Visit visit) {
        Bundle request = new Bundle(); request.putString("id", LearningBrowserModel.observationId(visit));
        request.putString("action", "revoke"); request.putLong("revision", ledger.find(visit.recordId()).revision());
        return smart.learningAction(request);
    }
    private ObservationLedger.Visit add(String suffix, String aid, String reference) {
        long now = SystemClock.elapsedRealtime(), wall = System.currentTimeMillis(); String feature = "w:" + suffix;
        var frame = new SmartEngine.Frame(Map.of(feature, -50), Set.of(), now, 9, Map.of(feature, now));
        var identity = new EvidenceIdentity("contact-" + suffix, "visit-" + suffix, "scan-" + suffix, "",
            EvidenceIdentity.Origin.PASSIVE, Map.of(feature, "measurement-" + suffix));
        if (!reference.isEmpty()) identity = identity.withReaderReference(reference);
        var visit = ledger.record("row-" + suffix, aid, frame, wall, false, false, identity, Map.of());
        assertNotNull("The fixture must establish valid authority before recording a reference", visit);
        engine.learn(aid, frame, wall, true, false, false, identity);
        daily.tentative.add(new DailyLearning.Observation(aid, frame, wall, false, identity));
        return visit;
    }
    private void addCalibration(String contact) {
        long wall = System.currentTimeMillis() - 1000;
        var candidates = List.of(
            new SelectionCalibration.Candidate(A, new SelectionCalibration.Features(new double[]{0, 0, 0, 0, 0, 0}, 1), 70, true),
            new SelectionCalibration.Candidate(B, new SelectionCalibration.Features(new double[]{1, 0, 0, 0, 0, 0}, 1), 70, true));
        var example = new SelectionCalibration.FrozenExample(contact, "context-" + contact, "cal-visit-" + contact,
            "cal-scan-" + contact, A, SelectionCalibration.Action.hold(A), 15, wall, wall - 100, true, candidates);
        assertTrue(calibration.offer(example));
        assertTrue(calibration.feedback(contact, A, SelectionCalibration.FeedbackSource.MANUAL_CORRECTION,
            wall + 10, example.visitId()).accepted());
    }
    private static long feedbackCount(SelectionCalibration value) {
        return value.snapshot().contexts().stream().mapToLong(row -> row.feedbacks().size()).sum();
    }

    /** The native control commits successfully; deliberately omit its wallet action callback. */
    @SuppressWarnings("unchecked")
    private Bundle committedNativeWithdrawal(String contact) throws Exception {
        ReaderRuntime reader = new ReaderRuntime(getClass().getClassLoader()); set(reader, "context", context);
        call(reader, "load", new Class<?>[0]);
        long wall = System.currentTimeMillis() - 1000;
        var profile = new ReaderProfileMatcher.Profile(A, List.of(
            new ReaderProfileMatcher.Event(103, 9, 1000, 0x52),
            new ReaderProfileMatcher.Event(103, 9, 21000, 0x16027)), true, wall, contact, EvidenceIdentity.Origin.MANUAL);
        ((List<ReaderProfileMatcher.Profile>)get(reader, "profiles")).add(profile);
        call(reader, "save", new Class<?>[]{boolean.class}, true);
        ReaderLearningHistory history = (ReaderLearningHistory)get(reader, "learningHistory");
        ReaderLearningHistory.Row row = history.get(ReaderLearningHistory.id("profiles", profile));
        assertNotNull(row);
        Bundle command = new Bundle(); command.putString("controlId", "durability-revoke");
        command.putString("recordId", row.id()); command.putString("aid", A); command.putString("contact", contact);
        command.putString("action", "revoke"); command.putLong("expectedRevision", row.revision());
        command.putLong("generation", 0); command.putLong("expiresAt", SystemClock.elapsedRealtime() + 15000);
        Bundle result = (Bundle)call(reader, "learningControl", new Class<?>[]{Bundle.class}, command);
        assertTrue(result.getBoolean("success")); assertEquals("revoked", result.getString("outcome"));
        // Reopen the native owner too, so the exposed row must have survived persistence.
        ReaderRuntime reopened = new ReaderRuntime(getClass().getClassLoader()); set(reopened, "context", context);
        call(reopened, "load", new Class<?>[0]);
        ArrayList<Bundle> rows = (ArrayList<Bundle>)call(reopened, "learningRows", new Class<?>[0]);
        assertEquals(1, rows.size()); assertEquals("withdrawn", rows.get(0).getString("status"));
        return rows.get(0);
    }
    private Bundle nativeParent(String aid, String contact, long revision) throws Exception {
        var profile = new ReaderProfileMatcher.Profile(aid, List.of(
            new ReaderProfileMatcher.Event(103, 9, 1000, 0x52),
            new ReaderProfileMatcher.Event(103, 9, 21000, 0x16027)), true,
            System.currentTimeMillis() - 1000, contact, EvidenceIdentity.Origin.MANUAL);
        var row = new ReaderLearningHistory.Row(ReaderLearningHistory.id("profiles", profile), "profiles", profile,
            "active", "", revision, "", "");
        return (Bundle)call(new ReaderRuntime(getClass().getClassLoader()), "learningRow",
            new Class<?>[]{ReaderLearningHistory.Row.class, int.class}, row, 8);
    }
    private void authorizeReferenceFixtures() throws Exception {
        // Derived rows require the same complete, current publisher authority as production.
        publishRows(nativeParent(A, "reader-root", 1), nativeParent(B, "reader-other", 1));
        call(smart, "refreshProtocolHistory", new Class<?>[0]);
    }
    private void publishRows(Bundle... rows) {
        Broker.state.putInt("readerMemorySchema", ReaderRuntime.MEMORY_SCHEMA);
        Broker.state.putString("readerLearningEpoch", "durability-native-publisher");
        Broker.state.putLong("readerLearningStarted", java.util.concurrent.TimeUnit.SECONDS.toNanos(1));
        Broker.state.putParcelableArrayList("readerLearningRows", new ArrayList<>(List.of(rows)));
        Broker.state.putLong("readerLearningRevision", Arrays.stream(rows).mapToLong(row -> row.getLong("revision")).max().orElse(0));
    }

    @Test public void committedNativeRevokeRecoversAfterLostWalletReplyAndRestart() throws Exception {
        authorizeReferenceFixtures();
        var derived = add("derived", A, "reader-root"); var unrelated = add("unrelated", B, "reader-other");
        addCalibration("reader-root"); save();
        Bundle withdrawn = committedNativeWithdrawal("reader-root");
        assertEquals(2, engine.samples.size()); // No wallet callback was delivered.
        Bundle survivingParent = nativeParent(B, "reader-other", withdrawn.getLong("revision"));
        publishRows(withdrawn, survivingParent); openWallet(true);
        Bundle response = readGroup("radio"); assertEquals("OK", response.getString("code"));
        assertEquals(1, engine.samples.size()); assertEquals(B, engine.samples.get(0).aid());
        assertFalse(ledger.find(derived.recordId()).isActive()); assertTrue(ledger.find(unrelated.recordId()).isActive());
        assertTrue(daily.tentative.stream().noneMatch(row -> row.identity().referenceId().equals("reader-root")));
        assertEquals(0, feedbackCount(calibration));
        var durable = LearningPersistence.readDetailed(stored.getString("model", "")).data();
        assertEquals(1, durable.samples().size());
        assertFalse(durable.visits().stream().filter(row -> row.recordId().equals(derived.recordId())).findFirst().orElseThrow().isActive());
        CommitProbe probe = new CommitProbe(stored); set(smart, "prefs", probe.preferences);
        assertEquals("OK", readGroup("radio").getString("code"));
        assertTrue("Re-reading the same withdrawal must not write another snapshot", probe.commits.isEmpty());
    }

    @Test public void liveRefreshWithdrawsDerivedEvidenceButMalformedHistoryCannot() throws Exception {
        authorizeReferenceFixtures();
        var derived = add("live", A, "reader-root"); addCalibration("reader-root"); save();
        Bundle withdrawn = committedNativeWithdrawal("reader-root");
        Bundle malformed = new Bundle(withdrawn); malformed.remove("revision"); publishRows(malformed);
        assertEquals("OK", readGroup("radio").getString("code"));
        assertTrue(ledger.find(derived.recordId()).isActive()); assertEquals(1, engine.samples.size());
        assertEquals(1, feedbackCount(calibration));
        publishRows(withdrawn); assertEquals("OK", readGroup("radio").getString("code"));
        assertTrue(engine.samples.isEmpty()); assertTrue(daily.tentative.isEmpty());
        assertFalse(ledger.find(derived.recordId()).isActive()); assertEquals(0, feedbackCount(calibration));
    }

    @Test public void revokeCommitsModelAndCalibrationTogether() throws Exception {
        var visit = add("atomic", A, ""); addCalibration(visit.identity().contactId()); save();
        CommitProbe probe = new CommitProbe(stored); set(smart, "prefs", probe.preferences);
        assertEquals("OK", revoke(visit).getString("code"));
        assertEquals(1, probe.commits.size());
        assertTrue(probe.commits.get(0).containsAll(Set.of("model", "calibration_v2")));
        assertTrue(LearningPersistence.readDetailed(stored.getString("model", "")).data().samples().isEmpty());
        SelectionCalibration restored = new SelectionCalibration();
        CalibrationPersistence.restore(restored, stored.getString("calibration_v2", "")); assertEquals(0, feedbackCount(restored));
    }

    @Test public void failedCombinedCommitReturnsSaveFailedAndRetainsBothDurableSnapshots() throws Exception {
        var visit = add("fault", A, ""); addCalibration(visit.identity().contactId()); save();
        String modelBefore = stored.getString("model", ""), calibrationBefore = stored.getString("calibration_v2", "");
        CommitProbe probe = new CommitProbe(stored); probe.failCalibration = true; set(smart, "prefs", probe.preferences);
        assertEquals("SAVE_FAILED", revoke(visit).getString("code"));
        assertEquals(1, probe.commits.size());
        assertTrue(probe.commits.get(0).containsAll(Set.of("model", "calibration_v2")));
        assertEquals(modelBefore, stored.getString("model", ""));
        assertEquals(calibrationBefore, stored.getString("calibration_v2", ""));
        probe.failCalibration = false; save();
        openWallet(true); assertFalse(ledger.find(visit.recordId()).isActive()); assertEquals(0, feedbackCount(calibration));
    }

    @Test public void modelSerializationFailureCannotCommitTheCalibrationHalf() throws Exception {
        var visit = add("serialization", A, ""); addCalibration(visit.identity().contactId()); save();
        String modelBefore = stored.getString("model", ""), calibrationBefore = stored.getString("calibration_v2", "");
        // The mutable engine list can contain a damaged row; the persistence codec must reject its invalid time.
        engine.samples.add(new SmartEngine.Sample(B, Map.of("w:broken", -50), 9, -1));
        CommitProbe probe = new CommitProbe(stored); set(smart, "prefs", probe.preferences);
        assertEquals("SAVE_FAILED", revoke(visit).getString("code"));
        assertTrue("Both serializations must finish before opening a durable commit", probe.commits.isEmpty());
        assertEquals(modelBefore, stored.getString("model", "")); assertEquals(calibrationBefore, stored.getString("calibration_v2", ""));
    }

    @Test public void readerClearFailureRemainsPendingAcrossRestartAndCannotResurrectOldProtocols() throws Exception {
        add("before-clear", A, ""); save(); publishRows(committedNativeWithdrawal("old-reader"));
        assertEquals(1, readGroup("protocol").getInt("total"));
        long before = readGroup("radio").getLong("learningGeneration"); Broker.failClear = true;
        Bundle result = smart.clearLearningResult(); assertEquals("PENDING", result.getString("code"));
        assertTrue(engine.samples.isEmpty()); assertTrue(ledger.visits.isEmpty());
        assertEquals(before + 1, stored.getLong("learning_generation", -1));
        assertEquals(1, stored.getLong("reader_clear_target", -1)); assertEquals(1, stored.getLong("reader_min_generation", -1));
        assertEquals(0, readGroup("protocol").getInt("total"));
        openWallet(true);
        assertEquals(0, readGroup("protocol").getInt("total")); assertEquals(0, readGroup("radio").getInt("total"));
        assertEquals("PENDING", smart.clearLearningResult().getString("code"));
        assertEquals("A retry must resume the original clear generation", before + 1, stored.getLong("learning_generation", -1));
        assertFalse(Broker.clearRequests.isEmpty()); assertTrue(Broker.clearRequests.stream().allMatch(target -> target == 1));
        Broker.failClear = false;
        assertEquals("Provider receipt alone is not a native clear result", "PENDING", smart.clearLearningResult().getString("code"));
        Broker.state.putBoolean("readerClearPending", false); Broker.state.putString("readerClearCode", "OK");
        Broker.state.putLong("readerClearGeneration", 1);
        assertEquals("OK", smart.clearLearningResult().getString("code"));
        assertFalse(stored.contains("reader_clear_target"));
        assertEquals("A delayed old-generation row stays hidden after clear completion", 0, readGroup("protocol").getInt("total"));
    }

    @Test public void recoveryReceiptAdvancesMinimumGenerationBeyondTheOriginalClearTarget() throws Exception {
        assertEquals("PENDING", smart.clearLearningResult().getString("code"));
        Broker.state.putBoolean("readerClearPending", false);
        Broker.state.putString("readerClearCode", "OK");
        Broker.state.putLong("readerClearGeneration", 8);
        assertEquals("OK", smart.clearLearningResult().getString("code"));
        assertEquals(8, stored.getLong("reader_min_generation", -1));
        assertEquals(8L, get(smart, "minimumReaderGeneration"));
    }
    @Test public void failedLocalClearCommitLeavesLearningIntactAndDoesNotSubmitNativeClear() throws Exception {
        var visit = add("clear-fault", A, ""); addCalibration(visit.identity().contactId()); save();
        String modelBefore = stored.getString("model", ""), calibrationBefore = stored.getString("calibration_v2", "");
        long generationBefore = stored.getLong("learning_generation", 0);
        CachedPreferences probe = new CachedPreferences(stored); set(smart, "prefs", probe);
        assertEquals("SAVE_FAILED", smart.clearLearningResult().getString("code"));
        assertNotNull("The failed commit must first expose the attempted clear in the preference cache", probe.failedCache);
        assertEquals(1L, probe.failedCache.get("reader_clear_target")); assertEquals(1L, probe.failedCache.get("reader_min_generation"));
        assertEquals(generationBefore + 1, probe.failedCache.get("learning_generation"));
        assertTrue(LearningPersistence.readDetailed((String)probe.failedCache.get("model")).data().samples().isEmpty());
        assertEquals("The failed write must leave the durable model unchanged", modelBefore, probe.diskAtFailure.get("model"));
        assertFalse(probe.diskAtFailure.containsKey("reader_clear_target"));
        assertEquals(1, engine.samples.size()); assertTrue(ledger.find(visit.recordId()).isActive()); assertEquals(1, feedbackCount(calibration));
        assertEquals("Rollback must repair the process cache, not just leave disk intact", modelBefore, probe.getString("model", ""));
        assertEquals(calibrationBefore, probe.getString("calibration_v2", ""));
        assertEquals(generationBefore, probe.getLong("learning_generation", 0));
        assertFalse(probe.contains("reader_clear_target")); assertFalse(probe.contains("reader_min_generation"));
        assertEquals(modelBefore, stored.getString("model", "")); assertEquals(calibrationBefore, stored.getString("calibration_v2", ""));
        assertEquals(generationBefore, stored.getLong("learning_generation", 0)); assertFalse(stored.contains("reader_clear_target"));
        assertTrue(Broker.clearRequests.isEmpty());
        assertTrue(probe.commits.get(0).containsAll(Set.of("model", "calibration_v2", "learning_generation", "reader_clear_target", "reader_min_generation")));
        // A later ordinary save writes the complete cached preference map, including any leaked clear markers.
        var later = add("after-clear-fault", B, ""); save();
        assertFalse(stored.contains("reader_clear_target")); assertFalse(stored.contains("reader_min_generation"));
        assertEquals(generationBefore, stored.getLong("learning_generation", 0));
        openWallet(true);
        assertTrue(ledger.find(visit.recordId()).isActive()); assertTrue(ledger.find(later.recordId()).isActive());
        assertEquals(2, engine.samples.size()); assertEquals(1, feedbackCount(calibration));
        assertEquals(-1L, get(smart, "pendingReaderClear")); assertEquals(-1L, get(smart, "minimumReaderGeneration"));
        assertTrue("Restart must not issue a native clear for a failed local transaction", Broker.clearRequests.isEmpty());
    }

    @Test public void pendingClearBlocksCandidatesAndCompletedClearAcceptsOnlyTheNewGeneration() throws Exception {
        Set<String> eligible = Set.of(A, B); long now = SystemClock.elapsedRealtime();
        set(smart, "accessAids", eligible); set(smart, "nativeSessionKey", "clear-same-contact");
        set(smart, "tapSerial", 1L); set(smart, "tapStarted", now); set(smart, "rfActive", true);
        ReaderCandidates candidates = (ReaderCandidates)get(smart, "readerCandidates");
        // Positive control: this contact, revision and packet shape can enter the candidate cache.
        smart.nativeEvent(candidate(A, 0, 1)); assertEquals(Map.of(A, 99), candidates.snapshot(eligible, now));
        set(smart, "rfActive", false);
        assertEquals("PENDING", smart.clearLearningResult().getString("code"));
        assertTrue("Starting clear must discard candidates admitted before its boundary", candidates.snapshot(eligible, now).isEmpty());
        long target = stored.getLong("reader_clear_target", -1); assertEquals(1, target);
        set(smart, "rfActive", true);
        smart.nativeEvent(candidate(A, target - 1, 2));
        assertTrue(candidates.snapshot(eligible, now).isEmpty());
        smart.nativeEvent(candidate(B, target, 3));
        assertTrue("Even a new-generation candidate is blocked until native clear is confirmed", candidates.snapshot(eligible, now).isEmpty());
        Broker.state.putBoolean("readerClearPending", false); Broker.state.putString("readerClearCode", "OK");
        Broker.state.putLong("readerClearGeneration", target); Broker.state.putLong("readerLearningGeneration", target);
        set(smart, "rfActive", false); assertEquals("OK", smart.clearLearningResult().getString("code"));
        set(smart, "rfActive", true);
        smart.nativeEvent(candidate(A, target - 1, 4));
        assertTrue("A delayed packet from the same contact must still obey the clear generation", candidates.snapshot(eligible, now).isEmpty());
        smart.nativeEvent(candidate(B, target, 5));
        assertEquals(Map.of(B, 99), candidates.snapshot(eligible, now));
        // Deliberately inspect synchronous ingress only; queued choice work need not activate hardware for this contract.
    }

    private Bundle candidate(String aid, long generation, long revision) {
        Bundle event = new Bundle(), matches = new Bundle(); matches.putInt(aid, 99);
        event.putString("type", "CANDIDATE"); event.putString("value", aid); event.putString("session", "clear-same-contact");
        event.putLong("at", SystemClock.elapsedRealtime()); event.putLong("revision", revision);
        event.putLong("readerLearningGeneration", generation); event.putBundle("matches", matches);
        event.putString("scene", ""); event.putString("measurement", "clear-fixture:" + revision);
        event.putString("detail", "current generation candidate");
        event.putBoolean("evidenceReady", true); event.putBoolean("requestComplete", true);
        event.putStringArrayList("requestConflicts", new java.util.ArrayList<>()); event.putLong("requestConflictAt", -1);
        event.putStringArrayList("requestEligible", Review060RegressionTest.requestEligible(smart, true));
        event.putLong("requestQualifiedAt",event.getLong("at"));event.putLong("requestObservedAt",event.getLong("at"));
        event.putLong("requestEpoch",revision);return event;
    }

    @SuppressWarnings("unchecked")
    private ObservationLedger.Visit observeTrusted(String aid) throws Exception {
        long now = SystemClock.elapsedRealtime(), serial = ++nextTap;
        String contact = "trusted-contact-" + serial, measurement = "trusted-scan-" + serial;
        var frame = new SmartEngine.Frame(Map.of("w:trip-site", -50), Set.of(), now, 9, Map.of("w:trip-site", now));
        set(smart, "tapSerial", serial); set(smart, "handledTap", serial); set(smart, "tapStarted", now);
        set(smart, "tapEvidence", null); set(smart, "frame", frame); set(smart, "tapFrame", frame); set(smart, "tapFrameAt", now);
        set(smart, "tapMeasurement", measurement); set(smart, "tapFeatureMeasurements", Map.of("w:trip-site", measurement));
        Set<String> candidates = (Set<String>)get(smart, "tapCandidates"); candidates.clear(); candidates.add(aid);
        ((VisitTracker)get(smart, "visits")).begin(contact, aid, frame, now, System.currentTimeMillis(), false);
        call(smart, "evidence", new Class<?>[]{String.class, DailyLearning.Evidence.class}, aid, DailyLearning.Evidence.PARSED_SUCCESS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        ObservationLedger.Visit visit = ledger.visits.stream().filter(row -> row.identity().contactId().equals(contact)).findFirst().orElseThrow();
        assertTrue(visit.isActive()); assertTrue((Boolean)get(smart, "previousIndependent")); return visit;
    }

    @Test public void revokedLatestEndpointCannotCreateAnotherTripOnTheNextObservation() throws Exception {
        var first = observeTrusted(A); assertEquals("OK", revoke(first).getString("code"));
        assertFalse((Boolean)get(smart, "previousIndependent"));
        ShadowSystemClock.advanceBy(Duration.ofSeconds(10)); observeTrusted(B);
        assertTrue("A revoked endpoint cannot be recreated from the coordinator's previous-swipe cache", engine.trips.isEmpty());
    }

    @Test public void revokingAnUnrelatedRecordForTheSameCardPreservesValidNextTrip() throws Exception {
        var unrelated = add("older-same-card", A, ""); var first = observeTrusted(A);
        assertEquals("OK", revoke(unrelated).getString("code")); assertTrue((Boolean)get(smart, "previousIndependent"));
        ShadowSystemClock.advanceBy(Duration.ofSeconds(10)); var second = observeTrusted(B);
        assertEquals(1, engine.trips.size()); SmartEngine.Trip trip = engine.trips.get(0);
        assertEquals(A, trip.from()); assertEquals(B, trip.to());
        assertEquals(first.identity().contactId(), trip.fromContact()); assertEquals(second.identity().contactId(), trip.targetContact());
    }

    /** Android commits update the process cache before disk IO; a failed write can leave that cache dirty. */
    private static final class CachedPreferences implements SharedPreferences {
        private static final Object REMOVED = new Object();
        private final SharedPreferences disk;
        private final Map<String, Object> cache = new HashMap<>();
        final List<Set<String>> commits = new ArrayList<>();
        Map<String, Object> failedCache;
        Map<String, ?> diskAtFailure;
        private String failureKey = "reader_clear_target";
        CachedPreferences(SharedPreferences disk) { this.disk = disk; cache.putAll(disk.getAll()); }
        @Override public Map<String, ?> getAll() { return new HashMap<>(cache); }
        @Override public String getString(String key, String fallback) { return (String)cache.getOrDefault(key, fallback); }
        @SuppressWarnings("unchecked")
        @Override public Set<String> getStringSet(String key, Set<String> fallback) { return (Set<String>)cache.getOrDefault(key, fallback); }
        @Override public int getInt(String key, int fallback) { return (Integer)cache.getOrDefault(key, fallback); }
        @Override public long getLong(String key, long fallback) { return (Long)cache.getOrDefault(key, fallback); }
        @Override public float getFloat(String key, float fallback) { return (Float)cache.getOrDefault(key, fallback); }
        @Override public boolean getBoolean(String key, boolean fallback) { return (Boolean)cache.getOrDefault(key, fallback); }
        @Override public boolean contains(String key) { return cache.containsKey(key); }
        @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {}
        @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {}
        @Override public Editor edit() {
            return new Editor() {
                final Map<String, Object> changes = new LinkedHashMap<>();
                boolean cleared;
                @Override public Editor putString(String key, String value) { changes.put(key, value == null ? REMOVED : value); return this; }
                @Override public Editor putStringSet(String key, Set<String> value) { changes.put(key, value == null ? REMOVED : Set.copyOf(value)); return this; }
                @Override public Editor putInt(String key, int value) { changes.put(key, value); return this; }
                @Override public Editor putLong(String key, long value) { changes.put(key, value); return this; }
                @Override public Editor putFloat(String key, float value) { changes.put(key, value); return this; }
                @Override public Editor putBoolean(String key, boolean value) { changes.put(key, value); return this; }
                @Override public Editor remove(String key) { changes.put(key, REMOVED); return this; }
                @Override public Editor clear() { cleared = true; return this; }
                @Override public void apply() { commit(); }
                @Override public boolean commit() {
                    commits.add(Set.copyOf(changes.keySet()));
                    if (cleared) cache.clear();
                    changes.forEach((key, value) -> { if (value == REMOVED) cache.remove(key); else cache.put(key, value); });
                    if (failureKey != null && changes.get(failureKey) instanceof Long) {
                        failureKey = null; failedCache = new HashMap<>(cache); diskAtFailure = disk.getAll(); return false;
                    }
                    // SharedPreferences persists the whole map, not merely this editor's modified keys.
                    Editor durable = disk.edit().clear();
                    cache.forEach((key, value) -> put(durable, key, value));
                    return durable.commit();
                }
            };
        }
        @SuppressWarnings("unchecked")
        private static void put(Editor editor, String key, Object value) {
            if (value instanceof String text) editor.putString(key, text);
            else if (value instanceof Long number) editor.putLong(key, number);
            else if (value instanceof Integer number) editor.putInt(key, number);
            else if (value instanceof Float number) editor.putFloat(key, number);
            else if (value instanceof Boolean flag) editor.putBoolean(key, flag);
            else if (value instanceof Set<?>) editor.putStringSet(key, (Set<String>)value);
            else throw new AssertionError("Unsupported preference type for " + key);
        }
    }

    /** Fail only a commit that contains calibration: this catches the former split-write false success. */
    private static final class CommitProbe {
        final SharedPreferences preferences;
        final List<Set<String>> commits = new ArrayList<>();
        boolean failCalibration;
        CommitProbe(SharedPreferences backing) {
            preferences = (SharedPreferences)Proxy.newProxyInstance(SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class}, (proxy, method, args) -> {
                    if (!method.getName().equals("edit")) return invoke(backing, method, args);
                    SharedPreferences.Editor editor = backing.edit(); Set<String> keys = new HashSet<>();
                    return Proxy.newProxyInstance(SharedPreferences.Editor.class.getClassLoader(),
                        new Class<?>[]{SharedPreferences.Editor.class}, (editorProxy, operation, values) -> {
                            if ((operation.getName().startsWith("put") || operation.getName().equals("remove")) && values != null)
                                keys.add((String)values[0]);
                            if (operation.getName().equals("commit")) {
                                commits.add(Set.copyOf(keys));
                                if (failCalibration && keys.contains("calibration_v2")) return false;
                            }
                            Object result = invoke(editor, operation, values); return result == editor ? editorProxy : result;
                        });
                });
        }
        private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
            try { return method.invoke(target, args); }
            catch (InvocationTargetException wrapped) { throw wrapped.getCause(); }
        }
    }

    private Bundle guardedClear(String owner, long archive) throws Exception {
        var runtime = (WalletRuntime)get(smart, "runtime");
        var info = new android.content.pm.PackageInfo();
        info.packageName = Contract.WALLET; info.versionName = Contract.WALLET_VERSION;
        info.setLongVersionCode(Contract.WALLET_CODE);
        info.applicationInfo = new android.content.pm.ApplicationInfo();
        info.applicationInfo.packageName = Contract.WALLET;
        Shadows.shadowOf(context.getPackageManager()).installPackage(info);
        Bundle input = new Bundle(); input.putInt("protocol", Contract.PROTOCOL);
        input.putString("expectedWalletGeneration", owner == null ? runtime.generation : owner);
        input.putLong("expectedLearningGeneration", archive);
        return runtime.dispatch(context, "clearLearning", input);
    }

    @Test public void lateClearAddressedToAnotherWalletCannotEraseSavedLearning() throws Exception {
        checkStaleClear("previous-wallet", 0L);
    }

    @Test public void lateClearAddressedToAPreviousArchiveCannotEraseSavedLearning() throws Exception {
        checkStaleClear(null, 2L);
    }

    private void checkStaleClear(String owner, long archive) throws Exception {
        add("protected", A, ""); save();
        var previous = stored.getAll();
        var reply = guardedClear(owner, archive);
        assertEquals("STALE", reply.getString("code"));
        assertEquals(previous, stored.getAll());
        assertTrue(Broker.clearRequests.isEmpty());
    }

    @Test public void matchingOwnerAndArchiveCanStillClearOnce() throws Exception {
        add("confirmed", A, ""); save();
        var reply = guardedClear(null, (long)get(smart, "learningDataGeneration"));
        assertTrue(reply.toString(), List.of("PENDING", "OK").contains(reply.getString("code")));
        assertEquals(1, Broker.clearRequests.size());
    }


    @Test public void oldArchiveCannotReadAReusedRecord() throws Exception {
        var visit = add("reused", A, "");
        Bundle request = new Bundle(); request.putString("kind", "record");
        request.putString("id", LearningBrowserModel.observationId(visit));
        request.putLong("expectedLearningGeneration", (long)get(smart, "learningDataGeneration") + 1);
        Bundle reply = smart.learningRead(request);
        assertEquals("STALE", reply.getString("code"));
        assertFalse(reply.containsKey("row"));
    }

    @Test public void oldArchiveCannotRevokeAReusedRecordWithTheSameRevision() throws Exception {
        var visit = add("reused", A, "");
        Bundle request = new Bundle(); request.putString("action", "revoke");
        request.putString("id", LearningBrowserModel.observationId(visit));
        request.putLong("revision", visit.revision());
        request.putLong("expectedLearningGeneration", (long)get(smart, "learningDataGeneration") + 1);
        Bundle reply = smart.learningAction(request);
        assertEquals("STALE", reply.getString("code")); assertFalse(reply.containsKey("row"));
        assertTrue(ledger.find(visit.recordId()).isActive());
    }

}
