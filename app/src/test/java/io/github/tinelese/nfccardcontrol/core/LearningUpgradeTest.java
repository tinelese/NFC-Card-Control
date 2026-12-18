package io.github.tinelese.nfccardcontrol.core;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

/** Event identity, retention and conflict contracts. Execution is deferred to the authorized cloud run. */
public class LearningUpgradeTest {
    @Test public void unrelatedAliasesKeepOnlySignalClocksAndPreserveMissingMeasurementSemantics() {
        var aliases = Map.of("b:other", "b:alias");
        var mutable = new HashMap<>(Map.of("w:one", -50, "w:two", -60));
        var signals = MemoryPolicy.remapSignals(mutable, aliases);
        mutable.clear();
        assertEquals(2, signals.size());
        var frame = new SmartEngine.Frame(signals, Set.of(), 1000, 9, Map.of("w:one", 870L, "w:orphan", 920L));
        assertEquals(Map.of("w:one", 870L), MemoryPolicy.remapFrame(frame, aliases).observed());
        var identity = new EvidenceIdentity("c", "v", "m", "e", EvidenceIdentity.Origin.PASSIVE, Map.of("w:one", "1"));
        assertEquals(Map.of("w:one", "1", "w:two", ""), MemoryPolicy.remapIdentity(identity, frame, aliases).featureMeasurements());
        var complete = new SmartEngine.Frame(signals, Set.of(), 1000, 9, Map.of("w:one", 870L));
        assertEquals(complete, MemoryPolicy.remapFrame(complete, aliases));
    }
    private static final long WALL = 1800000000000L;
    private static final long DAY = 86400000L;
    private static SmartEngine.Frame frame(long elapsed) {
        return new SmartEngine.Frame(Map.of("w:one", -50, "w:two", -60), Set.of(), elapsed, 9);
    }
    private static EvidenceIdentity identity(String contact, String visit, String measurement, String episode,
                                             EvidenceIdentity.Origin source) {
        return new EvidenceIdentity(contact, visit, measurement, episode, source);
    }
    private static EvidenceIdentity passive(String suffix) {
        return identity("contact-" + suffix, "visit-" + suffix, "scan-" + suffix, "", EvidenceIdentity.Origin.PASSIVE);
    }
    private static DailyLearning.Result report(DailyLearning daily, EvidenceIdentity identity, long offset) {
        SmartEngine.Frame frame = frame(1000 + offset);
        EvidenceIdentity measured = identity.featureMeasurements().isEmpty() && !identity.measurementId().isEmpty()
            ? EvidenceFixtures.measured(identity, frame.signals()) : identity;
        return daily.accept("A", frame, DailyLearning.Evidence.REPORTED,
            WALL + offset, 1000 + offset, identity.contactId(), measured);
    }
    private static SmartEngine.Frame measuredFrame(long elapsed) {
        SmartEngine.Frame raw = frame(elapsed);
        return new SmartEngine.Frame(raw.signals(), raw.near(), elapsed, raw.hour(),
            Map.of("w:one", elapsed, "w:two", elapsed));
    }
    private static DailyLearning.Result measuredReport(DailyLearning daily, EvidenceIdentity identity, long offset) {
        SmartEngine.Frame frame = measuredFrame(1000 + offset);
        return daily.accept("A", frame, DailyLearning.Evidence.REPORTED, WALL + offset, frame.elapsed(),
            identity.contactId(), EvidenceFixtures.measured(identity, frame.signals()));
    }
    private static SmartEngine.Sample sample(long wall, boolean inferred, boolean settled, EvidenceIdentity identity) {
        Map<String,Integer> signals = frame(1000).signals();
        EvidenceIdentity measured = identity.featureMeasurements().isEmpty() && !identity.measurementId().isEmpty()
            ? EvidenceFixtures.measured(identity, signals) : identity;
        return new SmartEngine.Sample("A", signals, 9, wall, inferred, false, settled, measured);
    }

    @Test public void establishedSceneSurvivesYearWhileWeakAgeOnlyExpiresEligibility() {
        var known = sample(WALL, true, true, passive("known"));
        var weak = sample(WALL, true, false, passive("weak"));
        assertTrue(MemoryPolicy.retain(known, WALL + 365 * DAY));
        assertTrue(MemoryPolicy.usable(known, WALL + 365 * DAY));
        assertEquals(MemoryPolicy.State.DORMANT, MemoryPolicy.state(known, WALL + 365 * DAY));
        assertTrue(MemoryPolicy.retain(weak, WALL + 8 * DAY));
        assertFalse(MemoryPolicy.usable(weak, WALL + 8 * DAY));
    }

