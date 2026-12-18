package io.github.tinelese.nfccardcontrol.hook;

import io.github.tinelese.nfccardcontrol.core.*;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.util.*;
import static org.junit.Assert.*;

/** Complete endpoint provenance and withdrawal coverage; source only until final cloud validation. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class LearningTripProvenanceTest {
    private static final long WALL = 2_000_000_000_000L;
    private static final Map<String,Integer> RADIO = Map.of("w:opaque-wifi", -50, "b:opaque-ble", -60);
    private static final List<SmartEngine.Card> CARDS = List.of(new SmartEngine.Card("A", "A", true, ""), new SmartEngine.Card("B", "B", true, ""));
    private static EvidenceIdentity identity(String contact, String measurement, EvidenceIdentity.Origin origin) {
        return new EvidenceIdentity(contact, "visit-" + contact, measurement, "episode-" + contact, origin,
            Map.of("w:opaque-wifi", "wifi-" + measurement, "b:opaque-ble", "ble-" + measurement),
            origin == EvidenceIdentity.Origin.READER_REFERENCE ? "reference" : "");
    }
    private static SmartEngine.Frame frame() { return new SmartEngine.Frame(RADIO, Set.of(), 1000, 9); }
    private static SmartEngine.Sample sample(String aid, String contact, String measurement, EvidenceIdentity.Origin origin) {
        boolean reference = origin == EvidenceIdentity.Origin.READER_REFERENCE;
        return new SmartEngine.Sample(aid, RADIO, 9, WALL, reference, !reference, true, identity(contact, measurement, origin));
    }
    private static SmartEngine.Trip trip(String from, String to, EvidenceIdentity source, EvidenceIdentity target) {
        return new SmartEngine.Trip(from, to, RADIO, WALL, 5000, false,
            source.contactId(), source.measurementId(), target.contactId(), target.measurementId());
    }
    private static LearningPersistence.Data data(List<SmartEngine.Trip> trips) {
        return new LearningPersistence.Data(List.of(), trips, List.of(), List.of(), 0, 0);
    }

    @Test public void currentFormatRoundTripsBothOriginalEndpointIdentities() throws Exception {
        var source = identity("original-from", "original-from-measurement", EvidenceIdentity.Origin.MANUAL);
        var target = identity("original-to", "original-to-measurement", EvidenceIdentity.Origin.NATIVE_RESULT);
        var trip = trip("A", "B", source, target); assertTrue(trip.hasProvenance());
        assertEquals(data(List.of(trip)), LearningPersistence.read(LearningPersistence.write(data(List.of(trip)))));
        JSONObject encoded = new JSONObject(LearningPersistence.write(data(List.of(trip)))).getJSONArray("t").getJSONObject(0);
        assertEquals(source.contactId(), encoded.getString("fromContact")); assertEquals(source.measurementId(), encoded.getString("fromMeasurement"));
        assertEquals(target.contactId(), encoded.getString("targetContact")); assertEquals(target.measurementId(), encoded.getString("targetMeasurement"));
    }

    @Test public void missingBlankOrLegacyEndpointFieldsAreRejectedWithoutClockInference() throws Exception {
        var trip = trip("A", "B", identity("from", "from-m", EvidenceIdentity.Origin.MANUAL), identity("to", "to-m", EvidenceIdentity.Origin.MANUAL));
        String encoded = LearningPersistence.write(data(List.of(trip)));
        for (String field : List.of("fromContact", "fromMeasurement", "targetContact", "targetMeasurement")) {
            for (boolean missing : List.of(false, true)) {
                JSONObject root = new JSONObject(encoded); JSONObject row = root.getJSONArray("t").getJSONObject(0);
                if (missing) row.remove(field); else row.put(field, "");
                var result = LearningPersistence.readDetailed(root.toString());
                assertEquals(field, 1, result.rejectedRows()); assertTrue(field, result.data().trips().isEmpty());
            }
        }
        JSONObject old = new JSONObject(encoded); JSONObject row = old.getJSONArray("t").getJSONObject(0);
        row.remove("fromContact"); row.remove("fromMeasurement"); row.remove("targetMeasurement");
        assertTrue(LearningPersistence.read(old.toString()).trips().isEmpty());
    }

    @Test public void transitionRequiresTwoRealIndependentEndpointsAndPreservesThemAcrossAliasChanges() {
        SmartEngine engine = new SmartEngine();
        var source = identity("from", "from-m", EvidenceIdentity.Origin.MANUAL);
        var target = identity("to", "to-m", EvidenceIdentity.Origin.NATIVE_RESULT);
        for (EvidenceIdentity invalid : List.of(EvidenceIdentity.unknown(), source.withOrigin(EvidenceIdentity.Origin.MODEL),
                identity("ref", "ref-m", EvidenceIdentity.Origin.READER_REFERENCE)))
            engine.transition("A", "B", frame(), WALL, 5000, false, invalid, target);
        engine.transition("A", "B", frame(), WALL, 5000, false, source, identity("from", "another-measurement", EvidenceIdentity.Origin.MANUAL));
        assertTrue(engine.trips.isEmpty());
        engine.transition("A", "B", frame(), WALL, 5000, false, source, target);
        assertEquals(List.of(trip("A", "B", source, target)), engine.trips);
        engine.remapSignals(Map.of("b:opaque-ble", "b:opaque-canonical"));
        var retained = engine.trips.get(0); assertEquals(source.contactId(), retained.fromContact()); assertEquals(source.measurementId(), retained.fromMeasurement());
        assertEquals(target.contactId(), retained.targetContact()); assertEquals(target.measurementId(), retained.targetMeasurement());
        assertEquals(WALL, retained.time()); assertTrue(retained.signals().containsKey("b:opaque-canonical"));
    }

    @Test public void incompleteInMemoryTripsAffectNeitherTimingNorTheSequenceFeature() {
        SmartEngine engine = new SmartEngine();
        engine.samples.add(sample("B", "b1", "b1-m", EvidenceIdentity.Origin.PASSIVE));
        engine.samples.add(sample("B", "b2", "b2-m", EvidenceIdentity.Origin.PASSIVE));
        for (int i = 0; i < 3; i++) engine.trips.add(new SmartEngine.Trip("A", "B", RADIO, WALL, 5000, false, "", "", "target-" + i, "target-m-" + i));
        assertEquals(0, engine.nextObservationDelay("A", WALL + 1000));
        var invalid = engine.evaluate(CARDS, frame(), "A", "A", 5000, Map.of(), WALL + 1000, 1000);
        var candidate = invalid.candidates().stream().filter(row -> row.aid().equals("B")).findFirst().orElseThrow();
        assertEquals(0, candidate.features().knownMask() & 16);
        engine.trips.clear();
        for (int i = 0; i < 3; i++) engine.trips.add(trip("A", "B", identity("from-" + i, "from-m-" + i, EvidenceIdentity.Origin.MANUAL),
            identity("to-" + i, "to-m-" + i, EvidenceIdentity.Origin.MANUAL)));
        assertTrue(engine.nextObservationDelay("A", WALL + 1000) > 0);
        var valid = engine.evaluate(CARDS, frame(), "A", "A", 5000, Map.of(), WALL + 1000, 1000);
        assertEquals(16, valid.candidates().stream().filter(row -> row.aid().equals("B")).findFirst().orElseThrow().features().knownMask() & 16);
    }

    @Test public void incompleteOrSingleContactTripCannotBeSavedAsCurrentEvidence() throws Exception {
        for (var invalid : List.of(new SmartEngine.Trip("A", "B", RADIO, WALL, 5000, false, "", "", "target", "target-m"),
                new SmartEngine.Trip("A", "B", RADIO, WALL, 5000, false, "same", "m1", "same", "m2"))) {
            assertFalse(invalid.hasProvenance());
            try { LearningPersistence.write(data(List.of(invalid))); fail("Incomplete trip was persisted"); }
            catch (JSONException expected) { }
        }
    }

    @Test public void contactCorrectionRetractsBothEndpointRolesAndKeepsUnrelatedContactRelations() {
        SmartEngine engine = new SmartEngine(); var source = sample("A", "corrected", "one", EvidenceIdentity.Origin.MANUAL);
        var sibling = sample("A", "corrected", "two", EvidenceIdentity.Origin.MANUAL);
        var other = sample("A", "unrelated", "other", EvidenceIdentity.Origin.MANUAL);
        var b = identity("b", "b-m", EvidenceIdentity.Origin.MANUAL); engine.samples.addAll(List.of(source, sibling, other));
        engine.trips.addAll(List.of(trip("A", "B", source.identity(), b), trip("B", "A", b, sibling.identity()), trip("A", "B", other.identity(), b)));
        var retained = engine.trips.get(2); engine.correctRecent("A", frame(), WALL + 1000, source.identity());
        assertEquals(List.of(other), engine.samples); assertEquals(List.of(retained), engine.trips);
    }

    @Test public void referenceWithdrawalRetractsRelationsFromWitnessesWhoseRawRowsWereEvicted() {
        SmartEngine engine = new SmartEngine(); var reference = sample("A", "reference-contact", "ref-m", EvidenceIdentity.Origin.READER_REFERENCE);
        var survivor = sample("A", "survivor", "survivor-m", EvidenceIdentity.Origin.MANUAL);
        var b = identity("b", "b-m", EvidenceIdentity.Origin.MANUAL);
        assertTrue(engine.sceneMemory.restore(new SceneMemory.Snapshot(SceneMemory.VERSION,
            List.of(new SceneMemory.Entry("scene", "A", List.of(reference, survivor))), 0)));
        engine.trips.addAll(List.of(trip("A", "B", reference.identity(), b), trip("B", "A", b, reference.identity()), trip("A", "B", survivor.identity(), b)));
        var retained = engine.trips.get(2); engine.revokeReference("A", "reference");
        assertEquals(List.of(retained), engine.trips); assertTrue(engine.samples.contains(survivor));
    }
}
