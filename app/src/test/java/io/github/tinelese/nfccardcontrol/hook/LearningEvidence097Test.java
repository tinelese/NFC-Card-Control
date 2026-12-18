package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import io.github.tinelese.nfccardcontrol.core.*;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
public class LearningEvidence097Test {
    private static final long WALL = 2_000_000_000_000L;
    private static final Map<String,Integer> RADIOS = Map.of("w:site", -48, "b:reader", -56);
    private static final List<SmartEngine.Card> CARDS = List.of(
        new SmartEngine.Card("A", "first", true, "same"), new SmartEngine.Card("B", "second", true, "same"));
    private static EvidenceIdentity identity(String contact, EvidenceIdentity.Origin origin) {
        return new EvidenceIdentity(contact, "visit:" + contact, "packet:" + contact,
            origin == EvidenceIdentity.Origin.PASSIVE ? "" : "selection", origin,
            Map.of("w:site", contact + ":wifi", "b:reader", contact + ":ble"));
    }
    private static SmartEngine.Frame frame(long at) {
        return new SmartEngine.Frame(RADIOS, Set.of(), at, 9, Map.of("w:site", at, "b:reader", at));
    }
    private static LearningBrowserModel.State state(ObservationLedger ledger, SmartEngine engine, DailyLearning daily) {
        return new LearningBrowserModel.State(ledger, engine, daily, CARDS, WALL + 100000);
    }
    private static ObservationLedger.Visit weak(ObservationLedger ledger, SmartEngine engine, DailyLearning daily,
                                                String aid, String contact, EvidenceIdentity.Origin origin, long at) {
        EvidenceIdentity source = identity(contact, origin);
        ObservationLedger.Visit recorded = ledger.record(contact, aid, frame(at), WALL + at,
            origin == EvidenceIdentity.Origin.MODEL, false, source);
        DailyLearning.Result result = daily.accept(aid, frame(at), DailyLearning.Evidence.PARSED_OBSERVATION,
            WALL + at, at, contact, source);
        for (DailyLearning.Observation observation : result.samples())
            engine.learn(aid, observation.frame(), observation.wall(), !result.trusted(), result.directed(), observation.settled(), observation.identity());
        ledger.captureSamples(engine.samples);
        return ledger.find(recorded.recordId());
    }
    private static Bundle metadata(LearningBrowserModel.State state, ObservationLedger.Visit visit) {
        return LearningBrowserModel.metadata(state, LearningBrowserModel.observationId(visit));
    }

    @Test public void savedPassiveTrialAndPredictedObservationHaveDifferentEvidenceStates() {
        ObservationLedger ledger = new ObservationLedger(); SmartEngine engine = new SmartEngine(); DailyLearning daily = new DailyLearning();
        var trial = weak(ledger, engine, daily, "A", "natural", EvidenceIdentity.Origin.PASSIVE, 1000);
        var predicted = weak(ledger, engine, daily, "A", "predicted", EvidenceIdentity.Origin.MODEL, 23000);
        var state = state(ledger, engine, daily); Bundle trialRow = metadata(state, trial), predictedRow = metadata(state, predicted);
        assertEquals("trial", trialRow.getString("status")); assertEquals("pending", predictedRow.getString("status"));
        assertTrue(LearningBrowserModel.groupRows(state, "pending").isEmpty());
        assertEquals(2, LearningBrowserModel.historyRows(state).size()); assertEquals(1, LearningBrowserModel.groupRows(state, "radio").size());
    }

    @Test public void unknownAssociationCanBeUsedButNeverClaimsIndependentSupport() {
        ObservationLedger ledger = new ObservationLedger(); SmartEngine engine = new SmartEngine(); DailyLearning daily = new DailyLearning();
        var trial = weak(ledger, engine, daily, "A", "association", EvidenceIdentity.Origin.ASSOCIATION, 1000);
        Bundle row = metadata(state(ledger, engine, daily), trial);
        assertEquals("trial", row.getString("status"));
        assertTrue(LearningBrowserModel.groupRows(state(ledger, engine, daily), "pending").isEmpty());
        assertFalse(MemoryPolicy.established(engine.samples.get(0)));
    }