    @Test public void backwardsWallKeepsRowsButCannotUseFutureSupport() {
        DailyLearning daily = new DailyLearning();
        measuredReport(daily, passive("future"), 3600000);
        var result = measuredReport(daily, passive("now"), 0);
        assertEquals(2, daily.tentative.size());
        assertFalse(result.samples().get(0).settled());
        assertTrue(daily.reconcile(WALL).isEmpty());
        var future = sample(WALL + 3600000, false, true, passive("future"));
        assertTrue(MemoryPolicy.retain(future, WALL));
        assertFalse(MemoryPolicy.usable(future, WALL));
        assertEquals(MemoryPolicy.State.DORMANT, MemoryPolicy.state(future, WALL));
    }

    @Test public void sameSelectionEpisodeCannotSupplyTwoVisits() {
        DailyLearning daily = new DailyLearning();
        var first = identity("c1", "v1", "m1", "selection", EvidenceIdentity.Origin.PASSIVE);
        var second = identity("c2", "v2", "m2", "selection", EvidenceIdentity.Origin.PASSIVE);
        report(daily, first, 0);
        assertTrue(report(daily, second, 20000).samples().isEmpty());
        assertEquals(1, daily.tentative.size());
        var independent = report(daily, passive("independent"), 40000);
        assertEquals(2, independent.samples().size());
        assertTrue(independent.samples().stream().allMatch(DailyLearning.Observation::settled));
    }

    @Test public void reusingOneMeasurementDoesNotEstablishRadioStability() {
        DailyLearning daily = new DailyLearning();
        measuredReport(daily, identity("c1", "v1", "cached", "", EvidenceIdentity.Origin.PASSIVE), 0);
        var second = measuredReport(daily, identity("c2", "v2", "cached", "", EvidenceIdentity.Origin.PASSIVE), 20000);
        assertEquals(1, second.samples().size());
        assertFalse(second.samples().get(0).settled());
        var fresh = measuredReport(daily, passive("fresh"), 40000);
        assertEquals(2, fresh.samples().size());
    }

    @Test public void distinctExplicitVisitsDoNotDependOnTenSecondWallHeuristic() {
        DailyLearning daily = new DailyLearning();
        report(daily, passive("one"), 0);
        var second = report(daily, passive("two"), 1000);
        assertEquals(2, second.samples().size());
        assertTrue(second.samples().stream().allMatch(DailyLearning.Observation::settled));
    }

    @Test public void missingMeasurementIdentityDoesNotFallBackToWallClock() {
        DailyLearning daily = new DailyLearning();
        for (int i = 0; i < 4; i++) {
            var source = identity("c" + i, "v" + i, "", "", EvidenceIdentity.Origin.PASSIVE);
            var result = report(daily, source, i * 20000L);
            assertTrue(source.featureMeasurements().isEmpty());
            assertTrue(result.samples().stream().allMatch(o -> o.identity().featureMeasurements().isEmpty()));
            assertTrue(result.samples().stream().noneMatch(DailyLearning.Observation::settled));
        }
        assertTrue(daily.reconcile(WALL + 80000).isEmpty());
    }

    @Test public void aggregateMeasurementWithoutFeatureAcquisitionsCannotEstablishRadioStability() {
        DailyLearning daily = new DailyLearning();
        for (int i = 0; i < 3; i++) {
            var source = passive("aggregate-only-" + i);
            var current = frame(1000 + i * 20000L);
            var result = daily.accept("A", current, DailyLearning.Evidence.REPORTED,
                WALL + i * 20000L, current.elapsed(), source.contactId(), source);
            assertTrue(source.featureMeasurements().isEmpty());
            assertTrue(result.samples().stream().allMatch(o -> o.identity().featureMeasurements().isEmpty()));
            assertTrue(result.samples().stream().noneMatch(DailyLearning.Observation::settled));
        }
        assertEquals(3, daily.tentative.size());
        assertTrue(daily.reconcile(WALL + 60000).isEmpty());
    }

    @Test public void predictedUnknownIsRetainedOnlyAsAnObservation() {
        DailyLearning daily = new DailyLearning(); ObservationLedger ledger = new ObservationLedger();
        var source = identity("c", "v", "m", "prediction", EvidenceIdentity.Origin.MODEL);
        assertTrue(report(daily, source, 0).samples().isEmpty());
        assertTrue(daily.tentative.isEmpty());
        ledger.record("event", "A", frame(1000), WALL, true, false, source);
        assertEquals(1, ledger.visits.size());
        assertEquals(0, ledger.corroborated(WALL));
    }

