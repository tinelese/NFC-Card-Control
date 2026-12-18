package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Counterexamples from the 0.8.1 learning audit. Executed only by the authorized cloud test run. */
public class FastLearning082Test {
    private static final long WALL = 1800000000000L;
    private static SmartEngine.Frame frame(long elapsed) {
        return new SmartEngine.Frame(Map.of("w:site", -50), Set.of(), elapsed, 10, Map.of("w:site", elapsed));
    }
    private static EvidenceIdentity source(String contact, String visit, String measurement, String episode,
                                           EvidenceIdentity.Origin origin) {
        return new EvidenceIdentity(contact, visit, measurement, episode, origin)
            .withMeasurements(Map.of("w:site", measurement));
    }
    private static DailyLearning.Result accept(DailyLearning daily, EvidenceIdentity identity,
                                                DailyLearning.Evidence evidence, long offset) {
        return daily.accept("A", frame(1000 + offset), evidence, WALL + offset,
            1000 + offset, identity.contactId(), identity);
    }
    private static List<SmartEngine.Sample> samples(List<DailyLearning.Observation> observations) {
        List<SmartEngine.Sample> result = new ArrayList<>();
        for (var observation : observations) result.add(new SmartEngine.Sample(observation.aid(), observation.frame().signals(),
            observation.frame().hour(), observation.wall(), true, false, observation.settled(), observation.identity()));
        return result;
    }

    @Test public void nativeFeedbackFromTwoActualVisitsEscapesTheOldModelEpisode() {
        DailyLearning daily = new DailyLearning();
        var one = source("c1", "v1", "m1", "model-execution", EvidenceIdentity.Origin.MODEL);
        var two = source("c2", "v2", "m2", "model-execution", EvidenceIdentity.Origin.MODEL);
        var first = accept(daily, one, DailyLearning.Evidence.PARSED_SUCCESS, 0);
        var second = accept(daily, two, DailyLearning.Evidence.PARSED_SUCCESS, 20000);
        assertTrue(first.trusted()); assertTrue(second.trusted());
        assertEquals(1, first.samples().size()); assertEquals(1, second.samples().size());
        var rows = new ArrayList<>(first.samples()); rows.addAll(second.samples());
        assertEquals(2, DailyLearning.independent(rows).size());
        assertEquals(2, LearningMemory.independent(samples(rows)).size());
        assertEquals("model-execution", second.samples().get(0).identity().selectionEpisodeId());
    }

    @Test public void actualVisitWithExplicitTargetIsStillOneVisitAcrossRetaps() {
        var first = source("c1", "visit", "m1", "old-action", EvidenceIdentity.Origin.NATIVE_RESULT);
        var second = source("c2", "visit", "m2", "another-action", EvidenceIdentity.Origin.MANUAL);
        var observations = List.of(new DailyLearning.Observation("A", frame(1000), WALL, true, first),
            new DailyLearning.Observation("A", frame(21000), WALL + 20000, true, second));
        assertEquals(1, LearningMemory.independent(samples(observations)).size());
        assertEquals(2, LearningMemory.independentMeasurements(samples(observations)).size());
    }

    @Test public void explicitContactCanQualifyWithoutInventingAVisitOrMeasurement() {
        var explicit = source("actual-contact", "", "m", "old-action", EvidenceIdentity.Origin.MANUAL);
        assertEquals("contact:actual-contact", explicit.visitKey());
        assertTrue(explicit.supportsCalibrationLabel());
        assertEquals("", explicit.withOrigin(EvidenceIdentity.Origin.MODEL).visitKey());
        assertEquals("", source("actual-contact", "", "", "old-action", EvidenceIdentity.Origin.NATIVE_RESULT).visitKey());
    }

    @Test public void repeatedModelAndExplorationNeverSupplyTheirOwnTargetLabels() {
        DailyLearning daily = new DailyLearning();
        for (var origin : List.of(EvidenceIdentity.Origin.MODEL, EvidenceIdentity.Origin.EXPLORATION,
                EvidenceIdentity.Origin.UNATTRIBUTED)) for (int i = 0; i < 3; i++) {
            var identity = source(origin + "c" + i, origin + "v" + i, origin + "m" + i, "execution", origin);
            assertTrue(accept(daily, identity, DailyLearning.Evidence.REPORTED, i * 20000L).samples().isEmpty());
        }
        assertTrue(daily.reconcile(WALL + 60000).isEmpty());
    }

