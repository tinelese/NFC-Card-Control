package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.EvidenceIdentity;
import io.github.tinelese.nfccardcontrol.core.HciFingerprint;
import io.github.tinelese.nfccardcontrol.core.ReaderCandidates;
import io.github.tinelese.nfccardcontrol.core.RfSession;
import io.github.tinelese.nfccardcontrol.core.SceneFingerprint;
import io.github.tinelese.nfccardcontrol.core.SelectionFusion;
import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import io.github.tinelese.nfccardcontrol.core.TapExplorer;
import io.github.tinelese.nfccardcontrol.core.VisitTracker;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowSystemClock;

import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;
import static org.junit.Assert.*;

/** Real coordinator ingress and admission, with no NFC hardware or uncontrolled worker. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class RetryCoordinator095Test {
    private static final String A = "0102030405", B = "060708090A";
    private static final byte[] A_BYTES = {1, 2, 3, 4, 5};
    private Review060RegressionTest fixture;
    private SmartCoordinator smart;
    private ActivationController controller;
    private QueuedWorker controlWorker;
    private final List<String> activated = new ArrayList<>();
    private int connections;
    private String contact;
    private long retryAt;

    /** Keep the shared fixture's candidate lease endpoint and add a real clear receipt. */
    public static class Broker extends Review060RegressionTest.Broker {
        static boolean clearPending;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if (method.equals("readerClear")) generation = extras.getLong("generation");
            Bundle answer = super.call(method, arg, extras);
            answer.putLong("readerGeneration", generation);
            answer.putLong("readerLearningGeneration", generation);
            answer.putLong("readerClearGeneration", generation);
            answer.putBoolean("readerClearPending", clearPending);
            answer.putString("readerClearCode", clearPending ? "PENDING" : "OK");
            if (method.equals("readerClear")) answer.putString("code", "OK");
            return answer;
        }
    }

    private static final class QueuedWorker extends AbstractExecutorService {
        private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        private boolean stopped;
        @Override public void shutdown() { stopped = true; }
        @Override public List<Runnable> shutdownNow() {
            stopped = true; List<Runnable> pending = new ArrayList<>(tasks); tasks.clear(); return pending;
        }
        @Override public boolean isShutdown() { return stopped; }
        @Override public boolean isTerminated() { return stopped && tasks.isEmpty(); }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return isTerminated(); }
        @Override public void execute(Runnable task) {
            if (stopped) throw new java.util.concurrent.RejectedExecutionException();
            tasks.addLast(task);
        }
        void runAll() { while (!tasks.isEmpty()) tasks.removeFirst().run(); }
    }

    @Before public void setup() throws Exception {
        Broker.clearPending = false;
        fixture = new Review060RegressionTest(); fixture.setup(); smart = fixture.smart;
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
        controlWorker = new QueuedWorker(); activated.clear(); connections = 0;
        var prefs = fixture.context.getSharedPreferences("retry095_controller", 0);
        assertTrue(prefs.edit().clear().commit());
        controller = new ActivationController(prefs, fixture.wallet.gate, aid -> {
            connections++;
            return new ActivationController.Session() {
                @Override public boolean activate() { activated.add(aid); return true; }
                @Override public Bundle verify() { throw new AssertionError("Automatic selection must not read the chip"); }
                @Override public void close() {}
            };
        }, "retry095", controlWorker);
        set(fixture.wallet, "activationController", controller);
        // Discard only the inherited fixture's synthetic active field. All contacts below
        // are entered and removed through nativeEvent, including the initial contact.
        rf().finish(); set(smart, "rfActive", false);
        explorer().reset();
    }

    @After public void cleanup() {
        if (fixture != null) {
            smart.close(); controlWorker.runAll(); fixture.cleanup(); fixture = null;
        }
    }

    private static long now() { return SystemClock.elapsedRealtime(); }
    private RfSession rf() throws Exception { return (RfSession)get(smart, "rfSession"); }
    private TapExplorer explorer() throws Exception { return (TapExplorer)get(smart, "explorer"); }
    private ReaderCandidates candidates() throws Exception { return (ReaderCandidates)get(smart, "readerCandidates"); }
    private List<Bundle> requests() { return controller.snapshot().getParcelableArrayList("history"); }
    private Bundle lastRequest() { return controller.snapshot().getBundle("last"); }
    private static Bundle event(String type, String value, String session, long at) {
        Bundle event = new Bundle(); event.putString("type", type); event.putString("value", value);
        event.putString("session", session); event.putLong("at", at); return event;
    }
    private void ingress(String type, String value) {
        smart.nativeEvent(event(type, value, contact, now())); fixture.idle();
    }
    private void firstContactThenOff() throws Exception {
        contact = "native:first";
        ingress("RF_ON", "");
        assertFalse("A first contact cannot authorize exploration", explorer().retrying());
        assertNoRequest();
        fixture.waitMs(100); ingress("RF_OFF", ""); fixture.waitMs(400);
        assertFalse((Boolean)get(smart, "rfActive"));
    }
    private void beginRetry() throws Exception {
        firstContactThenOff(); contact = "native:retry"; retryAt = now(); ingress("RF_ON", "");
        assertTrue("A real OFF and a 400 ms gap must authorize a retry", explorer().retrying());
        assertEquals(retryAt, ((Long)get(smart, "tapStarted")).longValue());
    }
    private void at(long offset) {
        assertTrue("Test clocks must advance monotonically", now() <= retryAt + offset);
        fixture.waitMs(retryAt + offset - now());
    }
    private void withoutDrainingTo(long offset) {
        assertTrue(now() <= retryAt + offset);
        ShadowSystemClock.advanceBy(Duration.ofMillis(retryAt + offset - now()));
    }
    private void candidate(String aid, int score, boolean ready, boolean complete, long revision) {
        Bundle event = event("CANDIDATE", aid, contact, now());
        Bundle matches = new Bundle(); if (!aid.isEmpty()) matches.putInt(aid, score);
        event.putBundle("matches", matches); event.putLong("revision", revision);
        event.putLong("readerLearningGeneration", Broker.generation);
        event.putBoolean("evidenceReady", ready); event.putBoolean("requestComplete", complete);
        event.putStringArrayList("requestConflicts", new java.util.ArrayList<>()); event.putLong("requestConflictAt", -1);
        Bundle previous = Review060RegressionTest.Broker.candidate;
        boolean sameRequest = complete && previous != null && previous.getBoolean("requestComplete")
            && contact.equals(previous.getString("session")) && aid.equals(previous.getString("value"))
            && revision == previous.getLong("revision");
        event.putStringArrayList("requestEligible", sameRequest
            ? new ArrayList<>(previous.getStringArrayList("requestEligible"))
            : Review060RegressionTest.requestEligible(smart, complete));
        event.putLong("requestQualifiedAt", complete ? sameRequest ? previous.getLong("requestQualifiedAt") : now() : -1);
        event.putLong("requestObservedAt", complete ? sameRequest ? previous.getLong("requestObservedAt") : now() : -1);
        event.putLong("requestEpoch", complete ? sameRequest ? previous.getLong("requestEpoch") : revision : -1);
        event.putString("scene", ""); event.putString("measurement", "batch:" + revision);
        event.putString("detail", "anonymous protocol fixture");
        Review060RegressionTest.Broker.candidate = event;
        smart.nativeEvent(event); fixture.idle();
    }
    private void choose() throws Exception {
        set(smart, "lastChoiceKey", "");
        Method choose = SmartCoordinator.class.getDeclaredMethod("forwardChoice", Object.class);
        choose.setAccessible(true); choose.invoke(smart, new Object[]{null}); fixture.idle();
    }
    private void radioAdvice(SmartEngine.Readiness readiness) throws Exception {
        set(smart, "decision", new SmartEngine.Decision(A, false, "shared radio",
            List.of(new SmartEngine.Rank(A, 95, "shared radio")), readiness));
        set(smart, "decisionCardRevision", get(smart, "cardStateRevision"));
        choose();
    }
    private void assertNoRequest() throws Exception {
        assertTrue("Observation must not submit a controller request: " + controller.snapshot(), requests().isEmpty());
        assertFalse("Observation must not claim the RF opportunity", (Boolean)get(rf(), "claimed"));
        assertFalse("Observation must not lock selection", (Boolean)get(smart, "selectionLocked"));
        assertEquals(0, connections); assertTrue(activated.isEmpty());
    }
    private void assertQueued(String aid) throws Exception {
        assertEquals(1, requests().size()); assertEquals(aid, lastRequest().getString("aid"));
        assertEquals("QUEUED", lastRequest().getString("stage"));
        assertTrue((Boolean)get(rf(), "claimed")); assertTrue((Boolean)get(smart, "selectionLocked"));
        assertEquals(0, connections); assertTrue(activated.isEmpty());
    }
    private void executeAs(EvidenceIdentity.Origin origin) throws Exception {
        controlWorker.runAll(); fixture.idle();
        assertEquals(List.of(B), activated); assertEquals(1, connections);
        assertEquals("SERVICE_ACCEPTED", lastRequest().getString("stage"));
        assertTrue(lastRequest().getBoolean("activationStarted"));
        assertEquals(origin, ((VisitTracker)get(smart, "visits")).snapshot().origin());
        assertEquals(origin == EvidenceIdentity.Origin.EXPLORATION, get(smart, "tapWasExplored"));
        assertEquals("Neither activation nor an HCI envelope proves success", 0L,
            ((Long)get(smart, "parsedSuccesses")).longValue());
    }

    @Test public void realRetapObserves350msWithoutClaimAndUnknownHciStillAllowsExploration() throws Exception {
        beginRetry(); assertNoRequest();
        assertEquals(retryAt + 350, ((Long)get(smart, "candidateRetryAt")).longValue());
        at(100); ingress("HCI", A);
        assertEquals(1L, ((Long)get(smart, "nativeHciCount")).longValue());
        assertTrue(explorer().retrying()); assertNoRequest();
        at(349); assertNoRequest();
        at(350); assertQueued(B); executeAs(EvidenceIdentity.Origin.EXPLORATION);
        fixture.waitMs(1000); choose(); assertEquals("One contact executes at most one choice", 1, activated.size());
        assertTrue(((SmartEngine)get(smart, "engine")).samples.isEmpty());
    }

    @Test public void protocolClearWaitStillAllowsANewPhysicalRetapWithoutOldReaderAdvice() throws Exception {
        Broker.clearPending = true;
        set(smart, "pendingReaderClear", 7L);
        set(smart, "minimumReaderGeneration", 7L);
        beginRetry();
        candidate(A, 99, true, true, 1);
        assertTrue(candidates().snapshot(Set.of(A, B), now()).isEmpty());
        at(349); assertNoRequest();
        at(350); assertQueued(B); executeAs(EvidenceIdentity.Origin.EXPLORATION);
        assertTrue(smart.status().getBoolean("learningClearPending"));
    }

    @Test public void sharedTrialSceneAndRepeatedIncomplete95CannotProtectCurrentForTheContact() throws Exception {
        beginRetry();
        at(50); radioAdvice(SmartEngine.Readiness.TRIAL); assertNoRequest();
        at(100); ingress("SCENE", "shared-reader-scene");
        at(150); radioAdvice(SmartEngine.Readiness.SCENE); assertNoRequest();
        at(200); candidate(A, 95, false, false, 1);
        at(300); candidate(A, 95, false, false, 1);
        at(349); candidate(A, 95, false, false, 1); assertNoRequest();
        at(350); assertQueued(B); executeAs(EvidenceIdentity.Origin.EXPLORATION);
    }

    @Test public void priorIncompleteCurrentCandidateCannotProtectRetryWithoutNewProtocol() throws Exception {
        contact = "native:first"; ingress("RF_ON", "");
        assertFalse(explorer().retrying()); assertNoRequest();
        candidate(A, 95, false, false, 1);
        assertEquals(A, candidates().choose(Set.of(A, B), now()));
        assertFalse(candidates().ready(A, Set.of(A, B), now()));
        assertEquals(A, smart.cardState().aid()); assertNoRequest();
        fixture.waitMs(100); ingress("RF_OFF", ""); fixture.waitMs(400);
        assertFalse((Boolean)get(smart, "rfActive"));

        contact = "native:retry"; retryAt = now(); ingress("RF_ON", "");
        assertTrue(explorer().retrying());
        assertEquals("The retry has received no protocol snapshot of its own", "",
            candidates().choose(Set.of(A, B), now()));
        at(350);
        assertEquals("The first contact's incomplete A candidate cannot buy another contact of protection",
            1, requests().size());
        assertQueued(B); executeAs(EvidenceIdentity.Origin.EXPLORATION);
    }

    @Test public void priorReadyCurrentCandidateCannotBlockReadyDifferentCandidateOnRetry() throws Exception {
        contact = "native:first"; ingress("RF_ON", "");
        assertFalse(explorer().retrying()); assertNoRequest();
        candidate(A, 98, true, false, 1);
        assertTrue(candidates().ready(A, Set.of(A, B), now()));
        assertEquals(A, smart.cardState().aid()); assertNoRequest();
        fixture.waitMs(100); ingress("RF_OFF", ""); fixture.waitMs(400);
        assertFalse((Boolean)get(smart, "rfActive"));

        contact = "native:retry"; retryAt = now(); ingress("RF_ON", "");
        assertTrue(explorer().retrying());
        at(100); candidate(B, 98, true, false, 1);
        assertTrue(candidates().ready(B, Set.of(A, B), now())); assertQueued(B);
        assertEquals("A new ready B must not wait behind either historical A or the exploration timer",
            retryAt + 100, lastRequest().getLong("startedElapsed"));
        executeAs(EvidenceIdentity.Origin.EXPLORATION);
    }

    @Test public void readyCurrentProtocolSurvivesEmptySnapshotButCannotProtectNextContact() throws Exception {
        beginRetry();
        at(180); candidate(A, 98, true, false, 1);
        at(350); assertNoRequest();
        at(351); candidate("", 0, false, false, 2);
        at(700); choose(); assertNoRequest();
        ingress("RF_OFF", ""); fixture.waitMs(400);
        String oldContact = contact; contact = "native:next"; retryAt = now(); ingress("RF_ON", "");
        Bundle stale = event("CANDIDATE", A, oldContact, now());
        Bundle matches = new Bundle(); matches.putInt(A, 98); stale.putBundle("matches", matches);
        stale.putLong("revision", 3); stale.putBoolean("evidenceReady", true);
        stale.putLong("readerLearningGeneration", Broker.generation);
        stale.putBoolean("requestComplete",false);stale.putLong("requestQualifiedAt",-1);
        stale.putStringArrayList("requestConflicts", new java.util.ArrayList<>()); stale.putLong("requestConflictAt", -1);
        stale.putStringArrayList("requestEligible", new ArrayList<>());
        stale.putLong("requestObservedAt",-1);stale.putLong("requestEpoch",-1);
        stale.putString("scene", ""); stale.putString("measurement", "stale-contact"); stale.putString("detail", "old contact candidate");
        smart.nativeEvent(stale); fixture.idle();
        assertEquals("A previous contact's ready snapshot must be rejected", "", candidates().choose(Set.of(A, B), now()));
        at(349); assertNoRequest();
        at(350); assertQueued(B); executeAs(EvidenceIdentity.Origin.EXPLORATION);
    }

    @Test public void emptyProtocolSnapshotCannotLetExistingWirelessBOverrideThisContactsProtectedA() throws Exception {
        beginRetry(); at(100);
        SmartEngine engine = (SmartEngine)get(smart, "engine");
        SmartEngine.Frame current = (SmartEngine.Frame)get(smart, "frame");
        Map<String,Integer> radios = SceneFingerprint.radios(current.signals());
        assertFalse("The conflicting radio history must match an actually observed scene", radios.isEmpty());
        long wall = ((java.util.function.LongSupplier)get(smart, "wallClock")).getAsLong();
        for (int visit = 0; visit < 2; visit++) {
            long age = 20000 - visit * 10000L;
            String measurement = "prior-radio-scan:" + visit;
            Map<String,String> measured = new HashMap<>();
            radios.keySet().forEach(key -> measured.put(key, measurement));
            engine.learn(B, new SmartEngine.Frame(radios, Set.of(), now() - age, current.hour()),
                wall - age, false, false, true,
                new EvidenceIdentity("prior-radio-contact:" + visit, "prior-radio-visit:" + visit,
                    measurement, "", EvidenceIdentity.Origin.NATIVE_RESULT, measured));
        }
        Method evaluate = SmartCoordinator.class.getDeclaredMethod("evaluate", boolean.class);
        evaluate.setAccessible(true); evaluate.invoke(smart, false);
        SmartEngine.Decision wireless = (SmartEngine.Decision)get(smart, "decision");
        assertEquals("This must be an executable conflicting radio decision, not an empty-model hold", B, wireless.aid());
        assertTrue(wireless.change()); assertEquals(SmartEngine.Readiness.SCENE, wireless.readiness());
        assertTrue(SelectionFusion.confident(wireless)); assertEquals(2, engine.samples.size());

        // Seed only historical evidence above. The current-contact protection must be
        // obtained through the real ready-protocol ingress while radio still prefers B.
        candidate(A, 98, true, false, 1);
        assertTrue(candidates().ready(A, Set.of(A, B), now()));
        assertEquals(A, get(explorer(), "protectedAid")); assertNoRequest();
        at(350); assertNoRequest();
        at(351); candidate("", 0, false, false, 2); assertNoRequest();
        assertEquals("Withdrawal must leave the old radio conflict present", B,
            ((SmartEngine.Decision)get(smart, "decision")).aid());
        at(400); ingress("HCI", A);
        at(700); choose(); assertNoRequest();
        assertEquals("A quiet active RF window cannot be the reason B was held", "", rf().blocked(now()));
        assertEquals(A, smart.cardState().aid());
        assertEquals(1L, ((Long)get(smart, "nativeHciCount")).longValue());
        assertEquals("An unknown HCI must not manufacture success", 0L,
            ((Long)get(smart, "parsedSuccesses")).longValue());
        assertEquals("Holding A must not reinforce either historical radio sample", 2, engine.samples.size());
    }

    @Test public void completeRequestBeforeCutoffProtectsCurrentImmediatelyWithoutDuplicateExtension() throws Exception {
        beginRetry();
        at(330); candidate(A, 95, false, true, 1);
        assertEquals(0, candidates().activationDelay(A, Set.of(A, B), now()));
        assertEquals(A, get(explorer(), "protectedAid")); assertNoRequest();
        at(350); assertNoRequest();
        assertNull("A complete request must not add another stability timer", get(smart, "candidateRetryTask"));
        at(450); candidate(A, 95, false, true, 1);
        at(549); candidate(A, 95, false, true, 1); assertNoRequest();
        at(550); assertNoRequest();
        assertNull("Duplicate snapshots must not leave another observation timer", get(smart, "candidateRetryTask"));
        assertFalse("Holding a complete trial must not promote protocol readiness", candidates().ready(A, Set.of(A, B), now()));
        at(900); choose(); assertNoRequest();
    }

    @Test public void completeRequestFirstSeenAfterCutoffCannotGrantAnotherObservationWindow() throws Exception {
        beginRetry(); at(300); assertNoRequest();
        // The worker has not serviced the source-time deadline. The new request itself
        // first qualified at 360 ms, so it cannot extend the expired observation window.
        withoutDrainingTo(360); candidate(A, 95, false, true, 1);
        assertQueued(B); assertEquals(retryAt + 360, lastRequest().getLong("startedElapsed"));
        executeAs(EvidenceIdentity.Origin.EXPLORATION);
    }

    @Test public void explicitCompleteDifferentCandidateSupersedesCurrentHoldButRetainsExchangeQuiet() throws Exception {
        beginRetry(); at(100); candidate(A, 98, true, false, 1); assertNoRequest();
        at(140); ingress("HCI", A);
        at(150); candidate(B, 95, false, true, 2); assertNoRequest();
        assertEquals(0, candidates().activationDelay(B, Set.of(A, B), now()));
        at(339); assertNoRequest();
        at(340); assertQueued(B); executeAs(EvidenceIdentity.Origin.EXPLORATION);
    }

    @Test public void readyDifferentCandidateBypassesObservationButWithdrawalRevokesItsQueuedLease() throws Exception {
        beginRetry(); at(100); candidate(B, 98, true, false, 1);
        assertQueued(B); assertEquals(retryAt + 100, lastRequest().getLong("startedElapsed"));
        at(110); candidate("", 0, false, false, 2);
        controlWorker.runAll(); fixture.idle();
        assertEquals(0, connections); assertTrue(activated.isEmpty());
        assertEquals("CANCELLED", lastRequest().getString("stage"));
        assertFalse(lastRequest().getBoolean("activationStarted"));
        assertNotEquals(EvidenceIdentity.Origin.MODEL, ((VisitTracker)get(smart, "visits")).snapshot().origin());
    }

    public enum ParsedKind { NonTransaction }
    public static final class ParsedEvent {
        public ParsedKind kind = ParsedKind.NonTransaction;
        public String e() { return A; }
    }
    private void explicitSuccess() throws Exception {
        ClassLoader original = (ClassLoader)get(smart, "loader");
        set(smart, "loader", new ClassLoader(original) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                return name.equals("com.miui.tsmclient.hcievent.HciEventInfo$b") ? ParsedKind.class : original.loadClass(name);
            }
        });
        byte[] payload = {17, 23};
        Bundle hci = event("HCI", A, contact, now());
        hci.putString("fingerprint", HciFingerprint.of(A_BYTES, payload)); smart.nativeEvent(hci);
        Object token = smart.parseToken(A_BYTES, payload); assertNotNull(token);
        ParsedEvent parsed = new ParsedEvent(); smart.explicitResult(parsed, true); smart.parsed(parsed, token); fixture.idle();
        assertEquals("Cancellation must be driven by a correlated explicit parser result", 1L,
            ((Long)get(smart, "parsedSuccesses")).longValue());
    }

    @Test public void offManualSuccessAndGenerationCancelPendingObservationAndQueuedExecution() throws Exception {
        boolean first = true;
        for (boolean queued : List.of(false, true)) for (String cancellation : List.of("off", "manual", "success", "generation")) {
            if (!first) { cleanup(); setup(); } first = false;
            beginRetry(); at(queued ? 350 : 100);
            if (queued) assertQueued(B); else assertNoRequest();
            switch (cancellation) {
                case "off" -> ingress("RF_OFF", "");
                case "manual" -> smart.manualPending(A, UUID.randomUUID().toString());
                case "success" -> explicitSuccess();
                case "generation" -> {
                    assertEquals("OK", smart.clearLearningResult().getString("code")); fixture.idle();
                    assertEquals(1, Broker.generation);
                }
                default -> throw new AssertionError(cancellation);
            }
            controlWorker.runAll(); fixture.idle(); fixture.waitMs(1000); controlWorker.runAll(); fixture.idle();
            assertEquals(cancellation + " must prevent connecting the delayed activation", 0, connections);
            assertTrue(cancellation + " must prevent hardware activation", activated.isEmpty());
            if (queued) {
                assertEquals(cancellation, 1, requests().size());
                assertEquals(cancellation, "CANCELLED", lastRequest().getString("stage"));
                assertFalse(cancellation, lastRequest().getBoolean("activationStarted"));
            } else assertNoRequest();
        }
    }

    @Test public void shortFieldDropAndDelayedSameContactResumeKeepOriginalObservationDeadline() throws Exception {
        boolean first = true;
        for (long deliveredAt : List.of(200L, 500L)) {
            if (!first) { cleanup(); setup(); } first = false;
            beginRetry(); long serial = (Long)get(smart, "tapSerial");
            at(100); ingress("RF_OFF", "");
            at(deliveredAt); smart.nativeEvent(event("RF_ON", "", contact, retryAt + 200)); fixture.idle();
            assertEquals(serial, ((Long)get(smart, "tapSerial")).longValue());
            assertEquals(retryAt, ((Long)get(smart, "tapStarted")).longValue());
            if (deliveredAt < 350) { at(349); assertNoRequest(); at(350); }
            assertQueued(B);
            assertEquals("IPC latency cannot add a new 350 ms wait", retryAt + Math.max(350, deliveredAt),
                lastRequest().getLong("startedElapsed"));
            executeAs(EvidenceIdentity.Origin.EXPLORATION);
        }
    }

    @Test public void delayedIngressUsesOriginalSourceDeadlineAndExpiredWorkerCannotExecuteLater() throws Exception {
        firstContactThenOff(); contact = "native:retry"; retryAt = now();
        withoutDrainingTo(500);
        smart.nativeEvent(event("RF_ON", "", contact, retryAt)); fixture.idle();
        assertTrue(explorer().retrying());
        assertEquals(retryAt, ((Long)get(smart, "tapStarted")).longValue());
        assertQueued(B);
        assertEquals("A delayed RF worker must submit without restarting observation", retryAt + 500,
            lastRequest().getLong("startedElapsed"));
        at(5001); controlWorker.runAll(); fixture.idle();
        assertEquals(0, connections); assertTrue(activated.isEmpty());
        assertEquals("CANCELLED", lastRequest().getString("stage"));
        assertFalse(lastRequest().getBoolean("activationStarted"));
    }
}
