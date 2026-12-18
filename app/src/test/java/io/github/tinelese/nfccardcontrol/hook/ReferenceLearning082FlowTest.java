package io.github.tinelese.nfccardcontrol.hook;

import android.app.KeyguardManager;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowSystemClock;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Synthetic authenticated ReaderRuntime envelopes exercise the real coordinator queues. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 36)
@LooperMode(LooperMode.Mode.PAUSED)
public class ReferenceLearning082FlowTest {
    private static final String A = Review060RegressionTest.A, B = Review060RegressionTest.B;
    private static final byte[] AID = {1,2,3,4,5}, PAYLOAD = {4,5,6};
    private static final String TEACHER = "labelled-reader:manual-contact";
    private static final Map<String,Integer> RADIOS = Map.of("w:opaque-ap", -49, "b:opaque-beacon", -60);
    private final Review060RegressionTest fixture = new Review060RegressionTest();
    private SmartCoordinator smart;
    private String contact;
    private long frameAt;

    public enum Kind { NonTransaction }
    public static class Parsed { public Kind kind = Kind.NonTransaction; public String e() { return A; } }
    public static class Broker extends Review060RegressionTest.Broker {
        static Bundle rejected, authority;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if ("readerReject".equals(method)) rejected = new Bundle(extras);
            Bundle reply = super.call(method, arg, extras);
            // The real Provider attaches readerStatus to both request and peek.
            // An RF-triggered request must not fabricate publisher disappearance.
            if (Set.of("peek", "request").contains(method) && authority != null) reply.putAll(authority);
            return reply;
        }
    }

    @Before public void setup() throws Exception {
        org.robolectric.shadows.ShadowBinder.setCallingUid(android.os.Process.myUid());
        fixture.setup(); smart = fixture.smart;
        Broker.rejected = null; Broker.authority = teacherAuthority();
        var provider = org.robolectric.Robolectric.buildContentProvider(Broker.class).create().get();
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY, provider);
        Method refreshAuthority = SmartCoordinator.class.getDeclaredMethod("refreshProtocolHistory");
        refreshAuthority.setAccessible(true); refreshAuthority.invoke(smart);
        ((RfSession)get("rfSession")).finish(); set("rfActive", false);
        VisitTracker tracker = new VisitTracker("reference-test-boot");
        tracker.selected(A, "model-selection", EvidenceIdentity.Origin.MODEL, now(), System.currentTimeMillis());
        set("visits", tracker);
        shadowOf(fixture.context.getSystemService(KeyguardManager.class)).setKeyguardLocked(true);
        shadowOf(fixture.context.getSystemService(KeyguardManager.class)).setIsKeyguardSecure(true);
    }
    /** The fixture's previously labelled teachers pass through the real history
     * encoder and complete authority handshake before any synthetic HCI reference. */
    private Bundle teacherAuthority() throws Exception {
        ArrayList<Bundle> rows = new ArrayList<>(); long wall = System.currentTimeMillis() - 1000;
        Method encode = ReaderRuntime.class.getDeclaredMethod("learningRow", ReaderLearningHistory.Row.class, int.class);
        encode.setAccessible(true);
        for (var teacher : List.of(Map.entry(A, TEACHER), Map.entry(A, "labelled-reader:native-contact"),
                Map.entry(B, "labelled-reader:B"), Map.entry(A, "labelled-reader:A"))) {
            String contact = teacher.getValue();
            var origin = contact.equals(TEACHER) ? EvidenceIdentity.Origin.MANUAL : EvidenceIdentity.Origin.NATIVE_RESULT;
            var profile = new ReaderProfileMatcher.Profile(teacher.getKey(), List.of(
                new ReaderProfileMatcher.Event(103, 9, 1000, 0x52),
                new ReaderProfileMatcher.Event(103, 9, 21000, teacher.getKey().equals(A) ? 0x16027 : 0x1602c)),
                true, wall, contact, origin);
            var row = new ReaderLearningHistory.Row(ReaderLearningHistory.id("profiles", profile), "profiles", profile,
                "active", "", rows.size() + 1, "", "");
            rows.add((Bundle)encode.invoke(fixture.reader, row, 8));
        }
        Bundle authority = new Bundle(); authority.putInt("readerMemorySchema", ReaderRuntime.MEMORY_SCHEMA);
        authority.putString("readerLearningEpoch", "reference-learning-publisher");
        authority.putLong("readerLearningStarted", SystemClock.elapsedRealtimeNanos());
        authority.putLong("readerLearningGeneration", 0); authority.putLong("readerLearningRevision", rows.size());
        authority.putParcelableArrayList("readerLearningRows", rows); return authority;
    }
    @After public void cleanup() { fixture.cleanup(); }
    private Object get(String key) throws Exception { return Review060RegressionTest.get(smart, key); }
    private void set(String key, Object value) throws Exception { Review060RegressionTest.set(smart, key, value); }
    private static long now() { return SystemClock.elapsedRealtime(); }
    private static void advance(long millis) { ShadowSystemClock.advanceBy(Duration.ofMillis(millis)); }
    private VisitTracker tracker() throws Exception { return (VisitTracker)get("visits"); }
    private SmartEngine engine() throws Exception { return (SmartEngine)get("engine"); }
    private ObservationLedger ledger() throws Exception { return (ObservationLedger)get("observations"); }
    private DailyLearning daily() throws Exception { return (DailyLearning)get("daily"); }
    private List<Bundle> observationRows() {
        return smart.status().<Bundle>getParcelableArrayList("learningRows").stream()
            .filter(row -> row.getString("id", "").startsWith("observation:")).toList();
    }
    @SuppressWarnings("unchecked") private void assertTeacherAuthorized(String aid, String teacher) throws Exception {
        Map<String,Set<String>> authority = (Map<String,Set<String>>)get("readerReferenceAuthority");
        assertTrue("The complete current publisher history must survive RF-triggered request/peek: " + authority,
            authority.getOrDefault(aid, Set.of()).contains(teacher));
    }
    private Bundle event(String type, String aid) {
        Bundle result = new Bundle(); result.putString("type", type); result.putString("value", aid);
        result.putString("session", contact); result.putLong("at", now());result.putLong("revision",0);
        if(type.equals("HCI")) { result.putString("fingerprint", ""); result.putLong("readerLearningGeneration", 0); }
        return result;
    }
    private void start(String nextContact, String wifiMeasurement) throws Exception {
        contact = nextContact; frameAt = now();
        Map<String,Integer> values = new HashMap<>(RADIOS);
        values.put("r:must-not-be-taught", -40); values.put("t:cell", -90); values.put("s:ssid", -55);
        Map<String,Long> observed = new HashMap<>(); values.keySet().forEach(key -> observed.put(key, frameAt));
        set("frame", new SmartEngine.Frame(values, Set.of(), frameAt, 9, observed));
        set("frameMeasurement", "cached-envelope");
        set("frameFeatureMeasurements", Map.of("w:opaque-ap", wifiMeasurement, "b:opaque-beacon", wifiMeasurement + ":ble",
            "r:must-not-be-taught", "reader:never-wireless", "t:cell", "cell:never-wireless", "s:ssid", "ssid:never-wireless"));
        smart.nativeEvent(event("RF_ON", "")); fixture.idle();
        assertEquals(contact, get("nativeSessionKey")); assertEquals(A, tracker().snapshot().selectedAid());
        assertEquals(EvidenceIdentity.Origin.MODEL, tracker().origin());
        assertTrue(((SmartEngine.Frame)get("tapFrame")).signals().keySet().containsAll(RADIOS.keySet()));
        assertTeacherAuthorized(A, TEACHER);
        advance(10);
    }
    private Bundle reference(String teacher) {
        Bundle hci = event("HCI", A); hci.putString("readerReference", teacher);
        hci.putLong("readerReferenceAt", now()); hci.putString("readerMeasurement", "native-command:" + contact);
        return hci;
    }
    private void finish() {
        smart.nativeEvent(event("RF_OFF", "")); fixture.idle(); fixture.waitMs(14000);
    }
    @Test public void lockedHeadlessContactSurvivesLateOnWithoutCountingAnotherTap() throws Exception {
        shadowOf(fixture.context.getSystemService(android.os.PowerManager.class)).setIsInteractive(false);
        start("native:delayed-on", "wifi:locked");
        long serial = (Long)get("tapSerial");
        smart.nativeEvent(event("HCI", A)); fixture.idle();
        assertNotNull(get("pendingLearning")); long exchangeAt = now();
        smart.nativeEvent(event("RF_OFF", "")); fixture.idle(); fixture.waitMs(400);
        assertFalse((Boolean)get("rfActive"));
        Bundle lateOn = event("RF_ON", ""); lateOn.putLong("at", exchangeAt + 100);
        smart.nativeEvent(lateOn); fixture.idle();
        assertEquals(serial, ((Long)get("tapSerial")).longValue()); assertTrue((Boolean)get("rfActive"));
        assertNotNull("Resuming the same contact must preserve its frozen HCI", get("pendingLearning"));
        fixture.waitMs(14000); assertTrue(ledger().visits.isEmpty()); // No commit while still in field.
        finish();
        assertEquals(1, ledger().visits.size()); assertEquals(1L, ((Long)get("unknownExchanges")).longValue());
        assertEquals(1, observationRows().size());
        assertEquals(EvidenceIdentity.Origin.MODEL, ledger().visits.get(0).identity().origin());
        assertTrue(engine().samples.isEmpty()); assertEquals(0L, ((Long)get("parsedSuccesses")).longValue());
        assertFalse(fixture.context.getSystemService(android.os.PowerManager.class).isInteractive());
    }
    @Test public void aRealNewContactStillMergesPreviousUnsettledObservation() throws Exception {
        start("native:real-first", "wifi:first"); smart.nativeEvent(event("HCI", A)); fixture.idle();
        smart.nativeEvent(event("RF_OFF", "")); fixture.idle(); fixture.waitMs(450);
        start("native:real-second", "wifi:second");
        assertNull(get("pendingLearning")); smart.nativeEvent(event("HCI", A)); fixture.idle(); finish();
        assertEquals(1, ledger().visits.size());
        assertEquals("native:real-second", ledger().visits.get(0).identity().contactId());
    }
    @Test public void recentLearningReconstructsFromSavedHeadlessObservationsWithOriginalTimes() throws Exception {
        shadowOf(fixture.context.getSystemService(android.os.PowerManager.class)).setIsInteractive(false);
        start("native:restore-headless", "wifi:restore"); smart.nativeEvent(event("HCI", A)); fixture.idle(); finish();
        var original = ledger().visits.get(0); long wall = original.wall();
        var first = observationRows();
        assertEquals(1, first.size()); assertEquals("pending", first.get(0).getString("status"));
        assertTrue(first.get(0).getString("summary").contains("Wi-Fi 线索 1"));
        assertTrue(first.get(0).getString("summary").contains("蓝牙线索 1"));
        assertTrue(first.get(0).getString("detail").contains("自动选择后的观察"));
        ledger().clear(); ((java.util.Deque<?>)get("learningTrace")).clear();
        Method load = SmartCoordinator.class.getDeclaredMethod("load"); load.setAccessible(true); load.invoke(smart);
        Method publish = SmartCoordinator.class.getDeclaredMethod("publish", String.class); publish.setAccessible(true); publish.invoke(smart, "restored");
        var restored = observationRows();
        assertEquals(1, restored.size()); assertEquals(wall, restored.get(0).getLong("wall"));
        assertEquals(A, restored.get(0).getString("aid")); assertEquals(original, ledger().visits.get(0));
        assertEquals(EvidenceIdentity.Origin.MODEL, ledger().visits.get(0).identity().origin());
        assertEquals(first.get(0).getString("summary"), restored.get(0).getString("summary"));
        assertEquals(first.get(0).getString("detail"), restored.get(0).getString("detail"));
        assertEquals(first.get(0).getString("status"), restored.get(0).getString("status"));
        assertTrue(engine().samples.isEmpty());
        ledger().clear(); publish.invoke(smart, "retracted");
        assertTrue(observationRows().isEmpty());
    }
    private void assertReferenceSamples() throws Exception {
        assertFalse(engine().samples.isEmpty());
        for (SmartEngine.Sample sample : engine().samples) {
            assertEquals(A, sample.aid()); assertTrue(sample.inferred()); assertFalse(sample.directed());
            assertEquals(EvidenceIdentity.Origin.READER_REFERENCE, sample.identity().origin());
            assertEquals(RADIOS.keySet(), sample.signals().keySet());
            assertEquals(sample.signals().keySet(), sample.identity().featureMeasurements().keySet());
            assertTrue(sample.identity().featureMeasurements().values().stream().noneMatch(String::isEmpty));
            assertFalse(sample.identity().measurementId().contains("native-command"));
            assertFalse(sample.identity().supportsCalibrationLabel());
        }
        assertEquals(EvidenceIdentity.Origin.MODEL, tracker().origin());
        assertEquals(0L, ((Long)get("parsedSuccesses")).longValue());
        assertTrue(((List<?>)Review060RegressionTest.get(fixture.reader, "profiles")).isEmpty());
        assertTrue(fixture.context.getSystemService(KeyguardManager.class).isKeyguardLocked());
    }

    @Test public void twoIndependentReaderReferencesTeachWirelessWhileModelSourceRemainsLocked() throws Exception {
        start("native:reference-one", "wifi:one");
        smart.nativeEvent(reference(TEACHER)); fixture.idle(); finish();
        assertEquals(1, engine().samples.size()); assertFalse(engine().samples.get(0).settled());
        String firstVisit = ledger().visits.get(0).identity().visitKey();
        start("native:reference-two", "wifi:two");
        smart.nativeEvent(reference("labelled-reader:native-contact")); fixture.idle(); finish();
        assertReferenceSamples(); assertEquals(2, engine().samples.size());
        assertTrue(engine().samples.stream().allMatch(SmartEngine.Sample::settled));
        assertNotEquals(firstVisit, ledger().visits.get(1).identity().visitKey());
        assertEquals(2L, ((Long)get("referenceLearning")).longValue());
    }

    @Test public void sameContactAndReusedWirelessCacheDoNotCreateIndependentSupport() throws Exception {
        start("native:cached-one", "wifi:cached");
        Bundle first = reference(TEACHER); smart.nativeEvent(first); fixture.idle();
        for (int i = 0; i < 4; i++) { advance(10); smart.nativeEvent(reference(TEACHER)); fixture.idle(); }
        // These are five distinct same-source HCI deliveries. Cross-source transport
        // deduplication must not erase them; only one frozen learning observation is admitted.
        assertEquals(5L, ((Long)get("unknownExchanges")).longValue());
        assertEquals(1L, ((Long)get("referenceLearning")).longValue()); finish();
        assertEquals(1, ledger().visits.size());
        start("native:cached-two", "wifi:cached"); smart.nativeEvent(reference(TEACHER)); fixture.idle(); finish();
        assertReferenceSamples();
        assertTrue(engine().samples.stream().noneMatch(SmartEngine.Sample::settled));
        assertTrue(engine().sceneMemory.snapshot().entries().isEmpty());
    }

    @Test public void nativeProofUpgradesWalletFirstPendingWithoutCountingAnotherExchange() throws Exception {
        start("native:wallet-first", "wifi:wallet-first");
        smart.nfcIntent(fixture.context, new Intent("com.miui.nfc.action.TRANSACTION").putExtra("com.miui.nfc.extras.AID", AID));
        fixture.idle(); assertEquals(EvidenceIdentity.Origin.MODEL, ((EvidenceIdentity)get("lastUnknownIdentity")).origin());
        assertNotNull(get("pendingLearning")); Object oldPending = get("pendingLearning");
        advance(10); smart.nativeEvent(reference(TEACHER)); fixture.idle();
        assertNotSame(oldPending, get("pendingLearning"));
        assertEquals(EvidenceIdentity.Origin.READER_REFERENCE, ((EvidenceIdentity)get("lastUnknownIdentity")).origin());
        assertEquals(1L, ((Long)get("unknownExchanges")).longValue()); finish();
        assertEquals(1, ledger().visits.size()); assertEquals(1, engine().samples.size()); assertReferenceSamples();
    }

    @Test public void hciImmediatelyAfterRfOnUsesTheOrderedNewTargetInsteadOfThePreviousTracker() throws Exception {
        // The external switch happened outside RF, so the active card is B while the
        // historical tracker still describes the model's prior A selection.
        smart.activation(B, 0, "ENABLE_PAY");
        assertEquals(B, smart.cardState().aid()); assertEquals(A, tracker().snapshot().selectedAid());
        contact = "native:rf-hci-without-idle"; frameAt = now();
        set("frame", new SmartEngine.Frame(RADIOS, Set.of(), frameAt, 9,
            Map.of("w:opaque-ap", frameAt, "b:opaque-beacon", frameAt)));
        set("frameFeatureMeasurements", Map.of("w:opaque-ap", "wifi:immediate-b", "b:opaque-beacon", "ble:immediate-b"));
        set("frameMeasurement", "envelope:immediate-b");
        smart.nativeEvent(event("RF_ON", ""));
        assertEquals(A, tracker().snapshot().selectedAid());
        assertTeacherAuthorized(B, "labelled-reader:B");
        Bundle legitimateB = reference("labelled-reader:B"); legitimateB.putString("value", B);
        smart.nativeEvent(legitimateB); // No idle between RF_ON and HCI.
        fixture.idle();
        assertEquals(B, tracker().snapshot().selectedAid());
        assertEquals(EvidenceIdentity.Origin.UNATTRIBUTED, tracker().origin());
        assertEquals(B, get("lastUnknownAid"));
        assertEquals(EvidenceIdentity.Origin.READER_REFERENCE, ((EvidenceIdentity)get("lastUnknownIdentity")).origin());
        assertEquals("labelled-reader:B", ((EvidenceIdentity)get("lastUnknownIdentity")).referenceId());

        // Validation still rejects a reference for A after the ordered RF state selected B.
        smart.nativeEvent(reference("labelled-reader:A")); fixture.idle(); finish();
        assertEquals(1, engine().samples.size()); assertEquals(B, engine().samples.get(0).aid());
        assertEquals(EvidenceIdentity.Origin.READER_REFERENCE, engine().samples.get(0).identity().origin());
        assertEquals(1, ledger().visits.size()); assertEquals(B, ledger().visits.get(0).aid());
        assertEquals(0L, ((Long)get("parsedSuccesses")).longValue());
    }

    @Test public void invalidFutureForeignContactAndForeignTargetReferencesCannotLabelTheModel() throws Exception {
        start("native:reject-reference", "wifi:reject");
        List<Bundle> invalid = new ArrayList<>();
        Bundle missing = reference(TEACHER); missing.remove("readerMeasurement"); invalid.add(missing);
        Bundle future = reference(TEACHER); future.putLong("readerReferenceAt", now() + 1); invalid.add(future);
        Bundle same = reference(contact); invalid.add(same);
        Bundle wrongContact = reference(TEACHER); wrongContact.putString("session", "native:other"); invalid.add(wrongContact);
        Bundle wrongAid = reference(TEACHER); wrongAid.putString("value", B); invalid.add(wrongAid);
        Bundle old = reference(TEACHER); old.putLong("readerReferenceAt", frameAt - 1); invalid.add(old);
        for (Bundle event : invalid) { smart.nativeEvent(event); fixture.idle(); }
        finish(); assertEquals(0L, ((Long)get("referenceLearning")).longValue());
        assertTrue((Long)get("referenceRejected") >= 4); assertTrue(engine().samples.isEmpty());
        assertTrue(ledger().visits.stream().noneMatch(v -> v.identity().origin() == EvidenceIdentity.Origin.READER_REFERENCE));
        assertEquals(EvidenceIdentity.Origin.MODEL, tracker().origin());
    }

    @Test public void proofCannotBorrowMissingWirelessMeasurementsOrLaterRadioData() throws Exception {
        start("native:missing-wireless", "wifi:unused");
        set("tapFeatureMeasurements", Map.of("r:must-not-be-taught", "native-command:only"));
        Map<String,Long> future = Map.of("w:opaque-ap", now() + 1000, "b:opaque-beacon", now() + 1000);
        set("tapFrame", new SmartEngine.Frame(RADIOS, Set.of(), frameAt, 9, future));
        smart.nativeEvent(reference(TEACHER)); fixture.idle(); finish();
        assertTrue(engine().samples.isEmpty()); assertTrue((Long)get("referenceRejected") > 0);
        assertEquals(EvidenceIdentity.Origin.MODEL, tracker().origin());
    }

    @Test public void realRetapBeforeQuietCancelsTheUncommittedReference() throws Exception {
        start("native:before-retap", "wifi:before-retap"); smart.nativeEvent(reference(TEACHER)); fixture.idle();
        assertNotNull(get("pendingLearning"));
        smart.nativeEvent(event("RF_OFF", "")); fixture.idle(); fixture.waitMs(500);
        // Hold hardware selection only; a pending manual intention does not label A's new contact.
        smart.manualPending(A, UUID.randomUUID().toString());
        start("native:after-retap", "wifi:after-retap"); finish();
        assertTrue(engine().samples.isEmpty()); assertTrue(ledger().visits.isEmpty());
        assertEquals(0L, ((Long)get("parsedSuccesses")).longValue());
    }

    @Test public void explicitCorrectionWithdrawsOnlyTheNamedReferenceAndItsDerivedWirelessRows() throws Exception {
        start("native:correction", "wifi:correct"); smart.nativeEvent(reference(TEACHER)); fixture.idle(); finish();
        assertEquals(1, engine().samples.size());
        var genuine = new EvidenceIdentity("genuine-manual", "genuine-visit", "genuine-scan", "", EvidenceIdentity.Origin.MANUAL);
        SmartEngine.Frame elsewhere = new SmartEngine.Frame(Map.of("w:elsewhere", -55), Set.of(), now(), 9);
        engine().learn(A, elsewhere, System.currentTimeMillis(), true, true, true, genuine);
        smart.manualPending(B, UUID.randomUUID().toString());
        assertTrue(smart.controlReported(B, smart.cardState().revision())); fixture.idle();
        assertTrue(engine().samples.stream().noneMatch(s -> s.identity().origin() == EvidenceIdentity.Origin.READER_REFERENCE));
        assertTrue(engine().samples.stream().anyMatch(s -> s.identity().origin() == EvidenceIdentity.Origin.MANUAL));
        assertTrue(daily().tentative.stream().noneMatch(o -> o.identity().origin() == EvidenceIdentity.Origin.READER_REFERENCE));
        assertTrue(ledger().visits.stream().filter(ObservationLedger.Visit::isActive)
            .noneMatch(v -> v.evidenceIdentity().origin() == EvidenceIdentity.Origin.READER_REFERENCE));
        assertTrue(ledger().visits.stream().anyMatch(v -> v.state() == ObservationLedger.State.REVOKED
            && v.evidenceIdentity().referenceId().equals(TEACHER)));
        assertNotNull(Broker.rejected); assertEquals(TEACHER, Broker.rejected.getString("referenceId"));
        assertEquals("correction", Broker.rejected.getString("cause"));
        assertTrue((Long)get("referenceRejected") > 0);
    }

    @Test public void manualTargetHciCorroboratesThisContactsOriginalModelFrame() throws Exception {
        confirmOldModelFrame(false);
    }
    @Test public void parsedSuccessCorroboratesThisContactsOriginalModelFrame() throws Exception {
        confirmOldModelFrame(true);
    }
    private void confirmOldModelFrame(boolean parsed) throws Exception {
        start("native:explicit-" + parsed, "wifi:explicit");
        long originalWall = System.currentTimeMillis();
        EvidenceIdentity original = tracker().identity("original-wireless", null).withMeasurements(Map.of("w:opaque-ap", "original-ap", "b:opaque-beacon", "original-ble"));
        SmartEngine.Frame originalFrame = new SmartEngine.Frame(RADIOS, Set.of(), now(), 9, Map.of("w:opaque-ap", now(), "b:opaque-beacon", now()));
        ledger().record("old-model-frame", A, originalFrame, originalWall, true, false, original);
        if (!parsed) {
            smart.manualPending(A, UUID.randomUUID().toString());
            assertTrue(smart.controlReported(A, smart.cardState().revision())); fixture.idle();
        } else {
            ClassLoader originalLoader = (ClassLoader)get("loader");
            set("loader", new ClassLoader(originalLoader) {
                @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                    return name.equals("com.miui.tsmclient.hcievent.HciEventInfo$b") ? Kind.class : originalLoader.loadClass(name);
                }
            });
        }
        advance(20); Bundle hci = event("HCI", A); hci.putString("fingerprint", HciFingerprint.of(AID, PAYLOAD));
        smart.nativeEvent(hci);
        if (parsed) {
            Parsed result = new Parsed(); smart.explicitResult(result, true);
            smart.parsed(result, smart.parseToken(AID, PAYLOAD));
        }
        fixture.idle(); if (!parsed) finish();
        SmartEngine.Sample recovered = engine().samples.stream().filter(s -> s.time() == originalWall
            && s.identity().measurementId().equals("original-wireless")).findFirst().orElseThrow();
        assertEquals(RADIOS, recovered.signals()); assertEquals(original.contactId(), recovered.identity().contactId());
        assertEquals(parsed ? EvidenceIdentity.Origin.NATIVE_RESULT : EvidenceIdentity.Origin.MANUAL, recovered.identity().origin());
        assertEquals(!parsed, recovered.directed()); assertEquals(!parsed, recovered.inferred()); assertTrue(recovered.settled());
        assertEquals(parsed ? 1L : 0L, ((Long)get("parsedSuccesses")).longValue());
    }

    @Test public void providerAcceptsOnlyCompleteBoundedReferenceMetadataOnHci() throws Exception {
        contact = "native:provider-reference";
        Method valid = EnvironmentProvider.class.getDeclaredMethod("validReaderEvent", Bundle.class); valid.setAccessible(true);
        Bundle good = reference(TEACHER); good.putLong("readerLearningGeneration", 0); assertEquals(true, valid.invoke(null, good));
        for (String key : List.of("readerReference", "readerReferenceAt", "readerMeasurement", "readerLearningGeneration")) {
            Bundle missing = new Bundle(good); missing.remove(key); assertEquals(false, valid.invoke(null, missing));
        }
        Bundle wrongGenerationType = new Bundle(good); wrongGenerationType.putString("readerLearningGeneration", "0");
        assertEquals(false, valid.invoke(null, wrongGenerationType));
        Bundle negativeGeneration = new Bundle(good); negativeGeneration.putLong("readerLearningGeneration", -1);
        assertEquals(false, valid.invoke(null, negativeGeneration));
        Bundle future = new Bundle(good); future.putLong("readerReferenceAt", good.getLong("at") + 1); assertEquals(false, valid.invoke(null, future));
        Bundle stale = new Bundle(good); stale.putLong("readerReferenceAt", good.getLong("at") - 3001); assertEquals(false, valid.invoke(null, stale));
        Bundle longId = new Bundle(good); longId.putString("readerReference", "x".repeat(121)); assertEquals(false, valid.invoke(null, longId));
        Bundle longMeasurement = new Bundle(good); longMeasurement.putString("readerMeasurement", "x".repeat(121)); assertEquals(false, valid.invoke(null, longMeasurement));
        Bundle wrongType = new Bundle(good); wrongType.putString("readerReferenceAt", "1000"); assertEquals(false, valid.invoke(null, wrongType));
        Bundle candidate = new Bundle(good); candidate.putString("type", "CANDIDATE"); assertEquals(false, valid.invoke(null, candidate));
    }
}