    @Test public void oneContactRetainsRealMeasurementsWithoutAddingVisits() {
        DailyLearning daily = new DailyLearning();
        var first = source("contact", "visit", "m1", "", EvidenceIdentity.Origin.PASSIVE);
        var second = source("contact", "visit", "m2", "", EvidenceIdentity.Origin.PASSIVE);
        accept(daily, first, DailyLearning.Evidence.REPORTED, 0);
        var added = accept(daily, second, DailyLearning.Evidence.REPORTED, 1000);
        assertEquals(1, added.samples().size()); assertFalse(added.samples().get(0).settled());
        assertEquals(2, daily.tentative.size()); assertEquals(1, DailyLearning.independent(daily.tentative).size());
        assertTrue(accept(daily, second, DailyLearning.Evidence.REPORTED, 2000).samples().isEmpty());
        var third = source("other-contact", "other-visit", "m3", "", EvidenceIdentity.Origin.PASSIVE);
        var promoted = accept(daily, third, DailyLearning.Evidence.REPORTED, 20000);
        assertEquals(3, promoted.samples().size());
        assertTrue(promoted.samples().stream().allMatch(DailyLearning.Observation::settled));
        assertEquals(2, LearningMemory.independent(samples(promoted.samples())).size());
        assertEquals(3, LearningMemory.independentMeasurements(samples(promoted.samples())).size());
    }

    @Test public void exactContactNativeFeedbackLabelsPriorMeasurementsButNotAnotherContact() {
        DailyLearning daily = new DailyLearning();
        var old = source("target", "v1", "old-measurement", "selection", EvidenceIdentity.Origin.EXPLORATION);
        var other = source("other", "v2", "other-measurement", "selection", EvidenceIdentity.Origin.EXPLORATION);
        accept(daily, old, DailyLearning.Evidence.REPORTED, 0);
        accept(daily, other, DailyLearning.Evidence.REPORTED, 1000);
        var feedback = source("target", "v1", "new-measurement", "selection", EvidenceIdentity.Origin.MODEL);
        var result = accept(daily, feedback, DailyLearning.Evidence.PARSED_SUCCESS, 2000);
        assertEquals(2, result.samples().size()); assertTrue(result.trusted());
        assertEquals(WALL, result.samples().get(0).wall());
        assertEquals("old-measurement", result.samples().get(0).identity().measurementFor("w:site"));
        assertTrue(result.samples().stream().allMatch(o -> o.identity().origin() == EvidenceIdentity.Origin.NATIVE_RESULT));
        assertEquals(1, LearningMemory.independent(samples(result.samples())).size());
        assertEquals(1, daily.tentative.size()); assertEquals("other", daily.tentative.get(0).identity().contactId());
        assertEquals(EvidenceIdentity.Origin.EXPLORATION, daily.tentative.get(0).identity().origin());
    }

    @Test public void exactManualFeedbackPreservesTheOriginalFrozenMeasurement() {
        DailyLearning daily = new DailyLearning();
        var old = source("target", "visit", "measurement", "selection", EvidenceIdentity.Origin.UNATTRIBUTED);
        accept(daily, old, DailyLearning.Evidence.REPORTED, 0);
        var later = new SmartEngine.Frame(Map.of("w:site", -50, "w:later", -40), Set.of(), 3000, 10);
        var result = daily.accept("A", later, DailyLearning.Evidence.DIRECTED_OBSERVATION, WALL + 2000, 3000,
            "target", old.withOrigin(EvidenceIdentity.Origin.MANUAL).withMeasurements(Map.of("w:site", "late", "w:later", "late")));
        assertTrue(result.directed()); assertFalse(result.trusted()); assertEquals(1, result.samples().size());
        var learned = result.samples().get(0);
        assertEquals(WALL, learned.wall()); assertEquals(Map.of("w:site", -50), learned.frame().signals());
        assertEquals("measurement", learned.identity().measurementFor("w:site"));
        assertEquals(EvidenceIdentity.Origin.MANUAL, learned.identity().origin());
    }