    @Test public void explicitNativeResultUpgradesSourceWithoutLosingIdentity() {
        DailyLearning daily = new DailyLearning();
        var source = EvidenceFixtures.measured(identity("c", "v", "m", "prediction", EvidenceIdentity.Origin.MODEL), frame(1000).signals());
        var result = daily.accept("A", frame(1000), DailyLearning.Evidence.PARSED_SUCCESS, WALL, 1000, "c", source);
        assertTrue(result.trusted()); assertEquals(1, result.samples().size());
        assertEquals(EvidenceIdentity.Origin.NATIVE_RESULT, result.samples().get(0).identity().origin());
        assertEquals("v", result.samples().get(0).identity().visitId());
        assertEquals(source.featureMeasurements(), result.samples().get(0).identity().featureMeasurements());
    }

    @Test public void automaticExplorationIsNotAnExplicitManualChoice() {
        DailyLearning daily = new DailyLearning();
        var source = identity("c", "v", "m", "exploration", EvidenceIdentity.Origin.EXPLORATION);
        var result = daily.accept("A", frame(1000), DailyLearning.Evidence.DIRECTED_OBSERVATION, WALL, 1000, "c", source);
        assertFalse(result.trusted()); assertFalse(result.directed());
        assertTrue(result.samples().isEmpty());
        assertEquals(1, daily.tentative.size());
        assertFalse(daily.tentative.get(0).settled());
    }

    @Test public void establishedOtherCardRemainsAConflictAfterPromotion() {
        DailyLearning daily = new DailyLearning();
        daily.accept("B", frame(1000), DailyLearning.Evidence.PARSED_SUCCESS, WALL, 1000, "b", EvidenceFixtures.measured(passive("b"), frame(1000).signals()));
        report(daily, passive("a1"), 20000);
        var result = report(daily, passive("a2"), 40000);
        assertTrue(result.samples().stream().noneMatch(DailyLearning.Observation::settled));
        assertTrue(daily.reconcile(WALL + 50000).isEmpty());
    }

    @Test public void distinctReaderContextAllowsTwoCardsAtTheSameRadioPlace() {
        DailyLearning daily = new DailyLearning();
        var b = new SmartEngine.Frame(Map.of("w:one", -50, "r:b", -40), Set.of(), 1000, 9);
        daily.accept("B", b, DailyLearning.Evidence.PARSED_SUCCESS, WALL, 1000, "b", EvidenceFixtures.measured(passive("b"), b.signals()));
        var a1 = new SmartEngine.Frame(Map.of("w:one", -50, "r:a", -40), Set.of(), 21000, 9);
        var a2 = new SmartEngine.Frame(a1.signals(), Set.of(), 41000, 9);
        daily.accept("A", a1, DailyLearning.Evidence.REPORTED, WALL + 20000, 21000, "a1", EvidenceFixtures.measured(passive("a1"), a1.signals()));
        var result = daily.accept("A", a2, DailyLearning.Evidence.REPORTED, WALL + 40000, 41000, "a2", EvidenceFixtures.measured(passive("a2"), a2.signals()));
        assertEquals(2, result.samples().size());
        assertTrue(result.samples().stream().allMatch(DailyLearning.Observation::settled));
    }

    @Test public void correctionWithdrawsSameSceneTrialsButPreservesAnotherScene() {
        DailyLearning daily = new DailyLearning();
        var first = identity("first", "v1", "cached", "", EvidenceIdentity.Origin.PASSIVE);
        var second = identity("second", "v2", "cached", "", EvidenceIdentity.Origin.PASSIVE);
        report(daily, first, 0); report(daily, second, 20000);
        var otherFrame = new SmartEngine.Frame(Map.of("w:elsewhere", -50), Set.of(), 31000, 9);
        var other = EvidenceFixtures.measured(passive("other"), otherFrame.signals());
        daily.accept("A", otherFrame, DailyLearning.Evidence.REPORTED, WALL + 30000, 31000, "other", other);
        assertEquals(3, daily.tentative.size());
        daily.correctRecent("A", frame(41000), WALL + 40000, second);
        assertEquals(1, daily.tentative.size());
        assertEquals(other, daily.tentative.get(0).identity());
    }

