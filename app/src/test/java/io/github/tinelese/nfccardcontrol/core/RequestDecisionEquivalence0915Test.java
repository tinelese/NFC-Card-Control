package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
import static io.github.tinelese.nfccardcontrol.core.ReaderProfileMatcher.*;

/** Invocation-cache equivalence against per-row evaluation without memoization.
 * The decision structure came from audit-0915/attempt3. Both paths deliberately
 * use the current ProtocolFeatures contract; this is not a frozen algorithm oracle.
 * The 0917 additional-access rule is mirrored below, while dedicated 0917 cases
 * assert its positive and negative behavior independently of this evaluator.
 */
public class RequestDecisionEquivalence0915Test {
    private static final String A = "0102030405", B = "060708090A", C = "0B0C0D0E0F", CONTACT = "current";
    private static final long WALL = 2_000_000_000_000L;
    private static final Set<String> CARDS = Set.of(A, B, C);

    private static List<Event> phase(long gap, int... operands) {
        List<Event> result = new ArrayList<>(); result.add(new Event(103, 9, 1000, 0x52));
        for (int i = 0; i < operands.length; i++) result.add(new Event(103, 9, 1000 + (i + 1) * gap, 0x16000 + operands[i]));
        return List.copyOf(result);
    }
    private static List<Event> phases(List<Event> first, List<Event> second) {
        List<Event> result = new ArrayList<>(first); result.add(new Event(0, 17, 0, 0)); result.addAll(second);
        return List.copyOf(result);
    }
    private static Profile mature(String aid, String contact, List<Event> events) {
        return new Profile(aid, events, true, WALL - 1000, contact, EvidenceIdentity.Origin.MANUAL);
    }
    private static Profile trial(String aid, String contact, List<Event> events, long at) {
        return new Profile(aid, events, false, at, contact, EvidenceIdentity.Origin.EXPLORATION, true);
    }
    private static RequestDecision equivalent(List<Event> current, List<Profile> observed, List<Profile> established,
                                              String contact, long wall, Set<String> eligible) {
        RequestDecision expected = uncachedDecision(current, observed, established, contact, wall, eligible);
        RequestDecision actual = completeRequestDecision(current, observed, established, contact, wall, eligible);
        assertEquals("Entire decision, competitors, support and diagnostics must remain equal", expected, actual);
        return actual;
    }
    @Test public void phasePrefixOperandAndTechnologyNegativesRemainEquivalentUnderHistoryPermutations() {
        List<Profile> established = new ArrayList<>(List.of(
            mature(A, "a20", phase(20000, 7)), mature(A, "a24", phase(24000, 7)),
            mature(B, "b20", phase(20000, 7, 8)), mature(B, "b24", phase(24000, 7, 8)),
            mature(C, "c20", phase(20000, 9)), mature(C, "c24", phase(24000, 9)),
            mature(A, "a-phases", phases(phase(20000, 7), phase(20000, 9)))));
        List<Profile> observed = List.of(trial(C, "c-tail", phase(20000, 7, 10), WALL - 100));
        List<List<Event>> queries = new ArrayList<>(List.of(
            List.of(), List.of(new Event(103, 9, 1000, 0x52)), phase(20000, 7), phase(22000, 7),
            phase(28000, 7), phase(20000, 7, 8), phase(22000, 7, 8), phase(20000, 9),
            phase(20000, 7, 8).subList(1, 3), phases(phase(22000, 7), phase(22000, 9)),
            List.of(new Event(103, 9, 1000, 0x52), new Event(103, 9, 21000, 0x60)),
            List.of(new Event(105, 9, 1000, 0x52), new Event(105, 9, 21000, 0x16007)),
            List.of(new Event(103, 9, 1000, 0x52), new Event(0, 6, 10, 0), new Event(103, 9, 21000, 0x16007))));
        for (int permutation = 0; permutation < 3; permutation++) {
            for (List<Event> query : queries) equivalent(query, observed, established, CONTACT, WALL, CARDS);
            Collections.rotate(established, 2); if (permutation == 1) Collections.reverse(established);
        }
        assertTrue(equivalent(phase(22000, 7), observed, established, CONTACT, WALL, CARDS).conflict());
        assertEquals(B, equivalent(phase(22000, 7, 8), List.of(),
            List.of(mature(A, "short", phase(20000, 7)), mature(B, "long20", phase(20000, 7, 8)),
                mature(B, "long24", phase(24000, 7, 8))), CONTACT, WALL, Set.of(A, B)).aid());
    }
    @Test public void duplicateRowsNeverManufactureIndependentAdaptiveContacts() {
        List<Event> current = phase(22000, 7);
        Profile first = trial(A, "one-contact", phase(20000, 7), WALL - 100);
        List<Profile> repeated = new ArrayList<>(Collections.nCopies(6, first));
        assertEquals("", equivalent(current, repeated, List.of(), CONTACT, WALL, CARDS).aid());
        repeated.add(trial(A, "one-contact", phase(24000, 7), WALL - 100));
        assertEquals("Conflicting snapshots of one contact cannot form an adaptive cohort", "",
            equivalent(current, repeated, List.of(), CONTACT, WALL, CARDS).aid());
        repeated.remove(repeated.size() - 1);
        repeated.add(trial(A, "independent", phase(24000, 7), WALL - 100));
        RequestDecision decision = equivalent(current, repeated, List.of(), CONTACT, WALL, CARDS);
        assertEquals(A, decision.aid()); assertEquals(RequestReason.ADAPTIVE_MATCH, decision.reason());
        assertEquals(7, decision.relations().get(A).active());
        assertEquals(Set.of(B, C), decision.missingCoverage());
        assertEquals("Changing the current contact immediately withholds its support", "",
            equivalent(current, repeated, List.of(), "independent", WALL, CARDS).aid());
    }
    @Test public void equalEventVectorsCannotReuseEligibilityProvenanceOrClockAcrossCalls() {
        List<Event> events = phase(20000, 7);
        List<Profile> established = List.of(mature(A, "teacher", events));
        List<Profile> observed = new ArrayList<>(List.of(
            trial(B, "expires", events, WALL - TRIAL_MAX_AGE_MS),
            new Profile(C, events, false, WALL - 100, "model", EvidenceIdentity.Origin.MODEL),
            trial(C, CONTACT, events, WALL - 100), trial(C, "future", events, WALL + 100)));
        assertEquals(Set.of(A, B), equivalent(events, observed, established, CONTACT, WALL, CARDS).conflictingAids());
        assertEquals(A, equivalent(events, observed, established, CONTACT, WALL + 1, CARDS).aid());
        assertEquals(A, equivalent(events, observed, established, CONTACT, WALL, Set.of(A)).aid());
        assertEquals(Set.of(A, B), equivalent(events, observed, established, CONTACT, WALL, CARDS).conflictingAids());
        observed.set(0, trial(B, "renewed", events, WALL));
        assertEquals(Set.of(A, B), equivalent(events, observed, established, CONTACT, WALL + 1, CARDS).conflictingAids());
        assertEquals(Set.of(A, B, C), equivalent(events, observed, established, CONTACT, WALL + 100, CARDS).conflictingAids());
        equivalent(events, observed, established, "", WALL, CARDS);
        equivalent(events, observed, established, CONTACT, WALL, Set.of());
        equivalent(events, List.of(trial("", "empty-aid", events, WALL - 100)), established,
            CONTACT, WALL, Set.of("", A, B));
    }
    @Test public void allCapacityRivalsAndTheirIndependentSupportSurviveRepeatedVectorReuse() {
        List<Profile> established = new ArrayList<>(); Set<String> eligible = new TreeSet<>();
        int[] operands = new int[59]; for (int i = 0; i < operands.length; i++) operands[i] = i;
        for (int card = 0; card < 16; card++) {
            String aid = String.format(Locale.ROOT, "%010X", card + 1); eligible.add(aid);
            for (int visit = 0; visit < (card < 8 ? 8 : 7); visit++)
                established.add(mature(aid, "card:" + card + ":visit:" + visit, phase(visit % 2 == 0 ? 20000 : 24000, operands)));
        }
        assertEquals(120, established.size());
        RequestDecision decision = equivalent(phase(22000, operands), List.of(), established, CONTACT, WALL, eligible);
        assertEquals(eligible, decision.conflictingAids());
        // Eight balanced 20/24ms cohorts support 22ms. The remaining seven-row
        // cohorts have median 20ms/MAD 0: they remain real compatible rivals,
        // but must not gain complete adaptive support merely by sharing events.
        Set<String> complete = new TreeSet<>();
        for (int card = 0; card < 8; card++) complete.add(String.format(Locale.ROOT, "%010X", card + 1));
        assertEquals(complete, decision.completeMatches());
        assertEquals(RequestReason.COMPETING_REQUEST, decision.reason());
        Collections.reverse(established);
        assertEquals(decision, equivalent(phase(22000, operands), List.of(), established, CONTACT, WALL, eligible));
    }