    @Test public void weakerLaterReportCannotDowngradeAnExactNativeMeasurement() {
        DailyLearning daily = new DailyLearning();
        var identity = source("target", "visit", "measurement", "selection", EvidenceIdentity.Origin.PASSIVE);
        accept(daily, identity, DailyLearning.Evidence.PARSED_SUCCESS, 0);
        var result = accept(daily, identity, DailyLearning.Evidence.REPORTED, 2000);
        assertEquals(1, result.samples().size());
        assertEquals(EvidenceIdentity.Origin.NATIVE_RESULT, result.samples().get(0).identity().origin());
        assertEquals(WALL, result.samples().get(0).wall());
    }

    @Test public void ledgerKeepsDifferentMeasurementsOfOneEventAndRejectsAQualityDowngrade() {
        ObservationLedger ledger = new ObservationLedger();
        var first = source("contact", "visit", "m1", "selection", EvidenceIdentity.Origin.NATIVE_RESULT);
        var second = source("contact", "visit", "m2", "selection", EvidenceIdentity.Origin.MODEL);
        ledger.record("event", "A", frame(1000), WALL, false, true, first);
        ledger.record("event", "A", frame(2000), WALL + 1000, true, false, second);
        ledger.record("event", "A", frame(3000), WALL + 2000, false, false, first.withOrigin(EvidenceIdentity.Origin.PASSIVE));
        assertEquals(2, ledger.visits.size());
        var original = ledger.visits.stream().filter(v -> v.identity().measurementId().equals("m1")).findFirst().orElseThrow();
        assertEquals(EvidenceIdentity.Origin.NATIVE_RESULT, original.identity().origin());
        assertTrue(original.trusted()); assertEquals(WALL, original.wall());
    }

    @Test public void ledgerFeedbackCannotCrossContactsCardsOrFeatureCutoffs() {
        ObservationLedger ledger = new ObservationLedger();
        var one = source("target", "visit", "m1", "selection", EvidenceIdentity.Origin.MODEL);
        var two = source("target", "visit", "m2", "selection", EvidenceIdentity.Origin.MODEL);
        var other = source("other", "other-visit", "m3", "selection", EvidenceIdentity.Origin.MODEL);
        var future = source("target", "visit", "future", "selection", EvidenceIdentity.Origin.MODEL);
        ledger.record("one", "A", frame(1000), WALL, true, false, one);
        ledger.record("two", "A", frame(2000), WALL + 1000, true, false, two);
        ledger.record("other", "A", frame(2000), WALL + 1000, true, false, other);
        ledger.record("wrong-card", "B", frame(2000), WALL + 1000, true, false, one);
        ledger.record("future", "A", frame(5000), WALL + 4000, true, false, future);
        assertTrue(ledger.confirmTarget("A", one, WALL + 2000).isEmpty());
        var confirmed = ledger.confirmTarget("A", two.withOrigin(EvidenceIdentity.Origin.MANUAL), WALL + 2000);
        assertEquals(2, confirmed.size()); assertEquals(WALL, confirmed.get(0).wall());
        assertEquals(1, LearningMemory.independent(samples(confirmed)).size());
        assertEquals(5, ledger.visits.stream().filter(v -> v.identity().origin() == EvidenceIdentity.Origin.MODEL).count());
        assertEquals(3, ledger.visits.stream().filter(v -> v.evidenceIdentity().origin() == EvidenceIdentity.Origin.MODEL).count());
        assertTrue(ledger.visits.stream().noneMatch(ObservationLedger.Visit::trusted));
    }

