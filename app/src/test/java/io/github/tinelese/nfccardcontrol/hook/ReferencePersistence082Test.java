package io.github.tinelese.nfccardcontrol.hook;

import io.github.tinelese.nfccardcontrol.core.DailyLearning;
import io.github.tinelese.nfccardcontrol.core.EvidenceIdentity;
import io.github.tinelese.nfccardcontrol.core.ObservationLedger;
import io.github.tinelese.nfccardcontrol.core.SceneMemory;
import io.github.tinelese.nfccardcontrol.core.SmartEngine;
import io.github.tinelese.nfccardcontrol.core.VisitTracker;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static org.junit.Assert.*;

/** Source only: reference provenance must survive restart without becoming an explicit result. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class ReferencePersistence082Test {
    private static final long WALL = 2000000000000L;
    private static final Map<String,Integer> RADIO = Map.of("w:opaque-wifi", -52, "b:opaque-ble", -61);
    private static final String REFERENCE = "reader-template-opaque";

    private static EvidenceIdentity identity(String suffix) {
        return new EvidenceIdentity("contact-" + suffix, "visit-" + suffix, "frame-" + suffix, "model-episode",
            EvidenceIdentity.Origin.READER_REFERENCE,
            Map.of("w:opaque-wifi", "wifi-scan-" + suffix, "b:opaque-ble", "ble-scan-" + suffix), REFERENCE);
    }
    private static SmartEngine.Frame frame() {
        return new SmartEngine.Frame(RADIO, Set.of(), 1000, 18,
            Map.of("w:opaque-wifi", 950L, "b:opaque-ble", 980L), Map.of("w:", 990L, "b:", 995L));
    }
    private static SmartEngine.Sample sample(String suffix, long wall) {
        return new SmartEngine.Sample("A", RADIO, 18, wall, true, false, true, identity(suffix));
    }
    private static LearningPersistence.Data data(List<SmartEngine.Sample> samples) {
        return new LearningPersistence.Data(samples, List.of(), List.of(), List.of(), 0, 0);
    }
    private static JSONObject sampleRow() throws Exception {
        return new JSONObject(LearningPersistence.write(data(List.of(sample("one", WALL)))))
            .getJSONArray("s").getJSONObject(0);
    }
    private static JSONObject copy(JSONObject row) throws JSONException { return new JSONObject(row.toString()); }
    private static void rejects(String encoded) throws Exception {
        try { LearningPersistence.read(encoded); fail("Unsupported or structurally damaged model accepted"); }
        catch (JSONException expected) { }
    }

    @Test public void referenceDependencySurvivesEveryModelContainerWithoutBecomingExplicitSuccess() throws Exception {
        var first = sample("first", WALL);
        var second = sample("second", WALL + 60000);
        var pending = new DailyLearning.Observation("A", frame(), WALL, true, identity("pending"));
        var visit = new ObservationLedger.Visit("ledger-reference", "A", frame(), WALL, false, false, identity("ledger"));
        var capsule = new SceneMemory.Entry("radio-context", "A", List.of(first, second));
        var before = new LearningPersistence.Data(List.of(first, second), List.of(), List.of(pending), List.of(visit), 0, 2,
            null, new SceneMemory.Snapshot(SceneMemory.VERSION, List.of(capsule), 0));
        String encoded = LearningPersistence.write(before);
        assertEquals(LearningPersistence.VERSION, new JSONObject(encoded).getInt("version"));
        var decoded = LearningPersistence.readDetailed(encoded);
        assertEquals(0, decoded.rejectedRows()); assertEquals(before, decoded.data());
        for (EvidenceIdentity id : List.of(decoded.data().samples().get(0).identity(), decoded.data().pending().get(0).identity(),
                decoded.data().visits().get(0).identity(), decoded.data().scenes().entries().get(0).witnesses().get(0).identity())) {
            assertEquals(REFERENCE, id.referenceId());
            assertEquals(EvidenceIdentity.Origin.READER_REFERENCE, id.origin());
            assertFalse(id.hasExplicitTarget()); assertFalse(id.supportsCalibrationLabel());
            assertEquals("visit:" + id.visitId(), id.visitKey());
        }
        assertTrue(decoded.data().samples().get(0).inferred());
        assertFalse(decoded.data().samples().get(0).directed());
        assertFalse(decoded.data().visits().get(0).trusted());
        assertEquals(4, decoded.data().samples().get(0).identity().qualityRank());
    }

    @Test public void missingReferenceIdentityOrIncompleteWirelessMeasurementsRejectOnlyThatRow() throws Exception {
        JSONObject good = sampleRow(); JSONArray rows = new JSONArray();
        List<String> faults = List.of("missing-reference", "empty-reference", "null-reference", "long-reference",
            "contact", "visit", "measurement", "missing-feature-map", "partial-feature-map", "unknown-feature", "reader-feature", "empty-signals", "invalid-level",
            "non-reference-dependency");
        for (String fault : faults) {
            JSONObject row = copy(good), id = row.getJSONObject("identity");
            switch (fault) {
                case "missing-reference" -> id.remove("referenceId");
                case "empty-reference" -> id.put("referenceId", "");
                case "null-reference" -> id.put("referenceId", JSONObject.NULL);
                case "long-reference" -> id.put("referenceId", "x".repeat(257));
                case "contact" -> id.put("contactId", "");
                case "visit" -> id.put("visitId", "");
                case "measurement" -> id.put("measurementId", "");
                case "missing-feature-map" -> id.remove("featureMeasurements");
                case "partial-feature-map" -> id.getJSONObject("featureMeasurements").remove("b:opaque-ble");
                case "unknown-feature" -> id.getJSONObject("featureMeasurements").put("b:opaque-ble", "");
                case "reader-feature" -> {
                    row.getJSONObject("r").put("r:opaque-reader", -40);
                    id.getJSONObject("featureMeasurements").put("r:opaque-reader", "hci-measurement");
                }
                case "empty-signals" -> {
                    row.put("r", new JSONObject()); id.put("featureMeasurements", new JSONObject());
                }
                case "invalid-level" -> row.getJSONObject("r").put("w:opaque-wifi", 0);
                case "non-reference-dependency" -> id.put("origin", "PASSIVE");
            }
            rows.put(row);
        }
        rows.put(good);
        var decoded = LearningPersistence.readDetailed(new JSONObject(LearningPersistence.write(data(List.of()))).put("s", rows).toString());
        assertEquals(faults.size(), decoded.rejectedRows()); assertEquals(1, decoded.data().samples().size());
        assertEquals(sample("one", WALL), decoded.data().samples().get(0));
    }

    @Test public void referenceSampleCannotBePersistedAsTrustedOrUserDirectedLabel() throws Exception {
        JSONObject good = sampleRow();
        var decoded = LearningPersistence.readDetailed(new JSONObject(LearningPersistence.write(data(List.of()))).put("s", new JSONArray()
            .put(copy(good).put("weak", false)).put(copy(good).put("directed", true)).put(good)).toString());
        assertEquals(2, decoded.rejectedRows()); assertEquals(1, decoded.data().samples().size());
        for (SmartEngine.Sample invalid : List.of(
                new SmartEngine.Sample("A", RADIO, 18, WALL, false, false, true, identity("strong")),
                new SmartEngine.Sample("A", RADIO, 18, WALL, true, true, true, identity("directed")))) {
            try { LearningPersistence.write(data(List.of(invalid))); fail("Reference was saved as an explicit label"); }
            catch (JSONException expected) { }
        }
    }

    @Test public void oneMeasuredWirelessFeatureCanRemainAnUnsettledReferenceObservation() throws Exception {
        var radio = Map.of("w:opaque-wifi", -52);
        EvidenceIdentity identity = new EvidenceIdentity("contact-one", "visit-one", "frame-one", "model-episode",
            EvidenceIdentity.Origin.READER_REFERENCE, Map.of("w:opaque-wifi", "wifi-scan-one"), REFERENCE);
        var sample = new SmartEngine.Sample("A", radio, 18, WALL, true, false, false, identity);
        var restored = LearningPersistence.read(LearningPersistence.write(data(List.of(sample)))).samples().get(0);
        assertEquals(sample, restored); assertFalse(restored.settled()); assertFalse(restored.directed());
        assertTrue(restored.inferred()); assertFalse(restored.identity().hasExplicitTarget());
        assertEquals(REFERENCE, restored.identity().referenceId());
    }

    @Test public void referenceLedgerCannotClaimATrustedTransaction() throws Exception {
        var valid = new ObservationLedger.Visit("ledger-reference", "A", frame(), WALL, false, false, identity("ledger"));
        var before = new LearningPersistence.Data(List.of(), List.of(), List.of(), List.of(valid), 0, 0);
        JSONObject root = new JSONObject(LearningPersistence.write(before));
        JSONObject row = root.getJSONArray("visits").getJSONObject(0);
        root.put("visits", new JSONArray().put(copy(row).put("recordId", "unrelated-invalid-reference").put("trusted", true)).put(row));
        var decoded = LearningPersistence.readDetailed(root.toString());
        assertEquals(1, decoded.rejectedRows()); assertEquals(List.of(valid), decoded.data().visits());
        var invalid = new ObservationLedger.Visit(valid.id(), valid.aid(), valid.frame(), valid.wall(), false, true, valid.identity());
        try { LearningPersistence.write(new LearningPersistence.Data(List.of(), List.of(), List.of(), List.of(invalid), 0, 0));
            fail("Reference was saved as a trusted transaction"); }
        catch (JSONException expected) { }
    }

    @Test public void readerReferenceIsNeverARecoverableSelectionOrigin() throws Exception {
        var state = new VisitTracker.State("visit", "contact", "episode", "A", EvidenceIdentity.Origin.MODEL,
            800, 900, WALL, RADIO, new VisitTracker.ClockStamp(1000, WALL, "boot-a"), VisitTracker.Departure.unknown());
        var before = new LearningPersistence.Data(List.of(sample("one", WALL)), List.of(), List.of(), List.of(), 0, 0, state, null);
        JSONObject root = new JSONObject(LearningPersistence.write(before));
        root.getJSONObject("tracker").put("origin", "READER_REFERENCE");
        var decoded = LearningPersistence.readDetailed(root.toString());
        assertEquals(1, decoded.rejectedRows()); assertEquals(0, decoded.trackerRejections());
        assertNull(decoded.data().tracker()); assertEquals(before.samples(), decoded.data().samples());
        var invalid = new VisitTracker.State(state.visit(), state.contact(), state.episode(), state.selectedAid(),
            EvidenceIdentity.Origin.READER_REFERENCE, state.on(), state.off(), state.wall(), state.scene(), state.clock(), state.departure());
        try { LearningPersistence.write(new LearningPersistence.Data(List.of(), List.of(), List.of(), List.of(), 0, 0, invalid, null));
            fail("Reader reference was saved as a selection origin"); }
        catch (JSONException expected) { }
    }

    @Test public void laterExplicitFeedbackPersistsWithoutTheFormerReferenceDependency() throws Exception {
        EvidenceIdentity direct = identity("corrected").withOrigin(EvidenceIdentity.Origin.MANUAL);
        assertEquals("", direct.referenceId()); assertTrue(direct.hasExplicitTarget());
        var explicit = new SmartEngine.Sample("A", RADIO, 18, WALL, false, true, true, direct);
        var restored = LearningPersistence.read(LearningPersistence.write(data(List.of(explicit)))).samples().get(0);
        assertEquals(explicit, restored); assertEquals("", restored.identity().referenceId());
        assertEquals(EvidenceIdentity.Origin.MANUAL, restored.identity().origin());
    }

    @Test public void allPriorVersionsAreRejectedWithoutInventingAReference() throws Exception {
        String current=LearningPersistence.write(data(List.of(sample("one",WALL))));
        for(int version:List.of(0,1,2)) rejects(new JSONObject(current).put("version",version).toString());
        JSONObject missing=new JSONObject(current); missing.remove("version"); rejects(missing.toString());
    }

    @Test public void futureVersionsStillFailBeforeAReplacementCanBeReturned() throws Exception {
        String supported = LearningPersistence.write(data(List.of(sample("one", WALL))));
        rejects(new JSONObject(supported).put("version", LearningPersistence.VERSION+1).toString());
        rejects(new JSONObject(supported).put("version", Long.MAX_VALUE).toString());
        rejects(new JSONObject(supported).put("version", -1).toString());
    }
}
