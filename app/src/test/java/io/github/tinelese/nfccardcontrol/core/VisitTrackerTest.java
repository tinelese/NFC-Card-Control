package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Causal source survives RF regrouping; only observed departure or explicit target evidence releases it. */
public class VisitTrackerTest {
    private static final long WALL = 1800000000000L;
    private static SmartEngine.Frame scene(String prefix, long elapsed) {
        return new SmartEngine.Frame(Map.of("w:" + prefix + "1", -50, "w:" + prefix + "2", -60), Set.of(), elapsed, 9);
    }
    private static void observe(VisitTracker tracker, SmartEngine.Frame frame, String acquisition, long elapsed, long wall) {
        Map<String,Long> times = new HashMap<>(); Map<String,String> ids = new HashMap<>();
        for (String key : frame.signals().keySet()) {
            times.put(key, frame.observed().getOrDefault(key, frame.elapsed())); ids.put(key, acquisition + ":" + key);
        }
        tracker.observe(new SmartEngine.Frame(frame.signals(), frame.near(), frame.elapsed(), frame.hour(), times), ids, elapsed, wall);
    }
    private static SmartEngine.Frame single(String key, long at) {
        return new SmartEngine.Frame(Map.of(key, -50), Set.of(), at, 9, Map.of(key, at));
    }
    private static VisitTracker sparseSelected(EvidenceIdentity.Origin origin) {
        VisitTracker tracker = new VisitTracker("boot-one");
        tracker.begin("first", "card", single("w:A", 1000), Map.of("w:A", "a1"), 1000, 1000, WALL + 1000, false);
        tracker.selected("card", "selected", origin, 1100, WALL + 1100);
        tracker.off(2000, WALL + 2000);
        return tracker;
    }
    private static void awayTwice(VisitTracker tracker) {
        tracker.observe(single("w:B", 3000), Map.of("w:B", "b1"), 3000, WALL + 3000);
        tracker.observe(single("w:B", 4000), Map.of("w:B", "b2"), 4000, WALL + 4000);
    }
    private static void returnToA(VisitTracker tracker, long at) {
        tracker.begin("return-" + at, "card", single("w:A", at), Map.of("w:A", "a" + at), at, at, WALL + at, false);
    }
    private static VisitTracker selected(EvidenceIdentity.Origin origin) {
        VisitTracker tracker = new VisitTracker("boot-one");
        tracker.begin("c1", "A", scene("home", 1000), 1000, WALL + 1000, false);
        tracker.selected("A", "execution", origin, 1000, WALL + 1000);
        return tracker;
    }

    @Test public void thirteenSecondAndLongerRetapsDoNotLaunderModelOrigin() {
        VisitTracker tracker = selected(EvidenceIdentity.Origin.MODEL); String first = tracker.visitId();
        tracker.off(2000, WALL + 2000);
        tracker.begin("c2", "A", scene("home", 15001), 15001, WALL + 15001, false);
        assertNotEquals(first, tracker.visitId()); assertEquals(EvidenceIdentity.Origin.MODEL, tracker.origin());
        tracker.off(16000, WALL + 16000);
        tracker.begin("c3", "A", scene("home", 47001), 47001, WALL + 47001, false);
        assertEquals(EvidenceIdentity.Origin.MODEL, tracker.origin());
        assertEquals("execution", tracker.identity("new-scan", null).selectionEpisodeId());
    }

    @Test public void explorationAlsoSurvivesRepeatedStaticContacts() {
        VisitTracker tracker = selected(EvidenceIdentity.Origin.EXPLORATION);
        tracker.off(2000, WALL + 2000);
        tracker.begin("c2", "A", scene("home", 20000), 20000, WALL + 20000, false);
        assertEquals(EvidenceIdentity.Origin.EXPLORATION, tracker.origin());
        assertFalse(tracker.identity("new-scan", null).supportsMatureSupport());
    }

    @Test public void cleanPassiveColdStartStillProducesDistinctNaturalVisits() {
        VisitTracker tracker = new VisitTracker("boot-one");
        tracker.begin("c1", "A", scene("home", 1000), 1000, WALL + 1000, false);
        var first = tracker.identity("m1", null); tracker.off(2000, WALL + 2000);
        tracker.begin("c2", "A", scene("home", 16000), 16000, WALL + 16000, false);
        var second = tracker.identity("m2", null);
        assertEquals(EvidenceIdentity.Origin.PASSIVE, second.origin());
        assertTrue(first.supportsMatureSupport()); assertTrue(second.supportsMatureSupport());
        assertNotEquals(first.visitKey(), second.visitKey());
    }

