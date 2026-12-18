package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Synthetic RX/control counterexamples. No device timing or gate outcome is inferred. */
public class RequestQualification097Test {
    private static final Set<String> CARDS = Set.of("A", "B");
    private static ReaderProfileMatcher.Event event(int command, long micros) {
        return new ReaderProfileMatcher.Event(103, 9, micros, command);
    }
    private static List<ReaderProfileMatcher.Event> request(int operand) {
        return List.of(event(0x52, 1000), event(0x16000 + operand, 21000));
    }
    private static ReaderProfileMatcher.Profile trial(String aid, int operand) {
        return new ReaderProfileMatcher.Profile(aid, request(operand), false, 1000, "old:" + aid,
            EvidenceIdentity.Origin.EXPLORATION, true);
    }
    @Test public void fullUniqueRequestAt469ConsumesImmediatelyWithoutPromotingItsSource() {
        var history = List.of(trial("A", 7), trial("B", 8));
        assertEquals("B", ReaderProfileMatcher.completeRequestCandidate(request(8), history, List.of(), "new", 2000, CARDS));
        ReaderCandidates candidates = new ReaderCandidates();
        assertTrue(candidates.replace(Map.of("B", 95), "new", 1, 1469, false, true, 1469, 1469, 2, CARDS, Set.of(), -1));
        assertEquals(0, candidates.activationDelay("B", CARDS, 1469));
        assertFalse(candidates.ready("B", CARDS, 1469));
        assertEquals("", ReaderProfileMatcher.explicitReference(request(8), history, "B"));
        assertTrue(history.stream().noneMatch(ReaderProfileMatcher.Profile::settled));
    }
    @Test public void pollingSnapshotsKeepFirstQualificationAndCannotRefreshRequestAge() {
        ReaderCandidates candidates = new ReaderCandidates();
        candidates.replace(Map.of("A", 95), "contact", 1, 1199, false, true, 1199, 1199, 1, CARDS, Set.of(), -1);
        var lease = candidates.lease(CARDS, 1199);
        for (long at : new long[]{1239, 1271, 1567, 1860, 2199}) {
            candidates.replace(Map.of("A", 95), "contact", 1, at, false, true, 1199, 1199, 1, CARDS, Set.of(), -1);
            assertEquals(0, candidates.activationDelay("A", CARDS, at));
            assertTrue(candidates.valid(lease, CARDS, at));
            assertEquals(0, candidates.currentSupportDelay("A", "contact", CARDS, at, 1200));
        }
        assertFalse(candidates.replace(Map.of("A", 95), "contact", 1, 2700, false, true, 1199, 1199, 1, CARDS, Set.of(), -1));
        assertEquals(-1, candidates.activationDelay("A", CARDS, 2700));
        assertFalse(candidates.valid(lease, CARDS, 2700));
    }
    @Test public void genuinelyRepeatedRequestRenewsFreshnessWithoutMovingItsQualification() {
        ReaderCandidates candidates = new ReaderCandidates();
        candidates.replace(Map.of("A", 95), "contact", 1, 1199, false, true, 1199, 1199, 1, CARDS, Set.of(), -1);
        var lease = candidates.lease(CARDS, 1200);
        candidates.replace(Map.of("A", 95), "contact", 1, 2300, false, true, 1199, 2300, 1, CARDS, Set.of(), -1);
        assertTrue(candidates.valid(lease, CARDS, 2700));
        assertEquals(0, candidates.currentSupportDelay("A", "contact", CARDS, 2700, 1200));
        assertFalse(candidates.replace(Map.of("A", 95), "contact", 1, 2350, false, true, 2350, 2350, 1, CARDS, Set.of(), -1));
        assertFalse(candidates.replace(Map.of("A", 95), "contact", 1, 2350, false, true, 1199, 2200, 1, CARDS, Set.of(), -1));
    }
    @Test public void withdrawalExecutionEpochAndNewContactInvalidateTheOldLease() {
        ReaderCandidates candidates = new ReaderCandidates();
        candidates.replace(Map.of("A", 95), "contact", 1, 1000, false, true, 1000, 1000, 3, CARDS, Set.of(), -1);
        var lease = candidates.lease(CARDS, 1000);
        candidates.replace(Map.of(), "contact", 2, 1100, false, false, -1, -1, -1, Set.of(), Set.of(), -1);
        assertFalse(candidates.valid(lease, CARDS, 1100));
        assertFalse(candidates.replace(Map.of("A", 95), "contact", 3, 1200, false, true, 1000, 1200, 3, CARDS, Set.of(), -1));
        assertFalse(candidates.replace(Map.of("A", 95), "contact", 3, 1200, false, true, 1200, 1200, 2, CARDS, Set.of(), -1));
        assertTrue(candidates.replace(Map.of("B", 95), "contact", 3, 1200, false, true, 1200, 1200, 4, CARDS, Set.of(), -1));
        assertEquals(0, candidates.activationDelay("B", CARDS, 1200));
        var second = candidates.lease(CARDS, 1200);
        candidates.replace(Map.of(), "next", 1, 1300, false, false, -1, -1, -1, Set.of(), Set.of(), -1);
        assertFalse(candidates.valid(second, CARDS, 1300));
    }
    @Test public void bareFlagsBadTimesAndAmbiguousSetsNeverGrantRequestQualification() {
        for (long[] proof : List.of(new long[]{-1, -1, -1}, new long[]{1001, 1000, 1},
                new long[]{1000, 1001, 1}, new long[]{1000, 1000, -1})) {
            ReaderCandidates c = new ReaderCandidates();
            assertFalse(c.replace(Map.of("A", 95), "contact", 1, 1000, false, true, proof[0], proof[1], proof[2], CARDS, Set.of(), -1));
            assertEquals("", c.choose(CARDS, 1000));
        }
        ReaderCandidates c = new ReaderCandidates();
        assertFalse(c.replace(Map.of("A", 95, "B", 95), "contact", 1, 1000, false, true, 1000, 1000, 1, CARDS, Set.of(), -1));
        assertFalse(c.replace(Map.of("A", 95), "contact", 1, 1000, false, false, 1000, 1000, 1, Set.of(), Set.of(), -1));
        c.replace(Map.of("A", 95), "contact", 1, 1000, false);
        assertEquals(650, c.activationDelay("A", CARDS, 1000));
    }
    @Test public void completePhaseIgnoresPublicTailsAndOldRetriesButKeepsEveryAccess() {
        var stored = new ArrayList<>(request(7));
        stored.add(event(0x26, 25000)); stored.add(new ReaderProfileMatcher.Event(100, 16, 0));
        stored.addAll(request(7));
        assertTrue(ProtocolFeatures.completeRequestMatch(request(7), stored));
        var current = new ArrayList<>(request(7)); current.add(event(0x26, 26000));
        assertTrue(ProtocolFeatures.completeRequestMatch(current, request(7)));
        var longer = new ArrayList<>(request(7)); longer.add(event(0x16108, 41000));
        assertFalse(ProtocolFeatures.completeRequestMatch(request(7), longer));
        assertFalse(ProtocolFeatures.completeRequestMatch(longer, request(7)));
        assertFalse(ReaderProfileMatcher.completeTrialMatch(longer, List.of(trial("A", 7), trial("B", 8)),
            List.of(), "A", "new", 2000, CARDS));
        List<ReaderProfileMatcher.Event> longPhase = new ArrayList<>(); longPhase.add(event(0x52, 1000));
        for (int i = 0; i < 10; i++) longPhase.add(event(0x16010 + i, 21000 + i * 20000));
        assertFalse("Similarity's sliding windows cannot complete a truncated long access phase",
            ProtocolFeatures.completeRequestMatch(longPhase.subList(0, 8), longPhase));
    }
    @Test public void unknownCardsDoNotBlockButUnknownOperandsPollingAndKnownCompetitorsStillDo() {
        var both = List.of(trial("A", 7), trial("B", 8));
        // 0.9.13: unknown B is recorded diagnostically; known A remains an unconfirmed trial.
        assertEquals("A", ReaderProfileMatcher.completeRequestCandidate(request(7), List.of(trial("A", 7)), List.of(), "new", 2000, CARDS));
        assertEquals("", ReaderProfileMatcher.completeRequestCandidate(request(7), List.of(trial("A", 7), trial("B", 7)), List.of(), "new", 2000, CARDS));
        for (var insufficient : List.of(List.of(event(0x52, 1000)),
                List.of(event(0x52, 1000), event(0x26, 21000)), List.of(event(0x52, 1000), event(0x60, 21000))))
            assertEquals("", ReaderProfileMatcher.completeRequestCandidate(insufficient, both, List.of(), "new", 2000, CARDS));
        assertEquals("", ReaderProfileMatcher.completeRequestCandidate(request(7), both, List.of(), "old:A", 2000, CARDS));
    }
    @Test public void unusableDifferentOperandTemplatesDoNotBlockTheKnownCompleteRequest() {
        for (var incomplete : List.of(List.of(event(0x16008, 21000)),
                List.of(event(0x52, 21000), event(0x16008, 21000)),
                List.of(event(0x52, 22000), event(0x16008, 21000)),
                List.of(event(0x52, 1000), event(0x16008, 1001001)))) {
            var rival = new ReaderProfileMatcher.Profile("B", incomplete, false, 1000, "old:B",
                EvidenceIdentity.Origin.EXPLORATION, true);
            assertEquals("A", ReaderProfileMatcher.completeRequestCandidate(request(7), List.of(trial("A", 7), rival),
                List.of(), "new", 2000, CARDS));
            assertEquals("", ReaderProfileMatcher.completeRequestCandidate(incomplete, List.of(trial("A", 7), rival),
                List.of(), "new", 2000, CARDS));
        }
    }
    @Test public void aNewKnownOperandOrTechnologyInvalidatesButOpaquePollingDoesNot() {
        assertTrue(ReaderProfileMatcher.compatibleRequestUpdate(List.of(event(0x26, 51000)), request(7)));
        assertTrue(ReaderProfileMatcher.compatibleRequestUpdate(List.of(event(0, 51000)), request(7)));
        assertFalse(ReaderProfileMatcher.compatibleRequestUpdate(List.of(event(0x16008, 51000)), request(7)));
        assertFalse(ReaderProfileMatcher.compatibleRequestUpdate(List.of(event(0x16107, 51000)), request(7)));
        assertFalse(ReaderProfileMatcher.compatibleRequestUpdate(List.of(new ReaderProfileMatcher.Event(107, 9, 51000)), request(7)));
    }
    @Test public void historicallyStoredModelTrialNeverGainsTheNewRequestQualification() {
        assertThrows(IllegalArgumentException.class, () -> new ReaderProfileMatcher.Profile("A", request(7), false, 1000,
            "old:model", EvidenceIdentity.Origin.MODEL, true));
        var inherited = new ReaderProfileMatcher.Profile("A", request(7), false, 1000, "old:model",
            EvidenceIdentity.Origin.MODEL, false);
        assertFalse(ReaderProfileMatcher.trialAvailable(inherited, 2000));
        assertEquals("", ReaderProfileMatcher.completeRequestCandidate(request(7), List.of(inherited, trial("B", 8)),
            List.of(), "new", 2000, CARDS));
    }
    @Test public void repeatedWholeUnitsKeepEveryAnchorOperandAndInteriorTiming() {
        var repeated = List.of(event(0x52, 1000), event(0x16007, 21000), event(0x52, 41000), event(0x16007, 61000));
        assertTrue(ProtocolFeatures.completeRequestMatch(repeated, request(7)));
        assertTrue(ProtocolFeatures.completeRequestMatch(request(7), repeated));
        assertFalse(ProtocolFeatures.completeRequestMatch(List.of(event(0x52, 1000), event(0x16007, 21000),
            event(0x16007, 41000)), request(7)));
        assertFalse(ProtocolFeatures.completeRequestMatch(request(7), List.of(event(0x52, 1000),
            event(0x16007, 21000), event(0x16007, 41000))));
        assertFalse(ProtocolFeatures.completeRequestMatch(List.of(event(0x52, 1000), event(0x16007, 21000),
            event(0x52, 41000), event(0x16008, 61000)), request(7)));
        assertFalse(ProtocolFeatures.completeRequestMatch(List.of(event(0x52, 1000), event(0x16007, 21000),
            event(0x52, 41000), event(0x16007, 62000)), request(7)));
        var thirdTech = new ArrayList<>(repeated); thirdTech.set(3, new ReaderProfileMatcher.Event(107, 9, 61000, 0x16007));
        assertFalse(ProtocolFeatures.completeRequestMatch(thirdTech, request(7)));
    }
    @Test public void historicalIncompleteTailIsUnavailableButDoesNotEraseAnEarlierCompletePhase() {
        var history = new ArrayList<>(request(7)); history.add(new ReaderProfileMatcher.Event(100, 16, 0));
        history.add(event(0x16008, 21000));
        assertTrue(ProtocolFeatures.hasCompleteRequestPhase(history));
        assertTrue(ProtocolFeatures.completeRequestMatch(request(7), history));
        assertFalse(ProtocolFeatures.completeRequestMatch(history, history));
        assertFalse(ProtocolFeatures.completeRequestMatch(history, request(7)));
    }
    @Test public void newKnownShortAnchoredPrefixCanWaitButUnanchoredAccessCannot() {
        var whole = new ArrayList<>(request(7)); whole.add(event(0x16108, 41000));
        assertTrue(ProtocolFeatures.compatibleRequestPrefix(request(7), whole));
        assertFalse(ProtocolFeatures.compatibleRequestPrefix(List.of(event(0x16007, 21000)), whole));
        assertFalse(ProtocolFeatures.compatibleRequestPrefix(List.of(event(0x52, 1000), event(0x16008, 21000)), whole));
    }
}
