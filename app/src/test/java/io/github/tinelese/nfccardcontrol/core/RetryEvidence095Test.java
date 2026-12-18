package io.github.tinelese.nfccardcontrol.core;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public class RetryEvidence095Test {
    private static final List<String> CARDS = List.of("A", "B");
    private static final Set<String> ELIGIBLE = Set.of("A", "B");

    private SmartEngine.Frame scene(long at) {
        return new SmartEngine.Frame(Map.of("w:shared", -50), Set.of(), at, 9);
    }
    private TapExplorer retry() {
        TapExplorer explorer = new TapExplorer();
        explorer.begin(1000, "A", scene(1000), false);
        explorer.off(2000);
        explorer.begin(3000, "A", scene(3000), false);
        return explorer;
    }
    private String next(TapExplorer explorer, long now, String current) {
        return explorer.next(now, current, CARDS, scene(now), false, false);
    }

    @Test public void explorationWaitsOnlyUntilTheFixedSourceTimeDeadline() {
        TapExplorer explorer = retry();
        assertEquals(3350, explorer.retryObservationDeadline());
        assertEquals(350, explorer.retryObservationDelay(3000));
        assertEquals("", next(explorer, 3000, "A"));
        explorer.begin(3200, "A", scene(3200), false); // Duplicate ON, not another contact.
        assertEquals(3350, explorer.retryObservationDeadline());
        assertEquals(150, explorer.retryObservationDelay(3200));
        explorer.transaction(); explorer.observe(scene(3300), 3300);
        assertEquals(1, explorer.retryObservationDelay(3349));
        assertEquals("", next(explorer, 3349, "A"));
        assertEquals(1, explorer.attempts()); // Waiting does not consume the next card.
        assertEquals(0, explorer.retryObservationDelay(3350));
        assertEquals("B", next(explorer, 3350, "A"));
        assertEquals(0, explorer.retryObservationDelay(3900)); // A delayed worker adds no new wait.
    }

    @Test public void aFurtherRealContactGetsOneNewObservationWindowWithoutCycling() {
        TapExplorer explorer = retry();
        assertEquals("B", next(explorer, 3350, "A"));
        explorer.attempted("B");
        assertEquals(-1, explorer.retryObservationDeadline());
        assertEquals(0, explorer.retryObservationDelay(3351));
        assertEquals("", next(explorer, 3400, "B"));
        explorer.off(4000); explorer.begin(5000, "B", scene(5000), false);
        assertEquals(5350, explorer.retryObservationDeadline());
        assertEquals(350, explorer.retryObservationDelay(5000));
        assertEquals("", next(explorer, 5100, "B"));
        assertEquals("A", next(explorer, 5350, "B"));
        assertEquals(1, explorer.recoveryRounds());
    }

    @Test public void priorContactSupportCannotProtectTheNextContact() {
        TapExplorer explorer = retry();
        assertTrue(explorer.protectCurrent(3180, "A", "A", true));
        assertEquals("", next(explorer, 3400, "A"));
        explorer.off(4000); explorer.begin(5000, "A", scene(5000), false);
        assertFalse(explorer.protectCurrent(5000, "A", "", false));
        assertFalse(explorer.protectCurrent(5200, "A", "A", false));
        assertEquals("B", next(explorer, 5350, "A"));
    }

    @Test public void sharedRadioOrRepeatedUnqualifiedAdviceCannotExtendTheWait() {
        TapExplorer explorer = retry();
        for (long now : new long[]{3000, 3100, 3300, 3349, 3350}) {
            explorer.observe(scene(now), now);
            assertFalse(explorer.protectCurrent(now, "A", "A", false));
        }
        assertEquals(0, explorer.retryObservationDelay(3350));
        assertEquals("B", next(explorer, 3350, "A"));
    }

    @Test public void currentContactSupportSurvivesWithdrawalButAnotherCandidateSupersedesIt() {
        TapExplorer explorer = retry();
        assertTrue(explorer.protectCurrent(3180, "A", "A", true));
        assertTrue(explorer.protectCurrent(3300, "A", "", false));
        assertTrue(explorer.protectCurrent(3350, "A", "A", false));
        assertEquals("", next(explorer, 3350, "A"));
        assertFalse(explorer.protectCurrent(3400, "A", "B", true));
        assertFalse(explorer.protectCurrent(3401, "A", "", false));
        assertEquals("B", next(explorer, 3401, "A"));
    }

    @Test public void repeatedContactsMayEachUseTheirOwnConcreteRequestWithoutPromotingSuccess() {
        TapExplorer explorer = retry();
        for (long at : new long[]{3000, 5000, 7000}) {
            if (at > 3000) explorer.begin(at, "A", scene(at), false);
            assertTrue(explorer.protectCurrent(at + 180, "A", "A", true));
            explorer.transaction();
            assertTrue(explorer.retrying());
            assertEquals("", next(explorer, at + 400, "A"));
            assertEquals(1, explorer.attempts());
            explorer.off(at + 1000);
        }
    }

    @Test public void delayedSameContactResumptionKeepsItsDeadlineAndExistingProtection() {
        TapExplorer explorer = retry();
        explorer.off(3100);
        assertEquals(-1, explorer.retryObservationDeadline());
        assertEquals(0, explorer.retryObservationDelay(3120));
        assertFalse(explorer.protectCurrent(3120, "A", "A", true));
        assertTrue(explorer.resumeContact(3150));
        assertEquals(3350, explorer.retryObservationDeadline());
        assertEquals(200, explorer.retryObservationDelay(3150));
        assertTrue(explorer.protectCurrent(3180, "A", "A", true));
        explorer.off(3200);
        assertTrue(explorer.resumeContact(3250));
        assertEquals(3350, explorer.retryObservationDeadline());
        assertEquals(100, explorer.retryObservationDelay(3250));
        assertTrue(explorer.protectCurrent(3400, "A", "", false));
        assertEquals("", next(explorer, 3400, "A"));
    }

    @Test public void explicitFailureReleasesTheHoldWithoutRestartingObservation() {
        TapExplorer explorer = retry();
        assertTrue(explorer.protectCurrent(3100, "A", "A", true));
        explorer.failure();
        assertEquals(-1, explorer.retryObservationDeadline());
        assertEquals(0, explorer.retryObservationDelay(3101));
        assertFalse(explorer.protectCurrent(3101, "A", "", false));
        assertEquals("B", next(explorer, 3101, "A"));
    }

    @Test public void successManualAndSelectionCannotBeReopenedByAResumedContact() {
        for (String stop : List.of("success", "manual", "selected")) {
            TapExplorer explorer = retry();
            if (stop.equals("success")) explorer.success();
            else if (stop.equals("manual")) explorer.cancel();
            else explorer.attempted("B");
            explorer.off(3100); assertTrue(explorer.resumeContact(3150));
            assertEquals(-1, explorer.retryObservationDeadline());
            assertEquals(0, explorer.retryObservationDelay(3150));
            assertFalse(explorer.protectCurrent(3180, "A", "A", true));
            assertEquals("", next(explorer, 3350, "A"));
        }
        TapExplorer explorer = retry(); explorer.off(4000);
        explorer.begin(5000, "A", scene(5000), true);
        assertEquals(-1, explorer.retryObservationDeadline());
        assertEquals(0, explorer.retryObservationDelay(5000));
        assertFalse(explorer.protectCurrent(5180, "A", "A", true));
        assertEquals("", next(explorer, 5350, "A"));
    }

    @Test public void resetClockRollbackAndMissingRealRemovalGrantNoObservationOrExploration() {
        TapExplorer explorer = retry();
        assertEquals(0, explorer.retryObservationDelay(2999));
        assertEquals("", next(explorer, 2999, "A"));
        explorer.reset();
        assertEquals(-1, explorer.retryObservationDeadline());
        assertFalse(explorer.resumeContact(3200));
        explorer.begin(4000, "A", scene(4000), false);
        assertEquals(0, explorer.retryObservationDelay(4000));
        assertEquals("", next(explorer, 4500, "A"));
        explorer.off(4600); explorer.begin(4700, "A", scene(4700), false);
        assertEquals(0, explorer.retryObservationDelay(4700));
        assertEquals("", next(explorer, 5100, "A"));
    }

    @Test public void readySpecificEvidenceCanHoldImmediatelyOnlyInItsOwnContact() {
        ReaderCandidates candidates = new ReaderCandidates();
        candidates.replace(Map.of("A", 98), "contact:one", 1, 1000, true, false, -1, -1, -1, Set.of(), Set.of(), -1);
        assertTrue(candidates.supportsCurrent("A", "contact:one", ELIGIBLE, 1000));
        assertEquals(0, candidates.currentSupportDelay("A", "contact:one", ELIGIBLE, 1000, 1350));
        assertFalse(candidates.supportsCurrent("A", "contact:two", ELIGIBLE, 1000));
        assertEquals(-1, candidates.currentSupportDelay("A", "contact:two", ELIGIBLE, 1000, 1350));
        assertFalse(candidates.supportsCurrent("A", "", ELIGIBLE, 1000));
        assertFalse(candidates.supportsCurrent("B", "contact:one", ELIGIBLE, 1000));
        assertFalse(candidates.supportsCurrent("A", "contact:one", Set.of("B"), 1000));
        assertFalse(candidates.supportsCurrent("A", "contact:one", ELIGIBLE, 999));
        assertFalse(candidates.supportsCurrent("A", "contact:one", ELIGIBLE, 2501));
    }

    @Test public void completeTrialRequestCanHoldImmediatelyWithoutBecomingReady() {
        ReaderCandidates candidates = new ReaderCandidates();
        candidates.replace(Map.of("A", 95), "contact:one", 1, 1000, false, true, 1000, 1000, 1000, ELIGIBLE, Set.of(), -1);
        assertTrue(candidates.supportsCurrent("A", "contact:one", ELIGIBLE, 1000));
        assertTrue(candidates.supportsCurrent("A", "contact:one", ELIGIBLE, 1220));
        assertFalse(candidates.ready("A", ELIGIBLE, 1220));
        candidates.replace(Map.of("A", 95), "contact:one", 1, 1200, false, true, 1000, 1200, 1000, ELIGIBLE, Set.of(), -1);
        assertTrue(candidates.supportsCurrent("A", "contact:one", ELIGIBLE, 1220));
        assertFalse(candidates.ready("A", ELIGIBLE, 1220));
    }

    @Test public void elapsedSettlingAndHighScoresDoNotCompleteAnIncompleteRequest() {
        for (int score : new int[]{95, 100}) {
            ReaderCandidates candidates = new ReaderCandidates();
            candidates.replace(Map.of("A", score), "contact:one", 1, 1000, false, false, -1, -1, -1, Set.of(), Set.of(), -1);
            assertEquals(0, candidates.activationDelay("A", ELIGIBLE, 1700));
            assertFalse(candidates.supportsCurrent("A", "contact:one", ELIGIBLE, 1700));
            assertEquals(-1, candidates.currentSupportDelay("A", "contact:one", ELIGIBLE, 1700, 1350));
            assertFalse(candidates.ready("A", ELIGIBLE, 1700));
        }
        ReaderCandidates hints = new ReaderCandidates();
        hints.offer(Map.of("A", 100), false, 1000);
        assertFalse(hints.supportsCurrent("A", "contact:one", ELIGIBLE, 1700));
    }

    @Test public void aCompletedRequestRetainsItsFirstQualificationAcrossTheExplorationDeadline() {
        TapExplorer explorer = retry();
        ReaderCandidates candidates = new ReaderCandidates();
        candidates.replace(Map.of("A", 95), "contact:two", 1, 3188, false, true, 3188, 3188, 3188, ELIGIBLE, Set.of(), -1);
        long deadline = explorer.retryObservationDeadline();
        assertEquals(0, explorer.retryObservationDelay(3350));
        assertEquals(0, candidates.currentSupportDelay("A", "contact:two", ELIGIBLE, 3350, deadline));
        assertTrue(candidates.supportsCurrent("A", "contact:two", ELIGIBLE, 3350));
        candidates.replace(Map.of("A", 95), "contact:two", 1, 3370, false, true, 3188, 3370, 3188, ELIGIBLE, Set.of(), -1);
        assertEquals(0, candidates.currentSupportDelay("A", "contact:two", ELIGIBLE, 3370, deadline));
        assertEquals(0, candidates.currentSupportDelay("A", "contact:two", ELIGIBLE, 3408, deadline));
        assertTrue(explorer.protectCurrent(3408, "A", "A",
            candidates.supportsCurrent("A", "contact:two", ELIGIBLE, 3408)));
        assertFalse(candidates.ready("A", ELIGIBLE, 3408));
        assertEquals("", next(explorer, 3408, "A"));
    }

    @Test public void newContactAndDiscontinuousSnapshotNeedTheirOwnFreshQualification() {
        ReaderCandidates candidates = new ReaderCandidates();
        candidates.replace(Map.of("A", 95), "contact:one", 1, 1000, false, true, 1000, 1000, 1000, ELIGIBLE, Set.of(), -1);
        assertTrue(candidates.supportsCurrent("A", "contact:one", ELIGIBLE, 1220));
        candidates.replace(Map.of("A", 95), "contact:two", 1, 1300, false, true, 1300, 1300, 1300, ELIGIBLE, Set.of(), -1);
        assertFalse(candidates.supportsCurrent("A", "contact:one", ELIGIBLE, 1520));
        assertTrue(candidates.supportsCurrent("A", "contact:two", ELIGIBLE, 1300));
        assertTrue(candidates.supportsCurrent("A", "contact:two", ELIGIBLE, 1520));
        candidates.replace(Map.of("A", 95), "contact:two", 1, 3000, false, true, 3000, 3000, 3000, ELIGIBLE, Set.of(), -1);
        assertTrue(candidates.supportsCurrent("A", "contact:two", ELIGIBLE, 3000));
        assertTrue(candidates.supportsCurrent("A", "contact:two", ELIGIBLE, 3220));
        candidates.clear();
        assertFalse(candidates.supportsCurrent("A", "contact:two", ELIGIBLE, 3220));
    }

    @Test public void withdrawalAmbiguityAndLeaderChangesCannotKeepOldRequestAuthority() {
        ReaderCandidates candidates = new ReaderCandidates();
        candidates.replace(Map.of("A", 95), "contact:one", 1, 1000, false, true, 1000, 1000, 1000, ELIGIBLE, Set.of(), -1);
        assertTrue(candidates.supportsCurrent("A", "contact:one", ELIGIBLE, 1220));
        candidates.replace(Map.of(), "contact:one", 2, 1250, false, false, -1, -1, -1, Set.of(), Set.of(), -1);
        assertFalse(candidates.supportsCurrent("A", "contact:one", ELIGIBLE, 1250));
        candidates.replace(Map.of("A", 95, "B", 95), "contact:one", 3, 1300, false, true, 1300, 1300, 1300, ELIGIBLE, Set.of(), -1);
        assertFalse(candidates.supportsCurrent("A", "contact:one", ELIGIBLE, 1700));
        assertFalse(candidates.supportsCurrent("A", "contact:one", Set.of("A"), 1700));
        candidates.replace(Map.of("B", 95), "contact:one", 4, 1750, false, true, 1750, 1750, 1750, ELIGIBLE, Set.of(), -1);
        assertFalse(candidates.supportsCurrent("A", "contact:one", ELIGIBLE, 1970));
        assertTrue(candidates.supportsCurrent("B", "contact:one", ELIGIBLE, 1750));
        assertTrue(candidates.supportsCurrent("B", "contact:one", ELIGIBLE, 1970));
    }

    @Test public void completeRequestWithdrawalCannotBeUndoneByAnOlderRevision() {
        ReaderCandidates candidates = new ReaderCandidates();
        candidates.replace(Map.of("A", 95), "contact:one", 2, 1000, false, true, 1000, 1000, 1000, ELIGIBLE, Set.of(), -1);
        assertTrue(candidates.supportsCurrent("A", "contact:one", ELIGIBLE, 1220));
        candidates.replace(Map.of("A", 95), "contact:one", 3, 1250, false, false, -1, -1, -1, Set.of(), Set.of(), -1);
        assertFalse(candidates.replace(Map.of("A", 95), "contact:one", 2, 1300, false, true, 1300, 1300, 1300, ELIGIBLE, Set.of(), -1));
        assertFalse(candidates.supportsCurrent("A", "contact:one", ELIGIBLE, 1700));
        assertFalse(candidates.ready("A", ELIGIBLE, 1700));
    }

    @Test public void onlyRequestsQualifiedByTheFixedCutoffCanHoldThroughRetry() {
        long deadline = retry().retryObservationDeadline();
        for (long at : new long[]{3350, 3351}) {
            ReaderCandidates candidates = new ReaderCandidates();
            candidates.replace(Map.of("A", 95), "contact:two", 1, at, false, true, at, at, at, ELIGIBLE, Set.of(), -1);
            assertEquals(at == deadline ? 0 : -1,
                candidates.currentSupportDelay("A", "contact:two", ELIGIBLE, at, deadline));
            assertEquals(at == deadline ? 0 : -1,
                candidates.currentSupportDelay("A", "contact:two", ELIGIBLE, at + 220, deadline));
            // General settled-request inspection has no re-tap observation deadline.
            assertTrue(candidates.supportsCurrent("A", "contact:two", ELIGIBLE, at + 220));
            assertFalse(candidates.ready("A", ELIGIBLE, at + 220));
        }
    }

    @Test public void requestCompletenessFlappingCannotReuseAnEarlierStartAfterTheCutoff() {
        long deadline = retry().retryObservationDeadline();
        ReaderCandidates candidates = new ReaderCandidates();
        candidates.replace(Map.of("A", 95), "contact:two", 1, 3188, false, true, 3188, 3188, 3188, ELIGIBLE, Set.of(), -1);
        assertEquals(0, candidates.currentSupportDelay("A", "contact:two", ELIGIBLE, 3350, deadline));
        candidates.replace(Map.of("A", 95), "contact:two", 2, 3351, false, false, -1, -1, -1, Set.of(), Set.of(), -1);
        assertEquals(-1, candidates.currentSupportDelay("A", "contact:two", ELIGIBLE, 3351, deadline));
        long revision = 3;
        for (long at : new long[]{3352, 3500, 3900}) {
            candidates.replace(Map.of("A", 95), "contact:two", revision++, at, false, true, at, at, at, ELIGIBLE, Set.of(), -1);
            assertEquals(-1, candidates.currentSupportDelay("A", "contact:two", ELIGIBLE, at, deadline));
            candidates.replace(Map.of("A", 95), "contact:two", revision++, at + 1, false, false, -1, -1, -1, Set.of(), Set.of(), -1);
        }
        assertFalse(candidates.ready("A", ELIGIBLE, 3901));
    }

    @Test public void completeSnapshotWithdrawalAndReappearanceAlsoResetTheRequestStart() {
        long deadline = retry().retryObservationDeadline();
        ReaderCandidates candidates = new ReaderCandidates();
        candidates.replace(Map.of("A", 95), "contact:two", 1, 3188, false, true, 3188, 3188, 3188, ELIGIBLE, Set.of(), -1);
        candidates.replace(Map.of(), "contact:two", 2, 3340, false, false, -1, -1, -1, Set.of(), Set.of(), -1);
        candidates.replace(Map.of("A", 95), "contact:two", 3, 3349, false, true, 3349, 3349, 3349, ELIGIBLE, Set.of(), -1);
        assertEquals(0, candidates.currentSupportDelay("A", "contact:two", ELIGIBLE, 3350, deadline));
        candidates.replace(Map.of(), "contact:two", 4, 3351, false, false, -1, -1, -1, Set.of(), Set.of(), -1);
        candidates.replace(Map.of("A", 95), "contact:two", 5, 3352, false, true, 3352, 3352, 3352, ELIGIBLE, Set.of(), -1);
        assertEquals(-1, candidates.currentSupportDelay("A", "contact:two", ELIGIBLE, 3352, deadline));
        assertEquals(-1, candidates.currentSupportDelay("A", "contact:two", ELIGIBLE, 3572, deadline));
        assertTrue(candidates.supportsCurrent("A", "contact:two", ELIGIBLE, 3572));
    }

    @Test public void newlyReadySpecificProtocolDoesNotNeedAnObservationExtension() {
        long deadline = retry().retryObservationDeadline();
        ReaderCandidates candidates = new ReaderCandidates();
        candidates.replace(Map.of("A", 98), "contact:two", 1, 3351, true, false, -1, -1, -1, Set.of(), Set.of(), -1);
        assertEquals(0, candidates.currentSupportDelay("A", "contact:two", ELIGIBLE, 3351, deadline));
        assertEquals(0, candidates.currentSupportDelay("A", "contact:two", ELIGIBLE, 3351, -1));
        assertEquals(-1, candidates.currentSupportDelay("A", "another:contact", ELIGIBLE, 3351, deadline));
        candidates.replace(Map.of("A", 95), "contact:two", 2, 3400, false, true, 3400, 3400, 3400, ELIGIBLE, Set.of(), -1);
        assertEquals(-1, candidates.currentSupportDelay("A", "contact:two", ELIGIBLE, 3620, deadline));
        assertEquals(-1, candidates.currentSupportDelay("A", "contact:two", ELIGIBLE, 3620, -1));
    }
}
