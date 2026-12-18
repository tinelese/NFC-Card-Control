package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import io.github.tinelese.nfccardcontrol.core.*;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.Assert.*;

/** Frozen original data and bounded current-format storage. Source only until final cloud validation. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class LearningRawDetailsModelTest {
    private static final long WALL = 2_000_000_000_000L;
    private static final String WIFI = "w:internal-wifi-index", BLE = "b:internal-ble-index", CELL = "t:internal-cell-index";
    private static final Map<String,Integer> SIGNALS = Map.of(WIFI, -57, BLE, -65, CELL, -94);
    private static final Map<String,Map<String,String>> DETAILS = Map.of(
        WIFI, Map.of("ssid", "  Office \"One\"\\Guest 😺  ", "bssid", "12:AB:34:CD:56:EF"),
        BLE, Map.of("name", "公司电梯口设备", "address", "C0:FF:EE:00:12:34"),
        CELL, Map.of("cellId", "000000012345678901", "tac", "00432", "mcc", "460", "mnc", "01", "pci", "328"));
    private static SmartEngine.Frame frame(Map<String,Integer> signals) {
        Map<String,Long> observed = new LinkedHashMap<>(); signals.keySet().forEach(key -> observed.put(key, 900L));
        return new SmartEngine.Frame(signals, Set.of(), 1000, 9, observed);
    }
    private static EvidenceIdentity identity(String measurement, EvidenceIdentity.Origin origin, Map<String,Integer> signals) {
        Map<String,String> measured = new LinkedHashMap<>(); signals.keySet().forEach(key -> measured.put(key, measurement + ":" + key));
        return new EvidenceIdentity("contact", "visit", measurement, "episode", origin, measured);
    }
    private static ObservationLedger.Visit record(ObservationLedger ledger, Map<String,Map<String,String>> raw) {
        return ledger.record("event", "A", frame(SIGNALS), WALL, false, false, identity("measurement-original", EvidenceIdentity.Origin.MANUAL, SIGNALS), raw);
    }
    private static LearningPersistence.Data data(List<ObservationLedger.Visit> visits) {
        return new LearningPersistence.Data(List.of(), List.of(), List.of(), visits, 0, 0);
    }
    private static LearningBrowserModel.State state(ObservationLedger ledger, SmartEngine engine) {
        return new LearningBrowserModel.State(ledger, engine, new DailyLearning(), List.of(new SmartEngine.Card("A", "公司", true, "")), WALL + 1000);
    }
    private static ArrayList<Bundle> rows(Bundle value, String key) {
        ArrayList<Bundle> rows = value.getParcelableArrayList(key); return rows == null ? new ArrayList<>() : rows;
    }
    private static Bundle entry(Bundle record, String kind) {
        Bundle clue = rows(record, "clues").stream().filter(row -> kind.equals(row.getString("kind"))).findFirst().orElseThrow();
        return rows(clue, "entries").get(0);
    }
    private static String value(Bundle entry, String label) {
        return rows(entry, "fields").stream().filter(row -> label.equals(row.getString("label"))).map(row -> row.getString("value")).findFirst().orElseThrow();
    }
    private static String text(Bundle bundle) {
        StringBuilder text = new StringBuilder();
        for (String key : bundle.keySet()) {
            Object value = bundle.get(key);
            if (value instanceof Bundle nested) text.append(text(nested));
            else if (value instanceof ArrayList<?> list) {
                for (Object item : list) {
                    if (item instanceof Bundle nested) text.append(text(nested)); else text.append(item);
                }
            } else text.append(value);
        }
        return text.toString();
    }
    private static void rejects(Runnable operation) {
        try { operation.run(); fail("Invalid raw details accepted"); }
        catch (IllegalArgumentException expected) { }
    }

    @Test public void completeOriginalNamesAddressesAndCellNumbersSurviveCurrentFormatRoundTrip() throws Exception {
        ObservationLedger ledger = new ObservationLedger(); var before = record(ledger, DETAILS);
        String encoded = LearningPersistence.write(data(ledger.visits));
        var result = LearningPersistence.readDetailed(encoded); assertEquals(0, result.rejectedRows());
        assertEquals(before, result.data().visits().get(0)); assertEquals(DETAILS, result.data().visits().get(0).rawDetails());
        JSONObject raw = new JSONObject(encoded).getJSONArray("visits").getJSONObject(0).getJSONObject("rawDetails");
        assertEquals("12:AB:34:CD:56:EF", raw.getJSONObject(WIFI).getString("bssid"));
        assertEquals("000000012345678901", raw.getJSONObject(CELL).getString("cellId"));
    }

    @Test public void callerMutationLaterScanAndLabelUpgradeCannotReplaceOriginalDetails() {
        ObservationLedger ledger = new ObservationLedger();
        Map<String,String> originalWifi = new LinkedHashMap<>(DETAILS.get(WIFI));
        Map<String,Map<String,String>> caller = new LinkedHashMap<>(); caller.put(WIFI, originalWifi);
        var first = record(ledger, caller); originalWifi.put("ssid", "a later scan"); caller.clear();
        assertEquals(DETAILS.get(WIFI), first.rawDetails().get(WIFI));
        var later = ledger.record("late-event", "A", frame(SIGNALS), WALL + 1000, false, true,
            first.identity().withOrigin(EvidenceIdentity.Origin.NATIVE_RESULT), Map.of(WIFI, Map.of("ssid", "replacement", "bssid", "22:33:44:55:66:77")));
        assertEquals(first.recordId(), later.recordId()); assertEquals(first.rawDetails(), later.rawDetails()); assertEquals(first.frame(), later.frame());
        assertEquals(first.identity(), later.identity()); assertEquals(WALL, later.wall());
        try { later.rawDetails().put(BLE, Map.of()); fail("Mutable outer details"); } catch (UnsupportedOperationException expected) { }
        try { later.rawDetails().get(WIFI).put("ssid", "changed"); fail("Mutable inner details"); } catch (UnsupportedOperationException expected) { }
    }

    @Test public void aliasesWithdrawalAndRestorationPreserveTheOriginalRawAddress() {
        ObservationLedger ledger = new ObservationLedger(); var first = record(ledger, DETAILS);
        var sample = new SmartEngine.Sample("A", SIGNALS, 9, WALL, false, true, true, first.identity());
        ledger.captureSamples(List.of(sample)); ledger.remapSignals(Map.of(BLE, "b:canonical-index"));
        var saved = ledger.find(first.recordId()); ledger.revoke(saved.recordId(), saved.revision(), "撤销", WALL + 1000);
        var revoked = ledger.find(first.recordId()); ledger.restore(revoked.recordId(), revoked.revision(), "", WALL + 2000);
        var restored = ledger.find(first.recordId()); assertEquals(DETAILS, restored.rawDetails()); assertEquals(first.frame(), restored.frame());
        assertTrue(restored.samples().get(0).signals().containsKey("b:canonical-index"));
        Bundle shown = LearningBrowserModel.record(state(ledger, new SmartEngine()), LearningBrowserModel.observationId(restored));
        assertEquals("C0:FF:EE:00:12:34", value(entry(shown, "bluetooth"), "设备地址"));
    }

    @Test public void browserShowsFullActualValuesWithChineseLabelsAndNoDeveloperIndexes() {
        ObservationLedger ledger = new ObservationLedger(); var first = record(ledger, DETAILS);
        Bundle shown = LearningBrowserModel.record(state(ledger, new SmartEngine()), LearningBrowserModel.observationId(first));
        assertEquals(DETAILS.get(WIFI).get("ssid"), value(entry(shown, "wifi"), "SSID"));
        assertEquals("12:AB:34:CD:56:EF", value(entry(shown, "wifi"), "BSSID"));
        assertEquals("C0:FF:EE:00:12:34", value(entry(shown, "bluetooth"), "设备地址"));
        assertEquals("公司电梯口设备", value(entry(shown, "bluetooth"), "设备名称"));
        assertEquals("000000012345678901", value(entry(shown, "cell"), "小区编号"));
        assertEquals("00432", value(entry(shown, "cell"), "跟踪区域码"));
        String displayed = text(shown); assertFalse(displayed.contains("internal-wifi-index")); assertFalse(displayed.contains("internal-ble-index"));
        assertFalse(displayed.contains("measurement-original")); assertFalse(displayed.contains("脱敏")); assertFalse(displayed.contains("本地标识"));
    }

    @Test public void missingDetailsStayExplicitlyMissingForHistoryAndReadOnlySamples() {
        ObservationLedger ledger = new ObservationLedger(); var first = record(ledger, Map.of());
        Bundle shown = LearningBrowserModel.record(state(ledger, new SmartEngine()), LearningBrowserModel.observationId(first));
        assertEquals("原始资料未保存", value(entry(shown, "wifi"), "原始资料")); assertFalse(text(shown).contains("internal-wifi-index"));
        SmartEngine engine = new SmartEngine(); var sample = new SmartEngine.Sample("A", SIGNALS, 9, WALL, false, true, true, first.identity());
        engine.samples.add(sample); ledger.clear();
        shown = LearningBrowserModel.record(state(ledger, engine), LearningBrowserModel.sampleId(sample));
        assertEquals("原始资料未保存", value(entry(shown, "bluetooth"), "原始资料"));
        assertFalse(text(shown).contains("internal-ble-index")); assertFalse(shown.getBoolean("canRevoke"));
    }

    @Test public void currentMissingDataIsNotBackfilledByALaterDeliveryOfTheSameMeasurement() {
        ObservationLedger ledger = new ObservationLedger(); var first = record(ledger, Map.of());
        var duplicate = ledger.record("another-packet", "A", frame(SIGNALS), WALL + 1000, false, false, first.identity(), DETAILS);
        assertEquals(first.recordId(), duplicate.recordId()); assertTrue(duplicate.rawDetails().isEmpty());
        var next = ledger.record("next-measurement", "A", frame(SIGNALS), WALL + 2000, false, false,
            identity("measurement-next", EvidenceIdentity.Origin.MANUAL, SIGNALS), DETAILS);
        assertNotEquals(first.recordId(), next.recordId()); assertEquals(DETAILS, next.rawDetails());
    }

    @Test public void invalidFieldsFeatureBindingAndSizeFailBeforeAnyExistingHistoryMutation() {
        ObservationLedger ledger = new ObservationLedger(); var existing = record(ledger, DETAILS); var before = List.copyOf(ledger.visits);
        List<Map<String,Map<String,String>>> invalid = new ArrayList<>();
        invalid.add(Map.of("w:absent", Map.of("ssid", "wrong feature")));
        invalid.add(Map.of(WIFI, Map.of("x".repeat(65), "value")));
        invalid.add(Map.of(WIFI, Map.of("ssid", "x".repeat(1025))));
        Map<String,String> tooMany = new LinkedHashMap<>(); for (int i = 0; i < 25; i++) tooMany.put("field" + i, "value"); invalid.add(Map.of(WIFI, tooMany));
        Map<String,String> tooLong = new LinkedHashMap<>(); for (int i = 0; i < 5; i++) tooLong.put("field" + i, "x".repeat(512)); invalid.add(Map.of(WIFI, tooLong));
        for (Map<String,Map<String,String>> raw : invalid) {
            rejects(() -> ledger.record("event", "B", frame(SIGNALS), WALL + 2 * ObservationLedger.HISTORY_MS,
                false, false, existing.identity(), raw));
            assertEquals(before, ledger.visits);
        }
    }

    @Test public void featureCountAndWholeRecordUtf8BudgetAreBothBounded() {
        Map<String,Integer> signals = new LinkedHashMap<>(); Map<String,Map<String,String>> raw = new LinkedHashMap<>();
        for (int i = 0; i < 129; i++) { signals.put("w:key-" + i, -50); raw.put("w:key-" + i, Map.of("ssid", "name")); }
        rejects(() -> ObservationLedger.freezeRawDetails(frame(signals), raw));
        signals.clear(); raw.clear();
        for (int i = 0; i < 8; i++) {
            signals.put("w:key-" + i, -50);
            raw.put("w:key-" + i, Map.of("one", "界".repeat(500), "two", "界".repeat(500), "three", "界".repeat(500)));
        }
        rejects(() -> ObservationLedger.freezeRawDetails(frame(signals), raw));
        assertTrue(raw.values().stream().allMatch(fields -> fields.values().stream().mapToInt(String::length).sum() <= ObservationLedger.MAX_RAW_FEATURE_CHARS));
    }

    @Test public void validLargeBoundedDetailsRemainCompleteThroughSerialization() throws Exception {
        Map<String,Integer> signals = new LinkedHashMap<>(); Map<String,Map<String,String>> raw = new LinkedHashMap<>();
        for (int i = 0; i < 20; i++) {
            signals.put("w:key-" + i, -50);
            raw.put("w:key-" + i, Map.of("one", "a".repeat(500), "two", "b".repeat(500), "three", "c".repeat(500)));
        }
        ObservationLedger ledger = new ObservationLedger(); var first = ledger.record("event", "A", frame(signals), WALL, false, false,
            identity("original", EvidenceIdentity.Origin.MANUAL, signals), raw);
        String encoded = LearningPersistence.write(data(ledger.visits));
        assertEquals(first.rawDetails(), LearningPersistence.read(encoded).visits().get(0).rawDetails());
        JSONObject saved = new JSONObject(encoded).getJSONArray("visits").getJSONObject(0).getJSONObject("rawDetails");
        assertTrue(saved.toString().getBytes(StandardCharsets.UTF_8).length <= ObservationLedger.MAX_RAW_JSON_BYTES);
        assertEquals(500, saved.getJSONObject("w:key-19").getString("three").length());
    }

    @Test public void completeNineteenFieldCellPayloadAnd1024CharacterValueRemainReadable() throws Exception {
        Map<String,String> cell = new LinkedHashMap<>();
        for (String key : List.of("networkType", "operator", "operatorShort", "mcc", "mnc", "cellId", "tac", "lac", "pci", "psc",
                "bsic", "cpid", "channel", "band", "bandwidth", "registered", "ci", "nci", "arfcn")) cell.put(key, "1");
        assertEquals(19, cell.size());
        Map<String,String> bluetooth = Map.of("name", "现场设备", "address", "AA:BB:CC:DD:EE:FF", "type", "BLE", "manufacturerData", "A".repeat(1024));
        ObservationLedger ledger = new ObservationLedger(); var first = record(ledger, Map.of(CELL, cell, BLE, bluetooth));
        assertEquals(first, LearningPersistence.read(LearningPersistence.write(data(ledger.visits))).visits().get(0));
        Bundle shown = LearningBrowserModel.record(state(ledger, new SmartEngine()), LearningBrowserModel.observationId(first));
        assertEquals("1", value(entry(shown, "cell"), "运营商简称")); assertEquals("1", value(entry(shown, "cell"), "小区参数标识"));
        assertEquals("1", value(entry(shown, "cell"), "频段")); assertEquals("1", value(entry(shown, "cell"), "带宽"));
        assertEquals("1", value(entry(shown, "cell"), "是否驻留")); assertEquals("BLE", value(entry(shown, "bluetooth"), "蓝牙类型"));
        assertEquals(1024, value(entry(shown, "bluetooth"), "厂商数据").length());
        Map<String,String> exactRowBudget = Map.of("manufacturerData", "A".repeat(1024), "serviceData", "B".repeat(1024));
        assertEquals(exactRowBudget, ObservationLedger.freezeRawDetails(frame(SIGNALS), Map.of(BLE, exactRowBudget)).get(BLE));
    }

    @Test public void derivedSsidAssociationDoesNotCreateAnotherVisibleWifiDevice() {
        String derived = "s:algorithm-ssid-index";
        Map<String,Integer> signals = Map.of(WIFI, -57, derived, -57);
        Map<String,String> ap = Map.of("ssid", "Office Wi-Fi", "bssid", "12:34:56:78:9A:BC");
        var identity = identity("one-acquisition", EvidenceIdentity.Origin.MANUAL, signals)
            .withMeasurements(Map.of(WIFI, "one-wifi-measurement", derived, "one-wifi-measurement"));
        ObservationLedger ledger = new ObservationLedger();
        var visit = ledger.record("event", "A", frame(signals), WALL, false, false, identity, Map.of(WIFI, ap, derived, ap));
        Bundle shown = LearningBrowserModel.record(state(ledger, new SmartEngine()), LearningBrowserModel.observationId(visit));
        Bundle wifi = rows(shown, "clues").stream().filter(row -> "wifi".equals(row.getString("kind"))).findFirst().orElseThrow();
        assertEquals(1, wifi.getInt("count")); assertEquals(1, rows(wifi, "entries").size());
        assertEquals("Office Wi-Fi", value(entry(shown, "wifi"), "SSID")); assertEquals("Wi-Fi 线索 1", shown.getString("summary"));
        assertFalse(text(shown).contains("algorithm-ssid-index"));
    }

    @Test public void missingMalformedOrOversizedCurrentRawDetailsAreRejectedWithoutMigration() throws Exception {
        ObservationLedger ledger = new ObservationLedger(); record(ledger, DETAILS); String current = LearningPersistence.write(data(ledger.visits));
        for (int mode = 0; mode < 5; mode++) {
            JSONObject model = new JSONObject(current); JSONObject visit = model.getJSONArray("visits").getJSONObject(0);
            switch (mode) {
                case 0 -> visit.remove("rawDetails");
                case 1 -> visit.put("rawDetails", JSONObject.NULL);
                case 2 -> visit.getJSONObject("rawDetails").getJSONObject(WIFI).put("ssid", 123);
                case 3 -> visit.getJSONObject("rawDetails").getJSONObject(WIFI).put("ssid", "x".repeat(1025));
                default -> visit.getJSONObject("rawDetails").put("w:absent", new JSONObject().put("ssid", "unknown binding"));
            }
            var result = LearningPersistence.readDetailed(model.toString()); assertEquals(1, result.rejectedRows()); assertTrue(result.data().visits().isEmpty());
        }
    }
}
