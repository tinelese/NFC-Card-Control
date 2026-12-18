package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.core.EvidenceIdentity;
import io.github.tinelese.nfccardcontrol.core.HciFingerprint;
import io.github.tinelese.nfccardcontrol.core.MemoryPolicy;
import io.github.tinelese.nfccardcontrol.core.ObservationLedger;
import io.github.tinelese.nfccardcontrol.core.RfSession;
import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import io.github.tinelese.nfccardcontrol.core.VisitTracker;
import java.time.Duration;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowSystemClock;
import static org.junit.Assert.*;

/** Real coordinator queues, fake wallet contracts; no card service is contacted. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class NativeSelectionBoundaryFlowTest {
    private static final String A = Review060RegressionTest.A, B = Review060RegressionTest.B;
    private static final String CONTACT = "native:selection-boundary";
    private static final byte[] A_BYTES = {1, 2, 3, 4, 5}, PAYLOAD = {4, 5, 6};
    private static final Map<String,Integer> RADIO = Map.of(
        "w:opaque-one", -46, "w:opaque-two", -58, "b:opaque-beacon", -52);
    private final Review060RegressionTest fixture = new Review060RegressionTest();
    private SmartCoordinator smart;

    public enum ParsedKind { NonTransaction, TransCard }
    public static class ParsedEvent {
        public ParsedKind kind = ParsedKind.NonTransaction;
        public String e() { return A; }
    }

    @Before public void setup() throws Exception {
        org.robolectric.shadows.ShadowBinder.setCallingUid(android.os.Process.myUid());
        fixture.setup(); smart = fixture.smart;
        assertTrue(fixture.context.getSharedPreferences("audit060_model", 0).edit().clear().commit());
        ClassLoader original = (ClassLoader)get("loader");
        set("loader", new ClassLoader(original) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                return name.equals("com.miui.tsmclient.hcievent.HciEventInfo$b")
                    ? ParsedKind.class : original.loadClass(name);
            }
        });
        ((RfSession)get("rfSession")).finish(); set("rfActive", false); set("nativeSessionKey", "");
        set("frame", new SmartEngine.Frame(RADIO, Set.of(), now(), 9));
        set("frameMeasurement", "scan:boundary");
        set("frameFeatureMeasurements", Map.of("w:opaque-one", "wifi:boundary",
            "w:opaque-two", "wifi:boundary", "b:opaque-beacon", "ble:boundary"));
        smart.nativeEvent(event("RF_ON", "")); fixture.idle();
        assertEquals(CONTACT, get("nativeSessionKey"));
        assertEquals(RADIO, ((SmartEngine.Frame)get("tapFrame")).signals());
        assertEquals(A, smart.cardState().aid());
    }
    @After public void cleanup() { fixture.cleanup(); }

    private Object get(String name) throws Exception { return Review060RegressionTest.get(smart, name); }
    private void set(String name, Object value) throws Exception { Review060RegressionTest.set(smart, name, value); }
    private static long now() { return SystemClock.elapsedRealtime(); }
    private static void advance() { ShadowSystemClock.advanceBy(Duration.ofMillis(10)); }
    private static Bundle event(String type, String aid) {
        Bundle event = new Bundle(); event.putString("type", type); event.putString("value", aid);
        event.putString("session", CONTACT); event.putLong("at", now()); return event;
    }
    private long attempt() throws Exception { return (Long)get("attemptRevision"); }
    private VisitTracker.State source() throws Exception { return ((VisitTracker)get("visits")).snapshot(); }
    private void confirmA(boolean drainQueue) throws Exception {
        smart.manualPending(A, UUID.randomUUID().toString());
        assertTrue(smart.controlReported(A, smart.cardState().revision()));
        assertEquals(EvidenceIdentity.Origin.MANUAL, source().origin());
        assertTrue((Long)get("manualUntil") > now());
        if (drainQueue) fixture.idle();
    }
    private Object nativeAProofAndTicket() throws Exception {
        advance();
        assertTrue("The HCI target must remain in the loaded card set: " + smart.status(), ((Set<?>)get("accessAids")).contains(A));
        assertEquals(CONTACT, get("nativeSessionKey"));
        assertTrue(now() > (Long)get("attemptStarted"));
        long before = (Long)get("nativeHciCount");
        String fingerprint = HciFingerprint.of(A_BYTES, PAYLOAD); assertTrue(fingerprint.matches("[0-9a-f]{64}"));
        Bundle hci = event("HCI", A); hci.putString("fingerprint", fingerprint);
        smart.nativeEvent(hci);
        assertEquals(before + 1, ((Long)get("nativeHciCount")).longValue());
        assertFalse("The old parser ticket must have a real matching native proof", ((Deque<?>)get("nativeProofs")).isEmpty());
        Object ticket = smart.parseToken(A_BYTES, PAYLOAD); assertNotNull(ticket); return ticket;
    }
    private void assertBIsUnattributed() throws Exception {
        assertEquals(B, smart.cardState().aid());
        assertEquals(B, get("tapSelectedAid"));
        assertEquals(B, source().selectedAid());
        assertEquals(EvidenceIdentity.Origin.UNATTRIBUTED, source().origin());
        var durable = SelectionSourceStore.load(fixture.context.getSharedPreferences("audit060_model", 0));
        assertEquals(SelectionSourceStore.Status.VALID, durable.status());
        assertEquals(B, durable.state().selectedAid());
        assertEquals(EvidenceIdentity.Origin.UNATTRIBUTED, durable.state().origin());
        assertEquals(0L, ((Long)get("manualUntil")).longValue());
        assertEquals(-1L, ((Long)get("manualConfirmedAt")).longValue());
    }
    private void exchangeBAndFinish() throws Exception {
        assertTrue("The new HCI target must remain eligible: " + smart.status(), ((Set<?>)get("accessAids")).contains(B));
        assertEquals(CONTACT, get("nativeSessionKey"));
        advance(); smart.nativeEvent(event("HCI", B)); fixture.idle();
        assertEquals(B, get("lastUnknownAid"));
        EvidenceIdentity observedB = (EvidenceIdentity)get("lastUnknownIdentity");
        assertEquals(EvidenceIdentity.Origin.UNATTRIBUTED, observedB.origin());
        assertFalse("An external activation supplies no confirmed target", observedB.hasExplicitTarget());
        assertFalse(observedB.supportsMatureSupport());
        assertNotNull("B must reach the actual deferred learning queue", get("pendingLearning"));
        smart.nativeEvent(event("RF_OFF", "")); fixture.idle(); fixture.waitMs(14000);
        List<ObservationLedger.Visit> visits = ((ObservationLedger)get("observations")).visits;
        assertEquals("Only the new B attempt may be archived", 1, visits.size());
        assertEquals(B, visits.get(0).aid());
        assertEquals(EvidenceIdentity.Origin.UNATTRIBUTED, visits.get(0).identity().origin());
        assertFalse(visits.get(0).identity().supportsMatureSupport());
        assertFalse(visits.get(0).trusted());
        List<SmartEngine.Sample> weakB = ((SmartEngine)get("engine")).samples.stream()
            .filter(sample -> sample.aid().equals(B)).toList();
        assertTrue("An unattributed exchange is archived without training a B trial", weakB.isEmpty());
        assertTrue("An obsolete A attempt must not produce any training sample",
            ((SmartEngine)get("engine")).samples.stream().noneMatch(sample -> sample.aid().equals(A)));
        assertTrue(((SmartEngine)get("engine")).sceneMemory.snapshot().entries().stream()
            .noneMatch(entry -> entry.aid().equals(A)));
        assertTrue(((SmartEngine)get("engine")).sceneMemory.snapshot().entries().stream()
            .noneMatch(entry -> entry.aid().equals(B)));
    }

    @Test public void queuedOldHciAndParserTicketCannotSurviveExternalBActivation() throws Exception {
        confirmA(true); long oldAttempt = attempt();
        Object ticket = nativeAProofAndTicket(); ParsedEvent parsed = new ParsedEvent();
        smart.explicitResult(parsed, true);
        // Both A's evidence and its parser completion are waiting on a real Handler queue.
        // B's activation arrives synchronously before that queue is drained.
        assertTrue(new Handler(Looper.getMainLooper()).post(() -> smart.parsed(parsed, ticket)));
        smart.activation(B, 0, "ENABLE_PAY");
        assertEquals(oldAttempt + 1, attempt());
        assertBIsUnattributed();
        fixture.idle();
        assertEquals(0L, ((Long)get("parsedSuccesses")).longValue());
        assertFalse(((Map<?,?>)get("parsedProofs")).containsKey(parsed));
        assertNull(get("pendingLearning"));
        assertTrue(((ObservationLedger)get("observations")).visits.isEmpty());
        exchangeBAndFinish();
    }

    @Test public void queuedManualConfirmationCannotWriteAOverTheNewNativeAttempt() throws Exception {
        confirmA(false); long manualAttempt = attempt();
        // confirmManual has changed the source synchronously, but its deferred cleanup
        // and tapSelectedAid assignment have not yet run when native B arrives.
        smart.activation(B, 0, "ENABLE_PAY");
        assertEquals(manualAttempt + 1, attempt());
        assertBIsUnattributed();
        fixture.idle();
        assertBIsUnattributed();
        assertEquals(manualAttempt + 1, attempt());
        exchangeBAndFinish();
    }

    @Test public void duplicateActivationKeepsConfirmedManualAttemptAndItsCurrentParserProof() throws Exception {
        confirmA(true); long manualAttempt = attempt(), manualUntil = (Long)get("manualUntil");
        VisitTracker.State before = source();
        Object ticket = nativeAProofAndTicket(); ParsedEvent parsed = new ParsedEvent();
        smart.activation(A, 0, "ENABLE_PAY"); smart.activation(A, 0, "ENABLE_PAY");
        assertEquals(manualAttempt, attempt());
        assertEquals(manualUntil, ((Long)get("manualUntil")).longValue());
        assertEquals(EvidenceIdentity.Origin.MANUAL, source().origin());
        assertEquals(before.episode(), source().episode());

        smart.explicitResult(parsed, true); smart.parsed(parsed, ticket); fixture.idle();
        // This positive control proves that the parser contract and raw proof used in
        // the stale-ticket test can actually train when no target boundary intervenes.
        assertEquals(1L, ((Long)get("parsedSuccesses")).longValue());
        assertTrue(((SmartEngine)get("engine")).samples.stream().anyMatch(sample -> sample.aid().equals(A)));
        assertEquals(manualAttempt, attempt());
        assertEquals(A, source().selectedAid());
        assertEquals(EvidenceIdentity.Origin.MANUAL, source().origin());
    }

    @Test public void protocolClearPendingDoesNotDiscardNewExplicitTargetLearning() throws Exception {
        set("pendingReaderClear", 3L);
        confirmA(true);
        Object ticket = nativeAProofAndTicket(); ParsedEvent parsed = new ParsedEvent();
        smart.explicitResult(parsed, true); smart.parsed(parsed, ticket); fixture.idle();
        assertEquals(1L, ((Long)get("parsedSuccesses")).longValue());
        assertTrue(((SmartEngine)get("engine")).samples.stream().anyMatch(sample -> sample.aid().equals(A)));
        assertTrue(smart.status().getBoolean("learningClearPending"));
    }

    @Test public void ownExecutingBThenNativeBDoesNotOpenASecondAttemptOrLoseManualSource() throws Exception {
        String request = UUID.randomUUID().toString(); smart.manualPending(B, request);
        ActivationController.Admission admission = smart.manualAdmission(B, request);
        assertTrue(admission.getAsBoolean()); admission.executing();
        long executingAttempt = attempt(); VisitTracker.State executingSource = source();
        assertEquals(A, smart.cardState().aid());
        assertEquals(B, get("tapSelectedAid"));
        assertEquals(B, executingSource.selectedAid());
        assertEquals(EvidenceIdentity.Origin.MANUAL, executingSource.origin());

        smart.activation(B, 0, "ENABLE_PAY"); smart.activation(B, 0, "ENABLE_PAY");
        assertEquals(executingAttempt, attempt());
        assertEquals(executingSource.episode(), source().episode());
        assertEquals(EvidenceIdentity.Origin.MANUAL, source().origin());
        assertTrue(smart.controlReported(B, smart.cardState().revision())); fixture.idle();
        assertEquals(executingAttempt, attempt());
        assertEquals(B, get("tapSelectedAid"));
        assertEquals(B, source().selectedAid());
        assertEquals(EvidenceIdentity.Origin.MANUAL, source().origin());
        assertEquals(executingSource.episode(), source().episode());
        assertTrue((Long)get("manualConfirmedAt") >= (Long)get("manualAt"));
        assertTrue((Long)get("manualUntil") > now());
        var durable = SelectionSourceStore.load(fixture.context.getSharedPreferences("audit060_model", 0));
        assertEquals(SelectionSourceStore.Status.VALID, durable.status());
        assertEquals(B, durable.state().selectedAid());
        assertEquals(EvidenceIdentity.Origin.MANUAL, durable.state().origin());
    }
}
