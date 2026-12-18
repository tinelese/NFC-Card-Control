package io.github.tinelese.nfccardcontrol.hook;

import io.github.tinelese.nfccardcontrol.core.*;
import org.json.JSONException;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.util.*;
import static org.junit.Assert.*;

/** Global optional-data admission and the unchanged final model boundary. Cloud execution only. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class LearningRawHistoryBudgetTest {
    private static final long WALL = 2_000_000_000_000L;
    private static SmartEngine.Frame frame(int scene, long elapsed) {
        Map<String,Integer> signals = new LinkedHashMap<>(); Map<String,Long> observed = new LinkedHashMap<>();
        for (int i = 0; i < 16; i++) {
            String key = (i % 2 == 0 ? "w:" : "b:") + String.format(Locale.ROOT, "%024d", scene * 1000L + i);
            signals.put(key, -45 - i); observed.put(key, elapsed - 100);
        }
        return new SmartEngine.Frame(signals, Set.of(), elapsed, 9, observed);
    }
    private static EvidenceIdentity identity(int number, SmartEngine.Frame frame) {
        Map<String,String> measured = new LinkedHashMap<>(); int index = 0;
        for (String key : new TreeSet<>(frame.signals().keySet()))
            measured.put(key, "m:" + String.format(Locale.ROOT, "%024d", number * 1000L + index++));
        return new EvidenceIdentity("contact-" + number, "visit-" + number, "measurement-" + number, "episode-" + number,
            EvidenceIdentity.Origin.MANUAL, measured);
    }
    private static Map<String,Map<String,String>> denseRaw(SmartEngine.Frame frame) {
        Map<String,Map<String,String>> details = new LinkedHashMap<>();
        for (String key : frame.signals().keySet()) details.put(key, Map.of("one", "A".repeat(1024), "two", "B".repeat(1024)));
        return ObservationLedger.fitRawDetails(frame, details);
    }
    private static ObservationLedger.Visit add(ObservationLedger ledger, int number, boolean raw) {
        var frame = frame(number % 96, 1000L + number * 1000L);
        return ledger.record("event-" + number, "A" + number % 12, frame, WALL + number * 1000L,
            false, false, identity(number, frame), raw ? denseRaw(frame) : Map.of());
    }
    private static LearningPersistence.Data data(List<ObservationLedger.Visit> visits) {
        return new LearningPersistence.Data(List.of(), List.of(), List.of(), visits, 0, 0);
    }

    @Test public void globalRawRejectionKeepsTheNewFrameIdentityAndActualSampleAndAllPreviouslyAcceptedDetails() {
        ObservationLedger ledger = new ObservationLedger(); List<SmartEngine.Sample> originals = new ArrayList<>();
        Map<String,Map<String,Map<String,String>>> accepted = new HashMap<>();
        for (int i = 0; i < 60; i++) {
            var visit = add(ledger, i, true);
            if (!visit.rawDetails().isEmpty()) accepted.put(visit.recordId(), visit.rawDetails());
            originals.add(new SmartEngine.Sample(visit.aid(), visit.frame().signals(), visit.frame().hour(), visit.wall(), false, true, true, visit.identity()));
        }
        ledger.captureSamples(originals); var budget = ledger.rawHistoryBudget();
        assertEquals(60, ledger.visits.size()); assertTrue(budget.usedBytes() <= budget.limitBytes());
        assertTrue(budget.omittedRecords() > 0); assertTrue(budget.omittedRows() > 0);
        assertEquals(60 - accepted.size(), budget.omittedRecords());
        for (var visit : ledger.visits) {
            assertEquals(1, visit.samples().size()); assertEquals(visit.frame().signals(), visit.samples().get(0).signals());
            assertEquals(visit.identity(), visit.samples().get(0).identity()); assertEquals(visit.wall(), visit.samples().get(0).time());
            if (accepted.containsKey(visit.recordId())) assertEquals(accepted.get(visit.recordId()), visit.rawDetails());
            else assertTrue(visit.rawDetails().isEmpty());
        }
        ledger.clear(); assertEquals(0, ledger.rawHistoryBudget().usedBytes()); assertEquals(0, ledger.rawHistoryBudget().omittedRecords());
    }

    @Test public void ordinaryHistoryCapacityReleasesTheOldRowBeforeAdmittingNewRawFacts() {
        ObservationLedger ledger = new ObservationLedger(); ObservationLedger.Visit first = null;
        for (int i = 0; i < 120; i++) {
            var visit = add(ledger, i, i < 33); if (first == null) first = visit;
            if (i < 33) assertFalse(visit.rawDetails().isEmpty());
        }
        long omissions = ledger.rawHistoryBudget().omittedRecords(); var latest = add(ledger, 120, true);
        assertEquals(120, ledger.visits.size()); assertNull(ledger.find(first.recordId())); assertFalse(latest.rawDetails().isEmpty());
        assertEquals(omissions, ledger.rawHistoryBudget().omittedRecords());
        assertTrue(ledger.rawHistoryBudget().usedBytes() <= ObservationLedger.MAX_RAW_HISTORY_JSON_BYTES);
    }

    @Test public void preexistingRawAboveNewAdmissionBudgetIsNeverRetroactivelyRewritten() {
        ObservationLedger ledger = new ObservationLedger(); Map<String,Map<String,Map<String,String>>> before = new HashMap<>();
        for (int i = 0; i < 40; i++) {
            var frame = frame(i, 1000L + i * 1000L);
            var visit = new ObservationLedger.Visit("existing-" + i, "A" + i % 12, frame, WALL + i * 1000L,
                false, false, identity(i, frame), denseRaw(frame));
            ledger.visits.add(visit); before.put(visit.recordId(), visit.rawDetails());
        }
        long originalBytes = ledger.rawHistoryBudget().usedBytes(); assertTrue(originalBytes > ObservationLedger.MAX_RAW_HISTORY_JSON_BYTES);
        var latest = add(ledger, 40, true); assertTrue(latest.rawDetails().isEmpty());
        assertEquals(originalBytes, ledger.rawHistoryBudget().usedBytes());
        for (var visit : ledger.visits) if (before.containsKey(visit.recordId())) assertEquals(before.get(visit.recordId()), visit.rawDetails());
    }

    @Test public void denseLegalSamplesTripsPendingWitnessesAndRawHistoryFitTheUnchangedWholeModelLimit() throws Exception {
        ObservationLedger ledger = new ObservationLedger(); List<SmartEngine.Sample> samples = new ArrayList<>();
        List<SmartEngine.Trip> trips = new ArrayList<>(); List<DailyLearning.Observation> pending = new ArrayList<>();
        List<SceneMemory.Entry> scenes = new ArrayList<>();
        for (int i = 0; i < 240; i++) {
            int aid = i % 12, scene = aid * 8 + i / 12 % 8; var frame = frame(scene, 1000L + i * 1000L); var identity = identity(i, frame);
            samples.add(new SmartEngine.Sample("A" + aid, frame.signals(), 9, WALL + i * 1000L, false, true, true, identity));
            if (i < 120) ledger.record("event-" + i, "A" + aid, frame, WALL + i * 1000L, false, false, identity, denseRaw(frame));
            var from = identity(10000 + 2 * i, frame); var to = identity(10001 + 2 * i, frame);
            trips.add(new SmartEngine.Trip("A" + aid, "A" + (aid + 1) % 12, frame.signals(), WALL + i * 1000L, 5000, false,
                from.contactId(), from.measurementId(), to.contactId(), to.measurementId()));
        }
        ledger.captureSamples(samples);
        for (int i = 0; i < 120; i++) {
            var frame = frame(i % 96, 1_000_000L + i * 1000L);
            pending.add(new DailyLearning.Observation("A" + i % 12, frame, WALL + 1_000_000L + i * 1000L, false, identity(20000 + i, frame)));
        }
        for (int scene = 0; scene < 96; scene++) {
            List<SmartEngine.Sample> witnesses = new ArrayList<>();
            for (int witness = 0; witness < 4; witness++) {
                int number = 30000 + scene * 4 + witness; var frame = frame(scene, 1000L + number * 1000L);
                witnesses.add(new SmartEngine.Sample("A" + scene / 8, frame.signals(), 9, WALL + number * 1000L,
                    false, true, true, identity(number, frame)));
            }
            scenes.add(new SceneMemory.Entry("scene-" + scene, "A" + scene / 8, witnesses));
        }
        var before = new LearningPersistence.Data(samples, trips, pending, ledger.visits, 0, 0, null,
            new SceneMemory.Snapshot(SceneMemory.VERSION, scenes, 0));
        assertTrue(ledger.rawHistoryBudget().omittedRecords() > 0); assertTrue(ledger.rawHistoryBudget().usedBytes() <= ObservationLedger.MAX_RAW_HISTORY_JSON_BYTES);
        String encoded = LearningPersistence.write(before); assertTrue(encoded.length() <= LearningPersistence.MAX_JSON_CHARS);
        var restored = LearningPersistence.readDetailed(encoded); assertEquals(0, restored.rejectedRows()); assertEquals(before, restored.data());
        assertEquals(240, restored.data().samples().size()); assertEquals(240, restored.data().trips().size());
        assertEquals(120, restored.data().visits().size()); assertEquals(96, restored.data().scenes().entries().size());
    }

    private static String fullId(String prefix, char padding) { return prefix + String.valueOf(padding).repeat(256 - prefix.length()); }
    @Test public void maximumLegalSignalAndIdentityWidthsCanStillExceedTheWholeModelBoundaryWithoutAnyRawData() throws Exception {
        Map<String,Integer> signals = new LinkedHashMap<>(); Map<String,Long> observed = new LinkedHashMap<>(); Map<String,String> measured = new LinkedHashMap<>();
        for (int i = 0; i < 128; i++) {
            String key = fullId("w:" + String.format(Locale.ROOT, "%03d", i), 'x');
            signals.put(key, -50); observed.put(key, 900L); measured.put(key, fullId("m:" + i, 'y'));
        }
        var frame = new SmartEngine.Frame(signals, Set.of(), 1000, 9, observed); List<ObservationLedger.Visit> visits = new ArrayList<>();
        for (int i = 0; i < 24; i++) {
            var identity = new EvidenceIdentity(fullId("contact-" + i, 'c'), fullId("visit-" + i, 'v'),
                fullId("measurement-" + i, 'm'), fullId("episode-" + i, 'e'), EvidenceIdentity.Origin.MANUAL, measured);
            visits.add(new ObservationLedger.Visit(String.format(Locale.ROOT, "event-%03d", i), "A", frame, WALL, false, false, identity));
        }
        int empty = LearningPersistence.write(data(List.of())).length();
        int one = LearningPersistence.write(data(List.of(visits.get(0)))).length();
        long projected = empty + visits.size() * (long) (one - empty) + visits.size() - 1;
        assertTrue(projected > LearningPersistence.MAX_JSON_CHARS);
        var before = data(visits);
        try { LearningPersistence.write(before); fail("Oversized complete model accepted"); }
        catch (LearningPersistence.WriteException expected) {
            assertEquals("MODEL_INVALID_SNAPSHOT", expected.code());
            assertEquals("$", expected.path());
            assertEquals("Model payload size rejected", expected.getCause().getMessage());
        }
        assertEquals(visits, before.visits()); assertTrue(before.visits().stream().allMatch(visit -> visit.rawDetails().isEmpty()));
    }
}