    @Test public void visitSupportAndMeasurementSupportHaveDifferentCounts() {
        var first = sample(WALL, false, true, identity("c1", "v1", "cached", "", EvidenceIdentity.Origin.MANUAL));
        var second = sample(WALL + 20000, false, true, identity("c2", "v2", "cached", "", EvidenceIdentity.Origin.MANUAL));
        assertEquals(2,LearningMemory.independent(List.of(first, second)).size());
        assertEquals(1, LearningMemory.independentMeasurements(List.of(first, second)).size());
    }

    @Test public void ledgerCorroborationUsesOrderedIndependentVisitsWithoutPromotingLabels() {
        ObservationLedger ledger = new ObservationLedger();
        var predicted = EvidenceFixtures.measured(identity("p", "pv", "pm", "pe", EvidenceIdentity.Origin.MODEL), frame(1000).signals());
        ledger.record("p", "A", frame(1000), WALL, true, false, predicted);
        ledger.record("later", "A", frame(41000), WALL + 40000, false, false, EvidenceFixtures.measured(passive("later"), frame(41000).signals()));
        ledger.record("earlier", "A", frame(21000), WALL + 20000, false, false, EvidenceFixtures.measured(passive("earlier"), frame(21000).signals()));
        assertEquals(3, ledger.visits.size());
        assertEquals(1, ledger.corroborated(WALL + 50000));
        assertEquals(0, ledger.corroborated(WALL + 8 * DAY));
    }

    @Test public void unattributedSourceCannotBecomeMatureEvidenceByRepetition() {
        var first = sample(WALL, false, true, EvidenceIdentity.unknown());
        var second = sample(WALL + 20000, false, true, EvidenceIdentity.unknown());
        assertTrue(LearningMemory.independent(List.of(first, second)).isEmpty());
        var counts = MemoryPolicy.counts(List.of(first, second), WALL + 40000);
        assertEquals(0, counts.active()); assertEquals(2, counts.weak());
        assertFalse(MemoryPolicy.usable(first,WALL+40000));
    }

    @Test public void countersDistinguishDormantKnowledgeFromExpiredWeakRows() {
        var rows = List.of(sample(WALL, false, true, passive("active")),
            sample(WALL - 90 * DAY, true, true, passive("dormant")),
            sample(WALL - DAY, true, false, passive("weak")),
            sample(WALL - 8 * DAY, true, false, passive("expired")));
        var counts = MemoryPolicy.counts(rows, WALL);
        assertEquals(1, counts.active()); assertEquals(1, counts.dormant());
        assertEquals(1, counts.weak()); assertEquals(1, counts.expired());
    }

    @Test public void invalidOrRegionOnlyRowsCannotBecomeUsableLongTermKnowledge() {
        var invalid = new SmartEngine.Sample("A", Map.of("w:missing", 0), 9, WALL, false, false, true, passive("bad"));
        var region = new SmartEngine.Sample("A", Map.of("t:region", -90), 9, WALL, false, false, true, passive("region"));
        assertFalse(MemoryPolicy.usable(invalid, WALL)); assertFalse(MemoryPolicy.retain(invalid, WALL));
        assertFalse(MemoryPolicy.usable(region, WALL));
        assertEquals(MemoryPolicy.State.EXPIRED, MemoryPolicy.state(invalid, WALL));
    }

    @Test public void repeatedExplorationCannotPromoteOrCalibrateItself() {
        DailyLearning daily = new DailyLearning();
        for (int i = 0; i < 4; i++) {
            var source = identity("c" + i, "v" + i, "m" + i, "e" + i, EvidenceIdentity.Origin.EXPLORATION);
            assertTrue(report(daily, source, i * 20000L).samples().isEmpty());
            assertTrue(source.allowsObservation()); assertFalse(source.supportsMatureSupport());
            assertFalse(source.supportsCalibrationLabel());
            assertFalse(MemoryPolicy.established(sample(WALL, false, true, source)));
        }
        assertEquals(4, daily.tentative.size()); assertTrue(daily.reconcile(WALL + 90000).isEmpty());
        report(daily, passive("independent-one"), 100000);
        var independent = report(daily, passive("independent-two"), 120000);
        assertEquals(2, independent.samples().size());
        assertTrue(independent.samples().stream().allMatch(o -> o.identity().origin() == EvidenceIdentity.Origin.PASSIVE));
    }

