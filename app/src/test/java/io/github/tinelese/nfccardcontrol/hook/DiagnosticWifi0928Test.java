package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** Optional platform facts survive the real carriers without becoming measurements. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class DiagnosticWifi0928Test {
    private static final long HCI = 100_000, WALL = 2_000_000_000_000L;
    private static Object invoke(Class<?> owner, Object receiver, String name, Class<?>[] types, Object... args) throws Exception {
        Method method = owner.getDeclaredMethod(name, types); method.setAccessible(true); return method.invoke(receiver, args);
    }
    private static Bundle packet(long at) {
        Bundle packet = new Bundle(); packet.putString("source", "system");
        packet.putString("collectorSession", "diagnostic-0928"); packet.putBoolean("collectorConnected", true);
        packet.putLong("collectorStartedAt", HCI - 1000); packet.putLong("at", at);
        packet.putBundle("signals", new Bundle()); packet.putBundle("signalTimes", new Bundle());
        packet.putBundle("signalMeasurements", new Bundle()); return packet;
    }
    private static Object history() throws Exception {
        Constructor<?> constructor = Class.forName("io.github.tinelese.nfccardcontrol.RadioSnapshotHistory").getDeclaredConstructor();
        constructor.setAccessible(true); Object history = constructor.newInstance(); add(history, packet(HCI - 100), HCI - 100); return history;
    }
    private static void add(Object history, Bundle packet, long received) throws Exception {
        invoke(history.getClass(), history, "add", new Class<?>[]{Bundle.class, long.class}, packet, received);
    }
    private static Bundle before(Object history) throws Exception {
        return (Bundle) invoke(history.getClass(), history, "before", new Class<?>[]{long.class, long.class}, HCI, HCI + 300);
    }
    private static Bundle contact(Object history) throws Exception {
        return (Bundle) invoke(history.getClass(), history, "contactWindow",
            new Class<?>[]{long.class, long.class, long.class, long.class}, HCI - 100, HCI, HCI + 100, HCI + 300);
    }
    @SuppressWarnings("unchecked") private static Map<String,String> capture(Bundle packet, long cutoff) throws Exception {
        return (Map<String,String>) invoke(SmartCoordinator.class, null, "captureAcquisition",
            new Class<?>[]{Bundle.class, long.class}, packet, cutoff);
    }
    private static void diagnosticFields(Bundle packet, long seq) {
        for (String key : RadioAcquisition.WIFI_DIAGNOSTIC_LABELS.keySet()) {
            if (key.startsWith("wifiFiltered")) packet.putInt(key, 1);
            else if (key.equals("wifiPlatformStatus")) packet.putString(key, "supported");
            else if (key.equals("wifiPlatformTrace")) packet.putString(key, ("#" + seq + " failure!=-9:real-current ").concat("x".repeat(256)).substring(0, 256));
            else if (key.equals("wifiPlatformPreviousTrace")) packet.putString(key, ("#" + (seq - 1) + " failure!=-1:late-prior ").concat("y".repeat(256)).substring(0, 256));
            else packet.putLong(key, HCI + 50);
        }
        packet.putLong("wifiPlatformRequestSeq", seq);
        packet.putLong("wifiRawTimestampMax", HCI + 5_000_000); // Real diagnostic of rejected future time, never a usable sample.
        packet.putString("wifiObservationState", "empty"); packet.putString("wifiRequestState", "rejected");
        for (String key : List.of("wifiScanReceived", "wifiScanUsable", "wifiScanEligible", "wifiScanOmitted",
                "wifiFilteredStale", "wifiFilteredInvalid", "wifiFilteredWeak")) packet.putInt(key, 0);
        for (String key : List.of("wifiError", "wifiConnectionError", "wifiRequestError")) packet.putString(key, "e".repeat(256));
    }
    private static SmartEngine.Frame emptyFrame(long at) { return new SmartEngine.Frame(Map.of(), Set.of(), at, 9); }
    private static ObservationLedger.Visit archive(ObservationLedger ledger, String id, long at, Map<String,String> fields) {
        Map<String,Map<String,String>> raw = fields.isEmpty() ? Map.of() : Map.of(RadioAcquisition.RAW_KEY, fields);
        return ledger.record(id, "A", emptyFrame(at), WALL, false, false, EvidenceIdentity.unknown(), raw);
    }
    private static Bundle wifiDetails(ObservationLedger ledger, ObservationLedger.Visit visit) {
        var state = new LearningBrowserModel.State(ledger, new SmartEngine(), new DailyLearning(),
            List.of(new SmartEngine.Card("A", "门卡", true, "")), WALL);
        Bundle detail = LearningBrowserModel.record(state, LearningBrowserModel.observationId(visit));
        ArrayList<Bundle> clues = detail.getParcelableArrayList("clues"); assertNotNull(clues);
        return clues.stream().filter(row -> "wifi".equals(row.getString("kind"))).findFirst().orElseThrow();
    }
    private static Map<String,String> displayFields(Bundle wifi) {
        ArrayList<Bundle> rows = wifi.getParcelableArrayList("collectionDetails"); assertNotNull(rows);
        Map<String,String> fields = new HashMap<>(); rows.forEach(row -> fields.put(row.getString("label"), row.getString("value"))); return fields;
    }

    @Test public void cancellationSurvivesArchivePersistenceAndBrowserWithoutInventingRadioClues() throws Exception {
        Bundle packet = packet(HCI); diagnosticFields(packet, 3);
        packet.putString("wifiObservationState", "cancelled"); packet.putString("bleObservationState", "observed");
        packet.putLong("receivedAt", HCI);
        Map<String,String> fields = capture(packet, HCI);
        ObservationLedger ledger = new ObservationLedger();
        archive(ledger, "cancelled-visit", HCI, fields);
        var encoded = LearningPersistence.write(new LearningPersistence.Data(List.of(), List.of(), List.of(), ledger.visits, 0, 0));
        var restored = LearningPersistence.read(encoded);
        assertEquals("cancelled", restored.visits().get(0).rawDetails().get(RadioAcquisition.RAW_KEY).get("wifiState"));
        ObservationLedger after = new ObservationLedger(); after.visits.addAll(restored.visits());
        Bundle wifi = wifiDetails(after, after.visits.get(0));
        assertEquals(0, wifi.getInt("count"));
        assertTrue(wifi.getString("collectionStatus").contains("已取消"));
        assertTrue(restored.samples().isEmpty());
    }

    @Test public void completeDiagnosticsCrossProviderContactArchiveAndBrowserWithinBudgetsWithoutCreatingSamples() throws Exception {
        Bundle supplied = packet(HCI + 50); diagnosticFields(supplied, 42);
        Bundle handshake = (Bundle) invoke(EnvironmentProvider.class, null, "collectorDiagnostics", new Class<?>[]{Bundle.class}, supplied);
        assertEquals(14, RadioAcquisition.WIFI_DIAGNOSTIC_LABELS.size());
        for (String key : RadioAcquisition.WIFI_DIAGNOSTIC_LABELS.keySet()) assertEquals(key, supplied.get(key), handshake.get(key));
        Bundle carried = packet(HCI + 50); carried.putAll(handshake);
        Object history = history(); add(history, carried, HCI + 300);
        Bundle projected = contact(history); assertTrue(projected.getBoolean("contactProjection"));
        for (String key : RadioAcquisition.WIFI_DIAGNOSTIC_LABELS.keySet()) assertEquals(key, supplied.get(key), projected.get(key));
        Map<String,String> fields = capture(projected, HCI + 300);
        assertTrue(fields.size() > 24); assertTrue(fields.size() <= 48); assertEquals(48, RadioAcquisition.MAX_FIELDS);
        assertTrue(fields.values().stream().mapToInt(String::length).sum() <= RadioAcquisition.MAX_VALUE_CHARS);
        for (String key : RadioAcquisition.WIFI_DIAGNOSTIC_LABELS.keySet()) assertEquals(key, supplied.get(key).toString(), fields.get(key));
        var fit = ObservationLedger.fitRawDetailsDetailed(emptyFrame(HCI + 300), Map.of(RadioAcquisition.RAW_KEY, fields));
        assertEquals(0, fit.invalidRows()); assertEquals(0, fit.omittedRows());
        assertEquals(fields, fit.details().get(RadioAcquisition.RAW_KEY));
        // Exercise all seven historical text fields plus both new 256-char traces.
        // Their realistic combined size exceeds the old general-radio 2048-char budget.
        Bundle maximum = supplied.deepCopy(); maximum.putLong("receivedAt", HCI + 300);
        for (String key : List.of("wifiError", "wifiConnectionError", "wifiRequestError", "bleError",
                "cellStatus", "cellListener", "collectorSession")) maximum.putString(key, "z".repeat(256));
        for (String key : List.of("bleWindowCount", "cellReceived", "cellCount", "cellStale", "cellInvalid", "cellWeak", "cellUnsupported"))
            maximum.putInt(key, 1);
        maximum.putString("bleObservationState", "observed"); maximum.putBoolean("cellInProgress", true);
        Bundle maximumCarrier = (Bundle) invoke(EnvironmentProvider.class, null, "collectorDiagnostics", new Class<?>[]{Bundle.class}, maximum);
        maximumCarrier.putLong("receivedAt", HCI + 300);
        Map<String,String> maximumFields = capture(maximumCarrier, HCI + 300);
        int maximumCharacters = maximumFields.values().stream().mapToInt(String::length).sum();
        assertTrue(maximumCharacters > 2048); assertTrue(maximumCharacters <= RadioAcquisition.MAX_VALUE_CHARS);
        assertTrue(maximumFields.size() <= 48); assertEquals(4096, RadioAcquisition.MAX_VALUE_CHARS);
        var maximumFit = ObservationLedger.fitRawDetailsDetailed(emptyFrame(HCI + 300), Map.of(RadioAcquisition.RAW_KEY, maximumFields));
        assertEquals(0, maximumFit.invalidRows()); assertEquals(0, maximumFit.omittedRows());
        assertEquals(maximumFields, maximumFit.details().get(RadioAcquisition.RAW_KEY));
        ObservationLedger ledger = new ObservationLedger(); var visit = archive(ledger, "complete", HCI + 300, fields);
        assertEquals(fields, visit.rawDetails().get(RadioAcquisition.RAW_KEY));
        Map<String,String> rendered = displayFields(wifiDetails(ledger, visit));
        for (String key : RadioAcquisition.WIFI_DIAGNOSTIC_LABELS.keySet())
            assertEquals(key, fields.get(key), rendered.get(RadioAcquisition.WIFI_DIAGNOSTIC_LABELS.get(key)));
        assertTrue(visit.frame().signals().isEmpty()); assertTrue(visit.frame().observed().isEmpty());
        assertTrue(visit.learningIdentity().featureMeasurements().isEmpty()); assertTrue(visit.samples().isEmpty());
        assertTrue(projected.getBundle("signals").isEmpty());
        SmartEngine engine = new SmartEngine();
        engine.learn("A", visit.learningFrame(), visit.learningWall(), false, false, true, visit.learningIdentity());
        assertTrue(engine.samples.isEmpty()); assertTrue(engine.sceneMemory.snapshot().entries().isEmpty());
    }

    @Test public void missingHistoricalDiagnosticsStayUnknownAndLatePriorTraceCannotRewriteEarlierOrCurrentRequest() throws Exception {
        Object history = history(); Bundle frozenBefore = before(history);
        assertTrue(capture(frozenBefore, HCI).isEmpty());
        ObservationLedger ledger = new ObservationLedger(); var earlier = archive(ledger, "before", HCI, Map.of());
        Bundle supplied = packet(HCI + 50); diagnosticFields(supplied, 42); add(history, supplied, HCI + 300);
        Bundle projected = contact(history); String current = projected.getString("wifiPlatformTrace");
        String previous = projected.getString("wifiPlatformPreviousTrace");
        assertTrue(current.startsWith("#42 ")); assertTrue(previous.startsWith("#41 "));
        supplied.putString("wifiPlatformTrace", "#99 mutated"); projected.putString("wifiPlatformPreviousTrace", "#99 mutated");
        Bundle repeated = contact(history);
        assertEquals(current, repeated.getString("wifiPlatformTrace")); assertEquals(previous, repeated.getString("wifiPlatformPreviousTrace"));
        for (String key : RadioAcquisition.WIFI_DIAGNOSTIC_LABELS.keySet()) {
            assertFalse(key, frozenBefore.containsKey(key)); assertFalse(key, before(history).containsKey(key));
        }
        assertTrue(capture(before(history), HCI).isEmpty());
        Map<String,String> oldDisplay = displayFields(wifiDetails(ledger, earlier));
        assertEquals("当时采集状态未记录", oldDisplay.get("当时采集状态"));
        for (String label : RadioAcquisition.WIFI_DIAGNOSTIC_LABELS.values()) assertFalse(label, oldDisplay.containsKey(label));
        Map<String,String> captured = capture(repeated, HCI + 300);
        assertEquals(current, captured.get("wifiPlatformTrace")); assertEquals(previous, captured.get("wifiPlatformPreviousTrace"));
        assertTrue(capture(repeated, HCI).isEmpty()); // A later receipt cannot describe the earlier HCI snapshot.
        String timeline = (String) invoke(SmartCoordinator.class, null, "collectionTimeline", new Class<?>[]{Bundle.class}, repeated);
        assertTrue(timeline.contains("Wi-Fi系统路径=" + current)); assertTrue(timeline.contains("先前请求回执=" + previous));
        assertTrue(earlier.rawDetails().isEmpty()); assertTrue(earlier.learningFrame().signals().isEmpty());
    }
}
