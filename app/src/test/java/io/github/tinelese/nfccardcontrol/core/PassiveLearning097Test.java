package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Exercised on the cloud after the complete coordinator/reader integration. */
public class PassiveLearning097Test {
    private static final long WALL = 2_000_000_000_000L;
    private static final List<SmartEngine.Card> CARDS = List.of(
        new SmartEngine.Card("A", "first", true, "shared"), new SmartEngine.Card("B", "second", true, "shared"));
    private static final Map<String,Integer> RADIOS = Map.of("w:site", -48, "b:fixed", -56);
    private static SmartEngine.Frame frame(long at) { return frame(RADIOS, at); }
    private static SmartEngine.Frame frame(Map<String,Integer> values, long at) {
        Map<String,Long> clocks = new HashMap<>(); values.keySet().forEach(key -> clocks.put(key, at));
        return new SmartEngine.Frame(values, Set.of(), at, 9, clocks);
    }
    private static Map<String,String> measurements(String id, Map<String,Integer> values) {
        Map<String,String> result = new HashMap<>(); values.keySet().forEach(key -> result.put(key, id + ":" + key));
        return result;
    }
    private static EvidenceIdentity passive(VisitTracker tracker, String contact, String aid, long at) {
        Map<String,String> measured = measurements(contact, RADIOS);
        tracker.begin(contact, aid, frame(at), measured, at, at, WALL + at, false);
        EvidenceIdentity identity = tracker.identity("packet:" + contact, null).withMeasurements(measured);
        assertEquals(EvidenceIdentity.Origin.PASSIVE, identity.origin());
        return identity;
    }
    private static DailyLearning.Result accept(DailyLearning daily, SmartEngine engine, String aid,
                                                SmartEngine.Frame frame, long at, EvidenceIdentity identity) {
        DailyLearning.Result result = daily.accept(aid, frame, DailyLearning.Evidence.PARSED_OBSERVATION,
            WALL + at, at, identity.contactId(), identity);
        for (DailyLearning.Observation sample : result.samples())
            engine.learn(aid, sample.frame(), sample.wall(), !result.trusted(), result.directed(), sample.settled(), sample.identity());
        daily.synchronizeAnchors(engine.samples, WALL + at);
        return result;
    }
    private static EvidenceIdentity source(String contact, String visit, String packet, String measured,
                                            EvidenceIdentity.Origin origin) {
        return new EvidenceIdentity(contact, visit, packet, origin == EvidenceIdentity.Origin.PASSIVE ? "" : "selection",
            origin, measurements(measured, RADIOS));
    }

    @Test public void firstQuietPassiveContactIsUsableWithoutLosingItsIndependentSource() {
        DailyLearning daily = new DailyLearning(); SmartEngine engine = new SmartEngine(); VisitTracker tracker = new VisitTracker("boot");
        EvidenceIdentity first = passive(tracker, "first-contact", "A", 1000);
        DailyLearning.Result result = accept(daily, engine, "A", frame(1000), 1000, first);
        assertFalse(result.trusted()); assertFalse(result.directed()); assertEquals(1, result.samples().size());
        SmartEngine.Sample sample = engine.samples.get(0);
        assertEquals(first, sample.identity()); assertTrue(sample.inferred()); assertFalse(sample.settled());
        assertTrue(MemoryPolicy.trialEvidence(sample)); assertFalse(MemoryPolicy.established(sample));
        assertFalse(MemoryPolicy.calibrationTarget(sample)); assertEquals(1, daily.tentative.size());
        SmartEngine.Decision choice = engine.decide(CARDS, frame(2000), "B", "", 0, Map.of(), WALL + 2000, 2000);
        assertEquals("A", choice.aid()); assertTrue(choice.change()); assertEquals(SmartEngine.Readiness.TRIAL, choice.readiness());
        assertTrue(engine.sceneMemory.snapshot().entries().isEmpty()); assertTrue(engine.trips.isEmpty());
    }

    @Test public void twoNaturalContactsAndNewFeatureAcquisitionsPromoteOnlyInferredSupport() {
        DailyLearning daily = new DailyLearning(); SmartEngine engine = new SmartEngine(); VisitTracker tracker = new VisitTracker("boot");
        EvidenceIdentity first = passive(tracker, "first", "A", 1000);
        accept(daily, engine, "A", frame(1000), 1000, first); tracker.off(2000, WALL + 2000);
        EvidenceIdentity second = passive(tracker, "second", "A", 23000);
        assertNotEquals(first.visitKey(), second.visitKey());
        DailyLearning.Result result = accept(daily, engine, "A", frame(23000), 23000, second);
        assertFalse(result.trusted()); assertFalse(result.directed()); assertEquals(2, result.samples().size());
        assertEquals(2, engine.samples.size()); assertTrue(daily.tentative.isEmpty());
        assertTrue(engine.samples.stream().allMatch(sample -> sample.identity().origin() == EvidenceIdentity.Origin.PASSIVE
            && sample.inferred() && sample.settled() && MemoryPolicy.established(sample)));
        assertTrue(engine.samples.stream().noneMatch(MemoryPolicy::calibrationTarget));
        assertTrue(engine.samples.stream().noneMatch(MemoryPolicy::trialEvidence)); assertTrue(engine.trips.isEmpty());
    }