    @Test public void oneContactCannotAcquireTwoVisitVotesFromMismatchingRestoredVisitIds() {
        var first = source("contact", "v1", "m1", "episode", EvidenceIdentity.Origin.NATIVE_RESULT);
        var second = source("contact", "v2", "m2", "episode", EvidenceIdentity.Origin.NATIVE_RESULT);
        var rows = List.of(new DailyLearning.Observation("A", frame(1000), WALL, true, first),
            new DailyLearning.Observation("A", frame(2000), WALL + 1000, true, second));
        assertEquals(1, DailyLearning.independent(rows).size());
        assertEquals(1, LearningMemory.independent(samples(rows)).size());
        assertEquals(2, LearningMemory.independentMeasurements(samples(rows)).size());
    }

    private static EvidenceIdentity reference(String contact, String visit, String measurement, String reference) {
        return source(contact, visit, measurement, "model-action", EvidenceIdentity.Origin.MODEL)
            .withReaderReference(reference);
    }

    @Test public void referenceRevocationKeepsOtherReferencesCardsAndDirectTargets() {
        DailyLearning daily = new DailyLearning();
        var revoked = reference("revoked", "v1", "m1", "template-one");
        var other = reference("other", "v2", "m2", "template-two");
        daily.tentative.add(new DailyLearning.Observation("A", frame(1000), WALL, true, revoked));
        daily.tentative.add(new DailyLearning.Observation("B", frame(1000), WALL, true, revoked));
        daily.tentative.add(new DailyLearning.Observation("A", frame(2000), WALL + 1000, true, other));
        daily.tentative.add(new DailyLearning.Observation("A", frame(3000), WALL + 2000, true,
            revoked.withOrigin(EvidenceIdentity.Origin.MANUAL)));
        daily.tentative.add(new DailyLearning.Observation("A", frame(4000), WALL + 3000, true,
            revoked.withOrigin(EvidenceIdentity.Origin.NATIVE_RESULT)));
        daily.revokeReference("A", "template-one");
        assertEquals(4, daily.tentative.size());
        assertEquals(2, daily.tentative.stream().filter(o -> o.identity().hasExplicitTarget()).count());
        assertTrue(daily.tentative.stream().anyMatch(o -> o.aid().equals("B")));
        assertTrue(daily.tentative.stream().anyMatch(o -> o.identity().referenceId().equals("template-two")));
        daily.revokeReference("A", ""); daily.revokeReference(null, "template-two");
        assertEquals(4, daily.tentative.size());
    }

    @Test public void revokedAnchorAndItsLateConfirmationCannotKeepBlockingAnotherCard() {
        DailyLearning daily = new DailyLearning();
        daily.clearReferencePermissions(); daily.allowReference("B", "template-one");
        var old = reference("old", "v-old", "m-old", "template-one");
        var anchored = new DailyLearning.Observation("B", frame(1000), WALL, true, old);
        daily.confirm(anchored);
        daily.revokeReference("B", "template-one");
        daily.confirm(anchored); // A previously queued completion must not put the revoked anchor back.
        accept(daily, source("a1", "v1", "m1", "", EvidenceIdentity.Origin.PASSIVE), DailyLearning.Evidence.REPORTED, 20000);
        var result = accept(daily, source("a2", "v2", "m2", "", EvidenceIdentity.Origin.PASSIVE), DailyLearning.Evidence.REPORTED, 40000);
        assertEquals(2, result.samples().size());
        assertTrue(result.samples().stream().allMatch(DailyLearning.Observation::settled));
    }

    @Test public void revokedReferenceRejectsLateNewMeasurementsButNotActualNativeFeedback() {
        DailyLearning daily = new DailyLearning();
        daily.clearReferencePermissions(); daily.allowReference("A", "template-one");
        var old = reference("contact-one", "visit-one", "m1", "template-one");
        accept(daily, old, DailyLearning.Evidence.REPORTED, 0);
        daily.revokeReference("A", "template-one");
        var late = reference("contact-two", "visit-two", "m2", "template-one");
        assertTrue(accept(daily, late, DailyLearning.Evidence.REPORTED, 20000).samples().isEmpty());
        assertTrue(daily.tentative.isEmpty());
        var actual = accept(daily, late, DailyLearning.Evidence.PARSED_SUCCESS, 20000);
        assertTrue(actual.trusted()); assertEquals(1, actual.samples().size());
        assertEquals(EvidenceIdentity.Origin.NATIVE_RESULT, actual.samples().get(0).identity().origin());
    }

