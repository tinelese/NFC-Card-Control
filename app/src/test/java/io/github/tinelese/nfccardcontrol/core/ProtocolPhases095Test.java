package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Synthetic boundary cases, not reconstructed device packets. Uses the 0.9.4 public API for a cloud negative control. */
public class ProtocolPhases095Test {
    private static final long WALL = 2_000_000_000_000L;

    private static ReaderProfileMatcher.Event event(int command, long micros) {
        return new ReaderProfileMatcher.Event(103, 9, micros, command);
    }
    private static List<ReaderProfileMatcher.Event> pair(int poll, int request, long start, long gap) {
        return List.of(event(poll, start), event(request, start + gap));
    }
    private static List<ReaderProfileMatcher.Event> wrapped(int prefix, int request, long gap) {
        return List.of(event(prefix, 1000), event(0x52, 11000), event(request, 11000 + gap));
    }
    private static ReaderProfileMatcher.Profile trial(String aid, String contact, List<ReaderProfileMatcher.Event> events) {
        return new ReaderProfileMatcher.Profile(aid, events, false, WALL, contact, EvidenceIdentity.Origin.EXPLORATION, true);
    }
    private static ReaderProfileMatcher.Profile manual(String aid, String contact, List<ReaderProfileMatcher.Event> events) {
        return new ReaderProfileMatcher.Profile(aid, events, true, WALL, contact, EvidenceIdentity.Origin.MANUAL);
    }
    private static List<ReaderProfileMatcher.Profile> passive(String aid, List<ReaderProfileMatcher.Event> events) {
        return List.of(new ReaderProfileMatcher.Profile(aid, events, true, WALL, aid + ":one", EvidenceIdentity.Origin.PASSIVE),
            new ReaderProfileMatcher.Profile(aid, events, true, WALL + 1, aid + ":two", EvidenceIdentity.Origin.PASSIVE));
    }
    private static String trialChoice(List<ReaderProfileMatcher.Event> events, List<ReaderProfileMatcher.Profile> history) {
        return ReaderProfileMatcher.trialCandidate(events, history, List.of(), "next", WALL + 1000);
    }
    private static int strictAccess(List<ReaderProfileMatcher.Event> current, List<ReaderProfileMatcher.Event> stored, int command) {
        return ProtocolFeatures.requestShape(command) ? ProtocolFeatures.strictRequests(current, stored)
            : ProtocolFeatures.strict(current, stored, true);
    }

    @Test public void exactShortRequestSurvivesDifferentPublicPreamblesInBothDirections() {
        var first = wrapped(0x50, 0x16027, 20000);
        var again = wrapped(0x26, 0x16027, 20000);
        for (var sides : List.of(List.of(first, again), List.of(again, first))) {
            var current = sides.get(0); var stored = sides.get(1);
            assertFalse(ProtocolFeatures.requestConflict(current, stored));
            assertEquals(2, ProtocolFeatures.strictRequests(current, stored));
            var source = trial("A", "first", stored);
            assertEquals("A", trialChoice(current, List.of(source)));
            assertFalse(source.settled());
            assertTrue("A complete access phase is unchanged by its public preamble",
                ProtocolFeatures.completeRequestMatch(current, stored));
            assertEquals("", ReaderProfileMatcher.explicitReference(current, List.of(source), "A"));
        }
    }

    @Test public void sameShortRequestKeepsExplicitAndIndependentSupportAcrossPublicPreambles() {
        var stored = wrapped(0x50, 0x16027, 20000);
        var current = wrapped(0x26, 0x16027, 20000);
        var explicit = ReaderProfileMatcher.analyze(current, List.of(manual("A", "label", stored)), "next");
        assertEquals("A", explicit.aid()); assertTrue(explicit.evidenceReady());
        var independent = ReaderProfileMatcher.analyze(current, passive("A", stored), "next");
        assertEquals("A", independent.aid()); assertTrue(independent.evidenceReady());
        assertEquals(2, independent.hits().get(0).support());
    }

