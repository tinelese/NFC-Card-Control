package io.github.tinelese.nfccardcontrol.hook;

import io.github.tinelese.nfccardcontrol.core.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import static io.github.tinelese.nfccardcontrol.hook.FrameCapture097Test.*;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static org.junit.Assert.*;

/** Reproduces the trial-advice learning bug through RF, candidate, HCI and quiet-window ingress. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class LearningCoordinator097Test {
    private Rig rig;
    @Before public void setup() throws Exception { rig = new Rig(); rig.setup(); }
    @After public void cleanup() { rig.close(); }

    private void passiveContact(String contact, String measurement) throws Exception {
        rig.begin(contact, measurement); advance(10); rig.candidate(A, true);
        assertEquals(A, rig.smart.cardState().aid()); assertTrue(rig.activations.isEmpty());
        assertTrue(rig.controller.snapshot().getParcelableArrayList("history").isEmpty());
        assertFalse((Boolean)get(rig.smart, "tapWasPredicted"));
        assertEquals("The trial candidate must really enter the coordinator", A,
            ((ReaderCandidates)get(rig.smart, "readerCandidates")).choose(java.util.Set.of(A, B), now()));
        assertFalse(((ReaderCandidates)get(rig.smart, "readerCandidates")).ready(A, java.util.Set.of(A, B), now()));
        advance(10); rig.hci(A, now()); rig.finish();
    }

    @Test public void keepingCurrentCardOnTrialAdviceArchivesAnUnattributedExchange() throws Exception {
        passiveContact("passive-one", "scan-one");
        assertEquals(1, rig.ledger().visits.size()); var observation = rig.ledger().visits.get(0);
        assertFalse(observation.predicted()); assertFalse(observation.trusted());
        assertEquals(EvidenceIdentity.Origin.UNATTRIBUTED, observation.identity().origin());
        assertFalse(observation.frame().signals().isEmpty());
        assertEquals(1, rig.daily().tentative.size());
        assertTrue(rig.engine().samples.isEmpty());
        long wall = ((java.util.function.LongSupplier)get(rig.smart, "wallClock")).getAsLong();
        SmartEngine.Decision trial = rig.engine().decide(java.util.List.of(
            new SmartEngine.Card(A, "A", true, "same"), new SmartEngine.Card(B, "B", true, "same")),
            rig.frozen(), B, "", 0, java.util.Map.of(), wall, now());
        assertFalse(trial.change()); assertEquals(SmartEngine.Readiness.NONE, trial.readiness());
        assertEquals(0L, ((Long)get(rig.smart, "parsedSuccesses")).longValue());
    }

    @Test public void twoUnlabelledContactsRetainBothObservationsWithoutPromotingEither() throws Exception {
        passiveContact("passive-one", "scan-one");
        var first = rig.ledger().visits.get(0);
        passiveContact("passive-two", "scan-two");
        assertEquals(2, rig.ledger().visits.size());
        assertEquals(first, rig.ledger().find(first.recordId()));
        assertTrue(rig.engine().samples.isEmpty());
        assertTrue(rig.ledger().visits.stream().allMatch(v -> !v.predicted() && !v.trusted()
            && v.identity().origin() == EvidenceIdentity.Origin.UNATTRIBUTED));
        assertEquals(0L, ((Long)get(rig.smart, "parsedSuccesses")).longValue());
        assertEquals(0L, ((Integer)get(rig.smart, "autoSamples")).longValue());
    }

    @Test public void laterContactReusingSameRadioMeasurementCannotBecomeIndependentSupport() throws Exception {
        passiveContact("cached-one", "same-radio-scan");
        var measurements = rig.ledger().visits.get(0).identity().featureMeasurements();
        assertFalse(measurements.isEmpty());
        passiveContact("cached-two", "same-radio-scan");
        assertEquals(2, rig.ledger().visits.size());
        assertTrue(rig.ledger().visits.stream().allMatch(v -> v.identity().featureMeasurements().equals(measurements)));
        assertTrue(rig.engine().samples.isEmpty());
        assertEquals(0L, ((Long)get(rig.smart, "parsedSuccesses")).longValue());
    }

    @Test public void realExecutionAndLaterUnassistedContactKeepTheOriginalModelSource() throws Exception {
        rig.begin("model-execution", "model-scan-one"); advance(10); rig.candidate(B, true);
        // Also reaches execution on 0.9.5, whose complete request still waited 220 ms.
        rig.fixture.waitMs(700);
        assertEquals(java.util.List.of(B), rig.activations); assertEquals(B, rig.smart.cardState().aid());
        assertEquals(EvidenceIdentity.Origin.MODEL, ((VisitTracker)get(rig.smart, "visits")).origin());
        rig.hci(B, now()); rig.finish();
        assertEquals(1, rig.ledger().visits.size()); assertTrue(rig.ledger().visits.get(0).predicted());
        assertEquals(EvidenceIdentity.Origin.MODEL, rig.ledger().visits.get(0).identity().origin());
        assertTrue(rig.engine().samples.isEmpty());
        ObservationLedger.Visit executed = rig.ledger().visits.get(0);

        rig.begin("model-inherited", "model-scan-two"); advance(10); rig.candidate(B, true);
        assertEquals(java.util.List.of(B), rig.activations);
        assertFalse("The second contact has not submitted another automatic execution", (Boolean)get(rig.smart, "tapWasPredicted"));
        assertEquals(EvidenceIdentity.Origin.MODEL, ((VisitTracker)get(rig.smart, "visits")).origin());
        advance(10); rig.hci(B, now()); rig.finish();
        assertEquals(2, rig.ledger().visits.size()); assertTrue(rig.engine().samples.isEmpty());
        ObservationLedger.Visit original = rig.ledger().find(executed.recordId());
        assertTrue(original.predicted()); assertEquals(EvidenceIdentity.Origin.MODEL, original.identity().origin());
        assertTrue(rig.ledger().visits.stream().allMatch(v -> v.identity().origin() == EvidenceIdentity.Origin.MODEL));
        assertEquals(EvidenceIdentity.Origin.MODEL, ((VisitTracker)get(rig.smart, "visits")).origin());
        assertTrue(rig.ledger().visits.stream().noneMatch(visit -> visit.trusted()
            || visit.identity().origin() == EvidenceIdentity.Origin.PASSIVE));
        assertEquals(0L, ((Integer)get(rig.smart, "autoSamples")).longValue());
        assertEquals(0L, ((Long)get(rig.smart, "parsedSuccesses")).longValue());
    }
}
