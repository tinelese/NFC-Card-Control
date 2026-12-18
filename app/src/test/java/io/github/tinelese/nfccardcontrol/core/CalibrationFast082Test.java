package io.github.tinelese.nfccardcontrol.core;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;
import static io.github.tinelese.nfccardcontrol.core.SelectionCalibration.*;

/** Prospective synthetic action contracts; these cases do not estimate real-reader accuracy. */
public class CalibrationFast082Test {
    private static final long WALL = 2000000000000L;
    private static final String CONTEXT = "calibrated-tie";
    private static Features radio(double value) { return new Features(new double[]{value, 0, 0, 0, 0, 0}, 1); }
    private static List<Candidate> tie() {
        return List.of(new Candidate("A", radio(0), 70, true), new Candidate("B", radio(1), 70, true));
    }
    private static FrozenExample example(int index, List<Candidate> candidates, String held, ActionConstraints constraints) {
        long wall = WALL + index * 20000L;
        return new FrozenExample("e" + index, CONTEXT, "v" + index, "m" + index, held, Action.hold(held), 15,
            wall, wall - 100, true, candidates, constraints);
    }
    private static PendingSnapshot offer(SelectionCalibration c, FrozenExample e) {
        assertTrue(c.offer(e));
        return c.snapshot().pending().stream().filter(p -> p.example().id().equals(e.id())).findFirst().orElseThrow();
    }
    private static FeedbackResult label(SelectionCalibration c, FrozenExample e, String target) {
        return c.feedback(e.id(), target, FeedbackSource.MANUAL_CORRECTION, e.predictionWall() + 10, e.visitId());
    }
    private static long train(SelectionCalibration c, List<Candidate> candidates, String held, String target,
                              ActionConstraints constraints, int count) {
        for (int i = 0; i < count; i++) {
            FrozenExample e = example(i, candidates, held, constraints); offer(c, e); assertTrue(label(c, e, target).accepted());
        }
        return WALL + (count - 1) * 20000L + 10;
    }
    private static long train(SelectionCalibration c) { return train(c, tie(), "A", "B", ActionConstraints.defaults(), 24); }
    private static double adjusted(List<Candidate> candidates, Map<String, Double> changes, String id) {
        return candidates.stream().filter(c -> c.id().equals(id)).findFirst().orElseThrow().baseScore() + changes.get(id);
    }

    @Test public void strictTieNeedsProspectiveActionWinsAndBecomesExecutableOnlyAfterTheGates() {
        SelectionCalibration c = new SelectionCalibration(); int prospectiveWins = 0;
        for (int i = 0; i < 24; i++) {
            FrozenExample e = example(i, tie(), "A", ActionConstraints.defaults()); PendingSnapshot frozen = offer(c, e);
            assertEquals("", frozen.baselineRankTarget()); assertEquals(15, frozen.example().minimumMargin(), 0);
            assertEquals(CALIBRATED_MINIMUM_MARGIN, frozen.shadowMinimumMargin(), 0);
            if (i < 2) {
                assertEquals(Action.hold("A"), frozen.shadowAction());
                assertEquals(Map.of("A", 0d, "B", 0d), c.adjust(CONTEXT, tie(), e.predictionWall(), 15));
            }
            if (frozen.shadowAction().equals(Action.select("B"))) prospectiveWins++;
            assertTrue(label(c, e, "B").accepted());
            Status status = c.status(CONTEXT, 1, e.predictionWall() + 10);
            assertEquals(i + 1, status.evaluations()); assertEquals(prospectiveWins, status.wins());
            assertEquals(prospectiveWins, status.disagreements()); assertEquals(0, status.harms());
            if (status.evaluations() < MIN_EVALUATIONS || prospectiveWins < MIN_DISAGREEMENTS)
                assertEquals(Mode.OBSERVING, status.mode());
        }
        long at = WALL + 24 * 20000L;
        assertEquals(Mode.ACTIVE, c.status(CONTEXT, 1, at).mode());
        Map<String, Double> changes = c.adjust(CONTEXT, tie(), at, 15);
        assertTrue(adjusted(tie(), changes, "B") - adjusted(tie(), changes, "A") >= CALIBRATED_MINIMUM_MARGIN);
        assertTrue(adjusted(tie(), changes, "B") >= 65);
        PendingSnapshot future = offer(c, example(24, tie(), "A", ActionConstraints.defaults()));
        assertEquals(Action.select("B"), future.shadowAction()); assertEquals(15, future.example().minimumMargin(), 0);
    }