    @Test public void observedAccessOpcodeKeepsItsShortTimedSpanWithoutInferringAnOperand() {
        for (int opcode : new int[]{0x60, 0x61}) {
            var stored = wrapped(0x50, opcode, 20000);
            var current = wrapped(0x26, opcode, 20000);
            assertEquals(2, ProtocolFeatures.strict(current, stored, true));
            var result = ReaderProfileMatcher.analyze(current, passive("A", stored), "next");
            assertEquals("A", result.aid()); assertTrue(result.evidenceReady());
            var shaped = wrapped(0x26, 0x10000 | opcode << 8 | 0x27, 20000);
            assertEquals(0, ProtocolFeatures.strictRequests(shaped, stored));
            assertEquals("", ReaderProfileMatcher.analyze(shaped, passive("A", stored), "next").aid());
        }
    }

    @Test public void shortSpanStillRequiresTheOriginalMeasuredTimingTolerance() {
        var stored = wrapped(0x50, 0x16027, 20000);
        var history = List.of(trial("A", "first", stored));
        assertEquals("A", trialChoice(wrapped(0x26, 0x16027, 20200), history));
        assertEquals("", trialChoice(wrapped(0x26, 0x16027, 20201), history));
        assertEquals("", trialChoice(wrapped(0x26, 0x16027, 19800 - 1), history));
    }

    @Test public void publicPairsAndRepeatedPollingCannotBecomeReaderIdentity() {
        var stored = List.of(event(0x26, 1000), event(0x9320, 11000), event(0x9370, 21000));
        var current = List.of(event(0x52, 1000), event(0x9320, 11000), event(0x9370, 21000));
        assertEquals(0, ProtocolFeatures.strict(current, stored));
        assertEquals("", trialChoice(current, List.of(trial("A", "public", stored))));
        var publicMatch = ReaderProfileMatcher.analyze(stored, passive("A", stored), "next");
        assertEquals("", publicMatch.aid()); assertFalse(publicMatch.evidenceReady());
        var polling = List.of(event(0x26, 1000), event(0x52, 11000), event(0x26, 21000), event(0x52, 31000));
        assertEquals("", ReaderProfileMatcher.analyze(polling, passive("A", polling), "next").aid());
        assertEquals("", trialChoice(polling, List.of(trial("A", "polling", polling))));
    }

    @Test public void requestOperandAndKeyClassConflictsStillVetoSharedPublicSequences() {
        var stored = List.of(event(0x26, 1000), event(0x9320, 11000), event(0x9370, 21000), event(0x16027, 31000));
        for (int request : new int[]{0x1602c, 0x16127}) {
            var current = new ArrayList<>(stored); current.set(3, event(request, 31000));
            assertTrue(ProtocolFeatures.requestConflict(current, stored));
            assertEquals(0, ReaderProfileMatcher.match(current, stored));
            assertEquals("", trialChoice(current, List.of(trial("A", "first", stored))));
            assertEquals("", ReaderProfileMatcher.analyze(current, passive("A", stored), "next").aid());
        }
    }

    @Test public void anotherCardsMatchingShortRequestRemainsAmbiguousAcrossDifferentPreambles() {
        var first = wrapped(0x50, 0x16027, 20000);
        var second = wrapped(0x26, 0x16027, 20000);
        var current = wrapped(0x9320, 0x16027, 20000);
        assertEquals("", trialChoice(current, List.of(trial("A", "a", first), trial("B", "b", second))));
        var result = ReaderProfileMatcher.analyze(current, List.of(manual("A", "a", first), manual("B", "b", second)), "next");
        assertEquals("", result.aid()); assertFalse(result.evidenceReady());
        assertEquals(Set.of("A", "B"), new HashSet<>(result.hits().stream().map(ReaderProfileMatcher.Hit::aid).toList()));
    }

