package io.github.tinelese.nfccardcontrol.core;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;
import static io.github.tinelese.nfccardcontrol.core.SelectionCalibration.*;

/** Unexecuted synthetic contract cases, not a claim about future reader accuracy. */
public class SelectionCalibrationTest {
    private static final long WALL = 2000000000000L;
    private static final String CONTEXT = "scene-x";
    private static Features radio(double value) { return new Features(new double[]{value, 0, 0, 0, 0, 0}, 1); }
    private static List<Candidate> pair() { return List.of(new Candidate("A", radio(0), 70, true), new Candidate("B", radio(1), 69, true)); }
    private static FrozenExample example(String id, long wall) { return example(id, CONTEXT, wall, pair(), "A", true); }
    private static FrozenExample example(String id, String context, long wall, List<Candidate> candidates, String held, boolean qualified) {
        return new FrozenExample(id, context, "visit-" + id, "measurement-" + id, held, Action.hold(held), 15, wall, wall - 100, qualified, candidates);
    }
    private static FeedbackResult label(SelectionCalibration c, FrozenExample e, String target) {
        assertTrue(c.offer(e)); return c.feedback(e.id(), target, FeedbackSource.MANUAL_CORRECTION, e.predictionWall() + 10, e.visitId());
    }
    private static long train(SelectionCalibration c, int count) {
        for (int i = 0; i < count; i++) assertTrue(label(c, example("train-" + i, WALL + i * 20000L), "B").accepted());
        return WALL + (count - 1) * 20000L + 10;
    }
    private static double[] weights(SelectionCalibration c) { return c.snapshot().contexts().get(0).weights().stream().mapToDouble(Double::doubleValue).toArray(); }

