package io.github.tinelese.nfccardcontrol.core;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

/** Cloud JVM measurements only: no Android clock, device SLA, or whole-JUnit timing.
 * Run this class alone. A cold sample means a new SmartEngine scene cache after
 * validated restore; restore itself necessarily computes SceneMemory prototypes.
 * Fresh acquisition identities prevent cross-engine prototype-key reuse, without
 * reflection or clearing any process-global production cache. */
public class RetrievalLatency0915Test {
    private static final long WALL = 2_000_000_000_000L, NOW = WALL + 1_000_000, ELAPSED = 1_000_000;
    private static final int WARMUP = 50, COLD = 10, WARM = 100;
    private static final String A = "card00", B = "card01", CURRENT = "card02", CONTACT = "current-contact";
    private static final Map<String,Integer> HERE = Map.of("w:shared", -50, "b:rare", -45);
    private static final Map<String,Integer> FREQUENT = Map.of("w:shared", -50, "b:frequent", -45);
    private static final Map<String,Integer> CONTRAST = Map.of("w:shared", -80, "b:rare", -45);

    private record Fixture(String name, boolean hardNegative, List<SmartEngine.Card> cards,
                           List<SmartEngine.Sample> raw, SceneMemory.Snapshot memory,
                           List<ReaderProfileMatcher.Profile> profiles,
                           List<ReaderProfileMatcher.Event> unique, List<ReaderProfileMatcher.Event> shared,
                           Set<String> eligible, SmartEngine.Frame frame, String rareId) {}
    private record Signature(ReaderProfileMatcher.RequestDecision unique, ReaderProfileMatcher.RequestDecision shared,
                             SmartEngine.Decision decision, List<String> candidates,
                             Map<String,Set<String>> counterexamples, String proofWinner, Set<String> proofConflicts) {}
    private record Measurement(long[] nanos, Signature signature) {}

    @Test public void ordinaryThreeCardRecallReportsColdAndWarmWithARetainedHardNegative() {
        SmartEngine learned = learnedSeed();
        run(fixture(learned, false, false));
        run(fixture(learned, false, true));
    }

    @Test public void restoredCapacityRecallReportsColdAndWarmWithARetainedHardNegative() {
        SmartEngine learned = learnedSeed();
        run(fixture(learned, true, false));
        run(fixture(learned, true, true));
    }

    /** Forty real learn calls establish the source of the rare capsule. The larger
     * workload is restored legal evidence, not thousands of timed learning calls. */
    private static SmartEngine learnedSeed() {
        SmartEngine engine = new SmartEngine(); int sequence = 0;
        for (int i = 0; i < 4; i++) {
            learn(engine, A, HERE, sequence++);
            learn(engine, B, HERE, sequence++);
            learn(engine, CURRENT, CONTRAST, sequence++);
        }
        for (int i = 0; i < 28; i++) learn(engine, B, FREQUENT, sequence++);
        assertEquals(24, engine.samples.stream().filter(row -> row.aid().equals(B)).count());
        assertFalse(engine.samples.stream().anyMatch(row -> row.aid().equals(B) && row.signals().containsKey("b:rare")));
        assertEquals(4, entry(engine, B, "b:rare").witnesses().size());
        return engine;
    }

    private static void learn(SmartEngine engine, String aid, Map<String,Integer> values, int sequence) {
        SmartEngine.Sample row = row(aid, values, "seed:" + sequence, sequence);
        engine.learn(aid, frame(values), row.time(), false, false, true, row.identity());
    }

    private static SceneMemory.Entry entry(SmartEngine engine, String aid, String key) {
        return engine.sceneMemory.entries(aid, NOW).stream()
            .filter(item -> item.prototype().signals().containsKey(key)).findFirst().orElseThrow();
    }

    private static SmartEngine.Sample row(String aid, Map<String,Integer> values, String identity, int sequence) {
        return new SmartEngine.Sample(aid, values, 9, WALL + sequence * 1000L, false, false, true,
            EvidenceFixtures.source(identity, values, EvidenceIdentity.Origin.PASSIVE));
    }