    @Test public void aLatePublicCommandCannotEraseTheEarlierValidRequestFromTheTrace() {
        var request = pair(0x52, 0x16027, 1000, 20000);
        var source = trial("A", "first", request);
        ProtocolTrace trace = new ProtocolTrace(); request.forEach(trace::add);
        assertEquals("A", trialChoice(trace.snapshot(), List.of(source)));
        trace.add(event(0x26, 2021000));
        assertEquals("A", trialChoice(trace.snapshot(), List.of(source)));
        var labelled = ReaderProfileMatcher.analyze(trace.snapshot(), List.of(manual("A", "label", request)), "next");
        assertEquals("A", labelled.aid()); assertTrue(labelled.evidenceReady());
        for (int i = 1; i <= 900; i++) trace.add(event(0x26, 2021000L + i * 10000L));
        assertEquals("A", trialChoice(trace.snapshot(), List.of(source)));
        assertTrue(trace.snapshot().size() <= 60);
    }

    @Test public void nonPositiveAndLongIntervalsKeepTheEarlierPhaseButNeverJoinTheNextCommand() {
        var request = pair(0x52, 0x16027, 1000, 20000);
        for (long next : new long[]{21000, 20000, 1021001}) {
            var current = new ArrayList<>(request); current.add(event(0x26, next));
            assertEquals("Earlier request lost at " + next, "A", trialChoice(current, List.of(trial("A", "first", request))));
            assertTrue(ProtocolFeatures.patterns(current).stream().allMatch(p -> p.keys().size() == 2));
        }
        for (long gap : new long[]{0, -1, 1000001}) {
            var split = pair(0x52, 0x16027, 1000, gap);
            assertTrue(ProtocolFeatures.patterns(split).isEmpty());
            assertEquals("", trialChoice(split, List.of(trial("A", "first", request))));
            assertEquals("", ReaderProfileMatcher.analyze(split, List.of(manual("A", "label", request)), "next").aid());
        }
    }

    @Test public void theOriginalOneSecondBoundaryStillAllowsAnUninterruptedRequest() {
        var request = pair(0x52, 0x16027, 1000, 1000000);
        assertEquals(1, ProtocolFeatures.patterns(request).size());
        assertEquals("A", trialChoice(request, List.of(trial("A", "first", request))));
    }

    @Test public void twoValidPhasesAcrossALongGapRemainSeparateAndBothCardsCanVeto() {
        var first = pair(0x52, 0x16027, 1000, 20000);
        var second = pair(0x26, 0x1602c, 2021000, 20000);
        var current = new ArrayList<>(first); current.addAll(second);
        var phases = ProtocolFeatures.patterns(current);
        assertEquals(2, phases.size()); assertTrue(phases.stream().allMatch(p -> p.keys().size() == 2));
        assertEquals("A", trialChoice(current, List.of(trial("A", "a", first))));
        assertEquals("B", trialChoice(current, List.of(trial("B", "b", second))));
        assertEquals("", trialChoice(current, List.of(trial("A", "a", first), trial("B", "b", second))));
    }

    @Test public void rfMarkersAndClockResetsCannotCompleteASplitShortRequest() {
        var stored = pair(0x52, 0x16027, 1000, 20000);
        for (int kind : new int[]{16, 17}) {
            var split = List.of(event(0x52, 1000), new ReaderProfileMatcher.Event(100, kind, 1500), event(0x16027, 21000));
            assertEquals(0, ProtocolFeatures.strictRequests(split, stored));
            assertEquals("", trialChoice(split, List.of(trial("A", "first", stored))));
        }
        var reset = List.of(event(0x52, 21000), event(0x16027, 1000));
        assertEquals(0, ProtocolFeatures.strictRequests(reset, stored));
        assertEquals("", trialChoice(reset, List.of(trial("A", "first", stored))));
    }

