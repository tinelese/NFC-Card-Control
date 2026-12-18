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

/** Parser/trace/quiet-save/next-contact matching with synthetic reader requests. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class ProtocolRequests098FlowTest {
    private static final String A = "0102030405", B = "060708090A";
    public static class Broker extends ReaderAssociationFlowTest.Broker {
        static Bundle config;
        static List<Bundle> events;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if ("readerEvent".equals(method)) events.add(new Bundle(extras));
            return "readerConfig".equals(method) ? readConfig(config, extras)
                : "readerStatus".equals(method) ? statusReceipt(extras) : new Bundle();
        }
    }
    private ReaderRuntime reader;
    @Before public void setup() throws Exception {
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(20));
        Context context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("nfc_probe_reader_v1", 0).edit().clear().commit();
        Broker.config = new Bundle(); Broker.events = new ArrayList<>();
        Broker.config.putBoolean("enabled", true); Broker.config.putLong("generation", 0);
        Broker.config.putLong("pauseRevision", 0); Broker.config.putLong("pausedAt", -1);
        Broker.config.putStringArrayList("accessAids", new ArrayList<>(List.of(A, B)));
        var provider = Robolectric.buildContentProvider(Broker.class).create().get();
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY, provider);
        reader = new ReaderRuntime(getClass().getClassLoader()); set(reader, "context", context);
        set(reader, "initState", "初始化完成"); set(reader, "nativeWorker", new Handler(Looper.getMainLooper()));
        assertTrue(reader.enabled());
    }
    @After public void cleanup() { assertTrue(reader.retire()); }
    private long now() { return SystemClock.elapsedRealtime(); }
    private void idle() { shadowOf(Looper.getMainLooper()).idle(); }
    private void field(boolean on) { reader.nativeField(on, now()); idle(); }
    private void advance(long ms) { org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(ms)); }
    private void packet(int kind, byte[] bytes, long micros) {
        byte[] raw = Repair065Test.packet(kind, kind == 16 || kind == 17 ? 0 : 3, bytes, micros);
        reader.nativeVendor(raw.length, raw, now()); idle();
    }
    private void poll(long micros) { packet(9, new byte[]{0x52}, micros); }
    private void request(int operand, long micros) { packet(9, new byte[]{0x60, (byte)operand}, micros); }
    private void hci(String aid) {
        byte[] bytes = new byte[aid.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte)Integer.parseInt(aid.substring(i * 2, i * 2 + 2), 16);
        reader.nativeTransaction(bytes, now()); idle();
    }
    @SuppressWarnings("unchecked") private List<ReaderProfileMatcher.Profile> observed() throws Exception {
        return (List<ReaderProfileMatcher.Profile>)get(reader, "observedProfiles");
    }
    private ReaderProfileMatcher.Profile trial(String aid, int operand) {
        return new ReaderProfileMatcher.Profile(aid, List.of(new ReaderProfileMatcher.Event(103, 9, 1000, 0x52),
            new ReaderProfileMatcher.Event(103, 9, 21000, 0x16000 + operand)), false,
            System.currentTimeMillis(), "old:" + aid, EvidenceIdentity.Origin.EXPLORATION, true);
    }
    private Bundle candidate() {
        return Broker.events.stream().filter(b -> "CANDIDATE".equals(b.getString("type"))).reduce((a,b) -> b).orElseThrow();
    }
    private void exploration() throws Exception {
        publishExploration(now());
        set(reader, "checked", -1L); assertTrue(reader.enabled()); packet(16, new byte[0], 0);
    }
    private void publishExploration(long executedAt) throws Exception {
        String contact = get(reader, "ingressId") + ":" + get(reader, "physicalSession");
        Bundle source = new Bundle(); source.putString("contact", contact); source.putString("aid", A);
        source.putString("origin", "EXPLORATION"); source.putString("episode", "fresh-execution");
        source.putString("epoch", "wallet:098"); source.putLong("sequence", 1); source.putLong("at", now());
        Broker.config.putParcelableArrayList("visitSources", new ArrayList<>(List.of(source)));
        Broker.config.putString("executionId", "fresh-execution"); Broker.config.putString("executionAid", A);
        Broker.config.putString("executionSession", contact); Broker.config.putString("executionSource", "exploration");
        Broker.config.putString("executionStage", "started"); Broker.config.putString("executionEpoch", "wallet:098");
        Broker.config.putLong("executionSequence", 2); Broker.config.putLong("executionAt", executedAt);
    }
    @Test public void responseVolumeCannotEraseAnExactRequestBeforeItsTargetHci() throws Exception {
        field(true);
        for (int i = 0; i < 100; i++) packet(8, new byte[]{0}, 100 + i);
        poll(1000);
        for (int i = 0; i < 100; i++) packet(8, new byte[]{0}, 1100 + i);
        request(7, 21000); hci(A);
        assertNotNull(get(reader, "pendingTask"));
        field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(DailyLearning.QUIET_MS + 100));
        assertEquals(1, observed().size());
        var saved = observed().get(0); assertFalse(saved.trialEligible()); assertFalse(saved.settled());
        assertTrue(ProtocolFeatures.completeRequestMatch(saved.events(), trial(A, 7).events()));
        assertEquals(2, saved.events().size());
        field(true); poll(1000); request(7, 21000);
        assertEquals("", candidate().getString("value"));
        assertFalse(candidate().getBoolean("requestComplete"));
        assertFalse(candidate().getBoolean("evidenceReady"));
        assertTrue(((List<?>)get(reader, "profiles")).isEmpty());
    }
    @Test public void repeatedPollAnchorsDoNotWithdrawATrialWhileItsStabilityWindowRuns() throws Exception {
        observed().add(trial(A, 7)); field(true);
        poll(1000); poll(11000); poll(21000); request(7, 41000);
        assertEquals(A, candidate().getString("value"));
        long first = candidate().getLong("at"); int firstIndex = Broker.events.size();
        for (int i = 0; i < 8; i++) {
            advance(100); poll(61000 + i * 10000L);
            assertEquals(A, candidate().getString("value"));
        }
        assertTrue(now() - first >= 650);
        assertTrue(Broker.events.subList(firstIndex, Broker.events.size()).stream()
            .filter(b -> "CANDIDATE".equals(b.getString("type"))).allMatch(b -> A.equals(b.getString("value"))));
    }
    @Test public void knownFullRequestStillQualifiesImmediatelyAfterHeavyResponseTraffic() throws Exception {
        observed().add(trial(A, 7)); observed().add(trial(B, 8)); field(true);
        poll(1000);
        for (int i = 0; i < 100; i++) packet(8, new byte[]{0}, 1100 + i);
        request(8, 21000);
        assertEquals(B, candidate().getString("value")); assertTrue(candidate().getBoolean("requestComplete"));
        assertFalse(candidate().getBoolean("evidenceReady"));
        long qualified = candidate().getLong("requestQualifiedAt");
        advance(50); packet(12, new byte[]{0}, 22000); poll(23000);
        assertEquals(qualified, candidate().getLong("requestQualifiedAt"));
        assertEquals(B, candidate().getString("value"));
    }
    @Test public void oneHistoricalTrialKeepsItsCompleteRequestThroughResponsesWithoutConfirmingUnknownCards() throws Exception {
        observed().add(trial(A, 7)); field(true); poll(1000);
        for (int i = 0; i < 100; i++) packet(8, new byte[]{0}, 1100 + i);
        request(7, 21000);
        assertEquals(A, candidate().getString("value"));
        assertTrue(candidate().getBoolean("requestComplete")); assertFalse(candidate().getBoolean("evidenceReady"));
        assertEquals(95, candidate().getBundle("matches").getInt(A));
        for (int i = 0; i < 100; i++) packet(8, new byte[]{0}, 22000 + i);
        assertEquals(A, candidate().getString("value"));
        assertTrue(candidate().getBoolean("requestComplete")); assertFalse(candidate().getBoolean("evidenceReady"));
    }
    @Test public void metadataClockRollbackRemainsARealBoundaryInTheCommandView() {
        ReaderRuntime.RequestTrace trace = new ReaderRuntime.RequestTrace();
        trace.add(new ReaderProfileMatcher.Event(103, 9, 1000, 0x52));
        trace.add(new ReaderProfileMatcher.Event(103, 8, 10));
        trace.add(new ReaderProfileMatcher.Event(103, 9, 21000, 0x16007));
        assertFalse(ProtocolFeatures.completeRequestMatch(trace.snapshot(), trial(A, 7).events()));
        assertTrue(trace.snapshot().stream().anyMatch(e -> e.kind() == 16));
    }
    @Test public void commandCapacityStillFailsClosedWithoutDroppingAnyAccess() {
        ReaderRuntime.RequestTrace trace = new ReaderRuntime.RequestTrace();
        trace.add(new ReaderProfileMatcher.Event(103, 9, 1000, 0x52));
        for (int i = 0; i < 60; i++) trace.add(new ReaderProfileMatcher.Event(103, 9, 21000 + i * 10000L, 0x16000 + i));
        assertTrue(trace.snapshot().isEmpty());
        trace.add(new ReaderProfileMatcher.Event(100, 16, 0));
        trace.add(new ReaderProfileMatcher.Event(103, 9, 1000, 0x52));
        trace.add(new ReaderProfileMatcher.Event(103, 9, 21000, 0x16007));
        assertTrue(ProtocolFeatures.completeRequestMatch(trace.snapshot(), trial(A, 7).events()));
    }
    @Test public void realBoundaryAtExactlyFullCapacityStartsTheNextRequestWithoutAnotherReset() {
        ReaderRuntime.RequestTrace trace = new ReaderRuntime.RequestTrace();
        trace.add(new ReaderProfileMatcher.Event(103, 9, 1000, 0x52));
        for (int i = 0; i < 59; i++) trace.add(new ReaderProfileMatcher.Event(103, 9, 21000 + i * 10000L, 0x16000 + i));
        assertEquals(60, trace.snapshot().size());
        trace.add(new ReaderProfileMatcher.Event(100, 16, 0));
        trace.add(new ReaderProfileMatcher.Event(103, 9, 1000, 0x52));
        trace.add(new ReaderProfileMatcher.Event(103, 9, 21000, 0x16007));
        assertTrue(ProtocolFeatures.completeRequestMatch(trace.snapshot(), trial(A, 7).events()));
    }
    @Test public void lateHciCannotBorrowOldRequestAgeFromResponsesOrPolling() throws Exception {
        assertOldRequestCannotPair(false);
    }
    @Test public void executedTrialAlsoRequiresANewRequestAfterItsOldRequestExpires() throws Exception {
        assertOldRequestCannotPair(true);
    }
    private void assertOldRequestCannotPair(boolean executed) throws Exception {
        observed().add(trial(A, 7)); field(true); if (executed) exploration();
        poll(1000); request(7, 21000); long measured = now();
        for (int i = 0; i < 5; i++) {
            advance(1000); packet(8, new byte[]{0}, 22000 + i * 10000L);
            poll(23000 + i * 10000L);
        }
        assertEquals(measured, ((Long)get(reader, "associationLastAt")).longValue());
        if (executed) assertEquals(measured, ((Long)get(reader, "trialLastAt")).longValue());
        hci(A); assertNull(get(reader, "pendingTask")); assertNull(get(reader, "pendingPresence"));
        poll(100000); request(7, 120000); hci(A);
        assertNotNull("A real new RX request restores target pairing", get(reader, "pendingTask"));
        assertNotNull("A real new RX request may renew the existing trial's presence", get(reader, "pendingPresence"));
        assertEquals(now(), ((Long)get(reader, "associationLastAt")).longValue());
    }
    @Test public void responseTrafficCannotRenewACompleteRequestsQualificationAge() throws Exception {
        observed().add(trial(A, 7)); observed().add(trial(B, 8)); field(true);
        poll(1000); request(7, 21000); long measured = candidate().getLong("requestObservedAt");
        advance(1000); packet(8, new byte[]{0}, 22000); poll(23000);
        assertTrue(candidate().getBoolean("requestComplete"));
        assertEquals(measured, candidate().getLong("requestObservedAt"));
        advance(501); packet(8, new byte[]{0}, 24000);
        assertFalse(candidate().getBoolean("requestComplete")); assertEquals("", candidate().getString("value"));
        poll(30000); request(7, 50000);
        assertTrue(candidate().getBoolean("requestComplete"));
        assertEquals(now(), candidate().getLong("requestObservedAt"));
    }
    @Test public void responsesCannotRefreshAnExplicitTeacherReference() throws Exception {
        @SuppressWarnings("unchecked") var profiles = (List<ReaderProfileMatcher.Profile>)get(reader, "profiles");
        profiles.add(new ReaderProfileMatcher.Profile(A, trial(A, 7).events(), true, System.currentTimeMillis(),
            "prior:explicit", EvidenceIdentity.Origin.MANUAL));
        field(true); poll(1000); request(7, 21000);
        advance(3001); packet(8, new byte[]{0}, 22000); hci(A);
        Bundle stale = Broker.events.stream().filter(e -> "HCI".equals(e.getString("type"))).reduce((a,b) -> b).orElseThrow();
        assertFalse(stale.containsKey("readerReference"));
        poll(100000); request(7, 120000); hci(A);
        Bundle fresh = Broker.events.stream().filter(e -> "HCI".equals(e.getString("type"))).reduce((a,b) -> b).orElseThrow();
        assertEquals("prior:explicit", fresh.getString("readerReference"));
        assertEquals(now(), fresh.getLong("readerReferenceAt"));
    }
    @Test public void delayedExecutionReplayKeepsClockResetHiddenInATransmitEvent() throws Exception {
        assertExplorationClockReset(true);
    }
    @Test public void liveExecutionAndDelayedReplayBothRequireANewWholeRequestAfterReset() throws Exception {
        assertExplorationClockReset(false);
    }
    private void assertExplorationClockReset(boolean delayed) throws Exception {
        field(true); long executedAt = now(); if (!delayed) exploration();
        advance(10); poll(1000);
        advance(10); packet(8, new byte[]{0}, 10);
        advance(10); request(7, 21000);
        if (delayed) publishExploration(executedAt);
        hci(A);
        var trace = ((ReaderRuntime.RequestTrace)get(reader, "trialTrace")).snapshot();
        assertFalse("The real TX reset must separate poll and access in both delivery orders",
            ReaderProfileMatcher.sameTrialProtocol(trace, trace));
        assertNull(get(reader, "pendingTask"));
        packet(16, new byte[0], 30000); poll(100000); request(7, 120000); hci(A);
        assertNotNull("A fresh complete request after the real boundary restores pairing", get(reader, "pendingTask"));
    }
    @Test public void previousLossyProtocolFormatIsDiscardedRatherThanReinterpreted() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        var prefs = context.getSharedPreferences("nfc_probe_reader_v1", 0);
        prefs.edit().putInt("schema", 7).putString("profiles", "old-artificial-request-boundary")
            .putString("observedProfiles", "old-poll-endpoint").putString("scenes", "old-scene")
            .putString("unrelated", "preserved").commit();
        var load = ReaderRuntime.class.getDeclaredMethod("load"); load.setAccessible(true); load.invoke(reader);
        assertEquals(8, ReaderRuntime.MEMORY_SCHEMA); assertEquals(8, prefs.getInt("schema", -1));
        assertFalse(prefs.contains("profiles")); assertFalse(prefs.contains("observedProfiles"));
        assertFalse(prefs.contains("scenes")); assertEquals("preserved", prefs.getString("unrelated", ""));
        assertTrue(observed().isEmpty()); assertTrue(((List<?>)get(reader, "profiles")).isEmpty());
    }
}
