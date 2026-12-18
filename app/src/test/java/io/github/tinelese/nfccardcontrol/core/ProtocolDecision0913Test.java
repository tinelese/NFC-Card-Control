package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ProtocolDecision0913Test {
    private static final Set<String> CARDS = Set.of("A", "B");
    private static List<ReaderProfileMatcher.Event> unit(int operand, long gap) {
        return List.of(new ReaderProfileMatcher.Event(103, 9, 1000, 0x52),
            new ReaderProfileMatcher.Event(103, 9, 1000 + gap, 0x16000 + operand));
    }
    private static ReaderProfileMatcher.Profile trial(String aid, int operand) {
        return new ReaderProfileMatcher.Profile(aid, unit(operand, 20000), false, 1000,
            "prior:" + aid, EvidenceIdentity.Origin.EXPLORATION, true);
    }
    private static ReaderProfileMatcher.RequestDecision inspect(List<ReaderProfileMatcher.Event> events,
                                                                 List<ReaderProfileMatcher.Profile> histories) {
        return ReaderProfileMatcher.completeRequestDecision(events, histories, List.of(), "current", 2000, CARDS);
    }
    @Test public void unknownCardsRemainDiagnosticAndCannotTurnAnUnavailableTargetIntoATrial() {
        var missing = inspect(unit(7, 20000), List.of(trial("A", 7)));
        assertEquals(ReaderProfileMatcher.RequestReason.EXACT_MATCH, missing.reason());
        assertEquals(Set.of("B"), missing.missingCoverage()); assertEquals("A", missing.aid());
        var model = new ReaderProfileMatcher.Profile("B", unit(8, 20000), false, 1000,
            "old:model", EvidenceIdentity.Origin.MODEL, false);
        var withUnknown = inspect(unit(7, 20000), List.of(trial("A", 7), model));
        assertEquals("A", withUnknown.aid()); assertEquals(Set.of("B"), withUnknown.missingCoverage());
        var unavailable = inspect(unit(8, 20000), List.of(model));
        assertEquals(ReaderProfileMatcher.RequestReason.SOURCE_UNAVAILABLE, unavailable.reason());
        assertEquals(new ReaderProfileMatcher.RelationCounts(0, 0, 1), unavailable.relations().get("B"));
        assertEquals(CARDS, unavailable.missingCoverage()); assertEquals("", unavailable.aid());
        assertEquals(ReaderProfileMatcher.RequestReason.MISSING_COVERAGE, inspect(unit(7, 20000), List.of()).reason());
    }
    @Test public void incompleteUnknownDetailsTimingAndCompetingRequestsRemainDistinct() {
        var both = List.of(trial("A", 7), trial("B", 8));
        assertEquals(ReaderProfileMatcher.RequestReason.INCOMPLETE_REQUEST,
            inspect(unit(7, 20000).subList(1, 2), both).reason());
        assertEquals(ReaderProfileMatcher.RequestReason.UNKNOWN_DETAILS, inspect(unit(9, 20000), both).reason());
        assertEquals(ReaderProfileMatcher.RequestReason.TIMING_OR_SEQUENCE, inspect(unit(7, 22000), both).reason());
        var competing = inspect(unit(7, 20000), List.of(trial("A", 7), trial("B", 7)));
        assertEquals(ReaderProfileMatcher.RequestReason.COMPETING_REQUEST, competing.reason());
        assertEquals(CARDS, competing.conflictingAids()); assertEquals("", competing.aid());
    }
    @Test public void completeDecisionUsesTheSameQualificationWithoutAddingSupport() {
        var histories = List.of(trial("A", 7), trial("B", 8));
        var decision = inspect(unit(8, 20000), histories);
        assertEquals(ReaderProfileMatcher.RequestReason.EXACT_MATCH, decision.reason()); assertEquals("B", decision.aid());
        assertEquals(new ReaderProfileMatcher.RelationCounts(1, 1, 0), decision.relations().get("B"));
        assertTrue(ReaderProfileMatcher.completeTrialMatch(unit(8, 20000), histories, List.of(), "B", "current", 2000, CARDS));
        assertFalse(ReaderProfileMatcher.analyze(unit(8, 20000), histories, "current").evidenceReady());
        assertEquals("", ReaderProfileMatcher.explicitReference(unit(8, 20000), histories, "B"));
    }
    @Test public void diagnosticCardListsAreBoundedWithoutDroppingMissingCoverageFromTheDecision() {
        Set<String> many = new TreeSet<>(); for (int i = 0; i < 40; i++) many.add("card" + i);
        var decision = ReaderProfileMatcher.completeRequestDecision(unit(7, 20000), List.of(), List.of(), "current", 2000, many);
        assertEquals("", decision.aid()); assertEquals(16, decision.missingCoverage().size());
        assertEquals(16, decision.relations().size());
    }
    @Test public void scoreAndMatureReadinessDoNotCreateACompleteRequestCapability() {
        ReaderCandidates candidates = new ReaderCandidates();
        candidates.replace(Map.of("B", 100), "contact", 1, 1000, true);
        assertTrue(candidates.ready("B", CARDS, 1000));
        assertNull(candidates.completeRequestLease("B", "contact", CARDS, 1000));
        assertFalse(candidates.validCompleteRequest(null, CARDS, 1000));
    }
    @Test public void independentWholeRequestTimingIsDiagnosedWithoutMatureReadiness() {
        var a = trial("A", 7);
        var second = new ReaderProfileMatcher.Profile("A", unit(7, 24000), false, 1100,
            "another:A", EvidenceIdentity.Origin.EXPLORATION, true);
        var histories = List.of(a, second, trial("B", 8));
        var decision = inspect(unit(7, 22000), histories);
        assertEquals(ReaderProfileMatcher.RequestReason.ADAPTIVE_MATCH, decision.reason()); assertEquals("A", decision.aid());
        assertFalse(ReaderProfileMatcher.analyze(unit(7, 22000), histories, "current").evidenceReady());
        assertEquals("", ReaderProfileMatcher.explicitReference(unit(7, 22000), histories, "A"));
    }
    @Test public void completeCapabilityBindsTheOriginalNativeCardDomainAtEveryEntryPoint() {
        ReaderCandidates c = new ReaderCandidates();
        assertTrue(c.replace(Map.of("B", 95), "contact", 3, 1000, false, true, 1000, 1000, 2, CARDS, Set.of(), -1));
        var capability = c.completeRequestLease("B", "contact", CARDS, 1000);
        assertNotNull(capability); assertEquals("B", capability.aid()); assertEquals("contact", capability.contact());
        assertEquals(3, capability.snapshotRevision()); assertEquals(c.revision(), capability.revision());
        assertEquals(2, capability.requestEpoch()); assertEquals(1000, capability.qualifiedAt());
        assertEquals(1000, capability.requestObservedAt()); assertTrue(c.validCompleteRequest(capability, CARDS, 1000));
        assertFalse(c.ready("B", CARDS, 1000));
        var oldLease = c.lease(CARDS, 1000); var fused = c.fusedLease("B", CARDS, 1000);
        for (var changed : List.of(Set.of("A", "B", "C"), Set.of("B"))) {
            assertNull(c.completeRequestLease("B", "contact", changed, 1001));
            assertFalse(c.validCompleteRequest(capability, changed, 1001));
            assertEquals("", c.choose(changed, 1001)); assertTrue(c.snapshot(changed, 1001).isEmpty());
            assertEquals(-1, c.activationDelay("B", changed, 1001));
            assertEquals(-1, c.currentSupportDelay("B", "contact", changed, 1001, 1001));
            assertFalse(c.supportsCurrent("B", "contact", changed, 1001));
            assertFalse(c.valid(oldLease, changed, 1001)); assertFalse(c.valid(fused, changed, 1001));
            assertEquals("", c.fusedLease("B", changed, 1001).aid());
        }
        assertNull(c.completeRequestLease("B", "other", CARDS, 1001));
        assertNull(c.completeRequestLease("A", "contact", CARDS, 1001));
        assertFalse(new ReaderCandidates().validCompleteRequest(capability, CARDS, 1001));
    }
    @Test public void heartbeatAndNewReceiveCannotExtendAnAlreadyIssuedCapability() {
        ReaderCandidates c = new ReaderCandidates();
        c.replace(Map.of("B", 95), "contact", 3, 1000, false, true, 1000, 1000, 2, CARDS, Set.of(), -1);
        var original = c.completeRequestLease("B", "contact", CARDS, 1000);
        assertFalse(c.replace(Map.of("B", 95), "contact", 3, 1400, false, true, 1000, 1000, 2, CARDS, Set.of(), -1));
        assertTrue(c.validCompleteRequest(original, CARDS, 1400));
        assertFalse(c.replace(Map.of("B", 95), "contact", 3, 2000, false, true, 1000, 2000, 2, CARDS, Set.of(), -1));
        var renewed = c.completeRequestLease("B", "contact", CARDS, 2000);
        assertEquals(1000, original.requestObservedAt()); assertEquals(2000, renewed.requestObservedAt());
        assertTrue(c.validCompleteRequest(original, CARDS, 2500));
        assertFalse(c.validCompleteRequest(original, CARDS, 2501));
        assertTrue(c.validCompleteRequest(renewed, CARDS, 2501));
        assertFalse(c.validCompleteRequest(renewed, CARDS, 1999));
        assertNull(c.completeRequestLease("B", "contact", CARDS, 3501));
    }
    @Test public void withdrawalEpochRevisionContactAndClearRevokeIssuedCapabilities() {
        ReaderCandidates c = new ReaderCandidates();
        c.replace(Map.of("B", 95), "contact", 3, 1000, false, true, 1000, 1000, 2, CARDS, Set.of(), -1);
        var first = c.completeRequestLease("B", "contact", CARDS, 1000);
        c.replace(Map.of("B", 95), "contact", 4, 1100, false, true, 1000, 1100, 2, CARDS, Set.of(), -1);
        assertFalse(c.validCompleteRequest(first, CARDS, 1100));
        var next = c.completeRequestLease("B", "contact", CARDS, 1100);
        c.replace(Map.of(), "contact", 5, 1200);
        assertFalse(c.validCompleteRequest(next, CARDS, 1200));
        assertFalse(c.replace(Map.of("B", 95), "contact", 6, 1300, false, true, 1000, 1300, 2, CARDS, Set.of(), -1));
        assertTrue(c.replace(Map.of("A", 95), "contact", 6, 1300, false, true, 1300, 1300, 3, CARDS, Set.of(), -1));
        var changed = c.completeRequestLease("A", "contact", CARDS, 1300);
        c.replace(Map.of("A", 95), "next-contact", 1, 1400, false, true, 1400, 1400, 1, CARDS, Set.of(), -1);
        assertFalse(c.validCompleteRequest(changed, CARDS, 1400));
        var finalLease = c.completeRequestLease("A", "next-contact", CARDS, 1400); c.clear();
        assertFalse(c.validCompleteRequest(finalLease, CARDS, 1400));
    }
    @Test public void missingDomainAndHiddenExtraCandidatesCannotManufactureCompleteness() {
        ReaderCandidates c = new ReaderCandidates();
        assertFalse(c.replace(Map.of("B", 95), "contact", 1, 1000, false, true, 1000, 1000, 1, Set.of(), Set.of(), -1));
        assertFalse(c.replace(Map.of("B", 95), "contact", 1, 1000, false, true, 1000, 1000, 1, Set.of("A"), Set.of(), -1));
        assertFalse(c.replace(Map.of("B", 95, "A", 79), "contact", 1, 1000, false, true, 1000, 1000, 1, CARDS, Set.of(), -1));
        assertFalse(c.replace(Map.of("B", 95), "contact", 1, 1000, false, false, -1, -1, -1, CARDS, Set.of(), -1));
        assertNull(c.completeRequestLease("B", "contact", CARDS, 1000));
    }
    @Test public void globalCapacityKeepsTheOnlyCardRequestBeforeRemovingRedundantIndependentRows() {
        List<ReaderProfileMatcher.Profile> profiles = new ArrayList<>();
        var rare = new ReaderProfileMatcher.Profile("A", unit(11, 20000), true, 1000,
            "rare", EvidenceIdentity.Origin.MANUAL);
        profiles.add(rare);
        for (int i = 0; i < 120; i++) profiles.add(new ReaderProfileMatcher.Profile("card" + i / 14,
            unit(7, 20000), true, 1001 + i, "common:" + i, EvidenceIdentity.Origin.MANUAL));
        ReaderProfileMatcher.trim(profiles);
        assertEquals(120, profiles.size()); assertTrue(profiles.contains(rare));
        for (String aid : profiles.stream().map(ReaderProfileMatcher.Profile::aid).distinct().toList())
            assertTrue(profiles.stream().filter(p -> aid.equals(p.aid())).count() <= 15);
    }
    @Test public void retentionCannotSpendTheLastTwoIndependentContactsOrAUniqueOperand() {
        long wall = 2000;
        var a = trial("A", 7); var sameContact = new ReaderProfileMatcher.Profile("A", unit(7, 20000),
            false, 1001, a.contact(), EvidenceIdentity.Origin.EXPLORATION, true);
        var second = new ReaderProfileMatcher.Profile("A", unit(7, 24000), false, 1002,
            "second", EvidenceIdentity.Origin.EXPLORATION, true);
        var third = new ReaderProfileMatcher.Profile("A", unit(7, 22000), false, 1003,
            "third", EvidenceIdentity.Origin.EXPLORATION, true);
        assertNull(ReaderProfileMatcher.redundantRequest(List.of(a, sameContact, second), wall));
        assertNull(ReaderProfileMatcher.redundantRequest(List.of(a, second, trial("A", 11)), wall));
        var kept = new ArrayList<>(List.of(a, second, third));
        var redundant = ReaderProfileMatcher.redundantRequest(kept, wall);
        assertNotNull(redundant); kept.remove(redundant);
        assertEquals(2, kept.stream().map(ReaderProfileMatcher.Profile::contact).distinct().count());
        assertNull(ReaderProfileMatcher.redundantRequest(kept, wall));
    }
    @Test public void unavailableDiagnosticsDistinguishSourceAgeContactAndClockWithoutGrantingSupport() {
        var rows = List.of(
            new ReaderProfileMatcher.Profile("A", unit(7, 20000), false, 1000, "model", EvidenceIdentity.Origin.MODEL, false),
            new ReaderProfileMatcher.Profile("A", unit(7, 20000), false, 1000, "unconfirmed", EvidenceIdentity.Origin.UNATTRIBUTED, false),
            new ReaderProfileMatcher.Profile("A", unit(7, 20000), false, 1000, "expired", EvidenceIdentity.Origin.EXPLORATION, true),
            new ReaderProfileMatcher.Profile("A", unit(7, 20000), false, ReaderProfileMatcher.TRIAL_MAX_AGE_MS + 2001,
                "future", EvidenceIdentity.Origin.EXPLORATION, true),
            new ReaderProfileMatcher.Profile("A", unit(7, 20000), false, ReaderProfileMatcher.TRIAL_MAX_AGE_MS + 1000,
                "current", EvidenceIdentity.Origin.EXPLORATION, true));
        var result = ReaderProfileMatcher.completeRequestDecision(unit(7, 20000), rows, List.of(),
            "current", ReaderProfileMatcher.TRIAL_MAX_AGE_MS + 2000, CARDS);
        assertEquals("", result.aid()); assertEquals(ReaderProfileMatcher.RequestReason.SOURCE_UNAVAILABLE, result.reason());
        for (var reason : List.of(ReaderProfileMatcher.UnavailableReason.MODEL, ReaderProfileMatcher.UnavailableReason.SOURCE_UNCONFIRMED,
                ReaderProfileMatcher.UnavailableReason.EXPIRED, ReaderProfileMatcher.UnavailableReason.FUTURE_TIME,
                ReaderProfileMatcher.UnavailableReason.SAME_CONTACT)) assertEquals(Integer.valueOf(1), result.unavailableReasons().get(reason));
        assertTrue(result.summary().indexOf("不可用原因") < result.summary().indexOf("模板未知"));
    }
    @Test public void aMatureReferenceCannotTeachThroughAKnownTrialOrUnfinishedRivalRequest() {
        var current = unit(7, 20000);
        var teacher = new ReaderProfileMatcher.Profile("A", current, true, 1000, "manual:A", EvidenceIdentity.Origin.MANUAL);
        var longRequest = new ArrayList<>(current);
        longRequest.add(new ReaderProfileMatcher.Event(103, 9, 41000, 0x52));
        longRequest.add(new ReaderProfileMatcher.Event(103, 9, 61000, 0x16009));
        for (var events : List.of(current, longRequest)) {
            var rival = new ReaderProfileMatcher.Profile("B", events, false, 1000, "trial:B", EvidenceIdentity.Origin.EXPLORATION, true);
            assertTrue(ReaderProfileMatcher.analyze(current, List.of(teacher), "current").evidenceReady());
            assertEquals(ReaderProfileMatcher.RequestReason.COMPETING_REQUEST,
                ReaderProfileMatcher.completeRequestDecision(current, List.of(rival), List.of(teacher), "current", 2000, CARDS).reason());
            assertEquals(events.size() == current.size() ? CARDS : Set.of("A"),
                ReaderProfileMatcher.completeRequestDecision(current, List.of(rival), List.of(teacher), "current", 2000, CARDS).completeMatches());
            assertEquals("", ReaderProfileMatcher.explicitReference(current, List.of(teacher), List.of(rival), "A", "current", 2000, CARDS));
            assertEquals("manual:A", teacher.contact()); assertTrue(teacher.explicitContact());
        }
        assertEquals("manual:A", ReaderProfileMatcher.explicitReference(current, List.of(teacher),
            List.of(trial("B", 8)), "A", "current", 2000, CARDS));
    }
    @Test public void unavailableOrCurrentContactRivalsCannotRevokeAnOtherwiseValidReference() {
        long wall = ReaderProfileMatcher.TRIAL_MAX_AGE_MS + 2000;
        var current = unit(7, 20000);
        var teacher = new ReaderProfileMatcher.Profile("A", current, true, wall - 1000, "manual:A", EvidenceIdentity.Origin.MANUAL);
        var rivals = List.of(
            new ReaderProfileMatcher.Profile("B", current, false, wall - 1000, "model", EvidenceIdentity.Origin.MODEL, false),
            new ReaderProfileMatcher.Profile("B", current, false, 1000, "expired", EvidenceIdentity.Origin.EXPLORATION, true),
            new ReaderProfileMatcher.Profile("B", current, false, wall + 1, "future", EvidenceIdentity.Origin.EXPLORATION, true),
            new ReaderProfileMatcher.Profile("B", current, false, wall - 1000, "current", EvidenceIdentity.Origin.EXPLORATION, true));
        for (var rival : rivals) assertEquals("manual:A", ReaderProfileMatcher.explicitReference(current,
            List.of(teacher), List.of(rival), "A", "current", wall, CARDS));
    }
    @Test public void incompletePrimaryDiagnosticDoesNotHideAKnownAccessTailConflict() {
        var full = new ArrayList<>(unit(7, 20000)); full.add(new ReaderProfileMatcher.Event(103, 9, 41000, 0x16009));
        var tail = full.subList(1, full.size());
        var teacher = new ReaderProfileMatcher.Profile("A", full, true, 1000, "manual:A", EvidenceIdentity.Origin.MANUAL);
        var rival = new ReaderProfileMatcher.Profile("B", full, false, 1000, "trial:B", EvidenceIdentity.Origin.EXPLORATION, true);
        assertFalse("An unanchored suffix is a clue, not complete typed readiness",
            ReaderProfileMatcher.analyze(tail, List.of(teacher), "current").evidenceReady());
        var decision = ReaderProfileMatcher.completeRequestDecision(tail, List.of(rival), List.of(teacher), "current", 2000, CARDS);
        assertEquals(ReaderProfileMatcher.RequestReason.INCOMPLETE_REQUEST, decision.reason());
        assertTrue(decision.conflict()); assertEquals(CARDS, decision.conflictingAids());
        assertEquals("", ReaderProfileMatcher.explicitReference(tail, List.of(teacher), List.of(rival), "A", "current", 2000, CARDS));
    }
    @Test public void knownConflictOutlivesPositiveScoresAndCannotBeClearedByLegacyHints() {
        ReaderCandidates c = new ReaderCandidates();
        assertTrue(c.replace(Map.of("A", 98), "current", 1, 1000, false, false, -1, -1, -1, CARDS, CARDS, 1000));
        assertEquals(CARDS, c.requestConflicts("current", CARDS)); assertEquals(1000, c.requestConflictAt());
        assertEquals(Map.of("A", 98), c.snapshot(CARDS, 1000)); assertEquals("", c.choose(CARDS, 1000));
        assertFalse(c.ready("A", CARDS, 1000)); assertFalse(c.supportsCurrent("A", "current", CARDS, 1000));
        assertNull(c.completeRequestLease("A", "current", CARDS, 1000));
        var fused = c.fusedLease("A", CARDS, 1000); assertEquals("A", fused.aid());
        assertTrue(c.valid(fused, CARDS, 1000)); assertEquals("", c.fusedLease("B", CARDS, 1000).aid());
        c.offer(Map.of("B", 100), false, 1100); assertEquals(CARDS, c.requestConflicts("current", CARDS));
        assertFalse(c.replace(Map.of("A", 98), "current", 1, 2000, false, false, -1, -1, -1, CARDS, CARDS, 1000));
        assertEquals(1000, c.requestConflictAt());
        assertEquals(CARDS, c.requestConflicts("current", CARDS)); assertTrue(c.snapshot(CARDS, 2501).isEmpty());
        assertEquals("", c.choose(CARDS, 2501)); assertFalse(c.valid(fused, CARDS, 2501));
        assertEquals("", c.fusedLease("A", CARDS, 2501).aid());
        assertTrue(c.replace(Map.of(), "current", 2, 2600));
        assertEquals(CARDS, c.requestConflicts("current", CARDS));
        assertTrue(c.snapshot(CARDS, 2600).isEmpty()); c.clear(); assertTrue(c.requestConflicts("current", CARDS).isEmpty());
    }
    @Test public void conflictContractCannotForgeReadinessDomainOrExtraCandidateScores() {
        for (var conflicts : List.of(Set.of("A"), Set.of("A", "C"))) {
            ReaderCandidates c = new ReaderCandidates();
            assertFalse(c.replace(Map.of("A", 98), "current", 1, 1000, false, false, -1, -1, -1, CARDS, conflicts, 1000));
        }
        ReaderCandidates c = new ReaderCandidates();
        assertFalse(c.replace(Map.of("A", 98), "current", 1, 1000, true, false, -1, -1, -1, CARDS, CARDS, 1000));
        assertFalse(c.replace(Map.of("A", 98), "current", 1, 1000, false, true, 1000, 1000, 1, CARDS, CARDS, 1000));
        assertFalse(c.replace(Map.of("A", 98), "current", 1, 1000, false, false, -1, -1, -1, CARDS, CARDS, 1001));
        c.replace(Map.of("A", 98), "current", 1, 1000, false, false, -1, -1, -1, CARDS, CARDS, 1000);
        assertTrue(c.requestConflicts("other", CARDS).isEmpty()); assertTrue(c.requestConflicts("current", Set.of("A", "B", "C")).isEmpty());
        assertFalse(c.replace(Map.of("A", 98), "current", 2, 1100, false, false, -1, -1, -1, CARDS, CARDS, 999));
        c.replace(Map.of("B", 95), "current", 3, 1200, false, true, 1200, 1200, 3, CARDS, Set.of(), -1);
        assertTrue(c.requestConflicts("current", CARDS).isEmpty()); assertEquals("B", c.choose(CARDS, 1200));
    }
    @Test public void anIncompleteRequestClassificationDoesNotByItselfRevokeAnUncontestedExplicitReference() {
        var untyped = List.of(new ReaderProfileMatcher.Event(103, 9, 1000, 0x52),
            new ReaderProfileMatcher.Event(103, 9, 21000, 0x60));
        var teacher = new ReaderProfileMatcher.Profile("A", untyped, true, 1000, "manual:untyped", EvidenceIdentity.Origin.MANUAL);
        assertEquals("manual:untyped", ReaderProfileMatcher.explicitReference(untyped, List.of(teacher), "A"));
        var decision = ReaderProfileMatcher.completeRequestDecision(untyped, List.of(), List.of(teacher), "current", 2000, CARDS);
        assertEquals(ReaderProfileMatcher.RequestReason.INCOMPLETE_REQUEST, decision.reason()); assertFalse(decision.conflict());
        assertEquals("manual:untyped", ReaderProfileMatcher.explicitReference(untyped, List.of(teacher), List.of(), "A", "current", 2000, CARDS));
    }
}