    @Test public void twoFreshWifiDepartureMeasurementsAllowNaturalReturnWithoutReaderIds() {
        VisitTracker tracker = selected(EvidenceIdentity.Origin.MODEL); tracker.off(2000, WALL + 2000);
        observe(tracker, scene("away", 4000), "away-scan-one", 4000, WALL + 4000);
        observe(tracker, scene("away", 5000), "away-scan-two", 5000, WALL + 5000);
        assertTrue(tracker.snapshot().departure().confirmed());
        tracker.begin("returned", "A", scene("home", 6000), 6000, WALL + 6000, false);
        assertEquals(EvidenceIdentity.Origin.PASSIVE, tracker.origin());
        assertEquals("", tracker.identity("home-scan", null).selectionEpisodeId());
    }

    @Test public void stableBleDepartureCanEndAnEpisodeWithoutWifiOrReaderIds() {
        VisitTracker tracker = new VisitTracker("boot-one");
        var home = new SmartEngine.Frame(Map.of("b:home1", -50, "b:home2", -60), Set.of(), 1000, 9);
        tracker.begin("home", "A", home, 1000, WALL + 1000, false);
        tracker.selected("A", "execution", EvidenceIdentity.Origin.EXPLORATION, 1000, WALL + 1000);
        tracker.off(2000, WALL + 2000);
        for (long at : new long[]{4000, 5000}) observe(tracker,
            new SmartEngine.Frame(Map.of("b:away1", -50, "b:away2", -60), Set.of(), at, 9), "scan" + at, at, WALL + at);
        tracker.begin("returned", "A", new SmartEngine.Frame(home.signals(), Set.of(), 6000, 9), 6000, WALL + 6000, false);
        assertEquals(EvidenceIdentity.Origin.PASSIVE, tracker.origin());
    }

    @Test public void MissingOrSingleRadioAndChangedReaderIdDoNotProveDeparture() {
        VisitTracker tracker = selected(EvidenceIdentity.Origin.MODEL); tracker.off(2000, WALL + 2000);
        observe(tracker, new SmartEngine.Frame(Map.of(), Set.of(), 4000, 9), "missing", 4000, WALL + 4000);
        observe(tracker, new SmartEngine.Frame(Map.of("w:passing", -50), Set.of(), 5000, 9), "single", 5000, WALL + 5000);
        var readerOnly = new SmartEngine.Frame(Map.of("r:new", -40), Set.of(), 6000, 9);
        observe(tracker, readerOnly, "reader", 6000, WALL + 6000);
        tracker.begin("same", "A", scene("home", 20000), 20000, WALL + 20000, false);
        assertEquals(EvidenceIdentity.Origin.MODEL, tracker.origin());
    }

    @Test public void replayingOneDepartureScanDoesNotConfirmMovement() {
        VisitTracker tracker = selected(EvidenceIdentity.Origin.MODEL); tracker.off(2000, WALL + 2000);
        observe(tracker, scene("away", 4000), "cached", 4000, WALL + 4000);
        observe(tracker, scene("away", 4000), "cached", 5000, WALL + 5000);
        assertFalse(tracker.snapshot().departure().confirmed());
        tracker.begin("same", "A", scene("home", 6000), 6000, WALL + 6000, false);
        assertEquals(EvidenceIdentity.Origin.MODEL, tracker.origin());
    }

    @Test public void radioVariationWhileFieldStillActiveDoesNotEndIntervention() {
        VisitTracker tracker = selected(EvidenceIdentity.Origin.MODEL);
        observe(tracker, scene("away", 4000), "m1", 4000, WALL + 4000);
        observe(tracker, scene("away", 5000), "m2", 5000, WALL + 5000);
        assertFalse(tracker.snapshot().departure().confirmed());
    }

    @Test public void hotReloadAfterSelectionTwentySecondsIntoFieldPreservesPairedClock() {
        VisitTracker tracker = selected(EvidenceIdentity.Origin.MODEL);
        tracker.selected("A", "later-execution", EvidenceIdentity.Origin.MODEL, 21000, WALL + 21000);
        VisitTracker restored = new VisitTracker("boot-one");
        assertTrue(restored.restore(tracker.snapshot(), 22000, WALL + 22000));
        assertTrue(restored.timeQualified()); assertEquals(EvidenceIdentity.Origin.MODEL, restored.origin());
        assertEquals(21000, restored.snapshot().clock().elapsed());
        assertEquals(1000, restored.snapshot().on());
    }

