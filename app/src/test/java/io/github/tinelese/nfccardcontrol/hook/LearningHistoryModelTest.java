package io.github.tinelese.nfccardcontrol.hook;

import io.github.tinelese.nfccardcontrol.core.*;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.util.*;
import static org.junit.Assert.*;

/** History evidence and persistence contracts. Execute only in the final authorized cloud test run. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class LearningHistoryModelTest {
    private static final long WALL = 2_000_000_000_000L;
    private static final Map<String,Integer> RADIO = Map.of("w:opaque-wifi", -51, "b:opaque-ble", -64);
    private static SmartEngine.Frame frame() {
        return new SmartEngine.Frame(RADIO, Set.of("A"), 1000, 9,
            Map.of("w:opaque-wifi", 900L, "b:opaque-ble", 950L), Map.of("w:", 990L));
    }
    private static EvidenceIdentity source(String contact, EvidenceIdentity.Origin origin) {
        return new EvidenceIdentity(contact, "visit-" + contact, "measurement-" + contact, "episode-" + contact,
            origin, Map.of("w:opaque-wifi", "wifi-" + contact, "b:opaque-ble", "ble-" + contact),
            origin == EvidenceIdentity.Origin.READER_REFERENCE ? "reference-one" : "");
    }
    private static ObservationLedger.Visit record(ObservationLedger ledger, String contact, EvidenceIdentity.Origin origin, long wall) {
        return ledger.record("event-" + contact, "A", frame(), wall, origin == EvidenceIdentity.Origin.MODEL,
            origin == EvidenceIdentity.Origin.NATIVE_RESULT, source(contact, origin));
    }
    private static SmartEngine.Sample sample(ObservationLedger.Visit visit) {
        boolean trial = visit.evidenceIdentity().supportsTrialObservation();
        boolean reference = visit.evidenceIdentity().origin() == EvidenceIdentity.Origin.READER_REFERENCE;
        return new SmartEngine.Sample(visit.aid(), visit.frame().signals(), visit.frame().hour(), visit.wall(),
            trial || reference, !trial && !reference, !trial, visit.evidenceIdentity(), visit.wall() + (trial ? 500 : 0));
    }
    private static LearningPersistence.Data data(List<ObservationLedger.Visit> visits) {
        return new LearningPersistence.Data(List.of(), List.of(), List.of(), visits, 0, 0);
    }
    private static ObservationLedger restart(ObservationLedger before) throws Exception {
        ObservationLedger after = new ObservationLedger();
        after.visits.addAll(LearningPersistence.read(LearningPersistence.write(data(before.visits))).visits());
        return after;
    }

    @Test public void stateRoundTripPreservesEveryOriginalClueAndSampleFlag() throws Exception {
        ObservationLedger ledger = new ObservationLedger();
        var first = record(ledger, "one", EvidenceIdentity.Origin.ASSOCIATION, WALL);
        var captured = sample(first); ledger.captureSamples(List.of(captured));
        var ready = ledger.find(first.recordId());
        var revoked = ledger.revoke(ready.recordId(), ready.revision(), "手动撤销", WALL + 1000);
        var after = restart(ledger).find(first.recordId());
        assertEquals(revoked, after); assertEquals(first.identity(), after.identity());
        assertEquals(first.frame(), after.frame()); assertEquals(WALL, after.wall());
        assertEquals(List.of(captured), after.samples()); assertEquals(WALL + 500, after.samples().get(0).lastSeen());
        assertEquals(ObservationLedger.State.REVOKED, after.state()); assertEquals(11, LearningPersistence.VERSION);
    }

    @Test public void delayedDeliveryAndNativeFeedbackCannotReactivateWithdrawnMeasurement() throws Exception {
        ObservationLedger ledger = new ObservationLedger(); var first = record(ledger, "one", EvidenceIdentity.Origin.MODEL, WALL);
        ledger.revoke(first.recordId(), first.revision(), "手动撤销", WALL + 1000); ledger = restart(ledger);
        var later = new SmartEngine.Frame(Map.of("w:late", -30), Set.of(), 9000, 10);
        var returned = ledger.record("different-delivery-id", "A", later, WALL + 8000, false, true,
            first.identity().withOrigin(EvidenceIdentity.Origin.NATIVE_RESULT));
        assertEquals(first.recordId(), returned.recordId()); assertEquals(ObservationLedger.State.REVOKED, returned.state());
        assertEquals(first.frame(), returned.frame()); assertEquals(first.identity(), returned.identity()); assertEquals(WALL, returned.wall());
        assertFalse(ledger.allows("A", first.identity()));
        assertTrue(ledger.confirmTarget("A", first.identity().withOrigin(EvidenceIdentity.Origin.NATIVE_RESULT), WALL + 9000).isEmpty());
        assertEquals(1, ledger.visits.size());
    }

    @Test public void lawfulFeedbackKeepsOriginalIdentityAndUsesSeparateEffectiveSource() {
        ObservationLedger ledger = new ObservationLedger(); var first = record(ledger, "one", EvidenceIdentity.Origin.MODEL, WALL);
        var feedback = first.identity().withOrigin(EvidenceIdentity.Origin.MANUAL)
            .withMeasurements(Map.of("w:opaque-wifi", "later-wifi", "b:opaque-ble", "later-ble"));
        var confirmed = ledger.confirmTarget("A", feedback, WALL + 500);
        var after = ledger.find(first.recordId());
        assertEquals(first.identity(), after.identity()); assertEquals(first.frame(), after.frame()); assertEquals(WALL, after.wall());
        assertEquals(EvidenceIdentity.Origin.MANUAL, after.evidenceIdentity().origin());
        assertEquals(first.identity().featureMeasurements(), after.evidenceIdentity().featureMeasurements());
        assertEquals(after.evidenceIdentity(), confirmed.get(0).identity()); assertFalse(after.trusted());
        Collections.reverse(ledger.visits); assertEquals(first.recordId(), ledger.find(first.recordId()).recordId());
    }

    @Test public void correctionKeepsHistoryAndWithdrawnSupportDoesNotCorroborate() {
        ObservationLedger ledger = new ObservationLedger();
        var predicted = record(ledger, "prediction", EvidenceIdentity.Origin.MODEL, WALL);
        var one = record(ledger, "one", EvidenceIdentity.Origin.MANUAL, WALL + 1000);
        record(ledger, "two", EvidenceIdentity.Origin.MANUAL, WALL + 2000);
        assertEquals(1, ledger.corroborated(WALL + 3000));
        ledger.correct("A", one.frame(), WALL + 4000, one.identity());
        assertEquals(3, ledger.visits.size()); assertEquals(ObservationLedger.State.REVOKED, ledger.find(one.recordId()).state());
        assertEquals(0, ledger.corroborated(WALL + 4000)); assertTrue(ledger.find(predicted.recordId()).isActive());
    }

    @Test public void replacementTargetRetainsOriginalTargetWithStableRecordId() {
        ObservationLedger ledger = new ObservationLedger(); var first = record(ledger, "one", EvidenceIdentity.Origin.MODEL, WALL);
        var second = ledger.record(first.id(), "B", frame(), WALL + 1000, false, false, first.identity().withOrigin(EvidenceIdentity.Origin.MANUAL));
        assertEquals(2, ledger.visits.size()); assertEquals(ObservationLedger.State.REVOKED, ledger.find(first.recordId()).state());
        assertTrue(second.isActive()); assertNotEquals(first.recordId(), second.recordId());
        assertEquals(first.frame(), ledger.find(first.recordId()).frame());
    }

    @Test public void referenceWithdrawalSurvivesAConflictAndRestart() throws Exception {
        ObservationLedger ledger = new ObservationLedger();
        assertNull(record(ledger, "one", EvidenceIdentity.Origin.READER_REFERENCE, WALL));
        ledger.clearReferencePermissions(); ledger.allowReference("A", "reference-one");
        var first = record(ledger, "one", EvidenceIdentity.Origin.READER_REFERENCE, WALL); assertNotNull(first);
        ledger.captureSamples(List.of(sample(first))); ledger.revokeReference("A", "reference-one", WALL + 1000);
        var revoked = ledger.find(first.recordId());
        var pending = ledger.restore(revoked.recordId(), revoked.revision(), "", WALL + 2000);
        assertEquals(ObservationLedger.State.CONFLICT, pending.state()); assertTrue(pending.referenceRevoked());
        ledger = restart(ledger); var restored = ledger.find(first.recordId());
        assertEquals(ObservationLedger.State.CONFLICT, ledger.restore(restored.recordId(), restored.revision(), "", WALL + 3000).state());
        assertNull(record(ledger, "later-contact", EvidenceIdentity.Origin.READER_REFERENCE, WALL + 4000));
        assertNotNull(record(ledger, "manual", EvidenceIdentity.Origin.MANUAL, WALL + 4000));
        assertEquals(2, ledger.visits.size());
    }

    @Test public void manualRestoreUsesOriginalTrialWithoutCreatingNativeSuccessOrFreshPresence() {
        ObservationLedger ledger = new ObservationLedger(); var first = record(ledger, "one", EvidenceIdentity.Origin.ASSOCIATION, WALL);
        var original = sample(first); ledger.captureSamples(List.of(original)); first = ledger.find(first.recordId());
        var revoked = ledger.revoke(first.recordId(), first.revision(), "手动撤销", WALL + 1000);
        var restored = ledger.restore(first.recordId(), revoked.revision(), "", WALL + 5000);
        assertTrue(restored.isActive()); assertEquals(List.of(original), restored.samples()); assertEquals(first.identity(), restored.identity());
        assertFalse(restored.trusted()); assertFalse(MemoryPolicy.calibrationTarget(restored.samples().get(0)));
        assertFalse(restored.samples().get(0).settled()); assertEquals(WALL + 500, restored.samples().get(0).lastSeen());
        assertNull(ledger.restore(restored.recordId(), restored.revision(), "", WALL + 6000));
    }

    @Test public void conflictAndStaleRevisionNeverOverwriteOtherRecordsOrTrainingSnapshots() {
        ObservationLedger ledger = new ObservationLedger(); var first = record(ledger, "one", EvidenceIdentity.Origin.MANUAL, WALL);
        var other = record(ledger, "other", EvidenceIdentity.Origin.MANUAL, WALL + 1000);
        ledger.captureSamples(List.of(sample(first))); var captured = ledger.find(first.recordId());
        assertNull(ledger.revoke(first.recordId(), first.revision(), "过期页面", WALL + 2000));
        var revoked = ledger.revoke(first.recordId(), captured.revision(), "手动撤销", WALL + 2000);
        var pending = ledger.restore(first.recordId(), revoked.revision(), "同一现场已有卡 B 的有效记录", WALL + 3000);
        assertEquals(ObservationLedger.State.CONFLICT, pending.state()); assertEquals(captured.samples(), pending.samples());
        assertEquals(other, ledger.find(other.recordId())); assertFalse(ledger.allows("A", first.identity()));
        assertNull(ledger.restore(first.recordId(), revoked.revision(), "", WALL + 4000));
    }

    @Test public void inactiveRecordsCannotCaptureNewEvidenceAndSnapshotKeepsBestExistingSource() {
        ObservationLedger ledger = new ObservationLedger(); var first = record(ledger, "one", EvidenceIdentity.Origin.MANUAL, WALL);
        var original = sample(first); ledger.captureSamples(List.of(original)); first = ledger.find(first.recordId());
        var lower = new SmartEngine.Sample("A", RADIO, 9, WALL, true, false, false,
            first.identity().withOrigin(EvidenceIdentity.Origin.PASSIVE));
        ledger.captureSamples(List.of(lower)); assertEquals(List.of(original), ledger.find(first.recordId()).samples());
        var revoked = ledger.revoke(first.recordId(), first.revision(), "手动撤销", WALL + 1000);
        var forged = new SmartEngine.Sample("A", RADIO, 9, WALL + 1000, false, true, true,
            first.identity().withOrigin(EvidenceIdentity.Origin.NATIVE_RESULT));
        ledger.captureSamples(List.of(forged)); assertEquals(revoked, ledger.find(first.recordId()));
    }

    @Test public void snapshotMustMatchOriginalContactMeasurementAndSamplingWall() {
        ObservationLedger ledger = new ObservationLedger(); var first = record(ledger, "one", EvidenceIdentity.Origin.MANUAL, WALL);
        var wrongContact = new SmartEngine.Sample("A", RADIO, 9, WALL, false, true, true, source("other", EvidenceIdentity.Origin.MANUAL));
        var wrongTime = new SmartEngine.Sample("A", RADIO, 9, WALL + 1, false, true, true, first.identity());
        ledger.captureSamples(List.of(wrongContact, wrongTime)); assertTrue(ledger.find(first.recordId()).samples().isEmpty());
    }

    @Test public void aliasMaintenanceKeepsOriginalCluesAndOnlyRemapsReusableSnapshot() {
        ObservationLedger ledger = new ObservationLedger(); var first = record(ledger, "one", EvidenceIdentity.Origin.MANUAL, WALL);
        ledger.captureSamples(List.of(sample(first))); ledger.remapSignals(Map.of("b:opaque-ble", "b:opaque-canonical"));
        var after = ledger.find(first.recordId()); assertEquals(first.frame(), after.frame()); assertEquals(first.identity(), after.identity());
        assertEquals(first.recordId(), after.recordId()); assertEquals(WALL, after.samples().get(0).time());
        assertTrue(after.samples().get(0).signals().containsKey("b:opaque-canonical"));
        assertEquals("ble-one", after.samples().get(0).identity().measurementFor("b:opaque-canonical"));
    }

    @Test public void historyIsBoundedByOriginalTimeAndCapacityEvenAcrossRestoreAndClockRollback() {
        ObservationLedger ledger = new ObservationLedger(); var first = record(ledger, "one", EvidenceIdentity.Origin.MANUAL, WALL);
        var revoked = ledger.revoke(first.recordId(), first.revision(), "手动撤销", WALL + 1000);
        ledger.restore(first.recordId(), revoked.revision(), "", WALL + ObservationLedger.HISTORY_MS - 1);
        ledger.trim(WALL + ObservationLedger.HISTORY_MS + 1); assertTrue(ledger.visits.isEmpty());
        for (int i = 0; i < ObservationLedger.MAX_VISITS + 20; i++)
            record(ledger, "bounded-" + i, EvidenceIdentity.Origin.MODEL, WALL - i);
        assertEquals(ObservationLedger.MAX_VISITS, ledger.visits.size()); ledger.clear(); assertTrue(ledger.visits.isEmpty());
    }

    @Test public void activeOriginalSamplesOutliveThirtyDaysAndOldWithdrawalsKeepABoundedUndoWindow() {
        ObservationLedger ledger = new ObservationLedger(); var first = record(ledger, "long-lived", EvidenceIdentity.Origin.MANUAL, WALL);
        var original = sample(first); ledger.captureSamples(List.of(original));
        long later = WALL + 3 * ObservationLedger.HISTORY_MS;
        ledger.trim(later); var retained = ledger.find(first.recordId());
        assertNotNull(retained); assertEquals(List.of(original), retained.samples()); assertEquals(WALL, retained.wall());
        var revoked = ledger.revoke(retained.recordId(), retained.revision(), "手动撤销长期关联", later);
        ledger.trim(later + 1); assertEquals(revoked, ledger.find(first.recordId()));
        ledger.trim(later + ObservationLedger.HISTORY_MS + 1); assertNull(ledger.find(first.recordId()));
    }

    @Test public void newManualAcquisitionCanStandAloneWhileRevokedReferenceRecordStaysBlocked() {
        ObservationLedger ledger = new ObservationLedger();
        assertNull(record(ledger, "one", EvidenceIdentity.Origin.READER_REFERENCE, WALL));
        ledger.clearReferencePermissions(); ledger.allowReference("A", "reference-one");
        var first = record(ledger, "one", EvidenceIdentity.Origin.READER_REFERENCE, WALL); assertNotNull(first);
        ledger.revokeReference("A", "reference-one", WALL + 1000); var revoked = ledger.find(first.recordId());
        assertEquals(ObservationLedger.State.CONFLICT, ledger.restore(revoked.recordId(), revoked.revision(), "", WALL + 2000).state());
        assertFalse(ledger.record("late", "A", frame(), WALL + 3000, false, false,
            first.identity().withOrigin(EvidenceIdentity.Origin.MANUAL)).isActive());
        var actualNew = record(ledger, "new-manual-contact", EvidenceIdentity.Origin.MANUAL, WALL + 4000);
        assertTrue(actualNew.isActive()); assertNotEquals(first.recordId(), actualNew.recordId());
        assertTrue(ledger.find(first.recordId()).referenceRevoked());
        assertEquals(EvidenceIdentity.Origin.READER_REFERENCE, ledger.find(first.recordId()).evidenceIdentity().origin());
    }

    @Test public void versionSixIsRejectedWithoutMigrationAndEveryHistoryFieldIsRequired() throws Exception {
        ObservationLedger ledger = new ObservationLedger(); record(ledger, "one", EvidenceIdentity.Origin.MANUAL, WALL);
        JSONObject current = new JSONObject(LearningPersistence.write(data(ledger.visits)));
        try { LearningPersistence.read(new JSONObject(current.toString()).put("version", 6).toString()); fail("Old model accepted"); }
        catch (JSONException expected) { }
        for (String field : List.of("recordId", "state", "reason", "changedAt", "revision", "evidenceIdentity", "samples", "referenceRevoked", "rawDetails")) {
            JSONObject damaged = new JSONObject(current.toString()); damaged.getJSONArray("visits").getJSONObject(0).remove(field);
            var read = LearningPersistence.readDetailed(damaged.toString());
            assertEquals(field, 1, read.rejectedRows()); assertTrue(field, read.data().visits().isEmpty());
        }
    }

    @Test public void ambiguousDuplicateRecordIdsAreRejectedAndCannotSilentlyPickAState() throws Exception {
        ObservationLedger ledger = new ObservationLedger(); var first = record(ledger, "one", EvidenceIdentity.Origin.MANUAL, WALL);
        JSONObject current = new JSONObject(LearningPersistence.write(data(ledger.visits)));
        JSONObject active = current.getJSONArray("visits").getJSONObject(0);
        JSONObject revoked = new JSONObject(active.toString()).put("state", "REVOKED").put("reason", "撤销").put("revision", 1);
        var read = LearningPersistence.readDetailed(current.put("visits", new JSONArray().put(active).put(revoked)).toString());
        assertEquals(2, read.rejectedRows()); assertTrue(read.data().visits().isEmpty());
        try { LearningPersistence.write(data(List.of(first, first))); fail("Duplicate history saved"); }
        catch (JSONException expected) { }
    }
}