    // Uncached evaluator: keeps per-row order and the same current decision contract.
    private static RequestDecision uncachedDecision(List<Event> current, List<Profile> observed, List<Profile> established,
                                                          String contact, long wall, Set<String> eligible) {
        if (contact == null || contact.isEmpty() || eligible.isEmpty())
            return new RequestDecision("", RequestReason.INVALID_CONTEXT, Set.of(), Set.of(), Map.of());
        List<Profile> active = new ArrayList<>();
        Map<String,int[]> counts = new TreeMap<>();
        Map<UnavailableReason,Integer> unavailableReasons = new EnumMap<>(UnavailableReason.class);
        for (String aid : new TreeSet<>(eligible)) if (counts.size() < 16) counts.put(aid, new int[3]);
        for (Profile p : observed) if (eligible.contains(p.aid())) {
            boolean usable = trialAvailable(p, wall) && !p.contact().equals(contact);
            if (usable) active.add(p); else {
                if (counts.containsKey(p.aid())) counts.get(p.aid())[2]++;
                unavailableReasons.merge(unavailableReason(p, contact, wall), 1, Integer::sum);
            }
        }
        for (Profile p : established) if (eligible.contains(p.aid())) {
            boolean usable = p.settled() && p.supportsLabel() && p.wall() > 0 && wall >= p.lastSeen()
                && !p.contact().isEmpty() && !p.contact().equals(contact);
            if (usable) active.add(p); else {
                if (counts.containsKey(p.aid())) counts.get(p.aid())[2]++;
                unavailableReasons.merge(unavailableReason(p, contact, wall), 1, Integer::sum);
            }
        }
        Set<String> covered = new HashSet<>();
        for (Profile p : active) {
            int[] count = counts.get(p.aid()); if (count != null) count[0]++;
            if (ProtocolFeatures.hasCompleteRequestPhase(p.events())) { covered.add(p.aid()); if (count != null) count[1]++; }
        }
        Map<String,RelationCounts> relations = new TreeMap<>();
        counts.forEach((aid, n) -> relations.put(aid, new RelationCounts(n[0], n[1], n[2])));
        Set<String> missing = new TreeSet<>(eligible); missing.removeAll(covered);
        Set<String> unknown = boundedAids(missing);
        boolean currentComplete = ProtocolFeatures.completeRequestMatch(current, current);
        boolean singleRequestPhase = singleRequestPhase(current);
        Set<String> compatible = new TreeSet<>(), exact = new TreeSet<>(), adaptive = new TreeSet<>(), details = new TreeSet<>();
        for (Profile p : active) {
            // The longer card's not-yet-received tail cannot contradict a real
            // shared prefix. Check position-preserving prefixes before the older
            // operand conflict heuristic compares other historical anchors.
            boolean measuredBeyondStoredRequest = currentComplete && singleRequestPhase
                && !ProtocolFeatures.completeRequestMatch(current, p.events())
                && ProtocolFeatures.compatibleRequestPrefix(p.events(), current, .25);
            // A historical short request remains a rival while its actual prefix
            // is all we have received. Once this same complete phase includes a
            // new typed operand beyond that whole stored request, the old prefix
            // alone no longer explains the measured request. Public tails and
            // separate phases cannot supply that counter-evidence.
            if (!measuredBeyondStoredRequest && (ProtocolFeatures.compatibleRequestPrefix(current, p.events(), .25)
                    || compatibleDistinctive(current, p.events()))) compatible.add(p.aid());
            if (ProtocolFeatures.completeRequestMatch(current, p.events())) exact.add(p.aid());
        }
        Map<String,List<Profile>> byAid = active.stream().collect(java.util.stream.Collectors.groupingBy(Profile::aid));
        for (String aid : eligible) {
            List<Profile> own = byAid.getOrDefault(aid, List.of());
            if (requestDetailsCovered(current, own.stream().map(Profile::events).collect(java.util.stream.Collectors.toList()))) details.add(aid);
            // Only whole phases backed by the same independent contacts may
            // qualify adaptively. The older sliced similarity is not this proof.
            if (!exact.contains(aid) && ProtocolFeatures.adaptiveCompleteRequestMatch(current, own, contact, wall)) adaptive.add(aid);
        }
        compatible.addAll(exact); compatible.addAll(adaptive);
        Set<String> complete = new TreeSet<>(exact); complete.addAll(adaptive);
        Set<String> supported = new TreeSet<>(complete); supported.retainAll(details);
        String selected = "";
        for (String aid : complete) if (details.contains(aid) && compatible.stream().noneMatch(other -> !other.equals(aid))) {
            if (!selected.isEmpty()) return new RequestDecision("", RequestReason.COMPETING_REQUEST, unknown, boundedAids(complete), relations, unavailableReasons, supported);
            selected = aid;
        }
        if (!selected.isEmpty()) return new RequestDecision(selected,
            exact.contains(selected) ? RequestReason.EXACT_MATCH : RequestReason.ADAPTIVE_MATCH, unknown, Set.of(), relations, unavailableReasons, supported);
        boolean unavailable = counts.values().stream().anyMatch(n -> n[2] > 0);
        RequestReason reason = !currentComplete ? RequestReason.INCOMPLETE_REQUEST
            : active.isEmpty() ? unavailable ? RequestReason.SOURCE_UNAVAILABLE : RequestReason.MISSING_COVERAGE
            : details.isEmpty() ? RequestReason.UNKNOWN_DETAILS
            : compatible.size() > 1 ? RequestReason.COMPETING_REQUEST : RequestReason.TIMING_OR_SEQUENCE;
        return new RequestDecision("", reason, unknown, compatible.size() > 1 ? boundedAids(compatible) : Set.of(), relations, unavailableReasons, supported);
    }