    @Test public void selectionSuppliesAnExplicitNewClockPair() {
        VisitTracker tracker = selected(EvidenceIdentity.Origin.MODEL);
        tracker.selected("A", "later", EvidenceIdentity.Origin.MODEL, 21000, WALL + 21000);
        VisitTracker restored = new VisitTracker("boot-one");
        assertTrue(restored.restore(tracker.snapshot(), 22000, WALL + 22000));
        assertTrue(restored.timeQualified());
        assertEquals(WALL + 21000, restored.snapshot().clock().wall());
    }

    @Test public void preparationBeforeRfOnSurvivesReload() {
        VisitTracker tracker = new VisitTracker("boot-one");
        observe(tracker, scene("home", 900), "m0", 900, WALL + 900);
        tracker.selected("A", "preparation", EvidenceIdentity.Origin.MODEL, 1000, WALL + 1000);
        VisitTracker restored = new VisitTracker("boot-one");
        assertTrue(restored.restore(tracker.snapshot(), 1500, WALL + 1500)); assertTrue(restored.timeQualified());
        restored.begin("first", "A", scene("home", 2000), 2000, WALL + 2000, false);
        assertEquals(EvidenceIdentity.Origin.MODEL, restored.origin());
    }

    @Test public void oldStateOrNewBootPreservesSourceAndDropsOnlyRfContinuity() {
        var known = selected(EvidenceIdentity.Origin.MODEL).snapshot();
        var old = new VisitTracker.State(known.visit(), known.contact(), known.episode(), known.selectedAid(), known.origin(),
            known.on(), known.off(), known.wall(), known.scene());
        VisitTracker legacy = new VisitTracker("boot-one");
        assertTrue(legacy.restore(old, 22000, WALL + 22000)); assertFalse(legacy.timeQualified());
        assertEquals(EvidenceIdentity.Origin.MODEL, legacy.origin()); assertEquals("", legacy.snapshot().contact());
        VisitTracker newBoot = new VisitTracker("boot-two");
        assertTrue(newBoot.restore(known, 2000, WALL + 22000)); assertFalse(newBoot.timeQualified());
        newBoot.begin("new", "A", scene("home", 3000), 3000, WALL + 23000, false);
        assertEquals(EvidenceIdentity.Origin.MODEL, newBoot.origin());
    }

    @Test public void backwardsWallDoesNotTurnAnExplorationIntoPassiveLearning() {
        VisitTracker tracker = selected(EvidenceIdentity.Origin.EXPLORATION);
        VisitTracker restored = new VisitTracker("boot-one");
        assertTrue(restored.restore(tracker.snapshot(), 2000, WALL - 3600000)); assertFalse(restored.timeQualified());
        assertEquals(EvidenceIdentity.Origin.EXPLORATION, restored.origin());
        restored.begin("again", "A", scene("home", 3000), 3000, WALL - 3599000, false);
        assertEquals(EvidenceIdentity.Origin.EXPLORATION, restored.origin());
    }

    @Test public void passiveOverrideCannotEraseModelSourceButExplicitTargetCanReplaceIt() {
        VisitTracker tracker = selected(EvidenceIdentity.Origin.MODEL);
        assertEquals(EvidenceIdentity.Origin.MODEL, tracker.identity("m", EvidenceIdentity.Origin.PASSIVE).origin());
        assertEquals(EvidenceIdentity.Origin.MODEL, tracker.identity("m", EvidenceIdentity.Origin.PASSIVE).origin());
        tracker.selected("B", "user-choice", EvidenceIdentity.Origin.MANUAL, 2000, WALL + 2000);
        assertEquals(EvidenceIdentity.Origin.MANUAL, tracker.origin());
        assertTrue(tracker.identity("m2", null).supportsCalibrationLabel());
    }

    @Test public void normalizationRemapsBothDepartureAnchorAndCurrentSceneWithoutCreatingMovement() {
        VisitTracker tracker = new VisitTracker("boot-one");
        var original = new SmartEngine.Frame(Map.of("b:old1", -50, "b:old2", -60), Set.of(), 1000, 9);
        tracker.begin("first", "A", original, 1000, WALL + 1000, false);
        tracker.selected("A", "execution", EvidenceIdentity.Origin.MODEL, 1000, WALL + 1000);
        tracker.remapSignals(Map.of("b:old1", "b:new1", "b:old2", "b:new2")); tracker.off(2000, WALL + 2000);
        for (long at : new long[]{4000, 5000}) observe(tracker,
            new SmartEngine.Frame(Map.of("b:new1", -50, "b:new2", -60), Set.of(), at, 9), "m" + at, at, WALL + at);
        assertFalse(tracker.snapshot().departure().confirmed());
        assertEquals(Set.of("b:new1", "b:new2"), tracker.snapshot().departure().anchor().keySet());
        assertEquals(EvidenceIdentity.Origin.MODEL, tracker.origin());
    }