    @Test public void unchangedTwoPointTwoMaximumGapNeverPassesByCountingRankWins() {
        SelectionCalibration c = new SelectionCalibration();
        List<Candidate> insufficient = List.of(new Candidate("A", radio(.2), 70, true), new Candidate("B", radio(1), 69, true));
        long at = train(c, insufficient, "A", "B", ActionConstraints.defaults(), 64);
        Status status = c.status(CONTEXT, at);
        assertEquals(Mode.OBSERVING, status.mode()); assertEquals(QUALITY_WINDOW, status.evaluations());
        assertEquals(QUALITY_WINDOW, status.shadowHolds()); assertEquals(0, status.disagreements()); assertEquals(0, status.wins());
        assertEquals(Map.of("A", 0d, "B", 0d), c.adjust(CONTEXT, insufficient, at));
        PendingSnapshot future = offer(c, example(64, insufficient, "A", ActionConstraints.defaults()));
        assertEquals("B", future.shadowRankTarget()); assertEquals(Action.hold("A"), future.shadowAction());
        assertEquals(2.2, future.shadowScores().get(1) - future.shadowScores().get(0), 1e-9);
    }

    @Test public void holdingTheKnownTargetCannotManufactureWinsFromARankChange() {
        SelectionCalibration c = new SelectionCalibration();
        long at = train(c, tie(), "B", "B", ActionConstraints.defaults(), 24);
        Status status = c.status(CONTEXT, at);
        assertEquals(24, status.evaluations()); assertTrue(status.shadowHolds() < 24);
        assertEquals(0, status.disagreements()); assertEquals(0, status.wins()); assertEquals(0, status.harms());
        assertEquals(Mode.OBSERVING, status.mode());
    }

    @Test public void emptyHeldTargetIsAKnownOutcomeAndCanGainFromACorrectSelection() {
        SelectionCalibration c = new SelectionCalibration();
        long at = train(c, tie(), "", "B", ActionConstraints.defaults(), 24);
        assertEquals(Mode.ACTIVE, c.status(CONTEXT, at).mode());
        assertTrue(c.status(CONTEXT, at).wins() >= MIN_DISAGREEMENTS); assertEquals(0, c.status(CONTEXT, at).abstentions());
    }

    @Test public void changingAwayFromACorrectHoldIsAHarmEvenWhenTheBaselineRankIsTied() {
        SelectionCalibration c = new SelectionCalibration();
        long at = train(c, tie(), "B", "A", ActionConstraints.defaults(), 24);
        assertEquals(Mode.ACTIVE, c.status(CONTEXT, at).mode());
        FrozenExample e = example(24, tie(), "B", ActionConstraints.defaults()); PendingSnapshot frozen = offer(c, e);
        assertEquals("", frozen.baselineRankTarget()); assertEquals(Action.hold("B"), frozen.baselineAction());
        assertEquals(Action.select("A"), frozen.shadowAction());
        assertTrue(label(c, e, "B").accepted());
        assertEquals(1, c.status(CONTEXT, e.predictionWall() + 10).harms());
        assertEquals(Mode.OBSERVING, c.status(CONTEXT, e.predictionWall() + 10).mode());
        assertEquals(Map.of("A", 0d, "B", 0d), c.adjust(CONTEXT, tie(), e.predictionWall() + 10));
    }

    @Test public void vetoAndLowScoreNeverAccumulateSelectableWins() {
        for (int scenario = 0; scenario < 2; scenario++) {
            SelectionCalibration c = new SelectionCalibration();
            ActionConstraints constraints = scenario == 0 ? new ActionConstraints(65, Set.of("B"))
                : ActionConstraints.defaults();
            List<Candidate> candidates = scenario == 1
                ? List.of(new Candidate("A", radio(0), 60, true), new Candidate("B", radio(1), 60, true)) : tie();
            long at = train(c, candidates, "A", "B", constraints, 24); Status status = c.status(CONTEXT, at);
            assertEquals(Mode.OBSERVING, status.mode()); assertEquals(24, status.shadowHolds()); assertEquals(0, status.wins());
            assertEquals(0, status.abstentions());
            assertEquals(Map.of("A", 0d, "B", 0d), c.adjust(CONTEXT, candidates, at));
        }
    }

