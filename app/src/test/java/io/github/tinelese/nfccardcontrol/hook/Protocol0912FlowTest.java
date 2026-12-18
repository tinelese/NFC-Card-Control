package io.github.tinelese.nfccardcontrol.hook;

import android.content.Context;
import android.os.*;
import io.github.tinelese.nfccardcontrol.EnvironmentProvider;
import io.github.tinelese.nfccardcontrol.core.*;
import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.get;
import static io.github.tinelese.nfccardcontrol.hook.Review060RegressionTest.set;

/** Synthetic ST callback orderings compatible with the abbreviated 0.9.11 log.
 * Every positive case starts with a complete request; HCI never proves gate access. */
@RunWith(RobolectricTestRunner.class) @Config(sdk=36)
public class Protocol0912FlowTest {
    private static final String A = "0102030405", B = "060708090A";
    public static class Broker extends ReaderAssociationFlowTest.Broker {
        static Bundle config;
        static List<Bundle> events;
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if ("readerEvent".equals(method)) events.add(new Bundle(extras));
            return "readerConfig".equals(method) ? readConfig(config, extras)
                : "readerStatus".equals(method) ? statusReceipt(extras) : new Bundle();
        }
    }
    private ReaderRuntime reader;
    private long sequence;
    @Before public void setup() throws Exception {
        advance(20000);
        Context context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("nfc_probe_reader_v1", 0).edit().clear().commit();
        Broker.config = new Bundle(); Broker.events = new ArrayList<>();
        Broker.config.putBoolean("enabled", true); Broker.config.putLong("generation", 0);
        Broker.config.putLong("pauseRevision", 0); Broker.config.putLong("pausedAt", -1);
        Broker.config.putStringArrayList("accessAids", new ArrayList<>(List.of(A, B)));
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(EnvironmentProvider.AUTHORITY,
            Robolectric.buildContentProvider(Broker.class).create().get());
        reader = new ReaderRuntime(getClass().getClassLoader()); set(reader, "context", context);
        set(reader, "initState", "初始化完成"); set(reader, "nativeWorker", new Handler(Looper.getMainLooper()));
        assertTrue(reader.enabled());
    }
    @After public void cleanup() { assertTrue(reader.retire()); }
    private long now() { return SystemClock.elapsedRealtime(); }
    private void idle() { shadowOf(Looper.getMainLooper()).idle(); }
    private void advance(long ms) { org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(ms)); }
    private void field(boolean on) { reader.nativeField(on, now()); idle(); }
    private static byte[] marker(int kind, long micros) { return Repair065Test.packet(kind, 0, new byte[0], micros); }
    private static byte[] poll(long micros) { return Repair065Test.packet(25, 1, new byte[]{0x26}, micros); }
    private static byte[] request(int operand, long micros) {
        return Repair065Test.packet(25, 3, new byte[]{0x60, (byte)operand}, micros);
    }
    private void batch(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[]{0, 0, 0, 49, 32, 0});
        for (byte[] part : parts) out.write(part, 6, part.length - 6);
        byte[] packet = out.toByteArray(); reader.nativeVendor(packet.length, packet, now()); idle();
    }
    private void wholePhase() { batch(marker(16, 0), poll(1000), request(0x2c, 21000), marker(17, 22000)); }
    private void hci(String aid) {
        byte[] bytes = new byte[aid.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte)Integer.parseInt(aid.substring(i * 2, i * 2 + 2), 16);
        reader.nativeTransaction(bytes, now()); idle();
    }
    private void execution(String aid, String origin, boolean readNow) throws Exception {
        String contact = get(reader, "ingressId") + ":" + get(reader, "physicalSession");
        String id = "protocol0912:" + (++sequence);
        Bundle source = new Bundle(); source.putString("contact", contact); source.putString("aid", aid);
        source.putString("origin", origin); source.putString("episode", id);
        source.putString("epoch", "wallet:0912"); source.putLong("sequence", sequence); source.putLong("at", now());
        Broker.config.putParcelableArrayList("visitSources", new ArrayList<>(List.of(source)));
        Broker.config.putString("executionId", id); Broker.config.putString("executionAid", aid);
        Broker.config.putString("executionSession", contact);
        Broker.config.putString("executionSource", origin.equals("EXPLORATION") ? "exploration" : "prediction");
        Broker.config.putString("executionStage", "started"); Broker.config.putString("executionEpoch", "wallet:0912");
        Broker.config.putLong("executionSequence", sequence); Broker.config.putLong("executionAt", now());
        if (readNow) refresh();
    }
    private void refresh() throws Exception { set(reader, "checked", -1L); assertTrue(reader.enabled()); }
    private void quiet() { field(false); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(DailyLearning.QUIET_MS + 100)); }
    @SuppressWarnings("unchecked") private List<ReaderProfileMatcher.Profile> observed() throws Exception {
        return (List<ReaderProfileMatcher.Profile>)get(reader, "observedProfiles");
    }
    private static List<ReaderProfileMatcher.Event> unit(int poll, int operand) {
        return List.of(new ReaderProfileMatcher.Event(101, 25, 1000, poll),
            new ReaderProfileMatcher.Event(103, 25, 21000, 0x16000 + operand));
    }
    private void assertTrialAndNextContact() throws Exception { assertTrialAndNextContact(0x2c); }
    private void assertTrialAndNextContact(int operand) throws Exception {
        assertNotNull("The completed request must freeze before quiet settlement", get(reader, "pendingTask"));
        @SuppressWarnings("unchecked") var frozen = (List<ReaderProfileMatcher.Event>)get(reader, "pendingData");
        assertTrue("The frozen request must retain its leading anchor, not a matching incomplete tail",
            ProtocolFeatures.completeRequestMatch(unit(0x26, operand), frozen));
        assertEquals(B, get(reader, "pendingAid")); quiet();
        assertEquals(1, observed().size()); var saved = observed().get(0);
        assertEquals(B, saved.aid()); assertTrue(saved.trialEligible()); assertFalse(saved.settled());
        assertEquals(EvidenceIdentity.Origin.EXPLORATION, saved.origin());
        assertTrue(ProtocolFeatures.completeRequestMatch(unit(0x26, operand), saved.events()));
        assertEquals("", ReaderProfileMatcher.explicitReference(saved.events(), observed(), B));
        assertTrue(((List<?>)get(reader, "profiles")).isEmpty());
        var load = ReaderRuntime.class.getDeclaredMethod("load"); load.setAccessible(true); load.invoke(reader);
        assertEquals("Persistence must retain the measured request and its original weak provenance", saved, observed().get(0));
        assertTrue(((List<?>)get(reader, "profiles")).isEmpty());
        observed().add(new ReaderProfileMatcher.Profile(A, unit(0x52, 0x27), false,
            System.currentTimeMillis(), "old:a", EvidenceIdentity.Origin.EXPLORATION, true));
        field(true); batch(poll(1000));
        assertEquals("A public poll alone cannot choose either learned card", "", get(reader, "predictedAid"));
        assertEquals(false, get(reader, "candidateRequestComplete")); batch(request(operand, 21000));
        Bundle candidate = Broker.events.stream().filter(b -> "CANDIDATE".equals(b.getString("type")))
            .reduce((a, b) -> b).orElseThrow();
        assertEquals(B, candidate.getString("value"));
        assertTrue("The complete current request uniquely matches the known B relation", candidate.getBoolean("requestComplete"));
        assertFalse("No experiment is upgraded to a confirmed reader", candidate.getBoolean("evidenceReady"));
        ReaderCandidates choice = new ReaderCandidates();
        assertTrue(choice.replace(Map.of(B, 95), candidate.getString("session"), candidate.getLong("revision"),
            candidate.getLong("at"), false, true, candidate.getLong("requestQualifiedAt"),
            candidate.getLong("requestObservedAt"), candidate.getLong("requestEpoch"), Set.copyOf(candidate.getStringArrayList("requestEligible")),
            Set.copyOf(candidate.getStringArrayList("requestConflicts")), candidate.getLong("requestConflictAt")));
        assertEquals(0, choice.activationDelay(B, Set.of(A, B), candidate.getLong("at")));
        assertFalse(choice.ready(B, Set.of(A, B), candidate.getLong("at")));
    }
    @Test public void hciBeforeOneBatchContainingACompleteRequestAndItsClosingMarker() throws Exception {
        field(true); execution(B, "EXPLORATION", true); hci(B); advance(1); wholePhase();
        Object phaseAid = get(reader, "nativeHciAid"), phaseAt = get(reader, "associationLastAt");
        assertTrialAndNextContact();
        assertEquals("", phaseAid);
        assertEquals("A closed phase must not stamp its marker as a new request", -1L, phaseAt);
    }
    @Test public void hciAfterTheCompletePhaseClosedStillFindsThatExactRequest() throws Exception {
        field(true); execution(B, "EXPLORATION", true); advance(1); wholePhase(); advance(20); hci(B);
        Object commandOnly = get(reader, "pendingTrialOnly"); assertTrialAndNextContact(); assertEquals(true, commandOnly);
    }
    @Test public void aNewPollOnlyPhaseCannotHideTheClosedRequestFromItsHci() throws Exception {
        field(true); execution(B, "EXPLORATION", true); advance(1); wholePhase();
        batch(marker(16, 0), poll(1001)); hci(B);
        Object commandOnly = get(reader, "pendingTrialOnly"); assertTrialAndNextContact(); assertEquals(true, commandOnly);
    }
    @Test public void anUnanchoredMatchingTailCannotHideTheClosedRequestFromItsHci() throws Exception {
        field(true); execution(B, "EXPLORATION", true); advance(1); wholePhase();
        batch(marker(16, 0), request(0x2c, 1000), poll(21000)); hci(B);
        assertTrialAndNextContact();
    }
    @Test public void anUnanchoredMatchingTailCannotReplaceAnAlreadyPairedCompleteRequest() throws Exception {
        field(true); execution(B, "EXPLORATION", true); advance(1);
        batch(marker(16, 0), poll(1000), request(0x2c, 21000)); hci(B);
        batch(marker(17, 22000), marker(16, 23000), request(0x2c, 24000), poll(44000)); hci(B);
        assertTrialAndNextContact();
    }
    @Test public void delayedExecutionKeepsTheClosedRequestAheadOfAnUnanchoredMatchingTail() throws Exception {
        field(true); execution(B, "EXPLORATION", false); advance(1); wholePhase();
        batch(marker(16, 0), request(0x2c, 1000), poll(21000)); hci(B);
        assertTrialAndNextContact();
    }
    @Test public void aDifferentUnanchoredRequestCannotBorrowThePreviousClosedRequest() throws Exception {
        field(true); execution(B, "EXPLORATION", true); advance(1); wholePhase();
        batch(marker(16, 0), request(0x27, 1000), poll(21000)); hci(B); quiet();
        assertTrue(observed().stream().noneMatch(ReaderProfileMatcher.Profile::trialEligible));
        assertTrue(((List<?>)get(reader, "profiles")).isEmpty());
    }
    @Test public void closingADifferentIncompleteRequestCannotReviveTheOldClosedRequest() throws Exception {
        field(true); execution(B, "EXPLORATION", true); advance(1); wholePhase();
        batch(marker(16, 0), request(0x27, 1000), marker(17, 22000)); hci(B);
        assertNull(get(reader, "pendingTask")); quiet(); assertTrue(observed().isEmpty());
    }
    @Test public void delayedExecutionCannotReviveAClosedRequestAfterADifferentIncompleteRequest() throws Exception {
        field(true); execution(B, "EXPLORATION", false); advance(1); wholePhase();
        batch(marker(16, 0), request(0x27, 1000), marker(17, 22000));
        for (int i = 0; i < 40; i++)
            batch(marker(16, 23000 + i * 4000L), poll(24000 + i * 4000L), marker(17, 25000 + i * 4000L));
        hci(B); assertNull(get(reader, "pendingTask")); quiet(); assertTrue(observed().isEmpty());
    }
    @Test public void anUnanchoredRequestCannotAcquireTrialEligibilityBeforeItsClosingMarker() throws Exception {
        field(true); execution(B, "EXPLORATION", true);
        batch(marker(16, 0), request(0x2c, 1000), poll(21000)); hci(B); quiet();
        assertTrue(observed().stream().noneMatch(ReaderProfileMatcher.Profile::trialEligible));
        assertTrue(((List<?>)get(reader, "profiles")).isEmpty());
    }
    @Test public void aNewCompleteDifferentRequestCanReplaceTheOlderClosedRequest() throws Exception {
        field(true); execution(B, "EXPLORATION", true); advance(1); wholePhase();
        batch(marker(16, 23000), poll(24000), request(0x2d, 44000), marker(17, 45000)); hci(B);
        assertTrialAndNextContact(0x2d);
    }
    @Test public void executionNoticeReadAtHciReplaysTheClosedRequestAndNotJustItsTail() throws Exception {
        field(true); execution(B, "EXPLORATION", false); advance(1); wholePhase();
        assertEquals("", get(reader, "executionId")); advance(20); hci(B);
        Object commandOnly = get(reader, "pendingTrialOnly"); assertTrialAndNextContact(); assertEquals(true, commandOnly);
    }
    @Test public void aResponseClockRollbackClosesRatherThanErasesACompletePhase() throws Exception {
        field(true); execution(B, "EXPLORATION", true); advance(1);
        batch(marker(16, 0), poll(1000), request(0x2c, 21000), Repair065Test.packet(8, 3, new byte[]{0}, 10));
        hci(B); assertTrialAndNextContact();
    }
    @Test public void repeatedClosedRequestsStillSaveOneUnconfirmedContact() throws Exception {
        field(true); execution(B, "EXPLORATION", true); advance(1); wholePhase();
        advance(1); batch(marker(16, 23000), poll(24000), request(0x2c, 44000), marker(17, 45000));
        advance(1); batch(marker(16, 46000), poll(47000), request(0x2c, 67000), marker(17, 68000));
        hci(B); hci(B); assertTrialAndNextContact();
    }
    @Test public void repeatedRfPollingBatchesCannotEvictTheClosedRequestBeforeTheExecutionNotice() throws Exception {
        field(true); execution(B, "EXPLORATION", false); advance(1); wholePhase();
        for (int i = 0; i < 40; i++) {
            advance(1); batch(marker(16, 23000 + i * 4000L), poll(24000 + i * 4000L), marker(17, 25000 + i * 4000L));
        }
        assertEquals("The execution notice is still behind the config cache", "", get(reader, "executionId"));
        hci(B); assertTrialAndNextContact();
    }
    @Test public void retainingAClosedReplayNeverMovesItsPreExecutionFirstBatch() throws Exception {
        field(true); batch(poll(1000)); advance(1); execution(B, "EXPLORATION", false); advance(1);
        batch(request(0x2c, 21000), marker(17, 22000));
        for (int i = 0; i < 40; i++)
            batch(marker(16, 23000 + i * 4000L), poll(24000 + i * 4000L), marker(17, 25000 + i * 4000L));
        hci(B); assertNull(get(reader, "pendingTask")); quiet(); assertTrue(observed().isEmpty());
    }
    @Test public void publicPollingAndMarkersCannotRenewAClosedRequestsOriginalAge() throws Exception {
        field(true); execution(B, "EXPLORATION", true); advance(1); wholePhase();
        for (int i = 0; i < 4; i++) { advance(1000); batch(marker(16, 0), poll(1000 + i), marker(17, 3000 + i)); }
        hci(B); assertNull(get(reader, "pendingTask")); quiet(); assertTrue(observed().isEmpty());
    }
    @Test public void singlePollCannotBecomeAClosedRequest() throws Exception {
        field(true); execution(B, "EXPLORATION", true);
        batch(marker(16, 0), poll(1000), marker(17, 22000)); hci(B);
        assertNull(get(reader, "pendingTask")); quiet(); assertTrue(observed().isEmpty());
    }
    @Test public void aTrailingPollCannotSupplyTheMissingLeadingRequestAnchor() throws Exception {
        field(true); execution(B, "EXPLORATION", true);
        batch(marker(16, 0), request(0x2c, 1000), poll(21000), marker(17, 22000)); hci(B);
        assertNull(get(reader, "pendingTask")); quiet(); assertTrue(observed().isEmpty());
    }
    @Test public void clockRollbackBetweenPollAndRequestCannotSpliceACompletePhase() throws Exception {
        field(true); execution(B, "EXPLORATION", false); advance(1);
        batch(poll(1000), Repair065Test.packet(8, 3, new byte[]{0}, 10), request(0x2c, 21000), marker(17, 22000));
        hci(B); assertNull(get(reader, "pendingTask")); quiet(); assertTrue(observed().isEmpty());
    }
    @Test public void aPreExecutionClosedPhaseCannotBeReattributedToTheNewTarget() throws Exception {
        field(true); wholePhase(); advance(10); execution(B, "EXPLORATION", false); hci(B);
        assertNull(get(reader, "pendingTask")); quiet(); assertTrue(observed().isEmpty());
    }
    @Test public void modelExecutionCannotAcquireAnExplorationTrialFromTheClosedPhase() throws Exception {
        field(true); execution(B, "MODEL", false); advance(1); wholePhase(); hci(B);
        assertNull(get(reader, "pendingTask")); quiet(); assertTrue(observed().isEmpty());
    }
    @Test public void newExecutionClearsThePreviousClosedRequest() throws Exception {
        field(true); execution(B, "EXPLORATION", true); advance(1); wholePhase();
        advance(10); execution(A, "EXPLORATION", true); hci(A);
        assertNull(get(reader, "pendingTask")); quiet(); assertTrue(observed().isEmpty());
    }
    @Test public void revokedExecutionClearsItsUnpairedClosedRequest() throws Exception {
        field(true); execution(B, "EXPLORATION", true); advance(1); wholePhase();
        Broker.config.putString("executionStage", "revoked"); refresh(); hci(B);
        assertNull(get(reader, "pendingTask")); quiet(); assertTrue(observed().isEmpty());
    }
    @Test public void nextPhysicalContactCannotBorrowThePreviousClosedRequest() throws Exception {
        field(true); execution(B, "EXPLORATION", true); advance(1); wholePhase();
        field(false); advance(TapExplorer.MIN_OFF_MS + 1); field(true); hci(B);
        assertNull(get(reader, "pendingTask")); quiet(); assertTrue(observed().isEmpty());
    }
    @Test public void clearingLearningAlsoClearsTheUnpairedClosedRequest() throws Exception {
        field(true); execution(B, "EXPLORATION", true); advance(1); wholePhase();
        Broker.config.putLong("generation", 1); refresh(); field(true); hci(B);
        assertNull(get(reader, "pendingTask")); quiet(); assertTrue(observed().isEmpty());
    }
}