    private static Fixture fixture(SmartEngine seed, boolean capacity, boolean negative) {
        int cardCount = capacity ? 16 : 3;
        List<SmartEngine.Card> cards = new ArrayList<>(); Set<String> eligible = new TreeSet<>();
        for (int card = 0; card < cardCount; card++) {
            String aid = aid(card); cards.add(new SmartEngine.Card(aid, aid, true, "")); eligible.add(aid);
        }
        SceneMemory.Entry rare = entry(seed, B, "b:rare");
        List<SceneMemory.Entry> entries = new ArrayList<>(); List<SmartEngine.Sample> raw = new ArrayList<>();
        if (!capacity) {
            raw.addAll(seed.samples);
            for (var saved : seed.sceneMemory.snapshot().entries())
                if (negative || !saved.id().equals(rare.id())) entries.add(saved);
        } else {
            // Six scenes per card, four original witnesses per scene: 96 capsules.
            // Fifteen raw rows per card: 240 total. The rare B mode is capsule-only.
            for (int card = 0; card < cardCount; card++) for (int mode = 0; mode < 6; mode++) {
                String aid = aid(card); SceneMemory.Entry saved;
                if (card == 0 && mode == 0) saved = entry(seed, A, "b:rare");
                else if (card == 1 && mode == 0 && negative) saved = rare;
                else if (card == 1 && mode == 1) saved = entry(seed, B, "b:frequent");
                else if (card == 2 && mode == 0) saved = entry(seed, CURRENT, "b:rare");
                else {
                    String place = "place:" + card + ":" + mode;
                    Map<String,Integer> values = Map.of("w:" + place, -50, "b:" + place, -45);
                    List<SmartEngine.Sample> witnesses = new ArrayList<>();
                    for (int visit = 0; visit < 4; visit++) witnesses.add(row(aid, values,
                        place + ":visit:" + visit, 100 + card * 24 + mode * 4 + visit));
                    saved = new SceneMemory.Entry(place, aid, witnesses);
                }
                entries.add(saved);
                if (card != 1 && mode > 0) raw.addAll(saved.witnesses().subList(0, 3));
            }
            raw.addAll(seed.samples.stream().filter(row -> row.aid().equals(B)).limit(15).toList());
        }
        List<ReaderProfileMatcher.Profile> profiles = new ArrayList<>();
        for (int card = 0; card < cardCount; card++) {
            int count = capacity ? card < 8 ? 8 : 7 : 4;
            for (int visit = 0; visit < count; visit++) {
                // A has two independent complete request shapes; all cards also
                // have a genuinely shared request for the radio exclusion path.
                int operand = card == 0 && visit < count / 2 ? 0xff : 7;
                profiles.add(new ReaderProfileMatcher.Profile(aid(card), phase(capacity ? 60 : 3,
                    visit % 2 == 0 ? 20000 : 24000, operand), true, WALL, "protocol:" + card + ":" + visit,
                    EvidenceIdentity.Origin.PASSIVE));
            }
        }
        SmartEngine.Frame query = frame(Map.of("w:shared", -50, "b:rare", -45, "b:frequent", -95));
        Fixture result = new Fixture((capacity ? "capacity16" : "ordinary3") + (negative ? "_rare_rival" : "_positive"),
            negative, List.copyOf(cards), List.copyOf(raw), new SceneMemory.Snapshot(SceneMemory.VERSION, entries, 0),
            List.copyOf(profiles), phase(capacity ? 60 : 3, 22000, 0xff), phase(capacity ? 60 : 3, 22000, 7),
            Set.copyOf(eligible), query, rare.id());
        assertBounds(result, capacity);
        return result;
    }

    private static String aid(int card) { return String.format(Locale.ROOT, "card%02d", card); }
    private static SmartEngine.Frame frame(Map<String,Integer> values) {
        Map<String,Long> times = new HashMap<>(); values.keySet().forEach(key -> times.put(key, ELAPSED));
        return new SmartEngine.Frame(values, Set.of(), ELAPSED, 9, times, Map.of("w:", ELAPSED, "b:", ELAPSED));
    }
    private static List<ReaderProfileMatcher.Event> phase(int length, long gap, int operand) {
        List<ReaderProfileMatcher.Event> result = new ArrayList<>();
        result.add(new ReaderProfileMatcher.Event(103, 9, 1000, 0x52));
        for (int i = 1; i < length; i++) result.add(new ReaderProfileMatcher.Event(103, 9, 1000 + i * gap,
            i == 1 ? 0x16000 + operand : 0x16100 + i));
        return List.copyOf(result);
    }

