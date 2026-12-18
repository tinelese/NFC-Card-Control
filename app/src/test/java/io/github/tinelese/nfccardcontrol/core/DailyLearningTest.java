package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class DailyLearningTest {
    private final DailyLearning learning = new DailyLearning();
    private SmartEngine.Frame frame(long now) { return new SmartEngine.Frame(Map.of("w:site", -50), Set.of(), now, 10, Map.of("w:site", now)); }
    @Test public void activationAloneNeverCreatesEvidence() {
        assertTrue(EvidenceFixtures.accept(learning,"A", frame(1000), DailyLearning.Evidence.ACTIVATION, 100000, 1000, "first").samples().isEmpty());
        assertTrue(learning.tentative.isEmpty());
    }
    @Test public void trustedResultIsNotLostBehindEarlierWeakObservationThrottle() {
        EvidenceFixtures.accept(learning,"A", frame(1000), DailyLearning.Evidence.REPORTED, 100000, 1000, "first");
        var result = EvidenceFixtures.accept(learning,"A", frame(1100), DailyLearning.Evidence.PARSED_SUCCESS, 100100, 1100, "first");
        assertTrue(result.trusted()); assertEquals(1, result.samples().size()); assertTrue(learning.tentative.isEmpty());
        assertTrue(EvidenceFixtures.accept(learning,"A", frame(1200), DailyLearning.Evidence.PARSED_SUCCESS, 100200, 1200, "first").samples().isEmpty());
    }
    @Test public void independentlyParsedSuccessLearnsWithoutManualSelection() {
        var result = EvidenceFixtures.accept(learning,"A", frame(1000), DailyLearning.Evidence.PARSED_SUCCESS, 100000, 1000, "first");
        assertTrue(result.trusted()); assertEquals(1, result.samples().size());
        assertEquals("A", result.samples().get(0).aid());
        assertTrue(EvidenceFixtures.accept(learning,"A", frame(1500), DailyLearning.Evidence.PARSED_SUCCESS, 100500, 1500, "first").samples().isEmpty());
    }
    @Test public void unverifiedReportsNeedIndependentCorroboration() {
        var first = EvidenceFixtures.accept(learning,"A", frame(1000), DailyLearning.Evidence.REPORTED, 100000, 1000, "first");
        assertEquals(1, first.samples().size()); assertFalse(first.samples().get(0).settled());
        assertTrue(EvidenceFixtures.accept(learning,"A", frame(2000), DailyLearning.Evidence.REPORTED, 101000, 2000, "first").samples().isEmpty());
        assertEquals(1, learning.tentative.size());
        var result = EvidenceFixtures.accept(learning,"A", frame(11000), DailyLearning.Evidence.REPORTED, 110000, 11000, "second");
        assertEquals(2, result.samples().size()); assertFalse(result.trusted()); assertTrue(learning.tentative.isEmpty());
    }
    @Test public void conflictingCardsAtSameSceneDoNotPromoteWeakEvidence() {
        EvidenceFixtures.accept(learning,"B", frame(1000), DailyLearning.Evidence.REPORTED, 100000, 1000, "first");
        for (int i = 0; i < 5; i++)
            assertTrue(EvidenceFixtures.accept(learning,"A", frame(1000 + i * 60000), DailyLearning.Evidence.REPORTED, 100000 + i * 60000, 1000 + i * 60000).samples().stream().noneMatch(DailyLearning.Observation::settled));
    }
    @Test public void explicitFailureOrCorrectionClearsTentativeSamples() {
        EvidenceFixtures.accept(learning,"A", frame(1000), DailyLearning.Evidence.REPORTED, 100000, 1000, "first");
        assertTrue(EvidenceFixtures.accept(learning,"A", frame(2000), DailyLearning.Evidence.PARSED_FAILURE, 101000, 2000, "first").samples().isEmpty());
        assertTrue(learning.tentative.isEmpty());
    }
    @Test public void missingStaleFutureOrWearableOnlySceneCannotTrain() {
        for (SmartEngine.Frame frame : Arrays.asList(null, new SmartEngine.Frame(Map.of(), Set.of(), 100000, 9),
                frame(0), frame(100001), new SmartEngine.Frame(Map.of("c:watch", -50), Set.of(), 100000, 9))) {
            assertTrue(EvidenceFixtures.accept(learning,"A", frame, DailyLearning.Evidence.PARSED_SUCCESS, 200000, 100000).samples().isEmpty());
        }
    }
    @Test public void pendingHistoryIsBoundedAndExpiredRecordsDoNotCorroborate() {
        for (int i = 0; i < 150; i++) EvidenceFixtures.accept(learning,"A" + i, frame(1000), DailyLearning.Evidence.REPORTED, 100000, 1000, "first");
        assertEquals(120, learning.tentative.size());
        EvidenceFixtures.accept(learning,"B", frame(1000), DailyLearning.Evidence.REPORTED, 100000 + DailyLearning.HISTORY_MS + 1, 1000);
        assertEquals(120, learning.tentative.size());
        assertEquals(1, learning.activePending(100000 + DailyLearning.HISTORY_MS + 1));
    }
    @Test public void persistedDuplicateReportsCannotManufactureIndependentVisits() {
        for (int i = 0; i < 5; i++) learning.tentative.add(new DailyLearning.Observation("A", frame(1000), 100000 + i));
        var result = EvidenceFixtures.accept(learning,"A", frame(1000), DailyLearning.Evidence.REPORTED, 100010, 1000);
        assertEquals(1, result.samples().size()); assertFalse(result.samples().get(0).settled());
    }
}