    @Test public void newEnvelopeOrContactCannotReuseTheSameVisitOrRadioAcquisitionAsAnotherVote() {
        EvidenceIdentity original = source("c1", "v1", "p1", "scan1", EvidenceIdentity.Origin.PASSIVE);
        List<EvidenceIdentity> repeated = List.of(
            source("c1", "v2", "p2", "scan2", EvidenceIdentity.Origin.PASSIVE),
            source("c2", "v1", "p2", "scan2", EvidenceIdentity.Origin.PASSIVE),
            source("c2", "v2", "p1", "scan2", EvidenceIdentity.Origin.PASSIVE),
            source("c2", "v2", "p2", "scan1", EvidenceIdentity.Origin.PASSIVE),
            source("c2", "v2", "p2", "scan2", EvidenceIdentity.Origin.PASSIVE).withMeasurements(Map.of()));
        for (EvidenceIdentity candidate : repeated) {
            DailyLearning daily = new DailyLearning(); SmartEngine engine = new SmartEngine();
            accept(daily, engine, "A", frame(1000), 1000, original);
            DailyLearning.Result result = accept(daily, engine, "A", frame(23000), 23000, candidate);
            assertTrue(candidate.toString(), result.samples().stream().noneMatch(DailyLearning.Observation::settled));
            assertTrue(candidate.toString(), engine.samples.stream().noneMatch(MemoryPolicy::established));
        }
    }

    @Test public void missingFeatureIdentityDoesNotGrantFirstTrialPermission() {
        DailyLearning daily = new DailyLearning(); SmartEngine engine = new SmartEngine();
        EvidenceIdentity identity = source("c", "v", "packet", "scan", EvidenceIdentity.Origin.PASSIVE).withMeasurements(Map.of());
        accept(daily, engine, "A", frame(1000), 1000, identity);
        assertTrue(engine.samples.isEmpty());
        assertEquals(1, daily.tentative.size());
        assertNull(ContinuationLearning.choose(CARDS, engine.samples, frame(2000), "B", WALL + 2000, List.of()));
    }

    @Test public void modelAndAssociationObservationsCannotTurnIntoIndependentSupportByRepetition() {
        for (EvidenceIdentity.Origin origin : List.of(EvidenceIdentity.Origin.MODEL, EvidenceIdentity.Origin.ASSOCIATION)) {
            DailyLearning daily = new DailyLearning(); SmartEngine engine = new SmartEngine();
            for (int i = 0; i < 3; i++) {
                long at = 1000 + i * 23000L;
                DailyLearning.Result result = accept(daily, engine, "A", frame(at), at,
                    source("c" + i, "v" + i, "packet" + i, "scan" + i, origin));
                assertFalse(result.trusted()); assertTrue(result.samples().stream().noneMatch(DailyLearning.Observation::settled));
            }
            assertTrue(engine.samples.stream().noneMatch(MemoryPolicy::established));
            assertTrue(engine.samples.stream().noneMatch(MemoryPolicy::calibrationTarget));
            if (origin == EvidenceIdentity.Origin.MODEL) assertTrue(engine.samples.isEmpty());
        }
    }

    @Test public void samePlaceRivalPreventsBothTrialAndPassivePromotionDespiteMoreContacts() {
        DailyLearning daily = new DailyLearning(); SmartEngine engine = new SmartEngine();
        accept(daily, engine, "A", frame(1000), 1000, source("a1", "a1", "a1", "a1", EvidenceIdentity.Origin.PASSIVE));
        accept(daily, engine, "B", frame(23000), 23000, source("b1", "b1", "b1", "b1", EvidenceIdentity.Origin.PASSIVE));
        DailyLearning.Result next = accept(daily, engine, "A", frame(46000), 46000,
            source("a2", "a2", "a2", "a2", EvidenceIdentity.Origin.PASSIVE));
        assertTrue(next.reason().contains("冲突")); assertTrue(engine.samples.stream().noneMatch(MemoryPolicy::established));
        assertNull(ContinuationLearning.choose(CARDS, engine.samples, frame(47000), "B", WALL + 47000, List.of()));
    }