    private static void assertBounds(Fixture input, boolean capacity) {
        assertEquals(capacity ? 240 : 32, input.raw().size());
        assertEquals(capacity ? 96 : input.hardNegative() ? 4 : 3, input.memory().entries().size());
        assertEquals(capacity ? 120 : 12, input.profiles().size());
        assertEquals(capacity ? 60 : 3, input.unique().size());
        assertTrue(ProtocolFeatures.completeRequestMatch(input.unique(), input.unique()));
        assertTrue(input.profiles().stream().allMatch(p -> p.events().size() <= 60 && p.supportsLabel() && p.settled()));
        for (String aid : input.eligible()) {
            assertTrue(input.raw().stream().filter(row -> row.aid().equals(aid)).count() <= 24);
            assertTrue(input.memory().entries().stream().filter(e -> e.aid().equals(aid)).count() <= SceneMemory.PER_CARD);
            assertTrue(input.profiles().stream().filter(p -> p.aid().equals(aid)).count() <= 15);
        }
        for (var entry : input.memory().entries()) {
            assertEquals(4, entry.witnesses().size());
            for (var row : entry.witnesses()) {
                assertEquals(2, row.signals().size()); assertTrue(row.signals().size() <= SceneMemory.MAX_SIGNALS);
                assertTrue(MemoryPolicy.usable(row, NOW)); assertTrue(LearningMemory.established(row));
                assertEquals(row.signals().keySet(), row.identity().featureMeasurements().keySet());
            }
        }
        List<SmartEngine.Sample> bounded = new ArrayList<>(input.raw()); LearningMemory.trim(bounded, NOW);
        assertEquals(input.raw(), bounded);
        assertFalse(input.raw().stream().anyMatch(row -> row.aid().equals(B) && row.signals().containsKey("b:rare")));
    }

    private static SmartEngine restored(Fixture input, String freshIdentity) {
        Map<SmartEngine.Sample,SmartEngine.Sample> copies = new HashMap<>();
        java.util.function.Function<SmartEngine.Sample,SmartEngine.Sample> copy = original -> copies.computeIfAbsent(original, row -> {
            EvidenceIdentity old = row.identity(); Map<String,String> measured = new HashMap<>();
            old.featureMeasurements().forEach((key, value) -> measured.put(key, freshIdentity + ":" + value));
            EvidenceIdentity identity = new EvidenceIdentity(freshIdentity + ":" + old.contactId(),
                freshIdentity + ":" + old.visitId(), freshIdentity + ":" + old.measurementId(), "", old.origin(), measured);
            return new SmartEngine.Sample(row.aid(), row.signals(), row.hour(), row.time(), row.inferred(), row.directed(),
                row.settled(), identity, row.lastSeen());
        });
        SmartEngine engine = new SmartEngine(); input.raw().stream().map(copy).forEach(engine.samples::add);
        List<SceneMemory.Entry> entries = input.memory().entries().stream().map(entry ->
            new SceneMemory.Entry(entry.id(), entry.aid(), entry.witnesses().stream().map(copy).toList())).toList();
        assertTrue("every measured fixture uses the production restore validator",
            engine.sceneMemory.restore(new SceneMemory.Snapshot(SceneMemory.VERSION, entries, 0)));
        return engine;
    }

    private static void run(Fixture input) {
        SmartEngine warm = restored(input, input.name() + ":warm");
        Signature expected = null;
        for (int i = 0; i < WARMUP; i++) {
            Measurement measured = measure(warm, input); // discarded JVM warmup, assertions outside timers
            if (expected == null) expected = measured.signature(); else assertEquals(expected, measured.signature());
        }
        long[][] cold = new long[COLD][], warmed = new long[WARM][];
        for (int i = 0; i < COLD; i++) {
            SmartEngine engine = restored(input, input.name() + ":cold:" + i);
            Measurement measured = measure(engine, input); cold[i] = measured.nanos();
            assertEquals("new scene cache must preserve the exact decision", expected, measured.signature());
        }
        for (int i = 0; i < WARM; i++) {
            Measurement measured = measure(warm, input); warmed[i] = measured.nanos();
            assertEquals("reusing scenes must preserve the exact decision", expected, measured.signature());
        }
        report(input, "cold_scene_cache_after_restore", cold);
        report(input, "warm_scene_cache", warmed);
    }

