package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContentResolver;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;
import static org.junit.Assert.*;

/** Real HCI/quiet-commit ingress, with the provider's causal projection isolated at its Binder boundary. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class LearningCausal099Test {
    private static final String A = Review060RegressionTest.A, B = Review060RegressionTest.B;
    private static final Map<String,Integer> WEAK = Map.of("w:weak", -90, "t:cell", -95);
    private static final Map<String,Integer> SCENE = Map.of("w:weak", -90, "w:site", -50, "b:beacon", -61, "t:cell", -95);
    public static class Broker extends FrameCapture097Test.Broker {
        static Bundle causal;
        static long readerGeneration;
        static int clearCalls;
        private Bundle ordinary(String method, String arg, Bundle extras) {
            if (method.equals("readerClear") && readerGeneration >= 0) {
                assertNotNull(extras); long target = extras.getLong("generation", -1);
                assertTrue("Clear must address the current or next protocol generation",
                    target == readerGeneration || target == readerGeneration + 1);
                readerGeneration = target; clearCalls++;
            }
            Bundle result = super.call(method, arg, extras);
            if (readerGeneration >= 0 && (method.equals("peek") || method.equals("readerClear"))) {
                result.putLong("readerGeneration", readerGeneration);
                result.putLong("readerLearningGeneration", readerGeneration);
                result.putLong("readerClearGeneration", readerGeneration);
                result.putBoolean("readerClearPending", false); result.putString("readerClearCode", "OK");
                if (method.equals("readerClear")) result.putString("code", "OK");
            }
            return result;
        }
        static int causalCalls;
        static boolean projectionProof;
        static long cutoffOffset;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if (!method.equals("causalBefore")) return ordinary(method, arg, extras);
            causalCalls++;
            if (causal == null) return new Bundle();
            Bundle result = causal.deepCopy();
            result.putBoolean("causalProjection", projectionProof);
            result.putLong("causalCutoff", extras.getLong("cutoff") + cutoffOffset);
            result.putLong("causalReadAt", now());
            return result;
        }
    }
    private FrameCapture097Test.Rig rig;
    private long hciAt;
    @Before public void setup() throws Exception {
        rig = new FrameCapture097Test.Rig(); rig.setup(); Broker.readerGeneration = -1; Broker.clearCalls = 0;
        Broker.causal = null; Broker.causalCalls = 0; Broker.projectionProof = true; Broker.cutoffOffset = 0;
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
    }
    @After public void cleanup() { if (rig != null) rig.close(); }
    private static long now() { return SystemClock.elapsedRealtime(); }
    private long wall() throws Exception { return ((java.util.function.LongSupplier)get(rig.smart, "wallClock")).getAsLong(); }
    private void begin(EvidenceIdentity.Origin origin) throws Exception {
        rig.begin("causal099-contact", FrameCapture097Test.packet(WEAK, now(), "entry"));
        ((VisitTracker)get(rig.smart, "visits")).selected(A, "causal099-choice", origin, now(), wall());
        set(rig.smart, "tapWasExplored", origin == EvidenceIdentity.Origin.EXPLORATION);
        set(rig.smart, "tapWasPredicted", true); set(rig.smart, "tapSubmittedAid", A); set(rig.smart, "tapSelectedAid", A);
        rig.fixture.waitMs(40); hciAt = now(); rig.hci(A, hciAt);
        assertNotNull(get(rig.smart, "pendingLearning"));
    }
    private void deliver(Map<String,Integer> values, long sampledAt) {
        Bundle packet = FrameCapture097Test.packet(values, sampledAt, "late-causal");
        packet.putLong("at", now()); packet.putLong("receivedAt", now());
        Bundle receipts = new Bundle(); values.keySet().forEach(key -> receipts.putLong(key, now()));
        packet.putBundle("signalReceivedTimes", receipts); Broker.causal = packet;
    }
    private void awaitCapture() { rig.fixture.waitMs(Math.max(0, hciAt + 3000 - now())); }
    private ObservationLedger.Visit saved() throws Exception {
        assertEquals(1, rig.ledger().visits.size()); return rig.ledger().visits.get(0);
    }
    @Test public void preHciMeasurementsDeliveredLaterCreateOnlyAWeakTrialWithOriginalClocksAndSourceEpisode() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION);
        EvidenceIdentity initial = rig.identity(); SmartEngine.Frame preview = rig.frozen();
        rig.fixture.waitMs(100); long received = now(); deliver(SCENE, hciAt - 1);
        awaitCapture(); assertEquals(1, Broker.causalCalls);
        assertEquals("Precommit evidence stays frozen until its quiet commit", preview, rig.frozen());
        rig.finish(); ObservationLedger.Visit visit = saved();
        assertEquals(4, visit.frame().signals().size()); assertEquals(hciAt, visit.frame().elapsed());
        assertTrue(visit.frame().observed().values().stream().allMatch(at -> at == hciAt - 1));
        assertEquals(initial.contactId(), visit.identity().contactId()); assertEquals(initial.visitId(), visit.identity().visitId());
        assertEquals(initial.selectionEpisodeId(), visit.identity().selectionEpisodeId());
        assertEquals(EvidenceIdentity.Origin.EXPLORATION, ((VisitTracker)get(rig.smart, "visits")).origin());
        assertEquals(EvidenceIdentity.Origin.ASSOCIATION, visit.identity().origin());
        assertFalse(visit.trusted()); assertEquals(1, rig.engine().samples.size());
        var sample = rig.engine().samples.get(0); assertTrue(sample.inferred()); assertFalse(sample.settled());
        assertFalse(sample.identity().supportsMatureSupport()); assertEquals(0L, get(rig.smart, "parsedSuccesses"));
        assertTrue(visit.rawDetails().values().stream().allMatch(raw -> Long.toString(received).equals(raw.get("brokerReceivedElapsed"))));
        assertTrue(visit.rawDetails().values().stream().allMatch(raw -> Long.toString(hciAt).equals(raw.get("hciElapsed"))));
        var decoded = LearningPersistence.readDetailed(rig.fixture.context.getSharedPreferences("audit060_model", 0).getString("model", ""));
        assertEquals(0, decoded.rejectedRows()); assertEquals(visit, decoded.data().visits().get(0));
        Bundle metadata = LearningBrowserModel.metadata(new LearningBrowserModel.State(rig.ledger(), rig.engine(), rig.daily(),
            List.of(new SmartEngine.Card(A, "A", true, "")), wall()), visit);
        assertTrue(metadata.getString("detail").contains("交互前采样、稍后送达"));
        String trace = get(rig.smart, "learningTrace").toString();
        assertTrue(trace.contains("Wi-Fi 2 / BLE 1 / 基站 1 / 协议 0"));
    }
    @Test public void samplesActuallyTakenAfterHciCannotFillTheFrozenScene() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); rig.fixture.waitMs(100); deliver(SCENE, hciAt + 1);
        awaitCapture(); rig.finish(); assertTrue(saved().frame().signals().isEmpty()); assertTrue(rig.engine().samples.isEmpty());
        assertTrue(saved().identity().featureMeasurements().isEmpty());
    }
    @Test public void mixedProjectionKeepsEachFeaturesOwnSamplingTimeAndRejectsFutureOne() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); rig.fixture.waitMs(100); deliver(SCENE, hciAt - 1);
        Broker.causal.getBundle("signalTimes").putLong("b:beacon", hciAt + 1);
        awaitCapture(); rig.finish(); ObservationLedger.Visit visit = saved();
        assertEquals(3, visit.frame().signals().size());
        assertTrue(visit.frame().signals().keySet().stream().noneMatch(key -> key.startsWith("b:")));
        assertEquals(visit.frame().signals().keySet(), visit.identity().featureMeasurements().keySet());
        assertEquals(visit.frame().signals().keySet(), visit.rawDetails().keySet());
    }
    @Test public void currentModelSelectionCannotBecomeAnIndependentAssociationFromLateRadio() throws Exception {
        begin(EvidenceIdentity.Origin.MODEL); rig.fixture.waitMs(100); deliver(SCENE, hciAt - 1);
        awaitCapture(); rig.finish(); assertEquals(4, saved().frame().signals().size());
        assertEquals(EvidenceIdentity.Origin.MODEL, saved().identity().origin()); assertTrue(saved().predicted());
        assertTrue(rig.engine().samples.isEmpty());
    }
    @Test public void missingPerFeatureMeasurementNeverCreatesATrial() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); rig.fixture.waitMs(100); deliver(SCENE, hciAt - 1);
        Broker.causal.putBundle("signalMeasurements", new Bundle());
        awaitCapture(); rig.finish(); assertTrue(rig.engine().samples.isEmpty());
        assertEquals(EvidenceIdentity.Origin.EXPLORATION, saved().identity().origin());
        assertTrue(((String)get(rig.smart, "dailyMessage")).contains("采样身份"));
    }
    @Test public void projectionWithoutCurrentCutoffProofPreservesTheInitialCapture() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); SmartEngine.Frame original = rig.frozen();
        rig.fixture.waitMs(100); deliver(SCENE, hciAt - 1); Broker.cutoffOffset = 1;
        awaitCapture(); rig.finish(); assertEquals(original, saved().frame()); assertTrue(rig.engine().samples.isEmpty());
    }
    @Test public void emptyCausalProjectionDoesNotResurrectTheEntryFrame() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); rig.fixture.waitMs(100); deliver(Map.of(), hciAt - 1);
        awaitCapture(); rig.finish(); assertTrue(saved().frame().signals().isEmpty()); assertTrue(rig.engine().samples.isEmpty());
    }
    @Test public void lateTimerCannotCrossAttemptOrCardRevision() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); Runnable capture = (Runnable)get(rig.smart, "causalLearningTask");
        Runnable commit = (Runnable)get(rig.smart, "pendingLearning");
        rig.fixture.waitMs(100); deliver(SCENE, hciAt - 1);
        set(rig.smart, "attemptRevision", (Long)get(rig.smart, "attemptRevision") + 1);
        set(rig.smart, "tapSelectedAid", B); set(rig.smart, "tapSubmittedAid", B);
        capture.run(); commit.run(); assertEquals(0, Broker.causalCalls);
        assertTrue(rig.ledger().visits.isEmpty()); assertTrue(rig.engine().samples.isEmpty());
    }
    @Test public void clearCancelsPendingCaptureAndPreviouslyQueuedClosures() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); Runnable capture = (Runnable)get(rig.smart, "causalLearningTask");
        Runnable commit = (Runnable)get(rig.smart, "pendingLearning");
        rig.ledger().record("existing-before-clear", A, rig.frozen(), wall(), false, false, rig.identity());
        var save = SmartCoordinator.class.getDeclaredMethod("save"); save.setAccessible(true); assertEquals(true, save.invoke(rig.smart));
        var prefs = rig.fixture.context.getSharedPreferences("audit060_model", 0);
        assertEquals(1, LearningPersistence.read(prefs.getString("model", "")).visits().size());
        long generation = prefs.getLong("learning_generation", 0); Broker.readerGeneration = 7;
        assertEquals("OK", rig.smart.clearLearningResult().getString("code")); rig.fixture.idle();
        assertEquals(1, Broker.clearCalls); assertEquals(8, Broker.readerGeneration);
        assertEquals(generation + 1, prefs.getLong("learning_generation", -1));
        assertEquals(8, prefs.getLong("reader_min_generation", -1)); assertFalse(prefs.contains("reader_clear_target"));
        assertEquals(-1L, get(rig.smart, "pendingReaderClear")); assertNull(get(rig.smart, "causalLearningTask"));
        assertTrue(LearningPersistence.read(prefs.getString("model", "")).visits().isEmpty());
        rig.fixture.waitMs(100); deliver(SCENE, hciAt - 1); capture.run(); commit.run();
        assertEquals(0, Broker.causalCalls); assertNull(get(rig.smart, "pendingLearning"));
        assertTrue(rig.ledger().visits.isEmpty()); assertTrue(rig.engine().samples.isEmpty());
        assertTrue(LearningPersistence.read(prefs.getString("model", "")).visits().isEmpty());
    }
    @Test public void absentProtocolGenerationCannotPretendClearSucceededOrCancelPendingEvidence() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION);
        rig.ledger().record("preserved-without-reader", A, rig.frozen(), wall(), false, false, rig.identity());
        var save = SmartCoordinator.class.getDeclaredMethod("save"); save.setAccessible(true); assertEquals(true, save.invoke(rig.smart));
        var prefs = rig.fixture.context.getSharedPreferences("audit060_model", 0);
        String original = prefs.getString("model", ""); Object pending = get(rig.smart, "pendingLearning");
        Object capture = get(rig.smart, "causalLearningTask"); long generation = prefs.getLong("learning_generation", 0);
        assertEquals("UNAVAILABLE", rig.smart.clearLearningResult().getString("code"));
        assertEquals(0, Broker.clearCalls); assertSame(pending, get(rig.smart, "pendingLearning"));
        assertSame(capture, get(rig.smart, "causalLearningTask")); assertEquals(original, prefs.getString("model", ""));
        assertEquals(generation, prefs.getLong("learning_generation", 0)); assertEquals(1, rig.ledger().visits.size());
    }
    @Test public void revokedOriginalMeasurementBlocksSupplementAndCommit() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION);
        var row = rig.ledger().record("withdrawn-before-commit", A, rig.frozen(), wall(), false, false, rig.identity());
        assertNotNull(rig.ledger().revoke(row.recordId(), row.revision(), "user withdrawal", wall()));
        rig.fixture.waitMs(100); deliver(SCENE, hciAt - 1); awaitCapture(); rig.finish();
        assertEquals(0, Broker.causalCalls); assertEquals(1, rig.ledger().visits.size());
        assertFalse(rig.ledger().visits.get(0).isActive()); assertTrue(rig.engine().samples.isEmpty());
    }
    @Test public void aSavedRecordCannotAcquireLaterRadioOrASecondTrainingVisit() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); Runnable capture = (Runnable)get(rig.smart, "causalLearningTask");
        rig.fixture.waitMs(100); deliver(SCENE, hciAt - 1); awaitCapture(); rig.finish();
        ObservationLedger.Visit original = saved(); int calls = Broker.causalCalls;
        deliver(Map.of("w:elsewhere", -40), now()); capture.run();
        assertEquals(original, saved()); assertEquals(calls, Broker.causalCalls); assertEquals(1, rig.engine().samples.size());
    }
    @Test public void unprovedFeatureDeliveryCannotSupplyASupplement() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); rig.fixture.waitMs(100); deliver(SCENE, hciAt - 1);
        Broker.causal.putBundle("signalReceivedTimes", new Bundle());
        awaitCapture(); rig.finish(); assertTrue(saved().frame().signals().isEmpty()); assertTrue(rig.engine().samples.isEmpty());
    }
    @Test public void anUnavailableCardAtCommitCannotReceiveTheEarlierCausalScene() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); rig.fixture.waitMs(100); deliver(SCENE, hciAt - 1);
        awaitCapture(); Runnable commit = (Runnable)get(rig.smart, "pendingLearning");
        set(rig.smart, "cards", List.of(new SmartEngine.Card(B, "B", true, "")));
        commit.run(); assertTrue(rig.ledger().visits.isEmpty()); assertTrue(rig.engine().samples.isEmpty());
    }
    @Test public void unavailableCausalHistoryKeepsOriginalEvidenceWithoutClaimingLateData() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); SmartEngine.Frame original = rig.frozen();
        awaitCapture(); rig.finish(); assertEquals(original, saved().frame());
        assertTrue(saved().rawDetails().values().stream().noneMatch(raw -> raw.containsKey("brokerReceivedElapsed")));
    }
}
