package io.github.tinelese.nfccardcontrol.hook;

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

/** Native contact ingress through the strict provider contract, disk format and browser owner. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 36) @LooperMode(LooperMode.Mode.PAUSED)
public class ContactLearning0910Test {
    private static final String A = FrameCapture097Test.A;
    private static final Map<String,Integer> PRE = Map.of("w:old", -90);
    private static final Map<String,Integer> FRESH = Map.of("w:site", -50, "b:beacon", -61);
    public static class Broker extends LearningCausal099Test.Broker {
        static Bundle contact, query, pre;
        static int contactCalls;
        static long hciOffset;
        static String receiptAfterRead;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if (!method.equals("contactWindow")) return super.call(method, arg, extras);
            contactCalls++; query = new Bundle(extras);
            if (contact == null) return new Bundle();
            Bundle out = contact.deepCopy(); out.putBoolean("contactProjection", true);
            out.putString("collectorSession", "contact0910-collector");
            out.putLong("contactFrom", extras.getLong("from")); out.putLong("contactHci", extras.getLong("hci") + hciOffset);
            out.putLong("contactThrough", extras.getLong("through")); out.putLong("contactReadAt", now());
            // This malformed receipt must stay after each actual read, including
            // the later deadline read. A fixed +4000 becomes valid at +6500.
            if (!receiptAfterRead.isEmpty()) out.getBundle("signalReceivedTimes").putLong(receiptAfterRead, now() + 1);
            Bundle before = pre == null ? new Bundle() : pre.deepCopy();
            if (pre != null) {
                before.putBoolean("causalProjection", true); before.putLong("causalCutoff", extras.getLong("hci")); before.putLong("causalReadAt", now());
            }
            out.putBundle("preHci", before); // Unavailable history preserves the independently frozen original.
            return out;
        }
    }
    private FrameCapture097Test.Rig rig;
    private long hci, hciWall, off;
    @Before public void setup() throws Exception {
        rig = new FrameCapture097Test.Rig(); rig.setup();
        Broker.contact = Broker.query = Broker.pre = Broker.causal = null; Broker.contactCalls = Broker.causalCalls = 0;
        Broker.hciOffset = 0; Broker.receiptAfterRead = ""; Broker.readerGeneration = -1; Broker.clearCalls = 0;
        ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
    }
    @After public void cleanup() { rig.close(); }
    private static long now() { return SystemClock.elapsedRealtime(); }
    private long wall() throws Exception { return ((java.util.function.LongSupplier)get(rig.smart, "wallClock")).getAsLong(); }
    private void begin(EvidenceIdentity.Origin origin) throws Exception {
        begin(origin, FrameCapture097Test.packet(PRE, now(), "before"));
    }
    private void begin(EvidenceIdentity.Origin origin, Bundle entry) throws Exception {
        rig.begin("contact0910-native", entry);
        ((VisitTracker)get(rig.smart, "visits")).selected(A, "contact0910-stage", origin, now(), wall());
        set(rig.smart, "tapWasPredicted", true); set(rig.smart, "tapWasExplored", origin == EvidenceIdentity.Origin.EXPLORATION);
        set(rig.smart, "tapSubmittedAid", A); set(rig.smart, "tapSelectedAid", A);
        rig.fixture.waitMs(40); hci = now(); hciWall = wall(); rig.hci(A, hci);
    }
    private void deliver(Map<String,Integer> values, long sampled) {
        Bundle packet = FrameCapture097Test.packet(values, sampled, "contact-sample");
        packet.putLong("at", now()); packet.putLong("receivedAt", now());
        Bundle receipts = new Bundle(); values.keySet().forEach(key -> receipts.putLong(key, now()));
        packet.putBundle("signalReceivedTimes", receipts); Broker.contact = packet;
    }
    private void end() {
        off = now(); rig.smart.nativeEvent(FrameCapture097Test.event("RF_OFF", "", rig.contact, off)); rig.fixture.idle();
    }
    private void capture() { rig.fixture.waitMs(Math.max(0, hci + 3000 - now())); }
    private ObservationLedger.Visit finish() throws Exception {
        rig.fixture.waitMs(14000); assertEquals(1, rig.ledger().visits.size()); return rig.ledger().visits.get(0);
    }
    private ObservationLedger.Visit ordinaryContact() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); rig.fixture.waitMs(400); deliver(FRESH, hci + 200); end(); capture(); return finish();
    }
    private LearningBrowserModel.State state() throws Exception {
        return new LearningBrowserModel.State(rig.ledger(), rig.engine(), rig.daily(), List.of(new SmartEngine.Card(A, "A", true, "")), wall());
    }
    private static ArrayList<Bundle> rows(Bundle parent, String key) { return parent.getParcelableArrayList(key); }
    private static String field(Bundle entry, String label) {
        return rows(entry, "fields").stream().filter(f -> label.equals(f.getString("label"))).findFirst().orElseThrow().getString("value");
    }
    @Test public void afterHciInContactHasSeparateClocksAndExactlyOneWeakSampleAndRoundTrips() throws Exception {
        ObservationLedger.Visit visit = ordinaryContact(); ContactEvidence contact = visit.contactEvidence();
        assertNotNull(contact); assertTrue(contact.usedForLearning()); assertEquals(2, Broker.contactCalls); assertEquals(0, Broker.causalCalls);
        assertEquals(hci, visit.frame().elapsed()); assertEquals(hciWall, visit.wall()); assertEquals(1, visit.frame().signals().size());
        assertTrue(visit.frame().observed().values().stream().allMatch(at -> at < hci));
        assertEquals(off, contact.frame().elapsed()); assertEquals(hciWall + off - hci, contact.wall());
        assertTrue(contact.frame().observed().values().stream().allMatch(at -> at == hci + 200));
        assertTrue(contact.received().values().stream().allMatch(at -> at == off));
        assertEquals(1, rig.engine().samples.size()); assertEquals(1, visit.samples().size());
        SmartEngine.Sample sample = rig.engine().samples.get(0);
        assertEquals(contact.wall(), sample.time()); assertEquals(contact.identity().measurementId(), sample.identity().measurementId());
        assertTrue(sample.inferred()); assertFalse(sample.settled()); assertFalse(sample.identity().supportsMatureSupport());
        assertNotEquals(visit.identity().measurementId(), sample.identity().measurementId());
        String encoded = rig.fixture.context.getSharedPreferences("audit060_model", 0).getString("model", "");
        assertEquals(11, new JSONObject(encoded).getInt("version"));
        var decoded = LearningPersistence.readDetailed(encoded); assertEquals(0, decoded.rejectedRows()); assertEquals(visit, decoded.data().visits().get(0));
        assertEquals(1, LearningBrowserModel.groupRows(state(), "radio").size());
        assertTrue(get(rig.smart, "learningTrace").toString().contains("HCI前 1 / 感应期新增 2"));
    }
    @Test public void browserRetainsBothPhasesAndUsesEachAcquisitionsRealWallClock() throws Exception {
        ObservationLedger.Visit visit = ordinaryContact(); Bundle detail = LearningBrowserModel.record(state(), LearningBrowserModel.observationId(visit));
        Bundle wifi = rows(detail, "clues").stream().filter(c -> c.getString("kind").equals("wifi")).findFirst().orElseThrow();
        assertEquals(2, wifi.getInt("count"));
        Bundle later = rows(wifi, "entries").stream().filter(e -> "contact".equals(e.getString("phase"))).findFirst().orElseThrow();
        assertEquals(hciWall + 200, later.getLong("sampledWall")); assertTrue(field(later, "采集阶段").contains("交互后"));
        assertEquals(Long.toString(off), field(later, "实际送达时刻（开机后毫秒）"));
        assertTrue(detail.getString("detail").contains("一次弱学习"));
    }

    @Test public void weakCellMeasurementsSurviveContactArchiveWithoutBecomingIndependentLabels() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); rig.fixture.waitMs(400);
        deliver(Map.of("w:site", -50, "t:weak-cell", -140), hci + 200);
        end(); capture(); ObservationLedger.Visit visit = finish();
        ContactEvidence contact = visit.contactEvidence(); assertNotNull(contact);
        String cell = contact.frame().signals().keySet().stream().filter(k -> k.startsWith("t:")).findFirst().orElseThrow();
        assertEquals(Integer.valueOf(-140), contact.frame().signals().get(cell));
        assertEquals(Long.valueOf(hci + 200), contact.frame().observed().get(cell));
        assertEquals(Long.valueOf(off), contact.received().get(cell));
        assertTrue(contact.usedForLearning()); assertFalse(contact.identity().supportsMatureSupport());
        assertEquals(1, rig.engine().samples.size()); assertFalse(rig.engine().samples.get(0).settled());
        var decoded = LearningPersistence.readDetailed(rig.fixture.context.getSharedPreferences("audit060_model", 0).getString("model", ""));
        assertEquals(0, decoded.rejectedRows()); assertEquals(contact, decoded.data().visits().get(0).contactEvidence());
        Bundle detail = LearningBrowserModel.record(state(), LearningBrowserModel.observationId(visit));
        assertEquals(1, rows(detail, "clues").stream().filter(c -> c.getString("kind").equals("cell")).findFirst().orElseThrow().getInt("count"));
    }

    @Test public void cellOnlyContactRemainsArchiveOnlyAtWeakSignalLevels() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); rig.fixture.waitMs(400);
        deliver(Map.of("t:weak-cell", -140), hci + 200); end(); capture();
        ContactEvidence contact = finish().contactEvidence(); assertNotNull(contact);
        assertEquals(List.of(-140), new ArrayList<>(contact.frame().signals().values()));
        assertFalse(contact.usedForLearning()); assertTrue(rig.engine().samples.isEmpty());
    }
    @Test public void qualifiedPreHciIsPreferredWhileBothPhasesOfOneDeviceRemainBrowsable() throws Exception {
        String key = "w:00:11:22:33:44:55";
        Bundle entry = FrameCapture097Test.packet(Map.of(key, -50), now(), "before");
        entry.getBundle("signalDetails").getBundle(key).putString("bssid", "00:11:22:33:44:55");
        begin(EvidenceIdentity.Origin.EXPLORATION, entry); rig.fixture.waitMs(400); deliver(Map.of(key, -40), hci + 200);
        Broker.contact.getBundle("signalDetails").getBundle(key).putString("bssid", "00:11:22:33:44:55");
        end(); capture(); ObservationLedger.Visit visit = finish(); assertNotNull(visit.contactEvidence());
        assertFalse(visit.contactEvidence().usedForLearning()); assertEquals(1, rig.engine().samples.size());
        assertEquals(visit.wall(), rig.engine().samples.get(0).time()); assertEquals(visit.identity().measurementId(), rig.engine().samples.get(0).identity().measurementId());
        Bundle shown = LearningBrowserModel.record(state(), LearningBrowserModel.observationId(visit));
        Bundle wifi = rows(shown, "clues").stream().filter(c -> c.getString("kind").equals("wifi")).findFirst().orElseThrow();
        assertEquals(1, wifi.getInt("count")); assertEquals(2, rows(wifi, "entries").size());
        assertEquals(Set.of("preHci", "contact"), rows(wifi, "entries").stream().map(e -> e.getString("phase")).collect(java.util.stream.Collectors.toSet()));
    }
    @Test public void initialAndDeadlineQueriesPreserveLatePreHciAndSeparateNewContactMeasurements() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); rig.fixture.waitMs(400);
        deliver(Map.of("w:late-before", -50), hci - 1); Broker.pre = Broker.contact.deepCopy();
        deliver(FRESH, hci + 200); end(); capture(); ObservationLedger.Visit visit = finish();
        assertEquals(2, Broker.contactCalls); assertEquals(0, Broker.causalCalls);
        assertTrue(visit.frame().observed().values().stream().allMatch(at -> at == hci - 1));
        assertTrue(visit.contactEvidence().frame().observed().values().stream().allMatch(at -> at == hci + 200));
        assertFalse(visit.contactEvidence().usedForLearning()); assertEquals(visit.wall(), rig.engine().samples.get(0).time());
        assertTrue(visit.rawDetails().values().stream().allMatch(row -> Long.toString(hci).equals(row.get("hciElapsed"))));
    }
    @Test public void contactProjectionCannotBorrowLaterLocationOrOldCompletedScan() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); rig.fixture.waitMs(400); deliver(FRESH, hci + 200);
        android.location.Location location = new android.location.Location("gps"); location.setLatitude(30); location.setLongitude(120);
        location.setAccuracy(5); location.setElapsedRealtimeNanos((hci + 200) * 1_000_000);
        Broker.contact.putParcelable("location", location); Broker.contact.putLong("locationReceivedAt", now());
        Bundle completed = new Bundle(); completed.putLong("w:", hci - 1); Broker.contact.putBundle("completeScans", completed);
        end(); capture(); ObservationLedger.Visit visit = finish();
        assertFalse(visit.contactEvidence().rawDetails().containsKey(ObservationLedger.LOCATION_RAW_KEY));
        assertTrue(visit.contactEvidence().frame().completeScans().isEmpty()); assertTrue(visit.contactEvidence().frame().near().isEmpty());
    }
    @Test public void futureAfterDepartureAndOldPreHciRowsAreExcludedIndividually() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); rig.fixture.waitMs(400);
        deliver(Map.of("w:good", -50, "b:after-off", -51, "t:before", -70), hci + 100);
        Broker.contact.getBundle("signalTimes").putLong("b:after-off", now() + 1);
        Broker.contact.getBundle("signalTimes").putLong("t:before", hci - 1);
        end(); capture(); ContactEvidence saved = finish().contactEvidence();
        assertEquals(1, saved.frame().signals().size()); assertEquals(off, saved.frame().elapsed());
    }
    @Test public void delayedOffDeliveryUsesTheSourceClockNotTheDebounceExecutionTime() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); FrameCapture097Test.advance(800);
        deliver(FRESH, hci + 600); off = hci + 400;
        rig.smart.nativeEvent(FrameCapture097Test.event("RF_OFF", "", rig.contact, off)); rig.fixture.idle();
        capture(); assertEquals(off, Broker.query.getLong("through")); assertNull(finish().contactEvidence());
    }
    @Test public void anOpenRfBooleanAloneCannotExtendPhysicalPresencePastHci() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); rig.fixture.waitMs(400); deliver(FRESH, hci + 200); capture();
        assertEquals(0, Broker.contactCalls); assertEquals(1, Broker.causalCalls);
        // Keep presence unknown through the bounded delivery deadline. A real OFF
        // received within that window is now allowed to prove its original tail.
        rig.fixture.waitMs(ContactEvidence.MAX_READ_MS + 1 - (now() - hci));
        end(); assertNull(finish().contactEvidence()); assertEquals(0, Broker.contactCalls);
    }
    @Test public void newestReliableOnIsBoundedToHciPlus2500() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); rig.fixture.waitMs(2800);
        rig.smart.nativeEvent(FrameCapture097Test.event("RF_ON", "", rig.contact, now())); rig.fixture.idle();
        deliver(Map.of("w:in", -50, "b:past-cap", -51), hci + 2400);
        Broker.contact.getBundle("signalTimes").putLong("b:past-cap", hci + 2600); capture();
        assertEquals(hci + 2500, Broker.query.getLong("through")); end();
        ContactEvidence saved = finish().contactEvidence(); assertEquals(1, saved.frame().signals().size());
    }
    @Test public void modelEvidenceIsArchivedWithoutGeneratingATrainingLabel() throws Exception {
        begin(EvidenceIdentity.Origin.MODEL); rig.fixture.waitMs(400); deliver(FRESH, hci + 200); end(); capture();
        ObservationLedger.Visit visit = finish(); assertNotNull(visit.contactEvidence()); assertFalse(visit.contactEvidence().usedForLearning());
        assertTrue(visit.predicted()); assertTrue(rig.engine().samples.isEmpty()); assertTrue(visit.samples().isEmpty());
    }
    @Test public void wrongProjectionBoundaryCannotChangeTheOriginalOrTrain() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); SmartEngine.Frame original = rig.frozen();
        rig.fixture.waitMs(400); deliver(FRESH, hci + 200); Broker.hciOffset = 1; end(); capture();
        ObservationLedger.Visit visit = finish(); assertEquals(original, visit.frame()); assertNull(visit.contactEvidence()); assertTrue(rig.engine().samples.isEmpty());
    }
    @Test public void missingMeasurementOrReceiptCannotSupplyContactEvidence() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); rig.fixture.waitMs(400); deliver(FRESH, hci + 200);
        Broker.contact.getBundle("signalMeasurements").remove("w:site"); Broker.contact.getBundle("signalReceivedTimes").remove("b:beacon");
        end(); capture(); assertNull(finish().contactEvidence()); assertTrue(rig.engine().samples.isEmpty());
    }
    @Test public void receiptsBeforeMeasurementsAndAfterReadAreRejected() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); rig.fixture.waitMs(400); deliver(FRESH, hci + 200);
        Broker.contact.getBundle("signalReceivedTimes").putLong("w:site", hci + 199);
        Broker.receiptAfterRead = "b:beacon";
        end(); capture(); ObservationLedger.Visit saved = finish();
        assertEquals(2, Broker.contactCalls); assertNull(saved.contactEvidence());
        assertTrue(rig.engine().samples.isEmpty()); assertTrue(saved.samples().isEmpty());
    }
    @Test public void anInContactMeasurementDeliveredAfterInitialReadCanBeArchivedAtTheDeadline() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); rig.fixture.waitMs(400); end(); capture();
        assertEquals(1, Broker.contactCalls); assertTrue(rig.ledger().visits.isEmpty());
        rig.fixture.waitMs(hci + 4000 - now()); long received = now(); deliver(FRESH, hci + 200);
        ObservationLedger.Visit saved = finish(); ContactEvidence contact = saved.contactEvidence();
        assertEquals(2, Broker.contactCalls); assertNotNull(contact); assertTrue(contact.usedForLearning());
        assertEquals(hci + ContactEvidence.MAX_DELIVERY_MS, contact.readAt());
        assertEquals(off, contact.frame().elapsed());
        assertTrue(contact.frame().observed().values().stream().allMatch(at -> at == hci + 200));
        assertTrue(contact.received().values().stream().allMatch(at -> at == received));
        assertEquals(1, rig.engine().samples.size()); assertEquals(1, saved.samples().size());
        assertFalse(saved.trusted()); assertFalse(rig.engine().samples.get(0).settled());
    }
    @Test public void oldAttemptCannotReadOrCommitAContactSupplement() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); Runnable capture = (Runnable)get(rig.smart, "causalLearningTask");
        Runnable commit = (Runnable)get(rig.smart, "pendingLearning");
        rig.fixture.waitMs(400); deliver(FRESH, hci + 200); end();
        set(rig.smart, "attemptRevision", (Long)get(rig.smart, "attemptRevision") + 1);
        capture.run(); commit.run(); assertEquals(0, Broker.contactCalls); assertTrue(rig.ledger().visits.isEmpty());
    }
    @Test public void aNewPhysicalContactCancelsThePreviousSupplementAndCommit() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); Runnable capture = (Runnable)get(rig.smart, "causalLearningTask");
        Runnable commit = (Runnable)get(rig.smart, "pendingLearning");
        rig.fixture.waitMs(400); deliver(FRESH, hci + 200); end(); rig.fixture.waitMs(500);
        rig.begin("next-contact", FrameCapture097Test.packet(PRE, now(), "next-entry"));
        capture.run(); commit.run(); assertEquals(0, Broker.contactCalls); assertTrue(rig.ledger().visits.isEmpty());
    }
    @Test public void clearInvalidatesAnAlreadyObtainedCaptureAndCommit() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); Runnable capture = (Runnable)get(rig.smart, "causalLearningTask");
        Runnable commit = (Runnable)get(rig.smart, "pendingLearning"); Broker.readerGeneration = 7;
        assertEquals("OK", rig.smart.clearLearningResult().getString("code"));
        rig.fixture.waitMs(400); deliver(FRESH, hci + 200); capture.run(); commit.run();
        assertEquals(0, Broker.contactCalls); assertTrue(rig.ledger().visits.isEmpty()); assertTrue(rig.engine().samples.isEmpty());
    }
    @Test public void revokeRestoreAndAliasUseTheChildSampleWithoutChangingItsArchive() throws Exception {
        ObservationLedger.Visit visit = ordinaryContact(); ContactEvidence original = visit.contactEvidence();
        String old = original.frame().signals().keySet().stream().filter(k -> k.startsWith("w:")).findFirst().orElseThrow();
        Map<String,String> alias = Map.of(old, "w:" + "f".repeat(64)); rig.engine().remapSignals(alias); rig.ledger().remapSignals(alias);
        visit = rig.ledger().find(visit.recordId()); assertEquals(original, visit.contactEvidence());
        String id = LearningBrowserModel.observationId(visit);
        assertEquals("OK", LearningBrowserModel.action(state(), id, "revoke", visit.revision()).getString("code"));
        assertTrue(rig.engine().samples.isEmpty()); assertFalse(rig.ledger().allows(A, original.identity()));
        ObservationLedger.Visit revoked = rig.ledger().find(visit.recordId()); assertEquals(original, revoked.contactEvidence());
        assertEquals("OK", LearningBrowserModel.action(state(), id, "restore", revoked.revision()).getString("code"));
        assertEquals(1, rig.engine().samples.size()); assertEquals(original.wall(), rig.engine().samples.get(0).time());
        assertTrue(rig.engine().samples.get(0).signals().containsKey(alias.get(old))); assertEquals(original, rig.ledger().find(visit.recordId()).contactEvidence());
    }
    @Test public void savedContactIsImmutableAndLateTimersCannotCreateAnotherVote() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); Runnable pending = (Runnable)get(rig.smart, "causalLearningTask");
        rig.fixture.waitMs(400); deliver(FRESH, hci + 200); end(); capture(); ObservationLedger.Visit original = finish();
        deliver(Map.of("w:elsewhere", -40), now()); pending.run();
        assertEquals(original, rig.ledger().find(original.recordId())); assertEquals(1, rig.engine().samples.size()); assertEquals(2, Broker.contactCalls);
    }
    @Test public void eachLearningTraceFreezesCollectorClocksAndMissingTimesDoNotBecomeZero() throws Exception {
        begin(EvidenceIdentity.Origin.EXPLORATION); rig.fixture.waitMs(400); deliver(FRESH, hci + 200);
        Broker.contact.putLong("activeRequestedAt", 0); Broker.contact.putLong("wifiRequestedAt", -1);
        Broker.contact.putLong("bleStartedAt", hci + 100); Broker.contact.putLong("bleFirstResultAt", hci + 200);
        Broker.contact.putLong("cellRequestedAt", -1); Broker.contact.putBoolean("bleLegacyOnly", false);
        end(); capture(); finish(); String original = get(rig.smart, "learningTrace").toString();
        assertTrue(original.contains("累计最近值，非本阶段独占")); assertTrue(original.contains("请求=0.000s"));
        assertTrue(original.contains("Wi-Fi请求=未观察到")); assertTrue(original.contains("基站请求=未观察到"));
        assertTrue(original.contains("BLE范围=含扩展广播")); assertTrue(original.contains("可靠截止"));
        Bundle latest = FrameCapture097Test.packet(PRE, now(), "next-scan"); latest.putLong("activeRequestedAt", now());
        FrameCapture097Test.Broker.receive(latest); rig.smart.refresh(false, ""); rig.fixture.idle();
        assertEquals(original, get(rig.smart, "learningTrace").toString());
        Bundle status = (Bundle)get(rig.smart, "status"); assertEquals(-1, status.getLong("bleFirstResultAt"));
        assertTrue(status.getString("collectionTimeline").contains("BLE首结果=未观察到"));
    }
    @Test public void persistedContactWithForgedHciOrSourceIsRejectedWithoutLosingTheOtherRows() throws Exception {
        ordinaryContact(); String encoded = rig.fixture.context.getSharedPreferences("audit060_model", 0).getString("model", "");
        JSONObject forged = new JSONObject(encoded); forged.getJSONArray("visits").getJSONObject(0).getJSONObject("contactEvidence").put("hci", hci + 1);
        var result = LearningPersistence.readDetailed(forged.toString()); assertEquals(1, result.rejectedRows()); assertTrue(result.data().visits().isEmpty());
        forged = new JSONObject(encoded); forged.getJSONArray("visits").getJSONObject(0).getJSONObject("contactEvidence")
            .getJSONObject("identity").put("origin", "MODEL");
        result = LearningPersistence.readDetailed(forged.toString()); assertEquals(1, result.rejectedRows());
    }
    @Test public void rawBudgetsRemainPerRecordAndSurvivePersistenceWithoutErasingContactClocks() throws Exception {
        ObservationLedger ledger = new ObservationLedger(); ObservationLedger.Visit omitted = null;
        for (int i = 0; i < 40; i++) {
            long event = 1000L + i * 4000, eventWall = 2_000_000_000_000L + i * 4000;
            Map<String,Integer> signals = new TreeMap<>(); Map<String,Long> times = new TreeMap<>(), receipts = new TreeMap<>();
            Map<String,String> measurements = new TreeMap<>(); Map<String,Map<String,String>> raw = new TreeMap<>();
            for (int k = 0; k < 32; k++) {
                String key = "w:" + String.format(Locale.ROOT, "%064x", k);
                signals.put(key, -50); times.put(key, event + 500); receipts.put(key, event + 600); measurements.put(key, "m:" + i + ":" + k);
                raw.put(key, Map.of("name", "a".repeat(1000), "description", "b".repeat(1000)));
            }
            SmartEngine.Frame frame = new SmartEngine.Frame(signals, Set.of(), event + 1000, 9, times);
            var fit = ObservationLedger.fitRawDetailsDetailed(frame, raw); assertTrue(fit.omittedRows() > 0);
            EvidenceIdentity original = new EvidenceIdentity("contact:" + i, "visit:" + i, "pre:" + i, "stage:" + i, EvidenceIdentity.Origin.EXPLORATION);
            EvidenceIdentity identity = new EvidenceIdentity(original.contactId(), original.visitId(), "during:" + i,
                original.selectionEpisodeId(), original.origin(), measurements);
            ContactEvidence contact = new ContactEvidence(event - 1, event, eventWall + 1000, "collector", event + 3000,
                receipts, frame, identity, fit.details(), false, fit.omittedRows());
            var visit = ledger.record("event:" + i, A, new SmartEngine.Frame(Map.of(), Set.of(), event, 9), eventWall,
                false, false, original, Map.of(), contact, 0);
            if (visit.rawHistoryOmitted() > 0) omitted = visit;
        }
        assertNotNull(omitted); assertTrue(omitted.contactEvidence().rawDetails().isEmpty());
        assertEquals(32, omitted.contactEvidence().received().size()); assertEquals(32, omitted.contactEvidence().frame().signals().size());
        assertTrue(ledger.rawHistoryBudget().usedBytes() <= ObservationLedger.MAX_RAW_HISTORY_JSON_BYTES);
        String encoded = LearningPersistence.write(new LearningPersistence.Data(List.of(), List.of(), List.of(), ledger.visits, 0, 0));
        var decoded = LearningPersistence.readDetailed(encoded); assertEquals(0, decoded.rejectedRows());
        ObservationLedger.Visit restored = decoded.data().visits().get(decoded.data().visits().size() - 1);
        assertTrue(restored.rawHistoryOmitted() > 0); assertTrue(restored.contactEvidence().rawBudgetOmitted() > 0);
        ledger.visits.clear(); ledger.visits.addAll(decoded.data().visits());
        var browser = new LearningBrowserModel.State(ledger, new SmartEngine(), new DailyLearning(), List.of(new SmartEngine.Card(A, "A", true, "")), restored.wall());
        Bundle metadata = LearningBrowserModel.metadata(browser, restored);
        assertEquals(restored.rawHistoryOmitted(), metadata.getInt("rawHistoryOmitted"));
        assertTrue(metadata.getString("detail").contains("历史资料容量省略"));
    }
}
