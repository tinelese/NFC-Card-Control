package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import io.github.tinelese.nfccardcontrol.core.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.util.*;
import static org.junit.Assert.*;

/** Source-only regressions; execution belongs to the complete feature's cloud validation. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class LearningReferenceAuthorityTest {
    private static final long WALL = 2_000_000_000_000L;
    private static final String PARENT = "reader-parent";
    private static final Map<String,Integer> RADIO = Map.of("w:office", -51, "b:entrance", -63);
    private static final Map<String,Map<String,String>> RAW = Map.of("w:office",
        Map.of("ssid", "Office Guest", "bssid", "10:20:30:40:50:60"));
    private static final List<SmartEngine.Card> CARDS = List.of(
        new SmartEngine.Card("A", "公司", true, ""), new SmartEngine.Card("B", "车辆", true, ""));

    private static SmartEngine.Frame frame(long delta) {
        return new SmartEngine.Frame(RADIO, Set.of("A"), 1000 + delta, 9,
            Map.of("w:office", 900 + delta, "b:entrance", 950 + delta));
    }
    private static EvidenceIdentity reference(String contact, String measurement) {
        return new EvidenceIdentity(contact, "visit-" + contact, measurement, "episode-" + contact,
            EvidenceIdentity.Origin.READER_REFERENCE,
            Map.of("w:office", "wifi-" + measurement, "b:entrance", "ble-" + measurement), PARENT);
    }
    private static DailyLearning.Result accept(DailyLearning daily, EvidenceIdentity identity,
                                                DailyLearning.Evidence evidence, long delta) {
        return daily.accept("A", frame(delta), evidence, WALL + delta, 1000 + delta, identity.contactId(), identity);
    }
    private static ObservationLedger.Visit archive(ObservationLedger ledger, EvidenceIdentity identity, long delta) {
        var first = ledger.record("delivery-" + identity.measurementId(), "A", frame(delta), WALL + delta,
            false, false, identity, RAW);
        ledger.captureSamples(List.of(new SmartEngine.Sample("A", RADIO, 9, WALL + delta,
            true, false, true, identity, WALL + delta + 50)));
        return ledger.find(first.recordId());
    }
    private static LearningBrowserModel.State state(ObservationLedger ledger, SmartEngine engine, DailyLearning daily, long delta) {
        return new LearningBrowserModel.State(ledger, engine, daily, CARDS, WALL + delta);
    }
    private static void allow(ObservationLedger ledger, DailyLearning daily) {
        ledger.clearReferencePermissions(); daily.clearReferencePermissions();
        ledger.allowReference("A", PARENT); daily.allowReference("A", PARENT);
    }
    private static Bundle restore(ObservationLedger ledger, SmartEngine engine, DailyLearning daily,
                                  ObservationLedger.Visit visit, long delta) {
        return LearningBrowserModel.action(state(ledger, engine, daily, delta), LearningBrowserModel.observationId(visit),
            "restore", ledger.find(visit.recordId()).revision());
    }

    @Test public void activeParentAllowsNewIndependentChildrenWithoutChangingOldWithdrawals() {
        var ledger = new ObservationLedger(); var daily = new DailyLearning();
        allow(ledger, daily);
        var oldIdentity = reference("old-contact", "old-measurement");
        var original = archive(ledger, oldIdentity, 0);
        assertEquals(1, accept(daily, oldIdentity, DailyLearning.Evidence.PROTOCOL_REFERENCE, 0).samples().size());
        ledger.revokeReference("A", PARENT, WALL + 1000); daily.revokeReference("A", PARENT);
        var withdrawn = ledger.find(original.recordId());
        assertTrue(withdrawn.referenceRevoked()); assertFalse(withdrawn.isActive());
        allow(ledger, daily);
        assertEquals(withdrawn, ledger.find(original.recordId()));
        var next = reference("new-contact", "new-measurement");
        assertTrue(ledger.allows("A", next)); assertFalse(ledger.referenceBlocked("A", next));
        var future = ledger.record("future", "A", frame(20000), WALL + 20000, false, false, next, RAW);
        var result = accept(daily, next, DailyLearning.Evidence.PROTOCOL_REFERENCE, 20000);
        assertNotNull(future); assertTrue(future.isActive()); assertNotEquals(original.recordId(), future.recordId());
        assertEquals(1, result.samples().size()); assertEquals(next, result.samples().get(0).identity());
        assertEquals(withdrawn, ledger.find(original.recordId()));
        assertEquals(1, ledger.visits.stream().filter(ObservationLedger.Visit::isActive).count());
    }

    @Test public void permissionDoesNotAdmitLateOldAcquisitionUnderAnotherDeliveryOrEvidenceType() {
        var ledger = new ObservationLedger(); var daily = new DailyLearning();
        allow(ledger, daily);
        var identity = reference("old", "measurement"); var visit = archive(ledger, identity, 0);
        accept(daily, identity, DailyLearning.Evidence.PROTOCOL_REFERENCE, 0);
        ledger.revokeReference("A", PARENT, WALL + 1000); daily.revokeReference("A", PARENT); allow(ledger, daily);
        var withdrawn = ledger.find(visit.recordId());
        for (var origin : List.of(EvidenceIdentity.Origin.READER_REFERENCE, EvidenceIdentity.Origin.MANUAL,
                EvidenceIdentity.Origin.NATIVE_RESULT)) {
            var replay = identity.withOrigin(origin);
            assertFalse(ledger.allows("A", replay));
            assertEquals(withdrawn, ledger.record("another-delivery", "A", frame(20000), WALL + 20000, false, true, replay));
            assertTrue(accept(daily, replay, DailyLearning.Evidence.PARSED_SUCCESS, 20000).samples().isEmpty());
        }
        assertTrue(accept(daily, identity, DailyLearning.Evidence.REPORTED, 21000).samples().isEmpty());
        assertTrue(daily.tentative.isEmpty()); assertEquals(1, ledger.visits.size());
        assertEquals(withdrawn, ledger.find(visit.recordId()));
    }

    @Test public void oldReferenceContactNeedsANewContactButNewExplicitTargetHasItsOwnRecord() {
        var ledger = new ObservationLedger(); var daily = new DailyLearning();
        allow(ledger, daily);
        var original = archive(ledger, reference("old-contact", "first"), 0);
        ledger.revokeReference("A", PARENT, WALL + 1000); allow(ledger, daily);
        var late = reference("old-contact", "late-scan");
        assertFalse(ledger.allows("A", late));
        assertNull(ledger.record("late", "A", frame(20000), WALL + 20000, false, false, late));
        var explicit = late.withOrigin(EvidenceIdentity.Origin.MANUAL);
        assertTrue(ledger.allows("A", explicit));
        var feedback = ledger.record("real-target-feedback", "A", frame(30000), WALL + 30000, false, false, explicit);
        assertTrue(feedback.isActive()); assertNotEquals(original.recordId(), feedback.recordId());
        assertFalse(ledger.find(original.recordId()).isActive());
    }

    @Test public void explicitChildRestoreReusesOriginalEvidenceAndLeavesSiblingWithdrawn() {
        var ledger = new ObservationLedger(); var daily = new DailyLearning();
        allow(ledger, daily);
        var engine = new SmartEngine();
        var first = archive(ledger, reference("same-contact", "first"), 0);
        var sibling = archive(ledger, reference("same-contact", "second"), 500);
        var original = first.samples().get(0);
        daily.confirm(new DailyLearning.Observation("A", first.frame(), first.wall(), true, first.identity()));
        daily.confirm(new DailyLearning.Observation("A", sibling.frame(), sibling.wall(), true, sibling.identity()));
        ledger.revokeReference("A", PARENT, WALL + 1000); daily.revokeReference("A", PARENT);
        var withdrawnSibling = ledger.find(sibling.recordId()); allow(ledger, daily);
        var result = restore(ledger, engine, daily, first, 20000);
        assertEquals("OK", result.getString("code")); assertEquals(List.of(original), engine.samples);
        var restored = ledger.find(first.recordId());
        assertTrue(restored.isActive()); assertFalse(restored.referenceRevoked()); assertTrue(restored.revision() > first.revision());
        assertEquals(first.identity(), restored.identity()); assertEquals(first.evidenceIdentity(), restored.evidenceIdentity());
        assertEquals(first.frame(), restored.frame()); assertEquals(first.wall(), restored.wall()); assertEquals(first.rawDetails(), restored.rawDetails());
        assertFalse(restored.trusted()); assertTrue(original.inferred()); assertFalse(original.directed()); assertTrue(original.settled());
        assertEquals(EvidenceIdentity.Origin.READER_REFERENCE, original.identity().origin()); assertEquals(WALL + 50, original.lastSeen());
        assertEquals(withdrawnSibling, ledger.find(sibling.recordId()));
        assertTrue(ledger.allows("A", restored.identity())); assertFalse(ledger.allows("A", sibling.identity()));
        assertTrue(daily.tentative.isEmpty()); assertTrue(daily.reconcile(WALL + 21000).isEmpty());
        var next = accept(daily, reference("new-contact", "new-measurement"), DailyLearning.Evidence.PROTOCOL_REFERENCE, 30000);
        assertEquals(2, next.samples().size()); assertTrue(next.samples().stream().allMatch(DailyLearning.Observation::settled));
        assertEquals(Set.of(first.identity().measurementId(), "new-measurement"), next.samples().stream()
            .map(sample -> sample.identity().measurementId()).collect(java.util.stream.Collectors.toSet()));
    }

    @Test public void restoredParentStillRequiresConflictReviewAgainstExistingOtherCard() {
        var ledger = new ObservationLedger(); var daily = new DailyLearning();
        allow(ledger, daily);
        var engine = new SmartEngine();
        var original = archive(ledger, reference("old", "measurement"), 0);
        ledger.revokeReference("A", PARENT, WALL + 1000); allow(ledger, daily);
        var rival = new SmartEngine.Sample("B", RADIO, 9, WALL + 2000, false, true, true,
            reference("rival", "rival-measurement").withOrigin(EvidenceIdentity.Origin.MANUAL));
        engine.samples.add(rival);
        Bundle result = restore(ledger, engine, daily, original, 20000);
        assertEquals("CONFLICT", result.getString("code")); assertEquals(List.of(rival), engine.samples);
        assertEquals("与其它卡片的现有样本高度重叠，等待复核", result.getString("message"));
        assertTrue(ledger.find(original.recordId()).referenceRevoked()); assertFalse(ledger.find(original.recordId()).isActive());
        ArrayList<Bundle> conflicts = result.getParcelableArrayList("conflicts");
        assertNotNull(conflicts); assertEquals(1, conflicts.size()); assertEquals("B", conflicts.get(0).getString("aid"));
    }

    @Test public void withdrawingParentAgainRevokesPreviouslyRestoredAndNewChildren() {
        var ledger = new ObservationLedger(); var daily = new DailyLearning();
        allow(ledger, daily);
        var engine = new SmartEngine();
        var original = archive(ledger, reference("first-contact", "first"), 0);
        ledger.revokeReference("A", PARENT, WALL + 1000); allow(ledger, daily);
        assertEquals("OK", restore(ledger, engine, daily, original, 20000).getString("code"));
        var next = archive(ledger, reference("new-contact", "next"), 30000);
        accept(daily, next.identity(), DailyLearning.Evidence.PROTOCOL_REFERENCE, 30000);
        ledger.revokeReference("A", PARENT, WALL + 40000); daily.revokeReference("A", PARENT);
        for (var visit : ledger.visits) { assertFalse(visit.isActive()); assertTrue(visit.referenceRevoked()); }
        var future = reference("future", "future");
        assertTrue(ledger.referenceBlocked("A", future)); assertFalse(ledger.allows("A", future));
        assertTrue(accept(daily, future, DailyLearning.Evidence.PROTOCOL_REFERENCE, 50000).samples().isEmpty());
        assertEquals("CONFLICT", restore(ledger, engine, daily, original, 50000).getString("code"));
    }

    @Test public void completePermissionRebuildBlocksMissingParentsAndWrongCardDoesNotGrantAccess() {
        var ledger = new ObservationLedger(); var daily = new DailyLearning();
        allow(ledger, daily);
        var original = archive(ledger, reference("old", "first"), 0); allow(ledger, daily);
        ledger.clearReferencePermissions(); daily.clearReferencePermissions();
        ledger.allowReference("B", PARENT); daily.allowReference("B", PARENT);
        ledger.allowReference("A", "other-parent"); daily.allowReference("A", "other-parent");
        var fresh = reference("new", "new");
        assertTrue(ledger.referenceBlocked("A", fresh)); assertFalse(ledger.allows("A", fresh));
        assertTrue(accept(daily, fresh, DailyLearning.Evidence.PROTOCOL_REFERENCE, 20000).samples().isEmpty());
        var unknownParent = fresh.withReaderReference("never-seen-parent");
        assertTrue(ledger.referenceBlocked("A", unknownParent));
        assertTrue(accept(daily, unknownParent, DailyLearning.Evidence.PROTOCOL_REFERENCE, 21000).samples().isEmpty());
        assertEquals(original, ledger.find(original.recordId())); // Permission refresh is not a history mutation.
        ledger.allowReference("A", PARENT); daily.allowReference("A", PARENT);
        assertTrue(ledger.allows("A", fresh));
        assertEquals(1, accept(daily, fresh, DailyLearning.Evidence.PROTOCOL_REFERENCE, 30000).samples().size());
    }

    @Test public void restartKeepsWithdrawnChildAndRequiresAuthorityToPermitFreshReference() throws Exception {
        var before = new ObservationLedger();
        before.allowReference("A", PARENT);
        var original = archive(before, reference("old", "measurement"), 0);
        before.revokeReference("A", PARENT, WALL + 1000); before.allowReference("A", PARENT);
        String encoded = LearningPersistence.write(new LearningPersistence.Data(List.of(), List.of(), List.of(), before.visits, 0, 0));
        var ledger = new ObservationLedger(); ledger.visits.addAll(LearningPersistence.read(encoded).visits());
        var daily = new DailyLearning();
        for (var visit : ledger.visits) if (!visit.isActive()) daily.revokeObservation(visit.aid(), visit.identity());
        var restoredHistory = ledger.find(original.recordId());
        assertEquals(before.find(original.recordId()), restoredHistory);
        assertTrue(ledger.referenceBlocked("A", reference("new", "new"))); // Runtime grants were not persisted.
        allow(ledger, daily);
        assertTrue(ledger.allows("A", reference("new", "new"))); assertFalse(ledger.allows("A", original.identity()));
        assertTrue(accept(daily, original.identity(), DailyLearning.Evidence.PARSED_SUCCESS, 20000).samples().isEmpty());
        assertEquals(restoredHistory, ledger.find(original.recordId()));
        assertEquals(1, accept(daily, reference("new", "new"), DailyLearning.Evidence.PROTOCOL_REFERENCE, 30000).samples().size());
    }

    @Test public void exactDailyPermissionDoesNotClearSiblingTombstoneOrCreateAnchors() {
        var daily = new DailyLearning(); var first = reference("same-contact", "first"); var sibling = reference("same-contact", "second");
        daily.revokeObservation("A", first); daily.revokeObservation("A", sibling);
        daily.allowReference("A", PARENT);
        assertTrue(accept(daily, first, DailyLearning.Evidence.PROTOCOL_REFERENCE, 10000).samples().isEmpty());
        daily.allowObservation("A", first); assertTrue(daily.tentative.isEmpty()); assertTrue(daily.reconcile(WALL + 20000).isEmpty());
        assertEquals(1, accept(daily, first, DailyLearning.Evidence.PROTOCOL_REFERENCE, 30000).samples().size());
        assertTrue(accept(daily, sibling, DailyLearning.Evidence.PARSED_SUCCESS, 31000).samples().isEmpty());
    }

    @Test public void oneParentWithdrawalNeverRemovesAnotherParentsQueuesDuringPermissionRefresh() {
        var daily = new DailyLearning();
        var revoked = new DailyLearning.Observation("A", frame(0), WALL, true, reference("old", "old"));
        var other = new DailyLearning.Observation("A", frame(500), WALL + 500, true,
            reference("other", "other").withReaderReference("other-parent"));
        daily.tentative.addAll(List.of(revoked, other));
        daily.clearReferencePermissions(); daily.revokeReference("A", PARENT);
        assertEquals(List.of(other), daily.tentative);
        daily.allowReference("A", "other-parent");
        var feedback = accept(daily, other.identity().withOrigin(EvidenceIdentity.Origin.MANUAL),
            DailyLearning.Evidence.DIRECTED_OBSERVATION, 20000);
        assertFalse(feedback.samples().isEmpty()); assertTrue(feedback.directed());
    }

    @Test public void withdrawingReferenceDoesNotTombstoneSurvivingExplicitTargetOfSameAcquisition() {
        var daily = new DailyLearning(); var reference = reference("contact", "measurement");
        accept(daily, reference, DailyLearning.Evidence.PROTOCOL_REFERENCE, 0);
        var explicit = reference.withOrigin(EvidenceIdentity.Origin.MANUAL);
        accept(daily, explicit, DailyLearning.Evidence.DIRECTED_OBSERVATION, 1000);
        daily.revokeReference("A", PARENT);
        var nativeResult = accept(daily, explicit, DailyLearning.Evidence.PARSED_SUCCESS, 20000);
        assertTrue(nativeResult.trusted()); assertEquals(1, nativeResult.samples().size());
        assertEquals(EvidenceIdentity.Origin.NATIVE_RESULT, nativeResult.samples().get(0).identity().origin());
    }

    @Test public void clearingLearningResetsPermissionsAndWithdrawalMemoryTogether() {
        var ledger = new ObservationLedger(); var daily = new DailyLearning();
        allow(ledger, daily);
        var identity = reference("contact", "measurement");
        archive(ledger, identity, 0); ledger.revokeReference("A", PARENT, WALL + 1000);
        daily.revokeObservation("A", identity); daily.revokeReference("A", PARENT);
        ledger.clearReferencePermissions(); daily.clearReferencePermissions(); ledger.clear(); daily.clear();
        assertTrue(ledger.visits.isEmpty());
        assertFalse(ledger.allows("A", identity));
        assertNull(ledger.record("before-parent", "A", frame(20000), WALL + 20000, false, false, identity));
        allow(ledger, daily);
        assertTrue(ledger.allows("A", identity));
        assertNotNull(ledger.record("new-collection", "A", frame(20000), WALL + 20000, false, false, identity));
        assertEquals(1, accept(daily, identity, DailyLearning.Evidence.PROTOCOL_REFERENCE, 20000).samples().size());
    }
}