    @Test public void passiveCannotAcquireManualPrivilegeBySelectingDirectedEnum() {
        DailyLearning daily = new DailyLearning();
        var absent = daily.accept("A", frame(1000), DailyLearning.Evidence.DIRECTED_OBSERVATION,
            WALL, 1000, "missing", passive("missing"));
        assertTrue("Directed enum cannot fabricate per-feature acquisition clocks", absent.samples().isEmpty());
        var measured = measuredFrame(1000);
        var result = daily.accept("A", measured, DailyLearning.Evidence.DIRECTED_OBSERVATION,
            WALL, 1000, "c", EvidenceFixtures.measured(passive("one"), measured.signals()));
        assertFalse(result.directed()); assertFalse(result.trusted());
        assertEquals(1, result.samples().size()); assertFalse(result.samples().get(0).settled());
        assertFalse(passive("one").supportsCalibrationLabel());
    }

    @Test public void sameVisitChoosesLaterNativeQualityWithoutCreatingAnotherVisit() {
        var weak = sample(WALL, true, true, identity("early", "visit", "m1", "", EvidenceIdentity.Origin.PASSIVE));
        var nativeResult = sample(WALL + 20000, false, true, identity("later", "visit", "m2", "", EvidenceIdentity.Origin.NATIVE_RESULT));
        var representatives = LearningMemory.independent(List.of(weak, nativeResult));
        assertEquals(1, representatives.size()); assertEquals(EvidenceIdentity.Origin.NATIVE_RESULT, representatives.get(0).identity().origin());
        assertEquals(WALL + 20000, representatives.get(0).time());
        assertEquals(2, LearningMemory.independentMeasurements(List.of(weak, nativeResult)).size());
        var observations = DailyLearning.independent(List.of(new DailyLearning.Observation("A", frame(1000), WALL, true, weak.identity()),
            new DailyLearning.Observation("A", frame(21000), WALL + 20000, true, nativeResult.identity())));
        assertEquals(1, observations.size()); assertEquals(EvidenceIdentity.Origin.NATIVE_RESULT, observations.get(0).identity().origin());
    }

    @Test public void sameMeasurementLabelUpgradeKeepsOriginalFrozenFeatureCutoff() {
        DailyLearning daily = new DailyLearning(); var source = identity("c", "v", "m", "", EvidenceIdentity.Origin.PASSIVE)
            .withMeasurements(Map.of("w:one", "wifi-old", "w:two", "wifi-old"));
        report(daily, source, 0);
        var later = new SmartEngine.Frame(Map.of("w:one", -50, "w:two", -60, "w:late", -40), Set.of(), 21000, 9);
        var result = daily.accept("A", later, DailyLearning.Evidence.PARSED_SUCCESS, WALL + 20000, 21000, "c",
            source.withMeasurements(Map.of("w:one", "wifi-late", "w:two", "wifi-late", "w:late", "wifi-late")));
        assertTrue(result.trusted()); assertEquals(WALL, result.samples().get(0).wall());
        assertFalse(result.samples().get(0).frame().signals().containsKey("w:late"));
        assertEquals(EvidenceIdentity.Origin.NATIVE_RESULT, result.samples().get(0).identity().origin());
        assertEquals("wifi-old", result.samples().get(0).identity().measurementFor("w:one"));
        assertEquals("", result.samples().get(0).identity().measurementFor("w:late"));
    }

    @Test public void sameVisitManualUpgradeIsNotBlockedByEarlierPassiveClockEntry() {
        DailyLearning daily = new DailyLearning(); var passive = identity("early", "visit", "m1", "", EvidenceIdentity.Origin.PASSIVE);
        report(daily, passive, 0);
        var manual = EvidenceFixtures.measured(identity("later", "visit", "m2", "", EvidenceIdentity.Origin.MANUAL), frame(21000).signals());
        var result = daily.accept("A", frame(21000), DailyLearning.Evidence.DIRECTED_OBSERVATION, WALL + 20000, 21000, "later", manual);
        assertTrue(result.directed()); assertEquals(1, result.samples().size());
        assertEquals(EvidenceIdentity.Origin.MANUAL, result.samples().get(0).identity().origin());
    }

