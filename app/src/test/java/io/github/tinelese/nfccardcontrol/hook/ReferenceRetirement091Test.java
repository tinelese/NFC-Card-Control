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
import java.lang.reflect.*;
import java.time.Duration;
import java.util.*;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowSystemClock;

/** Complete native authority retires missing reference parents from every executable radio store. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, shadows = io.github.tinelese.nfccardcontrol.FrameworkResultReceiver.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class ReferenceRetirement091Test {
    private static final String A = "0102030405", B = "0102030406", PARENT = "retired-parent";
    private static final Map<String,Integer> RADIO = Map.of("w:reference-site", -50, "b:reference-site", -60);
    private static final Map<String,Integer> INDEPENDENT = Map.of("w:independent-site", -48, "b:independent-site", -58);
    private static final List<SmartEngine.Card> CARDS = List.of(
        new SmartEngine.Card(A, "Card A", true, ""), new SmartEngine.Card(B, "Card B", true, ""));
    private Context context;
    private SharedPreferences stored;
    private SmartCoordinator smart;
    private SmartEngine engine;
    private DailyLearning daily;
    private ObservationLedger ledger;
    private long wall;

    public static class Broker extends ContentProvider {
        static Bundle state;
        @Override public boolean onCreate() { return true; }
        @Override public Bundle call(String method, String arg, Bundle extras) { return new Bundle(state); }
        @Override public Cursor query(Uri uri, String[] p, String s, String[] a, String o) { return null; }
        @Override public String getType(Uri uri) { return null; }
        @Override public Uri insert(Uri uri, ContentValues values) { return null; }
        @Override public int delete(Uri uri, String s, String[] a) { return 0; }
        @Override public int update(Uri uri, ContentValues values, String s, String[] a) { return 0; }
    }

    @Before public void setup() throws Exception {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(20));
        wall = System.currentTimeMillis(); context = RuntimeEnvironment.getApplication();
        stored = context.getSharedPreferences("reference-retirement-091", 0);
        assertTrue(stored.edit().clear().putString("salt", android.util.Base64.encodeToString(new byte[32], 2)).commit());
        Broker.state = authority(1, nativeRow(A, PARENT, 1));
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
        open(false);
    }
    private void open(boolean load) throws Exception {
        smart = new WalletRuntime(getClass().getClassLoader()).smart;
        set(smart, "context", context); set(smart, "prefs", stored); set(smart, "salt", new byte[32]);
        set(smart, "worker", new Handler(Looper.getMainLooper())); set(smart, "enabled", true); set(smart, "cards", CARDS);
        engine = (SmartEngine)get(smart, "engine"); daily = (DailyLearning)get(smart, "daily");
        ledger = (ObservationLedger)get(smart, "observations");
        if (load) call(smart, "load", new Class<?>[0]);
    }
    private static Object get(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(target);
    }
    private static void set(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name); field.setAccessible(true); field.set(target, value);
    }
    private static Object call(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        Method method = target.getClass().getDeclaredMethod(name, types); method.setAccessible(true);
        try { return method.invoke(target, args); }
        catch (InvocationTargetException wrapped) {
            if (wrapped.getCause() instanceof Exception cause) throw cause;
            throw wrapped;
        }
    }
    private void save() throws Exception { assertEquals(Boolean.TRUE, call(smart, "save", new Class<?>[0])); }
    private void reconcile(Bundle snapshot) throws Exception {
        call(smart, "reconcileProtocolWithdrawals", new Class<?>[]{Bundle.class}, snapshot);
    }
    private Bundle nativeRow(String aid, String contact, long revision) throws Exception {
        var profile = new ReaderProfileMatcher.Profile(aid, List.of(
            new ReaderProfileMatcher.Event(103, 9, 1000, 0x52),
            new ReaderProfileMatcher.Event(103, 9, 21000, 0x16027)), true, wall - 5000, contact, EvidenceIdentity.Origin.MANUAL);
        var row = new ReaderLearningHistory.Row(ReaderLearningHistory.id("profiles", profile), "profiles", profile,
            "active", "", revision, "", "");
        var reader = new ReaderRuntime(getClass().getClassLoader());
        return (Bundle)call(reader, "learningRow", new Class<?>[]{ReaderLearningHistory.Row.class, int.class}, row, 8);
    }
    private static Bundle authority(long revision, Bundle... rows) {
        Bundle state = new Bundle(); state.putLong("readerGeneration", 0); state.putLong("readerLearningGeneration", 0);
        state.putInt("readerMemorySchema", ReaderRuntime.MEMORY_SCHEMA);
        state.putString("readerLearningEpoch", "reference-retirement-publisher");
        state.putLong("readerLearningStarted", java.util.concurrent.TimeUnit.SECONDS.toNanos(1));
        state.putLong("readerLearningRevision", revision); state.putParcelableArrayList("readerLearningRows", new ArrayList<>(List.of(rows)));
        return state;
    }
    private SmartEngine.Frame frame(Map<String,Integer> signals) {
        long now = SystemClock.elapsedRealtime(); Map<String,Long> observed = new HashMap<>();
        signals.keySet().forEach(key -> observed.put(key, now));
        return new SmartEngine.Frame(signals, Set.of(), now, 9, observed, Map.of("w:", now, "b:", now));
    }
    private EvidenceIdentity identity(String suffix, Map<String,Integer> signals, String reference) {
        Map<String,String> measurements = new HashMap<>(); signals.keySet().forEach(key -> measurements.put(key, suffix + ":" + key));
        var identity = new EvidenceIdentity("contact-" + suffix, "visit-" + suffix, "measurement-" + suffix,
            "episode-" + suffix, EvidenceIdentity.Origin.MANUAL, measurements);
        return reference.isEmpty() ? identity : identity.withReaderReference(reference);
    }
    private ObservationLedger.Visit add(String suffix, String aid, Map<String,Integer> signals, long collected, String reference) {
        var identity = identity(suffix, signals, reference); var frame = frame(signals);
        var visit = ledger.record("delivery-" + suffix, aid, frame, collected, false, false, identity);
        engine.learn(aid, frame, collected, true, reference.isEmpty(), true, identity);
        if (!reference.isEmpty()) daily.tentative.add(new DailyLearning.Observation(aid, frame, collected, true, identity));
        return visit;
    }
    private List<ObservationLedger.Visit> seed() throws Exception {
        reconcile(Broker.state);
        var first = add("first", A, RADIO, wall - 2000, PARENT);
        var second = add("second", A, RADIO, wall - 1000, PARENT);
        add("manual", B, INDEPENDENT, wall - 500, "");
        assertEquals(1, engine.sceneMemory.snapshot().entries().size());
        save(); assertReferenceSelectable(); return List.of(ledger.find(first.recordId()), ledger.find(second.recordId()));
    }
    private SmartEngine.Evaluation evaluation() {
        return engine.evaluate(CARDS, frame(RADIO), B, "", 0, Map.of(), wall, SystemClock.elapsedRealtime());
    }
    private void assertReferenceSelectable() {
        var decision = evaluation().decision(); assertTrue(decision.reason(), decision.change());
        assertEquals(A, decision.aid()); assertEquals(SmartEngine.Readiness.SCENE, decision.readiness());
    }
    private void assertReferenceRetired() {
        var evaluation = evaluation(); assertFalse(evaluation.decision().reason(), evaluation.decision().change());
        assertFalse(evaluation.candidates().stream().filter(candidate -> candidate.aid().equals(A))
            .anyMatch(SmartEngine.CandidateEvidence::evidenceQualified));
        assertTrue(engine.samples.stream().noneMatch(sample -> sample.identity().referenceId().equals(PARENT)));
        assertTrue(engine.sceneMemory.snapshot().entries().stream().flatMap(entry -> entry.witnesses().stream())
            .noneMatch(sample -> sample.identity().referenceId().equals(PARENT)));
        assertTrue(daily.tentative.stream().noneMatch(observation -> observation.identity().referenceId().equals(PARENT)));
    }
    private Bundle read(String kind, String id) {
        Bundle request = new Bundle(); request.putString("kind", kind); request.putString("id", id); return smart.learningRead(request);
    }
    private Bundle restore(ObservationLedger.Visit original) {
        Bundle request = new Bundle(); request.putString("id", LearningBrowserModel.observationId(original));
        request.putString("action", "restore"); request.putLong("revision", ledger.find(original.recordId()).revision());
        return smart.learningAction(request);
    }
    private void retirementAcrossRestart(boolean capsulesOnly) throws Exception {
        var originals = seed(); var manual = engine.samples.stream().filter(sample -> sample.aid().equals(B)).findFirst().orElseThrow();
        if (capsulesOnly) { engine.samples.removeIf(sample -> sample.aid().equals(A)); save(); assertReferenceSelectable(); }
        Broker.state = authority(2, nativeRow(B, "unrelated-parent", 2));
        CommitProbe probe = new CommitProbe(stored); set(smart, "prefs", probe.preferences);
        reconcile(Broker.state); assertReferenceRetired(); assertEquals(List.of(manual), engine.samples);
        assertEquals(1, probe.commits); String committed = stored.getString("model", "");
        for (var original : originals) {
            var retired = ledger.find(original.recordId()); assertEquals(ObservationLedger.State.CONFLICT, retired.state());
            assertTrue(retired.referenceRevoked()); assertEquals(original.samples(), retired.samples());
            assertEquals("来源读卡器关联当前不可用，需要重新复核", retired.reason());
            Bundle detail = read("record", LearningBrowserModel.observationId(original));
            assertEquals("OK", detail.getString("code")); assertEquals("conflict", detail.getBundle("row").getString("status"));
        }
        reconcile(Broker.state); assertEquals("OK", read("group", "radio").getString("code"));
        assertEquals("Repeated authority and UI reads must not commit again", 1, probe.commits);
        assertEquals(committed, stored.getString("model", ""));
        var disk = LearningPersistence.read(committed); assertEquals(List.of(manual), disk.samples());
        assertTrue(disk.scenes().entries().isEmpty());
        open(true); assertReferenceRetired(); assertEquals(List.of(manual), engine.samples);
        for (var original : originals) assertEquals(ObservationLedger.State.CONFLICT, ledger.find(original.recordId()).state());
    }

    @Test public void completeAuthorityRetiresRawAndCapsuleContributionsDurably() throws Exception { retirementAcrossRestart(false); }
    @Test public void completeAuthorityRetiresCapsuleOnlyContributionsDurably() throws Exception { retirementAcrossRestart(true); }

    @Test public void incompleteOrMalformedAuthorityCannotRetireAnyExistingContribution() throws Exception {
        var originals = seed(); var samples = List.copyOf(engine.samples); var scenes = engine.sceneMemory.snapshot();
        var pending = List.copyOf(daily.tentative); String committed = stored.getString("model", "");
        Bundle validMissing = authority(2, nativeRow(B, "unrelated-parent", 2));
        List<Bundle> invalid = new ArrayList<>(); invalid.add(new Bundle());
        for (String missing : List.of("readerMemorySchema", "readerLearningEpoch", "readerLearningStarted",
                "readerLearningGeneration", "readerLearningRevision", "readerLearningRows")) {
            Bundle copy = new Bundle(validMissing); copy.remove(missing); invalid.add(copy);
        }
        Bundle unknownGeneration = new Bundle(validMissing); unknownGeneration.putLong("readerLearningGeneration", -1); invalid.add(unknownGeneration);
        Bundle unknownRevision = new Bundle(validMissing); unknownRevision.putLong("readerLearningRevision", -1); invalid.add(unknownRevision);
        Bundle wrongRevisionType = new Bundle(validMissing); wrongRevisionType.putInt("readerLearningRevision", 2); invalid.add(wrongRevisionType);
        Bundle wrongRowsType = new Bundle(validMissing); wrongRowsType.putString("readerLearningRows", "partial"); invalid.add(wrongRowsType);
        Bundle damaged = nativeRow(B, "damaged-parent", 2); damaged.remove("revision");
        invalid.add(authority(2, nativeRow(B, "valid-but-partial-parent", 2), damaged));
        Bundle unknownStatus = nativeRow(B, "unknown-parent", 2); unknownStatus.putString("status", "unknown");
        invalid.add(authority(2, unknownStatus));
        CommitProbe probe = new CommitProbe(stored); set(smart, "prefs", probe.preferences);
        for (Bundle snapshot : invalid) {
            reconcile(snapshot); assertFalse("Unavailable authority suspends reference decisions", evaluation().decision().change());
            assertEquals(samples, engine.samples); assertEquals(scenes, engine.sceneMemory.snapshot());
            assertEquals(pending, daily.tentative); assertEquals(committed, stored.getString("model", ""));
            for (var original : originals) assertEquals(original, ledger.find(original.recordId()));
        }
        assertEquals(0, probe.commits);
        reconcile(Broker.state); assertReferenceSelectable();
    }

    @Test public void returningParentPermitsNewContactsButOldChildrenNeedIndividualRestoration() throws Exception {
        var originals = seed(); Broker.state = authority(2, nativeRow(B, "unrelated-parent", 2)); reconcile(Broker.state);
        assertReferenceRetired(); open(true);
        Broker.state = authority(3, nativeRow(A, PARENT, 3), nativeRow(B, "unrelated-parent", 2)); reconcile(Broker.state);
        assertReferenceRetired();
        for (var original : originals) {
            assertFalse(ledger.allows(A, original.identity())); assertTrue(ledger.find(original.recordId()).referenceRevoked());
        }
        var nextIdentity = identity("future", RADIO, PARENT); assertTrue(ledger.allows(A, nextIdentity));
        var next = daily.accept(A, frame(RADIO), DailyLearning.Evidence.PROTOCOL_REFERENCE, wall,
            SystemClock.elapsedRealtime(), nextIdentity.contactId(), nextIdentity);
        assertEquals(1, next.samples().size()); assertEquals(nextIdentity, next.samples().get(0).identity());
        assertFalse(next.samples().get(0).settled()); // Restoring the parent supplied no synthetic old anchors.
        assertEquals("OK", restore(originals.get(0)).getString("code"));
        assertFalse(ledger.find(originals.get(0).recordId()).referenceRevoked());
        assertEquals(ObservationLedger.State.CONFLICT, ledger.find(originals.get(1).recordId()).state());
        assertFalse(evaluation().decision().change());
        assertEquals("OK", restore(originals.get(1)).getString("code")); assertReferenceSelectable();
        for (var original : originals) assertTrue(engine.samples.contains(original.samples().get(0)));
    }

    @Test public void pendingAndActiveHistoryDependenciesRetireEvenWithoutRawOrCapsuleSamples() throws Exception {
        var originals = seed(); engine.samples.removeIf(sample -> sample.aid().equals(A)); engine.sceneMemory.clear(); save();
        Broker.state = authority(2, nativeRow(B, "unrelated-parent", 2)); reconcile(Broker.state);
        assertReferenceRetired();
        for (var original : originals) assertEquals(ObservationLedger.State.CONFLICT, ledger.find(original.recordId()).state());
    }

    @Test public void failedRetirementPersistenceRetriesWithoutInvalidatingIndependentChoiceAgain() throws Exception {
        reconcile(Broker.state);
        add("before-failure", A, RADIO, wall - 4000, PARENT); save();
        CommitProbe probe = new CommitProbe(stored); probe.fail = true; set(smart, "prefs", probe.preferences);
        Broker.state = authority(2);
        reconcile(Broker.state);
        assertTrue((Boolean)get(smart, "referenceReconciliationDirty"));
        long revision = (Long)get(smart, "decisionRevision");
        Runnable independentRetry = () -> {};
        Handler worker = (Handler)get(smart, "worker"); worker.postDelayed(independentRetry, 60000);
        set(smart, "candidateRetryTask", independentRetry); set(smart, "lastChoiceKey", "independent-choice");
        Bundle query = new Bundle(); query.putString("kind", "group"); query.putString("id", "radio");
        for (int i = 0; i < 3; i++) {
            assertEquals("OK", smart.learningRead(query).getString("code"));
            assertEquals(revision, get(smart, "decisionRevision"));
            assertEquals("independent-choice", get(smart, "lastChoiceKey"));
            assertTrue(worker.hasCallbacks(independentRetry));
        }
        int attempts = probe.commits; probe.fail = false;
        smart.learningRead(query);
        assertEquals(attempts + 1, probe.commits);
        assertFalse((Boolean)get(smart, "referenceReconciliationDirty"));
        smart.learningRead(query); assertEquals(attempts + 1, probe.commits);
        assertEquals(revision, get(smart, "decisionRevision"));
        assertTrue(worker.hasCallbacks(independentRetry)); worker.removeCallbacks(independentRetry);
        assertTrue(LearningPersistence.readDetailed(stored.getString("model", "")).data().samples().isEmpty());
    }
    private static final class CommitProbe {
        final SharedPreferences preferences;
        int commits;
        boolean fail;
        CommitProbe(SharedPreferences backing) {
            preferences = (SharedPreferences)Proxy.newProxyInstance(SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class}, (proxy, method, args) -> {
                    if (!method.getName().equals("edit")) return invoke(backing, method, args);
                    SharedPreferences.Editor editor = backing.edit();
                    return Proxy.newProxyInstance(SharedPreferences.Editor.class.getClassLoader(), new Class<?>[]{SharedPreferences.Editor.class},
                        (editorProxy, operation, values) -> {
                            if (operation.getName().equals("commit")) { commits++; if (fail) return false; }
                            Object result = invoke(editor, operation, values); return result == editor ? editorProxy : result;
                        });
                });
        }
        private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
            try { return method.invoke(target, args); }
            catch (InvocationTargetException wrapped) { throw wrapped.getCause(); }
        }
    }
}
