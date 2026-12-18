package io.github.tinelese.nfccardcontrol.hook;

import android.os.*;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class Repair066FlowTest {
    private final Review060RegressionTest f = new Review060RegressionTest();
    private final List<String> activations = new ArrayList<>();
    private Object invoke(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = target.getClass().getDeclaredMethod(name, types); m.setAccessible(true); return m.invoke(target, args);
    }
    private static class ImmediateExecutor extends java.util.concurrent.AbstractExecutorService {
        boolean stopped;
        public void shutdown() { stopped = true; }
        public List<Runnable> shutdownNow() { stopped = true; return List.of(); }
        public boolean isShutdown() { return stopped; }
        public boolean isTerminated() { return stopped; }
        public boolean awaitTermination(long t, java.util.concurrent.TimeUnit unit) { return stopped; }
        public void execute(Runnable task) { task.run(); }
    }
    /** These flow suites begin with a real passive contact and a salt belonging to their persisted HMAC domain. */
    static void learningFixture(Review060RegressionTest f) throws Exception {
        long now = SystemClock.elapsedRealtime(), wall = System.currentTimeMillis();
        set(f.smart, "wallClock", (java.util.function.LongSupplier) () -> wall + SystemClock.elapsedRealtime() - now);
        byte[] salt = (byte[])get(f.smart, "salt");
        var prefs = (android.content.SharedPreferences)get(f.smart, "prefs");
        assertTrue(prefs.edit().putString("salt", android.util.Base64.encodeToString(salt, android.util.Base64.NO_WRAP)).commit());
        SmartEngine.Frame previous = (SmartEngine.Frame)get(f.smart, "tapFrame");
        Map<String,Long> times = new HashMap<>(); Map<String,String> measurements = new HashMap<>();
        previous.signals().keySet().forEach(key -> { times.put(key, now); measurements.put(key, "native:initial:" + key + ":" + now); });
        SmartEngine.Frame frame = new SmartEngine.Frame(previous.signals(), previous.near(), now, previous.hour(), times);
        set(f.smart, "frame", frame); set(f.smart, "tapFrame", frame); set(f.smart, "tapFrameAt", now);
        set(f.smart, "tapMeasurement", "initial:" + now); set(f.smart, "tapFeatureMeasurements", measurements);
        set(f.smart, "frameFeatureMeasurements", measurements);
        VisitTracker tracker = new VisitTracker("learning-flow-boot");
        tracker.begin(get(f.smart, "observationEpoch") + ":" + get(f.smart, "tapSerial"), A, frame, measurements, now, now, wall, false);
        set(f.smart, "visits", tracker);
    }
    private static DailyLearning.Observation observation(String aid,SmartEngine.Frame frame,long wall,boolean settled) {
        return new DailyLearning.Observation(aid,frame,wall,settled,
            new EvidenceIdentity("unknown:"+wall,"unknown:"+wall,"","",EvidenceIdentity.Origin.UNATTRIBUTED));
    }
    private static DailyLearning.Observation observation(String aid,SmartEngine.Frame frame,long wall,boolean settled,EvidenceIdentity identity) {
        return new DailyLearning.Observation(aid,frame,wall,settled,identity);
    }
    private static EvidenceIdentity measuredPassive(String contact, String visit, String scan, SmartEngine.Frame frame) {
        Map<String,String> measurements = new HashMap<>();
        frame.signals().keySet().forEach(key -> measurements.put(key, scan + ":" + key));
        return new EvidenceIdentity(contact, visit, scan, "", EvidenceIdentity.Origin.PASSIVE, measurements);
    }
    @Before public void setup() throws Exception {
        f.setup();
        learningFixture(f);
        var keyguard = org.robolectric.Shadows.shadowOf(f.context.getSystemService(android.app.KeyguardManager.class));
        keyguard.setKeyguardLocked(true); keyguard.setIsKeyguardSecure(true);
        set(f.wallet, "activationController", new ActivationController(f.context.getSharedPreferences("repair066_control", 0), f.wallet.gate,
            aid -> new ActivationController.Session() {
                public boolean activate() { activations.add(aid); f.smart.activation(aid, 0, "ENABLE_PAY"); return true; }
                public boolean avoidChipRead() { return true; }
                public Bundle verify() { throw new AssertionError("Automatic contact must never probe the chip"); }
                public void close() {}
            }, "test", new ImmediateExecutor()));
    }
    @After public void cleanup() { f.cleanup(); }
    private void candidate(Map<String,Integer> scores, long revision) {
        Bundle b = f.event("CANDIDATE", ""); b.putString("session", ""); b.putLong("revision", revision);
        Bundle matches = new Bundle(); scores.forEach(matches::putInt); b.putBundle("matches", matches);
        f.smart.nativeEvent(b); f.idle();
    }
    @Test public void realDiagnosticPrefixTimelineKeepsCompanyInsteadOfExecutingVehicle() throws Exception {
        f.waitMs(227); candidate(Map.of(B, 98), 1);
        assertTrue(activations.isEmpty()); f.waitMs(577); assertTrue(activations.isEmpty());
        f.waitMs(1); candidate(Map.of(A, 100, B, 80), 2); f.waitMs(1000);
        assertTrue("Later company candidate must prevent early vehicle execution", activations.isEmpty());
        assertEquals(A, get(f.smart, "actual"));
    }
    @Test public void stableStrongCandidateExecutesOnceWhileLockedWithoutOpeningUi() {
        candidate(Map.of(B, 100), 1); f.waitMs(219); assertTrue(activations.isEmpty());
        f.waitMs(1); assertEquals(List.of(B), activations);
        candidate(Map.of(B, 100), 1); f.waitMs(1000); assertEquals(List.of(B), activations);
    }
    @Test public void completeTrialRequestExecutesWhileLockedWithoutPromotingItsTarget() throws Exception {
        set(f.smart,"nativeSessionKey","repair:complete");
        Bundle event=f.event("CANDIDATE",B),scores=new Bundle();scores.putInt(B,95);
        event.putString("session","repair:complete");
        event.putBundle("matches",scores);event.putBoolean("requestComplete",true);event.putLong("revision",1);
        event.putStringArrayList("requestEligible", Review060RegressionTest.requestEligible(f.smart, true));
        event.putLong("requestQualifiedAt",event.getLong("at"));event.putLong("requestObservedAt",event.getLong("at"));event.putLong("requestEpoch",0);
        Review060RegressionTest.Broker.candidate=event;
        f.smart.nativeEvent(event);f.idle();assertEquals(List.of(B),activations);
        f.waitMs(220);assertEquals(List.of(B),activations);
        assertFalse(((ReaderCandidates)get(f.smart,"readerCandidates")).ready(B,Set.of(A,B),SystemClock.elapsedRealtime()));
        assertTrue(((SmartEngine)get(f.smart,"engine")).samples.isEmpty());
    }
    @Test public void withdrawnPrefixDoesNotExecuteDelayedTask() {
        candidate(Map.of(B, 98), 1); f.waitMs(500); candidate(Map.of(), 2); f.waitMs(1000);
        assertTrue(activations.isEmpty());
    }
    @Test public void removalBeforeReadyCannotExecuteAfterOff() {
        candidate(Map.of(B, 98), 1); f.smart.nativeEvent(f.event("RF_OFF", "")); f.idle(); f.waitMs(1000);
        assertTrue(activations.isEmpty());
    }
    @Test public void staleContactHciCannotContaminateCurrentCardOrLearning() throws Exception {
        set(f.smart, "nativeSessionKey", "new");
        Bundle b = f.event("HCI", B); b.putString("session", "old"); f.smart.nativeEvent(b); f.idle();
        assertEquals(0L, get(f.smart, "nativeHciCount")); assertEquals("", get(f.smart, "tapExchangeAid"));
        b.putString("session", "new"); f.smart.nativeEvent(b); f.idle();
        assertEquals(1L, get(f.smart, "nativeHciCount")); assertEquals(B, get(f.smart, "tapExchangeAid"));
    }
    @Test public void fieldSummaryDistinguishesActivationFromLaterCandidateDecision() throws Exception {
        set(f.smart, "tapInitialAid", A); candidate(Map.of(B, 100), 1); f.waitMs(220);
        assertEquals(List.of(B), activations);
        set(f.smart, "effectiveChoice", "读卡器协议候选 · A");
        f.smart.nativeEvent(f.event("HCI", B)); f.idle(); f.settleSmart();
        String trace = f.smart.status().getString("eventTrace");
        assertTrue(trace.contains("进入=A、已下发=B、激活回调=B、最近HCI=B、最近决策=读卡器协议候选 · A"));
    }
    @Test public void protocolTraceAndUnconfirmedCountAreForwardedThroughRebuild() throws Exception {
        Bundle b = new Bundle(); b.putString("readerTrace", "#7 raw8 cmd3"); b.putInt("readerUnconfirmed", 9); b.putBoolean("readerPending", true);
        assertTrue((Boolean)invoke(f.smart, "rebuild", new Class<?>[]{Bundle.class}, b));
        invoke(f.smart, "publish", new Class<?>[]{String.class}, "test"); Bundle status = f.smart.status();
        assertEquals("#7 raw8 cmd3", status.getString("readerTrace"));
        assertEquals(9, status.getInt("readerUnconfirmed")); assertTrue(status.getBoolean("readerPending"));
    }
    @Test public void quietVisitStoresUnlabelledObservationAndCorrectionRetractsIt() throws Exception {
        f.smart.swipe(A); f.idle(); f.settleSmart();
        SmartEngine e = (SmartEngine)get(f.smart, "engine");
        assertTrue(e.samples.isEmpty());
        var pending = ((DailyLearning)get(f.smart, "daily")).tentative;
        assertEquals(1, pending.size());
        assertEquals(EvidenceIdentity.Origin.UNATTRIBUTED, pending.get(0).identity().origin());
        assertFalse(pending.get(0).settled());
        var scene = pending.get(0).frame();
        invoke(f.smart, "retractUnknown", new Class<?>[]{String.class, SmartEngine.Frame.class}, A, scene);
        assertTrue(e.samples.isEmpty()); assertTrue(((DailyLearning)get(f.smart, "daily")).tentative.isEmpty());
    }
    @Test public void unattributedCurrentPendingRowsCannotCreateNewSamples() throws Exception {
        long wall = ((java.util.function.LongSupplier)get(f.smart, "wallClock")).getAsLong();
        var scene = new SmartEngine.Frame(Map.of("w:saved", -50), Set.of(), SystemClock.elapsedRealtime(), 9);
        DailyLearning d = (DailyLearning)get(f.smart, "daily"); SmartEngine e = (SmartEngine)get(f.smart, "engine");
        d.tentative.add(observation(A, scene, wall, true));
        d.tentative.add(observation(B, scene, wall, false));
        invoke(f.smart, "save", new Class<?>[]{});
        for (int i = 0; i < 2; i++) {
            d.clear(); e.samples.clear(); invoke(f.smart, "load", new Class<?>[]{});
            assertEquals(2, d.tentative.size()); assertTrue(e.samples.isEmpty());
        }
    }
    @Test public void upgradedGroupingReconcilesPersistedQuietVisitsWithoutDuplicatingThem() throws Exception {
        f.waitMs(40000);
        long wall = ((java.util.function.LongSupplier)get(f.smart, "wallClock")).getAsLong();
        long now = SystemClock.elapsedRealtime();
        DailyLearning d = (DailyLearning)get(f.smart, "daily"); SmartEngine e = (SmartEngine)get(f.smart, "engine");
        var first = new SmartEngine.Frame(Map.of("w:one", -50, "w:two", -65, "w:three", -60, "w:old", -80), Set.of(), now - 30000, 9);
        var second = new SmartEngine.Frame(Map.of("w:one", -49, "w:two", -64, "w:three", -59, "w:new", -80), Set.of(), now - 10000, 9);
        d.tentative.add(observation(B, first, wall - 30000, true,
            measuredPassive("contact-one", "visit-one", "scan-one", first)));
        d.tentative.add(observation(B, second, wall - 10000, true,
            measuredPassive("contact-two", "visit-two", "scan-two", second)));
        invoke(f.smart, "save", new Class<?>[]{});
        for (int i = 0; i < 2; i++) {
            d.clear(); e.samples.clear(); invoke(f.smart, "load", new Class<?>[]{});
            assertTrue(d.tentative.isEmpty()); assertEquals(2, e.samples.size());
            assertTrue(e.samples.stream().allMatch(s -> s.inferred() && s.settled()));
            assertEquals(List.of(wall - 30000, wall - 10000), e.samples.stream().map(SmartEngine.Sample::time).toList());
        }
    }

    @Test public void persistedTwoApLargeShiftDoesNotBecomeAnEstablishedSceneDuringLoad() throws Exception {
        f.waitMs(40000);
        long wall = ((java.util.function.LongSupplier)get(f.smart, "wallClock")).getAsLong();
        long now = SystemClock.elapsedRealtime();
        DailyLearning d = (DailyLearning)get(f.smart, "daily"); SmartEngine e = (SmartEngine)get(f.smart, "engine");
        var first = new SmartEngine.Frame(Map.of("w:one", -50, "w:two", -65, "w:old", -80), Set.of(), now - 30000, 9);
        var second = new SmartEngine.Frame(Map.of("w:one", -38, "w:two", -53, "w:new", -80), Set.of(), now - 10000, 9);
        d.tentative.add(observation(B, first, wall - 30000, true,
            measuredPassive("shift-one", "visit-one", "scan-one", first)));
        d.tentative.add(observation(B, second, wall - 10000, true,
            measuredPassive("shift-two", "visit-two", "scan-two", second)));
        invoke(f.smart, "save", new Class<?>[]{}); d.clear(); e.samples.clear(); invoke(f.smart, "load", new Class<?>[]{});
        assertEquals(2, d.tentative.size()); assertTrue(e.samples.stream().noneMatch(LearningMemory::established));
    }

    @Test public void recoveryRejectsRestrictedUnfinishedFutureExpiredAndContextlessRows() throws Exception {
        long wall = ((java.util.function.LongSupplier)get(f.smart, "wallClock")).getAsLong(), now = SystemClock.elapsedRealtime();
        SmartEngine.Frame frame = new SmartEngine.Frame(Map.of("w:stored", -50), Set.of(), now, 9);
        DailyLearning daily = (DailyLearning)get(f.smart, "daily"); SmartEngine engine = (SmartEngine)get(f.smart, "engine");
        for (var source : List.of(EvidenceIdentity.Origin.MODEL, EvidenceIdentity.Origin.EXPLORATION, EvidenceIdentity.Origin.UNATTRIBUTED))
            daily.tentative.add(observation(A, frame, wall, true,
                new EvidenceIdentity("c:" + source, "v:" + source, "m:" + source, "execution:" + source, source)));
        daily.tentative.add(observation(A, frame, wall, false));
        daily.tentative.add(observation(A, frame, wall + 86400000L, true));
        daily.tentative.add(observation(A, frame, wall - 8 * 86400000L, true));
        daily.tentative.add(observation(A,
            new SmartEngine.Frame(Map.of("t:region", -80), Set.of(), now, 9), wall, true));
        var original = List.copyOf(daily.tentative);
        invoke(f.smart, "save", new Class<?>[]{}); daily.clear(); engine.samples.clear(); invoke(f.smart, "load", new Class<?>[]{});
        assertTrue(engine.samples.isEmpty()); assertEquals(original, daily.tentative);
    }

    @Test public void repeatedLoadDoesNotMultiplyUnattributedEvidenceSupport() throws Exception {
        long wall = ((java.util.function.LongSupplier)get(f.smart, "wallClock")).getAsLong();
        var original = observation(A,
            new SmartEngine.Frame(Map.of("w:saved", -50), Set.of(), SystemClock.elapsedRealtime(), 9), wall, true);
        DailyLearning daily = (DailyLearning)get(f.smart, "daily"); SmartEngine engine = (SmartEngine)get(f.smart, "engine");
        daily.tentative.add(original); daily.tentative.add(original);
        invoke(f.smart, "save", new Class<?>[]{}); daily.clear(); engine.samples.clear(); invoke(f.smart, "load", new Class<?>[]{});
        assertTrue(engine.samples.isEmpty());
        invoke(f.smart, "load", new Class<?>[]{});
        assertEquals(0, LearningMemory.independent(engine.samples).size());
        assertTrue(engine.samples.stream().allMatch(s -> s.time() == wall && s.identity().origin()==EvidenceIdentity.Origin.UNATTRIBUTED && s.inferred() && !s.settled()));
        assertTrue(daily.tentative.stream().allMatch(original::equals));
    }

    @Test public void missingOrBrokenSaltCannotRunLegacyWeakRecovery() throws Exception {
        long wall = ((java.util.function.LongSupplier)get(f.smart, "wallClock")).getAsLong();
        DailyLearning daily = (DailyLearning)get(f.smart, "daily"); SmartEngine engine = (SmartEngine)get(f.smart, "engine");
        daily.tentative.add(observation(A,
            new SmartEngine.Frame(Map.of("w:saved", -50), Set.of(), SystemClock.elapsedRealtime(), 9), wall, true));
        invoke(f.smart, "save", new Class<?>[]{});
        var prefs = (android.content.SharedPreferences)get(f.smart, "prefs"); String encoded = prefs.getString("model", "");
        for (String salt : List.of("", "broken-salt")) {
            assertTrue(prefs.edit().putString("salt", salt).commit()); daily.clear(); engine.samples.clear();
            invoke(f.smart, "load", new Class<?>[]{});
            assertTrue(engine.samples.isEmpty()); assertTrue(daily.tentative.isEmpty()); assertEquals(encoded, prefs.getString("model", ""));
        }
    }

    @Test public void corruptPendingIdentityCannotFallBackToLegacyRecovery() throws Exception {
        long wall = ((java.util.function.LongSupplier)get(f.smart, "wallClock")).getAsLong();
        DailyLearning daily = (DailyLearning)get(f.smart, "daily"); SmartEngine engine = (SmartEngine)get(f.smart, "engine");
        daily.tentative.add(observation(A,
            new SmartEngine.Frame(Map.of("w:saved", -50), Set.of(), SystemClock.elapsedRealtime(), 9), wall, true));
        invoke(f.smart, "save", new Class<?>[]{});
        var prefs = (android.content.SharedPreferences)get(f.smart, "prefs");
        var model = new org.json.JSONObject(prefs.getString("model", ""));
        model.getJSONArray("pending").getJSONObject(0).getJSONObject("identity").put("origin", "INVALID_SOURCE");
        String encoded = model.toString(); assertTrue(prefs.edit().putString("model", encoded).commit());
        daily.clear(); engine.samples.clear(); invoke(f.smart, "load", new Class<?>[]{});
        assertTrue(engine.samples.isEmpty()); assertTrue(daily.tentative.isEmpty()); assertEquals(encoded, prefs.getString("model", ""));
    }

    @Test public void failedModelEnvelopeDoesNotRunRecoveryOnExistingLivePending() throws Exception {
        long wall = ((java.util.function.LongSupplier)get(f.smart, "wallClock")).getAsLong();
        DailyLearning daily = (DailyLearning)get(f.smart, "daily"); SmartEngine engine = (SmartEngine)get(f.smart, "engine");
        daily.tentative.add(observation(A,
            new SmartEngine.Frame(Map.of("w:live", -50), Set.of(), SystemClock.elapsedRealtime(), 9), wall, true));
        var prefs = (android.content.SharedPreferences)get(f.smart, "prefs"); assertTrue(prefs.edit().putString("model", "{").commit());
        invoke(f.smart, "load", new Class<?>[]{});
        assertTrue(engine.samples.isEmpty()); assertEquals(1, daily.tentative.size()); assertEquals("{", prefs.getString("model", ""));
    }

}