    @Test public void aliasMigrationPreservesFramesTimesVotesAndLaterAnchors() {
        DailyLearning daily = new DailyLearning(); ObservationLedger ledger = new ObservationLedger();
        var old = new SmartEngine.Frame(Map.of("b:mac", -55, "b:stable", -60, "w:one", -50), Set.of(), 1000, 9,
            Map.of("b:mac", 900L, "b:stable", 800L, "w:one", 1000L));
        var source = EvidenceFixtures.measured(passive("one"), old.signals()); daily.accept("A", old, DailyLearning.Evidence.PARSED_SUCCESS, WALL, 1000, "one", source);
        ledger.record("event", "A", old, WALL, false, true, source);
        daily.remapSignals(Map.of("b:mac", "b:stable")); ledger.remapSignals(Map.of("b:mac", "b:stable"));
        assertEquals(1, ledger.visits.size()); var preserved = ledger.visits.get(0);
        assertEquals(WALL, preserved.wall()); assertEquals(source, preserved.identity());
        assertEquals(old, preserved.frame());
        assertEquals(3, preserved.frame().signals().size()); assertEquals(Integer.valueOf(-60), preserved.frame().signals().get("b:stable"));
        assertEquals(Long.valueOf(800), preserved.frame().observed().get("b:stable"));
        var later = new SmartEngine.Frame(Map.of("b:stable", -55, "w:one", -50), Set.of(), 21000, 9);
        var result = daily.accept("A", later, DailyLearning.Evidence.REPORTED, WALL + 20000, 21000, "two", EvidenceFixtures.measured(passive("two"), later.signals()));
        assertEquals(2, result.samples().size()); assertEquals(WALL, result.samples().get(0).wall());
        assertEquals(2, result.samples().get(0).frame().signals().size());
        assertEquals(Integer.valueOf(-55), result.samples().get(0).frame().signals().get("b:stable"));
        assertEquals(Long.valueOf(900), result.samples().get(0).frame().observed().get("b:stable"));
    }

    @Test public void aliasRemappingPreservesCompletedScanModalitiesAndOriginalCutoffs() {
        var complete = Map.of("w:", 900L, "b:", 850L);
        var old = new SmartEngine.Frame(Map.of("b:mac", -55, "w:one", -50), Set.of(), 1000, 9,
            Map.of("b:mac", 850L, "w:one", 900L), complete);
        var remapped = MemoryPolicy.remapFrame(old, Map.of("b:mac", "b:stable"));
        assertEquals(complete, remapped.completeScans());
        assertEquals(1000, remapped.elapsed());
        assertEquals(Long.valueOf(850), remapped.observed().get("b:stable"));
        assertFalse(remapped.signals().containsKey("b:mac"));
    }

    @Test public void futureWeakRowsStayPendingAndDoNotIncreaseLearnedCounters() {
        var weak = sample(WALL + DAY, true, false, passive("future-weak"));
        var predicted = sample(WALL + DAY, false, true,
            identity("c", "v", "m", "episode", EvidenceIdentity.Origin.MODEL));
        var mature = sample(WALL + DAY, false, true, passive("future-mature"));
        assertEquals(MemoryPolicy.State.WEAK, MemoryPolicy.state(weak, WALL));
        assertFalse(MemoryPolicy.usable(weak, WALL)); assertTrue(MemoryPolicy.retain(weak, WALL));
        var counts = MemoryPolicy.counts(List.of(weak, predicted, mature), WALL);
        assertEquals(1, counts.active() + counts.dormant());
        assertEquals(2, counts.weak()); assertEquals(0, counts.expired());
    }

    @Test public void eightDayWallJumpDoesNotEraseWeakHistoryAndCorrectionRestoresEligibility() {
        DailyLearning daily = new DailyLearning(); ObservationLedger ledger = new ObservationLedger(); SmartEngine engine = new SmartEngine();
        var original = measuredReport(daily, passive("old"), 0).samples().get(0);
        engine.learn("A", original.frame(), original.wall(), true, false, false, original.identity());
        ledger.record("old", "A", original.frame(), WALL, false, false, original.identity());
        long jumped = WALL + 8 * DAY;
        assertTrue(daily.reconcile(jumped).isEmpty()); assertEquals(0, daily.activePending(jumped));
        assertEquals(1, daily.tentative.size()); assertFalse(MemoryPolicy.usable(engine.samples.get(0), jumped));
        var other = new SmartEngine.Frame(Map.of("w:else-one", -50, "w:else-two", -60), Set.of(), 21000, 9, Map.of("w:else-one", 21000L, "w:else-two", 21000L));
        var duringJump = EvidenceFixtures.measured(passive("during-jump"), other.signals());
        engine.learn("B", other, jumped, true, false, false, duringJump);
        daily.accept("B", other, DailyLearning.Evidence.REPORTED, jumped, 21000, "during-jump", duringJump);
        ledger.record("during-jump", "B", other, jumped, false, false, duringJump);
        assertEquals(2, engine.samples.size()); assertEquals(2, daily.tentative.size()); assertEquals(2, ledger.visits.size());
        assertEquals(1, daily.activePending(jumped));
        long corrected = WALL + 40000;
        var preserved = engine.samples.stream().filter(s -> s.aid().equals("A")).findFirst().orElseThrow();
        assertTrue(MemoryPolicy.usable(preserved, corrected)); assertEquals(WALL, preserved.time());
        assertEquals(1, daily.activePending(corrected));
        var result = measuredReport(daily, passive("after-correction"), 40000);
        assertEquals(2, result.samples().size()); assertEquals(WALL, result.samples().get(0).wall());
        assertTrue(result.samples().stream().allMatch(o -> o.aid().equals("A")));
        var future = engine.samples.stream().filter(s -> s.aid().equals("B")).findFirst().orElseThrow();
        assertFalse(MemoryPolicy.usable(future, corrected)); assertEquals(MemoryPolicy.State.WEAK, MemoryPolicy.state(future, corrected));
    }