    @Test public void awayPlaceCanBeObservedThroughRealContactsWithoutAContinuousBackgroundScanner() {
        VisitTracker tracker = selected(EvidenceIdentity.Origin.MODEL); tracker.off(2000, WALL + 2000);
        tracker.begin("away-one", "A", scene("away", 3000), 3000, WALL + 3000, false);
        observe(tracker, scene("away", 3100), "away-m1", 3100, WALL + 3100);
        assertEquals(EvidenceIdentity.Origin.MODEL, tracker.origin()); tracker.off(4000, WALL + 4000);
        tracker.begin("away-two", "A", scene("away", 5000), 5000, WALL + 5000, false);
        observe(tracker, scene("away", 5100), "away-m2", 5100, WALL + 5100);
        assertTrue(tracker.snapshot().departure().confirmed()); tracker.off(6000, WALL + 6000);
        tracker.begin("return", "A", scene("home", 7000), 7000, WALL + 7000, false);
        assertEquals(EvidenceIdentity.Origin.PASSIVE, tracker.origin());
    }

    @Test public void corruptConfirmedDepartureCannotReleaseRestoredModelSource() {
        VisitTracker tracker = selected(EvidenceIdentity.Origin.MODEL); tracker.off(2000, WALL + 2000);
        var original = tracker.snapshot();
        var invalid = new VisitTracker.State(original.visit(), original.contact(), original.episode(), original.selectedAid(), original.origin(),
            original.on(), original.off(), original.wall(), original.scene(), original.clock(),
            new VisitTracker.Departure(original.scene(), original.scene(), "", -1, true));
        VisitTracker restored = new VisitTracker("boot-one"); assertTrue(restored.restore(invalid, 3000, WALL + 3000));
        assertFalse(restored.snapshot().departure().confirmed());
        restored.begin("new", "A", scene("home", 4000), 4000, WALL + 4000, false);
        assertEquals(EvidenceIdentity.Origin.MODEL, restored.origin());
    }

    @Test public void oldRevokedAutomaticRequestCannotEraseNewManualSelection() {
        VisitTracker tracker = new VisitTracker("boot-one");
        tracker.begin("contact", "A", scene("home", 1000), 1000, WALL + 1000, false);
        var previous = tracker.snapshot();
        tracker.selected("B", "old-automatic", EvidenceIdentity.Origin.MODEL, 2000, WALL + 2000);
        tracker.selected("A", "new-manual", EvidenceIdentity.Origin.MANUAL, 3000, WALL + 3000);
        assertFalse(tracker.rollbackSelection("old-automatic", previous, 4000, WALL + 4000));
        assertEquals(EvidenceIdentity.Origin.MANUAL, tracker.origin());
        assertEquals("new-manual", tracker.snapshot().episode());
        assertEquals("A", tracker.snapshot().selectedAid());
    }

    @Test public void rollbackUsesLatestRequestEvenWhenModelEpisodeIsUnchanged() {
        VisitTracker tracker = selected(EvidenceIdentity.Origin.MODEL);
        var previous = tracker.snapshot();
        tracker.selected("B", "new-execution", EvidenceIdentity.Origin.MODEL, 2000, WALL + 2000);
        assertEquals("execution", tracker.snapshot().episode());
        assertFalse(tracker.rollbackSelection("execution", previous, 3000, WALL + 3000));
        assertEquals("B", tracker.snapshot().selectedAid());
        assertTrue(tracker.rollbackSelection("new-execution", previous, 4000, WALL + 4000));
        assertEquals("A", tracker.snapshot().selectedAid());
        assertFalse(tracker.rollbackSelection("new-execution", previous, 5000, WALL + 5000));
    }

    @Test public void unobservedCardChangeCannotInheritAnotherCardsManualQualification() {
        VisitTracker tracker = selected(EvidenceIdentity.Origin.MANUAL); var before = tracker.snapshot();
        tracker.off(2000, WALL + 2000);
        tracker.begin("other-card", "B", scene("home", 4000), 4000, WALL + 4000, false);
        var identity = tracker.identity("m2", null);
        assertEquals("B", tracker.snapshot().selectedAid()); assertEquals(EvidenceIdentity.Origin.UNATTRIBUTED, identity.origin());
        assertTrue(identity.allowsObservation()); assertFalse(identity.supportsMatureSupport()); assertFalse(identity.supportsCalibrationLabel());
        assertFalse(tracker.rollbackSelection("execution", before, 4500, WALL + 4500));
        tracker.off(5000, WALL + 5000);
        tracker.begin("retry", "B", scene("home", 20000), 20000, WALL + 20000, false);
        assertEquals(EvidenceIdentity.Origin.UNATTRIBUTED, tracker.origin());
    }