    @Test public void aShortSuffixCannotIgnoreAnEarlierAccessOpcodeOrTypedRequest() {
        for (int matched : new int[]{0x60, 0x61, 0x16000, 0x160ff, 0x16100, 0x161ff})
            for (int extra : new int[]{0x60, 0x61, 0x1602c, 0x1612c}) {
                var stored = List.of(event(0x9320, 1000), event(0x9370, 2000), event(matched, 3000));
                var current = List.of(event(0x9320, 1000), event(extra, 2000), event(0x9370, 3000), event(matched, 4000));
                for (var sides : List.of(List.of(current, stored), List.of(stored, current))) {
                    var left = sides.get(0); var right = sides.get(1);
                    assertEquals("An earlier access request cannot disappear behind a matching suffix", 0, strictAccess(left, right, matched));
                    assertFalse(ReaderProfileMatcher.analyze(left, passive("A", right), "next").evidenceReady());
                    assertEquals("", trialChoice(left, List.of(trial("A", "first", right))));
                }
            }
    }

    @Test public void aShortPrefixCannotIgnoreALaterAccessOpcodeOrTypedRequest() {
        for (int matched : new int[]{0x60, 0x61, 0x16027, 0x16127})
            for (int extra : new int[]{0x60, 0x61, 0x1602c, 0x1612c}) {
                var stored = List.of(event(matched, 1000), event(0x9370, 2000), event(0x9320, 3000));
                var current = List.of(event(matched, 1000), event(0x9370, 2000), event(extra, 3000), event(0x9320, 4000));
                assertEquals(0, strictAccess(current, stored, matched));
                assertEquals(0, strictAccess(stored, current, matched));
                assertFalse(ReaderProfileMatcher.analyze(current, passive("A", stored), "next").evidenceReady());
                assertEquals("", trialChoice(current, List.of(trial("A", "first", stored))));
            }
    }

    @Test public void twoPollsCannotBeDroppedByCombiningAShortSuffixWithAnElasticVariant() {
        for (int request : new int[]{0x60, 0x61, 0x16027, 0x16127}) {
            var stored = List.of(event(0x9320, 1000), event(0x9370, 2000), event(request, 3000));
            var current = List.of(event(0x9320, 1000), event(0x26, 1500), event(0x9370, 2000), event(0x52, 2500), event(request, 3000));
            assertEquals(0, strictAccess(current, stored, request));
            assertEquals(0, strictAccess(stored, current, request));
            assertFalse(ReaderProfileMatcher.analyze(current, passive("A", stored), "next").evidenceReady());
            assertEquals("", trialChoice(current, List.of(trial("A", "first", stored))));
        }
    }

    @Test public void oneInteriorPollStillAllowsTheOriginalThreeCommandAlignment() {
        for (int request : new int[]{0x60, 0x61, 0x16027, 0x16127}) {
            var stored = List.of(event(0x9320, 1000), event(0x9370, 2000), event(request, 3000));
            var current = List.of(event(0x9320, 1000), event(0x9370, 2000), event(0x26, 2500), event(request, 3000));
            assertEquals(3, strictAccess(current, stored, request));
            assertEquals(3, strictAccess(stored, current, request));
            assertEquals("A", trialChoice(current, List.of(trial("A", "first", stored))));
            var labelled = ReaderProfileMatcher.analyze(current, List.of(manual("A", "label", stored)), "next");
            assertEquals("A", labelled.aid()); assertTrue(labelled.evidenceReady());
        }
    }

    @Test public void publicPreambleToleranceStillKeepsEveryRequestClassAndOperand() {
        for (int request : new int[]{0x16000, 0x160ff, 0x16100, 0x161ff}) {
            var stored = wrapped(0x50, request, 20000);
            var current = wrapped(0x26, request, 20000);
            assertEquals(2, ProtocolFeatures.strictRequests(current, stored));
            assertEquals("A", trialChoice(current, List.of(trial("A", "first", stored))));
            var conflict = wrapped(0x26, request ^ 1, 20000);
            assertTrue(ProtocolFeatures.requestConflict(conflict, stored));
            assertEquals(0, ReaderProfileMatcher.match(conflict, stored));
            assertEquals("", trialChoice(conflict, List.of(trial("A", "first", stored))));
        }
    }
}
