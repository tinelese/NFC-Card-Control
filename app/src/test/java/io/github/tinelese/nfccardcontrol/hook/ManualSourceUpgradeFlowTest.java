package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.core.EvidenceIdentity;
import io.github.tinelese.nfccardcontrol.core.MemoryPolicy;
import io.github.tinelese.nfccardcontrol.core.ObservationLedger;
import io.github.tinelese.nfccardcontrol.core.RfSession;
import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import io.github.tinelese.nfccardcontrol.core.VisitTracker;
import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** Manual priority is not a label for another card. Source only; no real service is contacted. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class ManualSourceUpgradeFlowTest {
    private static final String A = Review060RegressionTest.A, B = Review060RegressionTest.B;
    private static final Map<String,Integer> RADIO = Map.of(
        "w:opaque-one", -46, "w:opaque-two", -58, "b:opaque-beacon", -52);
    private final Review060RegressionTest fixture = new Review060RegressionTest();
    private SmartCoordinator smart;

    @Before public void setup() throws Exception {
        org.robolectric.shadows.ShadowBinder.setCallingUid(android.os.Process.myUid());
        fixture.setup(); smart = fixture.smart;
        fixture.context.getSharedPreferences("audit060_model", 0).edit().clear().commit();
    }
    @After public void cleanup() { fixture.cleanup(); }

    private static Object get(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(target);
    }
    private static void set(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name); field.setAccessible(true); field.set(target, value);
    }
    private static long now() { return SystemClock.elapsedRealtime(); }
    private static Bundle event(String type, String aid, String contact) {
        Bundle event = new Bundle(); event.putString("type", type); event.putString("value", aid);
        event.putString("session", contact); event.putLong("at", now()); return event;
    }
    private VisitTracker tracker() throws Exception { return (VisitTracker)get(smart, "visits"); }
    private void outsideField() throws Exception {
        ((RfSession)get(smart, "rfSession")).finish(); set(smart, "rfActive", false);
        set(smart, "nativeSessionKey", "");
    }
    private void startContact(String contact) throws Exception {
        outsideField();
        // The first RF frame is rich and independently identified, so an absent label cannot
        // be explained by the fixture's later one-AP broker refresh being too sparse.
        Map<String,Long> observed = new java.util.HashMap<>(); RADIO.keySet().forEach(key -> observed.put(key, now()));
        set(smart, "frame", new SmartEngine.Frame(RADIO, Set.of(), now(), 9, observed));
        set(smart, "frameMeasurement", "scan:" + contact);
        set(smart, "frameFeatureMeasurements", Map.of(
            "w:opaque-one", "wifi:" + contact, "w:opaque-two", "wifi:" + contact,
            "b:opaque-beacon", "ble:" + contact));
        smart.nativeEvent(event("RF_ON", "", contact)); fixture.idle();
        assertEquals(B, smart.cardState().aid());
        assertEquals(RADIO, ((SmartEngine.Frame)get(smart, "tapFrame")).signals());
    }
    private void exchangeAndRemove(String contact) {
        smart.nativeEvent(event("HCI", B, contact)); fixture.idle();
        smart.nativeEvent(event("RF_OFF", "", contact)); fixture.idle();
        fixture.waitMs(14000);
    }
    private void assertObservedWithoutManualTraining(EvidenceIdentity.Origin origin, EvidenceIdentity.Origin observationOrigin) throws Exception {
        ObservationLedger ledger = (ObservationLedger)get(smart, "observations");
        List<ObservationLedger.Visit> observed = ledger.visits.stream().filter(v -> v.aid().equals(B)).toList();
        assertEquals("The B exchange must actually reach the completed observation ledger", 1, observed.size());
        assertEquals(observationOrigin, observed.get(0).identity().origin());
        assertFalse(observed.get(0).trusted());
        SmartEngine engine = (SmartEngine)get(smart, "engine");
        assertTrue(engine.samples.stream().noneMatch(s -> s.aid().equals(B) && (s.directed() || MemoryPolicy.established(s))));
        assertTrue(engine.sceneMemory.snapshot().entries().stream().noneMatch(e -> e.aid().equals(B)));
        var durable = SelectionSourceStore.load(fixture.context.getSharedPreferences("audit060_model", 0));
        assertEquals(SelectionSourceStore.Status.VALID, durable.status());
        assertEquals(B, durable.state().selectedAid()); assertEquals(origin, durable.state().origin());
        assertEquals(durable.state().episode(), observed.get(0).identity().selectionEpisodeId());
        if (observationOrigin == EvidenceIdentity.Origin.ASSOCIATION) {
            List<SmartEngine.Sample> weak = engine.samples.stream().filter(sample -> sample.aid().equals(B)).toList();
            assertEquals(1, weak.size()); assertTrue(weak.get(0).inferred()); assertFalse(weak.get(0).settled());
            assertEquals(EvidenceIdentity.Origin.ASSOCIATION, weak.get(0).identity().origin());
            assertFalse(weak.get(0).identity().supportsMatureSupport());
            assertFalse(weak.get(0).directed()); assertFalse(MemoryPolicy.calibrationTarget(weak.get(0)));
            assertTrue(MemoryPolicy.trialEvidence(weak.get(0)));
        }
    }

    @Test public void tappingOldCardWhileManualTargetIsBindingDoesNotCreateAManualLabelWhenBindingFails() throws Exception {
        outsideField(); smart.activation(B, 0, "ENABLE_PAY"); fixture.idle();
        QueuedExecutor executor = new QueuedExecutor(); AtomicInteger connections = new AtomicInteger();
        var prefs = fixture.context.getSharedPreferences("manual_binding_failure", 0); prefs.edit().clear().commit();
        ActivationController controller = new ActivationController(prefs, fixture.wallet.gate, aid -> {
            connections.incrementAndGet(); throw new IllegalStateException("Simulated bind failure before activation");
        }, "manual-binding", executor);
        set(fixture.wallet, "activationController", controller);
        String request = UUID.randomUUID().toString(); AtomicReference<Bundle> completed = new AtomicReference<>();
        fixture.wallet.activate(fixture.context, request, A, "manual", smart.manualAdmission(A, request),
            () -> smart.manualPending(A, request), result -> {
                smart.manualCompleted(result); completed.set(new Bundle(result));
            });
        assertTrue((Long)get(smart, "manualUntil") > now()); assertEquals(0, connections.get());

        String contact = "native:manual-binding"; startContact(contact);
        assertEquals(EvidenceIdentity.Origin.PASSIVE, tracker().origin());
        smart.nativeEvent(event("HCI", B, contact)); fixture.idle();
        assertEquals(EvidenceIdentity.Origin.UNATTRIBUTED, ((EvidenceIdentity)get(smart, "lastUnknownIdentity")).origin());
        assertNotNull(get(smart, "pendingLearning"));
        executor.runNext(); fixture.idle();
        assertEquals(1, connections.get()); assertNotNull(completed.get());
        assertEquals("ERROR", completed.get().getString("stage"));
        assertFalse(completed.get().getBoolean("activationStarted"));
        assertEquals(0L, ((Long)get(smart, "manualUntil")).longValue());

        smart.nativeEvent(event("RF_OFF", "", contact)); fixture.idle(); fixture.waitMs(14000);
        assertObservedWithoutManualTraining(EvidenceIdentity.Origin.PASSIVE, EvidenceIdentity.Origin.UNATTRIBUTED);
    }

    @Test public void confirmedManualAIsNotInheritedByExternalBOnTheNextContact() throws Exception {
        outsideField(); String request = UUID.randomUUID().toString();
        smart.manualPending(A, request);
        assertTrue(smart.controlReported(A, smart.cardState().revision())); fixture.idle();
        assertEquals(EvidenceIdentity.Origin.MANUAL, tracker().origin());
        assertTrue((Long)get(smart, "manualConfirmedAt") >= (Long)get(smart, "manualAt"));
        assertTrue((Long)get(smart, "manualUntil") > now());
        smart.activation(B, 0, "ENABLE_PAY"); fixture.idle();

        String contact = "native:manual-external"; startContact(contact);
        assertEquals(EvidenceIdentity.Origin.UNATTRIBUTED, tracker().origin());
        exchangeAndRemove(contact);
        // B has its own measured exchange, so it may acquire a weak association.
        // The unrelated manual A label must remain absent from both training and source persistence.
        assertObservedWithoutManualTraining(EvidenceIdentity.Origin.UNATTRIBUTED, EvidenceIdentity.Origin.UNATTRIBUTED);
    }

    @Test public void validChipReadSupersededBeforeCompletionReleasesManualPriorityAndReplacement() throws Exception {
        lateCompletion(true);
    }
    @Test public void acceptedRecordSupersededBeforeCompletionReleasesManualPriorityAndReplacement() throws Exception {
        lateCompletion(false);
    }
    private void lateCompletion(boolean chipRead) throws Exception {
        outsideField(); AtomicInteger hardwareCalls = new AtomicInteger(), observations = new AtomicInteger();
        AtomicReference<Bundle> completed = new AtomicReference<>(); String request = UUID.randomUUID().toString();
        var prefs = fixture.context.getSharedPreferences("manual_late_completion_" + chipRead, 0); prefs.edit().clear().commit();
        ActivationController controller = new ActivationController(prefs, fixture.wallet.gate, aid -> new ActivationController.Session() {
            public boolean activate() { hardwareCalls.incrementAndGet(); return true; }
            public boolean avoidChipRead() { return !chipRead; }
            private Bundle observed() {
                observations.incrementAndGet(); Bundle result = new Bundle();
                result.putLong("observedCardRevision", smart.cardState().revision());
                result.putBoolean("observationCurrent", true); result.putBoolean("nativeRecordMatches", true);
                result.putBoolean("walletCacheUpdated", true); return result;
            }
            public Bundle verify() { assertTrue(chipRead); Bundle result = observed(); result.putString("chipState", "ACTIVATED"); return result; }
            public Bundle observe() { assertFalse(chipRead); return observed(); }
            public void close() {
                // The backend observation was valid. A later native update wins after the
                // controller has written its terminal journal, but before WalletRuntime's callback.
                smart.activation(B, 0, "ENABLE_PAY");
            }
        }, "manual-completion", new DirectExecutor());
        set(fixture.wallet, "activationController", controller);
        fixture.wallet.activate(fixture.context, request, A, "manual", smart.manualAdmission(A, request),
            () -> smart.manualPending(A, request), result -> {
                smart.manualCompleted(result); completed.set(new Bundle(result));
            });
        fixture.idle();
        assertEquals(1, hardwareCalls.get()); assertEquals(1, observations.get()); assertNotNull(completed.get());
        assertTrue(completed.get().getBoolean("backendOk")); assertTrue(completed.get().getBoolean("walletCacheUpdated"));
        assertEquals("SUPERSEDED", completed.get().getString("stage"));
        assertTrue(completed.get().getBoolean("superseded")); assertFalse(completed.get().getBoolean("observationCurrent"));
        assertEquals("SUPERSEDED", controller.status(request).getString("stage"));
        assertEquals("SUPERSEDED", new ActivationController(prefs, fixture.wallet.gate,
            aid -> { throw new AssertionError("Reload must not execute hardware"); }, "reloaded", new DirectExecutor())
            .status(request).getString("stage"));
        assertEquals(B, smart.cardState().aid());
        assertEquals(0L, ((Long)get(smart, "manualUntil")).longValue());
        assertEquals(-1L, ((Long)get(smart, "manualConfirmedAt")).longValue());
        Object replacement = smart.replacement(fixture.context);
        assertNotNull(replacement); assertEquals(B, String.valueOf(Reflect.call(replacement, "getAid")));
        assertTrue(((SmartEngine)get(smart, "engine")).samples.isEmpty());
        assertTrue(((ObservationLedger)get(smart, "observations")).visits.isEmpty());
    }

    private static class QueuedExecutor extends AbstractExecutorService {
        final ArrayDeque<Runnable> tasks = new ArrayDeque<>(); boolean stopped;
        void runNext() { assertFalse(tasks.isEmpty()); tasks.removeFirst().run(); }
        public void execute(Runnable task) { tasks.addLast(task); }
        public void shutdown() { stopped = true; }
        public List<Runnable> shutdownNow() { stopped = true; List<Runnable> pending = new ArrayList<>(tasks); tasks.clear(); return pending; }
        public boolean isShutdown() { return stopped; }
        public boolean isTerminated() { return stopped && tasks.isEmpty(); }
        public boolean awaitTermination(long timeout, TimeUnit unit) { return isTerminated(); }
    }
    private static final class DirectExecutor extends QueuedExecutor {
        @Override public void execute(Runnable task) { task.run(); }
    }
}
