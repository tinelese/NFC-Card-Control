package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class TapExplorerTest {
    private SmartEngine.Frame frame(long at) { return new SmartEngine.Frame(Map.of("w:site", -50), Set.of(), at, 9); }
    private final List<String> cards = List.of("A", "B", "C", "D");
    private final TapExplorer explorer = new TapExplorer();
    private String next(long at, String current) { return explorer.next(at, current, cards, frame(at), false, false); }
    @Test public void firstTapNeverExploresAndContinuousFieldCannotCycle() {
        explorer.begin(1000, "A", frame(1000), false); assertEquals("", next(1150, "A"));
        explorer.begin(1500, "A", frame(1500), false); assertEquals("", next(1600, "A"));
    }
    @Test public void onlyFreshRetapAdvancesOnceToUntriedAccessCard() {
        explorer.begin(1000, "A", frame(1000), false); explorer.off(2000);
        explorer.begin(3000, "A", frame(3000), false);
        assertEquals("", next(3349, "A"));
        assertEquals("B", next(3350, "A")); explorer.attempted("B"); assertEquals("", next(3400, "A"));
        explorer.off(4000); explorer.begin(5000, "B", frame(5000), false);
        assertEquals("C", next(5350, "B")); explorer.attempted("C");
        explorer.off(6000); explorer.begin(7000, "C", frame(7000), false);
        assertEquals("D", next(7350, "C")); explorer.attempted("D");
        explorer.off(8000); explorer.begin(9000, "D", frame(9000), false);
        assertEquals("A", next(9350, "D")); assertEquals(1, explorer.recoveryRounds());
    }
    @Test public void unknownTransactionCannotTerminateRetapRound() {
        explorer.begin(1000, "A", frame(1000), false); explorer.transaction();
        assertEquals("", next(1150, "A")); explorer.off(2000);
        explorer.begin(3000, "A", frame(3000), false); assertEquals("B", next(3350, "A"));
        explorer.transaction(); assertEquals("B", next(3400, "A"));
    }
    @Test public void successAndManualChoiceStopRound() {
        explorer.begin(1000, "A", frame(1000), false); explorer.success(); explorer.off(2000);
        explorer.begin(3000, "A", frame(3000), false); assertEquals("", next(3150, "A"));
        explorer.reset(); explorer.begin(1000, "A", frame(1000), false); explorer.off(2000);
        explorer.begin(3000, "A", frame(3000), false); explorer.cancel(); assertEquals("", next(3150, "A"));
    }
    @Test public void changedSceneOrTooLateOrVeryFastReturnStartsNoRetry() {
        for (long at : new long[]{2200, 15000, 50000}) {
            explorer.reset(); explorer.begin(1000, "A", frame(1000), false); explorer.off(2000);
            explorer.begin(at, "A", frame(at), false); assertEquals("", next(at + 150, "A"));
        }
        explorer.reset(); explorer.begin(1000, "A", frame(1000), false); explorer.off(2000);
        explorer.reset();
        explorer.begin(1000, "A", new SmartEngine.Frame(Map.of("w:site", -50), Set.of("old-place"), 1000, 9), false); explorer.off(2000);
        explorer.begin(3000, "A", new SmartEngine.Frame(Map.of("w:other", -50), Set.of("new-place"), 3000, 9), false);
        assertEquals("", next(3150, "A"));
    }
    @Test public void excludedCurrentCardConfidenceOrExpiredWindowBlocksAttempt() {
        explorer.begin(1000, "BANK", frame(1000), false); explorer.off(2000);
        explorer.begin(3000, "BANK", frame(3000), false); assertEquals("", next(3400, "BANK"));
        explorer.reset(); explorer.begin(1000, "A", frame(1000), false); explorer.off(2000); explorer.begin(3000, "A", frame(3000), false);
        assertEquals("", explorer.next(3400, "A", cards, frame(3400), false, true));
        assertEquals("", explorer.next(3400, "A", cards, frame(3400), true, false));
        assertEquals("The observation window no longer masks these guards", "B", next(3400, "A"));
        assertEquals("", next(8001, "A"));
    }
    @Test public void shortRetapWorksWithoutRadioButDoesNotClaimReaderIdentity() {
        var empty = new SmartEngine.Frame(Map.of(), Set.of(), 1000, 9);
        explorer.begin(1000, "A", empty, false); explorer.off(2000);
        explorer.begin(3000, "A", empty, false); assertEquals("B", next(3350, "A"));
    }
    @Test public void stableWifiKeepsShortRetryContinuousWhenBleDiscoveryChanges() {
        explorer.begin(1000, "A", frame(1000), false); explorer.transaction(); explorer.off(2000);
        var expanded = new SmartEngine.Frame(Map.of("w:site", -55, "b:one", -55, "b:two", -60, "b:three", -65), Set.of(), 3000, 9);
        explorer.begin(3000, "A", expanded, false);
        assertEquals("B", explorer.next(3350, "A", cards, expanded, false, false));
    }
    @Test public void initialManualChoiceDoesNotForbidRetryAfterItsUnknownAttempt() {
        explorer.begin(1000, "A", frame(1000), true); assertEquals("", next(1100, "A"));
        explorer.transaction(); explorer.off(2000);
        explorer.begin(3000, "A", frame(3000), false); assertEquals("B", next(3350, "A"));
    }
    @Test public void resetClearsPublishedContinuityAlongWithTheCurrentRound() {
        explorer.begin(1000, "A", frame(1000), false); explorer.off(2000);
        explorer.begin(3000, "A", frame(3000), false);
        assertTrue(explorer.retrying());
        explorer.reset();
        assertEquals("等待靠近", explorer.continuityReason());
        assertEquals(explorer.reason(), explorer.continuityReason());
    }

    @Test public void eligibilityAgreesWithProjectionAtEveryNativeClockBoundary() {
        for (String key : List.of("w:one", "b:one", "t:one", "r:one", "s:one", "c:one")) {
            for (var observed : List.of(Map.<String,Long>of(), Map.of(key, 70L), Map.of(key, -1L))) {
                var env = new SmartEngine.Frame(Map.of(key, -60), Set.of("site"), 100, 9, observed);
                for (long at : List.of(70L, 100L)) for (long offset : List.of(-1L, 0L, 30000L, 30001L,
                        90000L, 90001L, 120000L, 120001L)) {
                    boolean eligible = !key.startsWith("s:") && !key.startsWith("c:");
                    assertEquals(eligible && env.current(at + offset).signals().containsKey(key),
                        TapExplorer.fresh(env, at + offset));
                }
            }
        }
    }

    @Test public void noRoundCanContinueAfterResetOrClockRollback() {
        explorer.begin(1000, "A", frame(1000), false); explorer.off(2000); explorer.reset();
        explorer.begin(3000, "A", frame(3000), false); assertEquals("", next(3150, "A"));
        explorer.off(4000); explorer.begin(1000, "A", frame(1000), false); assertEquals("", next(1150, "A"));
    }
    @Test public void candidateBlockedBeforeSubmissionIsNotConsumed() {
        explorer.begin(1000, "A", frame(1000), false); explorer.off(2000);
        explorer.begin(3000, "A", frame(3000), false); assertEquals("B", next(3350, "A"));
        explorer.transaction(); assertEquals(1, explorer.attempts()); explorer.off(4000);
        explorer.begin(5000, "A", frame(5000), false); assertEquals("B", next(5350, "A"));
        explorer.attempted("B"); assertEquals(2, explorer.attempts());
    }
    @Test public void earlySceneCanCompleteInitiallyEmptyAnchorWithoutGuessingAReader() {
        explorer.begin(1000, "A", new SmartEngine.Frame(Map.of(), Set.of(), 1000, 9), false);
        explorer.observe(frame(1100), 1100); explorer.transaction(); explorer.off(2000);
        explorer.begin(3000, "A", frame(3000), false); assertEquals("B", next(3350, "A"));
    }
}
