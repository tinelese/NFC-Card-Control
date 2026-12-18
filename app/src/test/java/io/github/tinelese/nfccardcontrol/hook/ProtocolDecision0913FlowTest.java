package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.time.Duration;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;

/** Native packet ingress and public diagnostic bundles. No new API is needed to
 * compile the timing regression against 0.9.12; HCI is never a gate-success oracle. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class ProtocolDecision0913FlowTest {
    private static final String A = "0102030405", B = "060708090A", C = "0B0C0D0E0F";
    private static final Set<String> CARDS = Set.of(A, B);
    public static class Broker extends ReaderAssociationFlowTest.Broker {
        static Bundle config, status, publisherRequest, initialization;
        static boolean omitPublisherSchema, refusePublisher;
        static List<Bundle> events;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if ("readerEvent".equals(method)) events.add(new Bundle(extras));
            if ("readerStatus".equals(method)) { status = new Bundle(extras); return statusReceipt(extras); }
            if ("readerInit".equals(method)) initialization = new Bundle(extras);
            if ("readerConfig".equals(method)) {
                publisherRequest = new Bundle(extras);
                Bundle response = readConfig(config, extras);
                if (omitPublisherSchema) response.remove("candidateSchema");
                if (refusePublisher) response.putBoolean("readerLearningAccepted", false);
                return response;
            }
            return new Bundle();
        }
    }
    private ReaderRuntime reader;
    @Before public void setup() throws Exception {
        advance(20000);
        Context context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("nfc_probe_reader_v1", 0).edit().clear().commit();
        Broker.config = new Bundle(); Broker.status = new Bundle(); Broker.events = new ArrayList<>();
        Broker.publisherRequest = Broker.initialization = null; Broker.omitPublisherSchema = Broker.refusePublisher = false;
        Broker.config.putBoolean("enabled", true); Broker.config.putLong("generation", 0);
        Broker.config.putLong("pauseRevision", 0); Broker.config.putLong("pausedAt", -1);
        Broker.config.putStringArrayList("accessAids", new ArrayList<>(CARDS));
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
        reader = new ReaderRuntime(getClass().getClassLoader()); set(reader, "context", context);
        set(reader, "initState", "初始化完成"); set(reader, "nativeWorker", new Handler(Looper.getMainLooper()));
        assertTrue(reader.enabled()); reader.nativeField(true, now()); idle();
    }
    @After public void cleanup() { assertTrue(reader.retire()); }
    private long now() { return SystemClock.elapsedRealtime(); }
    private void idle() { shadowOf(Looper.getMainLooper()).idle(); }
    private void advance(long ms) { org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(ms)); }
    private void packet(int kind, int format, byte[] bytes, long micros) {
        byte[] raw = Repair065Test.packet(kind, format, bytes, micros);
        reader.nativeVendor(raw.length, raw, now()); idle();
    }
    private void poll(long micros) { packet(9, 3, new byte[]{0x52}, micros); }
    private void commands(int operand, long gap, long micros) {
        poll(micros); packet(9, 3, new byte[]{0x60, (byte)operand}, micros + gap);
    }
    @SuppressWarnings("unchecked") private List<ReaderProfileMatcher.Profile> observed() throws Exception {
        return (List<ReaderProfileMatcher.Profile>)get(reader, "observedProfiles");
    }
    @SuppressWarnings("unchecked") private List<ReaderProfileMatcher.Profile> established() throws Exception {
        return (List<ReaderProfileMatcher.Profile>)get(reader, "profiles");
    }
    private void hci(String aid) {
        byte[] bytes = new byte[aid.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte)Integer.parseInt(aid.substring(i * 2, i * 2 + 2), 16);
        reader.nativeTransaction(bytes, now()); idle();
    }
    private Bundle lastHci() {
        return Broker.events.stream().filter(b -> "HCI".equals(b.getString("type"))).reduce((a,b) -> b).orElseThrow();
    }
    private void persistReload() throws Exception {
        var save = ReaderRuntime.class.getDeclaredMethod("save"); save.setAccessible(true); save.invoke(reader);
        var load = ReaderRuntime.class.getDeclaredMethod("load"); load.setAccessible(true); load.invoke(reader);
    }
    private void matureAndCompetingTrial(boolean longer) throws Exception {
        var first = trial(A, 7, 20000, "manual:A");
        established().add(new ReaderProfileMatcher.Profile(A, first.events(), true, first.wall(), first.contact(), EvidenceIdentity.Origin.MANUAL));
        var events = new ArrayList<>(first.events());
        if (longer) {
            events.add(new ReaderProfileMatcher.Event(103, 9, 41000, 0x52));
            events.add(new ReaderProfileMatcher.Event(103, 9, 61000, 0x16009));
        }
        observed().add(new ReaderProfileMatcher.Profile(B, events, false, first.wall(), "trial:B", EvidenceIdentity.Origin.EXPLORATION, true));
        persistReload(); assertEquals(1, established().size()); assertEquals(1, observed().size());
    }
    private ReaderProfileMatcher.Profile trial(String aid, int operand, long gap, String contact) {
        return new ReaderProfileMatcher.Profile(aid, List.of(new ReaderProfileMatcher.Event(103, 9, 1000, 0x52),
            new ReaderProfileMatcher.Event(103, 9, 1000 + gap, 0x16000 + operand)), false,
            System.currentTimeMillis(), contact, EvidenceIdentity.Origin.EXPLORATION, true);
    }
    private void both() throws Exception {
        observed().add(trial(A, 7, 20000, "prior:A")); observed().add(trial(B, 8, 20000, "prior:B"));
    }
    private Bundle candidate() {
        return Broker.events.stream().filter(b -> "CANDIDATE".equals(b.getString("type"))).reduce((a,b) -> b).orElseThrow();
    }
    private Bundle status() throws Exception {
        var publish = ReaderRuntime.class.getDeclaredMethod("publish", boolean.class);
        publish.setAccessible(true); publish.invoke(reader, true); return Broker.status;
    }
    private void readConfig() throws Exception { set(reader, "checked", -1L); assertTrue(reader.enabled()); }
    private void execution(String id, String aid, String source, long sequence) throws Exception {
        Broker.config.putString("executionId", id); Broker.config.putString("executionAid", aid);
        Broker.config.putString("executionSession", get(reader, "ingressId") + ":" + get(reader, "physicalSession"));
        Broker.config.putString("executionSource", source); Broker.config.putString("executionStage", "started");
        Broker.config.putString("executionEpoch", "wallet:0913"); Broker.config.putLong("executionSequence", sequence);
        Broker.config.putLong("executionAt", now()); readConfig();
    }

    @Test public void unknownCardIsVisibleWithoutBlockingTheKnownRequestAndUnusableTargetStillRejects() throws Exception {
        observed().add(trial(A, 7, 20000, "prior:A")); commands(7, 20000, 1000);
        assertTrue(candidate().getBoolean("requestComplete"));
        assertEquals("EXACT_MATCH", status().getString("readerRequestReason"));
        assertTrue(status().getString("readerRequestDecision").contains(B));
        assertTrue(candidate().getString("detail").contains("模板未知"));
        var unusable = trial(B, 8, 20000, "model:B");
        observed().clear();
        observed().add(new ReaderProfileMatcher.Profile(B, unusable.events(), false, unusable.wall(),
            unusable.contact(), EvidenceIdentity.Origin.MODEL, false));
        reader.nativeField(false, now()); idle(); advance(500); reader.nativeField(true, now()); idle();
        commands(8, 20000, 101000);
        assertFalse(candidate().getBoolean("requestComplete"));
        assertEquals("SOURCE_UNAVAILABLE", status().getString("readerRequestReason"));
        assertTrue(status().getString("readerRequestDecision").contains(B + "=0/0/1"));
    }
    @Test public void independentlyMeasuredFullRequestImmediatelyQualifiesThroughNativeIngress() throws Exception {
        both(); observed().add(trial(A, 7, 24000, "prior:another-A"));
        commands(7, 22000, 1000);
        assertEquals(A, candidate().getString("value"));
        // 0.9.12 emits a 95-point candidate here but leaves requestComplete false.
        assertTrue(candidate().getBoolean("requestComplete"));
        assertFalse(candidate().getBoolean("evidenceReady"));
        assertEquals("ADAPTIVE_MATCH", status().getString("readerRequestReason"));
        assertEquals(CARDS, Set.copyOf(candidate().getStringArrayList("requestEligible")));
        assertEquals(3, observed().size()); assertEquals(0, ((List<?>)get(reader, "profiles")).size());
    }
    @Test public void oneTimingSampleCannotQualifyAnAdaptiveCompleteRequest() throws Exception {
        both(); commands(7, 22000, 1000);
        assertFalse(candidate().getBoolean("requestComplete"));
        assertEquals("TIMING_OR_SEQUENCE", status().getString("readerRequestReason"));
        assertEquals(List.of(), candidate().getStringArrayList("requestEligible"));
    }
    @Test public void actualQualifiedDomainIsFrozenAndDirectoryChangeWithdrawsIt() throws Exception {
        both(); commands(7, 20000, 1000);
        Bundle issued = new Bundle(candidate());
        assertTrue(issued.getBoolean("requestComplete"));
        assertEquals(CARDS, Set.copyOf(issued.getStringArrayList("requestEligible")));
        Broker.config.putStringArrayList("accessAids", new ArrayList<>(List.of(A, B, C))); readConfig();
        assertFalse(candidate().getBoolean("requestComplete")); assertEquals("", candidate().getString("value"));
        assertEquals(List.of(), candidate().getStringArrayList("requestEligible"));
        assertEquals(CARDS, Set.copyOf(issued.getStringArrayList("requestEligible")));
        assertTrue(status().getString("readerTrace").contains("EXACT_MATCH"));
        commands(7, 20000, 101000);
        assertEquals("EXACT_MATCH", status().getString("readerRequestReason"));
        assertTrue(status().getString("readerRequestDecision").contains(C));
        assertTrue(candidate().getBoolean("requestComplete"));
        assertEquals(Set.of(A, B, C), Set.copyOf(candidate().getStringArrayList("requestEligible")));
        observed().add(trial(C, 7, 20000, "later:conflicting-C")); advance(50); poll(151000);
        assertFalse(candidate().getBoolean("requestComplete"));
        assertEquals("COMPETING_REQUEST", status().getString("readerRequestReason"));
    }
    @Test public void pollingKeepsOriginalReceiveAgeAndDoesNotRepeatTheSameDiagnosticStage() throws Exception {
        both(); commands(7, 20000, 1000); Bundle issued = new Bundle(candidate());
        long measured = issued.getLong("requestObservedAt"), epoch = issued.getLong("requestEpoch");
        advance(100); poll(51000); String first = status().getString("readerTrace");
        String stage = first.substring(first.indexOf("请求阶段："));
        for (int i = 0; i < 10; i++) { advance(50); poll(61000 + i * 10000L); }
        String after = status().getString("readerTrace");
        assertEquals(stage, after.substring(after.indexOf("请求阶段：")));
        assertTrue(candidate().getBoolean("requestComplete"));
        assertEquals(measured, candidate().getLong("requestObservedAt"));
        assertEquals(epoch, candidate().getLong("requestEpoch"));
        assertTrue(status().getString("readerRequestDecision").length() <= 600);
    }
    @Test public void competingRequestAndUnknownOperandNeverGainACompleteCapability() throws Exception {
        observed().add(trial(A, 7, 20000, "prior:A")); observed().add(trial(B, 7, 20000, "prior:B"));
        commands(7, 20000, 1000);
        assertFalse((Boolean)get(reader, "candidateRequestComplete"));
        assertEquals("COMPETING_REQUEST", status().getString("readerRequestReason"));
        packet(16, 0, new byte[0], 0); commands(9, 20000, 101000);
        assertFalse((Boolean)get(reader, "candidateRequestComplete"));
        assertEquals("UNKNOWN_DETAILS", status().getString("readerRequestReason"));
    }
    @Test public void actualObservationCapacityKeepsARareRequestAfterManyTimingVariantsAndReload() throws Exception {
        var retain = ReaderRuntime.class.getDeclaredMethod("retainObservation", ReaderProfileMatcher.Profile.class);
        retain.setAccessible(true);
        retain.invoke(reader, trial(A, 11, 20000, "rare:A"));
        retain.invoke(reader, trial(B, 8, 20000, "rare:B"));
        // Each whole phase differs by more than the existing 1% duplicate check.
        // All 47 variants lie inside one coherent 15% range on each real interval.
        for (int i = 0; i < 47; i++) {
            long first = 20000 + (i % 7) * 500L, second = 30000 + (i / 7) * 750L;
            var events = List.of(new ReaderProfileMatcher.Event(103, 9, 1000, 0x52),
                new ReaderProfileMatcher.Event(103, 9, 1000 + first, 0x16007),
                new ReaderProfileMatcher.Event(103, 9, 1000 + first + second, 0x16009));
            retain.invoke(reader, new ReaderProfileMatcher.Profile(A, events, false, System.currentTimeMillis(),
                "common:" + i, EvidenceIdentity.Origin.EXPLORATION, true));
        }
        assertEquals(48, observed().size());
        // This fails on the actual 0.9.12 runtime FIFO, before any new API/field.
        assertTrue(observed().stream().anyMatch(p -> p.contact().equals("rare:A")));
        assertTrue(observed().stream().anyMatch(p -> p.contact().equals("rare:B")));
        assertEquals(46, observed().stream().filter(p -> p.contact().startsWith("common:")).count());
        var save = ReaderRuntime.class.getDeclaredMethod("save"); save.setAccessible(true); save.invoke(reader);
        var load = ReaderRuntime.class.getDeclaredMethod("load"); load.setAccessible(true); load.invoke(reader);
        assertEquals(48, observed().size()); commands(11, 20000, 1000);
        assertEquals(A, candidate().getString("value")); assertTrue(candidate().getBoolean("requestComplete"));
        assertFalse(candidate().getBoolean("evidenceReady"));
        assertEquals(0, ((List<?>)get(reader, "profiles")).size());
    }
    @Test public void consumingTheSamePredictionPreservesItsOriginalRequestForFinalAdmissionOnly() throws Exception {
        both(); commands(7, 20000, 1000); Bundle issued = new Bundle(candidate());
        advance(50); execution("automatic:one", A, "prediction", 1);
        assertTrue((Boolean)get(reader, "candidateRequestComplete"));
        assertEquals(issued.getLong("revision"), candidate().getLong("revision"));
        assertEquals(issued.getLong("requestEpoch"), candidate().getLong("requestEpoch"));
        assertEquals(issued.getLong("requestObservedAt"), get(reader, "requestObservedAt"));
        assertEquals(issued.getLong("requestQualifiedAt"), get(reader, "requestQualifiedAt"));
        assertEquals("", get(reader, "nativeHciAid"));
        assertTrue((Boolean)get(reader, "associationAwaitPhase"));
        advance(50); readConfig(); // Duplicate started has no renewal or second consumption.
        assertTrue((Boolean)get(reader, "candidateRequestComplete"));
        assertEquals(issued.getLong("requestObservedAt"), get(reader, "requestObservedAt"));
        Broker.config.putString("executionStage", "revoked"); readConfig();
        assertFalse(candidate().getBoolean("requestComplete")); assertEquals("", candidate().getString("value"));
    }
    @Test public void aSecondExecutionCannotReuseTheAlreadyConsumedRequest() throws Exception {
        both(); commands(7, 20000, 1000); advance(20); execution("automatic:one", A, "prediction", 1);
        assertTrue((Boolean)get(reader, "candidateRequestComplete"));
        advance(20); execution("automatic:two", A, "prediction", 2);
        assertFalse(candidate().getBoolean("requestComplete"));
        assertEquals(-1L, get(reader, "requestObservedAt"));
    }
    @Test public void aConflictOrDirectoryChangeBeforeConsumptionCannotPreserveThePrediction() throws Exception {
        both(); commands(7, 20000, 1000);
        observed().add(trial(B, 7, 20000, "later:conflicting-B"));
        advance(20); execution("conflicted", A, "prediction", 1);
        assertFalse(candidate().getBoolean("requestComplete"));
        observed().removeIf(p -> p.contact().equals("later:conflicting-B"));
        reader.nativeField(false, now()); idle(); advance(500); reader.nativeField(true, now()); idle();
        commands(7, 20000, 101000); assertTrue(candidate().getBoolean("requestComplete"));
        Broker.config.putStringArrayList("accessAids", new ArrayList<>(List.of(A, B, C)));
        advance(20); execution("changed-directory", A, "prediction", 2);
        assertFalse(candidate().getBoolean("requestComplete"));
        assertEquals(List.of(), candidate().getStringArrayList("requestEligible"));
    }
    @Test public void manualExplorationOtherTargetAndExpiredPredictionStillRevokeTheRequest() throws Exception {
        both(); commands(7, 20000, 1000); advance(20); execution("manual", A, "manual", 1);
        assertFalse(candidate().getBoolean("requestComplete"));
        // A real new contact supplies a new phase and clears consumed ownership.
        reader.nativeField(false, now()); idle(); advance(500); reader.nativeField(true, now()); idle();
        commands(7, 20000, 101000); assertTrue(candidate().getBoolean("requestComplete"));
        advance(20); execution("exploration", A, "exploration", 2); assertFalse(candidate().getBoolean("requestComplete"));
        reader.nativeField(false, now()); idle(); advance(500); reader.nativeField(true, now()); idle();
        commands(7, 20000, 201000); assertTrue(candidate().getBoolean("requestComplete"));
        advance(20); execution("different", B, "prediction", 3); assertFalse(candidate().getBoolean("requestComplete"));
        reader.nativeField(false, now()); idle(); advance(500); reader.nativeField(true, now()); idle();
        commands(7, 20000, 301000); assertTrue(candidate().getBoolean("requestComplete"));
        advance(1501); execution("expired", A, "prediction", 4); assertFalse(candidate().getBoolean("requestComplete"));
    }
    @Test public void aPersistedMatureTeacherCannotCrossTeachThroughAKnownSameRequestTrial() throws Exception {
        matureAndCompetingTrial(false); commands(7, 20000, 1000); hci(A);
        assertFalse("An unresolved known trial must block the explicit reader-reference authority", lastHci().containsKey("readerReference"));
        assertEquals(EvidenceIdentity.Origin.MANUAL, established().get(0).origin());
        assertTrue(established().get(0).explicitContact()); assertTrue(observed().get(0).trialEligible());
    }
    @Test public void aPersistedMatureTeacherCannotCrossTeachThroughAnUnfinishedKnownRequest() throws Exception {
        matureAndCompetingTrial(true); commands(7, 20000, 1000); hci(A);
        assertFalse("An unobserved rival tail cannot grant an explicit reader reference", lastHci().containsKey("readerReference"));
        assertEquals(1, established().size()); assertEquals(1, observed().size());
    }
    @Test public void anIncompleteSharedAccessTailCannotAcquireAnExplicitTeacherReference() throws Exception {
        matureAndCompetingTrial(false);
        var full = new ArrayList<>(established().get(0).events());
        full.add(new ReaderProfileMatcher.Event(103, 9, 41000, 0x16009));
        var teacher = established().get(0); var rival = observed().get(0);
        established().set(0, new ReaderProfileMatcher.Profile(A, full, true, teacher.wall(), teacher.contact(), teacher.origin()));
        observed().set(0, new ReaderProfileMatcher.Profile(B, full, false, rival.wall(), rival.contact(), rival.origin(), true));
        persistReload();
        packet(9, 3, new byte[]{0x60, 7}, 21000); packet(9, 3, new byte[]{0x60, 9}, 41000); hci(A);
        assertFalse("An incomplete shared tail must not escape conflict through the primary diagnostic", lastHci().containsKey("readerReference"));
        assertEquals("INCOMPLETE_REQUEST", status().getString("readerRequestReason"));
    }
    @Test public void aPersistedMatureMatchCannotPublishImmediateAuthorityOverAKnownTrial() throws Exception {
        matureAndCompetingTrial(false); commands(7, 20000, 1000);
        assertFalse("Mature readiness must not bypass a known same-request trial conflict", candidate().getBoolean("evidenceReady"));
        assertEquals("", candidate().getString("value")); assertFalse(candidate().getBoolean("requestComplete"));
        assertEquals(CARDS, Set.copyOf(candidate().getStringArrayList("requestConflicts")));
        assertEquals(CARDS, Set.copyOf(candidate().getStringArrayList("requestEligible")));
        assertEquals(98, candidate().getBundle("matches").getInt(A));
        assertEquals("A real complete rival trial retains trial confidence only", 95, candidate().getBundle("matches").getInt(B));
        assertEquals(1, established().size()); assertEquals(1, observed().size());
    }
    @Test public void aPersistedMatureMatchCannotPublishImmediateAuthorityOverAKnownLongerPrefix() throws Exception {
        matureAndCompetingTrial(true); commands(7, 20000, 1000);
        assertFalse("A known unfinished rival request must veto immediate mature authority", candidate().getBoolean("evidenceReady"));
        assertEquals("", candidate().getString("value")); assertFalse(candidate().getBoolean("requestComplete"));
        assertEquals(CARDS, Set.copyOf(candidate().getStringArrayList("requestConflicts")));
        assertFalse("An unfinished prefix is not a whole-request trial match", candidate().getBundle("matches").containsKey(B));
    }
    @Test public void pollingCannotRenewOrEraseTheOriginalConflictMeasurement() throws Exception {
        matureAndCompetingTrial(false); commands(7, 20000, 1000);
        long measured = candidate().getLong("requestConflictAt"); assertEquals(now(), measured);
        for (int i = 0; i < 4; i++) {
            advance(500); poll(51000 + i * 10000L);
            assertFalse(candidate().getBoolean("evidenceReady")); assertEquals("", candidate().getString("value"));
            assertEquals(CARDS, Set.copyOf(candidate().getStringArrayList("requestConflicts")));
            assertEquals(measured, candidate().getLong("requestConflictAt"));
        }
    }
    @Test public void anIsolatedNewPhaseAccessCannotRefreshRetainedMatureConflictScores() throws Exception {
        matureAndCompetingTrial(false); commands(7, 20000, 1000);
        long original = candidate().getLong("requestConflictAt");
        advance(1600); packet(16, 0, new byte[0], 0); packet(9, 3, new byte[]{0x60, 7}, 1000);
        assertEquals("An isolated new access cannot borrow the retained old phase's mature score", 0, candidate().getBundle("matches").size());
        assertFalse(candidate().getBoolean("evidenceReady")); assertEquals("", candidate().getString("value"));
        assertEquals(CARDS, Set.copyOf(candidate().getStringArrayList("requestConflicts")));
        assertTrue(candidate().getLong("requestConflictAt") >= original);
    }
    @Test public void aFreshDistinctCompletePhaseCanResolveTheConflictWithoutDeletingHistory() throws Exception {
        matureAndCompetingTrial(false); commands(7, 20000, 1000);
        var another = trial(A, 8, 20000, "manual:distinct-A");
        established().add(new ReaderProfileMatcher.Profile(A, another.events(), true, another.wall(), another.contact(), EvidenceIdentity.Origin.MANUAL));
        // Use fresh controller measurements; replaying the initial poll at the
        // exact same timestamp is intentionally rejected by contact deduplication.
        advance(50); packet(16, 0, new byte[0], 0); commands(8, 20000, 100001);
        assertEquals(A, candidate().getString("value")); assertTrue(candidate().getBoolean("requestComplete"));
        assertEquals(List.of(), candidate().getStringArrayList("requestConflicts"));
        assertEquals(-1, candidate().getLong("requestConflictAt"));
        long measured = candidate().getLong("requestObservedAt"); advance(50); poll(150001);
        assertEquals(A, candidate().getString("value")); assertTrue(candidate().getBoolean("requestComplete"));
        assertEquals(measured, candidate().getLong("requestObservedAt"));
        assertEquals(List.of(), candidate().getStringArrayList("requestConflicts"));
        assertEquals(2, established().size()); assertEquals(1, observed().size());
    }
    @Test public void theRealTypedSuffixResolvesAShorterKnownRequestWithoutDroppingAnyAccess() throws Exception {
        matureAndCompetingTrial(false);
        var rival = observed().get(0); var longer = new ArrayList<>(rival.events());
        longer.add(new ReaderProfileMatcher.Event(103, 9, 41000, 0x16008));
        observed().set(0, new ReaderProfileMatcher.Profile(B, longer, false, rival.wall(), rival.contact(), rival.origin(), true));
        persistReload(); commands(7, 20000, 1000);
        assertEquals("", candidate().getString("value")); assertFalse(candidate().getBoolean("requestComplete"));
        assertEquals(CARDS, Set.copyOf(candidate().getStringArrayList("requestConflicts")));
        assertFalse(candidate().getBundle("matches").containsKey(B));
        advance(10); packet(9, 3, new byte[]{0x60, 8}, 41000);
        assertEquals(B, candidate().getString("value")); assertTrue(candidate().getBoolean("requestComplete"));
        assertFalse(candidate().getBoolean("evidenceReady")); assertEquals(95, candidate().getBundle("matches").getInt(B));
        assertEquals(List.of(), candidate().getStringArrayList("requestConflicts"));
        assertEquals(1, established().size()); assertEquals(1, observed().size());
    }
    @Test public void aPublicTailOrSeparateUnanchoredSuffixCannotResolveTheSharedRequest() throws Exception {
        matureAndCompetingTrial(false);
        var rival = observed().get(0); var longer = new ArrayList<>(rival.events());
        longer.add(new ReaderProfileMatcher.Event(103, 9, 41000, 0x16008));
        observed().set(0, new ReaderProfileMatcher.Profile(B, longer, false, rival.wall(), rival.contact(), rival.origin(), true));
        commands(7, 20000, 1000); advance(10); poll(31000);
        assertEquals("", candidate().getString("value")); assertFalse(candidate().getBoolean("requestComplete"));
        advance(10); packet(16, 0, new byte[0], 0); packet(9, 3, new byte[]{0x60, 8}, 51000);
        assertEquals("", candidate().getString("value")); assertFalse(candidate().getBoolean("requestComplete"));
        assertEquals(CARDS, Set.copyOf(candidate().getStringArrayList("requestConflicts")));
    }
    @Test public void anExtraOperandInAnotherCompletePhaseDoesNotRetroactivelyExcludeTheSharedPhase() {
        var shortRequest = trial(A, 7, 20000, "prior:short");
        var later = new ArrayList<>(shortRequest.events()); later.add(new ReaderProfileMatcher.Event(103, 9, 41000, 0x16008));
        var phases = new ArrayList<>(shortRequest.events()); phases.add(new ReaderProfileMatcher.Event(100, 16, 0)); phases.addAll(later);
        var other = new ReaderProfileMatcher.Profile(B, phases, false, System.currentTimeMillis(), "prior:multi",
            EvidenceIdentity.Origin.EXPLORATION, true);
        assertEquals("", ReaderProfileMatcher.completeRequestCandidate(phases, List.of(shortRequest, other), List.of(),
            "current", System.currentTimeMillis(), CARDS));
    }
    @Test public void aNewlyKnownRivalPublishesConflictEvenWhenRecheckingRevokesTheOldQualification() throws Exception {
        both(); commands(7, 20000, 1000); long measured = candidate().getLong("requestObservedAt");
        assertTrue(candidate().getBoolean("requestComplete"));
        observed().add(trial(B, 7, 20000, "newly-known:B")); advance(50); poll(61000);
        assertEquals(CARDS, Set.copyOf(candidate().getStringArrayList("requestConflicts")));
        assertEquals(measured, candidate().getLong("requestConflictAt"));
        assertFalse(candidate().getBoolean("requestComplete")); assertFalse(candidate().getBoolean("evidenceReady"));
        assertEquals("", candidate().getString("value"));
    }
    @Test public void aFusedPredictionConsumesFreshConflictSupportOnceWithoutErasingTheConstraint() throws Exception {
        matureAndCompetingTrial(false); commands(7, 20000, 1000); Bundle issued = new Bundle(candidate());
        advance(30); execution("fused:one", A, "prediction", 1);
        assertEquals(issued.getLong("revision"), candidate().getLong("revision"));
        assertEquals(issued.getLong("requestConflictAt"), candidate().getLong("requestConflictAt"));
        assertEquals(98, candidate().getBundle("matches").getInt(A));
        assertEquals(CARDS, Set.copyOf(candidate().getStringArrayList("requestConflicts")));
        Broker.config.putString("executionStage", "revoked"); readConfig();
        assertTrue(candidate().getBundle("matches").isEmpty());
        assertEquals(CARDS, Set.copyOf(candidate().getStringArrayList("requestConflicts")));
        advance(50); poll(51000);
        assertTrue(candidate().getBundle("matches").isEmpty());
        assertEquals(issued.getLong("requestConflictAt"), candidate().getLong("requestConflictAt"));
        execution("fused:two", A, "prediction", 2);
        assertTrue(candidate().getBundle("matches").isEmpty());
        assertEquals(CARDS, Set.copyOf(candidate().getStringArrayList("requestConflicts")));
    }
    @Test public void aQuarantinedPostExecutionAccessCannotRefreshConflictEvidence() throws Exception {
        matureAndCompetingTrial(false); commands(7, 20000, 1000); long measured = candidate().getLong("requestConflictAt");
        advance(30); execution("fused:quarantine", A, "prediction", 1);
        advance(1600); packet(9, 3, new byte[]{0x60, 7}, 31000);
        assertEquals(measured, candidate().getLong("requestConflictAt"));
        assertTrue(candidate().getLong("at") > measured + 1500);
        assertFalse(candidate().getBoolean("evidenceReady")); assertEquals("", candidate().getString("value"));
        assertEquals(CARDS, Set.copyOf(candidate().getStringArrayList("requestConflicts")));
    }
    @Test public void establishedOpaqueTimingKeepsItsExistingNonReadyCandidateAndSettlingPath() throws Exception {
        int[] kinds = {9, 8, 12, 9, 24, 25};
        List<ReaderProfileMatcher.Event> opaque = new ArrayList<>(); long micros = 1000;
        for (int i = 0; i < kinds.length; i++) {
            byte[] raw = Repair065Test.packet(kinds[i], 3, new byte[0], micros);
            NativeLx.Batch decoded = NativeLx.parse(raw.length, raw);
            assertTrue(decoded.recognized()); assertFalse(decoded.malformed());
            opaque.addAll(decoded.events()); micros += (i + 1) * 1000L;
        }
        assertEquals("ST activation is fixed Type A metadata even when the TLV body contains 3", 101, opaque.get(2).technology());
        for (String contact : List.of("opaque:one", "opaque:two")) established().add(new ReaderProfileMatcher.Profile(A,
            opaque, true, System.currentTimeMillis(), contact, EvidenceIdentity.Origin.PASSIVE));
        persistReload();
        for (var event : opaque) packet(event.kind(), 3, new byte[0], event.micros());
        assertEquals(A, candidate().getString("value")); assertEquals(95, candidate().getBundle("matches").getInt(A));
        assertFalse(candidate().getBoolean("evidenceReady")); assertFalse(candidate().getBoolean("requestComplete"));
        assertEquals(List.of(), candidate().getStringArrayList("requestConflicts"));
        ReaderCandidates delivered = new ReaderCandidates(); delivered.replace(Map.of(A, 95), "opaque", 1, now(), false);
        assertEquals(650, delivered.activationDelay(A, CARDS, now()));
        assertEquals(0, delivered.activationDelay(A, CARDS, now() + 650));
    }
    @Test public void nativePublisherIdentityAndEveryContactUseTheCurrentSchemaEpoch() throws Exception {
        assertEquals(EnvironmentProvider.CANDIDATE_SCHEMA, Broker.publisherRequest.getInt("candidateSchema", -1));
        String epoch = Broker.publisherRequest.getString("readerLearningEpoch");
        assertEquals(get(reader, "ingressId"), epoch);
        assertEquals(get(reader, "readerLearningStarted"), Broker.publisherRequest.getLong("readerLearningStarted"));
        both(); commands(7, 20000, 1000);
        assertTrue(candidate().getString("session").startsWith(epoch + ":"));
        assertEquals(EnvironmentProvider.CANDIDATE_SCHEMA, status().getInt("candidateSchema", -1));
        assertEquals(epoch, status().getString("readerLearningEpoch"));
        set(reader, "initState", "宿主版本不匹配"); status();
        assertEquals(EnvironmentProvider.CANDIDATE_SCHEMA, Broker.initialization.getInt("candidateSchema", -1));
        assertEquals(epoch, Broker.initialization.getString("readerLearningEpoch"));
    }
    @Test public void missingOrRefusedPublisherReceiptCannotEmitNativeEventsOrTeacherReferences() throws Exception {
        var teacher = trial(A, 7, 20000, "manual:handshake");
        established().add(new ReaderProfileMatcher.Profile(A, teacher.events(), true, teacher.wall(), teacher.contact(), EvidenceIdentity.Origin.MANUAL));
        for (boolean omitted : new boolean[]{true, false}) {
            Broker.omitPublisherSchema = omitted; Broker.refusePublisher = !omitted;
            set(reader, "checked", -1L); int before = Broker.events.size();
            assertFalse("Enabled config alone cannot replace the publisher-schema receipt", reader.enabled());
            reader.nativeField(true, now()); idle(); commands(7, 20000, omitted ? 1000 : 51000); hci(A);
            assertEquals(before, Broker.events.size());
        }
        Broker.omitPublisherSchema = Broker.refusePublisher = false; readConfig();
        reader.nativeField(true, now()); idle(); commands(7, 20000, 101000); hci(A);
        assertEquals("manual:handshake", lastHci().getString("readerReference"));
        assertTrue(lastHci().getString("session").startsWith(Broker.publisherRequest.getString("readerLearningEpoch") + ":"));
    }
}
