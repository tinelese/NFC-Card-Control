package io.github.tinelese.nfccardcontrol.hook;

import io.github.tinelese.nfccardcontrol.core.SelectionCalibration;
import io.github.tinelese.nfccardcontrol.core.SelectionCalibration.*;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.util.*;
import static org.junit.Assert.*;

/** Persistence contracts only; execute with the existing cloud Robolectric test environment. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class CalibrationPersistenceTest {
    @Test public void strictGrammarRejectsTrailingCommaAndNonJsonEscape() throws Exception {
        String valid=CalibrationPersistence.encode(trainedWithPending().snapshot());
        rejects(valid.substring(0,valid.length()-1)+",}");
        String bad=valid.replace("opaque-scene","opaque\\qscene");
        assertNotEquals(valid,bad); rejects(bad);
    }
    private static final long WALL = 2000000000000L;
    private static final String CONTEXT = "opaque-scene";
    private static Features radio(double value) { return new Features(new double[]{value, 0, 0, 0, 0, 0}, 1); }
    private static FrozenExample example(String id, long wall, boolean mixedMask) {
        Features target = mixedMask ? new Features(new double[]{1, .3, 0, 0, 0, .4}, 35) : radio(1);
        return new FrozenExample(id, CONTEXT, "visit-" + id, "measurement-" + id, "A", Action.hold("A"), 15, wall, wall - 100, true,
            List.of(new Candidate("A", radio(0), 70, true), new Candidate("B", target, 69, true)));
    }
    private static SelectionCalibration trainedWithPending() {
        SelectionCalibration calibration = new SelectionCalibration();
        for (int i = 0; i < 24; i++) {
            FrozenExample sample = example("learn-" + i, WALL + i * 20000L, false);
            assertTrue(calibration.offer(sample));
            FeedbackSource source = i % 2 == 0 ? FeedbackSource.MANUAL_CORRECTION : FeedbackSource.TRUSTED_NATIVE_TARGET;
            assertTrue(calibration.feedback(sample.id(), "B", source, sample.predictionWall() + 10, sample.visitId()).accepted());
        }
        assertTrue(calibration.offer(example("pending", WALL + 24 * 20000L, true)));
        return calibration;
    }
    private static JSONObject json(SelectionCalibration calibration) throws JSONException {
        return new JSONObject(CalibrationPersistence.encode(calibration.snapshot()));
    }
    private static JSONObject pending(JSONObject root) throws JSONException { return root.getJSONArray("pending").getJSONObject(0); }
    private static JSONObject feature(JSONObject root) throws JSONException {
        return pending(root).getJSONObject("example").getJSONArray("candidates").getJSONObject(1).getJSONObject("features");
    }
    private static void rejects(String encoded) throws Exception {
        try { CalibrationPersistence.decode(encoded); fail("Malformed calibration payload accepted"); }
        catch (JSONException expected) { }
    }
    private static void sameContexts(Snapshot before, Snapshot after) {
        assertEquals(before.contexts().size(), after.contexts().size());
        for (int i = 0; i < before.contexts().size(); i++) {
            ContextSnapshot a = before.contexts().get(i), b = after.contexts().get(i);
            assertEquals(a.context(), b.context()); assertEquals(a.weights(), b.weights());
            assertEquals(a.lastPredictionWall(), b.lastPredictionWall()); assertEquals(a.lastFeedbackWall(), b.lastFeedbackWall());
            assertEquals(a.lastUsedWall(), b.lastUsedWall()); assertEquals(a.revision(), b.revision()); assertEquals(a.qualityEpoch(), b.qualityEpoch());
            assertEquals(a.feedbacks().size(), b.feedbacks().size());
            for (int j = 0; j < a.feedbacks().size(); j++) {
                StrongFeedback x = a.feedbacks().get(j), y = b.feedbacks().get(j);
                assertEquals(x.feedbackId(), y.feedbackId()); assertEquals(x.source(), y.source()); assertEquals(x.target(), y.target());
                assertEquals(x.feedbackWall(), y.feedbackWall()); assertEquals(x.prediction().shadowScores(), y.prediction().shadowScores());
                assertEquals(x.prediction().baselineAction(), y.prediction().baselineAction());
                assertEquals(x.prediction().shadowAction(), y.prediction().shadowAction());
                assertEquals(x.prediction().shadowMinimumMargin(), y.prediction().shadowMinimumMargin(), 0);
                assertEquals(x.prediction().commonMask(), y.prediction().commonMask());
                assertEquals(x.prediction().example().actionConstraints(), y.prediction().example().actionConstraints());
                for (int k = 0; k < x.prediction().example().candidates().size(); k++)
                    assertArrayEquals(x.prediction().example().candidates().get(k).features().values(), y.prediction().example().candidates().get(k).features().values(), 0);
            }
        }
    }

    @Test public void completeRoundTripPreservesIdentityMasksScoresQualityAndNextFeedback() throws Exception {
        SelectionCalibration original = trainedWithPending(); Snapshot before = original.snapshot();
        Snapshot after = CalibrationPersistence.decode(CalibrationPersistence.encode(before));
        assertEquals(before.version(), after.version()); assertEquals(before.lastFeedbackWall(), after.lastFeedbackWall());
        sameContexts(before, after);
        assertEquals(before.consumedVisits(), after.consumedVisits());
        assertEquals(before.consumedMeasurements(), after.consumedMeasurements());
        assertEquals(before.spentFeedbackIds(), after.spentFeedbackIds());
        PendingSnapshot old = before.pending().get(0), restored = after.pending().get(0);
        assertEquals(old.baselineRankTarget(), restored.baselineRankTarget()); assertEquals(old.shadowRankTarget(), restored.shadowRankTarget());
        assertEquals(old.baselineAction(), restored.baselineAction()); assertEquals(old.shadowAction(), restored.shadowAction());
        assertEquals(SelectionCalibration.CALIBRATED_MINIMUM_MARGIN, restored.shadowMinimumMargin(), 0);
        assertEquals(old.shadowMinimumMargin(), restored.shadowMinimumMargin(), 0);
        assertEquals(old.commonMask(), restored.commonMask()); assertEquals(old.qualityEpoch(), restored.qualityEpoch());
        assertEquals(old.example().actionConstraints(), restored.example().actionConstraints());
        assertEquals(old.shadowScores(), restored.shadowScores()); assertEquals(old.revision(), restored.revision());
        assertEquals(old.example().id(), restored.example().id()); assertEquals(old.example().context(), restored.example().context());
        assertEquals(old.example().visitId(), restored.example().visitId());
        assertEquals(old.example().measurementId(), restored.example().measurementId());
        assertEquals(old.example().predictionWall(), restored.example().predictionWall());
        assertEquals(old.example().measurementWall(), restored.example().measurementWall());
        assertEquals(35, restored.example().candidates().get(1).features().knownMask());
        assertArrayEquals(old.example().candidates().get(1).features().values(), restored.example().candidates().get(1).features().values(), 0);
        SelectionCalibration copy = new SelectionCalibration(); assertTrue(copy.restore(after));
        long feedbackAt = restored.example().predictionWall() + 10;
        assertEquals(original.status(CONTEXT, feedbackAt), copy.status(CONTEXT, feedbackAt));
        FeedbackResult expected = original.feedback("pending", "B", FeedbackSource.MANUAL_CORRECTION, feedbackAt, "visit-pending");
        assertEquals(expected, copy.feedback("pending", "B", FeedbackSource.MANUAL_CORRECTION, feedbackAt, "visit-pending"));
        sameContexts(original.snapshot(), copy.snapshot());
    }

    @Test public void emptySnapshotRoundTripsAsObserving() throws Exception {
        SelectionCalibration empty = new SelectionCalibration();
        Snapshot decoded = CalibrationPersistence.decode(CalibrationPersistence.encode(empty.snapshot()));
        assertTrue(decoded.contexts().isEmpty()); assertTrue(decoded.pending().isEmpty());
        assertTrue(CalibrationPersistence.restore(empty, CalibrationPersistence.encode(decoded)));
        assertEquals(Mode.OBSERVING, empty.status(CONTEXT, WALL).mode());
    }

    @Test public void exactLongTimestampsDoNotRoundThroughDouble() throws Exception {
        long wall = 9007199254740993L;
        SelectionCalibration calibration = new SelectionCalibration(); assertTrue(calibration.offer(example("large", wall, false)));
        Snapshot restored = CalibrationPersistence.decode(CalibrationPersistence.encode(calibration.snapshot()));
        assertEquals(wall, restored.pending().get(0).example().predictionWall());
        assertEquals(wall - 100, restored.pending().get(0).example().measurementWall());
    }

    @Test public void versionUnknownFieldsAndCoercedTypesAreRejected() throws Exception {
        SelectionCalibration calibration = trainedWithPending();
        JSONObject root = json(calibration); root.put("version", 999); rejects(root.toString());
        root = json(calibration); root.put("version", 1); rejects(root.toString());
        root = json(calibration); root.put("version", "1"); rejects(root.toString());
        root = json(calibration); root.put("lastFeedbackWall", 1.5); rejects(root.toString());
        root = json(calibration); root.put("extra", true); rejects(root.toString());
        root = json(calibration); root.remove("consumedVisits"); rejects(root.toString());
        root = json(calibration); feature(root).put("knownMask", "35"); rejects(root.toString());
        root = json(calibration); pending(root).getJSONObject("example").put("evidenceQualified", "true"); rejects(root.toString());
        root = json(calibration); pending(root).getJSONObject("example").getJSONObject("actionConstraints").put("known", "false"); rejects(root.toString());
        root = json(calibration); pending(root).put("shadowMinimumMargin", "3"); rejects(root.toString());
        root = json(calibration); pending(root).put("shadowMinimumMargin", 2); rejects(root.toString());
        root = json(calibration); pending(root).put("shadowMinimumMargin", 3.01); rejects(root.toString());
    }

    @Test public void nonfiniteOutOfRangeAndNoncanonicalMaskedValuesAreRejected() throws Exception {
        SelectionCalibration calibration = trainedWithPending();
        JSONObject root = json(calibration); feature(root).getJSONArray("values").put(0, "NaN"); rejects(root.toString());
        root = json(calibration); feature(root).getJSONArray("values").put(0, "overflow");
        rejects(root.toString().replace("\"overflow\"", "1e999"));
        root = json(calibration); feature(root).getJSONArray("values").put(0, 1.01); rejects(root.toString());
        root = json(calibration); feature(root).getJSONArray("values").put(2, .5); rejects(root.toString());
        root = json(calibration); root.getJSONArray("contexts").getJSONObject(0).getJSONArray("weights").put(0, .9); rejects(root.toString());
        root = json(calibration); feature(root).put("knownMask", 64); rejects(root.toString());
        root = json(calibration); pending(root).getJSONObject("example").getJSONObject("actionConstraints").put("minimumScore", "NaN"); rejects(root.toString());
        root = json(calibration); pending(root).getJSONObject("example").getJSONObject("actionConstraints")
            .put("vetoTargets", new JSONArray().put("B").put("B")); rejects(root.toString());
    }

    @Test public void badLaterRowCannotPartiallyReplaceLiveCalibration() throws Exception {
        SelectionCalibration live = trainedWithPending(); String before = CalibrationPersistence.encode(live.snapshot());
        JSONObject root = new JSONObject(before); root.getJSONArray("contexts").put("bad later row");
        try { CalibrationPersistence.restore(live, root.toString()); fail("Partial import accepted"); }
        catch (JSONException expected) { }
        assertEquals(before, CalibrationPersistence.encode(live.snapshot()));
        assertEquals(Mode.ACTIVE, live.status(CONTEXT, WALL + 24 * 20000L).mode());
    }

    @Test public void persistedFrozenWinnersAndIndependentSourcesCannotBeSilentlyRewritten() throws Exception {
        SelectionCalibration calibration = trainedWithPending();
        JSONObject root = json(calibration); pending(root).put("shadowRankTarget", "outside-candidates"); rejects(root.toString());
        root = json(calibration); pending(root).getJSONArray("shadowScores").put(0, 999); rejects(root.toString());
        root = json(calibration); root.getJSONArray("contexts").getJSONObject(0).getJSONArray("feedbacks")
            .getJSONObject(0).put("source", "MODEL_PREDICTION"); rejects(root.toString());
        root = json(calibration); root.getJSONArray("contexts").getJSONObject(0).getJSONArray("feedbacks")
            .getJSONObject(0).put("feedbackId", "pending"); rejects(root.toString());
        root = json(calibration); root.getJSONArray("consumedVisits").put("visit-learn-0"); rejects(root.toString());
        root = json(calibration); pending(root).getJSONObject("example").put("visitId", "visit-learn-0"); rejects(root.toString());
    }

    @Test public void fieldAndArrayLimitsRejectInsteadOfTruncating() throws Exception {
        SelectionCalibration calibration = trainedWithPending();
        JSONObject root = json(calibration); feature(root).getJSONArray("values").put(0); rejects(root.toString());
        root = json(calibration); JSONArray contexts = root.getJSONArray("contexts"); JSONObject row = contexts.getJSONObject(0);
        for (int i = contexts.length(); i <= SelectionCalibration.MAX_CONTEXTS; i++) contexts.put(row);
        rejects(root.toString());
        root = json(calibration); pending(root).getJSONObject("example").put("id", "x".repeat(257)); rejects(root.toString());
        root = json(calibration); pending(root).put("shadowScores", JSONObject.NULL); rejects(root.toString());
    }

    @Test public void envelopeRejectsHugeDeepDuplicateAndTrailingPayloads() throws Exception {
        rejects(null); rejects(""); rejects(" ".repeat(CalibrationPersistence.MAX_JSON_CHARS + 1));
        int depth = CalibrationPersistence.MAX_JSON_DEPTH + 1;
        rejects("[".repeat(depth) + "0" + "]".repeat(depth));
        String valid = CalibrationPersistence.encode(new SelectionCalibration().snapshot());
        rejects(valid + " {}"); rejects(valid + '\0');
        String version="\"version\":"+SelectionCalibration.SNAPSHOT_VERSION;
        String duplicate=valid.replace(version,"\"version\":999,"+version), unquoted=valid.replace(version,"version:"+SelectionCalibration.SNAPSHOT_VERSION);
        assertNotEquals(valid,duplicate);assertNotEquals(valid,unquoted);rejects(duplicate);rejects(unquoted);
    }

    @Test public void encoderRejectsInvalidSnapshotBeforePreferenceReplacement() throws Exception {
        SelectionCalibration calibration = trainedWithPending(); Snapshot snapshot = calibration.snapshot();
        ContextSnapshot original = snapshot.contexts().get(0);
        ContextSnapshot bad = new ContextSnapshot(original.context(), List.of(Double.NaN, 0d, 0d, 0d, 0d, 0d),
            original.feedbacks(), original.lastPredictionWall(), original.lastFeedbackWall(), original.lastUsedWall(), original.acceptedFeedback(), original.revision(), original.qualityEpoch());
        Snapshot invalid = new Snapshot(snapshot.version(), List.of(bad), snapshot.pending(), snapshot.consumedVisits(),
            snapshot.consumedMeasurements(), snapshot.spentFeedbackIds(), snapshot.lastFeedbackWall());
        try { CalibrationPersistence.encode(invalid); fail("Invalid weights encoded"); }
        catch (JSONException expected) { }
    }
    @Test public void revokeAndReplaceRemainReplayableAfterJsonRoundTrip() throws Exception {
        SelectionCalibration original = trainedWithPending(); long at = WALL + 25 * 20000L;
        assertTrue(original.replaceFeedback("learn-0", "fixed-0", "A", FeedbackSource.TRUSTED_NATIVE_TARGET, at, "visit-learn-0").accepted());
        assertTrue(original.snapshot().pending().isEmpty());
        SelectionCalibration restored = new SelectionCalibration(); assertTrue(CalibrationPersistence.restore(restored, CalibrationPersistence.encode(original.snapshot())));
        sameContexts(original.snapshot(), restored.snapshot());
        assertEquals(Mode.OBSERVING, restored.status(CONTEXT, at).mode());
        assertTrue(original.revoke("fixed-0", at + 1)); assertTrue(restored.revoke("fixed-0", at + 1));
        sameContexts(original.snapshot(), restored.snapshot());
        assertFalse(restored.feedback("learn-0", "B", FeedbackSource.MANUAL_CORRECTION, at + 2, "visit-learn-0").accepted());
    }
    @Test public void abstainAndActualHoldTargetSurviveSerialization() throws Exception {
        SelectionCalibration calibration = new SelectionCalibration();
        FrozenExample e = new FrozenExample("tie", CONTEXT, "v-tie", "m-tie", "held-outside", Action.hold("held-outside"), 15, WALL, WALL - 1, true,
            List.of(new Candidate("X", radio(.2), 70, true), new Candidate("Y", radio(1), 70, true)));
        assertTrue(calibration.offer(e));
        PendingSnapshot p = CalibrationPersistence.decode(CalibrationPersistence.encode(calibration.snapshot())).pending().get(0);
        assertEquals("", p.baselineRankTarget()); assertEquals("", p.shadowRankTarget());
        assertEquals(Action.hold("held-outside"), p.baselineAction()); assertEquals("held-outside", p.example().predictedTarget());
    }
    @Test public void frozenActionConstraintsRoundTripAndMissingHistoricalEvidenceIsRejected() throws Exception {
        SelectionCalibration c = trainedWithPending(); long at = WALL + 25 * 20000L;
        List<Candidate> boundary = List.of(new Candidate("A", radio(0), 47, true), new Candidate("B", radio(1), 61, true));
        assertTrue(c.offer(new FrozenExample("legacy-action", CONTEXT, "v-legacy-action", "m-legacy-action", "A", Action.hold("A"), 15,
            at, at - 100, true, boundary, new ActionConstraints(65, Set.of()))));
        JSONObject root = json(c); JSONObject legacy = root.getJSONArray("pending").getJSONObject(1);
        assertEquals("SELECT", legacy.getJSONObject("shadowAction").getString("kind"));
        legacy.getJSONObject("example").remove("actionConstraints");
        legacy.remove("shadowMinimumMargin"); // historical rows lacked both policy-margin and constraint evidence
        rejects(root.toString());
        JSONObject complete = json(c); JSONObject frozen = complete.getJSONArray("pending").getJSONObject(1);
        frozen.getJSONObject("example").getJSONObject("actionConstraints").put("vetoTargets", new JSONArray().put("B"));
        rejects(complete.toString()); // a new complete row cannot preserve SELECT against its own frozen veto
        frozen.put("shadowAction", new JSONObject().put("kind", "HOLD").put("target", "A"));
        PendingSnapshot vetoed = CalibrationPersistence.decode(complete.toString()).pending().get(1);
        assertEquals(new ActionConstraints(65, Set.of("B")), vetoed.example().actionConstraints());
    }

    @Test public void historicalFifteenPointFeedbackCannotRestoreWeights() throws Exception {
        SelectionCalibration original = trainedWithPending(); JSONObject old = json(original);
        JSONArray feedbacks = old.getJSONArray("contexts").getJSONObject(0).getJSONArray("feedbacks");
        for (int i = 0; i < feedbacks.length(); i++) legacyBelowFifteen(feedbacks.getJSONObject(i).getJSONObject("prediction"));
        legacyBelowFifteen(pending(old)); rejects(old.toString());
        sameContexts(original.snapshot(), CalibrationPersistence.decode(CalibrationPersistence.encode(original.snapshot())));
    }

    /** This fixture's maximum calibrated gap is three, so its genuine historical policy always held A. */
    private static void legacyBelowFifteen(JSONObject row) throws JSONException {
        row.remove("shadowMinimumMargin"); row.put("shadowAction", new JSONObject().put("kind", "HOLD").put("target", "A"));
    }

    @Test public void historicalKnownSelectCannotEnterCurrentShadowPolicy() throws Exception {
        SelectionCalibration c = trainedWithPending(); JSONObject root = json(c);
        pending(root).put("shadowMinimumMargin", 15); rejects(root.toString());
        pending(root).remove("shadowMinimumMargin"); rejects(root.toString());
    }

    @Test public void removingNewMarginOrConstraintsCannotSilentlyReinterpretFrozenSelect() throws Exception {
        SelectionCalibration c = trainedWithPending(); JSONObject root = json(c);
        assertEquals("SELECT", pending(root).getJSONObject("shadowAction").getString("kind"));
        pending(root).remove("shadowMinimumMargin"); rejects(root.toString()); // its three-point SELECT was not a fifteen-point SELECT
        root = json(c); pending(root).getJSONObject("example").remove("actionConstraints"); rejects(root.toString());
        root = json(c); pending(root).put("shadowMinimumMargin", 15); rejects(root.toString());
    }
}
