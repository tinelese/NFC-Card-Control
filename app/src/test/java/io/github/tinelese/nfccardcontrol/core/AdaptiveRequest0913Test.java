package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Synthetic request measurements; no assertion represents a reader or gate outcome. */
public class AdaptiveRequest0913Test {
    private static final long WALL = 2_000_000_000_000L, NOW = WALL + 1000;
    private static final Set<String> CARDS = Set.of("A", "B");
    private static ReaderProfileMatcher.Event event(int command, long at) {
        return new ReaderProfileMatcher.Event(103, 9, at, command);
    }
    private static List<ReaderProfileMatcher.Event> phase(long gap, int operand) {
        return List.of(event(0x52, 1000), event(0x16000 + operand, 1000 + gap));
    }
    private static List<ReaderProfileMatcher.Event> twoRequests(long first, long second) {
        return List.of(event(0x52, 1000), event(0x16007, 1000 + first), event(0x16009, 1000 + first + second));
    }
    private static List<ReaderProfileMatcher.Event> phases(List<ReaderProfileMatcher.Event> first,
                                                          List<ReaderProfileMatcher.Event> second) {
        var result = new ArrayList<>(first);
        result.add(new ReaderProfileMatcher.Event(100, 16, 0)); result.addAll(second);
        return result;
    }
    private static ReaderProfileMatcher.Profile trial(String aid, String contact, List<ReaderProfileMatcher.Event> events) {
        return new ReaderProfileMatcher.Profile(aid, events, false, WALL, contact, EvidenceIdentity.Origin.EXPLORATION, true);
    }
    private static ReaderProfileMatcher.Profile rival() { return trial("B", "rival", phase(22000, 8)); }
    private static List<ReaderProfileMatcher.Profile> history(List<ReaderProfileMatcher.Event> first,
                                                             List<ReaderProfileMatcher.Event> second) {
        return List.of(trial("A", "one", first), trial("A", "two", second), rival());
    }
    private static List<ReaderProfileMatcher.Profile> history() { return history(phase(20000, 7), phase(24000, 7)); }
    private static String candidate(List<ReaderProfileMatcher.Event> current, List<ReaderProfileMatcher.Profile> observed) {
        return ReaderProfileMatcher.completeRequestCandidate(current, observed, List.of(), "current", NOW, CARDS);
    }

    @Test public void independentlyMeasuredFullRequestQualifiesBetweenStrictTemplatesWithoutBecomingMature() {
        var current = phase(22000, 7); var observed = history();
        assertFalse(ProtocolFeatures.completeRequestMatch(current, observed.get(0).events()));
        assertFalse(ProtocolFeatures.completeRequestMatch(current, observed.get(1).events()));
        assertEquals("A", ReaderProfileMatcher.trialCandidate(current, observed, List.of(), "current", NOW));
        // This existing API is the regression oracle on 0.9.12 as well; the old
        // implementation returns empty, rather than failing due to a missing API.
        assertEquals("A", candidate(current, observed));
        assertTrue(ReaderProfileMatcher.completeTrialMatch(current, observed, List.of(), "A", "current", NOW, CARDS));
        assertFalse(ReaderProfileMatcher.analyze(current, observed, "current").evidenceReady());
        assertEquals("", ReaderProfileMatcher.explicitReference(current, observed, "A"));
        assertTrue(observed.stream().noneMatch(ReaderProfileMatcher.Profile::settled));
        assertTrue(observed.stream().allMatch(p -> p.wall() == WALL && p.lastSeen() == WALL));
    }

    @Test public void learnedDispersionCannotExtrapolateBeyondMeasuredRequestTiming() {
        // The 24ms observation keeps its exact 1% measurement tolerance.
        assertEquals("A", candidate(phase(24240, 7), history()));
        assertEquals("", candidate(phase(24241, 7), history()));
        assertEquals("", candidate(phase(27500, 7), history()));
        assertEquals("", candidate(phase(22000, 7), history(phase(20000, 7), phase(20000, 7))));
        assertEquals("", candidate(phase(50000, 7), history(phase(20000, 7), phase(80000, 7))));
    }