    @Test public void revokingReferenceRemovesItsThrottleForAnUnrelatedSourceInTheSameVisit() {
        DailyLearning daily = new DailyLearning();
        daily.clearReferencePermissions(); daily.allowReference("A", "template-one");
        accept(daily, reference("reference-contact", "visit", "m1", "template-one"), DailyLearning.Evidence.REPORTED, 0);
        daily.revokeReference("A", "template-one");
        var actualPassive = source("new-contact", "visit", "m2", "", EvidenceIdentity.Origin.PASSIVE);
        var result = accept(daily, actualPassive, DailyLearning.Evidence.REPORTED, 20000);
        assertEquals(1, result.samples().size());
        assertEquals(EvidenceIdentity.Origin.PASSIVE, result.samples().get(0).identity().origin());
    }

    @Test public void ledgerRevocationIsExactAndLateDifferentEventsCannotRestoreTheReference() {
        ObservationLedger ledger = new ObservationLedger();
        ledger.clearReferencePermissions(); ledger.allowReference("A", "template-one");
        ledger.allowReference("A", "template-two"); ledger.allowReference("B", "template-one");
        var old = reference("old", "v1", "m1", "template-one");
        var other = reference("other", "v2", "m2", "template-two");
        ledger.record("old", "A", frame(1000), WALL, false, false, old);
        ledger.record("other-card", "B", frame(1000), WALL, false, false, old);
        ledger.record("other-ref", "A", frame(2000), WALL + 1000, false, false, other);
        ledger.record("manual", "A", frame(3000), WALL + 2000, false, false,
            source("manual", "manual-visit", "manual-measurement", "", EvidenceIdentity.Origin.MANUAL));
        ledger.record("native", "A", frame(4000), WALL + 3000, false, true,
            source("native", "native-visit", "native-measurement", "", EvidenceIdentity.Origin.NATIVE_RESULT));
        ledger.revokeReference("A", "template-one");
        assertEquals(4, ledger.visits.stream().filter(ObservationLedger.Visit::isActive).count());
        assertEquals(ObservationLedger.State.REVOKED, ledger.visits.get(0).state());
        assertTrue(ledger.visits.get(0).referenceRevoked());
        assertEquals(5, ledger.visits.size());
        ledger.record("late", "A", frame(21000), WALL + 20000, false, false,
            reference("late-contact", "late-visit", "late-measurement", "template-one"));
        assertEquals(5, ledger.visits.size());
        assertEquals(2, ledger.visits.stream().filter(v -> v.identity().hasExplicitTarget()).count());
        ledger.revokeReference("A", ""); ledger.revokeReference(null, "template-two");
        assertEquals(5, ledger.visits.size());
    }

    @Test public void verifiedReferenceReplacementKeepsTheFrozenEventAndDoesNotAddSupport() {
        DailyLearning daily = new DailyLearning();
        daily.clearReferencePermissions(); daily.allowReference("A", "reference-x"); daily.allowReference("A", "reference-y");
        var original = reference("contact", "visit", "measurement", "reference-x");
        var first = accept(daily, original, DailyLearning.Evidence.PROTOCOL_REFERENCE, 0).samples().get(0);
        daily.confirm(new DailyLearning.Observation("A", first.frame(), first.wall(), true, first.identity()));
        var replacement = original.withReaderReference("reference-y")
            .withMeasurements(Map.of("w:site", "late-scan", "w:late", "late-scan"));
        var later = new SmartEngine.Frame(Map.of("w:site", -65, "w:late", -40), Set.of(), 21000, 10);
        var changed = daily.accept("A", later, DailyLearning.Evidence.PROTOCOL_REFERENCE,
            WALL + 20000, 21000, replacement.contactId(), replacement);
        assertEquals(1, changed.samples().size());
        var updated = changed.samples().get(0);
        assertEquals("reference-y", updated.identity().referenceId());
        assertEquals(WALL, updated.wall()); assertEquals(first.frame(), updated.frame());
        assertEquals("measurement", updated.identity().measurementId());
        assertEquals(original.featureMeasurements(), updated.identity().featureMeasurements());
        assertEquals(1, DailyLearning.independent(List.of(first, updated)).size());
        assertEquals("reference-y", DailyLearning.independent(List.of(first, updated)).get(0).identity().referenceId());
        assertEquals(1, LearningMemory.independent(samples(List.of(first, updated))).size());
        assertTrue(accept(daily, original.withReaderReference("reference-y"), DailyLearning.Evidence.PROTOCOL_REFERENCE, 30000).samples().isEmpty());
        daily.revokeReference("A", "reference-x");
        var independent = accept(daily, source("other", "other-visit", "other-measurement", "", EvidenceIdentity.Origin.PASSIVE),
            DailyLearning.Evidence.REPORTED, 40000);
        assertEquals(2, independent.samples().size());
        assertTrue(independent.samples().stream().allMatch(DailyLearning.Observation::settled));
        assertTrue(independent.samples().stream().anyMatch(o -> o.identity().referenceId().equals("reference-y")));
    }

