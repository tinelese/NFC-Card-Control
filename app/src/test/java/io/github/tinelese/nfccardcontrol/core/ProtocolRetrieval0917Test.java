package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
import static io.github.tinelese.nfccardcontrol.core.ReaderProfileMatcher.*;

/** Focused contracts for synthetic hard negatives, not measured reader captures. */
public class ProtocolRetrieval0917Test {
    private static final long WALL = 2_000_000_000_000L;
    private static final String CONTACT = "current";
    private static List<Event> phase(long gap, int... operands) {
        List<Event> result = new ArrayList<>(); result.add(new Event(103, 9, 1000, 0x52));
        for (int i = 0; i < operands.length; i++) result.add(new Event(103, 9, 1000 + (i + 1) * gap, 0x16000 + operands[i]));
        return List.copyOf(result);
    }
    private static List<Event> vector(long first, long second) {
        return List.of(new Event(103, 9, 1000, 0x52), new Event(103, 9, 1000 + first, 0x16007),
            new Event(103, 9, 1000 + first + second, 0x16009));
    }
    private static List<Event> phases(List<Event> first, List<Event> second) {
        List<Event> result = new ArrayList<>(first); result.add(new Event(100, 16, 0)); result.addAll(second);
        return List.copyOf(result);
    }
    private static Profile manual(String aid, String contact, List<Event> events) {
        return new Profile(aid, events, true, WALL - 1000, contact, EvidenceIdentity.Origin.MANUAL);
    }
    private static Profile passive(String contact, List<Event> events) {
        return new Profile("A", events, true, WALL - 1000, contact, EvidenceIdentity.Origin.PASSIVE);
    }
    private static RequestDecision decision(List<Event> current, List<Profile> history) {
        return completeRequestDecision(current, List.of(), history, CONTACT, WALL, Set.of("A", "B"));
    }
    @Test public void continuousLongRequestNeverBecomesSeveralStoredPrefixes() {
        int[] operands = new int[23]; for (int i = 0; i < operands.length; i++) operands[i] = i;
        List<Event> whole = phase(20000, operands); ProtocolTrace trace = new ProtocolTrace(); whole.forEach(trace::add);
        assertEquals(whole, trace.snapshot());
        assertTrue(ProtocolFeatures.completeRequestMatch(whole, trace.snapshot()));
        assertFalse(ProtocolFeatures.completeRequestMatch(whole.subList(0, 18), trace.snapshot()));
        assertFalse(ProtocolFeatures.completeRequestMatch(whole.subList(6, whole.size()), trace.snapshot()));
    }
    @Test public void overBudgetPhaseCannotExposeItsEarlierPrefixAndRealBoundaryRecovers() {
        int[] operands = new int[60]; for (int i = 0; i < operands.length; i++) operands[i] = i;
        ProtocolTrace trace = new ProtocolTrace(); phase(20000, operands).forEach(trace::add);
        assertTrue(trace.snapshot().isEmpty());
        trace.add(new Event(100, 17, 0)); phase(20000, 7).forEach(trace::add);
        assertEquals(phase(20000, 7), trace.snapshot());
    }
    @Test public void repeatedPollingRetainsActualRequestAndBothPollingEndpoints() {
        ProtocolTrace trace = new ProtocolTrace(); List<Event> request = phase(20000, 7); request.forEach(trace::add);
        // Duplicate delivery must not invent a physical phase boundary.
        trace.add(request.get(1));
        for (int i = 0; i < 900; i++) trace.add(new Event(i % 2 == 0 ? 101 : 103, 9, 31000 + i * 10000L, 0x26));
        List<Event> kept = trace.snapshot();
        assertTrue(kept.size() <= 14);
        assertEquals(31000, kept.get(2).micros());
        assertEquals(9021000, kept.get(kept.size() - 1).micros());
        for (int i = 1; i < kept.size(); i++) assertTrue(kept.get(i).micros() - kept.get(i - 1).micros() <= 1000000);
        assertTrue(ProtocolFeatures.completeRequestMatch(kept, request));
        trace.add(new Event(103, 9, 9041000, 0x16009));
        assertFalse("A long polling run cannot split one stored access phase into a complete old prefix",
            ProtocolFeatures.completeRequestMatch(request, trace.snapshot()));
    }
    @Test public void normalizedPollCompressionPreservesInteriorAccessTiming() {
        List<Event> current = new ArrayList<>(phase(20000, 7));
        for (int i = 0; i < 4; i++) current.add(new Event(i % 2 == 0 ? 101 : 103, 9, 31000 + i * 10000, 0x26));
        current.add(new Event(103, 9, 81000, 0x16009));
        ProtocolTrace trace = new ProtocolTrace(); current.forEach(trace::add);
        assertEquals(5, trace.snapshot().size());
        assertTrue(ProtocolFeatures.completeRequestMatch(current, trace.snapshot()));
        assertTrue(ProtocolFeatures.completeRequestMatch(trace.snapshot(), current));
        List<Event> changed = new ArrayList<>(current); changed.set(changed.size() - 1, new Event(103, 9, 84000, 0x16009));
        assertFalse(ProtocolFeatures.completeRequestMatch(changed, trace.snapshot()));
    }
    @Test public void timingInterpolationKeepsTheWholeVectorInsteadOfMixingMarginalExtremes() {
        List<Profile> history = List.of(manual("A", "one", vector(20000, 24000)),
            manual("A", "two", vector(24000, 20000)));
        assertEquals("A", decision(vector(22000, 22000), history).aid());
        assertEquals(RequestReason.ADAPTIVE_MATCH, decision(vector(22000, 22000), history).reason());
        assertEquals("", decision(vector(24000, 24000), history).aid());
        assertEquals("", decision(vector(26000, 18000), history).aid());
        history = new ArrayList<>(history); Collections.reverse(history);
        assertEquals("", decision(vector(24000, 24000), history).aid());
    }
    @Test public void similarityLearningCannotReintroduceJointTimingOrDuplicateContactVotes() {
        List<Profile> history = List.of(manual("A", "one", vector(20000, 24000)),
            manual("A", "two", vector(24000, 20000)));
        assertEquals(2, ProtocolFeatures.adaptiveRequests(vector(22000, 22000), history).size());
        assertTrue(ProtocolFeatures.adaptiveRequests(vector(24000, 24000), history).isEmpty());
        assertTrue(ProtocolFeatures.adaptiveRequests(vector(22000, 22000), List.of(history.get(0),
            manual("A", "one", vector(24000, 20000)))).isEmpty());
    }
    @Test public void timingCorrelationAlsoSpansDifferentCompletePhases() {
        List<Profile> history = List.of(
            manual("A", "one", phases(phase(20000, 7), phase(24000, 9))),
            manual("A", "two", phases(phase(24000, 7), phase(20000, 9))));
        assertEquals("A", decision(phases(phase(22000, 7), phase(22000, 9)), history).aid());
        assertEquals("", decision(phases(phase(24000, 7), phase(24000, 9)), history).aid());
    }
    @Test public void realAlternativePhasesAreRetrievedWithOneContactPairAndOneGlobalAlpha() {
        Profile alternatives = manual("A", "one", phases(phase(18000, 7), phase(21000, 7)));
        Profile other = manual("A", "two", phase(23000, 7));
        assertEquals("A", decision(phase(20000, 7), List.of(alternatives, other)).aid());
        List<Event> first = phases(alternatives.events(), phase(18000, 9));
        List<Event> second = phases(phase(23000, 7), phase(23000, 9));
        List<Profile> history = List.of(manual("A", "one", first), manual("A", "two", second));
        assertEquals("A", decision(phases(phase(20000, 7), phase(20000, 9)), history).aid());
        assertEquals("", decision(phases(phase(20000, 7), phase(23000, 9)), history).aid());
        // A different 25% anchor cannot be chosen separately for each phase.
        List<Profile> swapped = List.of(manual("A", "one", phases(phases(phase(18000, 7), phase(17000, 7)), phase(23000, 9))),
            manual("A", "two", phases(phase(23000, 7), phase(18000, 9))));
        assertEquals("", decision(phases(phase(20500, 7), phase(20500, 9)), swapped).aid());
        List<Profile> stableMajority = new ArrayList<>();
        for (int i = 0; i < 4; i++) stableMajority.add(manual("A", "stable" + i, phase(20000, 7)));
        for (int i = 0; i < 3; i++) stableMajority.add(manual("A", "other" + i,
            phases(phase(24000, 7), phase(25000, 7))));
        assertEquals("", decision(phase(22000, 7), stableMajority).aid());
    }
    @Test public void currentAndConflictingSnapshotsNeverBecomeIndependentMatureSupport() {
        List<Event> current = phase(20000, 7);
        assertFalse(analyze(current, List.of(passive(CONTACT, current), passive("old", current)), CONTACT).evidenceReady());
        List<Profile> history = new ArrayList<>(List.of(passive("ambiguous", current),
            passive("ambiguous", phase(24000, 7)), passive("independent", current)));
        for (int order = 0; order < history.size(); order++) {
            assertFalse(analyze(current, history, CONTACT).evidenceReady()); Collections.rotate(history, 1);
        }
        history.add(passive("second-independent", current));
        assertTrue(analyze(current, history, CONTACT).evidenceReady());
    }
    @Test public void typedLongPrefixAndUnanchoredSuffixCannotBecomeMatureReadiness() {
        List<Event> whole = phase(20000, 7, 8, 9); Profile teacher = manual("A", "teacher", whole);
        assertTrue(analyze(whole, List.of(teacher), CONTACT).evidenceReady());
        for (List<Event> incomplete : List.of(whole.subList(0, 3), whole.subList(1, 4))) {
            assertFalse(analyze(incomplete, List.of(teacher), CONTACT).evidenceReady());
            assertEquals("", explicitReference(incomplete, List.of(teacher), "A"));
            assertEquals("", decision(incomplete, List.of(teacher)).aid());
        }
        List<Event> prefix = phase(20000, 7, 8);
        List<Event> unsplit = new ArrayList<>(prefix);
        unsplit.add(new Event(103, 9, 500000, 0x26)); unsplit.add(new Event(103, 9, 1300000, 0x26));
        unsplit.add(new Event(103, 9, 1320000, 0x16009));
        assertFalse("Deleting a poll cannot invent a long-gap boundary in one stored phase",
            analyze(prefix, List.of(manual("A", "unsplit", unsplit)), CONTACT).evidenceReady());
    }
    @Test public void anAdditionalMeasuredAccessDistinguishesEvenAnAlreadyKnownOperand() {
        List<Event> shortRequest = phase(20000, 7), longer = phase(20000, 7, 7);
        List<Profile> history = List.of(manual("A", "short", shortRequest), manual("B", "long", longer));
        assertEquals(Set.of("A", "B"), decision(shortRequest, history).conflictingAids());
        assertEquals("B", decision(longer, history).aid());
        // An exact repeated whole unit still belongs to its original reader.
        List<Event> repeated = List.of(new Event(103, 9, 1000, 0x52), new Event(103, 9, 21000, 0x16007),
            new Event(103, 9, 41000, 0x52), new Event(103, 9, 61000, 0x16007));
        assertEquals("A", decision(repeated, history.subList(0, 1)).aid());
    }
    @Test public void adaptiveTimingCoverageCannotReplaceTheOnlyExactTeacherAtCapacity() {
        Profile exact = manual("A", "exact", phase(20000, 7));
        List<Profile> history = new ArrayList<>(List.of(exact, manual("A", "lower", phase(18000, 7)),
            manual("A", "higher", phase(22000, 7))));
        assertTrue(analyze(phase(20000, 7), history, CONTACT).evidenceReady());
        assertNull(redundantRequest(history, WALL));
        history.add(manual("A", "same-one", phase(20000, 7)));
        history.add(manual("A", "same-two", phase(20000, 7)));
        assertSame(exact, redundantRequest(history, WALL));
        history.remove(exact);
        assertTrue(analyze(phase(20000, 7), history, CONTACT).evidenceReady());
        assertFalse(explicitReference(phase(20000, 7), history, "A").isEmpty());
    }
    @Test public void diagnosticCapacityNeverExcludesALateEligibleCompetitor() {
        List<Event> request = phase(20000, 7); Set<String> eligible = new TreeSet<>();
        for (int i = 0; i < 40; i++) eligible.add(String.format(Locale.ROOT, "card%02d", i));
        RequestDecision result = completeRequestDecision(request, List.of(),
            List.of(manual("card00", "first", request), manual("card39", "last", request)), CONTACT, WALL, eligible);
        assertEquals("", result.aid()); assertTrue(result.conflict());
        assertEquals(Set.of("card00", "card39"), result.conflictingAids());
        assertEquals(16, result.relations().size());
    }
}