    @Test public void explicitNewTargetOrManualContactKeepsItsOwnQualification() {
        VisitTracker selected = selected(EvidenceIdentity.Origin.MANUAL); selected.off(2000, WALL + 2000);
        selected.selected("B", "new-user-target", EvidenceIdentity.Origin.MANUAL, 3000, WALL + 3000);
        selected.begin("new-target", "B", scene("home", 4000), 4000, WALL + 4000, false);
        assertEquals(EvidenceIdentity.Origin.MANUAL, selected.origin());
        assertTrue(selected.identity("m2", null).supportsCalibrationLabel());
        VisitTracker manual = selected(EvidenceIdentity.Origin.MANUAL); manual.off(2000, WALL + 2000);
        manual.begin("explicit-contact", "B", scene("home", 4000), 4000, WALL + 4000, true);
        assertEquals(EvidenceIdentity.Origin.MANUAL, manual.origin());
    }

    @Test public void unattributedSourceCanRecoverAfterObservedDepartureAndANewVisit() {
        VisitTracker tracker = selected(EvidenceIdentity.Origin.MANUAL); tracker.off(2000, WALL + 2000);
        tracker.begin("unknown-change", "B", scene("home", 4000), 4000, WALL + 4000, false);
        tracker.off(5000, WALL + 5000);
        observe(tracker, scene("away", 6000), "away-one", 6000, WALL + 6000);
        observe(tracker, scene("away", 7000), "away-two", 7000, WALL + 7000);
        tracker.begin("independent-return", "B", scene("home", 8000), 8000, WALL + 8000, false);
        assertEquals(EvidenceIdentity.Origin.PASSIVE, tracker.origin());
        assertTrue(tracker.identity("new", null).supportsMatureSupport());
    }

    @Test public void singleBssidRoundTripReleasesOnlyTheNextNaturalContact() {
        for (var origin : List.of(EvidenceIdentity.Origin.MODEL, EvidenceIdentity.Origin.EXPLORATION, EvidenceIdentity.Origin.UNATTRIBUTED)) {
            VisitTracker tracker = sparseSelected(origin); var original = tracker.identity("old", null);
            awayTwice(tracker);
            assertEquals(origin, tracker.origin());
            tracker.observe(single("w:A", 4500), Map.of("w:A", "a2"), 4500, WALL + 4500);
            assertEquals(origin, tracker.origin()); // observing a return does not relabel the previous contact
            returnToA(tracker, 5000);
            assertEquals(EvidenceIdentity.Origin.PASSIVE, tracker.origin());
            assertFalse(original.supportsMatureSupport());
            assertTrue(tracker.identity("new", null).supportsMatureSupport());
            assertFalse(tracker.identity("new", null).supportsCalibrationLabel());
        }
    }

    @Test public void repeatedStaticSparseVisitsCannotPromoteTheirOwnExploration() {
        VisitTracker tracker = sparseSelected(EvidenceIdentity.Origin.EXPLORATION);
        for (int i = 1; i <= 50; i++) {
            long at = 2000 + i * 20000L;
            returnToA(tracker, at); tracker.off(at + 1000, WALL + at + 1000);
        }
        assertEquals(EvidenceIdentity.Origin.EXPLORATION, tracker.origin());
        assertFalse(tracker.identity("last", null).supportsMatureSupport());
    }

    @Test public void cachedAwayWifiCannotBorrowNewEnvelopeOrBleAcquisitions() {
        VisitTracker tracker = sparseSelected(EvidenceIdentity.Origin.MODEL);
        tracker.observe(single("w:B", 3000), Map.of("w:B", "b1"), 3000, WALL + 3000);
        for (long at : new long[]{4000, 5000, 6000}) {
            var frame = new SmartEngine.Frame(Map.of("w:B", -50, "b:nearby", -60), Set.of(), at, 9,
                Map.of("w:B", 3000L, "b:nearby", at));
            tracker.observe(frame, Map.of("w:B", "b1", "b:nearby", "ble" + at), at, WALL + at);
        }
        assertEquals(-1, tracker.snapshot().sparse().secondAway().at());
        returnToA(tracker, 7000); assertEquals(EvidenceIdentity.Origin.MODEL, tracker.origin());
    }

