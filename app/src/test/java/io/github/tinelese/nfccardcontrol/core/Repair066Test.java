package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Timelines reconstructed from diagnostics are not a replay of unrecorded RF payloads. */
public class Repair066Test {
    private static final Set<String> AIDS = Set.of("A", "B");
    private static final List<SmartEngine.Card> CARDS = List.of(
        new SmartEngine.Card("A", "公司", true, "shared"), new SmartEngine.Card("B", "小区", true, "shared"));
    private static SmartEngine.Frame scene(long at) { return new SmartEngine.Frame(Map.of("w:site", -50), Set.of(), at, 9, Map.of("w:site", at)); }
    private static void apply(SmartEngine engine, DailyLearning.Result result) {
        for (var s : result.samples()) engine.learn(s.aid(), s.frame(), s.wall(), !result.trusted(), result.directed(), s.settled(),s.identity());
    }
    @Test public void shortWrongPrefixAt227msCannotExecuteBeforeDistinguishingPhaseAt805ms() {
        ReaderCandidates c = new ReaderCandidates();
        c.replace(Map.of("B", 98), "one", 1, 227);
        assertEquals(650, c.activationDelay("B", AIDS, 227));
        assertTrue(c.activationDelay("B", AIDS, 804) > 0);
        c.replace(Map.of("A", 100, "B", 80), "one", 2, 805);
        assertEquals("A", c.choose(AIDS, 805));
        assertEquals(220, c.activationDelay("A", AIDS, 805));
        assertEquals(0, c.activationDelay("A", AIDS, 1025));
    }
    @Test public void repeatedPacketsDoNotPostponeStableCandidateIndefinitely() {
        ReaderCandidates c = new ReaderCandidates(); c.replace(Map.of("B", 98), "one", 1, 1000);
        for (int i = 1; i <= 6; i++) c.replace(Map.of("B", 98), "one", 1, 1000 + i * 100);
        assertEquals(0, c.activationDelay("B", AIDS, 1650));
        c.replace(Map.of("B", 100), "one", 2, 1700);
        assertEquals("Stronger evidence must not postpone an already mature same-card choice", 0, c.activationDelay("B", AIDS, 1700));
        c.replace(Map.of("B", 100), "one", 2, 1800);
        assertEquals(0, c.activationDelay("B", AIDS, 1920));
    }
    @Test public void withdrawalExpiryAndNewContactInvalidateReadiness() {
        ReaderCandidates c = new ReaderCandidates(); c.replace(Map.of("B", 100), "one", 1, 1000);
        c.replace(Map.of(), "one", 2, 1210);
        assertEquals(-1, c.activationDelay("B", AIDS, 1220));
        c.replace(Map.of("B", 100), "one", 3, 1230);
        assertEquals(220, c.activationDelay("B", AIDS, 1230));
        c.replace(Map.of("B", 100), "two", 1, 1500);
        assertEquals(220, c.activationDelay("B", AIDS, 1500));
        assertEquals(-1, c.activationDelay("B", AIDS, 3001));
    }
    @Test public void ambiguousRadioFusionAndNativeAidHintsDoNotBorrowUniquePrefixDelay() {
        ReaderCandidates c = new ReaderCandidates(); c.replace(Map.of("A", 80, "B", 80), "one", 1, 1000);
        assertEquals("", c.choose(AIDS, 1000)); assertEquals(0, c.activationDelay("B", AIDS, 1000));
        c.clear(); c.offer(Map.of("B", 95), false, 1100);
        assertEquals(0, c.activationDelay("B", AIDS, 1100));
    }
    @Test public void longUniformCoarseEventsAreNotReaderIdentity() {
        List<ReaderProfileMatcher.Event> polling = new ArrayList<>();
        for (int i = 0; i < 8; i++) polling.add(new ReaderProfileMatcher.Event(103, 9, 1000 + i * 10000));
        var p = new ReaderProfileMatcher.Profile("A", polling);
        assertEquals(0, ReaderProfileMatcher.match(polling, polling));
        assertTrue(ReaderProfileMatcher.analyze(polling, List.of(p, p)).scores().isEmpty());
    }
    @Test public void rawRfBoundariesCannotJoinDifferentContactsIntoIdentity() {
        var events = List.of(new ReaderProfileMatcher.Event(100, 16, 1000),
            new ReaderProfileMatcher.Event(103, 9, 11000), new ReaderProfileMatcher.Event(103, 12, 21000),
            new ReaderProfileMatcher.Event(100, 17, 31000));
        assertEquals(0, ReaderProfileMatcher.match(events, events));
    }
    @Test public void firstQuietObservationCanOnlySupportATrialWithCurrentMeasurements() {
        DailyLearning d = new DailyLearning(); SmartEngine e = new SmartEngine();
        var r = EvidenceFixtures.accept(d,"B", scene(1000), DailyLearning.Evidence.REPORTED, 1000, 1000, "one"); apply(e, r);
        assertEquals(1, e.samples.size()); assertFalse(e.samples.get(0).settled());
        var trial = e.decide(CARDS, scene(1000), "A", "", 0, Map.of(), 1000, 1000);
        assertTrue(trial.change()); assertEquals(SmartEngine.Readiness.TRIAL, trial.readiness());
        var unmeasured = new SmartEngine.Frame(Map.of("w:site", -50), Set.of(), 1000, 9);
        assertFalse(e.decide(CARDS, unmeasured, "A", "", 0, Map.of(), 1000, 1000).change());
        assertEquals(1, d.sceneGroups());
    }
    @Test public void secondIndependentObservationPromotesOriginalWithoutDuplicatingVisit() {
        DailyLearning d = new DailyLearning(); SmartEngine e = new SmartEngine();
        apply(e, EvidenceFixtures.accept(d,"B", scene(1000), DailyLearning.Evidence.REPORTED, 1000, 1000, "one"));
        var r = EvidenceFixtures.accept(d,"B", scene(21000), DailyLearning.Evidence.REPORTED, 21000, 21000, "two");
        apply(e, r); apply(e, r);
        assertEquals(2, e.samples.size()); assertTrue(e.samples.stream().allMatch(s -> s.inferred() && s.settled()));
        assertTrue(d.tentative.isEmpty());
        assertTrue(e.decide(CARDS, scene(21000), "A", "", 0, Map.of(), 21000, 21000).change());
    }
    @Test public void promotingOlderPendingRowCannotDeleteNewerOtherCardEvidence() {
        SmartEngine e = new SmartEngine();
        io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(e,"A", scene(1000), 1000, true, false, false);
        io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(e,"B", scene(11000), 11000, true, false, true);
        io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(e,"A", scene(1000), 1000, true, false, true);
        assertEquals(2, e.samples.size());
        assertTrue(e.samples.stream().anyMatch(s -> s.aid().equals("B") && s.time() == 11000));
        assertTrue(e.samples.stream().allMatch(SmartEngine.Sample::settled));
    }
    @Test public void conflictsStoreWeakObservationsWithoutManufacturingConfidence() {
        DailyLearning d = new DailyLearning(); SmartEngine e = new SmartEngine();
        apply(e, EvidenceFixtures.accept(d,"A", scene(1000), DailyLearning.Evidence.REPORTED, 1000, 1000, "one"));
        apply(e, EvidenceFixtures.accept(d,"B", scene(11000), DailyLearning.Evidence.REPORTED, 11000, 11000, "two"));
        apply(e, EvidenceFixtures.accept(d,"B", scene(21000), DailyLearning.Evidence.REPORTED, 21000, 21000, "three"));
        assertEquals(3, e.samples.size()); assertTrue(e.samples.stream().noneMatch(SmartEngine.Sample::settled));
        assertEquals(2, d.sceneGroups());
        assertFalse(e.decide(CARDS, scene(21000), "A", "", 0, Map.of(), 21000, 21000).change());
    }
    @Test public void oldPendingImportCannotEvictNewerEvidenceAtPerCardCapacity() {
        SmartEngine e = new SmartEngine();
        for (int i = 1; i <= 24; i++) io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(e,"A", scene(i * 20000), i * 20000, true, false, true);
        io.github.tinelese.nfccardcontrol.core.EvidenceFixtures.learn(e,"A", scene(1000), 1000, true, false, false);
        assertEquals(24, e.samples.size());
        assertTrue(e.samples.stream().allMatch(s -> s.time() >= 20000 && s.settled()));
    }
}
