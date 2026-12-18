package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import java.util.regex.Pattern;
import org.junit.Test;
import static org.junit.Assert.*;

/** Independent pre-optimization oracles; include changing evidence, not just cached hits. */
public class SelectionWorkEquivalenceTest {
    @Test public void aidValidationPreservesAsciiLengthAndErrorContract() {
        Pattern ascii = Pattern.compile("[0-9a-fA-F]+");
        List<String> inputs = new ArrayList<>(Arrays.asList(null, "", "a", "00", "aB", "12\n", " 12 ",
            "ＦＦ", "٠٠", "\uD83D\uDE00", "\uD8000"));
        for (int length = 1; length <= 66; length++) inputs.add("a".repeat(length));
        for (int c = 0; c <= 0xffff; c++) inputs.add("0" + (char)c);
        for (String input : inputs) {
            boolean valid = input != null && !input.isEmpty() && input.length() <= 64
                && (input.length() & 1) == 0 && ascii.matcher(input).matches();
            try {
                String actual = Contract.normalizeAid(input);
                assertTrue("Accepted invalid AID", valid);
                assertEquals(input.toUpperCase(Locale.ROOT), actual);
            } catch (IllegalArgumentException e) {
                assertFalse("Rejected valid AID", valid);
                assertEquals("无效的卡片 AID", e.getMessage());
            }
        }
    }

    @Test public void transactionHexPreservesEveryByteAndDoesNotMutateInput() {
        byte[] all = new byte[256];
        for (int i = 0; i < all.length; i++) all[i] = (byte)i;
        for (byte[] input : List.of(new byte[0], new byte[]{0, 15, 16, 127, -128, -1}, all)) {
            byte[] original = input.clone();
            StringBuilder old = new StringBuilder();
            for (byte b : input) old.append(String.format(Locale.ROOT, "%02X", b & 255));
            assertEquals(old.toString(), Contract.hex(input));
            assertArrayEquals(original, input);
        }
    }

    private static String sortedWinner(Map<String,Integer> input, Set<String> eligible, boolean snapshot) {
        var sorted = input.entrySet().stream().filter(e -> eligible.contains(e.getKey())
            && e.getValue() >= 80 && e.getValue() <= 100)
            .sorted(Map.Entry.<String,Integer>comparingByValue().reversed()).toList();
        if (sorted.isEmpty() || snapshot && sorted.get(0).getValue() < 95
                || sorted.size() > 1 && sorted.get(0).getValue() - sorted.get(1).getValue() < 15) return "";
        return sorted.get(0).getKey();
    }
    @Test public void changingScoresAndEligibilityPreserveSortedWinnerAndExpiry() {
        for (boolean snapshot : List.of(false, true)) {
            ReaderCandidates candidates = new ReaderCandidates();
            long revision = 0;
            for (int a = 79; a <= 101; a++) for (int b = 79; b <= 101; b++) {
                Map<String,Integer> input = Map.of("A", a, "B", b, "C", 80);
                long at = 1000 + ++revision * 10;
                if (snapshot) candidates.replace(input, "contact", revision, at);
                else candidates.offer(input, false, at);
                for (Set<String> eligible : List.of(Set.<String>of(), Set.of("A"), Set.of("B", "C"), Set.of("A", "B", "C"))) {
                    String expected = sortedWinner(input, eligible, snapshot);
                    assertEquals(expected, candidates.choose(eligible, at));
                    assertEquals(expected, candidates.choose(eligible, at + 1500));
                    assertEquals("", candidates.choose(eligible, at + 1501));
                    assertEquals("", candidates.choose(eligible, at - 1));
                }
            }
            candidates.clear();
            assertEquals("", candidates.choose(Set.of("A", "B", "C"), 20000));
        }
    }

    private static boolean originalConfidence(SmartEngine.Decision decision) {
        if (decision.aid().isEmpty() || decision.ranks().isEmpty()
                || decision.ranks().stream().anyMatch(r -> !Double.isFinite(r.score()))) return false;
        return decision.ranks().stream().filter(r -> decision.aid().equals(r.aid()))
            .max(Comparator.comparingDouble(SmartEngine.Rank::score)).isPresent()
            && decision.readiness() != SmartEngine.Readiness.NONE && decision.readiness() != SmartEngine.Readiness.WEAK;
    }
    @Test public void readinessAndAllCompetingRanksStillGovernExecution() {
        for (var readiness : SmartEngine.Readiness.values()) for (String aid : List.of("", "A", "B", "missing"))
            for (double score : new double[]{0, -0.0, -1, 100, Double.MAX_VALUE, Double.NaN,
                    Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
                List<SmartEngine.Rank> ranks = new ArrayList<>(List.of(new SmartEngine.Rank("A", 98, "first"),
                    new SmartEngine.Rank("A", 80, "duplicate"), new SmartEngine.Rank("B", score, "last")));
                for (int order = 0; order < 3; order++) {
                    Collections.rotate(ranks, 1);
                    var decision = new SmartEngine.Decision(aid, true, "", ranks, readiness);
                    assertEquals(originalConfidence(decision), SelectionFusion.confident(decision));
                }
            }
    }

    private static ReaderProfileMatcher.Profile profile(int n) {
        return new ReaderProfileMatcher.Profile("0102030405", List.of(new ReaderProfileMatcher.Event(103, 9, 1000, 0x52)),
            true, 1000, "contact" + n, EvidenceIdentity.Origin.MANUAL, false, 1500);
    }
    private static void assertCount(ReaderLearningHistory history) {
        assertEquals(history.rows().stream().filter(row -> !row.active()).count(), history.inactiveCount());
    }
    @Test public void historyCountTracksControlRollbackTrimRestoreAndClear() {
        ReaderLearningHistory history = new ReaderLearningHistory();
        assertCount(history);
        for (int n = 0; n <= ReaderLearningHistory.MAX_ROWS; n++) {
            var profile = profile(n); history.retain("profiles", profile); assertCount(history);
            var before = history.get(ReaderLearningHistory.id("profiles", profile));
            long revision = history.revision();
            var attempted = history.control(before, "withdrawn", "reason", "control", "revoked"); assertCount(history);
            history.rollbackControl(before, attempted, revision); assertCount(history);
            if (n % 2 == 0) history.withdraw("profiles", profile, "reason");
            assertCount(history);
        }
        ReaderLearningHistory restored = new ReaderLearningHistory();
        for (var row : history.rows()) restored.restoreStored(row);
        assertCount(restored); assertEquals(history.inactiveCount(), restored.inactiveCount());
        history.clear(); assertEquals(0, history.inactiveCount());
    }
}
