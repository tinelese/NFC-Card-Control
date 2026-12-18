package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
import static io.github.tinelese.nfccardcontrol.core.ReaderProfileMatcher.*;

/** Cloud JVM capacity timing for the real alternative-phase solver; not a phone SLA. */
public class AlternativeRetrieval0917Test {
    private static final long WALL = 2_000_000_000_000L;
    private static final int WARMUP = 4, SAMPLES = 7;
    private static final String CONTACT = "current";
    private record Fixture(String name, List<Profile> profiles, Set<String> eligible, boolean conflict) {}
    private static String aid(int index) { return String.format(Locale.ROOT, "card%02d", index); }
    private static List<Event> phase(long gap, int operand) {
        List<Event> result = new ArrayList<>(); result.add(new Event(103, 9, 1000, 0x52));
        for (int command = 0; command < 7; command++)
            result.add(new Event(103, 9, 1000 + (command + 1) * gap, 0x16000 + operand + command));
        return List.copyOf(result);
    }
    private static List<Event> phases(long first, long second, int operand) {
        List<Event> result = new ArrayList<>(phase(first, operand));
        result.add(new Event(100, 16, 0)); result.addAll(phase(second, operand)); return List.copyOf(result);
    }
    private static Fixture fixture(boolean conflict) {
        List<Profile> profiles = new ArrayList<>(); Set<String> eligible = new TreeSet<>();
        for (int card = 0; card < 16; card++) {
            int rows = card < 8 ? 8 : 7; eligible.add(aid(card));
            int operand = card == 0 || conflict && card == 15 ? 7 : 16 + card * 8;
            for (int visit = 0; visit < rows; visit++) {
                // Balanced closest 21/23ms vectors pass the original cohort MAD;
                // only the real 18/23ms alternatives can interpolate the 20ms query.
                // Seven-row cards have a separate far mode, never a seventh vote
                // for either side of the six-contact coherent timing cohort.
                List<Event> events = rows == 7 && visit == 6 ? phases(40000, 44000, operand)
                    : visit % 2 == 0 ? phases(18000, 21000, operand) : phases(23000, 26000, operand);
                profiles.add(new Profile(aid(card), events, true, WALL - 1000,
                    "contact:" + card + ":" + visit, EvidenceIdentity.Origin.MANUAL));
            }
        }
        assertEquals(120, profiles.size()); assertEquals(16, eligible.size());
        for (String card : eligible) assertTrue(profiles.stream().filter(p -> p.aid().equals(card)).count() <= 15);
        assertTrue(profiles.stream().allMatch(p -> p.events().size() == 17));
        return new Fixture(conflict ? "alternative_capacity120_competing" : "alternative_capacity120_unique",
            List.copyOf(profiles), Set.copyOf(eligible), conflict);
    }
    private static RequestDecision measure(Fixture fixture, List<Event> current, List<Long> times) {
        long start = System.nanoTime();
        RequestDecision result = completeRequestDecision(current, List.of(), fixture.profiles(), CONTACT, WALL, fixture.eligible());
        long elapsed = System.nanoTime() - start;
        if (times != null) times.add(elapsed);
        // No exact history matches this request; the cold and warm decisions must
        // actually exercise the adaptive alternative phase path and full rivalry.
        if (fixture.conflict()) {
            assertEquals("", result.aid()); assertEquals(RequestReason.COMPETING_REQUEST, result.reason());
            assertEquals(Set.of(aid(0), aid(15)), result.conflictingAids());
            assertEquals(Set.of(aid(0), aid(15)), result.completeMatches());
        } else {
            assertEquals(aid(0), result.aid()); assertEquals(RequestReason.ADAPTIVE_MATCH, result.reason());
            assertEquals(Set.of(aid(0)), result.completeMatches()); assertFalse(result.conflict());
        }
        assertEquals(16, result.relations().size()); assertTrue(result.missingCoverage().isEmpty());
        return result;
    }
    @Test public void fullCapacityAlternativeSolverPreservesColdWarmDecisionsAndHardRivals() {
        List<Event> current = phase(20000, 7);
        for (boolean conflict : new boolean[]{false, true}) {
            Fixture input = fixture(conflict);
            assertTrue(input.profiles().stream().noneMatch(p -> ProtocolFeatures.completeRequestMatch(current, p.events())));
            // Prove that choosing only the closest complete vectors cannot supply
            // this adaptive result: 21/23ms has no shared interpolation at 20ms.
            List<Profile> closestOnly = List.of(
                new Profile(aid(0), phase(21000, 7), true, WALL - 1000, "closest:one", EvidenceIdentity.Origin.MANUAL),
                new Profile(aid(0), phase(23000, 7), true, WALL - 1000, "closest:two", EvidenceIdentity.Origin.MANUAL));
            assertFalse(ProtocolFeatures.adaptiveCompleteRequestMatch(current, closestOnly, CONTACT, WALL));
            RequestDecision expected = measure(input, current, null);
            for (int i = 0; i < WARMUP; i++) assertEquals(expected, measure(input, current, null));
            List<Long> cold = new ArrayList<>(), warm = new ArrayList<>();
            for (int i = 0; i < SAMPLES; i++) {
                // Fixture creation and equality/assertion work stay outside the timer.
                // "Cold" means new profile/vector objects, not a newly started JVM.
                assertEquals(expected, measure(fixture(conflict), current, cold));
                assertEquals(expected, measure(input, current, warm));
            }
            report(input.name(), "new_profile_objects", cold);
            report(input.name(), "reused_profile_objects", warm);
        }
    }
    private static void report(String fixture, String mode, List<Long> values) {
        values.sort(Long::compareTo); int count = values.size();
        double median = values.get(count / 2) / 1_000_000.0;
        double p95 = values.get((int)Math.ceil(count * .95) - 1) / 1_000_000.0;
        System.out.printf(Locale.ROOT,
            "ALTERNATIVE_RETRIEVAL_0917 fixture=%s mode=%s profiles=120 cards=16 phases_per_profile=2 events_per_profile=17 samples=%d median_ms=%.3f p95_ms=%.3f%n",
            fixture, mode, count, median, p95);
    }
}
