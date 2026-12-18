package io.github.tinelese.nfccardcontrol.hook;

import io.github.tinelese.nfccardcontrol.core.*;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.Assert.*;

/** Admission must use the same budget as strict storage. Execute in the unified cloud run only. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class LearningRawFitTest {
    private static final long WALL = 2_000_000_000_000L;
    private static SmartEngine.Frame frame(Map<String,Integer> signals) {
        Map<String,Long> observed = new LinkedHashMap<>(); signals.keySet().forEach(key -> observed.put(key, 900L));
        return new SmartEngine.Frame(signals, Set.of(), 1000, 9, observed);
    }
    private static EvidenceIdentity identity(SmartEngine.Frame frame) {
        Map<String,String> measurements = new HashMap<>(); frame.signals().keySet().forEach(key -> measurements.put(key, "m:" + key));
        return new EvidenceIdentity("contact", "visit", "measurement", "episode", EvidenceIdentity.Origin.MANUAL, measurements);
    }
    private static int actualJsonBytes(Map<String,Map<String,String>> details) throws Exception {
        JSONObject object = new JSONObject();
        for (var entry : details.entrySet()) {
            JSONObject fields = new JSONObject();
            for (var field : entry.getValue().entrySet()) fields.put(field.getKey(), field.getValue());
            object.put(entry.getKey(), fields);
        }
        return object.toString().getBytes(StandardCharsets.UTF_8).length;
    }
    private static void assertFits(SmartEngine.Frame frame, ObservationLedger.RawDetailsFit fit) throws Exception {
        assertEquals(fit.details(), ObservationLedger.freezeRawDetails(frame, fit.details()));
        assertEquals(fit.jsonBytes(), ObservationLedger.rawDetailsJsonBytes(frame, fit.details()));
        assertEquals(actualJsonBytes(fit.details()), fit.jsonBytes());
        assertTrue(fit.jsonBytes() <= ObservationLedger.MAX_RAW_JSON_BYTES);
    }
    private static void assertStillLearns(SmartEngine.Frame frame, Map<String,Map<String,String>> fitted) {
        ObservationLedger ledger = new ObservationLedger(); var identity = identity(frame);
        var saved = ledger.record("event", "A", frame, WALL, false, false, identity, fitted);
        assertSame(frame, saved.frame()); assertEquals(identity, saved.identity());
        SmartEngine engine = new SmartEngine(); engine.learn("A", frame, WALL, false, true, true, identity);
        assertEquals(1, engine.samples.size()); assertEquals(frame.signals(), engine.samples.get(0).signals());
    }

    @Test public void exactByteCostMatchesAndroidEscapingAndEmptyRows() throws Exception {
        var frame = frame(Map.of("w:first/\\\"", -40, "b:empty", -60));
        String controls = new String(new char[]{0, 1, '\b', '\t', '\n', '\f', '\r', 0x1f});
        var raw = Map.of("w:first/\\\"", Map.of("键名/\\\"", controls + " /\\\" 中文 \u2028\u2029 😺"), "b:empty", Map.<String,String>of());
        var fit = ObservationLedger.fitRawDetailsDetailed(frame, raw);
        assertEquals(raw, fit.details()); assertEquals(0, fit.invalidRows()); assertEquals(0, fit.omittedRows()); assertFits(frame, fit);
    }

    @Test public void onlyTheOriginalFrameCanReuseValidatedByteSizeAndRows() throws Exception {
        var owner = frame(Map.of("w:office", -60));
        Map<String,String> fields = new HashMap<>(Map.of("ssid", "办公室/🌿"));
        var fit = ObservationLedger.fitRawDetailsDetailed(owner, Map.of("w:office", fields));
        fields.clear();
        for (int i = 0; i < ObservationLedger.MAX_VISITS; i++) {
            assertSame(fit.details(), ObservationLedger.freezeRawDetails(owner, fit.details()));
            assertEquals(fit.jsonBytes(), ObservationLedger.rawDetailsJsonBytes(owner, fit.details()));
        }
        assertEquals(actualJsonBytes(fit.details()), fit.jsonBytes());
        assertThrows(UnsupportedOperationException.class, () -> fit.details().entrySet().iterator().next().setValue(Map.of()));
        assertThrows(UnsupportedOperationException.class, () -> fit.details().get("w:office").clear());
        var other = frame(Map.of("w:home", -60));
        assertThrows(IllegalArgumentException.class, () -> ObservationLedger.rawDetailsJsonBytes(other, fit.details()));
    }

    @Test public void anExactlyFullBudgetPassesFreezeAndOnlyTheNextWholeRowIsOmitted() throws Exception {
        Map<String,Integer> signals = new LinkedHashMap<>(); Map<String,Map<String,String>> raw = new LinkedHashMap<>();
        for (int i = 0; i < 15; i++) {
            String key = String.format(Locale.ROOT, "w:%03d", i); signals.put(key, -20 - i);
            raw.put(key, Map.of("a", "A".repeat(1024), "b", "B".repeat(1024)));
        }
        String last = "w:015"; signals.put(last, -35); raw.put(last, Map.of("a", "A".repeat(1024), "b", ""));
        int room = ObservationLedger.MAX_RAW_JSON_BYTES - actualJsonBytes(raw);
        assertTrue(room >= 0 && room <= 1024); raw.put(last, Map.of("a", "A".repeat(1024), "b", "B".repeat(room)));
        Map<String,Map<String,String>> exact = Map.copyOf(raw); assertEquals(ObservationLedger.MAX_RAW_JSON_BYTES, actualJsonBytes(exact));
        signals.put("w:weak", -126); raw.put("w:weak", Map.of("ssid", "the next complete row"));
        var frame = frame(signals); var fit = ObservationLedger.fitRawDetailsDetailed(frame, raw);
        assertEquals(exact, fit.details()); assertEquals(1, fit.omittedRows()); assertEquals(0, fit.invalidRows()); assertFits(frame, fit);
        assertStillLearns(frame, fit.details());
    }

    @Test public void dense128RowUuidSnapshotKeepsFullStrongRowsAndAllOriginalSignals() throws Exception {
        Map<String,Integer> signals = new LinkedHashMap<>(); Map<String,Map<String,String>> raw = new LinkedHashMap<>();
        String uuidList = "01234567-89ab-cdef-0123-456789abcdef".repeat(28);
        assertTrue(uuidList.length() <= 1024);
        for (int i = 0; i < 128; i++) {
            String key = String.format(Locale.ROOT, "b:%03d", i); signals.put(key, -20 - i % 100);
            raw.put(key, Map.of("uuid", uuidList, "name", "device", "address", "AA:BB:CC:DD:EE:FF"));
        }
        var frame = frame(signals); var fit = ObservationLedger.fitRawDetailsDetailed(frame, raw);
        assertTrue(fit.details().size() > 0 && fit.details().size() < 128); assertEquals(128 - fit.details().size(), fit.omittedRows());
        assertEquals(0, fit.invalidRows());
        int weakestSelected = fit.details().keySet().stream().mapToInt(signals::get).min().orElseThrow();
        for (String key : fit.details().keySet()) { assertEquals(raw.get(key), fit.details().get(key)); assertEquals(uuidList, fit.details().get(key).get("uuid")); }
        for (String key : raw.keySet()) if (!fit.details().containsKey(key)) assertTrue(signals.get(key) <= weakestSelected);
        assertFits(frame, fit); assertEquals(128, frame.signals().size()); assertStillLearns(frame, fit.details());
    }

    @Test public void invalidOptionalRowsDoNotDiscardGoodDetailsOrChangeTheFrame() throws Exception {
        var frame = frame(Map.of("w:too-long", -20, "w:good", -30, "b:bad-name", -40, "b:null", -50));
        Map<String,Map<String,String>> raw = new LinkedHashMap<>();
        raw.put("w:too-long", Map.of("uuid", "X".repeat(1025)));
        raw.put("w:good", Map.of("ssid", "Office", "bssid", "10:20:30:40:50:60"));
        raw.put("b:bad-name", Map.of("bad\nname", "value")); raw.put("b:null", null);
        raw.put("w:unmatched", Map.of("ssid", "not this acquisition"));
        var fit = ObservationLedger.fitRawDetailsDetailed(frame, raw);
        assertEquals(4, fit.invalidRows()); assertEquals(0, fit.omittedRows()); assertEquals(Map.of("w:good", raw.get("w:good")), fit.details());
        assertFits(frame, fit); assertStillLearns(frame, fit.details());
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    @Test public void malformedOptionalValueTypesAndUnicodeAreSkippedWhole() throws Exception {
        var frame = frame(Map.of("w:type", -20, "w:unicode", -30, "w:good", -40));
        Map<String,Map<String,String>> raw = new LinkedHashMap<>();
        ((Map) raw).put("w:type", 123);
        raw.put("w:unicode", Map.of("name", new String(new char[]{(char) 0xd800})));
        raw.put("w:good", Map.of("ssid", "unchanged"));
        var fit = ObservationLedger.fitRawDetailsDetailed(frame, raw);
        assertEquals(2, fit.invalidRows()); assertEquals(Map.of("w:good", raw.get("w:good")), fit.details());
        assertFits(frame, fit); assertStillLearns(frame, fit.details());
    }

    @Test public void all128SmallRowsAndRepeatedEscapedPayloadsAlwaysFitTheStrictWriter() throws Exception {
        for (String token : List.of("a", "\n", "\t", "/\\\"", "中文", "\u2028\u2029", "😺")) {
            Map<String,Integer> signals = new LinkedHashMap<>(); Map<String,Map<String,String>> raw = new LinkedHashMap<>();
            for (int i = 0; i < 128; i++) {
                String key = String.format(Locale.ROOT, "w:%03d", i); signals.put(key, -30 - i % 90);
                raw.put(key, Map.of("ssid", token.repeat(32), "bssid", "AA:BB:CC:DD:EE:FF"));
            }
            var frame = frame(signals); var fit = ObservationLedger.fitRawDetailsDetailed(frame, raw); assertFits(frame, fit);
            ObservationLedger ledger = new ObservationLedger();
            ledger.record("event", "A", frame, WALL, false, false, identity(frame), fit.details());
            var data = new LearningPersistence.Data(List.of(), List.of(), List.of(), ledger.visits, 0, 0);
            assertEquals(data, LearningPersistence.read(LearningPersistence.write(data)));
        }
    }

    @Test public void fittingIsDeterministicAndDoesNotShareMutableFieldMaps() throws Exception {
        var frame = frame(Map.of("w:strong", -30, "w:weak", -70));
        Map<String,String> fields = new LinkedHashMap<>(Map.of("ssid", "original", "bssid", "10:20:30:40:50:60"));
        Map<String,Map<String,String>> raw = new LinkedHashMap<>(); raw.put("w:weak", fields); raw.put("w:strong", fields);
        var fit = ObservationLedger.fitRawDetailsDetailed(frame, raw);
        assertEquals(List.of("w:strong", "w:weak"), new ArrayList<>(fit.details().keySet()));
        fields.put("ssid", "later"); raw.clear(); assertEquals("original", fit.details().get("w:strong").get("ssid"));
        try { fit.details().get("w:weak").put("ssid", "mutable"); fail("Mutable fitted data"); } catch (UnsupportedOperationException expected) { }
        assertFits(frame, fit);
        assertTrue(ObservationLedger.fitRawDetails(frame, null).isEmpty());
        assertEquals(2, ObservationLedger.rawDetailsJsonBytes(frame, Map.of()));
    }
}