    @Test public void capacityPressureReclaimsExpiredWeakRowsBeforeCurrentOrMatureEvidence() {
        var mature = sample(WALL - 365 * DAY, false, true, passive("mature"));
        var expired = sample(WALL - 8 * DAY, true, false, passive("expired"));
        var current = sample(WALL, true, false,
            identity("c", "v", "m", "episode", EvidenceIdentity.Origin.EXPLORATION));
        assertSame(expired, LearningMemory.victim(List.of(mature, expired, current), WALL));
        List<SmartEngine.Sample> rows = new ArrayList<>(); rows.add(mature); rows.add(expired);
        for (int i = 0; i < 25; i++) rows.add(sample(WALL + i, true, false, passive("current" + i)));
        LearningMemory.trim(rows, WALL + 100);
        assertEquals(24, rows.size()); assertTrue(rows.contains(mature)); assertFalse(rows.contains(expired));
    }

    @Test public void ledgerExpiryOnlyAffectsEligibilityUntilCapacityNeedsReclamation() {
        ObservationLedger ledger = new ObservationLedger();
        ledger.record("old", "A", frame(1000), WALL, true, false, passive("old"));
        ledger.record("new", "B", frame(2000), WALL + 8 * DAY, false, false, passive("new"));
        assertEquals(2, ledger.visits.size()); assertEquals(0, ledger.corroborated(WALL + 8 * DAY));
        for (int i = 0; i < 119; i++) ledger.record("new" + i, "B", frame(3000 + i), WALL + 8 * DAY + i,
            false, false, passive("new" + i));
        assertEquals(120, ledger.visits.size()); assertTrue(ledger.visits.stream().noneMatch(v -> v.id().equals("old")));
    }

    @Test public void newRfAndBleBatchesDoNotCreateANewWifiMeasurement() {
        DailyLearning daily = new DailyLearning();
        Map<String,Integer> signals = Map.of("w:one", -50, "w:two", -60, "b:beacon", -55, "r:reader", -40);
        var first = identity("c1", "v1", "wifi1-ble1-rf1", "", EvidenceIdentity.Origin.PASSIVE)
            .withMeasurements(Map.of("w:one", "wifi-cache-1", "w:two", "wifi-cache-1", "b:beacon", "ble-1", "r:reader", "rf-1"));
        var second = identity("c2", "v2", "wifi1-ble2-rf2", "", EvidenceIdentity.Origin.PASSIVE)
            .withMeasurements(Map.of("w:one", "wifi-cache-1", "w:two", "wifi-cache-1", "b:beacon", "ble-2", "r:reader", "rf-2"));
        daily.accept("A", new SmartEngine.Frame(signals, Set.of(), 1000, 9), DailyLearning.Evidence.REPORTED, WALL, 1000, "c1", first);
        var result = daily.accept("A", new SmartEngine.Frame(signals, Set.of(), 21000, 9), DailyLearning.Evidence.REPORTED,
            WALL + 20000, 21000, "c2", second);
        assertEquals(2, result.samples().size()); // Two real contacts can retain usage/protocol evidence.
        assertEquals(1, result.samples().stream().map(o -> o.identity().measurementFor("w:one")).distinct().count());
        assertEquals(1, result.samples().stream().map(o -> o.identity().measurementFor("w:two")).distinct().count());
        assertEquals(2, result.samples().stream().map(o -> o.identity().measurementFor("b:beacon")).distinct().count());
        assertEquals(2, result.samples().stream().map(o -> o.identity().measurementFor("r:reader")).distinct().count());
    }