    private static boolean singleRequestPhase(List<Event> events) {
        int phases = 0; boolean access = false; long previous = -1, commandAt = -1;
        for (Event event : events) {
            boolean boundary = event.kind() == 16 || event.kind() == 17 || previous >= 0 && event.micros() < previous;
            if (boundary) { access = false; commandAt = -1; }
            previous = event.micros();
            if (event.command() == 0) continue;
            if (commandAt >= 0 && (event.micros() <= commandAt || event.micros() - commandAt > 1000000)) access = false;
            commandAt = event.micros();
            if (ProtocolFeatures.requestShape(event.command()) && !access) {
                if (++phases > 1) return false;
                access = true;
            }
        }
        return phases == 1;
    }

    private static UnavailableReason unavailableReason(Profile p, String contact, long wall) {
        if (p.origin() == EvidenceIdentity.Origin.MODEL) return UnavailableReason.MODEL;
        if (p.wall() <= 0 || p.contact().isEmpty()) return UnavailableReason.MISSING_PROVENANCE;
        if (wall < p.wall() || wall < p.lastSeen()) return UnavailableReason.FUTURE_TIME;
        if (p.contact().equals(contact)) return UnavailableReason.SAME_CONTACT;
        if (p.trialEligible() && wall - p.lastSeen() > TRIAL_MAX_AGE_MS) return UnavailableReason.EXPIRED;
        return UnavailableReason.SOURCE_UNCONFIRMED;
    }