    @Test public void disabledRivalDoesNotVoteButItsOriginalHistoryIsPreserved() {
        DailyLearning daily = new DailyLearning(); SmartEngine engine = new SmartEngine();
        accept(daily, engine, "B", frame(1000), 1000, source("b1", "b1", "b1", "b1", EvidenceIdentity.Origin.PASSIVE));
        accept(daily, engine, "A", frame(23000), 23000, source("a1", "a1", "a1", "a1", EvidenceIdentity.Origin.PASSIVE));
        DailyLearning.Observation saved = daily.tentative.stream().filter(o -> o.aid().equals("B")).findFirst().orElseThrow();
        daily.setEligibleAids(Set.of("A"));
        DailyLearning.Result next = accept(daily, engine, "A", frame(46000), 46000,
            source("a2", "a2", "a2", "a2", EvidenceIdentity.Origin.PASSIVE));
        assertEquals(2, next.samples().size()); assertTrue(next.samples().stream().allMatch(DailyLearning.Observation::settled));
        assertTrue(daily.tentative.contains(saved)); assertTrue(engine.samples.stream().anyMatch(s -> s.aid().equals("B")));
        daily.setEligibleAids(Set.of("A", "B"));
        assertTrue(daily.describe("B", frame(47000), WALL + 47000).contains("冲突 2"));
    }

    @Test public void exactWithdrawalPreventsLateReplayAndAnotherContactStartsAtOneVote() {
        DailyLearning daily = new DailyLearning(); SmartEngine engine = new SmartEngine();
        EvidenceIdentity first = source("c1", "v1", "p1", "scan1", EvidenceIdentity.Origin.PASSIVE);
        accept(daily, engine, "A", frame(1000), 1000, first);
        assertTrue(engine.revokeObservation("A", first)); daily.revokeObservation("A", first);
        assertTrue(accept(daily, engine, "A", frame(1000), 1000, first).samples().isEmpty());
        DailyLearning.Result next = accept(daily, engine, "A", frame(23000), 23000,
            source("c2", "v2", "p2", "scan2", EvidenceIdentity.Origin.PASSIVE));
        assertEquals(1, next.samples().size()); assertFalse(next.samples().get(0).settled());
        assertTrue(engine.samples.stream().noneMatch(MemoryPolicy::established));
    }

    @Test public void correctionOfUsedPassiveTrialWithdrawsItsQueueWithoutTouchingOtherScenesOrCards() {
        DailyLearning daily = new DailyLearning(); SmartEngine engine = new SmartEngine();
        accept(daily, engine, "A", frame(1000), 1000, source("a", "a", "a", "a", EvidenceIdentity.Origin.PASSIVE));
        Map<String,Integer> away = Map.of("w:away", -48);
        EvidenceIdentity elsewhere = new EvidenceIdentity("away", "away", "away", "", EvidenceIdentity.Origin.PASSIVE,
            measurements("away", away));
        accept(daily, engine, "A", frame(away, 23000), 23000, elsewhere);
        accept(daily, engine, "B", frame(46000), 46000, source("b", "b", "b", "b", EvidenceIdentity.Origin.PASSIVE));
        EvidenceIdentity correction = source("corrected", "corrected", "corrected", "corrected", EvidenceIdentity.Origin.MODEL);
        engine.correctRecent("A", frame(47000), WALL + 47000, correction);
        daily.correctRecent("A", frame(47000), WALL + 47000, correction);
        assertEquals(2, engine.samples.size()); assertEquals(2, daily.tentative.size());
        assertTrue(engine.samples.stream().anyMatch(sample -> sample.aid().equals("B")));
        assertTrue(engine.samples.stream().anyMatch(sample -> sample.identity().equals(elsewhere)));
        assertTrue(daily.tentative.stream().noneMatch(o -> o.identity().contactId().equals("a")));
    }

    @Test public void usingPassiveTrialRefreshesPresenceWithoutChangingTheOriginalEvidence() {
        DailyLearning daily = new DailyLearning(); SmartEngine engine = new SmartEngine();
        EvidenceIdentity first = source("c1", "v1", "p1", "scan1", EvidenceIdentity.Origin.PASSIVE);
        accept(daily, engine, "A", frame(1000), 1000, first);
        EvidenceIdentity receipt = source("later", "later", "later", "later", EvidenceIdentity.Origin.MODEL);
        assertEquals(1, engine.observeAssociations("A", frame(23000), receipt, CARDS, WALL + 23000));
        SmartEngine.Sample kept = engine.samples.get(0);
        assertEquals(first, kept.identity()); assertEquals(WALL + 1000, kept.time()); assertEquals(WALL + 23000, kept.lastSeen());
        assertFalse(MemoryPolicy.established(kept)); assertEquals(1, engine.samples.size());
        assertEquals(WALL + 1000, daily.tentative.get(0).wall());
    }
}