    @Test public void independentPromotionChangesUseStateWithoutRewritingOriginalHistory() {
        ObservationLedger ledger = new ObservationLedger(); SmartEngine engine = new SmartEngine(); DailyLearning daily = new DailyLearning();
        var first = weak(ledger, engine, daily, "A", "first", EvidenceIdentity.Origin.PASSIVE, 1000);
        var second = weak(ledger, engine, daily, "A", "second", EvidenceIdentity.Origin.PASSIVE, 23000);
        var state = state(ledger, engine, daily);
        for (var visit : List.of(first, second)) {
            Bundle row = metadata(state, visit); assertEquals("active", row.getString("status"));
            assertEquals(visit.wall(), row.getLong("wall"));
        }
        assertEquals(2, LearningBrowserModel.historyRows(state).size());
        assertTrue(LearningBrowserModel.groupRows(state, "pending").isEmpty());
        assertEquals(EvidenceIdentity.Origin.PASSIVE, ledger.find(first.recordId()).identity().origin());
    }

    @Test public void exactTrialWithdrawalAndRestorationPreserveTheOriginalEvidence() {
        ObservationLedger ledger = new ObservationLedger(); SmartEngine engine = new SmartEngine(); DailyLearning daily = new DailyLearning();
        var visit = weak(ledger, engine, daily, "A", "first", EvidenceIdentity.Origin.PASSIVE, 1000);
        SmartEngine.Sample original = engine.samples.get(0); var state = state(ledger, engine, daily);
        String id = LearningBrowserModel.observationId(visit);
        Bundle revoked = LearningBrowserModel.action(state, id, "revoke", visit.revision());
        assertEquals("OK", revoked.getString("code")); assertEquals("revoked", revoked.getBundle("row").getString("status"));
        assertTrue(engine.samples.isEmpty());
        Bundle restored = LearningBrowserModel.action(state, id, "restore", ledger.find(visit.recordId()).revision());
        assertEquals("OK", restored.getString("code")); assertEquals("trial", restored.getBundle("row").getString("status"));
        assertEquals(List.of(original), engine.samples); assertFalse(MemoryPolicy.established(engine.samples.get(0)));
        assertEquals(1, daily.tentative.size()); assertEquals(original.time(), daily.tentative.get(0).wall());
        weak(ledger, engine, daily, "A", "second", EvidenceIdentity.Origin.PASSIVE, 23000);
        assertEquals(2, engine.samples.size()); assertTrue(engine.samples.stream().allMatch(MemoryPolicy::established));
    }

    @Test public void conflictingRestoreStaysInReviewAndNeverMergesDifferentCards() {
        ObservationLedger ledger = new ObservationLedger(); SmartEngine engine = new SmartEngine(); DailyLearning daily = new DailyLearning();
        var first = weak(ledger, engine, daily, "A", "first", EvidenceIdentity.Origin.PASSIVE, 1000);
        var state = state(ledger, engine, daily); String id = LearningBrowserModel.observationId(first);
        LearningBrowserModel.action(state, id, "revoke", first.revision());
        var rival = weak(ledger, engine, daily, "B", "rival", EvidenceIdentity.Origin.PASSIVE, 23000);
        Bundle restored = LearningBrowserModel.action(state, id, "restore", ledger.find(first.recordId()).revision());
        assertEquals("CONFLICT", restored.getString("code"));
        assertEquals("conflict", restored.getBundle("row").getString("status"));
        assertEquals(2, LearningBrowserModel.historyRows(state).size());
        assertEquals(1, LearningBrowserModel.groupRows(state, "pending").size());
        assertEquals(LearningBrowserModel.observationId(rival), LearningBrowserModel.groupRows(state, "radio").get(0).getString("id"));
    }
}