    @Test public void partialFeatureMapNeverBorrowsAggregateMeasurementForMissingWifi() {
        var explicit = identity("c", "v", "aggregate-new-rf", "", EvidenceIdentity.Origin.PASSIVE)
            .withMeasurements(Map.of("b:beacon", "ble-one"));
        assertEquals("", explicit.measurementFor("w:cached"));
        assertEquals("ble-one", explicit.measurementFor("b:beacon"));
        assertEquals(explicit.featureMeasurements(), explicit.withOrigin(EvidenceIdentity.Origin.NATIVE_RESULT).featureMeasurements());
        var compatible = identity("old", "visit", "uniform-old-measurement", "", EvidenceIdentity.Origin.PASSIVE);
        assertEquals("", compatible.measurementFor("w:cached"));
    }

    @Test public void aliasMigrationPreservesLedgerAcquisitionAndAlignsReusableEvidence() {
        DailyLearning daily = new DailyLearning(); ObservationLedger ledger = new ObservationLedger();
        var frame = new SmartEngine.Frame(Map.of("b:mac", -55, "b:stable", -60, "w:one", -50), Set.of(), 1000, 9,
            Map.of("b:mac", 900L, "b:stable", 800L, "w:one", 1000L), Map.of("b:", 900L));
        var original = passive("old").withMeasurements(Map.of("b:mac", "ble-at-900", "b:stable", "ble-at-800", "w:one", "wifi-at-1000"));
        daily.accept("A", frame, DailyLearning.Evidence.PARSED_SUCCESS, WALL, 1000, "old", original);
        ledger.record("old", "A", frame, WALL, false, true, original);
        ledger.captureSamples(List.of(new SmartEngine.Sample("A", frame.signals(), frame.hour(), WALL, false, false, true, original)));
        daily.remapSignals(Map.of("b:mac", "b:stable")); ledger.remapSignals(Map.of("b:mac", "b:stable"));
        var row = ledger.visits.get(0);
        assertEquals(1, ledger.visits.size()); assertEquals(WALL, row.wall());
        assertEquals(frame, row.frame()); assertEquals(original, row.identity());
        assertEquals("ble-at-800", row.identity().measurementFor("b:stable"));
        assertEquals("ble-at-900", row.identity().measurementFor("b:mac"));
        assertEquals("wifi-at-1000", row.identity().measurementFor("w:one"));
        // A sample has no per-feature clocks: a collision keeps the existing canonical
        // feature, while DailyLearning below can choose the later acquisition from its frame.
        assertEquals(Integer.valueOf(-60), row.samples().get(0).signals().get("b:stable"));
        assertEquals("ble-at-800", row.samples().get(0).identity().measurementFor("b:stable"));
        assertEquals(WALL, row.samples().get(0).time());
        assertFalse(row.samples().get(0).signals().containsKey("b:mac"));
        var next = passive("next").withMeasurements(Map.of("b:stable", "ble-at-21000", "w:one", "wifi-at-21000"));
        var result = daily.accept("A", new SmartEngine.Frame(Map.of("b:stable", -55, "w:one", -50), Set.of(), 21000, 9),
            DailyLearning.Evidence.REPORTED, WALL + 20000, 21000, "next", next);
        assertEquals(2, result.samples().size());
        assertEquals("ble-at-900", result.samples().get(0).identity().measurementFor("b:stable"));
    }

    @Test public void unattributedCardChangesStayObservableButCannotPromoteOrCalibrate() {
        DailyLearning daily = new DailyLearning();
        assertEquals(EvidenceIdentity.Origin.UNATTRIBUTED, new EvidenceIdentity("c", "v", "m", "", null).origin());
        for (int i = 0; i < 3; i++) {
            var source = identity("c" + i, "v" + i, "m" + i, "unknown" + i, EvidenceIdentity.Origin.UNATTRIBUTED);
            assertTrue(report(daily, source, i * 20000L).samples().isEmpty());
            assertTrue(source.allowsObservation()); assertFalse(source.supportsMatureSupport());
            assertFalse(source.supportsCalibrationLabel());
        }
        assertEquals(3, daily.tentative.size()); assertTrue(daily.reconcile(WALL + 60000).isEmpty());
    }
}
