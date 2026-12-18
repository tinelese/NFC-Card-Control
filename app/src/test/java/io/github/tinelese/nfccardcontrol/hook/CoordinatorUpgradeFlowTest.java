package io.github.tinelese.nfccardcontrol.hook;

import android.content.*;
import android.content.pm.*;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Source-level regression scenarios. Fake sessions never contact a card service. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class CoordinatorUpgradeFlowTest {
    private static final String A = "0102030405", B = "060708090A";
    private final Review060RegressionTest fixture = new Review060RegressionTest();
    private SmartCoordinator smart;
    @Before public void setup() throws Exception {
        org.robolectric.shadows.ShadowBinder.setCallingUid(android.os.Process.myUid());
        fixture.setup(); smart = fixture.smart;
    }
    @After public void cleanup() { fixture.cleanup(); }
    private static Object get(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(target);
    }
    private static void set(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name); field.setAccessible(true); field.set(target, value);
    }
    private static long now() { return SystemClock.elapsedRealtime(); }
    private String readerMeasurement(String raw) throws Exception {
        Method hash = SmartCoordinator.class.getDeclaredMethod("hash", String.class); hash.setAccessible(true);
        return "r:" + hash.invoke(smart, raw);
    }
    public enum ParsedKind { NonTransaction, TransCard }
    public static class ParsedEvent {
        public ParsedKind kind = ParsedKind.NonTransaction;
        public String e() { return A; }
    }
    private void parserTypes() throws Exception {
        ClassLoader original = (ClassLoader)get(smart, "loader");
        set(smart, "loader", new ClassLoader(original) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                // Preserve the fixture's public loadClass aliases; default parent
                // delegation calls the protected overload and bypasses those aliases.
                return name.equals("com.miui.tsmclient.hcievent.HciEventInfo$b") ? ParsedKind.class : original.loadClass(name);
            }
        });
    }
    private void newAttempt() throws Exception {
        Method begin = SmartCoordinator.class.getDeclaredMethod("beginSelectedAttempt", String.class); begin.setAccessible(true); begin.invoke(smart, A);
    }
    private void nativeHci(String contact, byte[] payload, long at) throws Exception {
        assertTrue("The HCI target must remain in the loaded card set: " + smart.status(), ((Set<?>)get(smart, "accessAids")).contains(A));
        assertEquals("The real RF ingress must bind the HCI contact", contact, get(smart, "nativeSessionKey"));
        assertTrue("HCI acquisition time cannot be in the future", at <= now());
        long before = (Long)get(smart, "nativeHciCount");
        Bundle hci = event("HCI", A, contact, at); hci.putString("fingerprint", HciFingerprint.of(new byte[]{1,2,3,4,5}, payload));
        smart.nativeEvent(hci);
        assertEquals("A current eligible HCI must enter the native path", before + 1, ((Long)get(smart, "nativeHciCount")).longValue());
    }
    private RfSession rf() throws Exception { return (RfSession)get(smart, "rfSession"); }
    private TapExplorer explorer() throws Exception { return (TapExplorer)get(smart, "explorer"); }
    private static Bundle event(String type, String value, String session, long at) {
        Bundle result = new Bundle(); result.putString("type", type); result.putString("value", value);
        result.putString("session", session); result.putLong("at", at); result.putLong("revision",0); return result;
    }
    private static Bundle candidate(String session, long revision, long at, String scene, String measurement) {
        Bundle result = event("CANDIDATE", "", session, at); result.putLong("revision", revision);
        result.putLong("readerLearningGeneration", 0);
        Bundle matches = new Bundle(); matches.putInt(A, 80); matches.putInt(B, 80);
        result.putBundle("matches", matches); result.putString("scene", scene); result.putString("measurement", measurement);
        result.putBoolean("evidenceReady", false); result.putBoolean("requestComplete",false);
        result.putStringArrayList("requestConflicts", new java.util.ArrayList<>()); result.putLong("requestConflictAt", -1);
        result.putStringArrayList("requestEligible", new ArrayList<>());
        result.putLong("requestQualifiedAt",-1);result.putLong("requestObservedAt",-1);result.putLong("requestEpoch",-1);
        result.putString("detail", "fixture");return result;
    }
    private void startContact(String session) throws Exception {
        rf().finish(); set(smart, "rfActive", false); set(smart, "nativeSessionKey", "");
        smart.nativeEvent(event("RF_ON", "", session, now())); fixture.idle();
        assertEquals(session, get(smart, "nativeSessionKey"));
    }
    private EnvironmentProvider realProvider() throws Exception {
        for (String packageName : List.of(Contract.WALLET, Contract.NFC)) {
            PackageInfo info = new PackageInfo(); info.packageName = packageName;
            info.versionName = packageName.equals(Contract.WALLET) ? Contract.WALLET_VERSION : "17";
            info.setLongVersionCode(packageName.equals(Contract.WALLET) ? Contract.WALLET_CODE : 37);
            info.applicationInfo = new ApplicationInfo(); info.applicationInfo.packageName = packageName;
            info.applicationInfo.uid = Binder.getCallingUid();
            shadowOf(fixture.context.getPackageManager()).installPackage(info);
        }
        EnvironmentProvider provider = Robolectric.buildContentProvider(EnvironmentProvider.class).create().get();
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY, provider);
        return provider;
    }
    private static Bundle execution(String aid, String id, long at, String source, String stage, String session) {
        Bundle result = new Bundle(); result.putString("aid", aid); result.putString("id", id); result.putLong("at", at);
        result.putString("source", source); result.putString("stage", stage); result.putString("session", session);
        result.putString("epoch", "fixture-wallet"); result.putLong("sequence", at); return result;
    }
    private static Bundle execution(String aid, String id, long at, String source, String stage, String session, String epoch, long sequence) {
        Bundle result = execution(aid, id, at, source, stage, session);
        result.putString("epoch", epoch); result.putLong("sequence", sequence); return result;
    }
    private static Bundle visit(String origin, long at, String epoch, long sequence) {
        Bundle result = new Bundle(); result.putString("contact", "native:ordered"); result.putString("aid", B);
        result.putString("origin", origin); result.putString("episode", "request"); result.putLong("at", at);
        result.putString("epoch", epoch); result.putLong("sequence", sequence); return result;
    }
    private static Bundle providerVisit(EnvironmentProvider provider) {
        ArrayList<Bundle> sources = provider.call("readerConfig", null, null).getParcelableArrayList("visitSources");
        assertNotNull(sources); assertEquals(1, sources.size()); return sources.get(0);
    }
    private static class ImmediateExecutor extends AbstractExecutorService {
        boolean stopped;
        public void shutdown() { stopped = true; }
        public List<Runnable> shutdownNow() { stopped = true; return List.of(); }
        public boolean isShutdown() { return stopped; }
        public boolean isTerminated() { return stopped; }
        public boolean awaitTermination(long timeout, TimeUnit unit) { return stopped; }
        public void execute(Runnable task) { task.run(); }
    }
    private record VersionRun(ActivationController controller, AtomicInteger calls, AtomicBoolean before, AtomicBoolean after) {}
    private VersionRun versionController(String nativeAid) throws Exception {
        AtomicInteger calls = new AtomicInteger(); AtomicBoolean before = new AtomicBoolean(), after = new AtomicBoolean();
        var prefs = fixture.context.getSharedPreferences("coordinator_state_version", 0); prefs.edit().clear().commit();
        ActivationController controller = new ActivationController(prefs, fixture.wallet.gate, aid -> new ActivationController.Session() {
            public boolean activate() { calls.incrementAndGet(); return true; }
            public boolean activate(java.util.function.BooleanSupplier admission) throws Exception {
                before.set(admission.getAsBoolean());
                smart.activation(nativeAid, 0, "ENABLE_PAY");
                after.set(admission.getAsBoolean());
                if (!after.get()) throw new ActivationController.NotExecuted();
                return activate();
            }
            public Bundle verify() { throw new AssertionError("Automatic/prepare requests must not probe the chip"); }
            public void close() {}
        }, "card-state-test", new ImmediateExecutor());
        set(fixture.wallet, "activationController", controller);
        return new VersionRun(controller, calls, before, after);
    }
    private void readyProtocolCandidate() {
        Bundle ready = candidate("native:version", 1, now(), "reader-b", "batch:version"); ready.putString("value", B);
        Bundle matches = new Bundle(); matches.putInt(B, 98); ready.putBundle("matches", matches); ready.putBoolean("evidenceReady", true);
        Review060RegressionTest.Broker.candidate = ready; smart.nativeEvent(ready); fixture.idle();
    }
    @Test public void delayedOnAfterOffTimerKeepsTheSameTapClaimAndDeadline() throws Exception {
        startContact("native:one"); long serial = (Long)get(smart, "tapSerial"), started = (Long)get(smart, "tapStarted");
        long fields = (Long)get(smart, "acceptedFields");
        rf().readerCandidate(now()); assertTrue(rf().claim(now())); set(smart, "selectionLocked", true);
        fixture.waitMs(50); long off = now(); smart.nativeEvent(event("RF_OFF", "", "native:one", off)); fixture.idle();
        fixture.waitMs(400); assertFalse((Boolean)get(smart, "rfActive"));
        // Physical gap is 100 ms; delivery is delayed until after the 350 ms OFF timer.
        smart.nativeEvent(event("RF_ON", "", "native:one", off + 100)); fixture.idle();
        assertEquals(serial, ((Long)get(smart, "tapSerial")).longValue());
        assertEquals(fields, ((Long)get(smart, "acceptedFields")).longValue());
        assertEquals(started, ((Long)get(smart, "tapStarted")).longValue());
        assertTrue((Boolean)get(smart, "rfActive")); assertTrue(rf().canDeliver(now()));
        assertFalse(rf().claim(now())); assertFalse(rf().canDeliver(started + 5001)); assertFalse(explorer().retrying());
    }
    @Test public void changedNativeSessionWithoutOffRecoversWithoutAnExplorationVote() throws Exception {
        startContact("native:one"); long serial = (Long)get(smart, "tapSerial");
        assertTrue(rf().claim(now())); fixture.waitMs(50);
        smart.nativeEvent(event("RF_ON", "", "native:two", now())); fixture.idle();
        assertEquals(serial + 1, ((Long)get(smart, "tapSerial")).longValue());
        assertEquals("native:two", get(smart, "nativeSessionKey")); assertTrue((Boolean)get(smart, "rfActive"));
        assertFalse(rf().canDeliver(now())); assertFalse(explorer().retrying());
        assertEquals("", explorer().next(now(), A, List.of(A, B), (SmartEngine.Frame)get(smart, "frame"), false, false));
        assertEquals(0L, ((Long)get(smart, "simpleSwitches")).longValue());
    }
    @Test public void changedNativeSessionDuringShortPendingOffCannotRemainPinnedToTheOldKey() throws Exception {
        startContact("native:one"); long serial = (Long)get(smart, "tapSerial");
        smart.nativeEvent(event("RF_OFF", "", "native:one", now())); fixture.idle(); fixture.waitMs(100);
        assertTrue((Long)get(smart, "pendingOffAt") >= 0);
        smart.nativeEvent(event("RF_ON", "", "native:two", now())); fixture.idle();
        assertEquals(serial + 1, ((Long)get(smart, "tapSerial")).longValue());
        assertEquals("native:two", get(smart, "nativeSessionKey")); assertTrue((Boolean)get(smart, "rfActive"));
        assertEquals(-1L, ((Long)get(smart, "pendingOffAt")).longValue()); assertFalse(explorer().retrying());
        assertFalse(rf().canDeliver(now()));
        fixture.waitMs(300); assertTrue((Boolean)get(smart, "rfActive")); // Old OFF timer is obsolete.
    }
    @Test public void olderCandidatesCannotRollbackSceneOrMeasurementEvenBeforeWorkerDrains() throws Exception {
        startContact("native:one"); long at = now();
        smart.nativeEvent(candidate("native:one", 2, at, "latest-scene", "batch:two"));
        smart.nativeEvent(candidate("native:one", 1, at, "old-scene", "batch:one"));
        smart.nativeEvent(candidate("native:one", 2, at - 1, "old-time", "batch:older"));
        fixture.idle();
        assertEquals("latest-scene", get(smart, "observedReader")); assertEquals("batch:two", get(smart, "readerMeasurement"));
        assertEquals(2L, ((Long)get(smart, "nativeCandidateRevision")).longValue());
        assertEquals(at, ((Long)get(smart, "observedReaderAt")).longValue());
        assertEquals("", ((ReaderCandidates)get(smart, "readerCandidates")).choose(Set.of(A, B), now()));
    }
    @Test public void providerKeepsLatestCandidateAcrossOldRevisionAndForeignContact() throws Exception {
        EnvironmentProvider provider = realProvider(); long at = now();
        Bundle publisher = new Bundle();
        publisher.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA);
        publisher.putString("readerLearningEpoch", "native");
        publisher.putLong("readerLearningStarted", SystemClock.elapsedRealtimeNanos());
        assertTrue(provider.call("readerConfig", null, publisher).getBoolean("readerLearningAccepted"));
        provider.call("readerEvent", null, event("RF_ON", "", "native:two", at));
        provider.call("readerEvent", null, candidate("native:two", 2, at, "latest-scene", "batch:two"));
        provider.call("readerEvent", null, candidate("native:two", 1, at, "old-scene", "batch:one"));
        provider.call("readerEvent", null, candidate("native:one", 3, at, "foreign-scene", "batch:foreign"));
        Bundle missingGeneration = candidate("native:two", 3, at, "missing-generation", "batch:missing");
        missingGeneration.remove("readerLearningGeneration"); provider.call("readerEvent", null, missingGeneration);
        Bundle wrongGeneration = candidate("native:two", 3, at, "foreign-generation", "batch:other-generation");
        wrongGeneration.putLong("readerLearningGeneration", 1); provider.call("readerEvent", null, wrongGeneration);
        Bundle access = new Bundle(); access.putInt("candidateSchema", EnvironmentProvider.CANDIDATE_SCHEMA);
        Bundle state = provider.call("readerCandidateState", null, access);
        assertEquals("native:two", state.getString("session")); assertEquals(2, state.getLong("revision"));
        assertEquals("latest-scene", state.getString("scene")); assertEquals("batch:two", state.getString("measurement"));
    }
    @Test public void providerAcceptsLateSameRequestRevocationButNeverClearsANewerRequest() throws Exception {
        EnvironmentProvider provider = realProvider(); long firstAt = now(); String first = UUID.randomUUID().toString();
        Bundle older = execution(A, first, firstAt, "prediction", "started", "native:one");
        provider.call("readerExecution", null, older);
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(31));
        older.putString("stage", "revoked"); provider.call("readerExecution", null, older);
        Bundle revoked = provider.call("readerConfig", null, null);
        assertEquals(first, revoked.getString("executionId")); assertEquals(firstAt, revoked.getLong("executionAt"));
        assertEquals("revoked", revoked.getString("executionStage")); assertFalse(revoked.containsKey("predictedAid"));
        String newer = UUID.randomUUID().toString();
        provider.call("readerExecution", null, execution(B, newer, now(), "manual", "started", "native:two"));
        provider.call("readerExecution", null, older);
        Bundle current = provider.call("readerConfig", null, null);
        assertEquals(newer, current.getString("executionId")); assertEquals(B, current.getString("executionAid"));
        assertEquals("started", current.getString("executionStage"));
    }
    @Test public void providerUsesSequenceForSameMillisecondCancelThenNewManualRequest() throws Exception {
        EnvironmentProvider provider = realProvider(); long at = now(); String first = UUID.randomUUID().toString();
        Bundle older = execution(A, first, at, "prediction", "started", "native:one");
        older.putString("epoch", "wallet:one"); older.putLong("sequence", 1); provider.call("readerExecution", null, older);
        older.putString("stage", "revoked"); provider.call("readerExecution", null, older);
        String second = UUID.randomUUID().toString();
        Bundle newer = execution(B, second, at, "manual", "started", "native:one");
        newer.putString("epoch", "wallet:one"); newer.putLong("sequence", 2); provider.call("readerExecution", null, newer);
        Bundle current = provider.call("readerConfig", null, null);
        assertEquals(second, current.getString("executionId")); assertEquals(at, current.getLong("executionAt"));
        assertEquals(2, current.getLong("executionSequence")); assertEquals("started", current.getString("executionStage"));
        provider.call("readerExecution", null, older);
        assertEquals(second, provider.call("readerConfig", null, null).getString("executionId"));
        Bundle foreign = execution(A, UUID.randomUUID().toString(), at, "prediction", "started", "native:one");
        foreign.putString("epoch", "wallet:other"); foreign.putLong("sequence", 100); provider.call("readerExecution", null, foreign);
        assertEquals(second, provider.call("readerConfig", null, null).getString("executionId"));
    }
    @Test public void providerAcceptsNewSequenceWithEarlierCapturedExecutionTimeButRejectsOldReplay() throws Exception {
        EnvironmentProvider provider = realProvider(); long base = now();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(20));
        Bundle first = execution(A, "first", base + 20, "prediction", "started", "native:ordered", "wallet:one", 1);
        provider.call("readerExecution", null, first);
        provider.call("readerExecution", null, execution(B, "second", base + 10, "manual", "started", "native:ordered", "wallet:one", 2));
        Bundle current = provider.call("readerConfig", null, null);
        assertEquals("second", current.getString("executionId")); assertEquals(B, current.getString("executionAid"));
        assertEquals(base + 10, current.getLong("executionAt")); assertEquals(2, current.getLong("executionSequence"));
        provider.call("readerExecution", null, first);
        assertEquals("second", provider.call("readerConfig", null, null).getString("executionId"));
    }
    @Test public void providerEpochAndLegacySwitchesNeedAnUnreducedTimeHighWatermark() throws Exception {
        EnvironmentProvider provider = realProvider(); long base = now();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(21));
        provider.call("readerExecution", null, execution(A, "first", base + 20, "prediction", "started", "native:ordered", "wallet:one", 1));
        provider.call("readerExecution", null, execution(B, "second", base + 10, "manual", "started", "native:ordered", "wallet:one", 2));
        for (long at : new long[]{base + 15, base + 20}) {
            provider.call("readerExecution", null, execution(A, "foreign", at, "prediction", "started", "native:ordered", "wallet:two", 100));
            provider.call("readerExecution", null, execution(A, "legacy", at, "prediction", "started", "native:ordered"));
            assertEquals("second", provider.call("readerConfig", null, null).getString("executionId"));
        }
        provider.call("readerExecution", null, execution(A, "third", base + 21, "manual", "started", "native:ordered", "wallet:two", 1));
        provider.call("readerExecution", null, execution(B, "old-epoch", base + 20, "prediction", "started", "native:ordered", "wallet:one", 1000));
        assertEquals("third", provider.call("readerConfig", null, null).getString("executionId"));
    }
    @Test public void providerCancelledRequestCannotReenterWithANewSequenceOrAnotherEpoch() throws Exception {
        EnvironmentProvider provider = realProvider(); long base = now();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(21));
        Bundle cancelled = execution(A, "cancelled", base + 20, "prediction", "started", "native:ordered", "wallet:one", 1);
        provider.call("readerExecution", null, cancelled); cancelled.putString("stage", "revoked");
        provider.call("readerExecution", null, cancelled); provider.call("readerExecution", null, cancelled);
        assertEquals("revoked", provider.call("readerConfig", null, null).getString("executionStage"));
        provider.call("readerExecution", null, execution(B, "newer", base + 10, "manual", "started", "native:ordered", "wallet:one", 2));
        provider.call("readerExecution", null, cancelled);
        provider.call("readerExecution", null, execution(A, "cancelled", base + 20, "prediction", "started", "native:ordered", "wallet:one", 3));
        provider.call("readerExecution", null, execution(A, "cancelled", base + 21, "prediction", "started", "native:ordered", "wallet:two", 100));
        Bundle current = provider.call("readerConfig", null, null);
        assertEquals("newer", current.getString("executionId")); assertEquals("started", current.getString("executionStage"));
    }
    @Test public void providerSequenceAuthorityDoesNotRelaxFreshnessOrImmutableRevocationFields() throws Exception {
        EnvironmentProvider provider = realProvider();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(40)); long at = now();
        Bundle exact = execution(B, "current", at, "manual", "started", "native:ordered", "wallet:one", 5);
        provider.call("readerExecution", null, exact);
        provider.call("readerExecution", null, execution(A, "future", at + 1, "prediction", "started", "native:ordered", "wallet:one", 6));
        provider.call("readerExecution", null, execution(A, "stale", at - 30001, "prediction", "started", "native:ordered", "wallet:one", 7));
        for (String field : List.of("aid", "session", "source", "epoch")) {
            Bundle bad = new Bundle(exact); bad.putString("stage", "revoked");
            bad.putString(field, field.equals("aid") ? A : field.equals("source") ? "prediction" : "other");
            provider.call("readerExecution", null, bad);
            assertEquals("started", provider.call("readerConfig", null, null).getString("executionStage"));
        }
        Bundle wrongSequence = new Bundle(exact); wrongSequence.putString("stage", "revoked"); wrongSequence.putLong("sequence", 6);
        provider.call("readerExecution", null, wrongSequence);
        assertEquals("current", provider.call("readerConfig", null, null).getString("executionId"));
        assertEquals("started", provider.call("readerConfig", null, null).getString("executionStage"));
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(31));
        exact.putString("stage", "revoked"); provider.call("readerExecution", null, exact);
        assertEquals("revoked", provider.call("readerConfig", null, null).getString("executionStage"));
    }
    @Test public void providerVisitSequenceKeepsSourceTimeAndRejectsOldEpochAfterClockInversion() throws Exception {
        EnvironmentProvider provider = realProvider(); long base = now();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(21));
        Bundle first = visit("MANUAL", base + 20, "wallet:one", 1); provider.call("readerVisit", null, first);
        provider.call("readerVisit", null, visit("MODEL", base + 10, "wallet:one", 2));
        assertEquals("MODEL", providerVisit(provider).getString("origin")); assertEquals(base + 10, providerVisit(provider).getLong("at"));
        provider.call("readerVisit", null, first); assertEquals("MODEL", providerVisit(provider).getString("origin"));
        provider.call("readerVisit", null, visit("MANUAL", base + 15, "wallet:two", 100));
        assertEquals("wallet:one", providerVisit(provider).getString("epoch"));
        provider.call("readerVisit", null, visit("MANUAL", base + 21, "wallet:two", 1));
        provider.call("readerVisit", null, visit("MANUAL", base + 20, "wallet:one", 1000));
        assertEquals("wallet:two", providerVisit(provider).getString("epoch")); assertEquals(base + 21, providerVisit(provider).getLong("at"));
    }
    @Test public void providerSameTimeEpochAmbiguityWithdrawsPermissionWithoutReplacingTheStamp() throws Exception {
        EnvironmentProvider provider = realProvider(); long at = now();
        Bundle first = visit("PASSIVE", at, "wallet:one", 1); provider.call("readerVisit", null, first);
        provider.call("readerVisit", null, visit("MANUAL", at, "wallet:two", 100));
        Bundle withdrawn = providerVisit(provider);
        assertEquals("UNATTRIBUTED", withdrawn.getString("origin")); assertEquals("wallet:one", withdrawn.getString("epoch"));
        assertEquals(at, withdrawn.getLong("at")); assertEquals(1, withdrawn.getLong("sequence"));
        assertEquals("request", withdrawn.getString("episode")); assertEquals(B, withdrawn.getString("aid"));
        provider.call("readerVisit", null, first); assertEquals("UNATTRIBUTED", providerVisit(provider).getString("origin"));
    }
    @Test public void manualExecutionMarkerExistsAtHardwareInvocationWithoutCreatingASuccessLabel() throws Exception {
        startContact("native:manual"); EnvironmentProvider provider = realProvider(); String id = UUID.randomUUID().toString();
        AtomicInteger calls = new AtomicInteger(); AtomicReference<Bundle> markerAtCall = new AtomicReference<>();
        var prefs = fixture.context.getSharedPreferences("coordinator_manual_control", 0); prefs.edit().clear().commit();
        ActivationController controller = new ActivationController(prefs, fixture.wallet.gate, aid -> new ActivationController.Session() {
            public boolean activate() { markerAtCall.set(provider.call("readerConfig", null, null)); calls.incrementAndGet(); return true; }
            public boolean avoidChipRead() { return true; }
            public Bundle verify() { throw new AssertionError("Active-field manual execution must not probe the chip"); }
            public void close() {}
        }, "manual-test", new ImmediateExecutor());
        set(fixture.wallet, "activationController", controller);
        fixture.wallet.activate(fixture.context, id, B, "manual", smart.manualAdmission(B, id),
            () -> smart.manualPending(B, id), smart::manualCompleted);
        fixture.idle(); Bundle marker = markerAtCall.get();
        assertEquals(1, calls.get()); assertNotNull(marker); assertEquals(id, marker.getString("executionId"));
        assertEquals(B, marker.getString("executionAid")); assertEquals("manual", marker.getString("executionSource"));
        assertEquals("started", marker.getString("executionStage")); assertEquals("native:manual", marker.getString("executionSession"));
        assertFalse(marker.getString("executionEpoch", "").isEmpty()); assertTrue(marker.getLong("executionSequence") > 0);
        assertTrue(marker.getLong("executionAt", -1) >= (Long)get(smart, "tapStarted"));
        assertTrue(marker.getLong("executionAt") <= now());
        assertEquals("SERVICE_ACCEPTED", controller.status(id).getString("stage"));
        assertEquals(0L, ((Long)get(smart, "parsedSuccesses")).longValue());
        assertTrue(((ObservationLedger)get(smart, "observations")).visits.isEmpty());
    }
    @Test public void supersededManualRequestRevokesItsMarkerBeforeAnyHardwareCall() throws Exception {
        startContact("native:manual"); EnvironmentProvider provider = realProvider(); String id = UUID.randomUUID().toString();
        AtomicInteger calls = new AtomicInteger();
        var prefs = fixture.context.getSharedPreferences("coordinator_manual_cancel", 0); prefs.edit().clear().commit();
        ActivationController controller = new ActivationController(prefs, fixture.wallet.gate, aid -> new ActivationController.Session() {
            public boolean activate() { calls.incrementAndGet(); return true; }
            public boolean activate(java.util.function.BooleanSupplier admission) throws Exception {
                smart.manualPending(A, UUID.randomUUID().toString());
                if (!admission.getAsBoolean()) throw new ActivationController.NotExecuted();
                return activate();
            }
            public Bundle verify() { throw new AssertionError("No activation occurred"); }
            public void close() {}
        }, "manual-cancel", new ImmediateExecutor());
        set(fixture.wallet, "activationController", controller);
        fixture.wallet.activate(fixture.context, id, B, "manual", smart.manualAdmission(B, id),
            () -> smart.manualPending(B, id), smart::manualCompleted);
        fixture.idle(); Bundle marker = provider.call("readerConfig", null, null);
        assertEquals(0, calls.get()); assertEquals("CANCELLED", controller.status(id).getString("stage"));
        assertFalse(controller.status(id).getBoolean("activationStarted")); assertEquals(id, marker.getString("executionId"));
        assertEquals("revoked", marker.getString("executionStage")); assertEquals(A, get(smart, "manualAid"));
    }
    @Test public void transactionWithoutAidNeverBorrowsActualCardForLearning() throws Exception {
        startContact("native:unknown"); assertEquals(A, get(smart, "actual"));
        smart.nfcIntent(fixture.context, new Intent("com.miui.nfc.action.TRANSACTION")); fixture.idle();
        smart.nativeEvent(event("RF_OFF", "", "native:unknown", now())); fixture.idle(); fixture.waitMs(14000);
        assertEquals(A, get(smart, "actual")); assertEquals("", get(smart, "tapExchangeAid"));
        assertEquals(0L, ((Long)get(smart, "unknownExchanges")).longValue());
        assertEquals(0L, ((Long)get(smart, "parsedSuccesses")).longValue());
        assertTrue(((ObservationLedger)get(smart, "observations")).visits.isEmpty());
        assertTrue(((DailyLearning)get(smart, "daily")).tentative.isEmpty());
        assertTrue(((SmartEngine)get(smart, "engine")).samples.isEmpty());
    }
    @Test public void delayedNativeHciCannotUseRadioOrReaderCapturedAfterItsEventTime() throws Exception {
        startContact("native:delayed"); long eventAt = now();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(100));
        SmartEngine.Frame later = new SmartEngine.Frame(Map.of("w:after", -40), Set.of(), now(), 9);
        set(smart, "frame", later); set(smart, "tapFrame", later); set(smart, "tapFrameAt", now());
        set(smart, "frameMeasurement", "radio:after"); set(smart, "tapMeasurement", "radio:after");
        smart.nativeEvent(candidate("native:delayed", 1, now(), "reader-after", "batch:after")); fixture.idle();
        // The fixture broker supplies no receivedAt history, so captureBeforeEvidence must fail closed.
        smart.nativeEvent(event("HCI", A, "native:delayed", eventAt)); fixture.idle();
        assertEquals(DailyLearning.Evidence.REPORTED, get(smart, "tapEvidence"));
        SmartEngine.Frame frozen = (SmartEngine.Frame)get(smart, "lastUnknownFrame");
        EvidenceIdentity identity = (EvidenceIdentity)get(smart, "lastUnknownIdentity");
        assertNotNull(frozen); assertTrue(frozen.signals().isEmpty()); assertEquals(eventAt, frozen.elapsed());
        assertEquals("", identity.measurementId()); assertTrue(identity.featureMeasurements().isEmpty());
        assertEquals(1L, ((Long)get(smart, "unknownExchanges")).longValue());
    }
    @Test public void failedRadioHistoryKeepsOnlyReaderMeasuredBeforeTheHci() throws Exception {
        startContact("native:reader-only");
        smart.nativeEvent(candidate("native:reader-only", 1, now(), "reader-before", "batch:before")); fixture.idle();
        long eventAt = now(); org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(100));
        SmartEngine.Frame later = new SmartEngine.Frame(Map.of("b:after", -40), Set.of(), now(), 9);
        set(smart, "frame", later); set(smart, "tapFrame", later); set(smart, "tapFrameAt", now());
        set(smart, "frameMeasurement", "radio:after"); set(smart, "tapMeasurement", "radio:after");
        smart.nativeEvent(event("HCI", A, "native:reader-only", eventAt)); fixture.idle();
        SmartEngine.Frame frozen = (SmartEngine.Frame)get(smart, "lastUnknownFrame");
        EvidenceIdentity identity = (EvidenceIdentity)get(smart, "lastUnknownIdentity");
        assertNotNull(frozen); assertEquals(1, frozen.signals().size());
        assertTrue(frozen.signals().keySet().stream().allMatch(key -> key.startsWith("r:")));
        assertTrue(frozen.observed().values().stream().allMatch(at -> at <= eventAt));
        assertEquals(frozen.signals().keySet(), identity.featureMeasurements().keySet());
        assertTrue(identity.featureMeasurements().containsValue(readerMeasurement("batch:before")));
        assertFalse(identity.featureMeasurements().containsValue("radio:after"));
    }
    @Test public void lateCandidateCannotLendItsMeasurementToAnEarlierHciSnapshot() throws Exception {
        startContact("native:frozen");
        smart.nativeEvent(candidate("native:frozen", 1, now(), "reader-before", "batch:before")); fixture.idle();
        Set<String> beforeRadios = new HashSet<>(((SmartEngine.Frame)get(smart, "tapFrame")).signals().keySet());
        beforeRadios.removeIf(key -> key.startsWith("r:")); assertFalse(beforeRadios.isEmpty());
        set(smart, "tapMeasurement", "radio:before"); long eventAt = now();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(100));
        smart.nativeEvent(candidate("native:frozen", 2, now(), "reader-after", "batch:after")); fixture.idle();
        smart.nativeEvent(event("HCI", A, "native:frozen", eventAt)); fixture.idle();
        SmartEngine.Frame frozen = (SmartEngine.Frame)get(smart, "lastUnknownFrame");
        EvidenceIdentity identity = (EvidenceIdentity)get(smart, "lastUnknownIdentity");
        assertNotNull(frozen); assertTrue(frozen.signals().keySet().containsAll(beforeRadios));
        assertTrue(frozen.signals().keySet().stream().allMatch(key -> frozen.observed().getOrDefault(key, frozen.elapsed()) <= eventAt));
        assertEquals(frozen.signals().keySet(), identity.featureMeasurements().keySet());
        assertFalse(identity.featureMeasurements().containsValue(readerMeasurement("batch:after")));
        assertFalse(identity.featureMeasurements().containsValue("radio:after"));
    }
    @Test public void currentRawHciProofCanBindAnExplicitParserResult() throws Exception {
        parserTypes(); startContact("native:parsed"); org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(10));
        byte[] payload = {4,5,6}; nativeHci("native:parsed", payload, now());
        Object token = smart.parseToken(new byte[]{1,2,3,4,5}, payload); ParsedEvent parsed = new ParsedEvent();
        smart.explicitResult(parsed, true); smart.parsed(parsed, token); fixture.idle();
        assertEquals(1L, ((Long)get(smart, "parsedSuccesses")).longValue());
    }
    @Test public void hciCapturedBeforeANewAttemptCannotBecomeThatAttemptsParserProof() throws Exception {
        parserTypes(); startContact("native:parsed"); long captured = now();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(100)); newAttempt();
        byte[] payload = {4,5,6}; nativeHci("native:parsed", payload, captured);
        ParsedEvent parsed = new ParsedEvent(); smart.explicitResult(parsed, true);
        smart.parsed(parsed, smart.parseToken(new byte[]{1,2,3,4,5}, payload)); fixture.idle();
        assertEquals(0L, ((Long)get(smart, "parsedSuccesses")).longValue());
    }
    @Test public void parserTicketCannotBorrowANewAttemptsSameMillisecondHci() throws Exception {
        parserTypes(); startContact("native:parsed"); org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(10));
        byte[] payload = {4,5,6}; Object token = smart.parseToken(new byte[]{1,2,3,4,5}, payload);
        newAttempt(); nativeHci("native:parsed", payload, now());
        ParsedEvent parsed = new ParsedEvent(); smart.explicitResult(parsed, true); smart.parsed(parsed, token); fixture.idle();
        assertEquals(0L, ((Long)get(smart, "parsedSuccesses")).longValue());
    }
    @Test public void identicalRawPayloadAcrossContactsHasNoUniqueParserAssociation() throws Exception {
        parserTypes(); startContact("native:one"); org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(10));
        byte[] payload = {4,5,6}; nativeHci("native:one", payload, now()); fixture.idle();
        smart.nativeEvent(event("RF_OFF", "", "native:one", now())); fixture.idle(); fixture.waitMs(400);
        smart.nativeEvent(event("RF_ON", "", "native:two", now())); fixture.idle();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(10)); nativeHci("native:two", payload, now());
        ParsedEvent parsed = new ParsedEvent(); smart.explicitResult(parsed, true);
        smart.parsed(parsed, smart.parseToken(new byte[]{1,2,3,4,5}, payload)); fixture.idle();
        assertEquals(0L, ((Long)get(smart, "parsedSuccesses")).longValue());
    }
    @Test public void missingRawPayloadCannotBindAnExplicitParserFlag() throws Exception {
        parserTypes(); startContact("native:parsed"); nativeHci("native:parsed", null, now());
        Object token = smart.parseToken(new byte[]{1,2,3,4,5}, null); assertNull(token);
        ParsedEvent parsed = new ParsedEvent(); smart.explicitResult(parsed, true); smart.parsed(parsed, token); fixture.idle();
        assertEquals(0L, ((Long)get(smart, "parsedSuccesses")).longValue());
    }
    @Test public void olderCompletionCannotOverwriteANewerNativeCardOrConfirmTheOldManualRequest() throws Exception {
        startContact("native:version"); smart.manualPending(A, UUID.randomUUID().toString());
        SmartCoordinator.CardState old = smart.cardState(); smart.activation(B, 0, "ENABLE_PAY");
        assertTrue(smart.cardState().revision() > old.revision());
        smart.controlReported(A, old.revision()); smart.controlActivated(A, old.revision()); fixture.idle();
        assertEquals(B, smart.cardState().aid()); assertEquals(-1L, ((Long)get(smart, "manualConfirmedAt")).longValue());
        assertEquals(0L, ((Long)get(smart, "parsedSuccesses")).longValue());
    }
    @Test public void cacheUpdateRejectsBothOldSnapshotsAndAnInterveningDifferentCard() throws Exception {
        long execution = smart.cardState().revision(); smart.activation(B, 0, "ENABLE_PAY");
        long observed = smart.cardState().revision(); AtomicInteger writes = new AtomicInteger();
        assertFalse(smart.updateCacheIfCurrent(A, execution, execution, writes::incrementAndGet));
        assertFalse(smart.updateCacheIfCurrent(A, observed, execution, writes::incrementAndGet));
        assertEquals(0, writes.get());
        assertTrue(smart.updateCacheIfCurrent(B, observed, execution, writes::incrementAndGet));
        assertEquals(1, writes.get()); assertEquals(B, smart.cardState().aid());
    }
    @Test public void verifierRejectedByCardVersionCannotUpdateActualThroughTheVerifiedCompletionBranch() throws Exception {
        rf().finish(); set(smart, "rfActive", false); explorer().reset(); String id = UUID.randomUUID().toString();
        AtomicInteger calls = new AtomicInteger(); AtomicBoolean verified = new AtomicBoolean();
        var prefs = fixture.context.getSharedPreferences("coordinator_stale_verifier", 0); prefs.edit().clear().commit();
        ActivationController controller = new ActivationController(prefs, fixture.wallet.gate, aid -> new ActivationController.Session() {
            private long executionRevision;
            public boolean activate() {
                executionRevision = smart.cardState().revision(); calls.incrementAndGet();
                smart.activation(B, 0, "ENABLE_PAY"); return true;
            }
            public Bundle verify() {
                verified.set(true); long observed = smart.cardState().revision(); Bundle result = new Bundle();
                result.putString("chipState", "ACTIVATED"); result.putLong("observedCardRevision", observed);
                result.putBoolean("observationCurrent", smart.observationCurrent(A, observed, executionRevision));
                result.putBoolean("walletCacheUpdated", false); return result;
            }
            public void close() {}
        }, "stale-verifier", new ImmediateExecutor());
        set(fixture.wallet, "activationController", controller);
        fixture.wallet.activate(fixture.context, id, A, "manual", smart.manualAdmission(A, id),
            () -> smart.manualPending(A, id), smart::manualCompleted); fixture.idle();
        assertEquals(1, calls.get()); assertTrue(verified.get());
        assertEquals("ACTIVATED", controller.status(id).getString("chipState"));
        assertFalse(controller.status(id).getBoolean("observationCurrent"));
        assertEquals(B, smart.cardState().aid()); assertEquals(-1L, ((Long)get(smart, "manualConfirmedAt")).longValue());
    }
    @Test public void repeatedEnableForCurrentADoesNotCancelAnUnexecutedBIntent() throws Exception {
        startContact("native:version"); long version = smart.cardState().revision(); VersionRun run = versionController(A);
        readyProtocolCandidate();
        assertTrue(run.before().get()); assertTrue(run.after().get()); assertEquals(1, run.calls().get());
        assertEquals(version, smart.cardState().revision());
        assertEquals("SERVICE_ACCEPTED", run.controller().snapshot().getBundle("last").getString("stage"));
    }
    @Test public void actualExternalCardChangeInvalidatesAutomaticAdmissionBeforeHardware() throws Exception {
        startContact("native:version"); VersionRun run = versionController(B); readyProtocolCandidate();
        assertTrue(run.before().get()); assertFalse(run.after().get()); assertEquals(0, run.calls().get());
        Bundle last = run.controller().snapshot().getBundle("last");
        assertEquals("CANCELLED", last.getString("stage")); assertFalse(last.getBoolean("activationStarted"));
        assertEquals(B, smart.cardState().aid());
    }
    @Test public void actualExternalCardChangeAlsoInvalidatesBackgroundPreparation() throws Exception {
        rf().finish(); set(smart, "rfActive", false); explorer().reset(); set(smart, "nativeSessionKey", "");
        SmartEngine.Frame scene = new SmartEngine.Frame(Map.of("w:prepare-one", -45, "w:prepare-two", -60, "b:prepare", -50), Set.of(), now(), 9);
        set(smart, "frame", scene); SmartEngine engine = (SmartEngine)get(smart, "engine"); long wall = System.currentTimeMillis();
        for (int i = 0; i < 4; i++) {
            Map<String,String> measured = new HashMap<>(); for (String key : scene.signals().keySet()) measured.put(key, "training:" + i + ":" + key);
            engine.learn(B, scene, wall - (4 - i) * 20000L, false, true, true,
                new EvidenceIdentity("contact:" + i, "visit:" + i, "measurement:" + i, "", EvidenceIdentity.Origin.MANUAL, measured));
        }
        VersionRun run = versionController(B);
        Method evaluate = SmartCoordinator.class.getDeclaredMethod("evaluate", boolean.class); evaluate.setAccessible(true); evaluate.invoke(smart, true);
        fixture.idle();
        assertTrue("The prepared decision must have reached its final valid admission", run.before().get());
        assertFalse(run.after().get()); assertEquals(0, run.calls().get());
        Bundle last = run.controller().snapshot().getBundle("last");
        assertEquals("prepare", last.getString("source")); assertEquals("CANCELLED", last.getString("stage"));
        assertFalse(last.getBoolean("activationStarted")); assertEquals(B, smart.cardState().aid());
    }
    @Test public void missingCandidateScoresWithdrawEarlierEvidenceAndCannotBecomeNinetyFive() throws Exception {
        startContact("native:strict");long at=now();
        Bundle good=candidate("native:strict",1,at,"scene","batch");smart.nativeEvent(good);fixture.idle();
        assertEquals(1L,((Long)get(smart,"nativeCandidateRevision")).longValue());
        Bundle incomplete=new Bundle(good);incomplete.putString("value",A);incomplete.putLong("revision",2);incomplete.remove("matches");
        smart.nativeEvent(incomplete);fixture.idle();
        assertEquals(2L,((Long)get(smart,"nativeCandidateRevision")).longValue());
        smart.nativeEvent(good);fixture.idle();
        assertEquals(2L,((Long)get(smart,"nativeCandidateRevision")).longValue());
        assertEquals("",((ReaderCandidates)get(smart,"readerCandidates")).choose(Set.of(A,B),now()));
    }
}
