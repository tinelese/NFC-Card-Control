package io.github.tinelese.nfccardcontrol.hook;

import io.github.tinelese.nfccardcontrol.core.*;
import io.github.tinelese.nfccardcontrol.hook.LearningPersistence.Data;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.util.*;
import static org.junit.Assert.*;

/** Restart/migration contracts. Source only until the next authorized cloud Robolectric run. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class LearningPersistenceTest {
    private static final long WALL = 2000000000000L;
    private static final Map<String,Integer> RADIO = Map.of("w:opaque-one", -52, "b:opaque-two", -60);
    private static final Map<String,Integer> AWAY = Map.of("w:opaque-away", -51, "b:opaque-away", -58);
    private static EvidenceIdentity identity(String suffix, EvidenceIdentity.Origin origin) {
        return new EvidenceIdentity("contact-" + suffix, "visit-" + suffix, "measurement-" + suffix, "episode-" + suffix, origin,
            Map.of("w:opaque-one", "wifi-measurement-" + suffix, "b:opaque-two", "ble-measurement-" + suffix),
            origin == EvidenceIdentity.Origin.READER_REFERENCE ? "reference-" + suffix : "");
    }
    private static SmartEngine.Sample sample(String suffix, EvidenceIdentity.Origin origin, long wall) {
        boolean reference = origin == EvidenceIdentity.Origin.READER_REFERENCE;
        boolean trial = origin == EvidenceIdentity.Origin.ASSOCIATION;
        return new SmartEngine.Sample("A", RADIO, 18, wall, reference || trial, !reference && !trial, !trial, identity(suffix, origin));
    }
    private static SmartEngine.Frame frame() {
        return new SmartEngine.Frame(RADIO, Set.of("A"), 1000, 18,
            Map.of("w:opaque-one", 950L, "b:opaque-two", 980L), Map.of("w:", 990L, "b:", 995L));
    }
    private static Data data(List<SmartEngine.Sample> samples) {
        return new Data(samples, List.of(), List.of(), List.of(), 7, 3);
    }
    private static VisitTracker.Departure provedDeparture() {
        return new VisitTracker.Departure(RADIO, AWAY, "away-batch", 2500, true,
            Map.of("w:opaque-away", "away-wifi", "b:opaque-away", "away-ble"),
            Map.of("w:opaque-away", 2400L, "b:opaque-away", 2500L));
    }
    private static VisitTracker.SparseBoundary sparseBoundary() {
        return new VisitTracker.SparseBoundary("latest-request", "boot-a", 1000,
            new VisitTracker.RadioReading("w:opaque-one", "anchor-scan", 500),
            new VisitTracker.RadioReading("w:opaque-away", "away-scan-1", 1500),
            new VisitTracker.RadioReading("w:opaque-away", "away-scan-2", 2000),
            new VisitTracker.RadioReading("w:opaque-one", "return-scan", 3000));
    }
    private static VisitTracker.State boundaryState(VisitTracker.SparseBoundary sparse) {
        return new VisitTracker.State("visit", "contact", "continuing-episode", "A", EvidenceIdentity.Origin.MODEL,
            100, 1000, WALL, RADIO, new VisitTracker.ClockStamp(5000, WALL, "boot-a"), provedDeparture(), sparse);
    }
    private static Data trackerData(VisitTracker.State tracker) {
        return new Data(List.of(sample("preserved", EvidenceIdentity.Origin.PASSIVE, WALL)), List.of(), List.of(), List.of(), 0, 0, tracker, null);
    }
    private static JSONObject sampleJson() throws Exception {
        return new JSONObject(LearningPersistence.write(data(List.of(sample("one", EvidenceIdentity.Origin.PASSIVE, WALL)))))
            .getJSONArray("s").getJSONObject(0);
    }
    private static JSONObject currentEnvelope() throws Exception {
        return new JSONObject(LearningPersistence.write(data(List.of())));
    }
    private static JSONObject legacySample(long wall, boolean weak) throws Exception {
        JSONObject row = sampleJson(); row.remove("identity"); row.remove("settled"); row.remove("directed");
        return row.put("at", wall).put("seen",wall).put("weak", weak);
    }
    private static void rejects(String encoded) throws Exception {
        try { LearningPersistence.read(encoded); fail("Invalid model accepted as a replacement"); }
        catch (JSONException expected) { }
    }

    @Test public void roundTripPreservesEveryOriginFrozenFrameAndTrackerClock() throws Exception {
        List<SmartEngine.Sample> samples = new ArrayList<>();
        for (EvidenceIdentity.Origin origin : EvidenceIdentity.Origin.values())
            samples.add(sample(origin.name(), origin, WALL));
        var pending = new DailyLearning.Observation("A", frame(), WALL, false, identity("pending", EvidenceIdentity.Origin.EXPLORATION));
        var visit = new ObservationLedger.Visit("ledger", "A", frame(), WALL, true, false, identity("ledger", EvidenceIdentity.Origin.MODEL));
        var tracker = new VisitTracker.State("visit", "contact", "episode", "A", EvidenceIdentity.Origin.MODEL,
            800, 850, WALL, RADIO, new VisitTracker.ClockStamp(1000, WALL, "boot-a"),
            new VisitTracker.Departure(RADIO, AWAY, "departure-measurement", 990, true,
                Map.of("w:opaque-away", "away-wifi", "b:opaque-away", "away-ble"),
                Map.of("w:opaque-away", 980L, "b:opaque-away", 990L)));
        var scene = new SceneMemory.Entry("scene", "A", List.of(sample("mature-1", EvidenceIdentity.Origin.MANUAL, WALL - 60000),
            sample("mature-2", EvidenceIdentity.Origin.NATIVE_RESULT, WALL)));
        var trip = new SmartEngine.Trip("A", "B", RADIO, WALL, 8000, true,
            "actual-source-contact", "actual-source-measurement", "actual-target-contact", "actual-target-measurement");
        Data before = new Data(samples, List.of(trip), List.of(pending), List.of(visit), 7, 3, tracker,
            new SceneMemory.Snapshot(SceneMemory.VERSION, List.of(scene), 11));
        LearningPersistence.ReadResult result = LearningPersistence.readDetailed(LearningPersistence.write(before));
        assertEquals(before, result.data()); assertEquals(0, result.rejectedRows()); assertEquals(0, result.overflowRows());
        assertEquals(EvidenceIdentity.Origin.MODEL, result.data().visits().get(0).identity().origin());
        assertFalse(result.data().visits().get(0).identity().supportsMatureSupport());
        assertEquals(EvidenceIdentity.Origin.EXPLORATION, result.data().pending().get(0).identity().origin());
        assertEquals(2, new SceneMemory.Entry("scene", "A", result.data().scenes().entries().get(0).witnesses()).prototype().visits());
    }

    @Test public void retiredContinuationOriginIsRejectedInsteadOfAdaptedInTheCurrentFormat() throws Exception {
        var current = sample("current", EvidenceIdentity.Origin.ASSOCIATION, WALL);
        JSONObject payload = new JSONObject(LearningPersistence.write(data(List.of(
            sample("retired", EvidenceIdentity.Origin.ASSOCIATION, WALL), current))));
        payload.getJSONArray("s").getJSONObject(0).getJSONObject("identity").put("origin", "CONTINUATION");
        LearningPersistence.ReadResult read = LearningPersistence.readDetailed(payload.toString());
        assertEquals(1, read.rejectedRows()); assertEquals(List.of(current), read.data().samples());
    }

    @Test public void perFeatureUnknownAndPartialIdentitiesNeverFallBackToTheAggregateAfterRestart() throws Exception {
        EvidenceIdentity unknown = identity("unknown", EvidenceIdentity.Origin.PASSIVE)
            .withMeasurements(Map.of("w:opaque-one", ""));
        var pending = new DailyLearning.Observation("A", frame(), WALL, false, unknown);
        var visit = new ObservationLedger.Visit("unknown-visit", "A", frame(), WALL, false, false, unknown);
        var sample = new SmartEngine.Sample("A", RADIO, 18, WALL, true, false, false, unknown);
        Data before = new Data(List.of(sample), List.of(), List.of(pending), List.of(visit), 0, 0);
        Data after = LearningPersistence.read(LearningPersistence.write(before));
        assertEquals(before, after);
        for (EvidenceIdentity identity : List.of(after.samples().get(0).identity(), after.pending().get(0).identity(),
                after.visits().get(0).identity())) {
            assertEquals(Map.of("w:opaque-one", ""), identity.featureMeasurements());
            assertEquals("", identity.measurementFor("w:opaque-one"));
            assertEquals("", identity.measurementFor("b:opaque-two"));
            assertEquals("measurement-unknown", identity.measurementId());
        }
    }

    @Test public void previousFiveFieldIdentityIsRejectedWithoutUniformMeasurementFallback() throws Exception {
        JSONObject row=sampleJson(); row.getJSONObject("identity").remove("featureMeasurements");
        var result=LearningPersistence.readDetailed(currentEnvelope().put("s",new JSONArray().put(row)).toString());
        assertEquals(1,result.rejectedRows()); assertTrue(result.data().samples().isEmpty());
    }

    @Test public void cachedFeatureDoesNotGainMeasurementsFromChangingOtherFeaturesAcrossRestart() throws Exception {
        var first = new SmartEngine.Sample("A", RADIO, 18, WALL, false, false, true,
            identity("first", EvidenceIdentity.Origin.PASSIVE).withMeasurements(Map.of("w:opaque-one", "wifi-cached", "b:opaque-two", "ble-first")));
        var second = new SmartEngine.Sample("A", RADIO, 18, WALL + 60000, false, false, true,
            identity("second", EvidenceIdentity.Origin.PASSIVE).withMeasurements(Map.of("w:opaque-one", "wifi-cached", "b:opaque-two", "ble-second")));
        List<SmartEngine.Sample> restored = LearningPersistence.read(LearningPersistence.write(data(List.of(first, second)))).samples();
        var prototypes = SceneFingerprint.prototypes(restored);
        assertEquals(1, prototypes.size());
        var prototype = prototypes.get(0);
        assertEquals(Set.of("b:opaque-two"), prototype.signals().keySet());
        assertFalse(prototype.featureMeasurements().containsKey("w:opaque-one")); // One cached reading is not a mature feature.
        assertEquals(Integer.valueOf(2), prototype.featureMeasurements().get("b:opaque-two"));
        assertEquals(2, prototype.visits());
    }

    @Test public void featureIdentitiesMustBeBoundedStringsForRealSignalsOnly() throws Exception {
        JSONObject good = sampleJson();
        JSONObject orphan = new JSONObject(good.toString());
        orphan.getJSONObject("identity").put("featureMeasurements", new JSONObject().put("w:absent", "measurement"));
        JSONObject fakeSignal = new JSONObject(good.toString());
        fakeSignal.getJSONObject("identity").put("featureMeasurements", new JSONObject().put("_unknown", ""));
        JSONObject nullIdentity = new JSONObject(good.toString());
        nullIdentity.getJSONObject("identity").put("featureMeasurements", new JSONObject().put("w:opaque-one", JSONObject.NULL));
        JSONObject longIdentity = new JSONObject(good.toString());
        longIdentity.getJSONObject("identity").put("featureMeasurements", new JSONObject().put("w:opaque-one", "x".repeat(257)));
        JSONObject tooMany = new JSONObject();
        for (int i = 0; i <= LearningPersistence.MAX_SIGNALS; i++) tooMany.put("w:extra-" + i, "measurement-" + i);
        JSONObject excess = new JSONObject(good.toString()); excess.getJSONObject("identity").put("featureMeasurements", tooMany);
        var decoded = LearningPersistence.readDetailed(currentEnvelope().put("s", new JSONArray()
            .put(orphan).put(fakeSignal).put(nullIdentity).put(longIdentity).put(excess).put(good)).toString());
        assertEquals(5, decoded.rejectedRows()); assertEquals(1, decoded.data().samples().size());
        assertEquals(identity("one", EvidenceIdentity.Origin.PASSIVE), decoded.data().samples().get(0).identity());
        var invalid = new SmartEngine.Sample("A", RADIO, 18, WALL, false, false, true,
            identity("orphan", EvidenceIdentity.Origin.PASSIVE).withMeasurements(Map.of("w:absent", "measurement")));
        try { LearningPersistence.write(data(List.of(invalid))); fail("Saved identity for a nonexistent signal"); }
        catch (JSONException expected) { }
    }

    @Test public void unattributedOriginRemainsObservationOnlyAfterRestart() throws Exception {
        var sample = sample("unknown-source", EvidenceIdentity.Origin.UNATTRIBUTED, WALL);
        var restored = LearningPersistence.read(LearningPersistence.write(data(List.of(sample)))).samples().get(0);
        assertEquals(EvidenceIdentity.Origin.UNATTRIBUTED, restored.identity().origin());
        assertFalse(restored.identity().supportsMatureSupport());
        assertFalse(restored.identity().supportsCalibrationLabel());
    }

    @Test public void previousVersionsAreRejectedWithoutMigratingAnyIdentityOrObservation() throws Exception {
        long old=WALL-365L*86400000;
        JSONObject legacy=new JSONObject().put("s",new JSONArray().put(legacySample(old,false)));
        rejects(legacy.toString());
        for(int version:new int[]{0,1,2,3,4,5,6,7,8,9,10,LearningPersistence.VERSION+1}) rejects(new JSONObject(LearningPersistence.write(data(List.of())))
            .put("version",version).toString());
        JSONObject current=currentEnvelope().put("s",new JSONArray().put(legacySample(old,false)));
        assertEquals(1,LearningPersistence.readDetailed(current.toString()).rejectedRows());
        assertTrue(LearningPersistence.read(current.toString()).samples().isEmpty());
    }

    @Test public void onlyCompletedWifiAndBleScanTimesSurviveFramePersistence() throws Exception {
        var pending = new DailyLearning.Observation("A", frame(), WALL, false, identity("pending", EvidenceIdentity.Origin.PASSIVE));
        JSONObject root = new JSONObject(LearningPersistence.write(new Data(List.of(), List.of(), List.of(pending), List.of(), 0, 0)));
        JSONObject good = root.getJSONArray("pending").getJSONObject(0);
        JSONObject unknown = new JSONObject(good.toString()).put("completeScans", new JSONObject().put("r:", 999));
        JSONObject unfinished = new JSONObject(good.toString()).put("completeScans", new JSONObject().put("w:", -1));
        JSONObject coerced = new JSONObject(good.toString()).put("completeScans", new JSONObject().put("b:", "999"));
        root.put("pending", new JSONArray().put(unknown).put(unfinished).put(coerced).put(good));
        var result = LearningPersistence.readDetailed(root.toString());
        assertEquals(3, result.rejectedRows()); assertEquals(1, result.data().pending().size());
        assertEquals(Map.of("w:", 990L, "b:", 995L), result.data().pending().get(0).frame().completeScans());
        assertEquals(pending, result.data().pending().get(0));
        JSONObject old = new JSONObject(good.toString()); old.remove("completeScans");
        assertTrue(LearningPersistence.read(currentEnvelope().put("pending", new JSONArray().put(old)).toString())
            .pending().isEmpty());
    }

    @Test public void badRowsInEveryCollectionDoNotDiscardFollowingGoodRows() throws Exception {
        JSONObject good = sampleJson();
        JSONObject unknownOrigin = new JSONObject(good.toString());
        unknownOrigin.getJSONObject("identity").put("origin", "FUTURE_SOURCE");
        var observation = new DailyLearning.Observation("A",frame(),WALL,false,identity("good",EvidenceIdentity.Origin.PASSIVE));
        var ledger = new ObservationLedger.Visit("ledger","A",frame(),WALL,false,false,identity("good",EvidenceIdentity.Origin.PASSIVE));
        JSONObject complete = new JSONObject(LearningPersistence.write(new Data(List.of(),List.of(),List.of(observation),List.of(ledger),0,0)));
        JSONObject pending = complete.getJSONArray("pending").getJSONObject(0);
        JSONObject visit = complete.getJSONArray("visits").getJSONObject(0);
        JSONObject trip = new JSONObject().put("f", "A").put("t", "B").put("r", new JSONObject(RADIO)).put("at", WALL).put("gap", 8000).put("fromContact","source-contact").put("fromMeasurement","source-measurement")
            .put("targetContact","actual-contact").put("targetMeasurement","actual-measurement").put("weak",false);
        JSONObject root = currentEnvelope()
            .put("s", new JSONArray().put("broken").put(new JSONObject(good.toString()).put("h", 24)).put(unknownOrigin).put(good))
            .put("pending", new JSONArray().put(new JSONObject(pending.toString()).put("at", "123")).put(pending))
            .put("visits", new JSONArray().put(new JSONObject(visit.toString()).put("recordId", "unrelated-damaged-history").put("trusted", "true")).put(visit))
            .put("t", new JSONArray().put(new JSONObject(trip.toString()).put("gap", 3999)).put(trip));
        LearningPersistence.ReadResult result = LearningPersistence.readDetailed(root.toString());
        assertEquals(6, result.rejectedRows());
        assertEquals(1, result.data().samples().size()); assertEquals(1, result.data().pending().size());
        assertEquals(1, result.data().visits().size()); assertEquals(1, result.data().trips().size());
        assertEquals(EvidenceIdentity.Origin.PASSIVE, result.data().samples().get(0).identity().origin());
    }

    @Test public void replayDoesNotTurnOneVisitOrMeasurementIntoIndependentSupport() throws Exception {
        EvidenceIdentity first = new EvidenceIdentity("contact-a", "one-visit", "one-measurement", "", EvidenceIdentity.Origin.PASSIVE);
        EvidenceIdentity retry = new EvidenceIdentity("contact-b", "one-visit", "one-measurement", "", EvidenceIdentity.Origin.PASSIVE);
        List<SmartEngine.Sample> original = List.of(new SmartEngine.Sample("A", RADIO, 18, WALL, false, false, true, first),
            new SmartEngine.Sample("A", RADIO, 18, WALL + 60000, false, false, true, retry));
        List<SmartEngine.Sample> restored = LearningPersistence.read(LearningPersistence.write(data(original))).samples();
        assertEquals(1, LearningMemory.independent(restored).size());
        assertEquals(1, LearningMemory.independentMeasurements(restored).size());
        assertEquals(original, restored);
    }

    @Test public void corruptIdentityIsRejectedRatherThanUpgradedToLegacySupport() throws Exception {
        JSONObject model = sampleJson(); model.getJSONObject("identity").put("origin", "MODEL");
        JSONObject missing = new JSONObject(model.toString()); missing.getJSONObject("identity").remove("measurementId");
        JSONObject explicitNull = new JSONObject(model.toString()).put("identity", JSONObject.NULL);
        var result = LearningPersistence.readDetailed(currentEnvelope().put("s", new JSONArray().put(missing).put(explicitNull).put(model)).toString());
        assertEquals(2, result.rejectedRows()); assertEquals(1, result.data().samples().size());
        assertFalse(result.data().samples().get(0).identity().supportsMatureSupport());
    }

    @Test public void missingClockShapeIsRejectedAndCompleteDifferentBootPreservesRestriction() throws Exception {
        VisitTracker.State current = new VisitTracker.State("visit", "contact", "episode", "A", EvidenceIdentity.Origin.MODEL, 500, 600, WALL, RADIO);
        Data data = new Data(List.of(), List.of(), List.of(), List.of(), 0, 0, current, null);
        String valid=LearningPersistence.write(data);assertNotNull(LearningPersistence.read(valid).tracker());
        JSONObject encoded=new JSONObject(valid);encoded.getJSONObject("tracker").remove("clock");encoded.getJSONObject("tracker").remove("departure");
        assertNull(LearningPersistence.read(encoded.toString()).tracker());
        VisitTracker live = new VisitTracker("boot-b"); assertTrue(live.restore(LearningPersistence.read(valid).tracker(),2000,WALL+1000));
        assertFalse(live.timeQualified());assertEquals(EvidenceIdentity.Origin.MODEL,live.origin());
        assertFalse(live.identity("new-measurement",EvidenceIdentity.Origin.PASSIVE).supportsMatureSupport());
    }

    @Test public void malformedAuxiliaryTrackerFactsCannotEraseModelOrigin() throws Exception {
        for (VisitTracker.Departure departure : List.of(VisitTracker.Departure.unknown(),
                new VisitTracker.Departure(AWAY, Map.of(), "", -1, false))) {
            VisitTracker.State state = new VisitTracker.State("visit", "contact", "episode", "A", EvidenceIdentity.Origin.MODEL,
                500, 600, WALL, RADIO, new VisitTracker.ClockStamp(1000, WALL, "boot-a"), departure);
            JSONObject root = new JSONObject(LearningPersistence.write(new Data(List.of(), List.of(), List.of(), List.of(), 0, 0, state, null)));
            root.getJSONObject("tracker").getJSONObject("clock").put("elapsed", "broken");
            root.getJSONObject("tracker").getJSONObject("departure").put("confirmed", true);
            var result = LearningPersistence.readDetailed(root.toString());
            assertEquals(2, result.rejectedRows()); assertEquals(2, result.trackerRejections());
            assertNotNull(result.data().tracker());
            assertEquals(EvidenceIdentity.Origin.MODEL, result.data().tracker().origin());
            assertEquals("episode", result.data().tracker().episode()); assertEquals("A", result.data().tracker().selectedAid());
            assertEquals(VisitTracker.ClockStamp.unknown(), result.data().tracker().clock());
            assertEquals(RADIO, result.data().tracker().scene());
            // Preserve the explicit anchor, including unknown; the current scene is not historical anchor evidence.
            assertEquals(departure.anchor(), result.data().tracker().departure().anchor());
            assertTrue(result.data().tracker().departure().candidate().isEmpty());
            assertTrue(result.data().tracker().departure().measurements().isEmpty());
            assertTrue(result.data().tracker().departure().observed().isEmpty());
            assertEquals(-1, result.data().tracker().departure().at());
            assertFalse(result.data().tracker().departure().confirmed());
        }
    }

    @Test public void unconfirmedDepartureSeedCanBeSavedWithoutInventingMeasurementIdentity() throws Exception {
        VisitTracker.State seed = new VisitTracker.State("visit", "contact", "episode", "A", EvidenceIdentity.Origin.UNATTRIBUTED,
            1000, -1, WALL, AWAY, new VisitTracker.ClockStamp(1000, WALL, "boot-a"),
            new VisitTracker.Departure(RADIO, AWAY, "", 1000, false));
        Data original = new Data(List.of(), List.of(), List.of(), List.of(), 0, 0, seed, null);
        var restored = LearningPersistence.readDetailed(LearningPersistence.write(original));
        assertEquals(original, restored.data()); assertEquals(0, restored.rejectedRows());
        assertEquals("", restored.data().tracker().departure().measurement());
        assertFalse(restored.data().tracker().departure().confirmed());
        JSONObject corrupt = new JSONObject(LearningPersistence.write(original));
        corrupt.getJSONObject("tracker").getJSONObject("departure").put("confirmed", true);
        var recovered = LearningPersistence.readDetailed(corrupt.toString());
        assertEquals(1, recovered.rejectedRows());
        assertEquals(EvidenceIdentity.Origin.UNATTRIBUTED, recovered.data().tracker().origin());
        assertFalse(recovered.data().tracker().departure().confirmed());
        VisitTracker.State invalid = new VisitTracker.State(seed.visit(), seed.contact(), seed.episode(), seed.selectedAid(), seed.origin(),
            seed.on(), seed.off(), seed.wall(), seed.scene(), seed.clock(), new VisitTracker.Departure(RADIO, AWAY, "", 1000, true));
        try { LearningPersistence.write(new Data(List.of(), List.of(), List.of(), List.of(), 0, 0, invalid, null));
            fail("Saved confirmed departure without a measurement"); }
        catch (JSONException expected) { }
    }

    @Test public void sparseBoundaryAndPerFeatureDepartureProofRoundTripAtEveryLegitimateStage() throws Exception {
        var full = sparseBoundary();
        List<VisitTracker.SparseBoundary> stages = List.of(VisitTracker.SparseBoundary.unknown(),
            new VisitTracker.SparseBoundary("latest-request", "boot-a", -1, null, null, null, null),
            new VisitTracker.SparseBoundary("latest-request", "boot-a", -1, full.anchor(), null, null, null),
            new VisitTracker.SparseBoundary("latest-request", "boot-a", full.cutoff(), full.anchor(), null, null, null),
            new VisitTracker.SparseBoundary("latest-request", "boot-a", full.cutoff(), full.anchor(), full.firstAway(), null, null),
            new VisitTracker.SparseBoundary("latest-request", "boot-a", full.cutoff(), full.anchor(), full.firstAway(), full.secondAway(), null), full);
        for (VisitTracker.SparseBoundary stage : stages) {
            Data original = trackerData(boundaryState(stage));
            var decoded = LearningPersistence.readDetailed(LearningPersistence.write(original));
            assertEquals(original, decoded.data()); assertEquals(0, decoded.rejectedRows());
            assertEquals("continuing-episode", decoded.data().tracker().episode());
        }
        VisitTracker live = new VisitTracker("boot-a");
        assertTrue(live.restore(LearningPersistence.read(LearningPersistence.write(trackerData(boundaryState(full)))).tracker(), 6000, WALL + 1000));
        assertTrue(live.timeQualified()); assertEquals(full, live.snapshot().sparse());
        assertEquals(provedDeparture(), live.snapshot().departure());
        assertEquals(EvidenceIdentity.Origin.MODEL, live.origin()); // Loading a path does not itself create a new visit or label.
    }

    @Test public void legacyDepartureWithoutFeatureProofCannotRestoreConfirmedExit() throws Exception {
        JSONObject root = new JSONObject(LearningPersistence.write(trackerData(boundaryState(sparseBoundary()))));
        JSONObject tracker = root.getJSONObject("tracker"); tracker.remove("sparse");
        tracker.getJSONObject("departure").remove("measurements"); tracker.getJSONObject("departure").remove("observed");
        var decoded = LearningPersistence.readDetailed(root.toString());
        assertEquals(1, decoded.rejectedRows()); assertEquals(1, decoded.data().samples().size());assertNull(decoded.data().tracker());
    }

    @Test public void malformedSparseChainsAreIsolatedWithoutErasingSamplesOrSource() throws Exception {
        JSONObject original = new JSONObject(LearningPersistence.write(trackerData(boundaryState(sparseBoundary()))));
        for (String fault : List.of("source", "time", "return", "modality", "partial-unknown")) {
            JSONObject root = new JSONObject(original.toString()); JSONObject sparse = root.getJSONObject("tracker").getJSONObject("sparse");
            switch (fault) {
                case "source" -> sparse.getJSONObject("secondAway").put("measurement", "away-scan-1");
                case "time" -> sparse.getJSONObject("firstAway").put("at", 1000);
                case "return" -> sparse.getJSONObject("returned").put("key", "w:another-place");
                case "modality" -> sparse.getJSONObject("anchor").put("key", "b:opaque-one");
                case "partial-unknown" -> sparse.getJSONObject("anchor").put("key", "");
            }
            var decoded = LearningPersistence.readDetailed(root.toString());
            assertEquals(fault, 1, decoded.rejectedRows()); assertEquals(1, decoded.data().samples().size());
            assertEquals(VisitTracker.SparseBoundary.unknown(), decoded.data().tracker().sparse());
            assertEquals(EvidenceIdentity.Origin.MODEL, decoded.data().tracker().origin());
            assertEquals("continuing-episode", decoded.data().tracker().episode());
        }
    }

    @Test public void malformedDepartureProofIsIsolatedAndCannotCreatePerFeatureEvidence() throws Exception {
        JSONObject original = new JSONObject(LearningPersistence.write(trackerData(boundaryState(sparseBoundary()))));
        for (String fault : List.of("orphan", "future", "partial", "unknown", "long")) {
            JSONObject root = new JSONObject(original.toString()); JSONObject departure = root.getJSONObject("tracker").getJSONObject("departure");
            switch (fault) {
                case "orphan" -> departure.getJSONObject("measurements").put("w:not-a-candidate", "measurement");
                case "future" -> departure.getJSONObject("observed").put("w:opaque-away", 2501);
                case "partial" -> departure.getJSONObject("observed").remove("w:opaque-away");
                case "unknown" -> departure.getJSONObject("measurements").put("w:opaque-away", "");
                case "long" -> departure.getJSONObject("measurements").put("w:opaque-away", "x".repeat(257));
            }
            var decoded = LearningPersistence.readDetailed(root.toString());
            assertEquals(fault, 1, decoded.rejectedRows()); assertEquals(1, decoded.data().samples().size());
            assertFalse(decoded.data().tracker().departure().confirmed());
            assertEquals(EvidenceIdentity.Origin.MODEL, decoded.data().tracker().origin());
            assertEquals(sparseBoundary(), decoded.data().tracker().sparse());
        }
    }

    @Test public void rebootClockRollbackAndFutureSparseTimesDiscardOnlyBoundaryQualification() throws Exception {
        VisitTracker.State stored = LearningPersistence.read(LearningPersistence.write(trackerData(boundaryState(sparseBoundary())))).tracker();
        VisitTracker rebooted = new VisitTracker("boot-b"); assertTrue(rebooted.restore(stored, 6000, WALL + 1000));
        VisitTracker jumped = new VisitTracker("boot-a"); assertTrue(jumped.restore(stored, 6000, WALL - 1));
        for (VisitTracker live : List.of(rebooted, jumped)) {
            assertFalse(live.timeQualified()); assertFalse(live.snapshot().departure().confirmed());
            assertEquals(VisitTracker.SparseBoundary.unknown(), live.snapshot().sparse());
            assertEquals(EvidenceIdentity.Origin.MODEL, live.origin());
            assertEquals("continuing-episode", live.snapshot().episode());
        }
        var full = sparseBoundary();
        var future = new VisitTracker.SparseBoundary(full.request(), full.bootId(), full.cutoff(), full.anchor(), full.firstAway(), full.secondAway(),
            new VisitTracker.RadioReading(full.returned().key(), full.returned().measurement(), 5001));
        VisitTracker.State later = LearningPersistence.read(LearningPersistence.write(trackerData(boundaryState(future)))).tracker();
        VisitTracker currentBoot = new VisitTracker("boot-a"); assertTrue(currentBoot.restore(later, 6000, WALL + 1000));
        assertTrue(currentBoot.timeQualified()); assertEquals(VisitTracker.SparseBoundary.unknown(), currentBoot.snapshot().sparse());
        assertEquals(EvidenceIdentity.Origin.MODEL, currentBoot.origin());
    }

    @Test public void aBadMatureCapsuleDoesNotDiscardAnotherCapsuleOrRawSamples() throws Exception {
        List<SmartEngine.Sample> witnesses = List.of(sample("one", EvidenceIdentity.Origin.PASSIVE, WALL),
            sample("two", EvidenceIdentity.Origin.PASSIVE, WALL + 60000));
        SceneMemory.Snapshot memory = new SceneMemory.Snapshot(SceneMemory.VERSION, List.of(new SceneMemory.Entry("scene", "A", witnesses)), 5);
        JSONObject root = new JSONObject(LearningPersistence.write(new Data(witnesses, List.of(), List.of(), List.of(), 0, 0, null, memory)));
        JSONObject good = root.getJSONObject("scenes").getJSONArray("entries").getJSONObject(0);
        JSONObject bad = new JSONObject(good.toString()).put("id", "bad-scene");
        bad.getJSONArray("witnesses").getJSONObject(0).getJSONObject("identity").put("origin", "MODEL");
        root.getJSONObject("scenes").put("entries", new JSONArray().put(bad).put(good));
        var result = LearningPersistence.readDetailed(root.toString());
        assertEquals(1, result.rejectedRows()); assertEquals(2, result.data().samples().size());
        assertEquals(memory, result.data().scenes());
        SceneMemory restored = new SceneMemory(); assertTrue(restored.restore(result.data().scenes()));
        assertEquals(2, restored.snapshot().entries().get(0).prototype().measurements());
    }

    @Test public void boundedRecoverySkipsBadRowsAndReportsCapacityOverflow() throws Exception {
        JSONArray rows = new JSONArray().put("bad");
        JSONObject good = sampleJson();
        for (int i = 0; i < LearningPersistence.MAX_SAMPLES + 2; i++) rows.put(good);
        var result = LearningPersistence.readDetailed(currentEnvelope().put("s", rows).toString());
        assertEquals(LearningPersistence.MAX_SAMPLES, result.data().samples().size());
        assertEquals(1, result.rejectedRows()); assertEquals(2, result.overflowRows());
        assertEquals(result.data(), LearningPersistence.read(LearningPersistence.write(result.data())));
    }

    @Test public void oversizedIdentifiersAndSignalMapsAreIsolatedByRow() throws Exception {
        JSONObject good = sampleJson();
        JSONObject longKey = new JSONObject(good.toString()).put("r", new JSONObject().put("w:" + "x".repeat(256), -60));
        JSONObject tooMany = new JSONObject();
        for (int i = 0; i <= LearningPersistence.MAX_SIGNALS; i++) tooMany.put("w:opaque-" + i, -60);
        JSONObject hugeMap = new JSONObject(good.toString()).put("r", tooMany);
        JSONObject longIdentity = new JSONObject(good.toString()); longIdentity.getJSONObject("identity").put("visitId", "x".repeat(257));
        var result = LearningPersistence.readDetailed(currentEnvelope().put("s", new JSONArray().put(longKey).put(hugeMap).put(longIdentity).put(good)).toString());
        assertEquals(3, result.rejectedRows()); assertEquals(1, result.data().samples().size());
    }

    @Test public void impossibleCountersAndNumericCoercionsNeverReplaceValidEvidence() throws Exception {
        JSONObject good = sampleJson();
        JSONObject fractionalHour = new JSONObject(good.toString()).put("h", 18.5);
        JSONObject nonfiniteTime = new JSONObject(good.toString()).put("at", "NaN");
        JSONObject root = currentEnvelope().put("s", new JSONArray().put(fractionalHour).put(nonfiniteTime).put(good))
            .put("auto", -1).put("inferred", Long.MAX_VALUE);
        var result = LearningPersistence.readDetailed(root.toString());
        assertEquals(4, result.rejectedRows()); assertEquals(1, result.data().samples().size());
        assertEquals(0, result.data().automatic()); assertEquals(0, result.data().inferred());
    }

    @Test public void structuralDamageAndFutureVersionsHaveNoEmptyReplacement() throws Exception {
        for (String encoded : List.of("", "[]", "{}{}", "{", "{\"s\":{}}", "{\"version\":3}",
                "{\"version\":1,\"version\":0}", "{\"foreignModel\":[]}", "{s:[]}", "{'s':[]}",
                "{\"s\":[],}", "{\"s\":[,]}", "{\"auto\":01}", "{\"auto\":+1}", "{\"auto\":NaN}")) rejects(encoded);
        rejects("[".repeat(LearningPersistence.MAX_JSON_DEPTH + 1) + "]".repeat(LearningPersistence.MAX_JSON_DEPTH + 1));
        rejects(" ".repeat(LearningPersistence.MAX_JSON_CHARS + 1));
        String duplicateSource = "{\"s\":[{\"identity\":{\"origin\":\"MODEL\",\"origin\":\"PASSIVE\"}}]}";
        rejects(duplicateSource);
        rejects("{}");
    }

    @Test public void invalidInMemoryStateFailsSaveBeforeAnyPartialReplacement() throws Exception {
        SmartEngine.Sample invalid = new SmartEngine.Sample("A", RADIO, 24, WALL);
        try { LearningPersistence.write(data(List.of(invalid))); fail("Invalid hour was saved"); }
        catch (JSONException expected) { }
        List<SmartEngine.Sample> tooMany = Collections.nCopies(LearningPersistence.MAX_SAMPLES + 1, sample("one", EvidenceIdentity.Origin.PASSIVE, WALL));
        try { LearningPersistence.write(data(tooMany)); fail("Excess rows were silently dropped on save"); }
        catch (JSONException expected) { }
        try { LearningPersistence.write(new Data(List.of(), List.of(), List.of(), List.of(), -1, 0)); fail("Invalid counter was saved"); }
        catch (JSONException expected) { }
    }    @Test public void presenceTimeRoundTripsSeparatelyAndMissingOrEarlierTimeIsNotMigrated() throws Exception {
        var original=sample("presence",EvidenceIdentity.Origin.ASSOCIATION,WALL);
        var updated=new SmartEngine.Sample(original.aid(),original.signals(),original.hour(),original.time(),true,false,false,original.identity(),WALL+10000);
        String encoded=LearningPersistence.write(data(List.of(updated)));
        assertEquals(updated,LearningPersistence.read(encoded).samples().get(0));
        for(boolean missing:List.of(true,false)) {
            JSONObject root=new JSONObject(encoded),row=root.getJSONArray("s").getJSONObject(0);
            if(missing) row.remove("seen"); else row.put("seen",WALL-1);
            assertTrue(LearningPersistence.readDetailed(root.toString()).data().samples().isEmpty());
        }
    }
    @Test public void currentEnvelopeDoesNotAcceptLegacySourceEvenWhenFieldsAreComplete() throws Exception {
        var valid=sample("new",EvidenceIdentity.Origin.PASSIVE,WALL);
        JSONObject root=new JSONObject(LearningPersistence.write(data(List.of(valid))));
        root.getJSONArray("s").getJSONObject(0).getJSONObject("identity").put("origin","LEGACY");
        var restored=LearningPersistence.readDetailed(root.toString());
        assertEquals(1,restored.rejectedRows());assertTrue(restored.data().samples().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> EvidenceIdentity.Origin.valueOf("LEGACY"));
    }

}
