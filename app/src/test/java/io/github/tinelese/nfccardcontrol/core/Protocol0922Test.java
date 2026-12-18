package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
import static io.github.tinelese.nfccardcontrol.core.ReaderProfileMatcher.*;

/** 0.9.21 measured first pair and four-command template; mutations are counterexamples. */
public class Protocol0922Test {
    private static Event rx(int command, long at) { return new Event(command < 256 ? 101 : 103, 25, at, command); }
    private static List<Event> first(long gap) { return List.of(rx(0x26, 48036), rx(0x1602c, 48036 + gap)); }
    private static List<Event> phase(long a, long b, long c, int tail) {
        return List.of(rx(0x26, 0), rx(0x1602c, a), rx(0x26, a + b), rx(tail, a + b + c));
    }
    private static List<Event> stored() { return phase(4817, 4787, 1681, 0x1602c); }
    private static Profile trial(String aid, List<Event> events) {
        return new Profile(aid, events, false, 1000, "old:" + aid, EvidenceIdentity.Origin.EXPLORATION, true);
    }
    private static RequestDecision decide(List<Event> events, List<Profile> rows) {
        return completeRequestDecision(events, rows, List.of(), "current", 2000, Set.of("A", "B"));
    }
    @Test public void measuredSingleUnitQualifiesOnlyAsUnconfirmedTrial() {
        var current = first(4857); var row = trial("A", stored());
        assertFalse(ProtocolFeatures.completeRequestMatch(current, stored()));
        assertTrue(ProtocolFeatures.firstRequestUnitMatch(current, stored()));
        var decision = decide(current, List.of(row));
        assertEquals("A", decision.aid()); assertEquals(RequestReason.FIRST_REQUEST_UNIT_TRIAL, decision.reason());
        assertFalse(completeTrialMatch(current, List.of(row), List.of(), "A", "current", 2000, Set.of("A", "B")));
        assertTrue(decision.completeMatches().isEmpty()); assertFalse(analyze(current, List.of(row)).evidenceReady());
        var teacher = new Profile("A", stored(), true, 1000, "manual:A", EvidenceIdentity.Origin.MANUAL);
        assertEquals("", explicitReference(current, List.of(teacher), List.of(), "A", "current", 2000, Set.of("A", "B")));
    }
    @Test public void fullSequenceStillRequiresEveryMeasuredInterval() {
        assertEquals(RequestReason.EXACT_MATCH, decide(phase(4851, 4804, 1688, 0x1602c), List.of(trial("A", stored()))).reason());
        for (var changed : List.of(phase(5050, 4787, 1681, 0x1602c), phase(4817, 5100, 1681, 0x1602c),
                phase(4817, 4787, 1900, 0x1602c), phase(4817, 4787, 1681, 0x1602d))) {
            assertFalse(ProtocolFeatures.firstRequestUnitMatch(changed, stored()));
            assertEquals("", decide(changed, List.of(trial("A", stored()))).aid());
        }
    }
    @Test public void sharedFirstUnitCannotChooseBetweenDifferentKnownContinuations() {
        var rival = phase(4817, 4787, 1681, 0x1602d);
        for (boolean qualified : new boolean[]{true, false}) {
            var b = new Profile("B", rival, false, 1000, "old:B", EvidenceIdentity.Origin.UNATTRIBUTED, qualified);
            var decision = decide(first(4857), List.of(trial("A", stored()), b));
            assertEquals(RequestReason.COMPETING_REQUEST, decision.reason());
            assertEquals(Set.of("A", "B"), decision.conflictingAids()); assertEquals("", decision.aid());
        }
    }
    @Test public void rivalFirstUnitSurvivesItsUnknownOrIncompleteLaterOperand() {
        var rival = new ArrayList<>(stored()); rival.set(3, rx(0x60, 11285));
        var unconfirmed = new Profile("B", rival, false, 1000, "old:B", EvidenceIdentity.Origin.UNATTRIBUTED, false);
        assertEquals(RequestReason.COMPETING_REQUEST, decide(first(4857), List.of(trial("A", stored()), unconfirmed)).reason());
        assertEquals("", decide(first(4857), List.of(unconfirmed)).aid());
    }
    @Test public void narrowUnitRequiresActualReceiveAnchorOperandAndFirstTiming() {
        var crossBoundary = List.of(rx(0x26, 0), new Event(100, 16, 100), rx(0x1602c, 4857));
        for (var rejected : List.of(List.of(rx(0x1602c, 4857)), List.of(rx(0x26, 0), rx(0x60, 4857)),
                List.of(rx(0x26, 0), rx(0x1602d, 4857)), crossBoundary,
                List.of(new Event(101, 8, 0, 0x26), rx(0x1602c, 4857)),
                List.of(rx(0x26, 0), new Event(107, 25, 4857, 0x1602c)), first(5050), first(1681))) {
            assertFalse(ProtocolFeatures.firstRequestUnitMatch(rejected, stored()));
            assertEquals("", decide(rejected, List.of(trial("A", stored()))).aid());
        }
    }
    @Test public void anotherActualPhaseOrExtraAccessCannotHideBehindFirstUnit() {
        var split = new ArrayList<>(first(4857)); split.add(new Event(100, 16, 60000));
        split.add(rx(0x26, 61000)); split.add(rx(0x1602c, 62681));
        var orphan = new ArrayList<>(first(4857)); orphan.add(rx(0x1602c, 60000));
        for (var rejected : List.of(split, orphan)) {
            assertFalse(ProtocolFeatures.firstRequestUnitMatch(rejected, stored()));
            assertEquals("", decide(rejected, List.of(trial("A", stored()))).aid());
        }
    }
    @Test public void sourceAndContactRulesStillControlPositiveEligibility() {
        for (var row : List.of(new Profile("A", stored(), false, 1000, "model", EvidenceIdentity.Origin.MODEL, false),
                new Profile("A", stored(), false, 1000, "unconfirmed", EvidenceIdentity.Origin.UNATTRIBUTED, false),
                new Profile("A", stored(), false, 1000, "current", EvidenceIdentity.Origin.EXPLORATION, true),
                new Profile("A", stored(), false, 2001, "future", EvidenceIdentity.Origin.EXPLORATION, true)))
            assertEquals("", decide(first(4857), List.of(row)).aid());
        assertEquals("", completeRequestDecision(first(4857), List.of(trial("A", stored())), List.of(), "current",
            TRIAL_MAX_AGE_MS + 2001, Set.of("A", "B")).aid());
    }
    @Test public void singleRequestHistoryUsesExistingExactPathAndSharedSingleRivalBlocksEarlyTrial() {
        assertEquals(RequestReason.EXACT_MATCH, decide(first(4857), List.of(trial("A", first(4817)))).reason());
        var rival = new Profile("B", first(4817), false, 1000, "old:B", EvidenceIdentity.Origin.UNATTRIBUTED, false);
        assertEquals(RequestReason.COMPETING_REQUEST, decide(first(4857), List.of(trial("A", stored()), rival)).reason());
    }
}