    @Test public void collectorEpochChangeCannotMakeOneNativeWifiTimestampTwoSamples() {
        VisitTracker tracker = sparseSelected(EvidenceIdentity.Origin.MODEL);
        tracker.observe(single("w:B", 3000), Map.of("w:B", "collector-old:b1"), 3000, WALL + 3000);
        tracker.observe(single("w:B", 3000), Map.of("w:B", "collector-new:b1"), 4000, WALL + 4000);
        returnToA(tracker, 5000); assertEquals(EvidenceIdentity.Origin.MODEL, tracker.origin());
    }

    @Test public void sparseReturnRequiresANewNativeObservationOfTheOriginalBssid() {
        VisitTracker tracker = sparseSelected(EvidenceIdentity.Origin.MODEL); awayTwice(tracker);
        tracker.begin("stale-return", "card", single("w:A", 1000), Map.of("w:A", "a-new-envelope"), 5000, 5000, WALL + 5000, false);
        assertEquals(EvidenceIdentity.Origin.MODEL, tracker.origin());
        assertEquals(-1, tracker.snapshot().sparse().returned().at());
    }

    @Test public void sharedVisibleApAndRssiVariationDoNotBecomeSparseDeparture() {
        VisitTracker shared = sparseSelected(EvidenceIdentity.Origin.MODEL);
        for (long at : new long[]{3000, 4000}) {
            var frame = new SmartEngine.Frame(Map.of("w:B", -50, "w:A", -84), Set.of(), at, 9,
                Map.of("w:B", at, "w:A", at));
            shared.observe(frame, Map.of("w:B", "b" + at, "w:A", "a" + at), at, WALL + at);
        }
        returnToA(shared, 5000); assertEquals(EvidenceIdentity.Origin.MODEL, shared.origin());
        VisitTracker rssi = sparseSelected(EvidenceIdentity.Origin.MODEL);
        for (long at : new long[]{3000, 4000}) rssi.observe(
            new SmartEngine.Frame(Map.of("w:A", -70), Set.of(), at, 9, Map.of("w:A", at)), Map.of("w:A", "a" + at), at, WALL + at);
        returnToA(rssi, 5000); assertEquals(EvidenceIdentity.Origin.MODEL, rssi.origin());
    }

    @Test public void emptyExpiredBleOnlyAndInterruptedAwayObservationsDoNotAddSparseVotes() {
        for (String kind : List.of("empty", "expired", "ble", "anchor")) {
            VisitTracker tracker = sparseSelected(EvidenceIdentity.Origin.MODEL);
            tracker.observe(single("w:B", 3000), Map.of("w:B", "b1"), 3000, WALL + 3000);
            if (kind.equals("empty")) tracker.observe(new SmartEngine.Frame(Map.of(), Set.of(), 4000, 9), Map.of(), 4000, WALL + 4000);
            if (kind.equals("expired")) tracker.observe(single("w:B", 0), Map.of("w:B", "expired"), 100000, WALL + 100000);
            if (kind.equals("ble")) tracker.observe(single("b:B", 4000), Map.of("b:B", "ble2"), 4000, WALL + 4000);
            if (kind.equals("anchor")) tracker.observe(single("w:A", 4000), Map.of("w:A", "a2"), 4000, WALL + 4000);
            long next = kind.equals("expired") ? 101000 : 5000;
            returnToA(tracker, next); assertEquals(kind, EvidenceIdentity.Origin.MODEL, tracker.origin());
        }
    }

    @Test public void missingScansAndUnsampledConnectionHeartbeatDoNotErasePositiveSparseEvidence() {
        for (String gap : List.of("empty", "expired", "heartbeat")) {
            VisitTracker tracker = sparseSelected(EvidenceIdentity.Origin.MODEL); awayTwice(tracker);
            long next = 5000;
            if (gap.equals("empty")) tracker.observe(new SmartEngine.Frame(Map.of(), Set.of(), 4500, 9), Map.of(), 4500, WALL + 4500);
            if (gap.equals("expired")) {
                tracker.observe(single("w:B", 3000), Map.of("w:B", "b1"), 100000, WALL + 100000); next = 101000;
            }
            if (gap.equals("heartbeat")) tracker.observe(single("w:A", 4500), Map.of(), 4500, WALL + 4500);
            assertEquals(4000, tracker.snapshot().sparse().secondAway().at());
            returnToA(tracker, next); assertEquals(gap, EvidenceIdentity.Origin.PASSIVE, tracker.origin());
        }
    }

