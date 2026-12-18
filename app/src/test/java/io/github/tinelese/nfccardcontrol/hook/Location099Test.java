package io.github.tinelese.nfccardcontrol.hook;

import android.location.Location;
import android.os.Bundle;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.util.*;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContentResolver;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;
import static org.junit.Assert.*;

/** Frozen location is browsable evidence, never an additional classifier signal or success label. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class Location099Test {
    private static final String A = Review060RegressionTest.A, FIX = ObservationLedger.LOCATION_RAW_KEY;
    public static class Broker extends FrameCapture097Test.Broker {
        static Bundle causal;
        static long readerGeneration;
        static int clearCalls;
        private Bundle ordinary(String method, String arg, Bundle extras) {
            if (method.equals("readerClear") && readerGeneration >= 0) {
                assertNotNull(extras); long target = extras.getLong("generation", -1);
                assertTrue("Clear must address the current or next protocol generation",
                    target == readerGeneration || target == readerGeneration + 1);
                readerGeneration = target; clearCalls++;
            }
            Bundle result = super.call(method, arg, extras);
            if (readerGeneration >= 0 && (method.equals("peek") || method.equals("readerClear"))) {
                result.putLong("readerGeneration", readerGeneration);
                result.putLong("readerLearningGeneration", readerGeneration);
                result.putLong("readerClearGeneration", readerGeneration);
                result.putBoolean("readerClearPending", false); result.putString("readerClearCode", "OK");
                if (method.equals("readerClear")) result.putString("code", "OK");
            }
            return result;
        }
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if (!method.equals("causalBefore")) return ordinary(method, arg, extras);
            if (causal == null) return new Bundle();
            Bundle result = causal.deepCopy(); result.putBoolean("causalProjection", true);
            result.putLong("causalCutoff", extras.getLong("cutoff")); result.putLong("causalReadAt", now());
            return result;
        }
    }
    private FrameCapture097Test.Rig rig;
    private long hciAt;
    @Before public void setup() throws Exception {
        rig = new FrameCapture097Test.Rig(); rig.setup(); Broker.readerGeneration = -1; Broker.clearCalls = 0; Broker.causal = null;
        org.robolectric.Shadows.shadowOf(rig.fixture.context.getSystemService(android.location.LocationManager.class))
            .setLocationEnabled(true);
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
    }
    @After public void cleanup() { if (rig != null) rig.close(); }
    private static long now() { return SystemClock.elapsedRealtime(); }
    private static Location fix(long sampledAt) {
        Location fix = new Location("gps"); fix.setLatitude(31.123456789); fix.setLongitude(121.987654321);
        fix.setAccuracy(6.25f); fix.setElapsedRealtimeNanos(sampledAt * 1000000 + 123456); return fix;
    }
    private static Bundle packet(Location fix, Map<String,Integer> signals) {
        Bundle packet = FrameCapture097Test.packet(signals, now(), "location099-radio");
        if (fix != null) packet.putParcelable("location", fix);
        packet.putBoolean("locationEnabled", fix != null); return packet;
    }
    private void begin(Location fix, Map<String,Integer> signals) throws Exception {
        // The shared ingress rig expects an entry preview; a coarse cell supplies that
        // when testing a later-only fix, without supplying learnable wireless evidence.
        boolean validPreview = fix != null && fix.hasAccuracy() && !fix.isMock();
        Map<String,Integer> entry = !validPreview && signals.isEmpty() ? Map.of("t:cell", -95) : signals;
        rig.begin("location099-contact", packet(fix, entry));
        rig.fixture.waitMs(40); hciAt = now(); rig.hci(A, hciAt);
    }
    private ObservationLedger.Visit saved() throws Exception {
        assertEquals(1, rig.ledger().visits.size()); return rig.ledger().visits.get(0);
    }
    private LearningBrowserModel.State state() throws Exception {
        long wall = ((java.util.function.LongSupplier)get(rig.smart, "wallClock")).getAsLong();
        return new LearningBrowserModel.State(rig.ledger(), rig.engine(), rig.daily(), List.of(new SmartEngine.Card(A, "A", true, "")), wall);
    }
    private Bundle locationGroup(ObservationLedger.Visit visit) throws Exception {
        Bundle record = LearningBrowserModel.record(state(), LearningBrowserModel.observationId(visit));
        ArrayList<Bundle> clues = record.getParcelableArrayList("clues");
        return clues.stream().filter(row -> "location".equals(row.getString("kind"))).findFirst().orElse(null);
    }
    private static Map<String,String> archived(Location fix, long received) {
        return Map.of("latitude", Double.toString(fix.getLatitude()), "longitude", Double.toString(fix.getLongitude()),
            "accuracy", Float.toString(fix.getAccuracy()), "provider", fix.getProvider(),
            "sampledElapsedNanos", Long.toString(fix.getElapsedRealtimeNanos()), "receivedElapsed", Long.toString(received), "isMock", "false");
    }
    @Test public void actualFixWithoutNearbyFencePersistsCoordinatesPrecisionAndOriginalWallPair() throws Exception {
        long sampledAt = now() - 500; Location original = fix(sampledAt); long nanos = original.getElapsedRealtimeNanos();
        begin(original, Map.of("w:site", -50)); original.setLatitude(0); original.setLongitude(0);
        rig.finish(); var visit = saved(); Map<String,String> stored = visit.rawDetails().get(FIX);
        assertNotNull(stored); assertEquals("31.123456789", stored.get("latitude")); assertEquals("121.987654321", stored.get("longitude"));
        assertEquals("6.25", stored.get("accuracy")); assertEquals("gps", stored.get("provider"));
        assertEquals(Long.toString(nanos), stored.get("sampledElapsedNanos")); assertTrue(visit.frame().near().isEmpty());
        assertFalse(visit.frame().signals().containsKey(FIX)); assertFalse(visit.identity().featureMeasurements().containsKey(FIX));
        Bundle group = locationGroup(visit); assertNotNull(group); assertEquals(1, group.getInt("count"));
        Bundle entry = group.<Bundle>getParcelableArrayList("entries").get(0);
        assertEquals(visit.wall() - (hciAt - sampledAt), entry.getLong("sampledWall"));
        assertTrue(entry.<Bundle>getParcelableArrayList("fields").stream().anyMatch(row -> "纬度".equals(row.getString("label"))
            && "31.123456789".equals(row.getString("value"))));
        String encoded = rig.fixture.context.getSharedPreferences("audit060_model", 0).getString("model", "");
        assertEquals(11, new JSONObject(encoded).getInt("version"));
        var decoded = LearningPersistence.readDetailed(encoded); assertEquals(0, decoded.rejectedRows());
        assertEquals(visit, decoded.data().visits().get(0));
    }
    @Test public void oneFixWithTwoNearbyCardsIsOneLocationWithBothCardMarkersInsideItsDetails() throws Exception {
        begin(fix(now() - 100), Map.of()); rig.finish(); var original = saved();
        String other = Review060RegressionTest.B;
        var frame = new SmartEngine.Frame(original.frame().signals(), Set.of(A, other), original.frame().elapsed(),
            original.frame().hour(), original.frame().observed(), original.frame().completeScans());
        rig.ledger().clear(); var visit = rig.ledger().record("location-nearby", A, frame, original.wall(),
            false, false, original.identity(), original.rawDetails());
        var state = new LearningBrowserModel.State(rig.ledger(), rig.engine(), rig.daily(),
            List.of(new SmartEngine.Card(A, "甲", true, ""), new SmartEngine.Card(other, "乙", true, "")), original.wall());
        Bundle record = LearningBrowserModel.record(state, LearningBrowserModel.observationId(visit));
        assertEquals("定位 1", record.getString("summary"));
        Bundle group = record.<Bundle>getParcelableArrayList("clues").stream()
            .filter(row -> "location".equals(row.getString("kind"))).findFirst().orElseThrow();
        assertEquals(1, group.getInt("count")); assertEquals(1, group.<Bundle>getParcelableArrayList("entries").size());
        ArrayList<Bundle> fields = group.<Bundle>getParcelableArrayList("entries").get(0).getParcelableArrayList("fields");
        assertTrue(fields.stream().anyMatch(row -> "接近标记".equals(row.getString("label"))
            && ("甲（卡片 AID：" + A + "）").equals(row.getString("value"))));
        assertTrue(fields.stream().anyMatch(row -> "接近标记".equals(row.getString("label"))
            && ("乙（卡片 AID：" + other + "）").equals(row.getString("value"))));
    }
    @Test public void positionOnlyHciRemainsBrowsableWithoutCreatingAnySampleOrMeasurementSignal() throws Exception {
        begin(fix(now() - 100), Map.of()); rig.finish(); var visit = saved();
        assertTrue(visit.frame().signals().isEmpty()); assertTrue(visit.identity().featureMeasurements().isEmpty());
        assertTrue(visit.rawDetails().containsKey(FIX)); assertNotNull(locationGroup(visit));
        assertTrue(rig.engine().samples.isEmpty()); assertTrue(rig.daily().tentative.isEmpty()); assertFalse(visit.trusted());
        assertTrue(((String)get(rig.smart, "dailyMessage")).contains("当时定位已保存"));
    }
    @Test public void turningLocationOffAndRefreshingCannotEraseTheSavedFix() throws Exception {
        begin(fix(now() - 100), Map.of()); rig.finish(); var original = saved();
        Broker.receive(packet(null, Map.of())); rig.smart.refresh(false, ""); rig.fixture.idle();
        assertEquals(original, saved()); assertNotNull(locationGroup(saved()));
        assertEquals(original.rawDetails(), saved().rawDetails());
    }
    @Test public void causalFixUsesItsActualLateReceiptAndNeverBecomesAClassifierFeature() throws Exception {
        begin(null, Map.of()); rig.fixture.waitMs(100); long receipt = now();
        Bundle causal = packet(fix(hciAt - 1), Map.of()); causal.putLong("receivedAt", receipt);
        causal.putLong("locationReceivedAt", receipt); causal.putBundle("signalReceivedTimes", new Bundle());
        Broker.causal = causal; rig.fixture.waitMs(hciAt + 3000 - now()); rig.finish();
        var visit = saved(); assertEquals(Long.toString(receipt), visit.rawDetails().get(FIX).get("receivedElapsed"));
        assertEquals(hciAt - 1, ObservationLedger.locationSampledElapsed(visit.rawDetails().get(FIX)));
        assertTrue(visit.frame().signals().isEmpty()); assertTrue(rig.engine().samples.isEmpty());
        Bundle entry = locationGroup(visit).<Bundle>getParcelableArrayList("entries").get(0);
        assertTrue(entry.<Bundle>getParcelableArrayList("fields").stream().anyMatch(row -> "时序".equals(row.getString("label"))));
    }
    @Test public void locationActuallySampledAfterHciIsNeverArchivedByTheLatePath() throws Exception {
        begin(null, Map.of()); rig.fixture.waitMs(100);
        Bundle causal = packet(fix(hciAt + 1), Map.of()); causal.putLong("receivedAt", now()); causal.putLong("locationReceivedAt", now());
        causal.putBundle("signalReceivedTimes", new Bundle()); Broker.causal = causal;
        rig.fixture.waitMs(hciAt + 3000 - now()); rig.finish(); assertFalse(saved().rawDetails().containsKey(FIX));
    }
    @Test public void lateLocationWithoutItsOwnReceiptCannotBorrowThePacketReceipt() throws Exception {
        begin(null, Map.of()); rig.fixture.waitMs(100);
        Bundle causal = packet(fix(hciAt - 1), Map.of()); causal.putLong("receivedAt", now());
        causal.putBundle("signalReceivedTimes", new Bundle()); Broker.causal = causal;
        rig.fixture.waitMs(hciAt + 3000 - now()); rig.finish(); assertFalse(saved().rawDetails().containsKey(FIX));
    }
    @Test public void missingAccuracyIsNotAnObservedPositionFix() throws Exception {
        Location invalid = fix(now() - 1); invalid.removeAccuracy(); begin(invalid, Map.of()); rig.finish();
        assertFalse(saved().rawDetails().containsKey(FIX)); assertNull(locationGroup(saved()));
    }
    @Test public void mockLocationIsNotArchivedAsAnActualFix() throws Exception {
        Location invalid = fix(now() - 1); invalid.setMock(true); begin(invalid, Map.of()); rig.finish();
        assertFalse(saved().rawDetails().containsKey(FIX));
    }
    @Test public void malformedCoordinatesTimesAndSchemaAreRejectedWithoutDroppingRealRadioDetails() {
        long at = 200000; var frame = new SmartEngine.Frame(Map.of("w:site", -50), Set.of(), at, 9);
        Map<String,String> valid = archived(fix(at - 100), at);
        List<Map<String,String>> invalid = new ArrayList<>();
        for (var pair : List.of(Map.entry("latitude", "NaN"), Map.entry("latitude", "90.01"), Map.entry("longitude", "181"),
                Map.entry("accuracy", "-1"), Map.entry("accuracy", "Infinity"), Map.entry("provider", ""),
                Map.entry("sampledElapsedNanos", Long.toString((at + 1) * 1000000)),
                Map.entry("sampledElapsedNanos", Long.toString((at - 90001) * 1000000)),
                Map.entry("receivedElapsed", Long.toString(at - 101)), Map.entry("receivedElapsed", Long.toString(at + 3501)),
                Map.entry("isMock", "true"))) {
            Map<String,String> bad = new HashMap<>(valid); bad.put(pair.getKey(), pair.getValue()); invalid.add(bad);
        }
        Map<String,String> extra = new HashMap<>(valid); extra.put("label", "unvalidated"); invalid.add(extra);
        for (Map<String,String> bad : invalid) {
            var fit = ObservationLedger.fitRawDetailsDetailed(frame, Map.of(FIX, bad, "w:site", Map.of("ssid", "real")));
            assertFalse(fit.details().containsKey(FIX)); assertEquals(1, fit.invalidRows());
            assertEquals(Map.of("ssid", "real"), fit.details().get("w:site"));
        }
    }
    @Test public void locationMetadataCannotBeSmuggledIntoModelSignals() {
        long at = 200000; var frame = new SmartEngine.Frame(Map.of(FIX, -50), Set.of(), at, 9);
        var fit = ObservationLedger.fitRawDetailsDetailed(frame, Map.of(FIX, archived(fix(at - 1), at)));
        assertTrue(fit.details().isEmpty()); assertEquals(1, fit.invalidRows());
    }
    @Test public void rawBudgetIncludesPositionAndRetainsItBeforeOptionalRadioDisplayRows() {
        long at = 200000; Map<String,Integer> signals = new LinkedHashMap<>(); Map<String,Map<String,String>> raw = new HashMap<>();
        raw.put(FIX, archived(fix(at - 1), at));
        for (int i = 0; i < 128; i++) {
            String key = "w:radio" + i; signals.put(key, -50); Map<String,String> detail = new HashMap<>();
            for (int j = 0; j < 10; j++) detail.put("field" + j, "x".repeat(120)); raw.put(key, detail);
        }
        var frame = new SmartEngine.Frame(signals, Set.of(), at, 9);
        var fit = ObservationLedger.fitRawDetailsDetailed(frame, raw); assertTrue(fit.details().containsKey(FIX));
        assertTrue(fit.omittedRows() > 0); assertEquals(0, fit.invalidRows());
        assertTrue(fit.details().size() <= ObservationLedger.MAX_RAW_FEATURES);
        assertTrue(fit.jsonBytes() <= ObservationLedger.MAX_RAW_JSON_BYTES);
        assertEquals(fit.jsonBytes(), ObservationLedger.rawDetailsJsonBytes(frame, fit.details()));
        ObservationLedger ledger = new ObservationLedger();
        for (int i = 0; i < 50; i++) ledger.record("position-budget-" + i, A, frame, 2000000000000L + i, false, false,
            new EvidenceIdentity("contact" + i, "visit" + i, "measure" + i, "", EvidenceIdentity.Origin.EXPLORATION), fit.details());
        assertTrue(ledger.rawHistoryBudget().omittedRecords() > 0);
        assertTrue(ledger.rawHistoryBudget().usedBytes() <= ObservationLedger.MAX_RAW_HISTORY_JSON_BYTES);
    }
    @Test public void revocationRestorationAndAliasMaintenanceKeepTheOriginalPosition() throws Exception {
        begin(fix(now() - 100), Map.of()); rig.finish(); var original = saved();
        var revoked = rig.ledger().revoke(original.recordId(), original.revision(), "user withdrawal", original.wall());
        assertEquals(original.rawDetails(), revoked.rawDetails()); assertNotNull(locationGroup(revoked));
        rig.ledger().remapSignals(Map.of("w:old", "w:new")); assertEquals(original.rawDetails(), saved().rawDetails());
        var restored = rig.ledger().restore(revoked.recordId(), revoked.revision(), "", revoked.wall());
        assertNotNull(restored); assertEquals(original.rawDetails(), restored.rawDetails()); assertTrue(rig.engine().samples.isEmpty());
    }
    @Test @SuppressWarnings("unchecked")
    public void clearCancelsAnUncommittedPositionAndLateClosuresCannotRestoreIt() throws Exception {
        begin(fix(now() - 100), Map.of()); Runnable capture = (Runnable)get(rig.smart, "causalLearningTask");
        Runnable commit = (Runnable)get(rig.smart, "pendingLearning");
        rig.ledger().record("position-before-clear", A, rig.frozen(), state().wall(), false, false, rig.identity(),
            (Map<String,Map<String,String>>)get(rig.smart, "tapRawDetails"));
        var save = SmartCoordinator.class.getDeclaredMethod("save"); save.setAccessible(true); assertEquals(true, save.invoke(rig.smart));
        var prefs = rig.fixture.context.getSharedPreferences("audit060_model", 0);
        assertTrue(LearningPersistence.read(prefs.getString("model", "")).visits().get(0).rawDetails().containsKey(FIX));
        long generation = prefs.getLong("learning_generation", 0); Broker.readerGeneration = 11;
        assertEquals("OK", rig.smart.clearLearningResult().getString("code")); rig.fixture.idle();
        assertEquals(1, Broker.clearCalls); assertEquals(12, Broker.readerGeneration);
        assertEquals(generation + 1, prefs.getLong("learning_generation", -1));
        assertEquals(12, prefs.getLong("reader_min_generation", -1)); assertFalse(prefs.contains("reader_clear_target"));
        assertEquals(-1L, get(rig.smart, "pendingReaderClear")); assertNull(get(rig.smart, "causalLearningTask"));
        assertTrue(LearningPersistence.read(prefs.getString("model", "")).visits().isEmpty());
        capture.run(); commit.run(); assertTrue(rig.ledger().visits.isEmpty()); assertTrue(rig.engine().samples.isEmpty());
        assertTrue(LearningPersistence.read(prefs.getString("model", "")).visits().isEmpty());
    }
    @Test public void formatNineIsRejectedAndMalformedCurrentLocationCannotBypassStorageValidation() throws Exception {
        begin(fix(now() - 100), Map.of()); rig.finish();
        String current = rig.fixture.context.getSharedPreferences("audit060_model", 0).getString("model", "");
        assertThrows(org.json.JSONException.class, () -> LearningPersistence.read(new JSONObject(current).put("version", 9).toString()));
        JSONObject corrupted = new JSONObject(current); corrupted.getJSONArray("visits").getJSONObject(0)
            .getJSONObject("rawDetails").getJSONObject(FIX).put("latitude", "NaN");
        var result = LearningPersistence.readDetailed(corrupted.toString());
        assertEquals(1, result.rejectedRows()); assertTrue(result.data().visits().isEmpty());
    }
}