    @Test public void repeatedRowsAndRepeatedPhasesInOneContactCannotSupplyTwoTimingMeasurements() {
        var current = phase(22000, 7);
        assertEquals("", candidate(current, List.of(trial("A", "one", phase(20000, 7)),
            trial("A", "one", phase(24000, 7)), rival())));
        assertEquals("", candidate(current, List.of(trial("A", "one", phases(phase(20000, 7), phase(24000, 7))), rival())));
        var settled = new ReaderProfileMatcher.Profile("A", phase(24000, 7), true, WALL, "one", EvidenceIdentity.Origin.PASSIVE);
        assertEquals("", ReaderProfileMatcher.completeRequestCandidate(current,
            List.of(trial("A", "one", phase(20000, 7)), rival()), List.of(settled), "current", NOW, CARDS));
        assertEquals("", ReaderProfileMatcher.completeRequestCandidate(current, history(), List.of(), "one", NOW, CARDS));
    }

    @Test public void conflictingSnapshotsOfOneContactCannotChooseAnEnvelopeByInputOrder() {
        var first = trial("A", "one", phase(20000, 7));
        var conflicting = trial("A", "one", phase(24000, 7));
        var other = trial("A", "two", phase(20000, 7));
        assertEquals("", candidate(phase(22000, 7), List.of(first, conflicting, other, rival())));
        assertEquals("", candidate(phase(22000, 7), List.of(conflicting, first, other, rival())));
        assertEquals("A", candidate(phase(22000, 7), List.of(first, first,
            trial("A", "two", phase(24000, 7)), rival())));
        assertEquals("A", candidate(phase(22000, 7), List.of(first, conflicting, other,
            trial("A", "three", phase(24000, 7)), rival())));
    }

    @Test public void independentlyObservedAndLabelSupportingContactsCanShareAWholeRequestEnvelope() {
        var settled = new ReaderProfileMatcher.Profile("A", phase(24000, 7), true, WALL, "two", EvidenceIdentity.Origin.PASSIVE);
        var observed = List.of(trial("A", "one", phase(20000, 7)), rival());
        assertEquals("A", ReaderProfileMatcher.completeRequestCandidate(phase(22000, 7), observed,
            List.of(settled), "current", NOW, CARDS));
        assertEquals("", ReaderProfileMatcher.explicitReference(phase(22000, 7), List.of(settled), "A"));
    }

    @Test public void unavailableFutureAndModelSourcesCannotWidenTheEnvelope() {
        var events = phase(24000, 7);
        var unavailable = List.of(
            new ReaderProfileMatcher.Profile("A", events, false, NOW + 1, "future", EvidenceIdentity.Origin.EXPLORATION, true),
            new ReaderProfileMatcher.Profile("A", events, false, WALL, "future-seen", EvidenceIdentity.Origin.EXPLORATION, true, NOW + 1),
            new ReaderProfileMatcher.Profile("A", events, true, NOW + 1, "future-explicit", EvidenceIdentity.Origin.MANUAL),
            new ReaderProfileMatcher.Profile("A", events, false, NOW - ReaderProfileMatcher.TRIAL_MAX_AGE_MS - 1,
                "expired", EvidenceIdentity.Origin.EXPLORATION, true),
            new ReaderProfileMatcher.Profile("A", events, true, WALL, "model", EvidenceIdentity.Origin.MODEL),
            new ReaderProfileMatcher.Profile("A", events, true, WALL, "", EvidenceIdentity.Origin.PASSIVE));
        for (var bad : unavailable) {
            assertEquals(bad.contact(), "", candidate(phase(22000, 7),
                List.of(trial("A", "one", phase(20000, 7)), bad, rival())));
            assertEquals(bad.contact(), "", ReaderProfileMatcher.completeRequestCandidate(phase(22000, 7),
                List.of(trial("A", "one", phase(20000, 7)), rival()), List.of(bad), "current", NOW, CARDS));
        }
    }

    @Test public void missingAnchorOperandsUnknownDetailsAndTechnologyNeverBecomeTimingAdaptation() {
        for (var invalid : List.of(
                List.of(event(0x16007, 23000)),
                List.of(event(0x16007, 1000), event(0x52, 23000)),
                List.of(event(0x52, 1000), event(0x60, 23000)),
                List.of(event(0x52, 1000), event(0x61, 23000)),
                List.of(event(0x52, 1000), event(0x16107, 23000)),
                List.of(event(0x52, 1000), event(0x26, 23000)),
                List.of(new ReaderProfileMatcher.Event(107, 9, 1000, 0x52), new ReaderProfileMatcher.Event(107, 9, 23000, 0x16007)),
                phase(22000, 11)))
            assertEquals("", candidate(invalid, history()));
    }