    @Test public void noIndependentTargetMeansNoTraining() {
        SelectionCalibration c = new SelectionCalibration(); FrozenExample e = example("single", WALL); assertTrue(c.offer(e));
        for (FeedbackSource source : FeedbackSource.values()) if (!source.independentTarget())
            assertFalse(c.feedback(e.id(), "B", source, WALL + 10, e.visitId()).accepted());
        assertArrayEquals(new double[6], weights(c), 0); assertEquals(0, c.status(CONTEXT, WALL + 10).evaluations());
        assertTrue(c.feedback(e.id(), "B", FeedbackSource.TRUSTED_NATIVE_TARGET, WALL + 11, e.visitId()).accepted());
    }
    @Test public void actualHoldIsNotReplacedWithNumericRankWinner() {
        SelectionCalibration c = new SelectionCalibration(); FrozenExample e = example("hold", CONTEXT, WALL, pair(), "B", true);
        assertTrue(c.offer(e)); PendingSnapshot p = c.snapshot().pending().get(0);
        assertEquals("A", p.baselineRankTarget()); assertEquals(Action.hold("B"), p.baselineAction());
        assertEquals("B", p.example().predictedTarget()); assertEquals(Action.hold("B"), p.shadowAction());
        assertTrue(c.feedback(e.id(), "B", FeedbackSource.MANUAL_CORRECTION, WALL + 10, e.visitId()).accepted());
        assertEquals(1, c.status(CONTEXT, WALL + 10).baselineHolds()); assertEquals(0, c.status(CONTEXT, WALL + 10).wins());
    }
    @Test public void mismatchedActionAndPredictedTargetAreRejected() {
        try { new FrozenExample("e", CONTEXT, "v", "m", "A", Action.hold("B"), 15, WALL, WALL, true, pair()); fail(); }
        catch (IllegalArgumentException expected) { }
    }
    @Test public void onlyAlreadyQualifiedButUnresolvedRankingIsCalibrated() {
        SelectionCalibration c = new SelectionCalibration();
        assertFalse(c.offer(example("unqualified", CONTEXT, WALL, pair(), "A", false)));
        List<Candidate> resolved = List.of(new Candidate("A", radio(.2), 90, true), pair().get(1));
        assertFalse(c.offer(example("resolved", CONTEXT, WALL, resolved, "A", true)));
        assertFalse(c.offer(new FrozenExample("select", CONTEXT, "v", "m", "A", Action.select("A"), 15, WALL, WALL, true, pair())));
        long at = train(c, 24); assertEquals(0, c.adjust(CONTEXT, resolved, at).get("B"), 0);
    }
    @Test public void prospectiveShadowSelectionsMustImproveActualHoldBeforeActivation() {
        SelectionCalibration c = new SelectionCalibration(); long at = train(c, 24); Status status = c.status(CONTEXT, 1, at);
        assertEquals(Mode.ACTIVE, status.mode()); assertTrue(status.disagreements() >= MIN_DISAGREEMENTS);
        assertEquals(24, status.baselineHolds()); assertTrue(status.shadowHolds() < 24);
        assertEquals(status.disagreements(), status.wins()); assertEquals(24 - status.shadowHolds(), status.wins());
        assertTrue(c.adjust(CONTEXT, pair(), at).get("B") > 0);
        assertTrue(label(c, example("harm", at + 20000), "A").accepted());
        assertEquals(1, c.status(CONTEXT, at + 20010).harms()); assertEquals(Mode.OBSERVING, c.status(CONTEXT, at + 20010).mode());
    }
    @Test public void firstLabelDoesNotReevaluateItsOwnNewWeights() {
        SelectionCalibration c = new SelectionCalibration(); label(c, example("one", WALL), "B");
        StrongFeedback f = c.snapshot().contexts().get(0).feedbacks().get(0);
        assertEquals("A", f.prediction().shadowRankTarget()); assertEquals(0, c.status(CONTEXT, WALL + 10).wins());
    }
    @Test public void negativeWeightCannotRewardAMissingModality() {
        SelectionCalibration c = new SelectionCalibration(); List<Candidate> negative = List.of(new Candidate("A", radio(1), 70, true), new Candidate("B", radio(0), 69, true));
        for (int i = 0; i < 24; i++) label(c, example("n" + i, CONTEXT, WALL + i * 20000L, negative, "A", true), "B");
        long at = WALL + 24 * 20000L; assertTrue(weights(c)[0] < 0); assertEquals(Mode.ACTIVE, c.status(CONTEXT, 1, at).mode());
        Features absentRadio = new Features(new double[]{Double.NaN, 1, 0, 0, 0, 0}, 2);
        List<Candidate> missing = List.of(negative.get(0), new Candidate("B", absentRadio, 69, true));
        assertEquals(0, commonMask(missing)); assertEquals(Map.of("A", 0d, "B", 0d), c.adjust(CONTEXT, missing, at));
        assertFalse(c.offer(example("missing", CONTEXT, at, missing, "A", true)));
    }
    @Test public void qualityDoesNotCrossIntoANewMaskDomain() {
        SelectionCalibration c = new SelectionCalibration(); long at = train(c, 24);
        List<Candidate> richer = List.of(new Candidate("A", new Features(new double[]{.2, .5, 0, 0, 0, 0}, 3), 70, true),
            new Candidate("B", new Features(new double[]{1, .5, 0, 0, 0, 0}, 3), 69, true));
        assertEquals(3, commonMask(richer)); assertEquals(Mode.OBSERVING, c.status(CONTEXT, 3, at).mode());
        assertEquals(Map.of("A", 0d, "B", 0d), c.adjust(CONTEXT, richer, at));
    }
    @Test public void equalOrNearlyEqualRanksFreezeHoldAndStillEvaluateTheKnownAction() {
        for (double epsilon : new double[]{0, TIE_EPSILON / 2}) for (boolean reverse : new boolean[]{false, true}) {
            SelectionCalibration c = new SelectionCalibration(); List<Candidate> candidates = new ArrayList<>(List.of(
                new Candidate("zzz", radio(.2), 70, true), new Candidate("aaa", radio(1), 70 + epsilon, true)));
            if (reverse) Collections.reverse(candidates);
            FrozenExample e = example("tie", CONTEXT, WALL, candidates, "outside-current", true); assertTrue(c.offer(e));
            assertEquals("", c.snapshot().pending().get(0).baselineRankTarget()); assertEquals("", c.snapshot().pending().get(0).shadowRankTarget());
            assertTrue(c.feedback("tie", "aaa", FeedbackSource.TRUSTED_NATIVE_TARGET, WALL + 10, e.visitId()).accepted());
            assertEquals(0, c.status(CONTEXT, WALL + 10).abstentions()); assertEquals(1, c.status(CONTEXT, WALL + 10).evaluations());
            assertEquals(0, c.status(CONTEXT, WALL + 10).wins()); assertEquals(0, c.status(CONTEXT, WALL + 10).disagreements());
        }
    }
    @Test public void tiedRivalsUseAFeatureAverageWithoutIdentifierTieBreaking() {
        List<Candidate> candidates = List.of(new Candidate("X", radio(0), 70, true), new Candidate("Y", radio(1), 70, true), new Candidate("T", radio(.6), 69, true));
        SelectionCalibration a = new SelectionCalibration(), b = new SelectionCalibration(); List<Candidate> reversed = new ArrayList<>(candidates); Collections.reverse(reversed);
        label(a, example("a", CONTEXT, WALL, candidates, "T", true), "T"); label(b, example("b", CONTEXT, WALL, reversed, "T", true), "T");
        assertArrayEquals(weights(a), weights(b), 1e-12);
    }
    @Test public void revocationReplaysOriginalFeaturesAndPreservesSpentIdentities() {
        SelectionCalibration c = new SelectionCalibration(); train(c, 2); double[] before = weights(c);
        assertTrue(c.revoke("train-0", WALL + 40000)); assertTrue(weights(c)[0] < before[0]);
        SelectionCalibration reference = new SelectionCalibration(); label(reference, example("train-1", WALL + 20000), "B");
        assertArrayEquals(weights(reference), weights(c), 1e-12); assertEquals(0, c.status(CONTEXT, WALL + 40000).evaluations());
        assertFalse(c.offer(example("train-0", WALL + 60000))); assertFalse(c.revoke("train-0", WALL + 40001));
        assertTrue(c.revoke("train-1", WALL + 40002)); assertArrayEquals(new double[6], weights(c), 0);
    }
    @Test public void replacingAnErroneousTargetRemovesItsOldGradientAndRequiresNewQuality() {
        SelectionCalibration c = new SelectionCalibration(); FrozenExample e = example("wrong", WALL); label(c, e, "B");
        PendingSnapshot original = c.snapshot().contexts().get(0).feedbacks().get(0).prediction();
        assertTrue(c.replaceFeedback("wrong", "corrected", "A", FeedbackSource.TRUSTED_NATIVE_TARGET, WALL + 1000000, e.visitId()).accepted());
        SelectionCalibration reference = new SelectionCalibration(); label(reference, e, "A"); assertArrayEquals(weights(reference), weights(c), 1e-12);
        assertTrue(weights(c)[0] < 0); assertEquals(0, c.status(CONTEXT, WALL + 1000000).evaluations());
        StrongFeedback changed = c.snapshot().contexts().get(0).feedbacks().get(0);
        assertEquals(original, changed.prediction()); assertEquals("corrected", changed.feedbackId());
        assertFalse(c.replaceFeedback("corrected", "bad", "outside", FeedbackSource.MANUAL_CORRECTION, WALL + 1000001, e.visitId()).accepted());
        assertTrue(c.revoke("corrected", WALL + 1000002)); assertArrayEquals(new double[6], weights(c), 0);
    }
    @Test public void correctionInvalidatesPendingAdviceMadeWithTheOldWeights() {
        SelectionCalibration c = new SelectionCalibration(); long at = train(c, 24); FrozenExample pending = example("pending", at + 20000); assertTrue(c.offer(pending));
        assertTrue(c.revoke("train-0", at + 30000)); assertTrue(c.snapshot().pending().isEmpty());
        assertEquals(Mode.OBSERVING, c.status(CONTEXT, at + 30000).mode());
        assertFalse(c.feedback("pending", "B", FeedbackSource.MANUAL_CORRECTION, at + 30001, pending.visitId()).accepted());
    }
    @Test public void boundedLedgerRetainsNoHiddenEvictedGradient() {
        SelectionCalibration c = new SelectionCalibration(); long at = train(c, 40);
        assertEquals(MAX_FEEDBACK_PER_CONTEXT, c.snapshot().contexts().get(0).feedbacks().size()); assertFalse(c.revoke("train-0", at + 1));
        SelectionCalibration reference = new SelectionCalibration();
        for (int i = 8; i < 40; i++) label(reference, example("train-" + i, WALL + i * 20000L), "B");
        assertArrayEquals(weights(reference), weights(c), 1e-12);
    }
    @Test public void oldIdleContextsAreFairlyReclaimedButRecentUseIsProtected() {
        SelectionCalibration c = new SelectionCalibration();
        for (int i = 0; i < MAX_CONTEXTS; i++) assertTrue(c.offer(example("e" + i, "c" + i, WALL + i, pair(), "A", true)));
        assertFalse(c.offer(example("too-early", "new", WALL + 100, pair(), "A", true)));
        long at = WALL + CONTEXT_IDLE_MS + 100; c.adjust("c0", pair(), at);
        assertTrue(c.offer(example("new", "new", at, pair(), "A", true)));
        Set<String> contexts = new HashSet<>(); for (ContextSnapshot s : c.snapshot().contexts()) contexts.add(s.context());
        assertEquals(MAX_CONTEXTS, contexts.size()); assertTrue(contexts.contains("c0")); assertFalse(contexts.contains("c1")); assertTrue(contexts.contains("new"));
    }
    @Test public void snapshotReplaysAndRejectsInventedWeightsAtomically() {
        SelectionCalibration c = new SelectionCalibration(); long at = train(c, 4); assertTrue(c.revoke("train-0", at + 1));
        SelectionCalibration restored = new SelectionCalibration(); assertTrue(restored.restore(c.snapshot())); assertArrayEquals(weights(c), weights(restored), 0);
        Snapshot s = c.snapshot(); ContextSnapshot old = s.contexts().get(0); List<Double> fake = new ArrayList<>(old.weights()); fake.set(0, .123456);
        ContextSnapshot bad = new ContextSnapshot(old.context(), fake, old.feedbacks(), old.lastPredictionWall(), old.lastFeedbackWall(), old.lastUsedWall(), old.acceptedFeedback(), old.revision(), old.qualityEpoch());
        assertFalse(restored.restore(new Snapshot(SNAPSHOT_VERSION, List.of(bad), s.pending(), s.consumedVisits(), s.consumedMeasurements(), s.spentFeedbackIds(), s.lastFeedbackWall())));
        assertArrayEquals(weights(c), weights(restored), 0);
    }
    @Test public void timeMembershipAndRepeatedMeasurementChecksPrecedeLearning() {
        SelectionCalibration c = new SelectionCalibration(); FrozenExample e = example("one", WALL); assertTrue(c.offer(e));
        assertFalse(c.feedback(e.id(), "B", FeedbackSource.MANUAL_CORRECTION, WALL - 1, e.visitId()).accepted());
        assertFalse(c.feedback(e.id(), "B", FeedbackSource.MANUAL_CORRECTION, WALL + MAX_FEEDBACK_DELAY_MS + 1, e.visitId()).accepted());
        assertFalse(c.feedback(e.id(), "outside", FeedbackSource.MANUAL_CORRECTION, WALL + 10, e.visitId()).accepted());
        assertTrue(c.feedback(e.id(), "B", FeedbackSource.MANUAL_CORRECTION, WALL + 11, e.visitId()).accepted());
        FrozenExample duplicate = new FrozenExample("dup", CONTEXT, "new-visit", e.measurementId(), "A", Action.hold("A"), 15, WALL + 20000, WALL + 19900, true, pair());
        assertFalse(c.offer(duplicate)); assertEquals(0, c.adjust(CONTEXT, pair(), WALL + QUALITY_AGE_MS + 1000).get("B"), 0);
    }
    @Test public void pendingStorageExpiresAndFrozenArraysCannotBeChanged() {
        SelectionCalibration c = new SelectionCalibration();
        for (int i = 0; i < MAX_PENDING; i++) assertTrue(c.offer(example("q" + i, WALL + i)));
        assertFalse(c.offer(example("full", WALL + MAX_PENDING)));
        assertTrue(c.offer(example("fresh", WALL + MAX_FEEDBACK_DELAY_MS + MAX_PENDING + 1))); assertEquals(1, c.snapshot().pending().size());
        Features f = c.snapshot().pending().get(0).example().candidates().get(1).features(); f.values()[0] = 0;
        assertEquals(1, f.values()[0], 0);
    }
    @Test public void projectionRemainsBoundedDuringReplay() {
        SelectionCalibration c = new SelectionCalibration(); Features low = new Features(new double[6], 63), high = new Features(new double[]{1,1,1,1,1,1}, 63);
        List<Candidate> candidates = List.of(new Candidate("A", low, 70, true), new Candidate("B", high, 69, true));
        for (int i = 0; i < 48; i++) {
            long at = WALL + i * 20000L; label(c, example("bound" + i, CONTEXT, at, candidates, "A", true), "B");
            double norm = 0; for (double w : weights(c)) { assertTrue(Math.abs(w) <= MAX_WEIGHT + 1e-12); norm += Math.abs(w); }
            assertTrue(norm <= MAX_L1 + 1e-12); for (double delta : c.adjust(CONTEXT, candidates, at + 10).values()) assertTrue(Math.abs(delta) <= MAX_ADJUSTMENT);
        }
    }
    @Test public void lateFeedbackNeverReordersFrozenHistory() {
        SelectionCalibration c = new SelectionCalibration(); FrozenExample older = example("old", WALL), newer = example("new", WALL + 20000);
        assertTrue(c.offer(older)); assertTrue(c.offer(newer));
        assertTrue(c.feedback("new", "B", FeedbackSource.TRUSTED_NATIVE_TARGET, WALL + 20010, newer.visitId()).accepted());
        double[] before = weights(c);
        assertFalse(c.feedback("old", "A", FeedbackSource.MANUAL_CORRECTION, WALL + 20011, older.visitId()).accepted());
        assertArrayEquals(before, weights(c), 0); assertEquals(1, c.snapshot().contexts().get(0).feedbacks().size());
    }
    @Test public void clearRemovesPendingStrongFeedbackTombstonesAndClock() {
        SelectionCalibration c = new SelectionCalibration(); long at = train(c, 2); assertTrue(c.offer(example("pending", at + 20000)));
        c.clear(); Snapshot s = c.snapshot();
        assertTrue(s.contexts().isEmpty()); assertTrue(s.pending().isEmpty()); assertTrue(s.consumedVisits().isEmpty());
        assertTrue(s.consumedMeasurements().isEmpty()); assertTrue(s.spentFeedbackIds().isEmpty()); assertEquals(0, s.lastFeedbackWall());
        assertTrue(c.offer(example("train-0", WALL))); assertEquals(Map.of(), c.adjust(CONTEXT, List.of(), WALL));
        assertEquals(Map.of("A", 0d), c.adjust(CONTEXT, List.of(pair().get(0)), WALL));
    }
    @Test public void shadowActionRequiresScoreFloorAndVetoWithoutChangingRank() {
        SelectionCalibration c = new SelectionCalibration(); long at = train(c, 24); assertEquals(.4, weights(c)[0], 1e-12);
        List<Candidate> low = List.of(new Candidate("A", radio(0), 46, true), new Candidate("B", radio(1), 60, true));
        List<Candidate> boundary = List.of(new Candidate("A", radio(0), 47, true), new Candidate("B", radio(1), 61, true));
        assertTrue(c.offer(example("low", CONTEXT, at + 20000, low, "A", true)));
        assertTrue(c.offer(example("boundary", CONTEXT, at + 40000, boundary, "A", true)));
        assertTrue(c.offer(new FrozenExample("veto", CONTEXT, "v-veto", "m-veto", "A", Action.hold("A"), 15,
            at + 60000, at + 59900, true, boundary, new ActionConstraints(65, Set.of("B")))));
        Map<String, PendingSnapshot> rows = new HashMap<>(); for (PendingSnapshot p : c.snapshot().pending()) rows.put(p.example().id(), p);
        for (PendingSnapshot p : rows.values()) assertEquals("B", p.shadowRankTarget());
        assertEquals(64, rows.get("low").shadowScores().get(1), 1e-12); assertEquals(Action.hold("A"), rows.get("low").shadowAction());
        assertEquals(65, rows.get("boundary").shadowScores().get(1), 1e-12); assertEquals(Action.select("B"), rows.get("boundary").shadowAction());
        assertEquals(Action.hold("A"), rows.get("veto").shadowAction());
        Snapshot s = c.snapshot(); PendingSnapshot p = rows.get("veto");
        PendingSnapshot invalid = new PendingSnapshot(p.example(), p.baselineRankTarget(), p.shadowRankTarget(), p.baselineAction(), Action.select("B"),
            p.shadowScores(), p.commonMask(), p.revision(), p.qualityEpoch(), p.shadowMinimumMargin());
        assertFalse(new SelectionCalibration().restore(new Snapshot(s.version(), s.contexts(), List.of(invalid), s.consumedVisits(),
            s.consumedMeasurements(), s.spentFeedbackIds(), s.lastFeedbackWall())));
    }
    @Test public void actionConstraintsAreImmutableAndRejectNonfiniteFloors() {
        Set<String> vetoes = new HashSet<>(Set.of("B")); ActionConstraints constraints = new ActionConstraints(65, vetoes); vetoes.clear();
        assertEquals(Set.of("B"), constraints.vetoTargets());
        assertEquals(ActionConstraints.defaults(), example("compatibility", WALL).actionConstraints());
        try { new ActionConstraints(Double.NaN, Set.of()); fail(); } catch (IllegalArgumentException expected) { }
        try { new ActionConstraints(-1, Set.of()); fail(); } catch (IllegalArgumentException expected) { }
    }
}