    @Test public void cellAndRadioCanResolveAnEqualCompositeScoreWithoutMoreAdjustmentBudget() {
        List<Candidate> composite = List.of(
            new Candidate("A", new Features(new double[]{.9, 0, 0, 0, 0, 0}, 5), 72, true),
            new Candidate("B", new Features(new double[]{.8, 0, 1, 0, 0, 0}, 5), 72, true));
        SelectionCalibration c = new SelectionCalibration();
        long at = train(c, composite, "A", "B", ActionConstraints.defaults(), 24);
        assertEquals(Mode.ACTIVE, c.status(CONTEXT, 5, at).mode());
        Map<String, Double> changes = c.adjust(CONTEXT, composite, at);
        assertTrue(adjusted(composite, changes, "B") - adjusted(composite, changes, "A") >= CALIBRATED_MINIMUM_MARGIN);
        double l1 = 0;
        for (double weight : c.snapshot().contexts().get(0).weights()) { assertTrue(Math.abs(weight) <= MAX_WEIGHT); l1 += Math.abs(weight); }
        assertTrue(l1 <= MAX_L1); assertEquals(Mode.OBSERVING, c.status(CONTEXT, 1, at).mode());
        assertEquals(Map.of("A", 0d, "B", 0d), c.adjust(CONTEXT, tie(), at));
    }

    @Test public void revokeAndReplacementRequireFreshProspectiveEvidenceAfterRoundTrip() {
        for (boolean replace : new boolean[]{false, true}) {
            SelectionCalibration c = new SelectionCalibration(); train(c);
            offer(c, example(24, tie(), "A", ActionConstraints.defaults())); long correctionAt = WALL + 25 * 20000L;
            if (replace) assertTrue(c.replaceFeedback("e0", "replacement", "A", FeedbackSource.MANUAL_CORRECTION, correctionAt, "v0").accepted());
            else assertTrue(c.revoke("e0", correctionAt));
            assertTrue(c.snapshot().pending().isEmpty()); assertEquals(Mode.OBSERVING, c.status(CONTEXT, correctionAt).mode());
            SelectionCalibration restored = new SelectionCalibration(); assertTrue(restored.restore(c.snapshot()));
            assertEquals(c.status(CONTEXT, correctionAt), restored.status(CONTEXT, correctionAt));
            assertEquals(c.snapshot().contexts().get(0).weights(), restored.snapshot().contexts().get(0).weights());
            for (int i = 26; i < 38; i++) {
                FrozenExample e = example(i, tie(), "A", ActionConstraints.defaults()); offer(restored, e); assertTrue(label(restored, e, "B").accepted());
                Status status = restored.status(CONTEXT, e.predictionWall() + 10);
                assertEquals(i - 25, status.evaluations());
                if (i < 37) assertEquals(Mode.OBSERVING, status.mode());
                else assertEquals(Mode.ACTIVE, status.mode());
            }
        }
    }

    @Test public void nonIndependentSourcesAndDuplicateVisitsCannotBuyAnEarlierActivation() {
        SelectionCalibration c = new SelectionCalibration(); FrozenExample first = example(0, tie(), "A", ActionConstraints.defaults());
        offer(c, first);
        for (FeedbackSource source : FeedbackSource.values()) if (!source.independentTarget())
            assertFalse(c.feedback(first.id(), "B", source, WALL + 10, first.visitId()).accepted());
        assertTrue(label(c, first, "B").accepted());
        assertFalse(label(c, first, "B").accepted());
        FrozenExample duplicateVisit = new FrozenExample("duplicate", CONTEXT, first.visitId(), "fresh-measurement", "A", Action.hold("A"),
            15, WALL + 20000, WALL + 19900, true, tie());
        assertFalse(c.offer(duplicateVisit)); assertEquals(1, c.status(CONTEXT, WALL + 20000).evaluations());
        assertEquals(Mode.OBSERVING, c.status(CONTEXT, WALL + 20000).mode());
    }
}