    @Test public void timingAdaptationCannotDropAnAccessOrAnInteriorPublicCommand() {
        assertEquals("", candidate(phase(22000, 7), history(twoRequests(20000, 30000), twoRequests(24000, 36000))));
        assertEquals("", candidate(twoRequests(22000, 33000), history()));
        var first = List.of(event(0x52, 1000), event(0x16007, 21000), event(0x26, 41000), event(0x16009, 61000));
        var second = List.of(event(0x52, 1000), event(0x16007, 25000), event(0x26, 49000), event(0x16009, 73000));
        assertEquals("", candidate(twoRequests(22000, 44000), history(first, second)));
    }

    @Test public void realBoundariesAndInvalidIntervalsNeverBorrowAnAnchorFromAnotherPhase() {
        for (int marker : new int[]{16, 17}) {
            var split = List.of(event(0x52, 1000), new ReaderProfileMatcher.Event(100, marker, 2000), event(0x16007, 23000));
            assertEquals("", candidate(split, history()));
        }
        for (long requestAt : new long[]{1000, 999, 1001001})
            assertEquals("", candidate(List.of(event(0x52, 1000), event(0x16007, requestAt)), history()));
        assertEquals("", candidate(phases(phase(22000, 7), List.of(event(0x16007, 23000))), history()));
    }

    @Test public void everyCurrentPhaseNeedsTheSameIndependentContactsAndCannotBeAssembledFromFragments() {
        var complete = history(phases(phase(20000, 7), phase(20000, 9)), phases(phase(24000, 7), phase(24000, 9)));
        assertEquals("A", candidate(phases(phase(22000, 7), phase(22000, 9)), complete));
        assertEquals("", candidate(twoRequests(22000, 22000), complete));
        assertEquals("", candidate(phases(phase(22000, 7), phase(22000, 11)), complete));
        var separateContacts = List.of(trial("A", "one", phase(20000, 7)), trial("A", "two", phase(24000, 7)),
            trial("A", "three", phase(20000, 9)), trial("A", "four", phase(24000, 9)), rival());
        assertEquals("", candidate(phases(phase(22000, 7), phase(22000, 9)), separateContacts));
    }

    @Test public void everyIntervalComesFromOneHistoricalPhaseVector() {
        var observed = history(phases(twoRequests(20000, 40000), twoRequests(40000, 20000)),
            phases(twoRequests(24000, 48000), twoRequests(48000, 24000)));
        assertEquals("A", candidate(twoRequests(22000, 44000), observed));
        // Each interval can resemble something in both contacts, but no complete
        // phase in either contact has both short intervals.
        assertEquals("", candidate(twoRequests(22000, 22000), observed));
        assertEquals("", candidate(twoRequests(22000, 80000), observed));
    }

    @Test public void aHistoricalIncompleteTailCannotSupplyAUnitOrEraseAnEarlierWholePhase() {
        var observed = history(phases(phase(20000, 7), List.of(event(0x16009, 31000))),
            phases(phase(24000, 7), List.of(event(0x16009, 35000))));
        assertEquals("A", candidate(phase(22000, 7), observed));
        assertEquals("", candidate(phase(32000, 9), observed));
        assertEquals("", candidate(phases(phase(22000, 7), List.of(event(0x16009, 33000))), observed));
    }

    @Test public void fullLongAccessPhaseCanAdaptButItsEightCommandWindowCannotQualify() {
        var first = new ArrayList<ReaderProfileMatcher.Event>();
        var second = new ArrayList<ReaderProfileMatcher.Event>();
        var current = new ArrayList<ReaderProfileMatcher.Event>();
        first.add(event(0x52, 1000)); second.add(event(0x52, 1000)); current.add(event(0x52, 1000));
        for (int i = 0; i < 10; i++) {
            first.add(event(0x16010 + i, 1000 + (i + 1) * 20000L));
            second.add(event(0x16010 + i, 1000 + (i + 1) * 24000L));
            current.add(event(0x16010 + i, 1000 + (i + 1) * 22000L));
        }
        var observed = history(first, second);
        assertEquals("A", candidate(current, observed));
        assertEquals("", candidate(current.subList(0, 8), observed));
    }