    @Test public void sparseAwaySamplingWhileOriginalRfIsStillActiveIsNotABoundary() {
        VisitTracker tracker = new VisitTracker("boot-one");
        tracker.begin("first", "card", single("w:A", 1000), Map.of("w:A", "a1"), 1000, 1000, WALL + 1000, false);
        tracker.selected("card", "selected", EvidenceIdentity.Origin.MODEL, 1100, WALL + 1100);
        awayTwice(tracker); tracker.off(4500, WALL + 4500); returnToA(tracker, 5000);
        assertEquals(EvidenceIdentity.Origin.MODEL, tracker.origin());
    }

    @Test public void sparseAwayCanBeCapturedAtRealLaterRfContacts() {
        VisitTracker tracker = sparseSelected(EvidenceIdentity.Origin.MODEL);
        tracker.begin("away-one", "card", single("w:B", 3000), Map.of("w:B", "b1"), 3000, 3000, WALL + 3000, false);
        tracker.off(3500, WALL + 3500);
        tracker.begin("away-two", "card", single("w:B", 4000), Map.of("w:B", "b2"), 4000, 4000, WALL + 4000, false);
        assertEquals(EvidenceIdentity.Origin.MODEL, tracker.origin()); tracker.off(4500, WALL + 4500);
        returnToA(tracker, 5000); assertEquals(EvidenceIdentity.Origin.PASSIVE, tracker.origin());
    }

    @Test public void newExecutionCannotBorrowEarlierBoundaryButMatchingRevokeRestoresIt() {
        VisitTracker tracker = sparseSelected(EvidenceIdentity.Origin.MODEL); awayTwice(tracker);
        var previous = tracker.snapshot();
        tracker.selected("card", "new-execution", EvidenceIdentity.Origin.MODEL, 4500, WALL + 4500);
        assertEquals("selected", tracker.snapshot().episode());
        assertEquals(-1, tracker.snapshot().sparse().secondAway().at());
        assertTrue(tracker.rollbackSelection("new-execution", previous, 4600, WALL + 4600));
        returnToA(tracker, 5000); assertEquals(EvidenceIdentity.Origin.PASSIVE, tracker.origin());
        tracker.selected("card", "executed-again", EvidenceIdentity.Origin.EXPLORATION, 5500, WALL + 5500);
        assertEquals(EvidenceIdentity.Origin.EXPLORATION, tracker.origin());
        assertFalse(tracker.identity("new", null).supportsMatureSupport());
    }

    @Test public void sameBootReloadKeepsSparseEvidenceButNewBootDoesNotClearItsSource() {
        VisitTracker tracker = sparseSelected(EvidenceIdentity.Origin.EXPLORATION);
        tracker.observe(single("w:B", 3000), Map.of("w:B", "b1"), 3000, WALL + 3000);
        VisitTracker same = new VisitTracker("boot-one"); assertTrue(same.restore(tracker.snapshot(), 3500, WALL + 3500));
        same.observe(single("w:B", 4000), Map.of("w:B", "b2"), 4000, WALL + 4000);
        returnToA(same, 5000); assertEquals(EvidenceIdentity.Origin.PASSIVE, same.origin());
        VisitTracker reboot = new VisitTracker("boot-two"); assertTrue(reboot.restore(tracker.snapshot(), 100, WALL + 3500));
        reboot.begin("new-boot", "card", single("w:A", 200), Map.of("w:A", "new-a"), 200, 200, WALL + 3600, false);
        assertEquals(EvidenceIdentity.Origin.EXPLORATION, reboot.origin());
    }

    @Test public void liveClockDiscontinuityDiscardsBoundaryButPreservesModelSource() {
        VisitTracker tracker = sparseSelected(EvidenceIdentity.Origin.MODEL); awayTwice(tracker);
        tracker.observe(single("w:A", 4500), Map.of("w:A", "a2"), 4500, WALL + 86400000 + 4500);
        tracker.begin("clock-return", "card", single("w:A", 5000), Map.of("w:A", "a3"), 5000, 5000, WALL + 86400000 + 5000, false);
        assertEquals(EvidenceIdentity.Origin.MODEL, tracker.origin());
    }