    private static Measurement measure(SmartEngine engine, Fixture input) {
        List<ReaderProfileMatcher.Profile> noObserved = List.of(); Map<String,Integer> noHints = Map.of();
        long start = System.nanoTime();
        var unique = ReaderProfileMatcher.completeRequestDecision(input.unique(), noObserved, input.profiles(), CONTACT, NOW, input.eligible());
        long uniqueNs = System.nanoTime() - start;
        start = System.nanoTime();
        var shared = ReaderProfileMatcher.completeRequestDecision(input.shared(), noObserved, input.profiles(), CONTACT, NOW, input.eligible());
        long sharedNs = System.nanoTime() - start;
        start = System.nanoTime();
        var radio = engine.evaluate(input.cards(), input.frame(), CURRENT, "", 0, noHints, NOW, ELAPSED);
        long radioNs = System.nanoTime() - start;
        // Candidate extraction and allocation are outside the proof timer. The
        // production factory checks its actual scene, score and every rival mode.
        var target = radio.candidates().stream().filter(candidate -> candidate.aid().equals(A)).findFirst().orElseThrow();
        var selected = new SmartEngine.Decision(A, true, "measured exclusion candidate", radio.decision().ranks(), target.readiness());
        start = System.nanoTime();
        var proof = engine.disambiguateRadio(input.cards(), input.frame(), radio, selected, shared.conflictingAids(), NOW, ELAPSED);
        long proofNs = System.nanoTime() - start;

        assertEquals(A, unique.aid()); assertEquals(ReaderProfileMatcher.RequestReason.ADAPTIVE_MATCH, unique.reason());
        assertTrue(unique.conflictingAids().isEmpty()); assertTrue(unique.completeMatches().contains(A));
        assertEquals(input.eligible(), shared.conflictingAids()); assertTrue(shared.completeMatches().contains(A));
        assertEquals(input.cards().size(), radio.candidates().size()); assertTrue(target.evidenceQualified());
        assertEquals(SmartEngine.Readiness.SCENE, target.readiness());
        if (input.hardNegative()) {
            var rival = radio.candidates().stream().filter(candidate -> candidate.aid().equals(B)).findFirst().orElseThrow();
            assertTrue("the rare retained rival must actually be retrieved", rival.evidenceQualified());
            assertEquals(input.rareId(), rival.sceneId());
            assertFalse(radio.decision().change()); assertEquals(CURRENT, radio.decision().aid());
            assertNull("a compatible retained rival cannot be excluded", proof);
        } else {
            assertEquals(A, radio.decision().aid()); assertTrue(radio.decision().change());
            assertNotNull("positive control must traverse real radio exclusion", proof);
            assertEquals(A, proof.winner()); assertEquals(input.eligible(), proof.conflicts());
            assertTrue(engine.validDisambiguation(proof, input.cards(), input.frame(), NOW, ELAPSED));
        }
        List<String> candidates = radio.candidates().stream().map(candidate -> candidate.aid() + "|" + candidate.sceneId()
            + "|" + candidate.evidenceQualified() + "|" + candidate.readiness() + "|" + candidate.baseScore()
            + "|" + candidate.features().knownMask() + "|" + Arrays.toString(candidate.features().values())).toList();
        Signature signature = new Signature(unique, shared, radio.decision(), candidates, radio.radioCounterexamples(),
            proof == null ? "" : proof.winner(), proof == null ? Set.of() : proof.conflicts());
        return new Measurement(new long[]{uniqueNs, sharedNs, radioNs, proofNs, uniqueNs + sharedNs + radioNs + proofNs}, signature);
    }

    private static void report(Fixture input, String phase, long[][] samples) {
        String[] operations = {"request_unique", "request_conflict", "radio_evaluate", "radio_exclusion", "total_model_calls"};
        for (int operation = 0; operation < operations.length; operation++) {
            long[] values = new long[samples.length];
            for (int i = 0; i < values.length; i++) values[i] = samples[i][operation];
            Arrays.sort(values); // retain every slow sample; no GC or outlier filtering
            double median = values.length % 2 == 1 ? values[values.length / 2]
                : (values[values.length / 2 - 1] / 2d + values[values.length / 2] / 2d);
            long p95 = values[(int)Math.ceil(.95 * values.length) - 1];
            System.out.printf(Locale.ROOT,
                "NFC_RETRIEVAL_BENCH{\"case\":%s,\"phase\":%s,\"operation\":%s,\"samples\":%d,\"jvm_warmup\":%d,"
                + "\"cards\":%d,\"raw\":%d,\"capsules\":%d,\"profiles\":%d,\"request_events\":%d,"
                + "\"witnesses_per_capsule\":4,\"signals_per_witness\":2,\"query_signals\":3,"
                + "\"prototype_cache\":\"restore_validated_not_cold\",\"protocol_cache\":\"none\",\"proof_follows_evaluate\":true,"
                + "\"total_definition\":\"sum_of_two_request_queries_radio_and_proof\",\"median_ms\":%.6f,\"p95_ms\":%.6f,\"max_ms\":%.6f,"
                + "\"jvm\":%s,\"vm\":%s,\"processors\":%d,\"scope\":\"synthetic_cloud_jvm_no_device_sla\"}%n",
                json(input.name()), json(phase), json(operations[operation]), samples.length, WARMUP,
                input.cards().size(), input.raw().size(), input.memory().entries().size(), input.profiles().size(), input.unique().size(),
                median / 1e6, p95 / 1e6, values[values.length - 1] / 1e6,
                json(System.getProperty("java.version", "unknown")), json(System.getProperty("java.vm.name", "unknown")),
                Runtime.getRuntime().availableProcessors());
        }
    }

    private static String json(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' || c == '"') out.append('\\').append(c);
            else if (c < 0x20) out.append(String.format(Locale.ROOT, "\\u%04x", (int)c));
            else out.append(c);
        }
        return out.append('"').toString();
    }
}