    @Test public void sameOperandRivalWithinTimingRangePreventsFalseUniqueness() {
        var observed = new ArrayList<>(history()); observed.remove(observed.size() - 1);
        observed.add(trial("B", "rival", phase(26000, 7)));
        assertEquals("", candidate(phase(22000, 7), observed));
        observed.remove(observed.size() - 1);
        observed.add(trial("B", "rival-one", phase(20000, 7)));
        observed.add(trial("B", "rival-two", phase(24000, 7)));
        assertEquals("", candidate(phase(22000, 7), observed));
    }

    @Test public void aKnownLongerCompetingRequestCannotBeExcludedByItsUnobservedLaterOperand() {
        var longer = List.of(event(0x52, 1000), event(0x16007, 25000), event(0x52, 49000), event(0x16009, 73000));
        var observed = List.of(history().get(0), history().get(1), trial("B", "longer-rival", longer));
        assertEquals("", candidate(phase(22000, 7), observed));
        assertEquals("", candidate(phase(20000, 7), observed));
        // A different detail at the position already received remains useful;
        // the veto concerns an unseen later request, not every other operand.
        assertEquals("A", candidate(phase(22000, 7), history()));
        assertFalse(ProtocolFeatures.compatibleRequestPrefix(phase(22000, 7), longer));
    }

    @Test public void aCompleteEarlierPhaseDoesNotHideACompetingReadersUnfinishedLaterPhase() {
        var current = phases(phase(22000, 7), phase(22000, 8));
        var aFirst = phases(phase(20000, 7), phase(20000, 8));
        var aSecond = phases(phase(24000, 7), phase(24000, 8));
        var bLater = List.of(event(0x52, 1000), event(0x16008, 21000), event(0x52, 41000), event(0x16009, 61000));
        var bHistory = phases(phase(20000, 7), bLater);
        assertEquals("", candidate(current, List.of(trial("A", "one", aFirst), trial("A", "two", aSecond),
            trial("B", "mixed-phase-rival", bHistory))));
        // The old two-argument renewal check remains strict: complete earlier
        // phases do not turn it into the broader known-competitor check.
        assertFalse(ProtocolFeatures.compatibleRequestPrefix(phases(phase(20000, 7), phase(20000, 8)), bHistory));
    }

    @Test public void unknownOtherCardDoesNotBlockTrialButKnownRivalsAndOwnWithdrawalStillDo() {
        assertEquals("A", candidate(phase(22000, 7), history()));
        var own = history().subList(0, 2);
        assertEquals("A", candidate(phase(22000, 7), own));
        var pollingOnly = trial("B", "polling-only", List.of(event(0x52, 1000), event(0x52, 23000)));
        assertEquals("A", candidate(phase(22000, 7), List.of(own.get(0), own.get(1), pollingOnly)));
        assertEquals("", candidate(phase(22000, 7), List.of(history().get(0), rival())));
        var sameRequest = trial("B", "newly-known-rival", phase(22000, 7));
        assertEquals("", candidate(phase(22000, 7), List.of(own.get(0), own.get(1), sameRequest)));
        assertEquals("A", candidate(phase(22000, 7), List.of(own.get(0), own.get(1), rival())));
        var opcodeOnly = trial("B", "old-controller", List.of(event(0x52, 1000), event(0x60, 23000)));
        assertEquals("", candidate(phase(22000, 7), List.of(own.get(0), own.get(1), opcodeOnly)));
    }

    @Test public void existingSingleTemplateAndStrictRepeatedUnitBehaviorRemainAvailable() {
        var observed = List.of(trial("A", "one", phase(20000, 7)), rival());
        assertEquals("A", candidate(phase(20000, 7), observed));
        var exactRepeated = List.of(event(0x52, 1000), event(0x16007, 21000), event(0x52, 41000), event(0x16007, 61000));
        assertEquals("A", candidate(exactRepeated, observed));
        var adaptedRepeated = List.of(event(0x52, 1000), event(0x16007, 23000), event(0x52, 45000), event(0x16007, 67000));
        assertEquals("", candidate(adaptedRepeated, history()));
        assertFalse(ProtocolFeatures.completeRequestMatch(phase(22000, 7), phase(20000, 7)));
    }
}