    @Test public void multiRadioBoundaryRequiresTwoChangedNativeFeatureMeasurements() {
        VisitTracker tracker = selected(EvidenceIdentity.Origin.MODEL); tracker.off(2000, WALL + 2000);
        var first = new SmartEngine.Frame(Map.of("w:B1", -50, "w:B2", -60), Set.of(), 3000, 9,
            Map.of("w:B1", 3000L, "w:B2", 3000L));
        tracker.observe(first, Map.of("w:B1", "b1", "w:B2", "b2"), 3000, WALL + 3000);
        var cached = new SmartEngine.Frame(Map.of("w:B1", -50, "w:B2", -60, "b:new", -50), Set.of(), 4000, 9,
            Map.of("w:B1", 3000L, "w:B2", 3000L, "b:new", 4000L));
        tracker.observe(cached, Map.of("w:B1", "b1", "w:B2", "b2", "b:new", "fresh-ble"), 4000, WALL + 4000);
        assertFalse(tracker.snapshot().departure().confirmed());
        var updated = new SmartEngine.Frame(cached.signals(), Set.of(), 5000, 9,
            Map.of("w:B1", 5000L, "w:B2", 5000L, "b:new", 4000L));
        tracker.observe(updated, Map.of("w:B1", "b1-new", "w:B2", "b2-new", "b:new", "fresh-ble"), 5000, WALL + 5000);
        assertTrue(tracker.snapshot().departure().confirmed());
    }

    @Test public void aggregateOnlyAndUnknownFeatureMapsCannotConfirmMultiRadioBoundary() {
        VisitTracker tracker = selected(EvidenceIdentity.Origin.MODEL); tracker.off(2000, WALL + 2000);
        tracker.observe(scene("away", 3000), Map.of(), 3000, WALL + 3000);
        tracker.observe(scene("away", 4000), Map.of(), 4000, WALL + 4000);
        tracker.observe(scene("away", 5000), Map.of("w:away1", "", "w:away2", ""), 5000, WALL + 5000);
        assertFalse(tracker.snapshot().departure().confirmed());
        assertTrue(tracker.snapshot().departure().candidate().isEmpty());
    }

    @Test public void legacyConfirmedDepartureWithoutFeatureProofCannotReleaseAfterReload() {
        VisitTracker tracker = selected(EvidenceIdentity.Origin.MODEL); tracker.off(2000, WALL + 2000);
        var saved = tracker.snapshot();
        var legacy = new VisitTracker.State(saved.visit(), saved.contact(), saved.episode(), saved.selectedAid(), saved.origin(),
            saved.on(), saved.off(), saved.wall(), saved.scene(), saved.clock(),
            new VisitTracker.Departure(saved.scene(), scene("away", 2000).signals(), "legacy-aggregate", 2000, true));
        VisitTracker restored = new VisitTracker("boot-one"); restored.restore(legacy, 3000, WALL + 3000);
        assertFalse(restored.snapshot().departure().confirmed());
        restored.begin("new", "A", scene("home", 4000), 4000, WALL + 4000, false);
        assertEquals(EvidenceIdentity.Origin.MODEL, restored.origin());
    }

    @Test public void aliasCollapseCannotTurnOneWifiIdentityIntoAnAwayAndReturnPair() {
        VisitTracker tracker = sparseSelected(EvidenceIdentity.Origin.MODEL); awayTwice(tracker);
        tracker.remapSignals(Map.of("w:B", "w:A"));
        assertEquals(-1, tracker.snapshot().sparse().secondAway().at());
        returnToA(tracker, 5000); assertEquals(EvidenceIdentity.Origin.MODEL, tracker.origin());
    }

    @Test public void departureMigrationRetainsOnlyRealMeasuredRadioClockPairs() {
        VisitTracker tracker = selected(EvidenceIdentity.Origin.MODEL); tracker.off(2000, WALL + 2000);
        var frame = new SmartEngine.Frame(Map.of("w:B1", -50, "w:B2", -60, "r:reader", -40, "w:weak", -84), Set.of(), 3000, 9,
            Map.of("w:B1", 3000L, "w:B2", 3000L, "r:reader", 3000L, "w:weak", 3000L));
        tracker.observe(frame, Map.of("w:B1", "b1", "w:B2", "b2", "r:reader", "r1", "w:weak", "weak1"), 3000, WALL + 3000);
        tracker.remapSignals(Map.of("w:B1", "w:canonical"));
        var departure = tracker.snapshot().departure();
        assertEquals(Set.of("w:canonical", "w:B2"), departure.measurements().keySet());
        assertEquals(departure.measurements().keySet(), departure.observed().keySet());
        assertEquals("b1", departure.measurements().get("w:canonical"));
        assertEquals(Long.valueOf(3000), departure.observed().get("w:canonical"));
    }
}