    @Test public void revokedReplacementCannotDisplaceAnExistingValidReference() {
        DailyLearning daily = new DailyLearning();
        daily.clearReferencePermissions(); daily.allowReference("A", "reference-x");
        var original = reference("contact", "visit", "measurement", "reference-x");
        var first = accept(daily, original, DailyLearning.Evidence.PROTOCOL_REFERENCE, 0).samples().get(0);
        daily.confirm(new DailyLearning.Observation("A", first.frame(), first.wall(), true, first.identity()));
        daily.revokeReference("A", "reference-y");
        assertTrue(accept(daily, original.withReaderReference("reference-y"), DailyLearning.Evidence.PROTOCOL_REFERENCE, 20000).samples().isEmpty());
        var independent = accept(daily, source("other", "other-visit", "other-measurement", "", EvidenceIdentity.Origin.PASSIVE),
            DailyLearning.Evidence.REPORTED, 40000);
        assertEquals(2, independent.samples().size());
        assertTrue(independent.samples().stream().anyMatch(o -> o.identity().referenceId().equals("reference-x")));
        assertTrue(independent.samples().stream().noneMatch(o -> o.identity().referenceId().equals("reference-y")));
    }

    @Test public void ledgerAndMemoryKeepTheNewReferenceWithoutReplacingTheOldAcquisition() {
        ObservationLedger ledger = new ObservationLedger();
        ledger.clearReferencePermissions(); ledger.allowReference("A", "reference-x"); ledger.allowReference("A", "reference-y");
        var original = reference("contact", "visit", "measurement", "reference-x");
        var replacement = original.withReaderReference("reference-y").withMeasurements(Map.of("w:site", "late-scan"));
        ledger.record("event", "A", frame(1000), WALL, false, false, original);
        ledger.record("event", "A", frame(21000), WALL + 20000, false, false, replacement);
        assertEquals(1, ledger.visits.size());
        assertEquals("reference-x", ledger.visits.get(0).identity().referenceId());
        assertEquals("reference-y", ledger.visits.get(0).evidenceIdentity().referenceId());
        assertEquals(WALL, ledger.visits.get(0).wall());
        assertEquals(original.featureMeasurements(), ledger.visits.get(0).identity().featureMeasurements());
        ledger.revokeReference("A", "reference-x"); assertEquals(1, ledger.visits.size());
        assertTrue(ledger.visits.get(0).isActive());
        ledger.revokeReference("A", "reference-y"); assertEquals(1, ledger.visits.size());
        assertEquals(ObservationLedger.State.REVOKED, ledger.visits.get(0).state());
        assertTrue(ledger.visits.get(0).referenceRevoked());
        var rows = samples(List.of(new DailyLearning.Observation("A", frame(1000), WALL, true, original),
            new DailyLearning.Observation("A", frame(21000), WALL + 20000, true, replacement)));
        var retained = LearningMemory.independent(rows);
        assertEquals(1, retained.size()); assertEquals("reference-y", retained.get(0).identity().referenceId());
        assertEquals(WALL, retained.get(0).time());
        assertEquals(original.featureMeasurements(), retained.get(0).identity().featureMeasurements());
    }
}
