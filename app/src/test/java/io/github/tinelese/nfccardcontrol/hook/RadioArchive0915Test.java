package io.github.tinelese.nfccardcontrol.hook;

import android.os.Bundle;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.util.*;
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

/** Actual HCI/quiet-save ingress; causal Provider replies are controlled separately
 * from the real history/collector tests. No callback time is used as sample time. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class RadioArchive0915Test {
    private static final String A = FrameCapture097Test.A;
    private static final Map<String,Integer> PRE = Map.of("w:entry", -90);
    private static final Map<String,Integer> FRESH = Map.of("w:site", -50, "b:door", -60, "t:cell", -95);
    public static class Broker extends FrameCapture097Test.Broker {
        static Bundle causal, contact, contactQuery;
        static int causalCalls, contactCalls;
        static long causalDelay;
        private static Bundle projection(Bundle input, long cutoff) {
            Bundle out = input.deepCopy(); out.putBoolean("causalProjection", true);
            out.putLong("causalCutoff", cutoff); out.putLong("causalReadAt", now()); return out;
        }
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if (method.equals("causalBefore")) {
                causalCalls++; if (causalDelay > 0) FrameCapture097Test.advance(causalDelay);
                return causal == null ? new Bundle() : projection(causal, extras.getLong("cutoff"));
            }
            if (method.equals("contactWindow")) {
                contactCalls++; contactQuery = new Bundle(extras);
                if (contact == null) return new Bundle();
                Bundle out = contact.deepCopy(); out.putBoolean("contactProjection", true);
                out.putString("collectorSession", "radio-archive0915");
                out.putLong("contactFrom", extras.getLong("from")); out.putLong("contactHci", extras.getLong("hci"));
                out.putLong("contactThrough", extras.getLong("through")); out.putLong("contactReadAt", now());
                out.putBundle("preHci", causal == null ? new Bundle() : projection(causal, extras.getLong("hci")));
                return out;
            }
            return super.call(method, arg, extras);
        }
    }
    private FrameCapture097Test.Rig rig;
    private long hci;
    @Before public void setup() throws Exception {
        rig = new FrameCapture097Test.Rig(); rig.setup();
        Broker.causal = Broker.contact = Broker.contactQuery = null; Broker.causalCalls = Broker.contactCalls = 0;
        Broker.causalDelay = 0;
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
    }
    @After public void cleanup() { if (rig != null) rig.close(); }
    private static long now() { return SystemClock.elapsedRealtime(); }
    private void until(long at) { rig.fixture.waitMs(Math.max(0, at - now())); }
    private static Bundle packet(Map<String,Integer> signals, long sampled) {
        Bundle packet = FrameCapture097Test.packet(signals, sampled, "archive0915");
        packet.putString("collectorSession", "radio-archive0915"); return packet;
    }
    private void begin(Bundle before) throws Exception {
        rig.begin("archive0915-contact", packet(PRE, now()));
        ((VisitTracker)get(rig.smart, "visits")).selected(A, "archive-choice", EvidenceIdentity.Origin.EXPLORATION,
            now(), 2_000_000_000_000L);
        set(rig.smart, "tapWasExplored", true); set(rig.smart, "tapWasPredicted", true);
        set(rig.smart, "tapSubmittedAid", A); set(rig.smart, "tapSelectedAid", A);
        if (before != null) Broker.receive(before);
        rig.fixture.waitMs(40); hci = now(); rig.hci(A, hci);
        assertNotNull(get(rig.smart, "pendingLearning"));
    }
    private Bundle delivered(Map<String,Integer> signals, long sampled) {
        Bundle data = packet(signals, sampled); data.putLong("at", now()); data.putLong("receivedAt", now());
        Bundle receipts = new Bundle(); signals.keySet().forEach(key -> receipts.putLong(key, now()));
        data.putBundle("signalReceivedTimes", receipts); return data;
    }
    private void notifyRadio() throws Exception {
        var changed = SmartCoordinator.class.getDeclaredMethod("radioChanged"); changed.setAccessible(true); changed.invoke(rig.smart); rig.fixture.idle();
    }
    private ObservationLedger.Visit save() throws Exception {
        rig.finish(); assertEquals(1, rig.ledger().visits.size()); return rig.ledger().visits.get(0);
    }
    private Bundle detail(ObservationLedger.Visit visit) throws Exception {
        var state = new LearningBrowserModel.State(rig.ledger(), rig.engine(), rig.daily(),
            List.of(new SmartEngine.Card(A, "A", true, "")), visit.wall());
        return LearningBrowserModel.record(state, LearningBrowserModel.observationId(visit));
    }
    private static Bundle clue(Bundle record, String kind) {
        ArrayList<Bundle> clues = record.getParcelableArrayList("clues");
        return clues.stream().filter(row -> kind.equals(row.getString("kind"))).findFirst().orElseThrow();
    }
    @Test public void zeroRadioArchiveKeepsActualStatesAcrossPersistenceAndShowsEveryModality() throws Exception {
        Bundle original = packet(Map.of(), now()); original.putString("wifiObservationState", "denied");
        original.putString("wifiError", "SecurityException"); original.putString("bleObservationState", "pending");
        original.putBoolean("cellInProgress", true); original.putInt("wifiScanReceived", -1);
        original.putInt("wifiScanUsable", 0); original.putInt("bleWindowCount", 0);
        begin(original); ObservationLedger.Visit visit = save();
        assertTrue(visit.frame().signals().isEmpty()); assertTrue(rig.engine().samples.isEmpty());
        Map<String,String> diagnostic = visit.rawDetails().get(RadioAcquisition.RAW_KEY);
        assertNotNull(diagnostic); assertEquals("denied", diagnostic.get("wifiState"));
        assertEquals("pending", diagnostic.get("bleState")); assertEquals("pending", diagnostic.get("cellState"));
        assertTrue(Long.parseLong(diagnostic.get("snapshotAt")) <= hci);
        var decoded = LearningPersistence.readDetailed(rig.fixture.context.getSharedPreferences("audit060_model", 0).getString("model", ""));
        assertEquals(0, decoded.rejectedRows()); assertEquals(visit, decoded.data().visits().get(0));
        Bundle record = detail(visit);
        for (String kind : List.of("wifi", "bluetooth", "cell")) {
            Bundle group = clue(record, kind); assertEquals(0, group.getInt("count"));
            assertTrue(group.getParcelableArrayList("entries").isEmpty());
            assertFalse(group.getString("collectionStatus").isBlank());
            assertFalse(group.getParcelableArrayList("collectionDetails").isEmpty());
        }
    }
    @Test public void oldEmptyArchiveShowsUnknownWithoutInventingStateOrDevices() throws Exception {
        Bundle original = packet(Map.of(), now()); original.putLong("receivedAt", now());
        var capture = SmartCoordinator.class.getDeclaredMethod("captureAcquisition", Bundle.class, long.class); capture.setAccessible(true);
        assertEquals(Map.of(), capture.invoke(null, original, now()));
        original.putString("wifiRequestState", "idle"); original.putString("wifiRequestError", "");
        assertEquals(Map.of(), capture.invoke(null, original, now()));
        begin(original); ObservationLedger.Visit visit = save();
        assertFalse(visit.rawDetails().containsKey(RadioAcquisition.RAW_KEY));
        for (String kind : List.of("wifi", "bluetooth", "cell")) {
            Bundle group = clue(detail(visit), kind); assertEquals(0, group.getInt("count"));
            assertEquals("当时采集状态未记录", group.getString("collectionStatus"));
        }
    }
    @Test public void acceptedRequestKeepsIndependentEmptyOrTimedOutObservationThroughArchive() throws Exception {
        Bundle original = packet(Map.of(), now()); original.putString("wifiRequestState", "accepted");
        original.putLong("receivedAt", now());
        original.putString("wifiRequestError", ""); original.putString("wifiObservationState", "timeout");
        var capture = SmartCoordinator.class.getDeclaredMethod("captureAcquisition", Bundle.class, long.class); capture.setAccessible(true);
        @SuppressWarnings("unchecked") Map<String,String> timedOut = (Map<String,String>)capture.invoke(null, original, now());
        assertEquals("accepted", timedOut.get("wifiRequestState")); assertEquals("timeout", timedOut.get("wifiState"));
        assertFalse(timedOut.containsKey("wifiRequestError"));
        original.putString("wifiObservationState", "empty"); original.putInt("wifiScanReceived", 0); original.putInt("wifiScanUsable", 0);
        begin(original); ObservationLedger.Visit visit = save();
        Map<String,String> saved = visit.rawDetails().get(RadioAcquisition.RAW_KEY);
        assertEquals("accepted", saved.get("wifiRequestState")); assertEquals("empty", saved.get("wifiState"));
        assertFalse(saved.containsKey("wifiRequestError"));
        var restored = LearningPersistence.readDetailed(rig.fixture.context.getSharedPreferences("audit060_model", 0).getString("model", ""));
        assertEquals(0, restored.rejectedRows()); assertEquals(visit, restored.data().visits().get(0));
        Bundle wifi = clue(detail(visit), "wifi"); assertEquals("本次采集返回空结果", wifi.getString("collectionStatus"));
        ArrayList<Bundle> fields = wifi.getParcelableArrayList("collectionDetails");
        assertTrue(fields.stream().anyMatch(row -> "当时最近扫描请求".equals(row.getString("label"))
            && row.getString("value").contains("系统已接受请求")));
        assertEquals(0, wifi.getInt("count")); assertTrue(wifi.getParcelableArrayList("entries").isEmpty());
        assertTrue(visit.frame().signals().isEmpty()); assertTrue(rig.engine().samples.isEmpty());
    }
    @Test public void rejectedRequestDiagnosticIsFrozenAndShownWithoutCreatingRadioClues() throws Exception {
        Bundle original = packet(Map.of(), now()); original.putString("wifiObservationState", "observed");
        original.putString("wifiRequestState", "rejected"); original.putString("wifiRequestError", "request diagnostic");
        original.putInt("wifiScanReceived", 3); original.putInt("wifiScanUsable", 0);
        begin(original); ObservationLedger.Visit visit = save();
        Map<String,String> saved = visit.rawDetails().get(RadioAcquisition.RAW_KEY);
        assertEquals("observed", saved.get("wifiState")); assertEquals("rejected", saved.get("wifiRequestState"));
        assertEquals("request diagnostic", saved.get("wifiRequestError"));
        var restored = LearningPersistence.readDetailed(rig.fixture.context.getSharedPreferences("audit060_model", 0).getString("model", ""));
        assertEquals(0, restored.rejectedRows()); assertEquals(visit, restored.data().visits().get(0));
        Bundle wifi = clue(detail(visit), "wifi"); assertEquals("已收到采集结果", wifi.getString("collectionStatus"));
        ArrayList<Bundle> fields = wifi.getParcelableArrayList("collectionDetails");
        assertTrue(fields.stream().anyMatch(row -> "当时最近扫描请求".equals(row.getString("label"))
            && "系统未接受扫描请求".equals(row.getString("value"))));
        assertTrue(fields.stream().anyMatch(row -> "扫描请求错误".equals(row.getString("label"))
            && "request diagnostic".equals(row.getString("value"))));
        assertEquals(0, wifi.getInt("count")); assertTrue(wifi.getParcelableArrayList("entries").isEmpty());
        assertTrue(visit.frame().signals().isEmpty()); assertTrue(rig.engine().samples.isEmpty());
    }
    @Test public void onlyKnownTimestampExpiryIsExplainedWithoutManufacturingAStoredSignal() throws Exception {
        rig.fixture.waitMs(100000);
        Bundle old = packet(Map.of("w:expired", -50, "b:expired", -60, "w:unknown-clock", -40), now());
        old.putString("wifiObservationState", "observed"); old.putString("bleObservationState", "observed");
        old.getBundle("signalTimes").putLong("w:expired", now() - 90001);
        old.getBundle("signalTimes").putLong("b:expired", now() - 90001);
        old.getBundle("signalTimes").remove("w:unknown-clock");
        begin(old); ObservationLedger.Visit visit = save();
        assertTrue(visit.frame().signals().isEmpty()); assertTrue(rig.engine().samples.isEmpty());
        Map<String,String> state = visit.rawDetails().get(RadioAcquisition.RAW_KEY);
        assertEquals("1", state.get("wifiExpiredCount")); assertEquals("1", state.get("bleExpiredCount"));
        for (String kind : List.of("wifi", "bluetooth")) {
            Bundle group = clue(detail(visit), kind); assertEquals(0, group.getInt("count"));
            ArrayList<Bundle> fields = group.getParcelableArrayList("collectionDetails");
            assertTrue(fields.stream().anyMatch(field -> "本次归档因过期过滤".equals(field.getString("label"))
                && "1".equals(field.getString("value"))));
        }
    }
    @Test public void packetReceiptAndHciStayDistinctAcrossCaptureArchiveRestoreAndProjection() throws Exception {
        long sampled = now() - 100, received = now();
        Bundle original = packet(PRE, sampled); original.putLong("receivedAt", received);
        original.putString("wifiObservationState", "pending");
        var capture = SmartCoordinator.class.getDeclaredMethod("capturePacket", Bundle.class, Set.class, long.class);
        capture.setAccessible(true); Object captured = capture.invoke(rig.smart, original, Set.of(), received);
        var frame = captured.getClass().getDeclaredMethod("frame"); frame.setAccessible(true);
        assertEquals("Archiving the receipt must not refresh the live envelope clock", sampled,
            ((SmartEngine.Frame)frame.invoke(captured)).elapsed());
        begin(original); ObservationLedger.Visit visit = save();
        long snapshot = Long.parseLong(visit.rawDetails().get(RadioAcquisition.RAW_KEY).get("snapshotAt"));
        assertEquals(received, snapshot); assertTrue(sampled < snapshot); assertTrue(snapshot < hci);
        assertEquals(hci, visit.frame().elapsed());
        assertTrue(visit.frame().observed().values().stream().allMatch(at -> at == sampled));
        var restored = LearningPersistence.readDetailed(rig.fixture.context.getSharedPreferences("audit060_model", 0).getString("model", ""));
        assertEquals(0, restored.rejectedRows()); assertEquals(visit, restored.data().visits().get(0));
        assertEquals("当时仍在等待采集结果", clue(detail(visit), "wifi").getString("collectionStatus"));
    }
    @Test public void validLatePreHciMeasurementUpdatesPendingArchiveWithoutRewritingOriginalStates() throws Exception {
        Bundle original = packet(Map.of(), now()); original.putString("wifiObservationState", "pending");
        begin(original); until(hci + 3000); assertEquals(1, Broker.causalCalls);
        until(hci + 3200); Broker.causal = delivered(FRESH, hci - 1);
        Broker.causal.putString("wifiObservationState", "observed"); Broker.receive(Broker.causal);
        notifyRadio(); assertTrue(Broker.causalCalls >= 2);
        ObservationLedger.Visit visit = save(); assertEquals(3, visit.frame().signals().size());
        assertTrue(visit.frame().observed().values().stream().allMatch(at -> at == hci - 1));
        assertEquals("pending", visit.rawDetails().get(RadioAcquisition.RAW_KEY).get("wifiState"));
        assertEquals(1, rig.engine().samples.size()); assertFalse(rig.engine().samples.get(0).settled());
        assertFalse(visit.trusted()); assertEquals(0L, get(rig.smart, "parsedSuccesses"));
    }
    @Test public void actualLateOffExtendsReliableCutoffWithoutMovingTheSampleTime() throws Exception {
        begin(packet(Map.of(), now())); until(hci + 3000);
        assertEquals(1, Broker.causalCalls); until(hci + 3100);
        Broker.contact = delivered(FRESH, hci + 200);
        rig.smart.nativeEvent(FrameCapture097Test.event("RF_OFF", "", rig.contact, hci + 250));
        rig.fixture.idle(); until(hci + 3500);
        assertTrue(Broker.contactCalls > 0); assertEquals(hci + 250, Broker.contactQuery.getLong("through"));
        rig.fixture.waitMs(14000); assertEquals(1, rig.ledger().visits.size());
        ContactEvidence later = rig.ledger().visits.get(0).contactEvidence(); assertNotNull(later);
        assertEquals(hci + 250, later.frame().elapsed());
        assertTrue(later.frame().observed().values().stream().allMatch(at -> at == hci + 200));
    }
    @Test public void deadlineReadFindsARealPreHciAcquisitionDeliveredBefore6500WithoutAnotherNotification() throws Exception {
        begin(packet(Map.of(), now())); until(hci + 3000); until(hci + 6200);
        Broker.causal = delivered(FRESH, hci - 1); until(hci + ContactEvidence.MAX_DELIVERY_MS);
        assertEquals(2, Broker.causalCalls); ObservationLedger.Visit visit = save();
        assertEquals(3, visit.frame().signals().size());
        assertEquals(1, rig.engine().samples.size()); assertFalse(rig.engine().samples.get(0).settled());
        assertTrue(visit.frame().observed().values().stream().allMatch(at -> at == hci - 1));
    }
    @Test public void deliveryAfterTheProcessingDeadlineCannotRewriteTheFrozenPendingArchive() throws Exception {
        begin(packet(Map.of(), now())); until(hci + ContactEvidence.MAX_READ_MS + 1);
        int calls = Broker.causalCalls; Broker.causal = delivered(FRESH, hci - 1); Broker.receive(Broker.causal); notifyRadio();
        assertEquals(calls, Broker.causalCalls); assertTrue(save().frame().signals().isEmpty());
    }
    @Test public void aQueuedNotificationDuringProcessingGraceMayStillCarryAnOnTimeReceipt() throws Exception {
        begin(packet(Map.of(), now())); until(hci + ContactEvidence.MAX_DELIVERY_MS);
        // Provider receives later in the same millisecond after the deadline read;
        // the wallet's notification is processed one millisecond afterward.
        Broker.causal = delivered(FRESH, hci - 1); until(hci + ContactEvidence.MAX_DELIVERY_MS + 1);
        Broker.receive(Broker.causal); notifyRadio(); assertEquals(3, Broker.causalCalls);
        assertEquals(3, save().frame().signals().size()); assertEquals(1, rig.engine().samples.size());
    }
    @Test public void aLateDeadlineHandlerCanReadAnAcquisitionDeliveredOnTimeWithoutRestampingIt() throws Exception {
        begin(packet(Map.of(), now())); until(hci + 3000); until(hci + 6200);
        Broker.causal = delivered(FRESH, hci - 1); long received = now();
        FrameCapture097Test.advance(799); rig.fixture.idle(); // Run the 6500 task at 6999.
        assertEquals(hci + 6999, now()); assertEquals(2, Broker.causalCalls);
        ObservationLedger.Visit visit = save(); assertEquals(3, visit.frame().signals().size());
        assertTrue(visit.rawDetails().values().stream().allMatch(row -> Long.toString(received).equals(row.get("brokerReceivedElapsed"))));
        assertEquals(1, rig.engine().samples.size());
    }
    @Test public void processingGraceDoesNotAcceptAnAcquisitionFirstDeliveredAfter6500() throws Exception {
        begin(packet(Map.of(), now())); until(hci + 3000);
        FrameCapture097Test.advance(3501); Broker.causal = delivered(FRESH, hci - 1); rig.fixture.idle();
        assertEquals(hci + 6501, now()); assertEquals(2, Broker.causalCalls);
        assertTrue(save().frame().signals().isEmpty());
    }
    @Test public void aProviderReadCompletingAfterTheProcessingDeadlineCannotAttachLateEvidence() throws Exception {
        begin(packet(Map.of(), now())); until(hci + 3000); until(hci + 6200);
        Broker.causal = delivered(FRESH, hci - 1); Broker.causalDelay = 2;
        FrameCapture097Test.advance(799); rig.fixture.idle();
        assertEquals(hci + 7001, now()); assertEquals(2, Broker.causalCalls);
        assertTrue(save().frame().signals().isEmpty());
    }
    @Test public void laterMeasurementCannotBeRelabelledAsBeforeHciDuringTheExtendedDeliveryWindow() throws Exception {
        begin(packet(Map.of(), now())); until(hci + 3200); Broker.causal = delivered(FRESH, hci + 1);
        Broker.receive(Broker.causal); notifyRadio(); assertTrue(save().frame().signals().isEmpty());
    }
    @Test public void scanMeasuredAfterDepartureExplainsMissingWifiWithoutAddingRows() throws Exception {
        begin(packet(Map.of(), now()));
        long through = hci + 24;
        until(through); rig.smart.nativeEvent(FrameCapture097Test.event("RF_OFF", "", rig.contact, through));
        rig.fixture.idle(); until(hci + 2900);
        Broker.contact = delivered(Map.of(), through);
        Broker.contact.putLong("wifiRequestedAt", hci - 20);
        Broker.contact.putLong("wifiRawTimestampMin", through + 1038);
        Broker.contact.putLong("wifiReadCompletedAt", now());
        Broker.contact.putInt("wifiScanUsable", 9);
        until(hci + 15000);
        assertEquals(1, rig.ledger().visits.size());
        assertNull(rig.ledger().visits.get(0).contactEvidence());
        assertTrue(rig.smart.status().getString("learningTrace","").contains("在场截止后 1038ms"));
    }
    @Test public void cancellationRemovesBothDeadlineAndRadioTriggeredCapture() throws Exception {
        begin(packet(Map.of(), now())); until(hci + 3000); int calls = Broker.causalCalls;
        var cancel = SmartCoordinator.class.getDeclaredMethod("cancelLearning"); cancel.setAccessible(true); cancel.invoke(rig.smart);
        Broker.causal = delivered(FRESH, hci - 1); until(hci + 3200); notifyRadio(); until(hci + 6500);
        assertEquals(calls, Broker.causalCalls); assertNull(get(rig.smart, "pendingCaptureRefresh"));
        assertNull(get(rig.smart, "causalDeadlineTask")); assertTrue(rig.ledger().visits.isEmpty());
    }
    @Test public void wrongTypedReceiptCannotCreateCollectionMetadataOrEraseRealFeatures() throws Exception {
        Bundle packet = packet(PRE, now()); packet.putString("wifiObservationState", "denied");
        packet.putString("receivedAt", Long.toString(now()));
        var capture = SmartCoordinator.class.getDeclaredMethod("captureAcquisition", Bundle.class, long.class); capture.setAccessible(true);
        assertEquals(Map.of(), capture.invoke(null, packet, now()));
        packet.putLong("receivedAt", now() + 1); assertEquals(Map.of(), capture.invoke(null, packet, now()));
        packet.putLong("receivedAt", now()); packet.putInt("wifiObservationState", 1);
        assertEquals(Map.of(), capture.invoke(null, packet, now()));
    }
}