    private static Set<String> boundedAids(Set<String> input) {
        Set<String> result = new TreeSet<>();
        for (String aid : new TreeSet<>(input)) { if (result.size() == 16) break; result.add(aid); }
        return Set.copyOf(result);
    }

    private static boolean requestDetailsCovered(List<Event> current, List<List<Event>> histories) {
        for (Event request : current) if (ProtocolFeatures.requestShape(request.command())) {
            boolean known = histories.stream().anyMatch(events -> events.stream().anyMatch(old ->
                old.command() == request.command() && requestTechnology(old) == requestTechnology(request)));
            if (!known) return false;
        }
        return true;
    }

    private static int requestTechnology(Event event) {
        return event.technology() == 101 || event.technology() == 103 ? 1 : event.technology();
    }

    private static boolean compatibleDistinctive(List<Event> current, List<Event> stored) {
        if (sameTrialProtocol(current, stored)) return true;
        if (ProtocolFeatures.requestConflict(current, stored) || ProtocolFeatures.requestConflict(stored, current)) return false;
        // A known operand conflict distinguishes the readers. An unreported native
        // operand does not erase an otherwise compatible competing access phase.
        for (var a : ProtocolFeatures.patterns(ProtocolFeatures.opcodeView(current)))
            for (var b : ProtocolFeatures.patterns(ProtocolFeatures.opcodeView(stored)))
                for (int i = 0; i + 1 < a.keys().size(); i++) for (int j = 0; j + 1 < b.keys().size(); j++) {
                    int count = 0; boolean access = false;
                    while (i + count < a.keys().size() && j + count < b.keys().size()) {
                        if (!a.keys().get(i + count).equals(b.keys().get(j + count))) break;
                        if (count > 0 && Math.abs(a.gaps().get(i + count - 1) - b.gaps().get(j + count - 1))
                                > Math.max(100, b.gaps().get(j + count - 1) * .25)) break;
                        access |= ProtocolFeatures.accessCommand(a.keys().get(i + count) % 0x20000);
                        if (++count >= 2 && access) return true;
                    }
                }
        return false;
    }
}
